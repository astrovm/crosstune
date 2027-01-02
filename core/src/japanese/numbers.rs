//! Numbers, and what counts them: how a number and its counter run together, 三本 さんぼん, and which word a day is, 二日 ふつか.

use super::piece::{Piece, before, first_of, is_all_blank, last_of, length, without_first, without_last};
use super::small_kana::string;
use super::{Japanese, Line, cuts};
use crate::kana::is_kanji;
use crate::text::{digit_value, is_digit};
use std::ops::Range;

const DIGIT_NAMES: [&str; 10] = ["ぜろ", "いち", "に", "さん", "よん", "ご", "ろく", "なな", "はち", "きゅう"];

/// What each place of a number is said as, from the ones: nothing, じゅう, ひゃく, せん, then まん and おく for four places each.
const PLACES: [&str; 12] = ["", "じゅう", "ひゃく", "せん", "まん", "まん", "まん", "まん", "おく", "おく", "おく", "おく"];

/// Kanji that say a number, or ask for one: what comes after 分の in a fraction, 3分の二, 3分の何.
const KANJI_NUMERALS: &str = "〇一二三四五六七八九十百千万億兆零何幾";

/// Days, said with a word of their own after these numbers, as the day of a month and as so many days alike.
const DAYS: [(&str, &str); 9] = [
    ("に", "ふつか"),
    ("さん", "みっか"),
    ("ご", "いつか"),
    ("ろく", "むいか"),
    ("なな", "なのか"),
    ("はち", "ようか"),
    ("きゅう", "ここのか"),
    ("じゅう", "とおか"),
    ("にじゅう", "はつか"),
];

/// A decimal point, half or full width.
pub(super) fn is_point(letter: char) -> bool {
    matches!(letter, '.' | '．')
}

pub(super) fn is_comma(letter: char) -> bool {
    matches!(letter, ',' | '，')
}

/// A digit as numbers are written, half and full width: not another script's, as Arabic or Devanagari ones.
pub(super) fn is_plain_digit(letter: char) -> bool {
    matches!(letter, '0'..='9' | '０'..='９')
}

/// A digit, or 何, as the kanji that counts.
pub(super) fn kanji_digit(letter: char) -> Option<char> {
    let value = digit_value(letter).filter(|_| is_plain_digit(letter))?;
    "一二三四五六七八九".chars().nth(usize::try_from(value).ok()?.checked_sub(1)?)
}

/// A digit of any script as written half width.
fn half_width(digit: char) -> char {
    digit_value(digit).and_then(|value| char::from_digit(value, 10)).unwrap_or(digit)
}

fn letter_before(line: &[char], at: usize, back: usize) -> Option<char> {
    at.checked_sub(back).map(|at| line[at])
}

/// Whether the digit at a place comes after a point between digits, the 5 of 1.5 or 1．5.
fn is_after_point(line: &[char], at: usize) -> bool {
    letter_before(line, at, 1).is_some_and(is_point) && letter_before(line, at, 2).is_some_and(is_digit)
}

/// Whether the digit at a place is one alone before a counter, a kanji or the つ of 1つ, rather than part of a number, 100人, or the last digit
/// of one with a point, 1.5分.
fn counts_at(line: &[char], at: usize) -> bool {
    let is_first = !letter_before(line, at, 1).is_some_and(is_digit) && !is_after_point(line, at);
    is_first && line.get(at + 1).is_some_and(|&next| is_kanji(next) || next == 'つ')
}

