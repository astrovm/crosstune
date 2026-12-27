//! Finds songs by what's typed rather than by a link. Deezer's answers lead, as its names and covers are the best of the two;
//! Apple's follow, with the songs Deezer doesn't carry. Neither wants an account.
//!
//! Only songs come back. An album or an artist typed as text is a search the services do better, and nothing says which was meant.

use crate::Song;
use crate::json::{self, Json};
use crate::matcher::{Guide, album_name_key as key};
use crate::names::{bare_title, cover_of, says_another_version, without_article};
use crate::notes::word_list;
use crate::pages::{Failure, deezer_error, deezer_title};
use crate::pattern::{Pattern, caseless};
use crate::text::{is_space, normalize, trim};
use crate::web::asking;
use crate::web_access::{Outside, Request, within};
use futures_util::future::join3;
use serde_json::Value;
use std::cmp::Reverse;
use std::collections::BTreeSet;
use std::sync::{Arc, LazyLock};

const TIMEOUT_MS: u64 = 6_000;
/// Enough to fill the list, few enough that no page nobody reads is asked for.
const LIMIT: &str = "20";
/// Apple's store that finds Chinese songs by how they're said.
const PINYIN_STORE: &str = "HK";

/// The singer named in the title, with no brackets around the phrase.
static ORIGINAL_CREDIT: LazyLock<Pattern> = LazyLock::new(|| caseless(r"originally\s+(?:performed\s+)?by|原曲歌手"));
/// A karaoke key change, "+3Key" or "Key-1".
static KEY_CHANGE: LazyLock<Pattern> = LazyLock::new(|| caseless(r"[+-]\d+\s*key\b|\bkey\s*[+-]\d+"));
/// What a row says when it's not the singer's recording, in the scripts those catalogues use, with letters only.
static RECORDING_MARKS: LazyLock<Vec<String>> =
    LazyLock::new(|| ["オルゴール", "orgel", "musicbox", "karaoke", "караоке", "노래방", "커버"].map(normalize).into());

pub struct Searcher {
    outside: Arc<dyn Outside>,
    guide: Arc<dyn Guide>,
    country: String,
}

impl Searcher {
    /// `country` is the two letters of the person's, or blank when unknown.
    #[must_use]
    pub fn new(outside: Arc<dyn Outside>, guide: Arc<dyn Guide>, country: &str) -> Self {
        Self { outside, guide, country: country.to_string() }
    }

    /// Songs named like what's typed, best first, or none when neither service has any. A service that won't answer costs only
    /// its own part; when neither does, no one knows whether there are any.
    pub async fn search(&self, typed: &str) -> Result<Vec<Song>, Failure> {
        let typed = trim(typed);
        if typed.is_empty() {
            return Ok(Vec::new());
        }
        let (deezer, apple, spoken) = join3(self.deezer(typed), self.apple(typed, &self.country), self.spoken(typed)).await;
        if let (Err(failure), Err(_), []) = (&deezer, &apple, &spoken[..]) {
            return Err(*failure);
        }
        let mut known = BTreeSet::new();
        let count = spoken.len();
        let stores = [deezer, apple].into_iter().flat_map(Result::unwrap_or_default);
        let songs = spoken.into_iter().chain(stores).enumerate().map(|(at, song)| (at < count, song));
        let distinct: Vec<_> = songs.filter(|(_, song)| known.insert((key(&song.title), key(&song.artist)))).collect();
        let words = word_list(typed);
        // A song whose name is what was typed, word for word, "Heart of Glass", is what was meant, not a song by Heart. A cover
        // that adds the artist to its name, "Idol Yoasobi Instrumental", isn't.
        let is_named = distinct.iter().any(|(_, song)| !is_another_recording(song) && word_list(&bare_title(&song.title)) == words);
        let words: BTreeSet<String> = words.into_iter().collect();
        // Each service's karaoke, cover, music box or piano version goes after the artist's own song: Deezer lists those first
        // when the artist is written in their own script. Then the songs found by how their name is said, and those by the artist
        // typed: Deezer can't tell "Yoru ni Kakeru YOASOBI" is YOASOBI's 夜に駆ける, and puts covers that spell it out ahead.
        let mut ranked: Vec<_> = distinct
            .into_iter()
            .map(|(is_spoken, song)| {
                let leads = is_spoken || !is_named && is_by_artist_typed(&song, &words);
                ((is_another_recording(&song), !leads), song)
            })
            .collect();
        ranked.sort_by_key(|(rank, _)| *rank);
        Ok(ranked.into_iter().map(|(_, song)| song).collect())
    }

    /// A Chinese song typed as it's said, "qing tian jay chou", which only Hong Kong's store looks up by.
    async fn spoken(&self, typed: &str) -> Vec<Song> {
        if !typed.is_ascii() || !self.guide.reads_chinese() {
            return Vec::new();
        }
        let letters = normalize(typed);
        let is_said = |song: &Song| {
            let said = self.guide.pinyin(&bare_title(&song.title)).map(|said| normalize(&said));
            said.is_some_and(|said| !said.is_empty() && letters.contains(&said))
        };
        self.apple(typed, PINYIN_STORE).await.unwrap_or_default().into_iter().filter(is_said).collect()
    }

