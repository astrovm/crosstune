//! A line's pieces in words, and in Latin letters. A verb with its endings is one word, 分かった is wakatta rather than waka ta, while particles stand
//! alone.

use super::nanda::{before_adverbs, is_opening_mark, is_topic};
use super::piece::{Piece, Reader, before, is_all_blank};
use super::shifted::DRAWN_E;
use crate::kana::{is_kana, is_kana_letter, joined, romaji, typed_romaji};
use crate::readings::Ruby;
use crate::text::{is_space, trim};
use std::ops::Range;

const NAN: [&str; 2] = ["なん", "ナン"];

/// Both dictionaries can take でし + て for the copula in あとでして, where it is really で + して.
fn is_ambiguous_deshite(piece: &Piece, next: Option<&Piece>) -> bool {
    piece.kana == "でし" && next.is_some_and(|next| next.kana == "て" && next.subkind == "接続助詞")
}

/// Keeps fixed phrases and dependent forms such as そうだ, ようだ, のだ and んだ as one.
fn keeps_copula(piece: &Piece, last: Option<&Piece>) -> bool {
    if piece.is_one_of(&["副詞", "感動詞", "フィラー"]) || piece.is_listed_as(&["そう", "よう", "みたい", "の", "ん"]) {
        return true;
    }
    // 様 read よう is like ようだ, but the honorific 様 read さま belongs to the preceding name.
    if piece.base == "様" {
        return matches!(piece.subkind.as_str(), "非自立" | "助動詞語幹");
    }
    // At the start of a phrase or after a subject or topic, なん can ask 何. After まで or から it can explain.
    piece.is_written(&NAN) && last.is_some_and(|last| last.is_word() && !is_topic(last))
}

fn is_predicate(piece: &Piece) -> bool {
    piece.is_one_of(&["動詞", "形容詞", "助動詞"])
}

/// What's before the なん at a place, as [`keeps_copula`] asks.
fn before_nan(pieces: &[Piece], at: usize) -> Option<&Piece> {
    let last = before_adverbs(pieces, at);
    if last.is_some_and(|last| last.starts_copula) && before(pieces, at, 2).is_some_and(|nan| nan.is_written(&NAN)) {
        return None;
    }
    let is_between = last.is_some_and(|last| last.is_written(&["～", "・"]));
    let noun = at.checked_sub(1).filter(|_| is_between).and_then(|at| before_adverbs(pieces, at)).filter(|noun| noun.is("名詞"));
    noun.or(last)
}

/// Latin letters, digits and apostrophes, as English is written in Japanese lyrics.
fn is_english(text: &str) -> bool {
    text.chars().all(|letter| letter.is_ascii_alphanumeric() || matches!(letter, '\'' | '’'))
}

fn ends_in_kana(text: &str) -> bool {
    joined(text, true).chars().next_back().is_some_and(is_kana_letter)
}

fn is_long_mark(piece: &Piece) -> bool {
    piece.kana.chars().all(|kana| kana == 'ー')
}

