use super::{Script, is_korean, latin_line, pinyin, pinyin_letters, script_of};
use crate::recorded::{cell, compare, escaped, readings};

fn lines(lines: &[&str]) -> Vec<String> {
    lines.iter().map(|line| (*line).to_string()).collect()
}

/// A text's row in `latin.tsv.gz`, as the app's `CoreAnswersTest` has it.
fn answers(text: &str, _: &str) -> Vec<String> {
    // Japanese is read with a dictionary, and its answers are in a file of their own.
    let script = script_of(&lines(&[text])).filter(|script| *script != Script::Japanese);
    let said = |script| cell(latin_line(text, script).as_deref(), text);
    let named = script.map_or_else(|| "-".to_string(), |script| format!("{script:?}").to_lowercase());
    let own = script.filter(|script| *script != Script::Korean).map_or_else(|| "-".to_string(), said);
    vec![escaped(text), named, said(Script::Korean), own]
}

#[test]
fn each_line_is_written_as_the_app_writes_it() -> std::io::Result<()> {
    compare("latin", answers)
}

#[test]
fn each_text_is_read_in_pinyin_as_the_app_reads_it() -> std::io::Result<()> {
    let recorded = readings("pinyin")?;
    assert!(recorded.values().filter(|said| !said.is_empty()).count() > 100);
    for (text, said) in recorded {
        assert_eq!(latin(&text, Script::Chinese), said, "{text}");
    }
    Ok(())
}

/// `line` as `script` has it, or "" when it's in Latin letters already.
fn latin(line: &str, script: Script) -> String {
    latin_line(line, script).unwrap_or_default()
}

fn korean(line: &str) -> String {
    latin(line, Script::Korean)
}

#[test]
fn korean_is_written_as_its_sung() {
    assert_eq!(korean("사랑해 한국"), "saranghae hanguk");
    let said = [
        ("꽃밭", "kkotbat"),
        ("강아지", "gangaji"),
        // A vowel takes the sound before it.
        ("있을까요", "isseulkkayo"),
        ("찾아", "chaja"),
        ("다섯이", "daseosi"),
        ("없이", "eopsi"),
        ("밟아", "balba"),
        // ㄷ and ㅌ soften before i.
        ("굳이", "guji"),
        ("같이", "gachi"),
        ("붙여", "buchyeo"),
        ("닫혀", "dachyeo"),
        // ㅎ goes quiet, or makes the sound next to it harder.
        ("좋아", "joa"),
        ("많이", "mani"),
        ("싫어", "sireo"),
        ("이렇게", "ireoke"),
        ("좋다", "jota"),
        ("좋지", "jochi"),
        ("좋습니다", "josseumnida"),
        ("축하", "chuka"),
        ("입학", "ipak"),
        ("깨끗해", "kkaekkeutae"),
        ("밝혀", "balkyeo"),
        ("맞혀", "machyeo"),
        ("전화", "jeonhwa"),
        ("놓는", "nonneun"),
        ("않는", "anneun"),
        ("싫니", "silli"),
        ("좋며", "jomyeo"),
        // Through the nose before n and m.
        ("국물", "gungmul"),
        ("있는", "inneun"),
        ("합니다", "hamnida"),
        ("끝나", "kkeunna"),
        ("읽는", "ingneun"),
        ("없는", "eomneun"),
        // ㄴ and ㄹ.
        ("신라", "silla"),
        ("설날", "seollal"),
        ("몰라", "molla"),
        ("심리", "simni"),
        ("종로", "jongno"),
        ("독립", "dongnip"),
        ("협력", "hyeomnyeok"),
        // Two consonants closing a syllable sound as one.
        ("닭", "dak"),
        ("맑게", "malge"),
        ("삶", "sam"),
        ("읊다", "eupda"),
        ("여덟", "yeodeol"),
        ("값", "gap"),
        ("앉다", "anda"),
        ("넋", "neok"),
        ("많다", "manta"),
        // Only within a word.
        ("옷 안, 1년", "ot an, illyeon"),
        // ㄹ before ㄹ, and alone.
        ("달라", "dalla"),
        ("라라", "rara"),
        ("달", "dal"),
    ];
    for (word, latin) in said {
        assert_eq!(korean(word), latin, "{word}");
    }
}

