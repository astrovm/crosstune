//! Korean in Latin letters.

use crate::pattern::{Pattern, pattern};
use std::sync::LazyLock;

static HANGUL_WORD: LazyLock<Pattern> = LazyLock::new(|| pattern("[가-힣]+"));
/// Digits a word in Hangul goes on from, 1년, but not ones in English, MP3를, or the end of a time or a decimal, 11:11, 3.5배.
static NUMBER_IN_A_WORD: LazyLock<Pattern> = LazyLock::new(|| pattern(r"(?<![A-Za-z0-9:.,])(?:0|[1-9][0-9]{0,15})(?=[가-힣])"));

/// What's counted in Korean's own numbers rather than those from Chinese: hours, years of age, people, things.
const COUNTED_IN_KOREAN: [&str; 12] = ["시", "살", "명", "개", "마리", "잔", "병", "사람", "가지", "곡", "송이", "걸음"];
const KOREAN_TENS: [&str; 10] = ["", "열", "스물", "서른", "마흔", "쉰", "예순", "일흔", "여든", "아흔"];
const KOREAN_ONES: [&str; 10] = ["", "한", "두", "세", "네", "다섯", "여섯", "일곱", "여덟", "아홉"];
const SINO_DIGITS: [&str; 10] = ["영", "일", "이", "삼", "사", "오", "육", "칠", "팔", "구"];

const FIRST: u32 = '가' as u32;
const VOWELS_PER_START: usize = 21;
const ENDS_PER_VOWEL: usize = 28;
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
const VOWELS: [&str; VOWELS_PER_START] =
    ["a", "ae", "ya", "yae", "eo", "e", "yeo", "ye", "o", "wa", "wae", "oe", "yo", "u", "wo", "we", "wi", "yu", "eu", "ui", "i"];
const ENDS: [&[char]; ENDS_PER_VOWEL] = [
    &[],
    &['ㄱ'],
    &['ㄲ'],
    &['ㄱ', 'ㅅ'],
    &['ㄴ'],
    &['ㄴ', 'ㅈ'],
    &['ㄴ', 'ㅎ'],
    &['ㄷ'],
    &['ㄹ'],
    &['ㄹ', 'ㄱ'],
    &['ㄹ', 'ㅁ'],
    &['ㄹ', 'ㅂ'],
    &['ㄹ', 'ㅅ'],
    &['ㄹ', 'ㅌ'],
    &['ㄹ', 'ㅍ'],
    &['ㄹ', 'ㅎ'],
    &['ㅁ'],
    &['ㅂ'],
    &['ㅂ', 'ㅅ'],
    &['ㅅ'],
    &['ㅆ'],
    &['ㅇ'],
    &['ㅈ'],
    &['ㅊ'],
    &['ㅋ'],
    &['ㅌ'],
    &['ㅍ'],
    &['ㅎ'],
];

/// Whether it's a whole syllable, as Korean's words are written in, and no loose letter, as in ㅋㅋ.
pub(crate) fn is_syllable(letter: char) -> bool {
    matches!(letter, '가'..='힣')
}

/// Which of the 19 consonants a syllable starts with, from ㄱ to ㅎ. Another letter has none.
pub(crate) fn start_of(letter: char) -> Option<usize> {
    is_syllable(letter).then(|| (u32::from(letter) - FIRST) as usize / (VOWELS_PER_START * ENDS_PER_VOWEL))
}

pub(crate) fn is_hangul(letter: char) -> bool {
    is_syllable(letter) || matches!(letter, 'ᄀ'..='ᇿ' | '㄰'..='㆏')
}

/// Hangul in Latin letters, the Revised Romanization way: as it's sung, where the end of a syllable changes with the start of
/// the next in the same word. 있어 is "isseo", 좋아 "joa", 같이 "gachi", 몰라 "molla". A number in digits is said too, as the word
/// it's part of: 1년 "illyeon".
pub(crate) fn romaja(text: &str) -> String {
    let spelled = each(&NUMBER_IN_A_WORD, text, in_hangul);
    each(&HANGUL_WORD, &spelled, |word, _| said(word))
}

/// `text` with each match put as `write` writes it, from the match and all that follows it.
fn each(found: &Pattern, text: &str, write: impl Fn(&str, &str) -> String) -> String {
    let mut written = String::with_capacity(text.len());
    let mut from = 0;
    for place in found.all_in(text) {
        written.push_str(&text[from..place.start]);
        written.push_str(&write(&text[place.clone()], &text[place.end..]));
        from = place.end;
    }
    written + &text[from..]
}

