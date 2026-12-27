//! Asks Apple Music and Spotify, by Apple events. What they say is read in scripted.rs.
//!
//! macOS asks the person once for each of the two whether this app may. MediaRemote, which knows every player, is
//! Apple's own, and closed to other apps since macOS 15.4.

use crate::missed::Missed;
use crate::scripted::{self, PLAYERS, Scripted, Told, code};
use crate::wait::{BUTTON_PATIENCE, PATIENCE, apart, within};
use crate::{Action, Error, Session};
use block2::{DynBlock, RcBlock};
use futures_util::future::join_all;
use objc2::rc::{Retained, autoreleasepool};
use objc2::runtime::Bool;
use objc2_app_kit::NSRunningApplication;
use objc2_av_foundation::{AVAuthorizationStatus, AVCaptureDevice, AVMediaTypeAudio};
use objc2_foundation::{NSAppleEventDescriptor as Descriptor, NSAppleEventSendOptions, NSString};
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::mpsc::channel;
use std::sync::{Arc, Mutex, PoisonError};
use std::time::{Duration, Instant};

/// Let Apple events number the answers themselves (kAutoGenerateReturnID), and be of no transaction (kAnyTransactionID).
const ANY_RETURN: i16 = -1;
const NO_TRANSACTION: i32 = 0;

/// Finds a player among what runs.
type Find = fn(&Scripted) -> Option<Retained<Descriptor>>;

/// The players on this computer that can be asked.
pub struct Players {
    /// Whether each is still busy with the question before, such as while the person is asked to allow it.
    busy: [Arc<AtomicBool>; PLAYERS.len()],
    find: Find,
    /// How long each gets to say what it plays.
    patience: Duration,
    /// What each said last.
    missed: Mutex<Missed>,
    started: Instant,
}

impl Default for Players {
    fn default() -> Self {
        Players {
            busy: Default::default(),
            find: running,
            patience: PATIENCE,
            missed: Mutex::default(),
            started: Instant::now(),
        }
    }
}

impl Players {
    /// What Apple Music and Spotify say they play, none when neither runs. [Error::MusicDenied] when the person said no.
    /// Made to be asked once a second: it takes about a tenth of a second, and never more than a third.
    pub async fn sessions(&self) -> Result<Vec<Session>, Error> {
        let looks = PLAYERS.iter().zip(&self.busy);
        let answers = looks.map(|(player, busy)| async move {
            let answer = within(self.patience, look(player, busy, self.find)).await;
            (player.id.to_string(), answer.and_then(|answer| answer))
        });
        let answers = join_all(answers).await;
        let mut missed = self.missed.lock().unwrap_or_else(PoisonError::into_inner);
        scripted::sessions(missed.fill(answers, self.started.elapsed()))
    }

    /// Presses a button of the player of [session]. A place is one in its song, so a player that's at another by now is left where
    /// it is. It asks on its own, also while a look is under way.
    pub async fn control(&self, session: &Session, action: Action) -> Result<(), Error> {
        let id = &session.id;
        let Some(player) = PLAYERS.iter().find(|player| player.id == id) else {
            return Err(Error::Failed(format!("{id} isn't a player")));
        };
        let (find, session) = (self.find, session.clone());
        let press = apart("players", move || {
            autoreleasepool(|_| match find(player) {
                Some(app) => {
                    if let Action::Seek(_) = action {
                        let now = scripted::session(player, ask(&app, player)?);
                        now.unwrap_or_default().or_moved_on(&session)?;
                    }
                    press(&app, player, action)
                }
                None => Err(Error::Failed(format!("{} isn't running", player.app))),
            })
        });
        within(BUTTON_PATIENCE, press).await??
    }
}

/// What [player] plays. It fails while it's [busy] with the question before.
async fn look(
    player: &'static Scripted,
    busy: &Arc<AtomicBool>,
    find: Find,
) -> Result<Option<Session>, Error> {
    if busy.swap(true, Ordering::AcqRel) {
        return Err(Error::Failed(format!("{} is busy", player.app)));
    }
    let busy = Free(Arc::clone(busy));
    // Each waits on a thread of its own, so one that hangs holds back nothing but itself.
    let read = apart("players", move || {
        let _busy = busy;
        autoreleasepool(|_| match find(player) {
            Some(app) => ask(&app, player).map(|told| scripted::session(player, told)),
            None => Ok(None),
        })
    });
    read.await?
}

/// Frees a player for the next question, also when the one before panicked.
struct Free(Arc<AtomicBool>);

