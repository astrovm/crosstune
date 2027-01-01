//! Pieces the dictionary splits but that read as one, like 二人, ふたり rather than に and にん, and words read as lyrics sing them: 側 on its own is そば, 君の
//! 側で, but after the side it is, こっち側, がわ.

use super::Japanese;
use super::cuts::is_voiced;
use super::numbers::{
    counted, digits_as_written, hundreds, is_counter, kanji_digit, minutes, minutes_after_digits, said_before, with_counter,
};
use super::piece::{Piece, Reader, before, is_said, last_kana, last_of, length, without_first, without_last, written};
use super::small_kana::feature;
use crate::kana::{hiragana, is_han};
use std::ops::Range;

/// The most pieces a word JMdict lists is looked for in: 水車 小屋, 一言 一句.
const LISTED_PIECES: usize = 5;

/// How many times, said in kana: いちど, なんど.
const TIMES: [&str; 12] =
    ["いちど", "にど", "さんど", "よんど", "ごど", "ろくど", "ななど", "はちど", "きゅうど", "じゅうど", "なんど", "いくど"];

/// A kana said with a voice: さ as ざ, は as ば.
fn voiced(kana: char) -> char {
    if "かきくけこさしすせそたちつてとはひふへほ".contains(kana) { super::piece::full_size(kana) } else { kana }
}

fn noun(surface: impl Into<String>, kana: impl Into<String>) -> Piece {
    Piece::ruled(surface, kana, "名詞", "一般")
}

/// The dictionary's piece, read as the noun it is alone.
fn as_noun(piece: &Piece, kana: impl Into<String>) -> Piece {
    piece.read_as(kana, "名詞", "一般")
}

fn nadenade() -> Piece {
    noun("なでなで", "なでなで")
}

fn is_mistaken_tari_verb(piece: &Piece) -> bool {
    piece.is("動詞") && piece.surface.ends_with('ん') && !piece.base.ends_with(['む', 'ぶ', 'ぬ'])
}

/// Whether a suffix of one kanji said with a voice, 日 as び or 星 as ぼし, stands after a piece with no word to be the second half of: one the
/// dictionary takes for a name or an adverb in kana, いつか日 and いつの日, or how many times, 一度星 and いちど星 (a number and 度, or its kana). Then
/// the suffix is the noun it is alone, ひ and ほし.
fn stands_apart(last: &Piece, piece: &Piece) -> bool {
    if piece.subkind != "接尾" || !piece.only().is_some_and(is_han) || !is_voiced(&piece.kana) {
        return false;
    }
    let is_times = last.subkind == "接尾" && last.surface == "度";
    let is_apart = TIMES.contains(&last.kana.as_str()) || matches!(last.subkind.as_str(), "副詞可能" | "固有名詞");
    is_times || (is_apart && last.surface.chars().all(is_said))
}

/// Whether the last of `ahead` is a counter after a number, one kanji after it, 本 after 百, or a number's kanji and a counter in one word, 千本.
fn ends_in_count(ahead: &[Piece]) -> bool {
    let is_numeral = |letter: char| "一二三四五六七八九十百千何".contains(letter);
    let Some((last, ahead)) = ahead.split_last() else { return false };
    if last.length() == 1 {
        return is_counter(last) && ahead.last().is_some_and(Piece::is_number);
    }
    without_last(&last.surface, 1).chars().all(is_numeral) && is_han(last.last()) && !is_numeral(last.last())
}

/// Whether 君 after a piece follows a name: one the dictionary knows, or one in katakana.
fn is_name(piece: &Piece) -> bool {
    piece.subkind == "固有名詞" || piece.is_katakana()
}

/// Whether 側 after a piece is a side of it: after kanji or katakana, 反対側 and サーバー側, or a way, こっち側.
fn has_side(piece: &Piece) -> bool {
    const SIDES: [&str; 9] = ["こっち", "そっち", "あっち", "どっち", "こちら", "そちら", "あちら", "どちら", "向こう"];
    piece.is_written(&SIDES) || piece.ends_in_kanji_or_katakana()
}

/// An adjective's stem of kanji and し, which can't go on with て or た: 愛して and 楽して are the verbs, あいして and らくして.
fn verb_stem<'p>(last: &'p Piece, piece: &Piece) -> Option<&'p str> {
    let stem = last.surface.strip_suffix('し').filter(|stem| !stem.is_empty() && stem.chars().all(is_han))?;
    (last.is("形容詞") && matches!(piece.first(), 'て' | 'た')).then_some(stem)
}

