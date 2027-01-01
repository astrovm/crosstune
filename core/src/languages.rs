//! Which language a song's words are in, as the device tells it, and which one they're translated into.

use crate::text::is_letter;
use crate::web_access::{Shared, Waiting};

/// The languages lyrics are translated into, by where they're spoken where that changes the words, e.g. Argentina's Spanish,
/// with vos. The first of each is its own default.
pub const TRANSLATED_INTO: [&str; 21] = [
    "en-US", "en-GB", "es-AR", "es-ES", "es-MX", "pt-BR", "pt-PT", "de", "fr-FR", "fr-CA", "it", "nl", "pl", "ru", "tr", "id", "hi", "ja",
    "ko", "zh-CN", "zh-TW",
];
/// The languages whose songs can be left untranslated, Chinese as written in each way.
pub const SUNG_IN: [&str; 16] = ["en", "es", "pt", "de", "fr", "it", "nl", "pl", "ru", "tr", "id", "hi", "ja", "ko", "zh-CN", "zh-TW"];

const CHINESE: &str = "zh";
const SIMPLIFIED: &str = "zh-CN";
const TRADITIONAL: &str = "zh-TW";
/// Whole tags from before a language was one part of them, by the language each says.
const OLD_TAGS: [(&str, &str); 23] = [
    ("art-lojban", "jbo"),
    ("cel-gaulish", "xtg"),
    ("i-ami", "ami"),
    ("i-bnn", "bnn"),
    ("i-default", "en"),
    ("i-hak", "hak"),
    ("i-klingon", "tlh"),
    ("i-lux", "lb"),
    ("i-mingo", "see"),
    ("i-navajo", "nv"),
    ("i-pwn", "pwn"),
    ("i-tao", "tao"),
    ("i-tay", "tay"),
    ("i-tsu", "tsu"),
    ("no-bok", "nb"),
    ("no-nyn", "nn"),
    ("sgn-be-fr", "sfb"),
    ("sgn-be-nl", "vgt"),
    ("sgn-ch-de", "sgg"),
    ("zh-guoyu", "cmn"),
    ("zh-hakka", "hak"),
    ("zh-min", "nan"),
    ("zh-xiang", "hsn"),
];
/// The code whoever translates songs, or hears them, all take: Indonesian's, Hebrew's and Yiddish's own where a system still says
/// their old ones, and Norwegian's, whichever way it's written. An unknown language has none.
const WRITTEN_AS: [(&str, &str); 5] = [("in", "id"), ("iw", "he"), ("ji", "yi"), ("nb", "no"), ("und", "")];
/// Common characters written one way in simplified Chinese and another in traditional, each beside its other.
const ONLY_SIMPLIFIED: &str = "们这说时国来对会过还发么问为门开关见长东车书学买卖听话语网电写飞爱经现让应头员边气马鸟龙梦泪恋";
const ONLY_TRADITIONAL: &str = "們這說時國來對會過還發麼問為門開關見長東車書學買賣聽話語網電寫飛愛經現讓應頭員邊氣馬鳥龍夢淚戀";

/// Only a sure answer counts, so a song mixing languages isn't taken for one of them.
const SURE: f32 = 0.8;
/// Enough of the words to tell their language, and no more for the device to read through.
const MOST_READ: usize = 1_000;

/// What a device tells of a text's language.
#[derive(Clone, Debug, PartialEq)]
pub struct Told {
    /// The likeliest language, by its tag: "es", "zh-Hant".
    pub tag: String,
    /// How sure it is, from 0 to 1.
    pub confidence: f32,
}

/// Whoever tells which language a text is in, on the device itself, so nothing is sent.
pub trait Linguist: Shared {
    /// None when it can't be told.
    fn language_of<'a>(&'a self, text: &'a str) -> Waiting<'a, Option<Told>>;
}

/// A language tag's parts: "zh-Hant-HK".
struct Tag {
    language: String,
    script: Option<String>,
    region: Option<String>,
}

impl Tag {
    fn read(tag: &str) -> Self {
        let tag = OLD_TAGS.iter().find(|(old, _)| old.eq_ignore_ascii_case(tag)).map_or(tag, |(_, language)| language);
        // What follows a single letter isn't where the language is spoken: "fr-u-ca-gregory" asks for a calendar.
        let mut parts = tag.split(['-', '_']).take_while(|part| part.len() > 1).peekable();
        let is = |part: &str, letters: usize| part.len() == letters && part.bytes().all(|letter| letter.is_ascii_alphabetic());
        let mut said = parts.next().unwrap_or_default();
        // One of a family can be said after it: "zh-yue" is "yue", and "zh-yue-Hant-HK" is too.
        while let Some(own) = parts.next_if(|part| is(part, 3)) {
            said = own;
        }
        let said = said.to_ascii_lowercase();
        let language = WRITTEN_AS.iter().find(|(old, _)| *old == said).map_or(said, |(_, now)| (*now).to_string());
        let script = parts.next_if(|part| is(part, 4)).map(str::to_ascii_lowercase);
        let region = parts.next_if(|part| is(part, 2)).map(str::to_ascii_uppercase);
        Self { language, script, region }
    }

