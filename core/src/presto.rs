//! Presto Music's albums and songs, read from the API its own website and app ask, and named as other services name them.
//! Presto credits every musician with what they play, "Miles Davis (trumpet), John Coltrane (tenor saxophone)", and starts a
//! song with who wrote it, "Davis, M: So What", which no other service writes.

use crate::Song;
use crate::apis::MAX_TRACKS;
use crate::json::Json;
use crate::names::same;
use crate::pages::clock_ms;
use crate::pattern::{Pattern, pattern};
use crate::services::ItemType;
use crate::song::list_of;
use crate::text::{is_blank, normalize, trim};
use crate::videos::names_no_artist;
use serde_json::Value;
use std::cmp::Reverse;
use std::sync::LazyLock;

pub(crate) const API: &str = "https://ajax-www.prestomusic.com/api/app/6";

/// Names alone, as a title starts with who wrote it: "Davis, M", not "Symphony No. 5".
static NAMES: LazyLock<Pattern> = LazyLock::new(|| pattern(r"^[\p{L}'’. &,-]+$"));
static CREDIT_SEPARATORS: LazyLock<Pattern> = LazyLock::new(|| pattern(r"[^\p{L}\p{N}\p{M}]+"));
/// More musicians than any piece names.
const MOST_MUSICIANS: usize = 100;
/// More letters than a musician's name has, or than name who wrote a piece.
const MOST_OF_A_NAME: usize = 200;
/// What a surname starts with, capitalized as often as not.
const PARTICLES: [&str; 14] = ["van", "von", "der", "den", "de", "di", "da", "del", "della", "du", "la", "le", "ter", "ten"];

/// The musicians in Presto's credits, "Bill Evans (piano), Wiener Philharmoniker", in its order, without what they play. A long
/// credit goes on in another line, and a guest is "with" them.
pub(crate) fn musicians(credits: &str) -> Vec<String> {
    let mut depth = 0_u32;
    let alone: String = credits
        .chars()
        .filter(|letter| {
            match letter {
                '(' => depth += 1,
                ')' => depth = depth.saturating_sub(1),
                _ => return depth == 0,
            }
            false
        })
        .collect();
    let names = alone.split([',', '\n']).map(trim).map(|name| trim(name.strip_prefix("with ").unwrap_or(name)));
    names.filter(|name| !name.is_empty()).map(str::to_string).collect()
}

fn names_no_one(name: &str) -> bool {
    names_no_artist(name) || names_no_artist(&CREDIT_SEPARATORS.replaced(name, " "))
}

/// An album's credits on other services. A band's name isn't split on "&" or "and".
pub(crate) fn album_artists(credit: &str) -> Option<Vec<String>> {
    let names: Vec<&str> = credit.split(", ").collect();
    let read: Vec<String> = names.iter().map(|name| normalize(name)).collect();
    (!names.into_iter().any(names_no_one) && !read.iter().any(String::is_empty)).then_some(read)
}

/// The first artist must agree. More named credits can tell apart two albums by the same ensemble.
pub(crate) fn matches_album_artists(wanted: &[String], credits: &str) -> bool {
    let names = musicians(credits);
    let read: Vec<String> = names.iter().map(|name| normalize(name)).collect();
    names.first().is_some_and(|lead| !names_no_one(lead)) && read.first() == wanted.first() && wanted.iter().all(|name| read.contains(name))
}

/// A song as other services name it. Who wrote it comes off the title when they play on it or wrote the piece: "Davis, M: So
/// What" is "So What" by "Miles Davis", and "Beethoven: Symphony No. 5" is "Symphony No. 5". It's by the writer who plays it,
/// or else by its first musician.
pub(crate) fn song(title: &str, musicians: &[String], composer: Option<&str>) -> Song {
    let (credit, rest) = title.split_once(": ").unwrap_or_default();
    let credit = credit.replace('\u{a0}', " ");
    let writers = if could_name(&credit) && NAMES.is_all(&credit) { writers(&credit) } else { Vec::new() };
    let is_by_one = |name: &str| {
        let words = if could_name(name) && !writers.is_empty() { words(name).map(str::to_string).collect() } else { Vec::new() };
        let read = readings(&words);
        writers.iter().any(|writer| writer.is(&read))
    };
    let player = musicians.iter().find(|musician| is_by_one(musician));
    let wrote = player.is_some() || composer.is_some_and(is_by_one);
    Song::new(if wrote { trim(rest) } else { title }, player.or(musicians.first()).map_or("", String::as_str))
}

