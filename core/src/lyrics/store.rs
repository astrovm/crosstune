//! The iTunes Store, which says how long a recording is, what it's called where it comes from, and which genres have no words.

#[cfg(test)]
mod tests;

use super::look::Look;
use super::scripts::has_latin;
use super::{Finder, SAME_LENGTH_MS, distinct_by};
use crate::Song;
use crate::json::Json;
use crate::matcher::are_in_one_script;
use crate::names::{bare_title, home_store, same, same_artist};
use crate::pattern::{Pattern, caseless};
use crate::text::{normalize, trim, upper};
use crate::web::asking;
use crate::web_access::{Request, Trouble};
use serde_json::Value;
use std::sync::{LazyLock, Mutex, MutexGuard, PoisonError};

/// The genres whose songs measured as having no words, across the reports of songs no service had words for: every one in these was
/// an instrumental, a piano piece, a quartet, an organ trio or rain. Rap, Latin and Pop ones, which do, are never among them.
pub(super) const WORDLESS_GENRES: [&str; 5] = ["Classical", "New Age", "Jazz", "Latin Jazz", "Bop"];
/// An artist's genre is the store's finer one for a jazz player: "Mainstream Jazz", where their songs are "Jazz".
pub(super) const WORDLESS_ARTIST_GENRES: [&str; 6] = ["Classical", "New Age", "Jazz", "Latin Jazz", "Bop", "Mainstream Jazz"];
const WORDLESS_ALBUM_GENRES: [&str; 6] = ["Classical", "New Age", "Jazz", "Latin Jazz", "Bop", "Instrumental"];

/// 39 is XXXIX. 40 is XL, and a movement index doesn't go that high.
const MAX_MOVEMENT: i32 = 39;
/// What writes [`MAX_MOVEMENT`] and below, largest first.
const ROMAN_PARTS: [(&str, i32); 5] = [("X", 10), ("IX", 9), ("V", 5), ("IV", 4), ("I", 1)];
const ROMAN_VALUES: [(char, i32); 7] = [('I', 1), ('V', 5), ('X', 10), ('L', 50), ('C', 100), ('D', 500), ('M', 1000)];
/// A movement index at the start of a title or after a colon: "1. Allegro", "Op. 3: IV. Allegro". The period keeps a pronoun, "I Want
/// You", and a work number, "Op. 3", from being read as one.
static MOVEMENT_INDEX: LazyLock<Pattern> = LazyLock::new(|| caseless(r"(?:^|:\s*)(\d{1,2}|[IVXLCDM]{1,7})\.(?=\s)"));

/// How many songs of a name are asked for, to tell whose it first was.
const SONGS_OF_A_NAME: &str = "50";
/// How many of an artist's albums are looked at.
const ALBUMS: usize = 10;

/// A recording in the store.
pub(super) struct Recording {
    pub(super) id: i64,
    pub(super) length_ms: Option<u64>,
    /// The song as the store names it.
    names: Song,
    pub(super) genre: String,
}

/// A recording's names in Latin letters, when the song's artist isn't written in them.
pub(super) fn in_latin(song: &Song, recording: &Recording) -> Option<Song> {
    (!has_latin(&song.artist) && has_latin(&recording.names.artist)).then(|| recording.names.clone())
}

/// Whether the store's title is the one playing, also when only its movement index is written the other way.
fn is_title(in_store: &str, played: &str) -> bool {
    same(in_store, played) || with_movement_the_other_way(played).is_some_and(|spelled| same(in_store, &spelled))
}

/// `title` with its movement index written the other way: "I." for "1.", and "4." for "IV.". Only an index at the start or after a
/// colon, so "Op. 3" and "I Want You" stay as written. None when there is none, or it isn't a movement from 1 to [`MAX_MOVEMENT`].
fn with_movement_the_other_way(title: &str) -> Option<String> {
    let place = MOVEMENT_INDEX.groups_from(title, 0)?.get(1)?.clone()?;
    let index = &title[place.clone()];
    let spelled = match index.parse() {
        Ok(number) => roman(number).filter(|_| !index.starts_with('0'))?,
        Err(_) => {
            // A Roman index must be the usual spelling, so "IIII" is not "IV".
            let number = roman_value(index)?;
            roman(number).filter(|usual| usual.chars().eq(index.chars().map(upper)))?;
            number.to_string()
        }
    };
    Some(format!("{}{spelled}{}", &title[..place.start], &title[place.end..]))
}

/// A Roman number's value. A smaller letter before a larger one is subtracted, so "IV" is 4.
fn roman_value(index: &str) -> Option<i32> {
    let value = |letter: char| ROMAN_VALUES.iter().find(|(known, _)| *known == upper(letter)).map(|(_, value)| *value);
    let values: Vec<i32> = index.chars().map(value).collect::<Option<_>>()?;
    let nexts = values.iter().skip(1).chain(&[0]);
    Some(values.iter().zip(nexts).map(|(value, next)| if next > value { -value } else { *value }).sum())
}

