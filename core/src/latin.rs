//! Lyrics in Latin letters: Korean as it's sung, Chinese in pinyin, and Cyrillic, Greek, Arabic, Hebrew, Thai and India's scripts
//! letter by letter. Japanese needs a dictionary, as [`crate::japanese`] has it.

mod said;

use crate::hangul::{is_hangul, is_syllable, romaja};
use crate::kana::{is_han, is_kana, is_only_japanese};
use crate::readings::{Ruby, together};
use crate::text::{is_letter, is_name_letter, normalize, trim};
use crate::transform;
use unicode_script::UnicodeScript;

/// A script that can be written in Latin letters here.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum Script {
    Japanese,
    Korean,
    Chinese,
    Cyrillic,
    Greek,
    Arabic,
    Hebrew,
    /// Hindi's and the others of India.
    Indic,
    Thai,
}

/// The script a song's lines are in, when it can be written in Latin letters here: any kana is Japanese, any Hangul Korean and any
/// kanji with neither Chinese. Another is the song's when most of the letters are in it, so a Russian word in an English song
/// doesn't make it Russian, and loose Hangul letters, as a laugh's ㅋㅋ, don't make a song in another script Korean.
#[must_use]
pub fn script_of(lines: &[String]) -> Option<Script> {
    let has = |is_one: fn(char) -> bool| lines.iter().any(|line| line.contains(is_one));
    if has(is_only_japanese) {
        return Some(Script::Japanese);
    }
    let (is_korean, has_han) = (has(is_hangul), has(is_han));
    if is_korean && (has_han || has(is_syllable)) {
        return Some(Script::Korean);
    }
    if has_han {
        return Some(Script::Chinese);
    }
    mostly_in(lines).or(is_korean.then_some(Script::Korean))
}

/// The script more than half the letters are in, of those that take one. As the Android app reads letters, a fancy one, 𝐋, is none.
fn mostly_in(lines: &[String]) -> Option<Script> {
    let letters = lines.iter().flat_map(|line| line.chars()).filter(|letter| is_letter(*letter) && *letter <= '\u{ffff}');
    let scripts: Vec<Option<Script>> = letters.map(script_of_letter).collect();
    let is_most = |script: &Script| scripts.iter().filter(|one| **one == Some(*script)).count() * 2 > scripts.len();
    [Script::Cyrillic, Script::Greek, Script::Arabic, Script::Hebrew, Script::Indic, Script::Thai].into_iter().find(is_most)
}

fn script_of_letter(letter: char) -> Option<Script> {
    match letter.script() {
        unicode_script::Script::Cyrillic => Some(Script::Cyrillic),
        unicode_script::Script::Greek => Some(Script::Greek),
        unicode_script::Script::Arabic => Some(Script::Arabic),
        unicode_script::Script::Hebrew => Some(Script::Hebrew),
        unicode_script::Script::Thai => Some(Script::Thai),
        script => said::is_indic(script).then_some(Script::Indic),
    }
}

/// A line of a song in Latin letters, or none for one that already is, as an English one in a Korean song, or has nothing to say. One
/// in Japanese has none here.
#[must_use]
pub fn latin_line(line: &str, script: Script) -> Option<String> {
    let latin = match script {
        Script::Japanese => String::new(),
        Script::Korean => romaja(line),
        Script::Chinese => pinyin(line),
        _ => trim(&transform::plain_latin(&said::as_said(line))).to_string(),
    };
    (!latin.is_empty() && !is_same(&latin, line)).then_some(latin)
}

/// Whether a line in Latin letters is the line as written: an English one in a Korean song isn't written out again.
pub(crate) fn is_same(latin: &str, line: &str) -> bool {
    let letters = |text: &str| text.chars().filter(|letter| is_name_letter(*letter)).collect::<String>().to_lowercase();
    letters(latin) == letters(line)
}

/// A line in Chinese as it's said, in pinyin: "我听见" as "wǒ tīng jiàn".
pub(crate) fn pinyin(line: &str) -> String {
    trim(&transform::pinyin(&with_bopomofo(line))).to_string()
}

/// The line with each of its characters' pinyin over it.
pub(crate) fn pinyin_over(line: &str) -> Vec<Ruby> {
    let part = |letter: char| {
        let text = letter.to_string();
        if is_han(letter) { Ruby::read(text.clone(), transform::pinyin(&text)) } else { Ruby::plain(text) }
    };
    let said = with_bopomofo(line);
    together(line.chars().zip(said.chars()).map(|(letter, said)| if said == letter { part(letter) } else { Ruby::plain(letter) }))
}

/// Bopomofo is a reading already, so it's left as it's said, and so is a 一 next to it, which is its ㄧ.
fn with_bopomofo(line: &str) -> String {
    let letters: Vec<char> = line.chars().collect();
    let is_spelled = |at: Option<usize>| at.and_then(|at| letters.get(at)).is_some_and(|&letter| is_bopomofo(letter));
    let said = letters.iter().enumerate().map(|(at, &letter)| {
        let is_i = letter == '一' && (is_spelled(at.checked_sub(1)) || is_spelled(Some(at + 1)));
        if is_i { 'ㄧ' } else { letter }
    });
    said.collect()
}

/// A bopomofo letter, or a tone mark written with them.
fn is_bopomofo(letter: char) -> bool {
    matches!(letter, 'ㄅ'..='ㄯ' | 'ㆠ'..='ㆿ' | 'ˊ' | 'ˇ' | 'ˋ' | '˙')
}

/// A text's Chinese in the letters it's typed with, "晴天" as "qingtian", or none when it has none.
pub(crate) fn pinyin_letters(text: &str) -> Option<String> {
    let chinese: String = text.chars().filter(|letter| is_han(*letter)).collect();
    (!chinese.is_empty()).then(|| normalize(&transform::pinyin(&chinese)))
}

/// Whether a line is Korean, which breaks only between its words: a word split between two syllables reads as two. Not one with
/// kana or kanji in it, as those break between characters.
#[must_use]
pub fn is_korean(line: &str) -> bool {
    line.contains(is_hangul) && !line.contains(|letter| is_kana(letter) || is_han(letter))
}

#[cfg(test)]
mod tests;
