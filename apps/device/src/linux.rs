//! Asks the players on the session bus. What they say is read in mpris.rs.

use crate::error::failed;
use crate::mpris::{self, Answer, Jump, Memory, Properties};
use crate::wait::{BUTTON_PATIENCE, PATIENCE, within};
use crate::{Action, Error, Session};
use futures_util::future::{join, join_all};
use std::sync::{Mutex, PoisonError};
use std::time::{Duration, Instant};
use zbus::Connection;
use zbus::export::serde::Serialize;
use zbus::proxy::{Builder, CacheProperties, MethodFlags};
use zbus::wire::{DynamicDeserialize, DynamicType};

/// How long the bus gets to let the app in, which it does once.
const DOOR: Duration = Duration::from_secs(2);

const PLAYER: (&str, &str) = ("/org/mpris/MediaPlayer2", "org.mpris.MediaPlayer2.Player");
const PROPERTIES: (&str, &str) = ("/org/mpris/MediaPlayer2", "org.freedesktop.DBus.Properties");
const BUS: &str = "org.freedesktop.DBus";
const BUS_ITSELF: (&str, &str) = ("/org/freedesktop/DBus", "org.freedesktop.DBus");

/// The players on this computer.
pub struct Players {
    /// The bus to look on, the session's own when None.
    address: Option<String>,
    /// How long a player gets to say what it plays.
    patience: Duration,
    bus: Mutex<Option<Connection>>,
    memory: Mutex<Memory>,
    started: Instant,
}

impl Default for Players {
    fn default() -> Self {
        Players {
            address: None,
            patience: PATIENCE,
            bus: Mutex::default(),
            memory: Mutex::default(),
            started: Instant::now(),
        }
    }
}

impl Players {
    /// What every player says it plays, none when there's none. Made to be asked once a second: it takes a few
    /// milliseconds, and never more than a third of a second for a player that hangs.
    pub async fn sessions(&self) -> Result<Vec<Session>, Error> {
        let bus = self.bus().await?;
        let names: Result<Vec<String>, Error> =
            call(&bus, BUS, BUS_ITSELF, "ListNames", &(), self.patience).await;
        if names.is_err() {
            // The bus went away, as it does when the session ends. The next look connects again.
            *lock(&self.bus) = None;
        }
        let asked = lock(&self.memory).worth_asking(names?);
        let answers = join_all(asked.into_iter().map(|name| async {
            let answer = ask(&bus, &name, self.patience).await;
            (name, answer)
        }))
        .await;
        Ok(lock(&self.memory).sessions(answers, self.started.elapsed()))
    }

    /// Presses a button of the player of [session]. A place is one in its song, so a player that's at another by now is
    /// left where it is: one that missed a look is told to go on as it was.
    pub async fn control(&self, session: &Session, action: Action) -> Result<(), Error> {
        let id = session.id.as_str();
        if !mpris::is_player(id) {
            return Err(Error::Failed(format!("{id} isn't a player")));
        }
        let bus = self.bus().await?;
        match action {
            Action::Toggle => call(&bus, id, PLAYER, "PlayPause", &(), BUTTON_PATIENCE).await,
            Action::Next => call(&bus, id, PLAYER, "Next", &(), BUTTON_PATIENCE).await,
            Action::Previous => call(&bus, id, PLAYER, "Previous", &(), BUTTON_PATIENCE).await,
            Action::Seek(position_ms) => {
                let answer = Answer {
                    about: Properties::new(),
                    player: call(&bus, id, PROPERTIES, "GetAll", &PLAYER.1, BUTTON_PATIENCE)
                        .await?,
                    pid: None,
                };
                mpris::session(id, &answer).or_moved_on(session)?;
                let at = lock(&self.memory).place(id, &answer, self.started.elapsed());
                match mpris::jump(&answer.player, position_ms, at) {
                    Some(Jump::To(track, to)) => {
                        call(
                            &bus,
                            id,
                            PLAYER,
                            "SetPosition",
                            &(track, to),
                            BUTTON_PATIENCE,
                        )
                        .await
                    }
                    Some(Jump::By(offset)) => {
                        call(&bus, id, PLAYER, "Seek", &offset, BUTTON_PATIENCE).await
                    }
                    None => Err(Error::Failed(format!("{id} doesn't say where it is"))),
                }
            }
        }
    }

