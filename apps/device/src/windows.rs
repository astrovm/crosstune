//! Asks Windows' media sessions, which are what its volume flyout shows. What they say is read in smtc.rs.

use crate::error::failed;
use crate::missed::Missed;
use crate::session::{Can, is_browser};
use crate::smtc::{self, Ids, Names, Timeline};
use crate::wait::{BUTTON_PATIENCE, PATIENCE, apart, within};
use crate::{Action, Error, Session};
use futures_util::future::join_all;
use std::collections::HashMap;
use std::sync::{Arc, Mutex, Once, PoisonError};
use std::time::{Instant, SystemTime};
use windows::Media::Control::{
    GlobalSystemMediaTransportControlsSession as Player,
    GlobalSystemMediaTransportControlsSessionManager as Manager,
    GlobalSystemMediaTransportControlsSessionPlaybackStatus as Status,
};
use windows::Win32::System::Com::{CoIncrementMTAUsage, CoTaskMemFree};
use windows::Win32::UI::Shell::{IShellItem, SHCreateItemFromParsingName, SIGDN_NORMALDISPLAY};
use windows::core::HSTRING;

/// The players on this computer.
#[derive(Clone)]
pub struct Players {
    /// Windows' list of them, kept as getting it takes longer than reading it.
    manager: Arc<Mutex<Option<Manager>>>,
    /// The name of each app seen, by its id. Finding one out reads the disk.
    names: Arc<Mutex<HashMap<String, String>>>,
    /// Each player as it was last read, by its session's id.
    read: Arc<Mutex<Ids<Player>>>,
    /// What each player said last.
    missed: Arc<Mutex<Missed>>,
    started: Instant,
}

impl Default for Players {
    fn default() -> Self {
        Players {
            manager: Arc::default(),
            names: Arc::default(),
            read: Arc::default(),
            missed: Arc::default(),
            started: Instant::now(),
        }
    }
}

impl Players {
    /// What every player says it plays, none when there's none. Made to be asked once a second: it takes a few
    /// milliseconds, and never more than a third of a second for a player that hangs.
    pub async fn sessions(&self) -> Result<Vec<Session>, Error> {
        let players = self.clone();
        apart("players", move || async_io::block_on(players.read())).await?
    }

    /// Presses a button of the player of [session]. A place is one in its song, so a player that's at another by now is left where
    /// it is.
    pub async fn control(&self, session: &Session, action: Action) -> Result<(), Error> {
        let (players, session) = (self.clone(), session.clone());
        apart("players", move || {
            async_io::block_on(players.press(&session, action))
        })
        .await?
    }

    async fn read(&self) -> Result<Vec<Session>, Error> {
        let players = self.players().await?;
        let players = lock(&self.read).tell(players);
        let answers = join_all(players.iter().map(|(id, app, player)| async move {
            let answer = self.session(id, app, player).await;
            // One with nothing on plays nothing.
            let answer =
                answer.map(|session| Some(session).filter(|session| !session.title.is_empty()));
            (id.clone(), answer)
        }))
        .await;
        let answers = lock(&self.missed).fill(answers, self.started.elapsed());
        Ok(answers.into_iter().flatten().flatten().collect())
    }

    async fn press(&self, session: &Session, action: Action) -> Result<(), Error> {
        let id = session.id.as_str();
        let player = lock(&self.read).player(id);
        let Some(player) = player else {
            let app = smtc::name_of(id);
            return Err(Error::Failed(format!("{app} isn't a player")));
        };
        let pressed = match action {
            Action::Toggle => {
                let info = player.GetPlaybackInfo().map_err(failed)?;
                let playing = info.PlaybackStatus().map_err(failed)? == Status::Playing;
                if playing {
                    player.TryPauseAsync()
                } else {
                    player.TryPlayAsync()
                }
            }
            Action::Next => player.TrySkipNextAsync(),
            Action::Previous => player.TrySkipPreviousAsync(),
            Action::Seek(position_ms) => {
                let app = player.SourceAppUserModelId().map_err(failed)?.to_string();
                self.session(id, &app, &player)
                    .await?
                    .or_moved_on(session)?;
                let start = player
                    .GetTimelineProperties()
                    .and_then(|timeline| timeline.StartTime())
                    .map_err(failed)?
                    .Duration;
                player.TryChangePlaybackPositionAsync(smtc::place(start, position_ms))
            }
        };
        let done = within(BUTTON_PATIENCE, pressed.map_err(failed)?.into_future())
            .await?
            .map_err(failed)?;
        smtc::outcome(id, done)
    }

