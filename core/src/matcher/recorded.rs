//! The matcher against what the Android app's own finds in the same scenes.

use super::{Directory, Guide, LinkedArtist, Lookup, Match, Matcher, Retry, Waits};
use crate::Song;
use crate::json::Json;
use crate::links::Link;
use crate::recorded::{read, unescaped};
use crate::replay::{Replay, compare, read_link, read_song, write_song};
use crate::services::Service;
use crate::web_access::{Trouble, Waiting};
use serde_json::{Value, json};
use std::collections::HashMap;
use std::sync::{Arc, Mutex, PoisonError};

/// Whoever knew more in a scene, as what they were asked and answered.
struct Told {
    title: String,
    told: Vec<Value>,
    /// How the app reads Japanese texts, with a dictionary the core doesn't have.
    readings: Arc<HashMap<String, String>>,
    /// The texts the file of those doesn't have.
    unread: Mutex<Vec<String>>,
}

impl Told {
    /// The answer to a question, or none when the app didn't ask it.
    fn answer(&self, what: &str, asked: &Value) -> Option<&Value> {
        self.told.iter().find(|told| told["what"] == what && told["asked"] == *asked).map(|told| &told["answer"])
    }
}

fn texts(value: &Value) -> Option<Vec<String>> {
    Some(value.as_array()?.iter().filter_map(Value::as_str).map(str::to_string).collect())
}

fn soon<'a, T: Send + 'a>(answer: T) -> Waiting<'a, T> {
    Box::pin(std::future::ready(answer))
}

impl Guide for Told {
    fn japanese(&self, text: &str) -> String {
        self.readings.get(text).cloned().unwrap_or_else(|| {
            self.unread.lock().unwrap_or_else(PoisonError::into_inner).push(text.to_string());
            String::new()
        })
    }

    fn pick<'a>(&'a self, song: &'a Song, rows: &'a [String], videos: bool) -> Waiting<'a, Option<usize>> {
        let picked = self.answer("pick", &json!({"song": write_song(song), "rows": rows, "videos": videos}));
        soon(picked.and_then(Value::as_u64).and_then(|picked| usize::try_from(picked).ok()))
    }
}

impl Directory for Told {
    fn spotify_artist<'a>(&'a self, name: &'a str) -> Waiting<'a, Result<Option<String>, Trouble>> {
        soon(Ok(self.answer("spotify_artist", &name.into()).and_then(Value::as_str).map(str::to_string)))
    }

    fn artist_aliases<'a>(&'a self, name: &'a str) -> Waiting<'a, Option<Vec<String>>> {
        soon(self.answer("artist_aliases", &name.into()).and_then(texts))
    }

    fn linked_artist<'a>(&'a self, link: &'a Link) -> Waiting<'a, Result<Option<LinkedArtist>, Trouble>> {
        // The app wrote down only the codes, of an artist whose name it had already held to the link's.
        soon(match self.answer("linked_artist_isrcs", &crate::replay::write_link(link)).map(texts) {
            Some(None) => Err(Trouble::Network),
            Some(Some(isrcs)) if !isrcs.is_empty() => Ok(Some(LinkedArtist { name: self.title.clone(), isrcs })),
            _ => Ok(None),
        })
    }

    fn spotify_album<'a>(&'a self, song: &'a Song) -> Waiting<'a, Result<Option<String>, Trouble>> {
        soon(Ok(self.answer("spotify_album", &write_song(song)).and_then(Value::as_str).map(str::to_string)))
    }
}

/// A matcher for a scene, with nothing remembered.
fn matcher(scene: &Value, web: &Arc<Replay>, told: &Arc<Told>) -> Matcher {
    let given = &scene["given"];
    let or = |key: &str, usual: u64| given[key].as_u64().unwrap_or(usual);
    let usual = Waits::default();
    Matcher::new(web.clone(), told.clone(), told.clone(), &given.text("country"))
        .waiting(Waits {
            search_ms: or("timeout_ms", usual.search_ms),
            pick_ms: or("pick_timeout_ms", usual.pick_ms),
            aliases_ms: or("alias_timeout_ms", usual.aliases_ms),
            apple_proof_ms: or("apple_wait_ms", usual.apple_proof_ms),
            explicit_ms: or("explicit_wait_ms", usual.explicit_ms),
        })
        .remembering(None, or("missing_for_ms", 0))
}

fn write(lookup: &Lookup) -> Value {
    let found = match &lookup.found {
        Match::Found { url, is_lasting } => json!({"url": url, "lasting": is_lasting}),
        Match::WaitingForNames => "waiting".into(),
        Match::Missing => "missing".into(),
        Match::Failed => "failed".into(),
    };
    let mut written = json!({"match": found});
    if let Some(retry) = lookup.retry {
        written["retry"] = retry.held_at_ms.map_or(json!({}), |at| json!({"heldAtMs": at}));
    }
    written
}

fn target(scene: &Value) -> Option<Service> {
    Service::from_key(scene["given"]["target"].as_str()?)
}

#[test]
fn lookups_find_what_the_app_finds() -> std::io::Result<()> {
    let file = read("readings")?;
    let read = file.lines().skip(1).filter_map(|line| line.split_once('\t'));
    let known: HashMap<_, _> =
        read.map(|(text, typed)| (unescaped(text), if typed == "=" { unescaped(text) } else { unescaped(typed) })).collect();
    let readings = Arc::new(known);
    let found =
        |scene: &Value, web: &Arc<Replay>, told: &Arc<Told>| {
            let given = &scene["given"];
            let song = read_song(&given["song"]);
            let matcher = matcher(scene, web, told);
            match scene["ask"].as_str()? {
                "lookup" => {
                    let link = read_link(&given["link"]);
                    let retry =
                        given.get("retry").map(|retry| (Retry { held_at_ms: retry["heldAtMs"].as_u64() }, given["provisional"].as_str()));
                    Some(write(&web.run(matcher.lookup(target(scene)?, &song, retry, link.as_ref()))))
                }
                "youtube_queue" => Some(web.run(matcher.youtube_queue(target(scene)?, &song.tracks, |_| ())).map_or(
                    Value::Null,
                    |queue| json!({"url": queue.url, "tracks": queue.songs.iter().map(write_song).collect::<Vec<_>>()}),
                )),
                "cover" => Some(web.run(matcher.cover(&song)).into()),
                "is_music_video" => Some(web.run(matcher.is_music_video(given["id"].as_str()?)).into()),
                "radio_song" => Some(web.run(matcher.radio_song(&song)).map_or(Value::Null, |found| {
                    let mut written = json!({"url": found.url});
                    if let Some(ms) = found.length_ms {
                        written["length_ms"] = ms.into();
                    }
                    written
                })),
                _ => None,
            }
        };
    compare("matcher", |scene, web| {
        let told = Arc::new(Told {
            title: scene["given"]["song"].text("title"),
            told: scene.objects("told").cloned().collect(),
            readings: readings.clone(),
            unread: Mutex::default(),
        });
        let found = found(scene, web, &told).unwrap_or_else(|| "not a lookup".into());
        let unread = std::mem::take(&mut *told.unread.lock().unwrap_or_else(PoisonError::into_inner));
        if unread.is_empty() { found } else { json!({"not in readings.tsv.gz": unread}) }
    })
}
