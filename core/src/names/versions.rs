//! When a name says it's another version of a song, or many songs in one.

use super::{bare_title, same, same_name, without_edition_tag, word_set};
use crate::Song;
use crate::notes::{LIVE_WORDS, VERSION_MARKS, VERSION_WORDS, live_marks_anywhere, word_list};
use crate::pattern::{Pattern, caseless};
use crate::phone;
use crate::takes::{labels_in_english, sounds};
use crate::text::{is_blank, normalize, trim};
use std::collections::BTreeSet;
use std::sync::LazyLock;

const MANY_SONGS_WORDS: [&str; 15] = [
    "medley", "medleys", "mashup", "megamix", "potpourri", "popurri", "popurris", "enganchados", "playlist", "playlists", "compilation",
    "compilacion", "compilado", "compilacao", "recopilacion",
];
const MANY_SONGS_MARKS: [&str; 4] = ["メドレー", "串烧", "串燒", "메들리"];
/// What a count of many songs counts.
const SONGS_COUNTED: [&str; 12] =
    ["songs", "hits", "audios", "tracks", "canciones", "temas", "exitos", "musicas", "cancoes", "chansons", "titres", "lieder"];

/// A whole show or album as one, in the languages its uploads are named in: "Full Concert", "(Recital Completo)".
static WHOLE_SHOW: LazyLock<Pattern> = LazyLock::new(|| {
    caseless(concat!(
        r"(?<![\p{L}\p{N}])(?:(?:full|complete|whole|entire)\s+(?:concert|show|album|live\s+show|set)|",
        r"(?:concierto|recital|show|[áa]lbum|disco|concerto|konzert|concert)\s+(?:completo|completa|entero|inteiro|integral|komplett|complet|intero))(?![\p{L}\p{N}])",
    ))
});

/// Whether `name` says it's another version of `title` by `artist`, a cover, karaoke, live or a remix, unless the song's own
/// name says so, "Bzrp Music Sessions" or "Little Mix".
#[must_use]
pub fn says_another_version(name: &str, title: &str, artist: &str, include_live: bool) -> bool {
    let (own_title, own_artist) = (word_set(title), word_set(artist));
    let is_version = |word: &str| VERSION_WORDS.split_whitespace().any(|one| one == word) || include_live && LIVE_WORDS.contains(&word);
    if word_set(name).iter().any(|word| is_version(word) && !own_title.contains(word) && !own_artist.contains(word)) {
        return true;
    }
    let (letters, title, artist) = (normalize(name), normalize(title), normalize(artist));
    let marks = VERSION_MARKS.split_whitespace().chain(live_marks_anywhere().filter(|_| include_live));
    marks.map(normalize).any(|mark| letters.contains(&mark) && !title.contains(&mark) && !artist.contains(&mark))
}

/// Whether `name` says nothing but which version a song is, "Live", "En Vivo", "Acoustic Version" or "ライブ": the half after a
/// title's dash that is no name of the song.
pub(crate) fn is_only_a_version(name: &str) -> bool {
    /// What goes with a version's own word.
    const BESIDE_IT: [&str; 3] = ["version", "en", "ao"];
    let is_version = |word: &String| VERSION_WORDS.split_whitespace().chain(LIVE_WORDS).any(|one| one == word);
    let (words, letters) = (word_list(name), normalize(name));
    words.iter().any(is_version) && words.iter().all(|word| is_version(word) || BESIDE_IT.contains(&word.as_str()))
        || VERSION_MARKS.split_whitespace().chain(live_marks_anywhere()).any(|mark| normalize(mark) == letters)
}

/// Whether `song` is many songs in one, which has no one song's words to find: a medley, a whole concert or album played as
/// one, a playlist, "50 Viral Audios", or three or more songs named apart by slashes.
#[must_use]
pub fn many_songs(song: &Song) -> bool {
    /// How many songs a title names at least, to be of many.
    const IN_A_TITLE: usize = 3;
    let names = format!("{} {}", song.title, song.artist);
    let (words, letters) = (word_list(&names), normalize(&names));
    words.iter().any(|word| MANY_SONGS_WORDS.contains(&word.as_str()))
        || MANY_SONGS_MARKS.iter().any(|mark| letters.contains(&normalize(mark)))
        || counts_songs(&words)
        || WHOLE_SHOW.is_in(&names)
        || song.title.split(" / ").filter(|name| !name.chars().all(is_blank)).count() >= IN_A_TITLE
}