/// One way to read the pieces at a place: how many of those already read it takes back, what they read as, and how many it goes on past.
struct Rule {
    back: usize,
    words: Vec<Piece>,
    count: usize,
}

/// The piece read, with those before it as they are.
fn alone(word: Piece) -> Option<Rule> {
    Some(Rule { back: 0, words: vec![word], count: 1 })
}

/// The piece and the last `back` read as these.
fn instead(back: usize, words: Vec<Piece>) -> Option<Rule> {
    Some(Rule { back, words, count: 1 })
}

impl Japanese {
    pub(super) fn together(&self, pieces: &[Piece]) -> Vec<Piece> {
        let mut out: Vec<Piece> = Vec::with_capacity(pieces.len());
        let mut at = 0;
        while at < pieces.len() {
            let rule = self.stroked(&out, pieces, at).or_else(|| self.voiced_tari(&out, pieces, at));
            let rule = rule.or_else(|| self.counting(&out, pieces, at)).or_else(|| self.affixes(&out, pieces, at));
            match rule.or_else(|| self.sung(&out, pieces, at)) {
                Some(rule) => {
                    out.truncate(out.len() - rule.back);
                    out.extend(rule.words);
                    at += rule.count;
                }
                None => {
                    out.push(pieces[at].clone());
                    at += 1;
                }
            }
        }
        digits_as_written(self.listed_words(self.potential_verbs(&out)))
    }

    /// なでなで and ひとなで, which the dictionaries cut as the verb なでる and the particles な and で.
    fn stroked(&self, out: &[Piece], pieces: &[Piece], at: usize) -> Option<Rule> {
        let piece = &pieces[at];
        let last = out.last()?;
        let is_all_particles = |pieces: &[Piece]| !pieces.is_empty() && pieces.iter().all(|piece| piece.is("助詞"));
        let after_noun = |text: &str| self.pieces(&format!("花{text}")).split_off(1);
        let is_before = |surface: &str| before(out, out.len(), 2).is_some_and(|piece| piece.surface == surface);
        // The dictionaries can attach a particle to either half of なでなで.
        if last.surface == "な" && is_before("なで") {
            let tail = piece.surface.strip_prefix('で').filter(|tail| !tail.is_empty()).map(|tail| self.pieces(tail));
            if let Some(tail) = tail.filter(|tail| is_all_particles(tail)) {
                return instead(2, [vec![nadenade()], tail].concat());
            }
        }
        // The dictionaries can take と for a form of とる, but verb endings belong to the verb.
        let can_be_particle = !piece.is_one_of(&["動詞", "助動詞"]) || piece.surface == "と";
        if last.surface == "なで" && is_before("なで") && can_be_particle {
            let is_it = |parts: &Vec<Piece>| is_all_particles(parts) && written(parts) == piece.surface;
            let parts = Some(self.pieces(&piece.surface)).filter(is_it).or_else(|| Some(after_noun(&piece.surface)).filter(is_it));
            if let Some(parts) = parts {
                return instead(2, [vec![nadenade()], parts].concat());
            }
        }
        if last.surface == "なでなで" && last.reader == Reader::Rules {
            // A sentence-final が can be labelled as a conjunction, though it follows the noun.
            let text = match piece.kind.as_str() {
                "助詞" => Some(piece.surface.clone()),
                "助動詞" => Some(written(&pieces[at..])),
                _ => None,
            };
            let is_whole = piece.is("助詞");
            let read = text.map(|text| after_noun(&text)).filter(|read| !is_whole || read.len() == 1);
            let read = read.and_then(|read| read.into_iter().next());
            return read.filter(|read| read.surface == piece.surface && read.kind == piece.kind).and_then(alone);
        }
        None
    }

