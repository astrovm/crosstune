//! What Apple Music and Deezer call a song, to know its rows on YouTube Music by.

use super::judge::{DeezerName, Edition, Judge, Names};
use super::recordings::{Recording, asks_for_disco, is_live_album, is_live_release, takes_of_album};
use super::rows::Row;
use super::same::{
    SAME_RECORDING_MS, album_key, by_whole_credit, is_as_long, is_credited_to_a_part, is_same_recording_length, lead_artists, link_length,
    matches, matches_loosely, of_whole_credit, whole_credit,
};
use super::scripts::has_latin;
use super::search::Search;
use super::songs::{is_plain, only};
use crate::Song;
use crate::json::Json;
use crate::names::{artist_names, artists, home_store, same, same_artist, same_version, says_another_version, stores_writing};
use crate::pages::{apple_explicitness, deezer_title};
use crate::services::{ItemType, search_query};
use crate::takes::{Take, says_live};
use crate::text::{is_blank, normalize, trim};
use crate::web::{address, host, segments};
use crate::web_access::Trouble;
use futures_util::future::{join, join_all};
use serde_json::Value;
use std::collections::{BTreeSet, HashMap};
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::{Arc, Mutex, PoisonError};

/// Apple Music stores that write names as they are in Japanese, Korean and Chinese.
const NAMING_STORES: [&str; 5] = ["JP", "KR", "TW", "HK", "CN"];

/// Whether one of the stores asked failed to answer.
#[derive(Default)]
pub(super) struct Failed(AtomicBool);

impl Failed {
    fn set(&self) {
        self.0.store(true, Ordering::Relaxed);
    }

    pub(super) fn get(&self) -> bool {
        self.0.load(Ordering::Relaxed)
    }

    /// What was found, or none when it failed, so one of many asked at once doesn't sink the rest.
    fn or_none<T>(&self, found: Result<Option<T>, Trouble>) -> Option<T> {
        found.unwrap_or_else(|_| {
            self.set();
            None
        })
    }
}

/// A search for a song in Apple's stores, with what each of them turned up, so its names there aren't looked up again.
#[derive(Default)]
pub(super) struct AppleSearch {
    pub(super) failed: Failed,
    results: Mutex<HashMap<String, Arc<Vec<Value>>>>,
    /// Artists a store that didn't answer may have named as the link does.
    unconfirmed: Mutex<BTreeSet<String>>,
}

impl AppleSearch {
    fn keep(&self, store: &str, results: Arc<Vec<Value>>) {
        self.results.lock().unwrap_or_else(PoisonError::into_inner).insert(store.to_string(), results);
    }

    fn found(&self, store: &str, id: u64) -> Option<Value> {
        let results = self.results.lock().unwrap_or_else(PoisonError::into_inner);
        results.get(store)?.iter().find(|song| track_id(song) == Some(id)).cloned()
    }

    fn doubt(&self, artist: &str) {
        self.failed.set();
        self.unconfirmed.lock().unwrap_or_else(PoisonError::into_inner).insert(normalize(artist));
    }
}

/// The song Apple has, and all its editions in the same store: its album's take, its single's, its remasters.
pub(super) struct AppleSong {
    song: Value,
    pub(super) editions: Vec<Value>,
    /// The song's rows in the stores that name it, when they were asked already, and whether each failed.
    translations: Option<Vec<(Option<Value>, bool)>>,
}

fn track_id(song: &Value) -> Option<u64> {
    song.positive("trackId")
}

fn track_length(song: &Value) -> Option<u64> {
    song.positive("trackTimeMillis")
}

/// A length a song without one goes by where one is needed.
fn time(song: &Value) -> Option<u64> {
    Some(track_length(song).unwrap_or(0))
}

fn track(song: &Value) -> String {
    song.text("trackName")
}

fn credit(song: &Value) -> String {
    song.text("artistName")
}

fn collection(song: &Value) -> String {
    song.text("collectionName")
}

fn is_the_song(song: &Song, result: &Value) -> bool {
    matches(song, &track(result), &credit(result), track_length(result))
}

fn fits(song: &Song, edition: &Value) -> bool {
    link_length(song).is_none_or(|length| is_same_recording_length(time(edition), length))
}

fn says_another(song: &Song, name: &str) -> bool {
    says_another_version(name, &song.title, &song.artist, true)
}

