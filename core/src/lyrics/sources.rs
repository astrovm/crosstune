//! The other places with songs' words: YouTube Music, NetEase Cloud Music, Letras and Genius.

#[cfg(test)]
mod tests;

use super::boxes::{genius, letras};
use super::look::Look;
use super::recording::youtube_id;
use super::scripts::{has_hangul, has_latin};
use super::timed::{could_be_sung, millis, with_pauses};
use super::{Finder, Found, GENIUS, Line, Lyrics, SAME_LENGTH_MS, YOUTUBE_MUSIC, distinct_by, netease};
use crate::Song;
use crate::hangul::romaja;
use crate::json::{self, Json};
use crate::kana::romaji;
use crate::names::{
    artist_names, as_china_writes, lead_inside, one_edit_apart, same_artist, same_but_kanji, same_version, says_another_version,
    with_guests,
};
use crate::pages::youtube_music_video;
use crate::pattern::{Pattern, pattern};
use crate::text::{is_letter, narrow, normalize, trim};
use crate::web::{asking, under};
use crate::web_access::{Request, Trouble};
use crate::youtube_music::{APP, BROWSE_URL, NEXT_URL, WEB, body};
use serde_json::Value;
use std::sync::LazyLock;
use unicode_script::{Script as Writing, UnicodeScript};
use url::Url;

const NETEASE_SEARCH_URL: &str = "https://music.163.com/api/search/get";
const NETEASE_LYRIC_URL: &str = "https://music.163.com/api/song/lyric";
const NETEASE_REFERER: &str = "https://music.163.com/";
const LETRAS_SEARCH_URL: &str = "https://solr.sscdn.co/letras/m1/";
const LETRAS_URL: &str = "https://www.letras.com";
/// What Letras's search calls a song, next to its artists and albums.
const LETRAS_SONG: &str = "2";
const GENIUS_SEARCH_URL: &str = "https://genius.com/api/search/multi";
const GENIUS_URL: &str = "https://genius.com/";
/// How long a title in Latin letters has to be for one letter of it to be misspelled.
const FUZZY_LENGTH: usize = 7;
const MAX_TITLE: usize = 256;

