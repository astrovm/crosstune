//! The app's patterns, each read as Android's engine reads it, on every system.
//!
//! A pattern is written the way Android takes it, and written out here for this engine in what ICU reads: each set, `\b`,
//! `.`, `$` and each letter ignoring case, from the table in [`crate::phone`]. A construct it doesn't know is an error, so
//! none is read another way unseen.

use crate::phone::{self, FOLDS, Runs};
use fancy_regex::{Regex, RegexBuilder};
use std::ops::Range;
use std::sync::{LazyLock, OnceLock};

/// Where a run of spaces starts, or where the last match ended. A pattern that starts with spaces tries from here only:
/// from each space of a long run it would read the rest of the run again, and take time squared.
pub(crate) const SPACES_START: &str = r"(?:(?<!\s)|\G)";

/// How many steps the engine takes before it gives up: more than an answer has letters, as passing each can take one.
const STEPS: usize = 10_000_000;

/// A pattern of the app's. One that takes more than [`STEPS`] matches nothing.
pub(crate) struct Pattern {
    written: String,
    anywhere: Regex,
    whole: OnceLock<Regex>,
    here: OnceLock<Regex>,
}

/// A pattern as it's written, for a `static`.
pub(crate) fn pattern(source: &str) -> Pattern {
    Pattern::new(source, false)
}

/// The same, ignoring case.
pub(crate) fn caseless(source: &str) -> Pattern {
    Pattern::new(source, true)
}

fn compiled(written: &str) -> Regex {
    match RegexBuilder::new(written).backtrack_limit(STEPS).build() {
        Ok(regex) => regex,
        // The patterns are the app's own, each made by a test: one that isn't a pattern is a mistake in the code.
        Err(error) => panic!("{written} isn't a pattern: {error}"),
    }
}

impl Pattern {
    fn new(source: &str, ignore_case: bool) -> Self {
        let written = match Writer::written(source, ignore_case) {
            Ok(written) => written,
            Err(error) => panic!("{source} can't be written out: {error}"),
        };
        Self { anywhere: compiled(&written), written, whole: OnceLock::new(), here: OnceLock::new() }
    }

    /// The first match in `text` from `start` on, where a look behind still reads what's before it.
    pub(crate) fn find_from(&self, text: &str, start: usize) -> Option<Range<usize>> {
        self.anywhere.find_from_pos(text, start).ok().flatten().map(|found| found.range())
    }

    pub(crate) fn find(&self, text: &str) -> Option<Range<usize>> {
        self.find_from(text, 0)
    }

    pub(crate) fn is_in(&self, text: &str) -> bool {
        self.find(text).is_some()
    }

    fn all(&self) -> &Regex {
        self.whole.get_or_init(|| compiled(&format!(r"\A(?:{})\z", self.written)))
    }

