//! The words a screen shows of a song, which stay there while nearer ones are looked for.

use super::Sheet;
use crate::lyrics::{Found, Line, Lyrics, is_same_length};

/// What the words found now change on the screen.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum Changed {
    /// Those already there stay.
    Nothing,
    /// The lines say the same, and follow the song otherwise.
    Times,
    Words,
}

/// The words a screen shows of one song, whose length may be learned after they're found.
#[derive(Clone, Debug, Default, PartialEq, Eq)]
pub struct Showing {
    lyrics: Option<Lyrics>,
    sheet: Sheet,
    /// How long the song is said to be.
    length_ms: Option<u64>,
    /// How long it was said to be when its words were looked for.
    asked_ms: Option<u64>,
    /// How long the recording they were found for was said to be, or the first they could follow.
    found_ms: Option<u64>,
    /// How long the first recording their lines could follow was said to be: that's the one they're for, when they don't say. Half a
    /// minute of a song, all that some sites play of it, isn't.
    timed_ms: Option<u64>,
}

impl Showing {
    /// Nothing yet, of a song this long.
    #[must_use]
    pub fn new(length_ms: Option<u64>) -> Self {
        Self { length_ms, ..Self::default() }
    }

    /// None while they're looked for.
    #[must_use]
    pub fn lyrics(&self) -> Option<&Lyrics> {
        self.lyrics.as_ref()
    }

    /// The words as they're shown for the song.
    #[must_use]
    pub fn sheet(&self) -> &Sheet {
        &self.sheet
    }

    /// Words are looked for, for a song as long as it's said to be now. Any already shown stay meanwhile.
    pub fn look(&mut self) {
        self.lyrics = self.lyrics.take().filter(|lyrics| matches!(lyrics, Lyrics::Found(_)));
        self.asked_ms = self.length_ms;
    }

    /// The player says how long the song is, to another second or once it knows better, and the words follow a song this long. False
    /// when it says nothing new.
    pub fn lasts(&mut self, length_ms: Option<u64>) -> bool {
        if length_ms.is_none() || length_ms == self.length_ms {
            return false;
        }
        self.length_ms = length_ms;
        if let Some(lyrics) = &self.lyrics {
            self.sheet = self.sheet_of(lyrics, self.timed_ms);
            if self.sheet.is_timed() {
                self.found_ms = self.found_ms.or(length_ms);
                self.timed_ms = self.timed_ms.or(length_ms);
            }
        }
        true
    }

    /// Whether other words may be nearer for a song as long as this one is now said to be, once some look came to an end. However
    /// little that changed, a copy that can follow it is nearer than words that no longer do.
    #[must_use]
    pub fn is_outdated(&self) -> bool {
        let is_another = |lyrics: &Lyrics| lyrics.is_outdated(self.asked_ms, self.length_ms);
        self.lyrics.as_ref().is_some_and(is_another) || self.cannot_follow() && self.asked_ms != self.length_ms
    }

    /// Whether the words found are timed, for this song or for another recording of it.
    #[must_use]
    pub fn has_times(&self) -> bool {
        matches!(&self.lyrics, Some(Lyrics::Found(found)) if found.lines.iter().any(Line::is_timed))
    }

    /// Whether they're timed, but for another recording.
    fn cannot_follow(&self) -> bool {
        self.has_times() && !self.sheet.is_timed()
    }

    /// Shows what was found, unless what's there is better.
    pub fn found(&mut self, lyrics: Lyrics) -> Changed {
        let can_follow = |length_ms: &u64| matches!(&lyrics, Lyrics::Found(found) if Sheet::of(found, Some(*length_ms)).is_timed());
        let timed_ms = self.asked_ms.filter(can_follow);
        let sheet = self.sheet_of(&lyrics, timed_ms);
        if self.stays(&lyrics, &sheet) {
            return Changed::Nothing;
        }
        let followed_ms = self.length_ms.filter(|_| sheet.is_timed());
        (self.found_ms, self.timed_ms) = (self.asked_ms.or(followed_ms), timed_ms.or(followed_ms));
        if self.lyrics.as_ref() == Some(&lyrics) && self.sheet == sheet {
            return Changed::Nothing;
        }
        let has_same_words = self.sheet.has_same_words(&sheet);
        (self.sheet, self.lyrics) = (sheet, Some(lyrics));
        if has_same_words { Changed::Times } else { Changed::Words }
    }

    /// The words as they're shown for the song. Those that don't say how long their recording is are for one of `timed_ms`.
    fn sheet_of(&self, lyrics: &Lyrics, timed_ms: Option<u64>) -> Sheet {
        match lyrics {
            Lyrics::Found(found) => Sheet::of(&Found { length_ms: found.length_ms.or(timed_ms), ..found.clone() }, self.length_ms),
            _ => Sheet::default(),
        }
    }

