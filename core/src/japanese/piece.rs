//! A word as the dictionaries split a line, and what the rules ask of one.

use crate::kana::{is_kana, is_kanji, joined, two_kana};
use crate::text::{is_blank, is_digit, is_letter};

/// What gave a word its reading.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub(super) enum Reader {
    /// IPADIC, UniDic or JMdict.
    Dictionary,
    /// Crosstune's own rules: 二人 as ふたり, 側 as そば.
    Rules,
    /// The lyrics' own reading in brackets.
    Lyrics,
}

/// A word as a dictionary splits a line, with how it reads and what part of speech it is, in the dictionary's own terms.
#[derive(Clone, Debug, PartialEq, Eq)]
pub(super) struct Piece {
    pub(super) surface: String,
    pub(super) kana: String,
    pub(super) kind: String,
    pub(super) subkind: String,
    /// What it's listed under.
    pub(super) base: String,
    /// How it's said, when that's known: 先生, read せんせい, is said せんせー.
    pub(super) spoken: Option<String>,
    /// Where it ends in the line, in letters: the dictionaries' pieces are mixed by it. A word in old kana read as its spelling today has
    /// none, as nothing reads it after.
    pub(super) end: usize,
    /// Whether the dictionary has no reading for it.
    pub(super) is_unread: bool,
    pub(super) reader: Reader,
    /// Whether it was in old kana, and read as it's spelled today.
    pub(super) is_old: bool,
    pub(super) starts_copula: bool,
}

impl Piece {
    /// A word one of Crosstune's own rules reads.
    pub(super) fn ruled(surface: impl Into<String>, kana: impl Into<String>, kind: &str, subkind: &str) -> Self {
        let surface = surface.into();
        Self {
            base: surface.clone(),
            surface,
            kana: kana.into(),
            kind: kind.to_string(),
            subkind: subkind.to_string(),
            spoken: None,
            end: 0,
            is_unread: false,
            reader: Reader::Rules,
            is_old: false,
            starts_copula: false,
        }
    }

    /// The same read as it's written.
    pub(super) fn kana(kana: impl Into<String>, kind: &str, subkind: &str) -> Self {
        let kana = kana.into();
        Self::ruled(kana.clone(), kana, kind, subkind)
    }

    pub(super) fn listed_as(self, base: impl Into<String>) -> Self {
        Self { base: base.into(), ..self }
    }

    pub(super) fn ending_at(self, end: usize) -> Self {
        Self { end, ..self }
    }

    pub(super) fn by(self, reader: Reader) -> Self {
        Self { reader, ..self }
    }

    /// It read `kana` by Crosstune's own rules.
    pub(super) fn read(&self, kana: impl Into<String>) -> Self {
        Self { kana: kana.into(), spoken: None, reader: Reader::Rules, ..self.clone() }
    }

    /// The same as a word of another kind too.
    pub(super) fn read_as(&self, kana: impl Into<String>, kind: &str, subkind: &str) -> Self {
        Self { kind: kind.to_string(), subkind: subkind.to_string(), ..self.read(kana) }
    }

    /// It with the line's own letters, but the dictionary's reading.
    pub(super) fn written_as(self, surface: impl Into<String>) -> Self {
        Self { surface: surface.into(), ..self }
    }

    /// It, drawn out by the small vowels of `small`, said as long as they make it. Where its last kana and a small vowel would read as a
    /// sound of their own, とぅ as tu, the vowel is read full size: ありがとぅ is arigatou.
    pub(super) fn drawn_out_by(&self, small: &Self) -> Self {
        let sound = self.kana.chars().next_back().zip(small.kana.chars().next());
        let is_sound = sound.is_some_and(|(kana, vowel)| two_kana(kana, vowel).is_some());
        let drawn: String = if is_sound { small.kana.chars().map(full_size).collect() } else { small.kana.clone() };
        Self {
            surface: self.surface.clone() + &small.surface,
            kana: self.kana.clone() + &drawn,
            spoken: self.spoken.as_ref().map(|spoken| spoken.clone() + &drawn),
            end: small.end,
            ..self.clone()
        }
    }

    pub(super) fn length(&self) -> usize {
        length(&self.surface)
    }

    pub(super) fn start(&self) -> usize {
        self.end - self.length()
    }

    /// Where it is in the line.
    pub(super) fn place(&self) -> std::ops::Range<usize> {
        self.start()..self.end
    }

    pub(super) fn is(&self, kind: &str) -> bool {
        self.kind == kind
    }

    pub(super) fn is_one_of(&self, kinds: &[&str]) -> bool {
        kinds.contains(&self.kind.as_str())
    }

    pub(super) fn is_written(&self, surfaces: &[&str]) -> bool {
        surfaces.contains(&self.surface.as_str())
    }

    pub(super) fn is_listed_as(&self, bases: &[&str]) -> bool {
        bases.contains(&self.base.as_str())
    }

    pub(super) fn has_kanji(&self) -> bool {
        self.surface.contains(is_kanji)
    }

    /// Whether it has a letter or a digit in it, and isn't just a mark or a space.
    pub(super) fn is_word(&self) -> bool {
        self.surface.contains(is_word_letter)
    }

    /// Kanji the dictionary can't read.
    pub(super) fn is_unknown(&self) -> bool {
        self.is_unread && self.has_kanji()
    }

    /// Kanji, or the katakana after them, ニ or カナイ, that the dictionary can't read.
    pub(super) fn missed_kana(&self) -> bool {
        self.is_unread && self.surface.contains(|letter| is_kanji(letter) || matches!(letter, 'ァ'..='ヺ'))
    }

    /// A prefix or suffix of kanji with no word to be one of: a suffix fixes to a noun before it.
    pub(super) fn is_stray_affix(&self, before: Option<&Self>) -> bool {
        self.has_kanji() && (self.is("接頭詞") || (self.subkind == "接尾" && !before.is_some_and(Self::is_noun)))
    }

