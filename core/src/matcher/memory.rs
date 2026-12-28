//! What lookups came to: kept, held for a while, or tried again when a store that could name the song was down.

use super::apple::disco_note;
use super::recordings::{asks_for_disco, takes_by_its_album};
use super::same::{album_key, disco_album_key, link_length};
use super::{checks_apple_album, match_version};
use crate::Song;
use crate::json::{self, Json};
use crate::kept::{Answers, DAY_MS, Shelf};
use crate::links::Link;
use crate::services::{ItemType, Service};
use crate::web::address;
use serde_json::{Map, Value};
use std::collections::HashMap;
use std::sync::Arc;

/// How long what's found while a store fails is held before the services are asked again.
const UNSURE_FOR_MS: u64 = 30_000;
/// About twenty long playlists' worth of songs, each found in an app or two.
const MOST: usize = 4_000;

/// What looking for something came to.
#[derive(Clone, Debug, Default, PartialEq, Eq)]
pub enum Match {
    Found {
        url: String,
        /// An upload found while a store is down can open now and still need another lookup later.
        is_lasting: bool,
    },
    /// A store that could name a better one is down: given a short while to answer.
    WaitingForNames,
    Missing,
    /// No answer, as offline, which doesn't say whether it's there.
    #[default]
    Failed,
}

/// A lookup to try again because a store that could name the song was down.
#[derive(Clone, Copy, Debug, Default, PartialEq, Eq)]
pub struct Retry {
    /// When the wait for it started, in milliseconds since 1970.
    pub held_at_ms: Option<u64>,
}

#[derive(Clone, Debug, PartialEq, Eq)]
pub struct Lookup {
    pub found: Match,
    pub retry: Option<Retry>,
}

impl From<Match> for Lookup {
    fn from(found: Match) -> Self {
        Self { found, retry: None }
    }
}

/// What a lookup came to, and whether it's only for now, as a store that could have named the song failed. Then a miss is no
/// answer, and what's found still needs a retry.
#[derive(Default)]
pub(super) struct Looked {
    pub(super) found: Match,
    pub(super) is_unsure: bool,
    pub(super) waits_for_names: bool,
    pub(super) artist_video: Option<String>,
    pub(super) is_audio: bool,
}

impl From<Match> for Looked {
    fn from(found: Match) -> Self {
        Self { found, ..Self::default() }
    }
}

/// An answer as it's kept: its address, or, to be tried again, what it found for now.
#[derive(Clone, Debug, Default, PartialEq, Eq)]
pub(super) struct Saved {
    pub(super) url: Option<String>,
    pub(super) retry: Option<Retry>,
}

impl Saved {
    fn read(kept: &str) -> Option<Self> {
        if !kept.starts_with('{') {
            return Some(Self { url: Some(kept.to_string()), retry: None });
        }
        let kept = json::read(kept)?;
        let held_at_ms = kept.whole("heldAtMs").and_then(|at| u64::try_from(at).ok());
        Some(Self { url: kept["url"].as_str().filter(|url| !url.is_empty()).map(str::to_string), retry: Some(Retry { held_at_ms }) })
    }

    fn written(&self) -> String {
        let Some(retry) = self.retry else { return self.url.clone().unwrap_or_default() };
        let mut written = Map::new();
        if let Some(at) = retry.held_at_ms {
            written.insert("heldAtMs".to_string(), at.into());
        }
        if let Some(url) = &self.url {
            written.insert("url".to_string(), url.clone().into());
        }
        Value::Object(written).to_string()
    }

    fn sure(&self) -> Option<Lookup> {
        self.url.as_ref().filter(|_| self.retry.is_none()).map(|url| Match::Found { url: url.clone(), is_lasting: true }.into())
    }

    fn provisional(&self) -> Option<&String> {
        self.url.as_ref().filter(|_| self.retry.is_some())
    }
}

/// What was known before a lookup.
pub(super) struct Before {
    /// What an earlier one left to try again.
    outage: Option<Saved>,
    /// When the wait for a store's names started.
    held_at: Option<u64>,
    earlier: Option<Match>,
}