/// Whether one of Apple's lookups of a song in other stores credits it to the link's own artist, by the rule the rows go by:
/// "コルボランタン" holds a later name of "偽バンド＆コルボラン", which proves nothing.
fn is_named_by_the_artist(names: &[(Option<Value>, bool)], artist: &str) -> bool {
    names.iter().filter_map(|(name, _)| name.as_ref()).any(|name| same_artist(&credit(name), artist))
}

/// The stores to ask what they call a song. And the US store, in Latin letters as YouTube Music writes it, when another found
/// it under a name in another script: Japan's finds Lemon by 米津玄師, which only the US store names Kenshi Yonezu.
fn naming_stores(song: &Value) -> Vec<&'static str> {
    let is_foreign = !stores_writing(&(track(song) + &credit(song))).is_empty();
    NAMING_STORES.into_iter().chain(is_foreign.then_some("US")).collect()
}

/// Whether a song is the link's, named in Latin letters where it's given in another script, as Korea's store names ILLIT
/// 아일릿: the same title, by an artist the store writes otherwise, and as long.
fn is_in_latin_letters(song: &Song, result: &Value) -> bool {
    link_length(song).is_some_and(|length| {
        !artists(&song.artist).is_empty()
            && !has_latin(&song.artist)
            && same_version(&song.title, &track(result), "")
            && time(result).is_some_and(|time| time.abs_diff(length) <= SAME_RECORDING_MS)
    })
}

/// Whether an artist's page, by its name or its address, is this artist's.
fn is_page_of(page: &Value, id: u64, artist: &str) -> bool {
    let leads = lead_artists(artist, None);
    if page.positive("artistId") != Some(id) {
        return false;
    }
    if leads.contains(&normalize(&credit(page))) {
        return true;
    }
    address(&page.text("artistLinkUrl")).is_some_and(|url| {
        host(&url) == "music.apple.com"
            && matches!(segments(&url).as_slice(), [_, kind, name, last] if kind == "artist" && *last == id.to_string() && leads.contains(&normalize(name)))
    })
}

/// The one of several editions as long as a link whose title names no version.
fn linked_edition(song: &Song, editions: &[Value]) -> Option<Edition> {
    let length = link_length(song).filter(|_| is_plain(song))?;
    let named: Vec<&Value> = editions.iter().filter(|edition| is_the_song(song, edition)).collect();
    // An edition Apple lists without a length, as a live album's may be, is still another edition: the link's length names
    // the one that has it.
    let chosen = only(named.iter().filter(|edition| is_same_recording_length(time(edition), length))).filter(|_| named.len() > 1)?;
    let (title, album) = (track(chosen), collection(chosen));
    Recording::of(&song.title).is_no_rerecording(&title, &album).then(|| edition_of(chosen))
}

fn edition_of(song: &Value) -> Edition {
    let title = track(song);
    Edition { length: track_length(song).unwrap_or(0), live: says_live(&title) || is_live_album(&collection(song), &title, &credit(song)) }
}

/// Whether Apple's editions of the song as long as the link are all explicit, or all clean.
pub(super) fn explicitness(song: &Song, editions: &[Value]) -> Option<bool> {
    let known = editions.iter().filter(|edition| is_the_song(song, edition) && fits(song, edition));
    only(known.filter_map(|edition| apple_explicitness(&edition.text("trackExplicitness"))).collect::<BTreeSet<_>>())
}

/// The recordings that are the song, by their IDs on Apple Music.
fn recording_ids(song: &Song, found: Option<&AppleSong>) -> BTreeSet<u64> {
    let Some((found, proved)) = found.and_then(|found| Some((found, Some(&found.song).filter(|proved| is_the_song(song, proved))?))) else {
        return BTreeSet::new();
    };
    let length = link_length(song).or_else(|| time(proved)).unwrap_or(0);
    let is_it = |edition: &&Value| {
        is_same_recording_length(time(edition), length) && !says_another(song, &track(edition)) && !says_another(song, &collection(edition))
    };
    [proved].into_iter().chain(found.editions.iter().filter(is_it)).filter_map(track_id).collect()
}

/// The takes the albums Apple has the song on say. Only a matching edition can tell us the take. The link's own album counts
/// too.
fn takes_on_albums(song: &Song, editions: &[Value]) -> BTreeSet<Take> {
    let album = song.album.as_deref().unwrap_or_default();
    let on_apple = editions.iter().filter(|edition| fits(song, edition));
    let mut takes: BTreeSet<Take> =
        on_apple.flat_map(|edition| takes_of_album(&collection(edition), &track(edition), &credit(edition))).collect();
    takes.extend(takes_of_album(album, &song.title, &song.artist));
    if is_live_release(album, &song.title, &song.artist) {
        takes.insert(Take::Live);
    }
    takes
}