impl Drop for Free {
    fn drop(&mut self) {
        self.0.store(false, Ordering::Release);
    }
}

/// [player], if it runs. By its process, as an event to an app by its name would start it.
fn running(player: &Scripted) -> Option<Retained<Descriptor>> {
    let apps = NSRunningApplication::runningApplicationsWithBundleIdentifier(&NSString::from_str(
        player.bundle,
    ));
    let app = apps.iter().find(|app| !app.isTerminated())?;
    Some(Descriptor::descriptorWithProcessIdentifier(
        app.processIdentifier(),
    ))
}

fn ask(app: &Descriptor, player: &Scripted) -> Result<Told, Error> {
    let state = get(app, property(None, b"pPlS")?)?.enumCodeValue();
    if state == scripted::STOPPED {
        // It has no track to ask about.
        return Ok(Told {
            state,
            ..Told::default()
        });
    }
    let track = property(None, b"pTrk")?;
    // A name that can't be had now can be had at the next look. The rest a station doesn't have all of.
    let title = get(app, property(Some(&track), b"pnam")?)?.stringValue();
    let of_track = |name: &[u8; 4]| get(app, property(Some(&track), name)?);
    let text = |name: &[u8; 4]| {
        of_track(name)
            .ok()
            .and_then(|value| value.stringValue())
            .map(|text| text.to_string())
    };
    let number =
        |value: Result<Retained<Descriptor>, Error>| value.ok().map(|value| value.doubleValue());
    Ok(Told {
        state,
        title: title.map(|title| title.to_string()).unwrap_or_default(),
        artist: text(b"pArt").unwrap_or_default(),
        album: text(b"pAlb").unwrap_or_default(),
        url: player
            .url
            .and_then(|url| text(&url.to_be_bytes()))
            .filter(|url| !url.is_empty()),
        length: number(of_track(b"pDur")),
        position: number(get(app, property(None, b"pPos")?)),
    })
}

fn press(app: &Descriptor, player: &Scripted, action: Action) -> Result<(), Error> {
    let event = match action {
        Action::Toggle => event(app, player.suite, b"PlPs"),
        Action::Next => event(app, player.suite, b"Next"),
        Action::Previous => event(app, player.suite, b"Prev"),
        Action::Seek(position_ms) => {
            let event = event(app, code(b"core"), b"setd");
            event.setParamDescriptor_forKeyword(&*property(None, b"pPos")?, code(b"----"));
            event.setParamDescriptor_forKeyword(
                &Descriptor::descriptorWithDouble(position_ms as f64 / 1000.0),
                code(b"data"),
            );
            event
        }
    };
    send(&event, BUTTON_PATIENCE).map(drop)
}

fn event(app: &Descriptor, suite: u32, name: &[u8; 4]) -> Retained<Descriptor> {
    Descriptor::appleEventWithEventClass_eventID_targetDescriptor_returnID_transactionID(
        suite,
        code(name),
        Some(app),
        ANY_RETURN,
        NO_TRANSACTION,
    )
}

/// What [app] says [what] is.
fn get(app: &Descriptor, what: Retained<Descriptor>) -> Result<Retained<Descriptor>, Error> {
    let event = event(app, code(b"core"), b"getd");
    event.setParamDescriptor_forKeyword(&what, code(b"----"));
    send(&event, PATIENCE)?
        .paramDescriptorForKeyword(code(b"----"))
        .ok_or_else(|| Error::Failed("the player said nothing".into()))
}

fn send(event: &Descriptor, patience: Duration) -> Result<Retained<Descriptor>, Error> {
    let answer = event
        .sendEventWithOptions_timeout_error(
            NSAppleEventSendOptions::DefaultOptions,
            patience.as_secs_f64(),
        )
        .map_err(|error| scripted::why(error.code(), &error.localizedDescription().to_string()))?;
    // What went wrong comes in the answer, both that the person said no and that there's no track.
    let wrong = answer.paramDescriptorForKeyword(code(b"errn"));
    scripted::answered(wrong.map(|number| number.int32Value()))?;
    Ok(answer)
}