/// Where a line has a number with its digits grouped by threes, 1,234 or １，２３４, as prices and counts are written: its commas are part of it,
/// not marks between two numbers. Not 1,2 or 12,34, and not a list, 1，2，3. The ideographic comma, 、, is a pause, never a group's mark, so
/// １、２３４ is a count, one, then 234.
pub(super) fn grouped_numbers(line: &[char]) -> Vec<Range<usize>> {
    let is_digit_at = |at: Option<usize>| at.and_then(|at| line.get(at)).is_some_and(|&letter| is_plain_digit(letter));
    let is_in = |at: usize| is_digit_at(Some(at)) || (is_comma(line[at]) && is_digit_at(at.checked_sub(1)) && is_digit_at(Some(at + 1)));
    let mut numbers: Vec<Range<usize>> = Vec::new();
    for at in (0..line.len()).filter(|&at| is_in(at)) {
        match numbers.last_mut().filter(|number| number.end == at) {
            Some(number) => number.end += 1,
            None => numbers.push(at..at + 1),
        }
    }
    let is_grouped = |number: &Range<usize>| {
        let mut groups = line[number.clone()].split(|&letter| is_comma(letter));
        // Never with a 0 first: 0,001 is no number grouped by threes.
        let is_first = groups.next().is_some_and(|first| first.len() <= 3 && !matches!(first.first(), Some('0' | '０')));
        let mut rest = groups.peekable();
        is_first && rest.peek().is_some() && rest.all(|group| group.len() == 3)
    };
    numbers.retain(is_grouped);
    numbers
}

/// A letter of a line as the dictionaries read it, as a number wants it: the kanji of a digit that counts something, as 2 in 2人, 二人 ふたり, not
/// a number on its own; and half width, a full-width digit in a number of more than one, or after a point between digits: each is a word
/// of its own to the dictionaries, so ２１人 would be に and １人, ひとり.
pub(super) fn as_read(line: &[char], at: usize, is_grouped: bool) -> Option<char> {
    let letter = line[at];
    if let Some(kanji) = kanji_digit(letter).filter(|_| counts_at(line, at)) {
        return Some(kanji);
    }
    let is_in_number = || {
        let is_beside = letter_before(line, at, 1).is_some_and(is_digit) || line.get(at + 1).is_some_and(|&next| is_digit(next));
        is_grouped || is_beside || is_after_point(line, at)
    };
    match letter {
        '，' if is_grouped => Some(','),
        '０'..='９' if is_in_number() => Some(half_width(letter)),
        _ => None,
    }
}

/// The pieces of each number grouped by threes as one, read as the text has it: the dictionaries take 1,234 for 1, a comma and 234, so
/// 1,234円 was a word 234円. A piece that starts in a number after its first letter goes with the piece before.
pub(super) fn joined_numbers(pieces: Vec<Piece>, line: Line, numbers: &[Range<usize>]) -> Vec<Piece> {
    let mut out: Vec<Piece> = Vec::with_capacity(pieces.len());
    for piece in pieces {
        let start = piece.start();
        let is_in = numbers.iter().any(|number| number.start < start && start < number.end);
        let piece = match out.pop_if(|_| is_in) {
            Some(number) => {
                let kana = string(&line.text[number.start()..piece.end]);
                let whole = Piece::ruled(number.surface + &piece.surface, kana, &number.kind, &number.subkind);
                whole.ending_at(piece.end).by(number.reader)
            }
            None => piece,
        };
        out.push(piece);
    }
    out
}

/// A number with a point between its digits, 1234.5 or 1．5, as one number, as written half width: the dictionaries cut it at the point, and read
/// the 5 with the counter after it, 5円 ごえん. A point that isn't between digits, a line's end, 1234. alone, or .5, stays as they cut it.
pub(super) fn decimal_numbers(pieces: &[Piece]) -> Vec<Piece> {
    let mut out = Vec::with_capacity(pieces.len());
    let mut at = 0;
    while at < pieces.len() {
        let is_decimal = matches!(&pieces[at..], [whole, point, part, ..]
            if point.only().is_some_and(is_point) && part.surface.chars().all(is_plain_digit) && number_of(&whole.surface).is_some());
        let count = if is_decimal { 3 } else { 1 };
        out.push(if is_decimal {
            let surface = super::piece::written(&pieces[at..at + count]);
            let half = |letter: char| if is_comma(letter) { ',' } else { half_width(letter) };
            Piece::ruled(&surface, surface.chars().map(half).collect::<String>(), "名詞", "数")
        } else {
            pieces[at].clone()
        });
        at += count;
    }
    out
}

/// A number in half width, without grouping commas.
pub(super) fn number_of(written: &str) -> Option<String> {
    if !written.starts_with(is_digit) || !written.ends_with(is_digit) {
        return None;
    }
    let half = |letter: char| match letter {
        letter if is_digit(letter) => Some(half_width(letter)),
        letter if is_point(letter) => Some('.'),
        _ => None,
    };
    written.chars().filter(|&letter| !is_comma(letter)).map(half).collect()
}

