//! Where Thai's words start, as it's written without spaces between them: as ICU finds them, by a list of words.

use crate::text::is_digit;
use std::sync::LazyLock;

/// In the order of their letters.
static WORDS: LazyLock<Vec<&str>> =
    LazyLock::new(|| include_str!("../data/thai-words.txt").lines().filter(|line| !line.starts_with('#')).collect());

/// Fewer letters than this are one word.
const TWO_WORDS: usize = 4;
/// A word shorter than this takes what follows it that is no word, if that starts like one for fewer letters than this.
const SHORT: usize = 3;
/// What says a word is cut short, and what says it's said twice: both are part of it.
const CUT_SHORT: char = 'ฯ';
const SAID_TWICE: char = 'ๆ';

fn is_thai(letter: char) -> bool {
    matches!(letter, 'ก'..='ฺ' | 'เ'..='๎')
}

/// One written over or under the letter before it.
fn is_mark(letter: char) -> bool {
    matches!(letter, 'ั' | 'ิ'..='ฺ' | '็'..='๎')
}

fn can_start_a_word(letter: char) -> bool {
    matches!(letter, 'ก'..='ฮ' | 'เ'..='ไ')
}

fn can_end_a_word(letter: char) -> bool {
    !matches!(letter, 'ั' | 'เ'..='ไ')
}

/// Each place in the text a word starts at, other than where Thai itself does.
pub(crate) fn word_starts(text: &[char]) -> Vec<usize> {
    let mut starts = Vec::new();
    let mut at = 0_usize;
    for chunk in text.chunk_by(|one, next| is_thai(*one) == is_thai(*next)) {
        // Marks with no letter or digit to be on are apart from the words.
        let has_base = at.checked_sub(1).is_some_and(|before| is_digit(text[before]));
        let marks = chunk.iter().take_while(|&&letter| is_mark(letter) && !has_base).count();
        let thai = &chunk[marks..];
        let first = at + marks;
        at += chunk.len();
        if marks > 0 && !thai.is_empty() {
            starts.push(first);
        }
        if thai.len() >= TWO_WORDS && is_thai(thai[0]) {
            let mut next = word_end(thai, 0);
            while next < thai.len() {
                starts.push(first + next);
                next = word_end(thai, next);
            }
        }
    }
    starts
}

/// What the list has at the start of a text.
struct Found {
    /// How long each word there is, the shortest first.
    words: Vec<usize>,
    /// How many letters were read until no word goes on so, that one too.
    read: usize,
}

fn words_at(text: &[char]) -> Found {
    let mut found = Vec::new();
    let mut words = WORDS.as_slice();
    let mut said = String::new();
    for (at, letter) in text.iter().enumerate() {
        said.push(*letter);
        let first = words.partition_point(|word| *word < said.as_str());
        words = &words[first..];
        words = &words[..words.partition_point(|word| word.starts_with(&said))];
        match words.first() {
            None => return Found { words: found, read: at + 1 },
            Some(word) if word.len() == said.len() => found.push(at + 1),
            Some(_) => {}
        }
    }
    Found { words: found, read: text.len() }
}

fn has_word(text: &[char]) -> bool {
    !words_at(text).words.is_empty()
}

/// How long the word at the start of `text` is: of those in the list, the longest that leaves two more words after it, or one,
/// or the longest. None is 0.
fn best_word(text: &[char]) -> usize {
    let words = words_at(text).words;
    let longest = words.last().copied().unwrap_or(0);
    if longest == text.len() {
        return longest;
    }
    let mut best = longest;
    for &word in words.iter().rev() {
        let rest = &text[word..];
        let next = words_at(rest).words;
        if let Some(&second) = next.last() {
            best = word;
            if second == rest.len() || next.iter().any(|&second| has_word(&rest[second..])) {
                break;
            }
        }
    }
    best
}

/// Where the word that starts `at` ends.
fn word_end(text: &[char], at: usize) -> usize {
    let word = best_word(&text[at..]);
    let mut end = at + word;
    if end < text.len() && word < SHORT {
        let next = words_at(&text[end..]);
        if next.words.is_empty() && (word == 0 || next.read < SHORT) {
            end += 1;
            while end < text.len() && !(can_end_a_word(text[end - 1]) && can_start_a_word(text[end]) && has_word(&text[end..])) {
                end += 1;
            }
        }
    }
    end += text[end..].iter().take_while(|&&letter| is_mark(letter)).count();
    if !has_word(&text[end..]) {
        if text.get(end) == Some(&CUT_SHORT) && !matches!(text[end - 1], CUT_SHORT | SAID_TWICE) {
            end += 1;
        }
        if text.get(end) == Some(&SAID_TWICE) && text[end - 1] != SAID_TWICE {
            end += 1;
        }
    }
    end
}

#[cfg(test)]
mod tests {
    use super::word_starts;

    fn split(text: &str) -> String {
        let letters: Vec<char> = text.chars().collect();
        let starts = word_starts(&letters);
        letters.iter().enumerate().flat_map(|(at, letter)| starts.contains(&at).then_some('|').into_iter().chain([*letter])).collect()
    }

    /// As ICU splits each.
    #[test]
    fn words_are_told_apart() {
        for words in [
            "ฉัน|รัก|เธอ",
            "ฝน|ตกหนัก ไป|ไหน|มา, baby 2",
            "คน|ธรรมดา|คน|หนึ่ง",
            "นก|แก้ว|นก|ขุนทอง",
            "อมร|รัตนโกสินทร์",
            // The longest the list has, when nothing that follows says otherwise.
            "ตากลม",
            "มากกว่า",
            "ไป|กรุง|เท",
            // Fewer than four letters are one word.
            "กกก",
            "กก|กก",
            // What's in no list is with a short word before it, and up to the next word there is.
            "ฮฮฮฮฮฮ|รัก",
            "ไปฮฮฮฮ|รัก",
            "ไปฮฮ",
            "รัก|ฮฮ",
            // The list's "ฯลฯ", for "and so on", isn't looked for there, as no word starts with its sign.
            "ฮฮฮฮฯลฯ|รัก",
            // The signs for a word cut short and for one said twice go with it, once each.
            "กรุงเทพฯ",
            "กรุงเทพ|ฯลฯ",
            "ต่างๆ|นานา",
            "สวยๆ|ๆ",
            "กรุง|เทพฯๆ|ดี",
            "รักฯๆ",
            "รักฯ|ฯ",
            "ข้างๆ|ๆ",
            "ข้างๆ|ฯๆ",
            "กรุง|เทพฯ|ฯ",
            "ฯฯฯฯ|รัก",
            // A mark is never first in a word, unless there's nothing for it to be on.
            "เธอ็|ไป",
            "ั|รัก|เธอ",
            "๑ัรัก|เธอ",
        ] {
            assert_eq!(split(&words.replace('|', "")), words);
        }
    }
}
