//! Words in old kana the dictionary splits (云 and ふ, け and ふ) or reads as written (いふ, 云ふ read うん), read as the words they are in today's
//! spelling.

use super::Japanese;
use super::cuts::long_vowels;
use super::furigana::{self, Today, by_rule, in_old_kana, is_spelled_today, said_as_spelled};
use super::piece::{Piece, Reader, is_word_letter, length, without_last, written};
use super::small_kana::{Token, feature, string};
use crate::kana::{hiragana, is_kana, is_kanji};
use std::ops::Range;

/// The most pieces a word in old kana is split into: 思 ひ 出, 植 ゑ る, て ふ て ふ.
const OLD_WORD_PIECES: usize = 5;

/// The old verbs 言ふ and 請ふ, kept when they stand alone, despite their modern homophones.
const OLD_VERBS: [&str; 2] = ["いふ", "こふ"];

/// JMdict's rare 千引き and archaic 浮費 count as whole words. ふひ across いふひと says nothing about いふ.
const RARE_KANA_WORDS: [&str; 2] = ["ちひき", "ふひ"];

/// How ひ, ふ and ほ are said inside a word in old kana.
fn said_inside(kana: char) -> Option<char> {
    match kana {
        'ひ' => Some('い'),
        'ふ' => Some('う'),
        'ほ' => Some('お'),
        _ => None,
    }
}

/// `text` with the kana at `changed` as they're said today.
fn today_at(text: &[char], changed: &[usize]) -> Vec<char> {
    let said = |(at, &kana): (usize, &char)| said_inside(kana).filter(|_| changed.contains(&at)).unwrap_or(kana);
    text.iter().enumerate().map(said).collect()
}

