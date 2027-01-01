use super::*;

/// What a transform of these rules makes of a text, each rule a line of the table's.
fn by_rules(rules: &str, text: &str) -> String {
    by_table(format!("set b-d\nset \\0;-\\60;\\7b;-\\10ffff;\npass 0\n{rules}\ntransform T\nrules 0\n"), text)
}

fn by_table(table: String, text: &str) -> String {
    let mut text = Text::of(text);
    Table::read(table.leak()).write("T", &mut text, 0);
    assert!(text.after.is_empty());
    text.written()
}

#[test]
fn chinese_is_said_in_pinyin() {
    for (text, said) in [("晴天", "qíng tiān"), ("我听见", "wǒ tīng jiàn"), ("旧词 Old", "jiù cí Old"), ("", "")] {
        assert_eq!(pinyin(text), said);
    }
}

#[test]
fn each_script_is_written_in_latin_letters() {
    for (text, marked, plain) in [
        ("Ελλάδα", "Elláda", "Ellada"),
        ("привет", "privet", "privet"),
        ("देश", "dēśa", "desa"),
        ("שלום", "şlwm", "slwm"),
        ("ㅋㅋ", "kk", "kk"),
        // A space and a mark are written with the letters on both sides of them, and each run by its own script's rules.
        ("да, Ελλάδα ნა!", "da, Elláda na!", "da, Ellada na!"),
        // Letters as wide as a Chinese one, and a fraction, which only the last step writes out.
        ("ＡＢ «½»", "AB «½»", "AB << 1/2>>"),
        // Bopomofo's tones are numbers, which is how ICU writes them.
        ("שלוםㄅ ㄋㄧˇ", "şlwmb ni3", "slwmb ni3"),
        // No rules write these.
        ("ᚠᚢ", "ᚠᚢ", "ᚠᚢ"),
        ("", "", ""),
    ] {
        assert_eq!((latin(text), plain_latin(text)), (marked.to_string(), plain.to_string()), "{text}");
    }
}

#[test]
fn thai_has_a_space_between_its_words() {
    for (text, said) in [
        ("ฉันรักเธอ", "chan rak thex"),
        // None where there's no letter on both sides.
        ("รัก, รัก", "rak, rak"),
        // One after another script's letters.
        ("loveรัก 2รัก", "love rak 2rak"),
    ] {
        assert_eq!(plain_latin(text), said);
    }
}

/// The same as ICU makes of them, by the same rules as it writes them: "a } b > 1", "x y* { a > 2".
#[test]
fn the_first_rule_for_a_place_writes_it() {
    let cases: [(&str, &[(&str, &str)]); 10] = [
        // The next is looked for where the last says.
        ("\tab\t\tx|y\n\ty\t\tz", &[("abab", "xzxz"), ("yab", "zxz")]),
        ("\t({[xy]}+)b\t\tc$1", &[("xyxb", "cxyx"), ("b", "b"), ("xxy", "xxy")]),
        // Neither side a letter: the text's start and end aren't ones.
        ("@1;\ta\t@1;\t1", &[("a", "1"), ("ba", "ba"), ("-a-a", "-1-1"), ("ab", "ab")]),
        ("x{y}*\ta\t\t2", &[("xa", "x2"), ("xyya", "xyy2"), ("ya", "ya"), ("a", "a")]),
        ("{@1;}*\ta\t\t3", &[("a", "3"), ("--a", "--3"), ("ba", "b3")]),
        ("(x)({y}?)\ta\t\t$2$1", &[("xya", "xyyx"), ("xa", "xx"), ("ya", "ya"), ("xyya", "xyya")]),
        ("\ta\tb\t1\n\ta\t\t2\n\tb\t\t3", &[("ab", "13"), ("aab", "213")]),
        ("\ta\t\t\n\tb\t\tc", &[("aab", "c")]),
        // One of a set, one that may not be there, and letters that share a last byte.
        ("\t@0;\t\t1\n\t{x}?y\t\t2\n\t(\\61;)\t\t3", &[("dxyyaš", "1223š")]),
        ("x\t\tb\t-", &[("axbxb", "ax-bx-b"), ("b", "b")]),
    ];
    for (rules, texts) in cases {
        for (text, written) in texts {
            assert_eq!(by_rules(rules, text), *written, "{rules:?} on {text}");
        }
    }
}

