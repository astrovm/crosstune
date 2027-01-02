//! Where the reading of a Japanese word goes when the word has kana among its kanji: over the kanji, and over a kana only when it isn't
//! said as it's written.
//!
//! The word is cut into runs of kanji and single kana, 飛 び 立 つ, and its reading is laid along them: the kana are found in the reading,
//! and what's left between them is the reading of the kanji there. A reading often spells those kana another way than the word does, and
//! they still count as found. Katakana for hiragana, small kana for big ones, ぢ, づ and を, and a long vowel drawn out or spelled out (おう,
//! おお, おー) are said as they're written, so nothing goes over them. The old ゐ and ゑ, ヶ, ふ said う, ひ said い, ほ said お, and は and へ said
//! わ and え are not, so each gets what it's said as over it: い over ひ in 思ひ出.

use crate::kana::{Joined, ending_letter, hiragana, is_kana, is_kanji, joined};
use crate::readings::{Ruby, together};

/// A word with its reading over its kanji only, split around the kana written among them.
pub(super) fn over(surface: &str, kana: &str) -> Vec<Ruby> {
    let read: Vec<char> = joined(kana, false).chars().collect();
    let written = Joined::new(surface, true);
    let mut at = 0;
    let as_written = |part: Ruby| {
        let start = at;
        at += part.text.chars().count();
        Ruby { text: written.written(start..at), ..part }
    };
    laid(&written.text, &read).into_iter().map(as_written).collect()
}

/// The longest word laid out letter by letter. A longer one stays as written.
const MAX_LETTERS: usize = 0x7fff;

fn laid(surface: &[char], kana: &[char]) -> Vec<Ruby> {
    let plain = || vec![Ruby::plain(surface.iter().collect::<String>())];
    if kana.is_empty() || surface.len() > MAX_LETTERS {
        return plain();
    }
    let runs: Vec<&[char]> = surface.chunk_by(|one, other| !is_kana(*one) && !is_kana(*other)).collect();
    Aligner::new(&runs, kana).parts().map_or_else(plain, together)
}

/// How a kana is found at a place in the reading.
#[derive(Clone, Copy, PartialEq, Eq)]
enum Said {
    Not,
    AsWritten,
    Otherwise,
}

/// How good a way to lay the reading is: more kana of the word found in the reading, then fewer readings laid over it.
type Score = (usize, std::cmp::Reverse<usize>);

/// A way to lay what's left of a word: how good it is, and where its first part ends, as the run after it and the place in the reading.
type Way = Option<(Score, (usize, usize))>;

struct Run<'s> {
    text: &'s [char],
    is_kana: bool,
    sound: char,
}

/// The best way to lay a reading along a word's runs finds the most written kana in the reading. If some can't be found, kanji and kana
/// next to each other can share a reading. Among ways as good, fewer readings win: 飛び立つ read ゆく gets ゆく over 飛び立, not a guessed split.
/// Of those as good still, the first tried wins: a kana found before one left out, before a group with kanji, and of groups, the shortest,
/// read the shortest.
///
/// Worked out from the last run back, once for each run and place in the reading. A group from a run may end at any later run and any later
/// place, and the best of those is kept for each run and place as it's worked out, so a group is picked in one step. A long word, a reading
/// in brackets over a quoted phrase, takes as long as its runs times its kana.
struct Aligner<'s> {
    runs: Vec<Run<'s>>,
    kana: &'s [char],
    sounds: Vec<char>,
}