    /// The object at an address. Anything else that comes back, as an error page, is a service that isn't well.
    async fn answer(&self, url: String) -> Result<Value, Failure> {
        let answer = within(&*self.outside, TIMEOUT_MS, self.outside.send(Request::get(url))).await;
        let answer = answer.and_then(Result::ok).ok_or(Failure::Network)?;
        json::read(&answer.body).filter(|said| answer.is_success() && said.is_object()).ok_or(Failure::ServiceUnavailable)
    }

    /// The rows of an answer's list. One without its list is a service that isn't well, too.
    fn rows<'a>(answer: &'a Value, key: &'a str) -> Result<impl Iterator<Item = &'a Value>, Failure> {
        if answer[key].is_array() { Ok(answer.objects(key)) } else { Err(Failure::ServiceUnavailable) }
    }

    async fn deezer(&self, typed: &str) -> Result<Vec<Song>, Failure> {
        let url = asking("https://api.deezer.com/search/track", &[("q", typed), ("limit", LIMIT)]);
        let answer = self.answer(url).await?;
        // It says it was asked too much inside an answer like any other.
        if let Some(failure) = deezer_error(&answer) {
            return Err(failure);
        }
        // A blank word is in every name alike, so it changes no order.
        let words: Vec<String> = typed.split(is_space).map(normalize).collect();
        let mut found: Vec<_> = Self::rows(&answer, "data")?
            .filter_map(|row| {
                let title = trim(&deezer_title(row)).to_string();
                // Without both a name and an artist there's no song to look up anywhere else.
                let artist = said(&row["artist"], "name").filter(|_| !title.is_empty())?;
                let name = normalize(&format!("{title} {artist}"));
                let count = words.iter().filter(|word| name.contains(word.as_str())).count();
                let album = &row["album"];
                let song = Song {
                    // Its own link, so a song picked from here opens as itself in its app, and as the same recording in another.
                    url: said(row, "link"),
                    artwork: said(album, "cover_big"),
                    album: said(album, "title"),
                    length_ms: row.seconds("duration"),
                    ..Song::new(&title, &artist)
                };
                Some((count, row.whole("rank").unwrap_or_default(), song))
            })
            .collect();
        // Deezer puts the name said word for word first, so a cover named just like the song came before it. Of those with as much
        // of what was typed, the one more people play is first.
        found.sort_by_key(|(count, rank, _)| Reverse((*count, *rank)));
        Ok(found.into_iter().map(|(_, _, song)| song).collect())
    }

    async fn apple(&self, typed: &str, store: &str) -> Result<Vec<Song>, Failure> {
        let mut asked = vec![("term", typed), ("entity", "song"), ("limit", LIMIT)];
        if store.len() == 2 {
            asked.push(("country", store));
        }
        let answer = self.answer(asking("https://itunes.apple.com/search", &asked)).await?;
        let song = |row: &Value| {
            let song = Song::new(&said(row, "trackName")?, &said(row, "artistName")?);
            let (album, length_ms) = (said(row, "collectionName"), row.positive("trackTimeMillis"));
            Some(Song { url: said(row, "trackViewUrl"), artwork: said(row, "artworkUrl100"), album, length_ms, ..song })
        };
        Ok(Self::rows(&answer, "results")?.filter_map(song).collect())
    }
}

fn said(row: &Value, key: &str) -> Option<String> {
    row.filled(key).map(|text| trim(text).to_string())
}

/// Whether a row is not the singer's own recording. Deezer matches the artist inside these titles, and some music-box rows put
/// that only in the artist credit.
fn is_another_recording(song: &Song) -> bool {
    let title = &song.title;
    let is_remake = || normalize(&bare_title(title)) != "remake" && word_list(title).iter().any(|word| word == "remake");
    cover_of(title).is_some()
        || ORIGINAL_CREDIT.is_in(title)
        // A tag the title adds, "(Piano Version)" or "[カラオケ]". The song's own name doesn't count.
        || says_another_version(title, &bare_title(title), "", true)
        || is_marked(title)
        || is_marked(&song.artist)
        || KEY_CHANGE.is_in(title)
        || is_remake()
}

/// The same marks in the artist credit, or in fullwidth brackets, which stay part of the bare title. A song whose whole name is
/// one mark, "Karaoke", stays.
fn is_marked(text: &str) -> bool {
    let name = normalize(text);
    !RECORDING_MARKS.contains(&name) && RECORDING_MARKS.iter().any(|mark| name.contains(mark))
}

/// Whether a song is by an artist named in full among the words typed, "The" or not, and its name is the rest of them: it has
/// them all, or no words in Latin letters to have them. With nothing else typed, "YOASOBI", it's any of theirs.
fn is_by_artist_typed(song: &Song, typed: &BTreeSet<String>) -> bool {
    let artist: BTreeSet<String> = word_list(&without_article(&song.artist)).into_iter().collect();
    if artist.is_empty() || !artist.is_subset(typed) {
        return false;
    }
    let title: BTreeSet<String> = word_list(&song.title).into_iter().collect();
    title.is_empty() || typed.difference(&artist).all(|word| title.contains(word))
}

#[cfg(test)]
mod tests;
