//! The letters NetEase's word-by-word words lose, as í, ñ or ß, put back from its lyrics timed a line at a time.

use super::letter_case::MOST_LETTERS;
use super::netease::Written;
use super::{Line, Word};
use crate::pattern::{Pattern, pattern};
use crate::phone::{LATIN, NONSPACING_MARK};
use crate::text::{is_letter, length, nfc, trim, upper, without_marks};
use std::collections::{HashMap, HashSet};
use std::ops::Range;
use std::sync::LazyLock;

/// More accents in a row than Unicode bounds text a normalizer reads with: 30 (UAX #15, stream-safe text). Putting a longer run in
/// order takes time on its square, seconds for a crafted line, and no sung word has one.
pub(super) static TOO_MANY_MARKS: LazyLock<Pattern> = LazyLock::new(|| pattern(r"\p{M}{31}"));
/// A word as it's spelled: letters and their marks, with an apostrophe between letters, as in "it's".
static SPELLED: LazyLock<Pattern> = LazyLock::new(|| pattern(r"[\p{L}\p{M}]+(?:['’][\p{L}\p{M}]+)*+"));

/// A song usually has a few hundred words. With more than this in either copy, the timed words stay as they are.
const MAX_WORDS: usize = 2_048;
const MIN_PAIRED_WORDS: usize = 3;
/// The copies can be a little apart (233 ms at the median on report 190). Don't take a spelling from a distant repeat.
const WINDOW_MS: u64 = 1_000;
/// One more pair is worth more than all the time differences that can add up in a song, which has fewer pairs than words.
const PAIR_BONUS: u64 = MAX_WORDS as u64 * WINDOW_MS;

/// A letter word-by-word words can lose: a Latin one past plain ASCII, as í, ñ or ß.
fn is_lost(letter: char) -> bool {
    !letter.is_ascii() && is_letter(letter) && LATIN.contains(letter)
}

fn without_lost(word: &str) -> String {
    word.replace(is_lost, "")
}

struct Sung {
    ms: i64,
    words: Vec<String>,
}

/// NetEase's word-by-word lines with the letters it lost put back from `sheet`. Line pairs in song order can place a spelling.
/// Without a sure pair, only put back an accented spelling if the song never uses another possible spelling.
pub(super) fn with_letters_of(lines: Vec<Line>, sheet: &[Written]) -> Vec<Line> {
    let has_accents = |line: &Line| line.text.contains(|letter| is_lost(letter) || NONSPACING_MARK.contains(letter));
    if lines.iter().any(has_accents) {
        return lines;
    }
    let places: Vec<Vec<Range<usize>>> = lines.iter().map(|line| SPELLED.all_in(&line.text)).collect();
    let written: Vec<Vec<String>> = sheet
        .iter()
        .map(|line| {
            let text = nfc(&line.text);
            SPELLED.all_in(&text).into_iter().map(|place| text[place].to_lowercase()).collect()
        })
        .collect();
    if places.iter().map(Vec::len).sum::<usize>() > MAX_WORDS || written.iter().map(Vec::len).sum::<usize>() > MAX_WORDS {
        return lines;
    }
    let spellings = Spellings::of(sheet, written);
    if spellings.accented.is_empty() {
        return lines;
    }
    let timed: Vec<Sung> = lines
        .iter()
        .zip(&places)
        .map(|(line, places)| Sung { ms: line.ms, words: places.iter().map(|place| line.text[place.clone()].to_lowercase()).collect() })
        .collect();
    let pairs = spellings.pairs(&timed);
    let repaired = lines.into_iter().zip(places).zip(&timed).enumerate().map(|(index, ((line, places), sung))| {
        let repairs = places.into_iter().zip(&sung.words).enumerate().filter_map(|(at, (place, word))| {
            let paired = pairs.get(&index).and_then(|pair| pair.spelling_at(at));
            let accented = in_case_of(spellings.accent_at(word, paired)?, &line.text[place.clone()]);
            Some((place, accented))
        });
        let repairs: HashMap<Range<usize>, String> = repairs.collect();
        respelled(line, &repairs)
    });
    repaired.collect()
}

/// `word`, in lower case, written in the case `written` is: letter by letter when only accents were taken off ("iPhone" for
/// "iPhöne"), or else all in capitals, with a capital first, or in none.
fn in_case_of(word: &str, written: &str) -> String {
    let cased = |letter: char, is_capital: bool| if is_capital { upper(letter) } else { letter };
    if word.chars().count() == written.chars().count() {
        word.chars().zip(written.chars()).map(|(letter, was)| cased(letter, was.is_uppercase())).collect()
    } else if written.chars().nth(1).is_some() && !written.contains(char::is_lowercase) {
        word.to_uppercase()
    } else {
        let is_capital = written.starts_with(char::is_uppercase);
        word.chars().enumerate().map(|(at, letter)| cased(letter, at == 0 && is_capital)).collect()
    }
}

