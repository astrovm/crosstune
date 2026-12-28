//! When a title or an album says no one sings in it.

use super::artists::{artists, narrow_name};
use super::{covers, is_one_of, word_set};
use crate::pattern::{Pattern, SPACES_START, caseless, pattern};
use crate::takes::without_added_songs;
use crate::text::delimiters::{NORMALIZED, TAG, TAG_DASHES, class};
use crate::text::{is_blank, narrow};
use std::sync::LazyLock;

/// A word saying no one sings, not inside another word, nor the end of one joined by a hyphen, "Show-Off Vocal". A word in
/// Chinese or Japanese may say "version" after it, "伴奏版".
static INSTRUMENTAL_WORD: LazyLock<Pattern> = LazyLock::new(|| {
    caseless(concat!(
        r"(?<![\p{L}\p{N}])(?<![\p{L}\p{N}]-)(?:instrumentale?|inst\.?|off[ -]?vocal|(?-i:MR)|인스트루멘탈|",
        r"(?:伴奏|オフボーカル|纯音乐|純音樂|純音楽)(?:版本?|バージョン)?)(?![\p{L}\p{N}])",
    ))
});
static SHORT_FORM: LazyLock<Pattern> = LazyLock::new(|| caseless(r"inst\.?|MR"));
static INSTRUMENTALS: LazyLock<Pattern> = LazyLock::new(|| caseless(r"(?<=instrumental)s\b"));
/// A voice in the recording, other than in "off vocal": "(Vocal Mix)", "(A Cappella & Instrumental)".
static VOICE_IN: LazyLock<Pattern> = LazyLock::new(|| caseless(r"(?<!off )(?<!off-)\bvocals?\b|\ba[ -]?capp?ella\b"));
/// What a tag naming a part of a song, or what it's from, or where it was played, says: "(with Instrumental Break)".
const PART_WORDS: [&str; 11] = ["with", "intro", "outro", "break", "interlude", "bridge", "from", "film", "movie", "live", "hall"];
/// What says a tag isn't the recording's: "(Not Instrumental)", or names who made it, "(Prod. Instrumental)".
const NOT_SAID: [&str; 4] = ["not", "non", "prod", "produced"];
const SAYS_VERSION: [&str; 3] = ["ver", "version", "versao"];
/// More than any title says it has no singer in. All that's before each is read, which for thousands of them takes seconds.
const MOST_TAGS: usize = 20;
/// Where a singer may be named, in brackets or not: "[feat. Singer]", "with Singer", "x Singer". Each place, as it reads no
/// letter: one after a tag names a singer after it.
static SINGER_AFTER: LazyLock<Pattern> =
    LazyLock::new(|| caseless(&format!(r"(?=[\s{}](?:feat\.?|ft\.?|featuring|with|x|×)\s+\S)", class(TAG.opens))));
/// An album of tracks to sing over, "(Karaoke Version)", "(Backing Tracks)", "(Minus One)".
static ACCOMPANIMENT: LazyLock<Pattern> = LazyLock::new(|| caseless(r"karaoke|カラオケ|\bbacking tracks?\b|\bminus ones?\b"));
/// What YouTube adds to an artist's name for their channel: "BandVEVO", "Band - Topic".
static CHANNEL: LazyLock<Pattern> = LazyLock::new(|| pattern(&format!(r"VEVO$|{SPACES_START}\s*+-\s*+Topic$")));
static BRACKET_TAG: LazyLock<Pattern> = LazyLock::new(|| {
    let (opens, closes) = (class(NORMALIZED.opens), class(NORMALIZED.closes));
    pattern(&format!("[{opens}]([^{opens}{closes}]*)[{closes}]"))
});
/// What follows a dash, or a tilde, which a Japanese title may put right after its name: "曲〜伴奏〜".
static DASH_TAG: LazyLock<Pattern> = LazyLock::new(|| {
    let dashes = class(&TAG_DASHES);
    pattern(&format!(r"(?:(?<=\s)[{dashes}]\s?|[~〜])([^{dashes}~〜]*)"))
});
/// "Off vocal" ending the title with nothing around it, after a name in Chinese, Japanese or Korean, "曲 Off Vocal", or with
/// "ver." after it, "Song off vocal ver.": "Kiss Off Vocal" may be the song "Kiss Off" sung.
static OFF_VOCAL_AT_END: LazyLock<Pattern> = LazyLock::new(|| {
    caseless(
        r"(?:(?<=[\u3040-\u30ff\u3400-\u4dbf\u4e00-\u9fff\uac00-\ud7af])\s*off[ -]?vocal(?:\s+ver(?:sion|\.)?)?|\soff[ -]?vocal\s+ver(?:sion|\.)?)\s*$",
    )
});
/// A track made to sing along to, as karaoke labels name theirs, or one shown with the words, or to sing over.
static SING_ALONG: LazyLock<Pattern> =
    LazyLock::new(|| caseless(r"karaoke|カラオケ|\bmade popular by\b|\blyrics?\b|\bsing[- ]?along\b|\bminus one\b|\bbacking track\b"));

