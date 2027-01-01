//! LRCLIB's copies of songs' words: whose song each claims to be, and its words.

use super::recording::is_same_album;
use super::timed::{could_be_sung, lines_of, parse, usable, with_pauses};
use super::{Line, is_same_length};
use crate::Song;
use crate::json::Json as _;
use crate::names::{
    album_of_instrumentals, artist_names, artists, bare_title, lead_inside, same, same_artist, same_name, same_version,
    says_another_version, says_instrumental, with_guests, without_edition_tag, without_featuring, words_match,
};
use crate::notes::{LIVE_WORDS, word_list, written_words};
use crate::pattern::{Pattern, caseless};
use crate::text::delimiters::{NORMALIZED, TAG_DASHES};
use crate::text::{bracket_tags, is_space, letter_at, letter_before, narrow, normalize, trim};
use serde_json::Value;
use std::collections::BTreeSet;
use std::sync::{LazyLock, OnceLock};

/// "Artist: …", "Album: …" and "Title: …", which some answers open with, all an instrumental's may have.
static NAMES_HEADER: LazyLock<Pattern> = LazyLock::new(|| caseless(r"(?:artist|album|title)\s*:.*"));
static OFF_VOCAL: LazyLock<Pattern> = LazyLock::new(|| caseless("off-vocal"));
/// What an album is called that is all of one version, by its whole name or by where it was played.
const ALBUM_LABELS: [&str; 12] =
    ["live", "envivo", "aovivo", "endirecto", "unplugged", "remix", "acoustic", "acustico", "acustica", "karaoke", "instrumental", "demo"];
const VENUES: [&str; 3] = ["live at ", "live in ", "live from "];
/// What an instrumental's tag may call it.
const INSTRUMENTAL_VERSION_WORDS: [&str; 3] = ["ver", "version", "versao"];

pub(super) struct Copy {
    pub(super) title: String,
    pub(super) artist: String,
    said: Value,
    /// Its words, read once, as they're asked for again and again while the copies are compared.
    words: OnceLock<Option<String>>,
    lines: OnceLock<Vec<Line>>,
}

/// Compares the two titles alone. An artist called Live must not hide a live recording.
pub(super) fn names_take(title: &str, other: &str) -> bool {
    says_another_version(&without_edition_tag(title), other, "", true)
}

impl Copy {
    pub(super) fn of(said: &Value) -> Option<Self> {
        let named = |key: &str| said[key].as_str().map(trim).filter(|name| !name.is_empty()).map(str::to_string);
        let (title, artist) = (named("trackName")?, named("artistName")?);
        Some(Self { title, artist, said: said.clone(), words: OnceLock::new(), lines: OnceLock::new() })
    }

    /// The most its timed words can take, in bytes: each line as many times as it may have stamps.
    pub(super) fn most_bytes(&self) -> usize {
        let timed = lines_of(self.said["syncedLyrics"].as_str().unwrap_or_default());
        timed.map(|line| line.len().saturating_mul(line.matches('[').count())).fold(0, usize::saturating_add)
    }

    /// Its plain words. Anyone can send a copy, so more than a song could have are none.
    pub(super) fn words(&self) -> Option<&str> {
        let read = || {
            let words = trim(&without_names_header(self.said["plainLyrics"].as_str()?)).to_string();
            Some(words).filter(|words| could_be_sung(words))
        };
        self.words.get_or_init(read).as_deref()
    }

    /// The words with when each line is sung, empty when it has none timed.
    pub(super) fn lines(&self) -> &[Line] {
        self.lines.get_or_init(|| {
            let lines = with_pauses(parse(self.said["syncedLyrics"].as_str().unwrap_or_default()));
            let length = self.length_ms().and_then(|length| i64::try_from(length).ok());
            if usable(&lines, length) { lines } else { Vec::new() }
        })
    }

    /// Whether it says the song has no words.
    pub(super) fn is_instrumental(&self) -> bool {
        self.said.is("instrumental")
    }

    /// How long the recording it's for lasts, when it says.
    pub(super) fn length_ms(&self) -> Option<u64> {
        self.said["duration"].as_f64().map(|seconds| (seconds * 1000.0) as u64).filter(|ms| *ms > 0)
    }

    fn album(&self) -> &str {
        self.said["albumName"].as_str().unwrap_or_default()
    }

    pub(super) fn is_full_credit(&self, song: &Song) -> bool {
        let names = |credit: &str| artist_names(credit).iter().map(|name| normalize(name)).collect::<Vec<String>>();
        same_name(&self.title, &song.title) && names(&self.artist) == names(&song.artist)
    }

    /// Whether `whole`, a title in one piece, is this copy's artist and song together, either way around.
    pub(super) fn is_named_in(&self, whole: &str) -> bool {
        let (whole, song, by) = (normalize(whole), normalize(&self.title), normalize(&self.artist));
        !song.is_empty() && !by.is_empty() && (whole == format!("{by}{song}") || whole == format!("{song}{by}"))
    }

