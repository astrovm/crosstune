//! A song's words as an app shows them: their lines, and which of them is being sung.

mod showing;

pub use showing::{Changed, Showing};

use crate::japanese::Japanese;
use crate::latin::{Script, script_of};
use crate::lyrics::{Clock, Found, Line, changes, line_at, words_sung_by};
use crate::readings::Readings;

/// A line lights a moment before it's sung, so it's read by then.
const LEAD_MS: i64 = 300;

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
        let mut times = if found.is_timed_for(length_ms) { changes(&found.lines) } else { Vec::new() };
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

    /// Whether it takes Japan's dictionary to read its lines.
    #[must_use]
    pub fn is_japanese(&self) -> bool {
        script_of(&self.texts()) == Some(Script::Japanese)
    }

    /// What helps read its lines. Japanese has a dictionary to read first, which takes a moment.
    #[must_use]
    pub fn readings<'j>(&self, japanese: impl FnOnce() -> Option<&'j Japanese>) -> Readings {
        Readings::of(&self.texts(), japanese)
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::japanese::shipped;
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
    fn a_songs_lines_have_their_readings() {
        let sheet = |words: &str| Sheet::of(&Found { words: words.to_string(), ..Found::default() }, None);
        assert_eq!(sheet("Привет, мир\nHello").readings(|| None).latin, Some(vec![Some("Privet, mir".to_string()), None]));
        assert_eq!(sheet("Hello").readings(shipped), Readings::default());
        assert!(sheet("夜が明ける").readings(shipped).over.is_some());
        assert_eq!(["夜が明ける", "Привет", ""].map(|words| sheet(words).is_japanese()), [true, false, false]);
    }
}
