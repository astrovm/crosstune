//! Timed words, as LRCLIB and most players write them, "[01:02.34] A line", and as NetEase times them word by word.

use super::tidy::{cut_notes, without_notes};
use super::{Line, SAME_LENGTH_MS, Word};
use crate::pattern::{Pattern, caseless, pattern};
use crate::text::{anycase, digit_value, filled, is_blank, narrow, trim};
use std::collections::HashSet;
use std::ops::Range;
use std::sync::LazyLock;

/// A blank this long or longer is a pause worth showing.
const PAUSE_MS: i64 = 5_000;
/// Faster than the fastest rap, by syllables or words.
const SOUNDS_PER_SECOND: i64 = 12;
/// Too short to tell: "Oh, yeah" can go by in a moment.
const MIN_SOUNDS: i64 = 3;
const RUSHED_LINES: usize = 2;
/// Past any time a song has, over 31 years: a longer one is a mistake, and adding to it could run over what a number holds.
const MAX_MS: i64 = 1_000_000_000_000;
/// More letters than are sung in any song, a line's as often as it's sung: a short sheet can have a long line sung thousands of
/// times, which would fill the memory.
const MAX_SUNG: u64 = 1_000_000;
/// More lines than any song has.
const MAX_LINES: usize = 10_000;

static SYLLABLE: LazyLock<Pattern> = LazyLock::new(|| pattern(r"[\u3040-\u30FF\u4E00-\u9FFF\uAC00-\uD7AF]"));
static LATIN_WORD: LazyLock<Pattern> = LazyLock::new(|| pattern(r"[A-Za-z\u00C0-\u024F']+"));
/// A line's time: "[01:02.34]". NetEase ends the stamp of a line it has no time for with "-1", as in "[00:00.00-1]", which is
/// no part of the time. Some copies leave out the dot, "[01:0234]".
static STAMP: LazyLock<Pattern> = LazyLock::new(|| pattern(r"\[(\d{1,3}):(\d{1,2})(?:[.:]?(\d{1,3}))?(?:-\d+)?\]"));
/// A word's time in a line, as enhanced LRC writes it: "<01:02.34>".
static WORD_STAMP: LazyLock<Pattern> = LazyLock::new(|| pattern(r"<(\d{1,3}):(\d{1,2})(?:[.:](\d{1,3}))?>"));
/// A line as NetEase times it word by word: "[start,length]" and then "(start,length,0)" before each word.
static NETEASE_LINE: LazyLock<Pattern> = LazyLock::new(|| pattern(r"^\[(\d+),(\d+)\]"));
static NETEASE_WORD: LazyLock<Pattern> = LazyLock::new(|| pattern(r"\((\d+),\d+,\d+\)"));
/// "[offset:+500]": how many milliseconds sooner every line comes, or later when it's less than none.
static OFFSET: LazyLock<Pattern> = LazyLock::new(|| caseless(r"\[offset:\s*([+-]?\d+)\s*\]"));
/// A web address, as a lyrics site's ad for itself: "{more ILLIT lyrics at lyricsify.com/u/KPopLRCFiles}".
static WEB_ADDRESS: LazyLock<Pattern> = LazyLock::new(|| caseless(r"https?://|www\.|\b[a-z0-9-]{1,63}\.[a-z]{2,6}/"));

/// The lines of `text`, apart by "\n", "\r" or both.
pub(super) fn lines_of(text: &str) -> impl Iterator<Item = &str> + Clone {
    text.split("\r\n").flat_map(|part| part.split(['\n', '\r']))
}

/// Whether a line says when it's sung.
pub(super) fn is_timed(line: &str) -> bool {
    STAMP.starts(line).is_some()
}

/// Whether a line is a site's ad, which no one sings.
pub(super) fn is_ad(line: &str) -> bool {
    WEB_ADDRESS.is_in(line)
}

