//! Names of one song in two scripts: kanji China and Japan write apart, and Japanese as it's typed in Latin letters.

use super::Guide;
use super::judge::Judge;
use super::rows::Row;
use super::same::{SHOWN_MS, is_in_another_script, within};
use crate::kana::is_kana;
use crate::names::{as_china_writes, bare_title, same};
use crate::notes::word_list;
use crate::text::{is_blank, is_letter, length, narrow, normalize, trim};
use std::cell::{OnceCell, RefCell};
use std::collections::{BTreeSet, HashMap};
use std::sync::LazyLock;

/// The fewest letters of a word a reading shares with a title to say something: not "no", "wa" or "ga".
const READ_WORD: usize = 3;
/// Titles of a word may be read otherwise.
const MIN_ROMAJI_WORDS: usize = 2;
/// The most letters a row's name is read again, cut by cut from its start, to find a word in it. A long one, as the same kanji
/// 500 times, took seconds.
const MOST_CUT_LETTERS: usize = 2_000;

const MORAE: &str = "a i u e o fu wa wo ya yu yo tsu ka ki ku ke ko kya kyu kyo ga gi gu ge go gya gyu gyo sa su se so sha shi shu sho \
                     za zu ze zo ja ji ju jo ta te to cha chi chu cho da de do na ni nu ne no nya nyu nyo ha hi he ho hya hyu hyo \
                     ba bi bu be bo bya byu byo pa pi pu pe po pya pyu pyo ma mi mu me mo mya myu myo ra ri ru re ro rya ryu ryo";
const JAPANESE_ONLY: [&str; 22] = [
    "tsu", "kya", "kyu", "kyo", "gya", "gyu", "gyo", "nya", "nyu", "nyo", "hya", "hyu", "hyo", "bya", "byu", "byo", "pya", "pyu", "pyo",
    "rya", "ryu", "ryo",
];
const PARTICLES: [&str; 9] = ["wa", "ga", "wo", "kara", "dake", "kimi", "boku", "watashi", "anata"];

const ALIAS_BRACKETS: &str = "()（）[]［］{}｛｝【】〔〕「」『』〈〉《》〘〙〚〛";
const NEUTRAL_ALIASES: [&str; 5] = ["original", "remaster", "remastered", "mono", "stereo"];

/// Kanji China and Japan simplified apart, China's form, and an old form as China simplifies it, each with Japan's: 樱, as
/// China simplifies 櫻, is 桜, 气 is 気 and 龙 竜. Only these say a kanji is another's form: two said alike, as 季 and 記, or 注
/// and 駐, are other kanji.
static JAPANS_FORMS: LazyLock<HashMap<char, char>> = LazyLock::new(|| {
    let (old, chinas) = include_str!("../../data/japans-kanji.txt").split_once('\n').unwrap_or_default();
    let pairs = |table: &str| {
        let letters: Vec<char> = trim(table).chars().collect();
        letters.as_chunks().0.iter().map(|&[old, new]| (old, new)).collect::<Vec<(char, char)>>()
    };
    let simplified = |letter: char| as_china_writes(&letter.to_string()).chars().next().unwrap_or(letter);
    let old = pairs(old).into_iter().map(|(old, new)| (simplified(old), new));
    old.chain(pairs(chinas)).collect()
});

fn is_han(letter: char) -> bool {
    matches!(letter, '一'..='鿿' | '㐀'..='䶿' | '々')
}

fn is_katakana(letter: char) -> bool {
    matches!(letter, '\u{30a0}'..='\u{30ff}')
}

pub(super) fn has_latin(text: &str) -> bool {
    text.contains(|letter: char| letter.is_ascii_alphabetic())
}

/// The kanji of a name, simplified, each as Japan writes it where Japan's form is another.
fn kanji_of(name: &str) -> BTreeSet<char> {
    let kanji = as_china_writes(name);
    kanji.chars().filter(|&letter| is_han(letter)).map(|letter| JAPANS_FORMS.get(&letter).copied().unwrap_or(letter)).collect()
}

