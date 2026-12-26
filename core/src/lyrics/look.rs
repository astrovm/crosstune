//! What one lookup has found out so far, for all it asks at once.

use super::{Found, Lyrics};
use crate::Song;
use crate::names::{says_instrumental, sung_along};
use crate::web_access::Trouble;
use futures_util::lock::Mutex as Turn;
use serde_json::Value;
use std::collections::HashMap;
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::{Arc, Mutex, MutexGuard, PoisonError};

/// Whether LRCLIB's copies, or the store's genre, under one name mark the recording instrumental.
#[derive(Default)]
pub(super) struct Marks {
    marked: AtomicBool,
    wordless: AtomicBool,
}

impl Marks {
    pub(super) fn mark(&self) {
        self.marked.store(true, Ordering::Relaxed);
    }

    pub(super) fn is_marked(&self) -> bool {
        self.marked.load(Ordering::Relaxed)
    }

    pub(super) fn mark_wordless(&self) {
        self.wordless.store(true, Ordering::Relaxed);
    }
}

/// What's known of the recording by its names.
#[derive(Default)]
struct Names {
    /// Those LRCLIB's copies mark instrumental.
    marked: Vec<String>,
    /// Whether words were found under one that isn't marked.
    has_words: bool,
    /// Whether the store files the recording under a genre without words.
    is_wordless: bool,
}

#[derive(Default)]
pub(super) struct Look {
    /// The words found, wherever they were.
    copies: Mutex<Vec<Found>>,
    /// The words LRCLIB has while the store is asked which of its copies is the song's.
    unsure: Mutex<Option<Found>>,
    names: Mutex<Names>,
    /// The cover whose original's words are being looked for, as it has none of its own.
    cover: Mutex<Option<Song>>,
    /// What each address answered, and whose turn it is to ask it.
    asked: Mutex<HashMap<String, Arc<Turn<Option<Value>>>>>,
}

fn locked<T>(kept: &Mutex<T>) -> MutexGuard<'_, T> {
    kept.lock().unwrap_or_else(PoisonError::into_inner)
}

impl Look {
    /// Keeps words for a song in capitals to take its names from, as they've been fetched anyway.
    pub(super) fn saw(&self, found: &Found) {
        let found = self.told(found.clone());
        locked(&self.copies).push(found);
    }

    /// The same, saying so when they're of the song the cover covers.
    fn told(&self, found: Found) -> Found {
        match &*locked(&self.cover) {
            Some(cover) => found.of_the_original(cover),
            None => found,
        }
    }

    /// Keeps words to show only if the time runs out before it's known whether they're the best, and none once it is.
    pub(super) fn is_unsure_of(&self, words: Option<Lyrics>) {
        *locked(&self.unsure) = words.and_then(Lyrics::found);
    }

    pub(super) fn unsure(&self) -> Option<Found> {
        locked(&self.unsure).clone()
    }

    /// Whether the words found from now on are of the song `cover` covers, so they say so if the time runs out.
    pub(super) fn is_for_the_cover(&self, cover: Option<&Song>) {
        *locked(&self.cover) = cover.cloned();
    }

    pub(super) fn copies(&self) -> Vec<Found> {
        locked(&self.copies).clone()
    }

    /// The best timed of the words found so far, any for a recording as long as the song first.
    pub(super) fn best_seen(&self, song: &Song) -> Lyrics {
        let rank = |found: &Found| (found.is_timed_for(song.length_ms), found.timing());
        let seen = self.copies().into_iter().chain(self.unsure().map(|words| self.told(words)));
        let best = seen.reduce(|best, next| if rank(&next) > rank(&best) { next } else { best });
        best.map_or(Lyrics::Unavailable, Lyrics::Found)
    }

    pub(super) fn note(&self, title: &str, marks: &Marks, answer: &Lyrics) {
        let mut names = locked(&self.names);
        if marks.is_marked() {
            names.marked.push(title.to_string());
        } else if matches!(answer, Lyrics::Found(_)) {
            names.has_words = true;
        }
        names.is_wordless |= marks.wordless.load(Ordering::Relaxed);
    }

