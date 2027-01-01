//! What tests put in place of the web and of the computer.

use crate::computer::Computer;
use crosstune_core::kept::Shelf;
use crosstune_core::shazam::STEP;
use crosstune_core::web_access::{Answer, Outside, Request, Trouble, Waiting};
use crosstune_device::{Action, Error, Session};
use gpui_kit::BackgroundExecutor;
use smol::channel::Receiver;
use std::fs;
use std::path::{Path, PathBuf};
use std::sync::{Mutex, MutexGuard, PoisonError};
use std::time::Duration;

/// Waits for what needs no one else.
pub fn wait<T>(future: impl Future<Output = T>) -> T {
    smol::block_on(future)
}

fn lock<T>(of: &Mutex<T>) -> MutexGuard<'_, T> {
    of.lock().unwrap_or_else(PoisonError::into_inner)
}

/// A web that gives the first answer whose address is in what's asked, and has nothing else.
pub struct Pretend {
    /// Each with its status.
    answers: Mutex<Vec<(String, u16, String)>>,
    /// Those given a single time, before any of the others.
    once: Mutex<Vec<(String, String)>>,
    offline: Mutex<bool>,
    /// How many milliseconds each answer takes.
    pace: Mutex<u64>,
    /// What it was asked for.
    asked: Mutex<Vec<String>>,
    /// Whose clock it waits by.
    clock: BackgroundExecutor,
}

impl Pretend {
    pub fn answering(clock: BackgroundExecutor, answers: &[(&str, &str)]) -> Self {
        let answers = answers.iter().map(|(at, answer)| (at.to_string(), 200, answer.to_string())).collect();
        Self {
            answers: Mutex::new(answers),
            once: Mutex::default(),
            offline: Mutex::default(),
            pace: Mutex::default(),
            asked: Mutex::default(),
            clock,
        }
    }

    /// Answers this from now on, whatever it did before.
    pub fn answer(&self, at: &str, status: u16, body: &str) {
        lock(&self.answers).insert(0, (at.to_string(), status, body.to_string()));
    }

    /// Answers this the first time it's asked, and then what it did before.
    pub fn answer_once(&self, at: &str, body: &str) {
        lock(&self.once).push((at.to_string(), body.to_string()));
    }

    /// How often it was asked for an address with this in it.
    pub fn asked_for(&self, at: &str) -> usize {
        lock(&self.asked).iter().filter(|url| url.contains(at)).count()
    }

    pub fn go_offline(&self, offline: bool) {
        *lock(&self.offline) = offline;
    }

    /// Takes so long to answer from now on.
    pub fn slow_down(&self, ms: u64) {
        *lock(&self.pace) = ms;
    }
}

impl Outside for Pretend {
    fn send(&self, request: Request) -> Waiting<'_, Result<Answer, Trouble>> {
        lock(&self.asked).push(request.url.clone());
        let answers = lock(&self.answers);
        let found = answers.iter().find(|(at, ..)| request.url.contains(at));
        let (status, body) = found.map_or((404, String::new()), |(_, status, answer)| (*status, answer.clone()));
        let mut once = lock(&self.once);
        let at = once.iter().position(|(at, _)| request.url.contains(at));
        let (status, body) = at.map_or((status, body), |at| (200, once.remove(at).1));
        let answer = Answer { status, url: request.url, headers: Vec::new(), body };
        let answer = if *lock(&self.offline) { Err(Trouble::Network) } else { Ok(answer) };
        let ms = *lock(&self.pace);
        Box::pin(async move {
            if ms > 0 {
                self.sleep(ms).await;
            }
            answer
        })
    }

    fn sleep(&self, ms: u64) -> Waiting<'_, ()> {
        Box::pin(self.clock.timer(Duration::from_millis(ms)))
    }

    fn now_ms(&self) -> u64 {
        1_800_000_000_000
    }

    fn nonce(&self) -> String {
        "0".repeat(32)
    }
}

/// A folder that lasts as long as a test.
pub struct Folder(PathBuf);

impl Folder {
    pub fn new(name: &str) -> Self {
        let path = std::env::temp_dir().join(format!("crosstune-{name}-{}", std::process::id()));
        // One that was stopped can have left its own there.
        let _ = fs::remove_dir_all(&path);
        Self(path)
    }

    pub fn path(&self) -> &Path {
        &self.0
    }
}

impl Drop for Folder {
    fn drop(&mut self) {
        let _ = fs::remove_dir_all(&self.0);
    }
}

