//! Cyrillic letters in Latin ones, one by one.

use crate::phone::NONSPACING_MARK;
use crate::text::{nfc, trim};
use std::collections::HashMap;
use std::sync::LazyLock;
use unicode_normalization::UnicodeNormalization;
use unicode_script::{Script, UnicodeScript};

/// Each letter as it's written in English: Russian's, with Ukrainian's and Belarusian's own; then Serbian's and Macedonian's, as
/// their own Latin alphabets write them; and those of Kazakh, Tatar, Bashkir, Ossetian, Tajik and others.
static LETTERS: LazyLock<HashMap<char, &str>> = LazyLock::new(|| {
    let written = [
        "аa бb вv гg дd еe ёyo жzh зz иi йy кk лl мm нn оo пp рr сs тt уu фf хkh цts чch шsh щshch ъ ыy ь эe юyu яya",
        "єye іi їyi ґg ўu",
        "ђd јj љlj њnj ћc џdz ѓg ќk ѕdz",
        "қk ҡk ғg ҕg ҙz ҫs ңn үu ұu һh ҳh ҷj җj өo әa ӕae",
    ];
    written.into_iter().flat_map(|alphabet| alphabet.split(' ')).filter_map(in_two).collect()
});

/// What else Android writes in plain letters: quotes, dashes and spaces of other kinds, and the letters of Latin alphabets that
/// are more than one with a mark.
static PLAIN: LazyLock<HashMap<char, &str>> = LazyLock::new(|| {
    let written = [
        ("«《", "<<"),
        ("»》", ">>"),
        ("‹〈", "<"),
        ("›〉", ">"),
        ("“”‟″", "\""),
        ("„", ",,"),
        ("‘’‛′ʹʻʼʽ", "'"),
        ("‚、", ","),
        ("‐‑‒–—―−\u{ad}", "-"),
        ("…", "..."),
        ("。", "."),
        ("\u{a0}\u{2000}\u{2001}\u{2002}\u{2003}\u{2004}\u{2005}\u{2006}\u{2007}\u{2008}\u{2009}\u{200a}\u{205f}\u{3000}", " "),
        ("¡", "!"),
        ("¿", "?"),
        ("‼", "!!"),
        ("⁉", "!?"),
        ("×", "*"),
        ("〔", "["),
        ("〕", "]"),
        ("№", "No"),
        ("Æ", "AE"),
        ("æ", "ae"),
        ("Œ", "OE"),
        ("œ", "oe"),
        ("ß", "ss"),
        ("Ø", "O"),
        ("ø", "o"),
        ("Ł", "L"),
        ("ł", "l"),
        ("ÐĐ", "D"),
        ("ðđ", "d"),
        ("Þ", "TH"),
        ("þ", "th"),
        ("ı", "i"),
    ];
    let others = LOOSE_HANGUL.into_iter().chain(OTHER_LATIN).flat_map(|letters| letters.split(' ')).filter_map(in_two);
    written.into_iter().flat_map(|(letters, plain)| letters.chars().map(move |letter| (letter, plain))).chain(others).collect()
});

/// Korean's loose letters, as Android writes them: a laugh's ㅋㅋ as "kk". The two that aren't here it leaves.
const LOOSE_HANGUL: [&str; 2] = [
    "ㄱg ㄲkk ㄳgs ㄴn ㄵnj ㄶnh ㄷd ㄸtt ㄹl ㄺlg ㄻlm ㄼlb ㄽls ㄾlt ㄿlp ㅁm ㅂb ㅃpp ㅅs ㅆss ㅇ ㅈj ㅉjj ㅊch ㅋk ㅌt ㅍp ㅎh",
    "ㅏa ㅐae ㅑya ㅒyae ㅓeo ㅔe ㅕyeo ㅖye ㅗo ㅘwa ㅙwae ㅚoe ㅛyo ㅜu ㅝwo ㅞwe ㅟwi ㅠyu ㅡeu ㅢui ㅣi",
];

