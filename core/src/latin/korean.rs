//! Hangul in Latin letters, the Revised Romanization way.

use crate::pattern::{Pattern, pattern};
use std::sync::LazyLock;

/// Digits a word in Hangul goes on from, 1년, but not ones in English, MP3를, or the end of a time or a decimal, 11:11, 3.5배.
static NUMBER_IN_A_WORD: LazyLock<Pattern> = LazyLock::new(|| pattern("(?<![A-Za-z0-9:.,])(?:0|[1-9][0-9]{0,15})(?=[가-힣])"));

/// What's counted in Korean's own numbers rather than those from Chinese: hours, years of age, people, things.
const COUNTED_IN_KOREAN: [&str; 12] = ["시", "살", "명", "개", "마리", "잔", "병", "사람", "가지", "곡", "송이", "걸음"];
const KOREAN_TENS: [&str; 10] = ["", "열", "스물", "서른", "마흔", "쉰", "예순", "일흔", "여든", "아흔"];
const KOREAN_ONES: [&str; 10] = ["", "한", "두", "세", "네", "다섯", "여섯", "일곱", "여덟", "아홉"];
const SINO_DIGITS: [&str; 10] = ["영", "일", "이", "삼", "사", "오", "육", "칠", "팔", "구"];

/// What starts a syllable, and what it sounds like there.
const STARTS: [(char, &str); 19] = [
    ('ㄱ', "g"),
    ('ㄲ', "kk"),
    ('ㄴ', "n"),
    ('ㄷ', "d"),
    ('ㄸ', "tt"),
    ('ㄹ', "r"),
    ('ㅁ', "m"),
    ('ㅂ', "b"),
    ('ㅃ', "pp"),
    ('ㅅ', "s"),
    ('ㅆ', "ss"),
    ('ㅇ', ""),
    ('ㅈ', "j"),
    ('ㅉ', "jj"),
    ('ㅊ', "ch"),
    ('ㅋ', "k"),
    ('ㅌ', "t"),
    ('ㅍ', "p"),
    ('ㅎ', "h"),
];
const VOWELS: [&str; 21] =
    ["a", "ae", "ya", "yae", "eo", "e", "yeo", "ye", "o", "wa", "wae", "oe", "yo", "u", "wo", "we", "wi", "yu", "eu", "ui", "i"];
const ENDS: [&str; 28] = [
    "", "ㄱ", "ㄲ", "ㄱㅅ", "ㄴ", "ㄴㅈ", "ㄴㅎ", "ㄷ", "ㄹ", "ㄹㄱ", "ㄹㅁ", "ㄹㅂ", "ㄹㅅ", "ㄹㅌ", "ㄹㅍ", "ㄹㅎ", "ㅁ", "ㅂ", "ㅂㅅ",
    "ㅅ", "ㅆ", "ㅇ", "ㅈ", "ㅊ", "ㅋ", "ㅌ", "ㅍ", "ㅎ",
];
const FIRST_SYLLABLE: u32 = 0xac00;

fn is_syllable(letter: char) -> bool {
    matches!(letter, '가'..='힣')
}

/// Hangul as it's sung, where the end of a syllable changes with the start of the next in the same word. 있어 is "isseo", 좋아
/// "joa", 같이 "gachi", 몰라 "molla". A number in digits is said too, as the word it's part of: 1년 "illyeon".
pub(super) fn romaja(text: &str) -> String {
    let mut spelled = String::with_capacity(text.len());
    let mut from = 0;
    for number in NUMBER_IN_A_WORD.all_in(text) {
        spelled.push_str(&text[from..number.start]);
        // The pattern takes only digits, and no more than fit.
        let value = text[number.clone()].bytes().fold(0, |value: u64, digit| value * 10 + u64::from(digit - b'0'));
        spelled.push_str(&in_hangul(value, &text[number.end..]));
        from = number.end;
    }
    spelled.push_str(&text[from..]);
    let mut latin = String::with_capacity(spelled.len());
    let mut word: Vec<Syllable> = Vec::new();
    for letter in spelled.chars() {
        if is_syllable(letter) {
            word.push(Syllable::of(letter));
            continue;
        }
        said(&mut word, &mut latin);
        latin.push(letter);
    }
    said(&mut word, &mut latin);
    latin
}