    /// The bus, connected to on the first look and kept.
    async fn bus(&self) -> Result<Connection, Error> {
        let kept = lock(&self.bus).clone();
        if let Some(bus) = kept {
            return Ok(bus);
        }
        let builder = match &self.address {
            Some(address) => zbus::connection::Builder::address(address.as_str()),
            None => zbus::connection::Builder::session(),
        };
        let bus = within(DOOR, builder.build()).await?.map_err(failed)?;
        *lock(&self.bus) = Some(bus.clone());
        Ok(bus)
    }
}

/// What the player [name] says, None when it takes too long or fails.
async fn ask(bus: &Connection, name: &str, patience: Duration) -> Option<Answer> {
    let about = call(
        bus,
        name,
        PROPERTIES,
        "GetAll",
        &"org.mpris.MediaPlayer2",
        patience,
    );
    let player = call(bus, name, PROPERTIES, "GetAll", &PLAYER.1, patience);
    let pid = call(
        bus,
        BUS,
        BUS_ITSELF,
        "GetConnectionUnixProcessID",
        &name,
        patience,
    );
    let ((about, player), pid) = join(join(about, player), pid).await;
    // A player can do without its name or its process, not without what it plays.
    Some(Answer {
        about: about.unwrap_or_default(),
        player: player.ok()?,
        pid: pid.ok(),
    })
}

/// Calls [method] of [to]'s object. It never starts a program that isn't running, as a call on the bus otherwise can.
async fn call<R>(
    bus: &Connection,
    to: &str,
    (path, interface): (&str, &str),
    method: &str,
    body: &(impl Serialize + DynamicType),
    patience: Duration,
) -> Result<R, Error>
where
    R: for<'d> DynamicDeserialize<'d>,
{
    within(patience, async {
        let proxy: zbus::Proxy = Builder::new(bus)
            .destination(to)
            .path(path)
            .interface(interface)
            .cache_properties(CacheProperties::No)
            .build()
            .await?;
        let answer = proxy
            .call_with_flags(method, MethodFlags::NO_AUTO_START, body)
            .await?;
        answer.ok_or(zbus::Error::InvalidReply)
    })
    .await?
    .map_err(refused)
}

/// Why a player didn't answer, by its error's name alone: what it says of it can have the name of someone's file.
fn refused(error: zbus::Error) -> Error {
    match error {
        zbus::Error::MethodError(name, ..) => Error::Failed(name.to_string()),
        error => failed(error),
    }
}

/// What's in [kept], also after a panic elsewhere: both are whole between any two changes.
fn lock<T>(kept: &Mutex<T>) -> std::sync::MutexGuard<'_, T> {
    kept.lock().unwrap_or_else(PoisonError::into_inner)
}

/// Against players of the tests' own, on a bus of their own: the computer's isn't touched.
#[cfg(test)]
mod tests {
    use super::*;
    use crate::again;
    use crate::mpris::tests::{properties, spotify, track};
    use async_io::block_on;
    use futures_util::StreamExt;
    use std::io::{BufRead, BufReader};
    use std::process::{Child, Command, Stdio};
    use std::sync::Arc;
    use std::thread;
    use zbus::MessageStream;
    use zbus::wire::{OwnedObjectPath, Variant};

    /// Players that get long enough on a computer that's busy with other tests.
    fn patient() -> Players {
        Players {
            patience: Duration::from_secs(5),
            ..Players::default()
        }
    }

    /// A bus that ends with the test.
    struct Bus {
        daemon: Child,
        address: String,
    }

    impl Bus {
        fn start() -> Bus {
            let mut daemon = Command::new("dbus-daemon")
                .args(["--session", "--nofork", "--print-address"])
                .stdout(Stdio::piped())
                .spawn()
                .expect("these tests need dbus-daemon");
            let mut address = String::new();
            BufReader::new(daemon.stdout.take().unwrap())
                .read_line(&mut address)
                .unwrap();
            Bus {
                daemon,
                address: address.trim().into(),
            }
        }