    /// だり after a verb in む, ぶ or ぬ the dictionaries cut, つかんだり, and だりい for だるい.
    fn voiced_tari(&self, out: &[Piece], pieces: &[Piece], at: usize) -> Option<Rule> {
        let (piece, next) = (&pieces[at], pieces.get(at + 1));
        let last = out.last();
        let told = |word: &super::small_kana::Token, which: usize| self.splitter.feature(word, which);
        // だりい is a colloquial だるい, but だり after a predicate is a separate verb ending.
        if last.is_some_and(|last| last.surface == "だり") && piece.surface.starts_with('い') {
            let is_apart = before(out, out.len(), 2).is_none_or(|piece| {
                !piece.is_one_of(&["動詞", "形容詞", "助動詞"]) || (piece.is("助動詞") && piece.surface == "で" && piece.base == "だ")
            });
            if let Some((count, particles)) = self.particles_after(pieces, at, "高い", false, 1).filter(|_| is_apart) {
                let word = Piece::kana("だりい", "形容詞", "自立").listed_as("だるい");
                let particles = particles.into_iter().map(|piece| Piece::ruled(&piece.surface, &piece.kana, "助詞", &piece.subkind));
                return Some(Rule { back: 1, words: std::iter::once(word).chain(particles).collect(), count });
            }
        }
        // IPADIC takes 返し in 投げ返したり for a noun suffix, including its voiced noun reading.
        let is_tari_next = next.is_some_and(|next| matches!(next.kana.as_str(), "たり" | "だり"));
        if last.is_some_and(|last| last.is("動詞")) && piece.subkind == "接尾" && is_tari_next {
            let verb = self.splitter.known_word(&piece.surface).filter(|word| told(word, feature::KIND) == "動詞");
            let reading = verb.map(|word| told(&word, feature::READING)).filter(|reading| reading != "*");
            if let Some(reading) = reading {
                return alone(piece.read_as(hiragana(&reading), "動詞", "非自立"));
            }
        }
        let last = last?;
        if last.is("連体詞") && last.surface.ends_with("んだ") && piece.surface == "り" && piece.is("助動詞") {
            let surface = without_last(&last.surface, 1);
            if let Some((_, base)) = self.voiced_tari_stem(&[noun(surface, surface)]) {
                let verb = Piece::kana(surface, "動詞", "自立").listed_as(base);
                return instead(1, vec![verb, Piece::kana("だり", "助詞", "並立助詞")]);
            }
        }
        if piece.kana != "だり" || !piece.is_grammar() {
            return None;
        }
        let as_read = is_mistaken_tari_verb(last).then(|| as_noun(last, &last.kana));
        let mut candidate = out.to_vec();
        if let Some((last, noun)) = candidate.last_mut().zip(as_read.as_ref()) {
            last.clone_from(noun);
        }
        if let Some((count, base)) = self.voiced_tari_stem(&candidate) {
            let surface = written(&out[out.len() - count..]);
            return instead(count, vec![Piece::kana(surface, "動詞", "自立").listed_as(base), piece.clone()]);
        }
        as_read.map_or_else(|| alone(piece.clone()), |noun| instead(1, vec![noun, piece.clone()]))
    }

