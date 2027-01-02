//! What script words are in, and words in Latin letters that are another language's, read out.

use crate::hangul::is_hangul;
use crate::kana::{is_han, is_only_japanese};
use crate::pattern::{Pattern, pattern};
use crate::text::is_blank;
use std::collections::HashMap;
use std::sync::LazyLock;

/// A script words are said in other letters than they're written with.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum Script {
    Japanese,
    Chinese,
    Korean,
}

/// The script `lines` are in: any kana is Japanese, as Japanese mixes kana with kanji, which Chinese never does.
pub(super) fn script_of<'l>(lines: impl Iterator<Item = &'l str> + Clone) -> Option<Script> {
    let has = |is: fn(char) -> bool| lines.clone().any(|line| line.contains(is));
    if has(is_only_japanese) {
        Some(Script::Japanese)
    } else if has(is_hangul) {
        Some(Script::Korean)
    } else {
        has(is_han).then_some(Script::Chinese)
    }
}

/// Whether any of it is written in Japanese: kana, or the kanji Japanese shares with Chinese.
pub(super) fn has_japanese(text: &str) -> bool {
    text.contains(|letter: char| matches!(letter, '\u{3040}'..='\u{30ff}' | '\u{4e00}'..='\u{9fff}'))
}

pub(super) fn has_hangul(text: &str) -> bool {
    text.contains(|letter: char| matches!(letter, '가'..='힣'))
}

pub(super) fn has_latin(text: &str) -> bool {
    text.contains(|letter: char| letter.is_ascii_alphabetic())
}

/// A word that could be Japanese in Latin letters: syllables like "ka", "shi", "tsu", "n", and doubled consonants. Each letter
/// is read in one way only, here and below: with two, a made-up word of 40 letters would be read in a million.
static ROMAJI_WORD: LazyLock<Pattern> =
    LazyLock::new(|| pattern(r"(?:(?:ch|sh|ts|y(?=y)|[kgsztdnhbpmrwfj])?y?[aiueo]|n(?![aiueoy])|([kstpgdbc])(?=\1))+"));
/// Little words Japanese can't do without, which English rarely uses.
const ROMAJI_PARTICLES: [&str; 15] =
    ["ni", "wa", "ga", "wo", "de", "mo", "kara", "made", "yo", "ne", "dake", "kimi", "boku", "watashi", "anata"];

/// A word that could be Korean in Latin letters: syllables like "geu", "saek", "ttae", "jeong". A second vowel is a syllable of
/// its own, and a consonant before a vowel starts one.
static KOREAN_WORD: LazyLock<Pattern> = LazyLock::new(|| {
    pattern(
        r"(?:(?:kk|tt|pp|ss|jj|ch|[gkndtrlmbpsjh])?(?:y[aeou]|w[aeio]|[aeiou])(?:(?:ng|[nlmgbd]|([ktps])(?!\1[aeiouwy]))(?![aeiouwy]))?)+",
    )
});
/// Little words Korean songs can't do without, which other languages rarely use.
const KOREAN_LITTLE_WORDS: [&str; 24] = [
    "neon", "nan", "nal", "neol", "nae", "naega", "naege", "nega", "neoui", "neoreul", "nareul", "naneun", "neoneun", "geu", "geudae",
    "uri", "wae", "mwo", "dasi", "jigeum", "ige", "jeongmal", "neomu", "hamkke",
];

/// More letters than any word has.
const LONGEST_WORD: usize = 100;

