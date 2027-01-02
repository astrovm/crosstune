//! Kana in Latin letters, the Hepburn way.

use crate::text::{is_letter, narrow, nfc};
use std::ops::Range;

const KATAKANA_TO_HIRAGANA: u32 = 0x60;

const KANA: [(&str, &str); 21] = [
    ("あいうえお", "a i u e o"),
    ("かきくけこ", "ka ki ku ke ko"),
    ("がぎぐげご", "ga gi gu ge go"),
    ("さしすせそ", "sa shi su se so"),
    ("ざじずぜぞ", "za ji zu ze zo"),
    ("たちつてと", "ta chi tsu te to"),
    ("だぢづでど", "da ji zu de do"),
    ("なにぬねの", "na ni nu ne no"),
    ("はひふへほ", "ha hi fu he ho"),
    ("ばびぶべぼ", "ba bi bu be bo"),
    ("ぱぴぷぺぽ", "pa pi pu pe po"),
    ("まみむめも", "ma mi mu me mo"),
    ("やゆよ", "ya yu yo"),
    ("らりるれろ", "ra ri ru re ro"),
    ("わをん", "wa o n"),
    // The old ゐ and ゑ are said い and え today.
    ("ゐゑ", "i e"),
    ("ぁぃぅぇぉ", "a i u e o"),
    ("ゃゅょゎ", "ya yu yo wa"),
    // ヵ and ヶ write the counter 箇 short, 一ヶ月 ikkagetsu.
    ("ゕゖ", "ka ka"),
    ("ゔ", "vu"),
    // The w row voiced, which hiragana has no kana for.
    ("ヷヸヹヺ", "va vi ve vo"),
];

/// A kana and what a small ゃ, ゅ or ょ after it is said with, and whether a small ぇ is too, in cries: ひぇー hyee.
const YOUON: [(char, &str, bool); 12] = [
    ('き', "ky", true),
    ('ぎ', "gy", true),
    ('し', "sh", false),
    ('じ', "j", false),
    ('ち', "ch", false),
    ('ぢ', "j", false),
    ('に', "ny", true),
    ('ひ', "hy", true),
    ('び', "by", true),
    ('ぴ', "py", true),
    ('み', "my", true),
    ('り', "ry", true),
];

/// The rest katakana writes words from other languages with: イェーガー, シェル, ジェット, ウォーク, ヴィーナス.
const BORROWED: [(&str, &str); 23] = [
    ("ふぁ", "fa"),
    ("ふぃ", "fi"),
    ("ふぇ", "fe"),
    ("ふぉ", "fo"),
    ("てぃ", "ti"),
    ("でぃ", "di"),
    ("うぃ", "wi"),
    ("うぇ", "we"),
    ("ゔぁ", "va"),
    ("いぇ", "ye"),
    ("うぉ", "wo"),
    ("しぇ", "she"),
    ("じぇ", "je"),
    ("ちぇ", "che"),
    ("とぅ", "tu"),
    ("どぅ", "du"),
    ("つぁ", "tsa"),
    ("つぃ", "tsi"),
    ("つぇ", "tse"),
    ("つぉ", "tso"),
    ("ゔぃ", "vi"),
    ("ゔぇ", "ve"),
    ("ゔぉ", "vo"),
];

pub(crate) fn is_kana(letter: char) -> bool {
    matches!(letter, 'ぁ'..='ゟ' | '゠'..='ヿ' | 'ｦ'..='ﾝ')
}

/// Whether `letter` tells that words are in Japanese: any kana, but none of the marks Unicode keeps with them, as 我爱你・我想你 has one too.
pub(crate) fn is_only_japanese(letter: char) -> bool {
    is_kana(letter) && !matches!(letter, '゠' | '・' | 'ー' | 'ｰ' | '゛' | '゜' | '\u{3099}' | '\u{309a}')
}

/// Whether `letter` is one Chinese writes and Japanese shares.
pub(crate) fn is_han(letter: char) -> bool {
    matches!(letter, '一'..='鿿' | '㐀'..='䶿' | '々')
}

/// The same, with the rarer ones only Unicode's later parts have: 𠮟 and the 﨑 of names. The app that came first takes those for no kanji, so what
/// tells a song's script doesn't either.
pub(crate) fn is_kanji(letter: char) -> bool {
    is_han(letter) || matches!(letter, '\u{f900}'..='\u{faff}' | '\u{20000}'..='\u{3fffd}')
}

