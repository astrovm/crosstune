//! IPADIC's words, kept from starting on a small kana. In kana alone IPADIC can split かいしゃのけいひ into かいし and ゃのけいひ, though
//! ゃ is said with the し before it. Where it does, the two words at that place are searched again, with no word that starts on a small
//! kana after another kana, and with the words in kana JMdict writes in kanji offered in kana too, as かいしゃ for 会社 and けいひ for
//! 経費, as IPADIC knows few words in kana. Kana adjectives before な are searched too, using their written forms from JMdict when IPADIC
//! knows them. The rest of the line stays as it was split.
//!
//! Small vowels that draw a word out, ありがとぉ, can still be a word of their own: the reading puts them with the word before, which keeps
//! its reading. A small vowel that makes a sound with the kana before, でぃ, is said with it.

use super::dictionary::{Dictionary, Entry};
use super::old_kana::OldKana;
use super::search::{self, Offer};
use crate::kana::{hiragana, is_kana};
use std::collections::HashMap;
use std::ops::Range;

/// What a token's features are, by their number in IPADIC.
pub(super) mod feature {
    pub(in crate::japanese) const KIND: usize = 0;
    pub(in crate::japanese) const SUBKIND: usize = 1;
    /// For a name, whether it's a person's.
    pub(in crate::japanese) const NAME: usize = 2;
    pub(in crate::japanese) const CONJUGATION: usize = 4;
    pub(in crate::japanese) const FORM: usize = 5;
    pub(in crate::japanese) const BASE: usize = 6;
    pub(in crate::japanese) const READING: usize = 7;
    pub(in crate::japanese) const SAID: usize = 8;
}

#[derive(Clone, Debug, PartialEq, Eq)]
pub(super) struct Token {
    pub(super) surface: String,
    pub(super) place: Range<usize>,
    pub(super) entry: Entry,
    /// How many small っ it ends on that otherwise leave the search with no way through.
    pub(super) stray: usize,
}

impl Token {
    pub(super) fn is_known(&self) -> bool {
        matches!(self.entry, Entry::Known(_))
    }
}

const SMALL_VOWELS: &str = "ぁぃぅぇぉァィゥェォ";
const KEPT_TSU_WORDS: [&str; 3] = ["って", "っぽい", "っす"];

/// A kana and a small vowel that make a sound of their own, as in words from other languages: ファ, ウィ, ティ, ディ, トゥ; and a kana of the
/// い row with a small ぇ, as in ぴぇん and ひぇー.
const SOUNDS: [&str; 74] = [
    "ふぁ", "ふぃ", "ふぇ", "ふぉ", "ゔぁ", "ゔぃ", "ゔぇ", "ゔぉ", "うぃ", "うぇ", "うぉ", "つぁ", "つぃ", "つぇ", "つぉ", "くぁ", "くぃ",
    "くぇ", "くぉ", "ぐぁ", "すぃ", "ずぃ", "てぃ", "でぃ", "しぇ", "じぇ", "ちぇ", "いぇ", "きぇ", "ぎぇ", "にぇ", "ひぇ", "びぇ", "ぴぇ",
    "みぇ", "りぇ", "ファ", "フィ", "フェ", "フォ", "ヴァ", "ヴィ", "ヴェ", "ヴォ", "ウィ", "ウェ", "ウォ", "ツァ", "ツィ", "ツェ", "ツォ",
    "クァ", "クィ", "クェ", "クォ", "グァ", "スィ", "ズィ", "ティ", "ディ", "シェ", "ジェ", "チェ", "イェ", "トゥ", "ドゥ", "キェ", "ギェ",
    "ニェ", "ヒェ", "ビェ", "ピェ", "ミェ", "リェ",
];

fn is_small(kana: char) -> bool {
    "ぁぃぅぇぉっゃゅょゎァィゥェォッャュョヮ".contains(kana)
}

fn is_small_tsu(kana: char) -> bool {
    matches!(kana, 'っ' | 'ッ')
}

fn small_after_kana(text: &[char], at: usize) -> bool {
    at > 0 && text.get(at).is_some_and(|&kana| is_small(kana)) && is_kana(text[at - 1])
}

pub(super) fn string(text: &[char]) -> String {
    text.iter().collect()
}

/// Whether `surface` at a place in `text` is a small っ alone with no kana after it to double, as in きゃっ or かいしゃっ！.
pub(super) fn cuts_short(text: &[char], place: &Range<usize>) -> bool {
    place.len() == 1 && is_small_tsu(text[place.start]) && !text.get(place.end).is_some_and(|&letter| is_kana(letter))
}

/// Searches one line, keeping what it found out of each word in kana.
struct Line<'t> {
    splitter: &'t Splitter,
    text: &'t [char],
    lookups: HashMap<String, Option<Entry>>,
}

