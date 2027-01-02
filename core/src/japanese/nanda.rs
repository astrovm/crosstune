//! なんだ, which the dictionaries split or join whatever it says: the call 何だ, "what!", and 何 and だ, "what is it".

use super::Japanese;
use super::piece::{Piece, before, is_all_blank, last_of, without_last, written};

pub(super) const OPENING: &str = "「『（(【〈《“［[‘〔｛{〖〘〚｢«‹⟨〝";
const CLOSING: &str = "、，,。．.!！；;：:」』）)】〉》］]｝}”’｣»›⟩〟";
const NANJA_FINAL_PARTICLES: &str = "なよねさの";
const PARTICLES: [&str; 6] = ["か", "よ", "ね", "カ", "ヨ", "ネ"];

/// 何 or なん as a word of its own, and the copula after it.
fn nan(surface: &str) -> Piece {
    Piece::ruled(surface, "なん", "名詞", "代名詞")
}

fn da(surface: &str) -> Piece {
    Piece { starts_copula: true, ..Piece::ruled(surface, "だ", "助動詞", "*") }
}

fn call(surface: impl Into<String>) -> Piece {
    Piece::ruled(surface, "なんだ", "感動詞", "*")
}

/// なんだ cut in なん and だ.
fn question(surface: &str) -> [Piece; 2] {
    [nan(without_last(surface, 1)), da(last_of(surface, 1))]
}

/// Whether a piece is a particle after a name, as no particle that ends なんだ is.
fn is_after_name(piece: Option<&Piece>) -> bool {
    piece.is_some_and(|piece| piece.is("助詞") && !piece.is_written(&PARTICLES))
}

fn is_comma(piece: &Piece) -> bool {
    piece.is_written(&[",", "，", "、"])
}

/// は or も as a topic's, or が as a subject's.
pub(super) fn is_topic(piece: &Piece) -> bool {
    piece.is("助詞") && matches!((piece.kana.as_str(), piece.subkind.as_str()), ("は" | "も", "係助詞") | ("が", "格助詞"))
}

/// What's before a place, the adverbs and commas right before it aside. A comma is what's before it unless a topic is before all of them.
pub(super) fn before_adverbs(pieces: &[Piece], at: usize) -> Option<&Piece> {
    let ahead = &pieces[..at.min(pieces.len())];
    // Both dictionaries can tag 一体 as an ordinary noun.
    let is_skipped = |piece: &Piece| piece.is("副詞") || piece.surface == "一体" || is_comma(piece);
    let start = ahead.iter().rposition(|piece| !is_skipped(piece)).map_or(0, |at| at + 1);
    let last = before(ahead, start, 1);
    let comma = ahead[start..].iter().rfind(|piece| is_comma(piece)).filter(|_| !last.is_some_and(is_topic));
    comma.or(last)
}

fn has_subject(pieces: &[Piece], at: usize) -> bool {
    let is_kanji = pieces[at].surface.starts_with('何');
    before_adverbs(pieces, at).is_some_and(|last| is_topic(last) || (is_kanji && last.is_noun()))
}

fn is_opening(before: Option<&Piece>) -> bool {
    before.is_none_or(|piece| is_opening_mark(piece) || "、。，．,.！？!?；;：:…".contains(&piece.surface))
}

pub(super) fn is_opening_mark(piece: &Piece) -> bool {
    OPENING.contains(&piece.surface)
}

fn ends_call(next: Option<&Piece>) -> bool {
    next.is_none_or(|piece| is_all_blank(&piece.surface) || CLOSING.contains(piece.first()))
}

fn is_copula(piece: Option<&Piece>) -> bool {
    piece.is_some_and(|piece| piece.starts_copula && piece.is_written(&["だ", "ダ"]))
}

/// How many pieces from a place on say なんだ, with no particle after it that makes it a question.
fn length_at(pieces: &[Piece], at: usize) -> usize {
    let rest = pieces.get(at..).unwrap_or_default();
    let is_split = matches!(rest, [na, n, da, ..] if na.surface == "な" && n.surface == "ん" && da.surface == "だ" && da.starts_copula);
    let length = match rest.first().map_or("", |first| &first.surface) {
        "何だ" | "何ダ" | "なんだ" | "なんダ" | "ナンだ" | "ナンダ" => 1,
        "何" | "なん" | "ナン" if is_copula(rest.get(1)) => 2,
        _ if is_split => 3,
        _ => 0,
    };
    if rest.get(length).is_some_and(|next| next.is_written(&PARTICLES)) { 0 } else { length }
}

fn is_joiner(piece: &Piece) -> bool {
    piece.surface.chars().all(|letter| " \t\u{3000},，、～・".contains(letter))
}

