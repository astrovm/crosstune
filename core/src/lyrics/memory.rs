//! What songs' words were, kept as the Android app keeps them.

use super::recording::{has_same_instrumental_album, initials_of_file, length_in, name_key, recording_key};
use super::timed::fit_a_song;
use super::{Finder, Found, Line, Lyrics, NETEASE, SAME_LENGTH_MS, TIMED_BY, Timing, Word, YOUTUBE_MUSIC, as_kept};
use crate::Song;
use crate::json::{self, Json};
use crate::kept::Answers;
use crate::names::{band_name, could_match_part, lead_artist, says_instrumental, with_guests};
use serde_json::{Value, json};
use std::sync::PoisonError;

/// How words are looked for, so ones kept from before are looked up again: a fix that changes what a lookup finds must go past the
/// version of every kind of song it's for.
mod versions {
    /// The latest that applies to every song.
    pub(super) const BASE: u32 = 26;
    pub(super) const INSTRUMENTAL_ALBUM: u32 = 27;
    /// A file whose words may be under a song's initials.
    pub(super) const INITIALS: u32 = 28;
    /// A credit of many artists, whose words may be under the first of them.
    pub(super) const LEAD_ARTIST: u32 = 29;
    /// The first that checked the credits of requests naming many artists.
    pub(super) const GUEST_CHECK: std::ops::RangeInclusive<u32> = 20..=25;
    pub(super) const BEFORE_NETEASE_ARTIST_CHECK: u32 = 17;
    pub(super) const BEFORE_NETEASE_LETTERS: u32 = 18;
    pub(super) const BEFORE_NETEASE_LETTERS_ON_INSTRUMENTAL_ALBUMS: u32 = 19;
    /// Every one words are kept under that's still shown, offline.
    pub(super) const KEPT: std::ops::RangeInclusive<u32> = 15..=29;
}

/// What's kept for a song before it's looked for.
pub(super) enum Saved {
    /// Words good enough to show, and whether they're still to be timed better.
    Shown { words: Found, is_provisional: bool },
    /// The services are asked, and with none of them having words, these from before are still useful.
    Checked { in_a_miss: Option<Found> },
}

fn version_of(song: &Song) -> u32 {
    if lead_artist(&song.artist).is_some() {
        versions::LEAD_ARTIST
    } else if song.instrumental_album().is_some() {
        versions::INSTRUMENTAL_ALBUM
    } else if initials_of_file(song).is_some() {
        versions::INITIALS
    } else {
        versions::BASE
    }
}

pub(super) fn key(song: &Song, version: u32) -> String {
    format!("{version}\0{}", recording_key(song))
}

/// Words as kept: the plain words and each timed line, and whether they're still to be timed better.
fn written(found: &Found, is_provisional: bool) -> String {
    let line = |line: &Line| {
        let mut written = vec![json!(line.ms), json!(line.text)];
        if !line.words.is_empty() || line.end_ms.is_some() {
            written.push(line.words.iter().map(|word| json!([word.ms, word.text])).collect());
        }
        written.extend(line.end_ms.map(Value::from));
        Value::from(written)
    };
    let mut kept = json!({"words": found.words});
    for (name, is) in [("provisional", is_provisional), ("marked", found.marked_instrumental), ("borrowed", found.times_borrowed)] {
        if is {
            kept[name] = true.into();
        }
    }
    if let Some(length) = found.length_ms {
        kept["length"] = length.into();
    }
    if let Some(source) = &found.source {
        kept["source"] = source.as_str().into();
    }
    kept["lines"] = found.lines.iter().map(line).collect();
    kept.to_string()
}

fn read_line(kept: &Value) -> Option<Line> {
    let word = |word: &Value| Some(Word { ms: word[0].as_i64()?, text: word[1].as_str()?.to_string() });
    let words = kept[2].as_array().into_iter().flatten().map(word).collect::<Option<_>>()?;
    let end_ms = kept[3].as_i64().filter(|end| *end >= 0);
    Some(Line { ms: kept[0].as_i64()?, text: kept[1].as_str()?.to_string(), words, end_ms })
}