impl<'s> Aligner<'s> {
    fn new(runs: &[&'s [char]], kana: &'s [char]) -> Self {
        let runs = runs.iter().map(|text| Run { text, is_kana: is_kana(text[0]), sound: sound(text[0]) });
        let spelling: String = kana.iter().collect();
        Self { runs: runs.collect(), kana, sounds: crate::kana::long_marks(&spelling).chars().map(sound).collect() }
    }

    fn parts(&self) -> Option<Vec<Ruby>> {
        let (count, size) = (self.runs.len(), self.kana.len());
        // The best way from each run and place on.
        let mut ways: Vec<Vec<Way>> = vec![vec![None; size + 1]; count + 1];
        ways[count][size] = Some(((0, std::cmp::Reverse(0)), (count, size)));
        // The best end of a group that ends at the run after this one or later, and past each place.
        let mut groups: Vec<Way> = vec![None; size];
        // The same for one that ends at the first run with kanji from this one on.
        let mut kanji_groups: Vec<Way> = vec![None; size];
        for (run, one) in self.runs.iter().enumerate().rev() {
            groups = Self::groups(run, &ways[run + 1], &groups);
            if !one.is_kana {
                kanji_groups.clone_from(&groups);
            }
            let is_kana_before = self.runs[..run].iter().all(|run| run.is_kana);
            let has_kanji_after = self.runs[run..].iter().any(|run| !run.is_kana);
            for at in 0..=size {
                let mut best: Way = None;
                let mut offer = |end: (usize, usize), kept: usize, readings: usize| {
                    let score = ways[end.0][end.1].map(|(rest, _)| (rest.0 + kept, std::cmp::Reverse(rest.1.0 + readings)));
                    if let Some(score) = score.filter(|score| best.is_none_or(|(best, _)| *score > best)) {
                        best = Some((score, end));
                    }
                };
                if one.is_kana {
                    match self.said(run, at) {
                        Said::Not => {}
                        Said::AsWritten => offer((run + 1, at + 1), 1, 0),
                        Said::Otherwise => offer((run + 1, at + 1), 1, 1),
                    }
                    // Left out at the end, the kana after it are left out too: if one of them were read as written, this one would be.
                    if is_kana_before {
                        offer((run + 1, at), 0, 0);
                    } else if !has_kanji_after {
                        offer((count, at), 0, 0);
                    }
                }
                if let Some((_, end)) = kanji_groups.get(at).copied().flatten() {
                    offer(end, 0, 1);
                }
                ways[run][at] = best;
            }
        }
        let mut parts = Vec::new();
        let mut from = (0, 0);
        while from.0 < count {
            let (_, end) = ways[from.0][from.1]?;
            parts.push(self.part(from, end));
            from = end;
        }
        Some(parts)
    }

    /// The best end of a group ending at `run` or later, its reading ending past each place, from the ways on from the `next` run and the same
    /// for the run after it. Of ends as good, the group ending soonest, its reading ending soonest.
    fn groups(run: usize, next: &[Way], later: &[Way]) -> Vec<Way> {
        let mut here: Way = None;
        let mut groups = vec![None; later.len()];
        for at in (0..later.len()).rev() {
            let way = next[at + 1].map(|(score, _)| (score, (run + 1, at + 1)));
            here = better(way, here);
            groups[at] = better(here, later[at]);
        }
        groups
    }

    /// The part from one run and place in the reading to another.
    fn part(&self, from: (usize, usize), end: (usize, usize)) -> Ruby {
        let text: String = self.runs[from.0..end.0].iter().flat_map(|run| run.text).collect();
        let is_plain =
            end.1 == from.1 || (self.runs[from.0].is_kana && end.0 == from.0 + 1 && self.said(from.0, from.1) == Said::AsWritten);
        if is_plain { Ruby::plain(text) } else { Ruby::read(text, self.kana[from.1..end.1].iter().collect::<String>()) }
    }

    /// How the kana of a run is found in the reading at a place.
    fn said(&self, run: usize, at: usize) -> Said {
        let Some(&heard) = self.sounds.get(at) else { return Said::Not };
        let written = self.runs[run].sound;
        let drawn = at.checked_sub(1).map_or("", |before| stretches(self.sounds[before]));
        // A long vowel is one sound, however it's spelled: the mark ー, or one of the vowels that draw out the kana before.
        let is_drawn = |kana: char| kana == 'ー' || drawn.contains(kana);
        if written == heard || (is_drawn(written) && is_drawn(heard)) || SAID_AS.contains(&(heard, written)) {
            Said::AsWritten
        } else if SAID_AS.contains(&(written, heard)) {
            Said::Otherwise
        } else {
            Said::Not
        }
    }
}

/// The better of two ways, the first when they're as good.
fn better(one: Way, other: Way) -> Way {
    let is_other = other.map(|(score, _)| score) > one.map(|(score, _)| score);
    if is_other { other } else { one }
}

/// A kana as they're told apart here: in hiragana, the small ones as their big ones and the ones said alike as one.
fn sound(kana: char) -> char {
    let kana = hiragana(&kana.to_string()).chars().next().unwrap_or(kana);
    match kana {
        'ぁ' => 'あ',
        'ぃ' => 'い',
        'ぅ' => 'う',
        'ぇ' => 'え',
        'ぉ' | 'を' => 'お',
        'っ' => 'つ',
        'ゃ' => 'や',
        'ゅ' => 'ゆ',
        'ょ' => 'よ',
        'ゎ' => 'わ',
        'ぢ' => 'じ',
        'づ' => 'ず',
        kana => kana,
    }
}

/// Kana written one way, first, and said another: ヶ is か, が or こ; the old ゐ and ゑ; は, へ, ふ, ひ and ほ as they're said in a word. A
/// reading that spells it the way it's written the other way round, は for a written わ, still says it as written.
const SAID_AS: [(char, char); 13] = [
    ('ゖ', 'か'),
    ('ゖ', 'が'),
    ('ゖ', 'こ'),
    ('ゕ', 'か'),
    ('ゕ', 'が'),
    ('ゕ', 'こ'),
    ('ゐ', 'い'),
    ('ゑ', 'え'),
    ('は', 'わ'),
    ('へ', 'え'),
    ('ふ', 'う'),
    ('ひ', 'い'),
    ('ほ', 'お'),
];

/// The vowels that draw out a kana, as おう and えい say おー and えー.
fn stretches(kana: char) -> &'static str {
    match ending_letter(kana) {
        // Said け where a reading has it.
        _ if kana == 'ゖ' => "えい",
        Some('a') => "あ",
        Some('i') => "い",
        Some('u') => "う",
        Some('e') => "えい",
        Some('o') => "おう",
        _ => "",
    }
}

