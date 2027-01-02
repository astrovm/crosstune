//! A line as the dictionaries cut it into words: as IPADIC does, with UniDic's words where it knows better.

use super::furigana;
use super::piece::{Piece, Reader, before, full_size, is_said, length};
use super::small_kana::{Token, cuts_short, feature, string};
use super::{Japanese, Line};
use crate::kana::{ending_letter, hiragana, is_kana, is_kanji, romaji};
use crate::phone;
use std::collections::HashSet;
use std::ops::Range;

/// What a token's features are, by their number in UniDic.
mod unidic {
    pub(super) const KIND: usize = 0;
    pub(super) const SUBKIND: usize = 1;
    pub(super) const CONJUGATION: usize = 4;
    pub(super) const LISTED_READING: usize = 6;
    pub(super) const SAID: usize = 9;
    pub(super) const BASE: usize = 10;
}

/// The most letters of a word drawn out, a run of long marks being one.
const MAX_DRAWN_WORD: usize = 12;

/// IPADIC has no entry for these words, even in katakana.
const DRAWN_WORDS: [&str; 2] = ["めんそーれ", "とぅもろー"];

/// Kana said with a voice, as the second half of a word starts: だま, ぼし, び.
const VOICED: &str = "がぎぐげござじずぜぞだぢづでどばびぶべぼぱぴぷぺぽ";

/// 1日 and 一日, which UniDic can call the first of a month after any の, even in 休みの1日.
const ONE_DAY: [&str; 3] = ["1日", "１日", "一日"];

/// The kana a long vowel is spelled with after a letter, the likelier first.
fn long_after(letter: char) -> Option<&'static str> {
    match letter {
        'a' => Some("あ"),
        'i' => Some("い"),
        'u' => Some("う"),
        'e' => Some("いえ"),
        'o' => Some("うお"),
        _ => None,
    }
}

/// `kana` with each `vowel` after one of `rows` as the long mark.
fn drawn_after(kana: &str, rows: &str, vowel: char) -> String {
    let mut last = None;
    let drawn = |letter: char| if last.replace(letter).is_some_and(|last| rows.contains(last)) && letter == vowel { 'ー' } else { letter };
    kana.chars().map(drawn).collect()
}

/// The dictionary draws out おう as おー, but not えい, as in せんせい, said せんせー.
fn drawn_out_e(kana: &str) -> String {
    drawn_after(kana, "えけげせぜてでねへべぺめれゑ", 'い')
}

/// A kanji's reading as it's said, せんせい as せんせー and しょう as しょー: drawn out, as romaji shows it.
pub(super) fn long_vowels(kana: &str) -> String {
    drawn_after(&drawn_out_e(kana), "おこごそぞとどのほぼぽもよろょ", 'う')
}

pub(super) fn is_voiced(kana: &str) -> bool {
    kana.starts_with(|kana| VOICED.contains(kana))
}

/// The head of だ, だった or だろう, or a form of です. Not the copula's な, で or じゃ.
fn starts_copula(kind: &str, conjugation: &str, surface: char) -> bool {
    kind == "助動詞"
        && match conjugation {
            "特殊・ダ" | "助動詞-ダ" => "だダ".contains(surface),
            "特殊・デス" | "助動詞-デス" => true,
            _ => false,
        }
}

/// Two ways to cut the same letters, in the pieces of each up to the next place both cut at.
fn alike(ours: &[Piece], theirs: &[Piece]) -> Vec<(Range<usize>, Range<usize>)> {
    let mut from = (0, 0);
    let mut both = Vec::new();
    for (at, piece) in ours.iter().enumerate() {
        if let Ok(other) = theirs.binary_search_by_key(&piece.end, |piece| piece.end) {
            both.push((from.0..at + 1, from.1..other + 1));
            from = (at + 1, other + 1);
        }
    }
    both
}

/// Where the run of long marks from a place on ends.
fn after_long_marks(text: &[char], start: usize) -> usize {
    start + text[start..].iter().take_while(|&&letter| letter == 'ー').count()
}

fn case_needs_noun(subkind: &str, surface: &str) -> bool {
    subkind == "格助詞" && surface != "と"
}

