//! TIDAL's search answers only a signed-in user, but anyone can look up a recording there by its ISRC and an album by its
//! barcode, which Deezer's search gives. TIDAL's catalogue is the labels' own, so what it has under them is the item itself.
//! Not on Deezer, or under another code, it may still be on TIDAL, so none found is searched for there.

use super::apple::{deezer_artist, deezer_length};
use super::recordings::{
    ELSEWHERE, album_of, far_from_its_album, is_named, is_titled_on, matches_acoustic, matches_live, matches_on, nearest_concert_first,
};
use super::same::{as_long_first, is_as_long, matches, of_whole_credit, opening_first, whole_credit};
use super::search::{Search, distinct, is_deezer_busy, or_gone};
use super::songs::only;
use super::stores::{as_deezer_has_it, is_on_deezer, link_to, read_on_deezer, those_on_deezer};
use crate::Song;
use crate::apis::tidal_track;
use crate::json::Json;
use crate::links::{Link, link_for};
use crate::names::{band_name, narrow_name, whole_artist, without_guests};
use crate::pattern::{Pattern, pattern};
use crate::services::{ItemType, Service, search_query};
use crate::text::trim;
use crate::web_access::{Trouble, Waiting};
use futures_util::future::{Either, FutureExt, Shared, join_all, select, try_join, try_join_all};
use futures_util::stream::{FuturesUnordered, StreamExt};
use serde_json::Value;
use std::cmp::Reverse;
use std::collections::{BTreeSet, HashMap};
use std::sync::{LazyLock, Mutex, PoisonError};

/// How many of Deezer's codes TIDAL is asked for.
const CODES: usize = 3;
/// How many fifths of a lookup's time an artist's link says first in.
const LINK_FIRST_FIFTHS: u64 = 3;
/// How many fifths of the usual time a lookup of a linked artist has.
pub(super) const LINKED_ARTIST_FIFTHS: u64 = 12;
/// How many times the fans of any other of a name make one the likeliest.
const FANS_AHEAD: f64 = 100.0;
/// The rank of what's taken only when nothing that might have been better failed.
const IF_NONE_FAILED: u8 = 2;

static BARCODE: LazyLock<Pattern> = LazyLock::new(|| pattern("^(?:[0-9]{8}|[0-9]{12,14})$"));
static APPLE_COLLECTION: LazyLock<Pattern> = LazyLock::new(|| pattern("^[1-9][0-9]*$"));

/// Albums' barcodes by their IDs on Deezer: blank for one without a code, none for one Deezer says is gone.
type Codes = HashMap<u64, Option<String>>;

/// The ISRC or barcode Deezer gives, without the spaces around it, as TIDAL finds none with them.
fn code(found: &Value, key: &str) -> Option<String> {
    found.filled(key).map(|code| trim(code).to_string())
}

/// What Deezer or TIDAL calls an artist, an album or a song by: zero for one it doesn't say.
fn id_of(item: &Value) -> u64 {
    item.positive("id").unwrap_or(0)
}

/// What Deezer found for a song but those it says are explicit where the link is clean, or the other way.
fn of_its_edition<'a>(song: &Song, found: &'a [Value]) -> Vec<&'a Value> {
    let is_other = |found: &&Value| {
        song.item == ItemType::Track
            && found["explicit_lyrics"].as_bool().zip(song.explicit).is_some_and(|(said, wanted)| said != wanted)
    };
    found.iter().filter(|found| !is_other(found)).collect()
}

/// Whether an item has a page to open.
fn has_an_id(item: &Value) -> bool {
    item.text("id").parse::<i64>().is_ok_and(|id| id > 0)
}

/// Items with TIDAL's most played first: a song is on its own album and on compilations, and its album's is played most.
fn most_played(mut items: Vec<Value>) -> Vec<Value> {
    items.sort_by_key(|item| Reverse(item.whole("popularity").unwrap_or(0)));
    items
}

/// Whom TIDAL credits an item to, its artists in one credit.
fn album_artists(album: &Value) -> String {
    album.objects("artists").map(|artist| artist.text("name")).collect::<Vec<_>>().join(", ")
}

fn song_artist(copy: &Value) -> String {
    tidal_track(copy).map(|song| song.artist).unwrap_or_default()
}

/// How sure TIDAL's item is the link's edition: 0 when TIDAL says it is, or the link doesn't say; 1 when TIDAL doesn't say; 2
/// when TIDAL says it's the other one, which opens only when nothing better is found.
fn edition_rank(song: &Song, item: &Value) -> u8 {
    match (song.explicit, item["explicit"].as_bool()) {
        (None, _) => 0,
        (Some(_), None) => 1,
        (wanted, said) => {
            if wanted == said {
                0
            } else {
                IF_NONE_FAILED
            }
        }
    }
}

/// TIDAL sometimes pads a barcode with a zero. If it gives a different code, popularity cannot make that the same release.
fn is_same_barcode(album: &Value, upc: &str) -> bool {
    // An integer also names an edition. Only a missing barcode leaves the other evidence to decide.
    let listed = if album["upc"].is_number() { Some(album.text("upc")) } else { code(album, "upc") };
    listed.is_none_or(|listed| listed.trim_start_matches('0') == upc.trim_start_matches('0'))
}

