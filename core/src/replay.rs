//! Plays back what the web said in the Android app's own tests, `tests/answers/*.jsonl.gz`: what was asked, each answer and
//! what came of it. Time passes only when nothing else can happen, so a timeout ends a lookup the same way each run.

use crate::Song;
use crate::json::Json;
use crate::links::{Frontend, Link};
use crate::services::{ItemType, Service};
use crate::web_access::{Answer, Outside, Request, Trouble, Waiting};
use flate2::read::GzDecoder;
use futures_util::FutureExt;
use serde_json::{Value, json};
use std::collections::{HashMap, VecDeque};
use std::fs::File;
use std::io::{BufRead, BufReader};
use std::pin::pin;
use std::sync::atomic::{AtomicBool, AtomicU64, Ordering};
use std::sync::{Arc, Mutex, MutexGuard, PoisonError};
use std::task::{Context, Poll, Wake, Waker};

fn locked<T>(kept: &Mutex<T>) -> MutexGuard<'_, T> {
    kept.lock().unwrap_or_else(PoisonError::into_inner)
}

/// The scenes in a file.
pub(crate) fn scenes(name: &str) -> std::io::Result<Vec<Value>> {
    let file = File::open(format!("{}/tests/answers/{name}.jsonl.gz", env!("CARGO_MANIFEST_DIR")))?;
    let lines = BufReader::new(GzDecoder::new(file)).lines();
    let scenes: Vec<Value> = lines.map(|line| Ok::<_, std::io::Error>(serde_json::from_str(&line?)?)).collect::<Result<_, _>>()?;
    Ok(scenes.into_iter().flat_map(played).collect())
}

/// A scene each way it's played, or as it is with none. A play says which answers, by their place in `web` or `told`, are
/// otherwise in it, as `{"web": {"2": {"after_ms": 700}}}` for a slow one, and how long it took is part of what came of it.
fn played(scene: Value) -> Vec<Value> {
    let Some(plays) = scene["plays"].as_array() else { return vec![scene] };
    let change = |play: &Value| {
        let mut scene = scene.clone();
        for list in ["web", "told"] {
            let changes = play[list].as_object().into_iter().flatten();
            changes.for_each(|(at, changes)| at.parse::<usize>().map_or((), |at| merge(&mut scene[list][at], changes)));
        }
        merge(&mut scene["given"], &play["given"]);
        scene["said"] = play["said"].clone();
        scene["is_timed"] = true.into();
        scene
    };
    plays.iter().map(change).collect()
}

fn merge(object: &mut Value, changes: &Value) {
    for (key, value) in changes.as_object().into_iter().flatten() {
        object[key] = value.clone();
    }
}

type Said = Result<Answer, Trouble>;
/// What a test's web says, and after how many milliseconds; none when it never says anything.
type Answers = Box<dyn Fn(&Request) -> Option<(u64, Said)> + Send + Sync>;

/// The web as one scene, or one test, has it.
#[derive(Default)]
pub(crate) struct Replay {
    web: Mutex<HashMap<String, VecDeque<Value>>>,
    /// Answers for a test, rather than a scene's.
    answers: Option<Answers>,
    /// What was asked for a test, and when.
    asked: Mutex<Vec<(u64, Request)>>,
    now: AtomicU64,
    /// From when the time of day is set, and to what.
    set_clock: Mutex<Option<(u64, u64)>>,
    is_browser: AtomicBool,
    sleeping: Mutex<Vec<(u64, Waker)>>,
    /// What was asked that the app didn't ask.
    unheard: Mutex<Vec<String>>,
}

/// A request by its address and what it sends, whatever the order of that. Not how it's signed, which no two are alike in.
fn key(url: &str, body: Option<&str>) -> String {
    let (page, asked) = url.split_once('?').unwrap_or((url, ""));
    let asked: Vec<&str> = asked.split('&').filter(|asked| !asked.starts_with("oauth_")).collect();
    let url = format!("{page}?{}", asked.join("&"));
    let read = body.map(|body| serde_json::from_str::<Value>(body).map_or_else(|_| body.to_string(), |read| sorted(&read).to_string()));
    format!("{url} {}", read.unwrap_or_default())
}