/// A number as it's said before what it counts: in Korean's own numbers before what's counted with them, as 12시 is 열두 시 and
/// 2살 두 살, and otherwise in the ones from Chinese, as 7월 is 칠월.
fn in_hangul(value: u64, counted: &str) -> String {
    let words: Vec<char> = number(value, counted).chars().collect();
    // After another syllable, six's y sound takes an n: 십육 "simnyuk", 열여섯 "yeollyeoseot".
    let after = |at: usize, letter: char| match letter {
        '육' if at > 0 => '뉵',
        '여' if at > 0 && matches!(words.get(at + 1), Some('섯' | '덟')) => '녀',
        _ => letter,
    };
    words.iter().enumerate().map(|(at, letter)| after(at, *letter)).collect()
}

fn number(value: u64, counted: &str) -> String {
    let is_koreans = COUNTED_IN_KOREAN.iter().any(|word| counted.starts_with(word)) && !counted.starts_with("개월");
    match value {
        20 if is_koreans => return "스무".to_string(),
        1..100 if is_koreans => return format!("{}{}", KOREAN_TENS[value as usize / 10], KOREAN_ONES[value as usize % 10]),
        // June and October drop a sound: 유월, 시월.
        6 if counted.starts_with('월') => return "유".to_string(),
        10 if counted.starts_with('월') => return "시".to_string(),
        0 => return SINO_DIGITS[0].to_string(),
        _ => {}
    }
    // In fours, as Korean counts: 만 is ten thousand, 억 a hundred million, 조 a trillion.
    let fours = [(1_000_000_000_000, "조"), (100_000_000, "억"), (10_000, "만"), (1, "")];
    let said = fours.map(|(place, big)| match value / place % 10_000 {
        0 => String::new(),
        1 if big == "만" => big.to_string(),
        four => up_to_9999(four) + big,
    });
    said.concat()
}

/// A number up to 9999 in Korean's numbers from Chinese: 백칠십육 for 176, with no 일 before a ten, a hundred or a thousand.
fn up_to_9999(value: u64) -> String {
    let said = [(1000, "천"), (100, "백"), (10, "십"), (1, "")].map(|(place, unit)| match value / place % 10 {
        0 => String::new(),
        1 if !unit.is_empty() => unit.to_string(),
        digit => format!("{}{unit}", SINO_DIGITS[digit as usize]),
    });
    said.concat()
}

/// What closes a syllable: one consonant, or two.
#[derive(Clone, Copy, Default, PartialEq)]
struct End {
    first_of_two: Option<char>,
    last: Option<char>,
}

impl End {
    fn of(written: &str) -> Self {
        let mut letters = written.chars().rev();
        Self { last: letters.next(), first_of_two: letters.next() }
    }

    fn one(consonant: char) -> Self {
        Self { first_of_two: None, last: Some(consonant) }
    }

    fn without_last(self) -> Self {
        Self { first_of_two: None, last: self.first_of_two }
    }

    fn without_h(self) -> Self {
        if self.last == Some('ㅎ') { self.without_last() } else { self }
    }

    /// The one sound this makes closing a syllable before `next`, where only seven are told apart: ㄺ is a k, but an l before ㄱ,
    /// as in 맑게 "malge".
    fn heard(self, next: Option<char>) -> Option<char> {
        let last = self.last?;
        let is_last = match (self.first_of_two, last) {
            (None, _) | (Some('ㄹ'), 'ㅁ' | 'ㅍ') => true,
            (Some('ㄹ'), 'ㄱ') => next != Some('ㄱ'),
            _ => false,
        };
        let sound = if is_last { last } else { self.first_of_two? };
        Some(match sound {
            'ㄲ' | 'ㅋ' => 'ㄱ',
            'ㅅ' | 'ㅆ' | 'ㅈ' | 'ㅊ' | 'ㅌ' | 'ㅎ' => 'ㄷ',
            'ㅍ' => 'ㅂ',
            _ => sound,
        })
    }
}

#[derive(Clone, Copy)]
struct Syllable {
    start: char,
    vowel: &'static str,
    end: End,
}

impl Syllable {
    fn of(letter: char) -> Self {
        let at = (u32::from(letter) - FIRST_SYLLABLE) as usize;
        let (vowels, ends) = (VOWELS.len(), ENDS.len());
        Self { start: STARTS[at / (vowels * ends)].0, vowel: VOWELS[at / ends % vowels], end: End::of(ENDS[at % ends]) }
    }
}