/// Whether a piece counts the number before it: one kanji, 回 or 本, or a suffix the dictionary has as one word, 週間 or ヶ月. 色 doesn't: 十色 is ten
/// colours, and the number must not run into しょく.
pub(super) fn is_counter(piece: &Piece) -> bool {
    if piece.surface == "色" || piece.is_number() {
        return false;
    }
    let first = piece.first();
    piece.only().is_some_and(is_kanji)
        || (piece.length() > 1
            && piece.subkind == "接尾"
            && (is_kanji(first) || "ヶヵケ".contains(first))
            && without_first(&piece.surface, 1).chars().all(is_kanji))
}

/// How a number and the counter after it read, when the number runs into it: いち, はち and じゅう before k, s, t or h, いっかい, はっさい, じゅっぽん; ろく
/// and ひゃく before k or h, ろっかい, ひゃっぽん. None when it doesn't, or the piece is no counter but one kanji of another number, 十三.
pub(super) fn counted(number: &Piece, piece: &Piece) -> Option<String> {
    (number.is_number() && is_counter(piece)).then(|| ran_into(&number.kana, piece.first(), &piece.kana))?
}

/// How a number sounds with a counter when they run together: いっかい and ろっぽん, and after ん, 三本 さんぼん, 何階 なんがい, 四分 よんぷん.
fn ran_into(number: &str, counter: char, kana: &str) -> Option<String> {
    let first = kana.chars().next().filter(|kana| "かきくけこさしすせそたちつてとはひふへほ".contains(*kana))?;
    let is_h = "はひふへほ".contains(first);
    let is_cut = number == "いち" || number == "はち" || number.ends_with("じゅう");
    if !is_cut && !(number.ends_with('く') && (is_h || "かきくけこ".contains(first))) {
        return after_n(number, counter, kana);
    }
    // An h as p, ほ as ぽ, as it is after a sound run into.
    let plosive = if is_h { char::from_u32(u32::from(first) + 2).unwrap_or(first) } else { first };
    Some(format!("{}っ{plosive}{}", without_last(number, 1), without_first(kana, 1)))
}

/// The same after ん: 分 is ぷん after any, the other counters change only after さん and なん.
fn after_n(number: &str, counter: char, kana: &str) -> Option<String> {
    // By the kana they start with then: 三本 さんぼん, 三匹 さんびき, 三分 さんぷん.
    let start = match counter {
        '本' => 'ぼ',
        '杯' => 'ば',
        '匹' => 'び',
        '階' => 'が',
        '軒' => 'げ',
        '足' => 'ぞ',
        '歩' => 'ぽ',
        '泊' | '発' => 'ぱ',
        '分' => 'ぷ',
        _ => return None,
    };
    let is_changed = number.ends_with("さん") || number.ends_with("なん") || (counter == '分' && number.ends_with('ん'));
    is_changed.then(|| format!("{number}{start}{}", without_first(kana, 1)))
}

/// Minutes, 分 or 分間 read ふん, after a number in digits, as the word the number ends on runs into them, by the rule for kanji: 30分 さんじゅっぷん,
/// 100分 ひゃっぷん, 12分 じゅうにふん. The digits stay as written, so only the minutes' own kana change, ぷん. Past a decimal point, 1.10, a number
/// is said a digit at a time, いってんいちぜろ.
pub(super) fn minutes_after_digits(number: &Piece, piece: &Piece) -> Option<String> {
    if !piece.is_written(&["分", "分間"]) || !piece.kana.starts_with("ふん") {
        return None;
    }
    let digits = number_of(&number.surface)?;
    let said = last_said(&digits)?;
    ran_into(said, '分', &piece.kana).map(|kana| last_of(&kana, length(&piece.kana)).to_string())
}

/// The word digits end on when said: 30 さんじゅう on じゅう, 1000 on せん, 20000 on まん, 0 on ぜろ; past a point, on the last one, 1.10 on ぜろ. None from
/// 兆 up, which no rule changes.
fn last_said(digits: &str) -> Option<&'static str> {
    let place = digits.len() - digits.trim_end_matches('0').len();
    let last = digits.chars().next_back().and_then(digit_value).and_then(|digit| usize::try_from(digit).ok())?;
    let is_alone = digits.contains('.') || place == 0 || place == digits.len();
    if is_alone { DIGIT_NAMES.get(last).copied() } else { PLACES.get(place).copied() }
}