fn is_sung(line: &str) -> bool {
    let is_sung = |line: &str| !line.chars().all(is_blank) && !is_music_mark(line);
    !is_ad(line) && is_sung(cut_notes(line).as_deref().unwrap_or(line))
}

/// Whether `words` are a song's: more than ads and notes, and no more than one could have.
pub(super) fn could_be_sung(words: &str) -> bool {
    is_as_long_as_a_songs(words) && lines_of(words).any(is_sung)
}

fn is_as_long_as_a_songs(words: &str) -> bool {
    words.encode_utf16().count() as u64 <= MAX_SUNG && lines_of(words).nth(MAX_LINES).is_none()
}

/// Whether words are a song's, and their lines no more than one has, as all that are found: a kept file can say anything.
pub(super) fn fit_a_song(words: &str, lines: &[Line]) -> bool {
    let sung = lines.iter().map(|line| line.text.encode_utf16().count() as u64).sum::<u64>();
    could_be_sung(words) && lines.len() <= MAX_LINES && sung <= MAX_SUNG
}

/// A time in ms, in any script's digits, or none for one longer than any song has.
pub(super) fn millis(text: &str) -> Option<i64> {
    let digits = text.strip_prefix(['-', '+']).unwrap_or(text);
    digits.chars().next()?;
    let ms = digits.chars().try_fold(0, |ms: i64, digit| Some(ms * 10 + i64::from(digit_value(digit)?)).filter(|ms| *ms <= MAX_MS))?;
    Some(if text.starts_with('-') { -ms } else { ms })
}

/// The fraction is decimals of a second: ".5" is half of one, ".05" a twentieth.
fn stamp_ms(text: &str, groups: &[Option<Range<usize>>]) -> i64 {
    let said = |index: usize| groups.get(index).cloned().flatten().map_or("", |group| &text[group]);
    let of = |index: usize| millis(said(index)).unwrap_or(0);
    let millis = (0..3).fold(0, |millis, at| millis * 10 + said(3).chars().nth(at).and_then(digit_value).map_or(0, i64::from));
    (of(1) * 60 + of(2)) * 1000 + millis
}

fn offset_in(lrc: &str) -> i64 {
    let starts = lines_of(lrc).find_map(|line| {
        OFFSET.starts(line)?;
        let groups = OFFSET.groups_from(line, 0)?;
        Some(&line[groups.get(1)?.clone()?])
    });
    starts.and_then(millis).unwrap_or(0)
}

/// Whether a line is a contributor's mark where nothing is sung: notes alone, or around "Music" in any lettering, "♪♪𝓜𝓾𝓼𝓲𝓬♪♪".
pub(super) fn is_music_mark(text: &str) -> bool {
    let bare: String = text.chars().filter(|letter| !('♩'..='♬').contains(letter)).collect();
    bare != text && (bare.chars().all(is_blank) || trim(&narrow(&bare)).chars().map(anycase).eq("music".chars()))
}

/// The timed lines in `lrc`, in the order they're sung, moved as its offset tag says. A line sung more than once carries a
/// stamp for each time; tags such as "[ar: Artist]" and lines with no stamp aren't words, and are left out. One that only
/// marks music is blank. A sheet with more words or lines than any song is no song's, and has no lines.
pub(super) fn parse(lrc: &str) -> Vec<Line> {
    let offset = offset_in(lrc);
    let moved = |ms: i64| (ms - offset).max(0);
    let mut lines = Vec::new();
    let mut sung = 0;
    for raw in lines_of(lrc) {
        let mut stamps = Vec::new();
        let mut rest = raw;
        while let Some(length) = STAMP.starts(rest) {
            stamps.extend(STAMP.groups_from(rest, 0).map(|groups| moved(stamp_ms(rest, &groups))));
            rest = &rest[length..];
        }
        if stamps.is_empty() {
            continue;
        }
        if is_music_mark(&WORD_STAMP.replaced(rest, "")) {
            rest = "";
        }
        // Enhanced LRC times each word too; a line sung more than once can't say which time they're for. Words out of order, or before
        // their line, are timed wrong, and only the line's time is left.
        let words = if let [line] = stamps[..] {
            let found = each_stamp(&WORD_STAMP, rest, |groups| Some(moved(stamp_ms(rest, groups))));
            let words = timed_words(rest, found.unwrap_or_default());
            let is_timed_right = words.is_sorted_by_key(|word| word.ms) && words.first().is_none_or(|first| first.ms >= line);
            if is_timed_right { words } else { Vec::new() }
        } else {
            Vec::new()
        };
        let text = trim(&WORD_STAMP.replaced(rest, "")).to_string();
        sung += stamps.len() as u64 * text.encode_utf16().count() as u64;
        if sung > MAX_SUNG || lines.len() + stamps.len() > MAX_LINES {
            return Vec::new();
        }
        lines.extend(stamps.into_iter().map(|ms| Line { ms, text: text.clone(), words: words.clone(), end_ms: None }));
    }
    lines.sort_by_key(|line| line.ms);
    lines
}

