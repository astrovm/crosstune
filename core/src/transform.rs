//! Other scripts in Latin letters, by the rules ICU has for each, which Android writes them by: 晴天 as "qíng tiān", Ελλάδα as
//! "Elláda". The rules are in `core/data/transforms.txt`, as `scripts/transforms/` writes them out.

use crate::phone::{LETTER, MARK, Runs};
use crate::thai;
use std::cell::Cell;
use std::collections::HashMap;
use std::iter::{Peekable, Rev};
use std::str::{Chars, Lines};
use std::sync::{Arc, LazyLock};
use std::vec::IntoIter;
use unicode_normalization::UnicodeNormalization;
use unicode_script::{Script, UnicodeScript};

static TABLE: LazyLock<Table> = LazyLock::new(|| Table::read(include_str!("../data/transforms.txt")));

/// What the line that starts a transform's steps starts with.
const TRANSFORM: &str = "transform ";
/// What a set has when it also takes the start or the end of a text.
const EDGE: char = '\u{ffff}';
/// How many times rules are tried for each letter of a run, so none that writes what it's for goes on forever.
const TRIES_A_LETTER: usize = 16;
/// How many letters can be read again for each a text has: more than words take, and few enough that a long line of nonsense, which
/// ICU takes minutes over, is done at once.
const AGAIN_A_LETTER: usize = 100;
const BYTES: usize = 256;

/// Chinese in pinyin, its words apart: "晴天" as "qíng tiān". What else is in the text stays.
pub(crate) fn pinyin(text: &str) -> String {
    let mut text = Text::of(text);
    TABLE.write("Han", &mut text, 0);
    text.written()
}

/// Every script in Latin letters, with the marks it takes to tell its own apart: "привет" as "privet", "देश" as "dēśa".
pub(crate) fn latin(text: &str) -> String {
    let mut text = Text::of(text);
    while !text.after.is_empty() {
        text.write_run();
    }
    text.written()
}

/// The same with ASCII's letters and signs alone, where there's one: "dēśa" as "desa", "«é»" as "<<e>>".
pub(crate) fn plain_latin(text: &str) -> String {
    let mut text = Text::of(&latin(text));
    TABLE.write("Latin-ASCII", &mut text, 0);
    text.written()
}

/// A text being written, at a place in it. Nothing is moved but the letters at that place, so a long line takes no longer a letter.
struct Text {
    before: Vec<char>,
    /// The next is the last. What's left of it says where a run ends.
    after: Vec<char>,
    /// How many more letters can be read again.
    again: Cell<usize>,
}

impl Text {
    fn of(text: &str) -> Self {
        let after: Vec<char> = text.chars().rev().collect();
        Self { before: Vec::new(), again: Cell::new(after.len() * AGAIN_A_LETTER), after }
    }

    /// Whether one more letter can be read again, which it then is.
    fn reads_again(&self) -> bool {
        let left = self.again.get().checked_sub(1);
        self.again.set(left.unwrap_or_default());
        left.is_some()
    }

    fn written(self) -> String {
        self.before.into_iter().chain(self.after.into_iter().rev()).collect()
    }

    /// The letter this many on, or back, if there's one.
    fn letter(&self, away: usize, way: Way) -> Option<char> {
        let (letters, end) = match way {
            Way::On(end) => (&self.after, end),
            Way::Back => (&self.before, 0),
        };
        letters[end..].iter().rev().nth(away).copied()
    }

    /// Takes out what's left of a run.
    fn take(&mut self, end: usize) -> Rev<IntoIter<char>> {
        self.after.split_off(end).into_iter().rev()
    }

    /// Goes past the next letter as it is.
    fn pass(&mut self) {
        self.before.extend(self.after.pop());
    }

    /// Goes back to where a run starts.
    fn go_back(&mut self, start: usize) {
        let passed = self.before.split_off(start);
        self.after.extend(passed.into_iter().rev());
    }

    /// Writes the run of one script that's next by its own rules. What belongs to none, as a space, is in the runs on both sides.
    fn write_run(&mut self) {
        let is_anyones = |letter: &char| matches!(letter.script(), Script::Common | Script::Inherited);
        let script = self.after.iter().rev().find(|letter| !is_anyones(letter)).map(|letter| letter.script());
        let is_others = |letter: &char| !is_anyones(letter) && Some(letter.script()) != script;
        let end = self.after.iter().rposition(is_others).map_or(0, |other| other + 1);
        let passed = self.before.iter().rev().take_while(|letter| is_anyones(letter) && self.reads_again()).count();
        let start = self.before.len() - passed;
        self.go_back(start);
        TABLE.write("Width", self, end);
        if let Some(script) = script {
            self.go_back(start);
            TABLE.write(script.full_name(), self, end);
        }
    }
}