/// A repair must cover the whole word in a single timed piece. It can't tell which syllable lost a letter.
fn respelled(line: Line, repairs: &HashMap<Range<usize>, String>) -> Line {
    if repairs.is_empty() {
        return line;
    }
    let mut start = 0;
    let words = line.words.into_iter().map(|word| {
        let mut text = String::with_capacity(word.text.len());
        let mut from = 0;
        for place in SPELLED.all_in(&word.text) {
            text.push_str(&word.text[from..place.start]);
            let spelling = repairs.get(&(start + place.start..start + place.end)).map_or(&word.text[place.clone()], String::as_str);
            text.push_str(spelling);
            from = place.end;
        }
        text.push_str(&word.text[from..]);
        start += word.text.len();
        Word { ms: word.ms, text }
    });
    let line = Line { words: words.collect(), ..line };
    Line { text: trim(&line.sung_words()).to_string(), ..line }
}

/// A line in the other copy, with at most one word skipped or different.
struct Pair<'s> {
    line: &'s [String],
    gap: usize,
    /// Which copy has the word the other skips, if either does.
    extra: Extra,
}

#[derive(Clone, Copy, PartialEq, Eq)]
enum Extra {
    InSheet,
    InTimed,
    None,
}

impl Pair<'_> {
    fn spelling_at(&self, at: usize) -> Option<&str> {
        let place = match self.extra {
            _ if at < self.gap => at,
            Extra::InSheet => at + 1,
            _ if at == self.gap => return None,
            Extra::InTimed => at - 1,
            Extra::None => at,
        };
        self.line.get(place).map(String::as_str)
    }
}

/// Where the longer line has an extra word, only if it could not also be the word just before it.
fn one_extra_word(shorter: usize, shares: impl Fn(usize, usize) -> bool) -> Option<usize> {
    let gap = (0..shorter).find(|&at| !shares(at, at)).unwrap_or(shorter);
    let goes_on = (gap..shorter).all(|at| shares(at, at + 1));
    let is_sure = gap.checked_sub(1).is_none_or(|before| !shares(before, gap));
    (goes_on && is_sure).then_some(gap)
}

struct Spellings {
    /// The sheet's lines long enough to pair.
    sheet: Vec<Sung>,
    /// Each of its words, and the ways it can be written: as it is, with the accented letters left out, or with only their plain
    /// forms left. One longer than any word is only as it is, as it could stand for a word many times over.
    forms: HashMap<String, HashSet<String>>,
    /// The accented words, by each other way they can be written.
    accented: HashMap<String, Vec<String>>,
}

impl Spellings {
    fn of(sheet: &[Written], written: Vec<Vec<String>>) -> Self {
        let mut forms: HashMap<String, HashSet<String>> = HashMap::new();
        let mut accented: HashMap<String, Vec<String>> = HashMap::new();
        for word in written.iter().flatten() {
            if forms.contains_key(word) {
                continue;
            }
            let mut ways = HashSet::from([word.clone()]);
            if word.contains(is_lost) && length(word) <= MOST_LETTERS {
                ways.extend([without_lost(word), without_lost(&without_marks(word, &NONSPACING_MARK))]);
            }
            for way in ways.iter().filter(|way| *way != word) {
                accented.entry(way.clone()).or_default().push(word.clone());
            }
            forms.insert(word.clone(), ways);
        }
        let lines = sheet.iter().zip(written).filter(|(_, words)| words.len() >= MIN_PAIRED_WORDS);
        let sheet = lines.filter_map(|(line, words)| Some(Sung { ms: line.ms?, words })).collect();
        Self { sheet, forms, accented }
    }

    /// Pair as many compatible lines as possible, then keep their total time difference as small as possible.
    fn pairs(&self, timed: &[Sung]) -> HashMap<usize, Pair<'_>> {
        let sung: Vec<(usize, &Sung)> = timed.iter().enumerate().filter(|(_, line)| line.words.len() >= MIN_PAIRED_WORDS).collect();
        let scores: Vec<Vec<u64>> = sung.iter().map(|(_, line)| self.sheet.iter().map(|other| self.score(line, other)).collect()).collect();
        let paired = sung.iter().zip(aligned(&scores, self.sheet.len()));
        paired.filter_map(|((index, line), partner)| Some((*index, self.pair(&line.words, &self.sheet[partner?].words)?))).collect()
    }

    fn score(&self, timed: &Sung, sheet: &Sung) -> u64 {
        let apart = timed.ms.abs_diff(sheet.ms);
        if apart > WINDOW_MS || self.pair(&timed.words, &sheet.words).is_none() { 0 } else { PAIR_BONUS - apart }
    }

    fn pair<'s>(&self, timed: &[String], line: &'s [String]) -> Option<Pair<'s>> {
        let shares = |timed_at: usize, at: usize| self.forms.get(&line[at]).is_some_and(|ways| ways.contains(&timed[timed_at]));
        let (gap, extra) = match (timed.len(), line.len()) {
            (one, other) if one == other => {
                let gap = (0..one).find(|&at| !shares(at, at)).unwrap_or(one);
                let is_same = gap == one || one > MIN_PAIRED_WORDS && (gap + 1..one).all(|at| shares(at, at));
                (is_same.then_some(gap)?, Extra::None)
            }
            (one, other) if one + 1 == other => (one_extra_word(one, shares)?, Extra::InSheet),
            (one, other) if one == other + 1 => (one_extra_word(other, |shorter, longer| shares(longer, shorter))?, Extra::InTimed),
            _ => return None,
        };
        Some(Pair { line, gap, extra })
    }

    /// The accented word a plain one stands for: the paired line's, or the only one it can be, in a song that never has it plain.
    fn accent_at<'s>(&'s self, plain: &str, paired: Option<&'s str>) -> Option<&'s str> {
        let candidates = self.accented.get(plain)?;
        match (paired, candidates.as_slice()) {
            (Some(paired), _) => candidates.iter().any(|word| word == paired).then_some(paired),
            (None, [only]) if !self.forms.contains_key(plain) => Some(only),
            _ => None,
        }
    }
}