        fn players(&self) -> Players {
            Players {
                address: Some(self.address.clone()),
                ..patient()
            }
        }

        /// Puts a player on the bus that says [player] of itself.
        fn play(&self, name: &str, player: Properties) -> Fake {
            self.join(name, Some(player))
        }

        /// Puts one on it that never answers.
        fn hang(&self, name: &str) -> Fake {
            self.join(name, None)
        }

        fn join(&self, name: &str, player: Option<Properties>) -> Fake {
            // It listens before it has its name: a call in between would never be answered.
            let (bus, mut calls) = block_on(async {
                let bus = zbus::connection::Builder::address(self.address.as_str())
                    .build()
                    .await?;
                let calls = MessageStream::from(&bus);
                bus.request_name(format!("org.mpris.MediaPlayer2.{name}"))
                    .await?;
                Ok::<_, zbus::Error>((bus, calls))
            })
            .unwrap();
            let fake = Fake {
                bus: bus.clone(),
                pressed: Arc::default(),
            };
            let (name, pressed) = (name.to_string(), Arc::clone(&fake.pressed));
            thread::spawn(move || {
                block_on(async {
                    while let Some(Ok(call)) = calls.next().await {
                        let header = call.header();
                        let (Some(method), Some(player)) = (header.member(), &player) else {
                            continue;
                        };
                        let body = call.body();
                        let sent = match method.as_str() {
                            "GetAll"
                                if body.deserialize::<&str>().unwrap()
                                    == "org.mpris.MediaPlayer2" =>
                            {
                                bus.reply(
                                    &header,
                                    &properties([("Identity", Variant::from(name.clone()))]),
                                )
                                .await
                            }
                            "GetAll" => bus.reply(&header, player).await,
                            "SetPosition" => {
                                let (track, to): (OwnedObjectPath, i64) =
                                    body.deserialize().unwrap();
                                lock(&pressed).push(format!("SetPosition {} {to}", track.as_str()));
                                bus.reply(&header, &()).await
                            }
                            "Seek" => {
                                lock(&pressed)
                                    .push(format!("Seek {}", body.deserialize::<i64>().unwrap()));
                                bus.reply(&header, &()).await
                            }
                            // One that can't go back says so.
                            "Previous" => {
                                bus.reply_error(&header, "org.mpris.Error", &"no song before")
                                    .await
                            }
                            "PlayPause" | "Next" => {
                                lock(&pressed).push(method.to_string());
                                bus.reply(&header, &()).await
                            }
                            // What the bus itself says, such as that the name is this player's.
                            _ => Ok(()),
                        };
                        sent.unwrap();
                    }
                })
            });
            fake
        }
    }

    impl Drop for Bus {
        fn drop(&mut self) {
            let _ = self.daemon.kill();
            let _ = self.daemon.wait();
        }
    }

    struct Fake {
        bus: Connection,
        /// What was asked of it with its buttons.
        pressed: Arc<Mutex<Vec<String>>>,
    }

    impl Fake {
        fn pressed(&self) -> Vec<String> {
            lock(&self.pressed).clone()
        }

        fn leave(self) {
            block_on(self.bus.close()).unwrap();
        }
    }

    fn sessions(players: &Players) -> Vec<Session> {
        block_on(players.sessions()).unwrap()
    }

    /// What the player [id] was told to play: [spotify]'s song.
    fn playing(id: &str) -> Session {
        Session {
            id: format!("org.mpris.MediaPlayer2.{id}"),
            title: "Song".into(),
            artist: "Artist, Guest".into(),
            ..Session::default()
        }
    }

    fn apps(players: &Players) -> Vec<String> {
        sessions(players)
            .into_iter()
            .map(|session| session.app)
            .collect()
    }