    /// Whether one of a title's two parts is its song and the other its artist.
    pub(super) fn is_named_by(&self, one: &str, other: &str) -> bool {
        let is = |song: &str, artist: &str| same(&self.title, song) && same_artist(&self.artist, artist);
        is(one, other) || is(other, one)
    }

    /// The very song asked about, name for name. A title compared without its edition tag would make a remaster the same song as the
    /// plain recording, so no tag is taken off here: when both this and a plain-titled copy are there, the plain one wins.
    /// [`Self::belongs_to`] takes the tag off, so no song's words are lost over it.
    pub(super) fn is_exact(&self, song: &Song) -> bool {
        same_name(&self.title, &song.title) && same_artist(&self.artist, &song.artist)
    }

    /// The very recording, name for name but for a guest or remaster tag, so not "Song (Inst.)" for "Song (feat. Guest)"; by its
    /// artist, not one whose name holds theirs, "Band Piano Tribute"; and as long, when both say. An album of instrumentals names its
    /// tracks as the sung ones. On that same album a copy may add an instrumental tag to the title, as LRCLIB does for "Accordian".
    /// `by` is the song's artists, read once for all the copies.
    pub(super) fn is_recording(&self, song: &Song, by: &BTreeSet<String>) -> bool {
        if artists(&self.artist).is_disjoint(by) {
            return false;
        }
        let is_album = self.is_on_instrumental_album_of(song);
        // A copy with no album says nothing against the played one: it goes by its length and title.
        let is_another_album = !trim(self.album()).is_empty() && !is_album;
        if is_another_album && (song.instrumental_album().is_some() || album_of_instrumentals(self.album())) {
            return false;
        }
        let is_named = same(&self.title, &song.title) || is_album && self.adds_instrumental_tag_to(&song.title);
        is_named && is_same_length(self.length_ms(), song.length_ms)
    }

    /// Whether its album is the song's album of instrumentals.
    pub(super) fn is_on_instrumental_album_of(&self, song: &Song) -> bool {
        song.instrumental_album().is_some_and(|album| is_same_album(album, self.album()))
    }

    /// LRCLIB may add its instrumental tag after the title the album uses.
    fn adds_instrumental_tag_to(&self, played: &str) -> bool {
        let name = narrow(&without_edition_tag(&self.title));
        let name = trim(&name);
        let in_brackets = bracket_tags(name, &NORMALIZED).pop().filter(|tag| tag.end == name.len());
        let is_space = |letter: Option<char>| letter.is_some_and(is_space);
        let is_apart = |(at, dash): &(usize, &str)| is_space(letter_before(name, *at)) && is_space(letter_at(name, at + dash.len()));
        let after_dash = || name.rmatch_indices(TAG_DASHES).find(is_apart).map(|(at, _)| at);
        let Some(start) = in_brackets.map(|tag| tag.start).or_else(after_dash) else { return false };
        if !same(&name[..start], played) {
            return false;
        }
        // The tag may name the version as instrumental. A tag like "Instrumental Remix" also names a different mix.
        let mut words = written_words(&name[start..]);
        words.retain(|word| !INSTRUMENTAL_VERSION_WORDS.contains(&word.as_str()));
        if words.len() != 1 && words != ["off", "vocal"] {
            return false;
        }
        // The original title is checked: stripping edition tags can remove a singer credited after this tag. LRCLIB joins "Off-Vocal"
        // with a hyphen, which the title reader would treat as a second dash.
        says_instrumental(&OFF_VOCAL.replaced(&narrow(&self.title), "off vocal"), &self.artist)
    }

    /// The same song, near enough: LRCLIB credits an artist as others do, so "Randy" is in "Randy Nota Loca", and a title in another
    /// script is written out in letters.
    pub(super) fn belongs_to(&self, song: &Song) -> bool {
        (words_match(&self.title, &song.title) || same_version(&song.title, &self.title, self.album()))
            && lead_inside(&self.artist, &with_guests(&song.artist, &song.title))
    }

    /// The lead artist alone can have another take just as long, even a live remix of a remix.
    pub(super) fn is_same_take(&self, song: &Song) -> bool {
        same_version(&song.title, &self.title, self.album())
            && !names_take(&self.title, &song.title)
            && take_labels(&song.title, false).is_superset(&take_labels(self.album(), true))
    }
}