/// The kana only the old spelling writes for another sound.
const OLD: &str = "ゐゑひふほヰヱ";

/// Old kana that join the one before them in one sound: けふ is きょう, てふ ちょう.
const CONTRACTED: [(&str, &str); 10] = [
    ("えふ", "よう"),
    ("けふ", "きょう"),
    ("せふ", "しょう"),
    ("てふ", "ちょう"),
    ("ねふ", "にょう"),
    ("へふ", "ひょう"),
    ("めふ", "みょう"),
    ("れふ", "りょう"),
    ("げふ", "ぎょう"),
    ("でふ", "じょう"),
];

/// A text in old kana spelled today, by rule.
pub(super) struct Today {
    pub(super) text: Vec<char>,
    /// Where each letter comes from in the text as it was, both of a pair's being where the pair starts.
    pub(super) origins: Vec<usize>,
    /// Where in the spelling today a ひ, ふ or へ was changed.
    pub(super) plain: Vec<usize>,
    /// Where in the text a pair like けふ starts.
    pub(super) contracted: Vec<usize>,
    /// Where in the text the first change is.
    pub(super) first: usize,
}

/// A text spelled the modern way by rule, when it can only be old kana: ゐ and ゑ, which no modern word has; け, て and the like with ふ, said
/// きょう and ちょう; and ふ, ひ and へ right after a kanji, said う, い and え, 云ふ, 思ひ出, 耐へ. In kana alone, ふ and ひ are only taken for old kana
/// after い, いふ and いひ: modern words have them too, ふふ. None when nothing changes. The caller checks that the result is a word.
pub(super) fn by_rule(text: &str) -> Option<Today> {
    let letters: Vec<char> = text.chars().collect();
    let mut today = Today { text: Vec::new(), origins: Vec::new(), plain: Vec::new(), contracted: Vec::new(), first: 0 };
    let mut first = None;
    let mut is_sure = false;
    let mut at = 0;
    while at < letters.len() {
        let (said, taken) = match change(&letters, at) {
            Some(change) => {
                first = first.or(Some(at));
                is_sure |= change.is_sure;
                if change.length > 1 {
                    today.contracted.push(at);
                } else if "ひふへ".contains(letters[at]) {
                    today.plain.push(today.text.len());
                }
                (change.said.chars().collect(), change.length)
            }
            None => (vec![letters[at]], 1),
        };
        today.origins.extend(said.iter().map(|_| at));
        today.text.extend(said);
        at += taken;
    }
    first.filter(|_| is_sure).map(|first| Today { first, ..today })
}

