//! What the matcher asks with, and how a store's failing is told from its having nothing.

use super::apple::{deezer_artist, deezer_length, kind_of};
use super::same::{is_same_recording_length, link_length};
use super::{Directory, Guide};
use crate::Song;
use crate::apis::Apis;
use crate::json::Json;
use crate::names::{artists, lead_artist};
use crate::services::{ItemType, search_query};
use crate::web::asking;
use crate::web_access::{Outside, Request, Trouble, within};
use crate::youtube_music;
use serde_json::Value;
use std::sync::Arc;

/// How long a lookup has, and the parts of it that wait for something apart.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub struct Waits {
    pub search_ms: u64,
    /// For whoever picks from what a search found, after it.
    pub pick_ms: u64,
    /// For MusicBrainz's own names of an artist, once it's its turn, after the second it asks for between two requests.
    pub aliases_ms: u64,
    /// For Apple's proof of a row once Deezer has named another.
    pub apple_proof_ms: u64,
    /// For Apple to say whether the link's edition is explicit.
    pub explicit_ms: u64,
    /// For MusicBrainz to say who an artist is or what album a song is on, from the lookup's start, before the lookup goes on
    /// without it, as it does without another store that could have named the song for YouTube. When none, their trouble is the
    /// lookup's.
    pub help_ms: Option<u64>,
}

impl Default for Waits {
    fn default() -> Self {
        Self { search_ms: 5_000, pick_ms: 8_000, aliases_ms: 2_100, apple_proof_ms: 500, explicit_ms: 1_000, help_ms: None }
    }
}

/// Deezer's errors: over its quota, busy, and no such thing, as an album taken down that its search still lists.
const DEEZER_QUOTA: i64 = 4;
const DEEZER_BUSY: i64 = 700;
const DEEZER_GONE: i64 = 800;

/// Whether a service must be left alone, even when there's time to try again.
pub(super) fn is_rate_limited(trouble: Trouble) -> bool {
    matches!(trouble, Trouble::Refused(429) | Trouble::Said(DEEZER_QUOTA))
}

/// Whether any other question would fail as this one did.
pub(super) fn is_deezer_busy(trouble: Trouble) -> bool {
    matches!(trouble, Trouble::Said(DEEZER_QUOTA | DEEZER_BUSY))
}

/// What was found, or none when Deezer hasn't got what it was asked.
pub(super) fn or_gone<T>(found: Result<Option<T>, Trouble>) -> Result<Option<T>, Trouble> {
    if matches!(found, Err(Trouble::Said(DEEZER_GONE))) { Ok(None) } else { found }
}

/// These, each once, in the order found.
pub(super) fn distinct<T: PartialEq>(found: impl IntoIterator<Item = T>) -> Vec<T> {
    let mut kept = Vec::new();
    for one in found {
        if !kept.contains(&one) {
            kept.push(one);
        }
    }
    kept
}

pub(super) struct Search {
    pub(super) outside: Arc<dyn Outside>,
    pub(super) apis: Apis,
    pub(super) guide: Arc<dyn Guide>,
    pub(super) directory: Arc<dyn Directory>,
    /// The user's country, two letters, when it's known.
    pub(super) country: Option<String>,
    pub(super) waits: Waits,
}

impl Search {
    /// What a lookup is timed by. It can start with the app, so it says nothing to the next one.
    pub(super) fn now(&self) -> u64 {
        self.outside.steady_ms()
    }

    /// The time of day, for what's remembered longer than the app runs.
    pub(super) fn date(&self) -> u64 {
        self.outside.now_ms()
    }

    /// When a lookup makes its last call: a tenth of its time before its limit.
    pub(super) fn last_call(&self, ms: u64) -> u64 {
        self.now() + ms - ms / 10
    }

    pub(super) async fn within<T>(&self, ms: u64, asked: impl Future<Output = T>) -> Option<T> {
        within(self.outside.as_ref(), ms, asked).await
    }