    #[test]
    fn finds_every_player_on_the_bus() {
        let bus = Bus::start();
        let mut quiet = spotify();
        quiet.remove("Position");
        let ad = track([
            ("xesam:title", "Buy it".into()),
            ("mpris:trackid", "spotify:ad:1".into()),
        ]);
        let mut advert = spotify();
        advert.extend(properties([("Metadata", ad)]));
        let players = bus.players();
        assert_eq!(sessions(&players), []);
        let _fakes = [
            bus.play("spotify", advert),
            bus.play("quiet", quiet),
            bus.play("vlc", spotify()),
            bus.play("playerctld", spotify()),
        ];

        let sessions = sessions(&players);
        let told: Vec<_> = sessions
            .iter()
            .map(|session| {
                (
                    session.app.as_str(),
                    session.title.as_str(),
                    session.position_ms,
                    session.ad,
                )
            })
            .collect();
        assert_eq!(
            told,
            [
                ("quiet", "Song", None, false),
                ("spotify", "Buy it", Some(12_345), true),
                ("vlc", "Song", Some(12_345), false)
            ]
        );
        assert_eq!(sessions[2].id, "org.mpris.MediaPlayer2.vlc");
    }

    #[test]
    fn looks_on_the_sessions_own_bus() {
        if again::inside() {
            assert_eq!(apps(&patient()), ["vlc"]);
            return;
        }
        let bus = Bus::start();
        let _vlc = bus.play("vlc", spotify());
        again::run(
            "linux::tests::looks_on_the_sessions_own_bus",
            "DBUS_SESSION_BUS_ADDRESS",
            &bus.address,
        );
    }

    #[test]
    fn a_player_that_hangs_does_not_hold_back_the_others() {
        let bus = Bus::start();
        let players = Players {
            patience: PATIENCE,
            ..bus.players()
        };
        let _fakes = [
            bus.play("vlc", spotify()),
            bus.hang("hung"),
            bus.hang("hung2"),
        ];
        let mut slow = 0;
        for _ in 0..10 {
            let asked = Instant::now();
            assert_eq!(apps(&players), ["vlc"]);
            let took = asked.elapsed();
            assert!(took < PATIENCE * 2, "{took:?}");
            slow += u32::from(took >= PATIENCE);
        }
        assert_eq!(slow, 3, "only the first three looks wait for it");
    }

    #[test]
    fn a_player_that_left_is_gone_from_the_next_look() {
        let bus = Bus::start();
        let players = bus.players();
        let _stays = bus.play("vlc", spotify());
        let leaves = bus.play("mpv", spotify());
        assert_eq!(apps(&players), ["mpv", "vlc"]);
        leaves.leave();
        assert_eq!(apps(&players), ["vlc"]);
    }