/// How many pieces from a place on say なんだ next to another なんだ.
fn repeated_length(pieces: &[Piece], at: usize) -> usize {
    let length = length_at(pieces, at);
    let next = (at + length..pieces.len()).find(|&at| !is_joiner(&pieces[at]));
    let last = || pieces[..at].iter().rposition(|piece| !is_joiner(piece));
    let is_before = || last().is_some_and(|last| (1..=3).any(|width| last + 1 >= width && length_at(pieces, last + 1 - width) == width));
    if next.is_some_and(|next| length_at(pieces, next) > 0) || is_before() { length } else { 0 }
}

fn rewritten_length(pieces: &[Piece], at: usize) -> usize {
    let repeated = repeated_length(pieces, at);
    if repeated > 0 || length_at(pieces, at) != 3 {
        return repeated;
    }
    let is_after_noun = before_adverbs(pieces, at).is_some_and(|last| last.is("名詞") && last.surface != "何");
    if has_subject(pieces, at) || is_after_noun { 3 } else { 0 }
}

fn is_question(pieces: &[Piece], at: usize) -> bool {
    let piece = &pieces[at];
    let next = pieces.get(at + 1);
    let can_split = piece.surface == "ナンダ" || (piece.is_written(&["何だ", "何ダ"]) && piece.is("感動詞"));
    let is_name = piece.surface == "ナンダ" && is_after_name(next);
    let is_asked = next.is_some_and(|next| next.is_written(&PARTICLES) || next.is_written(&["?", "？"]));
    let goes_on = is_opening(before(pieces, at, 1)) && !ends_call(next);
    can_split && !is_name && (has_subject(pieces, at) || is_asked || goes_on)
}

fn is_call(pieces: &[Piece], at: usize) -> bool {
    pieces[at].is_written(&["なん", "ナン"])
        && is_copula(pieces.get(at + 1))
        && is_opening(before(pieces, at, 1))
        && ends_call(pieces.get(at + 2))
        && !has_subject(pieces, at)
}

/// The tokenizer can make a single name out of repeated katakana calls: ナンダナンダ, ナンダ・ナンダ.
pub(super) fn repeated_katakana_calls(pieces: Vec<Piece>) -> Vec<Piece> {
    let mut out = Vec::with_capacity(pieces.len());
    for (at, piece) in pieces.iter().enumerate() {
        let parts: Vec<&str> = piece.surface.split('・').collect();
        let is_calls = |part: &&str| !part.is_empty() && part.replace("ナンダ", "").is_empty();
        let count: usize = parts.iter().map(|part| part.matches("ナンダ").count()).sum();
        if count < 2 || !parts.iter().all(is_calls) || is_after_name(pieces.get(at + 1)) {
            out.push(piece.clone());
            continue;
        }
        for (at, part) in parts.iter().enumerate() {
            out.extend((at > 0).then(|| Piece::kana("・", "記号", "一般")));
            out.extend(part.matches("ナンダ").map(call));
        }
    }
    out
}

/// After the call 何だ, IPADIC can take the particle よ and adverb もう for the verb よむ.
pub(super) fn particle_before_mou(mut pieces: Vec<Piece>) -> Vec<Piece> {
    let is_mistaken = |at: &usize| {
        let is_verb = pieces[at - 1].surface == "何だ" && pieces[*at].surface == "よも" && pieces[*at].base == "よむ";
        is_verb && pieces[at + 1].surface == "う" && !pieces.get(at + 2).is_some_and(|next| next.surface == "よ")
    };
    for at in (1..pieces.len().saturating_sub(1)).filter(is_mistaken).collect::<Vec<_>>() {
        pieces[at] = Piece::kana("よ", "助詞", "終助詞");
        pieces[at + 1] = Piece { spoken: Some("もー".to_string()), ..Piece::kana("もう", "副詞", "一般") };
    }
    pieces
}

/// Clause marks can make the dictionaries read なんだ as な / ん / だ.
pub(super) fn nan_after_mark(pieces: &[Piece]) -> Vec<Piece> {
    let mut out: Vec<Piece> = Vec::with_capacity(pieces.len());
    let mut at = 0;
    while at < pieces.len() {
        let is_split = matches!(&pieces[at..], [na, n, da, ..]
            if na.surface == "な" && n.surface == "ん" && da.surface == "だ" && da.starts_copula);
        let is_after_mark = before(pieces, at, 1).is_some_and(|mark| mark.surface.chars().all(|letter| ",!?".contains(letter)));
        if is_split && is_after_mark {
            out.push(nan("なん"));
            at += 2;
        } else {
            out.push(pieces[at].clone());
            at += 1;
        }
    }
    out
}