/// Latin letters that aren't another with a mark, as Android writes them out: other languages', phonetics', "ﬁ" and "Ⅻ".
const OTHER_LATIN: [&str; 9] = [
    "ĦH ħh ĲIJ ĳij ĸq ĿL ŀl ŉ'n ŊN ŋn ŦT ŧt ſs ƀb ƁB ƂB ƃb ƇC ƈc ƉD ƊD ƋD ƌd ƐE ƑF ƒf ƓG ƕhv ƖI ƗI ƘK ƙk ƚl ƝN ƞn ƢOI ƣoi ƤP ƥp",
    "ƫt ƬT ƭt ƮT ƲV ƳY ƴy ƵZ ƶz ǄDZ ǅDz ǆdz ǇLJ ǈLj ǉlj ǊNJ ǋNj ǌnj ǤG ǥg ǱDZ ǲDz ǳdz ȡd ȤZ ȥz ȴl ȵn ȶt ȷj ȸdb ȹqp ȺA ȻC ȼc ȽL",
    "ȾT ȿs ɀz ɃB ɄU ɆE ɇe ɈJ ɉj ɌR ɍr ɎY ɏy ɓb ɕc ɖd ɗd ɛe ɟj ɠg ɡg ɢG ɦh ɧh ɨi ɪI ɫl ɬl ɭl ɱm ɲn ɳn ɴN ɶOE ɼr ɽr ɾr ʀR ʂs ʈt",
    "ʉu ʋv ʏY ʐz ʑz ʙB ʛG ʜH ʝj ʟL ʠq ʣdz ʥdz ʦts ʪls ʫlz ᴀA ᴁAE ᴃB ᴄC ᴅD ᴆD ᴇE ᴊJ ᴋK ᴌL ᴍM ᴏO ᴘP ᴛT ᴜU ᴠV ᴡW ᴢZ ᵫue ᵬb ᵭd ᵮf",
    "ᵯm ᵰn ᵱp ᵲr ᵳr ᵴs ᵵt ᵶz ᵺth ᵻI ᵽp ᵾU ᶀb ᶁd ᶂf ᶃg ᶄk ᶅl ᶆm ᶇn ᶈp ᶉr ᶊs ᶌv ᶍx ᶎz ᶏa ᶑd ᶒe ᶓe ᶖi ᶙu ẚa ẛs ẜs ẝs ẞSS ỺLL ỻll",
    "ỼV ỽv ỾY ỿy ⅠI ⅡII ⅢIII ⅣIV ⅤV ⅥVI ⅦVII ⅧVIII ⅨIX ⅩX ⅪXI ⅫXII ⅬL ⅭC ⅮD ⅯM ⅰi ⅱii ⅲiii ⅳiv ⅴv ⅵvi ⅶvii ⅷviii ⅸix ⅹx ⅺxi",
    "ⅻxii ⅼl ⅽc ⅾd ⅿm ⱠL ⱡl ⱢL ⱣP ⱤR ⱥa ⱦt ⱧH ⱨh ⱩK ⱪk ⱫZ ⱬz ⱮM ⱱv ⱲW ⱳw ⱴv ⱸe ⱺo ⱾS ⱿZ ꜰF ꜱS ꜲAA ꜳaa ꜴAO ꜵao ꜶAU ꜷau ꜸAV ꜹav",
    "ꜺAV ꜻav ꜼAY ꜽay ꝀK ꝁk ꝂK ꝃk ꝄK ꝅk ꝆL ꝇl ꝈL ꝉl ꝊO ꝋo ꝌO ꝍo ꝎOO ꝏoo ꝐP ꝑp ꝒP ꝓp ꝔP ꝕp ꝖQ ꝗq ꝘQ ꝙq ꝞV ꝟv ꝠVY ꝡvy ꝤTH ꝥth ꝦTH",
    "ꝧth ꝱd ꝲl ꝳm ꝴn ꝵr ꝶR ꝷt ꝹD ꝺd ꝻF ꝼf ꞆT ꞇt ꞐN ꞑn ꞒC ꞓc ꞠG ꞡg ꞢK ꞣk ꞤN ꞥn ꞦR ꞧr ꞨS ꞩs ꞪH ﬀff ﬁfi ﬂfl ﬃffi ﬄffl ﬅst ﬆst",
];

const WIDE: std::ops::RangeInclusive<char> = '！'..='～';
const WIDE_FROM_ASCII: u32 = 0xfee0;

/// A letter and what follows it.
fn in_two(written: &str) -> Option<(char, &str)> {
    let mut letters = written.chars();
    Some((letters.next()?, letters.as_str()))
}

pub(super) fn is_cyrillic(letter: char) -> bool {
    letter.script() == Script::Cyrillic
}

/// `letter`, in small, as it's written in Latin ones. One with a mark that has none of its own is read without it, as Tajik's ӣ.
fn latin(letter: char) -> Option<&'static str> {
    LETTERS.get(&letter).or_else(|| LETTERS.get(&std::iter::once(letter).nfd().next()?)).copied()
}

/// A line with its Cyrillic letters in Latin ones, a capital still a capital: "Щука" is "Shchuka". The rest is written plain, so
/// it can be typed: "«é»" is "<<e>>".
pub(super) fn in_latin(line: &str) -> String {
    let mut written = String::with_capacity(line.len());
    // A letter and a mark that make another are that one: "и" with a breve is "й". Any other mark goes, as a stress does.
    for letter in nfc(line).chars() {
        let small = letter.to_lowercase().next().unwrap_or(letter);
        match latin(small) {
            Some(latin) if small == letter => written.push_str(latin),
            Some(latin) => {
                written.extend(latin.char_indices().map(|(at, letter)| if at == 0 { letter.to_ascii_uppercase() } else { letter }))
            }
            None => {
                for part in std::iter::once(letter).nfd() {
                    let is_mark = NONSPACING_MARK.contains(part) && part.script() == Script::Inherited;
                    if is_mark && written.ends_with(|before: char| before.script() == Script::Latin || before.is_ascii_digit()) {
                        continue;
                    }
                    match PLAIN.get(&part) {
                        Some(plain) => written.push_str(plain),
                        // Those as wide as a Chinese character are in the same order as ASCII's.
                        None if WIDE.contains(&part) => written.extend(char::from_u32(u32::from(part) - WIDE_FROM_ASCII)),
                        None => written.push(part),
                    }
                }
            }
        }
    }
    trim(&nfc(&written)).to_string()
}