fn sorted(value: &Value) -> Value {
    match value {
        Value::Object(object) => {
            let mut keys: Vec<&String> = object.keys().collect();
            keys.sort();
            keys.into_iter().map(|key| (key.clone(), sorted(&object[key]))).collect::<serde_json::Map<_, _>>().into()
        }
        Value::Array(list) => list.iter().map(sorted).collect(),
        _ => value.clone(),
    }
}

impl Replay {
    pub(crate) fn of(scene: &Value) -> Arc<Self> {
        let replay = Self { now: scene["given"]["now_ms"].as_u64().unwrap_or(0).into(), ..Self::default() };
        for heard in scene.objects("web") {
            let key = key(&heard.text("url"), heard["body"].as_str());
            locked(&replay.web).entry(key).or_default().push_back(heard.clone());
        }
        Arc::new(replay)
    }

    /// The web at a time since 1970, with each answer at once.
    pub(crate) fn answering(now: u64, answers: impl Fn(&Request) -> Said + Send + Sync + 'static) -> Arc<Self> {
        Self::answering_after(now, move |request| Some((0, answers(request))))
    }

    /// The web at a time since 1970, with each answer after so many milliseconds, or never.
    pub(crate) fn answering_after(now: u64, answers: impl Fn(&Request) -> Option<(u64, Said)> + Send + Sync + 'static) -> Arc<Self> {
        Arc::new(Self { now: now.into(), answers: Some(Box::new(answers)), ..Self::default() })
    }

    /// A web that never answers.
    pub(crate) fn silent() -> Arc<Self> {
        Self::answering_after(0, |_| None)
    }

    /// Asks as a browser does from now on.
    pub(crate) fn be_a_browser(&self) {
        self.is_browser.store(true, Ordering::Release);
    }

    /// Someone sets the computer's clock to another time once it's `at`.
    pub(crate) fn set_clock(&self, at: u64, to: u64) {
        *locked(&self.set_clock) = Some((at, to));
    }

    /// What was asked since the last time this was, and when.
    pub(crate) fn asked(&self) -> Vec<(u64, Request)> {
        std::mem::take(&mut locked(&self.asked))
    }

    pub(crate) fn unheard(&self) -> Vec<String> {
        locked(&self.unheard).clone()
    }

    /// Keeps a question the app didn't ask.
    pub(crate) fn was_not_asked(&self, question: String) {
        locked(&self.unheard).push(question);
    }

    /// An answer that takes so long to come, or never does.
    pub(crate) fn after<'a, T: Send + 'a>(&'a self, ms: u64, is_never: bool, answer: T) -> Waiting<'a, T> {
        match ms {
            _ if is_never => Box::pin(std::future::pending()),
            0 => Box::pin(std::future::ready(answer)),
            ms => Box::pin(self.sleep(ms).map(|()| answer)),
        }
    }

    /// Runs a lookup to its end.
    pub(crate) fn run<T>(&self, lookup: impl Future<Output = T>) -> T {
        struct Woken(AtomicBool);
        impl Wake for Woken {
            fn wake(self: Arc<Self>) {
                self.0.store(true, Ordering::Release);
            }
        }
        let woken = Arc::new(Woken(AtomicBool::new(false)));
        let waker = Waker::from(woken.clone());
        let mut lookup = pin!(lookup);
        loop {
            if let Poll::Ready(answer) = lookup.as_mut().poll(&mut Context::from_waker(&waker)) {
                return answer;
            }
            if woken.0.swap(false, Ordering::AcqRel) {
                continue;
            }
            // Nothing else can happen now, so the next to wake does.
            let mut sleeping = locked(&self.sleeping);
            let next = sleeping.iter().map(|(at, _)| *at).min();
            assert!(next.is_some(), "a lookup waits for nothing");
            self.now.store(next.unwrap_or_default(), Ordering::Release);
            let (awake, asleep) = std::mem::take(&mut *sleeping).into_iter().partition(|(at, _)| Some(*at) == next);
            *sleeping = asleep;
            drop(sleeping);
            Vec::into_iter(awake).for_each(|(_, waker)| waker.wake());
        }
    }
}

impl Outside for Replay {
    fn send(&self, request: Request) -> Waiting<'_, Result<Answer, Trouble>> {
        if let Some(answers) = &self.answers {
            let answer = answers(&request);
            locked(&self.asked).push((self.steady_ms(), request));
            return answer.map_or_else(|| Box::pin(std::future::pending()) as Waiting<'_, _>, |(ms, said)| self.after(ms, false, said));
        }
        let key = key(&request.url, request.json.as_deref().or(request.form.as_deref()));
        let mut web = locked(&self.web);
        // The last answer stays, for a question asked again.
        let heard = web.get_mut(&key).and_then(|heard| if heard.len() > 1 { heard.pop_front() } else { heard.front().cloned() });
        drop(web);
        let (after, is_never) = heard.as_ref().map_or((0, false), late);
        let answer = match heard {
            Some(heard) if heard["status"].is_u64() => Ok(Answer {
                status: heard.whole("status").and_then(|status| u16::try_from(status).ok()).unwrap_or_default(),
                url: heard["landed"].as_str().map_or(request.url, str::to_string),
                headers: heard["location"].as_str().map(|to| ("location".to_string(), to.to_string())).into_iter().collect(),
                body: heard.text("body_back"),
            }),
            Some(_) => Err(Trouble::Network),
            None => {
                self.was_not_asked(key);
                Err(Trouble::Network)
            }
        };
        self.after(after, is_never, answer)
    }