/// Which takes a name says, in all its tags, so a remaster or single tag cannot hide a live take or remix. An album can itself be
/// called "En Vivo". A song called "Live Forever" has no version tag.
fn take_labels(name: &str, is_album: bool) -> BTreeSet<&'static str> {
    let text = without_featuring(name);
    let text = trim(&text);
    // A suffix like "24-bit Remaster" may itself contain a hyphen.
    let bare = bare_title(&without_edition_tag(text));
    let is_at_venue = || VENUES.iter().any(|venue| bare.to_lowercase().starts_with(venue));
    let is_label = is_album && (ALBUM_LABELS.contains(&normalize(&bare).as_str()) || is_at_venue());
    let notes = if is_label { text } else { text.strip_prefix(bare.as_str()).unwrap_or(text) };
    let label = |word: String| match word.as_str() {
        word if LIVE_WORDS.contains(&word) => Some("live"),
        "acoustic" | "acustico" | "acustica" => Some("acoustic"),
        word => ["remix", "unplugged", "karaoke", "instrumental", "demo"].into_iter().find(|label| *label == word),
    };
    word_list(notes).into_iter().filter_map(label).collect()
}

fn without_names_header(words: &str) -> String {
    let header = lines_of(words).take_while(|line| NAMES_HEADER.is_all(trim(line))).count();
    if header >= 2 { lines_of(words).skip(header).collect::<Vec<&str>>().join("\n") } else { words.to_string() }
}

#[cfg(test)]
mod tests {
    use super::*;
    use serde_json::json;

    #[test]
    fn a_copy_with_more_than_a_song_could_have_has_no_words() {
        let words = |lines: usize| {
            let said = json!({"trackName": "Song", "artistName": "Band", "plainLyrics": "la\n".repeat(lines)});
            Copy::of(&said).and_then(|copy| copy.words().map(|words| lines_of(words).count()))
        };
        assert_eq!(words(10_000), Some(10_000));
        assert_eq!(words(10_001), None);
    }

    #[test]
    fn a_song_named_by_signs_alone_is_the_one_of_those_signs() {
        for (title, is_it) in [("♪", true), (" ♪ ", true), ("★", false), ("♪♪", false), ("", false)] {
            let song = Song::new("♪", "Lake Choir");
            let copy = Copy::of(&json!({"trackName": title, "artistName": "Lake Choir"}));
            assert_eq!(copy.is_some_and(|copy| copy.is_exact(&song)), is_it, "{title}");
            let copy = Copy::of(&json!({"trackName": title, "artistName": "Lake Choir"}));
            assert_eq!(copy.is_some_and(|copy| copy.is_full_credit(&song)), is_it, "{title}");
        }
    }

    #[test]
    fn a_copy_may_leave_its_version_to_its_album() {
        let belongs = |title: &str, album: &str, artist: &str| {
            let copy = Copy::of(&json!({"trackName": title, "artistName": artist, "albumName": album}));
            copy.map(|copy| copy.belongs_to(&Song::new("Kite (Live)", "Lake Choir")))
        };
        assert_eq!(belongs("Kite", "Live at the Lake", "Lake Choir"), Some(true));
        assert_eq!(belongs("Kite", "Lakes", "Lake Choir"), Some(false));
        assert_eq!(belongs("Kite (Live)", "Lakes", "Lake Choir"), Some(true));
        assert_eq!(belongs("Kite", "Live at the Lake", "Someone Else"), Some(false));
        assert_eq!(belongs(" ", "Live at the Lake", "Lake Choir"), None);
    }

    fn copy(title: &str, artist: &str) -> Copy {
        Copy { title: title.to_string(), artist: artist.to_string(), said: Value::Null, words: OnceLock::new(), lines: OnceLock::new() }
    }

    #[test]
    fn a_title_in_one_piece_names_a_copy_only_with_both_its_names() {
        assert!(copy("Kite", "Lake Choir").is_named_in("Lake Choir - Kite"));
        assert!(copy("Kite", "Lake Choir").is_named_in("Kite, Lake Choir"));
        assert!(!copy("Kite", "Lake Choir").is_named_in("Kite Lake"));
        // A name of no letters is in every title.
        assert!(!copy("?", "Lake Choir").is_named_in("Lake Choir"));
        assert!(!copy("Kite", "!!!").is_named_in("Kite"));
        assert!(copy("Kite", "Lake Choir").is_named_by("Kite", "Lake Choir"));
        assert!(copy("Kite", "Lake Choir").is_named_by("Lake Choir", "Kite"));
        assert!(!copy("Kite", "Lake Choir").is_named_by("Kite", "Someone Else"));
        assert!(!copy("Kite", "Lake Choir").is_named_by("Someone Else", "Kite"));
    }

    #[test]
    fn an_instrumental_tag_after_a_dash_is_apart_from_the_title() {
        for (title, is_tag) in [
            ("Kite - Instrumental", true),
            ("Kite (Instrumental)", true),
            ("Kite -Instrumental", false),
            ("Kite- Instrumental", false),
            ("Kite-Instrumental", false),
            ("Kite", false),
            ("Boat - Instrumental", false),
        ] {
            assert_eq!(copy(title, "Lake Choir").adds_instrumental_tag_to("Kite"), is_tag, "{title}");
        }
    }
}