/// The lines NetEase times word by word, "[12340,2000](12340,500,0)Hello (12840,600,0)world", in the order they're sung. The
/// credits it opens with are written another way, and left out, as is a line with a time no number holds.
pub(super) fn parse_word_by_word(yrc: &str) -> Vec<Line> {
    // The line before a mark says when it ends itself, so there's no need of a pause.
    let is_sung = |line: &Line| !line.text.is_empty() && !is_music_mark(&line.text);
    let mut lines: Vec<Line> = lines_of(yrc).filter_map(word_by_word_line).filter(is_sung).collect();
    lines.sort_by_key(|line| line.ms);
    lines
}

fn word_by_word_line(raw: &str) -> Option<Line> {
    let raw = trim(raw);
    let groups = NETEASE_LINE.groups_from(raw, 0)?;
    let of = |index: usize| groups.get(index).cloned().flatten();
    let rest = &raw[of(0)?.end..];
    if rest.contains(crate::text::is_line_break) {
        return None;
    }
    let (ms, length) = (millis(&raw[of(1)?])?, millis(&raw[of(2)?])?);
    let words = each_stamp(&NETEASE_WORD, rest, |groups| millis(&rest[groups.get(1)?.clone()?]))?;
    let words = timed_words(rest, words);
    let text = trim(&words.iter().map(|word| word.text.as_str()).collect::<String>()).to_string();
    let end_ms = (length > 0).then_some(ms + length);
    Some(Line { ms, text, words, end_ms })
}

/// Each of `stamps` in `text`, and the time `read` reads in it: none when one has no time.
fn each_stamp(stamps: &Pattern, text: &str, read: impl Fn(&[Option<Range<usize>>]) -> Option<i64>) -> Option<Vec<(Range<usize>, i64)>> {
    let found = stamps.all_in(text).into_iter();
    found.map(|place| Some((place.clone(), read(&stamps.groups_from(text, place.start)?)?))).collect()
}

/// The words in `text`, each after the stamp that times it; none unless every word has one. Spaces stay with the word before
/// them, so the words together are the line.
fn timed_words(text: &str, stamps: Vec<(Range<usize>, i64)>) -> Vec<Word> {
    let mut words: Vec<Word> = Vec::new();
    let Some((first, _)) = stamps.first() else { return words };
    if !text[..first.start].chars().all(is_blank) {
        return words;
    }
    let ends = stamps.iter().skip(1).map(|(next, _)| next.start).chain([text.len()]);
    for ((place, ms), end) in stamps.iter().zip(ends) {
        let piece = &text[place.end..end];
        // Only a space, it goes with the word before; a last stamp with nothing after only says when the line ends.
        if let Some(piece) = filled(piece.to_string()) {
            words.push(Word { ms: *ms, text: piece });
        } else if let Some(last) = words.last_mut() {
            last.text.push_str(piece);
        }
    }
    trim_ends(&mut words);
    words
}