    /// Every player there is, with its app's id.
    async fn players(&self) -> Result<Vec<(String, Player)>, Error> {
        let manager = self.manager().await?;
        let players = manager.GetSessions().and_then(|sessions| {
            sessions
                .into_iter()
                .map(|player| Ok((player.SourceAppUserModelId()?.to_string(), player)))
                .collect::<windows::core::Result<_>>()
        });
        smtc::or_anew(&mut lock(&self.manager), players).map_err(failed)
    }

    async fn manager(&self) -> Result<Manager, Error> {
        let kept = lock(&self.manager).clone();
        if let Some(manager) = kept {
            return Ok(manager);
        }
        // Kept for as long as the app runs, so what's got on one thread lives on after it.
        static KEPT: Once = Once::new();
        // SAFETY: it asks for nothing of the caller, and is never undone.
        KEPT.call_once(|| drop(unsafe { CoIncrementMTAUsage() }));
        let manager = within(
            BUTTON_PATIENCE,
            Manager::RequestAsync().map_err(failed)?.into_future(),
        )
        .await?
        .map_err(failed)?;
        *lock(&self.manager) = Some(manager.clone());
        Ok(manager)
    }

    async fn session(&self, id: &str, app: &str, player: &Player) -> Result<Session, Error> {
        let properties = within(
            PATIENCE,
            player
                .TryGetMediaPropertiesAsync()
                .map_err(failed)?
                .into_future(),
        )
        .await?;
        let read = || -> windows::core::Result<Session> {
            let properties = properties?;
            let info = player.GetPlaybackInfo()?;
            let buttons = info.Controls()?;
            let timeline = player.GetTimelineProperties()?;
            let timeline = Timeline {
                start: timeline.StartTime()?.Duration,
                end: timeline.EndTime()?.Duration,
                position: timeline.Position()?.Duration,
                updated: timeline.LastUpdatedTime()?.UniversalTime,
            };
            let playing = info.PlaybackStatus()? == Status::Playing;
            let speed = smtc::speed(info.PlaybackRate().and_then(|rate| rate.Value()).ok());
            let name = self.name(app);
            let said = Names {
                title: properties.Title()?.to_string(),
                artist: properties.Artist()?.to_string(),
                album: properties.AlbumTitle()?.to_string(),
            };
            let song = smtc::names(app, said, playing);
            Ok(Session {
                id: id.into(),
                browser: is_browser(&[smtc::without_folders(app), &name]),
                app: name,
                title: song.title,
                artist: song.artist,
                album: song.album,
                // Windows has no place for a link or a track's name, and players don't mark their ads.
                url: None,
                track: None,
                ad: false,
                duration_ms: timeline.duration_ms(),
                // One that says no speed plays at the usual one.
                position_ms: timeline.position_ms(
                    playing,
                    speed.unwrap_or(1.0),
                    smtc::ticks(SystemTime::now()),
                ),
                playing,
                speed,
                can: Can {
                    play: if playing {
                        buttons.IsPauseEnabled()?
                    } else {
                        buttons.IsPlayEnabled()?
                    },
                    next: buttons.IsNextEnabled()?,
                    previous: buttons.IsPreviousEnabled()?,
                    seek: buttons.IsPlaybackPositionEnabled()?,
                },
                itself: None,
            })
        };
        read().map_err(failed)
    }

    /// The name of [app] as the Start menu has it, as its id can be no name at all: Firefox's is 308046B0AF4A39CB.
    fn name(&self, app: &str) -> String {
        lock(&self.names)
            .entry(app.into())
            .or_insert_with(|| start_menu_name(app).unwrap_or_else(|| smtc::name_in(app).into()))
            .clone()
    }
}

fn start_menu_name(app: &str) -> Option<String> {
    let path = HSTRING::from(format!(r"shell:AppsFolder\{app}"));
    // SAFETY: the path lives through the call, and the name is copied before it's freed, once, as its maker asks.
    unsafe {
        let item: IShellItem = SHCreateItemFromParsingName(&path, None).ok()?;
        let name = item.GetDisplayName(SIGDN_NORMALDISPLAY).ok()?;
        let copy = name.to_string().ok();
        CoTaskMemFree(Some(name.as_ptr().cast()));
        copy.filter(|name| !name.is_empty())
    }
}

