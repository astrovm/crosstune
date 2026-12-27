//! Which line and word of timed words a song is at, and words timed for another take put right by hand: a line tapped as it's
//! heard sets where it really is. Between two such lines the others stretch to fit, and past the last one they move along with it.

use super::{Line, SAME_LENGTH_MS, Word};

/// The longest that what follows a song sleeps.
const LONGEST_WAIT_MS: u64 = 3_600_000;

#[cfg(test)]
mod tests;

/// The line being sung at `position_ms`, or none before the first. A line with an end goes dark there when the one after it has
/// no time, as what's sung next isn't known. Any other stays lit till the next, and the last through the outro.
#[must_use]
pub fn line_at(lines: &[Line], position_ms: i64) -> Option<usize> {
    let at = lines.iter().rposition(|line| line.ms <= position_ms)?;
    lit_till(lines, at).is_none_or(|end| position_ms <= end).then_some(at)
}

/// How many of a line's words have been sung by `position_ms`.
#[must_use]
pub fn words_sung_by(words: &[Word], position_ms: i64) -> usize {
    words.iter().filter(|word| word.ms <= position_ms).count()
}

/// Where in the song the line lit by [`line_at`] changes: as each timed line starts, and just past the end of one that goes dark.
/// With when each word is sung, it's all that a screen that follows the song has to wake for.
#[must_use]
pub fn changes(lines: &[Line]) -> Vec<i64> {
    let starts = lines.iter().map(|line| line.is_timed().then_some(line.ms));
    let ends = (0..lines.len()).map(|at| lit_till(lines, at).map(|end| end.saturating_add(1)));
    starts.zip(ends).flat_map(|(start, end)| [start, end]).flatten().collect()
}

/// The next of `times` after `position_ms`, when the line or word lit changes; none after the last.
#[must_use]
pub fn next_after(times: &[i64], position_ms: i64) -> Option<i64> {
    times.iter().copied().filter(|time| *time > position_ms).min()
}

fn lit_till(lines: &[Line], at: usize) -> Option<i64> {
    lines[at].end_ms.filter(|_| lines.get(at + 1).is_some_and(|next| !next.is_timed()))
}

/// Where in a song it is: `position_ms` at `at_ms` on the app's clock, moving on at `speed` while `playing`.
#[derive(Clone, Copy, Debug, PartialEq)]
pub struct Clock {
    pub position_ms: i64,
    pub at_ms: i64,
    pub speed: f64,
    pub playing: bool,
}

impl Clock {
    #[must_use]
    pub fn position_at(&self, now_ms: i64) -> i64 {
        let gone = if self.playing { now_ms.saturating_sub(self.at_ms) as f64 * self.speed } else { 0.0 };
        self.position_ms.saturating_add(gone as i64)
    }

    /// How long from `now_ms` until the song is at the next of `times`, or none when nothing changes again, or the song isn't
    /// moving on. What follows the song sleeps till then, rather than look at every frame, but for an hour at most: a player can say
    /// it goes so slowly that no clock counts that far.
    #[must_use]
    pub fn until_next(&self, now_ms: i64, times: &[i64]) -> Option<u64> {
        if !self.playing || self.speed <= 0.0 {
            return None;
        }
        let position = self.position_at(now_ms);
        let next = next_after(times, position)?;
        Some(((next.saturating_sub(position) as f64 / self.speed).ceil() as u64).clamp(1, LONGEST_WAIT_MS))
    }
}

/// A line put in time by hand: the words had it at `line_ms`, and it was heard at `song_ms`.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub struct Point {
    pub line_ms: i64,
    pub song_ms: i64,
}

/// How the recording playing goes on past the lines put in time.
#[derive(Clone, Copy, Debug, PartialEq)]
pub struct Playing {
    /// How much of the song plays per millisecond of the words, when the recording is known to play faster or slower than the
    /// one they're timed for, unless the points themselves tell how fast.
    pub pace: f64,
    /// The recording's length, when the points come from listening to it: they have no such limit when a person set them.
    pub length_ms: Option<u64>,
    /// The length of the take the words are timed for.
    pub take_ms: Option<u64>,
}

impl Default for Playing {
    fn default() -> Self {
        Self { pace: 1.0, length_ms: None, take_ms: None }
    }
}

/// How far apart the lines around one may be heard, and still agree.
const AGREE_MS: i64 = 1_500;
/// How far from where they agree a line may be heard before it's a slip.
const SLIP_MS: f64 = 2_500.0;
/// How far the lines put in time must drift apart to tell the song's pace, and how far off the words' it can be.
const PACE_DRIFT_MS: f64 = 1_000.0;
const MAX_PACE: f64 = 0.05;

/// `lines` where `points`, in order, say they are.
///
/// With the recording's length and that of the take the words are timed for: when the correction still leaves that take's end
/// past the recording's, the take has a stretch this recording doesn't, and lines timed past the end may be in it. They stay past
/// the end, where the pace alone puts them, rather than be brought into the recording. Points can still place them directly, or
/// between two of them. A take longer only by where its words start, as a longer intro, ends where the recording does once
/// corrected, so its last lines follow the correction.
#[must_use]
pub fn adjusted(lines: &[Line], points: &[Point], playing: &Playing) -> Vec<Line> {
    let Some(last) = points.last() else { return lines.to_vec() };
    let ms = |length: Option<u64>| length.and_then(|length| i64::try_from(length).ok());
    let end = ms(playing.length_ms)
        .filter(|end| ms(playing.take_ms).is_some_and(|take| time_of(take, points, playing.pace) > end + SAME_LENGTH_MS as i64));
    let adjust = |line: &Line| {
        if !line.is_timed() {
            return line.clone();
        }
        let moved = timed(line, |ms| time_of(ms, points, playing.pace));
        let paced = timed(line, |ms| (ms as f64 * playing.pace) as i64);
        let is_outside = end.is_some_and(|end| paced.ms >= end) && line.ms > last.line_ms;
        if is_outside && moved.ms < paced.ms { paced } else { moved }
    };
    lines.iter().map(adjust).collect()
}

