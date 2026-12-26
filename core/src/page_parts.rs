//! The parts of a web page between two marks, as `open[^>]*>(.*?)close` reads them, in time in step with the page: each mark
//! is looked for once, from where it was last found, as every try after a failed one only finds them further on.

use crate::pattern::Pattern;
use crate::text::is_line_break;
use std::ops::Range;

/// A page's text with each tag, from a "<" to the first ">" after it with something between, put as `with`. Read in time in
/// step with the page, also with no ">" after a "<".
pub(crate) fn without_tags(text: &str, with: &str) -> String {
    let mut kept = String::with_capacity(text.len());
    let (mut from, mut at) = (0, 0);
    while let Some(open) = text[at..].find('<').map(|found| at + found) {
        let Some(close) = text[open..].find('>').map(|found| open + found) else { break };
        if close == open + 1 {
            at = close;
            continue;
        }
        kept.push_str(&text[from..open]);
        kept.push_str(with);
        from = close + 1;
        at = from;
    }
    kept + &text[from..]
}

pub(crate) struct PageParts {
    /// Where a part starts.
    open: Pattern,
    /// What ends it, or none for a tag alone.
    close: Option<Pattern>,
    /// What ends its opening tag: the first of its first letter, which the rest has to follow. None when what's between
    /// starts right after `open`.
    tag_end: Option<&'static str>,
    /// What the opening tag has in it.
    holds: Option<&'static str>,
    /// What's between has none of these in it.
    without: Option<char>,
    /// What's between has no line break.
    one_line: bool,
}

/// A part's whole range, and that of what's between its opening tag and what closes it.
#[derive(Clone, Debug, PartialEq, Eq)]
pub(crate) struct Part {
    pub(crate) whole: Range<usize>,
    pub(crate) between: Range<usize>,
}

/// Where a mark is next, remembered: asked of places in order, what it found stays the answer until a place past it is asked.
#[derive(Default)]
struct Next(Option<Option<Range<usize>>>);

impl Next {
    fn from(&mut self, at: usize, find: impl FnOnce(usize) -> Option<Range<usize>>) -> Option<Range<usize>> {
        let is_passed = self.0.as_ref().is_none_or(|found| found.as_ref().is_some_and(|found| found.start < at));
        if is_passed {
            self.0 = Some(find(at));
        }
        self.0.clone().flatten()
    }

    /// The same for a mark of a letter, or a few, as `find` finds it in the rest of a page.
    fn of(&mut self, page: &str, at: usize, find: impl FnOnce(&str) -> Option<usize>) -> Option<usize> {
        let found = self.from(at, |at| {
            let found = at + find(&page[at..])?;
            Some(found..found)
        });
        found.map(|found| found.start)
    }
}

#[derive(Default)]
struct Marks {
    tag_end: Next,
    held: Next,
    stop: Next,
    line_break: Next,
    close: Next,
}

/// What a place holds that a part could start at.
enum Found<T> {
    Here(T),
    NotHere,
    /// Nor anywhere after it.
    NoMore,
}

impl PageParts {
    /// A tag, from `open` to its ">", and all up to `close`.
    pub(crate) fn of_tag(open: Pattern, close: Pattern) -> Self {
        Self { open, close: Some(close), tag_end: Some(">"), holds: None, without: None, one_line: false }
    }

    /// All between `open` and `close`.
    pub(crate) fn between(open: Pattern, close: Pattern) -> Self {
        Self { tag_end: None, ..Self::of_tag(open, close) }
    }

    pub(crate) fn without(self, letter: char) -> Self {
        Self { without: Some(letter), ..self }
    }

    /// Each part of a page, in order: the next from where the last one ended.
    pub(crate) fn all_in<'p>(&'p self, page: &'p str) -> impl Iterator<Item = Part> + 'p {
        let mut marks = Marks::default();
        let mut from = 0;
        std::iter::from_fn(move || {
            loop {
                let open = self.open.find_from(page, from)?;
                from = open.end;
                let start = match self.start_of(page, open.end, &mut marks) {
                    Found::Here(start) => start,
                    Found::NotHere => continue,
                    Found::NoMore => return None,
                };
                let close = match self.close_of(page, start, &mut marks) {
                    Found::Here(close) => close,
                    Found::NotHere => continue,
                    Found::NoMore => return None,
                };
                from = close.end;
                return Some(Part { whole: open.start..close.end, between: start..close.start });
            }
        })
    }