/// Whether `ms` haven't gone by since `at`. With the clock set back, they have: a wait must end.
fn is_within(at: u64, now: u64, ms: u64) -> bool {
    now.checked_sub(at).is_some_and(|gone| gone < ms)
}

/// Room for one more of what's only held for a while. What's let go is asked for again.
fn make_room<T>(held: &mut HashMap<String, T>) {
    if held.len() >= MOST {
        held.clear();
    }
}

fn waiting(held_at: u64) -> Lookup {
    Lookup { found: Match::WaitingForNames, retry: Some(Retry { held_at_ms: Some(held_at) }) }
}

/// What was looked for, by its key.
#[derive(Default)]
pub(super) struct Memory {
    answers: Option<Answers>,
    /// When each thing not found was looked for.
    missing: HashMap<String, u64>,
    /// When each thing was looked for while a store that could have named it failed, and what that came to.
    unsure: HashMap<String, (u64, Lookup)>,
    /// When the wait for each thing's names started.
    holds: HashMap<String, u64>,
}

impl Memory {
    pub(super) fn on(shelf: Option<Arc<dyn Shelf>>, now: u64) -> Self {
        Self { answers: shelf.map(|shelf| Answers::on(shelf, MOST, now / DAY_MS)), ..Self::default() }
    }

    /// What was kept for `key`. What's no web address, from a file changed since, is looked for again.
    pub(super) fn saved(&mut self, key: &str, now: u64) -> Option<Saved> {
        let saved = self.answers.as_mut()?.get(key, now / DAY_MS).and_then(Saved::read)?;
        saved.url.as_ref().is_none_or(|url| address(url).is_some()).then_some(saved)
    }

    fn write(&mut self) {
        if let Some(answers) = &mut self.answers {
            answers.save();
        }
    }

    fn save(&mut self, key: &str, saved: Option<&Saved>, answer: &Saved, now: u64) {
        if let Some(answers) = self.answers.as_mut().filter(|_| saved != Some(answer)) {
            answers.put(key, answer.written(), now / DAY_MS);
        }
    }

    /// The answer known, or what a lookup needs to know. One reached while a store that could have named the song failed is held
    /// for a while and then asked again: what it found may be a fan's video where that store's name finds the song. Held, asking
    /// again at once, as a card does, doesn't ask every service again for the store that's down.
    pub(super) fn before(&mut self, key: &str, previous: Option<Saved>, missing_for: u64, now: u64) -> Result<Lookup, Before> {
        let saved = self.saved(key, now);
        // Whoever asks can still have an upload after another lookup found the artist's video.
        if let Some(sure) = saved.as_ref().and_then(Saved::sure) {
            self.write();
            return Ok(sure);
        }
        let outage = outage(saved.as_ref(), previous.as_ref());
        if outage.is_none() && self.missing.get(key).is_some_and(|&at| is_within(at, now, missing_for)) {
            return Ok(Match::Missing.into());
        }
        let held_at = self.hold(key, saved.as_ref(), outage.as_ref(), now);
        if let Some(at) = held_at.filter(|&at| is_within(at, now, UNSURE_FOR_MS)) {
            self.write();
            return Ok(waiting(at));
        }
        let earlier = self.unsure.get(key);
        if let Some((_, lookup)) = earlier.filter(|(at, _)| is_within(*at, now, missing_for.min(UNSURE_FOR_MS))) {
            return Ok(lookup.clone());
        }
        Err(Before { outage, held_at, earlier: earlier.map(|(_, lookup)| lookup.found.clone()) })
    }

    /// What a lookup came to, remembered.
    pub(super) fn after(&mut self, key: &str, before: Before, looked: Looked, now: u64) -> Lookup {
        let lookup = self.settled(key, before, looked, now);
        self.write();
        lookup
    }