    /// A number and its counter, as they sound together.
    fn counting(&self, out: &[Piece], pieces: &[Piece], at: usize) -> Option<Rule> {
        let (piece, next) = (&pieces[at], pieces.get(at + 1));
        let is_nade = |surfaces: &[&str]| out.last().is_some_and(|last| last.is_written(surfaces));
        let before_last = before(out, out.len(), 2);
        let is_after_na = |surfaces: &[&str]| is_nade(&["な"]) && before_last.is_some_and(|before| before.is_written(surfaces));
        let is_suru = next.is_some_and(|next| next.base == "する");
        // A copula after なでなで, standard or Kansai: なでなでだ, なでなでやん, and なでなでやろ, which IPADIC takes for a form of やる.
        let is_copula_next = || {
            let is_volitional = pieces.get(at + 2).is_some_and(|next| next.surface == "う");
            let start = out.iter().rposition(|piece| !piece.is_written(&["な", "なで"])).map_or(0, |at| at + 1);
            let has_object = matches!(&out[..start], [.., object, particle] if particle.is_written(&["を", "も"]) && object.is("名詞"));
            next.is_some_and(|next| {
                let is_copula = next.is("助動詞") && next.is_listed_as(&["だ", "です", "や", "やん"]);
                let is_yaro = next.surface == "やろ";
                !(is_yaro && is_volitional) && (is_copula || (is_yaro && next.base == "やる" && !has_object))
            })
        };
        let is_particle_next = next.is_some_and(|next| next.is("助詞"));
        // The dictionaries can take 一撫で or 撫で撫で + する for な + です.
        let is_joined_next = next.is_some_and(|next| next.is("助動詞") || next.subkind == "接続助詞");
        if piece.surface == "でし" && is_after_na(&["ひと", "なで"]) && is_joined_next {
            let stroke = before_last.map(|before| before.surface.clone() + "なで").unwrap_or_default();
            return instead(2, vec![noun(stroke.clone(), stroke), Piece::kana("し", "動詞", "自立").listed_as("する")]);
        }
        // The passive される can instead leave な and で as particles.
        if piece.surface == "で" && is_after_na(&["なで"]) && (is_suru || is_particle_next || is_copula_next()) {
            return instead(2, vec![nadenade()]);
        }
        let last = out.last()?;
        // Before する or a particle, IPADIC can split these nouns into なでる pieces.
        let is_stroke = (is_nade(&["ひと", "なで"]) && is_suru) || (is_nade(&["なで"]) && (is_particle_next || is_copula_next()));
        if piece.surface == "なで" && is_stroke {
            let stroke = last.surface.clone() + "なで";
            return instead(1, vec![noun(stroke.clone(), stroke)]);
        }
        let is_number_before = before_last.is_some_and(Piece::is_number);
        // 1日中 is the whole word 一日中, all day. The 中 here is じゅう.
        if last.is_written(&["1", "１"]) && piece.surface == "日" && !is_number_before && next.is_some_and(|next| next.surface == "中") {
            let day = noun(last.surface.clone() + "日中", "いちにちじゅう").listed_as("1日中");
            return Some(Rule { back: 1, words: vec![day], count: 2 });
        }
        let whole = last.surface.clone() + &piece.surface;
        if let Some(compound) = self.inflected_compound(last, piece, next) {
            return instead(1, vec![compound]);
        }
        // A 一 or 二 after a number ends it, so it joins nothing: 十一人 is じゅういちにん, as 十三人 is じゅうさんにん.
        let people = match whole.chars().map(|letter| kanji_digit(letter).unwrap_or(letter)).collect::<String>().as_str() {
            _ if is_number_before => None,
            "一人" => Some("ひとり"),
            "二人" => Some("ふたり"),
            "一口" => Some("ひとくち"),
            _ => None,
        };
        // 分 after a number after 寸 or 割 is a tenth of it, ぶ: 四寸四分, 五割五分. Elsewhere, minutes.
        let is_tenth =
            piece.surface == "分" && last.is_number() && before_last.is_some_and(|before| before.surface.ends_with(['寸', '割']));
        let count = || counted(last, piece).filter(|_| !is_tenth);
        if let Some(kana) = people.map(str::to_string).or_else(count) {
            return instead(1, vec![noun(whole, kana)]);
        }
        if let Some(reading) = said_before(out, piece, next) {
            let mut all = out.to_vec();
            with_counter(&mut all, piece, &reading);
            let back = out.len() + 1 - all.len();
            return instead(back, all.split_off(out.len() - back));
        }
        if is_tenth {
            return alone(piece.read("ぶ"));
        }
        if let Some(kana) = minutes_after_digits(last, piece) {
            return alone(piece.read(kana));
        }
        let (number, hundred) = hundreds(&last.kana, &piece.kana).filter(|_| last.is_number() && piece.is_number())?;
        instead(1, vec![last.read(number), piece.read(hundred)])
    }