/// A Deezer album's shape: the kind of release, as album or single, and how many songs, which two editions of one album share.
fn shape(album: &Value) -> (String, i64) {
    (album.text("record_type"), album.whole("nb_tracks").unwrap_or(0))
}

/// Deezer's albums by the name, the likeliest first: in Deezer's order, but those of the link's kind first when it says it's a
/// single or an EP, as Apple names one even when Deezer lists a full album of that name first; then the link's edition first
/// among albums of one shape listed next to each other, as an album's two editions are, when it says which. So no other
/// release moves: a two-song single that says it's the link's edition isn't the album, nor is a deluxe edition listed after
/// it. Services count and name one release apart, as Apple says DAMN. has 15 songs where Deezer's has 14, and calls an EP
/// without " - EP" in its name an album, so neither moves an album ahead.
fn ranked<'v>(albums: Vec<&'v Value>, song: &Song) -> Vec<&'v Value> {
    // Apple calls its compilations albums, so only a single and an EP stand apart.
    let kind = song.release_type.as_deref().filter(|kind| matches!(*kind, "single" | "ep"));
    let (mut ranked, others): (Vec<_>, Vec<_>) =
        albums.into_iter().partition(|album| kind.is_some_and(|kind| album["record_type"] == kind));
    let is_other = |album: &&Value| song.explicit.is_some_and(|explicit| album["explicit_lyrics"] != explicit);
    // Two singles can have different B-sides. An explicit one still cannot outrank a clean link's clean single.
    ranked.sort_by_key(is_other);
    ranked.extend(others);
    for run in ranked.chunk_by_mut(|one, other| shape(one) == shape(other)) {
        run.sort_by_key(is_other);
    }
    ranked
}

/// The one of Deezer's artists of a name to take: the only one, or the one with far more fans than each other, as Deezer
/// doesn't list the likeliest first, as two Lows. A link to the far less known one is far rarer, though it then opens the
/// famous one. Closer, it's the one with the most fans only when the first song of the name Deezer finds is theirs too: two
/// signs agreeing, as for Live, who had 52 times the fans of Liv.E, whose name reads the same. Else, or with anyone's fans
/// untold, it's none.
fn likeliest_artist<'v>(artists: &[&'v Value], sung_by: Option<u64>) -> Option<&'v Value> {
    if artists.len() < 2 {
        return artists.first().copied();
    }
    let mut fans: Vec<(f64, &Value)> = artists.iter().map(|artist| Some((artist["nb_fan"].as_f64()?, *artist))).collect::<Option<_>>()?;
    fans.sort_by(|(one, _), (other, _)| other.total_cmp(one));
    let ((most, first), (next, _)) = (fans[0], fans[1]);
    let is_ahead = most >= FANS_AHEAD * next || Some(id_of(first)) == sung_by;
    (most > next && is_ahead).then_some(first)
}

/// What the first of the candidates finds, the likeliest first. They're all asked at once, so
/// the lookup takes as long as the slowest, not as all of them, but the likeliest found still wins over one that answered
/// sooner. One that fails is passed over for the next; but then none found is no answer, as the one that failed may have been
/// it. Deezer without the thing asked is none for that one; Deezer busy fails the rest, as it would fail them too.
///
/// The first one found sets the shape looked at: a later one of that shape, wherever it's listed, wins over it when `rank` puts
/// it lower, as the link's edition over the other one; of those it puts alike, the likeliest. One of another shape after it
/// isn't waited for. The last rank is taken only when none waited for failed, nor `failed` before them all, as that may have
/// been the better one.
async fn first_found<R, S: PartialEq>(
    candidates: impl IntoIterator<Item = (S, impl Future<Output = Result<Option<R>, Trouble>>)>,
    rank: impl Fn(&R) -> u8,
    failed: Option<Trouble>,
) -> Result<Option<R>, Trouble> {
    let (shapes, asked): (Vec<S>, Vec<_>) = candidates.into_iter().unzip();
    let mut answers: Vec<Option<Result<Option<R>, Trouble>>> = shapes.iter().map(|_| None).collect();
    let mut asked: FuturesUnordered<_> =
        asked.into_iter().enumerate().map(|(at, asked)| async move { (at, or_gone(asked.await)) }).collect();
    let mut failure = failed;
    let mut best: Option<(usize, R)> = None;
    for at in 0..shapes.len() {
        if best.as_ref().is_some_and(|(of, _)| shapes[*of] != shapes[at]) {
            continue;
        }
        while answers[at].is_none() {
            let (of, answer) = asked.select_next_some().await;
            answers[of] = Some(answer);
        }
        match answers[at].take() {
            Some(Err(trouble)) if is_deezer_busy(trouble) => return Err(trouble),
            Some(Err(trouble)) => failure = failure.or(Some(trouble)),
            Some(Ok(Some(found))) if best.as_ref().is_none_or(|(_, best)| rank(&found) < rank(best)) => best = Some((at, found)),
            _ => {}
        }
        if let Some((_, found)) = best.take_if(|(of, found)| rank(found) == 0 || !shapes[at + 1..].contains(&shapes[*of])) {
            return match failure {
                Some(trouble) if rank(&found) >= IF_NONE_FAILED => Err(trouble),
                _ => Ok(Some(found)),
            };
        }
    }
    failure.map_or(Ok(None), Err)
}