/// `digits` as they're said before `counted`: in Korean's own numbers before what's counted with them, as 12시 is 열두 시 and 2살
/// 두 살, and otherwise in the ones from Chinese, as 7월 is 칠월.
fn in_hangul(digits: &str, counted: &str) -> String {
    let number = number(digits.parse().unwrap_or(0), counted);
    // After another syllable, six's y sound takes an n: 십육 "simnyuk", 열여섯 "yeollyeoseot".
    let letters: Vec<char> = number.chars().collect();
    let said = letters.iter().enumerate().map(|(at, &letter)| match (at, letter, letters.get(at + 1)) {
        (1.., '육', _) => '뉵',
        (1.., '여', Some('섯' | '덟')) => '녀',
        _ => letter,
    });
    said.collect()
}

fn number(number: u64, counted: &str) -> String {
    if (1..=99).contains(&number) && COUNTED_IN_KOREAN.iter().any(|word| counted.starts_with(word)) && !counted.starts_with("개월") {
        let (tens, ones) = (KOREAN_TENS[number as usize / 10], KOREAN_ONES[number as usize % 10]);
        return if number == 20 { "스무".to_string() } else { format!("{tens}{ones}") };
    }
    match number {
        // June and October drop a sound: 유월, 시월.
        6 if counted.starts_with('월') => return "유".to_string(),
        10 if counted.starts_with('월') => return "시".to_string(),
        0 => return "영".to_string(),
        _ => {}
    }
    // In fours, as Korean counts: 만 is ten thousand, 억 a hundred million, 조 a trillion.
    let mut left = number;
    let mut said = String::new();
    for big in ["", "만", "억", "조"] {
        let four = (left % 10_000) as usize;
        left /= 10_000;
        if four > 0 {
            let four = if four == 1 && big == "만" { String::new() } else { up_to_9999(four) };
            said = format!("{four}{big}{said}");
        }
    }
    said
}

/// A number up to 9999 in Korean's numbers from Chinese: 백칠십육 for 176, with no 일 before a ten, a hundred or a thousand.
fn up_to_9999(number: usize) -> String {
    let places = [(1000, "천"), (100, "백"), (10, "십"), (1, "")];
    let said = places.into_iter().map(|(place, unit)| match number / place % 10 {
        0 => String::new(),
        1 if !unit.is_empty() => unit.to_string(),
        digit => format!("{}{unit}", SINO_DIGITS[digit]),
    });
    said.collect()
}

/// A syllable as its letters are heard, which change with those of the next.
struct Syllable {
    start: char,
    vowel: &'static str,
    end: Vec<char>,
}

fn said(word: &str) -> String {
    let mut syllables: Vec<Syllable> = word
        .chars()
        .map(|letter| {
            let place = u32::from(letter).saturating_sub(FIRST) as usize;
            Syllable {
                start: STARTS[place / (VOWELS_PER_START * ENDS_PER_VOWEL)].0,
                vowel: VOWELS[place / ENDS_PER_VOWEL % VOWELS_PER_START],
                end: ENDS[place % ENDS_PER_VOWEL].to_vec(),
            }
        })
        .collect();
    let mut out = String::with_capacity(word.len());
    let mut before = None;
    for at in 0..syllables.len() {
        if let Some(next) = syllables.get(at + 1) {
            let (end, start) = joined(&syllables[at].end, next.start, next.vowel);
            syllables[at].end = end;
            syllables[at + 1].start = start;
        }
        let Syllable { start, vowel, end } = &syllables[at];
        // ㄹ after ㄹ is an l too.
        let latin = STARTS.iter().find(|(letter, _)| letter == start).map_or("", |(_, latin)| latin);
        out.push_str(if *start == 'ㄹ' && before == Some('ㄹ') { "l" } else { latin });
        out.push_str(vowel);
        before = heard(end, None);
        out.push_str(before.map_or("", last_sound));
    }
    out
}