/// What's in [kept], also after a panic elsewhere: it's whole between any two changes.
fn lock<T>(kept: &Mutex<T>) -> std::sync::MutexGuard<'_, T> {
    kept.lock().unwrap_or_else(PoisonError::into_inner)
}

/// Against a player of the test's own, which Windows lists with the others.
#[cfg(test)]
mod tests {
    use super::*;
    use std::sync::mpsc::{Receiver, channel};
    use std::thread;
    use std::time::{Duration, Instant};
    use windows::Foundation::{TimeSpan, TypedEventHandler};
    use windows::Media::Playback::MediaPlayer;
    use windows::Media::{
        MediaPlaybackStatus, MediaPlaybackType, SystemMediaTransportControlsTimelineProperties,
    };
    use windows::core::{HSTRING, h};

    const SECOND: i64 = 10_000_000;

    /// Has Windows list a song 30 seconds in, and says which of its buttons are pressed.
    fn play(title: &str) -> windows::core::Result<(MediaPlayer, Receiver<String>)> {
        let player = MediaPlayer::new()?;
        // Its own buttons are off, as it has nothing to play.
        player.CommandManager()?.SetIsEnabled(false)?;
        let controls = player.SystemMediaTransportControls()?;
        let (tell, pressed) = channel();
        let tell_place = tell.clone();
        controls.ButtonPressed(&TypedEventHandler::new(
            move |_,
                  press: windows::core::Ref<
                '_,
                windows::Media::SystemMediaTransportControlsButtonPressedEventArgs,
            >| {
                let _ = tell.send(format!("{:?}", press.ok()?.Button()?));
                Ok(())
            },
        ))?;
        controls.PlaybackPositionChangeRequested(&TypedEventHandler::new(
            move |_,
                  press: windows::core::Ref<
                '_,
                windows::Media::PlaybackPositionChangeRequestedEventArgs,
            >| {
                let _ = tell_place.send(format!(
                    "to {}",
                    press.ok()?.RequestedPlaybackPosition()?.Duration
                ));
                Ok(())
            },
        ))?;
        controls.SetIsEnabled(true)?;
        controls.SetIsPlayEnabled(true)?;
        controls.SetIsPauseEnabled(true)?;
        controls.SetIsNextEnabled(true)?;
        controls.SetPlaybackStatus(MediaPlaybackStatus::Playing)?;
        let song = controls.DisplayUpdater()?;
        song.SetType(MediaPlaybackType::Music)?;
        song.MusicProperties()?.SetTitle(&HSTRING::from(title))?;
        song.MusicProperties()?.SetArtist(h!("Artist"))?;
        song.MusicProperties()?.SetAlbumTitle(h!("Album"))?;
        song.Update()?;
        let place = SystemMediaTransportControlsTimelineProperties::new()?;
        place.SetEndTime(TimeSpan {
            Duration: 200 * SECOND,
        })?;
        place.SetMaxSeekTime(TimeSpan {
            Duration: 200 * SECOND,
        })?;
        place.SetPosition(TimeSpan {
            Duration: 30 * SECOND,
        })?;
        controls.UpdateTimelineProperties(&place)?;
        Ok((player, pressed))
    }

    /// The song above as Windows lists it, which takes a moment.
    fn listed(players: &Players, title: &str) -> Session {
        let started = Instant::now();
        loop {
            let sessions = async_io::block_on(players.sessions());
            let own = sessions
                .iter()
                .flatten()
                .find(|session| session.title == title && session.position_ms.is_some());
            if let Some(own) = own {
                return own.clone();
            }
            // What else plays on this computer is nobody's to read in a log.
            assert!(
                started.elapsed() < Duration::from_secs(20),
                "{title} isn't listed"
            );
            thread::sleep(Duration::from_millis(100));
        }
    }

    #[test]
    fn an_app_is_called_what_the_start_menu_calls_it() {
        // Every Windows has it, by a name in its own language.
        let explorer = "Microsoft.Windows.Explorer";
        let name = start_menu_name(explorer).unwrap();
        assert!(!name.is_empty() && name != explorer, "{name}");
        assert_eq!(Players::default().name(explorer), name);
        // One that isn't there is called by its file.
        let gone = r"C:\Nowhere\Crosstune Test Player.exe";
        assert_eq!(start_menu_name(gone), None);
        assert_eq!(Players::default().name(gone), "Crosstune Test Player");
    }