    /// What the first two groups hold, when the match is all of `text`.
    pub(crate) fn two_groups<'t>(&self, text: &'t str) -> Option<(&'t str, &'t str)> {
        let found = self.all().captures(text).ok().flatten()?;
        let group = |index: usize| found.get(index).map(|group| &text[group.range()]);
        Some((group(1)?, group(2)?))
    }

    /// Whether the pattern matches all of `text`.
    pub(crate) fn is_all(&self, text: &str) -> bool {
        self.all().is_match(text).unwrap_or(false)
    }

    /// Whether it takes more than [`STEPS`] to say if all of `text` matches.
    #[cfg(test)]
    pub(crate) fn gives_up(&self, text: &str) -> bool {
        self.all().is_match(text).is_err()
    }

    /// How long the match that starts `text` is.
    pub(crate) fn starts(&self, text: &str) -> Option<usize> {
        self.here.get_or_init(|| compiled(&format!(r"\A(?:{})", self.written))).find(text).ok().flatten().map(|found| found.end())
    }

    /// Each match in `text`, from the left.
    pub(crate) fn all_in(&self, text: &str) -> Vec<Range<usize>> {
        self.anywhere.find_iter(text).map_while(Result::ok).map(|found| found.range()).collect()
    }

    /// Where each group of the first match from `start` on is, the match itself first: none for a group with nothing.
    pub(crate) fn groups_from(&self, text: &str, start: usize) -> Option<Vec<Option<Range<usize>>>> {
        let found = self.anywhere.captures_from_pos(text, start).ok().flatten()?;
        Some(found.iter().map(|group| group.map(|group| group.range())).collect())
    }

    /// Each match in `text`, from the left, with what its first group holds.
    pub(crate) fn all_with_group<'t>(&self, text: &'t str) -> Vec<(Range<usize>, &'t str)> {
        let found = self.anywhere.captures_iter(text).map_while(Result::ok);
        found.filter_map(|found| Some((found.get(0)?.range(), &text[found.get(1)?.range()]))).collect()
    }

    pub(crate) fn replaced(&self, text: &str, by: &str) -> String {
        let mut kept = String::with_capacity(text.len());
        let mut from = 0;
        for found in self.all_in(text) {
            kept.push_str(&text[from..found.start]);
            kept.push_str(by);
            from = found.end;
        }
        kept.push_str(&text[from..]);
        kept
    }

    /// What's between the matches in `text`, empty parts too.
    pub(crate) fn split<'t>(&self, text: &'t str) -> Vec<&'t str> {
        let mut parts = Vec::new();
        let mut from = 0;
        for found in self.all_in(text) {
            parts.push(&text[from..found.start]);
            from = found.end;
        }
        parts.push(&text[from..]);
        parts
    }
}

/// A set as a class, plain and with each case of each letter.
struct Named {
    name: &'static str,
    set: &'static LazyLock<Runs>,
    any_case: LazyLock<Runs, Box<dyn FnOnce() -> Runs + Send>>,
}

static NAMED: LazyLock<Vec<Named>> = LazyLock::new(|| {
    let sets: [(&'static str, &'static LazyLock<Runs>); 15] = [
        ("s", &phone::SPACE),
        ("w", &phone::WORD),
        ("d", &phone::DIGIT),
        ("L", &phone::LETTER),
        ("M", &phone::MARK),
        ("N", &phone::NUMBER),
        ("Zs", &phone::SPACE_SEPARATOR),
        ("Mn", &phone::NONSPACING_MARK),
        ("Me", &phone::ENCLOSING_MARK),
        ("Cf", &phone::FORMAT),
        ("sc=Han", &phone::HAN),
        ("sc=Hangul", &phone::HANGUL),
        ("sc=Hiragana", &phone::HIRAGANA),
        ("sc=Katakana", &phone::KATAKANA),
        ("sc=Latin", &phone::LATIN),
    ];
    sets.into_iter().map(|(name, set)| Named { name, set, any_case: LazyLock::new(Box::new(|| set.every_case())) }).collect()
});

/// `\b` as ICU reads it: not before a letter it looks past, and else where a word letter is on one side only, the one
/// before being the last it doesn't look past.
struct Boundary {
    anywhere: String,
    /// The same right before a word letter, and right after one. A pattern takes far longer to be made ready with the whole.
    before_a_letter: String,
    after_a_letter: String,
}

static BOUNDARY: LazyLock<Boundary> = LazyLock::new(|| {
    let word = class(&phone::WORD_EDGE);
    let past = class(&phone::LOOKED_PAST);
    let after = format!("(?:(?<={word})|(?<={past})(?<={word}{past}*))");
    // What's looked past is no word letter, so a run of it is looked back over once, from its end, not again from each letter in it.
    let before_a_letter = format!("(?!{past})(?!{after})");
    let after_a_letter = format!("(?![{word}{past}])");
    Boundary { anywhere: format!("(?:(?={word}){before_a_letter}|{after_a_letter}{after})"), before_a_letter, after_a_letter }
});

