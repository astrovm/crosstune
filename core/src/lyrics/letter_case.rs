//! A song some site keeps in capitals, written as sentences are, with the capitals of its names from other copies of its words.

use super::Word;
use super::timed::lines_of;
use crate::pattern::{Pattern, pattern};
use crate::text::{is_blank, is_letter, is_space, length, lower, upper};
use std::collections::HashMap;
use std::ops::Range;
use std::sync::LazyLock;

#[cfg(test)]
mod tests;

static LYRIC_WORD: LazyLock<Pattern> = LazyLock::new(|| pattern(r"[\p{L}\p{M}]+(?:['’][\p{L}\p{M}]+)*"));

/// How long a word is for each letter another copy may spell otherwise and it still be the same name.
const LETTERS_PER_MISSPELLING: usize = 4;
/// More letters than any word has. Longer ones aren't compared, which would take a while.
pub(super) const MOST_LETTERS: usize = 100;
/// Letters with a case a song needs to count as written in capitals.
const MIN_CASED_LETTERS: usize = 20;

/// The one spelling every copy has, by where the word is.
type Spellings = HashMap<String, Option<String>>;

/// Capitals from other copies of the same words, only where a capital there can mean a name.
pub(super) struct Casing {
    by_word: Spellings,
    between: Spellings,
}

/// A text's words, each with the ones before and after it.
struct Words<'t> {
    text: &'t str,
    places: Vec<Range<usize>>,
}

impl<'t> Words<'t> {
    fn of(text: &'t str) -> Self {
        Self { text, places: LYRIC_WORD.all_in(text) }
    }

    fn word(&self, at: usize) -> &'t str {
        self.places.get(at).map_or("", |place| &self.text[place.clone()])
    }

    fn neighbors(&self, at: usize) -> String {
        format!("{}\0{}", plain(at.checked_sub(1).map_or("", |before| self.word(before))), plain(self.word(at + 1)))
    }

    fn context(&self, at: usize) -> String {
        format!("{}\0{}", self.neighbors(at), plain(self.word(at)))
    }

    /// The words a capital says something about: none in a copy with a capital on most words, as one in capitals or in title case
    /// has. German's nouns stay well under that.
    fn inside_sentences(&self) -> Vec<usize> {
        let inside = (1..self.places.len()).filter(|&at| is_inside_a_sentence(&self.text[self.places[at - 1].end..self.places[at].start]));
        let inside: Vec<usize> = inside.collect();
        let capitals = inside.iter().filter(|&&at| self.word(at).starts_with(char::is_uppercase)).count();
        if capitals * 5 > inside.len() * 2 { Vec::new() } else { inside }
    }
}

/// Whether what's between two words leaves the second inside a sentence: anything else, a line break, a full stop, an opening
/// bracket or quote, can start one, and then its capital says nothing.
fn is_inside_a_sentence(gap: &str) -> bool {
    gap == "-" || gap.chars().all(|letter| letter == ',' || is_blank(letter) && !matches!(letter, '\r' | '\n'))
}

fn plain(word: &str) -> String {
    word.chars().map(|letter| if letter == '’' { '\'' } else { lower(letter) }).collect()
}

impl Casing {
    pub(super) fn new(copies: &[String]) -> Self {
        let copies: Vec<Words> = copies.iter().map(|copy| Words::of(copy)).collect();
        let inside: Vec<(&Words, usize)> =
            copies.iter().flat_map(|copy| copy.inside_sentences().into_iter().map(move |at| (copy, at))).collect();
        let spellings = |key: fn(&Words, usize) -> String| {
            let mut spellings = Spellings::new();
            for &(copy, at) in &inside {
                let word = copy.word(at);
                let one = spellings.entry(key(copy, at)).or_insert_with(|| Some(word.to_string()));
                *one = one.take().filter(|one| one == word);
            }
            spellings
        };
        Self { by_word: spellings(|copy, at| copy.context(at)), between: spellings(|copy, at| copy.neighbors(at)) }
    }

