//! Words timed from another copy of the same song. One place may have the words as written, timed badly or not at all, and
//! another the same song well timed, even in other letters, e.g. romaji. Both are read as sounds and lined up letter by letter;
//! each line takes its time from where the other copy's lines start, and a line inside one of them, two lines sung as one there,
//! from how far into it it starts.

use super::Line;
use crate::kana::is_han;
use crate::notes::written_words;
use crate::phone::NONSPACING_MARK;
use crate::text::without_marks;

#[cfg(test)]
mod tests;

/// A line of the other copy counts once this much of it lines up with the words, in fifths.
const GOOD_FIFTHS: usize = 3;
/// Lining up longer words than this would take too long and too much memory.
const MAX_CELLS: usize = 12_000_000;
/// How far apart, on the middle line, borrowed times and rough ones can be and still agree.
pub(super) const AGREE_MS: u64 = 8_000;
const MIN_PROOF_WORDS: usize = 12;
const PROOF_PERCENT: usize = 90;

/// `text` as the letters it's said with, without accents, spaces or punctuation.
pub(super) fn sound(text: &str) -> String {
    sounds_of(text, |_| false)
}

/// The same, with the characters no dictionary said as they are: the same words have the same ones.
pub(super) fn sound_or_signs(text: &str) -> String {
    sounds_of(text, is_han)
}

fn sounds_of(text: &str, keeps: impl Fn(char) -> bool) -> String {
    let letters = without_marks(text, &NONSPACING_MARK).to_lowercase();
    letters.chars().filter(|letter| matches!(letter, 'a'..='z' | '0'..='9') || keeps(*letter)).collect()
}

/// Lend times to whole lines that agree, never taking words from the other sheet.
pub(super) fn matching_lines(lines: &[&str], timed: &[Line]) -> Option<Vec<Line>> {
    let original: Vec<Vec<String>> = lines.iter().map(|line| written_words(line)).collect();
    let alternate: Vec<Vec<String>> = timed.iter().map(|line| written_words(&line.text)).collect();
    let (ours, theirs): (Vec<&String>, Vec<&String>) = (original.iter().flatten().collect(), alternate.iter().flatten().collect());
    if ours.len().min(theirs.len()) < MIN_PROOF_WORDS {
        return None;
    }
    // A changed word costs as much as two gaps, so the alignment favors the most words in common.
    let matches = lined_up(&theirs, &ours, -2)?;
    if matches.iter().flatten().count() * 100 < ours.len().max(theirs.len()) * PROOF_PERCENT {
        return None;
    }
    let cue_at: Vec<usize> = alternate.iter().enumerate().flat_map(|(cue, words)| vec![cue; words.len()]).collect();
    let starts = starts_of(original.iter().map(Vec::len));
    let sheet: Vec<Line> = lines
        .iter()
        .zip(starts.windows(2))
        .map(|(text, words)| {
            let cue = matching_cue(&matches[words[0]..words[1]], &cue_at, timed);
            let (ms, end_ms) = cue.unwrap_or((Line::UNMATCHED, None));
            Line { ms, text: (*text).to_string(), words: Vec::new(), end_ms }
        })
        .collect();
    (sheet.iter().filter(|line| line.is_timed()).count() >= 2).then_some(sheet)
}

/// When a line whose words line up with `matches` starts, and ends when that's known. Without word timings, only the beginning of
/// a cue can time a line. The rest may span several cues.
fn matching_cue(matches: &[Option<usize>], cue_at: &[usize], timed: &[Line]) -> Option<(i64, Option<i64>)> {
    let first = (*matches.first()?)?;
    if matches.iter().enumerate().any(|(at, matched)| *matched != Some(first + at)) {
        return None;
    }
    let cue = cue_at[first];
    if first.checked_sub(1).is_some_and(|before| cue_at[before] == cue) {
        return None;
    }
    let ms = timed[cue].ms;
    let last = cue_at[first + matches.len() - 1];
    Some((ms, timed.get(last + 1).map(|next| next.ms - 1).filter(|end| *end >= ms)))
}

/// Where each piece starts among all of them, put one after another, then where the last ends.
fn starts_of(lengths: impl Iterator<Item = usize>) -> Vec<usize> {
    let mut starts = vec![0];
    let mut at = 0;
    starts.extend(lengths.map(|length| {
        at += length;
        at
    }));
    starts
}