fn edition_album(song: &Song, editions: &[Value]) -> Option<String> {
    let albums: Vec<String> = editions.iter().filter(|edition| fits(song, edition)).map(collection).collect();
    let keys: BTreeSet<String> = albums.iter().map(|album| album_key(album)).collect();
    albums.into_iter().next().filter(|album| keys.len() == 1 && !album.chars().all(is_blank))
}

fn names_various(artist: &str) -> bool {
    artists(artist).contains("variousartists")
}

/// Whether a name is several artists'.
fn is_collaboration(name: &str) -> bool {
    name.contains([',', '+', '&']) || artist_names(name) != [trim(name)]
}

/// Deezer's length of a song, in milliseconds: it gives seconds.
pub(super) fn deezer_length(song: &Value) -> Option<u64> {
    Some(song.positive("duration").unwrap_or(0) * 1000)
}

pub(super) fn deezer_artist(song: &Value) -> String {
    song["artist"].text("name")
}

impl Search {
    /// The song on Apple Music, by its name, or one of the same name and artist with a tag, as "(with Delon)". A store may only
    /// have it in another script, as Argentina's has 夜に駆ける, so the US store, which names it in Latin letters too, is asked
    /// when this one has no match or its search fails; and last, at once, for a song named in Chinese, Japanese or Korean, the
    /// stores that name it as its own country does, as only Taiwan's credits 光年之外 to 鄧紫棋, where the rest say G.E.M.
    pub(super) async fn apple_song(&self, song: &Song, search: &AppleSearch, whole: Option<&str>) -> Option<AppleSong> {
        let own = self.country.as_deref();
        for store in std::iter::once(own).chain((own != Some("US")).then_some(Some("US"))) {
            if let Some(found) = self.apple_song_in(song, store, search, whole).await {
                return Some(found);
            }
        }
        home_store(&format!("{}{}", song.title, song.artist))?;
        let others = NAMING_STORES.into_iter().filter(|store| own != Some(store));
        join_all(others.map(|store| self.apple_song_in(song, Some(store), search, whole))).await.into_iter().flatten().next()
    }

    /// The song in one store. Of those by its name, one by all of its credit, when a row or Apple has one.
    pub(super) async fn apple_song_in(
        &self,
        song: &Song,
        store: Option<&str>,
        search: &AppleSearch,
        whole: Option<&str>,
    ) -> Option<AppleSong> {
        // A store that doesn't exist, as Iran's or Cuba's, is answered 400: a store with nothing, as that is no failure that
        // asking again would mend.
        let results = match self.search_apple(&search_query(song), "song", store).await {
            Err(Trouble::Refused(400)) => Ok(Vec::new()),
            found => found,
        };
        let results = search.failed.or_none(results.map(Some)).map(Arc::new)?;
        search.keep(store.unwrap_or("US"), results.clone());
        let is_named: Vec<bool> = results.iter().map(|result| is_the_song(song, result)).collect();
        let matched: Vec<&Value> = results.iter().zip(&is_named).filter(|(_, named)| **named).map(|(result, _)| result).collect();
        let as_long = matched.iter().filter(|result| is_as_long(song, time(result))).map(|result| credit(result));
        let whole = whole.map(str::to_string).or_else(|| whole_credit(song, as_long));
        let named = of_whole_credit(matched, whole.as_deref(), |result| credit(result));
        // With none named, any found by name were ruled out by all of the credit, and aren't taken back as loosely named: "DC"
        // is no name of an "AC/DC" song's. Nor, with all of it known as one name, is any credited to a part of it.
        let is_left = |(result, named): &(&Value, &bool)| !**named && !is_credited_to_a_part(song, &credit(result), whole.as_deref());
        let left: Vec<&Value> = results.iter().zip(&is_named).filter(is_left).map(|(result, _)| result).collect();
        let is_loose = |result: &&&Value| {
            matches_loosely(song, &track(result), &credit(result), track_length(result)) && !says_another(song, &track(result))
        };
        if let Some(found) = named.first().or_else(|| left.iter().find(is_loose)).copied() {
            let others = named.iter().filter(|other| !std::ptr::eq(**other, found)).map(|other| (*other).clone());
            return Some(AppleSong {
                song: found.clone(),
                editions: std::iter::once(found.clone()).chain(others).collect(),
                translations: None,
            });
        }
        let alone = |found: &Value, translations| AppleSong { song: found.clone(), editions: vec![found.clone()], translations };
        if let Some((found, names)) = self.romanized_song(song, &left, search).await {
            return Some(alone(found, Some(names)));
        }
        // One in Latin letters was looked for in every store already.
        let found = *left.iter().find(|result| fits(song, result)).filter(|result| !is_in_latin_letters(song, result))?;
        let is_it = self.is_named_at_home(song, found, search).await;
        search.failed.or_none(is_it.map(Some))?.then(|| alone(found, None))
    }

