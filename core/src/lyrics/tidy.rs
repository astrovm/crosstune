//! Words without what a site adds to them or broke in them: its ads, notes on how the song is played, NetEase's credits, broken
//! letters, missing spaces and whole songs in capitals.

use super::letter_case::{Casing, SentenceCase, case_evidence, needs_sentence_case, with_texts_from};
use super::netease::without_extras;
use super::spacing::Spacing;
use super::timed::{is_ad, is_music_mark, lines_of, trim_ends, with_pauses};
use super::{Found, Line, NETEASE, Word};
use crate::Song;
use crate::pattern::{Pattern, SPACES_START, pattern};
use crate::text::{filled, is_blank, is_digit, is_name_letter, narrow, trim};
use std::collections::BTreeSet;
use std::sync::LazyLock;

/// An apostrophe ending a word, before a space or the line's end, not one escaped: "friend' and".
static APOSTROPHE_FOR_COMMA: LazyLock<Pattern> = LazyLock::new(|| pattern(r"(?<=\p{L})'(?=\s|$)"));

/// A bracketed stretch, in any of the brackets lyrics are written with: "（repeat and fade）", "(x2)", "[fade out]", "【2x】".
static BRACKETED: LazyLock<Pattern> = LazyLock::new(|| pattern(r"[（(\[【][^（()）\[\]【】]*[）)\]】]"));
/// What a note on how a song is played says besides its direction: "repeat and fade", "fade out", "repeat chorus 2 times".
const NOTE_FILLER: [&str; 16] =
    ["and", "to", "in", "out", "the", "then", "till", "until", "chorus", "verse", "bridge", "intro", "outro", "last", "final", "times"];
/// What makes a note a direction to the band: repeating, fading or a count, "x2", "2x", "×4".
static NOTE_DIRECTION: LazyLock<Pattern> = LazyLock::new(|| pattern(r"repeat(?:s|ed|ing)?|fad(?:e|es|ed|ing)|x\d+|\d+x"));
/// A count alone, "x2" or "2x", which no one sings.
static NOTE_COUNT: LazyLock<Pattern> = LazyLock::new(|| pattern(r"x\d+|\d+x"));

/// A character NetEase lost, as it writes it: "Don't锟斤拷锟斤拷look".
static LOST_CHARACTERS: LazyLock<Pattern> = LazyLock::new(|| pattern(&format!(r"{SPACES_START}\s*+(?:锟斤拷)++\s*+")));
/// UTF-8 read once as Windows-1252 or Latin-1: "Ã¢" for "â", "â€™" for "’".
static MISREAD: LazyLock<Pattern> = LazyLock::new(|| {
    pattern(concat!(
        r"[ÃÂâ][\u0080-\u00BF\u0152\u0153\u0160\u0161\u0178\u017D\u017E\u0192\u02C6\u02DC\u2013\u2014\u2018-\u201E\u2020-\u2022",
        r"\u2026\u2030\u2039\u203A\u20AC\u2122]"
    ))
});
/// Windows-1252's letters from 0x80 to 0x9F, a space where it has none.
const WINDOWS_1252: &str = "€ ‚ƒ„…†‡ˆ‰Š‹Œ Ž  ‘’“”•–—˜™š›œ žŸ";

/// Whether what's in a bracket is a note on how the song is played, not sung: only words of such a note, with a direction among
/// them, and more than one word, or a count alone. "repeat" or "fade" alone, or with a sung word, "fade away", could be an echo
/// or a backing line, so it stays.
fn is_performance_note(inside: &str) -> bool {
    let inside = narrow(inside).to_lowercase().replace('×', "x");
    let words: BTreeSet<&str> = inside.split(|letter| !is_name_letter(letter)).filter(|word| !word.is_empty()).collect();
    let is_number = |word: &str| word.chars().all(is_digit);
    let is_note = words.iter().all(|word| NOTE_FILLER.contains(word) || NOTE_DIRECTION.is_all(word) || is_number(word));
    let is_counted = words.contains("times") && words.iter().any(|word| is_number(word));
    is_note
        && (is_counted || words.iter().any(|word| NOTE_DIRECTION.is_all(word)))
        && (words.len() >= 2 || words.iter().any(|word| NOTE_COUNT.is_all(word)))
}

/// Which letters of a text are performance notes, with the space before each; none when it has none. A note that starts the line
/// leaves a space to trim.
fn note_mask(text: &str) -> Option<Vec<bool>> {
    let mut mask = Vec::new();
    let mut from = 0;
    for note in BRACKETED.all_in(text) {
        let inside = text[note.clone()].trim_matches(|letter| "（(【[）)】]".contains(letter));
        if is_performance_note(inside) {
            let start = text[..note.start].trim_end_matches(is_blank).len();
            mask.extend(text[from..start].chars().map(|_| false));
            mask.extend(text[start..note.end].chars().map(|_| true));
            from = note.end;
        }
    }
    (!mask.is_empty()).then_some(mask)
}