/// Romanized Japanese with each long vowel written short: "toukyou" as "tokyo", "tawaa" as "tawa".
fn short_vowels(read: &str) -> String {
    let mut short = String::with_capacity(read.len());
    let read = read.replace("ou", "o");
    let mut letters = read.chars().peekable();
    while let Some(letter) = letters.next() {
        short.push(letter);
        if "aiueo".contains(letter) {
            letters.next_if_eq(&letter);
        }
    }
    short
}

/// Whether a word is some of a reading's words whole, one after another: "yozorano" in "yozora no", not "nomi" in "yoru no
/// michi".
fn joins(word: &str, read: &[String]) -> bool {
    (0..read.len()).any(|from| {
        let mut rest = word;
        for part in &read[from..] {
            let Some(after) = rest.strip_prefix(part.as_str()) else { break };
            rest = after;
        }
        rest.is_empty()
    })
}

/// The same, or once each is written with its long vowels short.
fn spells(word: &str, read: &[String]) -> bool {
    joins(word, read) || joins(&short_vowels(word), &read.iter().map(|part| short_vowels(part)).collect::<Vec<_>>())
}

/// Whether a word of a reading is some of a title's words whole, one after another, as typed or with their long vowels short,
/// and one of them a word a reading can say something by: なつのひ's "natsuno" is "Natsu no" of "Natsu no Hi", but 縄's "nawa"
/// is only "Na wa" of "Kimi no Na wa", no more the title than "no" is.
fn runs_together(part: &str, title: &[String]) -> bool {
    let short = short_vowels(part);
    (0..title.len()).any(|from| {
        let (mut typed, mut shortened, mut has_word) = (String::new(), String::new(), false);
        title[from..].iter().any(|next| {
            if shortened.len() > part.len() {
                return false;
            }
            typed += next;
            shortened += &short_vowels(next);
            has_word |= next.len() >= READ_WORD;
            has_word && (typed == part || shortened == short)
        })
    })
}

/// Whether a name may be cut between two letters: where two kanji or two katakana meet, 夏 and 祭りの夜, ナツ and マツリ. Kana
/// written in hiragana isn't cut, as はなし for "hana" or ため for "ame", nor where kana meets kanji, as のみち after 夜.
fn is_one_run(one: char, next: char) -> bool {
    is_han(one) && is_han(next) || is_katakana(one) && is_katakana(next)
}

/// Whether a name, cut in two where two kanji or two katakana meet, reads as a word on either side. Each cut reads the whole
/// name again, so only the first cuts that [`MOST_CUT_LETTERS`] pay for are read.
fn reads_in_cuts(word: &str, name: &str, reading: &dyn Fn(&str) -> String) -> bool {
    let letters = name.char_indices().zip(name.chars().skip(1));
    let cuts = letters.filter(|((_, one), next)| is_one_run(*one, *next)).map(|((at, one), _)| at + one.len_utf8());
    cuts.take(MOST_CUT_LETTERS / length(name).max(1))
        .any(|cut| [&name[..cut], &name[cut..]].into_iter().any(|half| spells(word, &word_list(&reading(half)))))
}

/// Whether a name reads as a word of a title. A possible match can join whole words ("yozora no" for "yozorano") or shorten
/// vowels ("toukyou" for "Tokyo"). The dictionary sometimes joins words, so the parts on either side of a break between two
/// kanji or two katakana are read too. This keeps "ame" inside "kamera" and "nomi" across "yoru no michi" from counting as
/// whole words. Hiragana isn't cut, so a word the dictionary reads that is the title's words run together, なつのひ's
/// "natsuno" for "Natsu no Hi", reads like it too.
fn reads_like(name: &str, words: &BTreeSet<String>, titles: &[Vec<String>], reading: &dyn Fn(&str) -> String) -> bool {
    let read = word_list(&reading(name));
    let joined = read.concat();
    let short = short_vowels(&joined);
    words.iter().any(|word| {
        spells(word, &read) || (joined.contains(word.as_str()) || short.contains(&short_vowels(word))) && reads_in_cuts(word, name, reading)
    }) || read.iter().any(|part| part.len() >= READ_WORD && titles.iter().any(|title| runs_together(part, title)))
}

fn long_words<'w>(titles: impl IntoIterator<Item = &'w Vec<String>>) -> BTreeSet<String> {
    titles.into_iter().flatten().filter(|word| word.len() >= READ_WORD).cloned().collect()
}