    /// Title and duration narrow the search. Only the same track or artist in another store can confirm the credit.
    async fn romanized_song<'v>(
        &self,
        song: &Song,
        left: &[&'v Value],
        search: &AppleSearch,
    ) -> Option<(&'v Value, Vec<(Option<Value>, bool)>)> {
        for candidate in left.iter().filter(|candidate| is_in_latin_letters(song, candidate)) {
            let Some(id) = track_id(candidate) else { continue };
            let names = self.names_in(&naming_stores(candidate), id, search).await;
            let profile = Failed::default();
            if is_named_by_the_artist(&names, &song.artist) {
                return Some((candidate, names));
            }
            if let Some(artist) = candidate.positive("artistId")
                && self.is_artist_at_home(&song.artist, artist, &profile).await
            {
                return Some((candidate, names));
            }
            // A store that didn't answer may have the only credit in the link's script. Try again later.
            if profile.get() || names.iter().any(|(_, failed)| *failed) {
                search.doubt(&credit(candidate));
            }
        }
        None
    }

    /// Whether a song, under other names, is the link's: what the store of the country that writes those names calls it, as
    /// Korea's calls ILLIT's You're Under Arrest 체포하겠어, by 아일릿.
    async fn is_named_at_home(&self, song: &Song, result: &Value, search: &AppleSearch) -> Result<bool, Trouble> {
        let Some(store) = home_store(&format!("{}{}", song.title, song.artist)) else { return Ok(false) };
        let home = self.track_in(track_id(result).unwrap_or(0), store, search).await?;
        // As the rows go by, so "コルボランタン" is no lead of "偽バンド feat. コルボラン".
        Ok(home.is_some_and(|home| same(&track(&home), &song.title) && same_artist(&credit(&home), &song.artist)))
    }

    /// A song's row in each of the stores: the one its search turned up, or else its lookup there; and whether that failed.
    async fn names_in(&self, stores: &[&str], id: u64, search: &AppleSearch) -> Vec<(Option<Value>, bool)> {
        join_all(stores.iter().map(async |store| {
            let found = self.track_in(id, store, search).await;
            let failed = found.is_err();
            (found.unwrap_or_default(), failed)
        }))
        .await
    }

    async fn track_in(&self, id: u64, store: &str, search: &AppleSearch) -> Result<Option<Value>, Trouble> {
        if let Some(found) = search.found(store, id) {
            return Ok(Some(found));
        }
        Ok(self.apple_lookup(id, store).await?.filter(|song| track_id(song) == Some(id)))
    }

    async fn apple_lookup(&self, id: u64, store: &str) -> Result<Option<Value>, Trouble> {
        let found = self.get("https://itunes.apple.com/lookup", &[("id", &id.to_string()), ("country", store)]).await;
        match found {
            Ok(found) => Ok(found["results"].get(0).filter(|first| first.is_object()).cloned()),
            Err(Trouble::Refused(400)) => Ok(None),
            Err(trouble) => Err(trouble),
        }
    }

    /// Whether a store that writes the artist's name in its own script names the artist of this ID so. A store can lack the
    /// song but still name the same artist: its page can say 高橋洋子 where its credit says Yoko Takahashi.
    pub(super) async fn is_artist_at_home(&self, artist: &str, id: u64, failed: &Failed) -> bool {
        let pages = join_all(stores_writing(artist).into_iter().map(|store| self.apple_lookup(id, store))).await;
        pages.into_iter().filter_map(|page| failed.or_none(page)).filter(|page| is_page_of(page, id, artist)).count() > 0
    }

