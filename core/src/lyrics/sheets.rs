//! How two sheets of the same words are timed next to each other.

use super::borrowed::sound;
use super::timed::usable;
use super::{Found, Line, Word};

/// Lines two sheets must have alike to tell how differently they're timed, and how far a gap between them jumps to count.
const MIN_SAME_LINES: usize = 6;
const JUMP_MS: i64 = 1_500;
/// How quick a line's words are, at most, to be said in a hurry; the fastest rap on the songs tried is 165 ms a word.
const RUSHED_MS_A_WORD: i64 = 200;

/// Two sheets with more lines than this, one's times the other's, aren't compared: it takes too much memory, and no song has them.
const MAX_CELLS: usize = 4_000_000;

/// The places of the lines of two sheets with the same words, in order, paired: as many as can be.
fn same_lines(one: &[Line], other: &[Line]) -> Vec<(usize, usize)> {
    if one.len().saturating_mul(other.len()) > MAX_CELLS {
        return Vec::new();
    }
    let sounds = |lines: &[Line]| lines.iter().map(|line| sound(&line.text)).collect::<Vec<String>>();
    let (ours, theirs) = (sounds(one), sounds(other));
    // Words in other letters sound like nothing here, and nothing is the same as nothing.
    let is_same = |at: usize, there: usize| !ours[at].is_empty() && ours[at] == theirs[there];
    let mut most = vec![vec![0_usize; theirs.len() + 1]; ours.len() + 1];
    for at in (0..ours.len()).rev() {
        for there in (0..theirs.len()).rev() {
            most[at][there] = if is_same(at, there) { most[at + 1][there + 1] + 1 } else { most[at + 1][there].max(most[at][there + 1]) };
        }
    }
    let mut pairs = Vec::new();
    let (mut at, mut there) = (0, 0);
    while at < ours.len() && there < theirs.len() {
        if is_same(at, there) {
            pairs.push((at, there));
            at += 1;
            there += 1;
        } else if most[at + 1][there] == most[at][there] {
            // As many pair up without this line.
            at += 1;
        } else {
            there += 1;
        }
    }
    pairs
}

/// Whether two sheets are timed so unlike each other, the same words lined up line by line, that no take of the song is sung both
/// ways: the gap between them jumps more often than not. Another take moves them all alike, or in a step or two where it's cut.
/// NetEase has "Every Little Thing She Does Is Magic" timed for a recording as long as The Police's video, a few seconds off here,
/// hardly there, while LRCLIB's, for the album, are on time.
pub(super) fn are_timed_apart(one: &Found, other: &Found) -> bool {
    let pairs = same_lines(&one.lines, &other.lines);
    let gaps: Vec<i64> = pairs.iter().map(|(at, there)| other.lines[*there].ms - one.lines[*at].ms).collect();
    let jumps = gaps.windows(2).filter(|pair| pair[1].abs_diff(pair[0]) > JUMP_MS.unsigned_abs()).count();
    gaps.len() >= MIN_SAME_LINES && jumps * 2 > gaps.len() - 1
}

/// The lines of `word`, timed word by word, with those that go by faster than anyone sings them put back where `other`, the same
/// words timed another way, has them, as far from its other lines. Whoever timed them word by word fell behind and hurried to catch
/// up, as NetEase's Expresso Love opens, 5 s late; a quick line that's no later there than the rest was only sung quickly. Its words
/// spread out up to the next line.
pub(super) fn with_rushed_timed_as(word: Found, other: &Found) -> Found {
    let same = same_lines(&word.lines, &other.lines);
    if same.len() < MIN_SAME_LINES || are_timed_apart(&word, other) {
        return word;
    }
    let mut gaps: Vec<i64> = same.iter().map(|(at, there)| other.lines[*there].ms - word.lines[*at].ms).collect();
    gaps.sort_unstable();
    let gap = gaps[gaps.len() / 2];
    let mut back = vec![None; word.lines.len()];
    for (at, there) in same {
        let (line, theirs) = (&word.lines[at], other.lines[there].ms - gap);
        if is_rushed(line) && line.ms - theirs > JUMP_MS {
            back[at] = Some(theirs);
        }
    }
    let next = |at: usize| Some(back.get(at + 1)?.unwrap_or(word.lines[at + 1].ms));
    let put_back = |(at, line): (usize, &Line)| {
        let Some((start, end)) = back[at].zip(line.end_ms) else { return line.clone() };
        let until = next(at).map_or(end, |next| end.min(next));
        let spread = |ms: i64| start + (ms - line.ms) * (until - start) / (end - line.ms).max(1);
        let words = line.words.iter().map(|word| Word { ms: spread(word.ms), text: word.text.clone() }).collect();
        Line { ms: start, end_ms: Some(until), words, text: line.text.clone() }
    };
    let lines: Vec<Line> = word.lines.iter().enumerate().map(put_back).collect();
    // Put back past the line before, the sheets aren't telling the same story.
    if !usable(&lines, None) {
        return word;
    }
    Found { times_borrowed: lines != word.lines, lines, ..word }
}