/// `$` as ICU reads it: at the end, or before the line break that ends the text, "\r\n" being one, and a vertical tab or
/// a form feed being others.
static LINE_END: LazyLock<String> = LazyLock::new(|| {
    let breaks = class(&phone::LINE_BREAK.without(&Runs::of([(0xa, 0xa)])));
    format!(r"(?:\z|(?=\r\n\z)|(?={breaks}\z)|(?<!\r)(?=\n\z))")
});

/// Whether it's a letter from a to z. Every letter that is one of them in another case, "ſ" and "ﬅ" too, is a word's.
fn is_latin(code: u32) -> bool {
    char::from_u32(code).is_some_and(|letter| letter.is_ascii_alphabetic())
}

/// As itself where it can only be a letter, which is read much sooner than its number, as each pattern has hundreds.
fn letter(code: u32) -> String {
    match char::from_u32(code) {
        Some(letter) if letter.is_ascii_alphabetic() || code > 0xff => letter.to_string(),
        _ => format!(r"\x{{{code:x}}}"),
    }
}

/// `codes` as a class, or as the one letter they are. Half a surrogate pair is no letter here.
fn class(codes: &Runs) -> String {
    if let Some(code) = codes.single() {
        return letter(code);
    }
    let mut out = String::from("[");
    // An empty class matches nothing, as a class of no letters does.
    if codes.is_empty() {
        out.push_str(r"^\s\S");
    }
    push_runs(codes, &mut out);
    out.push(']');
    out
}

fn push_runs(codes: &Runs, out: &mut String) {
    for (first, last) in codes.without(&Runs::of([(0xd800, 0xdfff)])).runs() {
        out.push_str(&letter(first));
        if first != last {
            out.push('-');
            out.push_str(&letter(last));
        }
    }
}

/// Letters ICU reads one after another: ignoring case, each as each case of it, and runs as one word.
fn letters(codes: &[u32], ignore_case: bool) -> String {
    if ignore_case {
        folded(&codes.iter().flat_map(|&code| FOLDS.in_a_word(code)).collect::<Vec<_>>())
    } else {
        codes.iter().map(|&code| letter(code)).collect()
    }
}

/// A word ignoring case as ICU reads it: each letter in the text folds to a part of `folds`, so "ﬃ" reads as "ffi", and
/// "ß" as "ss". A letter alone that folds to one is in a class with each case of it.
fn folded(folds: &[u32]) -> String {
    let mut out = String::new();
    for at in 0..folds.len() {
        let one = class(&Runs::of(FOLDS.same_case(folds[at]).into_iter().map(|code| (code, code))));
        let longer = FOLDS.longer_at(&folds[at..]);
        if longer.is_empty() {
            out.push_str(&one);
            continue;
        }
        out.push_str("(?:");
        out.push_str(&one);
        out.push_str(&folded(&folds[at + 1..]));
        for (length, codes) in longer {
            out.push('|');
            out.push_str(&class(&Runs::of(codes.into_iter().map(|code| (code, code)))));
            out.push_str(&folded(&folds[at + length..]));
        }
        out.push(')');
        return out;
    }
    out
}

/// How a group that isn't only flags starts, after its (: no group, ahead, behind, or kept.
const LOOKS: [&str; 6] = ["?:", "?=", "?!", "?>", "?<=", "?<!"];

#[derive(Clone, Copy)]
struct Flags {
    ignore_case: bool,
    dot_all: bool,
}

/// A sequence as it's written out, with the letters read one after another kept as one word till a piece ends it.
#[derive(Default)]
struct Written {
    out: String,
    word: Vec<(u32, bool)>,
}

impl Written {
    fn piece(&mut self, text: &str) {
        self.flush();
        self.out.push_str(text);
    }

    /// A quantifier takes the last letter alone.
    fn quantified(&mut self, quantifier: &str) {
        let last = self.word.pop();
        self.flush();
        if let Some((code, ignore_case)) = last {
            self.out.push_str(&letters(&[code], ignore_case));
        }
        self.out.push_str(quantifier);
    }

