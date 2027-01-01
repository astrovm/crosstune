//! The best of the words the services have for a song, under each of its names.

use super::letter_case::needs_sentence_case;
use super::look::{Look, Marks};
use super::recording::youtube_id;
use super::scripts::{Script, has_hangul, has_japanese, romanized_script};
use super::sheets::{are_timed_apart, with_rushed_timed_as};
use super::store::{ArtistTie, Recording, WORDLESS_ARTIST_GENRES, WORDLESS_GENRES, in_latin};
use super::{Finder, Found, Lyrics, Timing, distinct_by};
use crate::Song;
use crate::names::{bare_title, is_only_a_version, title_names};
use futures_util::future::{Either, join, select};
use std::pin::pin;

/// What was found, and whether it's the recording's own words, timed for it.
#[derive(Clone)]
pub(super) struct Best {
    pub(super) lyrics: Lyrics,
    pub(super) is_own: bool,
}

impl From<Lyrics> for Best {
    fn from(lyrics: Lyrics) -> Self {
        Self { lyrics, is_own: false }
    }
}

/// Words found over none, the better timed of two, and `first` among equals; with no words, an instrumental over "none", and "none"
/// over one that wouldn't answer.
fn better(first: Lyrics, second: Lyrics) -> Lyrics {
    let rank = |lyrics: &Lyrics| match lyrics {
        Lyrics::Unavailable => (0, Timing::None),
        Lyrics::None => (1, Timing::None),
        Lyrics::LikelyInstrumental => (2, Timing::None),
        Lyrics::Instrumental => (3, Timing::None),
        Lyrics::Found(found) => (4, found.timing()),
    };
    if rank(&second) > rank(&first) { second } else { first }
}

/// Whether `second` is better than `first`, both found under one of a title's names: those timed well for this take win over another's,
/// then better timing does, and among equals, the song's own script.
pub(super) fn is_better_named(first: &Found, second: &Found, song: &Song) -> bool {
    if is_only_this_takes(first, second, song) || is_only_this_takes(second, first, song) {
        return second.is_timed_for(song.length_ms);
    }
    let is_own_script = || romanized_script(&first.words).is_some() && romanized_script(&second.words).is_none();
    second.timing() > first.timing() || second.timing() == first.timing() && is_own_script()
}

/// Whether words found elsewhere are timed for this take, and as well, where YouTube Music's own are for another edit of the song,
/// found by its name.
fn is_better_take(own: &Found, rest: &Lyrics, song: &Song) -> bool {
    let Lyrics::Found(rest) = rest else { return false };
    let is_this_take = !own.is_timed_for(song.length_ms) && rest.length_ms.is_some() && rest.is_timed_for(song.length_ms);
    is_this_take && rest.timing() >= own.timing()
}

/// Whether words are timed well for this take, so that others, however well they're timed, are no better when they're another's.
fn is_only_this_takes(own: &Found, rest: &Found, song: &Song) -> bool {
    !rest.is_timed_for(song.length_ms) && own.timing() >= Timing::Well && own.is_timed_for(song.length_ms)
}

/// What keeps LRCLIB's first answer from being final, and what another's must improve on.
struct Check<'s> {
    song: &'s Song,
    has_words: bool,
    /// The language of words only there in Latin letters.
    romanized: Option<Script>,
    /// Words timed badly are no better than untimed ones: both give way to words timed well.
    is_untimed: bool,
    /// Words timed for a recording that isn't as long as the one playing, which are another take's.
    other_take: Option<Found>,
}

impl<'s> Check<'s> {
    fn of(first: &Lyrics, song: &'s Song) -> Option<Self> {
        let Lyrics::Found(first) = first else {
            return Some(Self { song, has_words: false, romanized: None, is_untimed: false, other_take: None });
        };
        let check = Self {
            song,
            has_words: true,
            romanized: romanized_script(&first.words),
            is_untimed: first.timing() < Timing::Well,
            other_take: Some(first.clone()).filter(|first| !first.is_timed_for(song.length_ms)),
        };
        (check.romanized.is_some() || check.is_untimed || check.other_take.is_some()).then_some(check)
    }