    /// Whether the words shown stay when `lyrics` are what's found now, with this `sheet`: looked for again, they give way only to others,
    /// and to untimed ones only when they can't follow the song. Another recording's, as those sung past the end of this one are, only
    /// stay while no one says anything of this one's.
    fn stays(&self, lyrics: &Lyrics, sheet: &Sheet) -> bool {
        let Some(Lyrics::Found(shown)) = &self.lyrics else { return false };
        // They're this song's by the length they were looked for by, or first followed, or by the one they say their recording has.
        let said_ms = shown.length_ms.or(self.timed_ms);
        let is_its_own = said_ms.is_some() && is_same_length(said_ms, self.asked_ms);
        if !(is_its_own || is_same_length(self.found_ms, self.asked_ms)) || !shown.is_timed_for(self.asked_ms) {
            return *lyrics == Lyrics::Unavailable;
        }
        !matches!(lyrics, Lyrics::Found(_)) || self.sheet.is_timed() && !sheet.is_timed()
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    /// Words of one line, sung from its second when they're `timed`, for a recording that says it's this long.
    fn words(line: &str, timed: bool, length_ms: Option<u64>) -> Lyrics {
        let lines = if timed { vec![Line::new(1_000, line)] } else { Vec::new() };
        Lyrics::Found(Found { words: line.to_string(), lines, length_ms, ..Found::default() })
    }

    /// The line shown, and whether it follows the song.
    fn shown(showing: &Showing) -> (Option<&str>, bool) {
        (showing.sheet().lines.first().map(|line| line.text.as_str()), showing.sheet().is_timed())
    }

    #[test]
    fn words_shown_stay_until_better_ones_are_found() {
        let timed = |line: &str| words(line, true, None);
        let plain = |line: &str| words(line, false, None);
        // The words shown for a song of 200 seconds, how long it's then said to be, what's found next, and what's shown after it.
        for (first, then_ms, second, changed, after) in [
            (timed("One"), 200_000, timed("One"), Changed::Nothing, (Some("One"), true)),
            (timed("One"), 200_000, timed("Two"), Changed::Words, (Some("Two"), true)),
            (timed("One"), 200_000, plain("Two"), Changed::Nothing, (Some("One"), true)),
            (plain("One"), 200_000, timed("One"), Changed::Times, (Some("One"), true)),
            (plain("One"), 200_000, plain("Two"), Changed::Words, (Some("Two"), false)),
            (timed("One"), 200_000, Lyrics::None, Changed::Nothing, (Some("One"), true)),
            (timed("One"), 200_000, Lyrics::Unavailable, Changed::Nothing, (Some("One"), true)),
            (Lyrics::None, 200_000, Lyrics::Instrumental, Changed::Times, (None, false)),
            (Lyrics::None, 200_000, Lyrics::None, Changed::Times, (None, false)),
            // Three seconds off, they're still one recording's; any more, and only no answer at all leaves the other's there.
            (timed("One"), 203_000, Lyrics::None, Changed::Nothing, (Some("One"), true)),
            (timed("One"), 203_001, Lyrics::Unavailable, Changed::Nothing, (Some("One"), false)),
            // Found again for the other recording, the same words follow it.
            (timed("One"), 203_001, timed("One"), Changed::Times, (Some("One"), true)),
            (timed("One"), 203_001, Lyrics::None, Changed::Words, (None, false)),
            (timed("One"), 203_001, plain("Two"), Changed::Words, (Some("Two"), false)),
            // These say they're for a recording of 197 seconds, whatever they were looked for by.
            (words("One", true, Some(197_000)), 202_000, Lyrics::None, Changed::Words, (None, false)),
            (words("One", true, Some(197_000)), 200_000, Lyrics::None, Changed::Nothing, (Some("One"), true)),
            // And these are the song's still, however it was said to last then.
            (words("One", true, Some(202_000)), 204_000, Lyrics::None, Changed::Nothing, (Some("One"), true)),
            (words("One", true, Some(202_000)), 204_000, timed("Two"), Changed::Words, (Some("Two"), true)),
            (words("One", true, Some(202_000)), 206_000, Lyrics::None, Changed::Words, (None, false)),
        ] {
            let case = format!("{first:?} {then_ms} {second:?}");
            let mut showing = Showing::new(Some(200_000));
            showing.look();
            showing.found(first);
            showing.lasts(Some(then_ms));
            showing.look();
            assert_eq!((showing.found(second), shown(&showing)), (changed, after), "{case}");
        }
    }

    #[test]
    fn only_words_are_shown_while_others_are_looked_for() {
        let mut showing = Showing::new(None);
        assert_eq!((showing.lyrics(), showing.is_outdated()), (None, false));
        for nothing in [Lyrics::None, Lyrics::Instrumental, Lyrics::Unavailable] {
            showing.look();
            showing.found(nothing.clone());
            assert_eq!(showing.lyrics(), Some(&nothing));
            showing.look();
            assert_eq!(showing.lyrics(), None);
        }
        let found = words("One", false, None);
        assert_eq!(showing.found(found.clone()), Changed::Words);
        showing.look();
        assert_eq!(showing.lyrics(), Some(&found));
    }

    #[test]
    fn words_sung_past_the_end_are_of_another_recording() {
        let until = |last_ms: i64| {
            let lines = vec![Line::new(1_000, "One"), Line::new(last_ms, "Late")];
            Lyrics::Found(Found { words: "One\nLate".to_string(), lines, ..Found::default() })
        };
        // Found before anyone said how long the song is.
        for (length_ms, second, changed) in [
            (100_000, Lyrics::Instrumental, Changed::Words),
            (100_000, Lyrics::LikelyInstrumental, Changed::Words),
            (100_000, Lyrics::Unavailable, Changed::Nothing),
            (200_010, Lyrics::Instrumental, Changed::Nothing),
        ] {
            let mut showing = Showing::new(None);
            showing.look();
            showing.found(until(203_010));
            showing.lasts(Some(length_ms));
            assert!(showing.is_outdated(), "{length_ms}");
            showing.look();
            assert_eq!(showing.found(second.clone()), changed, "{length_ms} {second:?}");
        }
        // Said to another second, the song now ends too soon for them, and another copy may not be sung as late.
        let mut showing = Showing::new(Some(201_000));
        showing.look();
        showing.found(until(203_010));
        for (length_ms, is_outdated) in [(201_500, false), (200_009, true), (200_010, false)] {
            showing.lasts(Some(length_ms));
            assert_eq!(showing.is_outdated(), is_outdated, "{length_ms}");
        }
        showing.lasts(Some(200_000));
        showing.look();
        assert!(!showing.is_outdated());
        assert_eq!((showing.found(until(203_000)), shown(&showing)), (Changed::Times, (Some("One"), true)));
        // Words with no times are as good as they were.
        let mut showing = Showing::new(Some(200_000));
        showing.look();
        showing.found(words("One", false, None));
        showing.lasts(Some(200_500));
        assert!(!showing.is_outdated());
    }

    #[test]
    fn the_words_of_half_a_minute_of_a_song_follow_the_whole_of_it() {
        let whole = |length_ms| {
            let lines = vec![Line::new(1_000, "One"), Line::new(180_000, "Late")];
            Lyrics::Found(Found { words: "One\nLate".to_string(), lines, length_ms, ..Found::default() })
        };
        let plain = || words("Two", false, None);
        // The words found for 30 seconds of the song, whether they're outdated once the whole of it plays, and what then stays.
        for (found, is_outdated, second, after) in [
            (whole(None), true, Lyrics::Unavailable, (Some("One"), true)),
            (whole(None), true, whole(None), (Some("One"), true)),
            (whole(None), true, Lyrics::None, (Some("One"), true)),
            (whole(None), true, plain(), (Some("One"), true)),
            (whole(Some(200_000)), false, Lyrics::None, (Some("One"), true)),
            (whole(Some(200_000)), false, plain(), (Some("One"), true)),
            (whole(Some(240_000)), true, Lyrics::Unavailable, (Some("One"), false)),
            (whole(Some(240_000)), true, plain(), (Some("Two"), false)),
        ] {
            let case = format!("{found:?} {second:?}");
            let mut showing = Showing::new(Some(30_000));
            showing.look();
            showing.found(found);
            assert_eq!((shown(&showing), showing.has_times(), showing.cannot_follow()), ((Some("One"), false), true, true), "{case}");
            showing.lasts(Some(200_000));
            assert_eq!(showing.is_outdated(), is_outdated, "{case}");
            showing.look();
            showing.found(second);
            assert_eq!(shown(&showing), after, "{case}");
        }
    }

    #[test]
    fn words_follow_a_song_as_long_as_its_then_said_to_be() {
        let mut showing = Showing::new(None);
        // One whose words are still looked for has none to follow it.
        showing.look();
        assert!(showing.lasts(Some(201_000)) && !showing.is_outdated());
        assert_eq!(shown(&showing), (None, false));
        // Found with no length asked for, they're the first recording's they could follow.
        showing.found(words("One", true, None));
        assert!(showing.is_outdated());
        assert!(!showing.lasts(None) && !showing.lasts(Some(201_000)));
        for (length_ms, is_timed) in [(204_000, true), (204_001, false), (198_000, true), (197_999, false)] {
            assert!(showing.lasts(Some(length_ms)));
            assert_eq!(shown(&showing), (Some("One"), is_timed), "{length_ms}");
        }
        showing.look();
        assert!(!showing.is_outdated());

        // Never told how long the song was, they're of the first length it's said to be.
        let mut showing = Showing::default();
        showing.found(words("One", true, None));
        for (length_ms, is_timed) in [(210_000, true), (207_000, true), (206_999, false), (213_000, true), (213_001, false)] {
            showing.lasts(Some(length_ms));
            assert_eq!(shown(&showing), (Some("One"), is_timed), "{length_ms}");
        }

        // Words that are only read are nobody's, until some follow it.
        let mut showing = Showing::default();
        showing.found(words("One", false, None));
        showing.lasts(Some(100_000));
        showing.lasts(Some(200_000));
        showing.look();
        assert_eq!(showing.found(Lyrics::None), Changed::Nothing);
    }
}