    /// `lyrics`, as LRCLIB's marks, the title, or the store's wordless genre for untimed words say no one sings in the recording: its
    /// words marked so, or with none, likely an instrumental, which a voice heard says is sung after all. Not a cover's words, from
    /// the song it covers, nor a track's to sing along to, which show the song's words as they are.
    pub(super) fn said_instrumental(&self, song: &Song, lyrics: Lyrics) -> Lyrics {
        let names = locked(&self.names);
        // LRCLIB marks it under the name it's played as, or under another of its names with no words found under the rest, as a sung
        // song may have a name an instrumental has too.
        let is_marked = names.marked.contains(&song.title) || !names.marked.is_empty() && !names.has_words;
        let is_untimed = matches!(&lyrics, Lyrics::Found(found) if found.lines.is_empty());
        let says_so = is_marked || says_instrumental(&song.title, &song.artist) || is_untimed && names.is_wordless;
        let is_sung_along =
            || sung_along(&song.title, &song.artist) || song.instrumental_album().is_some_and(|album| sung_along(album, ""));
        if !says_so || is_sung_along() {
            return lyrics;
        }
        match lyrics {
            Lyrics::Found(found) if !found.is_of_the_original() => Lyrics::Found(Found { marked_instrumental: true, ..found }),
            Lyrics::None | Lyrics::Instrumental => Lyrics::LikelyInstrumental,
            lyrics => lyrics,
        }
    }

    /// What an address answers, asked once however many need it. Not answered, all who wait for it go without, and it's asked again by
    /// whoever needs it next.
    pub(super) async fn once(&self, url: &str, ask: impl Future<Output = Result<Value, Trouble>>) -> Result<Value, Trouble> {
        let turn = locked(&self.asked).entry(url.to_string()).or_default().clone();
        let Some(mut answer) = turn.try_lock() else { return turn.lock().await.clone().ok_or(Trouble::Network) };
        if let Some(answer) = &*answer {
            return Ok(answer.clone());
        }
        let said = ask.await?;
        *answer = Some(said.clone());
        Ok(said)
    }
}

#[cfg(test)]
mod tests {
    use super::super::{Line, Word};
    use super::*;
    use crate::replay::Replay;
    use crate::web_access::Outside;
    use futures_util::future::join;
    use serde_json::json;

    #[test]
    fn an_address_is_asked_once_for_all_who_wait() {
        let web = Replay::silent();
        let look = Look::default();
        let slow = |answer: Result<Value, Trouble>| async {
            web.sleep(100).await;
            answer
        };
        let not_asked = async { panic!("it's asked already") };
        let (first, second) = web.run(join(look.once("a", slow(Ok(json!([1])))), look.once("a", not_asked)));
        assert_eq!((first, second), (Ok(json!([1])), Ok(json!([1]))));
        // One that fails does for all of them, and it's asked again after.
        let (first, second) = web.run(join(look.once("b", slow(Err(Trouble::Unreadable))), look.once("b", async { Ok(json!([2])) })));
        assert_eq!((first, second), (Err(Trouble::Unreadable), Err(Trouble::Network)));
        assert_eq!(web.run(look.once("b", async { Ok(json!([3])) })), Ok(json!([3])));
        assert_eq!(web.run(look.once("b", async { Ok(json!([4])) })), Ok(json!([3])));
    }

    #[test]
    fn the_best_of_whats_seen_is_as_long_and_then_well_timed() {
        let song = Song { length_ms: Some(200_000), ..Song::new("Song", "Band") };
        let by_word = Line { words: vec![Word { ms: 1_000, text: "Line".to_string() }], ..Line::new(1_000, "Line") };
        let seen = |copies: &[(&str, Option<u64>, &[Line])]| {
            let look = Look::default();
            for (words, length_ms, lines) in copies {
                look.saw(&Found { words: (*words).to_string(), length_ms: *length_ms, lines: lines.to_vec(), ..Found::from("lrclib") });
            }
            match look.best_seen(&song) {
                Lyrics::Found(found) => Some(found.words),
                lyrics => {
                    assert_eq!(lyrics, Lyrics::Unavailable);
                    None
                }
            }
        };
        let timed = [Line::new(1_000, "Line")];
        let by_word = [by_word];
        assert_eq!(seen(&[]), None);
        assert_eq!(seen(&[("a", None, &[]), ("b", None, &[])]).as_deref(), Some("a"));
        assert_eq!(seen(&[("a", None, &[]), ("b", None, &timed)]).as_deref(), Some("b"));
        assert_eq!(seen(&[("a", None, &by_word), ("b", None, &timed)]).as_deref(), Some("a"));
        assert_eq!(seen(&[("a", Some(300_000), &by_word), ("b", Some(201_000), &[])]).as_deref(), Some("b"));
        assert_eq!(seen(&[("a", Some(300_000), &[]), ("b", Some(300_000), &timed)]).as_deref(), Some("b"));
    }
}
