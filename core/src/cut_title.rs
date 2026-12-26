//! A title that guests, marks and tags are cut out of, pass after pass, without copying what's left on each pass.

use crate::text::delimiters::Pairs;
use crate::text::{is_blank, is_digit, is_line_break, is_space};
use std::cell::RefCell;

/// A place in a title: which of its letters, -1 being before the first.
pub(crate) type Place = isize;

const KEPT: usize = usize::MAX;

/// The most letters but spaces before a cut that a guest or a mark is read from, past the place [`CutTitle::cut_each`]
/// reads it from: "featuring" and the space after it. One in brackets reads on from the bracket that opens it.
const NEAR: usize = 10;

/// What a table stops at.
#[derive(Clone, Copy)]
enum Stop {
    Letter,
    Word,
    Bracket,
}

/// The first place from one on that a table stops at, skipping those dropped, or the last up to one if it goes backward:
/// each found in about constant time, however many it skips, as it remembers where each skip led.
struct Skips {
    ahead: Vec<usize>,
    backward: bool,
}

impl Skips {
    fn last(&self) -> Place {
        self.ahead.len() as Place - 2
    }

    fn from(&mut self, place: Place) -> Place {
        let last = self.last();
        if self.backward { last - self.find(last - place.max(-1)) } else { self.find(place.min(last + 1)) }
    }

    fn drop(&mut self, place: Place) {
        let index = (if self.backward { self.last() - place } else { place }) as usize;
        self.ahead[index] = index + 1;
    }

    fn find(&mut self, index: Place) -> Place {
        let mut at = index as usize;
        while self.ahead[at] != at {
            self.ahead[at] = self.ahead[self.ahead[at]];
            at = self.ahead[at];
        }
        at as Place
    }
}

/// One cut: the first and the last letter it took, and whether the first bracket it took closes.
struct Cut {
    first: Place,
    last: Place,
    closer: bool,
}

/// A title as it's cut. Each cut has a number, so the title as it was before a pass is read back. And [`Self::cut_each`],
/// given the cuts made since it last looked, looks again only near them, so "(feat. a(feat. a(feat. a)))", cut from the
/// inside one guest a pass, takes time in step with its length.
pub(crate) struct CutTitle {
    title: Vec<char>,
    pub(crate) pairs: &'static Pairs,
    /// Which cut took each letter, or [`KEPT`].
    cut_by: Vec<usize>,
    cuts: Vec<Cut>,
    tables: RefCell<[Option<Skips>; 6]>,
    /// How many letters that aren't spaces are left.
    shown: usize,
    /// Where [`Self::cut_each`] goes on from after the cut it just made, and the last letter that cut took.
    landing: Place,
    landed_after: Place,
}

impl CutTitle {
    pub(crate) fn new(title: &str, pairs: &'static Pairs) -> Self {
        let title: Vec<char> = title.chars().collect();
        Self {
            cut_by: vec![KEPT; title.len()],
            shown: title.iter().filter(|&&letter| !is_blank(letter)).count(),
            title,
            pairs,
            cuts: Vec::new(),
            tables: RefCell::default(),
            landing: -1,
            landed_after: -1,
        }
    }

    /// The place after the last letter.
    pub(crate) fn end(&self) -> Place {
        self.title.len() as Place
    }

    pub(crate) fn cuts(&self) -> usize {
        self.cuts.len()
    }

    /// The letter at `place`, cut or not.
    pub(crate) fn at(&self, place: Place) -> Option<char> {
        usize::try_from(place).ok().and_then(|place| self.title.get(place)).copied()
    }

    pub(crate) fn is(&self, place: Place, wanted: impl Fn(char) -> bool) -> bool {
        self.at(place).is_some_and(wanted)
    }

    fn stops(&self, stop: Stop, place: usize) -> bool {
        self.cut_by[place] == KEPT
            && match stop {
                Stop::Letter => true,
                Stop::Word => !is_space(self.title[place]),
                Stop::Bracket => self.pairs.has(self.title[place]),
            }
    }

    fn look(&self, stop: Stop, backward: bool, place: Place) -> Place {
        let table = &mut self.tables.borrow_mut()[stop as usize + if backward { 3 } else { 0 }];
        let skips = table.get_or_insert_with(|| {
            let end = self.title.len();
            let leads = |index: usize| index == end || self.stops(stop, if backward { end - 1 - index } else { index });
            Skips { ahead: (0..=end).map(|index| if leads(index) { index } else { index + 1 }).collect(), backward }
        });
        skips.from(place)
    }