/// A piece of what a rule looks for.
#[derive(Debug)]
enum Piece {
    Letter(char),
    OneOf(Arc<Runs>),
    Repeated {
        pieces: Vec<Piece>,
        least: usize,
        most: usize,
    },
    /// Its rule's output can say it again, by its number.
    Kept(usize, Vec<Piece>),
}

#[derive(Debug, PartialEq, Eq)]
enum Written {
    Letter(char),
    Kept(usize),
}

/// What `key` is written as, where it's between `before` and `after`. The next rule is looked for `at` that much of the output.
#[derive(Debug)]
struct Rule {
    before: Vec<Piece>,
    key: Vec<Piece>,
    after: Vec<Piece>,
    output: Vec<Written>,
    at: usize,
}

#[derive(Debug)]
enum Step {
    /// Steps for the runs of these letters alone, one run at a time.
    Only(Arc<Runs>, Vec<Step>),
    Nfc,
    Nfd,
    Nfkc,
    Nfkd,
    /// Puts a space between words of Thai.
    Words,
    Rules(Arc<Pass>),
}

/// Rules in the order they're tried. The first that is for a place in the text is used there.
#[derive(Debug)]
struct Pass {
    rules: Vec<Rule>,
    /// Those that can be for a letter, by the last byte of its number, as trying each of a thousand takes long.
    by_byte: [Vec<usize>; BYTES],
}

#[derive(Debug, Default)]
struct Table {
    transforms: HashMap<&'static str, Vec<Step>>,
}

/// Which way a text is read from its place: on, to where this many letters are left, or back to its start.
#[derive(Clone, Copy)]
enum Way {
    On(usize),
    Back,
}

/// What each part a rule keeps is, by its number.
type Kept = Vec<(usize, Vec<char>)>;

impl Piece {
    /// How far from its place the text goes on after this, read from `away`, or none when it isn't there.
    fn read(&self, text: &Text, away: usize, way: Way, kept: &mut Kept) -> Option<usize> {
        let next = text.letter(away, way);
        match self {
            Self::Letter(letter) => (next == Some(*letter)).then_some(away + 1),
            Self::OneOf(letters) => match next {
                Some(next) => letters.contains(next).then_some(away + 1),
                None => letters.contains(EDGE).then_some(away),
            },
            // As many as there are, which is never fewer so that what follows is there too.
            Self::Repeated { pieces, least, most } => {
                let (mut on, mut times) = (away, 0);
                while times < *most
                    && text.reads_again()
                    && let Some(next) = read_all(pieces, text, on, way, kept)
                {
                    times += 1;
                    // The text's start or end is there once.
                    if next == on {
                        break;
                    }
                    on = next;
                }
                (times >= *least).then_some(on)
            }
            Self::Kept(number, pieces) => {
                let on = read_all(pieces, text, away, way, kept)?;
                let mut letters: Vec<char> = (away..on).filter_map(|away| text.letter(away, way)).collect();
                if matches!(way, Way::Back) {
                    letters.reverse();
                }
                kept.push((*number, letters));
                Some(on)
            }
        }
    }
}

fn read_all(pieces: &[Piece], text: &Text, away: usize, way: Way, kept: &mut Kept) -> Option<usize> {
    let mut read = |away, piece: &Piece| piece.read(text, away, way, kept);
    match way {
        Way::On(_) => pieces.iter().try_fold(away, &mut read),
        Way::Back => pieces.iter().rev().try_fold(away, &mut read),
    }
}

impl Pass {
    fn of(rules: Vec<Rule>) -> Self {
        let mut by_byte = [const { Vec::new() }; BYTES];
        for (number, rule) in rules.iter().enumerate() {
            for (first, last) in first_letters(&rule.key).runs() {
                for code in (first..=last).take(BYTES) {
                    let those: &mut Vec<usize> = &mut by_byte[code as usize % BYTES];
                    if those.last() != Some(&number) {
                        those.push(number);
                    }
                }
            }
        }
        Self { rules, by_byte }
    }

    /// Writes a run of the text by the rules.
    fn write(&self, text: &mut Text, end: usize) {
        for _ in 0..(text.after.len() - end) * TRIES_A_LETTER {
            let Some(next) = text.letter(0, Way::On(end)) else { break };
            let mut rules = self.by_byte[next as usize % BYTES].iter().map(|&number| &self.rules[number]);
            if !rules.any(|rule| rule.write(text, end).is_some()) {
                text.pass();
            }
        }
    }
}