/// A computer whose players and microphone do as told.
#[derive(Default)]
pub struct Desk {
    pub sessions: Mutex<Vec<Session>>,
    /// Whether the person said no to asking the players.
    pub is_refused: Mutex<bool>,
    /// How many looks are still to fail.
    pub fails: Mutex<usize>,
    pub pressed: Mutex<Vec<(String, Action)>>,
    /// What the microphone hears, or why it can't.
    pub sound: Mutex<Option<Result<Vec<i16>, Error>>>,
    /// What it has heard so far, while it still listens.
    pub so_far: Mutex<Vec<i16>>,
    /// What it waits for before that's all it hears.
    pub waits: Mutex<Option<Receiver<()>>>,
    /// Whether the player does nothing it's asked.
    pub is_stuck: Mutex<bool>,
    /// How often it was asked what plays.
    pub looks: Mutex<usize>,
    /// What the next look waits for before it says how it was when it was asked.
    pub slow_look: Mutex<Option<Receiver<()>>>,
}

impl Desk {
    pub fn plays(&self, sessions: Vec<Session>) {
        *lock(&self.sessions) = sessions;
    }

    pub fn refuses(&self, is_refused: bool) {
        *lock(&self.is_refused) = is_refused;
    }

    /// Has the next looks fail, as on a computer that's too busy to answer.
    pub fn fails(&self, looks: usize) {
        *lock(&self.fails) = looks;
    }

    /// Lets what plays play on.
    pub fn plays_on(&self, span: Duration) {
        for session in lock(&self.sessions).iter_mut().filter(|session| session.playing) {
            session.position_ms = session.position_ms.map(|position| position + span.as_millis() as u64);
        }
    }

    /// Has the next look say how it is now, once `waits` says.
    pub fn looks_slowly(&self, waits: Receiver<()>) {
        *lock(&self.slow_look) = Some(waits);
    }

    pub fn hears(&self, sound: Result<Vec<i16>, Error>) {
        *lock(&self.sound) = Some(sound);
    }

    /// Hears it once `waits` says.
    pub fn hears_after(&self, waits: Receiver<()>, sound: Vec<i16>) {
        *lock(&self.waits) = Some(waits);
        self.hears(Ok(sound));
    }

    pub fn hears_so_far(&self, sound: Vec<i16>) {
        *lock(&self.so_far) = sound;
    }

    pub fn gets_stuck(&self) {
        *lock(&self.is_stuck) = true;
    }

    pub fn looks(&self) -> usize {
        *lock(&self.looks)
    }

    pub fn pressed(&self) -> Vec<Action> {
        lock(&self.pressed).iter().map(|(_, action)| *action).collect()
    }
}

impl Computer for Desk {
    fn sessions(&self) -> Waiting<'_, Result<Vec<Session>, Error>> {
        *lock(&self.looks) += 1;
        let mut fails = lock(&self.fails);
        let sessions = if *lock(&self.is_refused) {
            Err(Error::MusicDenied)
        } else if *fails > 0 {
            *fails -= 1;
            Err(Error::Failed("it took too long".to_string()))
        } else {
            Ok(lock(&self.sessions).clone())
        };
        let waits = lock(&self.slow_look).take();
        Box::pin(async move {
            if let Some(waits) = waits {
                let _ = waits.recv().await;
            }
            sessions
        })
    }

    fn control<'a>(&'a self, session: &'a Session, action: Action) -> Waiting<'a, Result<(), Error>> {
        if *lock(&self.is_refused) {
            return Box::pin(std::future::ready(Err(Error::MusicDenied)));
        }
        let is_there = lock(&self.sessions).iter().any(|now| now.is_still(session));
        if matches!(action, Action::Seek(_)) && !is_there {
            return Box::pin(std::future::ready(Err(Error::Failed("it's at another song".to_string()))));
        }
        lock(&self.pressed).push((session.id.clone(), action));
        Box::pin(std::future::ready(if *lock(&self.is_stuck) { Err(Error::Failed("it's gone".to_string())) } else { Ok(()) }))
    }

    /// Until told what it hears, it listens on.
    fn listen(&self, mut tell: crate::computer::SoFar) -> Waiting<'_, Result<Vec<i16>, Error>> {
        let (so_far, sound) = (std::mem::take(&mut *lock(&self.so_far)), lock(&self.sound).take());
        let waits = lock(&self.waits).take();
        Box::pin(async move {
            if let Some(waits) = waits {
                let _ = waits.recv().await;
            }
            // A step of it at a time, as it's heard.
            for heard in (STEP..=so_far.len()).step_by(STEP) {
                tell(so_far[..heard].to_vec());
            }
            match sound {
                Some(sound) => sound,
                None => {
                    drop(tell);
                    std::future::pending().await
                }
            }
        })
    }
}

/// A shelf that lasts as long as a test.
#[derive(Default)]
pub struct Paper(Mutex<Option<String>>);

impl Shelf for Paper {
    fn read(&self) -> Option<String> {
        lock(&self.0).clone()
    }

    fn write(&self, text: &str) {
        *lock(&self.0) = Some(text.to_string());
    }
}
