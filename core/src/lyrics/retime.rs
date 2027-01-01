//! Words timed badly or not at all, timed as a well-timed copy of the same words has them.

use super::borrowed::{AGREE_MS, agrees, matching_lines, retimed, sound, sound_or_signs};
use super::copies::Copy;
use super::recording::initials_of_file;
use super::scripts::{Script, script_of};
use super::timed::{end_in, independent, lines_of, rushed, sung_at, usable};
use super::{Finder, Found, LRCLIB, Line, TIMED_BY, Timing, YOUTUBE_MUSIC, distinct_by, is_same_length};
use crate::Song;
use crate::hangul::romaja;
use crate::names::bare_title;
use crate::text::{is_blank, is_name_letter};
use crate::web_access::{Request, Trouble, within};
use crate::youtube_music::{SEARCH_URL, SONGS, WEB, body, initial_video};

/// How long looking for a well-timed copy of badly timed words can take.
const BORROW_MS: u64 = 15_000;
/// How much longer or shorter another copy's recording can be and still be the same take, remastered or not.
const SAME_TAKE_MS: u64 = 15_000;
/// How close two copies' times are, on the middle line, when they're timed alike.
const CLOSE_MS: u64 = 2_500;

fn is_sung(line: &Line) -> bool {
    !line.is_blank()
}

/// `found`'s words with LRCLIB's timing for them, a recording's of this length when it's to be held to it.
fn borrowing(found: &Found, lines: Vec<Line>, length_ms: Option<u64>) -> Found {
    let source = format!("{}{TIMED_BY}{LRCLIB}", found.source.as_deref().unwrap_or_default());
    Found { words: found.words.clone(), lines, length_ms, times_borrowed: true, ..Found::from(&source) }
}

fn with_matching_times(plain: &Found, timed: Option<Found>, playing_ms: u64) -> Option<Found> {
    let timed = timed.filter(|timed| timed.length_ms.is_some() && timed.is_timed_for(Some(playing_ms)))?;
    let length = timed.length_ms.and_then(|length| i64::try_from(length).ok());
    if timed.timing() < Timing::Well || !usable(&timed.lines, length) {
        return None;
    }
    let lines = matching_lines(&lines_of(&plain.words).collect::<Vec<&str>>(), &timed.lines)?;
    let source = format!("{}{TIMED_BY}{YOUTUBE_MUSIC}", plain.source.as_deref().unwrap_or_default());
    Some(Found { lines, length_ms: timed.length_ms, source: Some(source), times_borrowed: true, ..plain.clone() })
}

impl Finder {
    /// `words`, timed as a well-timed copy of the song times them, when there's one in time.
    pub(super) async fn timed_better(&self, song: &Song, words: Found) -> Found {
        within(&*self.outside, BORROW_MS, self.timed_well(song, &words)).await.flatten().unwrap_or(words)
    }