/// Whether a title can only be Japanese in Latin letters: a sound only Japanese writes so, or two of its small words.
fn is_romaji(words: &[String]) -> bool {
    let is_japanese = |word: &String| JAPANESE_ONLY.iter().any(|mora| word.contains(mora));
    words.len() >= MIN_ROMAJI_WORDS
        && words.iter().any(|word| word.len() >= READ_WORD)
        && words.iter().all(|word| is_hepburn(word))
        && (words.iter().any(is_japanese) || words.iter().filter(|word| PARTICLES.contains(&word.as_str())).count() >= MIN_ROMAJI_WORDS)
}

fn is_hepburn(word: &str) -> bool {
    let mut rest = word;
    while let Some(first) = rest.chars().next() {
        let mora = [3, 2, 1].into_iter().find(|&length| rest.get(..length).is_some_and(|part| MORAE.split(' ').any(|mora| mora == part)));
        let Some(taken) = mora.or_else(|| is_coda(first, &rest[first.len_utf8()..]).then_some(1)) else { return false };
        rest = &rest[taken..];
    }
    true
}

/// Whether a word goes on with the end of a syllable: n, m before a lip's sound, or a doubled consonant.
fn is_coda(letter: char, after: &str) -> bool {
    let next = after.chars().next();
    match letter {
        'n' => next.is_none_or(|next| !"aiueoy".contains(next)),
        'm' => next.is_some_and(|next| "bpm".contains(next)),
        't' if after.starts_with("ch") => true,
        _ => "kstpgdb".contains(letter) && next == Some(letter),
    }
}

/// A guest or a TV anime theme credit can follow the written-out Latin name.
fn without_latin_credit(title: &str) -> &str {
    let Some(open) = title.rfind('(').filter(|&open| title[..open].ends_with(is_blank)) else { return title };
    let Some(credit) = title[open + 1..].strip_suffix(')').filter(|credit| !credit.contains(')')) else { return title };
    let is_guest = credit.strip_prefix("with ").is_some_and(|guest| !guest.chars().all(is_blank));
    let is_theme = credit.starts_with("tv anime \"") && credit.ends_with("\" opening theme");
    if is_guest || is_theme { &title[..open] } else { title }
}

pub(super) fn alias_text(text: &str) -> String {
    trim(&narrow(text)).to_string()
}

/// A name with its other in brackets after it: "愛 (Love)".
pub(super) fn parenthesized_alias(name: &str) -> Option<(String, String)> {
    let in_brackets = |text: &str| -> Option<(String, String)> {
        let open = text.find(['(', '（'])?;
        let (bracket, close) = if text[open..].starts_with('(') { ('(', ')') } else { ('（', '）') };
        let inside = text[open + bracket.len_utf8()..].strip_suffix(close)?;
        Some((trim(&text[..open]).to_string(), inside.to_string()))
    };
    let has_brackets = |text: &str| alias_text(text).contains(|letter| ALIAS_BRACKETS.contains(letter));
    let (native, inside) = in_brackets(trim(name))?;
    if trim(name).starts_with(['(', '（']) || has_brackets(&native) {
        return None;
    }
    let alias = trim(&inside);
    let plain = if alias.contains(['(', '（']) {
        let (plain, note) = in_brackets(alias)?;
        NEUTRAL_ALIASES.contains(&alias_text(&note).to_lowercase().as_str()).then_some(plain)?
    } else {
        alias.to_string()
    };
    (!plain.is_empty() && !has_brackets(&plain)).then_some((native, plain))
}

/// The same Latin name twice, once with the other script and once with its reading.
pub(super) fn repeats_the_title(row: &str, title: &str, guide: &dyn Guide) -> bool {
    let parts: Vec<&str> = row.split(" - ").collect();
    let [native, reading] = parts.as_slice() else { return false };
    let Some((native, reading)) = parenthesized_alias(native).zip(parenthesized_alias(reading)) else { return false };
    same(&native.0, title)
        && same(&reading.0, title)
        && is_in_another_script(&native.1)
        && has_latin(&reading.1)
        && same(&guide.japanese(&native.1), &reading.1)
}

