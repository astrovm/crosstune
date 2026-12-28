//! Names a song from its sound with Shazam. Only the sound's fingerprint is sent, never the sound.

mod listen;
mod signature;
mod spectrum;

use crate::Song;
use crate::json::{self, Json};
use crate::links::link_for;
use crate::text::filled;
use crate::web::asking;
use crate::web_access::{Outside, Request, Trouble};
use serde_json::{Value, json};
use sha1::{Digest, Sha1};
use std::collections::HashMap;
use std::collections::hash_map::Entry;
use std::sync::{Arc, Mutex, MutexGuard, PoisonError};

pub use listen::{Listen, Outcome, STEP};
pub use signature::{SAMPLE_RATE, SAMPLES, signature};

const USER_AGENT: &str = "Dalvik/2.1.0 (Linux; U; Android 14; Pixel 8 Build/AP2A.240805.005)";

/// What tells a recording is some twenty digits, and each one heard is remembered.
const LONGEST_ID: usize = 100;

/// A song Shazam named.
#[derive(Clone, Debug, PartialEq)]
pub struct Heard {
    pub song: Song,
    /// The song on Apple Music, when Shazam knows it.
    pub apple_music_id: Option<String>,
    /// How far into the song the sound heard starts.
    pub offset_ms: Option<u64>,
    /// The recording it was matched to, whose place `offset_ms` is: often another release than the one playing.
    pub match_id: Option<String>,
    /// How fast that recording goes by as the sound plays, faster for an upload sped up.
    pub speed: f32,
}

/// Why Shazam didn't answer.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum Silence {
    /// It couldn't be reached: the same fingerprint can be sent later, as the song may be over by then.
    Offline,
    /// It turned the question down, or answered with something else.
    Unavailable,
}

pub struct Shazam {
    outside: Arc<dyn Outside>,
    /// How long the recordings it named are, by their Apple Music IDs, so each is asked about once.
    lengths: Mutex<HashMap<String, u64>>,
    /// How far into each recording it matched has been heard, so a shorter Apple Music edit isn't taken for it.
    furthest: Mutex<HashMap<String, u64>>,
}

fn locked<T>(kept: &Mutex<T>) -> MutexGuard<'_, T> {
    kept.lock().unwrap_or_else(PoisonError::into_inner)
}

impl Shazam {
    #[must_use]
    pub fn new(outside: Arc<dyn Outside>) -> Self {
        Self { outside, lengths: Mutex::default(), furthest: Mutex::default() }
    }

    /// The song a [`signature`] is of, or none when Shazam knows none.
    ///
    /// # Errors
    ///
    /// When Shazam doesn't answer.
    pub async fn name(&self, signature: &str) -> Result<Option<Heard>, Silence> {
        let answer = self.outside.send(self.question(signature)).await.map_err(|trouble| match trouble {
            Trouble::Network => Silence::Offline,
            _ => Silence::Unavailable,
        })?;
        // Too many requests, or the server failing.
        let said = json::read(&answer.body).filter(|said| answer.is_success() && said.is_object()).ok_or(Silence::Unavailable)?;
        match read(&said) {
            Some(heard) => Ok(Some(self.with_length(heard).await)),
            None => Ok(None),
        }
    }

    fn question(&self, signature: &str) -> Request {
        let timestamp = self.outside.now_ms() & 0xFFFF_FFFF;
        let body = json!({
            "geolocation": {"altitude": 300, "latitude": 45, "longitude": 2},
            "signature": {"samplems": SAMPLES * 1000 / SAMPLE_RATE, "timestamp": timestamp, "uri": signature},
            "timestamp": timestamp,
            "timezone": "Europe/Paris",
        });
        let url = format!(
            "https://amp.shazam.com/discovery/v5/en/US/android/-/tag/{}/{}?sync=true&webv3=true&sampling=true&connected=&shazamapiversion=v3&sharehub=true&video=v3",
            self.id().to_uppercase(),
            self.id()
        );
        Request::post(url, body.to_string()).with("Content-Language", "en_US").with("User-Agent", USER_AGENT)
    }