/// The page YouTube Music shows a song's words on, by its id.
static LYRICS_PAGE: LazyLock<Pattern> = LazyLock::new(|| pattern(r#""browseId":"(MPLY[^"]+)""#));
static GENIUS_ALTERNATE_TITLE: LazyLock<Pattern> = LazyLock::new(|| pattern(r"([^()]++)\(([^()]++)\)"));

/// The words on YouTube Music's lyrics page, each line with when it starts if they're timed; a note, "♪", where nothing is sung. None
/// when the page has none, e.g. "Lyrics not available".
fn youtube_music_words(page: &Value) -> Option<Found> {
    let model = &page["contents"]["elementRenderer"]["newElement"]["type"]["componentType"]["model"]["timedLyricsModel"];
    let data = &model["lyricsData"];
    let lines: Vec<(String, Option<i64>)> = data
        .objects("timedLyricsData")
        .map(|line| {
            let text = trim(line.filled("lyricLine").unwrap_or_default()).to_string();
            (if text == "♪" { String::new() } else { text }, millis(&line["cueRange"].text("startTimeMilliseconds")))
        })
        .collect();
    let words = lines.iter().map(|(text, _)| text.as_str()).filter(|text| !text.is_empty()).collect::<Vec<&str>>().join("\n");
    if words.is_empty() || !could_be_sung(&words) {
        return None;
    }
    let timed: Option<Vec<Line>> = lines.iter().map(|(text, start)| Some(Line::new((*start)?, text))).collect();
    let mut timed = timed.unwrap_or_default();
    timed.sort_by_key(|line| line.ms);
    Some(Found { words, lines: with_pauses(timed), ..Found::from(YOUTUBE_MUSIC) })
}

/// Whether a song NetEase found is `title` by one of `credits`. Its album may say what version it is, "Song" on "… Remix". A
/// Japanese title NetEase writes with China's kanji, as it does many, is the same written so; one with kanji Japan simplified its own
/// way, 楽 for 乐, counts when the recording lasts as long, as does an artist whose name reads as the credit's.
fn is_on_netease(found: &Value, title: &str, credits: &[String], length_ms: Option<u64>) -> bool {
    let is_as_long = length_ms.is_some_and(|length| found.positive("duration").unwrap_or(0).abs_diff(length) <= SAME_LENGTH_MS);
    let (name, album) = (found.text("name"), found["album"].text("name"));
    let is_title = same_version(title, &name, &album)
        || same_version(&as_china_writes(title), &as_china_writes(&name), &as_china_writes(&album))
        || is_as_long && same_but_kanji(title, &name);
    let is_by = |artist: &str| {
        credits.iter().any(|credit| {
            same_artist(artist, credit) || is_as_long && artist_names(credit).iter().any(|name| is_same_in_latin(artist, name))
        })
    };
    is_title && found.objects("artists").any(|artist| is_by(&artist.text("name")))
}

/// Whether one name is the other in Latin letters. A cover as long can still be by someone else.
fn is_same_in_latin(one: &str, other: &str) -> bool {
    let (one, other) = (narrow(one), narrow(other));
    let (latin, original) = match (has_latin(&one), has_latin(&other)) {
        (true, false) => (one, other),
        (false, true) => (other, one),
        _ => return false,
    };
    let reading = match original.as_str() {
        // NetEase uses the Japanese spelling of the band's name.
        "パイパー" => "Piper".to_string(),
        name if has_hangul(name) => romaja(name),
        // Letters that aren't kana stay as they are, which no name in Latin letters is.
        name => romaji(name),
    };
    normalize(&latin) == normalize(&reading)
}

/// Whether Genius's title is the song's, in its own script with its name in Latin letters after, one letter misspelled at most.
fn is_alternate_title(song: &Song, title: &str) -> bool {
    let Some((native, latin)) = GENIUS_ALTERNATE_TITLE.two_groups(title).filter(|_| GENIUS_ALTERNATE_TITLE.is_all(title)) else {
        return false;
    };
    let is_foreign = |letter: char| is_letter(letter) && letter.script() != Writing::Latin;
    let (wanted, alternate) = (normalize(&song.title), normalize(latin));
    let is_latin = !wanted.is_empty() && wanted.chars().all(|letter| letter.is_ascii_lowercase() || letter.is_ascii_digit());
    if !native.contains(is_foreign) || !is_latin || says_another_version(title, &song.title, &song.artist, true) {
        return false;
    }
    let letters = |name: &str| name.chars().collect::<Vec<char>>();
    wanted == alternate || (FUZZY_LENGTH..=MAX_TITLE).contains(&wanted.len()) && one_edit_apart(&letters(&wanted), &letters(&alternate))
}

impl Finder {
    /// YouTube Music's words for the song, from the page its app shows them on. They come timed when its lyrics service has them so,
    /// and are otherwise the words alone. None when it has none, or doesn't answer in time. `checks_credit` only takes the words of a
    /// video credited just as the song is.
    pub(super) async fn words_on_youtube_music(&self, song: &Song, checks_credit: bool) -> Option<Found> {
        let looked = async {
            let id = match youtube_id(song) {
                Some(id) => id,
                None => self.guide.youtube_song(song).await?,
            };
            self.words_of_video(&id, checks_credit.then_some(song)).await.ok().flatten()
        };
        self.in_time(looked).await.flatten()
    }

    pub(super) async fn words_of_video(&self, id: &str, credit: Option<&Song>) -> Result<Option<Found>, Trouble> {
        let mut asked = body(WEB, Some("en"));
        asked["videoId"] = id.into();
        let watching = self.apis.page(Request::post(NEXT_URL, asked.to_string())).await?.body;
        // A song without words has no page for them.
        let Some((_, page)) = LYRICS_PAGE.all_with_group(&watching).into_iter().next() else { return Ok(None) };
        let watching = json::read(&watching).filter(Value::is_object).ok_or(Trouble::Unreadable)?;
        let video = youtube_music_video(&watching, id);
        // A search match can be a different take. A conflicting credit never confirms a guess.
        if let (Some(credit), Some(video)) = (credit, &video)
            && (video.title != credit.title || video.artist != credit.artist)
        {
            return Ok(None);
        }
        // Only YouTube Music's app is given them timed.
        let mut asked = body(APP, Some("en"));
        asked["browseId"] = page.into();
        let words = youtube_music_words(&self.apis.object(Request::post(BROWSE_URL, asked.to_string())).await?);
        // Timed for that very release, which, found by its name, may be another edit of the song.
        Ok(words.map(|words| Found { length_ms: video.and_then(|video| video.length_ms), ..words }))
    }

    /// NetEase's answer at an address, asked once in a lookup however many of the song's names ask for it.
    async fn on_netease(&self, url: String, look: &Look) -> Result<Value, Trouble> {
        // It only answers a request that seems to come from its own site.
        look.once(&url, self.answer(Request::get(&url).with("Referer", NETEASE_REFERER))).await
    }

    /// NetEase Cloud Music's words for the song, which has many from Japan, Korea and China that LRCLIB hasn't. Only a song of the
    /// same name by the same artist, or `also_by`, is taken, and the credits it opens its words with are left off.
    pub(super) async fn words_on_netease(&self, song: &Song, length_ms: Option<u64>, also_by: &str, look: &Look) -> Lyrics {
        let looked = async {
            let query = format!("{} {}", song.title, song.artist);
            let found = self.on_netease(asking(NETEASE_SEARCH_URL, &[("s", &query), ("type", "1"), ("limit", "10")]), look).await.ok()?;
            let result = Some(&found["result"]).filter(|result| result.is_object())?;
            let credits = [with_guests(&song.artist, &song.title), also_by.to_string()];
            let wanted = length_ms.or(song.length_ms);
            let songs: Vec<&Value> = result.objects("songs").filter(|found| is_on_netease(found, &song.title, &credits, wanted)).collect();
            // Of the same song, the recording as long as the one playing is the one timed for it.
            let duration = |found: &Value| found.positive("duration");
            let is_as_long = |found: &&&Value| wanted.is_some_and(|length| duration(found).unwrap_or(0).abs_diff(length) <= SAME_LENGTH_MS);
            let Some(chosen) = songs.iter().find(is_as_long).or(songs.first()) else { return Some(Lyrics::None) };
            let id = chosen.whole("id").unwrap_or(0).to_string();
            // The newest version, "-1". "1" says the app has version 1 already, so NetEase answers with nothing for every song whose
            // words are still at version 1. "yv" asks for them timed word by word as well, for the songs it has so.
            let url = asking(NETEASE_LYRIC_URL, &[("id", &id), ("lv", "-1"), ("yv", "-1")]);
            let answer = self.on_netease(url, look).await.ok()?;
            Some(netease::read(&answer, song, duration(chosen)))
        };
        self.in_time(looked).await.flatten().unwrap_or(Lyrics::Unavailable)
    }

    /// Letras.com's words for the song, which has many in Spanish and Portuguese that no one else does, from the page its own search
    /// points to. They come untimed. It only answers a request that looks like a browser's, and sends one for another song when the
    /// address is guessed, so the address is the search's own.
    pub(super) async fn words_on_letras(&self, song: &Song) -> Lyrics {
        let looked = async {
            let query = format!("{} {}", song.title, song.artist);
            // Answered as a call to this function, which is taken off.
            let asked = [("q", query.as_str()), ("wt", "json"), ("callback", "letras")];
            let answer = self.browser_page(asking(LETRAS_SEARCH_URL, &asked)).await.ok()?;
            let found = json::read(answer.split_once('(').map_or(answer.as_str(), |(_, found)| found))?;
            let found = found["response"].get("docs").filter(|found| found.is_array())?.clone();
            let credit = with_guests(&song.artist, &song.title);
            let is_it = |found: &&Value| {
                let artist = found.text("art");
                found.text("t") == LETRAS_SONG
                    && same_version(&song.title, &found.text("txt"), "")
                    && (same_artist(&artist, &song.artist) || lead_inside(&artist, &credit))
            };
            let mut songs = found.as_array().into_iter().flatten().filter(|found| found.is_object());
            let Some(chosen) = songs.find(is_it) else { return Some(Lyrics::None) };
            let parts = [chosen.text("dns"), chosen.text("url")];
            let page = parts.iter().filter(|part| !part.is_empty()).fold(LETRAS_URL.to_string(), |page, part| under(&page, part));
            Some(letras(&self.browser_page(page).await.ok()?))
        };
        self.in_time(looked).await.flatten().unwrap_or(Lyrics::Unavailable)
    }

    /// Genius's words for the song, from the page its own search points to. They come untimed. Its search answers a request that looks
    /// like a browser's, and sorts songs from the many pages of lists, scripts and books it keeps too, so a result has to be the song by
    /// title and artist. A song it marks as instrumental has none to find.
    pub(super) async fn words_on_genius(&self, song: &Song) -> Lyrics {
        let looked = async {
            let query = format!("{} {}", song.title, song.artist);
            let found = json::read(&self.browser_page(asking(GENIUS_SEARCH_URL, &[("q", &query)])).await.ok()?)?;
            let found = Some(&found["response"]).filter(|found| found["sections"].is_array())?;
            let credit = with_guests(&song.artist, &song.title);
            let is_theirs = |found: &&Value| {
                let artists = ["artist_names", "primary_artist_names"].map(|key| found.text(key));
                artists.iter().any(|artist| !artist.is_empty() && (same_artist(artist, &song.artist) || lead_inside(artist, &credit)))
            };
            let hits = found.objects("sections").flat_map(|section| section.objects("hits")).filter(|hit| hit["type"] == "song");
            let songs: Vec<&Value> = hits.map(|hit| &hit["result"]).filter(|found| found.is_object()).filter(is_theirs).collect();
            let chosen = songs.iter().copied().find(|found| same_version(&song.title, &found.text("title"), "")).or_else(|| {
                let alternates = songs.iter().copied().filter(|found| is_alternate_title(song, &found.text("title")));
                let alternates = distinct_by(alternates, |found| found.text("path"));
                alternates.first().copied().filter(|_| alternates.len() == 1)
            });
            let Some(chosen) = chosen else { return Some(Lyrics::None) };
            if chosen["instrumental"] == true {
                return Some(Lyrics::Instrumental);
            }
            let path = chosen.text("path");
            let Some(mut page) = Url::parse(GENIUS_URL).ok().filter(|_| path.starts_with('/')) else { return Some(Lyrics::None) };
            page.set_path(&path);
            let words = genius(&self.browser_page(page.into()).await.ok()?, &chosen.text("title"));
            Some(words.map(|words| Found { words, ..Found::from(GENIUS) }).into())
        };
        self.in_time(looked).await.flatten().unwrap_or(Lyrics::Unavailable)
    }
}