/// `words` without the spaces before the first and after the last.
pub(super) fn trim_ends(words: &mut [Word]) {
    if let Some(first) = words.first_mut() {
        first.text = first.text.trim_start_matches(is_blank).to_string();
    }
    if let Some(last) = words.last_mut() {
        last.text.truncate(last.text.trim_end_matches(is_blank).len());
    }
}

/// `lines` without the blank ones that only end a line, which most timed words have after each: a blank stays only where
/// nothing is sung for a while, e.g. a solo, and only once.
pub(super) fn with_pauses(lines: Vec<Line>) -> Vec<Line> {
    let nexts: Vec<Option<(i64, bool)>> = lines.iter().skip(1).map(|line| Some((line.ms, line.is_blank()))).chain([None]).collect();
    let stays =
        |line: &Line, next: Option<(i64, bool)>| !line.is_blank() || next.is_some_and(|(ms, blank)| !blank && ms - line.ms >= PAUSE_MS);
    lines.into_iter().zip(nexts).filter(|(line, next)| stays(line, *next)).map(|(line, _)| line).collect()
}

/// Whether `lines` are timed badly: lines that go by faster than anyone sings them, more than once. One such line can be a
/// slip; more mean they were timed by guesswork, or for another take.
pub(super) fn rushed(lines: &[Line]) -> bool {
    let quick = lines.windows(2).filter(|pair| {
        let sounds = sounds_in(&pair[0].text);
        // A line no sheet has a time for says nothing of how quick the one before it is.
        pair.iter().all(Line::is_timed) && sounds >= MIN_SOUNDS && (pair[1].ms - pair[0].ms) * SOUNDS_PER_SECOND < sounds * 1000
    });
    quick.count() >= RUSHED_LINES
}

/// About how many sounds a line has, to sing it: a word for each in Latin letters, and a syllable for each Japanese kana,
/// Chinese character or Korean block.
fn sounds_in(text: &str) -> i64 {
    (SYLLABLE.all_in(text).len() + LATIN_WORD.all_in(text).len()) as i64
}

/// Whether the times can be true. Impossible ones aren't useful even when the words and the recording's name match.
pub(super) fn usable(lines: &[Line], length_ms: Option<i64>) -> bool {
    let has_words = lines.iter().any(|line| is_sung(&line.text));
    let fits = |line: &Line| {
        line.ms >= 0
            // A site's ad or a note on how it's sung can come after the end.
            && length_ms.is_none_or(|length| line.ms < length || !is_sung(&line.text))
            && line.end_ms.is_none_or(|end| end >= line.ms)
            && line.words.iter().all(|word| word.ms >= line.ms && line.end_ms.is_none_or(|end| word.ms <= end))
            && line.words.is_sorted_by_key(|word| word.ms)
    };
    has_words && lines.iter().all(fits) && lines.is_sorted_by_key(|line| line.ms)
}

/// Reuploads of the same timing sheet supply one vote, however many albums list them.
pub(super) fn independent(copies: Vec<Vec<Line>>) -> Vec<Vec<Line>> {
    let mut seen = HashSet::new();
    copies.into_iter().filter(|lines| seen.insert(sung_at(lines))).collect()
}

/// When the last of `lines` that's sung is, or the last word where they're timed too, which can be of a line that another starts
/// over. A note on how it's sung that ends a sheet, "(x2)", is no line of it, nor is a site's ad. None when nothing is.
fn last_sung_ms(lines: &[Line]) -> Option<i64> {
    let is_heard = |line: &&Line| line.is_timed() && is_sung(&line.text);
    let last_of = |line: Line| {
        let word = line.words.iter().rfind(|word| is_sung(&word.text));
        word.map_or(line.ms, |word| word.ms.max(line.ms))
    };
    lines.iter().filter(is_heard).filter_map(|line| without_notes(line.clone())).map(last_of).max()
}