/// How a number and 百 or 千 after it sound together: さんびゃく, ろっぴゃく, はっせん, なんぜん.
pub(super) fn hundreds(number: &str, hundred: &str) -> Option<(String, &'static str)> {
    let is_after_n = number.ends_with("さん") || number.ends_with("なん");
    match (number, hundred) {
        (_, "ひゃく") if is_after_n => Some((number.to_string(), "びゃく")),
        (_, "せん") if is_after_n => Some((number.to_string(), "ぜん")),
        ("ろく", "ひゃく") => Some(("ろっ".to_string(), "ぴゃく")),
        ("はち", "ひゃく") => Some(("はっ".to_string(), "ぴゃく")),
        ("はち", "せん") => Some(("はっ".to_string(), "せん")),
        _ => None,
    }
}

/// A number of two to four digits as it's said: 14 じゅうよん, 2024 にせんにじゅうよん, 3800 さんぜんはっぴゃく. None for anything else, a number starting with 0
/// or one of five places or more, which stays as written.
fn said_number(digits: &str) -> Option<String> {
    let is_short = (2..=4).contains(&digits.len()) && !digits.starts_with('0') && digits.chars().all(|digit| digit.is_ascii_digit());
    let said = |(place, digit): (usize, char)| {
        let digit = digit_value(digit).and_then(|digit| usize::try_from(digit).ok()).unwrap_or(0);
        match (digit, place) {
            (0, _) => String::new(),
            (_, 0) => DIGIT_NAMES[digit].to_string(),
            (1, _) => PLACES[place].to_string(),
            _ => match hundreds(DIGIT_NAMES[digit], PLACES[place]) {
                Some((number, hundred)) => number + hundred,
                None => format!("{}{}", DIGIT_NAMES[digit], PLACES[place]),
            },
        }
    };
    is_short.then(|| (0..digits.len()).rev().zip(digits.chars()).map(said).collect())
}

/// How the word a number ends on is said before a counter, where it isn't as alone: 四時 よじ, 七時 しちじ, 九時 くじ, 四人 よにん, 四年 よねん.
fn said_before_counter(counter: char) -> Option<&'static [(&'static str, &'static str)]> {
    match counter {
        '時' => Some(&[("よん", "よ"), ("なな", "しち"), ("きゅう", "く")]),
        '人' | '年' => Some(&[("よん", "よ")]),
        _ => None,
    }
}

/// How the last number of `ahead` and the counter after it sound, where the counter changes the word the number ends on: よん before 時, 人 and 年 is
/// よ, 四時 よじ, 14人 じゅうよにん. Days, 日 read にち, have words of their own, 二日 ふつか and 20日 はつか, and any number ending in four is よっか, 24日
/// にじゅうよっか; one day is ついたち only where the line gives a date.
pub(super) fn said_before(ahead: &[Piece], piece: &Piece, next: Option<&Piece>) -> Option<String> {
    let number = ahead.last().filter(|number| number.is_number() && is_counter(piece))?;
    let said = said_number(&number.kana.replace(',', "")).unwrap_or_else(|| number.kana.clone());
    if let Some(changes) = said_before_counter(piece.first()) {
        return changes.iter().find_map(|(alone, changed)| Some(format!("{}{changed}{}", said.strip_suffix(alone)?, piece.kana)));
    }
    let rest = piece.kana.strip_prefix("にち").filter(|_| piece.first() == '日')?;
    days(ahead, &said, piece, next).map(|days| days + rest)
}

