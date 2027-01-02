//! Readings the lyrics give in brackets after the kanji they're for, as in 歌（うた） or 悲（かな）しい: it's how they're sung, so the line is read without
//! them.

use super::Japanese;
use super::piece::{Piece, Reader, first_of, length, without_first};
use super::shifted::DRAWN_E;
use crate::kana::{Joined, hiragana, is_kanji, long_marks};
use crate::phone;
use crate::readings::{Ruby, together};
use crate::text::is_space;
use std::collections::VecDeque;
use std::ops::Range;

const OPENING: &str = "《「『〈【";
const CLOSING: &str = "》」』〉】";
/// What the text a pair of marks hold has none of.
const MARKS: &str = "《》「」『』〈〉【】（）()";

/// A reading the lyrics give.
pub(super) struct Given {
    /// What it's for, in the line without them.
    place: Range<usize>,
    kana: String,
    /// The brackets as written, with the closing mark before them, if any.
    brackets: String,
}

/// Whether the lyrics may give a reading for a letter: any of the Chinese script, 〇 too.
fn takes_reading(letter: char) -> bool {
    phone::HAN.contains(letter)
}

/// The reading in brackets from a place on, as where it is and ends, and where the brackets do.
fn bracketed(text: &[char], at: usize) -> Option<(Range<usize>, usize)> {
    text.get(at).filter(|letter| matches!(letter, '（' | '('))?;
    let is_read = |letter: char| letter == 'ー' || phone::HIRAGANA.contains(letter) || phone::KATAKANA.contains(letter);
    let end = at + 1 + text[at + 1..].iter().take_while(|&&letter| is_read(letter)).count();
    let is_closed = text.get(end).is_some_and(|letter| matches!(letter, '）' | ')'));
    (is_closed && end > at + 1).then_some((at + 1..end, end + 1))
}

/// The first reading from a place on: what it's for, its kana, and where its brackets end. It may come after the mark that closes the kanji,
/// 《殺意》（しょうどう）, and be for all a pair of marks hold, kana too, 《不本意な現状》（いま）.
fn next_given(text: &[char], from: usize) -> Option<(Range<usize>, Range<usize>, usize)> {
    let run = |start: usize, is_in: &dyn Fn(char) -> bool| start + text[start..].iter().take_while(|&&letter| is_in(letter)).count();
    let is_closing = |at: usize| text.get(at).is_some_and(|&letter| CLOSING.contains(letter));
    (from..text.len()).find_map(|start| {
        let last = start.checked_sub(1).map(|at| text[at]);
        if !last.is_some_and(takes_reading) {
            let end = run(start, &takes_reading);
            let found = bracketed(text, if is_closing(end) { end + 1 } else { end }).filter(|_| end > start);
            if let Some((kana, brackets)) = found {
                return Some((start..end, kana, brackets));
            }
        }
        let end = run(start, &|letter| !is_space(letter) && !MARKS.contains(letter));
        let is_held = last.is_some_and(|last| OPENING.contains(last)) && is_closing(end);
        let (kana, brackets) =
            bracketed(text, end + 1).filter(|_| is_held && text[start..end].iter().any(|&letter| takes_reading(letter)))?;
        Some((start..end, kana, brackets))
    })
}

pub(super) fn readings(line: &str) -> Vec<Given> {
    if !line.contains(['（', '(']) {
        return Vec::new();
    }
    // Matches the kana a dictionary knows, but cuts the original brackets and puts those same brackets back.
    let joined = Joined::new(line, false);
    let text: Vec<char> = long_marks(&joined.text.iter().collect::<String>()).chars().collect();
    let (mut from, mut cut) = (0, 0);
    let mut given = Vec::new();
    while let Some((place, kana, end)) = next_given(&text, from) {
        let brackets = joined.written(place.end..end);
        let place = joined.place(place.start) - cut..joined.place(place.end) - cut;
        cut += length(&brackets);
        given.push(Given { place, kana: hiragana(&text[kana].iter().collect::<String>()), brackets });
        from = end;
    }
    given
}

