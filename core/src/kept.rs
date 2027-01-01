//! Remembers what was found for songs, such as each one's video or cover, so a playlist shown or played again needs no lookups.

use crate::json;
use crate::web_access::Shared;
use serde_json::{Value, json};
use std::cmp::Reverse;
use std::collections::HashMap;
use std::sync::Arc;

/// Used on this many days, a song is played often.
const OFTEN: u64 = 3;
pub(crate) const DAY_MS: u64 = 24 * 60 * 60 * 1000;
/// The most a shelf keeps, in bytes: more than the app ever has to.
pub(crate) const MOST_BYTES: usize = 64 * 1024 * 1024;

/// Where what's remembered is kept between runs. Each write replaces all of it.
pub trait Shelf: Shared {
    fn read(&self) -> Option<String>;
    fn write(&self, text: &str);
}

struct Entry {
    value: String,
    /// On how many days it was used, the last of them `last_day`.
    days: u64,
    last_day: u64,
    /// When it was put or used, by a count that only goes up.
    used: u64,
}

/// Keeps the newest answers, and past them as many again of those used on several days, so a song played often stays even
/// after many new ones.
pub(crate) struct Answers {
    shelf: Arc<dyn Shelf>,
    /// How many to keep; fewer where each one is big, such as a song's words.
    most: usize,
    entries: HashMap<String, Entry>,
    uses: u64,
    changed: bool,
}

impl Answers {
    pub(crate) fn on(shelf: Arc<dyn Shelf>, most: usize, today: u64) -> Self {
        let read = shelf.read().and_then(|text| json::read(&text));
        let mut answers = Self { shelf, most, entries: HashMap::new(), uses: 0, changed: false };
        // Unreadable, it starts over.
        for entry in read.as_ref().and_then(Value::as_array).into_iter().flatten() {
            if let (Some(key), Some(value)) = (entry[0].as_str(), entry[1].as_str()) {
                answers.uses += 1;
                let entry = Entry {
                    value: value.to_string(),
                    days: entry[2].as_u64().unwrap_or(1),
                    last_day: entry[3].as_u64().unwrap_or(today),
                    used: answers.uses,
                };
                answers.entries.insert(key.to_string(), entry);
            }
        }
        answers
    }

    /// What's kept for a key, which then counts as just used, so what's used often stays longest; used again on another day, it
    /// counts toward staying past the newest.
    pub(crate) fn get(&mut self, key: &str, today: u64) -> Option<&str> {
        let entry = self.entries.get_mut(key)?;
        self.uses += 1;
        self.changed = true;
        *entry = Entry {
            value: std::mem::take(&mut entry.value),
            days: entry.days.saturating_add(u64::from(entry.last_day != today)),
            last_day: today,
            used: self.uses,
        };
        Some(&entry.value)
    }

    pub(crate) fn put(&mut self, key: &str, value: String, today: u64) {
        self.uses += 1;
        self.changed = true;
        // Found again, its days still count.
        let (days, last_day) = self.entries.get(key).map_or((1, today), |old| (old.days, old.last_day));
        self.entries.insert(key.to_string(), Entry { value, days, last_day, used: self.uses });
        self.trim();
    }

    /// All that's kept, the longest unused first, without counting as used.
    pub(crate) fn entries(&self) -> Vec<(&str, &str)> {
        let mut kept: Vec<(&str, &Entry)> = self.entries.iter().map(|(key, entry)| (key.as_str(), entry)).collect();
        kept.sort_unstable_by_key(|(_, entry)| entry.used);
        kept.into_iter().map(|(key, entry)| (key, entry.value.as_str())).collect()
    }

    pub(crate) fn discard(&mut self, key: &str) {
        self.changed |= self.entries.remove(key).is_some();
    }

    /// Drops what's older than the newest, but for the most used of it. Only as many again are kept that way, the least used of
    /// them going first. However few they are, the longest unused go when they take more than a shelf keeps.
    fn trim(&mut self) {
        let past = self.entries.len().saturating_sub(self.most);
        let mut bytes: usize = self.entries.iter().map(|(key, entry)| key.len() + entry.value.len()).sum();
        if past == 0 && bytes <= MOST_BYTES {
            return;
        }
        let mut oldest: Vec<(u64, u64, String)> = self.entries.iter().map(|(key, entry)| (entry.used, entry.days, key.clone())).collect();
        oldest.sort_unstable();
        for (_, _, key) in &oldest {
            if bytes <= MOST_BYTES {
                break;
            }
            bytes -= self.entries.remove(key).map_or(0, |entry| key.len() + entry.value.len());
        }
        oldest.truncate(past);
        let (mut often, rarely): (Vec<_>, Vec<_>) = oldest.into_iter().partition(|(_, days, _)| *days >= OFTEN);
        often.sort_by_key(|(_, days, _)| *days);
        often.truncate(often.len().saturating_sub(self.most));
        for (_, _, key) in rarely.iter().chain(&often) {
            self.entries.remove(key);
        }
    }

