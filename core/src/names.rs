//! How two services' names for one song are compared. Every service writes a name its own way, so "Song 2" is "Song 2
//! (Remastered 2012)", "Zion & Lennox" is "Zion Y Lennox" and "ふたりの夏物語" is "FUTARI NO NATSU MONOGATARI". These say when
//! two names are the same thing anyway.

mod artists;
mod china;
mod covers;
mod editions;
mod evidence;
#[cfg(test)]
mod golden;
mod instrumentals;
#[cfg(test)]
mod recorded;
mod stores;
mod versions;

use crate::Song;
use crate::kana::romaji;
use crate::notes::word_list;
use crate::pattern::{Pattern, pattern};
use crate::text::{is_blank, narrow, normalize};
use crate::videos;
use std::collections::BTreeSet;
use std::sync::LazyLock;

pub(crate) use artists::{
    artist_names, artists, artists_of, band_name, first_artist, is_one_of, lead_artist, lookup_artists, narrow_name, separators_in,
    whole_artist, without_article,
};
pub use artists::{compatible_artists, could_match_part, lead_inside, same_artist};
pub use china::as_china_writes;
pub use covers::{Covered, cover_of};
pub use editions::{album_with_its_edition, bare_title, without_edition_tag, without_featuring};
pub(crate) use editions::{without_guests, without_video_tags};
pub use evidence::whole_title;
pub use instrumentals::{album_of_instrumentals, says_instrumental, sung_along};
pub use stores::{home_store, stores_writing, title_names, with_guests};
pub(crate) use versions::is_only_a_version;
pub use versions::{many_songs, same_but_kanji, same_version, says_another_version};

/// A shorter name has to be at least this long to count when it's inside another's.
const MIN_PARTIAL_ARTIST: usize = 5;

/// The words written in letters and digits: another script's are what the other title spells out.
pub(crate) fn word_set(title: &str) -> BTreeSet<String> {
    word_list(title).into_iter().collect()
}

/// The same name, whatever punctuation, spacing, accents or case write it.
#[must_use]
pub fn same(one: &str, other: &str) -> bool {
    same_name(&without_edition_tag(one), &without_edition_tag(other))
}

/// Two names read as one. A name of marks only, as "♪♪♪", has no letters to keep, so it's the same only as those marks, with
/// a note after them too: "÷ (Deluxe)" isn't "+ (Deluxe)".
pub(crate) fn same_name(one: &str, other: &str) -> bool {
    let marks = |name: &str| narrow(name).replace(is_blank, "");
    if normalize(one) != normalize(other) {
        return false;
    }
    let (one, other) = (bare_title(one), bare_title(other));
    !normalize(&one).is_empty() || !normalize(&other).is_empty() || marks(&one) == marks(&other)
}

/// Whether what a player names by `title` and `artist` is `song`. A video's title names more, "Artist - Song (Official
/// Video)", and its channel may be named "Artist - Topic", or not be the artist at all, when the title names them.
#[must_use]
pub fn names(title: &str, artist: &str, song: &Song) -> bool {
    if title.chars().all(is_blank) {
        return false;
    }
    // Read as the song it names the way the song playing is named: "YOASOBI「アイドル」 Official Music Video".
    let named = videos::video(title, artist);
    let inferred = || {
        named.as_ref().is_some_and(|named| {
            same(&named.title, &song.title) && (evidence::title_words_match(title, &song.title) || names_with_artist(title, song, artist))
        })
    };
    if !(same(title, &song.title) || words_match(title, &song.title) || inferred()) {
        return false;
    }
    if compatible_artists(artist, &song.artist) {
        return true;
    }
    // A guest must be credited by name. The word "Lantern" in "Lantern Band" isn't a credit for Lantern.
    if named.as_ref().is_some_and(|named| {
        same_artist(&named.artist, &song.artist) || same(&named.artist, &song.title) && same_artist(&named.title, &song.artist)
    }) {
        return true;
    }
    let lead = word_set(&first_artist(&song.artist).unwrap_or_default());
    !lead.is_empty() && word_set(title).is_superset(&lead)
}

