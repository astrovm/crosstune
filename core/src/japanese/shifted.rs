//! Colloquial adjectives, すげえ for すごい and うめぇ for うまい, and nouns, おめえ for お前, which the dictionaries cut in pieces, and Kansai's ええ for いい.

use super::Japanese;
use super::phrases::{explains, goes_on, has_object, is_question, marked_subject, phrase_ends, starts_phrase};
use super::piece::{Piece, before, is_all_blank, is_pause, length, some_from, without_first, without_last, written};
use super::small_kana::{Token, feature};
use crate::kana::{hiragana, is_kanji};
use crate::text::is_letter;
use std::borrow::Cow;

/// Each kana of the え row, and what the shifted adjective said before it: すげえ from すごい, こええ from こわい, はええ from はやい, つええ from つよい.
const SHIFTED_E: [(char, &str); 13] = [
    ('え', "わやよ"),
    ('け', "かこ"),
    ('げ', "がご"),
    ('せ', "さそ"),
    ('ぜ', "ざぞ"),
    ('て', "たと"),
    ('で', "だど"),
    ('ね', "なの"),
    ('へ', "はほ"),
    ('べ', "ばぼ"),
    ('ぺ', "ぱぽ"),
    ('め', "まも"),
    ('れ', "らろ"),
];

/// The same of the い row: さみい from さむい.
const SHIFTED_I: [(char, char); 11] = [
    ('き', 'く'),
    ('ぎ', 'ぐ'),
    ('し', 'す'),
    ('じ', 'ず'),
    ('ち', 'つ'),
    ('に', 'ぬ'),
    ('ひ', 'ふ'),
    ('び', 'ぶ'),
    ('ぴ', 'ぷ'),
    ('み', 'む'),
    ('り', 'る'),
];

/// Particles は never follows, so はええ after them is 早い: 足がはええ, 金をはええ奴, 足もはええ, 母ははええ, あいつでもはええ, 足さえはええ, これしかはええ道,
/// 急げばはええ, 見たけどはええ.
const NO_TOPIC_AFTER: [&str; 11] = ["が", "を", "も", "は", "でも", "さえ", "しか", "ば", "けど", "けれど", "けれども"];

/// How many pieces after ええ tell what it is.
const EE_CONTEXT: usize = 4;

/// What draws a shifted adjective out: え, ぇ or ー.
pub(super) const DRAWN_E: [&str; 3] = ["え", "ぇ", "ー"];

fn shifted_e(kana: char) -> Option<&'static str> {
    SHIFTED_E.iter().find(|(shifted, _)| *shifted == kana).map(|(_, row)| *row)
}

/// The adjective in いい a word says with ええ: かわいい for かわええ and かわえー. One kana before, かええ, is too short to tell.
fn said_ee(surface: &str) -> Option<String> {
    let stem = without_last(surface, 1).strip_suffix('え')?;
    (length(stem) > 1).then(|| format!("{stem}いい"))
}

/// The adjectives whose ending a word can be.
fn roots(surface: &str) -> Vec<String> {
    let stem = without_last(surface, 1);
    let Some(last) = stem.chars().next_back() else { return Vec::new() };
    let rest = without_last(stem, 1);
    let mut roots = Vec::new();
    // かわええ says かわいい's いい as ええ, as Kansai does, before the え said for わ, や or よ: not かわよい.
    if surface.ends_with(['え', 'ー']) {
        roots.extend(said_ee(surface));
        if let Some(row) = shifted_e(last) {
            roots.extend(row.chars().map(|kana| format!("{rest}{kana}い")));
            // かっけえ shifts かっこいい's こ and says its いい as え.
            roots.extend(row.chars().next_back().map(|kana| format!("{rest}{kana}いい")));
        }
        roots.extend(is_kanji(last).then(|| format!("{stem}い")));
    } else if surface.ends_with('い')
        && let Some((_, kana)) = SHIFTED_I.iter().find(|(shifted, _)| *shifted == last)
    {
        roots.push(format!("{rest}{kana}い"));
        roots.extend(rest.ends_with(is_kanji).then(|| format!("{rest}い")));
    }
    roots
}

/// What follows a shifted word, which tells an adjective, すげえよ, from a noun, おめえは.
#[derive(Clone, Copy, PartialEq, Eq)]
enum Place {
    Predicate,
    Modifies,
    Argument,
    Other,
}