    fn flush(&mut self) {
        for word in std::mem::take(&mut self.word).chunk_by(|one, next| one.1 == next.1) {
            let codes: Vec<u32> = word.iter().map(|letter| letter.0).collect();
            self.out.push_str(&letters(&codes, word[0].1));
        }
    }

    fn done(mut self) -> String {
        self.flush();
        self.out
    }
}

struct Writer {
    source: Vec<char>,
    at: usize,
}

type Outcome<T> = Result<T, String>;

impl Writer {
    fn written(source: &str, ignore_case: bool) -> Outcome<String> {
        let mut writer = Self { source: source.chars().collect(), at: 0 };
        let body = writer.sequence(Flags { ignore_case, dot_all: false })?;
        if writer.at == writer.source.len() { Ok(body) } else { Err(format!("a ) at {} that no ( opens", writer.at)) }
    }

    fn peek(&self) -> Option<char> {
        self.source.get(self.at).copied()
    }

    fn next(&mut self) -> Outcome<char> {
        let letter = self.peek().ok_or("it ends too soon")?;
        self.at += 1;
        Ok(letter)
    }

    fn takes(&mut self, text: &str) -> bool {
        let starts = text.chars().enumerate().all(|(index, letter)| self.source.get(self.at + index) == Some(&letter));
        if starts {
            self.at += text.chars().count();
        }
        starts
    }

    /// Up to `end`, which is taken too.
    fn until(&mut self, end: char) -> Outcome<String> {
        let mut text = String::new();
        loop {
            match self.next()? {
                letter if letter == end => return Ok(text),
                letter => text.push(letter),
            }
        }
    }

    /// What's read from here to the ) that closes the group it's in, or to the end.
    fn sequence(&mut self, start: Flags) -> Outcome<String> {
        let mut flags = start;
        let mut written = Written::default();
        while let Some(letter) = self.peek().filter(|&letter| letter != ')') {
            match letter {
                '(' => {
                    let (text, set) = self.group(flags)?;
                    written.piece(&text);
                    flags = set.unwrap_or(flags);
                }
                '[' => {
                    let class = self.class(flags.ignore_case)?;
                    written.piece(&class);
                }
                '\\' => self.escape(flags.ignore_case, &mut written)?,
                '*' | '+' | '?' | '{' => {
                    let quantifier = self.quantifier()?;
                    written.quantified(&quantifier);
                }
                _ => {
                    self.at += 1;
                    match letter {
                        '|' => written.piece("|"),
                        '.' if flags.dot_all => written.piece("(?s:.)"),
                        '.' => written.piece(&format!("[^{}]", class(&phone::LINE_BREAK))),
                        '^' => written.piece("^"),
                        '$' => written.piece(&LINE_END),
                        _ => written.word.push((u32::from(letter), flags.ignore_case)),
                    }
                }
            }
        }
        Ok(written.done())
    }

    /// A group from its (, and the flags it sets for the rest of the one it's in, if it's only them: "(?i)".
    fn group(&mut self, flags: Flags) -> Outcome<(String, Option<Flags>)> {
        self.at += 1;
        if self.peek() != Some('?') {
            return Ok((format!("({}", self.closed(flags)?), None));
        }
        if let Some(look) = LOOKS.into_iter().find(|look| self.takes(look)) {
            return Ok((format!("({look}{}", self.closed(flags)?), None));
        }
        self.at += 1;
        let mut set = flags;
        let mut on = true;
        loop {
            match self.next()? {
                '-' => on = false,
                'i' => set.ignore_case = on,
                's' => set.dot_all = on,
                ')' => return Ok((String::new(), Some(set))),
                ':' => return Ok((format!("(?:{}", self.closed(set)?), None)),
                flag => return Err(format!("the flag {flag} isn't written out")),
            }
        }
    }

    /// What's in a group, to and with its ).
    fn closed(&mut self, flags: Flags) -> Outcome<String> {
        let mut body = self.sequence(flags)?;
        self.next()?;
        body.push(')');
        Ok(body)
    }