pub(crate) fn is_kana_letter(letter: char) -> bool {
    is_kana(letter) && is_letter(letter) && letter != 'ｰ'
}

fn shifted(letter: char, by: i32) -> char {
    u32::from(letter).checked_add_signed(by).and_then(char::from_u32).unwrap_or(letter)
}

/// The voicing mark `letter` is, written after a kana as a letter of its own or joined to it.
fn voicing(letter: char) -> Option<char> {
    match letter {
        '\u{3099}' | '゛' | 'ﾞ' => Some('\u{3099}'),
        '\u{309a}' | '゜' | 'ﾟ' => Some('\u{309a}'),
        _ => None,
    }
}

/// The one kana `kana` makes with `mark`, か゛ being が, if it makes one.
fn voiced(kana: char, mark: char) -> Option<char> {
    let kana = if "わゐゑを".contains(kana) { shifted(kana, KATAKANA_TO_HIRAGANA as i32) } else { kana };
    let joined = nfc(&String::from_iter([kana, mark]));
    let mut letters = joined.chars();
    letters.next().filter(|_| letters.next().is_none())
}

/// A line with each kana joined to the mark written after it, and half-width ones written wide, and where each of its letters is in the
/// line.
pub(crate) struct Joined {
    line: Vec<char>,
    pub(crate) text: Vec<char>,
    places: Vec<usize>,
}

impl Joined {
    /// With `attach`, a mark stays with its kana even when it can't voice it, as in a strained あ゙: the text has only the あ, and what it's
    /// written as both. One that spaces, ゛, and makes no kana stays a letter of its own.
    pub(crate) fn new(line: &str, attach: bool) -> Self {
        let line: Vec<char> = line.chars().collect();
        let (mut text, mut places): (Vec<char>, Vec<usize>) = (Vec::new(), Vec::new());
        for (at, &letter) in line.iter().enumerate() {
            let last = text.last().copied();
            let is_first_mark = at.checked_sub(1).is_none_or(|before| voicing(line[before]).is_none());
            if let Some((mark, base)) = voicing(letter).zip(last.filter(|&last| is_kana_letter(last))) {
                if let Some(kana) = voiced(base, mark).filter(|_| is_first_mark) {
                    text.pop();
                    text.push(kana);
                    continue;
                }
                if attach && letter == mark {
                    continue;
                }
            }
            places.push(at);
            if matches!(letter, 'ｦ'..='ﾝ') && (letter != 'ｰ' || last.is_some_and(is_kana_letter)) {
                text.extend(narrow(&letter.to_string()).chars());
            } else {
                text.push(letter);
            }
        }
        places.push(line.len());
        Self { line, text, places }
    }

    /// Where a place in the text is in the line.
    pub(crate) fn place(&self, at: usize) -> usize {
        self.places[at]
    }

    /// What a part of the text is written as in the line.
    pub(crate) fn written(&self, part: Range<usize>) -> String {
        self.line[self.place(part.start)..self.place(part.end)].iter().collect()
    }
}

/// The text of [`Joined`].
pub(crate) fn joined(line: &str, attach: bool) -> String {
    Joined::new(line, attach).text.into_iter().collect()
}

/// Katakana as hiragana.
pub(crate) fn hiragana(katakana: &str) -> String {
    joined(katakana, false)
        .chars()
        .map(|letter| if matches!(letter, 'ァ'..='ヶ') { shifted(letter, -(KATAKANA_TO_HIRAGANA as i32)) } else { letter })
        .collect()
}

/// `text` with the dashes that draw a kana out as the long mark. In ordinary lyrics one may just separate two words.
pub(crate) fn long_marks(text: &str) -> String {
    let mut last = None;
    let long = |letter: char| {
        let is_long = "〜～~‐−－―ｰ".contains(letter) && last.is_some_and(is_kana_letter);
        let letter = if is_long { 'ー' } else { letter };
        last = Some(letter);
        letter
    };
    text.chars().map(long).collect()
}