    /// Suffixes and prefixes with no word to be one of, and the nouns they are alone.
    fn affixes(&self, out: &[Piece], pieces: &[Piece], at: usize) -> Option<Rule> {
        let (piece, next) = (&pieces[at], pieces.get(at + 1));
        let last = out.last();
        if piece.surface == "側" && !last.is_some_and(has_side) {
            return alone(as_noun(piece, "そば"));
        }
        // A suffix of kanji with no noun before it, after a mark or a space or starting the line, 心 after 走れ!, is the word it is on its own: こころ,
        // not しん.
        let is_stray = piece.subkind == "接尾" && !last.is_some_and(Piece::is_word) && piece.surface.chars().all(is_han);
        if let Some(kana) = is_stray.then(|| self.alone(&piece.surface)).flatten() {
            return alone(as_noun(piece, kana));
        }
        // A prefix of kanji goes before a word with kanji, 今世紀 or 前前前世; before one in kana, 今となり, it's a word: いま, not こん.
        let prefix = last.filter(|last| last.is("接頭詞") && last.surface.chars().all(is_han) && !piece.has_kanji());
        if let Some((prefix, kana)) = prefix.and_then(|prefix| Some((prefix, self.alone(&prefix.surface)?))) {
            return instead(1, vec![as_noun(prefix, kana), piece.clone()]);
        }
        // 色 after one kanji or a word in kana is a colour, 涙色 なみだいろ; after a word of more, a character, 地方色 ちほうしょく.
        if piece.surface == "色" && piece.kana == "しょく" && last.is_some_and(|last| last.length() == 1 || !last.has_kanji()) {
            return alone(piece.read("いろ"));
        }
        // 君 is くん after a name, 太郎君; after anything else it's you, 何度君と, きみ.
        if piece.surface == "君" && piece.kana == "くん" && !last.is_some_and(is_name) {
            return alone(piece.read("きみ"));
        }
        let last = last?;
        // 手 after a katakana word and before を, or after a pronoun and before any particle, is a hand, not a suffix naming a person.
        let is_hand =
            next.is_some_and(|next| (last.is_katakana() && next.surface == "を") || (last.subkind == "代名詞" && next.is("助詞")));
        if piece.surface == "手" && piece.kana == "しゅ" && is_hand {
            return alone(as_noun(piece, "て"));
        }
        // A suffix said with a voice after a word it can't be part of is the noun it is alone: いつか日, 一度星.
        if let Some(kana) = stands_apart(last, piece).then(|| self.alone(&piece.surface)).flatten() {
            return alone(as_noun(piece, kana));
        }
        // A noun said with a voice after a number and a counter: 千本桜 せんぼんざくら, 二枚刃 にまいば. All are one word.
        if piece.is_written(&["桜", "刃"]) && ends_in_count(out) {
            let count = if last.length() == 1 { 2 } else { 1 };
            let head = &out[out.len() - count..];
            let mut kana = piece.kana.chars();
            let second: String = kana.next().map(voiced).into_iter().chain(kana).collect();
            let first: String = head.iter().map(|piece| piece.kana.as_str()).collect();
            return instead(count, vec![noun(written(head) + &piece.surface, first + &second)]);
        }
        // 等 after a verb, an adjective or a particle can't be a name, ひとし: it's など.
        if piece.surface == "等" && piece.kana == "ひとし" && (last.is_inflected() || last.is_grammar()) {
            return alone(as_noun(piece, "など"));
        }
        // 印 right after a noun is the second half of a word, said with a voice: 日の丸印 ひのまるじるし, as 矢印 やじるし. A word JMdict lists, 丸印 まるじるし, it
        // reads whole later. After an act in kanji it's the seal stamped for it, いん: 確認印 and 合格印, as JMdict's 訂正印, 受領印 and 届出印. In
        // katakana, チェック印, it's a mark.
        let is_mark = piece.surface == "印" && last.is("名詞") && !last.is_number() && last.ends_in_kanji_or_katakana();
        if is_mark && !self.listed.contains_key(&(last.surface.clone() + "印")) {
            return alone(if last.subkind == "サ変接続" && is_han(last.last()) {
                as_noun(piece, "いん")
            } else if piece.kana == "しるし" {
                piece.read("じるし")
            } else {
                piece.clone()
            });
        }
        None
    }

    /// Words said another way than the dictionary has them, by the word next to them.
    fn sung(&self, out: &[Piece], pieces: &[Piece], at: usize) -> Option<Rule> {
        let (piece, next) = (&pieces[at], pieces.get(at + 1));
        // Both dictionaries read 頭蓋 as medicine says it, とうがい, but it's ずがい alone, as in 頭蓋骨, 頭蓋内 and 頭蓋外, and JMdict gives ずがい first.
        if piece.surface == "頭蓋" {
            return alone(piece.read("ずがい"));
        }
        if let Some((last, stem)) = out.last().and_then(|last| Some((last, verb_stem(last, piece)?))) {
            // The dictionary reads the stem in its new form, 恋 for 戀 in 戀して, as it read the adjective.
            let stem: Vec<char> = stem.chars().map(super::new_form).collect();
            let told = |word: &super::small_kana::Token| match self.splitter.feature(word, feature::READING) {
                reading if reading == "*" => word.surface.clone(),
                reading => hiragana(&reading),
            };
            let kana: String = self.splitter.tokenize(&stem).iter().map(told).collect();
            return instead(1, vec![last.read_as(kana + "し", "動詞", "自立"), piece.clone()]);
        }
        // 何 before d, t or n is なん: 何でも, 何だ, 何と, 何て, 何の, 何なの.
        let what = out.last().filter(|last| last.surface == "何" && last.kana == "なに");
        if let Some(what) = what.filter(|_| "でだどとてのなデダドトテノナ".contains(piece.first())) {
            return instead(1, vec![what.read("なん"), piece.clone()]);
        }
        self.classical(piece, next).or_else(|| minutes(piece, next)).and_then(|kana| alone(piece.read(kana)))
    }