/// The property [name] of [of], or of the app itself: what AppleScript writes as "name of current track".
fn property(of: Option<&Descriptor>, name: &[u8; 4]) -> Result<Retained<Descriptor>, Error> {
    let property = Descriptor::recordDescriptor();
    let part =
        |value: &Descriptor, key: &[u8; 4]| property.setDescriptor_forKeyword(value, code(key));
    part(&Descriptor::descriptorWithTypeCode(code(b"prop")), b"want");
    part(&Descriptor::descriptorWithEnumCode(code(b"prop")), b"form");
    part(&Descriptor::descriptorWithTypeCode(code(name)), b"seld");
    match of {
        Some(of) => part(of, b"from"),
        None => part(&Descriptor::nullDescriptor(), b"from"),
    }
    property
        .coerceToDescriptorType(code(b"obj "))
        .ok_or_else(|| Error::Failed("macOS didn't take a property's name".into()))
}

/// Waits for the person to allow the microphone, the first time. Without this macOS gives an app that isn't allowed
/// silence, and no error.
pub fn allow_microphone() -> Result<(), Error> {
    // SAFETY: a name of the system's own, which never changes.
    let audio = unsafe { AVMediaTypeAudio }.ok_or(Error::MicrophoneUnavailable)?;
    // SAFETY: audio is one of the two kinds this takes.
    let status = unsafe { AVCaptureDevice::authorizationStatusForMediaType(audio) };
    allowed(status, |answered| {
        // SAFETY: as above, and the block can be called from any thread.
        unsafe { AVCaptureDevice::requestAccessForMediaType_completionHandler(audio, answered) }
    })
}

/// Whether the microphone is allowed, by what macOS says of it, or by what the person says once [ask] asks them.
fn allowed(
    status: AVAuthorizationStatus,
    ask: impl FnOnce(&DynBlock<dyn Fn(Bool)>),
) -> Result<(), Error> {
    let is_allowed = match status {
        AVAuthorizationStatus::Authorized => true,
        AVAuthorizationStatus::NotDetermined => {
            let (tell, told) = channel();
            let answered = RcBlock::new(move |allowed: Bool| {
                let _ = tell.send(allowed.as_bool());
            });
            ask(&answered);
            // macOS has one of its own. If it lets go of it with no answer, there won't be one.
            drop(answered);
            told.recv().unwrap_or(false)
        }
        _ => false,
    };
    if is_allowed {
        Ok(())
    } else {
        Err(Error::MicrophoneDenied)
    }
}

/// Against a player the tests make up, which answers in their own process: no app is asked anything, and macOS asks nobody
/// to allow it.
#[cfg(test)]
mod tests {
    use super::*;
    use async_io::block_on;
    use objc2::{ClassType, define_class, msg_send, sel};
    use objc2_foundation::{NSAppleEventManager, NSObject};
    use std::sync::{Mutex, MutexGuard, Once, PoisonError};

    const MUSIC: &Scripted = &PLAYERS[0];
    const SPOTIFY: &Scripted = &PLAYERS[1];
    /// An app nobody has.
    const NONE: &Scripted = &Scripted {
        id: "none",
        app: "Nothing",
        bundle: "invalid.crosstune.none",
        suite: code(b"hook"),
        url: None,
        length_in_ms: 1.0,
    };