/// What a text that starts with these can start with.
fn first_letters(pieces: &[Piece]) -> Runs {
    match pieces.first() {
        Some(Piece::Letter(letter)) => Runs::of([(u32::from(*letter), u32::from(*letter))]),
        Some(Piece::OneOf(letters)) => Runs::clone(letters),
        Some(Piece::Kept(_, pieces)) => first_letters(pieces),
        // It may not be there, and then it's what comes after it.
        Some(Piece::Repeated { .. }) | None => Runs::of([(0, u32::from(char::MAX))]),
    }
}

impl Rule {
    /// Writes what's next in a run, if this is a rule for it.
    fn write(&self, text: &mut Text, end: usize) -> Option<()> {
        let mut kept = Kept::new();
        read_all(&self.before, text, 0, Way::Back, &mut kept)?;
        let length = read_all(&self.key, text, 0, Way::On(end), &mut kept)?;
        read_all(&self.after, text, length, Way::On(0), &mut kept)?;
        let (before, after) = self.output.split_at(self.at);
        text.after.truncate(text.after.len() - length);
        text.before.extend(before.iter().flat_map(|written| written.letters(&kept)));
        let after: Vec<char> = after.iter().flat_map(|written| written.letters(&kept)).collect();
        text.after.extend(after.into_iter().rev());
        Some(())
    }
}

impl Written {
    fn letters(&self, kept: &Kept) -> Vec<char> {
        match self {
            Self::Letter(letter) => vec![*letter],
            Self::Kept(number) => kept.iter().filter(|(kept, _)| kept == number).flat_map(|(_, letters)| letters).copied().collect(),
        }
    }
}

impl Step {
    /// Does this to a run of the text that starts at its place.
    fn write(&self, text: &mut Text, end: usize) {
        match self {
            Self::Only(letters, steps) => {
                while text.after.len() > end {
                    let length = text.after[end..].iter().rev().take_while(|&&letter| letters.contains(letter)).count();
                    if length > 0 {
                        write_all(steps, text, text.after.len() - length);
                    } else {
                        text.pass();
                    }
                }
            }
            Self::Rules(rules) => rules.write(text, end),
            Self::Words => {
                let run: Vec<char> = text.take(end).collect();
                let starts = thai::word_starts(&run);
                for (at, letter) in run.into_iter().enumerate() {
                    // Only between two letters, and the one before the run's first is in another script.
                    let is_start = at == 0 || starts.binary_search(&at).is_ok();
                    if is_start && is_written(letter) && text.before.last().is_some_and(|&before| is_written(before)) {
                        text.before.push(' ');
                    }
                    text.before.push(letter);
                }
            }
            Self::Nfc => {
                let run = text.take(end);
                text.before.extend(run.nfc());
            }
            Self::Nfd => {
                let run = text.take(end);
                text.before.extend(run.nfd());
            }
            Self::Nfkc => {
                let run = text.take(end);
                text.before.extend(run.nfkc());
            }
            Self::Nfkd => {
                let run = text.take(end);
                text.before.extend(run.nfkd());
            }
        }
    }
}

/// A letter or a mark on one.
fn is_written(letter: char) -> bool {
    LETTER.contains(letter) || MARK.contains(letter)
}

/// Takes the run of the text from its place to where `end` letters are left through the steps, and goes on to its end.
fn write_all(steps: &[Step], text: &mut Text, end: usize) {
    let start = text.before.len();
    for step in steps {
        text.go_back(start);
        step.write(text, end);
    }
    let rest = text.take(end);
    text.before.extend(rest);
}

impl Table {
    /// Writes a run of the text as a transform does, and goes on to its end. One the table doesn't have leaves it.
    fn write(&self, transform: &str, text: &mut Text, end: usize) {
        write_all(self.transforms.get(transform).map_or(&[], Vec::as_slice), text, end);
    }

    /// From a file with its sets of letters first, then its rules, and then the steps of each transform.
    fn read(file: &'static str) -> Self {
        let mut lines = file.lines().peekable();
        let mut sets = Vec::new();
        let mut passes: Vec<Vec<Rule>> = Vec::new();
        while let Some(line) = lines.next_if(|line| !line.starts_with(TRANSFORM)) {
            if let Some(set) = line.strip_prefix("set ") {
                sets.push(Arc::new(read_set(&mut set.chars())));
            } else if line.starts_with("pass ") {
                passes.push(Vec::new());
            } else if let Some(pass) = passes.last_mut() {
                pass.extend(Rule::read(line, &sets));
            }
        }
        let passes: Vec<Arc<Pass>> = passes.into_iter().map(|rules| Arc::new(Pass::of(rules))).collect();
        let mut transforms = HashMap::new();
        while let Some(name) = lines.next().and_then(|line| line.strip_prefix(TRANSFORM)) {
            transforms.insert(name, read_steps(&mut lines, &sets, &passes));
        }
        Self { transforms }
    }
}

