//! How a phone's text engine, ICU, reads letters. Android's patterns run on it, so the core reads them the same way on
//! every system, from the table that `scripts/regextable/regextable.py` measured on Android.

mod table;

use std::collections::HashMap;
use std::sync::LazyLock;

const HEX: u32 = 16;
const LAST_CODE: u32 = 0x10_ffff;

/// Code points, as sorted runs of a first and a last one.
#[derive(Clone, Debug, Default, PartialEq, Eq)]
pub(crate) struct Runs(Vec<(u32, u32)>);

fn hex(text: &str) -> Option<u32> {
    u32::from_str_radix(text, HEX).ok()
}

impl Runs {
    /// From runs in hex, as the table has them: "9-d,20" is U+0009 to U+000D, and U+0020.
    fn read(text: &str) -> Self {
        Self::of(text.split(',').filter_map(|run| {
            let (first, last) = run.split_once('-').unwrap_or((run, run));
            Some((hex(first)?, hex(last)?))
        }))
    }

    /// From runs in any order, which may touch or overlap.
    pub(crate) fn of(runs: impl IntoIterator<Item = (u32, u32)>) -> Self {
        let mut sorted: Vec<_> = runs.into_iter().collect();
        sorted.sort_unstable();
        let mut joined: Vec<(u32, u32)> = Vec::with_capacity(sorted.len());
        for (first, last) in sorted {
            match joined.last_mut() {
                Some(before) if first <= before.1.saturating_add(1) => before.1 = before.1.max(last),
                _ => joined.push((first, last)),
            }
        }
        Self(joined)
    }

    pub(crate) fn contains(&self, letter: char) -> bool {
        self.place_in_run(letter).is_some()
    }

    /// How far into its run `letter` is, if it's in one.
    pub(crate) fn place_in_run(&self, letter: char) -> Option<u32> {
        let code = u32::from(letter);
        let after = self.0.partition_point(|&(first, _)| first <= code);
        let &(first, last) = self.0.get(after.checked_sub(1)?)?;
        (last >= code).then(|| code - first)
    }

    pub(crate) fn runs(&self) -> impl Iterator<Item = (u32, u32)> {
        self.0.iter().copied()
    }

    /// The one code point these are, if it's one.
    pub(crate) fn single(&self) -> Option<u32> {
        match self.0.as_slice() {
            [(first, last)] if first == last => Some(*first),
            _ => None,
        }
    }

    pub(crate) fn is_empty(&self) -> bool {
        self.0.is_empty()
    }

    /// Every code point that isn't one of these.
    fn others(&self) -> Self {
        let mut from = 0;
        let mut others = Vec::with_capacity(self.0.len() + 1);
        for &(first, last) in &self.0 {
            if first > from {
                others.push((from, first - 1));
            }
            from = last + 1;
        }
        if from <= LAST_CODE {
            others.push((from, LAST_CODE));
        }
        Self(others)
    }

    /// These but the ones in `other`.
    pub(crate) fn without(&self, other: &Self) -> Self {
        let kept = other.others();
        Self::of(
            self.runs().flat_map(|(first, last)| {
                kept.runs().map(move |(from, to)| (first.max(from), last.min(to))).filter(|(from, to)| from <= to)
            }),
        )
    }

    /// These with each case of each, as ICU closes a class that ignores case.
    pub(crate) fn every_case(&self) -> Self {
        let cased = FOLDS.groups.values().filter(|group| group.iter().any(|&code| self.holds(code)));
        Self::of(self.runs().chain(cased.flatten().map(|&code| (code, code))))
    }

    fn holds(&self, code: u32) -> bool {
        char::from_u32(code).is_some_and(|letter| self.contains(letter))
    }
}