fn could_name(name: &str) -> bool {
    name.encode_utf16().nth(MOST_OF_A_NAME).is_none()
}

/// Who a title's credit names, by surname and the names or initials before it: "Davis, M" is one, "Taylor Swift, Jack Antonoff"
/// two, and "Davis, M & Evans, B" two, each with their initial.
fn writers(credit: &str) -> Vec<Writer> {
    let mut writers = Vec::new();
    for group in credit.split('&') {
        let parts: Vec<&str> = group.split(',').map(trim).filter(|part| !part.is_empty()).collect();
        // After a surname, initials and the particles that are the surname's: "Bach, J. S.", "Bach, JS", "Beethoven, L. van".
        let after: Vec<String> = parts.get(1).into_iter().flat_map(|part| words(part)).flat_map(initials).collect();
        let is_initials = !after.is_empty() && after.iter().all(|word| word.chars().count() == 1 || is_particle(word));
        if parts.len() == 2 && is_initials {
            let (particles, given) = after.into_iter().partition(|word| is_particle(word));
            writers.push(Writer::new(parts[0], particles, given));
            continue;
        }
        writers.extend(parts.into_iter().map(|part| {
            // The last word is the surname, hyphen and all; "van" and "di" before it may be the surname's too, and the names
            // before them, however they're joined, as in "J.-P.".
            let mut before: Vec<&str> = part.split([' ', '.']).filter(|word| !word.chars().all(is_blank)).collect();
            let surname = before.pop().unwrap_or_default();
            let given = before.iter().rposition(|word| !is_particle(word)).map_or(0, |last| last + 1);
            let particles = before.split_off(given).into_iter().map(str::to_string).collect();
            Writer::new(surname, particles, before.into_iter().flat_map(words).map(str::to_string).collect())
        }));
    }
    writers
}

/// "van", "di" or "Van", as in "Van Halen", but not "v.", an initial as in "L. v. Beethoven".
fn is_particle(word: &str) -> bool {
    word.chars().count() > 1 && (word.chars().all(char::is_lowercase) || PARTICLES.contains(&word.to_lowercase().as_str()))
}

/// "JS" is two initials, as "J. S." is, but "May" is a name and "VAN" a particle.
fn initials(word: &str) -> Vec<String> {
    let is_initials = matches!(word.chars().count(), 2..=3) && word.chars().all(char::is_uppercase) && !is_particle(word);
    if is_initials { word.chars().map(String::from).collect() } else { vec![word.to_string()] }
}

/// A name's words, however they're joined: "J.S. Bach" and "Jean-Pierre Rampal" are three each.
fn words(name: &str) -> impl Iterator<Item = &str> {
    name.split([' ', '\u{a0}', '.', '-']).filter(|word| !word.chars().all(is_blank))
}

/// A writer, as a title's credit names them: a surname, the particles before it, and the names or initials before those.
struct Writer {
    surname: String,
    particles: Vec<Name>,
    givens: [Vec<Name>; 2],
}

/// One of a name's words, which a single letter is the initial of, unless it's whole.
#[derive(Clone)]
struct Name {
    text: String,
    is_whole: bool,
}

impl Name {
    /// The same name, or one's initial: "J" is "Johann", but "Taylor" isn't "Timothy".
    fn is_like(&self, other: &Self) -> bool {
        let one_letter = |name: &Self| name.text.chars().count() == 1;
        let is_initial = !self.is_whole && !other.is_whole && (one_letter(self) || one_letter(other));
        self.text == other.text || is_initial && self.text.chars().next() == other.text.chars().next()
    }
}

fn read_names(words: &[String], is_whole: impl Fn(&str) -> bool) -> Vec<Name> {
    let names = words.iter().map(|word| Name { text: normalize(word), is_whole: is_whole(word) });
    names.filter(|name| !name.text.is_empty()).collect()
}