/// The kana a word UniDic gives as it's said, ちょーじょー, is spelled with, ちょうじょう: each long vowel as the word's dictionary form, `listed`,
/// spells it there, or else as it most often is, こう more than こお; and づ and ぢ, said as ず and じ, where it spells them so.
fn spelled(said: &str, listed: &str) -> String {
    let listed: Vec<char> = hiragana(listed).chars().collect();
    let mut out = String::new();
    for (at, kana) in hiragana(said).chars().enumerate() {
        let there = listed.get(at).copied();
        let last = out.chars().next_back().filter(|_| kana == 'ー');
        let vowels = last.and_then(|last| long_after(romaji(&last.to_string()).chars().next_back()?));
        let vowel = vowels.and_then(|vowels| there.filter(|&there| vowels.contains(there)).or(vowels.chars().next()));
        out.push(match (kana, there) {
            ('ず', Some('づ')) => 'づ',
            ('じ', Some('ぢ')) => 'ぢ',
            _ => vowel.unwrap_or(kana),
        });
    }
    out
}

impl Japanese {
    /// The line as the dictionaries cut it, and its kanji and digits read.
    pub(super) fn ipadic_piece(&self, line: &[char], token: &Token, offset: usize) -> Piece {
        let told = |which: usize| Some(self.splitter.feature(token, which)).filter(|feature| feature != "*");
        let ending = "っ".repeat(token.stray);
        let (start, end) = (offset + token.place.start, offset + token.place.end);
        let reading = told(feature::READING);
        let kind = self.splitter.feature(token, feature::KIND);
        Piece {
            surface: string(&line[start..end]),
            is_unread: reading.is_none(),
            kana: reading.map_or_else(|| token.surface.clone(), |reading| hiragana(&reading) + &ending),
            subkind: self.splitter.feature(token, feature::SUBKIND),
            base: told(feature::BASE).unwrap_or_else(|| token.surface.clone()),
            spoken: told(feature::SAID).map(|said| drawn_out_e(&hiragana(&said)) + &ending),
            end,
            reader: Reader::Dictionary,
            is_old: false,
            starts_copula: starts_copula(
                &kind,
                &self.splitter.feature(token, feature::CONJUGATION),
                token.surface.chars().next().unwrap_or_default(),
            ),
            kind,
        }
    }

    /// Part of the line cut by IPADIC alone, as if it were a line of its own.
    pub(super) fn part_pieces(&self, line: Line, part: Range<usize>) -> Vec<Piece> {
        let tokens = self.splitter.tokenize(&line.text[part.clone()]);
        tokens.iter().map(|token| self.ipadic_piece(line.written, token, part.start)).collect()
    }

    /// The line as IPADIC splits it. Where small vowels draw out a word, せんせぃ or かわぃぃ, it's first read with them full size, せんせい and
    /// かわいい: where the dictionary knows that for one word, it's that word, as written. Elsewhere, ありがとぉ, the small vowels go with the
    /// word before, which keeps its reading.
    pub(super) fn ipadic_pieces(&self, line: Line) -> Vec<Piece> {
        let text = line.text;
        let draws: HashSet<usize> = (0..text.len()).filter(|&at| self.splitter.draws_out(text, at)).collect();
        let drawn = self.drawn_out(text, self.rejoin_drawn_words(text, self.part_pieces(line, 0..text.len()), &draws));
        if draws.is_empty() {
            return drawn;
        }
        let full: Vec<char> = (0..).zip(text).map(|(at, &kana)| if draws.contains(&at) { full_size(kana) } else { kana }).collect();
        let whole = self.splitter.tokenize(&full);
        let pieces: Vec<Piece> = whole.iter().map(|token| self.ipadic_piece(line.written, token, 0)).collect();
        let is_drawn = |place: Range<usize>| place.into_iter().any(|at| draws.contains(&at));
        let pick = |(ours, theirs): (Range<usize>, Range<usize>)| {
            // One word, so a word read right before, ない in しらないぃ, isn't split for another, しらな and いい. And a particle drawn out, よぉ
            // in そうだよぉ, isn't the call よお: still a particle, ねえ in そうだねぇ, or another word, もう in もぅいいよ, where IPADIC took も for
            // one, it is. Only a particle alone: IPADIC takes か and わ in かわぃぃ for particles, where かわいい is the word. And never first:
            // no particle starts a line, so よぉ in よぉ、元気？ is the call.
            let is_particle = ours.end > 1 && ours.len() == 1 && drawn[ours.start].is("助詞") && is_drawn(drawn[ours.start].place());
            let token = &whole[theirs.start];
            let is_call = self.splitter.feature(token, feature::KIND) == "感動詞";
            let is_word = theirs.len() == 1 && token.is_known() && !draws.contains(&token.place.start) && !(is_particle && is_call);
            if is_word && is_drawn(token.place.clone()) { pieces[theirs].to_vec() } else { drawn[ours].to_vec() }
        };
        alike(&drawn, &pieces).into_iter().flat_map(pick).collect()
    }