    /// What's between in the first part of a page.
    pub(crate) fn first_in<'p>(&self, page: &'p str) -> Option<&'p str> {
        self.all_in(page).next().map(|part| &page[part.between])
    }

    /// Where what's between starts, for an open that ends at `end`: past its opening tag.
    fn start_of(&self, page: &str, end: usize, marks: &mut Marks) -> Found<usize> {
        let Some(tag_end) = self.tag_end else { return Found::Here(end) };
        let Some(first) = tag_end.chars().next() else { return Found::Here(end) };
        // A tag nothing closes, nor any after it.
        let Some(closed) = marks.tag_end.of(page, end, |rest| rest.find(first)) else { return Found::NoMore };
        if !page[closed..].starts_with(tag_end) {
            return Found::NotHere;
        }
        if let Some(holds) = self.holds {
            let Some(held) = marks.held.of(page, end, |rest| rest.find(holds)) else { return Found::NoMore };
            if held + holds.len() > closed {
                return Found::NotHere;
            }
        }
        Found::Here(closed + tag_end.len())
    }

    /// The first `close` from `start` on.
    fn close_of(&self, page: &str, start: usize, marks: &mut Marks) -> Found<Range<usize>> {
        let Some(close) = &self.close else { return Found::Here(start..start) };
        let Some(close) = marks.close.from(start, |start| close.find_from(page, start)) else { return Found::NoMore };
        let is_cut = |stop: Option<usize>| stop.is_some_and(|stop| stop < close.start);
        let stopped = self.without.is_some_and(|stop| is_cut(marks.stop.of(page, start, |rest| rest.find(stop))));
        let broken = self.one_line && is_cut(marks.line_break.of(page, start, |rest| rest.find(is_line_break)));
        if stopped || broken { Found::NotHere } else { Found::Here(close) }
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::pattern::pattern;

    fn found<'p>(parts: &PageParts, page: &'p str) -> Vec<(&'p str, &'p str)> {
        parts.all_in(page).map(|part| (&page[part.whole], &page[part.between])).collect()
    }

    fn bold() -> PageParts {
        PageParts::of_tag(pattern("<b"), pattern("</b>"))
    }

    #[test]
    fn a_mark_is_looked_for_again_only_past_where_it_was_found() {
        let mut mark = Next::default();
        let mut asked = Vec::new();
        for at in [0, 3, 4, 5, 9] {
            mark.from(at, |at| {
                asked.push(at);
                [4..6, 8..9].into_iter().find(|found| found.start >= at)
            });
        }
        assert_eq!(asked, [0, 5, 9]);
        assert_eq!(mark.from(10, |_| Some(12..13)), None);
    }

    #[test]
    fn a_text_loses_its_tags_but_not_a_loose_mark() {
        for (text, kept) in [
            ("no tags", "no tags"),
            ("a<br>b <i>c</i>", "a|b |c|"),
            // Nothing between them, or no end, is no tag.
            ("<>a<b>c", "<>a|c"),
            ("1 <> 2 > 3 < 4", "1 <> 2 > 3 < 4"),
            ("a<b", "a<b"),
            ("<<b>>", "|>"),
        ] {
            assert_eq!(without_tags(text, "|"), kept, "{text}");
        }
    }

    #[test]
    fn a_part_runs_from_its_opening_tag_to_the_first_close() {
        assert_eq!(
            found(&bold(), "<b class=x>one</b> <b>two <b>three</b></b>"),
            [("<b class=x>one</b>", "one"), ("<b>two <b>three</b>", "two <b>three")]
        );
        assert_eq!(bold().first_in("a <b>one</b>"), Some("one"));
        // One that never closes, or whose tag never ends, is none.
        assert_eq!(found(&bold(), "<b>one</b><b>two"), [("<b>one</b>", "one")]);
        assert_eq!(found(&bold(), "<b one</b"), []);
        // What's between can start right after it.
        let list = PageParts::between(pattern(r"fns=\["), pattern("];"));
        assert_eq!(found(&list, "fns=[1];fns=[];"), [("fns=[1];", "1"), ("fns=[];", "")]);
    }

    #[test]
    fn what_an_opening_tag_has_to_have_and_end_in_is_looked_for_in_it_alone() {
        let held = PageParts { holds: Some("data-x"), ..bold() };
        assert_eq!(
            found(&held, "<b>one</b><b data-x>two</b><b a data-x>three</b>"),
            [("<b data-x>two</b>", "two"), ("<b a data-x>three</b>", "three")]
        );
        assert_eq!(found(&held, "<b data-x"), []);
        assert_eq!(found(&held, "<b>one</b>"), []);
        // Up to the very end of the tag, but not past it.
        assert_eq!(found(&PageParts { holds: Some("x>"), ..bold() }, "<b x>one</b><b x>two</b>"), []);
        let quoted = PageParts { tag_end: Some("\">"), ..bold() };
        assert_eq!(found(&quoted, r#"<b="">one</b><b c">two</b>"#), [(r#"<b c">two</b>"#, "two")]);
        assert_eq!(found(&PageParts { tag_end: Some(""), ..bold() }, "<b>one</b>"), [("<b>one</b>", ">one")]);
        // A tag alone has nothing between.
        assert_eq!(found(&PageParts { close: None, ..held }, "<b><b data-x></b>"), [("<b data-x>", "")]);
    }

    #[test]
    fn what_is_between_can_be_kept_from_having_a_letter_or_a_line_break() {
        let plain = bold().without('<');
        assert_eq!(found(&plain, "<b>one <i>two</i></b><b>three</b>"), [("<b>three</b>", "three")]);
        assert_eq!(found(&plain, "<b></b>"), [("<b></b>", "")]);
        let line = PageParts { one_line: true, ..bold() };
        assert_eq!(found(&line, "<b>one\ntwo</b><b>three</b>\n<b>four\u{2028}</b>"), [("<b>three</b>", "three")]);
        assert_eq!(found(&line, "<b>one</b>"), [("<b>one</b>", "one")]);
    }
}