    /// Words in Latin letters are only bettered by words in the song's script, untimed words by timed ones, and another take's by this
    /// one's. Those timed well for this one give way to none timed for another.
    fn accepts(&self, found: &Found) -> bool {
        let is_this_take =
            |other: &Found| found.length_ms.is_some() && found.is_timed_for(self.song.length_ms) && !are_timed_apart(other, found);
        let is_in = |script: Script| if script == Script::Korean { has_hangul(&found.words) } else { has_japanese(&found.words) };
        self.romanized.is_none_or(is_in)
            && !(self.is_untimed && found.timing() < Timing::Well)
            && match &self.other_take {
                Some(other) => is_this_take(other),
                None => self.is_untimed || !self.has_words || found.lines.is_empty() || found.is_timed_for(self.song.length_ms),
            }
    }

    /// NetEase's words are often someone's own copy, with typos and lines missing, so untimed ones only stand in for those Letras
    /// keeps, when it hasn't any. Better than what LRCLIB gave, they still win.
    fn accepts_from_netease(&self, found: &Found) -> bool {
        self.accepts(found) && (self.has_words || found.timing() > Timing::None)
    }
}

/// What was found under one name of a song, one place after another.
struct Tries<'s> {
    look: &'s Look,
    check: Check<'s>,
    best: Lyrics,
}