/// Whether `title` says no one sings in the recording: "Song (Instrumental)", "Song - Inst.", "曲 (伴奏版)", "曲 off vocal
/// ver.". Not a karaoke track's or a cover's, which is sung along to, nor one that says a voice is in it too, "Song (Vocal &
/// Instrumental)", or names a singer after the tag. Nor a tag that names a part of it, "(with Instrumental Break)", nor a
/// song of that name, "Band - Instrumental" by Band, or by their channel, "BandVEVO".
#[must_use]
pub fn says_instrumental(title: &str, artist: &str) -> bool {
    // Written in full-width or half-width letters it says the same. It's read as the artist's name is, so "℃-ute -
    // Instrumental" by ℃-ute starts with their name.
    let name = narrow_name(title);
    if sung_along(&name, artist) || covers::cover_of(&name).is_some() || VOICE_IN.is_in(&name) {
        return false;
    }
    // A guest named before the tag is the song's, "Song (feat. Guest) [Instrumental]"; after it, they sing in this mix.
    let last_singer = SINGER_AFTER.all_in(&name).last().map(|place| place.start);
    let says = |at: usize, tag: &str| last_singer.is_none_or(|singer| at > singer) && only_instrumental(tag);
    // What follows "Artist - " is the song's name, not a tag; a video's channel is named for the artist.
    let by = CHANNEL.replaced(artist, "");
    BRACKET_TAG.all_with_group(&name).into_iter().any(|(found, tag)| says(found.start, tag))
        || DASH_TAG
            .all_with_group(&name)
            .into_iter()
            .filter(|(found, tag)| says(found.start, tag))
            .take(MOST_TAGS)
            .any(|(found, _)| !is_theirs(&name[..found.start], &by))
        || OFF_VOCAL_AT_END.is_in(&name)
}

/// Whether `before`, what's before a dash, names the artist `by`, or any it names up to there. No one's when `by` is blank.
fn is_theirs(before: &str, by: &str) -> bool {
    if by.chars().all(is_blank) {
        return false;
    }
    let theirs = artists(by);
    theirs.is_empty() || artists(before).iter().any(|name| is_one_of(name, &theirs))
}

/// Whether `title` or `artist` says it's a track to sing along to, which shows the song's words.
#[must_use]
pub fn sung_along(title: &str, artist: &str) -> bool {
    SING_ALONG.is_in(&narrow(title)) || SING_ALONG.is_in(artist)
}

/// Whether an album's name says it's of instrumentals, "Album (Instrumentals)", "专辑 (伴奏版)", "Album (Karaoke Version)":
/// its recordings are named as the sung ones. "Inst." and "MR", short for other words too, say so only as a whole tag. One that adds
/// them to its songs, "Song (Main + Instrumental)", is of the sung ones.
#[must_use]
pub fn album_of_instrumentals(album: &str) -> bool {
    let name = INSTRUMENTALS.replaced(&narrow(&without_added_songs(album)), "");
    INSTRUMENTAL_WORD.all_in(&name).into_iter().any(|word| !SHORT_FORM.is_all(&name[word]))
        || ACCOMPANIMENT.is_in(&name)
        || BRACKET_TAG.all_with_group(&name).into_iter().chain(DASH_TAG.all_with_group(&name)).any(|(_, tag)| only_instrumental(tag))
}

/// Whether a tag, what's in brackets or after a dash, says the whole recording is an instrumental.
fn only_instrumental(tag: &str) -> bool {
    let Some(said) = INSTRUMENTAL_WORD.find(tag) else { return false };
    let rest = word_set(&format!("{}{}", &tag[..said.start], &tag[said.end..]));
    if rest.iter().any(|word| PART_WORDS.contains(&word.as_str()) || NOT_SAID.contains(&word.as_str())) {
        return false;
    }
    // "Inst." and "MR" are short for other words too, so they say it alone, or with "Ver." only.
    !SHORT_FORM.is_all(&tag[said]) || rest.iter().all(|word| SAYS_VERSION.contains(&word.as_str()))
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn a_tag_said_over_and_over_is_read_only_so_often() {
        let says = |before: &str, times: usize| says_instrumental(&format!("Walkers{before}{}", " - inst".repeat(times)), "Walkers");
        assert!(!says("", 1) && !says("", 5_000));
        // The song's own name after the dash isn't the artist's, whatever is said before it.
        assert!(says_instrumental("Walk - inst", "Walkers") && !says_instrumental("Walkers - Song", "Walkers"));
        assert!(says_instrumental("Night - Song - inst", "Walkers"));
    }
}