/// The modern words a kana may be part of.
#[derive(Clone, Copy, PartialEq, Eq)]
enum Within<'w> {
    /// Any.
    Any,
    /// One that goes past the word at this place.
    Past(&'w Range<usize>),
    /// One that goes past it, or is all of it. An old verb like いふ still reads as that verb when it stands alone.
    PastOrWhole(&'w Range<usize>),
}

impl Japanese {
    /// The pieces of words in old kana as the words their modern spelling is, each as it's written in the line. A spelling counts only when the
    /// dictionary knows all its words and no ひ, ふ or へ it changed starts one, so a modern line, with は and ひ and ふ in it, comes out as it was.
    pub(super) fn modern_pieces(&self, pieces: &[Piece]) -> Vec<Piece> {
        let line: Vec<char> = written(pieces).chars().collect();
        let mut out = Vec::with_capacity(pieces.len());
        let (mut at, mut from) = (0, 0);
        while at < pieces.len() {
            let counts = || (1..=OLD_WORD_PIECES.min(pieces.len() - at)).rev();
            let by_rule = |count: usize| Some((count, self.modern_piece(&pieces[at..at + count], &line, from)?));
            let in_kana = |count: usize| Some((count, self.kana_today(&pieces[at..at + count], &line, from)?));
            let found = counts().find_map(by_rule).or_else(|| counts().find_map(in_kana));
            let (count, words) =
                found.unwrap_or_else(|| (1, vec![small_tsu(&pieces[at], pieces.get(at + 1)).unwrap_or_else(|| pieces[at].clone())]));
            out.extend(words);
            from += pieces[at..at + count].iter().map(Piece::length).sum::<usize>();
            at += count;
        }
        out
    }

    /// A word in old kana written in kana alone, at a place in the line, that IPADIC splits into words, とり and あふ, あ and ひたい, おも and ひで, read as
    /// the word it is today. Inside the word, ひ, ふ and ほ can be said い, う and お, as in とりあう, おもいで and おおぜい. It counts when IPADIC reads the
    /// result as one word or JMdict lists it as common. A longer modern word with those kana, as in おひる or くふう, protects them.
    fn kana_today(&self, word: &[Piece], line: &[char], at: usize) -> Option<Vec<Piece>> {
        let text = written(word);
        // A word starts with no particle: は and ひく in あとへはひく are no はいく.
        let is_one = word.len() < 2 || word[0].is_grammar() || super::words::grouped(word).len() < 2;
        if is_one || RARE_KANA_WORDS.contains(&text.as_str()) || !in_old_kana(&text) {
            return None;
        }
        let letters: Vec<char> = text.chars().collect();
        let changed: Vec<usize> = (1..letters.len()).filter(|&at| said_inside(letters[at]).is_some()).collect();
        let last = *changed.last()?;
        let changes_ho = changed.iter().any(|&at| letters[at] == 'ほ');
        // A shorter word inside an old ほ spelling can cross a split, as 徒歩 in とほい.
        let place = at..at + letters.len();
        let within = if changes_ho { Within::Past(&place) } else { Within::Any };
        let is_modern = changes_ho && self.splitter.words.modern.contains(&text);
        if is_modern || changed.iter().any(|&change| self.is_written_today(line, at + change, within, true)) {
            return None;
        }
        let today = today_at(&letters, &changed);
        let known = self.known_today(&letters, &today, &changed, changes_ho).or_else(|| self.listed_kana_today(&text, &string(&today)))?;
        (!changes_ho || !self.cuts_off_modern_word(line, at + last + 1, place.end)).then_some(known)
    }

    /// On a line by itself, even with marks around it, an old spelling can look like several modern words to IPADIC, such as まひ in めまひ. Uses the
    /// whole word only when a dictionary knows its modern spelling. Keeps words already read another way, and a known modern word with or
    /// without a particle, such as あるひは (ある日 and は).
    pub(super) fn whole_old_kana_word(&self, line: &str, read: &[Piece]) -> Option<Vec<Piece>> {
        let text = line.trim_matches(|letter| !is_word_letter(letter));
        let modern = &self.splitter.words.modern;
        let is_modern =
            modern.contains(text) || (text.ends_with(|kana| "はをがものにへとで".contains(kana)) && modern.contains(without_last(text, 1)));
        if is_modern || RARE_KANA_WORDS.contains(&text) || !in_old_kana(text) {
            return None;
        }
        let letters: Vec<char> = text.chars().collect();
        let changed: Vec<usize> = (1..letters.len()).filter(|&at| matches!(letters[at], 'ひ' | 'ふ')).collect();
        let is_old = |piece: &Piece| {
            let said = said_as_spelled(&piece.surface, piece.said());
            piece.is_old || is_spelled_today(&piece.surface, [said.as_str()])
        };
        if changed.is_empty() || read.iter().any(is_old) {
            return None;
        }
        let today = today_at(&letters, &changed);
        let word = self.listed_kana_today(text, &string(&today)).or_else(|| self.known_today(&letters, &today, &changed, true))?;
        // Keep the same punctuation and space pieces. A piece that includes letters must fit inside the word.
        let start = read.iter().position(Piece::is_word)?;
        let end = read.iter().rposition(Piece::is_word)? + 1;
        let is_all = written(&read[start..end]) == text;
        is_all.then(|| [&read[..start], &word, &read[end..]].concat())
    }

    fn listed_kana_today(&self, text: &str, today: &str) -> Option<Vec<Piece>> {
        let lookup = self.splitter.words.today.get(today)?;
        let word = Piece::ruled(text, today, "名詞", "一般").listed_as(lookup).by(Reader::Dictionary);
        Some(vec![Piece { spoken: Some(today.to_string()), is_old: true, ..word }])
    }

    /// An unchanged ending may start a word outside the old spelling, like いどう in とほいどう.
    fn cuts_off_modern_word(&self, line: &[char], from: usize, end: usize) -> bool {
        let words = &self.splitter.words;
        let is_word = |start: usize, stop: usize| words.today.contains_key(&string(&line[start..stop]));
        (from..end).any(|start| (end + 1..=line.len()).take(words.longest_today).any(|stop| is_word(start, stop)))
    }

    /// Whether the kana at a place in the line is in a word JMdict has as written, like かいひ around いひ.
    fn is_written_today(&self, line: &[char], at: usize, within: Within, has_ho: bool) -> bool {
        let words = &self.splitter.words;
        let counts = |from: usize, to: usize, spelling: &[char]| match within {
            Within::Any => true,
            Within::Past(word) => from < word.start || to > word.end,
            Within::PastOrWhole(word) => {
                let is_whole = || from == word.start && to == word.end && !OLD_VERBS.contains(&string(spelling).as_str());
                from < word.start || to > word.end || is_whole()
            }
        };
        (at.saturating_sub(words.longest)..=at).any(|from| {
            let has_it = |word: &Vec<char>| {
                let to = from + word.len();
                let is_of_these = has_ho || word.iter().skip(1).any(|kana| matches!(kana, 'ひ' | 'ふ'));
                to > at && is_of_these && line[from..].starts_with(word) && counts(from, to, word)
            };
            words.modern_starting(&line[from..]).iter().any(has_it)
        })
    }

    /// The word IPADIC reads in `today`, the spelling today of `text` with its `changed` kana, as `text` writes it: each change inside a word, or
    /// ending a verb in う, as the old verbs in ふ do, or a noun, as 割合ひ does. Never ending an adjective, whose い was never ひ: ふるひ is 降る日, not
    /// 古い. And no name, which IPADIC makes of kana it can't read otherwise.
    fn known_today(&self, text: &[char], today: &[char], changed: &[usize], is_one: bool) -> Option<Vec<Piece>> {
        let tokens = self.splitter.tokenize(today);
        let told = |token: &Token, which: usize| self.splitter.feature(token, which);
        let is_read = |token: &Token| {
            let is_name = told(token, feature::SUBKIND) == "固有名詞";
            token.is_known() && !is_name && !changed.contains(&token.place.start)
        };
        // A word with ほ can cover a shorter modern fragment only when the full spelling is known.
        if (is_one && tokens.len() != 1) || !tokens.iter().all(is_read) {
            return None;
        }
        // What a noun made of an old verb is, as IPADIC names it: うたがひ is a noun, わりあひ an adverb.
        let may_end = |token: &Token| match told(token, feature::KIND).as_str() {
            "名詞" | "副詞" => true,
            "動詞" => told(token, feature::CONJUGATION).contains("ワ行"),
            _ => false,
        };
        // A たり boundary must not make a rewritten candidate into a word, as in おとなふたり.
        let is_tari = |token: &Token| matches!(token.surface.as_str(), "たり" | "だり") && told(token, feature::SUBKIND) != "接続助詞";
        let is_bad_end = |token: &Token| changed.contains(&(token.place.end - 1)) && !may_end(token);
        if tokens.iter().any(is_bad_end) || tokens.iter().skip(1).any(is_tari) {
            return None;
        }
        let origins: Vec<usize> = (0..today.len()).collect();
        let words: Vec<Piece> = tokens.iter().map(|token| self.today_piece(std::slice::from_ref(token), &origins, text)).collect();
        (super::words::grouped(&words).len() == 1).then_some(words)
    }

    /// The pieces of a word in old kana, at a place in the line, as the words it is today, when the dictionary knows them.
    fn modern_piece(&self, word: &[Piece], line: &[char], at: usize) -> Option<Vec<Piece>> {
        let today = self.ruled_today(word)?;
        let tokens = self.splitter.tokenize(&today.text);
        // A word starting with a ひ, ふ or へ that was changed is a modern word: 一人ひとり is not 一人いとり.
        let is_read = |token: &Token| token.is_known() && !today.plain.contains(&token.place.start);
        if !tokens.iter().all(is_read) || crosses_a_word(word, &today.contracted) {
            return None;
        }
        // And so is a word JMdict writes so today that holds the change and more: かいひ, いふう and てふだ are no かいい, いうう or ちょうだ.
        let text: Vec<char> = written(word).chars().collect();
        let origin = |at: usize| today.origins.get(at).copied().unwrap_or(text.len());
        let changed: Vec<usize> = today.plain.iter().map(|&at| today.origins[at]).chain(today.contracted.iter().map(|at| at + 1)).collect();
        let is_modern = |token: &Token| {
            let place = origin(token.place.start)..origin(token.place.end);
            let in_line = at + place.start..at + place.end;
            let is_modern =
                |change: &usize| place.contains(change) && self.is_written_today(line, at + change, Within::PastOrWhole(&in_line), true);
            changed.iter().any(is_modern)
        };
        if tokens.iter().any(is_modern) {
            return None;
        }
        // A contracted pair stays whole: けふ is not き and ょう, and てふてふ is not ちょうちょ and う, but ちょうちょう.
        let is_split_pair = |_: &Token, token: &Token| origin(token.place.start) == origin(token.place.start - 1);
        Some(tokens.chunk_by(is_split_pair).map(|group| self.today_piece(group, &today.origins, &text)).collect())
    }

    /// The spelling by rule of a word in old kana, when the dictionary doesn't already read it so and the change starts in its first piece.
    fn ruled_today(&self, word: &[Piece]) -> Option<Today> {
        let text = written(word);
        let first = &word[0];
        let is_kana_or_kanji = |piece: &Piece| !piece.is("記号") && piece.surface.chars().all(|letter| is_kanji(letter) || is_kana(letter));
        // One piece the dictionary already reads as old kana, 思ふ as おもう, is left as it is.
        let is_read = word.len() == 1 && first.kana != text && furigana::is_old_by(&first.surface, &[&first.kana, first.said()]);
        if is_read || !word.iter().all(is_kana_or_kanji) {
            return None;
        }
        // The change is in the first piece, or just after it, as ゐ is after ま in まゐる: but not after a particle, in 待つてゐた.
        let length = first.length();
        by_rule(&text).filter(|today| today.first < length || (today.first == length && !first.is_grammar()))
    }

    /// The piece for a group of tokens of a spelling today, as `text`, where its letters come from, writes it.
    fn today_piece(&self, group: &[Token], origins: &[usize], text: &[char]) -> Piece {
        let told = |which: usize| -> String { group.iter().map(|token| self.splitter.feature(token, which)).collect() };
        let origin = |at: usize| origins.get(at).copied().unwrap_or(text.len());
        let (head, last) = (&group[0], &group[group.len() - 1]);
        let surface = string(&text[origin(head.place.start)..origin(last.place.end)]);
        let kind = self.splitter.feature(head, feature::KIND);
        let word = Piece::ruled(surface, hiragana(&told(feature::READING)), &kind, &self.splitter.feature(head, feature::SUBKIND));
        let spoken = Some(long_vowels(&hiragana(&told(feature::SAID))));
        Piece { spoken, is_old: true, ..word.listed_as(&head.surface) }
    }

    /// IPADIC says the verb いふ as いう, and いひ as いい. Where that is not old kana, いふ in さいふ, the piece is said as it is written too.
    pub(super) fn said_as_written(&self, pieces: Vec<Piece>) -> Vec<Piece> {
        let line: Vec<char> = written(&pieces).chars().collect();
        let mut at = 0;
        let as_written = |piece: Piece| {
            let place = at..at + piece.length();
            at = place.end;
            let is_modern = piece.said() != piece.kana && self.is_in_word_written_today(&piece, &line, &place);
            if is_modern { Piece { spoken: Some(piece.kana.clone()), ..piece } } else { piece }
        };
        pieces.into_iter().map(as_written).collect()
    }

    /// Whether a piece belongs to a longer modern word, like いふ in さいふ.
    fn is_in_word_written_today(&self, piece: &Piece, line: &[char], place: &Range<usize>) -> bool {
        let is_changed = |at: &usize| said_inside(line[*at]).is_some();
        in_old_kana(&piece.surface)
            && (place.start + 1..place.end)
                .filter(is_changed)
                .any(|at| self.is_written_today(line, at, Within::Past(place), says_ho_as_o(piece)))
    }
}

/// Only a ほ said お needs the guard for its sound. A long vowel in ほう is still long.
fn says_ho_as_o(piece: &Piece) -> bool {
    let said = said_as_spelled(&piece.surface, piece.said());
    length(&said) == piece.length() && piece.surface.chars().zip(said.chars()).skip(1).any(|pair| pair == ('ほ', 'お'))
}

/// The verb 待つ takes connective て as 待って today.
fn small_tsu(verb: &Piece, next: Option<&Piece>) -> Option<Piece> {
    let is_te = next.is_some_and(|next| next.surface == "て" && next.is("助詞") && next.subkind == "接続助詞");
    let is_verb = verb.is("動詞") && verb.base == verb.surface && verb.has_kanji();
    let kana = verb.kana.strip_suffix('つ')?;
    let said = verb.said().strip_suffix('つ')?;
    let is_old = is_te && is_verb && verb.surface.ends_with('つ');
    is_old.then(|| Piece { kana: format!("{kana}っ"), spoken: Some(format!("{said}っ")), ..verb.clone() })
}

/// A pair can't cut into a longer word as in 来てふたり, unless the piece is the middle of two pairs, ふけ in けふけふ.
fn crosses_a_word(word: &[Piece], contracted: &[usize]) -> bool {
    let mut start = 0;
    word.iter().any(|piece| {
        let (at, width) = (start, piece.length());
        start += width;
        let is_cut = at > 0 && contracted.contains(&(at - 1));
        is_cut && width > 1 && (width != 2 || !contracted.contains(&(at + 1)))
    })
}