    fn quantifier(&mut self) -> Outcome<String> {
        let mut text = String::from(self.next()?);
        if text == "{" {
            text.push_str(&self.until('}')?);
            text.push('}');
        }
        if let Some(kind @ ('?' | '+')) = self.peek() {
            self.at += 1;
            text.push(kind);
        }
        Ok(text)
    }

    /// What a \ starts, as a letter of the word or a piece of its own.
    fn escape(&mut self, ignore_case: bool, written: &mut Written) -> Outcome<()> {
        self.at += 1;
        match self.peek().ok_or("a \\ that ends it")? {
            's' | 'S' | 'w' | 'W' | 'd' | 'D' | 'p' | 'P' => {
                let (set, turned) = self.set()?;
                let set = named(set, ignore_case);
                written.piece(&if turned { format!("[^{}]", class(set)) } else { class(set) });
            }
            'b' => {
                self.at += 1;
                let edge = if written.word.last().is_some_and(|&(code, _)| is_latin(code)) {
                    &BOUNDARY.after_a_letter
                } else if self.is_before_a_letter() {
                    &BOUNDARY.before_a_letter
                } else {
                    &BOUNDARY.anywhere
                };
                written.piece(edge);
            }
            anchor @ ('z' | 'G') => {
                self.at += 1;
                written.piece(&format!("\\{anchor}"));
            }
            group @ '1'..='9' if !ignore_case => {
                self.at += 1;
                written.piece(&format!("\\{group}"));
            }
            _ => {
                let code = self.escaped()?;
                written.word.push((code, ignore_case));
            }
        }
        Ok(())
    }

    /// Whether what comes next can only start with a letter from a to z: it's one, or a group of ways to go on that each do.
    fn is_before_a_letter(&self) -> bool {
        let rest = &self.source[self.at..];
        let starts = |from: &[char]| {
            from.first().is_some_and(|&letter| is_latin(u32::from(letter))) && !matches!(from.get(1), Some('?' | '*' | '{'))
        };
        let Some(group) = rest.strip_prefix(&['(', '?', ':']) else { return starts(rest) };
        // Only a plain list of ways, as (?:feat|ft): with anything else inside, the edge is written whole.
        let Some(end) = group.iter().position(|letter| matches!(letter, '(' | ')' | '[' | '\\')) else { return false };
        let is_list = group[end] == ')' && !matches!(group.get(end + 1), Some('?' | '*' | '{'));
        is_list && group[..end].split(|&letter| letter == '|').all(starts)
    }

    /// The letter an escape stands for, past its \: "\t", "\u3000", "\-".
    fn escaped(&mut self) -> Outcome<u32> {
        match self.next()? {
            't' => Ok(0x9),
            'n' => Ok(0xa),
            'r' => Ok(0xd),
            'f' => Ok(0xc),
            'u' => {
                let digits: String = (0..4).map(|_| self.next()).collect::<Outcome<_>>()?;
                u32::from_str_radix(&digits, 16).map_err(|error| error.to_string())
            }
            letter if letter.is_alphanumeric() => Err(format!("the escape \\{letter} isn't written out")),
            letter => Ok(u32::from(letter)),
        }
    }

    /// The set an escape names, `\s` or `\p{L}`, and whether it's the letters it doesn't hold.
    fn set(&mut self) -> Outcome<(&'static Named, bool)> {
        let letter = self.next()?;
        let name = if matches!(letter, 'p' | 'P') {
            if !self.takes("{") {
                return Err(format!("a \\{letter} with no name"));
            }
            self.until('}')?
        } else {
            letter.to_ascii_lowercase().to_string()
        };
        let set = NAMED.iter().find(|set| set.name == name).ok_or_else(|| format!("the set {name} isn't written out"))?;
        Ok((set, letter.is_ascii_uppercase()))
    }

