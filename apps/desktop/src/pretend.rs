//! What tests put in place of the web and of the computer.

use crate::computer::Computer;
use crosstune_core::kept::Shelf;
use crosstune_core::web_access::{Answer, Outside, Request, Trouble, Waiting};
use crosstune_device::{Action, Error, Session};
use gpui_kit::BackgroundExecutor;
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
    answers: Vec<(String, String)>,
    offline: Mutex<bool>,
    /// Whose clock it waits by.
    clock: BackgroundExecutor,
}

impl Pretend {
    pub fn answering(clock: BackgroundExecutor, answers: &[(&str, &str)]) -> Self {
        let answers = answers.iter().map(|(at, answer)| (at.to_string(), answer.to_string())).collect();
        Self { answers, offline: Mutex::default(), clock }
    }

    pub fn go_offline(&self, offline: bool) {
        *lock(&self.offline) = offline;
    }
}

impl Outside for Pretend {
    fn send(&self, request: Request) -> Waiting<'_, Result<Answer, Trouble>> {
        let found = self.answers.iter().find(|(at, _)| request.url.contains(at));
        let (status, body) = found.map_or((404, String::new()), |(_, answer)| (200, answer.clone()));
        let answer = Answer { status, url: request.url, headers: Vec::new(), body };
        let is_offline = *lock(&self.offline);
        Box::pin(std::future::ready(if is_offline { Err(Trouble::Network) } else { Ok(answer) }))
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
        Self(std::env::temp_dir().join(format!("crosstune-{name}-{}", std::process::id())))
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
    pub pressed: Mutex<Vec<(String, Action)>>,
    /// What the microphone hears, or why it can't.
    pub sound: Mutex<Option<Result<Vec<i16>, Error>>>,
}

impl Desk {
    pub fn plays(&self, sessions: Vec<Session>) {
        *lock(&self.sessions) = sessions;
    }

    /// Lets what plays play on.
    pub fn plays_on(&self, span: Duration) {
        for session in lock(&self.sessions).iter_mut().filter(|session| session.playing) {
            session.position_ms = session.position_ms.map(|position| position + span.as_millis() as u64);
        }
    }

    pub fn hears(&self, sound: Result<Vec<i16>, Error>) {
        *lock(&self.sound) = Some(sound);
    }

    pub fn pressed(&self) -> Vec<Action> {
        lock(&self.pressed).iter().map(|(_, action)| *action).collect()
    }
}

impl Computer for Desk {
    fn sessions(&self) -> Waiting<'_, Result<Vec<Session>, Error>> {
        Box::pin(std::future::ready(Ok(lock(&self.sessions).clone())))
    }

    fn control<'a>(&'a self, id: &'a str, action: Action) -> Waiting<'a, Result<(), Error>> {
        lock(&self.pressed).push((id.to_string(), action));
        Box::pin(std::future::ready(Ok(())))
    }

    /// Until told what it hears, it listens on.
    fn listen(&self, _: crate::computer::SoFar) -> Waiting<'_, Result<Vec<i16>, Error>> {
        match lock(&self.sound).take() {
            Some(sound) => Box::pin(std::future::ready(sound)),
            None => Box::pin(std::future::pending()),
        }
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