fn without_masked(text: &str, mask: &mut impl Iterator<Item = bool>) -> String {
    text.chars().filter(|_| !mask.next().unwrap_or(false)).collect()
}

/// A line without its performance notes, or none when it has none.
pub(super) fn cut_notes(line: &str) -> Option<String> {
    note_mask(line).map(|mask| trim(&without_masked(line, &mut mask.into_iter())).to_string())
}

/// A timed line without its performance notes, the words timed one by one cut the same way, each keeping its own time; none when a
/// note was all there is. A note that ends the line, timed apart from its words, takes its time off the line's end: a card to
/// practice it would play the silence too.
pub(super) fn without_notes(line: Line) -> Option<Line> {
    let joined = line.sung_words();
    let (words, end_ms) = match note_mask(&joined) {
        Some(mask) => cut_words(&line, mask),
        None => (line.words.clone(), line.end_ms),
    };
    let cut = Line { ms: line.ms, text: line.text.clone(), words, end_ms };
    // Both read the same where the words make up the line, as timed ones do.
    let text = if joined == line.text { cut.sung_words() } else { cut_notes(&line.text).unwrap_or(cut.text) };
    let cut = Line { text, ..cut };
    (!cut.is_blank() || line.is_blank()).then_some(cut)
}

/// A timed line that only marks music is blank, as a pause is.
fn or_a_pause(line: Line) -> Line {
    if is_music_mark(&line.text) { Line::new(line.ms, "") } else { line }
}

/// A line's words without the letters `mask` marks over all of them, and when the line then ends.
fn cut_words(line: &Line, mask: Vec<bool>) -> (Vec<Word>, Option<i64>) {
    let mut mask = mask.into_iter();
    let cut: Vec<Word> = line.words.iter().map(|word| Word { ms: word.ms, text: without_masked(&word.text, &mut mask) }).collect();
    let end_ms = end_before_note(line, &cut);
    let mut words: Vec<Word> = Vec::new();
    for word in cut {
        // One left with no more than a space goes to the word before it, as timed words keep their spaces.
        match words.last_mut() {
            _ if !word.is_blank() => words.push(word),
            Some(last) => last.text.push_str(&word.text),
            None => {}
        }
    }
    trim_ends(&mut words);
    (words, end_ms)
}

/// When a line ends once its notes are cut, `cut` being its words so: where the first word of a note that ends it begins. Where
/// the note was on a word with others, there's no telling, and it ends as it did.
fn end_before_note(line: &Line, cut: &[Word]) -> Option<i64> {
    let kept = cut.iter().rposition(|word| !word.is_blank()).map_or(0, |last| last + 1);
    let Some(note) = line.words.get(kept) else { return line.end_ms };
    let ended = |words: &[Word]| words[..kept].last().map(|word| word.text.trim_end_matches(is_blank).to_string());
    let is_apart = kept > 0 && ended(cut) == ended(&line.words);
    line.end_ms.map(|end| if is_apart { end.min(note.ms) } else { end })
}

/// `line` as it was meant to read, where a site broke it in a way that can be undone: an apostrophe stored escaped, a space that
/// never breaks, a lost character, or UTF-8 read once as Windows-1252 or Latin-1.
pub(super) fn mended(line: &str) -> String {
    // A space that never breaks would keep a long line from wrapping between its words.
    let mut mended = line.replace("\\'", "'").replace('\u{a0}', " ");
    if LOST_CHARACTERS.is_in(&mended) {
        mended = trim(&LOST_CHARACTERS.replaced(&mended, " ")).to_string();
    }
    if MISREAD.is_in(&mended) {
        let bytes = windows_1252(&mended).or_else(|| mended.chars().map(|letter| u8::try_from(letter).ok()).collect());
        mended = bytes.and_then(|bytes| String::from_utf8(bytes).ok()).unwrap_or(mended);
    }
    mended
}

/// `text` as Windows-1252 writes it, or none when it can't. A phone's reads the five places it has no letter for as Latin-1 does.
fn windows_1252(text: &str) -> Option<Vec<u8>> {
    let byte = |letter: char| match letter {
        ' ' | '\u{81}' | '\u{8d}' | '\u{8f}' | '\u{90}' | '\u{9d}' => u8::try_from(letter).ok(),
        '\u{80}'..='\u{9f}' => None,
        _ => match WINDOWS_1252.chars().position(|known| known == letter) {
            Some(place) => u8::try_from(place + 0x80).ok(),
            None => u8::try_from(letter).ok(),
        },
    };
    text.chars().map(byte).collect()
}