impl<'s> Tries<'s> {
    /// What a place answered, when that's better than what LRCLIB gave.
    fn better(&mut self, answer: Lyrics, accepts: impl Fn(&Check<'s>, &Found) -> bool) -> Option<Lyrics> {
        if let Lyrics::Found(found) = &answer {
            self.look.saw(found);
        }
        self.better_seen(answer, accepts)
    }

    /// The same for one `look` has seen.
    fn better_seen(&mut self, answer: Lyrics, accepts: impl Fn(&Check<'s>, &Found) -> bool) -> Option<Lyrics> {
        if matches!(&answer, Lyrics::Found(found) if accepts(&self.check, found)) {
            return Some(answer);
        }
        let is_no_better = |best: &Found, found: &Found| is_only_this_takes(best, found, self.check.song);
        if !matches!((&self.best, &answer), (Lyrics::Found(best), Lyrics::Found(found)) if is_no_better(best, found)) {
            self.best = better(std::mem::replace(&mut self.best, Lyrics::Unavailable), answer);
        }
        None
    }
}

impl Finder {
    /// YouTube Music's words and those from everywhere else, asked for at once; the better of them. YouTube Music only adds words: it
    /// not having them doesn't mean the song has none.
    pub(super) async fn best(&self, song: &Song, look: &Look, tie: &ArtistTie<'_>) -> Best {
        let official = async {
            let own = self.words_on_youtube_music(song, false).await;
            own.iter().for_each(|own| look.saw(own));
            own
        };
        // Words timed word by word beat any timed a line at a time, and only NetEase has them.
        let by_word = async {
            let found = self.words_on_netease(song, None, &song.artist, look).await.found();
            found.iter().for_each(|found| look.saw(found));
            found.filter(|found| found.timing() == Timing::WordByWord)
        };
        let mut others = pin!(join(by_word, self.anywhere(song, look, Some(tie))));
        let (own, others_answer) = match select(pin!(official), &mut others).await {
            Either::Left((own, _)) => (own, None),
            Either::Right((answer, official)) => (official.await, Some(answer)),
        };
        // Other copies cannot improve this recording's own times, unless they go on past its end.
        let is_its_own = |own: &Found| own.timing() >= Timing::Well && youtube_id(song).is_some() && own.is_timed_for(song.length_ms);
        if let Some(own) = own.clone().filter(is_its_own) {
            if needs_sentence_case(&own.words) && others_answer.is_none() {
                // The copies already asked for supply the names in words in capitals: what they found isn't used here.
                self.in_time(others).await;
            }
            return Best { lyrics: Lyrics::Found(own), is_own: true };
        }
        let (by_word, rest) = match others_answer {
            Some(answer) => answer,
            None => others.await,
        };
        let found = match own {
            Some(own) if matches!(&rest, Lyrics::Found(rest) if is_only_this_takes(&own, rest, song)) => Lyrics::Found(own),
            Some(own) if !is_better_take(&own, &rest, song) => better(Lyrics::Found(own), rest),
            _ => rest,
        };
        let Some(word) = by_word else { return found.into() };
        match found {
            // Another take's words, timed word by word, don't beat this one's, timed a line at a time.
            Lyrics::Found(found) if found.is_timed_for(song.length_ms) && !word.is_timed_for(song.length_ms) => Lyrics::Found(found).into(),
            Lyrics::Found(found) => Lyrics::Found(with_rushed_timed_as(word, &found)).into(),
            _ => Lyrics::Found(word).into(),
        }
    }

    /// Under the title as given, then, for one that's two names joined by a dash, as YouTube Music gives "ミステリー・ガール - Mystery
    /// Girl", under each of them, and last under its bare title: a video named "Song (Loop y Extendido)" has the song's words, though
    /// no one keeps them under that. Words in Latin letters, Japanese in romaji or Korean, found under one give way to the song's own,
    /// in its script, under another, when they're timed as well. For the recording played, `tie`'s, the names LRCLIB's copies mark
    /// instrumental under are noted, as the words found may be another recording's.
    pub(super) async fn anywhere(&self, song: &Song, look: &Look, tie: Option<&ArtistTie<'_>>) -> Lyrics {
        // "Live" in "Kite - Live" says which version it is, and can be another song's name.
        let is_a_name = |name: &String| *name == song.title || !is_only_a_version(name);
        let names: Vec<String> = title_names(&song.title).into_iter().filter(is_a_name).collect();
        let all = names.iter().cloned().chain([bare_title(&song.title)]);
        let mut best: Option<Found> = None;
        let mut without_words = Lyrics::Unavailable;
        for title in distinct_by(all, String::clone) {
            let is_name = names.contains(&title);
            // A bare title may name another edit; its times are checked before they're lent.
            if !is_name && best.as_ref().is_some_and(|best| romanized_script(&best.words).is_none()) {
                break;
            }
            let marks = Marks::default();
            let answer = self.under_name(&Song { title: title.clone(), ..song.clone() }, song, look, tie, &marks).await;
            // The bare title is another recording's name, as "Song" is for "Song (Piano Version)".
            if tie.is_some() && is_name {
                look.note(&title, &marks, &answer);
            }
            match answer {
                Lyrics::Found(found) if best.as_ref().is_none_or(|best| is_better_named(best, &found, song)) => {
                    // Untimed words, or another recording's, stay as a fallback while the other names may have this one's.
                    let is_timed = found.timing() >= Timing::Well && found.is_timed_for(song.length_ms);
                    let is_done = is_timed && romanized_script(&found.words).is_none();
                    best = Some(found);
                    if is_done {
                        break;
                    }
                }
                Lyrics::Found(_) => {}
                answer => without_words = better(without_words, answer),
            }
        }
        best.map_or(without_words, Lyrics::Found)
    }

    /// LRCLIB's words first. Words only there in Latin letters, Japanese in romaji or Korean, give way to the song's own, in its
    /// script, from wherever else has them; words with no timings give way to timed ones, which can follow the song.
    async fn under_name(&self, song: &Song, asked: &Song, look: &Look, tie: Option<&ArtistTie<'_>>, marks: &Marks) -> Lyrics {
        let first = self.words_on_lrclib(song, asked, marks, look).await;
        let Some(check) = Check::of(&first, song) else { return first };
        let recording = self.in_time(self.in_store(song, tie)).await.flatten();
        if recording.as_ref().is_some_and(|recording| WORDLESS_GENRES.contains(&recording.genre.as_str())) {
            marks.mark_wordless();
        }
        // A song given in its own script is often kept under the store's names in Latin letters, ILLIT's Magnetic for 아일릿's; one
        // given in Latin letters, under the names its own country gives it.
        let own = match &recording {
            Some(recording) => match in_latin(song, recording) {
                Some(names) => Some(names),
                None => self.in_time(self.own_names(song, recording.id)).await.flatten(),
            },
            None => None,
        };
        let is_unanswered = first == Lyrics::Unavailable;
        let mut tries = Tries { look, check, best: first };
        if let Some(better) = self.better_under_name(song, own.as_ref(), recording.as_ref(), marks, &mut tries).await {
            return better;
        }
        // None better: the best timed of what was found, the first among equals, e.g. words timed badly over untimed ones, as they
        // still mostly follow the song and can be put in time by hand.
        let mut best = tries.best;
        if is_unanswered && best == Lyrics::None {
            // LRCLIB, which has most songs' words, busy all along while the others had none: asked once more, as they took a while.
            // Still busy, it isn't known that the song has none.
            best = self.words_on_lrclib(song, asked, marks, look).await;
        }
        // No service has words for a song the store files as classical or jazz, and a note hears nothing sung either: it's most likely
        // an instrumental, which isn't a problem to report, unless someone's heard singing it. Words anywhere still win, as above.
        let tie = tie.filter(|_| song.title == asked.title);
        if best == Lyrics::None && self.is_wordless(recording.as_ref(), song, tie).await { Lyrics::LikelyInstrumental } else { best }
    }

    async fn better_under_name(
        &self,
        song: &Song,
        own: Option<&Song>,
        recording: Option<&Recording>,
        marks: &Marks,
        tries: &mut Tries<'_>,
    ) -> Option<Lyrics> {
        // The recording playing is the one to time them for; the store's may be another take.
        let length_ms = song.length_ms.or(recording.and_then(|recording| recording.length_ms));
        if let Some(own) = own {
            let answer = self.words_on_lrclib(own, own, marks, tries.look).await;
            // What LRCLIB has under this name is its first answer, and may be bettered as one, when it has none under the other.
            if !tries.check.has_words && matches!(answer, Lyrics::Found(_)) {
                let Some(check) = Check::of(&answer, tries.check.song) else { return Some(answer) };
                tries.check = check;
            }
            let better = tries.better_seen(answer, Check::accepts);
            if better.is_some() {
                return better;
            }
        }
        // Under its own names the artist may still be credited as the music app names them, as "I Re'in For Re'in" is, rather than
        // "アイリーン・フォーリーン".
        for names in own.into_iter().chain([song]) {
            let answer = self.words_on_netease(names, length_ms, &song.artist, tries.look).await;
            let better = tries.better(answer, Check::accepts_from_netease);
            if better.is_some() {
                return better;
            }
        }
        // Letras's and Genius's words are untimed, so they can't better untimed ones.
        if tries.check.is_untimed {
            return None;
        }
        let better = tries.better(self.words_on_letras(song).await, Check::accepts);
        if better.is_some() {
            return better;
        }
        // Genius, last: it keeps words the others don't, mostly from newer rap and Latin pop, often under the song's own names.
        for names in [song].into_iter().chain(own) {
            let better = tries.better(self.words_on_genius(names).await, Check::accepts);
            if better.is_some() {
                return better;
            }
        }
        None
    }

    /// Whether the store files the song as one of the genres without words. A song the store doesn't list has no genre of its own, so
    /// its artist's is asked for instead: a pianist's unlisted piece is still the pianist's kind of music.
    async fn is_wordless(&self, recording: Option<&Recording>, song: &Song, tie: Option<&ArtistTie<'_>>) -> bool {
        match recording {
            Some(recording) => WORDLESS_GENRES.contains(&recording.genre.as_str()),
            None => self.artist_genre(&song.artist, tie).await.is_some_and(|genre| WORDLESS_ARTIST_GENRES.contains(&genre.as_str())),
        }
    }
}

#[cfg(test)]
mod tests {
    use super::super::Line;
    use super::*;

    #[test]
    fn a_first_answer_gives_way_only_to_a_better_one() {
        let song = Song { length_ms: Some(200_000), ..Song::new("Song", "Band") };
        let words = |words: &str, ms: Option<i64>, length_ms: Option<u64>| Found {
            words: words.to_string(),
            lines: ms.into_iter().map(|ms| Line::new(ms, words)).collect(),
            length_ms,
            ..Found::default()
        };
        let accepts = |first: &Found, found: &Found| Check::of(&Lyrics::Found(first.clone()), &song).map(|check| check.accepts(found));
        // Timed for this one, there's nothing better.
        assert_eq!(accepts(&words("Sung", Some(1), Some(200_000)), &words("Sung", Some(1), None)), None);
        let another_take = words("Sung", Some(1), Some(260_000));
        assert_eq!(accepts(&another_take, &words("Sung", Some(1), Some(201_000))), Some(true));
        assert_eq!(accepts(&another_take, &words("Sung", Some(1), Some(250_000))), Some(false));
        // No one says which take these are.
        assert_eq!(accepts(&another_take, &words("Sung", Some(1), None)), Some(false));
        let untimed = words("Sung", None, None);
        assert_eq!(accepts(&untimed, &words("Sung", Some(1), None)), Some(true));
        assert_eq!(accepts(&untimed, &words("Sung", None, None)), Some(false));
        let in_letters = words("kimi wa boku no sora ni\nanata wo matte iru yo", Some(1), Some(200_000));
        assert_eq!(accepts(&in_letters, &words("風の中で夢を見た", Some(1), None)), Some(true));
        assert_eq!(accepts(&in_letters, &words("kimi wa boku", Some(1), None)), Some(false));
        // Another take's times are no use to this one, and words without any are read in its script.
        assert_eq!(accepts(&in_letters, &words("風の中で夢を見た", Some(1), Some(260_000))), Some(false));
        assert_eq!(accepts(&in_letters, &words("風の中で夢を見た", Some(240_000), Some(200_000))), Some(false));
        assert_eq!(accepts(&in_letters, &words("風の中で夢を見た", None, Some(260_000))), Some(true));
        assert_eq!(accepts(&untimed, &words("Sung", Some(1), Some(260_000))), Some(true));
        assert_eq!(Check::of(&Lyrics::None, &song).map(|check| check.accepts(&another_take)), Some(true));
        let in_korean = words("neon nae mameul molla\ngeu ttae uri dasi\nnaega neol bureul ttae", Some(1), Some(200_000));
        assert_eq!(accepts(&in_korean, &words("사랑해", Some(1), None)), Some(true));
        assert_eq!(accepts(&in_korean, &words("愛してる", Some(1), None)), Some(false));
    }

    #[test]
    fn words_timed_for_this_take_give_way_to_no_other_takes() {
        let song = Song { length_ms: Some(200_000), ..Song::new("Song", "Band") };
        let words = |ms: &[i64], length_ms: Option<u64>| Found {
            words: "Sung".to_string(),
            lines: ms.iter().map(|ms| Line::new(*ms, "Sung")).collect(),
            length_ms,
            ..Found::default()
        };
        let another_takes = words(&[1], Some(260_000));
        let is_only = |own: &Found, rest: &Found| is_only_this_takes(own, rest, &song);
        assert!(is_only(&words(&[1], Some(201_000)), &another_takes));
        assert!(is_only(&words(&[1], None), &another_takes));
        // Another take's too, with no times, or with some past the song's end, they're no better than those.
        assert!(!is_only(&words(&[1], Some(260_000)), &another_takes));
        assert!(!is_only(&words(&[], None), &another_takes));
        assert!(!is_only(&words(&[1, 240_000], None), &another_takes));
        // Others that may be this take's are weighed by their times.
        assert!(!is_only(&words(&[1], None), &words(&[1], None)));
    }

    #[test]
    fn a_names_words_for_this_take_win_over_another_takes() {
        let song = Song { length_ms: Some(200_000), ..Song::new("Song", "Band") };
        let line = |ms: i64, text: &str, is_by_word: bool| Line {
            words: if is_by_word { vec![super::super::Word { ms, text: text.to_string() }] } else { vec![] },
            ..Line::new(ms, text)
        };
        let words = |text: &str, ms: i64, is_by_word: bool| Found {
            words: text.to_string(),
            lines: vec![line(ms, text, is_by_word)],
            length_ms: Some(200_000),
            ..Found::default()
        };
        let (in_letters, native) = ("kimi wa boku no sora ni\nanata wo matte iru yo", "風の中で夢を見た");
        let (fits, goes_on) = (words(in_letters, 1, false), words(native, 240_000, true));
        assert!(!is_better_named(&fits, &goes_on, &song));
        assert!(is_better_named(&goes_on, &fits, &song));
        assert!(is_better_named(&fits, &words(native, 1, false), &song));
        assert!(!is_better_named(&words(native, 1, false), &fits, &song));
        assert!(is_better_named(&fits, &words(in_letters, 1, true), &song));
        // Between two of another take's, as between two of this one's.
        assert!(is_better_named(&words(in_letters, 240_000, false), &goes_on, &song));
    }

    #[test]
    fn neteases_words_need_times_only_where_nothing_else_was_found() {
        let song = Song::new("Song", "Band");
        let untimed = Found { words: "Sung".to_string(), ..Found::default() };
        let timed = Found { lines: vec![Line::new(1, "Sung")], ..untimed.clone() };
        let accepts = |first: &Lyrics, found: &Found| Check::of(first, &song).map(|check| check.accepts_from_netease(found));
        assert_eq!(accepts(&Lyrics::None, &timed), Some(true));
        assert_eq!(accepts(&Lyrics::None, &untimed), Some(false));
        let in_letters = Found { words: "kimi wa boku no sora ni\nanata wo matte iru yo".to_string(), ..timed };
        let in_kana = Found { words: "風の中で夢を見た".to_string(), ..untimed };
        assert_eq!(accepts(&Lyrics::Found(in_letters), &in_kana), Some(true));
    }
}
