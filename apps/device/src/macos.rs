//! Asks Apple Music and Spotify, by Apple events. What they say is read in scripted.rs.
//!
//! macOS asks the person once for each of the two whether this app may. MediaRemote, which knows every player, is
//! Apple's own, and closed to other apps since macOS 15.4.

use crate::scripted::{self, PLAYERS, Scripted, Told, code};
use crate::wait::{BUTTON_PATIENCE, PATIENCE, apart, within};
use crate::{Action, Error, Session};
use block2::RcBlock;
use futures_util::future::join_all;
use objc2::rc::{Retained, autoreleasepool};
use objc2::runtime::Bool;
use objc2_app_kit::NSRunningApplication;
use objc2_av_foundation::{AVAuthorizationStatus, AVCaptureDevice, AVMediaTypeAudio};
use objc2_foundation::{NSAppleEventDescriptor as Descriptor, NSAppleEventSendOptions, NSString};
use std::sync::Arc;
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::mpsc::channel;
use std::time::Duration;

/// Let Apple events number the answers themselves (kAutoGenerateReturnID), and be of no transaction (kAnyTransactionID).
const ANY_RETURN: i16 = -1;
const NO_TRANSACTION: i32 = 0;

/// The players on this computer that can be asked.
#[derive(Default)]
pub struct Players {
    /// Whether each is still busy with the question before, such as while the person is asked to allow it.
    busy: [Arc<AtomicBool>; PLAYERS.len()],
}

impl Players {
    /// What Apple Music and Spotify say they play, none when neither runs. [Error::MusicDenied] when the person said no.
    /// Made to be asked once a second: it takes a few milliseconds, and never more than a third of a second.
    pub async fn sessions(&self) -> Result<Vec<Session>, Error> {
        let answers = join_all(
            PLAYERS
                .iter()
                .zip(&self.busy)
                .map(|(player, busy)| async move {
                    // Each waits on a thread of its own, so one that hangs holds back nothing but itself.
                    if busy.swap(true, Ordering::AcqRel) {
                        return Ok(None);
                    }
                    let busy = Free(Arc::clone(busy));
                    within(
                        PATIENCE,
                        apart("players", move || {
                            let _busy = busy;
                            autoreleasepool(|_| read(player))
                        }),
                    )
                    .await??
                }),
        )
        .await;
        scripted::sessions(answers)
    }

    /// Presses a button of the player [id].
    pub async fn control(&self, id: &str, action: Action) -> Result<(), Error> {
        let Some(player) = PLAYERS.iter().find(|player| player.id == id) else {
            return Err(Error::Failed(format!("{id} isn't a player")));
        };
        within(
            BUTTON_PATIENCE,
            apart("players", move || {
                autoreleasepool(|_| press(player, action))
            }),
        )
        .await??
    }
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

fn read(player: &Scripted) -> Result<Option<Session>, Error> {
    let Some(app) = running(player) else {
        return Ok(None);
    };
    ask(&app, player).map(|told| scripted::session(player, told))
}

fn ask(app: &Descriptor, player: &Scripted) -> Result<Told, Error> {
    let state = get(app, property(None, b"pPlS")?)?.enumCodeValue();
    let track = property(None, b"pTrk")?;
    // Stopped, it has no track to ask about, and a station doesn't have all of it.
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
        title: text(b"pnam").unwrap_or_default(),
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

fn press(player: &Scripted, action: Action) -> Result<(), Error> {
    let app =
        running(player).ok_or_else(|| Error::Failed(format!("{} isn't running", player.app)))?;
    let event = match action {
        Action::Toggle => event(&app, player.suite, b"PlPs"),
        Action::Next => event(&app, player.suite, b"Next"),
        Action::Previous => event(&app, player.suite, b"Prev"),
        Action::Seek(position_ms) => {
            let event = event(&app, code(b"core"), b"setd");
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
    let answer = send(&event, PATIENCE)?;
    // The app itself says what went wrong in its answer, such as that there's no track.
    if let Some(number) = answer
        .paramDescriptorForKeyword(code(b"errn"))
        .map(|error| error.int32Value())
        .filter(|number| *number != 0)
    {
        return Err(scripted::why(number as isize, "the player said no"));
    }
    answer
        .paramDescriptorForKeyword(code(b"----"))
        .ok_or_else(|| Error::Failed("the player said nothing".into()))
}

fn send(event: &Descriptor, patience: Duration) -> Result<Retained<Descriptor>, Error> {
    event
        .sendEventWithOptions_timeout_error(
            NSAppleEventSendOptions::DefaultOptions,
            patience.as_secs_f64(),
        )
        .map_err(|error| scripted::why(error.code(), &error.localizedDescription().to_string()))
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
    let allowed = match unsafe { AVCaptureDevice::authorizationStatusForMediaType(audio) } {
        AVAuthorizationStatus::Authorized => true,
        AVAuthorizationStatus::NotDetermined => {
            let (tell, told) = channel();
            let answered = RcBlock::new(move |allowed: Bool| {
                let _ = tell.send(allowed.as_bool());
            });
            // SAFETY: as above, and the block can be called from any thread.
            unsafe {
                AVCaptureDevice::requestAccessForMediaType_completionHandler(audio, &answered)
            };
            told.recv().unwrap_or(false)
        }
        _ => false,
    };
    if allowed {
        Ok(())
    } else {
        Err(Error::MicrophoneDenied)
    }
}
