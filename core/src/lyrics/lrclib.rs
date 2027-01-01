//! LRCLIB, which has most songs' words, and is often busy.

use super::copies::{Copy, names_take};
use super::look::{Look, Marks};
use super::timed::end_in;
use super::{Finder, Found, LRCLIB, Lyrics, SAME_LENGTH_MS, Timing, is_same_length};
use crate::Song;
use crate::names::{artists, lead_artist};
use crate::room::as_many_as_fit;
use crate::text::trim;
use crate::web::asking;
use crate::web_access::{Request, Trouble, within};

/// More copies of a song than LRCLIB ever answers with, which is 20: each is lined up with the words it may time.
const MOST_COPIES: usize = 50;
const SEARCH_URL: &str = "https://lrclib.net/api/search";
/// How long all the tries together have, so the other places still get their turn.
const TOTAL_MS: u64 = 12_000;
const TRIES: usize = 5;
/// Fewer copies marked instrumental than this may be a copy someone sent with no words.
const MIN_MARKED: usize = 2;

/// Whether LRCLIB's copies of the very recording mostly say no one sings in it: two at least, as one may be a copy sent with no words,
/// as a sung song of 欅坂46's has, unless a marked copy confirms the played instrumental album itself. Another recording's copies say
/// nothing of it, so they're left out.
fn no_one_sings(copies: &[Copy], song: &Song) -> bool {
    let by = artists(&song.artist);
    let copies: Vec<&Copy> = copies.iter().filter(|copy| copy.is_recording(song, &by)).collect();
    let marked: Vec<&&Copy> = copies.iter().filter(|copy| copy.is_instrumental()).collect();
    let is_enough = marked.len() >= MIN_MARKED || marked.iter().any(|copy| copy.is_on_instrumental_album_of(song));
    is_enough && marked.len() * 2 > copies.len()
}

/// Whether a copy has any words, or says the song has none: one someone sent with only a note, "(x2)", doesn't.
fn says_something(copy: &Copy) -> bool {
    copy.words().is_some() || !copy.lines().is_empty() || copy.is_instrumental()
}

/// The song's copies: those of exactly its names that say something, or else those near enough. Under the lead artist alone even a
/// close match must name the same take.
fn named<'c>(copies: &'c [Copy], song: &Song, is_lead: bool) -> Vec<&'c Copy> {
    let copies: Vec<&Copy> = copies.iter().filter(|copy| !is_lead || copy.is_same_take(song)).collect();
    let exact: Vec<&Copy> = copies.iter().copied().filter(|copy| copy.is_exact(song) && says_something(copy)).collect();
    if exact.is_empty() { copies.into_iter().filter(|copy| copy.belongs_to(song)).collect() } else { exact }
}

/// Whether timed copies are of different lengths, so of different takes, e.g. a live one named the same.
fn are_takes(copies: &[&Copy]) -> bool {
    let lengths = || copies.iter().filter(|copy| !copy.lines().is_empty()).filter_map(|copy| copy.length_ms());
    lengths().max().zip(lengths().min()).is_some_and(|(longest, shortest)| longest - shortest > SAME_LENGTH_MS)
}

/// Whether a copy is timed for a recording as long as this: words timed past its end are another's, whether LRCLIB says how long that
/// one is or not.
fn can_follow(copy: &Copy, length_ms: Option<u64>) -> bool {
    is_same_length(copy.length_ms(), length_ms) && end_in(copy.lines(), length_ms)
}

