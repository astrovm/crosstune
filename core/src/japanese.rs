//! Japanese, read with a dictionary: its words, how each is said, and where that goes over its kanji.

mod cuts;
mod dictionary;
mod furigana;
mod given;
mod nanda;
mod numbers;
mod old_kana;
mod old_spelling;
mod phrases;
mod piece;
mod search;
mod shifted;
#[cfg(any(test, feature = "japanese"))]
mod shipped;
mod small_kana;
#[cfg(test)]
mod tests;
mod together;
mod words;

pub use dictionary::Dictionary;
#[cfg(any(test, feature = "japanese"))]
pub use shipped::shipped;

use crate::kana::Joined;
use crate::latin::is_same;
use crate::readings::{Ruby, together};
use crate::text::is_space;
use old_kana::OldKana;
use piece::{Piece, first_of};
use small_kana::Splitter;
use std::borrow::Cow;
use std::collections::{HashMap, HashSet};

macro_rules! lists {
    ($($name:literal)*) => { [$(($name, include_bytes!(concat!("../../app/src/main/resources/com/astrovm/crosstune/", $name)).len())),*] };
}

/// The word lists, which the Android app has too, and how long each is, which one cut short isn't.
const LISTS: [(&str, usize); 4] = lists!("old-kana.txt" "jmdict-readings.txt" "shifted-words.txt" "common-split-words.txt");

/// All it's read from, by name: IPADIC's files and the lists.
pub fn files() -> impl Iterator<Item = &'static str> {
    dictionary::FILES.into_iter().chain(LISTS.map(|(name, _)| name))
}

/// How a line reads.
#[derive(Clone, Debug, PartialEq, Eq)]
pub struct Reading {
    /// The line in parts, with their kana over its kanji.
    pub parts: Vec<Ruby>,
    /// The line in Latin letters as it's said, sensee, and as a keyboard has it typed, sensei, with を as wo. Both are blank when it's in
    /// them already, as an English one is.
    pub said: String,
    pub typed: String,
}

/// A line as written, and as the dictionaries read it: with its kanji in the forms and its digits in the letters they know. Both are as
/// long.
#[derive(Clone, Copy)]
struct Line<'l> {
    written: &'l [char],
    text: &'l [char],
}

/// Reads Japanese.
pub struct Japanese {
    splitter: Splitter,
    /// UniDic, where there's one: it knows better than IPADIC in places.
    unidic: Option<Dictionary>,
    /// Words JMdict reads one way only and the dictionaries read another, 体中 からだじゅう for からだちゅう.
    listed: HashMap<String, String>,
    /// JMdict's nouns in -ae with their written form, おまえ and お前.
    shifted_nouns: HashMap<String, String>,
    /// Its kana adjectives IPADIC can lack, うざい.
    shifted_adjectives: HashSet<String>,
    /// The verbs common enough for a split to be theirs.
    split_words: HashSet<String>,
}

/// The most letters read at once: the rules look back over all there is before a word, and no line is sung as long.
const AT_ONCE: usize = 200;

/// A line as it's read, a part at a time when it's longer than any song's, each up to a pause if it has one.
fn at_once(line: &str) -> Vec<&str> {
    let mut parts = Vec::new();
    let mut rest = line;
    while rest.len() > first_of(rest, AT_ONCE).len() {
        let most = first_of(rest, AT_ONCE);
        let paused = most.trim_end_matches(|letter| !is_space(letter) && !"、。！？!?".contains(letter));
        let part = if paused.is_empty() { most } else { paused };
        parts.push(part);
        rest = &rest[part.len()..];
    }
    parts.push(rest);
    parts
}

/// Kanji in their old forms, each before its new one, as lyrics keep them for their feel.
const NEW_FORMS: &str = "燈灯戀恋櫻桜聲声體体國国學学氣気會会來来晝昼黑黒發発傳伝實実廣広獨独歸帰圓円驛駅舊旧\
    樂楽萬万與与爭争戰戦繪絵戲戯聽聴譯訳變変邊辺鐵鉄靜静顏顔惠恵濱浜擧挙寫写對対數数斷断曉暁歡歓歲歳殘残滿満\
    燒焼爲為畫画當当盡尽眞真禮礼經経綠緑總総續続處処號号螢蛍觀観讀読豐豊賣売輕軽辭辞醉酔黃黄齒歯淚涙";