    /// `found` timed as a well-timed copy of the song on LRCLIB times the same words, which may be written otherwise there, e.g. in
    /// romaji; none when there's none, or it needs none.
    ///
    /// A copy under the song's own name and as long is the song, and times words timed badly or not at all. A song named with more, "Song (2018
    /// Remix) (2024 Remaster)", is often only there under its bare name, where a copy may be another take of it, so such copies count
    /// only when about as long as the song. They time badly timed words they agree with roughly, and they even retime words that seem
    /// well timed when two of them agree with each other and not with those: such words, from a place that names recordings loosely,
    /// are timed for another take.
    async fn timed_well(&self, song: &Song, found: &Found) -> Option<Found> {
        let is_well_timed = found.timing() >= Timing::Well;
        let bare = Some(bare_title(&song.title)).filter(|bare| *bare != song.title);
        if is_well_timed && bare.is_none() {
            return None;
        }
        let rough: Vec<Line> = found.lines.iter().filter(|line| is_sung(line)).cloned().collect();
        // Each line written as shown, spaces and all, so what's worked out for it stays with it once it's timed.
        let mut lines: Vec<&str> = rough.iter().map(|line| line.text.as_str()).collect();
        if lines.is_empty() {
            lines = lines_of(&found.words).filter(|line| !line.chars().all(is_blank)).collect();
        }
        let sounds = self.sounds_of(&lines);
        // Another take's times can run past the end of this one, which then has no line to follow.
        let length = song.length_ms.or(song.heard_length_ms).or(found.length_ms);
        let timed_as = |copy: &Copy| {
            let other: Vec<Line> = copy.lines().iter().filter(|line| is_sung(line)).cloned().collect();
            if other.is_empty() || rushed(&other) {
                return None;
            }
            let heard = self.sounds_of(&other.iter().map(|line| line.text.as_str()).collect::<Vec<&str>>());
            retimed(&lines, &sounds, &other, &heard).filter(|timed| end_in(timed, length))
        };
        if !is_well_timed {
            let lengths = [song.length_ms.or(song.heard_length_ms), found.length_ms];
            let copies = self.copies_named(song, &song.title).await;
            let mut as_long = copies.iter().filter(|copy| lengths.iter().all(|length| is_same_length(*length, copy.length_ms())));
            if let Some((copy, lines)) = as_long.find_map(|copy| Some((copy, timed_as(copy)?))) {
                return Some(borrowing(found, lines, copy.length_ms()));
            }
        }
        let bare = bare.filter(|_| !rough.is_empty())?;
        let timings = independent(self.takes_named(song, &bare).await.iter().filter_map(timed_as).collect());
        if !is_well_timed {
            return timings.into_iter().find(|timing| agrees(&rough, timing, AGREE_MS)).map(|lines| borrowing(found, lines, None));
        }
        // Well timed, the words are kept unless two copies agree with each other, and neither with them.
        let is_agreed = |one: &&Vec<Line>| timings.iter().filter(|other| agrees(one, other, CLOSE_MS)).count() >= 2;
        let agreed = timings.iter().find(is_agreed)?;
        (!agrees(&rough, agreed, CLOSE_MS * 2)).then(|| borrowing(found, agreed.clone(), None))
    }

    /// LRCLIB's copies of the song under its bare name that may be the same take: about as long as the song, where it or else a store
    /// says how long it is, and one for each timing.
    async fn takes_named(&self, song: &Song, bare: &str) -> Vec<Copy> {
        let length = match song.length_ms.or(song.heard_length_ms) {
            None => self.in_time(self.in_store(song, None)).await.flatten().and_then(|recording| recording.length_ms),
            known => known,
        };
        let is_as_long = |copy: &Copy| length.zip(copy.length_ms()).is_none_or(|(length, ms)| length.abs_diff(ms) <= SAME_TAKE_MS);
        let mut copies = self.copies_named(song, bare).await;
        copies.retain(is_as_long);
        distinct_by(copies, |copy| sung_at(copy.lines()))
    }

    /// LRCLIB's copies of the song under this title; none when it won't answer.
    async fn copies_named(&self, song: &Song, title: &str) -> Vec<Copy> {
        let named = Song { title: title.to_string(), ..song.clone() };
        let mut copies = self.in_time(self.copies_of(&named)).await.and_then(Result::ok).flatten().unwrap_or_default();
        copies.retain(|copy| copy.is_exact(&named) || copy.belongs_to(&named));
        copies
    }

    /// Each line as the letters it's said with: words in Japanese, Chinese or Korean written out in Latin ones.
    fn sounds_of(&self, lines: &[&str]) -> Vec<String> {
        let Some(script) = script_of(lines.iter().copied()) else { return lines.iter().map(|line| sound(line)).collect() };
        let letters = |text: &str| text.chars().filter(|letter| is_name_letter(*letter)).collect::<String>().to_lowercase();
        let said = |line: &&str| {
            let said = match script {
                Script::Japanese => self.guide.japanese(line),
                Script::Chinese => self.guide.chinese(line),
                Script::Korean => romaja(line),
            };
            let sounds = sound_or_signs(&said);
            // A line already in Latin letters, as an English one in a Korean song, isn't written out again.
            if sounds.is_ascii() && letters(&said) == letters(line) { String::new() } else { sounds }
        };
        lines.iter().map(said).collect()
    }