    /// Recognizes a word IPADIC split at a long mark or at a small vowel that repeats a sound, as in だぁいすき.
    fn rejoin_drawn_words(&self, text: &[char], pieces: Vec<Piece>, draws: &HashSet<usize>) -> Vec<Piece> {
        if !text.contains(&'ー') && draws.is_empty() {
            return pieces;
        }
        let mut out: Vec<Piece> = Vec::with_capacity(pieces.len());
        for (first, piece) in pieces.iter().enumerate() {
            if out.last().is_none_or(|last| last.end < piece.end) {
                match self.drawn_word(text, &pieces[first..], draws) {
                    Some(words) => out.extend(words),
                    None => out.push(piece.clone()),
                }
            }
        }
        out
    }

    /// The longest known kana word at the start of `pieces`, with the lyric's own vowels kept for romaji.
    fn drawn_word(&self, text: &[char], pieces: &[Piece], draws: &HashSet<usize>) -> Option<Vec<Piece>> {
        let (head, rest) = pieces.split_first()?;
        let start = head.start();
        if let Some(head) = self.drawn_auxiliary_head(text, pieces) {
            return Some(vec![head]);
        }
        // Keep the particle that follows a cry, as in おぉと叫ぶ, where おと would name a sound.
        let is_cry = head.is("感動詞") && rest.first().is_some_and(|next| next.is("助詞"));
        let limit = drawn_word_end(text, start);
        let count = rest.iter().take_while(|piece| piece.end <= limit).count();
        rest[..count].iter().rev().find_map(|last| {
            let kana = &text[start..last.end];
            let lookup = if kana.contains(&'ー') {
                self.long_mark_lookup(kana)
            } else if is_cry {
                None
            } else {
                self.small_vowel_lookup(kana, start, last, draws)
            };
            lookup.map(|lookup| vec![drawn_noun(kana, lookup, last.end)]).or_else(|| self.drawn_noun_with_case(kana, last))
        })
    }

    /// IPADIC can read だに as one particle. Keeps に separate when the sounds before name a noun, as in そーだにする.
    fn drawn_noun_with_case(&self, kana: &[char], last: &Piece) -> Option<Vec<Piece>> {
        if !kana.contains(&'ー') || !last.is("助詞") || last.length() < 2 {
            return None;
        }
        let (&suffix, noun) = kana.split_last()?;
        let lookup = self.long_mark_lookup(noun)?;
        let mut all: Vec<char> = lookup.chars().collect();
        all.push(suffix);
        let tokens = self.splitter.tokenize(&all);
        let particle = tokens.last()?;
        let suffix = suffix.to_string();
        if particle.surface != suffix || !case_needs_noun(&self.splitter.feature(particle, feature::SUBKIND), &suffix) {
            return None;
        }
        Some(vec![drawn_noun(noun, lookup, last.end - 1), Piece::kana(suffix, "助詞", "格助詞").ending_at(last.end)])
    }