    /// A kana stem split as nouns, or as another verb and its ending, つか + ん in つかんだり, can still be the voiced form of a known verb, つかむ. How
    /// many pieces it is, and the verb.
    fn voiced_tari_stem(&self, pieces: &[Piece]) -> Option<(usize, String)> {
        pieces.last().filter(|last| last.surface.ends_with('ん') && !last.is("動詞"))?;
        let in_kana = |piece: &&Piece| piece.surface.chars().all(|kana| matches!(kana, 'ぁ'..='ん'));
        let count = pieces.iter().rev().take_while(in_kana).count();
        (1..=count).rev().find_map(|count| {
            let stem = written(&pieces[pieces.len() - count..]);
            if length(&stem) < 2 {
                return None;
            }
            let verb = |ending: char| {
                let base = format!("{}{ending}", without_last(&stem, 1));
                // IPADIC writes 死ぬ in kanji and splits its spelling in kana as し + ぬ.
                let written = if base == "しぬ" { "死ぬ" } else { &base };
                let word = self.splitter.known_word(written)?;
                let is_it = self.splitter.feature(&word, feature::KIND) == "動詞"
                    && hiragana(&self.splitter.feature(&word, feature::READING)) == base;
                is_it.then_some(base)
            };
            ['む', 'ぶ', 'ぬ'].into_iter().find_map(verb).map(|base| (count, base))
        })
    }

    /// Before そう, たい or ます, a noun and a particle can stand for two verbs. In 溺れ死にたい, read 溺れ死 and に as 溺れ and 死に. Only a verb stem can take たい
    /// or ます.
    fn inflected_compound(&self, last: &Piece, ending: &Piece, next: Option<&Piece>) -> Option<Piece> {
        let next = next.filter(|_| ending.is_grammar())?;
        let needs_stem = next.is("助動詞") && next.is_listed_as(&["たい", "ます"]);
        if next.surface != "そう" && !needs_stem {
            return None;
        }
        let verb = |text: &str| self.splitter.known_word(text).filter(|word| self.splitter.feature(word, feature::KIND) == "動詞");
        let left = verb(without_last(&last.surface, 1))?;
        let right = verb(&(last_of(&last.surface, 1).to_string() + &ending.surface))?;
        if needs_stem && self.splitter.feature(&right, feature::FORM) != "連用形" {
            return None;
        }
        let kana: String = [left, right].iter().map(|word| hiragana(&self.splitter.feature(word, feature::READING))).collect();
        Some(Piece::ruled(last.surface.clone() + &ending.surface, kana, "動詞", "自立"))
    }

    /// The piece read as the classical verb the kana written after its kanji make it, 晴る and 流る: the dictionary reads the kanji as the modern word,
    /// はれ and ながれ, but the line ends it with る, as 晴るる空, so the kanji are は and なが. None when the kana after it don't make one, or JMdict has
    /// the modern verb written so, 洒落る しゃれる, whose れ is in its kanji: IPADIC reads 流る and 洒落る alike.
    fn classical(&self, piece: &Piece, next: Option<&Piece>) -> Option<String> {
        let ending = piece.surface.trim_start_matches(is_han);
        let kana = hiragana(ending);
        let over = piece.kana.strip_suffix(&kana)?.strip_suffix('れ').filter(|over| !over.is_empty())?;
        let after = if ending.is_empty() { next.map(Piece::first) } else { ending.chars().next() };
        let is_modern = || self.listed.get(&piece.base).is_some_and(|kana| kana.ends_with("れる"));
        (after == Some('る') && !is_modern()).then(|| over.to_string() + &kana)
    }

    /// How kanji read as a word on their own, when the dictionary has them as one.
    pub(super) fn alone(&self, kanji: &str) -> Option<String> {
        let mut tokens = self.splitter.tokenize(&kanji.chars().collect::<Vec<_>>());
        let word = tokens.pop().filter(|_| tokens.is_empty())?;
        let reading = self.splitter.feature(&word, feature::READING);
        (reading != "*" && self.splitter.feature(&word, feature::SUBKIND) != "接尾").then(|| hiragana(&reading))
    }