/// A movement's number in Roman numerals, the usual way.
fn roman(number: i32) -> Option<String> {
    let mut left = number;
    let mut written = String::new();
    for (part, value) in ROMAN_PARTS {
        while left >= value {
            left -= value;
            written.push_str(part);
        }
    }
    (1..=MAX_MOVEMENT).contains(&number).then_some(written)
}

/// Who an artist most likely is, when the store has others of the name. Only the title as played can identify a namesake. Other
/// spellings can still turn up a rival or the recording itself.
pub(super) struct ArtistTie<'s> {
    playing: &'s Song,
    known: Mutex<Known>,
}

#[derive(Default)]
struct Known {
    /// Who has a song found under the title as played, by the store's IDs.
    original: Vec<i64>,
    /// Whose songs any search turned up, by ID and name.
    hits: Vec<(i64, String)>,
    candidate: Option<i64>,
    namesakes: Vec<i64>,
}

fn id_of(value: &Value, key: &str) -> i64 {
    value.whole(key).unwrap_or(0)
}

impl<'s> ArtistTie<'s> {
    pub(super) fn of(playing: &'s Song) -> Self {
        Self { playing, known: Mutex::default() }
    }

    fn known(&self) -> MutexGuard<'_, Known> {
        self.known.lock().unwrap_or_else(PoisonError::into_inner)
    }

    fn check_rivals<'v>(&self, songs: impl Iterator<Item = &'v Value>) {
        self.known().hits.extend(songs.map(|song| (id_of(song, "artistId"), song.text("artistName"))));
    }

    fn searched(&self, title: &str, songs: &[&Value], is_found: bool) {
        let is_song = |song: &&&Value| {
            song["wrapperType"] == "track"
                && song["kind"] == "song"
                && song.positive("trackId").is_some()
                && song.filled("trackName").is_some()
        };
        if is_found {
            self.known().original.clear();
        } else if title == self.playing.title {
            self.known().original = songs.iter().filter(is_song).map(|song| id_of(song, "artistId")).collect();
        }
    }

    /// Takes one of an artist's namesakes for the one playing, when only that one has a profile on AllMusic, and it's filed under a
    /// genre without words that no other genre leads.
    fn consider(&self, namesakes: &[&Value], leaders: &[String]) {
        let mut profiles = namesakes.iter().filter(|artist| artist.positive("amgArtistId").is_some());
        let Some(profile) = profiles.next().filter(|_| profiles.next().is_none()) else { return };
        let genre = profile.text("primaryGenreName");
        let whole = normalize(&self.playing.artist);
        let is_wordless = WORDLESS_ARTIST_GENRES.contains(&genre.as_str()) && leaders.contains(&genre);
        if is_wordless && !whole.is_empty() && normalize(&profile.text("artistName")) == whole {
            let mut known = self.known();
            known.candidate = profile.whole("artistId").filter(|id| *id > 0);
            known.namesakes = namesakes.iter().map(|artist| id_of(artist, "artistId")).collect();
        }
    }

    pub(super) fn album_artist(&self) -> Option<i64> {
        let known = self.known();
        let id = known.candidate.filter(|id| known.original.contains(id))?;
        let is_rival = |(other, name): &(i64, String)| {
            *other > 0 && *other != id && (known.namesakes.contains(other) || same_artist(name, &self.playing.artist))
        };
        (!known.hits.iter().any(is_rival)).then_some(id)
    }
}

impl Finder {
    async fn on_itunes(&self, page: &str, asked: &[(&str, &str)]) -> Result<Value, Trouble> {
        self.answer(Request::get(asking(&format!("https://itunes.apple.com/{page}"), asked))).await
    }

    pub(super) async fn itunes_lookup(&self, id: i64, store: &str) -> Result<Value, Trouble> {
        self.on_itunes("lookup", &[("id", &id.to_string()), ("country", store)]).await
    }

    /// A store's songs of a name. A search asked for once isn't again, as when the other store's name for a recording is checked.
    pub(super) async fn songs_named(&self, name: &str, store: &str, look: &Look) -> Result<Vec<Value>, Trouble> {
        let asked = [("term", name), ("country", store), ("entity", "song"), ("limit", SONGS_OF_A_NAME)];
        let found = look.once(&asking("", &asked), self.on_itunes("search", &asked)).await?;
        Ok(found.objects("results").cloned().collect())
    }