    /// Letter for letter, so even timings which split a word keep their places.
    pub(super) fn applied(&self, text: &str) -> String {
        let words = Words::of(text);
        let mut cased = String::with_capacity(text.len());
        let mut from = 0;
        for (at, place) in words.places.iter().enumerate() {
            let word = words.word(at);
            let spelling = match self.by_word.get(&words.context(at)) {
                Some(spelling) => spelling.clone(),
                None => self.between.get(&words.neighbors(at)).and_then(|other| respelled(word, other.as_deref()?)),
            };
            let mut capitals = spelling.iter().flat_map(|spelling| spelling.chars());
            cased.push_str(&text[from..place.start]);
            cased.extend(word.chars().map(|letter| capitals.next().filter(|capital| capital.is_uppercase()).unwrap_or(letter)));
            from = place.end;
        }
        cased + &text[from..]
    }

    /// `lines` together, so a word's neighbors can be on the next line, each one as long as it was.
    pub(super) fn applied_to(&self, lines: &[String]) -> Vec<String> {
        let cased = self.applied(&lines.join("\n"));
        let mut letters = cased.chars();
        lines
            .iter()
            .map(|line| {
                let cased = letters.by_ref().take(line.chars().count()).collect();
                letters.next();
                cased
            })
            .collect()
    }
}

/// A name another copy, between the same words, spells a little otherwise: only its first letter says anything here.
fn respelled(word: &str, other: &str) -> Option<String> {
    if [word, other].into_iter().any(|word| length(word) > MOST_LETTERS) {
        return None;
    }
    let letters = |word: &str| plain(word).chars().collect::<Vec<char>>();
    let (one, two) = (letters(word), letters(other));
    let longest = one.len().max(two.len());
    let is_same = one.first() == two.first() && letters_apart(&one, &two) <= longest / LETTERS_PER_MISSPELLING;
    is_same.then(|| other.chars().take(1).collect())
}

/// How many letters to change, add or take away to make `one` into `other`.
fn letters_apart(one: &[char], other: &[char]) -> usize {
    let mut row: Vec<usize> = (0..=other.len()).collect();
    for (at, letter) in one.iter().enumerate() {
        let mut next = vec![at + 1];
        for (to, wanted) in other.iter().enumerate() {
            next.push((row[to + 1] + 1).min(next[to] + 1).min(row[to] + usize::from(letter != wanted)));
        }
        row = next;
    }
    row[other.len()]
}

/// Whether `words` are in capitals, nearly every letter that has them, as some sites keep a whole song.
pub(super) fn is_in_capitals(words: &str) -> bool {
    let cased: Vec<char> = words.chars().filter(|&letter| is_letter(letter) && lower(letter) != upper(letter)).collect();
    let capitals = cased.iter().filter(|letter| letter.is_uppercase()).count();
    cased.len() >= MIN_CASED_LETTERS && capitals * 10 >= cased.len() * 9
}

/// `line`, written in capitals, as a sentence is written: a capital to start it and each sentence in it, and I. Letter for
/// letter, so words timed one by one can be cut from it again.
pub(super) fn as_a_sentence(line: &str, has_dotless_i: bool) -> Vec<char> {
    let small_i = if has_dotless_i { 'ı' } else { 'i' };
    let mut letters: Vec<char> = line.chars().map(|letter| if letter == 'I' { small_i } else { lower(letter) }).collect();
    let mut starts = true;
    for at in 0..letters.len() {
        let letter = letters[at];
        let is_letter_at = |at: Option<usize>| at.and_then(|at| letters.get(at)).is_some_and(|&letter| is_letter(letter));
        let (is_first, is_last) = (!is_letter_at(at.checked_sub(1)), !is_letter_at(Some(at + 1)));
        if matches!(letter, '.' | '!' | '?') {
            starts = true;
        } else if is_letter(letter) && starts {
            letters[at] = if has_dotless_i && letter == 'i' { 'İ' } else { upper(letter) };
            starts = false;
        } else if letter == small_i && is_first && is_last {
            letters[at] = 'I';
        } else if letter == 'σ' && !is_first && is_last {
            letters[at] = 'ς';
        }
    }
    letters
}

/// Whether "I" is the capital of "ı" in `words`, and not of "i", as in Turkish: they have at least half as many of its own letters
/// as "I"s, more than the one "İstanbul" of a song in English.
pub(super) fn has_dotless_i(words: &str) -> bool {
    let own = words.chars().filter(|letter| matches!(letter, 'İ' | 'ı' | 'Ğ' | 'ğ' | 'Ş' | 'ş')).count();
    own > 0 && own * 2 >= words.matches('I').count()
}