/// Whether all that's sung of `lines` is in a recording this long, or there's no telling.
pub(super) fn end_in(lines: &[Line], length_ms: Option<u64>) -> bool {
    let end = length_ms.map(|length| i64::try_from(length.saturating_add(SAME_LENGTH_MS)).unwrap_or(i64::MAX));
    end.zip(last_sung_ms(lines)).is_none_or(|(end, last)| last <= end)
}

/// When each line with words is sung.
pub(super) fn sung_at(lines: &[Line]) -> Vec<i64> {
    lines.iter().filter(|line| !line.is_blank()).map(|line| line.ms).collect()
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn a_time_is_one_a_song_can_have() {
        let times = ["1500", "+7", "-20", "２０", "1000000000000", "-1000000000000"].map(millis);
        assert_eq!(times, [Some(1_500), Some(7), Some(-20), Some(20), Some(MAX_MS), Some(-MAX_MS)]);
        assert_eq!(["", "-", "1x", "1000000000001", "99999999999999999999"].map(millis), [None; 5]);
    }

    #[test]
    fn words_timed_wrong_leave_the_line_its_time() {
        for (line, words) in [
            ("<00:10.00>Alpha <00:11.00>bravo", &[10_000, 11_000][..]),
            ("<00:10.00>Alpha <00:10.00>bravo", &[10_000, 10_000]),
            ("<00:09.99>Alpha <00:11.00>bravo", &[]),
            ("<00:12.00>Alpha <00:11.00>bravo", &[]),
            ("Alpha bravo", &[]),
        ] {
            let lines = parse(&format!("[00:10.00]{line}\n[00:20.00]<00:20.00>Charlie <00:21.00>delta"));
            let times = |line: &Line| line.words.iter().map(|word| word.ms).collect::<Vec<i64>>();
            assert_eq!(lines.iter().map(times).collect::<Vec<_>>(), [words.to_vec(), vec![20_000, 21_000]], "{line}");
            assert_eq!((lines[0].ms, lines[0].text.as_str()), (10_000, "Alpha bravo"), "{line}");
            assert!(usable(&lines, Some(200_000)), "{line}");
        }
    }

    #[test]
    fn a_song_is_last_sung_at_its_last_line_or_word() {
        let last = |sheet: &str| last_sung_ms(&parse(&format!("[00:01.00]First\n{sheet}")));
        for (sheet, ms) in [
            ("", 1_000),
            ("[03:10.00]Last", 190_000),
            // A note, a pause, a mark or an ad that ends a sheet isn't sung.
            ("[03:10.00]Last\n[03:35.00](x2)", 190_000),
            ("[03:10.00]Last\n[03:35.00] ", 190_000),
            ("[03:10.00]Last\n[03:35.00]♪\n[03:36.00]More at www.lyrics.example", 190_000),
            ("[03:35.00]Last (x2)", 215_000),
            // Its words say more than when it starts, but for a note timed as one, however many words it's timed as.
            ("[03:10.00]<03:10.00>Very <03:35.00>last", 215_000),
            ("[03:10.00]<03:10.00>Last <03:35.00>(x2)", 190_000),
            ("[03:10.00]<03:10.00>Last <03:35.00>(repeat <03:36.00>2 times)", 190_000),
            ("[03:10.00]<03:10.00>Last <03:35.00>♪", 190_000),
            ("[03:10.00]<03:09.00>Last", 190_000),
            // The next line can start while the last word of the one before is still to come.
            ("[03:00.00]<03:00.00>Held <03:25.00>long\n[03:10.00]<03:10.00>Over <03:11.00>it", 205_000),
            ("[03:00.00]<03:00.00>Held <03:25.00>(x2)\n[03:10.00]Over it", 190_000),
        ] {
            assert_eq!(last(sheet), Some(ms), "{sheet}");
        }
        assert_eq!(last_sung_ms(&[Line::new(5, "Sung"), Line::new(Line::UNMATCHED, "Not placed")]), Some(5));
        assert_eq!(last_sung_ms(&[Line::new(5, "(x2)")]), None);
        assert_eq!(last_sung_ms(&[]), None);
    }

    #[test]
    fn a_stamp_without_its_dot_is_read() {
        let lines = [Line::new(1_500, "First"), Line::new(15_550, "Second"), Line::new(62_345, "Third")];
        assert_eq!(parse("[00:01.50] First\n[00:1555] Second\n[01:02345] Third"), lines);
    }

    #[test]
    fn a_line_that_only_marks_music_is_blank() {
        let sung = |line: &str| parse(&format!("[00:01.00]{line}")).remove(0).text;
        for mark in ["♪", " ♫ ♬\u{3000}♩", "♪♪𝓜𝓾𝓼𝓲𝓬♪♪", "♪ MUSIC ♪"] {
            assert_eq!(sung(mark), "", "{mark}");
        }
        // Timed as a word is, it's still no word.
        assert_eq!(parse("[00:01.00]<00:01.00>♪ <00:02.00>\n[00:03.00]Next"), [Line::new(1_000, ""), Line::new(3_000, "Next")]);
        for words in ["Music", "♪ Music takes me", "♪ La la ♪", "♨", "♭"] {
            assert_eq!(sung(words), words);
        }
    }

    #[test]
    fn neteases_marks_are_no_words() {
        let sung = |line: &str| parse_word_by_word(&format!("[1000,1000](1000,1000,0)One\n{line}\n[9000,1000](9000,1000,0)Two")).len();
        for mark in ["[3000,1000](3000,1000,0)♪", "[3000,1000](3000,500,0)♪ (3500,500,0)Music", "[3000,1000](3000,1000,0) "] {
            assert_eq!(sung(mark), 2, "{mark}");
        }
        assert_eq!(sung("[3000,1000](3000,500,0)♪ (3500,500,0)La"), 3);
    }

    #[test]
    fn a_sheet_sings_no_more_than_a_song_can() {
        // Each of its letters is two to a phone.
        let sheet = |times: usize, length: usize| "[00:02.00]".repeat(times) + &"𠮷".repeat(length);
        assert_eq!(parse(&sheet(500, 1_000)).len(), 500);
        assert_eq!(parse(&(sheet(500, 1_000) + "\n[00:03.00]a")).len(), 0);
        assert_eq!(parse(&sheet(10_000, 100_000)).len(), 0);
        // Nor in more lines, whatever is in them.
        assert_eq!(parse(&("[00:01.00]a\n".repeat(9_999) + "[00:02.00]b")).len(), 10_000);
        assert_eq!(parse(&("[00:01.00]a\n".repeat(9_999) + "[00:02.00][00:03.00]b")).len(), 0);
        assert_eq!(parse(&("[00:01.00]a\n".repeat(200) + &"[00:02.00]".repeat(200) + "b")).len(), 400);
        assert!(could_be_sung(&"𠮷".repeat(500_000)) && !could_be_sung(&("𠮷".repeat(500_000) + "a")));
        assert!(could_be_sung(&("a".to_string() + &"\n".repeat(9_999))) && !could_be_sung(&("a".to_string() + &"\n".repeat(10_000))));
    }

    #[test]
    fn no_one_sings_an_ad() {
        for ad in ["More lyrics at www.lyrics.example", "HTTPS://lyrics.example", "{more at lyrics.site/u/files}", "", "\u{a0}\n "] {
            assert!(!could_be_sung(ad) && !usable(&[Line::new(0, ad)], None), "{ad}");
            let with_words = ad.to_string() + "\nOne line";
            assert!(could_be_sung(&with_words) && usable(&[Line::new(0, ad), Line::new(1, "One line")], None), "{ad}");
        }
        assert!(could_be_sung("Mr. Big. www") && !is_ad("lyrics.example"));
        // Nor notes alone.
        for marks in ["♪", "♪♪\n♫ Music ♫", "♪\nhttps://lyrics.example\n ", "(x2)", "♪ (x2)", "(Repeat chorus)\n[Fade out]"] {
            assert!(!could_be_sung(marks) && !usable(&[Line::new(0, marks)], None), "{marks}");
        }
        assert!(
            could_be_sung("(x2)\nLa la (x2)") && could_be_sung("♪ La la") && usable(&[Line::new(0, "♪"), Line::new(1, "♪ La la")], None)
        );
    }

    #[test]
    fn a_song_has_so_many_letters_and_lines_at_most() {
        let line = |letters: usize| Line::new(0, &"♪".repeat(letters));
        for (words, lines, fit) in [
            ("a".repeat(1_000_000), vec![line(999_999), line(1)], true),
            ("a".repeat(1_000_001), vec![], false),
            // As a phone counts them, two for each past the first 65,536.
            ("𝟙".repeat(500_001), vec![], false),
            ("a".to_string(), vec![line(1_000_000), line(1)], false),
            ("a".to_string() + &"\n".repeat(9_999), vec![line(1); 10_000], true),
            ("a".to_string() + &"\n".repeat(10_000), vec![], false),
            ("♪".to_string(), vec![line(1)], false),
            ("a".to_string(), vec![line(1); 10_001], false),
        ] {
            assert_eq!(fit_a_song(&words, &lines), fit, "{} letters, {} lines", words.len(), lines.len());
        }
    }

    #[test]
    fn no_one_sings_more_than_twelve_sounds_a_second() {
        let sheet = |apart: i64| (0..4).map(|at| Line::new(at * apart, "Three words sung")).collect::<Vec<Line>>();
        assert!(!rushed(&sheet(250)));
        assert!(rushed(&sheet(249)));
    }

    #[test]
    fn a_line_with_no_time_is_neither_rushed_nor_rushes_another() {
        let (first, unmatched) = (Line::new(1_000, "One line of words"), Line::new(Line::UNMATCHED, "Another line of words"));
        let later = Line::new(9_000, "One line of words");
        assert!(!rushed(&[unmatched.clone(), unmatched.clone(), unmatched.clone(), first.clone()]));
        assert!(!rushed(&[unmatched.clone(), first.clone(), unmatched.clone(), later]));
        assert!(rushed(&[first.clone(), first.clone(), first, unmatched]));
    }

    #[test]
    fn a_sheet_is_usable_when_its_times_can_be_true() {
        let word = |ms: i64| Word { ms, text: "word".to_string() };
        let line = |ms: i64, words: &[i64], end_ms: Option<i64>| Line {
            words: words.iter().copied().map(word).collect(),
            end_ms,
            ..Line::new(ms, "word")
        };
        for (sheet, is) in [
            (vec![line(0, &[], None)], true),
            (vec![line(-1, &[], None)], false),
            (vec![line(5, &[], Some(5))], true),
            (vec![line(5, &[], Some(4))], false),
            (vec![line(5, &[5, 9], Some(9))], true),
            (vec![line(5, &[5, 10], Some(9))], false),
            (vec![line(5, &[4], None)], false),
            (vec![line(5, &[9, 6], None)], false),
            (vec![line(5, &[], None), line(4, &[], None)], false),
            (vec![line(99, &[], None)], true),
            (vec![line(100, &[], None)], false),
            // A blank can come once the song is over.
            (vec![line(5, &[], None), Line::new(100, "")], true),
            (vec![Line::new(5, "")], false),
            // As can a note on how the end is sung, or a site's ad.
            (vec![line(5, &[], None), Line::new(100, "(x2)")], true),
            (vec![line(5, &[], None), Line::new(100, "More at www.lyrics.example")], true),
            (vec![Line::new(-1, "(x2)"), line(5, &[], None)], false),
        ] {
            assert_eq!(usable(&sheet, Some(100)), is, "{sheet:?}");
        }
        assert!(usable(&[line(100, &[], None)], None));
    }
}