/// What `words` are in, when they're Japanese or Korean written in Latin letters, and Japanese first, when they'd read as either:
/// most words read as its syllables, and its little words show up again and again. English has a few such words, never that many.
/// Hindi and Indonesian read as Korean syllables too, but never use those words.
pub(super) fn romanized_script(words: &str) -> Option<Script> {
    if has_japanese(words) {
        return None;
    }
    let words_in_latin = words.to_lowercase();
    let all: Vec<&str> = words_in_latin.split(|letter: char| !matches!(letter, 'a'..='z' | '\'')).filter(|word| !word.is_empty()).collect();
    let reads_as = |syllables: &Pattern, little: &[&str]| {
        all.iter().filter(|word| little.contains(word)).count() >= 3
            && all.iter().filter(|word| word.len() <= LONGEST_WORD && syllables.is_all(word)).count() * 20 >= all.len() * 9
    };
    if reads_as(&ROMAJI_WORD, &ROMAJI_PARTICLES) {
        Some(Script::Japanese)
    } else if !has_hangul(words) && reads_as(&KOREAN_WORD, &KOREAN_LITTLE_WORDS) {
        Some(Script::Korean)
    } else {
        None
    }
}

/// Kanji as China writes them, each with Japan's own. Each of China's is one Japan doesn't write, but for 仆 and 梦, which Japan
/// only has for an old word and an old form, and Chinese sites write for 僕 and 夢.
static JAPANS_KANJI: LazyLock<HashMap<char, char>> = LazyLock::new(|| {
    let (_, pairs) = include_str!("../../data/japans-kanji.txt").split_once('\n').unwrap_or_default();
    let letters: Vec<char> = pairs.trim().chars().collect();
    letters.as_chunks().0.iter().map(|&[chinas, japans]| (chinas, japans)).collect()
});

/// `text` with China's kanji as Japan's, one for one, so its timings stay where they were.
pub(super) fn in_japans_kanji(text: &str) -> String {
    text.chars().map(|letter| JAPANS_KANJI.get(&letter).copied().unwrap_or(letter)).collect()
}

/// A line of a Japanese song as Japan writes it, when a Chinese site wrote it China's way: kanji Japan doesn't use, as 间 or 仆,
/// as Japan's own, 間 and 僕, and the comma Chinese ends a line with, "，", left off.
pub(super) fn as_japan_writes(line: &str) -> String {
    let mut written = in_japans_kanji(line);
    if let Some(ended) = written.trim_end_matches(is_blank).strip_suffix('，') {
        written.truncate(ended.trim_end_matches(is_blank).len());
    }
    written
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn words_in_latin_letters_are_japanese_when_nearly_half_read_so() {
        // Nine words that read as its syllables, three of them its little words, among others that don't.
        let words = |others: usize| format!("kimi wa boku no sora wo miru yume kaze{}", " strength".repeat(others));
        assert_eq!(romanized_script(&words(11)), Some(Script::Japanese));
        assert_eq!(romanized_script(&words(12)), None);
        // A tenth that does counts, unless it's longer than any word.
        let long = |letters: usize| format!("{} {}", words(12), "a".repeat(letters));
        assert_eq!(romanized_script(&long(100)), Some(Script::Japanese));
        assert_eq!(romanized_script(&long(101)), None);
        assert_eq!(romanized_script(&long(1_000_000)), None);
    }

    #[test]
    fn a_word_reads_by_its_syllables() {
        let reads = |word: &str| (ROMAJI_WORD.is_all(word), KOREAN_WORD.is_all(word));
        for (word, japanese, korean) in [
            ("yoru", true, true),
            ("kitte", true, true),
            ("tsuki", true, false),
            ("shinpai", true, false),
            ("yya", true, false),
            ("kk", false, false),
            ("saranghae", false, true),
            ("ttae", true, true),
            ("jjaeng", false, true),
            ("neoreul", false, true),
            ("wae", true, true),
            ("annyeong", false, true),
            ("kkakka", true, true),
            ("strength", false, false),
        ] {
            assert_eq!(reads(word), (japanese, korean), "{word}");
        }
    }

    /// Read in two ways at each syllable, a word that doesn't fit at its end would take until the pattern gives up.
    #[test]
    fn a_made_up_word_is_read_at_once() {
        for syllable in ["ya", "ka", "na", "aka", "kka", "akk", "nga", "ang", "ae", "yae", "tsu", "nn"] {
            let word = format!("{}x", syllable.repeat(33));
            assert!(!ROMAJI_WORD.gives_up(&word) && !KOREAN_WORD.gives_up(&word), "{syllable}");
        }
    }
}