/// `lines`, said as `sounds`, timed as `other`, said as `other_sounds`, times them; none when the two don't hold the same words.
pub(super) fn retimed(lines: &[&str], sounds: &[String], other: &[Line], other_sounds: &[String]) -> Option<Vec<Line>> {
    let letters = |sounds: &[String]| sounds.iter().flat_map(|sound| sound.chars()).collect::<Vec<char>>();
    let starts = |sounds: &[String]| starts_of(sounds.iter().map(|sound| sound.chars().count()));
    let (starts, other_starts) = (starts(sounds), starts(other_sounds));
    let matched_at = lined_up(&letters(sounds), &letters(other_sounds), -1)?;
    // Matches advance through the words. Keep only the ones that also advance in time.
    let mut anchors: Vec<(usize, i64)> = Vec::new();
    let mut good = 0;
    for (line, place) in other.iter().zip(other_starts.windows(2)) {
        let mut matched = matched_at[place[0]..place[1]].iter().flatten();
        let Some(first) = matched.next() else { continue };
        if (matched.count() + 1) * 5 < (place[1] - place[0]) * GOOD_FIFTHS {
            continue;
        }
        good += 1;
        if anchors.last().is_none_or(|(_, ms)| line.ms > *ms) {
            anchors.push((*first, line.ms));
        }
    }
    let with_words = other.iter().filter(|line| !line.is_blank()).count();
    if good * 5 < with_words * GOOD_FIFTHS {
        return None;
    }
    let [first, .., last] = anchors[..] else { return None };
    let retimed = lines.iter().zip(starts).map(|(text, at)| Line::new(time_at(at, &anchors, first, last), text));
    Some(retimed.collect())
}

/// Whether `borrowed` times are within `within_ms` of `rough` ones on the middle line, as for the same take of the song.
pub(super) fn agrees(rough: &[Line], borrowed: &[Line], within_ms: u64) -> bool {
    if rough.len() != borrowed.len() || rough.is_empty() {
        return false;
    }
    let mut apart: Vec<u64> = rough.iter().zip(borrowed).map(|(one, other)| one.ms.abs_diff(other.ms)).collect();
    apart.sort_unstable();
    apart[apart.len() / 2] <= within_ms
}

/// The time at a letter, its own cue's, or between the `anchors` around it, or as far on from the nearest, the first or the last.
fn time_at(at: usize, anchors: &[(usize, i64)], (first_at, first_ms): (usize, i64), (last_at, last_ms): (usize, i64)) -> i64 {
    let after = anchors.partition_point(|(anchor, _)| *anchor <= at);
    let per_letter = (last_ms - first_ms) as f64 / (last_at - first_at) as f64;
    match (after.checked_sub(1).map(|before| anchors[before]), anchors.get(after)) {
        (None, _) => ((first_ms as f64 - (first_at - at) as f64 * per_letter) as i64).max(0),
        (Some((anchor, ms)), _) if anchor == at => ms,
        (Some(_), None) => (last_ms as f64 + (at - last_at) as f64 * per_letter) as i64,
        (Some((from_at, from_ms)), Some(&(to_at, to_ms))) => {
            let part = i128::from(to_ms - from_ms) * (at - from_at) as i128 / (to_at - from_at) as i128;
            from_ms + part as i64
        }
    }
}

#[derive(Clone, Copy, PartialEq, Eq)]
enum Step {
    Both,
    OneAlone,
    OtherAlone,
}

/// For each item of `other`, the item of `one` it lines up with when both are lined up as closely as they go; none for words too
/// long to line up.
fn lined_up<T: PartialEq>(one: &[T], other: &[T], mismatch: i32) -> Option<Vec<Option<usize>>> {
    let (n, m) = (one.len(), other.len());
    if n.saturating_mul(m) > MAX_CELLS {
        return None;
    }
    // How each cell was reached. Never more than the most cells, so each row's first score is one a number holds.
    let mut steps = vec![Step::Both; n * m];
    let mut previous: Vec<i32> = (0..=m as i32).map(|at| -at).collect();
    let mut current = vec![0; m + 1];
    for i in 0..n {
        current[0] = -(i as i32) - 1;
        for j in 0..m {
            let both = previous[j] + if one[i] == other[j] { 1 } else { mismatch };
            let (skips_one, skips_other) = (previous[j + 1] - 1, current[j] - 1);
            let (score, step) = if both >= skips_one && both >= skips_other {
                (both, Step::Both)
            } else if skips_one >= skips_other {
                (skips_one, Step::OneAlone)
            } else {
                (skips_other, Step::OtherAlone)
            };
            current[j + 1] = score;
            steps[i * m + j] = step;
        }
        std::mem::swap(&mut previous, &mut current);
    }
    let mut matched = vec![None; m];
    let (mut i, mut j) = (n, m);
    while i > 0 && j > 0 {
        match steps[(i - 1) * m + j - 1] {
            Step::Both => {
                matched[j - 1] = (one[i - 1] == other[j - 1]).then_some(i - 1);
                i -= 1;
                j -= 1;
            }
            Step::OneAlone => i -= 1,
            Step::OtherAlone => j -= 1,
        }
    }
    Some(matched)
}