/// 十三日 ends in three, but never takes the reading of 三日 alone. JMdict can still read 十四日 and 二十日 whole.
fn days(ahead: &[Piece], said: &str, piece: &Piece, next: Option<&Piece>) -> Option<String> {
    let last = before(ahead, ahead.len(), 2);
    let is_after_ten = last.is_some_and(|last| last.surface.ends_with('十'));
    for (alone, changed) in [("なな", "しちにち"), ("きゅう", "くにち")] {
        if let Some(tens) = said.strip_suffix(alone).filter(|tens| tens.ends_with("じゅう") || (is_after_ten && tens.is_empty())) {
            return Some(format!("{tens}{changed}"));
        }
    }
    if last.is_some_and(Piece::is_number) {
        return None;
    }
    if said == "いち" && piece.surface == "日" {
        return is_first_day(ahead, next).then(|| "ついたち".to_string());
    }
    let day = DAYS.iter().find(|(number, _)| *number == said).map(|(_, day)| (*day).to_string());
    day.or_else(|| said.strip_suffix("よん").map(|tens| format!("{tens}よっか")))
}

/// Whether the one day after `ahead` is a month's first. A month may name the date through の, as in 今月の1日. 2025年の1日 and 水曜日の1日 could just as
/// well be a day in that year or on a Wednesday. Even 1日に at the start of a line can mean "per day". It's いちにち unless this line names the
/// month or dates an event. Only the noun 付け dates it, as in 1日付け, while 1日付けて can ask someone to wear something for a day.
fn is_first_day(ahead: &[Piece], next: Option<&Piece>) -> bool {
    const DATED: [&str; 8] = ["付", "付け", "生まれ", "未明", "早朝", "午前", "正午", "午後"];
    let back = if before(ahead, ahead.len(), 2).is_some_and(|last| last.surface == "の") { 3 } else { 2 };
    let is_month = |piece: &Piece| piece.kana.ends_with("がつ") || piece.is_written(&["毎月", "今月", "来月", "先月"]);
    before(ahead, ahead.len(), back).is_some_and(is_month) || next.is_some_and(|next| next.is("名詞") && next.is_written(&DATED))
}

/// 二分 and 十分, as the dictionary reads them, are a half and enough, にぶん and じゅうぶん. Before 後, 前, 間 or 半 they're minutes: 二分後 にふんご, 十分前
/// じゅっぷんまえ. 何分, なにぶん, is how many: 何分前 なんぷんまえ, as before any counter.
pub(super) fn minutes(piece: &Piece, next: Option<&Piece>) -> Option<String> {
    let number = piece.surface.strip_suffix('分').filter(|number| !number.is_empty())?;
    let kana = piece.kana.strip_suffix("ぶん")?;
    let is_number = number.chars().all(|letter| "一二三四五六七八九十百何".contains(letter));
    next.filter(|next| is_number && next.is_written(&["後", "前", "間", "半", "以内"]))?;
    let kana = if kana == "なに" { "なん" } else { kana };
    Some(ran_into(kana, '分', "ふん").unwrap_or_else(|| format!("{kana}ふん")))
}

/// A number and its counter as one word, even when the dictionary split the number, 二 十 四 時.
pub(super) fn with_counter(out: &mut Vec<Piece>, counter: &Piece, reading: &str) {
    let last = out.pop();
    let start = out.iter().rposition(|piece| !piece.is_number()).map_or(0, |at| at + 1);
    let numbers = out.split_off(start);
    let all = || numbers.iter().chain(&last);
    let number: String = all().map(|piece| piece.surface.as_str()).collect();
    let kana: String = numbers.iter().map(|piece| piece.kana.as_str()).chain([reading]).collect();
    let base = number_of(&number).unwrap_or_else(|| number.clone()) + &counter.surface;
    // ようか is said yooka and typed youka.
    let spoken = Some(cuts::long_vowels(&kana));
    out.push(Piece { spoken, ..Piece::ruled(number + &counter.surface, kana, "名詞", "一般").listed_as(base) });
}

/// The pieces with a lone digit before a counter written as a digit again, as a longer number is, 30分 30ぷん: it's read as its kanji so the
/// counter after it sounds right, 1分 いっぷん, but where the number is said as the digit alone is, いち, or run into the counter, いっ, the digit
/// says it, and the counter keeps its own kana, 1分 1ぷん, 5分 5ふん, 6月 6がつ. Where the counter makes the number another word, 1つ ひとつ, 2人 ふたり,
/// 4日 よっか, the word stays.
pub(super) fn digits_as_written(pieces: Vec<Piece>) -> Vec<Piece> {
    let mut out = Vec::with_capacity(pieces.len());
    for (at, piece) in pieces.iter().enumerate() {
        let counter = piece.surface.chars().nth(1).or_else(|| pieces.get(at + 1).map(Piece::first));
        let digit = Some(piece.first()).filter(|&first| is_plain_digit(first) && piece.base != "1日中" && counter.is_some_and(is_kanji));
        match digit.and_then(|digit| Some((digit, without_digit(digit, &piece.kana)?))) {
            Some((digit, rest)) => {
                out.push(Piece::ruled(first_of(&piece.surface, 1), half_width(digit), "名詞", "数"));
                let counter = without_first(&piece.surface, 1);
                out.extend((!counter.is_empty()).then(|| Piece::ruled(counter, rest, "名詞", "接尾")));
            }
            None => out.push(piece.clone()),
        }
    }
    out
}