/// A guessed artist and title need the artist too: "Live Forever - Live" may be a song with a live tag.
fn names_with_artist(title: &str, song: &Song, artist: &str) -> bool {
    let named = videos::named(&videos::comparison_title(title), artist);
    let is_blank_name = |name: &str| name.chars().all(is_blank);
    let by = match song.artist.as_str() {
        by if !is_blank_name(by) => by,
        _ if videos::names_no_artist(artist) => "",
        _ => artist,
    };
    !is_blank_name(&named.artist)
        && !is_blank_name(by)
        && compatible_artists(&named.artist, by)
        && evidence::title_words_match(&named.title, &song.title)
}

/// One of them contains every word of the other, so "Love Me Do" is never "Love Me Tender". A single word only matches the
/// whole of the other title: one word on its own says too little, but two titles reduced to the same word are the same
/// title with a tag left off.
#[must_use]
pub fn words_match(one: &str, other: &str) -> bool {
    let (one_plain, other_plain) = (without_edition_tag(one), without_edition_tag(other));
    // Titles with no Latin letters have no words below, which says nothing: compare their actual letters first.
    if !normalize(one).is_empty() && same_name(&one_plain, &other_plain) {
        return true;
    }
    // Nor do they have words for a note in brackets: "小幸运 (电影《我的少女时代》主题曲)" is "小幸运".
    if word_set(one).is_empty() && word_set(other).is_empty() {
        let bare = normalize(&bare_title(one));
        if !bare.is_empty() && bare == normalize(&bare_title(other)) {
            return true;
        }
    }
    has_every_word(&one_plain, &other_plain) && evidence::title_words_match_plain(one, &one_plain, other, &other_plain)
}

/// Whether the one with fewer words has at least two, all of them in the other, or both are the same word.
fn has_every_word(one: &str, other: &str) -> bool {
    let (ours, theirs) = (word_set(one), word_set(other));
    let (shorter, longer) = if ours.len() <= theirs.len() { (ours, theirs) } else { (theirs, ours) };
    !shorter.is_empty() && (shorter.len() >= 2 || shorter == longer) && longer.is_superset(&shorter)
}

/// Whether `one` and `other` are releases of one song, as Shazam calls the song an app plays "Song (Live at Home)": by one
/// artist, and one name but for what each adds after it.
#[must_use]
pub fn releases_of_one_song(one: &Song, other: &Song) -> bool {
    same(&bare_title(&one.title), &bare_title(&other.title)) && compatible_artists(&one.artist, &other.artist)
}

/// Words that say too little to tell two titles apart, in the languages songs are named in: articles and prepositions, not
/// short words with a meaning of their own, so "Blue Sky" is never "Blue Sun".
const SMALL_WORDS: [&str; 36] = [
    "a", "al", "an", "and", "au", "d", "da", "das", "de", "del", "der", "des", "di", "do", "dos", "du", "e", "el", "en", "et", "il", "in",
    "l", "la", "las", "le", "les", "lo", "los", "of", "the", "un", "una", "une", "uno", "y",
];

/// The same title but for its small words, as sites write them down either way: "Vahos de ayer" for "Vahos del Ayer". Word
/// for word, in order, with at least two other words alike.
#[must_use]
pub fn same_but_small_words(one: &str, other: &str) -> bool {
    if words_match(one, other) {
        return true;
    }
    let is_small = |word: &String| SMALL_WORDS.contains(&word.as_str());
    let (ours, theirs) = (word_list(&without_edition_tag(one)), word_list(&without_edition_tag(other)));
    ours.len() == theirs.len()
        && ours.iter().filter(|word| !is_small(word)).count() >= 2
        && ours.iter().zip(&theirs).all(|(our, their)| our == their || is_small(our) && is_small(their))
}

/// Spellings of one sound, in order: "ch" before "c", and an r that ends a sound before l is read as r.
static SOUNDS: LazyLock<[(Pattern, &str); 11]> = LazyLock::new(|| {
    [
        ("th", "s"),
        ("ph", "f"),
        ("ck|qu?", "k"),
        ("x", "ks"),
        ("c(?=[eiy])", "s"),
        ("c", "k"),
        ("r(?![aeiouy])", ""),
        ("l", "r"),
        ("v", "b"),
        ("z", "s"),
        ("m(?=[bp])", "n"),
    ]
    .map(|(spelled, said)| (pattern(spelled), said))
});