/// Cuts lines into IPADIC's words.
pub(super) struct Splitter {
    pub(super) dictionary: Dictionary,
    pub(super) words: OldKana,
}

impl Splitter {
    pub(super) fn feature(&self, token: &Token, which: usize) -> String {
        self.dictionary.feature(token.entry, which)
    }

    /// A text as Kuromoji cuts it.
    fn plain(&self, text: &[char]) -> Vec<Token> {
        let words = search::words(&self.dictionary, text).into_iter();
        words.map(|token| Token { surface: string(&text[token.place.clone()]), place: token.place, entry: token.entry, stray: 0 }).collect()
    }

    pub(super) fn tokenize(&self, text: &[char]) -> Vec<Token> {
        let tokens = self.plain(text);
        let mut line = Line { splitter: self, text, lookups: HashMap::new() };
        let has_small_kana = text.iter().any(|&kana| is_small(kana));
        let mut out = Vec::with_capacity(tokens.len());
        let mut next = 0;
        for (wrong, token) in tokens.iter().enumerate() {
            if wrong < next {
                continue;
            }
            let crossing =
                if has_small_kana { self.crossing_for(text, &tokens, wrong) } else { self.adjective_crossing(text, token.place.start) };
            if !self.starts_wrong(text, token) && crossing.is_none() {
                continue;
            }
            let (first, last) = self.search_window(text, &tokens, wrong, next, crossing);
            out.extend_from_slice(&tokens[next..first]);
            let place = tokens[first].place.start..tokens[last].place.end;
            match line.searched(place) {
                Some(found) => out.extend(found),
                None => out.extend_from_slice(&tokens[first..=last]),
            }
            next = last + 1;
        }
        out.extend_from_slice(&tokens[next..]);
        out
    }

    /// A known って, っぽい or っす remains a word even if another kana word crosses its start.
    fn crossing_for(&self, text: &[char], tokens: &[Token], at: usize) -> Option<Range<usize>> {
        let token = &tokens[at];
        if token.is_known() && KEPT_TSU_WORDS.contains(&token.surface.as_str()) {
            return None;
        }
        // A kana noun such as まっちゃ must not split the inflected verb しまっ.
        let is_inside_inflected = |crossing: &Range<usize>| {
            let before = at.checked_sub(1).map(|at| &tokens[at]);
            before.is_some_and(|before| {
                matches!(self.feature(before, feature::KIND).as_str(), "動詞" | "形容詞") && crossing.start > before.place.start
            })
        };
        let start = token.place.start;
        self.crossing_word(text, start).or_else(|| self.adjective_crossing(text, start)).filter(|crossing| !is_inside_inflected(crossing))
    }

    /// The pieces a crossing word spans, or those needed to say the small kana together.
    fn search_window(&self, text: &[char], tokens: &[Token], wrong: usize, next: usize, crossing: Option<Range<usize>>) -> (usize, usize) {
        let crossing = crossing.as_ref();
        let goes_before = |at: usize| {
            let start = tokens[at].place.start;
            small_after_kana(text, start) || crossing.is_some_and(|crossing| start > crossing.start)
        };
        let goes_after = |at: usize| {
            let token = &tokens[at];
            is_small_tsu(text[token.place.end - 1])
                || self.starts_wrong(text, &tokens[at + 1])
                || crossing.is_some_and(|crossing| token.place.end < crossing.end)
        };
        let mut first = wrong.saturating_sub(1).max(next);
        while first > next && goes_before(first) {
            first -= 1;
        }
        let mut last = wrong;
        while last + 1 < tokens.len() && goes_after(last) {
            last += 1;
        }
        (first, last)
    }

    /// The word IPADIC knows for `text`, when it keeps it whole.
    pub(super) fn known_word(&self, text: &str) -> Option<Token> {
        let text: Vec<char> = text.chars().collect();
        if !self.dictionary.has(&text) {
            return None;
        }
        let mut tokens = self.plain(&text);
        tokens.pop().filter(|token| tokens.is_empty() && token.is_known())
    }

    /// Whether `text` is a noun IPADIC knows as one word, read as written.
    pub(super) fn is_noun(&self, text: &str) -> bool {
        self.known_word(text).is_some_and(|word| {
            self.feature(&word, feature::KIND) == "名詞" && hiragana(&self.feature(&word, feature::READING)) == hiragana(text)
        })
    }

