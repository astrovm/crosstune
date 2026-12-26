//! The song a cover covers, by the cover's own title.

use super::bare_title;
use super::editions::em_dashes_start;
use crate::pattern::{Pattern, caseless};
use crate::text::delimiters::{self, CLOSES, DASHES, EM_DASH, OPENS, VERSION, ascii_brackets};
use crate::text::{bracket_tags, brackets_in_order, is_line_break, is_space, letter_at, letter_before, line_end, trim};
use std::ops::Range;
use std::sync::LazyLock;

/// A cover's song: its title, and its artist when the cover's title names them.
#[derive(Clone, Debug, PartialEq, Eq)]
pub struct Covered {
    pub title: String,
    pub artist: Option<String>,
}

static COVER_WORDS: LazyLock<Pattern> = LazyLock::new(|| {
    caseless(r"(?:\bcover(?:ed)?\b|\bin the style of\b|\boriginally (?:performed )?by\b|\bmade famous by\b|カバー|歌ってみた|翻唱|커버)")
});
const COVER_BY: &str = "in the style of|originally (?:performed )?by|made famous by|cover of";
/// Whose song it is, up to the end of the tag, read with ASCII brackets.
static BY: LazyLock<Pattern> = LazyLock::new(|| caseless(&format!(r"(?:{COVER_BY})\s+([^{}]+)", delimiters::class(&CLOSES[..3]))));
/// The same, up to the start of a tag inside it too, "(In the Style of Artist (Live))".
static BY_OWN_NAME: LazyLock<Pattern> =
    LazyLock::new(|| caseless(&format!(r"(?:{COVER_BY})\s+([^{}{}]+)", delimiters::class(&OPENS[..3]), delimiters::class(&CLOSES[..3]))));

/// The song a cover covers, when its title says it's one: "Song (Cyberpunk Shamisen Cover)", "Song - Acoustic Cover", "曲
/// (歌ってみた)". A karaoke track's may name whose it is, "Song (In the Style of Artist)". None for a title that doesn't say
/// so, which is the artist's own song.
#[must_use]
pub fn cover_of(title: &str) -> Option<Covered> {
    let in_brackets = bracket_tags(title, &VERSION).into_iter().find(|tag| COVER_WORDS.is_in(&title[tag.clone()]));
    let tag = in_brackets.or_else(|| after_dash(title))?;
    let song = bare_title(&title[..tag.start]);
    if song.is_empty() {
        return None;
    }
    // Where tags hold tags, the name ends at one, "(In the Style of Artist (Live))"; where not, at the tag's end.
    let by = if brackets_in_order(title, &VERSION) { &BY_OWN_NAME } else { &BY };
    // Read with ASCII brackets, letter for letter, and taken from the tag as it's written.
    let said = &title[tag];
    let read = ascii_brackets(said);
    let artist = by.groups_from(&read, 0).and_then(|groups| groups.get(1).cloned().flatten()).map(|name| {
        let (skipped, letters) = (read[..name.start].chars().count(), read[name].chars().count());
        trim(&said.chars().skip(skipped).take(letters).collect::<String>()).to_string()
    });
    Some(Covered { title: song, artist: artist.filter(|name| !name.is_empty()) })
}

/// "Song - Acoustic Cover": a dash between spaces, or an em dash however it's spaced, then a cover's words on the last line
/// with no dash between, to the end.
fn after_dash(title: &str) -> Option<Range<usize>> {
    let end = line_end(title);
    let line = title[..end].trim_end_matches(|letter| !is_line_break(letter)).len();
    let (mut dash, mut read, mut from) = (None, 0, line);
    while let Some(words) = COVER_WORDS.find_from(title, from) {
        // The last dash before these words comes after those before them, or is the one they had.
        dash = title[read..words.start].rfind(DASHES).map(|at| read + at).or(dash);
        // The space after the dash comes before the words, which start with a letter.
        if let Some(start) = dash.and_then(|dash| tag_start(title, dash)) {
            return Some(start..end);
        }
        (read, from) = (words.start, words.end);
    }
    None
}

/// Where a cover's tag starts at `dash`: at the space before a dash between spaces, and at an em dash after the name, or the
/// space before it, however it's spaced. At the start, "——Cover", the tag is all of it, which names no song.
fn tag_start(title: &str, dash: usize) -> Option<usize> {
    let letter = letter_at(title, dash)?;
    let space_before = |at: usize| letter_before(title, at).filter(|&letter| is_space(letter)).map(|space| at - space.len_utf8());
    let spaced = space_before(dash).filter(|_| letter_at(title, dash + letter.len_utf8()).is_some_and(is_space));
    spaced.or_else(|| {
        (dash > 0 && letter == EM_DASH).then(|| {
            let first = em_dashes_start(title, dash);
            space_before(first).unwrap_or(first)
        })
    })
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn the_dash_before_a_covers_words_is_the_last_one() {
        let song = |title: &str| cover_of(title).map(|cover| cover.title);
        assert_eq!(song("Song - Live - Acoustic Cover").as_deref(), Some("Song"));
        // Words with a dash before them that sets nothing apart, then others with one that does.
        assert_eq!(song("Cover-Up cover - Piano Cover").as_deref(), Some("Cover-Up cover"));
        assert_eq!(song("Song - Cover by Band cover").as_deref(), Some("Song"));
        assert_eq!(song("Song—————Cover").as_deref(), Some("Song"));
        assert_eq!(song("Under-Cover cover"), None);
    }

    #[test]
    fn the_longest_title_is_read_at_once() {
        for start in ["Song", "Song-", "—————-"] {
            assert_eq!(cover_of(&(start.to_string() + &" cover".repeat(500_000))), None, "{start}");
        }
    }
}