    fn sleep(&self, ms: u64) -> Waiting<'_, ()> {
        let until = self.steady_ms() + ms;
        Box::pin(std::future::poll_fn(move |context| {
            if self.steady_ms() >= until {
                return Poll::Ready(());
            }
            locked(&self.sleeping).push((until, context.waker().clone()));
            Poll::Pending
        }))
    }

    fn now_ms(&self) -> u64 {
        let now = self.steady_ms();
        locked(&self.set_clock).filter(|(at, _)| now >= *at).map_or(now, |(at, to)| to + now - at)
    }

    fn steady_ms(&self) -> u64 {
        self.now.load(Ordering::Acquire)
    }

    fn is_browser(&self) -> bool {
        self.is_browser.load(Ordering::Acquire)
    }

    /// One whose digest has every bit that an ID made from it must clear.
    fn nonce(&self) -> String {
        "00112233445566778899aabbccddeeff".to_string()
    }
}

/// How long an answer of a scene takes to come, and whether it never does.
pub(crate) fn late(answer: &Value) -> (u64, bool) {
    (answer["after_ms"].as_u64().unwrap_or(0), answer["never"] == true)
}

/// An answer with these headers.
pub(crate) fn answer(status: u16, body: &str, headers: &[(&str, &str)]) -> Result<Answer, Trouble> {
    let headers = headers.iter().map(|(name, value)| ((*name).to_string(), (*value).to_string())).collect();
    Ok(Answer { status, url: String::new(), headers, body: body.to_string() })
}

fn some_text(value: &Value, key: &str) -> Option<String> {
    value[key].as_str().map(str::to_string)
}

pub(crate) fn read_item(value: &Value) -> ItemType {
    ItemType::from_path(&value.text("item")).unwrap_or_default()
}

/// A song as the app wrote it down.
pub(crate) fn read_song(value: &Value) -> Song {
    Song {
        title: value.text("title"),
        artist: value.text("artist"),
        item: read_item(value),
        artwork: some_text(value, "artwork"),
        tracks: value.objects("tracks").map(read_song).collect(),
        track_count: value.positive("track_count"),
        url: some_text(value, "url"),
        length_ms: value["length_ms"].as_u64(),
        heard_length_ms: value["heard_length_ms"].as_u64(),
        recording_id: some_text(value, "recording_id"),
        unnamed: value["unnamed"] == true,
        album: some_text(value, "album"),
        explicit: value["explicit"].as_bool(),
        edition_unread: value["edition_unread"] == true,
        isrc: some_text(value, "isrc"),
        upc: some_text(value, "upc"),
        release_type: some_text(value, "release_type"),
        played_by: some_text(value, "played_by"),
    }
}

/// An object without what's none, false or an empty list in it.
fn said(value: Value) -> Value {
    let Value::Object(object) = value else { return value };
    let kept =
        object.into_iter().filter(|(_, value)| !value.is_null() && *value != false && value.as_array().is_none_or(|list| !list.is_empty()));
    Value::Object(kept.collect())
}