#[test]
fn korean_numbers_in_digits_are_said_as_what_they_count_is() {
    let said = [
        // Korean's own numbers count hours, years of age, people and things.
        ("12시", "yeoldusi"),
        ("1시", "hansi"),
        ("2시", "dusi"),
        ("24시간", "seumullesigan"),
        ("20살", "seumusal"),
        ("16살", "yeollyeoseotsal"),
        ("6살", "yeoseotsal"),
        ("99살", "aheunahopsal"),
        ("2개", "dugae"),
        // Those from Chinese count all else, and anything past 99.
        ("1년", "illyeon"),
        ("6년", "yungnyeon"),
        ("7월의", "chirworui"),
        ("11월", "sibirwol"),
        ("6월", "yuwol"),
        ("10월", "siwol"),
        ("3개월", "samgaewol"),
        ("0부터", "yeongbuteo"),
        ("0시", "yeongsi"),
        ("100까지", "baekkkaji"),
        ("176에", "baekchilsimnyuge"),
        ("100살", "baeksal"),
        ("1000번", "cheonbeon"),
        ("2024년", "icheonisipsanyeon"),
        ("10000원", "manwon"),
        ("100000000원", "ireogwon"),
        ("지난1년은", "jinanillyeoneun"),
        // Only digits a word in Hangul goes on from.
        ("11:11 속에", "11:11 soge"),
        ("MP3를", "MP3reul"),
        ("3.5배", "3.5bae"),
        ("1,000원", "1,000won"),
        ("007가", "007ga"),
        ("2 살", "2 sal"),
    ];
    for (words, latin) in said {
        assert_eq!(korean(words), latin, "{words}");
    }
    // Past what a double counts exactly, 2^53 + 1, said as it's written in Hangul.
    assert_eq!(korean("9007199254740993원"), korean("구천칠조천구백구십이억오천사백칠십사만구백구십삼원"));
}

#[test]
fn russian_ukrainian_and_the_rest_read_as_theyre_said() {
    let said = [
        ("Привет мир", "Privet mir"),
        ("Что же ты, парень, я жду тебя", "Chto zhe ty, paren, ya zhdu tebya"),
        ("Щука шьёт, ёж хочет чаю", "Shchuka shyot, yozh khochet chayu"),
        ("Їжак і єнот", "Yizhak i yenot"),
        // Serbian's and Macedonian's own letters.
        ("Љубав, ђак, ћерка, џеп, Ѓорѓе, ќе, ѕвезда, Јелена, њега", "Ljubav, dak, cerka, dzep, Gorge, ke, dzvezda, Jelena, njega"),
        ("Мен сені сүйемін, Қазақстан", "Men seni suyemin, Kazakstan"),
        // A letter with a mark that has none of its own is read without it.
        ("Ту шодӣи ман", "Tu shodii man"),
        // What has no letters in it stays.
        ("Мир, 12 ветер", "Mir, 12 veter"),
        // A й written as и and its mark is still a y, and a stress is no letter.
        ("мои\u{306} за\u{301}мок", "moy zamok"),
        ("Привет, мир ㅋㅋ", "Privet, mir kk"),
        ("Ого ㅠㅠ, ㅇㅇ", "Ogo yuyu,"),
        // What else a line has is written plain.
        ("«Мир»… Beyoncé — мой друг", "<<Mir>>... Beyonce - moy drug"),
    ];
    for (line, wanted) in said {
        assert_eq!(latin(line, Script::Cyrillic), wanted);
    }
}

#[test]
fn chinese_is_written_in_pinyin() {
    let said = [
        ("我听见雨滴落在青青草地", "wǒ tīng jiàn yǔ dī luò zài qīng qīng cǎo de"),
        ("旧词 Old", "jiù cí Old"),
        // Bopomofo is a reading already, and a 一 next to it is its ㄧ.
        ("ㄒ一ㄤ 想", "ㄒㄧㄤ xiǎng"),
        ("一ˊ 一", "ㄧˊ yī"),
        ("一個", "yī gè"),
    ];
    for (line, wanted) in said {
        assert_eq!(latin(line, Script::Chinese), wanted);
    }
    assert_eq!(latin_line("Oh, baby", Script::Chinese), None);
    assert_eq!(pinyin(" 晴天 "), "qíng tiān");
    assert_eq!(pinyin_letters("晴天 (Live)").as_deref(), Some("qingtian"));
    assert_eq!(pinyin_letters("Sunny Day"), None);
}

#[test]
fn hindi_and_its_neighbours_are_written_as_theyre_said() {
    let said = [
        // The a no one says goes, at the end and in the middle.
        ("प्यार", "pyar"),
        ("समझना", "samajhna"),
        ("दिल धड़कने दो", "dil dhadakne do"),
        ("कृपा", "kripa"),
        ("संपर्क मुंबई", "sampark mumba'i"),
        ("संंपर्क", "sammpark"),
        ("शहर", "shahar"),
        ("अच्छा", "achchha"),
        // A word of one vowel keeps its own.
        ("न", "na"),
        ("ਪਿਆਰ", "pi'ar"),
        ("પ્રેમ", "prem"),
        // Tamil's and Telugu's words say theirs.
        ("நண்பன்", "nanpan"),
        ("ప్రేమ", "prema"),
        ("চাঁদ", "chanda"),
    ];
    for (line, wanted) in said {
        assert_eq!(latin(line, Script::Indic), wanted, "{line}");
    }
}

