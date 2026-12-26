//! Names as China writes them, so one NetEase writes so reads as the same.

use std::collections::HashMap;
use std::sync::LazyLock;

#[derive(Default)]
struct Kanji {
    /// Those it doesn't write letter by letter, by their first letter: 乾坤 stays, though 乾 is 干.
    phrases: HashMap<char, Vec<(&'static str, &'static str)>>,
    letters: HashMap<char, &'static str>,
}

static KANJI: LazyLock<Kanji> = LazyLock::new(|| {
    let mut kanji = Kanji::default();
    for (from, to) in include_str!("../../data/hant-hans.tsv").lines().filter_map(|line| line.split_once('\t')) {
        let mut letters = from.chars();
        match (letters.next(), letters.next()) {
            (Some(first), Some(_)) => kanji.phrases.entry(first).or_default().push((from, to)),
            (Some(letter), None) => {
                kanji.letters.insert(letter, to);
            }
            (None, _) => {}
        }
    }
    kanji
});

/// A name with its kanji written as China writes them, 终 for 終 and 仆 for 僕. Kanji Japan simplified its own way, 楽 for 樂,
/// stay as they are.
#[must_use]
pub fn as_china_writes(name: &str) -> String {
    let mut written = String::with_capacity(name.len());
    let mut rest = name;
    while let Some(letter) = rest.chars().next() {
        let phrases = KANJI.phrases.get(&letter).into_iter().flatten();
        let (from, to) = phrases.copied().find(|(from, _)| rest.starts_with(from)).unwrap_or_else(|| {
            let alone = &rest[..letter.len_utf8()];
            (alone, KANJI.letters.get(&letter).copied().unwrap_or(alone))
        });
        written.push_str(to);
        rest = &rest[from.len()..];
    }
    written
}