/// Whether `words` count songs, as "Top 20 Hits" or "50 Viral TikTok Audios" do: many of them, a few words on.
fn counts_songs(words: &[String]) -> bool {
    const FEWEST: i32 = 10;
    const WITHIN: usize = 3;
    words.iter().enumerate().any(|(at, count)| {
        count.parse::<i32>().is_ok_and(|count| count >= FEWEST)
            && words[at + 1..].iter().take(WITHIN).any(|word| SONGS_COUNTED.contains(&word.as_str()))
    })
}

/// Whether `one` and `other` are one name but for some kanji, as NetEase writes Japanese titles with China's characters: each
/// kanji where the other has one, and most of the name the same.
#[must_use]
pub fn same_but_kanji(one: &str, other: &str) -> bool {
    let letters = |name: &str| normalize(&without_edition_tag(name)).chars().collect::<Vec<_>>();
    let (one, other) = (letters(one), letters(other));
    let differ: Vec<_> = one.iter().zip(&other).filter(|(one, other)| one != other).collect();
    let are_kanji = differ.iter().all(|&(&one, &other)| phone::HAN.contains(one) && phone::HAN.contains(other));
    one.len() == other.len() && are_kanji && differ.len() * 2 < one.len()
}

/// Whether `candidate` is the recording `title` names, also when it says what version that is other than in its name: "Song
/// (Remix)" is "Song (2022 Remix)", or "Song" on the album "NEVER ENDING SUMMER REMIX". The original "Song", on an album that
/// doesn't say so, is another, and so is "Song (Remix) [Sped Up]".
#[must_use]
pub fn same_version(title: &str, candidate: &str, album: &str) -> bool {
    if same(title, candidate) {
        return true;
    }
    let untagged = without_edition_tag(title);
    let named = trim(&untagged);
    let bare = bare_title(named);
    let song = without_edition_tag(candidate);
    let bare_song = bare_title(&song);
    if bare == named || !same_name(&bare, &bare_song) || !sounds(candidate).is_subset(&sounds(title)) {
        return false;
    }
    // What the tags say, "(Remix)", has to be said there too, in the notes: "Live Forever" isn't "Live Forever (Live)".
    let version = version_words(after(named, &bare));
    let theirs = after(trim(candidate), &bare_song);
    let said: BTreeSet<String> = [theirs, album].into_iter().flat_map(|text| spelled_out(text).chain(labels(text))).collect();
    if version.is_empty() || !version.iter().all(|word| said.contains(word)) {
        return false;
    }
    // "Song" on "Song (Part 2)" can leave the part to the album. "Hits 1" cannot change a track's part.
    let track = word_list(candidate);
    let theirs = parts(&track);
    parts(&version).iter().all(|part| theirs.contains(part)) || same_name(&bare, &song) && same(named, album)
}

/// What a title says after its `bare` name, or all of it.
fn after<'t>(title: &'t str, bare: &str) -> &'t str {
    title.strip_prefix(bare).unwrap_or(title)
}

/// The words of a title's notes, or what they say in another script when that's all they say, as "(ライブ)" does.
fn version_words(notes: &str) -> Vec<String> {
    let words: Vec<String> = spelled_out(notes).collect();
    if !words.is_empty() {
        return words;
    }
    let labels: Option<Vec<_>> = labels_in_english(notes).into_iter().collect();
    labels.unwrap_or_default().into_iter().map(str::to_string).collect()
}

/// The words of a title's notes, with "Ver." as the "Version" it stands for.
fn spelled_out(notes: &str) -> impl Iterator<Item = String> {
    word_list(notes).into_iter().map(|word| if word == "ver" { "version".to_string() } else { word })
}

/// The labels of `text` in another script, in English.
fn labels(text: &str) -> impl Iterator<Item = String> {
    labels_in_english(text).into_iter().flatten().map(str::to_string)
}

/// Each "part" in `words` with the word after it, its number.
fn parts(words: &[String]) -> Vec<&[String]> {
    words.windows(2).filter(|pair| matches!(pair[0].as_str(), "pt" | "part")).collect()
}