/// Whether `loanword`, a name in katakana, says `latin`, as "プラスティック・ラブ" does "Plastic Love". Japanese puts vowels
/// between consonants, reads l as r, v as b, and leaves out an r that ends a sound, so the two are compared by the
/// consonants they're said with, one off. Said with fewer than `fewest` consonants, a name is too short to tell.
pub(crate) fn sounds_alike(latin: &str, loanword: &str, fewest: usize) -> bool {
    /// Under this many consonants, all must agree.
    const FUZZY: usize = 5;
    let katakana = bare_title(loanword);
    if !katakana.chars().all(|letter| matches!(letter, '゠'..='ヿ') || is_blank(letter)) {
        return false;
    }
    let said = consonants(&romaji(&katakana));
    if said.len() < fewest {
        return false;
    }
    let written = consonants(&bare_title(latin));
    if said.len() < FUZZY { said == written } else { one_edit_apart(&said, &written) }
}

/// The consonants `text` is said with, those that sound alike as one: "Plastic Love" is "prstkrb".
fn consonants(text: &str) -> Vec<char> {
    let mut said = text.to_lowercase();
    said.retain(|letter| letter.is_ascii_lowercase());
    for (spelled, sound) in SOUNDS.iter() {
        said = spelled.replaced(&said, sound);
    }
    let mut kept: Vec<char> = Vec::new();
    for letter in said.chars() {
        if !"aeiouhwy".contains(letter) && kept.last() != Some(&letter) {
            kept.push(letter);
        }
    }
    kept
}