    /// The song in the US iTunes Store, which names it as music apps do, in Latin letters: by the artist given, or by one it only
    /// writes in another script, or, for an artist given in another script, as Korea's store gives 아일릿 for ILLIT, by one as long.
    /// Under another title, as it translates 체포하겠어 as You're Under Arrest, it's the song when the store of the country that
    /// writes the names given has it under them. A movement the player numbers "1." and the store "I.", or the other way around, is
    /// asked for again under that spelling when the first search doesn't find it. None when it's not there.
    pub(super) async fn in_store(&self, song: &Song, tie: Option<&ArtistTie<'_>>) -> Option<Recording> {
        let found = self.in_store_once(song, tie).await.ok().flatten();
        match with_movement_the_other_way(&song.title) {
            Some(title) if found.is_none() => self.in_store_once(&Song { title, ..song.clone() }, tie).await.ok().flatten(),
            _ => found,
        }
    }

    async fn in_store_once(&self, song: &Song, tie: Option<&ArtistTie<'_>>) -> Result<Option<Recording>, Trouble> {
        let term = format!("{} {}", song.title, song.artist);
        let found = self.on_itunes("search", &[("term", &term), ("country", "us"), ("entity", "song"), ("limit", "10")]).await?;
        let songs: Vec<&Value> = found.objects("results").collect();
        // A regional lookup can fail after the US search has already identified a rival.
        if let Some(tie) = tie {
            tie.check_rivals(songs.iter().copied());
        }
        // None when either's length isn't known.
        let is_as_long = |found: &Value| {
            let lengths = song.length_ms.zip(found.positive("trackTimeMillis"));
            lengths.map(|(length, this)| this.abs_diff(length) <= SAME_LENGTH_MS)
        };
        let of_the_name: Vec<(&Value, &str)> = songs
            .iter()
            .filter(|found| is_title(&found.text("trackName"), &song.title))
            .filter_map(|found| Some((*found, found.filled("artistName")?)))
            .collect();
        // An artist in another script can't be compared, so the length mustn't say it's another's song.
        let could_be_theirs = |found: &Value, artist: &str| match (has_latin(artist), has_latin(&song.artist)) {
            (false, true) => is_as_long(found) != Some(false),
            (true, false) => is_as_long(found) == Some(true),
            (false, false) => !are_in_one_script(artist, &song.artist) && is_as_long(found) != Some(false),
            (true, true) => false,
        };
        let theirs = of_the_name.iter().find(|(_, artist)| same_artist(artist, &song.artist));
        let mut named =
            theirs.or_else(|| of_the_name.iter().find(|(found, artist)| could_be_theirs(found, artist))).map(|(found, _)| *found);
        if named.is_none()
            && let Some(first) = songs.iter().copied().find(|found| is_as_long(found) != Some(false))
            && self.is_named_at_home(song, id_of(first, "trackId")).await?
        {
            named = Some(first);
        }
        if let Some(tie) = tie {
            tie.searched(&song.title, &songs, named.is_some());
        }
        Ok(named
            .map(|found| Recording {
                id: id_of(found, "trackId"),
                length_ms: found.positive("trackTimeMillis"),
                names: Song { title: found.text("trackName"), artist: found.text("artistName"), ..song.clone() },
                genre: found.text("primaryGenreName"),
            })
            .filter(|recording| recording.id > 0))
    }

    /// Whether the store of the country that writes the song's names so has the recording under them.
    async fn is_named_at_home(&self, song: &Song, id: i64) -> Result<bool, Trouble> {
        let Some(store) = home_store(&format!("{}{}", song.title, song.artist)) else { return Ok(false) };
        let found = &self.itunes_lookup(id, store).await?["results"][0];
        let is_named = same(&found.text("trackName"), &song.title) && same_artist(&found.text("artistName"), &song.artist);
        Ok(found.is_object() && is_named)
    }

    /// The song's names as written where it comes from, say in Japanese, when they're not the ones given: the Japanese iTunes Store
    /// names a recording in its own. None when it's not there, or has no other names.
    pub(super) async fn own_names(&self, song: &Song, id: i64) -> Option<Song> {
        let found = &self.itunes_lookup(id, "jp").await.ok()?["results"][0];
        let (title, artist) = (found.text("trackName"), found.text("artistName"));
        let (title, artist) = (trim(&title), trim(&artist));
        let is_given = same(title, &song.title) && same(artist, &song.artist);
        (!title.is_empty() && !artist.is_empty() && !is_given).then(|| Song {
            title: title.to_string(),
            artist: artist.to_string(),
            ..song.clone()
        })
    }

    /// Who most likely first sang a song, as the store has the most songs of its name by them.
    pub(super) async fn first_singer(&self, title: &str, cover: &Song, look: &Look, tie: &ArtistTie<'_>) -> Option<FirstSinger> {
        let found = self.songs_named(title, "us", look).await.ok()?;
        // A namesake singing this very song rules out a guess from albums, even though the shared name keeps that singer out of the
        // search for the original.
        tie.check_rivals(found.iter().filter(|song| {
            let named = song.text("trackName");
            is_title(&named, title) || title != cover.title && is_title(&named, &cover.title)
        }));
        FirstSinger::of(&found, title, cover)
    }

