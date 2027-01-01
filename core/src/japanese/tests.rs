use super::*;
use crate::recorded::{cell, compare, escaped, list};
use std::sync::LazyLock;

fn folder(name: &str) -> impl Fn(&str) -> Option<Cow<'static, [u8]>> {
    let folder = format!("{}/dictionaries/{name}", env!("CARGO_MANIFEST_DIR"));
    move |file| std::fs::read(format!("{folder}/{file}")).ok().map(Cow::Owned)
}

/// Reads with UniDic too, as the Android app does once it's downloaded.
static WITH_UNIDIC: LazyLock<Option<Japanese>> =
    LazyLock::new(|| Some(Japanese::open(shipped::file)?.with(Dictionary::open(folder("unidic"))?)));

fn answer(japanese: Option<&Japanese>, text: &str) -> Vec<String> {
    let Some(japanese) = japanese else { panic!("Fetch the dictionaries first: dictionaries.sh ipadic unidic") };
    let read = japanese.read(text);
    let parts = read.parts.into_iter().map(|part| part.text + &part.reading.map_or(String::new(), |reading| format!("\u{1e}{reading}")));
    vec![escaped(text), list(parts), cell(Some(&read.said), text), cell(Some(&read.typed), text)]
}

#[test]
fn japanese_is_read_as_the_app_reads_it() -> std::io::Result<()> {
    compare("japanese", |text, _| answer(shipped(), text))
}

#[test]
fn japanese_is_read_with_unidic_as_the_app_reads_it() -> std::io::Result<()> {
    compare("japanese-unidic", |text, _| answer(WITH_UNIDIC.as_ref(), text))
}

#[test]
fn it_opens_with_every_file_and_no_fewer() {
    assert_eq!(files().count(), 12);
    for missing in files() {
        assert!(Japanese::open(|name| shipped::file(name).filter(|_| name != missing)).is_none(), "{missing}");
    }
}

#[test]
fn a_file_cut_short_breaks_nothing() {
    for cut in files() {
        for part in [0, 1, 2, 100] {
            let file = |name: &str| {
                let file = shipped::file(name)?;
                Some(if name == cut { Cow::Owned(file[..(file.len() * part).div_ceil(101)].to_vec()) } else { file })
            };
            if let Some(japanese) = Japanese::open(file) {
                let parts = japanese.read("君の名前は、カンタービレ").parts;
                assert_eq!(parts.into_iter().map(|part| part.text).collect::<String>(), "君の名前は、カンタービレ", "{cut}");
            }
        }
    }
}

#[test]
fn no_word_has_a_letter_that_is_none() {
    let has = |text: &[char]| shipped().map(|japanese| japanese.splitter.dictionary.known(text).len());
    assert_eq!((has(&['\0', '君']), has(&['君', '\0'])), (Some(0), has(&['君'])));
}

#[test]
fn kanji_with_no_reading_stay_as_they_are() {
    let read = |text: &str| shipped().map(|japanese| japanese.read(text));
    let Some(read) = read("哀して") else { panic!("Fetch the dictionaries first: dictionaries.sh ipadic unidic") };
    assert_eq!((read.parts, read.said.as_str()), (vec![Ruby::plain("哀して")], "哀shite"));
}