    /// The pieces with the readings JMdict lists where those next to each other make one: 体 and 中 are 体中, からだじゅう, and 一番 and 星 are 一番星,
    /// いちばんぼし. A verb is looked up as the dictionary writes it, 肉付く for 肉付いた. Only whole pieces, so 一人舞 is not taken out of 一人舞う; never
    /// starting or ending in a particle, so 今日は stays きょうは; and never one piece alone when the dictionary knows it, as 上野 うえの, which JMdict has
    /// only as こうずけ. An unread kanji followed by る or るる can use its one JMdict reading. Never takes a number that starts a longer word, 一重 of
    /// 一重項, nor one that ends a longer number, 三日 of 十三日.
    fn listed_words(&self, pieces: Vec<Piece>) -> Vec<Piece> {
        let mut out = Vec::with_capacity(pieces.len());
        let mut at = 0;
        while at < pieces.len() {
            let counts = (1..=LISTED_PIECES.min(pieces.len() - at)).rev();
            let found = counts.into_iter().find_map(|count| {
                let word = self.listed_as(&pieces[at..at + count])?;
                (!goes_on_past(&pieces, at..at + count) && !goes_on_before(&pieces, at)).then_some((word, count))
            });
            let (word, count) = found.unwrap_or_else(|| (pieces[at].clone(), 1));
            out.push(word);
            at += count;
        }
        out
    }

    /// The one piece a word makes when it's listed and read otherwise than its pieces. Only the last may be a verb or an adjective: one before goes
    /// on into the next word, 溺れ in 溺れ死にそう, not into a noun JMdict lists, 溺れ死に おぼれじに.
    fn listed_as(&self, word: &[Piece]) -> Option<Piece> {
        let (last, ahead) = word.split_last()?;
        if !is_han(word[0].first()) || ahead.iter().any(|piece| piece.is_grammar() || piece.is_inflected()) {
            return None;
        }
        let surface = written(word);
        let listed = self.listed.get(&surface);
        // IPADIC already reads 溺れ死 as おぼれじに before に. When JMdict gives the whole word 溺れ死に that same reading, keep it together so the last
        // kana is read only once.
        if let Some(kana) = listed.filter(|kana| !ahead.is_empty() && **kana == word[0].kana) {
            return Some(Piece::ruled(surface, kana, &word[0].kind, &word[0].subkind).by(Reader::Dictionary));
        }
        let is_unread_ru = word.iter().any(Piece::is_unknown) && matches!(without_first(&surface, 1), "る" | "るる");
        let is_word = !last.is_grammar() && !ahead.is_empty() && surface.chars().filter(|&letter| is_han(letter)).count() >= 2;
        if !is_unread_ru && !is_word {
            return None;
        }
        let kana = listed.cloned().or_else(|| self.conjugated(ahead, last))?;
        let read: String = word.iter().map(|piece| piece.kana.as_str()).collect();
        let (kind, subkind) = if is_unread_ru { ("動詞", "自立") } else { (last.kind.as_str(), last.subkind.as_str()) };
        (kana != read).then(|| Piece::ruled(surface, kana, kind, subkind).by(Reader::Dictionary))
    }

    /// How a word reads when its last piece is a verb or an adjective JMdict has in its dictionary form: 肉付い as 肉付く, にくづく, so にくづい. It's
    /// looked up as written, with the dictionary form's ending.
    fn conjugated(&self, ahead: &[Piece], last: &Piece) -> Option<String> {
        let (ending, listed_ending) = (last_kana(&last.surface), last_kana(&last.base));
        let stem = last.surface.strip_suffix(ending).filter(|_| last.is_inflected())?;
        let kana = self.listed.get(&(written(ahead) + stem + listed_ending))?;
        kana.strip_suffix(hiragana(listed_ending).as_str()).map(|kana| kana.to_string() + &hiragana(ending))
    }

    /// Rejoins a kanji 五段 verb in う whose potential in える IPADIC lacks and splits before える or え (云える as 云 うん + える, 云えない as 云 + え + ない, 狂え
    /// る as 狂 きょう + える), and keeps a negative ない right after a verb's え stem as an auxiliary so both dictionaries group 云えない as one word.
    fn potential_verbs(&self, pieces: &[Piece]) -> Vec<Piece> {
        let mut out: Vec<Piece> = Vec::with_capacity(pieces.len());
        let mut at = 0;
        while let Some(piece) = pieces.get(at) {
            if let Some(verb) = self.potential_verb(&pieces[at..]) {
                out.push(verb);
                at += 2;
                continue;
            }
            // IPADIC tags ない after a split or UniDic-only potential stem (云え, 狂え) as an adjective.
            let is_negative = piece.is("形容詞")
                && piece.base == "ない"
                && out.last().is_some_and(|verb| verb.is("動詞") && verb.surface.ends_with(['え', 'エ']));
            out.push(if is_negative { Piece { kind: "助動詞".to_string(), ..piece.clone() } } else { piece.clone() });
            at += 1;
        }
        out
    }