    /// A class from its [, written out with each letter it holds, those of each case too when it ignores case.
    fn class(&mut self, ignore_case: bool) -> Outcome<String> {
        self.at += 1;
        let turned = self.takes("^");
        let mut runs = Vec::new();
        let mut sets = String::new();
        loop {
            match self.peek().ok_or("a [ that doesn't close")? {
                ']' => break,
                '[' => return Err("a class in a class isn't written out".into()),
                '&' if self.source[self.at..].starts_with(&['&', '&']) => return Err("a part both hold isn't written out".into()),
                '\\' if self.source.get(self.at + 1).is_some_and(|letter| "sSwWdDpP".contains(*letter)) => {
                    self.at += 1;
                    let (set, away) = self.set()?;
                    let set = named(set, ignore_case);
                    if away {
                        sets.push_str(&format!("[^{}]", class(set)));
                    } else {
                        push_runs(set, &mut sets);
                    }
                }
                _ => {
                    let first = self.class_letter()?;
                    let ranged = self.peek() == Some('-') && self.source.get(self.at + 1) != Some(&']');
                    let last = if ranged {
                        self.at += 1;
                        self.class_letter()?
                    } else {
                        first
                    };
                    runs.push((first, last));
                }
            }
        }
        self.at += 1;
        let held = Runs::of(runs);
        let held = if ignore_case { held.every_case() } else { held };
        let mut out = String::from(if turned { "[^" } else { "[" });
        push_runs(&held, &mut out);
        out.push_str(&sets);
        out.push(']');
        Ok(out)
    }

    /// A letter in a class, or an escaped one.
    fn class_letter(&mut self) -> Outcome<u32> {
        if self.takes("\\") { self.escaped() } else { self.next().map(u32::from) }
    }
}