/// Which column each row pairs with in every best way to pair rows and columns in order, each at most once: none for one a best
/// way can skip or pair with another. A zero score is no pair, as skipping its row does as well.
fn aligned(scores: &[Vec<u64>], width: usize) -> Vec<Option<usize>> {
    // The best scores for what comes before each row and column, either skipping a line or pairing them in order.
    let mut before = vec![vec![0; width + 1]];
    for row in scores {
        let above = &before[before.len() - 1];
        let mut through = vec![0];
        for (at, score) in row.iter().enumerate() {
            through.push(above[at + 1].max(through[at]).max(above[at] + score));
        }
        before.push(through);
    }
    let best = before[scores.len()][width];
    // The same scores from the end of the song. Only the next row is needed at each step.
    let mut after = vec![0; width + 1];
    let mut pairs = vec![None; scores.len()];
    for (index, row) in scores.iter().enumerate().rev() {
        let above = &before[index];
        let can_skip = above.iter().zip(&after).any(|(before, after)| before + after == best);
        let mut partners = (0..width).filter(|&at| above[at] + row[at] + after[at + 1] == best);
        pairs[index] = partners.next().filter(|_| !can_skip && partners.next().is_none());
        let mut through = vec![0; width + 1];
        for at in (0..width).rev() {
            through[at] = after[at].max(through[at + 1]).max(after[at + 1] + row[at]);
        }
        after = through;
    }
    pairs
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn a_song_of_too_many_words_stays_as_it_is() {
        let song = |first: &str, others: usize| format!("{first}{}", " la".repeat(others));
        let first = |timed: usize, written: usize| {
            let text = song("cancin", timed);
            let line = Line { words: vec![Word { ms: 1_000, text: text.clone() }], ..Line::new(1_000, &text) };
            let sheet = [Written { ms: Some(1_000), text: song("canción", written) }];
            with_letters_of(vec![line], &sheet)[0].text.split(' ').next().map(str::to_string)
        };
        assert_eq!(first(MAX_WORDS - 1, MAX_WORDS - 1).as_deref(), Some("canción"));
        assert_eq!(first(MAX_WORDS, 1).as_deref(), Some("cancin"));
        assert_eq!(first(1, MAX_WORDS).as_deref(), Some("cancin"));
    }

    /// One word that could stand for each of a song's would make them fill the memory.
    #[test]
    fn a_word_longer_than_any_is_put_in_no_words_place() {
        let mended = |accents: usize| {
            let line = Line { words: vec![Word { ms: 0, text: "a la la".to_string() }], ..Line::new(0, "a la la") };
            let sheet = [Written { ms: Some(0), text: format!("{}a", "é".repeat(accents)) }];
            with_letters_of(vec![line], &sheet)[0].text.chars().count()
        };
        assert_eq!((mended(MOST_LETTERS - 1), mended(MOST_LETTERS)), (MOST_LETTERS + 6, 7));
    }

    #[test]
    fn as_many_lines_pair_up_as_can_however_far_apart_they_are() {
        // As many lines as pair up in a song, each a second before its own in the sheet, and on time with the one before that.
        let count = MAX_WORDS / MIN_PAIRED_WORDS;
        let written = |at: usize| if at.is_multiple_of(2) { "papá dice ya" } else { "papà dice ya" };
        let starts = |at: usize| at as i64 * 1_000;
        let sheet: Vec<Written> = (0..count).map(|at| Written { ms: Some(starts(at + 1)), text: written(at).to_string() }).collect();
        let word = |at: usize| vec![Word { ms: starts(at), text: "papa dice ya".to_string() }];
        let lines = (0..count).map(|at| Line { words: word(at), ..Line::new(starts(at), "papa dice ya") }).collect();
        let mended: Vec<String> = with_letters_of(lines, &sheet).into_iter().map(|line| line.text).collect();
        assert_eq!(mended, (0..count).map(written).collect::<Vec<&str>>());
    }
}