/// The words of the first timed of a song's copies that can follow it, or of the first with any, or that it's an instrumental; the
/// ones as long as the song come first.
fn words_in(mut copies: Vec<&Copy>, length_ms: Option<u64>) -> Option<Lyrics> {
    if let Some(length) = length_ms {
        let gap = |copy: &&Copy| copy.length_ms().map(|ms| ms.abs_diff(length)).filter(|gap| *gap <= SAME_LENGTH_MS).unwrap_or(u64::MAX);
        copies.sort_by_key(gap);
    }
    let is_timed = |copy: &&&Copy| !copy.lines().is_empty();
    let copy = copies
        .iter()
        .filter(is_timed)
        .find(|copy| can_follow(copy, length_ms))
        .or_else(|| copies.iter().find(is_timed))
        .or_else(|| copies.iter().find(|copy| copy.words().is_some()))
        .or(copies.first())?;
    // Timed words are the words too, once their timings are taken off.
    let lines = copy.lines();
    let sung = lines.iter().map(|line| line.text.as_str()).collect::<Vec<&str>>().join("\n");
    let words = copy.words().unwrap_or(trim(&sung)).to_string();
    if words.is_empty() {
        return copies.iter().any(|copy| copy.is_instrumental()).then_some(Lyrics::Instrumental);
    }
    Some(Lyrics::Found(Found { words, lines: lines.to_vec(), length_ms: copy.length_ms(), ..Found::from(LRCLIB) }))
}

/// Whether the answer for a credit of many artists still leaves room for a timed copy under its lead artist.
fn needs_lead_artist(first: &Lyrics, song: &Song) -> bool {
    match first {
        Lyrics::None => true,
        Lyrics::Found(found) => found.timing() < Timing::Well || !found.is_timed_for(song.length_ms),
        _ => false,
    }
}

/// Whether the answer for the lead artist alone is better than the one for the full credit: with none for that one, it stands,
/// including when LRCLIB wouldn't answer for it; with words already found, only a well-timed copy fitting the recording replaces them,
/// and another take only gives way to a copy whose own length fits.
fn is_better_by_lead(first: &Lyrics, by_lead: &Lyrics, song: &Song) -> bool {
    let Lyrics::Found(first) = first else { return true };
    let Lyrics::Found(by_lead) = by_lead else { return false };
    let is_good = by_lead.timing() >= Timing::Well && by_lead.is_timed_for(song.length_ms);
    is_good && (first.timing() < Timing::Well || by_lead.length_ms.is_some())
}

impl Finder {
    /// What LRCLIB found, or none when it said something that isn't a list of answers: its errors come back as an object naming
    /// itself, so the difference between "none" and "wouldn't answer" rests on it.
    async fn copies_at(&self, asked: &[(&str, &str)]) -> Result<Option<Vec<Copy>>, Trouble> {
        let found = self.answer(Request::get(asking(SEARCH_URL, asked))).await?;
        Ok(found.as_array().map(|copies| as_many_as_fit(copies.iter().filter_map(Copy::of).take(MOST_COPIES), Copy::most_bytes)))
    }

    /// What it has by a song's names.
    pub(super) async fn copies_of(&self, song: &Song) -> Result<Option<Vec<Copy>>, Trouble> {
        self.copies_at(&[("track_name", &song.title), ("artist_name", &song.artist)]).await
    }

    /// What it has for some words, wherever in a song's names they are.
    pub(super) async fn copies_saying(&self, words: &str) -> Result<Option<Vec<Copy>>, Trouble> {
        self.copies_at(&[("q", words)]).await
    }