    #[derive(Clone, Copy)]
    enum Value {
        Text(&'static str),
        Number(f64),
        State(&'static [u8; 4]),
        /// An answer with nothing in it.
        Nothing,
        /// The number of what went wrong.
        Wrong(i32),
    }

    /// A made-up player: what it says, by what it's asked, and what it was told to do.
    #[derive(Default)]
    struct Player {
        says: Vec<(&'static str, Value)>,
        told: Vec<String>,
    }

    static PLAYER: Mutex<Option<Player>> = Mutex::new(None);

    define_class!(
        // SAFETY: NSObject asks nothing of a class made from it, and this one keeps nothing.
        #[unsafe(super(NSObject))]
        #[name = "CrosstuneTestPlayer"]
        struct Answers;

        impl Answers {
            // SAFETY: these are what the event manager gives a handler.
            #[unsafe(method(hear:answer:))]
            fn hear(&self, event: &Descriptor, answer: &Descriptor) {
                let what = heard(event);
                let mut player = lock();
                let Some(player) = player.as_mut() else {
                    return;
                };
                let known = player.says.iter().find(|(asked, _)| *asked == what);
                let value = match known.map(|(_, value)| *value) {
                    Some(Value::Text(text)) => {
                        Descriptor::descriptorWithString(&NSString::from_str(text))
                    }
                    Some(Value::Number(number)) => Descriptor::descriptorWithDouble(number),
                    Some(Value::State(state)) => Descriptor::descriptorWithEnumCode(code(state)),
                    Some(Value::Nothing) => return,
                    Some(Value::Wrong(number)) => return wrong(answer, number),
                    // There's no such thing.
                    None if what.starts_with("get ") => return wrong(answer, -1728),
                    None => return player.told.push(what),
                };
                answer.setParamDescriptor_forKeyword(&value, code(b"----"));
            }
        }
    );

    fn wrong(answer: &Descriptor, number: i32) {
        let number = Descriptor::descriptorWithInt32(number);
        answer.setParamDescriptor_forKeyword(&number, code(b"errn"));
    }

    fn letters(code: u32) -> String {
        String::from_utf8_lossy(&code.to_be_bytes()).into_owned()
    }

    /// An event in words, such as "get pnam of pTrk" or "hook PlPs".
    fn heard(event: &Descriptor) -> String {
        let (class, id) = (letters(event.eventClass()), letters(event.eventID()));
        let of = |key: &[u8; 4]| event.paramDescriptorForKeyword(code(key));
        let what = of(b"----").map(|what| named(&what)).unwrap_or_default();
        match (class.as_str(), id.as_str()) {
            ("core", "getd") => format!("get {what}"),
            ("core", "setd") => {
                let to = of(b"data").map(|to| to.doubleValue());
                format!("set {what} to {}", to.unwrap_or(f64::NAN))
            }
            _ => format!("{class} {id}"),
        }
    }

    /// The property [what] is, and of what.
    fn named(what: &Descriptor) -> String {
        let Some(parts) = what.coerceToDescriptorType(code(b"reco")) else {
            return format!("no property: {what:?}");
        };
        let part = |key: &[u8; 4]| parts.descriptorForKeyword(code(key));
        let kind = |key| part(key).map(|part| letters(part.typeCodeValue()));
        let name = kind(b"seld").unwrap_or_default();
        if kind(b"want").as_deref() != Some("prop") {
            return format!("{name}, which isn't a property");
        }
        match part(b"from").filter(|from| from.descriptorType() == code(b"obj ")) {
            Some(from) => format!("{name} of {}", named(&from)),
            None => name,
        }
    }

    fn lock() -> MutexGuard<'static, Option<Player>> {
        PLAYER.lock().unwrap_or_else(PoisonError::into_inner)
    }

    /// One test at a time has the player.
    struct Turn(#[expect(dead_code, reason = "held until the test ends")] MutexGuard<'static, ()>);

    impl Turn {
        fn told(&self) -> Vec<String> {
            std::mem::take(&mut lock().as_mut().unwrap().told)
        }

        fn app(&self) -> Retained<Descriptor> {
            Descriptor::currentProcessDescriptor()
        }
    }

    fn player(says: &[(&'static str, Value)]) -> Turn {
        static TURN: Mutex<()> = Mutex::new(());
        static LISTENS: Once = Once::new();
        let turn = Turn(TURN.lock().unwrap_or_else(PoisonError::into_inner));
        LISTENS.call_once(|| {
            // SAFETY: a class made from NSObject is made by new.
            let answers: Retained<Answers> = unsafe { msg_send![Answers::class(), new] };
            let events = [
                (b"core", b"getd"),
                (b"core", b"setd"),
                (b"hook", b"PlPs"),
                (b"hook", b"Next"),
                (b"hook", b"Prev"),
                (b"spfy", b"PlPs"),
            ];
            for (class, id) in events {
                // SAFETY: the method above takes what this gives, and its object is never let go of.
                unsafe {
                    NSAppleEventManager::sharedAppleEventManager()
                        .setEventHandler_andSelector_forEventClass_andEventID(
                            &answers,
                            sel!(hear:answer:),
                            code(class),
                            code(id),
                        );
                }
            }
            std::mem::forget(answers);
            // Of the first two events a process sends, macOS can lose one when they go at once: it says that one timed out, right
            // away. In the app that's one look, and there's another a second later. Here nothing is asked again.
            let app = Descriptor::currentProcessDescriptor();
            send(&event(&app, MUSIC.suite, b"PlPs"), PATIENCE).unwrap();
        });
        *lock() = Some(Player {
            says: says.to_vec(),
            ..Player::default()
        });
        turn
    }

    #[test]
    fn the_microphone_is_asked_for_once_and_opens_only_when_allowed() {
        let not_asked =
            |status| allowed(status, |_| panic!("the person already said, or can't say"));
        assert_eq!(not_asked(AVAuthorizationStatus::Authorized), Ok(()));
        let denied = Err(Error::MicrophoneDenied);
        assert_eq!(not_asked(AVAuthorizationStatus::Denied), denied);
        assert_eq!(not_asked(AVAuthorizationStatus::Restricted), denied);
        let asked = |answer: Option<bool>| {
            allowed(AVAuthorizationStatus::NotDetermined, |tell| {
                if let Some(answer) = answer {
                    tell.call((Bool::new(answer),));
                }
            })
        };
        assert_eq!(asked(Some(true)), Ok(()));
        assert_eq!(asked(Some(false)), denied);
        assert_eq!(asked(None), denied);
    }

    const SONG: [(&str, Value); 7] = [
        ("get pPlS", Value::State(b"kPSP")),
        ("get pnam of pTrk", Value::Text("Söng")),
        ("get pArt of pTrk", Value::Text("Artist")),
        ("get pAlb of pTrk", Value::Text("Album")),
        ("get spur of pTrk", Value::Text("spotify:track:1")),
        ("get pDur of pTrk", Value::Number(200.5)),
        ("get pPos", Value::Number(12.25)),
    ];

    #[test]
    fn reads_what_a_player_says() {
        let turn = player(&SONG);
        let told = ask(&turn.app(), MUSIC).unwrap();
        assert_eq!(told.state, code(b"kPSP"));
        assert_eq!(
            [&told.title, &told.artist, &told.album],
            ["Söng", "Artist", "Album"]
        );
        assert_eq!((told.length, told.position), (Some(200.5), Some(12.25)));
        // Only Spotify has a link for its tracks.
        assert_eq!(told.url, None);
        let told = ask(&turn.app(), SPOTIFY).unwrap();
        assert_eq!(told.url.as_deref(), Some("spotify:track:1"));
        assert_eq!(turn.told(), Vec::<String>::new());
    }

    #[test]
    fn a_player_can_say_less() {
        // Stopped, it isn't asked of a song.
        let station: &[_] = &[
            ("get pPlS", Value::State(b"kPSP")),
            ("get pnam of pTrk", Value::Text("Radio")),
            ("get spur of pTrk", Value::Text("")),
        ];
        for (says, state, title) in [(&SONG[1..], b"kPSS", ""), (station, b"kPSP", "Radio")] {
            let stopped = [("get pPlS", Value::State(state))];
            let turn = player(&[&stopped, says].concat());
            let told = ask(&turn.app(), SPOTIFY).unwrap();
            assert_eq!((told.state, told.title.as_str()), (code(state), title));
            assert!(told.artist.is_empty() && told.album.is_empty());
            assert_eq!((told.url, told.length, told.position), (None, None, None));
        }
    }

    /// It's taken to go on as it was, and not to have stopped.
    #[test]
    fn a_name_that_cant_be_had_now_is_no_stopped_player() {
        let turn = player(&SONG[..1]);
        assert_eq!(
            ask(&turn.app(), MUSIC).unwrap_err(),
            Error::Failed("the player said no (-1728)".into())
        );
    }

    #[test]
    fn a_player_that_doesnt_say_how_it_is_is_an_error() {
        for (says, why) in [
            (Value::Wrong(-1743), Error::MusicDenied),
            (
                Value::Wrong(-1728),
                Error::Failed("the player said no (-1728)".into()),
            ),
            (
                Value::Nothing,
                Error::Failed("the player said nothing".into()),
            ),
        ] {
            let turn = player(&[("get pPlS", says)]);
            assert_eq!(ask(&turn.app(), MUSIC).unwrap_err(), why);
        }
    }

    #[test]
    fn presses_the_players_buttons() {
        let turn = player(&[]);
        for (action, told) in [
            (Action::Toggle, "hook PlPs"),
            (Action::Next, "hook Next"),
            (Action::Previous, "hook Prev"),
            (Action::Seek(60_500), "set pPos to 60.5"),
        ] {
            assert_eq!(press(&turn.app(), MUSIC, action), Ok(()));
            assert_eq!(turn.told(), [told]);
        }
        // Nobody's answer is taken for another's.
        let number = || event(&turn.app(), MUSIC.suite, b"Next").returnID();
        assert_ne!(number(), number());
        // Each has its own.
        assert_eq!(press(&turn.app(), SPOTIFY, Action::Toggle), Ok(()));
        assert_eq!(turn.told(), ["spfy PlPs"]);
        let turn = {
            drop(turn);
            player(&[("hook Next", Value::Wrong(-1743))])
        };
        let denied = press(&turn.app(), MUSIC, Action::Next);
        assert_eq!(denied, Err(Error::MusicDenied));
    }

    /// Players that get all the time a computer busy with other tests needs.
    fn patient(find: Find) -> Players {
        Players {
            find,
            patience: Duration::from_secs(20),
            ..Players::default()
        }
    }

    #[test]
    fn asks_and_presses_the_players_that_run() {
        let turn = player(&SONG);
        // Both are the tests' own.
        let players = patient(|_| Some(Descriptor::currentProcessDescriptor()));
        for _ in 0..2 {
            let sessions = block_on(players.sessions()).unwrap();
            let told: Vec<_> = sessions
                .iter()
                .map(|session| (session.id.as_str(), session.title.as_str(), session.playing))
                .collect();
            assert_eq!(
                told,
                [("apple-music", "Söng", true), ("spotify", "Söng", true)]
            );
            // Asked, a player can be asked again.
            assert!(
                players
                    .busy
                    .iter()
                    .all(|busy| !busy.load(Ordering::Acquire))
            );
        }
        let music = Session {
            id: "apple-music".into(),
            ..Session::default()
        };
        assert_eq!(block_on(players.control(&music, Action::Next)), Ok(()));
        assert_eq!(turn.told(), ["hook Next"]);
    }

    #[test]
    fn a_place_is_one_in_the_song_it_was_picked_in() {
        let turn = player(&SONG);
        let players = patient(|_| Some(Descriptor::currentProcessDescriptor()));
        let sessions = block_on(players.sessions()).unwrap();
        let seek = |session: &Session| block_on(players.control(session, Action::Seek(60_500)));
        // One that's asked what it plays meanwhile is moved all the same.
        for busy in &players.busy {
            busy.store(true, Ordering::Release);
        }
        // Until then it's taken to go on as it was.
        let still = block_on(players.sessions()).unwrap();
        assert_eq!(still.len(), sessions.len());
        let mut both = still.iter().zip(&sessions);
        assert!(both.all(|(now, before)| now.is_still(before)));
        for session in &sessions {
            assert_eq!(seek(session), Ok(()));
            assert_eq!(turn.told(), ["set pPos to 60.5"]);
        }
        let another = |app: &str| Err(Error::Failed(format!("{app} is at another song")));
        let before = [
            Session {
                title: "Song before".into(),
                ..sessions[0].clone()
            },
            // Of the same name, but another track.
            Session {
                url: Some("spotify:track:2".into()),
                ..sessions[1].clone()
            },
        ];
        for before in &before {
            assert_eq!(seek(before), another(&before.app));
        }
        drop(turn);
        let turn = player(&[("get pPlS", Value::State(b"kPSS"))]);
        assert_eq!(seek(&sessions[0]), another(&sessions[0].app));
        assert_eq!(turn.told(), Vec::<String>::new());
    }

    #[test]
    fn a_player_that_isnt_running_is_left_alone() {
        assert!(running(NONE).is_none());
        let players = patient(|_| None);
        assert_eq!(block_on(players.sessions()), Ok(Vec::new()));
        let music = Session {
            id: "apple-music".into(),
            ..Session::default()
        };
        assert_eq!(
            block_on(players.control(&music, Action::Toggle)),
            Err(Error::Failed("Apple Music isn't running".into()))
        );
        // One that ends between the two. No process has this number.
        let ended = Descriptor::descriptorWithProcessIdentifier(i32::MAX);
        assert!(matches!(ask(&ended, MUSIC), Err(Error::Failed(_))));
        let nobody = Session {
            id: "nobody".into(),
            ..Session::default()
        };
        assert_eq!(
            block_on(Players::default().control(&nobody, Action::Next)),
            Err(Error::Failed("nobody isn't a player".into()))
        );
    }

    #[test]
    fn finds_an_app_by_its_process() {
        // Every Mac someone is signed in to runs it. It's asked nothing.
        let finder = Scripted {
            bundle: "com.apple.finder",
            ..PLAYERS[0]
        };
        let app = running(&finder).unwrap();
        assert_eq!(app.descriptorType(), code(b"kpid"));
    }

    #[test]
    fn a_busy_player_isnt_asked_again() {
        let players = Players::default();
        for busy in &players.busy {
            busy.store(true, Ordering::Release);
        }
        assert_eq!(block_on(players.sessions()), Ok(Vec::new()));
        assert!(players.busy.iter().all(|busy| busy.load(Ordering::Acquire)));
    }
}