    /// The first letter from `place` on, or the end.
    pub(crate) fn next(&self, place: Place) -> Place {
        self.look(Stop::Letter, false, place)
    }

    /// The last letter up to `place`, or -1.
    pub(crate) fn previous(&self, place: Place) -> Place {
        self.look(Stop::Letter, true, place)
    }

    /// Where the run of spaces from `place` ends.
    pub(crate) fn spaces_end(&self, place: Place) -> Place {
        self.look(Stop::Word, false, place)
    }

    /// Where the run of spaces that ends at `place` starts, `from` at the earliest.
    pub(crate) fn spaces_start_from(&self, place: Place, from: Place) -> Place {
        let word = self.word_before(place - 1);
        if word < from { from } else { self.next(word + 1) }
    }

    pub(crate) fn spaces_start(&self, place: Place) -> Place {
        self.spaces_start_from(place, self.next(0))
    }

    /// The last letter up to `place` that isn't a space, or -1.
    fn word_before(&self, place: Place) -> Place {
        self.look(Stop::Word, true, place)
    }

    /// The first bracket from `place` on, or the end.
    pub(crate) fn next_bracket(&self, place: Place) -> Place {
        self.look(Stop::Bracket, false, place)
    }

    /// The place `count` letters on from `place`.
    pub(crate) fn after(&self, place: Place, count: usize) -> Place {
        (0..count).fold(self.next(place), |at, _| self.next(at + 1))
    }

    /// The places of the letters left from `from` up to `to`.
    fn places(&self, from: Place, to: Place) -> impl Iterator<Item = Place> {
        std::iter::successors(Some(self.next(from)), |&at| Some(self.next(at + 1))).take_while(move |&at| at < to)
    }

    /// Up to `count` letters from `place` on.
    pub(crate) fn letters(&self, place: Place, count: usize) -> String {
        self.places(place, self.end()).take(count).filter_map(|at| self.at(at)).collect()
    }

    /// The letters from `from` up to `to`.
    pub(crate) fn between(&self, from: Place, to: Place) -> String {
        self.places(from, to).filter_map(|at| self.at(at)).collect()
    }

    /// The letters from `place` on, each with its place.
    pub(crate) fn letters_from(&self, place: Place) -> Vec<(char, Place)> {
        self.places(place, self.end()).filter_map(|at| Some((self.at(at)?, at))).collect()
    }

    /// Where a pattern's `$` first matches: before the line break that ends what's left, or at the end.
    pub(crate) fn line_end(&self) -> Place {
        let last = self.previous(self.end() - 1);
        let before = self.previous(last - 1);
        if self.at(last) == Some('\n') && self.at(before) == Some('\r') {
            before
        } else if self.is(last, is_line_break) {
            last
        } else {
            self.end()
        }
    }

    /// Whether all that's left is spaces.
    pub(crate) fn is_blank(&self) -> bool {
        self.shown == 0
    }

    /// Whether a cut since cut number `since` took a letter from `place` on.
    pub(crate) fn cut_since(&self, since: usize, place: Place) -> bool {
        self.cuts[since..].iter().any(|cut| cut.last >= place)
    }

    /// Cuts the letters from `from` up to `to`.
    pub(crate) fn cut(&mut self, from: Place, to: Place) {
        let taken: Vec<(Place, char)> = self.places(from, to).filter_map(|at| Some((at, self.at(at)?))).collect();
        let (Some(&(first, _)), Some(&(last, _))) = (taken.first(), taken.last()) else { return };
        let bracket = taken.iter().map(|&(_, letter)| letter).find(|&letter| self.pairs.has(letter));
        let number = self.cuts.len();
        for (at, letter) in taken {
            self.shown -= usize::from(!is_blank(letter));
            self.cut_by[at as usize] = number;
            for table in self.tables.borrow_mut().iter_mut().flatten() {
                table.drop(at);
            }
        }
        self.cuts.push(Cut { first, last, closer: bracket.is_some_and(|bracket| self.pairs.closes.contains(&bracket)) });
        self.landing = self.next(last + 1);
        self.landed_after = last;
    }