fn place_before(next: Option<&Piece>) -> Place {
    const PREDICATE_ENDINGS: [&str; 8] = ["と", "って", "っす", "だろ", "だろう", "でしょ", "でしょう", "じゃん"];
    let Some(next) = next.filter(|next| next.surface.contains(is_letter)) else { return Place::Predicate };
    // A particle that ends or joins a phrase, or です in any form, as in あめえです and おせえでした. Before the particles that mark a noun: the が that
    // joins two clauses ends one, すげえが、弟は.
    let ends_phrase = next.is("助詞") && matches!(next.subkind.as_str(), "終助詞" | "接続助詞");
    if ends_phrase || next.is_written(&PREDICATE_ENDINGS) || next.base == "です" {
        Place::Predicate
    } else if next.is("助詞") && next.is_written(&["を", "が", "は", "に", "も", "へ", "で"]) {
        Place::Argument
    } else if next.is("名詞") {
        // Any noun after it, こと as much as 奴: あめえこと is 甘いこと.
        Place::Modifies
    } else {
        Place::Other
    }
}

/// A past verb followed only by its particles and a filler, as in きたねえ.
fn is_past_verb(span: &[Piece]) -> bool {
    matches!(span, [verb, past, rest @ ..]
        if verb.is("動詞") && past.is("助動詞") && past.base == "た" && rest.iter().all(|piece| piece.is_one_of(&["助詞", "フィラー"])))
}

/// IPADIC can tag や in 君やええ and で in 静かでええ as forms of だ. Both can precede the adjective ええ.
fn allows_ee(piece: &Piece) -> bool {
    piece.is("助詞") || (piece.is_written(&["や", "で"]) && piece.is("助動詞"))
}

/// Whether `first`, a よ, は or や before ええ, can't be a particle after the pieces ahead of it, so its kana start a shifted adjective. It can't start
/// the line, or come after a mark or a word that only goes before a noun (この, そんな, 大きな): はええ and このよええ are 早い and 弱い. After another
/// particle, only は can, and not after one of [`NO_TOPIC_AFTER`]: 足がはええ, 母ははええ and そうだよはええ are 早い, where 君にはええ, 今だけはええ and この日ばかり
/// はええ are は and ええ. Between a noun and its noun, after の, it's the adjective too: 足のはええ奴 is a quick guy, where 走るのはええ is は and ええ, and
/// 見るのはええこと is a good thing.
fn cant_be_particle(first: &Piece, ahead: &[Piece], after: &[Piece]) -> bool {
    let Some(last) = ahead.last() else { return true };
    let is_between_nouns = last.surface == "の" && before(ahead, ahead.len(), 2).is_some_and(|noun| noun.is("名詞")) && is_noun_next(after);
    let is_after_particle = last.is("助詞") && (first.surface != "は" || is_no_topic_after(last, ahead, after));
    last.is("連体詞") || !last.is_word() || is_between_nouns || is_after_particle
}

/// Whether は can't follow the particle last in `ahead`: one of [`NO_TOPIC_AFTER`], or one tagged only as ending a sentence (よ, but not か, which is
/// tagged as more, so 何かはええ keeps は). でも after a question word means "any", and は can follow it, but only when what comes after ええ says "not":
/// 何でもはええわけやない and 誰でもはええってもんちゃう are は and ええ, where いつでもはええな (always quick) and あいつでもはええ are 早い.
fn is_no_topic_after(last: &Piece, ahead: &[Piece], after: &[Piece]) -> bool {
    let is_any = || last.surface == "でも" && is_asked_before(ahead) && says_not(after);
    last.subkind == "終助詞" || (last.is_written(&NO_TOPIC_AFTER) && !is_any())
}