/// `found` without what's since learned to be left out: a site's ad, a mark where nothing is sung, "♪", and a note on how the song
/// is played, "（repeat and fade）", from any site, and what NetEase's contributors add; a song a site keeps in capitals, in sentence case, with its names from
/// `copies` of the words. Words kept from before get each fix too, with no need to look them up again.
pub(super) fn cleaned(found: &Found, song: &Song, copies: &[Found]) -> Found {
    let copies: Vec<&str> = copies.iter().map(|copy| copy.words.as_str()).collect();
    let spaced = spaced(found, &copies);
    let netease = spaced.is_from(NETEASE);
    // A whole song in capitals, as some sites keep it, reads as it's written elsewhere: in sentences.
    let is_shouted = match filled(spaced.words.clone()) {
        Some(words) => needs_sentence_case(&words),
        None => needs_sentence_case(&joined(spaced.lines.iter().map(|line| line.text.as_str()))),
    };
    if !netease && !is_shouted && !has_ad_or_break(&spaced) {
        return spaced;
    }
    // Where NetEase's contributors wrote apostrophes escaped, their commas are apostrophes: "friend' and he\'s back".
    let has_commas = netease && spaced.words.contains("\\'");
    let mend = |text: &str| if has_commas { mended(&APOSTROPHE_FOR_COMMA.replaced(text, ",")) } else { mended(text) };
    let words = lines_of(&spaced.words).map(mend).map(|line| cut_notes(&line).map_or((line, false), |cut| (cut, true)));
    let words = words.filter(|(line, was_cut)| !(*was_cut && line.is_empty() || is_music_mark(line))).map(|(line, _)| line);
    let words = trim(&joined(clean(words.collect(), song, netease).iter().map(String::as_str))).to_string();
    let lines = spaced.lines.iter().map(|line| {
        let words = line.words.iter().map(|word| Word { ms: word.ms, text: mend(&word.text) }).collect();
        Line { ms: line.ms, text: mend(&line.text), words, end_ms: line.end_ms }
    });
    let lines = with_pauses(clean(lines.filter_map(without_notes).map(or_a_pause).collect(), song, netease));
    if !is_shouted {
        return Found { words, lines, ..spaced };
    }
    let evidence: Vec<String> = copies.iter().map(|copy| case_evidence(copy)).chain([case_evidence(&spaced.words)]).collect();
    let (words, lines) = in_sentences(&words, lines, &Casing::new(&evidence));
    Found { words, lines, ..spaced }
}

fn joined<'l>(lines: impl Iterator<Item = &'l str>) -> String {
    lines.collect::<Vec<&str>>().join("\n")
}

fn spaced(found: &Found, copies: &[&str]) -> Found {
    let spacing = Spacing::new(copies.iter().copied().chain([found.words.as_str()]));
    let lines = found.lines.iter().map(|line| {
        let texts = spacing.applied_to(line.words.iter().map(|word| word.text.as_str()), &line.text);
        let words = line.words.iter().zip(texts).map(|(word, text)| Word { ms: word.ms, text }).collect();
        Line { ms: line.ms, text: spacing.applied(&line.text), words, end_ms: line.end_ms }
    });
    Found { words: spacing.applied(&found.words), lines: lines.collect(), ..found.clone() }
}

fn has_ad_or_break(found: &Found) -> bool {
    let mut lines = lines_of(&found.words).chain(found.lines.iter().map(|line| line.text.as_str()));
    lines.any(|line| is_ad(line) || is_music_mark(line) || mended(line) != line || cut_notes(line).is_some_and(|cut| cut != line))
}

fn clean<T: AsRef<str>>(mut lines: Vec<T>, song: &Song, netease: bool) -> Vec<T> {
    lines.retain(|line| !is_ad(line.as_ref()));
    if netease { without_extras(lines, song) } else { lines }
}