fn named(set: &'static Named, ignore_case: bool) -> &'static Runs {
    if ignore_case { &set.any_case } else { set.set }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn sets_and_edges_read_as_on_a_phone() {
        assert!(pattern(r"^\s$").is_in("\u{3000}") && pattern(r"\d").is_in("２") && !pattern(r"\d").is_in("a"));
        assert!(caseless("ss").is_in("ß") && caseless("ffi").is_in("ﬃ") && !pattern("ss").is_in("ß"));
        assert!(pattern(r"\p{M}\b").is_in("a\u{301} ") && !pattern(r"a\b").is_in("a\u{301} ") && !pattern(r"\bb").is_in("a\u{301}b"));
        assert!(pattern("a$").is_in("a\r\n") && pattern("a$").is_in("a\u{b}") && !pattern("a$").is_in("a\n\n"));
        assert!(!pattern("a.b").is_in("a\u{85}b") && pattern("(?s:a.b)").is_in("a\nb"));
        assert!(caseless(r"[k-l]").is_in("\u{212a}") && caseless("(?-i:MR)").is_in("MR") && !caseless("(?-i:MR)").is_in("mr"));
        assert!(pattern(r"^[^\p{L}\s]$").is_in("1") && pattern(r"[\W]").is_in("-") && pattern(r"\P{L}").is_in("1"));
        assert!(pattern(r"(a)\1\u0062\-\t\n\r\f{1,2}(?i)C\z").is_in("aab-\t\n\r\u{c}c"));
    }

    #[test]
    fn what_ends_the_longest_answer_is_found() {
        let answer = "x".repeat(usize::try_from(crate::web_access::MAX_ANSWER_BYTES).unwrap_or_default()) + "};";
        assert_eq!(pattern(r"(?<=\});").find(&answer), Some(answer.len() - 1..answer.len()));
    }

    #[test]
    fn an_edge_beside_a_letter_reads_as_any_other() {
        // Each with an empty group beside the edge, which has it written whole.
        let pairs = [
            (r"\bst", r"\b(?:)st"),
            (r"st\b", r"st(?:)\b"),
            (r"\b(?:s|ts)", r"\b(?:)(?:s|ts)"),
            (r"\bs+\b", r"\b(?:)s+\b"),
            // What may start with no letter, or with none of these.
            (r"\bs?t", r"\b(?:)s?t"),
            (r"\bs*-", r"\b(?:)s*-"),
            (r"\b(?:s|-)", r"\b(?:)(?:s|-)"),
            (r"\b(?:s|t?)-", r"\b(?:)(?:s|t?)-"),
            (r"\b(?:s|t)?-", r"\b(?:)(?:s|t)?-"),
            (r"\b(?:s|)-", r"\b(?:)(?:s|)-"),
            (r"\b(?:s[t]|-)", r"\b(?:)(?:s[t]|-)"),
            (r"s*\b-", r"s*(?:)\b-"),
            (r"(?:s|-)\b", r"(?:s|-)(?:)\b"),
            (r"-\bs", r"-(?:)\b(?:)s"),
        ];
        let letters = ["s", "t", "S", "ſ", "ﬆ", "é", "1", "-", " ", "\u{301}", "\u{200d}"];
        let mut texts = vec![String::new()];
        for from in [0, 1, 1 + letters.len()] {
            let longer: Vec<String> = texts[from..].iter().flat_map(|text| letters.map(|letter| format!("{text}{letter}"))).collect();
            texts.extend(longer);
        }
        for make in [pattern, caseless] {
            for (short, whole) in pairs {
                let (short, whole) = (make(short), make(whole));
                for text in &texts {
                    assert_eq!(short.all_in(text), whole.all_in(text), "{text:?}");
                }
            }
            assert!(make(r"\bst\b").written.len() * 3 < make(r"\b(?:)st(?:)\b").written.len());
            assert!(make(r"\b(?:s|t)").written.len() * 2 < make(r"\b(?:)(?:s|t)").written.len());
        }
    }

    /// Read again from each of its letters, a run this long would take minutes.
    #[test]
    fn a_run_an_edge_looks_past_is_read_once() {
        let run = "\u{200b}\u{301}".repeat(100_000);
        for edge in [r"\bx", r"\b(?:)x", r"\b(?:x|y)"] {
            assert!(pattern(edge).is_in(&format!("-{run}x")) && !pattern(edge).is_in(&format!("a{run}x")), "{edge}");
        }
    }

    #[test]
    fn what_a_phone_would_read_another_way_is_refused() {
        for source in [
            ")", "(", "[a", r"\q", r"\p{Greek}", r"\pL", "(?x)a", "[a[b]]", "[a&&[b]]", "[a&&b]", "\\", r"\u12", "a{2", r"\uzzzz",
            r"\b(?:ab",
        ] {
            assert!(Writer::written(source, false).is_err(), "{source}");
        }
        assert!(Writer::written(r"(a)\1", true).is_err());
    }

    #[test]
    fn a_letter_alone_reads_as_each_case_of_it() {
        assert!(caseless("^(?:ß|s)$").is_in("ẞ") && caseless("^ß$").is_in("SS") && !caseless("^ß$").is_in("s"));
    }

    #[test]
    #[should_panic(expected = "can't be written out")]
    fn a_pattern_a_phone_reads_another_way_is_a_mistake() {
        pattern("[a&&[b]]");
    }

    #[test]
    #[should_panic(expected = "isn't a pattern")]
    fn what_no_reader_takes_is_a_mistake() {
        compiled("(");
    }

    #[test]
    fn matches_are_found_replaced_and_split() {
        let comma = pattern(r"\s*,\s*");
        assert_eq!(comma.split("a , b,"), ["a", "b", ""]);
        assert_eq!(comma.replaced("a , b,c", "-"), "a-b-c");
        assert_eq!(comma.find_from("a,b,c", 2), Some(3..4));
        assert_eq!(comma.starts(" ,a"), Some(2));
        assert_eq!(comma.starts("a,"), None);
        assert!(comma.is_all(" , ") && !comma.is_all(",a"));
        assert_eq!(class(&Runs::default()), r"[^\s\S]");
    }
}