/// Whether a question word comes right before the でも last in `ahead` after a pronoun, 俺何でも, or starts its phrase: 何でも, どいつでも, どんな人でも, どんな小さな
/// 事でも, 何時でも (何 and 時). The tags can't tell 何 from あいつ, so the words are looked up. The phrase starts after nothing, a mark or a particle
/// (君は何でも, どこの誰でも): 派手なんでも is な and ん, the flashy one, and ボロなんでも only ends in なん.
fn is_asked_before(ahead: &[Piece]) -> bool {
    let phrase = &ahead[..ahead.len() - 1];
    // Only with two words before でも can a pronoun change what the start of the phrase says. 俺何でも asks, while なにあんたでも is "even you".
    if let [.., one, last] = phrase {
        if is_question(last) && one.subkind == "代名詞" {
            return true;
        }
        if !is_question(last) && last.subkind == "代名詞" {
            return false;
        }
    }
    let start = (1..phrase.len()).rev().find(|&at| starts_phrase(phrase, at)).unwrap_or(0);
    phrase.get(start).is_some_and(is_question)
}

/// Whether the pieces after ええ say "not", as わけやない, ってもんちゃう and わけあらへん do: a tail that can carry it starts them, and a "not" is among the
/// first four. いつでもはええもんな (always quick, after all), いつでもはええわけだ and いつでもはええって say no "not". The へん of もんやあらへん is the fourth piece.
fn says_not(after: &[Piece]) -> bool {
    let next = written(some_from(after, 0, 2));
    // ない (ねえ too), ちゃう, あらへん, or ん after a verb, as in 言えん.
    let is_not = |piece: &Piece| {
        piece.is_listed_as(&["ない", "ちゃう"]) || piece.surface.ends_with("へん") || (piece.surface == "ん" && piece.is("助動詞"))
    };
    let goes_on = |piece: &&Piece| piece.surface.contains(is_letter) || is_all_blank(&piece.surface);
    ["わけ", "もん", "って", "と"].iter().any(|start| next.starts_with(start))
        && some_from(after, 0, EE_CONTEXT).iter().take_while(goes_on).any(is_not)
}

/// A noun comes first, as 奴 in 足のはええ奴. Not the ん that explains, 今のはええんちゃう. A の is the ones only with a case particle after it, 足のはええのが好き.
/// Before のだ, のか and のさ it explains, and ええ says what it is, so it's いい. Before のは and のも it can be the ones too, but 君のはええのは can be
/// either, so they keep は and ええ.
fn is_noun_next(after: &[Piece]) -> bool {
    let is_case = after.get(1).is_some_and(|next| next.subkind == "格助詞");
    after.first().is_some_and(|noun| noun.is("名詞") && noun.surface != "ん" && (noun.surface != "の" || is_case))
}

/// よ, は or や before ええ, as in 友よええ歌 and 母はええ人, where the word before makes it a particle.
fn is_particle_before_ee(text: &str, first: &Piece, ahead: &[Piece], after: &[Piece]) -> bool {
    let is_ee = text.strip_prefix(&first.surface).is_some_and(|rest| rest.starts_with('え'));
    is_ee && allows_ee(first) && first.is_written(&["よ", "は", "や"]) && !cant_be_particle(first, ahead, after)
}

/// An interjection drawn out stays: あれえ？ and あれー, huh, not あらい. A particle after a noun doesn't: みい in 今日ねみい and しい in まじやしい are no words
/// there.
fn is_drawn_interjection(first: &Piece, text: &str) -> bool {
    first.is("感動詞") && without_first(text, first.length()).chars().all(|kana| matches!(kana, 'え' | 'ー'))
}

fn stays_as_split(text: &str, span: &[Piece], ahead: &[Piece], after: &[Piece]) -> bool {
    let is_object =
        has_object(ahead) && (phrase_ends(after) || after.first().is_some_and(|next| !super::piece::is_word_letter(next.first())));
    is_object || is_particle_before_ee(text, &span[0], ahead, after) || is_drawn_interjection(&span[0], text) || is_past_verb(span)
}

/// A noun after a possessor's の, at a pause or before a particle that marks it as a noun.
fn follows_possessor(ahead: &[Piece], next: Option<&Piece>) -> bool {
    let is_possessed = matches!(ahead, [.., owner, no] if no.surface == "の" && owner.is_noun());
    is_possessed && (is_pause(next) || place_before(next) == Place::Argument)
}

/// Kana too short to be a word shifted, ねえ, and a kanji verb before え, 押せえ, are no adjective.
fn can_shift(text: &str, first: &Piece) -> bool {
    let has_kanji = text.contains(is_kanji);
    (length(text) > 2 || text.starts_with(is_kanji)) && (!has_kanji || !first.is("動詞"))
}