    /// A noun, a number in digits too, not a mark IPADIC calls one, ! or (.
    pub(super) fn is_noun(&self) -> bool {
        self.is("名詞") && self.is_word()
    }

    pub(super) fn is_number(&self) -> bool {
        matches!(self.subkind.as_str(), "数" | "数詞")
    }

    pub(super) fn is_pronoun(&self) -> bool {
        self.subkind == "代名詞" || self.is_written(&["君", "僕", "俺", "お前", "あなた"])
    }

    /// A verb or an adjective.
    pub(super) fn is_inflected(&self) -> bool {
        self.is_one_of(&["動詞", "形容詞"])
    }

    /// A particle or an auxiliary.
    pub(super) fn is_grammar(&self) -> bool {
        self.is_one_of(&["助詞", "助動詞"])
    }

    fn particle(&self) -> Option<&str> {
        match self.surface.as_str() {
            "は" => Some("わ"),
            "へ" => Some("え"),
            _ => None,
        }
        .filter(|_| self.is("助詞"))
    }

    /// How it's said, for romaji, so it's sung right: sensee, not sensei; the particles は and へ are wa and e.
    pub(super) fn said(&self) -> &str {
        let spoken = self.spoken.as_deref().filter(|_| !self.is("助詞"));
        self.particle().or(spoken).unwrap_or(&self.kana)
    }

    /// How it's typed, for romaji as a keyboard spells it: sensei; the particles still wa and e.
    pub(super) fn typed(&self) -> &str {
        self.particle().unwrap_or(&self.kana)
    }

    /// All katakana, long marks and all, as ダンサー.
    pub(super) fn is_katakana(&self) -> bool {
        joined(&self.surface, true).chars().all(is_katakana)
    }

    /// Whether it ends in kanji or katakana, as the first half of a compound does: 反対, サーバー, 日の丸.
    pub(super) fn ends_in_kanji_or_katakana(&self) -> bool {
        joined(&self.surface, true).chars().next_back().is_some_and(|letter| is_kanji(letter) || is_katakana(letter))
    }

    pub(super) fn first(&self) -> char {
        self.surface.chars().next().unwrap_or_default()
    }

    pub(super) fn last(&self) -> char {
        self.surface.chars().next_back().unwrap_or_default()
    }

    /// Its one letter, when it has just one.
    pub(super) fn only(&self) -> Option<char> {
        let mut letters = self.surface.chars();
        letters.next().filter(|_| letters.next().is_none())
    }
}

/// A word that stands where a line can go on from a pause: nothing, or a mark or a space.
pub(super) fn is_pause(piece: Option<&Piece>) -> bool {
    !piece.is_some_and(Piece::is_word)
}

fn is_katakana(letter: char) -> bool {
    matches!(letter, 'ァ'..='ヺ' | 'ー')
}

pub(super) fn is_word_letter(letter: char) -> bool {
    is_letter(letter) || is_digit(letter)
}

/// A letter a reading may be: kana, or the mark that draws one out, as in イェーガー.
pub(super) fn is_said(letter: char) -> bool {
    matches!(letter, 'ぁ'..='ゟ' | 'ヷ'..='ヺ' | 'ー')
}

/// A kana with its small ones full size: the kana after it.
pub(super) fn full_size(kana: char) -> char {
    char::from_u32(u32::from(kana) + 1).unwrap_or(kana)
}

pub(super) fn is_all_blank(text: &str) -> bool {
    text.chars().all(is_blank)
}

pub(super) fn length(text: &str) -> usize {
    text.chars().count()
}

/// A text without its last letters.
pub(super) fn without_last(text: &str, count: usize) -> &str {
    count.checked_sub(1).and_then(|at| text.char_indices().rev().nth(at)).map_or(if count == 0 { text } else { "" }, |(at, _)| &text[..at])
}

/// The last letters of a text.
pub(super) fn last_of(text: &str, count: usize) -> &str {
    &text[without_last(text, count).len()..]
}

/// A text without its first letters.
pub(super) fn without_first(text: &str, count: usize) -> &str {
    text.char_indices().nth(count).map_or("", |(at, _)| &text[at..])
}

/// The first letters of a text.
pub(super) fn first_of(text: &str, count: usize) -> &str {
    &text[..text.len() - without_first(text, count).len()]
}

/// The kana a text ends in.
pub(super) fn last_kana(text: &str) -> &str {
    &text[text.trim_end_matches(is_kana).len()..]
}

/// The piece `back` places before another.
pub(super) fn before(pieces: &[Piece], at: usize, back: usize) -> Option<&Piece> {
    at.checked_sub(back).and_then(|at| pieces.get(at))
}

/// The pieces from a place on, `count` at most.
pub(super) fn some_from(pieces: &[Piece], start: usize, count: usize) -> &[Piece] {
    let rest = pieces.get(start..).unwrap_or_default();
    &rest[..count.min(rest.len())]
}

/// What the pieces write.
pub(super) fn written(pieces: &[Piece]) -> String {
    pieces.iter().map(|piece| piece.surface.as_str()).collect()
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn a_text_is_cut_by_its_letters() {
        assert_eq!([0, 1, 2, 3].map(|count| without_last("あい", count)), ["あい", "あ", "", ""]);
        assert_eq!([0, 1, 2, 3].map(|count| last_of("あい", count)), ["", "い", "あい", "あい"]);
        assert_eq!([0, 1, 2, 3].map(|count| without_first("あい", count)), ["あい", "い", "", ""]);
        assert_eq!([0, 1, 2, 3].map(|count| first_of("あい", count)), ["", "あ", "あい", "あい"]);
    }
}