    /// The song's [`Names`]. They're complete unless a store that could still name it failed: a search, when no store found the
    /// song; a lookup in the US store, which writes names in Latin letters, or in the store of the country the song's names are
    /// written in, as YouTube Music writes its rows either way; or Deezer, when the length isn't known elsewhere. Japan's lookup
    /// of a Korean song failing loses no name a row would have.
    pub(super) async fn names_of(&self, song: &Song, whole: Option<String>) -> Names {
        let search = AppleSearch::default();
        let found = self.apple_song(song, &search, whole.as_deref()).await;
        let editions = found.as_ref().map_or(&[][..], |found| &found.editions);
        let mut names = Names {
            titles: vec![song.title.clone()],
            artists: vec![song.artist.clone()],
            lengths: editions.iter().filter_map(track_length).collect(),
            requested_title: song.title.clone(),
            requested_artist: song.artist.clone(),
            linked_edition: linked_edition(song, editions),
            is_on_apple: found.is_some(),
            apple_ids: recording_ids(song, found.as_ref()),
            is_edition_ambiguous: link_length(song).is_some()
                && editions.iter().filter(|edition| fits(song, edition)).map(track_id).collect::<BTreeSet<_>>().len() > 1,
            primary_edition: found
                .as_ref()
                .filter(|found| is_the_song(song, &found.song) && track_length(&found.song).is_some())
                .map(|found| edition_of(&found.song)),
            explicit: explicitness(song, editions),
            takes_on_album: takes_on_albums(song, editions),
            edition_album: edition_album(song, editions),
            whole_credit: whole,
            apple_artist: found.as_ref().and_then(|found| found.song.positive("artistId")),
            ..Names::default()
        };
        let mut is_linked = false;
        if let Some((found, id)) = found.as_ref().and_then(|found| Some((found, track_id(&found.song)?))) {
            // A store whose search already turned the song up isn't asked again.
            let stores = naming_stores(&found.song);
            let elsewhere = match &found.translations {
                Some(translations) => translations.clone(),
                None => self.names_in(&stores, id, &search).await,
            };
            is_linked = is_named_by_the_artist(&elsewhere, &song.artist);
            names.japanese_title =
                elsewhere.first().and_then(|(name, _)| name.as_ref()).map(track).filter(|title| !title.chars().all(is_blank));
            for name in std::iter::once(&found.song).chain(elsewhere.iter().filter_map(|(name, _)| name.as_ref())) {
                let Some(title) = name.filled("trackName") else { continue };
                add(&mut names.titles, title);
                if let Some(artist) = name.filled("artistName") {
                    add(&mut names.artists, artist);
                }
            }
            names.unanswered = stores.into_iter().zip(&elsewhere).filter(|(_, (_, failed))| *failed).map(|(store, _)| store).collect();
        }
        let is_the_album = |edition: &&Value| {
            (is_the_song(song, edition) || is_linked && same_version(&song.title, &track(edition), "")) && fits(song, edition)
        };
        names.corroborating_album = only(editions).filter(is_the_album).map(collection).filter(|album| !album.chars().all(is_blank));
        // A later search can find the native credit without supplying the missing spelling YouTube uses.
        let known: BTreeSet<String> = names.artists.iter().map(|artist| normalize(artist)).collect();
        let doubts = search.unconfirmed.lock().unwrap_or_else(PoisonError::into_inner).clone();
        names.search_failed = search.failed.get() && (found.is_none() || !known.is_superset(&doubts));
        let homes = stores_writing(&(names.titles.concat() + &names.artists.concat()));
        names.complete = !names.search_failed && !names.unanswered.iter().any(|store| *store == "US" || homes.contains(store));
        names.read()
    }

