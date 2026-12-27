//! The words in the boxes of Letras's and Genius's pages, each page read in time in step with it.

use super::timed::{could_be_sung, lines_of};
use super::{Found, LETRAS, Lyrics};
use crate::entities;
use crate::page_parts::{PageParts, without_tags};
use crate::pattern::{Pattern, pattern};
use crate::text::{is_blank, spaces_end, trim};
use std::ops::Range;
use std::sync::LazyLock;

const BOX_END: &str = "</div>";
const LETRAS_LEFT: &str = r#"<div class="lyric-translation-left">"#;
const LETRAS_INSTRUMENTAL: &str = "instrumental-lyric";
const STRONG: &str = "<strong>";
const STRONG_END: &str = "</strong>";
/// How far before a cut a box's opening can start and still be one only once the cut joins it, `<div id="pub_` less a letter.
const JOIN_REACH: usize = 12;

static BOX_TAG: LazyLock<Pattern> = LazyLock::new(|| pattern(r"<div\b|</div>"));
static LETRAS_AD: LazyLock<Pattern> = LazyLock::new(|| pattern(r#"<div id="pub_"#));
/// The box of a song's words: what Letras sends a computer's browser, and what it sends a phone's.
static LETRAS_WORDS: LazyLock<[PageParts; 2]> = LazyLock::new(|| {
    [r#"<div class="lyric-original"#, r#"<div class="lyric-content"#]
        .map(|open| PageParts::of_tag(pattern(open), pattern(BOX_END)).whose_tag_ends("\">"))
});
static STANZA: LazyLock<Pattern> = LazyLock::new(|| pattern(r"(?:<br\s*/?>\s*)?</p>\s*<p>"));
static BREAK: LazyLock<Pattern> = LazyLock::new(|| pattern(r"<br\s*/?>"));
static BLANK_LINES: LazyLock<Pattern> = LazyLock::new(|| pattern(r"\n{3,}"));
static GENIUS_NOT_WORDS: LazyLock<PageParts> =
    LazyLock::new(|| PageParts::tag_with(pattern(r"<div\b"), r#"data-exclude-from-selection="true""#));
static GENIUS_BOX: LazyLock<PageParts> = LazyLock::new(|| PageParts::tag_with(pattern(r"<div\b"), r#"data-lyrics-container="true""#));

/// The box tags of a page, and where each box closes: at the first `</div>` after it where as many have closed as opened since.
/// Each is looked for once.
struct BoxTags {
    places: Vec<Range<usize>>,
    /// For each place between the tags, by how many come before it, the first place after it where fewer boxes are open than there.
    fewer_open: Vec<Option<usize>>,
}

impl BoxTags {
    fn of(page: &str) -> Self {
        let places = BOX_TAG.all_in(page);
        let mut fewer_open = vec![None; places.len() + 1];
        let mut open = 0_i64;
        let mut waiting = vec![(0, open)];
        for (at, tag) in places.iter().enumerate() {
            open += if page[tag.clone()] == *BOX_END { -1 } else { 1 };
            while let Some((before, _)) = waiting.pop_if(|(_, count)| *count > open) {
                fewer_open[before] = Some(at + 1);
            }
            waiting.push((at + 1, open));
        }
        Self { places, fewer_open }
    }

    /// Which tag is the first at `place` or after it, or how many there are for none.
    fn first_from(&self, place: usize) -> usize {
        self.places.partition_point(|tag| tag.start < place)
    }

    /// The `</div>` that closes a box opened before tag `tag`, with all from there on in it.
    fn closing(&self, tag: usize) -> Option<Range<usize>> {
        self.fewer_open[tag].map(|place| self.places[place - 1].clone())
    }
}

/// `page` without each box that starts where `opening` finds one, the first again and again, and all that's inside it: from the first
/// opening on the page left, to the `</div>` where as many have closed as opened since. A box that never closes ends it: it and all
/// after it stay. As a cut can join a `<di` to a `v` after it, what's either side of each is looked at again.
fn without_boxes(page: &str, openings: Vec<usize>, opening: impl Fn(&str) -> Option<usize>) -> String {
    let tags = BoxTags::of(page);
    let mut kept = String::with_capacity(page.len());
    let mut from = 0;
    let mut openings = openings.into_iter().peekable();
    loop {
        // One a cut made is first, as all before the cut opened none. It opens before the cut and ends after, by the next ">".
        let tail = kept.floor_char_boundary(kept.len().saturating_sub(JOIN_REACH));
        let window_end = page[from..].find('>').map_or(page.len(), |close| from + close + 1);
        let window = format!("{}{}", &kept[tail..], &page[from..window_end]);
        if let Some(across) = opening(&window).map(|at| tail + at).filter(|at| *at < kept.len()) {
            let Some(close) = tags.closing(tags.first_from(from)) else { break };
            kept.truncate(across);
            from = close.end;
            continue;
        }
        while openings.next_if(|next| *next < from).is_some() {}
        let Some(next) = openings.next() else { break };
        let Some(close) = tags.closing(tags.first_from(next) + 1) else { break };
        kept.push_str(&page[from..next]);
        from = close.end;
    }
    kept + &page[from..]
}

/// `page` without the ads Letras puts between a song's verses, each a box of boxes, taken out whole.
pub(super) fn without_ads(page: &str) -> String {
    let ads = LETRAS_AD.all_in(page).into_iter().map(|ad| ad.start).collect();
    without_boxes(page, ads, |window| LETRAS_AD.find(window).map(|ad| ad.start))
}

/// What a Letras page says of its song.
pub(super) fn letras(page: &str) -> Lyrics {
    let page = without_ads(page);
    // A song in another language has Letras's own translation beside it: its words are the ones on the left.
    let Some(words) = letras_original(&page).or_else(|| LETRAS_WORDS.iter().find_map(|words| words.first_in(&page))) else {
        return Lyrics::None;
    };
    // An instrumental's page says so where the words would be, in the page's language.
    if words.contains(LETRAS_INSTRUMENTAL) {
        return Lyrics::Instrumental;
    }
    let words = without_tags(&BREAK.replaced(&STANZA.replaced(words, "\n\n"), "\n"), "");
    let words = trim(&entities::read(&words)).to_string();
    // More words than any song has are no song's.
    if words.is_empty() || !could_be_sung(&words) { Lyrics::None } else { Lyrics::Found(Found { words, ..Found::from(LETRAS) }) }
}

/// On a page with Letras's own translation beside the song, the song's words, after its name: after the name only when a box ends after
/// it, and up to the first box end.
pub(super) fn letras_original(page: &str) -> Option<&str> {
    let words = spaces_end(page, page.find(LETRAS_LEFT)? + LETRAS_LEFT.len());
    let words = &page[words..];
    let after_name = || words.starts_with(STRONG).then(|| words.split_once(STRONG_END)).flatten()?.1.split_once(BOX_END);
    after_name().or_else(|| words.split_once(BOX_END)).map(|(words, _)| words)
}

/// `page` without the boxes Genius marks as not part of a song's words: its language menu, "Translations" or "Romanization", and the
/// name it opens with.
pub(super) fn without_not_words(page: &str) -> String {
    let first = |page: &str| GENIUS_NOT_WORDS.all_in(page).next().map(|part| part.whole.start);
    without_boxes(page, GENIUS_NOT_WORDS.all_in(page).map(|part| part.whole.start).collect(), first)
}

/// The words in a Genius page's boxes of lyrics, without the name it opens them with, "Song Lyrics", and the verse tags between,
/// "[Chorus: Artist]". None when there are none.
pub(super) fn genius(page: &str, title: &str) -> Option<String> {
    let body = without_not_words(page);
    let boxes: Vec<&str> = genius_boxes(&body).into_iter().filter(|words| !words.chars().all(is_blank)).collect();
    let text = entities::read(&without_tags(&BREAK.replaced(&boxes.join("\n"), "\n"), ""));
    let mut lines: Vec<&str> = lines_of(&text).map(trim).collect();
    // The first box opens with the song's name and "Lyrics", and maybe how the page calls it.
    if lines.first().is_some_and(|line| line.starts_with(title) && line.contains(" Lyrics")) {
        lines.remove(0);
    }
    lines.retain(|line| !is_genius_tag(line));
    let words = BLANK_LINES.replaced(&lines.join("\n"), "\n\n");
    let words = trim(&words);
    (!words.is_empty() && could_be_sung(words)).then(|| words.to_string())
}

fn is_genius_tag(line: &str) -> bool {
    line.strip_prefix('[').and_then(|tag| tag.split_once(']')).is_some_and(|(_, after)| after.is_empty())
}

/// What's in each box of lyrics, to where it closes, or to the end where it doesn't. A box whose tag ends on the `>` of a `</div>`,
/// `<div data-lyrics-container="true"</div>`, closes there, so it has no words. A box inside another is in its words already, so it
/// isn't read again.
pub(super) fn genius_boxes(body: &str) -> Vec<&str> {
    let tags = BoxTags::of(body);
    let mut boxes = Vec::new();
    let mut read = 0;
    for part in GENIUS_BOX.all_in(body) {
        if part.whole.start < read {
            continue;
        }
        let words = part.whole.end;
        read = tags.closing(tags.first_from(part.whole.start) + 1).map_or(body.len(), |close| close.start).max(words);
        boxes.push(&body[words..read]);
    }
    boxes
}