/// Deezer's songs or albums by the link's name and artist.
struct OnDeezer {
    /// What's asked for, by the name Deezer has for its album.
    song: Song,
    search: Vec<Value>,
    /// Those by all of the credit, with the evidence of those that open.
    named: Vec<Value>,
    /// Those it ruled out.
    others: Vec<Value>,
    /// The credit as one name, where Deezer says it is.
    whole: Option<String>,
}

/// Codes of an artist's songs.
struct ArtistCodes {
    isrcs: Vec<String>,
    /// Whether more than Deezer's song search alone says whose they are.
    is_backed: bool,
}

impl Search {
    pub(super) async fn on_tidal(&self, song: &Song, apple: Option<&Link>, last_call: u64) -> Result<Option<String>, Trouble> {
        let found = match song.item {
            ItemType::Track => self.song_on_tidal(song, last_call).await?.and_then(|copy| copy.positive("id")),
            ItemType::Album => self.album_on_tidal(song, apple, last_call).await?.and_then(|album| album.positive("id")),
            ItemType::Artist | ItemType::Playlist => self.artist_on_tidal(song, last_call).await?,
        };
        let kind = if matches!(song.item, ItemType::Playlist) { ItemType::Artist } else { song.item };
        Ok(found.map(|id| format!("https://tidal.com/browse/{}/{id}", kind.path())))
    }

    /// A Deezer track names its own recording and artist. Only a missing copy needs a search for other releases.
    async fn song_on_tidal(&self, song: &Song, last_call: u64) -> Result<Option<Value>, Trouble> {
        let mut lead = None;
        let mut failed = None;
        if let Some(isrc) = &song.isrc {
            lead = Some(without_guests(&song.artist));
            match self.copies_on_tidal(song, isrc.clone()).await {
                Ok(copies) => {
                    let own = most_played(of_whole_credit(copies, lead.as_deref(), song_artist));
                    if let Some(copy) = own.into_iter().find(|copy| is_as_long(song, deezer_length(copy))) {
                        return Ok(Some(copy));
                    }
                }
                Err(trouble) => failed = Some(trouble),
            }
        }
        self.tidal_song_by_name(song, lead, last_call, failed).await
    }

    /// The most played copy of the song's edition as long as the link. A song is on its own album and on compilations, each
    /// perhaps under a code of its own. Deezer may list a compilation first, as it does for some songs asked from Argentina, so
    /// the codes from the search are asked at once.
    async fn tidal_song_by_name(
        &self,
        song: &Song,
        lead: Option<String>,
        last_call: u64,
        failed: Option<Trouble>,
    ) -> Result<Option<Value>, Trouble> {
        let as_long = |copy: &Value| is_as_long(song, deezer_length(copy));
        let deezer = self.deezer_by_name(song, lead, last_call, |found| as_long(found) && code(found, "isrc").is_some()).await;
        let deezer = deezer.map_err(|trouble| failed.unwrap_or(trouble))?;
        let codes = |found: &[Value]| {
            let codes =
                as_long_first(song, found.iter().collect(), |found| deezer_length(found)).into_iter().filter_map(|one| code(one, "isrc"));
            let mut codes = distinct(codes.filter(|code| song.isrc.as_ref() != Some(code)));
            codes.truncate(CODES);
            codes
        };
        // Deezer's evidence that the credit is one name holds on TIDAL too. Else a copy by all of it under one code rules out one
        // by a part of it under another.
        let kept = |answers: &[Result<Vec<Value>, Trouble>]| {
            let copies: Vec<Value> = answers.iter().flatten().flatten().cloned().collect();
            let whole = || whole_credit(song, copies.iter().filter(|copy| as_long(copy)).map(song_artist));
            let whole = deezer.whole.clone().or_else(whole);
            of_whole_credit(copies, whole.as_deref(), song_artist)
        };
        let first = codes(&deezer.named);
        let ask = |isrcs: &[String]| isrcs.iter().map(|isrc| self.copies_on_tidal(&deezer.song, isrc.clone())).collect::<Vec<_>>();
        let half = self.waits.search_ms / 2;
        let mut answers = self.copies_under(ask(&first), last_call, half).await;
        // TIDAL may have no copy as long as the link under the codes of those by all of the credit, and the song under another's,
        // as Deezer credits a copy to a part of it: those are asked then, and the pick is from both.
        if !kept(&answers).iter().any(as_long) {
            let more: Vec<String> = codes(&deezer.others).into_iter().filter(|code| !first.contains(code)).collect();
            answers.extend(self.copies_under(ask(&more), last_call, half).await);
        }
        let mut copies = kept(&answers);
        copies.retain(|copy| song.isrc.is_none() || as_long(copy));
        // None found after one failed is no answer, not "not there", as the one that failed may have been it.
        if let Some(trouble) =
            failed.or_else(|| answers.iter().find_map(|answer| answer.as_ref().err().copied())).filter(|_| copies.is_empty())
        {
            return Err(trouble);
        }
        // Another concert's copy can be more played: the code of the one on the link's album tells them apart.
        let far = far_from_its_album(song, |found| read_on_deezer(found).album);
        let on_deezer: Vec<(String, usize)> = deezer.named.iter().filter_map(|found| Some((code(found, "isrc")?, far(found)))).collect();
        // The code says which take it is, so any album has it.
        let read = |copy: &Value| Song { album: None, ..tidal_track(copy).unwrap_or_default() };
        let mut copies = nearest_concert_first(&deezer.song, most_played(copies), read);
        copies.sort_by_cached_key(|copy| {
            let isrc = code(copy, "isrc").unwrap_or_default();
            let its = on_deezer.iter().filter(|(code, _)| code.eq_ignore_ascii_case(&isrc));
            its.map(|(_, far)| *far).min().unwrap_or(ELSEWHERE)
        });
        Ok(as_long_first(song, copies, deezer_length).into_iter().next())
    }