/// Whether a line goes by faster than anyone sings it, by the words it's timed with.
fn is_rushed(line: &Line) -> bool {
    let words = i64::try_from(line.words.len()).unwrap_or(i64::MAX);
    line.end_ms.is_some_and(|end| words > 0 && end - line.ms < RUSHED_MS_A_WORD * words)
}

#[cfg(test)]
mod tests {
    use super::*;

    const WORDS: [&str; 7] = ["one here", "two here", "three here", "four here", "five here", "six here", "seven here"];

    fn sheet(times: [i64; 7]) -> Found {
        Found { lines: times.iter().zip(WORDS).map(|(ms, text)| Line::new(*ms, text)).collect(), ..Found::default() }
    }

    /// `times`, each with the time its two words take.
    fn by_word(times: [(i64, i64); 7]) -> Found {
        let line = |((ms, length), text): (&(i64, i64), &str)| Line {
            words: text.split(' ').zip([0, length / 2]).map(|(word, on)| Word { ms: ms + on, text: word.to_string() }).collect(),
            end_ms: Some(ms + length),
            ..Line::new(*ms, text)
        };
        Found { lines: times.iter().zip(WORDS).map(line).collect(), ..Found::default() }
    }

    const EVEN: [(i64, i64); 7] =
        [(10_000, 2_000), (20_000, 2_000), (30_000, 2_000), (40_000, 2_000), (50_000, 2_000), (60_000, 2_000), (70_000, 2_000)];

    #[test]
    fn two_sheets_are_apart_when_the_gap_between_them_keeps_jumping() {
        let even = sheet([10_000, 20_000, 30_000, 40_000, 50_000, 60_000, 70_000]);
        // All as late, or later from some line on.
        assert!(!are_timed_apart(&even, &sheet([15_000, 25_000, 35_000, 45_000, 55_000, 65_000, 75_000])));
        assert!(!are_timed_apart(&even, &sheet([10_000, 20_000, 30_000, 45_000, 55_000, 65_000, 75_000])));
        // Three jumps in six are half of them, and four are more. 1.5 s is no jump yet.
        assert!(!are_timed_apart(&even, &sheet([10_000, 22_000, 30_000, 42_000, 52_000, 62_000, 72_000])));
        assert!(are_timed_apart(&even, &sheet([10_000, 22_000, 30_000, 42_000, 50_000, 60_000, 70_000])));
        assert!(!are_timed_apart(&even, &sheet([10_000, 21_500, 30_000, 41_500, 50_000, 61_500, 70_000])));
        // Three jumps in five are more than half.
        let mut six = sheet([10_000, 22_000, 30_000, 42_000, 52_000, 62_000, 72_000]);
        six.lines.truncate(6);
        assert!(are_timed_apart(&even, &six));
        // Six lines alike tell, and five don't.
        let alike = |count: usize| {
            let mut other = sheet([10_000, 22_000, 30_000, 42_000, 50_000, 62_000, 70_000]);
            other.lines.truncate(count);
            other
        };
        assert!(are_timed_apart(&even, &alike(6)));
        assert!(!are_timed_apart(&even, &alike(5)));
    }