/// A noun right after a word, bar the ん and の that explain, and a noun said long, あめーちょうだい, candy.
fn modifies_noun(ending: &str, first: &Piece, next: Option<&Piece>) -> bool {
    next.is_some_and(|next| next.is("名詞") && next.surface.contains(is_letter) && !explains(next))
        && !ending.starts_with('て')
        && !(first.is("名詞") && ending.ends_with('ー'))
}

/// Whether the pieces end at a sentence or quote start, excluding a shout right after a case particle (弟がそこに！いてえ！).
fn starts_sentence(ahead: &[Piece]) -> bool {
    let Some(at) = ahead.iter().rposition(|piece| !is_all_blank(&piece.surface)) else { return true };
    let mark = &ahead[at].surface;
    let is_shout = mark.contains(['！', '？', '!', '?']) && !before(ahead, at, 1).is_some_and(|last| last.subkind == "格助詞");
    mark == "。" || super::nanda::is_opening_mark(&ahead[at]) || is_shout
}

/// Whether a real split reads as the adjective where it stands. Kansai's ええ said for いい, かわ ええ or かっこ ええ, is the adjective wherever it is, as
/// its pieces mean nothing else. A command can't take a noun after it, so before one, せめえ部屋, the word is the adjective, bar a verb's て,
/// いてえ奴, and くれ, which a quantity can take, これくれえ. Elsewhere it is when it starts the phrase, or follows its subject, and ends it.
fn can_join(text: &str, first: &Piece, ahead: &[Piece], after: &[Piece], adjective: &Piece) -> bool {
    if said_ee(text).is_some_and(|ee| ee == adjective.base) {
        return true;
    }
    let subject = marked_subject(ahead).map(|at| &ahead[at]);
    if text.starts_with("くれ") && subject.is_none() {
        return false;
    }
    let ending = text.strip_prefix(&first.surface).unwrap_or(text);
    let is_after_subject = || !first.is("名詞") && subject.is_some_and(|subject| !subject.is_pronoun());
    let starts = || starts_sentence(ahead) || ahead.last().is_some_and(|last| last.subkind == "代名詞") || is_after_subject();
    let ends = || phrase_ends(after) || (first.is("動詞") && goes_on(after));
    modifies_noun(ending, first, after.first()) || (starts() && ends())
}

/// A shifted word, and the particles the rest of its last piece starts, and where the line goes on after them.
struct Match {
    end: usize,
    words: Vec<Piece>,
}

/// The adjective ええ, いい.
fn ee() -> Piece {
    Piece::kana("ええ", "形容詞", "自立").listed_as("いい")
}

fn may_start(last: Option<&Piece>) -> bool {
    let Some(last) = last else { return true };
    let is_de = last.is("助動詞") && last.surface == "で" && last.base == "だ";
    let is_adverb = last.is("形容詞") && last.surface.ends_with('く');
    !last.is_one_of(&["動詞", "形容詞", "助動詞"]) || is_de || last.surface == "まじ" || is_adverb
}

/// Whether the まじ at the start of a word is left to the dictionary: unless it would join the word before it as an auxiliary.
fn is_maji_apart(first: &Piece, last: Option<&Piece>) -> bool {
    first.surface == "まじ" && (!first.is("助動詞") || last.is_none_or(|last| last.is("助詞") || is_all_blank(&last.surface)))
}

/// The noun and the え of one drawn out by a small ぇ, read here as え: うめ and え for うめぇ.
fn drawn_by_small_e(noun: &Piece) -> Option<Vec<Piece>> {
    noun.surface.strip_suffix('え').filter(|stem| *stem == noun.base)?;
    let base = Piece::ruled(&noun.base, without_last(&noun.kana, 1), &noun.kind, &noun.subkind);
    Some(vec![base, Piece::kana("え", "フィラー", "*").ending_at(noun.end)])
}

/// What can follow a word the rest of its piece starts: a particle; the ん or の that explains, すげえんだ, as the dictionary reads them after 高い; and
/// a suffix after a noun, ら in おめえら.
fn follows_shifted(piece: &Piece) -> bool {
    piece.is("助詞")
        || (piece.is("名詞") && matches!(piece.subkind.as_str(), "非自立" | "接尾") && piece.is_written(&["ん", "の", "ら", "たち"]))
}