/// A name's words as written, and with short capitals split, as "LEE" may be a name or three initials. Read as a name, "JS" is
/// whole: it isn't "J", or else "JS Bach" would be "J. C. Bach".
fn readings(words: &[String]) -> [Vec<Name>; 2] {
    let split: Vec<String> = words.iter().flat_map(|word| initials(word)).collect();
    [read_names(words, |word| initials(word).len() > 1), read_names(&split, |_| false)]
}

impl Writer {
    fn new(surname: &str, particles: Vec<String>, given: Vec<String>) -> Self {
        Self { surname: normalize(surname), particles: read_names(&particles, |_| false), givens: readings(&given) }
    }

    /// Whether a name, by its two `readings`, is theirs: its last words are the surname, whole, and the names before match the
    /// credit's, an initial its name's first letter. "Al Di Meola" is "A. DiMeola", but "Bill Evans" isn't "Evans, M", and "." is no one.
    fn is(&self, readings: &[Vec<Name>; 2]) -> bool {
        let prefixed: String = self.particles.iter().map(|name| name.text.as_str()).chain([self.surname.as_str()]).collect();
        readings.iter().any(|words| {
            // A particle is the surname's, as in "Eddie Van Halen", or else a name of its own, as in "V. Morrison".
            self.givens.iter().any(|given| {
                ends_in(words, given, &prefixed) || ends_in(words, &[given.as_slice(), &self.particles].concat(), &self.surname)
            })
        })
    }
}

fn ends_in(words: &[Name], given: &[Name], surname: &str) -> bool {
    let mut left = surname;
    let last_first = words.iter().skip(given.len()).rev();
    let mut is_whole = last_first.map_while(|word| {
        left = left.strip_suffix(word.text.as_str())?;
        Some(left.is_empty())
    });
    is_whole.any(|is_whole| is_whole) && given.iter().zip(words).all(|(one, other)| one.is_like(other))
}

/// An album, as Presto's API answers for it: its name, its leader, whom Presto credits first, and its cover.
pub(crate) fn album(answer: &Value) -> Option<Song> {
    let album = &answer["payload"];
    let leader = musicians(album.filled("artistSummary").unwrap_or_default()).into_iter().next().unwrap_or_default();
    // The medium cover, sharp in a list and on the card, or else the one it has.
    let cover = album["images_sizes"][0].filled("medium").or_else(|| album["images"][0].filled("image"));
    Some(Song { artwork: cover.map(str::to_string), ..Song::of(ItemType::Album, album.filled("title")?, &leader) })
}

/// An album's songs, as Presto's API lists them, each piece's movements in turn, with its cover. A piece its leader plays on is
/// theirs, as on the album, though Presto lists a piece's musicians in another order and may spell them another way.
pub(crate) fn tracks(answer: &Value, album: &Song) -> Vec<Song> {
    let songs = answer["payload"].objects("works").flat_map(|work| {
        // Each song's title is read against them all.
        let credited = work.objects("artistData").take(MOST_MUSICIANS);
        let named = credited.filter_map(|artist| artist.filled("artistName")).map(|name| trim(name).to_string());
        let mut musicians: Vec<String> = named.collect();
        musicians.sort_by_key(|name| Reverse(could_name(&album.artist) && same(name, &album.artist)));
        work.objects("tracks").filter_map(move |track| {
            let title = track.filled("singleFieldTrackTitle").or_else(|| track.filled("trackTitle"))?;
            let length_ms = track.filled("duration").and_then(clock_ms);
            Some(Song { artwork: album.artwork.clone(), length_ms, ..song(title, &musicians, work.filled("composerName")) })
        })
    });
    list_of(songs.take(MAX_TRACKS))
}

#[cfg(test)]
mod tests {
    use super::*;
    use serde_json::json;

    #[test]
    fn a_leader_with_a_longer_name_than_anyones_isnt_looked_for() {
        for (letters, leads) in [(200, true), (201, false)] {
            let leader = "é".repeat(letters);
            let work = json!({"artistData": [{"artistName": "Someone Else"}, {"artistName": leader}], "tracks": [{"trackTitle": "Song"}]});
            let songs = tracks(&json!({"payload": {"works": [work]}}), &Song::of(ItemType::Album, "Record", &leader));
            assert_eq!(songs[0].artist == leader, leads, "{letters}");
        }
    }
}