    /// Keeps そーだ as そうだ when だ ends a clause. A case particle such as を asks for a noun, but と can quote the clause.
    fn drawn_auxiliary_head(&self, text: &[char], pieces: &[Piece]) -> Option<Piece> {
        let head = &pieces[0];
        let start = head.start();
        let kana: Vec<char> = text[start..head.end].iter().copied().take_while(|&kana| kana != 'ー').collect();
        let first_mark = start + kana.len();
        let end = after_long_marks(text, first_mark);
        let is_short_kana = (1..=2).contains(&kana.len()) && kana.iter().all(|kana| matches!(kana, 'ぁ'..='ゖ'));
        if !is_short_kana || end == first_mark || !auxiliary_follows(&pieces[1..], end) {
            return None;
        }
        let kana = string(&kana);
        let word = long_after(romaji(&kana).chars().next_back()?)?.chars().find_map(|vowel| {
            let word = self.splitter.known_word(&format!("{kana}{vowel}"))?;
            Some(word).filter(|word| matches!(self.splitter.feature(word, feature::KIND).as_str(), "副詞" | "感動詞"))
        })?;
        let told = |which: usize| self.splitter.feature(&word, which);
        Some(Piece::kana(string(&text[start..end]), &told(feature::KIND), &told(feature::SUBKIND)).listed_as(&word.surface).ending_at(end))
    }

    fn small_vowel_lookup(&self, kana: &[char], start: usize, last: &Piece, draws: &HashSet<usize>) -> Option<String> {
        // If the last piece is only a small vowel, the normal rule already keeps the word before it.
        let repeats = |at: usize| draws.contains(&(start + at)) && ending_letter(kana[at - 1]) == ending_letter(kana[at]);
        let plain: String = (0..kana.len()).filter(|&at| at == 0 || !repeats(at)).map(|at| kana[at]).collect();
        if length(&plain) == kana.len() || last.surface.chars().all(|kana| "ぁぃぅぇぉ".contains(kana)) {
            return None;
        }
        let listed = self.splitter.words.today.get(&plain).cloned();
        listed.or_else(|| Some(plain).filter(|plain| self.splitter.is_noun(plain)))
    }

    fn long_mark_lookup(&self, kana: &[char]) -> Option<String> {
        if kana.iter().filter(|&&kana| kana != 'ー').count() < 2 || kana[0] == 'ー' {
            return None;
        }
        let mut spelling = kana.to_vec();
        spelling.dedup_by(|one, other| *one == 'ー' && *other == 'ー');
        let spelling = string(&spelling);
        if DRAWN_WORDS.contains(&spelling.as_str()) {
            return Some(spelling);
        }
        Some(crate::kana::katakana(&spelling)).filter(|katakana| self.splitter.is_noun(katakana))
    }

    /// IPADIC can give a leading long mark to the next word, ーコーヒー, which needs its own lookup.
    pub(super) fn split_leading_long_marks(&self, line: Line, pieces: Vec<Piece>) -> Vec<Piece> {
        let split = |piece: Piece| {
            let marks = piece.surface.chars().take_while(|&letter| letter == 'ー').count();
            if marks == 0 || marks == piece.length() {
                return vec![piece];
            }
            let end = piece.start() + marks;
            let mark = Piece::kana("ー".repeat(marks), "名詞", "一般").ending_at(end).by(Reader::Dictionary);
            let mut out = vec![mark];
            out.extend(self.drawn_out(line.text, self.part_pieces(line, end..piece.end)));
            out
        };
        pieces.into_iter().flat_map(split).collect()
    }

    /// Small vowels that draw out the word in kana before them, ありがと and ぉ, go with it, as one word read as that one, and so does a small
    /// っ alone that cuts it short, かいしゃ and っ at the end of the text.
    fn drawn_out(&self, text: &[char], pieces: Vec<Piece>) -> Vec<Piece> {
        let mut out: Vec<Piece> = Vec::with_capacity(pieces.len());
        for piece in pieces {
            let is_drawing = piece.place().all(|at| self.splitter.draws_out(text, at)) || cuts_short(text, &piece.place());
            let Some(last) = out.pop_if(|_| is_drawing) else {
                out.push(piece);
                continue;
            };
            // IPADIC can make ー a word of its own, すご and ー and ぃ: the ー draws out the word before as the vowel does.
            let word = out.pop_if(|word| is_kana(word.last()) && last.surface.chars().all(|letter| letter == 'ー'));
            // The connective ends the verb: よ in まってよぉ is a particle, though IPADIC calls it よい's stem.
            let is_ending = last.surface == "よ" && out.last().is_some_and(|before| before.subkind == "接続助詞");
            out.push(match word {
                Some(word) => word.drawn_out_by(&last).drawn_out_by(&piece),
                None if is_ending => Piece::kana("よ", "助詞", "終助詞").drawn_out_by(&piece),
                None => last.drawn_out_by(&piece),
            });
        }
        out
    }