    fn potential_verb(&self, pieces: &[Piece]) -> Option<Piece> {
        let [head, tail, rest @ ..] = pieces else { return None };
        let is_negative = tail.is_written(&["え", "エ"]) && rest.first().is_some_and(|next| next.base == "ない");
        if !head.has_kanji() || (tail.base != "える" && !is_negative) {
            return None;
        }
        let verb = self.splitter.known_word(&format!("{}う", head.surface))?;
        let kana = hiragana(&self.splitter.feature(&verb, feature::READING));
        let is_godan = self.splitter.feature(&verb, feature::CONJUGATION).starts_with("五段");
        let word = Piece::ruled(head.surface.clone() + &tail.surface, without_last(&kana, 1).to_string() + &tail.kana, "動詞", "自立");
        is_godan.then(|| word.listed_as(head.surface.clone() + "える"))
    }
}

/// A number keeps the following digit or day counter. JMdict's 三日 in 十三日 would give じゅうみっか instead of じゅうさんにち. Its 日限り in 1日限り would read
/// ひぎり instead of にちかぎり.
fn goes_on_before(pieces: &[Piece], at: usize) -> bool {
    (pieces[at].is_number() || pieces[at].surface == "日") && before(pieces, at, 1).is_some_and(Piece::is_number)
}

/// Whether the pieces at a place start with a number and go on into a noun in kanji: then they're the start of a longer word, 一重 of 一重項
/// いちじゅうこう or 二五 of 二五進法, which JMdict's 一重 ひとえ and the dictionary's 二十五 don't read. Kana end a word, 一重の, and so does a verb, 三尺下がって. A
/// word that starts with no number goes on as JMdict reads it, 保湿剤.
fn goes_on_past(pieces: &[Piece], place: Range<usize>) -> bool {
    pieces[place.start].is_number()
        && is_han(pieces[place.end - 1].last())
        && pieces.get(place.end).is_some_and(|next| is_han(next.first()) && !next.is_inflected())
}

#[cfg(test)]
mod tests {
    use super::*;

    use crate::japanese::shipped;

    #[test]
    fn a_kana_is_said_with_a_voice_when_it_has_one() {
        assert_eq!(['さ', 'は', 'や'].map(voiced), ['ざ', 'ば', 'や']);
    }

    #[test]
    fn nothing_ends_in_no_count() {
        assert!(!ends_in_count(&[]));
        assert!(ends_in_count(&[noun("千本", "せんぼん")]));
    }

    /// What the pieces of a line read as, each rule given them as `rule` does.
    fn read(rule: fn(&Japanese, &[Piece], &[Piece], usize) -> Option<Rule>, out: &[Piece], pieces: &[Piece]) -> Option<String> {
        let words = rule(shipped()?, out, pieces, 0)?.words;
        Some(words.iter().map(|word| format!("{}:{}", word.surface, word.kind)).collect::<Vec<_>>().join(" "))
    }

    #[test]
    fn a_particle_after_a_stroke_is_read_as_after_a_noun() {
        let da = [Piece::kana("だ", "助動詞", "*")];
        assert_eq!(read(Japanese::stroked, &[nadenade()], &da).as_deref(), Some("だ:助動詞"));
        // Read by a dictionary, it's what the dictionary has before it too.
        assert_eq!(read(Japanese::stroked, &[nadenade().by(Reader::Dictionary)], &da), None);
    }

    #[test]
    fn nda_and_ri_are_the_end_of_a_verb_when_there_is_one() {
        let tari =
            |last: &str, kind: &str| read(Japanese::voiced_tari, &[Piece::kana(last, "連体詞", "*")], &[Piece::kana("り", kind, "*")]);
        assert_eq!(tari("とんだ", "助動詞").as_deref(), Some("とん:動詞 だり:助詞"));
        assert_eq!(tari("とんだ", "助詞"), None);
        assert_eq!(tari("ほげんだ", "助動詞"), None);
    }

    #[test]
    fn nadenade_goes_on_with_a_copula_only() {
        let stroke = |kind: &str, base: &str| {
            let next = Piece::kana("やろ", kind, "*").listed_as(base);
            read(Japanese::counting, &[Piece::kana("なで", "動詞", "自立")], &[Piece::kana("なで", "動詞", "自立"), next])
        };
        assert_eq!(stroke("動詞", "やる").as_deref(), Some("なでなで:名詞"));
        assert_eq!(stroke("感動詞", "やろ"), None);
    }
}