    /// Which Chinese it says: traditional is written in Taiwan, Hong Kong and Macao, unless its script says otherwise.
    fn chinese(&self) -> Option<&'static str> {
        match (self.script.as_deref(), self.region.as_deref()) {
            (Some("hans"), _) => Some(SIMPLIFIED),
            (Some("hant"), _) | (_, Some("TW" | "HK" | "MO")) => Some(TRADITIONAL),
            (_, Some("CN" | "SG")) => Some(SIMPLIFIED),
            _ => None,
        }
    }
}

/// The language lyrics are translated into for a reader's own, by its tag: where it's spoken there when that's one of
/// [`TRANSLATED_INTO`], as "es-ES", else the language's first, as "es-AR" for "es-CL".
#[must_use]
pub fn target_for(reader: &str) -> String {
    let tag = Tag::read(reader);
    if tag.language == CHINESE {
        return tag.chinese().unwrap_or(SIMPLIFIED).to_string();
    }
    let known = |wanted: &str| TRANSLATED_INTO.iter().find(|tag| **tag == wanted);
    let regional = tag.region.and_then(|region| known(&format!("{}-{region}", tag.language)));
    let first = || TRANSLATED_INTO.iter().find(|known| language_in(known) == tag.language);
    regional.or_else(first).map_or(tag.language.clone(), |tag| (*tag).to_string())
}

fn language_in(tag: &str) -> &str {
    tag.split_once('-').map_or(tag, |(language, _)| language)
}

/// A language lyrics are translated into as a song is told to be in: "es" for "es-AR", but Chinese by how it's written.
#[must_use]
pub fn as_sung(target: &str) -> &str {
    if SUNG_IN.contains(&target) { target } else { language_in(target) }
}

/// Whether a line has words to translate.
pub(crate) fn has_words(line: &str) -> bool {
    line.chars().any(is_letter)
}

/// The words the device is asked the language of.
fn words_to_read<'a>(lines: impl IntoIterator<Item = &'a str>) -> String {
    let mut words = String::new();
    let mut read = 0;
    for line in lines.into_iter().filter(|line| has_words(line)) {
        let start = if words.is_empty() { "" } else { "\n" };
        for letter in start.chars().chain(line.chars()) {
            read += letter.len_utf16();
            if read > MOST_READ {
                return words;
            }
            words.push(letter);
        }
    }
    words
}

/// Which Chinese a text is written in, by the characters the two write apart: none with none of them, and simplified with as
/// many of each.
fn chinese_of(text: &str) -> Option<&'static str> {
    let count = |only: &str| text.chars().filter(|letter| only.contains(*letter)).count();
    match (count(ONLY_TRADITIONAL), count(ONLY_SIMPLIFIED)) {
        (0, 0) => None,
        (traditional, simplified) if traditional > simplified => Some(TRADITIONAL),
        _ => Some(SIMPLIFIED),
    }
}

/// What Chinese that its characters don't tell is taken for by whoever reads in `target`: their own when that's Chinese, as it
/// reads the same to them and needs sending nowhere, and simplified for anyone else.
fn untold_chinese(target: &str) -> &'static str {
    if target == TRADITIONAL { TRADITIONAL } else { SIMPLIFIED }
}

/// The language of a text as [`SUNG_IN`] has it, or none when the device isn't sure. Chinese is told by how it's written, and
/// is `untold` where neither the device nor its characters say.
fn sung_in(told: &Told, text: &str, untold: &str) -> Option<String> {
    let tag = Tag::read(&told.tag);
    let is_known = told.confidence >= SURE && !tag.language.is_empty();
    is_known.then(|| {
        if tag.language == CHINESE { tag.chinese().or_else(|| chinese_of(text)).unwrap_or(untold).to_string() } else { tag.language }
    })
}

/// The language a song's words are in, as [`SUNG_IN`] has it, for someone who reads them in `target`. None when it can't be
/// told, as for a song mixing languages, or one with too few words.
pub async fn song_language(lines: &[String], target: &str, linguist: &dyn Linguist) -> Option<String> {
    let words = words_to_read(lines.iter().map(String::as_str));
    if words.is_empty() {
        return None;
    }
    let told = linguist.language_of(&words).await?;
    sung_in(&told, &lines.concat(), untold_chinese(target))
}

/// Of `words`, the lines of `song`, those to send to be translated into `target`: each but the ones the device is sure are in its
/// language already. A line it can't tell is sent.
pub(crate) async fn to_send<'a>(words: Vec<&'a str>, song: &str, target: &str, linguist: &dyn Linguist) -> Vec<&'a str> {
    // A Chinese line with none of the characters the two write apart is written as the rest of the song is.
    let untold = chinese_of(song).unwrap_or(untold_chinese(target));
    let mut sent = Vec::new();
    for line in words {
        let told = linguist.language_of(line).await.and_then(|told| sung_in(&told, line, untold));
        if told.as_deref() != Some(as_sung(target)) {
            sent.push(line);
        }
    }
    sent
}

#[cfg(test)]
pub(crate) mod tests;