    /// A song LRCLIB is busy for is asked about again, a moment later, as it asks, since it often turns away many lookups in a row; an
    /// answer of "none" is final. When a credit of many artists has no well-timed copy fitting the recording under the full credit,
    /// LRCLIB is also asked under the lead artist while still checking every answer against the full song. `asked` is the song as it
    /// was asked about, under its whole title. `look` sees words as soon as they're found, as the time of the whole lookup can run out
    /// while the store or the lead artist's are asked for.
    pub(super) async fn words_on_lrclib(&self, song: &Song, asked: &Song, marks: &Marks, look: &Look) -> Lyrics {
        let mut kept = None;
        let looked = async {
            let first = self.tried_on_lrclib(song, song, marks, look).await;
            if let Lyrics::Found(found) = &first {
                look.saw(found);
                kept = Some(found.clone());
            }
            let Some(lead) = lead_artist(&song.artist).filter(|_| needs_lead_artist(&first, song)) else { return first };
            // Even a search by bare title must keep a version the player named.
            let names_another = asked.title != song.title && names_take(&asked.title, &song.title);
            let take = if names_another { asked } else { song };
            let lead_marks = Marks::default();
            let by_lead = self.tried_on_lrclib(&Song { artist: lead, ..song.clone() }, take, &lead_marks, look).await;
            if !is_better_by_lead(&first, &by_lead, song) {
                return first;
            }
            if lead_marks.is_marked() {
                marks.mark();
            }
            if let Lyrics::Found(found) = &by_lead {
                look.saw(found);
            }
            by_lead
        };
        if let Some(looked) = within(&*self.outside, TOTAL_MS, looked).await {
            return looked;
        }
        let first = kept.map_or(Lyrics::Unavailable, Lyrics::Found);
        // The store never said which copy is the song's, so it's the one LRCLIB puts first.
        let unsure = look.unsure().map(Lyrics::Found).filter(|words| is_better_by_lead(&first, words, song));
        look.is_unsure_of(None);
        if let Some(Lyrics::Found(found)) = &unsure {
            look.saw(found);
        }
        unsure.unwrap_or(first)
    }

    /// LRCLIB's answer for `query`, checked against `song`, or unavailable when it was busy for every try.
    async fn tried_on_lrclib(&self, query: &Song, song: &Song, marks: &Marks, look: &Look) -> Lyrics {
        for earlier_tries in 0..TRIES {
            if earlier_tries > 0 {
                // It isn't busy: words kept for the song are shown at once instead.
                if self.outside.is_offline() {
                    break;
                }
                self.outside.sleep(self.waits.busy_ms).await;
            }
            // No list at all means it wouldn't answer, which is not a song without words.
            if let Some(copies) = self.in_time(self.copies_of(query)).await.and_then(Result::ok).flatten() {
                // The store gets a time of its own to say how long the song is, so it being slow loses no copy.
                return self.words_among(&copies, song, query.artist != song.artist, Some(look), marks).await.unwrap_or(Lyrics::None);
            }
        }
        Lyrics::Unavailable
    }