    /// Names Deezer has, asked for only after those already known can't prove a row or the artist's own video.
    pub(super) async fn with_deezer_names(&self, judge: Judge<'_>, rows: &[Row]) -> Names {
        let (song, mut names) = (judge.asked.song, judge.names.clone());
        let has_songs = rows.iter().any(|row| row.id.is_some() && row.length.is_some());
        let is_unsure = || !judge.has_another_name_for_the_artist() || !names.complete || !judge.asked.indistinguishable(rows).is_empty();
        let needs_artist = has_songs && !song.artist.chars().all(is_blank) && is_unsure();
        if !needs_artist && !names.lengths.is_empty() {
            return names;
        }
        let query = search_query(song);
        let artists_named = async { if needs_artist { self.search_deezer("artist", &song.artist).await } else { Ok(Vec::new()) } };
        let (tracks, artists_named) = join(self.search_deezer("track", &query), artists_named).await;
        names.complete &= tracks.is_ok() && artists_named.is_ok();
        let (tracks, artists_named) = (tracks.unwrap_or_default(), artists_named.unwrap_or_default());
        if names.lengths.is_empty() {
            names.lengths.extend(self.length_on_deezer(judge, &tracks));
        }
        // Without another length, only lengths belonging to the identified artist and title are kept.
        let mut known: Vec<u64> = judge.asked.length.into_iter().chain(names.lengths.iter().copied()).collect();
        if known.is_empty() {
            known = tracks.iter().filter_map(deezer_length).collect();
        }
        let first = artists_named.first().map(|artist| artist.text("name")).unwrap_or_default();
        let found = deezer_names(judge, &tracks, &known, artists_named.first());
        if !found.is_empty() {
            match self.is_deezers_artist(&song.artist, &first).await {
                Some(true) => names.deezer = found,
                Some(false) => {}
                None => names.complete = false,
            }
        }
        if names.lengths.is_empty() {
            names.lengths = names.deezer.iter().map(|name| name.length).collect();
        }
        names
    }

    /// Whether Deezer's first artist for a name is theirs, by the rule the rows go by: "Corvo Lantern" is no lead of "Fake Band
    /// feat. Corvo". A missing alias answer is uncertain; an empty one rules out the alias.
    async fn is_deezers_artist(&self, artist: &str, found: &str) -> Option<bool> {
        if found.chars().all(is_blank) {
            return Some(false);
        }
        if same_artist(artist, found) {
            return Some(true);
        }
        let aliases = self.within(self.waits.aliases_ms, self.directory.artist_aliases(artist)).await.flatten()?;
        Some(aliases.iter().any(|alias| same_artist(alias, found)))
    }

    /// How long Deezer says the song is, when its search has it.
    fn length_on_deezer(&self, judge: Judge<'_>, results: &[Value]) -> Option<u64> {
        let song = judge.asked.song;
        let length = |row: &Value| Some(row.positive("duration")? * 1000).filter(|&length| judge.asked.is_compatible_edit(length));
        let is_it = |row: &&Value| matches(song, &deezer_title(row), &deezer_artist(row), deezer_length(row));
        let named: Vec<&Value> = results.iter().filter(is_it).collect();
        by_whole_credit(song, named, |row| length(row).is_some(), |row| deezer_artist(row)).into_iter().find_map(length)
    }
}

/// `name` among the names, once.
fn add(names: &mut Vec<String>, name: &str) {
    if !names.iter().any(|known| known == name) {
        names.push(name.to_string());
    }
}

/// Only the asked title and artist were searched, so an empty name cannot identify another artist.
fn deezer_names(judge: Judge<'_>, results: &[Value], lengths: &[u64], first: Option<&Value>) -> Vec<DeezerName> {
    let song = judge.asked.song;
    let is_an_artist = |artist: &&Value| artist.filled("name").is_some_and(|name| !names_various(name) && !is_collaboration(name));
    let Some(id) = first.filter(is_an_artist).and_then(|artist| artist.positive("id")) else { return Vec::new() };
    if song.title.chars().all(is_blank) {
        return Vec::new();
    }
    let read = |result: &Value| {
        let name = DeezerName {
            title: deezer_title(result),
            artist: deezer_artist(result),
            length: result.positive("duration")? * 1000,
            album: result["album"].text("title"),
        };
        let is_it = result["artist"].positive("id") == Some(id)
            && !names_various(&name.artist)
            && judge.asked.is_compatible_edit(name.length)
            && !says_another(song, &name.title)
            && !says_another(song, &name.album)
            && same(&song.title, &name.title)
            && lengths.iter().any(|&length| is_same_recording_length(Some(name.length), length));
        is_it.then_some(name)
    };
    results.iter().filter_map(read).collect()
}

/// What a song is remembered by, with the disco version it's asked for in.
pub(super) fn disco_note(song: &Song) -> &'static str {
    if asks_for_disco(song) { "/disco" } else { "" }
}

/// The kind of thing a service's search calls an item.
pub(super) fn kind_of(item: ItemType, [track, album, artist]: [&'static str; 3]) -> &'static str {
    match item {
        ItemType::Track => track,
        ItemType::Album => album,
        ItemType::Artist | ItemType::Playlist => artist,
    }
}