    /// The line's pieces, where it writes the kana after a kanji in katakana, 夜ニ紛レ or 届カナイ, and the dictionary can't read them so: read as
    /// if they were in hiragana, 夜に紛れ and 届かない. Only there: a word in katakana after a kanji, 夏アイス, is one the dictionary knows, and stays.
    pub(super) fn okurigana(&self, line: Line, pieces: Vec<Piece>) -> Vec<Piece> {
        let mut text = line.text.to_vec();
        let mut is_after_kanji = false;
        for letter in &mut text {
            if is_after_kanji && phone::KATAKANA.contains(*letter) {
                *letter = hiragana(&letter.to_string()).chars().next().unwrap_or(*letter);
            } else {
                is_after_kanji = phone::HAN.contains(*letter) || *letter == '々';
            }
        }
        if text == line.text {
            return pieces;
        }
        let theirs = self.ipadic_pieces(Line { text: &text, ..line });
        // Theirs, once it can read the kana, replaces ours, which still can't.
        let pick = |(ours, other): (Range<usize>, Range<usize>)| {
            let (ours, other) = (&pieces[ours], &theirs[other]);
            let is_better = ours.iter().any(Piece::missed_kana)
                && !other.iter().any(Piece::missed_kana)
                && ours.last().is_some_and(|last| last.surface != "ナンダ");
            if is_better { other.to_vec() } else { ours.to_vec() }
        };
        alike(&pieces, &theirs).into_iter().flat_map(pick).collect()
    }

    /// The line as UniDic splits it.
    fn unidic_pieces(&self, line: Line) -> Option<Vec<Piece>> {
        let dictionary = self.unidic.as_ref()?;
        let piece = |token: super::search::Token| {
            let told = |which: usize| dictionary.feature(token.entry, which);
            let known = |which: usize| Some(told(which)).filter(|feature| feature != "*");
            let surface = string(&line.written[token.place.clone()]);
            // UniDic reads Latin letters too, "eh" as え and エイチ, which stay as written.
            let said = known(unidic::SAID).filter(|_| surface.contains(|letter| is_kanji(letter) || is_kana(letter)));
            let kind = told(unidic::KIND);
            let subkind = told(unidic::SUBKIND);
            // A verb that can follow another, 続ける in 見続ける, as IPADIC names it, so it's one word with it.
            let is_dependent = kind == "動詞" && subkind == "非自立可能";
            Piece {
                kana: match &said {
                    Some(said) if surface.contains(is_kanji) => spelled(said, &told(unidic::LISTED_READING)),
                    _ => hiragana(&surface),
                },
                subkind: if is_dependent { "非自立".to_string() } else { subkind },
                base: known(unidic::BASE).unwrap_or_else(|| surface.clone()),
                is_unread: said.is_none(),
                spoken: said.map(|said| hiragana(&said)),
                end: token.place.end,
                reader: Reader::Dictionary,
                is_old: false,
                starts_copula: starts_copula(&kind, &told(unidic::CONJUGATION), line.text[token.place.start]),
                surface,
                kind,
            }
        };
        Some(super::search::words(dictionary, line.text).into_iter().map(piece).collect())
    }

    /// The line as IPADIC splits it, with UniDic's words where it knows better: kanji IPADIC has no reading for, 溢 or 踠; a word IPADIC breaks
    /// up, 微笑み into 微 and 笑み; and a word IPADIC takes for a prefix or a suffix to nothing, 君 read くん after a space. Elsewhere IPADIC
    /// reads lyrics better: 私 わたし, where UniDic has わたくし, and 不器用 as a word of its own.
    pub(super) fn mixed(&self, line: Line, pieces: Vec<Piece>) -> Vec<Piece> {
        let Some(theirs) = self.unidic_pieces(line) else { return pieces };
        let pick = |(ours, other): (Range<usize>, Range<usize>)| {
            let (last, next) = (before(&pieces, ours.start, 1), pieces.get(ours.end));
            let (ours, other) = (&pieces[ours], &theirs[other]);
            let is_better = match (ours, other) {
                ([one], [other]) => one.is_stray_affix(last) || is_noun_not_affix(one, other, last),
                (ours, [whole]) => is_kept_whole(ours, whole) && !has_verb_in_noun(ours, whole, next),
                _ => false,
            } || ours.iter().any(Piece::is_unknown);
            if is_better && !other.iter().any(Piece::is_unknown) { other.to_vec() } else { ours.to_vec() }
        };
        alike(&pieces, &theirs).into_iter().flat_map(pick).collect()
    }
}