/// What an old kana is said as: how many letters of the text it takes, and whether only old kana can be spelled so.
struct Change {
    said: &'static str,
    length: usize,
    is_sure: bool,
}

fn change(text: &[char], at: usize) -> Option<Change> {
    if let Some((_, said)) = contracted(&text[at..]) {
        return Some(Change { said, length: 2, is_sure: true });
    }
    let before = at.checked_sub(1).map(|before| text[before]);
    let is_after_kanji = before.is_some_and(is_kanji);
    let one = |said: &'static str, is_sure: bool| Some(Change { said, length: 1, is_sure });
    match text[at] {
        'ゐ' => one("い", true),
        'ゑ' => one("え", true),
        'ひ' if before.is_some() => one("い", is_after_kanji || before == Some('い')),
        'ふ' if before.is_some() => one("う", is_after_kanji || before == Some('い')),
        'へ' if is_after_kanji => one("え", true),
        _ => None,
    }
}

fn contracted(text: &[char]) -> Option<&'static (&'static str, &'static str)> {
    let pair = text.first_chunk::<2>()?;
    CONTRACTED.iter().find(|(old, _)| old.chars().eq(*pair))
}

/// Whether a word is written in hiragana alone, with old kana in it: いふ, まゐる, てふてふ.
pub(super) fn in_old_kana(surface: &str) -> bool {
    surface.contains(|kana| OLD.contains(kana)) && surface.chars().all(|kana| matches!(kana, 'ぁ'..='ゖ'))
}

/// Whether a word in old kana alone is spelled the modern way by one of `forms` of the same word: how it's said (まゐり is said まいり) and the
/// reading of its dictionary form (いふ is いう, てふてふ ちょうちょう). A form counts only if it differs only where old kana is said another way, so
/// a different word of the same sound, とこ for ところ, or a long vowel marked ー, names nothing wrong.
pub(super) fn is_spelled_today<'f>(surface: &str, forms: impl IntoIterator<Item = &'f str>) -> bool {
    in_old_kana(surface) && forms.into_iter().any(|form| is_same_word(surface, &hiragana(form)))
}

/// How a word in old kana alone is said, with each long mark where it writes an old kana as the vowel that kana is said: きのふ said きのー is
/// きのう. As it's said otherwise when the two differ in length.
pub(super) fn said_as_spelled(surface: &str, said: &str) -> String {
    if said.chars().count() != surface.chars().count() {
        return said.to_string();
    }
    let vowel = |(said, written): (char, char)| match (said, written) {
        ('ー', 'ひ') => 'い',
        ('ー', 'ふ') => 'う',
        ('ー', 'ほ') => 'お',
        _ => said,
    };
    said.chars().zip(surface.chars()).map(vowel).collect()
}

/// Whether `modern` is `surface` with only its old kana changed, to how they're said.
fn is_same_word(surface: &str, modern: &str) -> bool {
    let (old, new): (Vec<char>, Vec<char>) = (surface.chars().collect(), modern.chars().collect());
    let (mut old, mut new) = (old.as_slice(), new.as_slice());
    while let (Some((&written, old_rest)), Some((&said, new_rest))) = (old.split_first(), new.split_first()) {
        let pair = contracted(old).and_then(|(_, said)| new.strip_prefix(said.chars().collect::<Vec<_>>().as_slice()));
        (old, new) = match pair {
            Some(rest) => (&old[2..], rest),
            None if written == said || matches!((written, said), ('ゐ' | 'ひ', 'い') | ('ゑ', 'え') | ('ふ', 'う') | ('ほ', 'お')) => {
                (old_rest, new_rest)
            }
            None => return false,
        };
    }
    old.is_empty() && new.is_empty() && modern != surface
}