/// Words in capitals and their timed lines as sentences are written, with the capitals of names as `casing` has them, in both
/// alike.
fn in_sentences(words: &str, lines: Vec<Line>, casing: &Casing) -> (String, Vec<Line>) {
    let sentences = SentenceCase::of(words);
    let words = joined(lines_of(words).map(|line| sentences.applied(line)).collect::<Vec<String>>().iter().map(String::as_str));
    let lines: Vec<(Line, String, String)> = lines
        .into_iter()
        .map(|line| {
            let (text, sung) = (line.text.clone(), line.sung_words());
            if sentences.changes(&line.text) { (line, sentences.applied(&text), sentences.applied(&sung)) } else { (line, text, sung) }
        })
        .collect();
    let texts = casing.applied_to(&lines.iter().map(|(_, text, _)| text.clone()).collect::<Vec<String>>());
    let sung = casing.applied_to(&lines.iter().map(|(_, _, sung)| sung.clone()).collect::<Vec<String>>());
    let lines = lines.into_iter().zip(texts).zip(sung).map(|(((line, _, _), text), sung)| {
        let words = with_texts_from(&line.words, &sung);
        Line { text, words, ..line }
    });
    (casing.applied(&words), lines.collect())
}

#[cfg(test)]
mod tests {
    use super::*;

    /// Were each line, note or word compared with the rest, these would take hours.
    #[test]
    fn a_long_sheet_is_read_at_once() {
        let clean = |words: &str| cleaned(&Found { words: words.to_string(), ..Found::default() }, &Song::new("Song", "Band"), &[]).words;
        assert_eq!(lines_of(&clean(&("la\n".repeat(50_000) + "la"))).count(), 50_001);
        assert_eq!(clean(&format!("Sung{}", " (x2)".repeat(50_000))), "Sung");
        let hyphens = "a-".repeat(200_000);
        assert_eq!(clean(&hyphens), hyphens);
    }

    #[test]
    fn a_mark_for_the_music_is_no_words() {
        let song = Song::new("Song", "Band");
        let timed = |ms: i64, text: &str| Line { words: vec![Word { ms, text: text.to_string() }], ..Line::new(ms, text) };
        for mark in ["♪", "♫ Music ♫", "♪ (x2)"] {
            let lines = vec![timed(1_000, "One"), timed(5_000, mark), timed(60_000, "Two")];
            let found = Found { words: format!("One\n{mark}\nTwo ♪"), lines: lines.clone(), ..Found::default() };
            let clean = cleaned(&found, &song, &[]);
            assert_eq!(clean.words, "One\nTwo ♪", "{mark}");
            // Where it's timed it's a pause.
            assert_eq!(clean.lines, [lines[0].clone(), Line::new(5_000, ""), lines[2].clone()], "{mark}");
            // Even when only the timed lines have it.
            let clean = cleaned(&Found { words: "One\nTwo".to_string(), ..found }, &song, &[]);
            assert_eq!(clean.lines[1], Line::new(5_000, ""), "{mark}");
        }
    }

    #[test]
    fn a_line_ends_where_the_note_after_its_words_begins() {
        let word = |ms: i64, text: &str| Word { ms, text: text.to_string() };
        let line = Line {
            words: vec![word(1_000, "Oh "), word(2_000, "yeah "), word(3_000, "(x2)")],
            end_ms: Some(4_000),
            ..Line::new(1_000, "Oh yeah (x2)")
        };
        assert_eq!(end_before_note(&line, &[word(1_000, "Oh "), word(2_000, "yeah "), word(3_000, "")]), Some(3_000));
        // Cut short, a word may have been sung up to the end.
        assert_eq!(end_before_note(&line, &[word(1_000, "Oh "), word(2_000, "ye"), word(3_000, "")]), Some(4_000));
        // With nothing left, there's nothing to end.
        assert_eq!(end_before_note(&line, &[word(1_000, ""), word(2_000, ""), word(3_000, "")]), Some(4_000));
        assert_eq!(end_before_note(&line, &line.words), Some(4_000));
    }

    #[test]
    fn a_line_with_a_letter_windows_1252_lacks_isnt_read_as_it() {
        assert_eq!(mended("donâ€™t"), "don’t");
        // Latin-1 has the control character, and not the euro sign.
        assert_eq!(mended("â€\u{85}"), "â€\u{85}");
    }

    #[test]
    fn copies_give_back_missing_spaces_in_words_and_lines() {
        let found = Found { words: "Iamhere now".to_string(), lines: vec![Line::new(1_000, "Iamhere now")], ..Found::default() };
        let spaced = spaced(&found, &["I am here now", "I am here now "]);
        assert_eq!(spaced.words, "I am here now");
        assert_eq!(spaced.lines, [Line::new(1_000, "I am here now")]);
    }

    #[test]
    fn a_lines_timed_words_change_only_as_the_line_does() {
        let words = vec![Word { ms: 1_000, text: "STAY WITH ME TONIGHT MY LOVE".to_string() }];
        let line = Line { words, ..Line::new(1_000, "stay with me tonight my love") };
        let (_, lines) = in_sentences("stay with me tonight my love", vec![line.clone()], &Casing::new(&[]));
        assert_eq!(lines, [line]);
    }
}