/// The line without the readings it gives.
pub(super) fn without(line: &str, given: &[Given]) -> String {
    let mut rest = line;
    let mut out = String::new();
    let mut at = 0;
    for reading in given {
        let count = reading.place.end - at;
        out += first_of(rest, count);
        rest = without_first(without_first(rest, count), length(&reading.brackets));
        at = reading.place.end;
    }
    out + rest
}

/// The parts of the line without its given readings, with their brackets back where they're written.
pub(super) fn with(parts: Vec<Ruby>, given: &[Given]) -> Vec<Ruby> {
    let mut out = Vec::new();
    let mut at = 0;
    for part in parts {
        let end = at + length(&part.text);
        let mut rest = part;
        for reading in given.iter().filter(|reading| at < reading.place.end && reading.place.end <= end) {
            let cut = reading.place.end + length(&rest.text) - end;
            let left = without_first(&rest.text, cut).to_string();
            out.push(Ruby { text: first_of(&rest.text, cut).to_string(), ..rest });
            out.push(Ruby::plain(&reading.brackets));
            rest = Ruby::plain(left);
        }
        out.extend(Some(rest).filter(|rest| !rest.text.is_empty()));
        at = end;
    }
    together(out)
}

impl Japanese {
    /// The pieces of the line without its given readings, with those kanji read as given: with the kana written after them, 悲しい as かな and しい, or
    /// apart from more kanji after them.
    pub(super) fn read_as_given(&self, pieces: Vec<Piece>, given: &[Given]) -> Vec<Piece> {
        let mut left = VecDeque::from(pieces);
        let mut out = Vec::with_capacity(left.len());
        let mut at = 0;
        while let Some(first) = left.pop_front() {
            let Some(reading) = given.iter().find(|reading| reading.place.start == at) else {
                at += first.length();
                out.push(first);
                continue;
            };
            let count = reading.place.end - at;
            let (mut surface, mut kana) = (first.surface.clone(), first.kana.clone());
            while let Some(next) = left.pop_front_if(|_| length(&surface) < count) {
                surface += &next.surface;
                kana += &next.kana;
            }
            let (head, after) = (first_of(&surface, count), without_first(&surface, count));
            let read = |surface: &str, kana: String| Piece::ruled(surface, kana, &first.kind, &first.subkind).by(Reader::Lyrics);
            if after.contains(is_kanji) {
                out.push(read(head, reading.kana.clone()));
                // The rest as the dictionary read the word, ごえ of 歌声, when it read the kanji so too; and as the lyrics read it, when they give a
                // reading for it too, 声（こえ）.
                let rest = match kana.strip_prefix(&reading.kana) {
                    Some(rest) => Piece::ruled(after, rest, &first.kind, &first.subkind).by(first.reader),
                    None => {
                        let rest = self.together(&self.pieces(after));
                        let reader = rest.first().map_or(first.reader, |rest| rest.reader);
                        let kana: String = rest.iter().map(|piece| piece.kana.as_str()).collect();
                        Piece::ruled(after, kana, &first.kind, &first.subkind).by(reader)
                    }
                };
                left.push_front(rest);
                at = reading.place.end;
                continue;
            }
            at += length(&surface);
            if first.is("形容詞") && DRAWN_E.contains(&after) {
                // A shifted adjective can span a reading the lyrics give. In 強（つえ）ぇ only 強 is there to tap before the brackets. Keeps the vowel
                // after them separate, with the sound of the adjective in romaji.
                out.push(read(head, reading.kana.clone()).listed_as(&first.base));
                out.push(Piece::kana(after, "フィラー", "*").by(Reader::Lyrics));
            } else {
                out.push(read(&surface, reading.kana.clone() + &hiragana(after)).listed_as(&first.base));
            }
        }
        out
    }
}