    /// The song's words among `copies`, or that it's an instrumental; none for neither. Where nothing says how long the song is, and
    /// its copies are of different takes, the store is asked, unless there's no `look` to keep the first ones meanwhile.
    pub(super) async fn words_among(
        &self,
        copies: &[Copy],
        song: &Song,
        is_lead: bool,
        look: Option<&Look>,
        marks: &Marks,
    ) -> Option<Lyrics> {
        // Instrumental tags are counted before choosing words. An album can name a track with or without that tag.
        if no_one_sings(copies, song) {
            marks.mark();
        }
        let copies = named(copies, song, is_lead);
        let mut length_ms = song.length_ms;
        if length_ms.is_none() && are_takes(&copies) {
            length_ms = song.heard_length_ms;
            if let Some(look) = look.filter(|_| length_ms.is_none()) {
                look.is_unsure_of(words_in(copies.clone(), None));
                length_ms = self.in_time(self.in_store(song, None)).await.flatten().and_then(|recording| recording.length_ms);
                look.is_unsure_of(None);
            }
        }
        words_in(copies, length_ms)
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use serde_json::{Value, json};

    fn copy(length: Value, timed: &str) -> Option<Copy> {
        Copy::of(&json!({"trackName": "Song", "artistName": "Band", "duration": length, "plainLyrics": "Sung", "syncedLyrics": timed}))
    }

    #[test]
    fn a_line_said_to_be_sung_over_and_over_is_as_long_as_all_of_it() {
        let bytes = |timed: &str| copy(Value::Null, timed).map(|copy| copy.most_bytes());
        assert_eq!(bytes("[00:01.00]Sung\n[00:02.00][00:03.00]Again\nSaid"), Some(14 + 2 * 25));
        assert_eq!(bytes(""), Some(0));
    }

    #[test]
    fn timed_copies_of_other_lengths_are_other_takes() {
        const TIMED: &str = "[00:01.00]Sung";
        let are_takes = |copies: &[Option<Copy>]| are_takes(&copies.iter().flatten().collect::<Vec<&Copy>>());
        assert!(are_takes(&[copy(json!(200), TIMED), copy(json!(204), TIMED)]));
        assert!(!are_takes(&[copy(json!(200), TIMED), copy(json!(203), TIMED)]));
        // Not one that isn't timed, or doesn't say.
        assert!(!are_takes(&[copy(json!(200), TIMED), copy(json!(260), "")]));
        assert!(!are_takes(&[copy(json!(200), TIMED), copy(Value::Null, TIMED)]));
        assert!(!are_takes(&[]));
    }

    #[test]
    fn a_copy_that_says_nothing_gives_way_to_one_near_enough() {
        let song = Song::new("Song", "Band");
        let near = json!({"trackName": "Song (Remastered)", "artistName": "Band", "syncedLyrics": "[00:01.00]Sung"});
        let taken = |exact: Value| {
            let copies: Vec<Copy> = [&exact, &near].into_iter().filter_map(Copy::of).collect();
            words_in(named(&copies, &song, false), None)
        };
        let exact = |plain: &str, timed: &str, instrumental: bool| json!({"trackName": "Song", "artistName": "Band", "plainLyrics": plain, "syncedLyrics": timed, "instrumental": instrumental});
        for (plain, timed, instrumental, wanted) in [
            ("(x2)", "", false, "Sung"),
            ("", "[00:01.00](x2)", false, "Sung"),
            ("Own", "", false, "Own"),
            ("", "[00:01.00]Own", false, "Own"),
        ] {
            let Some(Lyrics::Found(found)) = taken(exact(plain, timed, instrumental)) else { panic!("{plain} {timed} has words") };
            assert_eq!(found.words, wanted);
        }
        assert_eq!(taken(exact("", "", true)), Some(Lyrics::Instrumental));
    }

    #[test]
    fn words_are_timed_for_a_recording_as_long_as_the_song() {
        const LONG: Option<u64> = Some(200_000);
        let shown = |copies: &[(Value, &str)], length| {
            let copies: Vec<Copy> = copies.iter().filter_map(|(length, timed)| copy(length.clone(), timed)).collect();
            match words_in(copies.iter().collect(), length) {
                Some(Lyrics::Found(found)) => found.lines.last().map(|line| line.text.clone()).or(Some(found.words)),
                _ => None,
            }
        };
        let (late, blank, in_time) = ("[03:23.01]Late", "[00:01.00]Early\n[05:00.00] ", "[03:23.00]In time");
        for (copies, wanted) in [
            // One timed past the song's end is another recording's, whether it says how long that one is or not.
            (vec![(Value::Null, late), (Value::Null, in_time)], "In time"),
            (vec![(json!(260), "[00:01.00]Longer"), (Value::Null, in_time)], "In time"),
            (vec![(json!(200), late), (json!(201), "[03:20.00]In time")], "In time"),
            // What's timed with nothing sung ends no song.
            (vec![(Value::Null, blank), (Value::Null, in_time)], "Early"),
            // Nor does a note on how it's sung, but the last word of a line timed word by word does.
            (vec![(Value::Null, "[00:01.00]Early\n[03:10.00]Last\n[03:35.00](x2)"), (Value::Null, "[00:01.00]Other")], "(x2)"),
            (vec![(Value::Null, "[03:10.00]<03:10.00>Too <03:35.00>late"), (Value::Null, in_time)], "In time"),
            // With none that can, the first timed stays: its words are the song's.
            (vec![(Value::Null, late), (json!(260), in_time)], "Late"),
            (vec![(json!(200), ""), (Value::Null, late)], "Late"),
            (vec![(json!(200), "")], "Sung"),
        ] {
            assert_eq!(shown(&copies, LONG).as_deref(), Some(wanted), "{copies:?}");
        }
        // Not knowing how long the song is, the first timed is it.
        assert_eq!(shown(&[(Value::Null, late), (Value::Null, in_time)], None).as_deref(), Some("Late"));
    }
}
