//! Missing spaces agreed on by matching lines of other copies, without changing a letter; a tie keeps this copy.

use super::timed::lines_of;
use crate::text::{is_blank, is_letter, lower, trim};
use std::collections::{BTreeSet, HashMap, HashSet};

pub(super) struct Spacing {
    /// Where most copies of a line have its spaces, by its letters. Counted once, as a sheet can have a line thousands of times.
    agreed: HashMap<String, BTreeSet<usize>>,
}

fn compact(text: &str) -> String {
    text.chars().filter(|&letter| !is_blank(letter)).map(lower).collect()
}

/// A space's position among the letters, so existing tabs and nonbreaking spaces count too.
fn breaks(text: &str) -> BTreeSet<usize> {
    let mut letters = 0;
    let mut breaks = BTreeSet::new();
    for letter in trim(text).chars() {
        if is_blank(letter) {
            breaks.insert(letters);
        } else {
            letters += 1;
        }
    }
    breaks
}

impl Spacing {
    pub(super) fn new<'c>(copies: impl IntoIterator<Item = &'c str>) -> Self {
        let mut lines: HashMap<String, HashMap<BTreeSet<usize>, usize>> = HashMap::new();
        let mut seen = HashSet::new();
        for line in copies.into_iter().filter(|copy| seen.insert(*copy)).flat_map(lines_of) {
            *lines.entry(compact(line)).or_default().entry(breaks(line)).or_default() += 1;
        }
        let agreed = lines.into_iter().filter_map(|(letters, votes)| {
            let copies: usize = votes.values().sum();
            votes.into_iter().find(|(_, count)| count * 2 > copies).map(|(breaks, _)| (letters, breaks))
        });
        Self { agreed: agreed.collect() }
    }

    /// Where most copies of `line` have a space it doesn't, when they have all of its own.
    fn additions(&self, line: &str) -> BTreeSet<usize> {
        let existing = breaks(line);
        let agreed = self.agreed.get(&compact(line)).filter(|breaks| breaks.is_superset(&existing));
        agreed.map_or_else(BTreeSet::new, |breaks| breaks - &existing)
    }

    /// Each part of `line` keeps its letters and its timing, including a part ending halfway through a word.
    pub(super) fn applied_to<'p>(&self, parts: impl Iterator<Item = &'p str> + Clone, line: &str) -> Vec<String> {
        let is_line = compact(&parts.clone().collect::<String>()) == compact(line);
        let additions = if is_line { self.additions(line) } else { BTreeSet::new() };
        let mut at = 0;
        let mut previous = None;
        let spaced = parts.map(|part| {
            let mut spaced = String::with_capacity(part.len());
            for letter in part.chars() {
                if is_letter(letter) && additions.contains(&at) && previous.is_some_and(is_letter) {
                    spaced.push(' ');
                }
                spaced.push(letter);
                at += usize::from(!is_blank(letter));
                previous = Some(letter);
            }
            spaced
        });
        spaced.collect()
    }

    pub(super) fn applied(&self, text: &str) -> String {
        lines_of(text).map(|line| self.applied_to([line].into_iter(), line).concat()).collect::<Vec<String>>().join("\n")
    }
}