/// What's left of a reading that starts with how a digit is said, alone or run into what follows.
fn without_digit(digit: char, kana: &str) -> Option<&str> {
    let name = DIGIT_NAMES[usize::try_from(digit_value(digit)?).ok()?];
    // Only いち, はち and ろく run into a counter, いっぷん: よっか, 4日, is a word of its own.
    let run_into = name.strip_suffix(['ち', 'く']).and_then(|stem| kana.strip_prefix(stem)?.strip_prefix('っ'));
    kana.strip_prefix(name).or(run_into)
}

impl Japanese {
    /// 分の after a number in digits, which the dictionaries take for a fraction, ぶんの, cut into minutes, 分 ふん, and の, where a word follows that is no
    /// number: 10分の休み is ten minutes' rest. A suffix after it, as the fraction had it, is read as the word it is alone, 10分の道 みち, not どう.
    /// Before a number, in digits, kanji or kana, 3分の2, 4分の3拍子, 3分のいち, 3分の何, it's a fraction; where the line or the phrase ends after の,
    /// at a mark, it can't be told, and stays as the dictionaries read it.
    pub(super) fn minutes_before_no(&self, pieces: &[Piece]) -> Vec<Piece> {
        let mut out: Vec<Piece> = Vec::with_capacity(pieces.len());
        for (at, piece) in pieces.iter().enumerate() {
            let is_after = at.checked_sub(1).is_some_and(|last| are_minutes(pieces, last));
            let noun = match piece.surface.as_str() {
                "間" if is_after => Some("あいだ".to_string()),
                surface if is_after && piece.subkind == "接尾" => self.alone(surface),
                _ => None,
            };
            if are_minutes(pieces, at) {
                out.extend([Piece::ruled("分", "ふん", "名詞", "接尾"), Piece::kana("の", "助詞", "連体化").ending_at(piece.end)]);
            } else {
                out.push(
                    noun.map_or_else(|| piece.clone(), |noun| Piece::ruled(&piece.surface, noun, "名詞", "一般").ending_at(piece.end)),
                );
            }
        }
        out
    }
}

/// Whether the 分の at a place, which only IPADIC keeps in one piece, is minutes. Before a numeral or a pause, it can still be a fraction.
fn are_minutes(pieces: &[Piece], at: usize) -> bool {
    let is_after_number = before(pieces, at, 1).is_some_and(|number| number_of(&number.surface).is_some());
    let next = pieces[at + 1..].iter().find(|piece| !is_all_blank(&piece.surface));
    let is_word = |piece: &Piece| (is_kanji(piece.first()) && !KANJI_NUMERALS.contains(piece.first())) || piece.is_katakana();
    pieces[at].surface == "分の" && is_after_number && next.is_some_and(is_word)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn a_number_is_digits_with_commas_and_a_point() {
        assert_eq!(number_of("１,234．5").as_deref(), Some("1234.5"));
        for no_number in ["1時2", "1時", "時1", "1,", ",1", ""] {
            assert_eq!(number_of(no_number), None, "{no_number}");
        }
    }

    #[test]
    fn a_counter_is_kanji_after_its_small_ke_if_it_has_one() {
        let suffixes = [("回", "かい"), ("ヶ月", "かげつ"), ("ヶ", "か"), ("ヶしょ", "かしょ"), ("色", "しょく")];
        let counters = suffixes.map(|(written, kana)| is_counter(&Piece::ruled(written, kana, "名詞", "接尾")));
        assert_eq!(counters, [true, true, false, false, false]);
    }
}