/// Where each word of the pieces is, as they're spaced in Latin letters.
pub(super) fn grouped(pieces: &[Piece]) -> Vec<Range<usize>> {
    let mut words: Vec<Range<usize>> = Vec::new();
    let mut previous: Option<&Piece> = None;
    let mut is_opened = false;
    let mut is_orphan = false;
    // Whether the word so far is all marks.
    let mut is_marks = true;
    let mut quotes = 0;
    for (at, piece) in pieces.iter().enumerate() {
        if is_all_blank(&piece.surface) {
            (previous, is_orphan) = (None, false);
            continue;
        }
        let next = pieces.get(at + 1);
        let is_opening = is_opening_mark(piece);
        let Some(last) = previous else {
            is_orphan = is_kara(piece);
            words.push(at..at + 1);
            is_marks = !piece.is_word();
            is_opened = is_opening;
            quotes += piece.surface.matches('"').count();
            previous = Some(piece);
            continue;
        };
        // An ending after a particle starts a word of its own: だけだった is dake datta. English the dictionary splits, "Don't" into Don, ' and t,
        // stays as written. A mark goes with the word before it, also one the dictionary takes for a word, as "!" in "Shock!".
        let is_english = is_english(&last.surface) && is_english(&piece.surface);
        let is_drawing = is_long_mark(piece) && ends_in_kana(&last.surface);
        let is_mark = (piece.is("記号") || !piece.is_word()) && !is_opening;
        // Both dictionaries can tag たり as a particle, but it is part of the preceding predicate.
        let is_tari = matches!(piece.kana.as_str(), "たり" | "だり")
            && (piece.is_grammar() || (piece.is_written(&["タリ", "ダリ"]) && last.is("動詞")));
        // A connective て or で belongs to the predicate before it.
        let is_after_te = is_tari
            && last.is("助詞")
            && last.subkind == "接続助詞"
            && matches!(last.kana.as_str(), "て" | "で")
            && before(pieces, at, 2).is_some_and(is_predicate);
        let is_ending = if is_tari {
            is_after_te || is_predicate(last)
        } else {
            (piece.is("助動詞") && piece.kana != "なら")
                || (piece.is("助詞") && piece.subkind == "接続助詞" && piece.kana != "から")
                || (piece.is("動詞") && piece.subkind == "非自立")
                || piece.subkind == "接尾"
        };
        // A から without a preceding word can start a noun: keep its ending, then split the next particle.
        let is_orphan_ending = is_orphan && last.kana == "から" && piece.is("助動詞");
        let is_after_orphan = is_orphan && last.is("助動詞") && piece.is("助詞");
        let is_copula_apart = || {
            let last_but_one = if last.is_written(&NAN) { before_nan(pieces, at - 1) } else { None };
            piece.starts_copula && !is_ambiguous_deshite(piece, next) && !is_orphan_ending && !keeps_copula(last, last_but_one)
        };
        // A split long mark ends the word it draws out. 好き after 食べるー is a new word.
        let goes_on = is_ending
            && !is_after_orphan
            && (!last.is("助詞") || is_orphan_ending || is_after_te)
            && !is_long_mark(last)
            && !is_copula_apart();
        // An opening mark or clause break starts a phrase; a closing quote keeps the word before it.
        let is_phrase_mark = is_opening_mark(last)
            || "、。，．,.！？!?；;：:…".contains(&last.surface)
            || (last.surface == "\"" && quotes % 2 == 1)
            || (last.surface == "'" && is_marks);
        let is_explained = last.surface == "なん" && last.base == "なんだ" && piece.surface == "じゃ";
        let is_joined = is_opened || is_english || is_drawing || is_mark || goes_on || is_explained;
        is_marks = (is_marks || !is_joined) && !piece.is_word();
        match words.last_mut().filter(|_| is_joined) {
            Some(word) => word.end = at + 1,
            None => words.push(at..at + 1),
        }
        is_orphan = (is_orphan_ending && is_joined)
            || (is_kara(piece) && (last.is("助詞") || is_phrase_mark || (last.surface == "の" && last.subkind == "非自立")));
        is_opened = is_opening;
        quotes += piece.surface.matches('"').count();
        previous = Some(piece);
    }
    words
}

fn is_kara(piece: &Piece) -> bool {
    piece.kana == "から" && piece.is("助詞")
}

/// A kana and the combining mark that strains it, あ゙.
fn is_strained(piece: &Piece) -> bool {
    let mut letters = piece.surface.chars().rev();
    letters.next().is_some_and(|mark| matches!(mark, '\u{3099}' | '\u{309a}')) && letters.next() == piece.kana.chars().next_back()
}

/// Whether the word said before ends on a small っ that doubles the consonant the next starts with. A vowel, ん, ー, a mark that repeats a kana and a
/// small kana are none.
fn doubles(before: &str, next: &str) -> bool {
    let is_consonant = |kana: char| {
        is_kana(kana) && !"あいうえおアイウエオゐゑヰヱんンー・ゝゞヽヾぁぃぅぇぉっゃゅょゎァィゥェォッャュョヮ".contains(kana)
    };
    before.ends_with(['っ', 'ッ']) && next.starts_with(is_consonant)
}