fn timed(line: &Line, at: impl Fn(i64) -> i64) -> Line {
    let words = line.words.iter().map(|word| Word { ms: at(word.ms), text: word.text.clone() }).collect();
    Line { ms: at(line.ms), text: line.text.clone(), words, end_ms: line.end_ms.map(&at) }
}

/// Where in the song `line_ms` of the words is, by `points` in order, going on at `pace` past them.
#[must_use]
pub fn time_of(line_ms: i64, points: &[Point], pace: f64) -> i64 {
    let after = points.iter().position(|point| point.line_ms > line_ms).unwrap_or(points.len());
    let (before, next) = (points[..after].last(), points.get(after));
    match (before, next) {
        (Some(before), _) if before.line_ms == line_ms => before.song_ms,
        (Some(before), Some(next)) => {
            let part = i128::from(line_ms - before.line_ms) * i128::from(next.song_ms - before.song_ms)
                / i128::from(next.line_ms - before.line_ms);
            before.song_ms + part as i64
        }
        // Past either end, along the nearest; with no points at all, where the words say.
        (Some(nearest), None) => along(line_ms, points, nearest, pace, true),
        (None, Some(nearest)) => along(line_ms, points, nearest, pace, false),
        (None, None) => line_ms,
    }
}

/// Where `line_ms`, past the first or last of `points`, is: on from the `nearest` one at `pace`, or on the line all of them lie
/// along when they drift far enough from it to tell. Words timed for another take may be sung a little faster or slower all
/// through, so they drift on as much, and one line heard or tapped a little off shouldn't move all those past it.
fn along(line_ms: i64, points: &[Point], nearest: &Point, pace: f64, past_last: bool) -> i64 {
    let offset = nearest.song_ms + ((line_ms - nearest.line_ms) as f64 * pace) as i64;
    // One line alone sets no pace.
    let [first, .., last] = points else { return offset };
    let average = |of: fn(&Point) -> i64| points.iter().map(|point| of(point) as f64).sum::<f64>() / points.len() as f64;
    let (line_at, song_at) = (average(|point| point.line_ms), average(|point| point.song_ms));
    let sum = |of: fn(&Point) -> i64| points.iter().map(|point| (point.line_ms as f64 - line_at) * of(point) as f64).sum::<f64>();
    let fitted = sum(|point| point.song_ms) / sum(|point| point.line_ms);
    // Further off than a take is sung, it's lines timed out of place, not a pace to go on at; drifting less across them than two
    // lines heard or tapped can be off from each other, it's no other pace.
    let apart = (fitted - pace).abs();
    if apart > MAX_PACE || apart * ((last.line_ms - first.line_ms) as f64) < PACE_DRIFT_MS {
        return offset;
    }
    let fit = (song_at + (line_ms as f64 - line_at) * fitted) as i64;
    // Still after the last line put in time, or before the first, so the lines keep their order.
    if past_last { fit.max(nearest.song_ms) } else { fit.min(nearest.song_ms) }
}

/// `points` with `point` added. One for the same line goes, and so do those it contradicts: a line before it heard later, one
/// after it heard sooner, or either heard at the same time. This keeps time moving forward. A slip of the finger changes nothing,
/// rather than taking the lines it contradicts with it.
#[must_use]
pub fn with_point(points: &[Point], point: Point) -> Vec<Point> {
    let agrees = |one: &&Point| {
        one.line_ms < point.line_ms && one.song_ms < point.song_ms || one.line_ms > point.line_ms && one.song_ms > point.song_ms
    };
    let mut all: Vec<Point> = points.iter().filter(agrees).copied().chain([point]).collect();
    all.sort_by_key(|point| point.line_ms);
    let kept = without_slips(&all);
    if kept.contains(&point) { kept } else { points.to_vec() }
}

/// `points` less those that are off alone: a line heard far from where the lines either side of it agree it should be is a slip
/// of the finger, and would bend every line between them. The ends need the next two to agree.
#[must_use]
pub fn without_slips(points: &[Point]) -> Vec<Point> {
    if points.len() < 3 {
        return points.to_vec();
    }
    let shifts: Vec<i64> = points.iter().map(|point| point.song_ms - point.line_ms).collect();
    let last = points.len() - 1;
    let stays = |at: usize| {
        let around = match at {
            0 => [shifts[1], shifts[2]],
            _ if at == last => [shifts[at - 2], shifts[at - 1]],
            _ => [shifts[at - 1], shifts[at + 1]],
        };
        let agreed = (around[0] as f64 + around[1] as f64) / 2.0;
        around[0].abs_diff(around[1]) > AGREE_MS.unsigned_abs() || (shifts[at] as f64 - agreed).abs() <= SLIP_MS
    };
    points.iter().enumerate().filter(|(at, _)| stays(*at)).map(|(_, point)| *point).collect()
}

/// Which words these are, times and all, in a few characters, the same in every app: points kept for a song hold for these words
/// only, as others for it are timed their own way.
#[must_use]
pub fn fingerprint(lines: &[Line]) -> String {
    let sheet: Vec<String> = lines.iter().map(|line| format!("{} {}", line.ms, line.text)).collect();
    let hash = sheet.join("\n").encode_utf16().fold(0_i32, |hash, unit| hash.wrapping_mul(31).wrapping_add(i32::from(unit)));
    if hash < 0 { format!("-{:x}", hash.unsigned_abs()) } else { format!("{hash:x}") }
}
