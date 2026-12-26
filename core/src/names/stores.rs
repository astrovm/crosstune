//! The other names a song goes by, and the stores that write them.

use crate::pattern::{Pattern, caseless};
use crate::phone;
use crate::text::delimiters::{TAG, ascii_brackets, class, inside_version_brackets};
use crate::text::{is_letter, trim};
use crate::videos;
use std::collections::BTreeSet;
use std::sync::LazyLock;

/// A guest a title credits in brackets, "(feat. Gusttavo Lima)".
static GUEST_CREDIT: LazyLock<Pattern> = LazyLock::new(|| {
    let (opens, closes) = (class(TAG.opens), class(TAG.closes));
    caseless(&format!(r"[{opens}]\s*(?:feat|ft|featuring)\b\.?\s*([^{opens}{closes}]*)[{closes}]"))
});

/// The names a song may go by: its title, then, for one that's two names joined by a dash, as YouTube Music gives
/// "ミステリー・ガール - Mystery Girl", each of them. A video's whole title, said again in Japanese, goes by the song before
/// that. And a name written both ways apart by a wide space, as "悲しみがとまらない　I CAN'T STOP THE LONELINESS", goes by each.
#[must_use]
pub fn title_names(title: &str) -> Vec<String> {
    let mut halves: Vec<&str> = title.split(" - ").map(trim).filter(|name| !name.is_empty()).collect();
    if halves.len() != 2 || inside_version_brackets(halves[0], halves[1]) {
        halves.clear();
    }
    let ways: Vec<&str> = std::iter::once(title).chain(halves.iter().copied()).flat_map(both_ways).collect();
    let names = std::iter::once(title).chain(videos::before_it_in_japanese(title)).chain(halves).chain(ways);
    names.map(str::to_string).collect()
}

/// Its two ways, when it's written in Chinese, Japanese or Korean and then in Latin letters, apart by a wide space.
fn both_ways(name: &str) -> Vec<&str> {
    let ways: Vec<&str> = name.split('\u{3000}').map(trim).filter(|way| !way.is_empty()).collect();
    match ways.as_slice() {
        [one, other] if one.contains(is_east_asian) && !other.contains(is_east_asian) && other.contains(is_letter) => ways,
        _ => Vec::new(),
    }
}

fn is_east_asian(letter: char) -> bool {
    [&phone::HAN, &phone::HIRAGANA, &phone::KATAKANA, &phone::HANGUL].into_iter().any(|script| script.contains(letter))
}

/// `artist` with the guests `title` credits, "Matheus & Kauan feat. Gusttavo Lima" for "Paraquedas (feat. Gusttavo Lima)":
/// some sites have a song under a guest's name only.
#[must_use]
pub fn with_guests(artist: &str, title: &str) -> String {
    // A guest's name holds no bracket, so it's the same in the title as written with ASCII brackets.
    let title = ascii_brackets(title);
    let guests = GUEST_CREDIT.all_with_group(&title).into_iter().map(|(_, guest)| trim(guest));
    std::iter::once(artist).chain(guests).collect::<Vec<_>>().join(" feat. ")
}

/// The iTunes Store of the country that writes names as these are, which names its songs as given there when another store
/// translates them: Korea's for Hangul, Japan's for kana, Taiwan's for Chinese characters alone.
#[must_use]
pub fn home_store(names: &str) -> Option<&'static str> {
    let stores = [(&phone::HANGUL, "KR"), (&phone::HIRAGANA, "JP"), (&phone::KATAKANA, "JP"), (&phone::HAN, "TW")];
    stores.into_iter().find(|(script, _)| names.contains(|letter| script.contains(letter))).map(|(_, store)| store)
}

/// Every store that writes these names in its own script: Japan's for kana, Korea's for Hangul, and Japan's, Taiwan's, Hong
/// Kong's and China's for Chinese characters. Unlike [`home_store`], a Japanese song's name in Hangul, as Korea's store
/// writes Japanese artists, doesn't make Korea's the only one.
#[must_use]
pub fn stores_writing(names: &str) -> BTreeSet<&'static str> {
    let stores: [(_, &[&'static str]); 4] =
        [(&phone::HANGUL, &["KR"]), (&phone::HIRAGANA, &["JP"]), (&phone::KATAKANA, &["JP"]), (&phone::HAN, &["JP", "TW", "HK", "CN"])];
    let writing = stores.into_iter().filter(|(script, _)| names.contains(|letter| script.contains(letter)));
    writing.flat_map(|(_, stores)| stores.iter().copied()).collect()
}