/// The steps up to the next transform, or to the end of the "only" they're in.
fn read_steps(lines: &mut Peekable<Lines>, sets: &[Arc<Runs>], passes: &[Arc<Pass>]) -> Vec<Step> {
    let mut steps = Vec::new();
    while let Some(line) = lines.next_if(|line| !line.starts_with(TRANSFORM)).filter(|line| *line != "end") {
        let (step, of) = line.split_once(' ').unwrap_or((line, ""));
        steps.extend(match step {
            "only" => read_pieces(&mut of.chars(), sets, &mut 0).into_iter().find_map(|piece| match piece {
                Piece::OneOf(letters) => Some(Step::Only(letters, read_steps(lines, sets, passes))),
                _ => None,
            }),
            "rules" => of.parse().ok().and_then(|number: usize| passes.get(number)).cloned().map(Step::Rules),
            "nfc" => Some(Step::Nfc),
            "nfd" => Some(Step::Nfd),
            "nfkc" => Some(Step::Nfkc),
            "nfkd" => Some(Step::Nfkd),
            "words" => Some(Step::Words),
            _ => None,
        });
    }
    steps
}

impl Rule {
    /// From what's before it, what it writes, what's after it and how it's written, with a tab between each.
    fn read(line: &str, sets: &[Arc<Runs>]) -> Option<Self> {
        let mut kept = 0;
        let mut fields = line.split('\t');
        let mut pieces = || Some(read_pieces(&mut fields.next()?.chars(), sets, &mut kept));
        let (before, key, after) = (pieces()?, pieces()?, pieces()?);
        let (mut output, mut at) = (Vec::new(), None);
        let mut letters = fields.next()?.chars();
        while let Some(letter) = letters.next() {
            match letter {
                '|' => at = Some(output.len()),
                '$' => output.extend(letters.next().and_then(|number| number.to_digit(10)).map(|number| Written::Kept(number as usize))),
                _ => output.extend(char::from_u32(read_code(letter, &mut letters)).map(Written::Letter)),
            }
        }
        Some(Self { before, key, after, at: at.unwrap_or(output.len()), output })
    }
}

/// What a rule looks for, up to the end of the text or of the brackets it's in: letters, "[a-z]" for one of a set, "@7;" for one
/// of a set of the file's, "(x)" for a part the output says again, and "{x}?", "{x}*" and "{x}+" for one that may be there.
fn read_pieces(letters: &mut Chars, sets: &[Arc<Runs>], kept: &mut usize) -> Vec<Piece> {
    let mut pieces = Vec::new();
    while let Some(letter) = letters.next().filter(|letter| !matches!(letter, ')' | '}')) {
        pieces.extend(match letter {
            '[' => Some(Piece::OneOf(Arc::new(read_set(letters)))),
            '@' => read_to_semicolon(letters).parse().ok().and_then(|number: usize| sets.get(number)).cloned().map(Piece::OneOf),
            '(' => {
                *kept += 1;
                let number = *kept;
                Some(Piece::Kept(number, read_pieces(letters, sets, kept)))
            }
            '{' => {
                let pieces = read_pieces(letters, sets, kept);
                let (least, most) = match letters.next() {
                    Some('?') => (0, 1),
                    Some('+') => (1, usize::MAX),
                    _ => (0, usize::MAX),
                };
                Some(Piece::Repeated { pieces, least, most })
            }
            _ => char::from_u32(read_code(letter, letters)).map(Piece::Letter),
        });
    }
    pieces
}

/// Letters and runs of them, up to the end of the text or to a "]": "a-zé".
fn read_set(letters: &mut Chars) -> Runs {
    let mut runs: Vec<(u32, u32)> = Vec::new();
    while let Some(letter) = letters.next().filter(|letter| *letter != ']') {
        match (letter, runs.last_mut()) {
            ('-', Some(run)) => run.1 = letters.next().map_or(run.1, |last| read_code(last, letters)),
            _ => {
                let code = read_code(letter, letters);
                runs.push((code, code));
            }
        }
    }
    Runs::of(runs)
}

/// The letter that starts with `first`: itself, or "\\301;" for one written by its number.
fn read_code(first: char, letters: &mut Chars) -> u32 {
    if first == '\\' { u32::from_str_radix(&read_to_semicolon(letters), 16).unwrap_or_default() } else { u32::from(first) }
}

fn read_to_semicolon(letters: &mut Chars) -> String {
    letters.by_ref().take_while(|letter| *letter != ';').collect()
}

#[cfg(test)]
mod tests;
