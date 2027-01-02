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

/// Reads with `name` as `change` makes it.
fn with_file(name: &str, change: impl Fn(Vec<u8>) -> Vec<u8>) -> Option<Japanese> {
    Japanese::open(|file| {
        let bytes = shipped::file(file)?;
        Some(if file == name { Cow::Owned(change(bytes.into_owned())) } else { bytes })
    })
}

#[test]
fn a_file_cut_short_or_with_more_after_it_isnt_read() {
    for name in files() {
        for part in [0, 1, 2, 100] {
            let cut = |mut file: Vec<u8>| {
                file.truncate((file.len() * part).div_ceil(101));
                file
            };
            assert!(with_file(name, cut).is_none(), "{part} of {name}");
        }
        assert!(with_file(name, |file| [file, vec![0]].concat()).is_none(), "{name}");
        assert!(with_file(name, |file| file).is_some(), "{name}");
    }
}

#[test]
fn a_list_cut_short_where_a_line_ends_isnt_read() {
    let first_line = |file: &[u8]| file.iter().position(|byte| *byte == b'\n').map_or(0, |end| end + 1);
    let last_line = |file: &[u8]| file[..file.len() - 1].iter().rposition(|byte| *byte == b'\n').map_or(0, |end| end + 1);
    for (name, _) in LISTS {
        for cut_at in [first_line, last_line] {
            assert!(with_file(name, |file| file[..cut_at(&file)].to_vec()).is_none(), "{name}");
        }
    }
}

#[test]
fn a_file_that_tells_of_more_than_it_can_hold_isnt_read() {
    for name in files().filter(|name| name.ends_with(".bin")) {
        assert!(with_file(name, |_| i32::MAX.to_be_bytes().repeat(6)).is_none(), "{name}");
    }
}

#[test]
fn a_line_longer_than_any_songs_is_read_a_part_at_a_time() {
    let letters = |count: usize| "あ".repeat(count);
    let parts = |line: &str| at_once(line).iter().map(|part| part.chars().count()).collect::<Vec<_>>();
    assert_eq!((parts(""), parts(&letters(200)), parts(&letters(201))), (vec![0], vec![200], vec![200, 1]));
    for pause in ["、", "。", "！", "？", "!", "?", " ", "\u{3000}"] {
        assert_eq!(parts(&(letters(3) + pause + &letters(198) + pause + &letters(2))), [4, 199, 2], "{pause}");
    }
    let Some(japanese) = shipped() else { panic!("Fetch the dictionaries first: dictionaries.sh ipadic") };
    let (one, long) = (japanese.read("君の歌（うた）、 "), japanese.read(&"君の歌（うた）、 ".repeat(50)));
    assert_eq!((long.said, long.typed), ([one.said.as_str(); 50].join(" "), [one.typed.as_str(); 50].join(" ")));
    assert_eq!(long.parts, together((0..50).flat_map(|_| one.parts.clone())));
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

#[test]
fn rare_kanji_are_read_as_any_other() {
    let parts = |text: &str| shipped().map(|japanese| japanese.read(text).parts);
    let given = |kanji: &str, kana: &str, rest: &str| Some(vec![Ruby::read(kanji, kana), Ruby::plain(rest)]);
    // One past the first 65,536 letters, and one of those kept apart for names.
    assert_eq!(parts("𠮟（しか）る"), given("𠮟", "しか", "（しか）る"));
    assert_eq!(parts("宮﨑（みやざき）さん"), given("宮﨑", "みやざき", "（みやざき）さん"));
    // With no reading given there's none to show.
    assert_eq!(parts("𠮟る"), Some(vec![Ruby::plain("𠮟る")]));
}

#[test]
fn a_word_it_has_but_cuts_in_two_isnt_known_whole() {
    let known = |text: &str| shipped().map(|japanese| japanese.splitter.known_word(text).map(|word| word.surface));
    assert_eq!(["合理", "不合理", "君の"].map(known), [Some(Some("合理".to_string())), Some(None), Some(None)]);
    let has = |text: &[char]| shipped().map(|japanese| japanese.splitter.dictionary.has(text));
    assert_eq!(has(&['不', '合', '理']), Some(true));
}
