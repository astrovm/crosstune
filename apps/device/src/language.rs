//! What language a text is in, told on this computer.

use std::cmp::Reverse;
use whatlang::{Lang, Script};

/// What was told of a text's language, as the browser extension gets it from chrome.i18n.detectLanguage.
#[derive(Clone, Debug, Default, PartialEq)]
pub struct Detected {
    pub is_reliable: bool,
    /// Every language in the text, the most of it first.
    pub languages: Vec<Share>,
}

/// How much of a text is in a language.
#[derive(Clone, Debug, PartialEq)]
pub struct Share {
    /// Its two letters, e.g. "es", "zh" or "nb".
    pub language: &'static str,
    pub percentage: u8,
}

/// Chinese and Japanese both write a few characters the same way, so it takes this many with no kana to call them Chinese.
const CHINESE_CHARACTERS: usize = 8;

/// A stretch of a text long enough to tell the language of, in bytes: a verse or so.
const STRETCH: usize = 120;

/// The words of a text that are written alike, such as a Korean song's English ones, in stretches.
struct Words {
    script: Script,
    stretches: Vec<String>,
}

/// The languages [text] is in, with how much of it is in each, by its bytes as the browser counts.
pub fn detect_language(text: &str) -> Detected {
    let mut written: Vec<Words> = Vec::new();
    for word in text.split_whitespace() {
        let Some(script) = whatlang::detect_script(word).map(family) else {
            continue;
        };
        let at = written
            .iter()
            .position(|words| words.script == script)
            .unwrap_or_else(|| {
                written.push(Words {
                    script,
                    stretches: Vec::new(),
                });
                written.len() - 1
            });
        add(&mut written[at].stretches, word);
    }
    let mut told: Vec<(usize, Share, bool)> = written
        .iter()
        .flat_map(|words| languages(&words.stretches))
        .collect();
    let all: usize = told.iter().map(|(size, ..)| size).sum();
    told.sort_by_key(|(size, ..)| Reverse(*size));
    for (size, share, _) in &mut told {
        share.percentage = (*size * 100 / all) as u8;
    }
    Detected {
        is_reliable: told.first().is_some_and(|(.., sure)| *sure),
        languages: told.into_iter().map(|(_, share, _)| share).collect(),
    }
}

/// Adds [word] to the last of [stretches], or to a new one when that's long enough.
fn add(stretches: &mut Vec<String>, word: &str) {
    match stretches
        .last_mut()
        .filter(|stretch| stretch.len() < STRETCH)
    {
        Some(stretch) => {
            stretch.push(' ');
            stretch.push_str(word);
        }
        None => stretches.push(word.to_string()),
    }
}

/// The languages of [stretches], which are written alike, each with its size and whether it's sure.
///
/// The whole of them tells the language best, but takes a song in two for one of the two. So each stretch that is sure
/// of another counts for that one, and the rest for the whole's.
fn languages(stretches: &[String]) -> Vec<(usize, Share, bool)> {
    let whole = language(&stretches.join(" "));
    let each = stretches.iter().filter_map(|stretch| {
        let other = language(stretch)
            .filter(|(other, sure)| *sure && whole.is_none_or(|(whole, _)| *other != whole));
        Some((stretch.len(), other.or(whole)?))
    });
    let mut told: Vec<(usize, Share, bool)> = Vec::new();
    for (length, (language, sure)) in each {
        let language = code(language);
        match told
            .iter_mut()
            .find(|(_, share, _)| share.language == language)
        {
            Some((size, ..)) => *size += length,
            None => told.push((
                length,
                Share {
                    language,
                    percentage: 0,
                },
                sure,
            )),
        }
    }
    told
}

/// The language of [text], and whether it's sure.
fn language(text: &str) -> Option<(Lang, bool)> {
    let info = whatlang::detect(text)?;
    let enough = info.lang() != Lang::Cmn
        || text.chars().filter(|letter| letter.is_alphabetic()).count() >= CHINESE_CHARACTERS;
    Some((info.lang(), info.is_reliable() && enough))
}