    /// Whether the small kana at a place in `text` draws out the sound before it, as ぉ in ありがとぉ, ぅ in ありがとぅ, ぃ in せんせぃ and
    /// くださぃ, and ぇ in ねーぇ, rather than make a sound with it, as ぃ does in でぃ, ぇ in ふぇ and ぅ in とぅないと. Hiragana とぅ and どぅ
    /// are a sound only before more kana and after no word that ends on the と: after a word, ありがとぅね, and at the end of one, ありがとぅ,
    /// the ぅ draws out the と, as hiragana lyrics spell a long vowel.
    pub(super) fn draws_out(&self, text: &[char], at: usize) -> bool {
        if !small_after_kana(text, at) || !SMALL_VOWELS.contains(text[at]) {
            return false;
        }
        match string(&text[at - 1..=at]).as_str() {
            "とぅ" | "どぅ" => {
                let is_said = |kana: &char| is_kana(*kana) && !SMALL_VOWELS.contains(*kana) && *kana != 'ー';
                let ends_word = || (0..at - 1).any(|start| self.dictionary.has(&text[start..at]));
                !text.get(at + 1).is_some_and(is_said) || ends_word()
            }
            pair => !SOUNDS.contains(&pair),
        }
    }

    /// Whether a small kana is said with the kana before it, as ゃ in しゃ and ぃ in でぃ.
    fn is_said_with(&self, text: &[char], at: usize) -> bool {
        small_after_kana(text, at) && !self.draws_out(text, at)
    }

    /// Where the small kana said with the kana before them end, from a place on, past the kana a small っ among them doubles.
    fn said_through(&self, text: &[char], from: usize) -> usize {
        let mut end = from;
        loop {
            while self.is_said_with(text, end) {
                end += 1;
            }
            if !is_small_tsu(text[end - 1]) || !text.get(end).is_some_and(|&letter| is_kana(letter)) {
                return end;
            }
            end += 1;
        }
    }

    /// A newly offered word crossing a split, or a word cut by IPADIC's own っ words.
    fn crossing_word(&self, text: &[char], at: usize) -> Option<Range<usize>> {
        (at.saturating_sub(self.words.longest_search)..at).find_map(|start| {
            let crosses = |word: &&Vec<char>| {
                start + word.len() > at
                    && text[start..].starts_with(word)
                    && (!self.words.today.contains_key(&string(word)) || is_small_tsu(text[at]))
            };
            self.words.small_starting(&text[start..]).iter().find(crosses).map(|word| start..start + word.len())
        })
    }

    /// A kana adjective where it precedes な and IPADIC split it.
    fn adjective_crossing(&self, text: &[char], at: usize) -> Option<Range<usize>> {
        (at.saturating_sub(self.words.longest_search)..at).find_map(|start| {
            let crosses = |word: &&Vec<char>| {
                let end = start + word.len();
                end > at && text.get(end) == Some(&'な') && text[start..].starts_with(word)
            };
            self.words.adjectives_starting(&text[start..]).iter().find(crosses).map(|word| start..start + word.len())
        })
    }

    fn starts_wrong(&self, text: &[char], token: &Token) -> bool {
        self.is_wrong_start(text, &token.place, token.is_known())
    }

    /// A word that starts on a small kana after another kana. Not small vowels alone that draw out the word before, as they go with it, nor
    /// a word IPADIC has that starts there, as only its words that start with っ do: って, っぽい and っす. っ alone, which IPADIC has too,
    /// only after て or で, as ていく said short in 消えてった, or where no kana follows for it to double: then it cuts the word before short,
    /// as in きゃっ, and goes with it.
    fn is_wrong_start(&self, text: &[char], place: &Range<usize>, is_known: bool) -> bool {
        let at = place.start;
        if !small_after_kana(text, at) {
            false
        } else if self.draws_out(text, at) {
            place.clone().any(|at| !self.draws_out(text, at))
        } else if cuts_short(text, place) {
            false
        } else {
            !(is_known && (place.len() > 1 || matches!(text[at - 1], 'て' | 'で')))
        }
    }
}