    /// What MusicBrainz says. When the lookup can go on without it, its trouble, or its not saying by `until`, is told apart
    /// from a service's.
    pub(super) async fn helped<T>(&self, until: u64, asked: impl Future<Output = Result<T, Trouble>>) -> Result<T, Trouble> {
        if self.waits.help_ms.is_none() {
            return asked.await;
        }
        let said = self.within(until.saturating_sub(self.now()), asked).await;
        said.and_then(Result::ok).ok_or(Trouble::Unhelped)
    }

    pub(super) async fn get(&self, address: &str, asked: &[(&str, &str)]) -> Result<Value, Trouble> {
        self.apis.object(Request::get(if asked.is_empty() { address.to_string() } else { asking(address, asked) })).await
    }

    pub(super) async fn post(&self, address: &str, body: &Value) -> Result<Value, Trouble> {
        self.apis.object(Request::post(address, body.to_string())).await
    }

    /// What Deezer's API answers at a path. It answers trouble with an error, not with no results. A search's error fails the
    /// lookup.
    pub(super) async fn deezer(&self, path: &str, asked: &[(&str, &str)]) -> Result<Value, Trouble> {
        let answer = self.get(&format!("https://api.deezer.com/{path}"), asked).await?;
        match answer.get("error") {
            Some(error) => Err(Trouble::Said(error.whole("code").unwrap_or(0))),
            None => Ok(answer),
        }
    }

    pub(super) async fn search_deezer(&self, kind: &str, query: &str) -> Result<Vec<Value>, Trouble> {
        let found = self.deezer(&format!("search/{kind}"), &[("q", query), ("limit", "10")]).await?;
        Ok(found.objects("data").cloned().collect())
    }

    /// What Deezer finds for a song or an album. With all of a duet's artists it can list only covers of it, as for "Die With A
    /// Smile" by Lady Gaga and Bruno Mars, so when it's none of those, a song is searched for by the first artist. That finds an
    /// orchestra's recordings with another conductor too, so only one as long as the link, and by nobody it doesn't name, counts.
    pub(super) async fn by_name_on_deezer(&self, song: &Song, is_there: impl Fn(&[Value]) -> bool) -> Result<Vec<Value>, Trouble> {
        let kind = kind_of(song.item, ["track", "album", "artist"]);
        let found = self.search_deezer(kind, &search_query(song)).await?;
        let length = link_length(song).filter(|_| song.item == ItemType::Track);
        let lead = length.zip(lead_artist(&song.artist)).filter(|_| !is_there(&found));
        let Some((length, artist)) = lead else { return Ok(found) };
        let mut by_lead = self.search_deezer(kind, &search_query(&Song { artist, ..song.clone() })).await?;
        let own = artists(&song.artist);
        by_lead.retain(|one| is_same_recording_length(deezer_length(one), length) && artists(&deezer_artist(one)).is_subset(&own));
        Ok(if is_there(&by_lead) { by_lead } else { found })
    }

    /// What Apple Music finds in the store of `country`, or in the one it takes for its own.
    pub(super) async fn search_apple(&self, query: &str, entity: &str, country: Option<&str>) -> Result<Vec<Value>, Trouble> {
        let mut asked = vec![("term", query), ("entity", entity), ("limit", "10")];
        asked.extend(country.map(|country| ("country", country)));
        let found = self.get("https://itunes.apple.com/search", &asked).await?;
        Ok(found.objects("results").cloned().collect())
    }

    /// What YouTube Music finds for a query, by the filter of one of its tabs, answered in `language`.
    pub(super) async fn search_youtube(&self, query: &str, tab: &str, language: &str) -> Result<Vec<Value>, Trouble> {
        let mut body = youtube_music::body(youtube_music::WEB, Some(language));
        body["query"] = query.into();
        body["params"] = tab.into();
        let found = self.post(youtube_music::SEARCH_URL, &body).await?;
        Ok(youtube_music::rows(&found).into_iter().cloned().collect())
    }
}