    /// Writes what changed since the last time, all at once rather than after every song: the newest of it, when there's more than a
    /// shelf keeps.
    pub(crate) fn save(&mut self) {
        if !self.changed {
            return;
        }
        self.changed = false;
        let mut kept: Vec<(&String, &Entry)> = self.entries.iter().collect();
        kept.sort_unstable_by_key(|(_, entry)| Reverse(entry.used));
        // Each with a bracket or a comma before it, and the bracket after them all.
        let mut room = MOST_BYTES - 1;
        let newest = kept.into_iter().map(|(key, entry)| json!([key, entry.value, entry.days, entry.last_day, []]).to_string());
        let mut written: Vec<String> = newest
            .map_while(|entry| {
                room = room.checked_sub(entry.len() + 1)?;
                Some(entry)
            })
            .collect();
        written.reverse();
        self.shelf.write(&format!("[{}]", written.join(",")));
    }
}

#[cfg(test)]
pub(crate) mod tests {
    use super::*;
    use std::sync::{Mutex, PoisonError};

    /// A shelf that lasts as long as a test.
    #[derive(Default)]
    pub(crate) struct Paper(Mutex<Option<String>>);

    impl Paper {
        pub(crate) fn saying(text: &str) -> Arc<Self> {
            Arc::new(Self(Mutex::new(Some(text.to_string()))))
        }

        /// What's written on it, taken off.
        pub(crate) fn take(&self) -> Option<String> {
            self.0.lock().unwrap_or_else(PoisonError::into_inner).take()
        }
    }

    impl Shelf for Paper {
        fn read(&self) -> Option<String> {
            self.0.lock().unwrap_or_else(PoisonError::into_inner).clone()
        }

        fn write(&self, text: &str) {
            *self.0.lock().unwrap_or_else(PoisonError::into_inner) = Some(text.to_string());
        }
    }

    fn keys(answers: &Answers) -> Vec<&str> {
        let mut kept: Vec<(&u64, &str)> = answers.entries.iter().map(|(key, entry)| (&entry.used, key.as_str())).collect();
        kept.sort_unstable();
        kept.into_iter().map(|(_, key)| key).collect()
    }

    #[test]
    fn whats_used_last_stays_longest_and_across_restarts() {
        let paper = Arc::new(Paper::default());
        let mut answers = Answers::on(paper.clone(), 2, 1);
        answers.put("a", "1".to_string(), 1);
        answers.put("b", "2".to_string(), 1);
        // Used again, "a" counts as newer than "b", which goes to make room.
        assert_eq!(answers.get("a", 1), Some("1"));
        answers.put("c", "3".to_string(), 1);
        assert_eq!(keys(&answers), ["a", "c"]);
        assert_eq!(answers.entries(), [("a", "1"), ("c", "3")]);
        assert_eq!(answers.get("b", 1), None);
        answers.save();
        let mut restarted = Answers::on(paper, 2, 1);
        assert_eq!(keys(&restarted), ["a", "c"]);
        restarted.put("d", "4".to_string(), 1);
        assert_eq!(keys(&restarted), ["c", "d"]);
        assert_eq!(restarted.get("c", 1), Some("3"));
    }

    #[test]
    fn whats_used_on_three_days_stays_past_the_newest() {
        let paper = Arc::new(Paper::default());
        let mut answers = Answers::on(paper.clone(), 2, 0);
        let mut day = 20_000;
        // Found, then used again on each of some more days, so many times each day.
        let mut used = |answers: &mut Answers, key: &str, days: usize, times: usize| {
            answers.put(key, key.to_string(), day);
            for _ in 0..days {
                day += 1;
                for _ in 0..times {
                    assert_eq!(answers.get(key, day), Some(key));
                }
            }
            day
        };
        used(&mut answers, "often", 2, 1);
        // Twice a day isn't twice as often.
        let day = used(&mut answers, "twice", 1, 2);
        for key in ["new", "newer"] {
            answers.put(key, key.to_string(), day);
        }
        assert_eq!(keys(&answers), ["often", "new", "newer"]);
        // Found again, its days still count.
        for key in ["often", "newest", "newest 2"] {
            answers.put(key, key.to_string(), day);
        }
        assert_eq!(keys(&answers), ["often", "newest", "newest 2"]);
        // As many again as the newest are kept that way, the most used, and across restarts.
        used(&mut answers, "most", 4, 1);
        let day = used(&mut answers, "more", 3, 1);
        for key in ["a", "b"] {
            answers.put(key, key.to_string(), day);
        }
        answers.save();
        let mut restarted = Answers::on(paper, 2, day);
        restarted.put("c", "c".to_string(), day);
        // "often", used on fewer days than the other two, went to make room.
        assert_eq!(keys(&restarted), ["most", "more", "b", "c"]);
    }