/// Words kept, and whether they're still to be timed better. "None", as earlier versions kept, isn't words, nor is a mark alone, "♪",
/// so they're asked again.
fn read(kept: &str) -> Option<(Found, bool)> {
    let kept = json::read(kept)?;
    let source = kept["source"].as_str().filter(|source| !source.is_empty()).map(str::to_string);
    let found = Found {
        words: kept["words"].as_str()?.to_string(),
        lines: kept["lines"].as_array()?.iter().map(read_line).collect::<Option<_>>()?,
        length_ms: kept.positive("length"),
        marked_instrumental: kept["marked"] == true,
        // Kept before that was said, those timed by LRCLIB say so in their source. Lines put back by another sheet's can't be told.
        times_borrowed: kept["borrowed"] == true || source.as_ref().is_some_and(|source| source.contains(TIMED_BY)),
        retry_timing: false,
        source,
    };
    fit_a_song(&found.words, &found.lines).then_some((found, kept["provisional"] == true))
}

/// The same for `song`, when they're still words, or a mark, once cleaned: a sheet of NetEase's can be nothing but credits.
fn read_for(kept: &str, song: &Song) -> Option<(Found, bool)> {
    read(kept).filter(|(found, _)| !found.is_from(NETEASE) || as_kept(found, song) != Lyrics::None)
}

impl Finder {
    pub(super) fn with_kept<T>(&self, does: impl FnOnce(&mut Answers) -> T) -> Option<T> {
        self.kept.as_ref().map(|kept| does(&mut kept.lock().unwrap_or_else(PoisonError::into_inner)))
    }

    pub(super) fn saved(&self, song: &Song) -> Saved {
        let today = self.today();
        self.with_kept(|kept| saved(song, |version| kept.get(&key(song, version), today).map(str::to_string)))
            .unwrap_or(Saved::Checked { in_a_miss: None })
    }

    /// Whether a look for this very recording's words would show those kept for it, and ask no one first.
    pub fn is_kept(&self, song: &Song) -> bool {
        matches!(self.saved(song), Saved::Shown { .. })
    }

    /// Keeps words found, and nothing else.
    pub(super) fn keep_for(&self, song: &Song, lyrics: &Lyrics, is_provisional: bool) {
        let today = self.today();
        self.with_kept(|kept| {
            if let Lyrics::Found(found) = lyrics {
                kept.put(&key(song, version_of(song)), written(found, is_provisional), today);
            }
            kept.save();
        });
    }

    /// Drops NetEase's words kept for the recording under every version still read; another site's stay.
    pub(super) fn discard_netease(&self, song: &Song) {
        let today = self.today();
        self.with_kept(|kept| {
            for key in versions::KEPT.map(|version| key(song, version)) {
                if kept.get(&key, today).and_then(read).is_some_and(|(found, _)| found.is_from(NETEASE)) {
                    kept.discard(&key);
                }
            }
        });
    }

    /// With nothing reachable, e.g. offline, the newest words kept for another recording of the song: a song kept offline, played from
    /// an app that names its recording otherwise, still has its words.
    pub(super) fn kept_under_name(&self, song: &Song) -> Option<Found> {
        self.with_kept(|kept| under_name(song, &kept.entries())).flatten()
    }
}