impl Japanese {
    /// A real word in the original split, including an imperative IPADIC reads as a different verb.
    fn is_real_split(&self, text: &str, first: &Piece) -> bool {
        let ending = text.strip_prefix(&first.surface).unwrap_or(text);
        if !["え", "ー", "い", "ええ", "えー", "てえ", "てー"].contains(&ending) {
            return false;
        }
        // え can stand for わ: こええ can read as こわい.
        if first.is("名詞") || !first.is("動詞") || first.surface.ends_with('え') {
            return first.is("名詞");
        }
        let command = || {
            let tokens = self.splitter.tokenize(&format!("{}よ", first.surface).chars().collect::<Vec<_>>());
            tokens.first().is_some_and(|command| {
                command.surface == first.surface
                    && self.splitter.feature(command, feature::FORM).starts_with("命令")
                    && self.split_words.contains(&self.splitter.feature(command, feature::BASE))
            })
        };
        self.split_words.contains(&first.base) || command()
    }

    fn shifted_noun(&self, surface: &str) -> Option<Piece> {
        if length(surface) < 3 || !surface.ends_with(['え', 'ー']) || surface.contains(is_kanji) {
            return None;
        }
        let stem = without_last(surface, 1);
        let kana = shifted_e(stem.chars().next_back()?)?.chars().next()?;
        let root = format!("{}{kana}え", without_last(stem, 1));
        let word = self.splitter.known_word(self.shifted_nouns.get(&root).unwrap_or(&root))?;
        let told = |which: usize| self.splitter.feature(&word, which);
        (told(feature::KIND) == "名詞")
            .then(|| Piece::ruled(surface, hiragana(surface), "名詞", &told(feature::SUBKIND)).listed_as(told(feature::BASE)))
    }

    /// A colloquial adjective JMdict writes in kana and IPADIC lacks, said as written: まじうざい is まじ うざい, not まじう ざい.
    fn kana_adjective(&self, surface: &str, next: Option<&Piece>) -> Option<Piece> {
        // Before ない, うざく is the adjective うざい. On its own it can be a noun.
        let stem = surface.strip_suffix('く').filter(|_| next.is_some_and(|next| next.base == "ない"));
        let base = stem.map_or(Cow::Borrowed(surface), |stem| Cow::Owned(format!("{stem}い")));
        let is_known = || self.splitter.known_word(&base).is_some_and(|word| self.splitter.feature(&word, feature::KIND) == "形容詞");
        (self.shifted_adjectives.contains(&*base) && !is_known()).then(|| Piece::kana(surface, "形容詞", "自立").listed_as(base.clone()))
    }

    /// The adjective a shifted word says, from the roots its ending can come from.
    fn root_adjective(&self, surface: &str) -> Option<Piece> {
        roots(surface).into_iter().find_map(|root| {
            // The adjective itself, not a form of a longer one: かわい is part of かわいい.
            let is_it =
                |word: &Token| self.splitter.feature(word, feature::KIND) == "形容詞" && self.splitter.feature(word, feature::BASE) == root;
            let known = self.splitter.known_word(&root).filter(is_it);
            let reading = known
                .map(|word| self.splitter.feature(&word, feature::READING))
                .or_else(|| self.shifted_adjectives.contains(&root).then(|| root.clone()))?;
            let kana = hiragana(&reading);
            let said = if said_ee(surface).as_ref() == Some(&root) {
                format!("{}ええ", without_last(&kana, 2))
            } else {
                // The kana that shifts, and the ending said after it: こ and いい in かっこいい, ご and い in すごい.
                let stem = without_last(&kana, if root.ends_with("いい") { 2 } else { 1 });
                let vowel = stem.chars().next_back()?;
                let (shifted, end) = if surface.ends_with('い') {
                    (SHIFTED_I.iter().find(|(_, kana)| *kana == vowel)?.0, 'い')
                } else {
                    (SHIFTED_E.iter().find(|(_, row)| row.contains(vowel))?.0, 'え')
                };
                format!("{}{shifted}{end}", without_last(stem, 1))
            };
            Some(Piece::ruled(surface, said, "形容詞", "自立").listed_as(root))
        })
    }

