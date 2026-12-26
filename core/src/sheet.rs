//! A song's words as an app shows them: their lines, and which of them is being sung.

use crate::latin::{latin_line, script_of};
use crate::lyrics::{Clock, Found, Line, changes, line_at, words_sung_by};

/// A line lights a moment before it's sung, so it's read by then.
const LEAD_MS: i64 = 300;
/// How far past a recording's end its last line may start, as lengths are said a little differently.
const PAST_END_MS: u64 = 3_000;

#[derive(Clone, Debug, Default, PartialEq, Eq)]
pub struct Sheet {
    pub lines: Vec<Line>,
    /// Where in the song what's lit changes. None for words that are only read: they aren't timed, or are for another recording.
    times: Vec<i64>,
}

/// The line being sung, and how many of its words have been.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub struct Lit {
    pub line: usize,
    pub words: usize,
}

impl Sheet {
    /// The words found for a song that lasts `length_ms`.
    #[must_use]
    pub fn of(found: &Found, length_ms: Option<u64>) -> Self {
        if found.lines.is_empty() {
            let lines = found.words.lines().map(|line| Line::new(Line::UNMATCHED, line)).collect();
            return Self { lines, times: Vec::new() };
        }
        // Where their own length isn't known, as YouTube Music's never is, a last line past the recording's end says they're another's,
        // as a whole song's are for the half minute of it a site plays.
        let last = found.lines.iter().rfind(|line| line.is_timed() && !line.text.trim().is_empty()).map(|line| line.ms);
        let ends_by = length_ms.map_or(i64::MAX, |length| i64::try_from(length.saturating_add(PAST_END_MS)).unwrap_or(i64::MAX));
        let is_timed = found.is_timed_for(length_ms) && last.is_none_or(|last| last <= ends_by);
        let mut times = if is_timed { changes(&found.lines) } else { Vec::new() };
        if !times.is_empty() {
            times.extend(found.lines.iter().flat_map(|line| &line.words).map(|word| word.ms));
        }
        times.iter_mut().for_each(|time| *time = time.saturating_sub(LEAD_MS));
        Self { lines: found.lines.clone(), times }
    }

    /// Whether they can follow the song.
    #[must_use]
    pub fn is_timed(&self) -> bool {
        !self.times.is_empty()
    }

    #[must_use]
    pub fn texts(&self) -> Vec<String> {
        self.lines.iter().map(|line| line.text.clone()).collect()
    }

    #[must_use]
    pub fn has_same_words(&self, other: &Self) -> bool {
        self.lines.iter().map(|line| &line.text).eq(other.lines.iter().map(|line| &line.text))
    }

    /// What's lit at `now_ms` on the clock's own time, or none before the first line.
    #[must_use]
    pub fn lit(&self, clock: &Clock, now_ms: i64) -> Option<Lit> {
        let position = clock.position_at(now_ms).saturating_add(LEAD_MS);
        let line = if self.is_timed() { line_at(&self.lines, position)? } else { return None };
        Some(Lit { line, words: words_sung_by(&self.lines[line].words, position) })
    }

    /// How long until something else is lit, or none when nothing will be.
    #[must_use]
    pub fn until_next(&self, clock: &Clock, now_ms: i64) -> Option<u64> {
        clock.until_next(now_ms, &self.times)
    }

    /// The lit line in two: what's been sung of it, and what's left. None for one that's lit whole, its words having no time.
    #[must_use]
    pub fn parts(&self, lit: Lit) -> Option<(&str, &str)> {
        let line = self.lines.get(lit.line).filter(|line| !line.words.is_empty())?;
        let sung: usize = line.words.iter().take(lit.words).map(|word| word.text.len()).sum();
        line.text.split_at_checked(sung.min(line.text.len()))
    }

