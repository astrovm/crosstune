//! A song's words for a screen that follows it.

use crosstune_core::lyrics::{Clock, Found as Words, Line};
use crosstune_core::sheet::Sheet as Lines;

/// Where in a song it is: `position_ms` at `at_ms` on the app's own clock, moving on at `speed` while `playing`.
#[derive(Clone, Copy, Debug, PartialEq, uniffi::Record)]
pub struct Place {
    pub position_ms: i64,
    pub at_ms: i64,
    pub speed: f64,
    pub playing: bool,
}

impl From<Place> for Clock {
    fn from(place: Place) -> Self {
        Self { position_ms: place.position_ms, at_ms: place.at_ms, speed: place.speed, playing: place.playing }
    }
}

/// The line being sung.
#[derive(Clone, Debug, PartialEq, Eq, uniffi::Record)]
pub struct Lit {
    /// Which it is, from 0.
    pub line: u32,
    /// The line in two when its words are timed, or none when it's lit whole.
    pub parts: Option<Parts>,
}

#[derive(Clone, Debug, PartialEq, Eq, uniffi::Record)]
pub struct Parts {
    pub sung: String,
    pub left: String,
}

/// A song's words as they're shown: their lines, and which of them is being sung.
#[derive(uniffi::Object)]
pub struct Sheet(Lines);

#[uniffi::export]
impl Sheet {
    /// The words found for a song that lasts `length_ms`.
    #[uniffi::constructor]
    pub fn new(words: Words, length_ms: Option<u64>) -> Self {
        Self(Lines::of(&words, length_ms))
    }

    pub fn lines(&self) -> Vec<Line> {
        self.0.lines.clone()
    }

    /// Whether they can follow the song.
    pub fn is_timed(&self) -> bool {
        self.0.is_timed()
    }

    pub fn has_same_words(&self, other: &Self) -> bool {
        self.0.has_same_words(&other.0)
    }

    /// What's lit at `now_ms` on the place's clock, or none before the first line.
    pub fn lit(&self, place: Place, now_ms: i64) -> Option<Lit> {
        let lit = self.0.lit(&place.into(), now_ms)?;
        let parts = self.0.parts(lit).map(|(sung, left)| Parts { sung: sung.to_string(), left: left.to_string() });
        Some(Lit { line: u32::try_from(lit.line).ok()?, parts })
    }

    /// How many milliseconds until something else is lit, or none when nothing will be.
    pub fn until_next(&self, place: Place, now_ms: i64) -> Option<u64> {
        self.0.until_next(&place.into(), now_ms)
    }

    /// Each line in Latin letters, those that aren't in them already, or none when the song can't be written so.
    pub fn latin(&self) -> Option<Vec<Option<String>>> {
        self.0.latin()
    }
}

/// Whether it's known when a line is sung, so it can be played from there.
#[uniffi::export]
pub fn is_line_timed(line: &Line) -> bool {
    line.is_timed()
}