    /// Cuts each match that `end_at` finds, from the left, as a pattern's replace takes them. It's given a place and where
    /// the spaces from there end, and gives where a match from that place ends. From each place in a run of spaces a match
    /// reads the same, but from the first one after a digit.
    ///
    /// Given `since`, the number of cuts there were when it last looked, it looks only where the cuts made since could
    /// change what `end_at` finds: that reads at most [`NEAR`] letters on from a place, spaces aside, and then the next
    /// bracket only from one that opens, "(feat. a", or after a guest written out, " ft. a".
    pub(crate) fn cut_each(&mut self, since: Option<usize>, end_at: impl Fn(&Self, Place, Place) -> Option<Place>) {
        self.landing = -1;
        let windows = since.map_or_else(|| vec![(self.next(0), self.end())], |since| self.windows_since(since));
        let mut at = -1;
        for (from, until) in windows {
            // On from where the next window starts, or from here if it started before.
            at = at.max(from);
            while at != self.end() {
                let word = self.spaces_end(at);
                if let Some(end) = end_at(self, at, word).filter(|&end| at < end) {
                    self.cut(at, end);
                    at = self.landing;
                    continue;
                }
                let after_digit = self.after_digit(at);
                at = self.next(if after_digit { at } else { word } + 1);
                // Past the last place the cuts could change, it finds what it found then.
                if !after_digit && word >= until {
                    break;
                }
            }
        }
    }

    /// Whether `at` comes after a digit, as the pass that's looking read it: one the pass just cut counts.
    pub(crate) fn after_digit(&self, at: Place) -> bool {
        let before = if at == self.landing { self.landed_after } else { self.previous(at - 1) };
        self.is(before, is_digit)
    }

    /// Where to look again, from a place to the last place that the cuts since `since` could change what's found from.
    fn windows_since(&self, since: usize) -> Vec<(Place, Place)> {
        let mut windows = Vec::new();
        for cut in &self.cuts[since..] {
            // The first and the last letter it took are cut, so they're skipped too.
            let left = self.previous(cut.first);
            let right = self.next(cut.last);
            let near = (0..NEAR).fold(right, |near, _| self.word_before(near - 1));
            windows.push((self.next(near + 1), right));
            let bracket = self.look(Stop::Bracket, true, left);
            // "(feat. a" in "(feat. a(feat. b))": the bracket after its guest was cut.
            if self.is(bracket, |letter| self.pairs.opens.contains(&letter)) {
                windows.push((self.spaces_start(bracket), bracket));
            }
            // " ft. X" in "Song ft. X - Remastered 2011)": the bracket that closed after it was cut, so it runs to the end.
            if cut.closer {
                windows.push((self.next(bracket + 1), left));
            }
        }
        windows.sort_by_key(|window| window.0);
        windows
    }

    /// The title as it was before cut number `since` and the ones after it.
    pub(crate) fn before(&self, since: usize) -> String {
        self.title.iter().zip(&self.cut_by).filter(|&(_, &by)| by >= since).map(|(letter, _)| letter).collect()
    }

    /// What's left.
    pub(crate) fn kept(&self) -> String {
        self.before(self.cuts())
    }

    /// Whether each letter is left.
    pub(crate) fn is_kept(&self) -> impl Iterator<Item = bool> {
        self.cut_by.iter().map(|&by| by == KEPT)
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::text::delimiters::VERSION;

    #[test]
    fn what_is_cut_is_skipped_and_can_be_read_back() {
        let mut title = CutTitle::new("a (b) c", &VERSION);
        assert_eq!((title.next(0), title.previous(6), title.next_bracket(0), title.spaces_end(1)), (0, 6, 2, 2));
        title.cut(2, 5);
        assert_eq!((title.kept(), title.before(0)), ("a  c".to_string(), "a (b) c".to_string()));
        assert_eq!((title.next_bracket(0), title.spaces_end(1), title.spaces_start(6)), (7, 6, 1));
        assert!(title.cut_since(0, 4) && !title.cut_since(0, 5) && !title.is_blank());
        title.cut(2, 2);
        assert_eq!(title.cuts(), 1);
        assert_eq!((title.letters(0, 9), title.between(0, 2), title.after(0, 2)), ("a  c".to_string(), "a ".to_string(), 5));
    }

    #[test]
    fn a_line_break_ends_what_is_left() {
        assert_eq!(CutTitle::new("a\r\n", &VERSION).line_end(), 1);
        assert_eq!(CutTitle::new("a\u{b}", &VERSION).line_end(), 1);
        assert_eq!(CutTitle::new("a", &VERSION).line_end(), 1);
        assert_eq!(CutTitle::new("", &VERSION).line_end(), 0);
    }

    #[test]
    fn a_pass_goes_on_from_the_cut_it_made() {
        let mut title = CutTitle::new("1  x 2 x", &VERSION);
        title.cut_each(None, |title, _, word| title.is(word, |letter| letter == 'x').then_some(word + 1));
        assert_eq!(title.kept(), "1 2");
        title.cut_each(Some(1), |title, at, _| title.is(at, |letter| letter == '2').then_some(at + 1));
        assert_eq!(title.kept(), "1 ");
    }
}