/// The end of one syllable and the start of the next, as they're said together.
fn joined(end: &[char], start: char, vowel: &str) -> (Vec<char>, char) {
    // ㄷ and ㅌ before an i sound become ㅈ and ㅊ: 굳이 "guji", 같이 "gachi", 닫혀 "dachyeo".
    let softened = |letter: char| match letter {
        'ㄷ' if matches!(vowel, "i" | "yeo") => 'ㅈ',
        'ㅌ' if matches!(vowel, "i" | "yeo") => 'ㅊ',
        _ => letter,
    };
    let quiet = end.strip_suffix(&['ㅎ']).unwrap_or(end);
    if start == 'ㅇ' {
        // A vowel takes the sound before it, and ㅎ goes quiet: 있어 "isseo", 없이 "eopsi", 좋아 "joa".
        return match quiet {
            [] | ['ㅇ'] => (quiet.to_vec(), start),
            [rest @ .., last] => (rest.to_vec(), softened(*last)),
        };
    }
    // ㅎ and the sound next to it make one harder sound: 이렇게 "ireoke", 축하 "chuka".
    if let (['ㅎ'] | [_, 'ㅎ'], Some(harder)) = (end, harder_after_h(start)) {
        return (quiet.to_vec(), harder);
    }
    if let (Some((last, rest)), 'ㅎ') = (end.split_last(), start)
        && let Some(harder) = harder_before_h(*last)
    {
        return (rest.to_vec(), softened(harder));
    }
    // Otherwise ㅎ goes quiet, or is said ㄴ before ㄴ: 놓는 "nonneun", 않는 "anneun".
    let end = if end == ['ㅎ'] && start == 'ㄴ' { &['ㄴ'][..] } else { quiet };
    let Some(closing) = heard(end, Some(start)) else { return (Vec::new(), start) };
    let (closing, next) = match (closing, start) {
        // ㄴ and ㄹ together are both l: 신라 "silla", 설날 "seollal".
        ('ㄴ' | 'ㄹ', 'ㄹ') | ('ㄹ', 'ㄴ') => ('ㄹ', 'ㄹ'),
        // ㄹ after any other sound is said n: 심리 "simni", 독립 "dongnip".
        (_, 'ㄹ') => (closing, 'ㄴ'),
        _ => (closing, start),
    };
    // And k, t and p go through the nose before n and m: 국물 "gungmul", 있는 "inneun", 합니다 "hamnida".
    let closing = match closing {
        'ㄱ' if matches!(next, 'ㄴ' | 'ㅁ') => 'ㅇ',
        'ㄷ' if matches!(next, 'ㄴ' | 'ㅁ') => 'ㄴ',
        'ㅂ' if matches!(next, 'ㄴ' | 'ㅁ') => 'ㅁ',
        _ => closing,
    };
    (vec![closing], next)
}

fn harder_after_h(start: char) -> Option<char> {
    match start {
        'ㄱ' => Some('ㅋ'),
        'ㄷ' => Some('ㅌ'),
        'ㅈ' => Some('ㅊ'),
        'ㅅ' => Some('ㅆ'),
        _ => None,
    }
}

fn harder_before_h(end: char) -> Option<char> {
    match end {
        'ㄱ' | 'ㄲ' | 'ㅋ' => Some('ㅋ'),
        'ㄷ' | 'ㅅ' | 'ㅆ' | 'ㅌ' => Some('ㅌ'),
        'ㅈ' | 'ㅊ' => Some('ㅊ'),
        'ㅂ' | 'ㅍ' => Some('ㅍ'),
        _ => None,
    }
}

/// The one sound `end` makes closing a syllable before `next`, where only seven are told apart: ㄺ is a k, but an l before ㄱ, as
/// in 맑게 "malge".
fn heard(end: &[char], next: Option<char>) -> Option<char> {
    let sound = match end {
        ['ㄹ', 'ㄱ'] if next == Some('ㄱ') => 'ㄹ',
        ['ㄹ', last @ ('ㄱ' | 'ㅁ' | 'ㅍ')] => *last,
        [first, ..] => *first,
        [] => return None,
    };
    Some(match sound {
        'ㄲ' | 'ㅋ' => 'ㄱ',
        'ㅅ' | 'ㅆ' | 'ㅈ' | 'ㅊ' | 'ㅌ' | 'ㅎ' => 'ㄷ',
        'ㅍ' => 'ㅂ',
        _ => sound,
    })
}

fn last_sound(sound: char) -> &'static str {
    match sound {
        'ㄱ' => "k",
        'ㄴ' => "n",
        'ㄷ' => "t",
        'ㄹ' => "l",
        'ㅁ' => "m",
        'ㅂ' => "p",
        _ => "ng",
    }
}