/// Whether `one` becomes `other` with one letter changed, added or taken away at most.
pub(crate) fn one_edit_apart(one: &[char], other: &[char]) -> bool {
    let (shorter, longer) = if one.len() <= other.len() { (one, other) } else { (other, one) };
    let Some(same) = shorter.iter().zip(longer).position(|(one, other)| one != other) else { return longer.len() - shorter.len() <= 1 };
    match longer.len() - shorter.len() {
        0 => shorter[same + 1..] == longer[same + 1..],
        1 => shorter[same..] == longer[same + 1..],
        _ => false,
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn a_name_that_is_only_a_version_names_no_song() {
        for name in ["Live", "En Vivo", "ao vivo", "Acoustic Version", "ライブ", "커버"] {
            assert!(is_only_a_version(name), "{name}");
        }
        for name in ["", "凧", "En", "Version", "Live Forever", "Piano Man", "ライブハウス", "Mystery Girl"] {
            assert!(!is_only_a_version(name), "{name}");
        }
    }

    #[test]
    fn a_name_that_says_no_artist_credits_none() {
        let unknown = Song::new("Song", "");
        assert!(names_with_artist("Band - Song", &unknown, "Band"));
        assert!(!names_with_artist("Various Artists - Song", &unknown, "Various Artists"));
        assert!(names_with_artist("Band - Song", &Song::new("Song", "Band"), "Various Artists"));
    }

    #[test]
    fn a_name_is_the_same_however_it_is_written() {
        assert!(same("Édition", "edition (Remastered 2011)") && same("♪♪", "♪ ♪") && !same("♪", "★"));
        assert!(same("Song—Remastered 2011", "Song") && !same("Song (Live)", "Song"));
        // A name of marks alone is told by them, whatever note follows.
        assert!(same("÷ (Live)", "÷ - Live") && !same("÷ (Live)", "+ (Live)") && !same("÷ (Live)", "÷ (Remix)"));
        assert!(words_match("÷ (Live)", "÷ - Live") && !words_match("÷ (Live)", "+ (Live)"));
        assert!(
            words_match("Love Me Do", "Love Me Do Now") && !words_match("Love Me Do", "Love Me Tender") && !words_match("Rings", "7 Rings")
        );
        assert!(words_match("小幸运 (电影《我的少女时代》主题曲)", "小幸运"));
    }

    #[test]
    fn a_version_is_said_in_a_note_or_by_the_album() {
        for (title, candidate, album, is_it) in [
            ("Live Forever (Live)", "Live Forever", "", false),
            ("Live Forever (Live)", "Live Forever", "Best", false),
            ("Live Forever (Live)", "Live Forever", "Hits (Live)", true),
            ("Live Forever (Live)", "Live Forever - Live in Rio", "", true),
            ("Remix (Remix)", "Remix", "", false),
            // Its edition's cut away first, so what it says after its name is all there.
            ("終わらない歌 (Live)", "終わらない歌 (Live) feat. Guest (Live) feat. Guest", "", true),
            // A label in another script says what its English one does.
            ("Song (ライブ)", "Song (Live)", "", true),
            ("Song (Live)", "Song (ライブ)", "", true),
            ("Song (Live)", "Song", "Hits (ライブ)", true),
            ("Song (ライブ)", "Song", "Hits (Live)", true),
            ("Song (アンプラグド)", "Song (Unplugged)", "", true),
            ("Song (アンプラグド)", "Song (Live)", "", false),
            ("Song (Remix)", "Song (ライブ)", "", false),
            // "Ver." is short for "Version".
            ("Cupid - Twin Ver.", "Cupid (Twin Version)", "", true),
            ("Cupid (Twin Version)", "Cupid", "Twin Ver.", true),
            ("Cupid - Twin Ver.", "Cupid (Twin)", "", false),
            // Not one that says more, or something else.
            ("Song (映画版)", "Song", "Hits (Live)", false),
            ("Song (ライブ) (映画版)", "Song (Live)", "", false),
            ("Song (ライブ Remix)", "Song (ライブ)", "", false),
            // Nor one whose sound was changed.
            ("Song (Acoustic)", "Song (Acoustic) [Sped Up]", "", false),
            ("Song (Remix)", "Song (2022 Remix) - Slowed + Reverb", "", false),
            ("Song (Acoustic) [Sped Up]", "Song (Acoustic) - Sped Up", "", true),
            ("Song (Acoustic) [Sped Up]", "Song (Acoustic)", "", false),
            ("Song (Acoustic)", "Song (Acoustic) [feat. Speed]", "", true),
        ] {
            assert_eq!(same_version(title, candidate, album), is_it, "{title} is {candidate} on {album}");
        }
    }

    #[test]
    fn a_player_names_a_song_by_its_title_and_artist() {
        let idol = Song::new("アイドル", "YOASOBI");
        assert!(names("YOASOBI「アイドル」 Official Music Video", "Ayase", &idol));
        assert!(!names(" ", "YOASOBI", &idol) && !names("夜に駆ける", "YOASOBI", &idol));
        let police = Song::new("Every Little Thing She Does Is Magic", "The Police");
        assert!(names("Police, The   Every Little Thing She Does Is Magic Audio Flac", "keyloginhot", &police));
        assert!(!names("Every Little Thing She Does Is Magic", "Someone Else", &police));
        assert!(names("Every Little Thing She Does Is Magic", "", &police));
        assert!(names("Fake Song - Fake Band", "x", &Song::new("Fake Song", "Fake Band")));
        assert!(!names("Live Forever - Live", "Someone", &Song::new("Live", "Another")));
        let hello = Song::new("Hello", "");
        assert!(
            names("Fake Band - Hello", "Fake Band", &hello)
                && !names("Fake Band - Hello", "Uploader", &hello)
                && !names("Fake Band - Hello", "", &hello)
        );
    }

    #[test]
    fn a_loanword_sounds_like_the_word_it_borrows() {
        assert!(sounds_alike("Plastic Love", "プラスティック・ラブ", 3) && sounds_alike("Idol", "アイドル", 2));
        assert!(!sounds_alike("Idol", "アイドル", 3) && !sounds_alike("Love", "愛", 1) && !sounds_alike("Fake", "プラスティック・ラブ", 3));
        let letters = |text: &str| text.chars().collect::<Vec<_>>();
        for (one, other, near) in [
            ("abc", "abc", true),
            ("abc", "axc", true),
            ("abc", "abcd", true),
            ("abc", "xabc", true),
            ("abc", "axy", false),
            ("abc", "a", false),
            ("a", "abc", false),
        ] {
            assert_eq!(one_edit_apart(&letters(one), &letters(other)), near, "{one} {other}");
        }
    }
}