/// What's kept for a song, `kept` giving what's under each version.
fn saved(song: &Song, mut kept: impl FnMut(u32) -> Option<String>) -> Saved {
    let read = |kept: &str| read_for(kept, song);
    let mut at = |version: u32| kept(version).as_deref().and_then(read);
    let version = version_of(song);
    let shown = |(words, is_provisional)| Saved::Shown { words, is_provisional };
    if let Some(current) = at(version) {
        return shown(current);
    }
    // The service can be the only side that named a guest. The kept sheet has no artist to check, so the credit is looked up again.
    if versions::GUEST_CHECK.rev().any(|version| at(version).is_some()) {
        return Saved::Checked { in_a_miss: None };
    }
    let before_letters = if song.instrumental_album().is_none() {
        versions::BEFORE_NETEASE_LETTERS
    } else {
        versions::BEFORE_NETEASE_LETTERS_ON_INSTRUMENTAL_ALBUMS
    };
    let earlier = kept(before_letters).or_else(|| kept(versions::BEFORE_NETEASE_ARTIST_CHECK)).as_deref().and_then(read);
    // These can also hold a partial match or split band credit from another site. Short credits could never match part of a name.
    let is_unsure = || could_match_part(&with_guests(&song.artist, &song.title)) || band_name(&song.artist).is_some();
    if earlier.as_ref().is_some_and(|(words, _)| words.source.as_deref() != Some(YOUTUBE_MUSIC)) && is_unsure() {
        return Saved::Checked { in_a_miss: None };
    }
    // NetEase's are checked again: for its credits, and for letters it lost.
    let earlier = earlier.filter(|(words, _)| !words.is_from(NETEASE));
    if version != versions::INITIALS && version != versions::LEAD_ARTIST {
        return earlier.map_or(Saved::Checked { in_a_miss: None }, shown);
    }
    // Whether a sheet kept before this version is already good enough to skip its lookup.
    let is_enough = |words: &Found| {
        if version == versions::LEAD_ARTIST {
            words.timing() >= Timing::Well && words.is_timed_for(song.length_ms)
        } else {
            !words.lines.is_empty()
        }
    };
    let prior = kept(versions::BASE).as_deref().and_then(read);
    let in_a_miss = prior.as_ref().or(earlier.as_ref()).map(|(words, _)| words.clone());
    let enough = [prior, earlier].into_iter().flatten().find(|(words, _)| is_enough(words));
    enough.map_or(Saved::Checked { in_a_miss }, shown)
}

/// The words of the newest of `entries`, the longest unused first, kept for the song: the very recording's own come first, kept under
/// an older version or not, and then those of any as long, which another app may name otherwise: the ones that can follow the song
/// first, and of them the nearest to its length.
fn under_name(song: &Song, entries: &[(&str, &str)]) -> Option<Found> {
    let (name, recording) = (name_key(song), recording_key(song));
    let is_named = |of: &str| of.strip_prefix(name.as_str()).is_some_and(|rest| rest.is_empty() || rest.starts_with('\0'));
    let is_kept = |version: &str| versions::KEPT.clone().any(|kept| kept.to_string() == version);
    let kept: Vec<(&str, Found)> = entries
        .iter()
        .filter_map(|(key, words)| key.split_once('\0').filter(|(version, _)| is_kept(version)).map(|(_, of)| (of, *words)))
        .filter(|(of, _)| is_named(of) && has_same_instrumental_album(of, song))
        .filter_map(|(of, words)| Some((of, read_for(words, song)?.0)))
        .collect();
    let gap = |(of, words): &(&str, Found)| {
        let length = words.length_ms.or_else(|| length_in(of));
        length.zip(song.length_ms).map(|(one, other)| one.abs_diff(other)).filter(|gap| *gap <= SAME_LENGTH_MS)
    };
    // The newest of those as near.
    let can_follow = |words: &Found| !words.lines.is_empty() && words.is_timed_for(song.length_ms);
    let as_long = || kept.iter().rev().filter_map(|entry| Some(((!can_follow(&entry.1), gap(entry)?), entry)));
    let nearest = || as_long().min_by_key(|(order, _)| *order).map(|(_, entry)| entry);
    let its_own = kept.iter().rfind(|(of, _)| *of == recording);
    let (of, words) = its_own.or_else(nearest).or(kept.last())?.clone();
    // A different recording can lend its words. Its instrumental votes apply to that recording, unless both are on the one
    // instrumental album: then the mark is the album's, whatever each app says the length is.
    let is_its_own = of == recording;
    let is_marked = is_its_own || song.instrumental_album().is_some() || says_instrumental(&song.title, &song.artist);
    // Nor do its times, unless it's as long: where the words don't say how long theirs is, its app did, and with no telling
    // they're only read.
    let length_ms = words.length_ms.or_else(|| length_in(of).filter(|_| !is_its_own));
    let lines = if is_its_own || length_ms.zip(song.length_ms).is_some() { words.lines } else { Vec::new() };
    Some(Found { marked_instrumental: words.marked_instrumental && is_marked, length_ms, lines, ..words })
}