#[test]
fn a_long_word_is_written_at_once() {
    let word = latin(&"कम".repeat(100_000), Script::Indic);
    assert!(word.starts_with("kamkamkam") && word.len() > 200_000, "{}", word.chars().take(20).collect::<String>());
}

#[test]
fn a_line_already_in_latin_letters_isnt_written_out_again() {
    assert_eq!(latin_line("baby, I love you", Script::Korean), None);
    assert_eq!(latin_line("Oh, baby", Script::Cyrillic), None);
    assert_eq!(latin_line("", Script::Korean), None);
    assert_eq!(korean("사랑해 baby"), "saranghae baby");
    // Loose jamo, as in ㅋㅋ, aren't syllables the reading knows.
    assert_eq!(korean("좋아ㅋㅋ"), "joaㅋㅋ");
}

#[test]
fn the_script_is_korean_or_chinese_for_any_of_their_letters_and_another_when_most_are_in_it() {
    let script = |said: &[&str]| script_of(&lines(said));
    assert_eq!(script(&["사랑해 baby"]), Some(Script::Korean));
    assert_eq!(script(&["Привет, мир", "baby"]), Some(Script::Cyrillic));
    // A Russian word in an English song doesn't make the song Russian.
    assert_eq!(script(&["I love you my dear", "спасибо"]), None);
    assert_eq!(script(&["OK", "да"]), None);
    assert_eq!(script(&["Only English", "♪", ""]), None);
    assert_eq!(script(&[]), None);
    // Any kana is Japanese. Hanja among Hangul is still Korean.
    assert_eq!(script(&["愛してる"]), Some(Script::Japanese));
    assert_eq!(script(&["Привет, мир", "の"]), Some(Script::Japanese));
    assert_eq!(script(&["我爱你"]), Some(Script::Chinese));
    assert_eq!(script(&["Привет, мир", "愛"]), Some(Script::Chinese));
    assert_eq!(script(&["사랑 愛"]), Some(Script::Korean));
    assert_eq!(script(&["ㅋㅋ 愛"]), Some(Script::Korean));
    // The marks kept with the kana aren't any, as others write them too. Nor is a place there no letter has yet.
    for mark in ["・", "･", "゠", "ー", "ｰ", "゛", "゜", "\u{3099}", "\u{309a}", "\u{3097}"] {
        assert_eq!(script(&[&format!("我爱你{mark}我想你")]), Some(Script::Chinese), "{mark}");
        assert_eq!(script(&[&format!("Hello{mark}World")]), None, "{mark}");
        assert_eq!(script(&[&format!("Hello{mark}World"), "ゝ"]), Some(Script::Japanese), "{mark}");
    }
    // A laugh in Hangul's loose letters doesn't make a Russian song Korean.
    assert_eq!(script(&["Привет, мир ㅋㅋ"]), Some(Script::Cyrillic));
    assert_eq!(script(&["ㅋㅋㅋ"]), Some(Script::Korean));
    for (line, wanted) in [
        ("Αγάπη μου", Script::Greek),
        ("يا حبيبي", Script::Arabic),
        ("אהבה שלי", Script::Hebrew),
        ("ความรัก", Script::Thai),
        ("प्यार", Script::Indic),
        ("ভালোবাসা", Script::Indic),
        ("காதல் प्यार", Script::Indic),
    ] {
        assert_eq!(script(&[line]), Some(wanted), "{line}");
    }
    // One no one here can write in Latin letters, and half of them in one script, which isn't most.
    assert_eq!(script(&["სიყვარული"]), None);
    assert_eq!(script(&["любов", "Αγάπη"]), None);
    // Letters past the first 65,536 aren't counted, as the Android app reads none there.
    assert_eq!(script(&["да 𝐋𝐨𝐯𝐞"]), Some(Script::Cyrillic));
}

#[test]
fn a_korean_line_is_told_from_japanese_and_chinese_ones_which_break_between_characters() {
    for line in ["강물 따라 종이배야", "ㅋㅋ", "사랑해 baby"] {
        assert!(is_korean(line), "{line}");
    }
    for line in ["夜明けまで歩いた", "一直唱到天亮", "한국 漢字", "君は 사랑", "사랑の", "Paper boats", ""] {
        assert!(!is_korean(line), "{line}");
    }
}