/// The particles of なんじゃいな after なん and じゃ, each a word of its own.
fn final_nanja_particles(pieces: Vec<Piece>) -> Vec<Piece> {
    let is_final = |piece: &Piece| piece.is("助詞") && piece.surface.chars().all(|letter| NANJA_FINAL_PARTICLES.contains(letter));
    let split = |(at, piece): (usize, &Piece)| {
        let is_explained = before(&pieces, at, 2).is_some_and(|head| head.surface == "なん" && head.base == "なんだ")
            && before(&pieces, at, 1).is_some_and(|last| last.surface == "じゃ");
        let attached = piece.surface.strip_prefix('い');
        let is_particle = attached.is_some_and(|rest| rest.chars().all(|letter| NANJA_FINAL_PARTICLES.contains(letter)));
        if is_explained && is_particle && pieces[at + 1..].iter().take_while(|piece| !piece.is("記号")).all(is_final) {
            piece.surface.chars().map(|letter| Piece::kana(letter, "助詞", "終助詞")).collect()
        } else {
            vec![piece.clone()]
        }
    };
    pieces.iter().enumerate().flat_map(split).collect()
}

impl Japanese {
    /// IPADIC can call 何だ an interjection after a topic; both dictionaries split an opening なんだ.
    pub(super) fn nanda(&self, pieces: &[Piece]) -> Vec<Piece> {
        let mut out: Vec<Piece> = Vec::with_capacity(pieces.len());
        let mut at = 0;
        while at < pieces.len() {
            let piece = &pieces[at];
            let length = rewritten_length(pieces, at);
            if let Some((words, count)) = self.explained(pieces, at) {
                out.extend(words);
                at += count;
            } else if length > 0 {
                let surface = written(&pieces[at..at + length]);
                if has_subject(pieces, at) {
                    out.extend(question(&surface))
                } else {
                    out.push(call(surface))
                }
                at += length;
            } else if is_question(pieces, at) {
                out.extend(question(&piece.surface));
                at += 1;
            } else if is_call(pieces, at) {
                out.push(call(written(&pieces[at..at + 2])));
                at += 2;
            } else {
                out.push(piece.clone());
                at += 1;
            }
        }
        final_nanja_particles(out)
    }

    /// The copula after 何なん as it would be read after a noun, even if the dictionary joined its pieces, and how many pieces it takes.
    fn explained(&self, pieces: &[Piece], at: usize) -> Option<(Vec<Piece>, usize)> {
        before(pieces, at, 1).filter(|last| last.is_written(&["何", "なん"]))?;
        let rest = written(&pieces[at..]);
        let copula = rest.strip_prefix("なん").filter(|rest| rest.starts_with(['だ', 'で']) || rest.starts_with("じゃ"))?;
        let read = self.pieces(&format!("花{copula}"));
        let (flower, tail) = read.split_first()?;
        let first = tail.first()?;
        let is_de = first.surface == "で" && first.is("助詞");
        let is_read = first.starts_copula || first.surface.starts_with("じゃ") || is_de;
        if flower.surface != "花" || !is_read {
            return None;
        }
        let ends: Vec<usize> = pieces[at..]
            .iter()
            .scan(0, |end, piece| {
                *end += piece.length();
                Some(*end)
            })
            .collect();
        let mut end = 2;
        let (last, count) = tail.iter().enumerate().find_map(|(last, piece)| {
            end += piece.length();
            Some((last, ends.iter().position(|&one| one == end)? + 1))
        })?;
        let head = nan("なん").listed_as("なんだ");
        Some((std::iter::once(head).chain(tail[..=last].iter().cloned()).collect(), count))
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn pieces(words: &[(&str, &str)]) -> Vec<Piece> {
        words.iter().map(|(surface, kind)| Piece::kana(*surface, kind, "*")).collect()
    }

    #[test]
    fn nanda_cut_in_three_is_one_after_a_subject_or_a_noun() {
        let rewritten = |before: Piece| {
            let split = [before, Piece::kana("な", "助動詞", "*"), Piece::kana("ん", "名詞", "非自立"), da("だ")];
            rewritten_length(&split, 1)
        };
        assert_eq!(rewritten(Piece::kana("は", "助詞", "係助詞")), 3);
        assert_eq!(rewritten(Piece::kana("これ", "名詞", "代名詞")), 3);
        assert_eq!(rewritten(Piece::kana("きれい", "形容詞", "自立")), 0);
    }

    #[test]
    fn a_particle_before_mou_is_told_from_the_verb() {
        let read = |words: &[(&str, &str)]| {
            let mut pieces = pieces(words);
            pieces[1].base = "よむ".to_string();
            written_apart(&particle_before_mou(pieces))
        };
        assert_eq!(read(&[("何だ", "感動詞"), ("よも", "動詞"), ("う", "助動詞")]), "何だ よ もう");
        // 読もうよ, let's read.
        assert_eq!(read(&[("何だ", "感動詞"), ("よも", "動詞"), ("う", "助動詞"), ("よ", "助詞")]), "何だ よも う よ");
        assert_eq!(read(&[("何だ", "感動詞"), ("よも", "動詞"), ("や", "助詞")]), "何だ よも や");
        assert_eq!(read(&[("本", "名詞"), ("よも", "動詞"), ("う", "助動詞")]), "本 よも う");
    }

    fn written_apart(pieces: &[Piece]) -> String {
        pieces.iter().map(|piece| piece.surface.as_str()).collect::<Vec<_>>().join(" ")
    }
}
