//! What of a title says which song it is, with what says which recording left out.

use super::{editions, has_every_word};
use crate::notes::Notes;
use crate::pattern::{Pattern, pattern};
use crate::phone;
use crate::text::delimiters::{CLOSES, DASHES, EM_DASH, OPENS};
use crate::text::{is_digit, is_letter, is_space, letter_before, nfc, normalize, trim};
use crate::videos;
use std::borrow::Cow;
use std::ops::Range;
use std::sync::LazyLock;

/// A recording note cannot provide the second word that makes a partial title specific enough.
pub(super) fn title_words_match(one: &str, other: &str) -> bool {
    evidence_match(&evidence(one, None), &evidence(other, None))
}

/// The same, given each title without its edition.
pub(super) fn title_words_match_plain(one: &str, one_plain: &str, other: &str, other_plain: &str) -> bool {
    evidence_match(&evidence(one, Some(one_plain)), &evidence(other, Some(other_plain)))
}

fn evidence_match(one: &str, other: &str) -> bool {
    let name = normalize(one);
    !name.is_empty() && name == normalize(other) || has_every_word(one, other)
}

static TITLE_WORD_SPLIT: LazyLock<Pattern> = LazyLock::new(|| pattern(r"[^\p{L}\p{N}\p{M}]+"));

/// Require every title word. `keep_notes` also compares recording labels, as for a literal file title.
#[must_use]
pub fn whole_title(one: &str, other: &str, keep_notes: bool) -> bool {
    let title = whole_title_words(one, keep_notes);
    !title.is_empty() && title == whole_title_words(other, keep_notes)
}

/// Keep word boundaries and non-Latin marks, such as the voicing in ガラス and カラス.
fn whole_title_words(title: &str, keep_notes: bool) -> Vec<String> {
    let named = if keep_notes { nfc(title) } else { nfc(&evidence_with(title, None, false)) };
    let lower = named.to_lowercase();
    let words = TITLE_WORD_SPLIT.split(&lower).into_iter().filter(|word| word.contains(|letter| is_letter(letter) || is_digit(letter)));
    words
        .map(|word| {
            if word.chars().filter(|&letter| is_letter(letter)).all(|letter| phone::LATIN.contains(letter)) {
                normalize(word)
            } else {
                word.to_string()
            }
        })
        .collect()
}

fn evidence(title: &str, plain: Option<&str>) -> String {
    evidence_with(title, plain, true)
}

/// `bare_notes` reads a note with nothing around it too, "Song Live".
fn evidence_with(title: &str, plain: Option<&str>, bare_notes: bool) -> String {
    let compared = videos::comparison_title(title);
    // A caption can change the text, but an unchanged title has already had its edition read.
    let untagged = match plain.filter(|_| compared == title) {
        Some(plain) => plain.to_string(),
        None => editions::without_edition_tag(&compared),
    };
    videos::without_file_number(&without_notes(&untagged, bare_notes)).to_string()
}

/// The same note grammar reads brackets, dashes, bare suffixes and unfinished notes.
fn without_notes(title: &str, bare_notes: bool) -> String {
    let original = Notes::new(title);
    let bare = without_bracket_notes(title, &original);
    let named = trim(&bare);
    // Without a cut or a trim, both passes read the same words at the same positions.
    let notes = if named == title { original } else { Notes::new(named) };
    let start = notes.starts().find(|&start| {
        // A note follows a space, or an em dash, which sets it apart however it's spaced: "Song —Live".
        letter_before(named, start).is_some_and(|letter| is_space(letter) || letter == EM_DASH)
            && (bare_notes || notes.after_dash(start))
            && notes.is_note(start..named.len(), notes.after_dash(start))
    });
    start.map_or(named, |start| trim(trim(&named[..start]).trim_end_matches(DASHES))).to_string()
}

/// Keep ordinary title words. Notes merge once, so nested ones never copy their parents repeatedly.
fn without_bracket_notes<'t>(title: &'t str, grammar: &Notes) -> Cow<'t, str> {
    let mut opens: Vec<(usize, usize)> = Vec::new();
    let mut notes: Vec<Range<usize>> = Vec::new();
    for (at, letter) in title.char_indices() {
        if let Some(kind) = OPENS.iter().position(|&bracket| bracket == letter) {
            opens.push((at, kind));
        } else if let Some((open, _)) = opens.pop_if(|(_, kind)| CLOSES[*kind] == letter)
            && grammar.is_note(after(title, open)..at, true)
        {
            add(&mut notes, open..at + letter.len_utf8());
        }
    }
    if let Some((open, _)) = opens.into_iter().find(|&(open, _)| grammar.is_note(after(title, open)..title.len(), true)) {
        add(&mut notes, open..title.len());
    }
    if notes.is_empty() {
        return Cow::Borrowed(title);
    }
    let mut text = String::with_capacity(title.len());
    let mut from = 0;
    for note in notes {
        text.push_str(&title[from..note.start]);
        text.push(' ');
        from = note.end;
    }
    text.push_str(&title[from..]);
    Cow::Owned(text)
}

fn after(title: &str, at: usize) -> usize {
    title[at..].chars().next().map_or(at, |letter| at + letter.len_utf8())
}

/// Adds a note in place of those inside it, which are the last ones.
fn add(notes: &mut Vec<Range<usize>>, note: Range<usize>) {
    while notes.pop_if(|before| before.start >= note.start).is_some() {}
    notes.push(note);
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn notes_leave_the_name() {
        for (title, name) in [
            ("Song (Live) - Remix", "Song"),
            ("Song —Live", "Song"),
            ("Song (Live at (Big) Hall)", "Song"),
            ("Song [Part 2", "Song"),
            ("Song Radio Edit", "Song"),
            ("Song (Of Mine)", "Song (Of Mine)"),
            ("01 Song (Cover).mp3", "Song"),
            ("Live", "Live"),
        ] {
            assert_eq!(evidence(title, None), name, "{title}");
        }
    }

    #[test]
    fn a_title_of_nothing_but_notes_is_read_at_once() {
        let mut notes = Vec::new();
        (0..1_000_000).for_each(|at| add(&mut notes, at * 2 + 1..at * 2 + 2));
        assert_eq!(notes.len(), 1_000_000);
        // One around the last two takes their place.
        add(&mut notes, 1_999_997..2_000_001);
        assert_eq!((notes.len(), notes.last().cloned()), (999_999, Some(1_999_997..2_000_001)));
    }

    #[test]
    fn a_note_gives_a_title_no_words() {
        assert!(title_words_match("Fake Song (Live)", "Fake Song") && !title_words_match("Hello (Live)", "Hello World (Live)"));
        assert!(!title_words_match_plain("愛 カバー", "愛 カバー", "恋 カバー", "恋 カバー"));
    }
}