/// A row's names in another script, as a whole and each half: "소녀의 기도" of "A girl's prayer (소녀의 기도)".
pub(super) fn names_in_another_script(row: &Row) -> BTreeSet<String> {
    let halves = parenthesized_alias(&row.name).map(|(native, alias)| [native, alias]);
    let names = row.titles().iter().cloned().chain(halves.into_iter().flatten());
    names.filter(|name| is_in_another_script(name)).map(|name| normalize(&name)).collect()
}

/// Rows known only by their artist and length that share a name in another script are takes of one song, as "소녀의 기도" and
/// "A girl's prayer (소녀의 기도)" are. A row shows its length to the second, so a take within a second of the link is its
/// recording, and the first, further off, another one: not the first for coming first.
pub(super) fn take_as_long<'r>(first: &Row, rows: &[&'r Row], length: Option<u64>) -> Option<&'r Row> {
    let wanted = length.filter(|&wanted| !within(first.length, wanted, SHOWN_MS))?;
    let names = names_in_another_script(first);
    rows.iter().find(|row| within(row.length, wanted, SHOWN_MS) && !names_in_another_script(row).is_disjoint(&names)).copied()
}

/// What the results say of a row known only by its artist and length: it's another song when they also carry the song by a
/// name the row doesn't share, a store's name in kanji or, where only a Latin name is known, its reading. A row a store that
/// failed could have named may have the name that store has, so it's neither ruled out nor left out.
struct NamedOtherwise<'a> {
    judge: Judge<'a>,
    rows: &'a [Row],
    videos: &'a [&'a Row],
    kanji: Vec<BTreeSet<char>>,
    /// With only Latin names known, their words a reading can say something by. A name in another script may not be read as the
    /// row is.
    words: BTreeSet<String>,
    /// Each of the song's names word by word, all of them, "no" too: a reading's word may be some of them run together.
    titles: Vec<Vec<String>>,
    readings: RefCell<HashMap<String, String>>,
    is_named_beside: OnceCell<bool>,
    is_read_beside: OnceCell<bool>,
}

impl NamedOtherwise<'_> {
    fn rules_out(&self, row: &Row) -> bool {
        !self.judge.names.could_be_named(&row.name) && (self.has_other_kanji(row) || self.reads_otherwise(row))
    }

    /// Whether the row shares a kanji with one of the song's names, or reads as one does, or may.
    fn shares(&self, row: &Row) -> bool {
        self.judge.names.could_be_named(&row.name)
            || row.titles().iter().any(|part| self.shares_kanji(&kanji_of(part)))
            || !self.words.is_empty() && self.reads_like(row)
    }

    fn shares_kanji(&self, part: &BTreeSet<char>) -> bool {
        self.kanji.iter().any(|name| !name.is_disjoint(part))
    }

    /// Each of the row's names in kanji none of which a store's kanji name has, beside a row or video by the artist with one of
    /// the song's names: 共同渡過 isn't 今生今世, beside the artist's video 今生今世. A part in kana or Latin letters may be a
    /// reading, so it decides nothing.
    fn has_other_kanji(&self, row: &Row) -> bool {
        let named_beside = || {
            self.rows.iter().any(|other| self.judge.names_the_title(other) && self.judge.is_by_the_artist(other))
                || self.videos.iter().any(|video| self.judge.is_the_songs_video(video, false))
        };
        !self.kanji.is_empty()
            && row.titles().iter().map(|part| kanji_of(part)).all(|part| !part.is_empty() && !self.shares_kanji(&part))
            && *self.is_named_beside.get_or_init(named_beside)
    }

    /// A row in kana that reads as none of the song's words, beside one that reads with one: ジェラス beside 夜空のイヤリング.
    fn reads_otherwise(&self, row: &Row) -> bool {
        !self.words.is_empty()
            && row.name.contains(is_kana)
            && *self.is_read_beside.get_or_init(|| self.rows.iter().any(|other| self.is_read_with_a_word(other)))
            && !self.reads_like(row)
    }

    /// Whether a row in kana by the artist, as long, has a word of the song's name in its reading as it's typed: "Kyo" isn't
    /// read in "kyou". Its own Latin letters are no reading of it: its "Live" may be a guest's.
    fn is_read_with_a_word(&self, row: &Row) -> bool {
        let own = word_list(&row.name);
        row.name.contains(is_kana)
            && self.judge.is_by_the_artist(row)
            && row.length.is_some()
            && self.judge.is_as_long(row)
            && word_list(&self.reading(&row.name)).iter().any(|word| !own.contains(word) && self.words.contains(word))
    }

    fn reads_like(&self, row: &Row) -> bool {
        reads_like(&row.name, &self.words, &self.titles, &|name| self.reading(name))
    }

    fn reading(&self, name: &str) -> String {
        self.readings.borrow_mut().entry(name.to_string()).or_insert_with(|| self.judge.asked.guide.japanese(name)).clone()
    }
}

