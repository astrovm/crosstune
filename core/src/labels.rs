//! How a label titles a song's upload: the song first, then its singers, film, actors or channel, each after a bar, "Film:
//! Song Full Song | Singer, Singer" or "Song Song With Telugu Lyrics | Film | Actor, Actor | Channel".

use crate::names::{bare_title, says_another_version};
use crate::pattern::{Pattern, caseless};
use crate::takes;
use crate::text::delimiters::{SPACED_DASHES, inside_version_brackets};
use crate::text::{anycase, capital, is_blank, is_digit, is_letter, letter_before, normalize, trim};
use std::sync::LazyLock;

/// A label's credit list has at least three parts: the song, then two or more credits.
const MULTI_PART: usize = 3;

/// What a label's title says of the upload after the song, longest first, as each is read once and alone: "Song Full Video
/// Song" is "Song". A "*" is any word, as the language in "Song With Telugu Lyrics".
const UPLOAD_WORDS: [&str; 14] = [
    "song with * lyrics", "full video song", "full audio song", "with * lyrics", "full song", "full video", "video song", "audio song",
    "lyrical video", "8k video", "4k video", "hd video", "lyrical", "video",
];
/// Quality words that may follow an upload phrase: "Full Video Song 4k 60fps".
const QUALITY_WORDS: [&str; 4] = ["4k", "8k", "hd", "60fps"];

static VIDEO_NOTE: LazyLock<Pattern> =
    LazyLock::new(|| caseless(r"\((?:video lyric|lyrics? video|lyrical video|music video|official video)\)"));
static JOINED_NAMES: LazyLock<Pattern> = LazyLock::new(|| caseless(r"^(\p{L}+)\s+[x×]\s+(\p{L}+)$"));

/// A title's parts between its bars, the first one whole when it has none.
#[must_use]
pub fn parts(title: &str) -> Vec<&str> {
    title.split("| ").map(trim).filter(|part| !part.is_empty()).collect()
}

/// Whether a title has a label's credit list: at least three parts between bars.
#[must_use]
pub fn is_multi_part(title: &str) -> bool {
    parts(title).len() >= MULTI_PART
}

/// A title without a note about the upload, which is not a name for a different recording.
#[must_use]
pub fn without_video_note(title: &str) -> &str {
    let end = title.trim_end_matches(is_blank);
    match end.rfind('(') {
        Some(at) if letter_before(end, at).is_some_and(is_blank) && VIDEO_NOTE.is_all(&end[at..]) => end[..at].trim_end_matches(is_blank),
        _ => title,
    }
}

/// The separate artist and song from a file named "Artist - Song (Lyric Video)".
#[must_use]
pub fn video_file_names(title: &str) -> Option<(&str, &str)> {
    let name = without_video_note(title);
    let (artist, song) = name.split_once(" - ").filter(|(_, song)| name != title && !song.contains(" - "))?;
    let is_name = |name: &str| name.contains(|letter| is_letter(letter) || is_digit(letter));
    (is_name(artist) && is_name(song)).then(|| (trim(artist), trim(song)))
}

/// An upload may spell out what the release calls by its initials, "Band - Winter X Tide (Night Drive)" for "W X T". Try it
/// only with the artist named before the dash, and never for an explicitly different take.
#[must_use]
pub fn initials(title: &str, artist: &str) -> Option<String> {
    let (credit, name) = title.split_once(" - ")?;
    let credit = normalize(credit);
    if credit.is_empty() || credit != normalize(artist) {
        return None;
    }
    let name = trim(name);
    let bare = bare_title(name);
    let (first, last) = JOINED_NAMES.two_groups(&bare)?;
    // The suffix alone says which take it is. A band called "Live Harbor" doesn't make "(Live)" a studio label.
    if takes::says_another(name).is_some() || says_another_version(name.strip_prefix(bare.as_str()).unwrap_or(name), "", "", true) {
        return None;
    }
    let initial = |name: &str| name.chars().next().map(capital);
    Some(format!("{} X {}", initial(first)?, initial(last)?))
}