/// Where a run of kana from a place on ends, `MAX_DRAWN_WORD` letters on at most, a run of long marks being one.
fn drawn_word_end(text: &[char], start: usize) -> usize {
    let mut end = start;
    for _ in 0..MAX_DRAWN_WORD {
        match text.get(end) {
            Some('ー') => end = after_long_marks(text, end),
            Some(&letter) if is_said(letter) => end += 1,
            _ => return end,
        }
    }
    end
}

fn drawn_noun(kana: &[char], lookup: String, end: usize) -> Piece {
    Piece::kana(string(kana), "名詞", "一般").listed_as(lookup).ending_at(end)
}

fn auxiliary_follows(pieces: &[Piece], end: usize) -> bool {
    let Some(next) = pieces.iter().position(|piece| piece.end > end) else { return false };
    let particle = pieces.get(next + 1);
    pieces[next].is("助動詞")
        && pieces[next].start() == end
        && !particle.is_some_and(|particle| case_needs_noun(&particle.subkind, &particle.surface))
}

/// Whether a kanji IPADIC takes for a suffix to the noun before it is the plain noun UniDic reads: 心 after ざわめき is こころ, not しん. Not after
/// a number, where it counts, 三人; and not when it's said with a voice, as the second half of a word, ガラス玉 がらすだま or 一番星 いちばんぼし, unless
/// the word before is one it can't be part of, as いつか in いつか日.
fn is_noun_not_affix(ours: &Piece, theirs: &Piece, last: Option<&Piece>) -> bool {
    let is_plain_noun = theirs.is("名詞") && theirs.subkind == "普通名詞";
    let is_one_kanji = ours.subkind == "接尾" && ours.only().is_some_and(is_kanji);
    let Some(last) = last.filter(|last| is_plain_noun && is_one_kanji && !last.is_number()) else { return false };
    // Words in kana a noun after can't be the second half of: いつか, a pronoun, and the names IPADIC makes up, いつの.
    let is_apart = matches!(last.subkind.as_str(), "副詞可能" | "代名詞" | "固有名詞") && last.surface.chars().all(is_said);
    !is_voiced(&ours.kana) || is_apart
}

/// Whether UniDic's noun takes in a particle and a verb IPADIC reads, with the verb's ending after: 頭がいてえ is 頭 が いてえ, my head hurts, not
/// 頭がい, the skull, as IPADIC's い goes on with て, and 頭がいたい goes on with たい. A noun made of words alone stays whole, 雨宿り, whatever
/// follows.
fn has_verb_in_noun(ours: &[Piece], noun: &Piece, next: Option<&Piece>) -> bool {
    let is_after_verb = next.is_some_and(|next| match next.kind.as_str() {
        "助詞" => next.subkind == "接続助詞" && next.is_written(&["て", "で"]),
        "助動詞" => next.is_listed_as(&["たい", "ます", "た"]),
        _ => false,
    });
    is_after_verb && ours.last().is_some_and(|last| last.is("動詞")) && ours.iter().any(|piece| piece.is("助詞")) && noun.is("名詞")
}

/// Whether UniDic keeps whole what IPADIC breaks up: kanji, 逢ひ in 逢 and ひ, or old kana, けふ in け and ふ.
fn is_kept_whole(ours: &[Piece], whole: &Piece) -> bool {
    // Let days see the counter, and 千夜 is a thousand nights, せんや, whatever name UniDic has for it.
    let is_count = whole.is_written(&ONE_DAY) || matches!(ours, [number, night] if number.is_number() && night.surface == "夜");
    !is_count && (whole.has_kanji() || furigana::is_spelled_today(&whole.surface, whole.spoken.as_deref()))
}