    /// Each line in Latin letters, those that aren't in them already. None at all when the song is in no script that can be
    /// written so here.
    #[must_use]
    pub fn latin(&self) -> Option<Vec<Option<String>>> {
        let script = script_of(&self.texts())?;
        Some(self.lines.iter().map(|line| latin_line(&line.text, script)).collect())
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::lyrics::Word;

    fn found(lines: Vec<Line>) -> Found {
        Found { lines, length_ms: Some(200_000), ..Found::default() }
    }

    fn at(position_ms: i64) -> Clock {
        Clock { position_ms, at_ms: 0, speed: 1.0, playing: true }
    }

    #[test]
    fn a_line_lights_just_before_its_sung() {
        let sheet = Sheet::of(&found(vec![Line::new(1_000, "One"), Line::new(3_000, "Two")]), Some(201_000));
        assert!(sheet.is_timed());
        assert_eq!(sheet.lit(&at(0), 699), None);
        assert_eq!(sheet.lit(&at(0), 700), Some(Lit { line: 0, words: 0 }));
        assert_eq!(sheet.until_next(&at(0), 700), Some(2_000));
        assert_eq!(sheet.lit(&at(2_700), 0), Some(Lit { line: 1, words: 0 }));
        assert_eq!(sheet.until_next(&at(2_700), 0), None);
        assert_eq!(sheet.parts(Lit { line: 1, words: 0 }), None);
        assert_eq!(sheet.parts(Lit { line: 9, words: 0 }), None);
    }

    #[test]
    fn a_lines_words_light_one_by_one() {
        let word = |ms, text: &str| Word { ms, text: text.to_string() };
        let line = Line { words: vec![word(1_000, "Año "), word(2_000, "nuevo ")], ..Line::new(1_000, "Año nuevo") };
        let sheet = Sheet::of(&found(vec![line]), None);
        assert_eq!(sheet.until_next(&at(700), 0), Some(1_000));
        let parts = |position| sheet.lit(&at(position), 0).and_then(|lit| sheet.parts(lit));
        assert_eq!(parts(700), Some(("Año ", "nuevo")));
        assert_eq!(parts(1_700), Some(("Año nuevo", "")));
        assert_eq!(sheet.parts(Lit { line: 0, words: 0 }), Some(("", "Año nuevo")));
    }

    #[test]
    fn words_that_can_not_follow_the_song_are_read() {
        let of_another = Sheet::of(&found(vec![Line::new(1_000, "One")]), Some(300_000));
        assert_eq!((of_another.is_timed(), of_another.lit(&at(5_000), 0)), (false, None));
        assert_eq!(of_another.until_next(&at(0), 0), None);
        let plain = Sheet::of(&Found { words: "One\n\nTwo".to_string(), ..Found::default() }, None);
        assert_eq!(plain.texts(), ["One", "", "Two"]);
        assert!(!plain.is_timed() && !plain.lines[0].is_timed());
        assert!(!plain.has_same_words(&of_another) && of_another.has_same_words(&of_another.clone()));
    }

    #[test]
    fn words_that_end_after_the_recording_are_read() {
        let whole = Found { length_ms: None, ..found(vec![Line::new(10_000, "One"), Line::new(33_000, "Two"), Line::new(90_000, " ")]) };
        let is_timed = |length_ms| Sheet::of(&whole, length_ms).is_timed();
        assert!(is_timed(None) && is_timed(Some(200_000)) && is_timed(Some(30_000)));
        assert!(!is_timed(Some(29_999)));
        // A line whose time isn't known doesn't say when they end.
        let unsure = Found { length_ms: None, ..found(vec![Line::new(10_000, "One"), Line::new(Line::UNMATCHED, "Two")]) };
        assert!(Sheet::of(&unsure, Some(30_000)).is_timed());
    }

    #[test]
    fn a_song_is_written_in_latin_letters() {
        let sheet = |words: &str| Sheet::of(&Found { words: words.to_string(), ..Found::default() }, None);
        let latin = sheet("Привет, мир\nHello").latin();
        assert_eq!(latin, Some(vec![Some("Privet, mir".to_string()), None]));
        assert_eq!(sheet("Hello").latin(), None);
    }
}