pub(crate) fn write_song(song: &Song) -> Value {
    let mut written = said(json!({
        "title": song.title, "artist": song.artist, "item": song.item.path().to_uppercase(), "artwork": song.artwork,
        "tracks": song.tracks.iter().map(write_song).collect::<Vec<_>>(), "track_count": song.track_count, "url": song.url,
        "length_ms": song.length_ms, "heard_length_ms": song.heard_length_ms, "recording_id": song.recording_id, "unnamed": song.unnamed,
        "album": song.album, "edition_unread": song.edition_unread, "isrc": song.isrc, "upc": song.upc, "release_type": song.release_type,
        "played_by": song.played_by,
    }));
    if let Some(explicit) = song.explicit {
        written["explicit"] = explicit.into();
    }
    written
}

pub(crate) fn read_link(value: &Value) -> Option<Link> {
    let frontend = match value["frontend"].as_str() {
        Some("INVIDIOUS") => Some(Frontend::Invidious),
        Some("PIPED") => Some(Frontend::Piped),
        _ => None,
    };
    Some(Link {
        service: Service::from_key(value["service"].as_str()?)?,
        item: read_item(value),
        id: value.text("id"),
        url: value.text("url"),
        region: some_text(value, "region"),
        frontend_url: some_text(value, "frontend_url"),
        frontend,
    })
}

pub(crate) fn write_link(link: &Link) -> Value {
    said(json!({
        "service": link.service.key(), "item": link.item.path().to_uppercase(), "id": link.id, "url": link.url, "region": link.region,
        "frontend_url": link.frontend_url, "frontend": link.frontend.map(|frontend| format!("{frontend:?}").to_uppercase()),
    }))
}

/// What a thread of an iPhone's has, a quarter of what tests have: no lookup may need more. One whose coverage is counted does.
const PHONE_STACK: usize = if cfg!(coverage) { 2048 } else { 512 } * 1024;

/// Holds what comes of each scene to what came of it in the app: `play` says it.
pub(crate) fn compare(name: &str, play: impl Fn(&Value, &Arc<Replay>) -> Value + Sync) -> std::io::Result<()> {
    let wrong: Vec<String> = differing(name, play)?.into_iter().map(|(_, how)| how).collect();
    // Only the first are shown, so a file named here gets them all.
    if let Ok(to) = std::env::var("DIFFERENCES") {
        std::fs::write(to, wrong.join("\n\n"))?;
    }
    assert!(wrong.is_empty(), "{} differ:\n{}", wrong.len(), wrong[..wrong.len().min(20)].join("\n"));
    Ok(())
}

/// The scenes something else comes of than in the app, by the song each is of, and how.
pub(crate) fn differing(name: &str, play: impl Fn(&Value, &Arc<Replay>) -> Value + Sync) -> std::io::Result<Vec<(String, String)>> {
    let scenes = scenes(name)?;
    let played = scenes.len();
    assert!(played > 0, "no scenes");
    let differs = |scene: &Value| {
        let web = Replay::of(scene);
        let start = web.now_ms();
        let found = play(scene, &web);
        let ours = if scene["is_timed"] == true { json!({"found": found, "ms": web.now_ms() - start}) } else { found };
        (ours != scene["said"]).then(|| {
            let (test, given, app) = (&scene["test"], &scene["given"], &scene["said"]);
            let how = format!("{test}\n  given {given}\n  core  {ours}\n  app   {app}\n  unheard {:?}", web.unheard());
            (given["song"].text("title"), how)
        })
    };
    let at_once = std::thread::available_parallelism()?.get().min(6);
    std::thread::scope(|threads| {
        let parts: Vec<_> = scenes
            .chunks(played.div_ceil(at_once).max(1))
            .map(|part| {
                let part = || part.iter().filter_map(differs).collect::<Vec<_>>();
                std::thread::Builder::new().stack_size(PHONE_STACK).spawn_scoped(threads, part)
            })
            .collect::<std::io::Result<_>>()?;
        let panicked = || vec![(String::new(), "a lookup panicked".to_string())];
        Ok(parts.into_iter().flat_map(|part| part.join().unwrap_or_else(|_| panicked())).collect())
    })
}