/// Writes a word as it's said, and starts the next.
fn said(word: &mut Vec<Syllable>, latin: &mut String) {
    for at in 1..word.len() {
        let (end, start) = joined(word[at - 1].end, word[at].start, word[at].vowel);
        word[at - 1].end = end;
        word[at].start = start;
    }
    let mut before = None;
    for syllable in word.drain(..) {
        let start = STARTS.iter().find(|(consonant, _)| *consonant == syllable.start).map_or("", |(_, sound)| sound);
        // ㄹ after ㄹ is an l too.
        latin.push_str(if (before, syllable.start) == (Some('ㄹ'), 'ㄹ') { "l" } else { start });
        latin.push_str(syllable.vowel);
        before = syllable.end.heard(None);
        latin.push_str(match before {
            Some('ㄱ') => "k",
            Some('ㄴ') => "n",
            Some('ㄷ') => "t",
            Some('ㄹ') => "l",
            Some('ㅁ') => "m",
            Some('ㅂ') => "p",
            Some(_) => "ng",
            None => "",
        });
    }
}

/// A consonant that, next to ㅎ, makes one harder sound with it.
fn harder(consonant: char) -> Option<char> {
    match consonant {
        'ㄱ' | 'ㄲ' | 'ㅋ' => Some('ㅋ'),
        'ㄷ' | 'ㅅ' | 'ㅆ' | 'ㅌ' => Some('ㅌ'),
        'ㅈ' | 'ㅊ' => Some('ㅊ'),
        'ㅂ' | 'ㅍ' => Some('ㅍ'),
        _ => None,
    }
}

/// The end of one syllable and the start of the next, as they're said together.
fn joined(end: End, start: char, vowel: &str) -> (End, char) {
    // ㄷ and ㅌ before an i sound become ㅈ and ㅊ: 굳이 "guji", 같이 "gachi", 닫혀 "dachyeo".
    let softened = |consonant: char| match consonant {
        'ㄷ' if matches!(vowel, "i" | "yeo") => 'ㅈ',
        'ㅌ' if matches!(vowel, "i" | "yeo") => 'ㅊ',
        _ => consonant,
    };
    if start == 'ㅇ' {
        // A vowel takes the sound before it, and ㅎ goes quiet: 있어 "isseo", 없이 "eopsi", 좋아 "joa".
        let left = end.without_h();
        return match left.last {
            None | Some('ㅇ') => (left, start),
            Some(last) => (left.without_last(), softened(last)),
        };
    }
    // ㅎ and the sound next to it make one harder sound: 이렇게 "ireoke", 축하 "chuka".
    if end.last == Some('ㅎ') {
        let after = match start {
            'ㄱ' | 'ㄷ' | 'ㅈ' => harder(start),
            'ㅅ' => Some('ㅆ'),
            _ => None,
        };
        if let Some(after) = after {
            return (end.without_last(), after);
        }
    }
    if start == 'ㅎ'
        && let Some(before) = end.last.and_then(harder)
    {
        return (end.without_last(), softened(before));
    }
    // Otherwise ㅎ goes quiet, or is said ㄴ before ㄴ: 놓는 "nonneun", 않는 "anneun".
    let left = if end == End::one('ㅎ') && start == 'ㄴ' { End::one('ㄴ') } else { end.without_h() };
    let Some(heard) = left.heard(Some(start)) else { return (End::default(), start) };
    let (heard, next) = match (heard, start) {
        // ㄴ and ㄹ together are both l: 신라 "silla", 설날 "seollal".
        ('ㄴ' | 'ㄹ', 'ㄹ') | ('ㄹ', 'ㄴ') => ('ㄹ', 'ㄹ'),
        // ㄹ after any other sound is said n: 심리 "simni", 독립 "dongnip".
        (heard, 'ㄹ') => (heard, 'ㄴ'),
        both => both,
    };
    // And k, t and p go through the nose before n and m: 국물 "gungmul", 있는 "inneun", 합니다 "hamnida".
    let nasal = match heard {
        'ㄱ' => 'ㅇ',
        'ㄷ' => 'ㄴ',
        'ㅂ' => 'ㅁ',
        _ => heard,
    };
    (End::one(if matches!(next, 'ㄴ' | 'ㅁ') { nasal } else { heard }), next)
}