/// The song `part`, a label title's first part, names, without what says what the upload is: "Film: Song Full Song", "Full
/// Video: Song" and "Song Song With Telugu Lyrics" are each "Song". None when there's nothing of the kind to leave out, or
/// nothing else: "Full Video Song" alone names none.
#[must_use]
pub fn song_in(part: &str) -> Option<String> {
    cut_song(part).map(|(song, _)| song)
}

/// The song a bar-separated label upload names first, or none when the title has no clear label shape. With only two parts,
/// an ordinary title like "Home Video | Band" or "Re: Stacks | Band" needs a multi-word upload phrase to be cut; three or
/// more are a label's credit list, so a colon, one upload word, or "Song - Film" before the first bar also names the song.
#[must_use]
pub fn song_of(parts: &[&str]) -> Option<String> {
    let [first, _, ..] = parts else { return None };
    let multi_part = parts.len() >= MULTI_PART;
    match cut_song(first) {
        Some((song, phrase)) => (multi_part || phrase).then_some(song),
        None if multi_part => before_film_dash(first).map(str::to_string),
        None => None,
    }
}

/// The song cut from `part`, and whether a multi-word upload phrase was dropped.
fn cut_song(part: &str) -> Option<(String, bool)> {
    // A film, or "Full Video", before a colon: the song is after the last one.
    let after_colon = trim(part.rsplit_once(": ").map_or(part, |(_, song)| song));
    let words: Vec<&str> = after_colon.split(' ').filter(|word| !word.is_empty()).collect();
    let quality = words.iter().rev().take_while(|word| QUALITY_WORDS.contains(&word.to_lowercase().as_str())).count();
    let before_quality = &words[..words.len() - quality];
    let said = UPLOAD_WORDS.iter().map(|words| words.split(' ').collect::<Vec<_>>()).find(|upload| says_upload(before_quality, upload));
    let named = said.as_ref().map_or(words.as_slice(), |said| &before_quality[..before_quality.len() - said.len()]);
    let song = named.join(" ");
    let cut = said.is_some() || after_colon != trim(part);
    (!song.is_empty() && cut).then(|| (song, said.is_some_and(|said| said.len() >= 2)))
}

/// The most dashes looked at in one title. No song has as many.
const MOST_DASHES: usize = 20;

/// The song before a spaced dash in `part`, "Song - Film", or none when there is none outside version brackets.
fn before_film_dash(part: &str) -> Option<&str> {
    let mut from = 0;
    for _ in 0..MOST_DASHES {
        let (at, dash) = SPACED_DASHES.iter().filter_map(|dash| Some((from + part[from..].find(dash)?, dash))).min_by_key(|(at, _)| *at)?;
        let (before, after) = (trim(&part[..at]), &part[at + dash.len()..]);
        if !inside_version_brackets(before, after) {
            return Some(before).filter(|song| !song.is_empty());
        }
        from = at + dash.len();
    }
    None
}

/// Whether `words` end on `upload`, each word of it ignoring case.
fn says_upload(words: &[&str], upload: &[&str]) -> bool {
    let alike = |word: &str, wanted: &str| word.chars().map(anycase).eq(wanted.chars().map(anycase));
    words.len() >= upload.len()
        && words[words.len() - upload.len()..].iter().zip(upload).all(|(word, wanted)| *wanted == "*" || alike(word, wanted))
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn a_film_is_looked_for_after_so_many_dashes() {
        for (dashes, is_found) in [(0, true), (19, true), (20, false)] {
            let song = format!("Song ({})", " - ".repeat(dashes));
            assert_eq!(song_of(&[&format!("{song} - Film"), "Singer", "Label"]), is_found.then_some(song), "{dashes}");
        }
    }
}