#[test]
fn rules_that_go_on_forever_are_stopped() {
    assert_eq!(by_rules("\ta\t\t|ab", "aa"), format!("a{}a", "b".repeat(32)));
    // Each run as many times as it has letters for, however many come after it.
    let only = "pass 0\n\ta\t\t|ab\ntransform T\nonly [a]\nrules 0\nend\n";
    assert_eq!(by_table(only.to_string(), "aaccc"), format!("a{}accc", "b".repeat(32)));
}

/// The breathing mark at a word's end is for its first vowel, however many there are.
#[test]
fn a_part_that_repeats_is_read_to_its_end() {
    assert_eq!(latin(&format!("{}\u{314}", "α".repeat(150))), format!("h{}", "a".repeat(150)));
}

#[test]
fn steps_only_write_the_letters_theyre_for() {
    let table = "set a-c\npass 0\n\ta\td\t1\n\td\t\t2\n\ta\t\t3\npass 1\n\te\t\tx\ntransform T\n";
    let written = |steps: &str, text: &str| by_table(format!("{table}{steps}"), text);
    // What's around them is still seen.
    let only = "only @0;\nrules 0\nend\n";
    assert_eq!(["ad", "dad", "ea", "dd", "aebaad"].map(|text| written(only, text)), ["1d", "d1d", "e3", "dd", "3eb31d"]);
    // Each run through all its steps, and then the steps after them.
    assert_eq!(written("only [é]\nnfd\nrules 1\nend\nrules 1\n", "éeé"), "x\u{301}xx\u{301}");
    assert_eq!(written("nfd\nrules 1\nnfc\n", "ée"), "x\u{301}x");
    assert_eq!(written("nfc\n", "e\u{301}①"), "é①");
    assert_eq!(written("nfkc\n", "e\u{301}①"), "é1");
    assert_eq!(written("nfkd\n", "é①"), "e\u{301}1");
    // None there are no such rules, letters or step for.
    assert_eq!(written("rules 7\nrules x\nonly @7;\nonly x\nsing\nrules 1\n", "e"), "x");
}

/// Every line of the table is read, and every set and pass it names is there.
#[test]
fn the_whole_table_is_read() {
    fn read(steps: &[Step]) -> usize {
        steps.iter().map(|step| if let Step::Only(_, steps) = step { 2 + read(steps) } else { 1 }).sum()
    }
    let file = include_str!("../../data/transforms.txt");
    let steps = file.lines().skip_while(|line| !line.starts_with("transform ")).filter(|line| !line.starts_with("transform ")).count();
    assert_eq!(TABLE.transforms.values().map(|steps| read(steps)).sum::<usize>(), steps);
    assert_eq!(TABLE.transforms.len(), file.lines().filter(|line| line.starts_with("transform ")).count());
    let sets = file.lines().filter_map(|line| line.strip_prefix("set ")).count();
    let named = file.split('@').skip(1).filter_map(|after| after.split(';').next()?.parse::<usize>().ok());
    assert_eq!(named.max(), sets.checked_sub(1));
}

/// Git writes the file with Windows's line ends there.
#[test]
fn a_table_with_windows_line_ends_is_read() {
    let table = "set a-c\npass 0\n\t@0;\t\t1\ntransform T\nonly [a-d]\nrules 0\nend\nnfc\nrules 0\ntransform U\nrules 0\n";
    for table in [table.to_string(), table.replace('\n', "\r\n")] {
        assert_eq!(by_table(table.clone(), "abd"), "11d", "{table:?}");
        assert_eq!(Table::read(table.leak()).transforms.len(), 2);
    }
}

/// Were each rule to look through a whole line, or to move it, these would take minutes. Digits of two scripts are all written in
/// ones that are in neither, which ICU goes back over at each.
#[test]
fn a_long_line_is_written_at_once() {
    for (letters, written) in [
        ("α", "aaaa"),
        ("α\u{301}", "aaaa"),
        ("晴", "qing qing"),
        ("ก", "kk kk"),
        ("कि", "kiki"),
        ("ʼ", "''''"),
        ("a ", "a a "),
        ("٠๐", "0000"),
    ] {
        let line = plain_latin(&letters.repeat(200_000));
        assert!(line.starts_with(written) && line.len() >= 200_000, "{letters}: {}", line.chars().take(20).collect::<String>());
    }
}