/// A kanji in the form the dictionaries know: 恋 for 戀.
fn new_form(kanji: char) -> char {
    let mut forms = NEW_FORMS.chars();
    while let (Some(old), Some(new)) = (forms.next(), forms.next()) {
        if old == kanji {
            return new;
        }
    }
    kanji
}

fn pairs(file: &str) -> impl Iterator<Item = (String, String)> {
    lines(file).filter_map(|line| line.split_once('\t')).map(|(word, other)| (word.to_string(), other.to_string()))
}

fn lines(file: &str) -> impl Iterator<Item = &str> {
    file.lines().filter(|line| !line.starts_with('#'))
}

impl Japanese {
    /// Reads with IPADIC and the lists, which `file` gives by their names in [`files`]. None when one is missing, cut short or no such file.
    pub fn open(mut file: impl FnMut(&str) -> Option<Cow<'static, [u8]>>) -> Option<Self> {
        let mut list = |(name, length)| String::from_utf8(file(name)?.into_owned()).ok().filter(|list| list.len() == length);
        let [old_kana, listed, shifted, split] = LISTS.map(&mut list);
        let shifted = shifted?;
        Some(Self {
            listed: pairs(&listed?).collect(),
            shifted_nouns: pairs(&shifted).collect(),
            shifted_adjectives: lines(&shifted).filter_map(|line| line.strip_prefix('~')).map(str::to_string).collect(),
            split_words: lines(&split?).map(str::to_string).collect(),
            splitter: Splitter { words: OldKana::read(&old_kana?), dictionary: Dictionary::open(file)? },
            unidic: None,
        })
    }

    /// Reads with UniDic too.
    #[must_use]
    pub fn with(self, unidic: Dictionary) -> Self {
        Self { unidic: Some(unidic), ..self }
    }

    /// How a line reads.
    #[must_use]
    pub fn read(&self, line: &str) -> Reading {
        let (mut pieces, mut parts) = (Vec::new(), Vec::new());
        for line in at_once(line) {
            let given = given::readings(line);
            let read = self.line_pieces(line, &given);
            parts.extend(given::with(read.iter().flat_map(words::rubied).collect(), &given));
            pieces.extend(read);
        }
        let said = Some(words::in_latin(&pieces, false)).filter(|said| !is_same(said, line));
        Reading {
            parts: together(parts),
            typed: said.as_ref().map_or(String::new(), |_| words::in_latin(&pieces, true)),
            said: said.unwrap_or_default(),
        }
    }

    fn line_pieces(&self, line: &str, given: &[given::Given]) -> Vec<Piece> {
        let pieces = self.pieces(&given::without(line, given));
        self.read_as_given(self.together(&self.shifted_adjectives(pieces)), given)
    }

    /// A line's pieces as the dictionaries have them. They read the kana with their marks joined, and the pieces are written as the line is.
    fn pieces(&self, line: &str) -> Vec<Piece> {
        let joined = Joined::new(line, true);
        let mut at = 0;
        let as_written = |piece: Piece| {
            let start = at;
            at += piece.length();
            piece.written_as(joined.written(start..at))
        };
        self.joined_pieces(&joined.text).into_iter().map(as_written).collect()
    }

    fn joined_pieces(&self, letters: &[char]) -> Vec<Piece> {
        let grouped = numbers::grouped_numbers(letters);
        let as_read = |at: usize| {
            let is_grouped = grouped.iter().any(|number| number.contains(&at));
            numbers::as_read(letters, at, is_grouped).unwrap_or_else(|| new_form(letters[at]))
        };
        let text: Vec<char> = (0..letters.len()).map(as_read).collect();
        let line = Line { written: letters, text: &text };
        let pieces = self.quantities_before_no(line, self.ipadic_pieces(line));
        let pieces = self.which_one(&Self::corner_or_window(pieces));
        let pieces = self.mixed(line, self.okurigana(line, pieces));
        let pieces = self.split_leading_long_marks(line, numbers::joined_numbers(pieces, line, &grouped));
        let pieces = self.said_as_written(self.modern_pieces(&pieces));
        let whole = if self.unidic.is_none() { self.whole_old_kana_word(&letters.iter().collect::<String>(), &pieces) } else { None };
        let pieces = nanda::repeated_katakana_calls(nanda::particle_before_mou(whole.unwrap_or(pieces)));
        let pieces = self.nanda(&nanda::nan_after_mark(&pieces));
        self.minutes_before_no(&numbers::decimal_numbers(&pieces))
    }
}