    /// The word `text` over a span of the dictionary's pieces. A real split stays unless its place marks a phrase-final adjective. None keeps the
    /// dictionary's pieces.
    fn shifted_word(&self, text: &str, span: &[Piece], ahead: &[Piece], after: &[Piece]) -> Option<Piece> {
        if stays_as_split(text, span, ahead, after) {
            return None;
        }
        let (first, next) = (&span[0], after.first());
        let adjective = self.kana_adjective(text, next).or_else(|| self.root_adjective(text));
        let is_from = |root: &str| adjective.as_ref().is_some_and(|adjective| adjective.base == root);
        // 君のこええ is a voice drawn out. Keep こわい in こええ, 君のこええ話 and 君のこええよ.
        if is_from("こわい") && follows_possessor(ahead, next) {
            let end = span[span.len() - 1].end;
            return Some(Piece::kana(text, "名詞", "一般").listed_as("声").ending_at(end));
        }
        if self.is_real_split(text, first) {
            return adjective.filter(|adjective| can_shift(text, first) && can_join(text, first, ahead, after, adjective));
        }
        // ぐれえ can be a form of ぐれる or ぐらい, so keep the dictionary's split.
        if is_from("ぐろい") {
            return None;
        }
        let noun = self.shifted_noun(text);
        if noun.as_ref().is_some_and(|noun| noun.subkind == "代名詞") {
            return noun;
        }
        let is_noun = || self.splitter.known_word(text).is_some_and(|word| self.splitter.feature(&word, feature::KIND) == "名詞");
        let adjective = adjective.filter(|_| can_shift(text, first) && !is_noun());
        let place = place_before(next);
        match (noun, adjective) {
            (Some(_), Some(adjective)) => matches!(place, Place::Predicate | Place::Modifies).then_some(adjective),
            // Without a particle, a noun stands where the dictionary saw no verb and no noun before it: なめえ alone is 名前.
            (Some(noun), None) => {
                let is_alone = !first.is("動詞") && !ahead.last().is_some_and(|last| last.is("名詞"));
                (place == Place::Argument || is_alone).then_some(noun)
            }
            (None, adjective) => adjective.filter(|_| place != Place::Argument),
        }
    }

    /// IPADIC can take the first kana of an adjective for part of まじき, or split まじ itself into ま and じき. Reads まじ separately only with a whole kana
    /// adjective after it. Keeps the verb in もいだ and もいで.
    fn shifted_span(&self, text: &str, span: &[Piece], ahead: &[Piece], after: &[Piece]) -> Option<Vec<Piece>> {
        let Some(rest) = text.strip_prefix("まじ") else { return Some(vec![self.shifted_word(text, span, ahead, after)?]) };
        let next = after.first();
        let adjective = self.kana_adjective(rest, next)?;
        let is_verb = next.is_some_and(|next| next.is_written(&["だ", "で"]));
        (!is_verb).then(|| vec![Piece::kana("まじ", "副詞", "一般"), adjective])
    }

    /// `text` and the first `cut` kana of the piece at `end`, with the particles the rest of it starts: the え of えんだ in すげえんだ, and the ざい of ざいよ
    /// in まじうざいよ.
    fn shifted_with_particles(&self, pieces: &[Piece], at: usize, end: usize, text: &str, cut: usize) -> Option<Match> {
        let prefix = text.to_string() + super::piece::first_of(&pieces[end].surface, cut);
        // The particles split after the adjective first: after 抑え, the よ of おせえよな reads as the verb 抑えよ. One IPADIC lacks, うざい, takes them
        // as 高い does, and so does a root the dictionary reads as a verb too, いたい as い and たい: いてえと思う.
        let in_kana = self.kana_adjective(prefix.strip_prefix("まじ").unwrap_or(&prefix), None).is_some();
        let adjective = if in_kana { None } else { self.root_adjective(&prefix) };
        let noun = self.shifted_noun(&prefix).map(|noun| noun.base);
        let high = (in_kana || adjective.is_some()).then(|| "高い".to_string());
        let (count, particles) = [adjective.map(|adjective| adjective.base), high, noun]
            .into_iter()
            .flatten()
            .find_map(|word| self.particles_after(pieces, end, &word, true, cut))?;
        let after = [&particles, some_from(pieces, end + count, EE_CONTEXT)].concat();
        let (span, ahead) = (&pieces[at..=end], &pieces[..at]);
        let words = particle_and_ee(&prefix, &pieces[at], ahead, &after).or_else(|| self.shifted_span(&prefix, span, ahead, &after))?;
        Some(Match { end: end + count, words: [words, particles].concat() })
    }