/// The line in Latin letters, as it's said or typed. Brackets and marks sit against what they're beside.
pub(super) fn in_latin(pieces: &[Piece], is_typed: bool) -> String {
    let latin = |kana: &str| if is_typed { typed_romaji(kana) } else { romaji(kana) };
    let mut line = String::new();
    let mut pending = String::new();
    let mut end = 0;
    for word in grouped(pieces) {
        let first = &pieces[word.start];
        let text: String = pieces[word.clone()].iter().map(|piece| if is_typed { piece.typed() } else { piece.said() }).collect();
        // Joins the seal to the act. On a keyboard ん before い still needs its apostrophe, kakunin'in.
        let is_seal = first.surface == "印" && first.kana == "いん" && first.reader == Reader::Rules;
        if let Some(last) = before(pieces, end, 1) {
            // A vowel after a reading in brackets, or a repeated cry where each あ has its own combining mark.
            let is_drawn = (first.reader == Reader::Lyrics && first.is_written(&DRAWN_E)) || (is_strained(last) && is_strained(first));
            // A word that ends on っ doubles the consonant that starts the next, so they're one: いっ and しゅん are isshun. Not across a space the line
            // has, あっ あっ, nor before a vowel, あっあっ: there it only cuts the word short.
            let goes_on = end == word.start && (is_drawn || (is_typed && is_seal) || doubles(&pending, &text));
            if !goes_on {
                line += &latin(&pending);
                line.extend((!is_seal).then_some(' '));
                pending.clear();
            }
        }
        pending += &text;
        end = word.end;
    }
    line += &latin(&pending);
    let mut out = String::new();
    for letter in line.chars() {
        match is_space(letter) {
            true if out.ends_with(' ') => {}
            true => out.push(' '),
            false => out.push(letter),
        }
    }
    trim(&out).to_string()
}

/// A piece with its reading over its kanji only.
pub(super) fn rubied(piece: &Piece) -> Vec<Ruby> {
    if !piece.has_kanji() || piece.kana == piece.surface {
        vec![Ruby::plain(&piece.surface)]
    } else if piece.reader == Reader::Lyrics {
        // A reading the lyrics give for kanji with kana among them, 不本意な現状 as いま, goes over all of it.
        super::furigana::laid_over(&piece.surface, &piece.kana)
    } else {
        super::furigana::over(&piece.surface, &piece.kana)
    }
}

#[cfg(test)]
mod tests {
    use super::super::piece::written;
    use super::*;
    use crate::text::is_letter;

    #[test]
    fn an_apostrophe_starts_a_phrase_when_only_marks_are_before_it() {
        let words = |surfaces: &[&str]| {
            let pieces: Vec<Piece> = surfaces
                .iter()
                .map(|surface| match *surface {
                    "から" => Piece::kana("から", "助詞", "格助詞"),
                    "だ" => Piece::kana("だ", "助動詞", "*"),
                    mark if !mark.contains(is_letter) => Piece::kana(mark, "記号", "一般"),
                    word => Piece::kana(word, "名詞", "一般"),
                })
                .collect();
            grouped(&pieces).iter().map(|word| written(&pieces[word.clone()])).collect::<Vec<_>>()
        };
        // から with no word before it is a noun, whose だ is its own.
        assert_eq!(words(&["'", "から", "だ"]), ["'", "からだ"]);
        assert_eq!(words(&["！", "'", "から", "だ"]), ["！'", "からだ"]);
        assert_eq!(words(&["君", "'", "から", "だ"]), ["君'", "から", "だ"]);
        assert_eq!(words(&["君", "！", "'", "から", "だ"]), ["君！'", "から", "だ"]);
        assert_eq!(words(&["君", " ", "'", "から", "だ"]), ["君", "'", "からだ"]);
        assert_eq!(words(&["君", "春", "'", "から", "だ"]), ["君", "春'", "から", "だ"]);
    }

    #[test]
    fn kara_after_a_no_that_makes_a_noun_starts_a_word() {
        let words = |subkind: &str| {
            let pieces = [Piece::kana("の", "名詞", subkind), Piece::kana("から", "助詞", "格助詞"), Piece::kana("だ", "助動詞", "*")];
            grouped(&pieces).len()
        };
        assert_eq!((words("非自立"), words("一般")), (2, 3));
    }
}