impl Judge<'_> {
    /// Rows known only by their artist and length, less any the results name otherwise. Once one is, the song goes by a name
    /// such a row doesn't have, so the rest open only by a name they share with it: 花火 isn't "Yozora no Earring" for coming
    /// after ジェラス.
    pub(super) fn without_named_otherwise<'r>(&self, candidates: Vec<&'r Row>, rows: &[Row], videos: &[&Row]) -> Vec<&'r Row> {
        let titles = &self.names.titles;
        let title_words: Vec<Vec<String>> = titles.iter().map(|title| word_list(title)).collect();
        let is_latin = !titles.iter().any(|title| is_in_another_script(title));
        let named = NamedOtherwise {
            judge: *self,
            rows,
            videos,
            kanji: self.kanji_names(|title| title.to_string()),
            words: if is_latin { long_words(&title_words) } else { BTreeSet::new() },
            titles: title_words,
            readings: RefCell::default(),
            is_named_beside: OnceCell::new(),
            is_read_beside: OnceCell::new(),
        };
        if !candidates.iter().any(|row| named.rules_out(row)) {
            return candidates;
        }
        candidates.into_iter().filter(|row| named.shares(row)).collect()
    }

    fn kanji_names(&self, read: impl Fn(&str) -> String) -> Vec<BTreeSet<char>> {
        self.names.titles.iter().map(|title| kanji_of(&read(title))).filter(|kanji| !kanji.is_empty()).collect()
    }

    pub(super) fn is_ruled_out_in_another_script(&self, row: &Row, rows: &[Row]) -> bool {
        self.has_foreign_kanji_beside_a_named_row(row, rows) || self.shares_no_kanji_with_a_store(row) || self.is_unrelated_kana(row)
    }

    /// When another row by the artist already carries one of the song's known titles, such as a live take "偽の歌 (ライブ)", a
    /// row whose kanji are not all in a known store title, such as "別の歌", is another song, not a variant spelling.
    fn has_foreign_kanji_beside_a_named_row(&self, row: &Row, rows: &[Row]) -> bool {
        if self.names.could_be_named(&row.name)
            || self.names_the_title(row)
            || !rows.iter().any(|other| self.is_by_the_artist(other) && self.names_the_title(other))
        {
            return false;
        }
        let kanji = self.kanji_names(str::to_string);
        let is_before_a_subtitle = |part: &String| {
            let name = part.split(['～', '〜', '~']).next().unwrap_or(part);
            self.names.titles.iter().any(|title| same(title, name))
        };
        !kanji.is_empty()
            && !row.titles().iter().any(is_before_a_subtitle)
            && !row.titles().iter().map(|part| kanji_of(part)).any(|part| kanji.iter().any(|name| name.is_superset(&part)))
    }

    /// A row whose names without tags all carry kanji and share none with any known store kanji title is another song, such as
    /// "飴" for "雨". Kana spellings, bilingual rows with a part in no kanji, shared kanji and failed regional lookups stay.
    fn shares_no_kanji_with_a_store(&self, row: &Row) -> bool {
        if self.names.could_be_named(&row.name) {
            return false;
        }
        let kanji = self.kanji_names(bare_title);
        !kanji.is_empty()
            && row
                .titles()
                .iter()
                .map(|part| kanji_of(&bare_title(part)))
                .all(|part| !part.is_empty() && kanji.iter().all(|name| name.is_disjoint(&part)))
    }

    /// When every known title is Latin and one can only be Japanese in Latin letters, a row all in kana whose reading shares no
    /// word with it is another song, such as "さよなら" for "Kimini Mune Kyun".
    fn is_unrelated_kana(&self, row: &Row) -> bool {
        if self.names.could_be_named(&row.name) || self.names.titles.iter().any(|title| is_in_another_script(title)) {
            return false;
        }
        let bare = bare_title(&row.name);
        if !bare.contains(is_kana) || bare.contains(|letter| is_letter(letter) && !is_kana(letter)) {
            return false;
        }
        let titles: Vec<Vec<String>> =
            self.names.titles.iter().map(|title| word_list(&bare_title(title))).filter(|words| is_romaji(words)).collect();
        !titles.is_empty() && !reads_like(&bare, &long_words(&titles), &titles, &|name| self.asked.guide.japanese(name))
    }

    /// Whether a Latin title is another spelling of the same whole title, including a title the Japanese store names.
    pub(super) fn is_another_latin_spelling(&self, title: &str) -> bool {
        let latin = title.to_lowercase();
        let written_out = latin.replace('ø', "oe").replace('ō', "ou").replace('ū', "uu").replace('ü', "ue");
        let spellings = [latin.replace('ø', "o"), written_out];
        // A row named only by its credit leaves a blank spelling, which is no title: it would match a blank one.
        let spellings: Vec<&str> = spellings
            .iter()
            .filter(|spelling| **spelling != latin)
            .flat_map(|spelling| [spelling.as_str(), without_latin_credit(spelling)])
            .filter(|spelling| !spelling.chars().all(is_blank))
            .collect();
        let is_known = |known: &str| spellings.iter().any(|spelling| same(known, spelling));
        self.names.titles.iter().any(|title| is_known(title))
            || latin.contains(['ō', 'ū']) && self.names.romanized(self.asked.guide).is_some_and(is_known)
    }

    /// Whether a store has the other name of a row's "愛 (Love)", or the row is on an album of the title.
    pub(super) fn is_in_the_catalog(&self, row: &Row) -> bool {
        self.asked_alias(row).is_some_and(|native| {
            self.names.titles.iter().any(|title| same(title, &native))
                || self.names.is_on_apple && same(row.album(), &self.names.requested_title)
        })
    }

    /// The name in another script before the asked title in brackets.
    fn asked_alias(&self, row: &Row) -> Option<String> {
        let (native, alias) = parenthesized_alias(&row.name)?;
        (is_in_another_script(&native) && same(&self.names.requested_title, &alias)).then_some(native)
    }

    pub(super) fn has_an_unproved_alias(&self, row: &Row) -> bool {
        self.asked_alias(row).is_some() && !self.is_in_the_catalog(row)
    }

    /// Whether a title in Japanese reads as one of the song's Latin names.
    pub(super) fn reads_as_the_title(&self, title: &str) -> bool {
        let mut latin = self.names.titles.iter().filter(|title| has_latin(title)).peekable();
        if !title.contains(is_kana) || latin.peek().is_none() {
            return false;
        }
        let reading = self.asked.guide.japanese(title);
        latin.any(|title| same(title, &reading))
    }
}