    #[test]
    fn a_hurried_line_goes_back_to_where_another_sheet_has_it() {
        let other = sheet([12_000, 22_000, 32_000, 42_000, 52_000, 62_000, 72_000]);
        let mut late = EVEN;
        late[2] = (35_000, 300);
        let put_back = with_rushed_timed_as(by_word(late), &other);
        assert!(put_back.times_borrowed);
        let words = |ms: [i64; 2]| ["three", "here"].iter().zip(ms).map(|(word, ms)| Word { ms, text: (*word).to_string() }).collect();
        // It lasts until it did, its words as far into it as they were.
        let expected = Line { words: words([30_000, 32_650]), end_ms: Some(35_300), ..Line::new(30_000, "three here") };
        assert_eq!(put_back.lines[2], expected);
        assert_eq!(put_back.lines[3], by_word(late).lines[3]);
        // Not a line as quick that's on time, one slow enough, or one with no words of its own or no end.
        let kept = |change: &dyn Fn(&mut Found)| {
            let mut word = by_word(late);
            change(&mut word);
            assert_eq!(with_rushed_timed_as(word.clone(), &other), word);
        };
        kept(&|word| word.lines[2].ms = 31_500);
        kept(&|word| word.lines[2].end_ms = Some(35_400));
        kept(&|word| word.lines[2].words.clear());
        kept(&|word| word.lines[2].end_ms = None);
        // Nor any line of two sheets timed apart, or that put back would come before the one before it.
        let apart = sheet([12_000, 29_000, 32_000, 49_000, 52_000, 69_000, 72_000]);
        assert_eq!(with_rushed_timed_as(by_word(late), &apart), by_word(late));
        late[1] = (31_000, 2_000);
        assert_eq!(with_rushed_timed_as(by_word(late), &other), by_word(late));
        let mut short = other.clone();
        short.lines.truncate(5);
        assert_eq!(with_rushed_timed_as(by_word(late), &short), by_word(late));
    }

    #[test]
    fn a_line_put_back_ends_by_the_next() {
        let other = sheet([12_000, 22_000, 32_000, 33_000, 52_000, 62_000, 72_000]);
        let mut late = EVEN;
        (late[2], late[3]) = ((35_000, 300), (36_000, 390));
        let lines = with_rushed_timed_as(by_word(late), &other).lines;
        // The next one was put back too.
        assert_eq!((lines[2].ms, lines[2].end_ms, lines[3].ms, lines[3].end_ms), (30_000, Some(31_000), 31_000, Some(36_390)));
    }

    #[test]
    fn as_many_lines_pair_up_as_can() {
        /// How many lines can pair, by trying every way.
        fn most(one: &[u8], other: &[u8]) -> usize {
            let (Some((first, rest)), Some((theirs, others))) = (one.split_first(), other.split_first()) else { return 0 };
            most(rest, other).max(most(one, others)).max(usize::from(first == theirs) * (1 + most(rest, others)))
        }
        let lines = |sheet: &[u8]| sheet.iter().map(|line| Line::new(0, WORDS[usize::from(*line)])).collect::<Vec<Line>>();
        // Every sheet of up to four lines out of three.
        let sheets: Vec<Vec<u8>> = (0..5)
            .flat_map(|length| (0..3_u8.pow(length)).map(move |at| (0..length).map(|place| at / 3_u8.pow(place) % 3).collect()))
            .collect();
        for (one, other) in sheets.iter().flat_map(|one| sheets.iter().map(move |other| (one, other))) {
            let pairs = same_lines(&lines(one), &lines(other));
            assert_eq!(pairs.len(), most(one, other), "{one:?} {other:?}");
            assert!(pairs.iter().all(|(at, there)| one[*at] == other[*there]));
            assert!(pairs.windows(2).all(|pair| pair[0].0 < pair[1].0 && pair[0].1 < pair[1].1));
        }
        // Between two ways as good, the later line of the first sheet waits.
        assert_eq!(same_lines(&lines(&[0, 1]), &lines(&[1, 0])), [(1, 0)]);
    }

    #[test]
    fn sheets_longer_than_any_songs_arent_compared() {
        let sheet = |lines: usize| vec![Line::new(0, "one here"); lines];
        assert_eq!(same_lines(&sheet(2_000), &sheet(2_000)).len(), 2_000);
        assert_eq!(same_lines(&sheet(2_000), &sheet(2_001)), []);
        assert_eq!(same_lines(&sheet(1_000_000), &sheet(1_000_000)), []);
    }

    #[test]
    fn a_line_with_no_words_of_its_own_is_never_rushed() {
        // A place may end a line before it starts.
        assert!(!is_rushed(&Line { end_ms: Some(900), ..Line::new(1_000, "one here") }));
    }
}