    #[test]
    fn only_a_change_is_written() {
        let paper = Arc::new(Paper::default());
        let mut answers = Answers::on(paper.clone(), 2, 7);
        answers.save();
        assert_eq!(paper.take(), None);
        answers.put("song", "found".to_string(), 7);
        answers.save();
        assert_eq!(paper.take().as_deref(), Some(r#"[["song","found",1,7,[]]]"#));
        answers.discard("another");
        answers.save();
        assert_eq!(paper.take(), None);
        assert_eq!(answers.get("song", 8), Some("found"));
        answers.save();
        assert_eq!(paper.take().as_deref(), Some(r#"[["song","found",2,8,[]]]"#));
        answers.discard("song");
        answers.save();
        assert_eq!(paper.take().as_deref(), Some("[]"));
    }

    #[test]
    fn the_newest_are_written_when_a_shelf_has_no_room_for_all() {
        // 16 more with its key, its days, their marks and the comma before it.
        let quarter = MOST_BYTES / 4 - 16;
        for (last, all, newest) in
            [(quarter - 1, MOST_BYTES, &["b", "c", "d", "e"][..]), (quarter, MOST_BYTES / 4 * 3 + 1, &["c", "d", "e"])]
        {
            let paper = Arc::new(Paper::default());
            let mut answers = Answers::on(paper.clone(), 9, 7);
            for (key, length) in [("a", 1), ("b", quarter), ("c", quarter), ("d", quarter), ("e", last)] {
                answers.put(key, "x".repeat(length), 7);
            }
            answers.save();
            let written = paper.take().unwrap_or_default();
            assert_eq!(written.len(), all);
            let restarted = Answers::on(Paper::saying(&written), 9, 7);
            assert_eq!(keys(&restarted), newest);
            // Until the app closes, the rest is still there.
            assert_eq!(answers.get("a", 7), Some("x"));
        }
    }

    #[test]
    fn a_few_that_take_too_much_go_too() {
        let mut answers = Answers::on(Arc::new(Paper::default()), 9, 7);
        // Each with its key's byte.
        let half = "x".repeat(MOST_BYTES / 2 - 1);
        for key in ["a", "b"] {
            answers.put(key, half.clone(), 7);
        }
        assert_eq!(keys(&answers), ["a", "b"]);
        assert!(answers.get("a", 7).is_some());
        answers.put("", "x".to_string(), 7);
        assert_eq!(keys(&answers), ["a", ""]);
        answers.put("c", "x".repeat(MOST_BYTES - 2), 7);
        assert_eq!(keys(&answers), ["", "c"]);
        // One that's too much alone isn't kept.
        answers.put("d", "x".repeat(MOST_BYTES), 7);
        assert_eq!(keys(&answers), [""; 0]);
    }

    #[test]
    fn an_old_file_reads_and_a_broken_one_starts_over() {
        let mut old = Answers::on(Paper::saying(r#"[["song","found"],["no value"],7,["days","kept",3,5,["album"]]]"#), 2, 9);
        assert_eq!(old.get("song", 9), Some("found"));
        assert_eq!(old.entries["song"].days, 1);
        assert_eq!((old.entries["days"].days, old.entries["days"].last_day), (3, 5));
        assert_eq!(keys(&old), ["days", "song"]);
        let mut most = Answers::on(Paper::saying(r#"[["song","found",18446744073709551615,5]]"#), 2, 9);
        assert_eq!(most.get("song", 9), Some("found"));
        assert_eq!(most.entries["song"].days, u64::MAX);
        for broken in ["not json", r#"{"song":"found"}"#] {
            assert_eq!(Answers::on(Paper::saying(broken), 2, 9).get("song", 9), None);
        }
    }
}