    fn shifted_whole(&self, pieces: &[Piece], at: usize, end: usize, text: &str) -> Option<Match> {
        let first = &pieces[at];
        // A noun drawn out stays, あめー, but one drawn out by a small ぇ, うめぇ, is read as the noun and え, as うめえ is.
        let is_drawn = end == at && first.is("名詞") && first.base != first.surface;
        let span = if is_drawn { Cow::Owned(drawn_by_small_e(first)?) } else { Cow::Borrowed(&pieces[at..=end]) };
        let words = self.shifted_span(text, &span, &pieces[..at], some_from(pieces, end + 1, EE_CONTEXT))?;
        Some(Match { end: end + 1, words })
    }

    fn shifted_at(&self, pieces: &[Piece], at: usize) -> Option<Match> {
        let last = before(pieces, at, 1);
        if !may_start(last) || is_maji_apart(&pieces[at], last) {
            return None;
        }
        let mut text = String::new();
        let mut found = None;
        for (end, piece) in pieces.iter().enumerate().skip(at).take(4) {
            let cuts = 1..=2.min(piece.length() - 1);
            found = cuts.into_iter().find_map(|cut| self.shifted_with_particles(pieces, at, end, &text, cut)).or(found);
            text += &piece.surface;
            if !text.chars().all(is_letter) {
                break;
            }
            found = self.shifted_whole(pieces, at, end, &text).or(found);
        }
        found
    }

    /// The pieces with their shifted adjectives read, as written with a small ぇ that draws one out too, すげぇ, やべぇ and 強ぇ, read as すげえ, やべえ and
    /// 強え: the line keeps its ぇ. A ぇ said with the kana before it, ちぇ, stays.
    pub(super) fn shifted_adjectives(&self, pieces: Vec<Piece>) -> Vec<Piece> {
        let line: Vec<char> = written(&pieces).chars().collect();
        // After a kanji, the stem of an adjective, 強ぇ and 痛ぇ, it draws out too.
        let is_drawn = |at: usize| line[at] == 'ぇ' && (self.splitter.draws_out(&line, at) || (at > 0 && is_kanji(line[at - 1])));
        let full: Vec<char> = (0..line.len()).map(|at| if is_drawn(at) { 'え' } else { line[at] }).collect();
        if full == line {
            return self.shifted_read(&pieces);
        }
        // The rules keep the line's text, so each piece read takes back the line's own spelling where it stands.
        written_in(self.shifted_read(&written_in(pieces, &full)), &line)
    }

    fn shifted_read(&self, pieces: &[Piece]) -> Vec<Piece> {
        let mut out: Vec<Piece> = Vec::with_capacity(pieces.len());
        let mut at = 0;
        while at < pieces.len() {
            let Some(found) = self.shifted_at(pieces, at) else {
                out.push(pieces[at].clone());
                at += 1;
                continue;
            };
            out.extend(found.words);
            at = found.end;
            let suffix = pieces.get(at).filter(|next| next.subkind == "接尾");
            if let Some(word) = suffix.and_then(|suffix| Some(suffix.read_as(self.alone(&suffix.surface)?, "名詞", "一般"))) {
                out.push(word);
                at += 1;
            }
        }
        kansai_ii(&out)
    }