/// How a kana and a small one after it are said when they make a sound of their own.
pub(crate) fn two_kana(first: char, small: char) -> Option<String> {
    let vowel = match small {
        'ゃ' => "a",
        'ゅ' => "u",
        'ょ' => "o",
        'ぇ' => "e",
        _ => "",
    };
    let drawn = YOUON.iter().find(|row| row.0 == first && !vowel.is_empty() && (small != 'ぇ' || row.2));
    drawn
        .map(|row| format!("{}{vowel}", row.1))
        .or_else(|| BORROWED.iter().find(|(kana, _)| kana.chars().eq([first, small])).map(|(_, latin)| (*latin).to_string()))
}

fn one_kana(kana: char) -> Option<String> {
    KANA.iter().find_map(|(row, latin)| {
        let at = row.chars().position(|letter| letter == kana)?;
        latin.split(' ').nth(at).map(str::to_string)
    })
}

/// The Latin letter a kana ends in: the vowel it's said with, or ん's n.
pub(crate) fn ending_letter(kana: char) -> Option<char> {
    one_kana(kana)?.chars().next_back()
}

/// Hiragana as katakana.
pub(crate) fn katakana(hiragana: &str) -> String {
    hiragana.chars().map(|kana| if matches!(kana, 'ぁ'..='ゖ') { shifted(kana, KATAKANA_TO_HIRAGANA as i32) } else { kana }).collect()
}

/// Kana in Latin letters: しゃ is sha, っ doubles what follows, ー lengthens the vowel before.
pub(crate) fn romaji(kana: &str) -> String {
    latin(kana, false)
}

/// The same as a keyboard has it typed: を is wo.
pub(crate) fn typed_romaji(kana: &str) -> String {
    latin(kana, true)
}

fn latin(kana: &str, is_typed: bool) -> String {
    // A standalone ヶ usually counts something. With a long mark it spells the sound ケー.
    let kana: Vec<char> = hiragana(kana).replace("ゖー", "けー").chars().collect();
    let mut out = String::new();
    let mut double = false;
    let mut after_n = false;
    let mut at = 0;
    while at < kana.len() {
        let two = kana.get(at + 1).and_then(|&small| two_kana(kana[at], small));
        let taken = if two.is_some() { 2 } else { 1 };
        let one = || if is_typed && kana[at] == 'を' { Some("wo".to_string()) } else { one_kana(kana[at]) };
        let Some(syllable) = two.or_else(one) else {
            match kana[at] {
                'っ' => {
                    // A small っ cuts the sound off before long marks and has no consonant to double.
                    let marks = kana[at + 1..].iter().take_while(|&&letter| letter == 'ー').count();
                    double = marks == 0;
                    at += marks;
                }
                'ー' => {
                    if let Some(vowel) = out.chars().next_back().filter(|&letter| "aeiou".contains(letter)) {
                        out.push(vowel);
                    }
                }
                // A mark that makes no kana, as on あ in a scream, has no letter.
                '\u{3099}' | '\u{309a}' => {}
                '\u{3000}' | '・' => out.push(' '),
                letter => out.push(letter),
            }
            after_n = false;
            at += 1;
            continue;
        };
        let first = syllable.chars().next();
        if double {
            out.extend(if syllable.starts_with("ch") { Some('t') } else { first });
            double = false;
        }
        // ん before a vowel or y is n', so it isn't read with them.
        if after_n && first.is_some_and(|letter| "aeiouy".contains(letter)) {
            out.push('\'');
        }
        at += taken;
        after_n = kana[at - 1] == 'ん';
        out.push_str(&syllable);
    }
    out
}

#[cfg(test)]
mod tests {
    use super::romaji;

    #[test]
    fn kana_is_said_the_hepburn_way() {
        for (kana, said) in [
            ("プラスティック・ラブ", "purasutikku rabu"),
            ("しゃっちょう", "shatchou"),
            ("アイドル", "aidoru"),
            ("ｶﾞﾗｽ", "garasu"),
            ("か゛ー", "gaa"),
            ("ヷ", "va"),
            ("わ゛", "va"),
            ("こんや", "kon'ya"),
            ("ひぇー", "hyee"),
            ("ヶー", "kee"),
            ("あっー!", "a!"),
            ("ーｰ漢ｰ ", "漢ｰ "),
            ("あ゛", "a゛"),
            ("ヴィーナス", "viinasu"),
        ] {
            assert_eq!(romaji(kana), said, "{kana}");
        }
    }
}