    fn settled(&mut self, key: &str, before: Before, looked: Looked, now: u64) -> Lookup {
        let saved = self.saved(key, now);
        // Another lookup may have saved the artist's video while this one was waiting for the store.
        if let Some(sure) = saved.as_ref().and_then(Saved::sure) {
            return sure;
        }
        let Before { outage, held_at, earlier } = before;
        let retry = saved
            .as_ref()
            .and_then(|saved| saved.retry)
            .or(held_at.map(|at| Retry { held_at_ms: Some(at) }))
            .or(outage.as_ref().and_then(|outage| outage.retry));
        let had_outage = retry.is_some() || earlier.is_some();
        let earlier = earlier.filter(|_| looked.waits_for_names).and_then(|found| match found {
            Match::Found { url, .. } => Some(url),
            _ => None,
        });
        let provisional = saved.as_ref().and_then(Saved::provisional).cloned().or(outage.and_then(|outage| outage.url)).or(earlier);
        if provisional.is_none()
            && (looked.waits_for_names || looked.found == Match::Failed)
            && let Some(lookup) = self.held(key, saved.as_ref(), retry, looked.waits_for_names, now)
        {
            return lookup;
        }
        let for_now = |url: &String| Match::Found { url: url.clone(), is_lasting: false };
        // A recovered audio track beats a provisional video even if the video page is now down.
        let found = match (&provisional, looked.artist_video) {
            (Some(url), _) if looked.is_unsure && !looked.is_audio => for_now(url),
            (_, Some(url)) if had_outage => Match::Found { url, is_lasting: true },
            _ => looked.found,
        };
        if looked.is_unsure {
            let retry = if let Match::Found { url, .. } = &found {
                let retry = retry.unwrap_or_default();
                self.save(key, saved.as_ref(), &Saved { url: Some(url.clone()), retry: Some(retry) }, now);
                Some(retry)
            } else {
                retry
            };
            let lookup = Lookup { found, retry };
            make_room(&mut self.unsure);
            self.unsure.insert(key.to_string(), (now, lookup.clone()));
            return lookup;
        }
        if found == Match::Failed {
            return Lookup { found: provisional.as_ref().map_or(found, for_now), retry };
        }
        self.holds.remove(key);
        self.unsure.remove(key);
        if let Match::Found { url, .. } = &found {
            self.missing.remove(key);
            self.save(key, saved.as_ref(), &Saved { url: Some(url.clone()), retry: None }, now);
        } else {
            if let Some(answers) = &mut self.answers {
                answers.discard(key);
            }
            make_room(&mut self.missing);
            self.missing.insert(key.to_string(), now);
        }
        found.into()
    }

    /// When the wait for a store's names started, which survives a restart.
    fn hold(&mut self, key: &str, saved: Option<&Saved>, outage: Option<&Saved>, now: u64) -> Option<u64> {
        if outage.is_some_and(|outage| outage.url.is_some()) {
            return None;
        }
        let Some(held_at) = outage.and_then(|outage| outage.retry?.held_at_ms) else { return self.holds.get(key).copied() };
        if !self.holds.contains_key(key) {
            make_room(&mut self.holds);
        }
        let hold = *self.holds.entry(key.to_string()).or_insert_with(|| held_at.min(now));
        if hold < held_at {
            // Keep the corrected start so the next restart counts the time spent waiting here.
            self.save(key, saved, &Saved { url: None, retry: Some(Retry { held_at_ms: Some(hold) }) }, now);
        }
        Some(hold)
    }

    /// Gives a store one hold when it could name a competing result and nothing was found for now. After it, what's found for
    /// now opens if the next lookup still fails.
    fn held(&mut self, key: &str, saved: Option<&Saved>, retry: Option<Retry>, can_start: bool, now: u64) -> Option<Lookup> {
        if let Some(&at) = self.holds.get(key) {
            return is_within(at, now, UNSURE_FOR_MS).then(|| waiting(at));
        }
        if !can_start || retry.is_some_and(|retry| retry.held_at_ms.is_some()) {
            return None;
        }
        make_room(&mut self.holds);
        self.holds.insert(key.to_string(), now);
        let lookup = waiting(now);
        self.save(key, saved, &Saved { url: None, retry: lookup.retry }, now);
        Some(lookup)
    }
}