    /// A random UUID.
    fn id(&self) -> String {
        let digest = Sha1::digest(self.outside.nonce());
        let mut bytes = [0; 16];
        bytes.iter_mut().zip(digest).for_each(|(byte, random)| *byte = random);
        let number = u128::from_be_bytes(bytes) & !(0xF000 << 64 | 0xC000 << 48) | 0x4000 << 64 | 0x8000 << 48;
        let hex = format!("{number:032x}");
        let part = |at: std::ops::Range<usize>| hex.get(at).unwrap_or_default();
        [part(0..8), part(8..12), part(12..16), part(16..20), part(20..32)].join("-")
    }

    /// A song with how long the recording Shazam matched lasts, as the iTunes Store has it, so its words are timed for that one,
    /// where Shazam's place in it is, and not another edit. Shazam's Apple Music link can be to a shorter edit than the recording
    /// it matched, so a length that ends at or before where that recording has been heard is left unknown.
    async fn with_length(&self, mut heard: Heard) -> Heard {
        let furthest = self.furthest(&heard);
        let Some(id) = &heard.apple_music_id else { return heard };
        let known = locked(&self.lengths).get(id).copied();
        let length = match known {
            Some(length) => Some(length),
            None => self.length_of(id).await,
        };
        if let Some(length) = length {
            locked(&self.lengths).insert(id.clone(), length);
        }
        heard.song.length_ms = length.filter(|length| furthest.is_none_or(|furthest| furthest < *length));
        heard
    }

    fn furthest(&self, heard: &Heard) -> Option<u64> {
        let Some(matched) = &heard.match_id else { return heard.offset_ms };
        match (locked(&self.furthest).entry(matched.clone()), heard.offset_ms) {
            (Entry::Occupied(mut known), at) => {
                let furthest = at.map_or(*known.get(), |at| at.max(*known.get()));
                known.insert(furthest);
                Some(furthest)
            }
            (Entry::Vacant(none), at) => at.map(|at| *none.insert(at)),
        }
    }

    /// Not known, as offline, the song is still named: only its words need it.
    async fn length_of(&self, id: &str) -> Option<u64> {
        let answer = self.outside.send(Request::get(asking("https://itunes.apple.com/lookup", &[("id", id)]))).await.ok()?;
        json::read(&answer.body).filter(|_| answer.is_success())?["results"][0].positive("trackTimeMillis")
    }
}

fn read(said: &Value) -> Option<Heard> {
    // No match comes without a track.
    let track = &said["track"];
    let title = filled(track.text("title"))?;
    let action = track["hub"].objects("actions").find(|action| action["type"] == "applemusicplay");
    let apple_music_id = action.and_then(|action| filled(action.text("id")));
    let matched = &said["matches"][0];
    // An offset that won't fit the clock is unknown, and so is a rate, or one that never goes on.
    let offset = matched.number("offset").map(|seconds| seconds * 1000.0).filter(|ms| (0.0..i64::MAX as f64).contains(ms));
    let speed = matched.number("timeskew").map(|skew| (skew + 1.0) as f32).filter(|speed| speed.is_finite() && *speed > 0.0);
    Some(Heard {
        song: Song {
            artwork: filled(track["images"].text("coverart")),
            // As a link to its page on Shazam opens: the very song named, with an address to share.
            url: apple_music_id.as_ref().and_then(|id| link_for(&format!("https://www.shazam.com/song/{id}"))).map(|link| link.url),
            ..Song::new(&title, &filled(track.text("subtitle")).unwrap_or_default())
        },
        apple_music_id,
        offset_ms: offset.map(|ms| ms as u64),
        match_id: filled(matched.text("id")).filter(|id| id.len() <= LONGEST_ID),
        speed: speed.unwrap_or(1.0),
    })
}

#[cfg(test)]
mod tests;