    /// What's found under each of some codes, asked at once. Waits for the first match, then lets the others improve on it until the
    /// last call, for no longer than `wait`. The codes' order is kept even if the answers arrive out of it.
    pub(super) async fn copies_under<T>(
        &self,
        asked: Vec<impl Future<Output = Result<Vec<T>, Trouble>>>,
        last_call: u64,
        wait: u64,
    ) -> Vec<Result<Vec<T>, Trouble>> {
        // One cut off is one that failed.
        let mut answers: Vec<Result<Vec<T>, Trouble>> = asked.iter().map(|_| Err(Trouble::Network)).collect();
        let mut asked: FuturesUnordered<_> = asked.into_iter().enumerate().map(|(at, asked)| async move { (at, asked.await) }).collect();
        let mut cut_off: Option<Waiting<'_, ()>> = None;
        loop {
            let answer = match cut_off.as_mut() {
                None => asked.next().await,
                Some(cut_off) => match select(asked.next(), cut_off).await {
                    Either::Left((answer, _)) => answer,
                    Either::Right(_) => None,
                },
            };
            let Some((at, answer)) = answer else { return answers };
            if cut_off.is_none() && answer.as_ref().is_ok_and(|found| !found.is_empty()) {
                cut_off = Some(self.outside.sleep(wait.min(last_call.saturating_sub(self.now()))));
            }
            answers[at] = answer;
        }
    }

    /// TIDAL's copies of a recording that are the song by its name and artist. The code says which take it is, so any album has it.
    async fn copies_on_tidal(&self, song: &Song, isrc: String) -> Result<Vec<Value>, Trouble> {
        let mut copies = self.apis.tidal_tracks_by_isrc(&isrc).await?;
        // Only the requested recording can inherit the edition Deezer gave for that code.
        let checks_code = song.isrc.is_some() || song.explicit.is_some();
        copies.retain(|copy| {
            has_an_id(copy)
                && (!checks_code || code(copy, "isrc").is_none_or(|code| code.to_lowercase() == isrc.to_lowercase()))
                && edition_rank(song, copy) < IF_NONE_FAILED
                && tidal_track(copy).is_some_and(|found| {
                    let (name, artist, length) = (&found.title, &found.artist, deezer_length(copy));
                    matches_on(song, name, "", artist, length)
                        || matches_acoustic(song, name, "", artist, length)
                        || matches_live(song, name, "", artist, length, true)
                })
        });
        Ok(copies)
    }

    /// What Deezer has by the name. TIDAL's search answers only who's signed in, so this is all that can lead there, and Deezer
    /// failing says nothing of whether TIDAL has it.
    async fn deezer_by_name(
        &self,
        song: &Song,
        lead: Option<String>,
        last_call: u64,
        opens: impl Fn(&Value) -> bool,
    ) -> Result<OnDeezer, Trouble> {
        // A solo listing can still supply the band's code. Only TIDAL can confirm it belongs to the band.
        let band = band_name(&song.artist).map(|band| narrow_name(&band)).unwrap_or_default();
        let parts: Vec<String> = band.split(['/', '&']).filter(|_| !band.is_empty()).map(|part| whole_artist(trim(part))).collect();
        let search = self.by_name_on_deezer(song, |found| is_on_deezer(song, of_its_edition(song, found)));
        let search = self.helped(last_call, search).await?;
        let (song, offered) = as_deezer_has_it(song, of_its_edition(song, &search));
        let song = song.into_owned();
        let is_it = |found: &Song| {
            let is_titled = || is_titled_on(&song, &found.title, album_of(found), &found.artist);
            is_named(&song, found) || parts.contains(&whole_artist(&found.artist)) && is_titled()
        };
        let found = those_on_deezer(&song, offered, is_it);
        let whole = lead.or_else(|| whole_credit(&song, found.iter().filter(|found| opens(found)).map(|found| deezer_artist(found))));
        let named = opening_first(found.clone(), whole.as_deref(), |found| opens(found), |found| deezer_artist(found));
        let others = found.into_iter().filter(|found| !named.iter().any(|named| std::ptr::eq(*named, *found))).cloned().collect();
        let named = named.into_iter().cloned().collect();
        Ok(OnDeezer { song, named, others, whole, search })
    }

