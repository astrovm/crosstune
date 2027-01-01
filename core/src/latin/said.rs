//! Cyrillic and India's scripts as they're said. Written letter by letter with no marks, Russian's я, ж and ч would be "a", "z" and
//! "c", and they're "ya", "zh" and "ch". Hindi's श is "sh", and its words lose each a they aren't said with.

use crate::text::nfc;
use crate::transform::latin;
use std::collections::HashMap;
use std::sync::LazyLock;
use unicode_normalization::UnicodeNormalization;
use unicode_script::{Script, UnicodeScript};

/// Each letter as it's written in English: Russian's, with Ukrainian's and Belarusian's own; then Serbian's and Macedonian's, as
/// their own Latin alphabets write them; and those of Kazakh, Tatar, Bashkir, Ossetian, Tajik and others.
static CYRILLIC: LazyLock<HashMap<char, &str>> = LazyLock::new(|| {
    let written = [
        "аa бb вv гg дd еe ёyo жzh зz иi йy кk лl мm нn оo пp рr сs тt уu фf хkh цts чch шsh щshch ъ ыy ь эe юyu яya",
        "єye іi їyi ґg ўu",
        "ђd јj љlj њnj ћc џdz ѓg ќk ѕdz",
        "қk ҡk ғg ҕg ҙz ҫs ңn үu ұu һh ҳh ҷj җj өo әa ӕae",
    ];
    let in_two = |written: &'static str| {
        let mut letters = written.chars();
        Some((letters.next()?, letters.as_str()))
    };
    written.into_iter().flat_map(|alphabet| alphabet.split(' ')).filter_map(in_two).collect()
});

/// Hindi's, Punjabi's and Gujarati's words don't say all the a's their consonants are written with. Telugu's and Tamil's do.
const HINDI_LIKE: [Script; 3] = [Script::Devanagari, Script::Gurmukhi, Script::Gujarati];

/// How many letters a word can end in after its last vowel but one.
const LONGEST_END: usize = 6;
/// How many letters a consonant is written with.
const CONSONANTS: [usize; 2] = [1, 2];
const CONSONANT_AND_VOWEL: usize = 3;

/// Whether it's the script of Hindi or of another language of India.
pub(super) fn is_indic(script: Script) -> bool {
    HINDI_LIKE.contains(&script) || matches!(script, Script::Bengali | Script::Tamil | Script::Telugu | Script::Kannada | Script::Malayalam)
}

/// A line with its Cyrillic and Indic letters in Latin ones as they're said, a capital still a capital: "Щука" is "Shchuka".
pub(super) fn as_said(line: &str) -> String {
    // A letter and a mark that make another are that one: "и" with a breve is "й".
    let letters: Vec<char> = nfc(line).chars().flat_map(cyrillic).collect();
    let mut said = String::with_capacity(line.len());
    let mut at = 0;
    while let Some(&letter) = letters.get(at) {
        let script = letter.script();
        if is_indic(script) {
            // The word, with its vowel signs and joiners.
            let is_in_word = |letter: &&char| letter.script() == script || letter.script() == Script::Inherited;
            let word: String = letters[at..].iter().take_while(is_in_word).collect();
            said.push_str(&indic(&latin(&word), HINDI_LIKE.contains(&script)));
            at += word.chars().count();
        } else {
            said.push(letter);
            at += 1;
        }
    }
    said
}

/// A letter as it's said, if it's a Cyrillic one: none for ь. Any other is itself.
fn cyrillic(letter: char) -> Vec<char> {
    let small = letter.to_lowercase().next().unwrap_or(letter);
    // One with a mark that has none of its own is read without it, as Tajik's ӣ.
    let latin = CYRILLIC.get(&small).or_else(|| CYRILLIC.get(&std::iter::once(small).nfd().next()?));
    let Some(latin) = latin else { return vec![letter] };
    let mut said: Vec<char> = latin.chars().collect();
    if small != letter
        && let Some(first) = said.first_mut()
    {
        first.make_ascii_uppercase();
    }
    said
}

fn is_vowel(letter: char) -> bool {
    "aāiīuūeēoō".contains(letter)
}

/// A consonant alone, or with the h it's said with a breath by.
fn is_consonant(letters: &[char]) -> bool {
    match letters {
        [letter] => "kgġṅcjñṭḍṇtdnpbmyrlvśṣshṛqzf".contains(*letter),
        [letter, 'h'] => "kgcjṭḍtdpbṛ".contains(*letter),
        _ => false,
    }
}

/// An Indic word, as ICU writes its letters, the way it's said and typed.
fn indic(letters: &str, is_hindi_like: bool) -> String {
    let mut word: Vec<char> = letters.chars().collect();
    if is_hindi_like {
        // A word ending in a consonant's own a, after another vowel, isn't said with it: pyāra is pyār.
        let end = word.iter().rev().skip(1).take_while(|&&letter| !is_vowel(letter)).count();
        if word.last() == Some(&'a') && (1..=LONGEST_END).contains(&end) && end + 1 < word.len() {
            word.pop();
        }
        // Nor is one between a vowel's consonant and the next's, taken from the end, as each one taken changes the next:
        // samajhanā is samajhnā, not samjhnā.
        let mut said = Vec::new();
        while let Some(letter) = word.pop() {
            let next: Vec<char> = said.iter().rev().take(CONSONANT_AND_VOWEL).copied().collect();
            if letter != 'a' || !is_unsaid(&word, &next) {
                said.push(letter);
            }
        }
        word = said.into_iter().rev().collect();
    }
    let mut word: String = word.into_iter().collect();
    if is_hindi_like {
        // ड़ is typed d, as in "Ud Chala"; ऋ is ri, as in "kripa".
        word = word.replace('ṛ', "d").replace("r\u{325}", "ri");
    }
    let typed = [("c", "ch"), ("ś", "sh"), ("ṣ", "sh"), ("ṁm", "mm"), ("ṁp", "mp"), ("ṁb", "mb"), ("ṁ", "n"), ("m\u{310}", "n")];
    typed.into_iter().fold(word, |word, (letter, typed)| word.replace(letter, typed))
}

/// Whether an a between these is a consonant's own between a vowel's consonant and one with a vowel of its own.
fn is_unsaid(before: &[char], after: &[char]) -> bool {
    let ends_in_vowel = |letters: &[char]| letters.last().is_some_and(|&letter| is_vowel(letter));
    let follows_a_vowel =
        |(vowel, consonant): (&[char], &[char])| is_consonant(consonant) && ends_in_vowel(vowel.strip_suffix(&['ṁ']).unwrap_or(vowel));
    let has_a_vowel =
        |(consonant, rest): (&[char], &[char])| is_consonant(consonant) && rest.first().is_some_and(|&letter| is_vowel(letter));
    CONSONANTS.into_iter().filter_map(|length| before.split_at_checked(before.len().checked_sub(length)?)).any(follows_a_vowel)
        && CONSONANTS.into_iter().filter_map(|length| after.split_at_checked(length)).any(has_a_vowel)
}