#[cfg(test)]
mod tests {
    use super::super::judge::{Asked, Names};
    use super::super::rows::tests::row;
    use super::super::tests::NoOne;
    use super::*;
    use crate::Song;

    fn words(text: &str) -> Vec<String> {
        word_list(text)
    }

    #[test]
    fn a_reading_joins_whole_words() {
        for (word, read, is_it) in [
            ("yozorano", "yozora no", true),
            ("yozora", "yozora no", true),
            ("nomi", "yoru no michi", false),
            ("tokyo", "toukyou tawaa", true),
            ("yozorano", "yozora", false),
        ] {
            assert_eq!(spells(word, &words(read)), is_it, "{word}");
        }
        for (part, title, is_it) in [
            ("natsuno", "Natsu no Hi", true),
            ("nawa", "Kimi no Na wa", false),
            ("toukyou", "Tokyo Tower", true),
            ("natsunohinoo", "Natsu no Hi", false),
        ] {
            assert_eq!(runs_together(part, &words(title)), is_it, "{part}");
        }
    }

    #[test]
    fn a_title_is_japanese_by_its_sounds_or_two_small_words() {
        for (title, is_it) in [
            ("kimi no na wa", true),
            ("tsuki hime", true),
            ("tsuki", false),
            ("no wa", false),
            ("kimi no kasa", false),
            ("tsuki light", false),
        ] {
            assert_eq!(is_romaji(&words(title)), is_it, "{title}");
        }
    }

