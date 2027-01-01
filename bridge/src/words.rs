//! A song's words for a screen that follows it.

use crosstune_core::lyrics::{Clock, Line, Lyrics};
use crosstune_core::sheet::{Changed, Sheet as Lines, Showing as Words};
use std::sync::{Arc, Mutex, MutexGuard, PoisonError};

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

/// The words a screen shows of one song, which stay there while nearer ones are looked for.
#[derive(uniffi::Object)]
pub struct Showing(Mutex<Words>);

impl Showing {
    fn words(&self) -> MutexGuard<'_, Words> {
        self.0.lock().unwrap_or_else(PoisonError::into_inner)
    }
}

#[uniffi::export]
impl Showing {
    /// Nothing yet, of a song that lasts `length_ms`.
    #[uniffi::constructor]
    pub fn new(length_ms: Option<u64>) -> Self {
        Self(Mutex::new(Words::new(length_ms)))
    }

    /// None while they're looked for.
    pub fn lyrics(&self) -> Option<Lyrics> {
        self.words().lyrics().cloned()
    }

    pub fn sheet(&self) -> Arc<Sheet> {
        Arc::new(Sheet(self.words().sheet().clone()))
    }

    /// Words are looked for, for a song as long as it's said to be now. Any already shown stay meanwhile.
    pub fn look(&self) {
        self.words().look();
    }

    /// The player says how long the song is, and the words follow a song this long. False when it says nothing new.
    pub fn lasts(&self, length_ms: Option<u64>) -> bool {
        self.words().lasts(length_ms)
    }

    /// Whether other words may be nearer for a song as long as this one is now said to be, once some look came to an end.
    pub fn is_outdated(&self) -> bool {
        self.words().is_outdated()
    }

    /// Shows what was found, unless what's there is better.
    pub fn found(&self, lyrics: Lyrics) -> Changed {
        self.words().found(lyrics)
    }
}

/// A song's words as they're shown: their lines, and which of them is being sung.
#[derive(uniffi::Object)]
pub struct Sheet(Lines);

#[uniffi::export]
impl Sheet {
    pub fn lines(&self) -> Vec<Line> {
        self.0.lines.clone()
    }

    /// Whether they can follow the song.
    pub fn is_timed(&self) -> bool {
        self.0.is_timed()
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