impl Line<'_> {
    /// Part of the line as Kuromoji searches it, bar the words that start wrong, with JMdict's words in kana offered too; none when no way
    /// through it is left.
    fn searched(&mut self, place: Range<usize>) -> Option<Vec<Token>> {
        let text = &self.text[place.clone()];
        self.search(text, place.start, false).or_else(|| self.search(text, place.start, true))
    }

    fn search(&mut self, text: &[char], offset: usize, bridges: bool) -> Option<Vec<Token>> {
        let mut unknown_end = 0;
        let found = search::cheapest(&self.splitter.dictionary, text.len(), |at| {
            let offers = self.candidates(text, at, at >= unknown_end, bridges);
            let made_up = offers.iter().rfind(|offer| matches!(offer.entry, Entry::Unknown(_)));
            unknown_end = made_up.map_or(unknown_end, |offer| at + offer.length);
            offers
        })?;
        let moved = |token: search::Token| Token {
            surface: string(&text[token.place.clone()]),
            place: token.place.start + offset..token.place.end + offset,
            entry: token.entry,
            stray: token.stray,
        };
        Some(found.into_iter().map(moved).collect())
    }

    fn candidates(&mut self, text: &[char], at: usize, unknown: bool, bridges: bool) -> Vec<Offer> {
        let splitter = self.splitter;
        let crosses_tsu = is_small_tsu(text[at]) && splitter.crossing_word(text, at).is_some();
        let rest = &text[at..];
        let mut words = splitter.dictionary.known(rest);
        if unknown {
            words.extend(splitter.dictionary.made_up(rest, !words.is_empty()));
        }
        let mut offers: Vec<Offer> = words.into_iter().map(|(length, entry)| Offer { length, entry, stray: 0 }).collect();
        offers.extend(self.offered(text, at));
        // A known っ word cannot cut a common word in two, but って still works when no common word crosses it.
        offers.retain(|offer| {
            let is_known = matches!(offer.entry, Entry::Known(_));
            let cuts = crosses_tsu && !KEPT_TSU_WORDS.contains(&string(&rest[..offer.length]).as_str());
            !cuts && !splitter.is_wrong_start(text, &(at..at + offer.length), is_known)
        });
        let spanning = self.spanning(text, at, &offers);
        let bridged = if bridges { bridged(text, at, &offers) } else { Vec::new() };
        offers.extend(spanning);
        offers.extend(bridged);
        offers
    }

    /// JMdict's words in kana at a place in `text`, each as IPADIC's word for how JMdict writes it, when that reads so.
    fn offered(&mut self, text: &[char], at: usize) -> Vec<Offer> {
        let longest = self.splitter.words.longest_search;
        let mut offers = Vec::new();
        for end in at + 2..=text.len().min(at + longest) {
            // A word may go on in a small vowel after it: ちょうだぃ is ちょうだい, not 長打 drawn out.
            if self.splitter.draws_out(text, end) {
                continue;
            }
            let kana = string(&text[at..end]);
            let entry = match self.lookups.get(&kana) {
                Some(entry) => *entry,
                None => {
                    let entry = self.splitter.offered_word(&kana);
                    self.lookups.insert(kana, entry);
                    entry
                }
            };
            offers.extend(entry.map(|entry| Offer { length: end - at, entry, stray: 0 }));
        }
        offers
    }

    /// Words the dictionary doesn't know, for where `offers` leave a small kana no way to be said: the small vowels at a place that draw out
    /// the word before, and from there through the small kana said with it, the kana a small っ among them doubles and the small kana said
    /// with that, when none of `offers` reaches as far. So にっき, a word neither knows, is still one, not に and っき, and so is ちゅっちゅ,
    /// not ち and ゅっちゅ. None starts on a small kana said with the kana before it.
    fn spanning(&self, text: &[char], at: usize, offers: &[Offer]) -> Vec<Offer> {
        let splitter = self.splitter;
        let end = if splitter.draws_out(text, at) {
            (at..text.len()).take_while(|&at| splitter.draws_out(text, at)).last().map(|last| last + 1)
        } else if splitter.is_said_with(text, at) || !splitter.is_said_with(text, at + 1) {
            None
        } else {
            Some(splitter.said_through(text, at + 1)).filter(|end| offers.iter().all(|offer| at + offer.length < *end))
        };
        let Some(end) = end else { return Vec::new() };
        let like = splitter.dictionary.like(text[at]).into_iter();
        like.map(|entry| Offer { length: end - at, entry, stray: 0 }).collect()
    }
}

/// Carries stranded small っ on the known word before them, without taking the following word's lookup.
fn bridged(text: &[char], at: usize, offers: &[Offer]) -> Vec<Offer> {
    let bridge = |offer: &Offer| {
        let end = at + offer.length;
        let is_bridged =
            matches!(offer.entry, Entry::Known(_)) && is_kana(text[end - 1]) && text.get(end).is_some_and(|&kana| is_small_tsu(kana));
        let stray = text[end..].iter().take_while(|&&kana| is_small_tsu(kana)).count();
        is_bridged.then_some(Offer { length: offer.length + stray, entry: offer.entry, stray })
    };
    offers.iter().filter_map(bridge).collect()
}

impl Splitter {
    /// IPADIC's word for one in kana, by how JMdict writes it.
    fn offered_word(&self, kana: &str) -> Option<Entry> {
        let words = &self.words;
        let other = words.written(kana).filter(|written| *written != kana);
        let mut written = other.into_iter().chain(words.adjectives.get(kana).into_iter().flatten()).peekable();
        written.peek()?;
        // Newly offered words keep IPADIC's own lookup when it already knows them in kana.
        let reads_so = |word: &Token| hiragana(&self.feature(word, feature::READING)) == kana;
        if !words.today.contains_key(kana) && self.known_word(kana).is_some_and(|word| reads_so(&word)) {
            return None;
        }
        written.find_map(|written| self.known_word(written).filter(reads_so).map(|word| word.entry))
    }
}