    #[test]
    fn of_a_browser_and_plasma_one_is_left_by_their_process() {
        let bus = Bus::start();
        // Every player here is on the bus from this process.
        let song = |title: &'static str| {
            track([
                ("xesam:title", title.into()),
                ("xesam:url", "https://a.b".into()),
                ("kde:pid", std::process::id().into()),
            ])
        };
        let with_song = |title| {
            let mut player = spotify();
            player.extend(properties([("Metadata", song(title))]));
            player
        };
        let _fakes = [
            bus.play("firefox.instance_1", with_song("Song - YouTube")),
            bus.play("plasma-browser-integration", with_song("Song")),
        ];
        assert_eq!(apps(&bus.players()), ["plasma-browser-integration"]);
    }

    #[test]
    fn presses_the_players_buttons() {
        let bus = Bus::start();
        let players = bus.players();
        let vlc = bus.play("vlc", spotify());
        let mut unnamed = spotify();
        unnamed.extend(properties([("Metadata", track([]))]));
        let mpv = bus.play("mpv", unnamed);
        let press = |id: &str, action| block_on(players.control(&playing(id), action));
        for action in [Action::Toggle, Action::Next, Action::Seek(60_000)] {
            assert_eq!(press("vlc", action), Ok(()));
        }
        // It has no name for what it plays.
        let unnamed = Session {
            title: String::new(),
            artist: String::new(),
            ..playing("mpv")
        };
        let seek = || block_on(players.control(&unnamed, Action::Seek(60_000)));
        assert_eq!(seek(), Ok(()));
        assert_eq!(
            vlc.pressed(),
            [
                "PlayPause",
                "Next",
                "SetPosition /com/spotify/track/1 60000000"
            ]
        );
        assert_eq!(mpv.pressed(), ["Seek 47655000"]);
        // It says one place as it plays on, and since when isn't known, so neither is where it is now.
        block_on(players.sessions()).unwrap();
        assert_eq!(
            seek(),
            Err(Error::Failed(
                "org.mpris.MediaPlayer2.mpv doesn't say where it is".into()
            ))
        );
        assert_eq!(mpv.pressed().len(), 1);
        assert_eq!(
            press("vlc", Action::Previous),
            Err(Error::Failed("org.mpris.Error".into()))
        );
    }

    #[test]
    fn a_place_is_one_in_the_song_it_was_picked_in() {
        let bus = Bus::start();
        let players = bus.players();
        let vlc = bus.play("vlc", spotify());
        let before = [
            Session {
                title: "Song before".into(),
                ..playing("vlc")
            },
            Session {
                artist: "Artist".into(),
                ..playing("vlc")
            },
            // Of the same name, but another track.
            Session {
                track: Some("/com/spotify/track/2".into()),
                ..playing("vlc")
            },
        ];
        for before in before {
            let before = Session {
                app: "VLC".into(),
                ..before
            };
            let press = |action| block_on(players.control(&before, action));
            assert_eq!(
                press(Action::Seek(60_000)),
                Err(Error::Failed("the player is at another song".into()))
            );
            // The next song is the next one of any.
            assert_eq!(press(Action::Next), Ok(()));
        }
        assert_eq!(vlc.pressed(), ["Next", "Next", "Next"]);
    }

    #[test]
    fn a_button_that_can_not_be_pressed_is_an_error() {
        let bus = Bus::start();
        let players = bus.players();
        let _lost = bus.play("lost", properties([]));
        let press = |id: &str, action| {
            let session = Session {
                id: id.into(),
                ..Session::default()
            };
            block_on(players.control(&session, action))
        };
        assert_eq!(
            press("org.freedesktop.DBus", Action::Next),
            Err(Error::Failed("org.freedesktop.DBus isn't a player".into()))
        );
        assert_eq!(
            press("org.mpris.MediaPlayer2.lost", Action::Seek(1)),
            Err(Error::Failed(
                "org.mpris.MediaPlayer2.lost doesn't say where it is".into()
            ))
        );
        for action in [
            Action::Toggle,
            Action::Next,
            Action::Previous,
            Action::Seek(1),
        ] {
            assert!(matches!(
                press("org.mpris.MediaPlayer2.gone", action),
                Err(Error::Failed(_))
            ));
        }
    }

    #[test]
    fn connects_again_after_the_bus_went_away() {
        let mut bus = Bus::start();
        let mut players = bus.players();
        let _vlc = bus.play("vlc", spotify());
        assert_eq!(apps(&players), ["vlc"]);
        bus.daemon.kill().unwrap();
        bus.daemon.wait().unwrap();
        assert!(matches!(
            block_on(players.sessions()),
            Err(Error::Failed(_))
        ));
        assert!(matches!(
            block_on(players.sessions()),
            Err(Error::Failed(_))
        ));

        let another = Bus::start();
        players.address = Some(another.address.clone());
        let _mpv = another.play("mpv", spotify());
        assert_eq!(apps(&players), ["mpv"]);
    }

    #[test]
    fn no_bus_is_an_error() {
        for address in ["unix:path=/nowhere", "nonsense"] {
            let players = Players {
                address: Some(address.into()),
                ..Players::default()
            };
            assert!(
                matches!(block_on(players.sessions()), Err(Error::Failed(_))),
                "{address}"
            );
            assert!(
                matches!(
                    block_on(players.control(&playing("vlc"), Action::Next)),
                    Err(Error::Failed(_))
                ),
                "{address}"
            );
        }
    }
}