fn is_capital_word(word: &[char]) -> bool {
    word.iter().any(|letter| letter.is_uppercase()) && !word.iter().any(|letter| letter.is_lowercase())
}

/// Whether a capital word is more than letters said one by one, as "I", "B-I-G" and "U.S.A." are.
fn is_said_whole(word: &[char]) -> bool {
    word.split(|sign| matches!(sign, '-' | '.')).any(|part| part.iter().filter(|&&letter| is_letter(letter)).count() > 1)
}

/// Which letters of a line are in its capital phrases: consecutive capital words, two of them more than letters. One alone can be a
/// name, as in "in LA I", and so can those of a list in a line, as in "the FBI, CIA and others".
fn capital_letters(line: &[char]) -> Vec<bool> {
    let mut words: Vec<Range<usize>> = Vec::new();
    let mut at = 0;
    for word in line.split(|&letter| is_space(letter)) {
        if !word.is_empty() {
            words.push(at..at + word.len());
        }
        at += word.len() + 1;
    }
    let mut capital = vec![false; line.len()];
    let of = |word: &Range<usize>| &line[word.clone()];
    for run in words.chunk_by(|word, next| is_capital_word(of(word)) && is_capital_word(of(next))) {
        let whole: Vec<&[char]> = run.iter().map(of).filter(|word| is_said_whole(word)).collect();
        let is_list = run.len() < words.len() && whole.iter().rev().skip(1).all(|word| word.ends_with(&[',']));
        let is_phrase = whole.len() > 1 && !is_list;
        for pair in run.windows(2).filter(|pair| is_phrase && pair.iter().any(|word| is_said_whole(of(word)))) {
            pair.iter().for_each(|word| capital[word.clone()].fill(true));
        }
    }
    capital
}

fn has_capital_phrase(line: &str) -> bool {
    capital_letters(&line.chars().collect::<Vec<char>>()).contains(&true)
}

pub(super) fn needs_sentence_case(words: &str) -> bool {
    is_in_capitals(words) || lines_of(words).any(has_capital_phrase)
}

/// `words` with what's in capitals in it as sentences are written: all of it when nearly all is, or else its capital phrases.
pub(super) struct SentenceCase {
    whole: bool,
    has_dotless_i: bool,
}

impl SentenceCase {
    pub(super) fn of(words: &str) -> Self {
        Self { whole: is_in_capitals(words), has_dotless_i: has_dotless_i(words) }
    }

    /// Whether a line has something to write otherwise.
    pub(super) fn changes(&self, line: &str) -> bool {
        self.whole || has_capital_phrase(line)
    }

    pub(super) fn applied(&self, line: &str) -> String {
        let sentence = as_a_sentence(line, self.has_dotless_i);
        if self.whole {
            return sentence.into_iter().collect();
        }
        let written: Vec<char> = line.chars().collect();
        let capital = capital_letters(&written);
        written
            .into_iter()
            .zip(sentence)
            .zip(capital)
            .map(|((written, sentence), capital)| if capital { sentence } else { written })
            .collect()
    }
}

/// What a copy can say of names: nothing when it's nearly all capitals, even when a contributor missed a letter, and nothing in
/// its capital phrases.
pub(super) fn case_evidence(copy: &str) -> String {
    if is_in_capitals(copy) {
        return String::new();
    }
    let evidence = lines_of(copy).map(|line| {
        if !line.contains(char::is_lowercase) {
            return String::new();
        }
        let letters: Vec<char> = line.chars().collect();
        let capital = capital_letters(&letters);
        letters.into_iter().zip(capital).map(|(letter, capital)| if capital { lower(letter) } else { letter }).collect()
    });
    evidence.collect::<Vec<String>>().join("\n")
}

/// `words` with their texts cut again from `line`, which has as many letters.
pub(super) fn with_texts_from(words: &[Word], line: &str) -> Vec<Word> {
    let mut letters = line.chars();
    words.iter().map(|word| Word { ms: word.ms, text: letters.by_ref().take(word.text.chars().count()).collect() }).collect()
}