    #[test]
    fn reads_a_player_and_presses_its_buttons() {
        let (player, pressed) = play("Crosstune's own").unwrap();
        let players = Players::default();
        let first = listed(&players, "Crosstune's own");
        assert_eq!(
            (first.artist.as_str(), first.album.as_str(), first.playing),
            ("Artist", "Album", true)
        );
        assert_eq!(
            (first.duration_ms, first.browser, first.app.is_empty()),
            (Some(200_000), false, false)
        );
        assert_eq!(
            (first.can.play, first.can.next, first.can.previous),
            (true, true, false)
        );
        let looked = Instant::now();
        thread::sleep(Duration::from_secs(1));
        let moved =
            listed(&players, "Crosstune's own").position_ms.unwrap() - first.position_ms.unwrap();
        let passed = looked.elapsed().as_millis() as u64;
        assert!((900..passed + 1_000).contains(&moved), "{moved}, {passed}");

        // As the app does, of the last look: Windows can say it anew when another test's player ends.
        let press = |action| {
            let now = listed(&players, "Crosstune's own");
            async_io::block_on(players.control(&now, action)).unwrap();
            pressed.recv_timeout(Duration::from_secs(5)).unwrap()
        };
        assert_eq!(
            press(Action::Toggle),
            "SystemMediaTransportControlsButton(1)"
        );
        assert_eq!(press(Action::Next), "SystemMediaTransportControlsButton(6)");
        // Paused, the same button plays it.
        let controls = player.SystemMediaTransportControls().unwrap();
        controls.SetIsPreviousEnabled(true).unwrap();
        controls
            .SetPlaybackStatus(MediaPlaybackStatus::Paused)
            .unwrap();
        let started = Instant::now();
        while listed(&players, "Crosstune's own").playing
            || !listed(&players, "Crosstune's own").can.previous
        {
            assert!(started.elapsed() < Duration::from_secs(20));
            thread::sleep(Duration::from_millis(100));
        }
        assert_eq!(
            press(Action::Toggle),
            "SystemMediaTransportControlsButton(0)"
        );
        assert_eq!(
            press(Action::Previous),
            "SystemMediaTransportControlsButton(7)"
        );
        assert_eq!(press(Action::Seek(60_000)), format!("to {}", 60 * SECOND));
        // A place in a song is no other's.
        let before = Session {
            title: "Song before".into(),
            ..listed(&players, "Crosstune's own")
        };
        let moved = async_io::block_on(players.control(&before, Action::Seek(60_000)));
        assert_eq!(
            moved,
            Err(Error::Failed("the player is at another song".into()))
        );
        assert!(pressed.recv_timeout(Duration::from_secs(1)).is_err());

        let nobody = Session {
            id: "nobody".into(),
            ..Session::default()
        };
        let gone = async_io::block_on(players.control(&nobody, Action::Next));
        assert_eq!(gone, Err(Error::Failed("nobody isn't a player".into())));
    }

    /// Two players of one app, whose sessions Windows tells apart by nothing but their order.
    #[test]
    fn a_button_of_a_player_that_closed_is_no_other_players() {
        let (first, _pressed) = play("Closes").unwrap();
        let (_second, pressed) = play("Stays").unwrap();
        let players = Players::default();
        listed(&players, "Closes");
        let stays = listed(&players, "Stays");
        let closes = listed(&players, "Closes");
        assert_ne!(closes.id, stays.id);
        first.Close().unwrap();
        thread::sleep(Duration::from_secs(1));
        // Before the next look and after it, when the other is the only one left.
        for _ in 0..2 {
            // It says whether the player did it, which one that closed may not.
            let _ = async_io::block_on(players.control(&closes, Action::Next));
            let other = pressed.recv_timeout(Duration::from_secs(2));
            assert!(other.is_err(), "{other:?}");
            // Windows can say the one that stays anew as the other ends, so its id may change, but never into the other's.
            assert_ne!(listed(&players, "Stays").id, closes.id);
        }
        let stays = listed(&players, "Stays");
        async_io::block_on(players.control(&stays, Action::Next)).unwrap();
        assert!(pressed.recv_timeout(Duration::from_secs(5)).is_ok());
    }
}