/// What an earlier lookup left to try again. What's kept can have a hold's corrected start that whoever asks still has from
/// before a clock change.
fn outage(saved: Option<&Saved>, previous: Option<&Saved>) -> Option<Saved> {
    let retry = saved.and_then(|saved| saved.retry);
    let retry = retry.filter(|retry| retry.held_at_ms.is_some()).or(previous.and_then(|previous| previous.retry)).or(retry)?;
    let url = saved.and_then(Saved::provisional).or(previous.and_then(Saved::provisional)).cloned();
    Some(Saved { url, retry: Some(retry) })
}

fn is_explicit(song: &Song) -> &'static str {
    match song.explicit {
        Some(true) => "true",
        Some(false) => "false",
        None => "null",
    }
}

/// A name as a part of what an answer is remembered by, any bar in it told from those between the parts.
fn named(name: &str) -> String {
    name.replace('\\', r"\\").replace('|', r"\|")
}

/// What an answer is remembered by. The link separates items named alike: what's read from one doesn't always tell two of its
/// service's items apart, as a standard and a deluxe album Apple names alike. The length and the album separate recordings as they're
/// learned: a concert's album that only the store calls live is told by its name.
pub(super) fn key(kind: &str, target: Option<Service>, song: &Song, link: Option<&Link>) -> String {
    let text = |text: &Option<String>| text.clone().unwrap_or_default();
    let mut parts = vec![
        format!("{kind}@{}{}", match_version(target, song.item, link), disco_note(song)),
        target.map_or("", Service::key).to_string(),
        song.item.path().to_uppercase(),
        named(&song.title),
        named(&song.artist),
        text(&song.url),
    ];
    parts.extend(link_length(song).map(|length| length.to_string()));
    parts.extend(link.map(|link| format!("from={}/{}/{}", link.service.key(), link.item.path().to_uppercase(), link.id)));
    // A disco request already says so above, so each way of writing the album's disco note shares one answer.
    let album = |album: &String| if asks_for_disco(song) { disco_album_key(album) } else { album_key(album) };
    if target.is_some() {
        parts.extend(song.album.as_ref().map(|name| format!("album={}", album(name))));
        // "A (Live)" and "Alive" are one name without their signs, and only one of them is live.
        parts.extend(takes_by_its_album(song).iter().map(|take| format!("take={take:?}")));
    }
    let store = link.filter(|_| checks_apple_album(link, target)).map(|link| link.region.as_deref().unwrap_or("us"));
    parts.extend(store.map(|store| format!("store={store}/{}", is_explicit(song))));
    // Clean and explicit releases share a name, and an album and its single of one name are found apart. An album always says so
    // on TIDAL, even when the link doesn't, so what was found before editions counted is looked for again. Spotify can use an
    // album and the recording's code to find a song that's missing by name.
    let edition = |more: &[&Option<String>]| {
        ["edition".to_string(), is_explicit(song).to_string()].into_iter().chain(more.iter().map(|more| text(more))).collect::<Vec<_>>()
    };
    match (target, song.item) {
        (Some(Service::Spotify), _) => parts.extend(edition(&[&song.isrc, &song.album])),
        (Some(Service::Tidal), ItemType::Track) => parts.extend(edition(&[&song.isrc])),
        (Some(Service::Deezer), ItemType::Album) => parts.extend(edition(&[&song.release_type])),
        (Some(Service::Tidal), ItemType::Album) => {
            parts.extend(edition(&[&song.upc]));
            parts.extend(song.release_type.as_ref().map(|kind| format!("kind={kind}")));
        }
        _ => {}
    }
    parts.join("|")
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::kept::tests::Paper;

    const HALF_AN_HOUR: u64 = 30 * 60 * 1000;
    const START: u64 = 100_000;

    fn found(url: &str, is_lasting: bool) -> Match {
        Match::Found { url: url.to_string(), is_lasting }
    }

    fn retry(held_at_ms: Option<u64>) -> Option<Retry> {
        Some(Retry { held_at_ms })
    }

    /// What a lookup finds while a store that could have named the song is down.
    fn unsure(found: Match) -> Looked {
        Looked { found, is_unsure: true, ..Looked::default() }
    }

    fn nameless(found: Match) -> Looked {
        Looked { waits_for_names: true, ..unsure(found) }
    }

    /// The app started again, with what it had on paper.
    fn restarted(paper: &Arc<Paper>, now: u64) -> Memory {
        Memory::on(Some(paper.clone()), now)
    }

    fn previous(retry: Option<Retry>, url: Option<&str>) -> Option<Saved> {
        Some(Saved { url: url.map(str::to_string), retry })
    }

    /// One lookup: what it comes to, or none when it would have asked the services for more than what `looked` says.
    fn look(memory: &mut Memory, previous: Option<Saved>, now: u64, looked: Option<Looked>) -> Option<Lookup> {
        match memory.before("song", previous, HALF_AN_HOUR, now) {
            Ok(lookup) => looked.is_none().then_some(lookup),
            Err(before) => looked.map(|looked| memory.after("song", before, looked, now)),
        }
    }

    #[test]
    fn whats_found_is_remembered_for_good_and_a_miss_for_a_while() {
        let paper = Arc::new(Paper::default());
        let mut memory = restarted(&paper, START);
        assert_eq!(look(&mut memory, None, START, Some(Match::Missing.into())), Some(Match::Missing.into()));
        assert_eq!(look(&mut memory, None, START + HALF_AN_HOUR - 1, None), Some(Match::Missing.into()));
        // No answer isn't remembered.
        let later = START + HALF_AN_HOUR;
        assert_eq!(look(&mut memory, None, later, Some(Match::Failed.into())), Some(Match::Failed.into()));
        assert_eq!(
            look(&mut memory, None, later, Some(found("https://a.b/own", true).into())),
            Some(found("https://a.b/own", true).into())
        );
        assert_eq!(look(&mut memory, None, later, None), Some(found("https://a.b/own", true).into()));
        assert_eq!(look(&mut restarted(&paper, later), None, later, None), Some(found("https://a.b/own", true).into()));
        // Without a shelf, only a miss is.
        let mut forgetful = Memory::default();
        assert_eq!(
            look(&mut forgetful, None, START, Some(found("https://a.b/own", true).into())),
            Some(found("https://a.b/own", true).into())
        );
        assert_eq!(look(&mut forgetful, None, START, Some(Match::Missing.into())), Some(Match::Missing.into()));
    }

    #[test]
    fn what_isnt_found_doesnt_fill_the_memory() {
        let mut memory = Memory::default();
        let mut look_for = |key: usize, looked: fn() -> Looked| {
            let key = key.to_string();
            if let Err(before) = memory.before(&key, None, HALF_AN_HOUR, START) {
                memory.after(&key, before, looked(), START);
            }
            (memory.missing.len(), memory.unsure.len())
        };
        let missing: fn() -> Looked = || Match::Missing.into();
        let down: fn() -> Looked = || unsure(Match::Missing);
        assert_eq!((0..MOST).map(|key| look_for(key, missing)).last(), Some((MOST, 0)));
        assert_eq!(look_for(MOST, missing), (1, 0));
        assert_eq!((MOST + 1..=2 * MOST).map(|key| look_for(key, down)).last(), Some((1, MOST)));
        assert_eq!(look_for(0, down), (1, 1));
        // Nor is what's found since still missing.
        assert_eq!(look_for(1, missing), (2, 1));
        let Err(before) = memory.before("1", previous(retry(None), None), HALF_AN_HOUR, START) else { panic!("it's looked for") };
        memory.after("1", before, found("https://a.b/own", true).into(), START);
        assert_eq!(memory.missing.len(), 1);
    }

    #[test]
    fn what_waits_for_names_doesnt_fill_the_memory() {
        let mut memory = Memory::default();
        let mut wait_for = |key: usize, held_at: Option<u64>| {
            let key = key.to_string();
            if let Err(before) = memory.before(&key, held_at.and_then(|at| previous(retry(Some(at)), None)), HALF_AN_HOUR, START) {
                memory.after(&key, before, nameless(found("https://a.b/fan", false)), START);
            }
            memory.holds.len()
        };
        assert_eq!((0..MOST).map(|key| wait_for(key, None)).last(), Some(MOST));
        assert_eq!(wait_for(MOST, None), 1);
        // Nor what was waited for before the app started again.
        assert_eq!((MOST + 1..2 * MOST).map(|key| wait_for(key, Some(START))).last(), Some(MOST));
        assert_eq!(wait_for(2 * MOST - 1, Some(START)), MOST);
        assert_eq!(wait_for(2 * MOST, Some(START)), 1);
    }

    #[test]
    fn a_miss_with_the_clock_set_back_is_looked_for_again() {
        let mut memory = Memory::default();
        look(&mut memory, None, START, Some(Match::Missing.into()));
        assert_eq!(look(&mut memory, None, START - 1, Some(Match::Missing.into())), Some(Match::Missing.into()));
    }

    #[test]
    fn a_store_gets_one_hold_even_across_restarts() {
        let paper = Arc::new(Paper::default());
        let hold = Some(waiting(START));
        assert_eq!(look(&mut restarted(&paper, START), None, START, Some(nameless(found("https://a.b/fan", false)))), hold);
        let almost = START + UNSURE_FOR_MS - 1;
        assert_eq!(look(&mut restarted(&paper, almost), None, almost, None), hold);
        // After it, the upload opens, to be tried again later.
        let over = START + UNSURE_FOR_MS;
        let upload = Some(Lookup { found: found("https://a.b/fan", false), retry: retry(Some(START)) });
        assert_eq!(look(&mut restarted(&paper, over), None, over, Some(nameless(found("https://a.b/fan", false)))), upload);
        // Another upload found later doesn't take its place while the store is still down.
        let later = START + 60 * 60_000;
        assert_eq!(look(&mut restarted(&paper, later), None, later, Some(nameless(found("https://a.b/other", false)))), upload);
        // Once it answers, the artist's own does.
        assert_eq!(
            look(&mut restarted(&paper, later), None, later, Some(found("https://a.b/own", true).into())),
            Some(found("https://a.b/own", true).into())
        );
        assert_eq!(
            look(&mut restarted(&paper, later), previous(retry(Some(START)), Some("https://a.b/fan")), later, None),
            Some(found("https://a.b/own", true).into())
        );
    }

    #[test]
    fn a_hold_that_ended_isnt_given_again_when_another_lookup_forgot_it() {
        let mut memory = Memory::default();
        let over = START + UNSURE_FOR_MS;
        let mut out = || memory.before("song", previous(retry(Some(START)), None), HALF_AN_HOUR, over).err();
        let lookups = [out(), out()].into_iter().flatten();
        let told = [Match::Missing.into(), nameless(Match::Missing)];
        let answers: Vec<Lookup> = lookups.zip(told).map(|(before, looked)| memory.after("song", before, looked, over)).collect();
        assert_eq!(answers, [Match::Missing.into(), Lookup { found: Match::Missing, retry: retry(Some(START)) }]);
    }

    #[test]
    fn a_hold_ends_as_planned_with_the_clock_set_back() {
        let paper = Arc::new(Paper::default());
        look(&mut restarted(&paper, START), None, START, Some(nameless(Match::Missing)));
        let back = START - 60_000;
        // Whoever asks still has the hold from before the change.
        let asked = || previous(retry(Some(START)), None);
        assert_eq!(look(&mut restarted(&paper, back), asked(), back, None), Some(waiting(back)));
        for gone in [10_000, 20_000] {
            assert_eq!(look(&mut restarted(&paper, back + gone), asked(), back + gone, None), Some(waiting(back)));
        }
        let over = back + UNSURE_FOR_MS;
        let upload = Some(Lookup { found: found("https://a.b/fan", false), retry: retry(Some(back)) });
        assert_eq!(look(&mut restarted(&paper, over), asked(), over, Some(nameless(found("https://a.b/fan", false)))), upload);
    }

    #[test]
    fn a_hold_whoever_asks_has_needs_no_write() {
        let paper = Arc::new(Paper::default());
        let now = START + 5_000;
        assert_eq!(look(&mut restarted(&paper, now), previous(retry(Some(START)), None), now, None), Some(waiting(START)));
        assert_eq!(paper.take(), None);
        // With the upload it left, there's nothing to wait for.
        let asked = previous(retry(Some(START)), Some("https://a.b/fan"));
        let upload = Some(Lookup { found: found("https://a.b/fan", false), retry: retry(Some(START)) });
        assert_eq!(look(&mut restarted(&paper, now), asked, now, Some(Match::Failed.into())), upload);
    }

    #[test]
    fn whats_found_for_now_is_held_a_while_and_kept_to_be_tried_again() {
        let paper = Arc::new(Paper::default());
        let mut memory = restarted(&paper, START);
        let upload = Some(Lookup { found: found("https://a.b/fan", false), retry: retry(None) });
        assert_eq!(look(&mut memory, None, START, Some(unsure(found("https://a.b/fan", false)))), upload);
        assert_eq!(look(&mut memory, None, START + UNSURE_FOR_MS - 1, None), upload);
        // A service down keeps it, too.
        assert_eq!(look(&mut memory, None, START + UNSURE_FOR_MS, Some(Match::Failed.into())), upload);
        // Recent supplies it when what's kept was cleared.
        let asked = previous(retry(None), Some("https://a.b/fan"));
        assert_eq!(look(&mut Memory::default(), asked, START, Some(Match::Failed.into())), upload);
        // A store that answers and has none of it ends the retries.
        let over = START + UNSURE_FOR_MS;
        assert_eq!(look(&mut memory, None, over, Some(Match::Missing.into())), Some(Match::Missing.into()));
        assert_eq!(look(&mut restarted(&paper, over), None, over, Some(Match::Failed.into())), Some(Match::Failed.into()));
    }

    #[test]
    fn a_miss_while_a_store_is_down_is_no_miss() {
        let mut memory = Memory::default();
        let failed = Some(Match::Failed.into());
        assert_eq!(look(&mut memory, None, START, Some(unsure(Match::Failed))), failed);
        assert_eq!(look(&mut memory, None, START + UNSURE_FOR_MS - 1, None), failed);
        assert_eq!(look(&mut memory, None, START + UNSURE_FOR_MS, Some(unsure(Match::Failed))), failed);
    }

    #[test]
    fn a_store_that_comes_back_only_in_part_gives_the_artists_video_after_an_outage() {
        let late = || Looked { artist_video: Some("https://a.b/own".to_string()), ..found("https://a.b/closer", true).into() };
        assert_eq!(look(&mut Memory::default(), None, START, Some(late())), Some(found("https://a.b/closer", true).into()));
        let mut memory = Memory::default();
        look(&mut memory, None, START, Some(unsure(found("https://a.b/fan", false))));
        assert_eq!(look(&mut memory, None, START + UNSURE_FOR_MS, Some(late())), Some(found("https://a.b/own", true).into()));
    }

    #[test]
    fn an_upload_found_earlier_opens_when_the_store_is_down_again() {
        // Found for now without waiting for names, then a lookup that would wait for them.
        let mut memory = Memory::default();
        look(&mut memory, None, START, Some(unsure(found("https://a.b/fan", false))));
        let upload = Some(Lookup { found: found("https://a.b/fan", false), retry: retry(None) });
        assert_eq!(look(&mut memory, None, START + UNSURE_FOR_MS, Some(nameless(found("https://a.b/other", false)))), upload);
        // One that found nothing leaves nothing to open.
        let mut memory = Memory::default();
        look(&mut memory, None, START, Some(unsure(Match::Failed)));
        let now = START + UNSURE_FOR_MS;
        assert_eq!(look(&mut memory, None, now, Some(nameless(found("https://a.b/other", false)))), Some(waiting(now)));
    }

    #[test]
    fn audio_found_again_beats_a_video_kept_for_now() {
        let mut memory = Memory::default();
        let video = previous(retry(None), Some("https://a.b/video"));
        let audio = Looked { is_audio: true, ..unsure(found("https://a.b/audio", false)) };
        assert_eq!(
            look(&mut memory, video, START, Some(audio)),
            Some(Lookup { found: found("https://a.b/audio", false), retry: retry(None) })
        );
    }

    #[test]
    fn a_late_lookup_keeps_what_another_saved_meanwhile() {
        let paper = Arc::new(Paper::default());
        let mut memory = restarted(&paper, START);
        let mut late = || memory.before("song", None, HALF_AN_HOUR, START).err();
        let (Some(first), Some(second), Some(third)) = (late(), late(), late()) else { panic!("something was remembered") };
        let hold = memory.after("song", first, nameless(Match::Missing), START);
        assert_eq!(hold, waiting(START));
        // One that failed, and one that would start a hold of its own, share the one saved.
        assert_eq!(memory.after("song", second, Match::Failed.into(), START + 10), hold);
        assert_eq!(memory.after("song", third, nameless(found("https://a.b/fan", false)), START + 10), hold);
        // The artist's video, once saved, stays.
        let asked = previous(retry(Some(4_000)), Some("https://a.b/fan"));
        let Err(late) = memory.before("song", asked, HALF_AN_HOUR, START + 20) else { panic!("something was remembered") };
        let over = START + UNSURE_FOR_MS;
        assert_eq!(look(&mut memory, None, over, Some(found("https://a.b/own", true).into())), Some(found("https://a.b/own", true).into()));
        assert_eq!(memory.after("song", late, unsure(found("https://a.b/fan", false)), over), found("https://a.b/own", true).into());
    }

    #[test]
    fn an_answer_is_kept_with_the_days_its_used_on() {
        let day = |day: u64| day * DAY_MS + 5;
        let paper = Arc::new(Paper::default());
        let mut memory = restarted(&paper, day(10));
        look(&mut memory, None, day(10), Some(found("https://a.b/own", true).into()));
        assert_eq!(paper.take().as_deref(), Some(r#"[["song","https://a.b/own",1,10,[]]]"#));
        look(&mut memory, None, day(12), None);
        assert_eq!(paper.take().as_deref(), Some(r#"[["song","https://a.b/own",2,12,[]]]"#));
        // One kept before days counted was last used today.
        let paper = Paper::saying(r#"[["song","https://a.b/own"]]"#);
        look(&mut restarted(&paper, day(20)), None, day(20), None);
        assert_eq!(paper.take().as_deref(), Some(r#"[["song","https://a.b/own",1,20,[]]]"#));
    }

    #[test]
    fn a_kept_answer_reads_back_as_it_was_written() {
        let url = Some("https://tidal.com/browse/track/1".to_string());
        for saved in [
            Saved { url: url.clone(), retry: None },
            Saved { url: url.clone(), retry: retry(None) },
            Saved { url, retry: retry(Some(4_000)) },
            Saved { url: None, retry: retry(Some(4_000)) },
        ] {
            assert_eq!(Saved::read(&saved.written()), Some(saved));
        }
        assert_eq!(Saved::read(r#"{"heldAtMs":-1,"url":""}"#), Some(Saved { url: None, retry: retry(None) }));
        assert_eq!(Saved::read("{"), None);
        assert_eq!(Saved::default().written(), "");
    }

    #[test]
    fn whats_kept_and_is_no_web_address_is_looked_for_again() {
        for kept in ["file:///etc/passwd", "own", "", r#"{\"url\":\"file:///etc/passwd\"}"#] {
            let paper = Paper::saying(&format!(r#"[["song","{kept}"]]"#));
            let own = found("https://a.b/own", true);
            assert_eq!(look(&mut restarted(&paper, START), None, START, Some(own.clone().into())), Some(own.into()), "{kept}");
        }
    }
}