    #[test]
    fn only_a_guest_or_a_theme_comes_off_a_latin_name() {
        for (title, name) in [
            ("song (with guest)", "song "),
            ("song (tv anime \"film\" opening theme)", "song "),
            ("song (tv anime \"film\" ending theme)", "song (tv anime \"film\" ending theme)"),
            ("song (the \"film\" opening theme)", "song (the \"film\" opening theme)"),
            ("song (with )", "song (with )"),
            ("song(with guest)", "song(with guest)"),
            ("song (with guest) (live)", "song (with guest) (live)"),
            ("song (with guest) live", "song (with guest) live"),
        ] {
            assert_eq!(without_latin_credit(title), name);
        }
    }

    #[test]
    fn a_name_in_brackets_is_the_names_other() {
        let alias = |name| parenthesized_alias(name).map(|(native, alias)| format!("{native}/{alias}"));
        assert_eq!(alias("愛 (Love)").as_deref(), Some("愛/Love"));
        assert_eq!(alias("愛（Love (Instrumental)）"), None);
        assert_eq!(alias("愛 ()"), None);
        assert_eq!(alias("愛 ([Love])"), None);
        assert_eq!(alias("(Love)"), None);
        assert_eq!(alias("[愛] (Love)"), None);
    }

    #[test]
    fn a_row_can_repeat_the_title_with_the_other_script_and_its_reading() {
        let repeats = |row| repeats_the_title(row, "Love", &NoOne);
        assert!(repeats("Love (あい) - Love (Ai)"));
        for row in [
            "Love (あい) - Other (Ai)",
            "Other (あい) - Love (Ai)",
            "Love (あい) - Love (Koi)",
            "Love (Ai) - Love (Ai)",
            "Love (あい)",
            "Love (あい) - Love (愛)",
        ] {
            assert!(!repeats(row), "{row}");
        }
    }

    #[test]
    fn a_subtitle_after_a_known_name_makes_no_other_song() {
        let song = Song::new("Love Song", "Band");
        let titles = vec!["Love Song".to_string(), "愛の歌".to_string()];
        let names = Names { titles, artists: vec!["Band".to_string()], ..Names::default() }.read();
        let judge = Judge { asked: &Asked::of(&song, &NoOne), names: &names };
        let is_foreign = |name: &str| {
            judge.has_foreign_kanji_beside_a_named_row(&row(name, "Band • Album", None), &[row("愛の歌", "Band • Album", None)])
        };
        assert!(!is_foreign("愛の歌～夏～") && !is_foreign("愛の歌〜夏〜") && !is_foreign("愛の歌 ~夏~"));
        assert!(is_foreign("夏の歌～愛の歌～") && is_foreign("夏"));
    }

    #[test]
    fn a_title_in_brackets_needs_a_store_to_say_the_name_before_it() {
        let song = Song::new("Love", "Band");
        let asked = Asked::of(&song, &NoOne);
        let of = |titles: &[&str], is_on_apple| Names {
            titles: titles.iter().map(|title| (*title).to_string()).collect(),
            requested_title: "Love".to_string(),
            is_on_apple,
            ..Names::default()
        };
        let is_proved = |names: &Names, row: &Row| {
            let judge = Judge { asked: &asked, names };
            assert_eq!(judge.has_an_unproved_alias(row), !judge.is_in_the_catalog(row));
            judge.is_in_the_catalog(row)
        };
        let on = |album: &str| row("愛 (Love)", &format!("Band • {album}"), None);
        assert!(is_proved(&of(&["Love", "愛"], false), &on("Album")));
        assert!(is_proved(&of(&["Love"], true), &on("Love")));
        assert!(!is_proved(&of(&["Love"], true), &on("Album")));
        assert!(!is_proved(&of(&["Love"], false), &on("Love")));
        let names = of(&["Love"], true);
        assert!(!Judge { asked: &asked, names: &names }.has_an_unproved_alias(&row("愛 (Other)", "Band • Love", None)));
    }
}
