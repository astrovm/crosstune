//! Lyrics in Latin letters: Korean as it's sung, and Russian, Ukrainian and the rest written in Cyrillic letter by letter. Worked
//! out here, so nothing is sent. Japanese and Chinese need dictionaries, which only the Android app has.

mod cyrillic;

use crate::hangul::{is_hangul, is_syllable, romaja};
use crate::kana::{is_han, is_kana};
use crate::text::{is_letter, is_name_letter};

/// A script that can be written in Latin letters here.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum Script {
    Korean,
    Cyrillic,
}

/// The script a song's lines are in, when it can be written in Latin letters here: Korean for any Hangul, though its loose
/// letters, as a laugh's ㅋㅋ, don't make a song in Cyrillic Korean, and Cyrillic when most of the letters are, so a Russian word in
/// an English song doesn't make it Russian. As the Android app reads letters, a fancy one, 𝐋, is none. Any kana is Japanese, and any kanji with no Hangul Chinese.
#[must_use]
pub fn script_of(lines: &[String]) -> Option<Script> {
    let has = |is_one: fn(char) -> bool| lines.iter().any(|line| line.contains(is_one));
    if has(is_kana) {
        return None;
    }
    if has(is_syllable) {
        return Some(Script::Korean);
    }
    let letters = || lines.iter().flat_map(|line| line.chars()).filter(|letter| is_letter(*letter) && *letter <= '\u{ffff}');
    let is_mostly = letters().filter(|letter| cyrillic::is_cyrillic(*letter)).count() * 2 > letters().count();
    if is_mostly && !has(is_han) {
        return Some(Script::Cyrillic);
    }
    has(is_hangul).then_some(Script::Korean)
}

/// A line of a song in Latin letters, or none for one that already is, as an English one in a Korean song, or has nothing to say.
#[must_use]
pub fn latin_line(line: &str, script: Script) -> Option<String> {
    let latin = match script {
        Script::Korean => romaja(line),
        Script::Cyrillic => cyrillic::in_latin(line),
    };
    let letters = |text: &str| text.chars().filter(|letter| is_name_letter(*letter)).collect::<String>().to_lowercase();
    (!latin.is_empty() && letters(&latin) != letters(line)).then_some(latin)
}

/// Whether a line is Korean, which breaks only between its words: a word split between two syllables reads as two. Not one with
/// kana or kanji in it, as those break between characters.
#[must_use]
pub fn is_korean(line: &str) -> bool {
    line.contains(is_hangul) && !line.contains(|letter| is_kana(letter) || is_han(letter))
}

#[cfg(test)]
mod tests;