/// Japanese is written in three scripts at once, and shares one with Chinese.
fn family(script: Script) -> Script {
    match script {
        Script::Hiragana | Script::Katakana => Script::Mandarin,
        script => script,
    }
}

fn code(language: Lang) -> &'static str {
    match language {
        Lang::Epo => "eo",
        Lang::Eng => "en",
        Lang::Rus => "ru",
        Lang::Cmn => "zh",
        Lang::Spa => "es",
        Lang::Por => "pt",
        Lang::Ita => "it",
        Lang::Ben => "bn",
        Lang::Fra => "fr",
        Lang::Deu => "de",
        Lang::Ukr => "uk",
        Lang::Kat => "ka",
        Lang::Ara => "ar",
        Lang::Hin => "hi",
        Lang::Jpn => "ja",
        Lang::Heb => "he",
        Lang::Yid => "yi",
        Lang::Pol => "pl",
        Lang::Amh => "am",
        Lang::Jav => "jv",
        Lang::Kor => "ko",
        Lang::Nob => "nb",
        Lang::Dan => "da",
        Lang::Swe => "sv",
        Lang::Fin => "fi",
        Lang::Tur => "tr",
        Lang::Nld => "nl",
        Lang::Hun => "hu",
        Lang::Ces => "cs",
        Lang::Ell => "el",
        Lang::Bul => "bg",
        Lang::Bel => "be",
        Lang::Mar => "mr",
        Lang::Kan => "kn",
        Lang::Ron => "ro",
        Lang::Slv => "sl",
        Lang::Hrv => "hr",
        Lang::Srp => "sr",
        Lang::Mkd => "mk",
        Lang::Lit => "lt",
        Lang::Lav => "lv",
        Lang::Est => "et",
        Lang::Tam => "ta",
        Lang::Vie => "vi",
        Lang::Urd => "ur",
        Lang::Tha => "th",
        Lang::Guj => "gu",
        Lang::Uzb => "uz",
        Lang::Pan => "pa",
        Lang::Aze => "az",
        Lang::Ind => "id",
        Lang::Tel => "te",
        Lang::Pes => "fa",
        Lang::Mal => "ml",
        Lang::Ori => "or",
        Lang::Mya => "my",
        Lang::Nep => "ne",
        Lang::Sin => "si",
        Lang::Khm => "km",
        Lang::Tuk => "tk",
        Lang::Aka => "ak",
        Lang::Zul => "zu",
        Lang::Sna => "sn",
        Lang::Afr => "af",
        Lang::Lat => "la",
        Lang::Slk => "sk",
        Lang::Cat => "ca",
        Lang::Tgl => "tl",
        Lang::Hye => "hy",
        Lang::Cym => "cy",
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn told(text: &str) -> (bool, Vec<(&'static str, u8)>) {
        let detected = detect_language(text);
        (
            detected.is_reliable,
            detected
                .languages
                .iter()
                .map(|share| (share.language, share.percentage))
                .collect(),
        )
    }

    const ENGLISH: &str = "I walked along the river when the evening lights were coming on\n\
        and every window on the other side was telling me that you were gone\n\
        there is a road behind the houses where we used to run in the rain\n\
        I would give everything I have to be walking there with you again\n";
    const FRENCH: &str = "Je marchais le long de la rivière quand les lumières s'allumaient\n\
        et chaque fenêtre de l'autre côté me disait que tu étais partie\n\
        il y a une route derrière les maisons où nous courions sous la pluie\n\
        je donnerais tout ce que j'ai pour y marcher encore avec toi\n";
    const KOREAN: &str = "저녁 불빛이 하나둘 켜질 때 나는 강을 따라 걸었어\n";

    #[test]
    fn tells_a_song_in_one_language() {
        assert_eq!(told(ENGLISH), (true, vec![("en", 100)]));
        assert_eq!(told(FRENCH), (true, vec![("fr", 100)]));
        assert_eq!(told(KOREAN), (true, vec![("ko", 100)]));
        assert_eq!(told("Jeg gikk langs elven da kveldslysene ble tent, og hvert vindu på den andre siden fortalte meg at du var borte. Hva skal jeg gjøre nå, når ingen av dere er her?").1[0].0, "nb");
    }

    #[test]
    fn a_song_in_two_is_not_taken_for_one() {
        let (_, languages) = told(&format!("{ENGLISH}{FRENCH}"));
        let share = |code| {
            languages
                .iter()
                .find(|(language, _)| *language == code)
                .map_or(0, |(_, share)| *share)
        };
        assert!(share("en") >= 40 && share("fr") >= 40, "{languages:?}");
        assert!(share("en") + share("fr") >= 99, "{languages:?}");
    }

    #[test]
    fn a_stretch_is_done_once_it_is_long_enough() {
        let stretches = |first: usize| {
            let mut stretches = vec!["a".repeat(first)];
            add(&mut stretches, "word");
            stretches.iter().map(String::len).collect::<Vec<_>>()
        };
        assert_eq!(stretches(STRETCH - 1), [STRETCH + 4]);
        assert_eq!(stretches(STRETCH), [STRETCH, 4]);
    }

    #[test]
    fn the_most_of_it_comes_first() {
        let english = "and tell me that you love me";
        assert_eq!(
            told(&format!("{KOREAN}{english}")),
            (true, vec![("ko", 70), ("en", 29)])
        );
        assert_eq!(
            told(&format!("{english} {ENGLISH}{KOREAN}")).1,
            [("en", 81), ("ko", 18)]
        );
    }

    #[test]
    fn a_few_words_are_not_sure() {
        assert!(!told("la la la").0);
        assert!(!told("no me").0);
        assert_eq!(told(""), (false, vec![]));
        assert_eq!(told("123 ... !"), (false, vec![]));
        assert_eq!(told("la la la 123").1.len(), 1);
    }

    #[test]
    fn a_few_characters_with_no_kana_can_be_japanese_too() {
        assert_eq!(told("東京永遠愛人生"), (false, vec![("zh", 100)]));
        assert_eq!(told("東京永遠愛人生夢"), (true, vec![("zh", 100)]));
        assert_eq!(told("東京永遠愛人生。!"), (false, vec![("zh", 100)]));
        assert_eq!(
            told("君 の こと が 好き カタカナ"),
            (true, vec![("ja", 100)])
        );
    }

    /// Each language's code in ISO 639-3, as the detector names it, and the one it has in ISO 639-1.
    const TWO_LETTERS: &str = "\
        afr af, aka ak, amh am, ara ar, aze az, bel be, ben bn, bul bg, cat ca, ces cs, cmn zh, cym cy,\
        dan da, deu de, ell el, eng en, epo eo, est et, fin fi, fra fr, guj gu, heb he, hin hi, hrv hr,\
        hun hu, hye hy, ind id, ita it, jav jv, jpn ja, kan kn, kat ka, khm km, kor ko, lat la, lav lv,\
        lit lt, mal ml, mar mr, mkd mk, mya my, nep ne, nld nl, nob nb, ori or, pan pa, pes fa, pol pl,\
        por pt, ron ro, rus ru, sin si, slk sk, slv sl, sna sn, spa es, srp sr, swe sv, tam ta, tel te,\
        tgl tl, tha th, tuk tk, tur tr, ukr uk, urd ur, uzb uz, vie vi, yid yi, zul zu";

    #[test]
    fn every_language_has_its_two_letters() {
        let codes: Vec<(&str, &str)> = TWO_LETTERS
            .split(',')
            .filter_map(|both| both.trim().split_once(' '))
            .collect();
        assert_eq!(codes.len(), Lang::all().len());
        for language in Lang::all() {
            let its = codes.iter().find(|(three, _)| *three == language.code());
            assert_eq!(
                its.map(|(_, two)| *two),
                Some(code(*language)),
                "{language}"
            );
        }
    }
}