macro_rules! sets {
    ($($(#[$note:meta])* $name:ident = $table:ident;)*) => {
        $($(#[$note])* pub(crate) static $name: LazyLock<Runs> = LazyLock::new(|| Runs::read(table::$table));)*
    };
}

sets! {
    SPACE = SPACE;
    WORD = WORD;
    DIGIT = DIGIT;
    LETTER = LETTER;
    MARK = MARK;
    NUMBER = NUMBER;
    SPACE_SEPARATOR = SPACE_SEPARATOR;
    NONSPACING_MARK = NONSPACING_MARK;
    ENCLOSING_MARK = ENCLOSING_MARK;
    FORMAT = FORMAT;
    HAN = HAN;
    HANGUL = HANGUL;
    HIRAGANA = HIRAGANA;
    KATAKANA = KATAKANA;
    LATIN = LATIN;
    LINE_BREAK = LINE_BREAK;
    /// Where a `\b` reads a word's letters.
    WORD_EDGE = WORD_EDGE;
    NOT_WORD_EDGE = NOT_WORD_EDGE;
}

/// What a `\b` looks past: marks and format letters.
pub(crate) static LOOKED_PAST: LazyLock<Runs> = LazyLock::new(|| Runs(vec![(0, LAST_CODE)]).without(&WORD_EDGE).without(&NOT_WORD_EDGE));

/// How a pattern that ignores case reads letters: by ICU's case folds.
pub(crate) struct Folds {
    /// The letter each folds to by itself.
    simple: HashMap<u32, u32>,
    /// What each letter that folds to more than one folds to in a word, in order.
    full: Vec<(u32, Vec<u32>)>,
    /// The letters that fold to each by themselves, and itself.
    groups: HashMap<u32, Vec<u32>>,
}

pub(crate) static FOLDS: LazyLock<Folds> = LazyLock::new(|| {
    let pairs = |table: &'static str| table.split(',').filter_map(|fold| fold.split_once(':'));
    let simple: HashMap<u32, u32> = pairs(table::SIMPLE_FOLDS).filter_map(|(code, fold)| Some((hex(code)?, hex(fold)?))).collect();
    let mut full: Vec<(u32, Vec<u32>)> =
        pairs(table::FULL_FOLDS).filter_map(|(code, folds)| Some((hex(code)?, folds.split(' ').filter_map(hex).collect()))).collect();
    full.sort_unstable();
    let mut groups: HashMap<u32, Vec<u32>> = HashMap::new();
    for (&code, &fold) in &simple {
        groups.entry(fold).or_insert_with(|| vec![fold]).push(code);
    }
    Folds { simple, full, groups }
});

impl Folds {
    /// The letter `code` folds to by itself: "K" (the Kelvin sign) to "k".
    fn simple(&self, code: u32) -> u32 {
        self.simple.get(&code).copied().unwrap_or(code)
    }

    /// What `code` folds to in a word, which can be more than one letter: "ß" to "ss".
    pub(crate) fn in_a_word(&self, code: u32) -> Vec<u32> {
        match self.full.binary_search_by_key(&code, |fold| fold.0) {
            Ok(at) => self.full[at].1.clone(),
            Err(_) => vec![self.simple(code)],
        }
    }

    /// Each letter that folds by itself to what `code` does: "k", "K" and "K" for "k".
    pub(crate) fn same_case(&self, code: u32) -> Vec<u32> {
        self.groups.get(&self.simple(code)).cloned().unwrap_or_else(|| vec![code])
    }

    /// The letters in a word that fold to the start of `folds`, more than one of them, by how many: "ﬃ" for "ffi".
    pub(crate) fn longer_at(&self, folds: &[u32]) -> Vec<(usize, Vec<u32>)> {
        let mut found: Vec<(usize, Vec<u32>)> = Vec::new();
        for (code, fold) in self.full.iter().filter(|(_, fold)| folds.starts_with(fold)) {
            match found.iter_mut().find(|(length, _)| *length == fold.len()) {
                Some((_, codes)) => codes.push(*code),
                None => found.push((fold.len(), vec![*code])),
            }
        }
        found
    }
}

/// Whether a pattern that ignores case reads `letter`, in a word, as `folded`, which is folded already: "F" as "f", the
/// Kelvin sign as "k", but "ﬀ" as "ff" and so not as "f" alone.
pub(crate) fn reads_as(letter: char, folded: char) -> bool {
    let code = u32::from(letter);
    FOLDS.simple(code) == u32::from(folded)
}

#[cfg(test)]
mod tests {
    use super::*;

    /// So those that fold by themselves to a letter that's folded already are all of its cases.
    #[test]
    fn a_letter_that_folds_to_more_is_no_case_of_a_folded_one() {
        let folds_longer = |code: &u32| FOLDS.full.iter().any(|(longer, _)| longer == code);
        assert!(!FOLDS.full.iter().flat_map(|(_, folds)| folds).any(folds_longer));
        assert!(FOLDS.full.iter().filter_map(|(code, _)| FOLDS.simple.get(code)).all(folds_longer));
    }

    #[test]
    fn runs_join_and_leave_out() {
        let runs = Runs::of([(5, 9), (1, 2), (3, 3), (20, 20)]);
        assert_eq!(runs, Runs(vec![(1, 3), (5, 9), (20, 20)]));
        assert_eq!(runs.without(&Runs::of([(2, 6), (20, 20)])), Runs(vec![(1, 1), (7, 9)]));
        assert_eq!(Runs(vec![(0, LAST_CODE)]).others(), Runs::default());
        assert_eq!(Runs::of([(7, 7)]).single(), Some(7));
        assert!(runs.single().is_none() && Runs::of([(7, 8)]).single().is_none() && !runs.is_empty() && Runs::default().is_empty());
        assert!(SPACE.contains('\u{3000}') && SPACE.contains('\u{85}') && !SPACE.contains('\u{1c}') && !SPACE.contains('\0'));
    }

    #[test]
    fn letters_fold_as_on_a_phone() {
        assert!(reads_as('F', 'f') && reads_as('\u{212a}', 'k') && !reads_as('ﬀ', 'f') && !reads_as('g', 'f'));
        assert_eq!(FOLDS.in_a_word(u32::from('ß')), [0x73, 0x73]);
        assert_eq!(FOLDS.in_a_word(u32::from('愛')), [u32::from('愛')]);
        assert!(FOLDS.same_case(u32::from('k')).contains(&0x212a));
        assert!(Runs::of([(0x6b, 0x6b)]).every_case().contains('K'));
        assert_eq!(FOLDS.longer_at(&[0x66, 0x66, 0x69]).len(), 2);
    }
}
