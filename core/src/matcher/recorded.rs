//! The matcher against what the Android app's own finds in the same scenes.

use super::{Directory, Guide, LinkedArtist, Lookup, Match, Matcher, Retry, Waits};
use crate::Song;
use crate::json::Json;
use crate::links::Link;
use crate::recorded::readings;
use crate::replay::{Replay, compare, late, read_link, read_song, write_link, write_song};
use crate::services::Service;
use crate::web_access::{Trouble, Waiting};
use futures_util::FutureExt;
use serde_json::{Value, json};
use std::collections::HashMap;
use std::sync::{Arc, Mutex, PoisonError};

/// Whoever knew more in a scene, as what they were asked and answered.
struct Told {
    title: String,
    web: Arc<Replay>,
    /// The last answer stays, for a question asked again.
    told: Mutex<Vec<Value>>,
    /// How the app reads Japanese texts, with a dictionary the core doesn't have.
    readings: Arc<HashMap<String, String>>,
    /// The texts the file of those doesn't have.
    unread: Mutex<Vec<String>>,
}

impl Told {
    /// What `read` makes of the answer to a question, when it comes: of none when the app didn't ask it, and none when no
    /// answer comes, as with no network.
    fn answer<'a, T: Send + 'a>(
        &'a self,
        what: &str,
        asked: &Value,
        read: impl Fn(Option<&Value>) -> T,
    ) -> Waiting<'a, Result<T, Trouble>> {
        let mut told = self.told.lock().unwrap_or_else(PoisonError::into_inner);
        let is_it = |told: &Value| told["what"] == what && told["asked"] == *asked;
        let Some(at) = told.iter().position(is_it) else {
            self.web.was_not_asked(format!("{what} {asked}"));
            return self.web.after(0, false, Ok(read(None)));
        };
        let answer = if told.iter().filter(|told| is_it(told)).count() > 1 { told.remove(at) } else { told[at].clone() };
        let (after, is_never) = late(&answer);
        let refused = answer["fails"].as_u64().and_then(|status| u16::try_from(status).ok());
        let read = match refused {
            Some(status) => Err(Trouble::Refused(status)),
            None if answer["fails"] == true => Err(Trouble::Network),
            None => Ok(read(Some(&answer["answer"]))),
        };
        self.web.after(after, is_never, read)
    }
}

fn text(value: Option<&Value>) -> Option<String> {
    value?.as_str().map(str::to_string)
}

fn texts(value: &Value) -> Option<Vec<String>> {
    Some(value.as_array()?.iter().filter_map(Value::as_str).map(str::to_string).collect())
}

impl Guide for Told {
    fn japanese(&self, text: &str) -> String {
        self.readings.get(text).cloned().unwrap_or_else(|| {
            self.unread.lock().unwrap_or_else(PoisonError::into_inner).push(text.to_string());
            String::new()
        })
    }

    fn pick<'a>(&'a self, song: &'a Song, rows: &'a [String], videos: bool) -> Waiting<'a, Option<usize>> {
        let asked = json!({"song": write_song(song), "rows": rows, "videos": videos});
        let picked = self.answer("pick", &asked, |picked| picked?.as_u64().and_then(|picked| usize::try_from(picked).ok()));
        Box::pin(picked.map(|picked| picked.unwrap_or_default()))
    }
}

impl Directory for Told {
    fn spotify_artist<'a>(&'a self, name: &'a str) -> Waiting<'a, Result<Option<String>, Trouble>> {
        self.answer("spotify_artist", &name.into(), text)
    }

    fn artist_aliases<'a>(&'a self, name: &'a str) -> Waiting<'a, Option<Vec<String>>> {
        Box::pin(self.answer("artist_aliases", &name.into(), |names| names.and_then(texts)).map(Result::unwrap_or_default))
    }

    fn linked_artist<'a>(&'a self, link: &'a Link) -> Waiting<'a, Result<Option<LinkedArtist>, Trouble>> {
        // The app wrote down only the codes, of an artist whose name it had already held to the link's.
        let codes = self.answer("linked_artist_isrcs", &write_link(link), |codes| codes.map(texts));
        Box::pin(codes.map(|codes| match codes? {
            Some(None) => Err(Trouble::Network),
            Some(Some(isrcs)) if !isrcs.is_empty() => Ok(Some(LinkedArtist { name: self.title.clone(), isrcs })),
            _ => Ok(None),
        }))
    }

    fn spotify_album<'a>(&'a self, song: &'a Song) -> Waiting<'a, Result<Option<String>, Trouble>> {
        self.answer("spotify_album", &write_song(song), text)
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
            help_ms: None,
        })
        .remembering(None, or("missing_for_ms", 0))
}

fn write_match(found: &Match) -> Value {
    match found {
        Match::Found { url, is_lasting } => json!({"url": url, "lasting": is_lasting}),
        Match::WaitingForNames => "waiting".into(),
        Match::Missing => "missing".into(),
        Match::Failed => "failed".into(),
    }
}

fn write(lookup: &Lookup) -> Value {
    let mut written = json!({"match": write_match(&lookup.found)});
    if let Some(retry) = lookup.retry {
        written["retry"] = retry.held_at_ms.map_or(json!({}), |at| json!({"heldAtMs": at}));
    }
    written
}

fn target(scene: &Value) -> Option<Service> {
    Service::from_key(scene["given"]["target"].as_str()?)
}

/// Every lookup of the app's tests, each answer at once.
#[test]
fn lookups_find_what_the_app_finds() -> std::io::Result<()> {
    find_what_the_app_finds("matcher")
}

/// Some of them again, with answers that come late, never, or as a refusal, and how long each takes.
#[test]
fn lookups_wait_as_long_as_the_app_does() -> std::io::Result<()> {
    find_what_the_app_finds("matcher-late")
}

fn find_what_the_app_finds(name: &str) -> std::io::Result<()> {
    let readings = Arc::new(readings("typed")?);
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
                "list" => Some(write_match(&web.run(matcher.lookup_for_list(target(scene)?, &song)))),
                "other_qobuz_link" => Some(web.run(matcher.other_qobuz_link(&song, given["id"].as_str()?)).into()),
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
    compare(name, |scene, web| {
        let told = Arc::new(Told {
            title: scene["given"]["song"].text("title"),
            web: web.clone(),
            told: Mutex::new(scene.objects("told").cloned().collect()),
            readings: readings.clone(),
            unread: Mutex::default(),
        });
        let found = found(scene, web, &told).unwrap_or_else(|| "not a lookup".into());
        let unread = std::mem::take(&mut *told.unread.lock().unwrap_or_else(PoisonError::into_inner));
        // A song for whoever picks to choose from is a guess the app didn't make, though no one picked it here.
        let guesses: Vec<String> = web.unheard().into_iter().filter(|question| question.starts_with("pick ")).collect();
        if !unread.is_empty() {
            json!({"not in readings.tsv.gz": unread})
        } else if !guesses.is_empty() {
            json!({"found": found, "never picked from": guesses})
        } else {
            found
        }
    })
}