/// A word in old kana among kanji or alone, spelled the modern way: ゐ, ゑ, ひ, ふ and ほ written for い, え, い, う and お, as 思ひ出 is 思い出. None when
/// no kana is old by the first reading that lays over one.
pub(super) fn is_old_by(surface: &str, readings: &[&str]) -> bool {
    let is_old = |part: &Ruby| part.reading.is_some() && part.text.chars().count() == 1 && part.text.contains(|kana| OLD.contains(kana));
    surface.contains(|kana| OLD.contains(kana)) && readings.iter().any(|reading| over(surface, reading).iter().any(is_old))
}

/// The same reading over what it's given for, kana among them too: 不本意な現状 read いま.
pub(super) fn laid_over(surface: &str, kana: &str) -> Vec<Ruby> {
    let laid = over(surface, kana);
    let read: String = laid.iter().map(|part| hiragana(part.reading.as_ref().unwrap_or(&part.text))).collect();
    if read == hiragana(kana) { laid } else { vec![Ruby::read(surface, kana)] }
}

#[cfg(test)]
mod tests {
    use super::*;

    /// 君(きみ)が for 君 read きみ and が as written.
    fn laid(surface: &str, kana: &str) -> String {
        over(surface, kana)
            .iter()
            .map(|part| part.text.clone() + &part.reading.as_ref().map_or(String::new(), |kana| format!("({kana})")))
            .collect()
    }

    #[test]
    fn kana_the_reading_lacks_share_one_with_the_kanji_after_them() {
        assert_eq!(laid("君がの名", "きみがな"), "君(きみ)がの名(な)");
    }

    #[test]
    fn of_ways_as_good_the_first_kana_is_read() {
        for (surface, kana, read) in [("へへ", "え", "へ(え)へ"), ("ヶか", "か", "ヶか"), ("あほ", "お", "あほ(お)")] {
            assert_eq!(laid(surface, kana), read);
        }
    }

    #[test]
    fn a_long_vowel_is_as_written_however_it_is_spelled() {
        let spelled = [
            ("母あ", "かー", "母(か)あ"),
            ("君い", "きー", "君(き)い"),
            ("空ー", "くう", "空(く)ー"),
            ("姉い", "ねえ", "姉(ね)い"),
            ("大う", "おお", "大(お)う"),
            ("一あ", "ゖー", "一(ゖー)あ"),
            ("一い", "ゖー", "一(ゖ)い"),
        ];
        for (surface, kana, read) in spelled {
            assert_eq!(laid(surface, kana), read);
        }
    }

    #[test]
    fn a_long_mark_is_the_vowel_its_old_kana_is_said() {
        for (old, said, spelled) in
            [("いひ", "いー", "いい"), ("きのふ", "きのー", "きのう"), ("おほ", "おー", "おお"), ("いふ", "ゆ", "ゆ")]
        {
            assert_eq!(said_as_spelled(old, said), spelled);
        }
    }

    #[test]
    fn a_word_is_old_by_a_kana_said_another_way() {
        assert!(is_old_by("思ひ出", &["おもいで"]));
        // ひ as written, and a reading over more than it.
        for (surface, kana) in [("思ひ", "おもひ"), ("思ひ出", "しゅつ"), ("思い", "おもい")] {
            assert!(!is_old_by(surface, &[kana]), "{surface}");
        }
    }

    #[test]
    fn a_word_too_long_to_lay_stays_as_written() {
        let word = |letters: usize| "漢".repeat(letters);
        assert_eq!(laid(&word(MAX_LETTERS), "か"), word(MAX_LETTERS) + "(か)");
        assert_eq!(laid(&word(MAX_LETTERS + 1), "か"), word(MAX_LETTERS + 1));
    }

    #[test]
    fn old_kana_are_the_same_word_spelled_today() {
        for (old, today) in
            [("けふ", "きょう"), ("いふ", "いう"), ("まゐる", "まいる"), ("こゑ", "こえ"), ("かほ", "かお"), ("おひ", "おい")]
        {
            assert!(is_spelled_today(old, [today]), "{old}");
        }
        // The same letters, another word, and one that's longer or shorter.
        for (old, today) in [("いふ", "いふ"), ("いふ", "あう"), ("いふ", "いうう"), ("いふ", "い"), ("けふ", "きょ"), ("いう", "いう")]
        {
            assert!(!is_spelled_today(old, [today]), "{old} {today}");
        }
    }
}