    /// The album by the link's own barcode, as a Deezer album's, which is the edition itself, with no search. Else, or when TIDAL
    /// has nothing, fails or has only the other edition under it, by the name: a reissue may still be there. The other edition
    /// under the link's own barcode opens over the name's; the link's barcode failing counts as one more lookup that failed, so
    /// the name's other edition doesn't open after it.
    async fn album_on_tidal(&self, song: &Song, apple: Option<&Link>, last_call: u64) -> Result<Option<Value>, Trouble> {
        let is_the_edition = |album: &Value| edition_rank(song, album) < IF_NONE_FAILED;
        let mut own = None;
        let mut failed = None;
        if let Some(upc) = &song.upc {
            match self.albums_on_tidal(song, upc).await {
                Ok(albums) => own = of_edition(song, of_whole_credit(albums, Some(&without_guests(&song.artist)), album_artists)),
                Err(trouble) => failed = Some(trouble),
            }
        }
        if own.as_ref().is_some_and(is_the_edition) {
            return Ok(own);
        }
        let by_name = self.tidal_album_by_name(song, failed, apple, last_call).await?;
        Ok(by_name.filter(|album| own.is_none() || is_the_edition(album)).or(own))
    }

    /// The album by the barcode of the first of Deezer's albums by the name that TIDAL has: an explicit and a clean edition go by
    /// one name, and Deezer lists DAMN.'s explicit one first, which opened for its clean link. TIDAL says which edition it has
    /// too, but only among albums of one shape next to each other: a single of the album's name, or its deluxe edition, is
    /// another release, even of the link's edition. `failed` is a lookup that failed before, as of the link's own barcode.
    ///
    /// Deezer's albums by all of the credit come first, when Deezer credits all of it as one name, and that evidence holds for
    /// TIDAL's albums too; else TIDAL's own do. TIDAL may have nothing under the barcodes of those, and the album under
    /// another's, as Deezer credits an album to a part of it: those are asked then.
    async fn tidal_album_by_name(
        &self,
        song: &Song,
        failed: Option<Trouble>,
        apple: Option<&Link>,
        last_call: u64,
    ) -> Result<Option<Value>, Trouble> {
        let lead = song.upc.as_ref().map(|_| without_guests(&song.artist));
        let deezer = self.deezer_by_name(song, lead, last_call, |_| true).await.map_err(|trouble| failed.unwrap_or(trouble))?;
        let edition = async |upc: String, title: Option<String>| {
            let wanted = title.map(|title| Song { title, ..song.clone() });
            let found = self.albums_on_tidal(wanted.as_ref().unwrap_or(song), &upc).await?;
            let whole = deezer.whole.clone().or_else(|| whole_credit(song, found.iter().map(album_artists)));
            Ok(of_edition(song, of_whole_credit(found, whole.as_deref(), album_artists)))
        };
        // Two of Deezer's albums may have one barcode: TIDAL is asked for it once. The last album can answer first, so the first
        // still competes at its own rank.
        type Asked<'a> = Shared<Waiting<'a, Result<Option<Value>, Trouble>>>;
        let asked: Mutex<HashMap<String, Asked<'_>>> = Mutex::default();
        let under = |upc: &str, title: Option<String>| {
            let mut asked = asked.lock().unwrap_or_else(PoisonError::into_inner);
            asked.entry(upc.to_string()).or_insert_with(|| (Box::pin(edition(upc.to_string(), title)) as Waiting<'_, _>).shared()).clone()
        };
        for albums in [&deezer.named, &deezer.others] {
            let releases = self.releases_beside(song, albums.iter().collect(), &deezer.search, apple, last_call);
            let (mut candidates, codes, preferred) = self.helped(last_call, releases).await?;
            candidates.truncate(CODES);
            if let Some((album, upc)) = &preferred {
                let is_candidate = candidates.iter().any(|candidate| std::ptr::eq(*candidate, *album));
                let release = under(upc, (!is_candidate).then(|| album.text("title"))).await?;
                if release.as_ref().is_some_and(|release| edition_rank(song, release) == 0) {
                    return Ok(release);
                }
            }
            let (codes, under) = (&codes, &under);
            let find = |id: u64| async move {
                let upc = match codes.get(&id) {
                    Some(code) => code.clone().unwrap_or_default(),
                    None => self.helped(last_call, self.barcode(id)).await?,
                };
                if upc.is_empty() { Ok(None) } else { under(&upc, None).await }
            };
            let asked = candidates.into_iter().map(|album| (shape(album), find(id_of(album))));
            let found = first_found(asked, |found| edition_rank(song, found), failed).await?;
            if found.is_some() {
                return Ok(found);
            }
        }
        Ok(None)
    }

    async fn barcode(&self, id: u64) -> Result<String, Trouble> {
        Ok(code(&self.deezer(&format!("album/{id}"), &[]).await?, "upc").unwrap_or_default())
    }

    /// Deezer's albums ranked for opening one there, with the one an Apple album is, when it can be told.
    pub(super) async fn ranked_releases<'v>(
        &self,
        song: &Song,
        named: Vec<&'v Value>,
        search: &'v [Value],
        apple: Option<&Link>,
        last_call: u64,
    ) -> Result<(Vec<&'v Value>, Codes, Option<&'v Value>), Trouble> {
        // Rank only the releases that can be checked. A later row can still open if all three have been removed.
        let (first, rest) = named.split_at(named.len().min(CODES));
        let mut ranking = ranked(first.to_vec(), song);
        let playable = ranking.iter().copied().filter(|album| link_to(album.text("link"), Service::Deezer).is_some()).collect();
        let mut codes = Codes::new();
        let preferred = self.apple_edition(apple, song, playable, search, &mut codes, last_call).await?;
        ranking.extend(rest);
        Ok((ranking, codes, preferred.map(|(album, _)| album)))
    }

    async fn releases_beside<'v>(
        &self,
        song: &Song,
        albums: Vec<&'v Value>,
        search: &'v [Value],
        apple: Option<&Link>,
        last_call: u64,
    ) -> Result<(Vec<&'v Value>, Codes, Option<(&'v Value, String)>), Trouble> {
        let mut candidates = ranked(albums, song);
        candidates.truncate(CODES);
        let mut codes = Codes::new();
        let preferred = self.apple_edition(apple, song, candidates.clone(), search, &mut codes, last_call).await?;
        Ok((candidates, codes, preferred))
    }

    /// The one of Deezer's albums an Apple album is, by the barcodes of those that could be, and its barcode. A deluxe title
    /// outside the normal matches can win with proof, but never enters the fallback ranking.
    async fn apple_edition<'v>(
        &self,
        apple: Option<&Link>,
        song: &Song,
        rows: Vec<&'v Value>,
        search: &'v [Value],
        codes: &mut Codes,
        last_call: u64,
    ) -> Result<Option<(&'v Value, String)>, Trouble> {
        let Some((apple, explicit)) = apple.zip(song.explicit) else { return Ok(None) };
        let tied = tied_releases(song, explicit, &rows, search);
        let ids = distinct(tied.iter().copied().map(id_of));
        if ids.len() < 2 {
            return Ok(None);
        }
        let ask = |id: u64| async move { Ok((id, or_gone(self.deezer(&format!("album/{id}"), &[]).await.map(Some))?)) };
        let details: Vec<(u64, Option<Value>)> = try_join_all(ids.iter().map(|&id| ask(id))).await?;
        codes.extend(details.iter().map(|(id, album)| (*id, album.as_ref().map(|album| code(album, "upc").unwrap_or_default()))));
        let barcodes = distinct(ids.iter().filter_map(|id| codes.get(id)?.as_ref()).filter(|barcode| BARCODE.is_in(barcode)));
        if barcodes.len() < 2 {
            return Ok(None);
        }
        // Apple only helps to tell Deezer's albums apart.
        let collections = try_join_all(barcodes.iter().map(|barcode| self.apple_collections(apple, barcode)));
        let answers: Vec<Vec<Value>> = self.helped(last_call, collections).await?;
        let tracks: Vec<&str> = song.tracks.iter().map(|track| track.title.as_str()).collect();
        let is_shared = |found: &Vec<Value>| is_shared_collection(found, &apple.id, tracks.len());
        if !tracks.is_empty() && answers.iter().all(is_shared) {
            let same = details.iter().filter(|(_, album)| album.as_ref().is_some_and(|album| has_same_tracks(album, &tracks)));
            let known = same.filter_map(|(id, _)| Some((*id, codes.get(id)?.clone().filter(|code| barcodes.contains(&code))?)));
            let Some((found, barcode)) = only(known) else { return Ok(None) };
            return Ok(tied.into_iter().find(|album| id_of(album) == found).map(|album| (album, barcode)));
        }
        let Some(collections) = answers.iter().map(|found| single_collection(found)).collect::<Option<Vec<String>>>() else {
            return Ok(None);
        };
        let of_link = only(barcodes.iter().zip(&collections).filter(|(_, collection)| **collection == apple.id));
        let Some(barcode) = of_link.map(|(barcode, _)| (*barcode).clone()) else { return Ok(None) };
        let album = tied.into_iter().find(|album| codes.get(&id_of(album)).cloned().flatten().as_ref() == Some(&barcode));
        Ok(album.map(|album| (album, barcode)))
    }

    async fn apple_collections(&self, apple: &Link, upc: &str) -> Result<Vec<Value>, Trouble> {
        let found =
            self.get("https://itunes.apple.com/lookup", &[("upc", upc), ("country", apple.region.as_deref().unwrap_or("us"))]).await?;
        Ok(found["results"].as_array().cloned().unwrap_or_default())
    }

    /// TIDAL's albums under a barcode that are the album by its name and artist, the most played first.
    async fn albums_on_tidal(&self, song: &Song, upc: &str) -> Result<Vec<Value>, Trouble> {
        let mut albums = most_played(self.apis.tidal_albums_by_upc(upc).await?);
        albums.retain(|album| {
            has_an_id(album) && is_same_barcode(album, upc) && matches(song, &album.text("title"), &album_artists(album), None)
        });
        Ok(albums)
    }

    /// An artist by their songs on TIDAL. Deezer's searches say who first, and the first artist of the name TIDAL credits on its
    /// most played copy of their song is them. With none found that way, as for an artist Deezer doesn't list or one whose songs
    /// TIDAL credits to no one of the name, the link may still say who. When Deezer's artist search can't back its song search,
    /// failing or finding no one, the link and the songs are asked at once, and the link says first when it names someone soon
    /// enough; else the songs say, with TIDAL already asked, and the link only when they name no one. Deezer failing is no answer
    /// only when the link doesn't settle it either. The link's time counts from the lookup's start, not from Deezer's answer: a
    /// slow Deezer leaves the songs the rest of the lookup's time to say.
    async fn artist_on_tidal(&self, song: &Song, last_call: u64) -> Result<Option<u64>, Trouble> {
        let link_first_until = self.now() + self.waits.search_ms * LINK_FIRST_FIFTHS / 5;
        let helped_until = self.now() + self.waits.help_ms.unwrap_or_default();
        let link = song.url.as_deref().and_then(link_for);
        let deezer = self.helped(last_call.min(helped_until), async { or_gone(self.deezer_artist_codes(song, link.as_ref()).await) }).await;
        let is_unbacked = matches!(&deezer, Ok(Some(codes)) if !codes.is_backed);
        let linked = (Box::pin(self.linked_artist_on_tidal(song, link.as_ref(), helped_until)) as Waiting<'_, _>).shared();
        // One artist's songs: all of one shape and ranked alike, so the likeliest named on TIDAL wins.
        let sung = async {
            let mut isrcs = deezer?.map(|codes| codes.isrcs).unwrap_or_default();
            isrcs.truncate(CODES);
            let find = |isrc: String| async move { Ok(self.named_on_tidal(song, isrc).await?.first().copied()) };
            first_found(isrcs.into_iter().map(|isrc| ((), find(isrc))), |_| 0, None).await
        };
        let sung = (Box::pin(sung) as Waiting<'_, _>).shared();
        if is_unbacked {
            let left = link_first_until.saturating_sub(self.now());
            let link_first = Box::pin(self.within(left, linked.clone()));
            if let Some(Ok(Some(id))) = alongside(link_first, sung.clone()).await {
                return Ok(Some(id));
            }
        }
        let by_songs = if is_unbacked { alongside(sung, linked.clone()).await } else { sung.await };
        if let Ok(Some(id)) = by_songs {
            return Ok(Some(id));
        }
        match linked.await {
            Ok(None) => by_songs,
            // The songs failing too is a service's trouble, not only MusicBrainz's.
            Err(Trouble::Unhelped) => by_songs.and(Err(Trouble::Unhelped)),
            linked => linked,
        }
    }

    /// Some of the artist's songs' ISRCs, by Deezer. A Deezer artist's link gives one by the link's own artist, with no search by
    /// the name. Else Deezer's artist of the name is the likeliest of those its artist search lists, and the code is that
    /// artist's first song among those Deezer finds by the name, or else, as a name like "Can" finds others' songs, their most
    /// played. The first song found of the name may be a far less known artist's, so it alone doesn't say who. A song by one of
    /// the name the artist search doesn't list leaves that one's fans untold, so neither search says who, and the link may. With
    /// the artist search failing or finding no one, the songs say who, as long as they're all by the same one, but unbacked;
    /// with it failing and them not all by one, it's no answer.
    async fn deezer_artist_codes(&self, song: &Song, link: Option<&Link>) -> Result<Option<ArtistCodes>, Trouble> {
        if let Some(link) = link.filter(|link| link.service == Service::Deezer && link.item == ItemType::Artist) {
            return Ok(Some(ArtistCodes { isrcs: self.top_song_code(&link.id).await?, is_backed: true }));
        }
        let query = search_query(song);
        let listed = async { Ok(self.search_deezer("artist", &query).await) };
        let (songs, listed) = try_join(self.search_deezer("track", &query), listed).await?;
        let is_named = |artist: &&Value| matches(song, &artist.text("name"), "", None);
        // Their fans are untold on a song, so one of them is taken only when they're all the same artist.
        let mut sung_by: Vec<&Value> = Vec::new();
        for artist in songs.iter().map(|song| &song["artist"]).filter(|artist| artist.is_object()).filter(is_named) {
            if !sung_by.iter().any(|known| id_of(known) == id_of(artist)) {
                sung_by.push(artist);
            }
        }
        let artists: Vec<&Value> = listed.iter().flatten().filter(is_named).collect();
        let is_listed = |sung: &&Value| artists.iter().any(|artist| id_of(artist) == id_of(sung));
        let candidates = if artists.is_empty() {
            &sung_by
        } else if sung_by.iter().all(is_listed) {
            &artists
        } else {
            &Vec::new()
        };
        let is_backed = !artists.is_empty();
        let sung = sung_by.first().copied().map(id_of);
        let Some(id) = likeliest_artist(candidates, sung).map(id_of) else {
            return listed.map(|_| None);
        };
        let own =
            songs.iter().filter(|song| song["artist"].is_object() && id_of(&song["artist"]) == id).find_map(|song| code(song, "isrc"));
        let isrcs = match own {
            Some(isrc) => vec![isrc],
            None => self.top_song_code(&id.to_string()).await?,
        };
        Ok(Some(ArtistCodes { isrcs, is_backed }))
    }

    /// The code of an artist's most played song on Deezer, or of the first song of the first album it lists for one it lists no
    /// most played songs of, as the band Low asked from Argentina, though their albums were all there.
    async fn top_song_code(&self, artist: &str) -> Result<Vec<String>, Trouble> {
        let one = [("limit", "1")];
        let first = async |path: String| Ok(self.deezer(&path, &one).await?["data"].get(0).filter(|first| first.is_object()).cloned());
        let song = match first(format!("artist/{artist}/top")).await? {
            Some(top) => Some(self.deezer(&format!("track/{}", id_of(&top)), &[]).await?),
            None => match first(format!("artist/{artist}/albums")).await? {
                Some(album) => first(format!("album/{}/tracks", id_of(&album))).await?,
                None => None,
            },
        };
        Ok(song.and_then(|song| code(&song, "isrc")).into_iter().collect())
    }

    /// The TIDAL artist whose page elsewhere a link is, as MusicBrainz knows them, for one Deezer doesn't settle, as Love, Arthur
    /// Lee's band, whom Deezer's search never lists: the one artist of the name TIDAL credits on each of the first recordings
    /// MusicBrainz credits to them alone that TIDAL has. Two of the name on them all, as on a song by two Loves, is none.
    async fn linked_artist_on_tidal(&self, song: &Song, link: Option<&Link>, helped_until: u64) -> Result<Option<u64>, Trouble> {
        let Some(link) = link else { return Ok(None) };
        let artist =
            self.helped(helped_until, self.directory.linked_artist(link)).await?.filter(|artist| matches(song, &artist.name, "", None));
        let isrcs = artist.map(|artist| artist.isrcs).unwrap_or_default();
        let answers = join_all(isrcs.into_iter().take(CODES).map(|isrc| self.named_on_tidal(song, isrc))).await;
        let named = answers.iter().flatten().filter(|ids| !ids.is_empty());
        let shared = named.map(|ids| ids.iter().copied().collect::<BTreeSet<u64>>()).reduce(|both, next| &both & &next);
        match shared {
            Some(ids) => Ok(only(ids)),
            None => answers.into_iter().find_map(Result::err).map_or(Ok(None), Err),
        }
    }

    /// The artists of the name TIDAL credits on its copies of a recording, the most played copy's first.
    async fn named_on_tidal(&self, song: &Song, isrc: String) -> Result<Vec<u64>, Trouble> {
        let copies = most_played(self.apis.tidal_tracks_by_isrc(&isrc).await?);
        let artists = copies.iter().flat_map(|copy| copy.objects("artists")).filter(|artist| matches(song, &artist.text("name"), "", None));
        Ok(distinct(artists.map(id_of)))
    }
}

/// What `asked` answers, with `other` going on meanwhile.
async fn alongside<T>(asked: impl Future<Output = T> + Unpin, other: impl Future + Unpin) -> T {
    match select(asked, other).await {
        Either::Left((answer, _)) => answer,
        Either::Right((_, asked)) => asked.await,
    }
}

/// Of TIDAL's albums, the one of the link's edition first, then the most played.
fn of_edition(song: &Song, albums: Vec<Value>) -> Option<Value> {
    albums.into_iter().min_by_key(|album| edition_rank(song, album))
}

/// Deezer's albums that could be the Apple album: of the first's kind and the link's edition, and its deluxe ones. Its deluxe
/// title is another release, checked only with the songs to compare.
fn tied_releases<'v>(song: &Song, explicit: bool, rows: &[&'v Value], search: &'v [Value]) -> Vec<&'v Value> {
    let Some(first) = rows.first() else { return Vec::new() };
    let Some(kind) = first.filled("record_type") else { return Vec::new() };
    let titles = [format!("{} (Deluxe)", song.title), format!("{} (Deluxe Edition)", song.title)];
    let is_deluxe = |album: &&Value| {
        !song.tracks.is_empty()
            && titles.contains(&album.text("title"))
            && deezer_artist(album) == song.artist
            && link_to(album.text("link"), Service::Deezer).is_some()
    };
    let could_be = |album: &&Value| album["record_type"] == kind && album["explicit_lyrics"] == explicit && album.positive("id").is_some();
    let tied: Vec<&Value> = rows.iter().copied().chain(search.iter().filter(is_deluxe)).take(CODES).filter(could_be).collect();
    if tied.first().is_some_and(|tied| std::ptr::eq(*tied, *first)) { tied } else { Vec::new() }
}

/// Whether a barcode's answer has the whole family, as each of Misfits' does, the remaster too. A partial list could make the
/// deluxe edition look like the standard one, so both services' totals are checked.
fn is_shared_collection(found: &[Value], id: &str, count: usize) -> bool {
    let is_it = |one: &Value| one["wrapperType"] == "collection" && one.text("collectionId") == id && one["trackCount"] == count;
    found.len() > 1 && found.iter().any(is_it)
}

fn has_same_tracks(album: &Value, tracks: &[&str]) -> bool {
    album["nb_tracks"] == tracks.len()
        && album["tracks"].objects("data").map(|track| track["title"].as_str()).eq(tracks.iter().map(|title| Some(*title)))
}

fn single_collection(found: &[Value]) -> Option<String> {
    let found = only(found).filter(|only| only["wrapperType"] == "collection")?;
    Some(found.text("collectionId")).filter(|id| APPLE_COLLECTION.is_in(id))
}