    /// Untimed words of a file named by a song's initials, timed as YouTube Music has them. If it didn't answer, the plain words are
    /// shown and their timing is tried again next time.
    pub(super) async fn timed_by_initials(&self, song: &Song, plain: Found) -> Found {
        // Without the recording's length, a take of another length could lend times that are off: none are borrowed.
        let playing = song.length_ms.or(song.heard_length_ms).filter(|_| plain.lines.is_empty() && !plain.is_of_the_original());
        let Some((title, playing_ms)) = initials_of_file(song).zip(playing) else { return plain };
        let looked = async {
            let mut asked = body(WEB, Some("en"));
            asked["query"] = format!("{title} {}", song.artist).into();
            asked["params"] = SONGS.into();
            let found = self.apis.object(Request::post(SEARCH_URL, asked.to_string())).await?;
            match initial_video(&found, &title, &song.artist) {
                Some(id) => self.words_of_video(&id, None).await,
                None => Ok(None),
            }
        };
        match self.in_time(looked).await {
            Some(Ok(timed)) => with_matching_times(&plain, timed, playing_ms).unwrap_or(plain),
            // Opening the same file again won't change a rejected query, a missing video or an answer that isn't what it should be.
            // It's tried again after an outage.
            Some(Err(Trouble::Refused(400 | 404 | 410 | 422) | Trouble::Unreadable)) => plain,
            _ => Found { retry_timing: true, ..plain },
        }
    }
}

#[cfg(test)]
mod tests {
    use super::super::{Guide, NETEASE};
    use super::*;
    use crate::replay::Replay;
    use crate::web_access::Waiting;
    use std::sync::Arc;

    /// A guide whose dictionaries say every word is "said".
    struct Reader;

    impl Guide for Reader {
        fn youtube_song<'a>(&'a self, _song: &'a Song) -> Waiting<'a, Option<String>> {
            Box::pin(std::future::ready(None))
        }

        fn japanese(&self, line: &str) -> String {
            if line == "Oh yeah" { "Oh, YEAH!".to_string() } else { "shita".to_string() }
        }

        fn chinese(&self, _line: &str) -> String {
            "Shuō".to_string()
        }
    }

    #[test]
    fn lines_sound_as_their_script_is_said() {
        let finder = Finder::new(Replay::silent(), Arc::new(Reader), "test");
        assert_eq!(finder.sounds_of(&["Don't go", "Café 2"]), ["dontgo", "cafe2"]);
        // A line in Latin letters next to others isn't written out twice.
        assert_eq!(finder.sounds_of(&["した", "Oh yeah"]), ["shita", ""]);
        assert_eq!(finder.sounds_of(&["사랑", "I love you"]), ["sarang", ""]);
        assert_eq!(finder.sounds_of(&["说"]), ["shuo"]);
    }

    #[test]
    fn plain_words_take_only_times_that_fit() {
        const WORDS: [&str; 3] =
            ["The light is low beside the water", "I count the boats beyond the harbor", "And nothing here is ever lost"];
        let plain = Found { words: WORDS.join("\n"), ..Found::from(NETEASE) };
        let timed = |ms: [i64; 3], length_ms: Option<u64>| {
            let lines: Vec<Line> = WORDS.iter().zip(ms).map(|(text, ms)| Line::new(ms, text)).collect();
            Some(Found { words: WORDS.join("\n"), lines, length_ms, ..Found::from(YOUTUBE_MUSIC) })
        };
        let sung = [10_000, 20_000, 30_000];
        let taken = with_matching_times(&plain, timed(sung, Some(200_000)), 203_000);
        let expected = Found {
            lines: vec![
                Line { end_ms: Some(19_999), ..Line::new(10_000, WORDS[0]) },
                Line { end_ms: Some(29_999), ..Line::new(20_000, WORDS[1]) },
                Line::new(30_000, WORDS[2]),
            ],
            length_ms: Some(200_000),
            source: Some("netease, timed by youtube_music".to_string()),
            times_borrowed: true,
            ..plain.clone()
        };
        assert_eq!(taken, Some(expected));
        for (times, length_ms) in [
            // Another take's, one of a length no one says, rushed ones, and one with a line past its end.
            (sung, Some(210_000)),
            (sung, None),
            ([10_000, 10_100, 10_200], Some(200_000)),
            ([10_000, 20_000, 200_000], Some(200_000)),
        ] {
            assert_eq!(with_matching_times(&plain, timed(times, length_ms), 203_000), None, "{times:?} {length_ms:?}");
        }
        assert_eq!(with_matching_times(&plain, None, 203_000), None);
    }
}