    /// The genre the US store files an artist under: none when it has no one by that name, or won't answer, and blank when it names
    /// none.
    pub(super) async fn artist_genre(&self, artist: &str, tie: Option<&ArtistTie<'_>>) -> Option<String> {
        let asked = [("term", artist), ("country", "us"), ("entity", "musicArtist"), ("limit", "10")];
        let found = self.on_itunes("search", &asked).await.ok()?;
        // Namesakes go by the genre more of them share than any other, as a DJ of a jazz trumpeter's name may be listed first. Between
        // two, the first listed is kept. In a larger tie the first name might be a label.
        let namesakes: Vec<&Value> = found.objects("results").filter(|found| same_artist(&found.text("artistName"), artist)).collect();
        let genres: Vec<String> = namesakes.iter().map(|artist| artist.text("primaryGenreName")).collect();
        let count = |genre: &String| genres.iter().filter(|other| *other == genre).count();
        let most = genres.iter().map(count).max()?;
        let leaders = distinct_by(genres.iter().filter(|genre| count(genre) == most).cloned(), String::clone);
        if namesakes.len() <= 2 || leaders.len() == 1 {
            return leaders.into_iter().next();
        }
        if let Some(tie) = tie {
            tie.consider(&namesakes, &leaders);
        }
        None
    }

    /// Whether most of an artist's albums are filed under a genre without words. A singer may be filed under Jazz too, so it takes two
    /// or more of this artist's albums and a strict majority.
    pub(super) async fn has_wordless_albums(&self, artist: i64) -> bool {
        let id = artist.to_string();
        let asked = [("id", id.as_str()), ("country", "us"), ("entity", "album"), ("limit", "10")];
        let Some(Ok(found)) = self.in_time(self.on_itunes("lookup", &asked)).await else { return false };
        let is_album = |found: &&Value| found["wrapperType"] == "collection" && found["collectionType"] == "Album";
        let is_theirs = |album: &&Value| {
            let is_listed = album.positive("collectionId").is_some() && album.whole("trackCount").is_some_and(|count| count > 1);
            is_listed && album.whole("artistId") == Some(artist)
        };
        let albums =
            distinct_by(found.objects("results").filter(is_album).take(ALBUMS).filter(is_theirs), |album| album.whole("collectionId"));
        let wordless = albums.iter().filter(|album| WORDLESS_ALBUM_GENRES.contains(&album.text("primaryGenreName").as_str())).count();
        wordless >= 2 && wordless * 2 > albums.len()
    }
}

/// How many of a name's songs its first singer has, and how many times as many as anyone else: measured, Evanescence has 10 "Bring Me
/// to Life"s to Halocene's 3, Bronski Beat 20 "Smalltown Boy"s to 3, and no one is that far ahead for "Hello" (4 to 3), "Home" (3 to 3)
/// or "Creep" (6 to 5).
const MIN_FIRST_SINGER_SONGS: usize = 5;
const FIRST_SINGER_LEAD: usize = 3;

/// Who first sang a song, and one of their recordings of it in the store.
pub(super) struct FirstSinger {
    pub(super) artist: String,
    pub(super) id: i64,
    /// Whether the song is many times more theirs than anyone else's, which says it's theirs by itself: a famous song's covers are
    /// many, but by as many singers. A name many songs share, as "Hello", has no one far ahead.
    pub(super) is_far_ahead: bool,
}

impl FirstSinger {
    fn of(found: &[Value], title: &str, cover: &Song) -> Option<Self> {
        let is_by_another = |song: &&Value| {
            song.filled("artistName").is_some_and(|artist| !same_artist(artist, &cover.artist))
                && same(&bare_title(&song.text("trackName")), title)
        };
        let songs: Vec<&Value> = found.iter().filter(is_by_another).collect();
        let by = |artist: &String| songs.iter().filter(|song| song.text("artistName") == *artist).count();
        let mut singers = distinct_by(songs.iter().map(|song| song.text("artistName")), String::clone);
        singers.sort_by_key(|artist| std::cmp::Reverse(by(artist)));
        let next = singers.get(1).map_or(0, by);
        let artist = singers.into_iter().next()?;
        let count = by(&artist);
        let first = songs.iter().find(|song| song.text("artistName") == artist)?;
        (count >= MIN_FIRST_SINGER_SONGS).then(|| Self {
            id: id_of(first, "trackId"),
            is_far_ahead: count >= FIRST_SINGER_LEAD * next,
            artist,
        })
    }
}