    /// The particles after a word, あるい of 高い or `word`, in the pieces from a place on without its first `cut` letters, and how many pieces they
    /// take. A particle may span several. `in_line` reads them with the rest of the line after them, as the line tells と quoting, やべえと思った.
    pub(super) fn particles_after(
        &self,
        pieces: &[Piece],
        start: usize,
        word: &str,
        in_line: bool,
        cut: usize,
    ) -> Option<(usize, Vec<Piece>)> {
        let mut text = word.to_string();
        let mut found = None;
        let is_all_letters = |piece: &&Piece| piece.surface.chars().all(is_letter);
        for (at, piece) in some_from(pieces, start, 8).iter().take_while(is_all_letters).enumerate() {
            text += without_first(&piece.surface, if at == 0 { cut } else { 0 });
            let rest = if in_line { written(some_from(pieces, start + at + 1, 4)) } else { String::new() };
            let all: Vec<char> = (text.clone() + &rest).chars().collect();
            let end = length(&text);
            let tokens = self.splitter.tokenize(&all);
            // The tokens that end where the suffix does, if one does.
            let Some(count) = tokens.iter().position(|token| token.place.end == end) else { continue };
            let read = |token: &Token| {
                let told = |which: usize| self.splitter.feature(token, which);
                let kana = hiragana(&told(feature::READING));
                Piece::ruled(&token.surface, kana, &told(feature::KIND), &told(feature::SUBKIND)).listed_as(told(feature::BASE))
            };
            let tail: Vec<Piece> = tokens[1..=count].iter().map(read).collect();
            // The same piece can hold both the explaining ん or の and its copula, as ざいんだ in うざいんだ.
            let is_explained = matches!(tail.as_slice(), [n, da, rest @ ..]
                if at == 0 && n.is_written(&["ん", "の"]) && da.is_written(&["だ", "です"]) && rest.iter().all(follows_shifted));
            if tokens[0].surface == word && (is_explained || tail.iter().all(follows_shifted)) {
                found = Some((at + 1, tail));
            }
        }
        found
    }
}

/// The particle and ええ, いい, that `text` is, where the particle stays one and the dictionary's pieces run past ええ: え and the filler えと in 何でもは
/// ええとは言えない, or the noun はえ, a fly, that takes the particle は in 君のはええんだよ.
fn particle_and_ee(text: &str, first: &Piece, ahead: &[Piece], after: &[Piece]) -> Option<Vec<Piece>> {
    let said = text.strip_suffix("ええ")?;
    let particle = if first.surface == said {
        first.clone()
    } else if first.is("名詞") && said == "は" {
        // The first piece supplies the first letter of text, so a は here starts that noun.
        Piece::kana(said, "助詞", "係助詞")
    } else {
        return None;
    };
    is_particle_before_ee(text, &particle, ahead, after).then(|| vec![particle, ee()])
}

/// The pieces as a line of the same length writes them.
fn written_in(pieces: Vec<Piece>, line: &[char]) -> Vec<Piece> {
    let mut at = 0;
    let write = |piece: Piece| {
        let start = at;
        at += piece.length();
        piece.written_as(line[start..at].iter().collect::<String>())
    };
    pieces.into_iter().map(write).collect()
}

/// Kansai's ええ for いい, read and looked up as いい: before a noun, ええ子 and ええ加減; after a particle, ending the phrase, どうでもええ and これでええ; and
/// where the dictionary takes it for an adjective, ええやん. Alone, or before a mark, it is yes.
fn kansai_ii(pieces: &[Piece]) -> Vec<Piece> {
    let mut out: Vec<Piece> = Vec::with_capacity(pieces.len());
    let mut at = 0;
    while let Some(piece) = pieces.get(at) {
        let length = ii_at(pieces, at);
        if length == 0 {
            out.push(piece.clone());
            at += 1;
            continue;
        }
        // Before ええ ending the phrase, や is a particle, not Kansai's だ: 君やええ is 君 や ええ.
        if let Some(ya) = out.pop_if(|ya| ya.surface == "や" && ya.is("助動詞") && !piece.is("形容詞")) {
            out.push(ya.read_as("や", "助詞", "副助詞"));
        }
        out.push(ee());
        at += length;
    }
    out
}

/// How many pieces at a place are ええ said for いい: the dictionary's adjective, or its yes or two of its fillers, え and え, before a noun, or after a
/// particle ending the phrase.
fn ii_at(pieces: &[Piece], at: usize) -> usize {
    let is_filler = |piece: &Piece| piece.surface == "え" && piece.is("フィラー");
    let piece = &pieces[at];
    let length = match piece.surface.as_str() {
        "ええ" => 1,
        _ if is_filler(piece) && pieces.get(at + 1).is_some_and(is_filler) => 2,
        _ => return 0,
    };
    let is_before_noun = pieces.get(at + length).is_some_and(|next| next.is("名詞") && next.surface.contains(is_letter));
    let is_after_particle =
        before(pieces, at, 1).is_some_and(|last| allows_ee(last) && last.is_written(&["は", "が", "も", "で", "でも", "や"]));
    if is_before_noun || (is_after_particle && phrase_ends(some_from(pieces, at + length, 3))) { length } else { 0 }
}
