//! How a song in capitals gets its small letters and keeps its names, as the app's own tests have it.

use super::*;

fn cased(copies: &[&str], text: &str) -> String {
    Casing::new(&copies.iter().map(|copy| (*copy).to_string()).collect::<Vec<String>>()).applied(text)
}

#[test]
fn neighbors_match_across_lines_and_missing_words() {
    let copy = "We walk\nWith Mira through the night\nAnd visit Elver by the sea";
    let text = "We walk with mira through the night\nThen visit elver by the sea";
    assert_eq!(cased(&[copy], text), "We walk with Mira through the night\nThen visit Elver by the sea");
}

#[test]
fn starts_of_lines_and_sentences_and_copies_that_disagree_give_no_capitals() {
    let text = "We walk with mira through the night";
    assert_eq!(cased(&["We walk. With Mira through the night", "We walk. With mira through the night"], text), text);
    assert_eq!(cased(&["We walk\nWith Mira through the night"], "We walk with mira through"), "We walk with Mira through");
    assert_eq!(cased(&["WE WALK WITH MIRA THROUGH THE NIGHT"], "We walk with mira"), "We walk with mira");
    assert_eq!(cased(&[], "We walk with mira"), "We walk with mira");
    for gap in ["\r", "\r\n", "\n", ". ", "! ", "? ", ": ", "; ", " (", " \"", " - ", " — ", "… "] {
        assert_eq!(cased(&[&format!("We walk{gap}With mira")], "We walk with mira"), "We walk with mira", "{gap:?}");
    }
    assert_eq!(cased(&["We walk"], ""), "");
}

#[test]
fn a_capital_is_the_other_copys_own_letter() {
    assert_eq!(cased(&["We visit İnara beside the sea"], "We visit inara beside the sea"), "We visit İnara beside the sea");
}

#[test]
fn words_at_the_end_accents_and_signs_keep_their_places() {
    assert_eq!(cased(&["We visit Élver, then meet O'Nera!"], "We visit élver, then meet o’nera!"), "We visit Élver, then meet O’Nera!");
    assert_eq!(cased(&["Mira"], "Mira"), "Mira");
}

#[test]
fn a_copy_in_title_case_or_capitals_says_nothing() {
    let text = "we walk with mira through the night";
    for copy in ["We Walk With Mira Through The Night", "We Walk with Mira through the Night", "WE WALK WITH MIRA THROUGH THE NIGHT"] {
        assert_eq!(cased(&[copy], text), text, "{copy}");
    }
    // A song full of capital nouns still counts.
    let german = "wir gehen mit der Mira durch die Nacht und sehen den Mond";
    assert_eq!(cased(&[german], &german.to_lowercase()), german);
    // Two capitals in five words are not most of them yet.
    assert_eq!(cased(&["we See the Mira now or"], "we see the mira now or"), "we See the Mira now or");
}

#[test]
fn commas_and_hyphens_leave_a_name_inside_its_sentence() {
    let copy = "Oh, Mira-Lou and more of the night";
    assert_eq!(cased(&[copy], "Oh, mira-lou and more of the night"), copy);
}

#[test]
fn each_line_stays_as_long_as_it_was() {
    let casing = Casing::new(&["We walk with Mira through the night".to_string()]);
    let lines = ["We walk with", "mira through", "", "the\rnight"].map(str::to_string);
    assert_eq!(casing.applied_to(&lines), ["We walk with", "Mira through", "", "the\rnight"]);
    assert_eq!(casing.applied_to(&[]), [""; 0]);
}

#[test]
fn a_name_spelled_otherwise_takes_only_its_capital() {
    assert_eq!(
        cased(
            &["Caught between the Scylla and Charybdis\nHypnotized by you"],
            "Caught between the scylla and charibdes\nhypnotized by you"
        ),
        "Caught between the Scylla and Charibdes\nhypnotized by you"
    );
    assert_eq!(cased(&["We meet McBride here"], "We meet mcbride here"), "We meet McBride here");
    // Spelled otherwise, a capital further in says nothing about where this copy has it.
    assert_eq!(cased(&["We meet McBride here"], "We meet macbride here"), "We meet Macbride here");
}

#[test]
fn another_word_between_the_same_ones_takes_nothing() {
    let text = "we walk to the river now";
    for copies in [
        // Starting with another letter, or too many letters apart, it's another word.
        &["we walk to the Kiver now"][..],
        &["we walk to the Rivulet now"],
        // Copies that disagree, on the word or on its capital, say nothing.
        &["we walk to the Rivers now", "we walk to the Riverr now"],
        &["we walk to the River now", "we walk to the river now"],
        // Nor does a copy with that very word in lower case, whatever else it has there.
        &["we walk to the rivers now"],
    ] {
        assert_eq!(cased(copies, text), text, "{copies:?}");
    }
    // A word that short can't be told from another by a letter.
    assert_eq!(cased(&["I Sam there and more"], "I sat there and more"), "I sat there and more");
}

#[test]
fn both_neighbors_have_to_match() {
    for (copy, texts) in [
        ("we walk to Mira now and then", ["we walk to mira tonight and then", "we ran at mira now and then"]),
        ("we walk to the Rivers now and then", ["we walk to the rivers tonight and then", "we walk to a riverz now and then"]),
    ] {
        for text in texts {
            assert_eq!(cased(&[copy], text), text);
        }
    }
}

#[test]
fn every_change_of_a_letter_counts() {
    for (one, other, apart) in
        [("mira", "mira", 0), ("kitten", "sitting", 3), ("", "abc", 3), ("abc", "", 3), ("charibdes", "charybdis", 2)]
    {
        let letters = |word: &str| word.chars().collect::<Vec<char>>();
        assert_eq!(letters_apart(&letters(one), &letters(other)), apart, "{one} {other}");
    }
}

#[test]
fn a_song_is_in_capitals_when_nearly_all_its_letters_are() {
    // 20 letters with a case, 18 of them capitals; then 17, and one letter less. Letters with no case don't count.
    for (words, is) in [
        ("WE WALK THE NIGHT 歌歌 HERE ab", true),
        ("WE WALK THE NIGHT HERE Aabc", false),
        ("WE WALK THE NIGHT HERE 歌", false),
        ("WE WALK THE NIGHT HERE ON", true),
    ] {
        assert_eq!(is_in_capitals(words), is, "{words}");
    }
}

#[test]
fn a_capital_line_is_written_as_sentences() {
    let sentence = |line: &str| as_a_sentence(line, false).into_iter().collect::<String>();
    assert_eq!(sentence("OH! WHAT AM I? I'M ME. IT'S (I) MIRA I2 I"), "Oh! What am I? I'm me. It's (I) mira I2 I");
    assert_eq!(sentence("… 'TIS I"), "… 'Tis I");
    // Greek's last s of a word is another letter, which no word of one letter ends with.
    assert_eq!(sentence("Ο ΚΟΣΜΟΣ ΣΟΥ Σ' ΑΓΑΠΑ"), "Ο κοσμος σου σ' αγαπα");
}

#[test]
fn a_dotless_i_is_written_where_it_has_its_own_letter() {
    for (words, has) in [
        ("İKİMİZ BİR IŞIK ALTINDA", true),
        ("ikimiz bir ışık altında", true),
        ("İII", true),
        ("İIII", false),
        ("I SING IN İSTANBUL", false),
        ("WITH YOU", false),
        ("you", false),
    ] {
        assert_eq!(has_dotless_i(words), has, "{words}");
    }
    let sentence = |line: &str| as_a_sentence(line, true).into_iter().collect::<String>();
    assert_eq!(sentence("İKİMİZ BİR IŞIK ALTINDA. IŞIK, I"), "İkimiz bir ışık altında. Işık, I");
    assert_eq!(sentence("BU İ DE"), "Bu i de");
}

#[test]
fn only_a_phrase_in_capitals_needs_small_letters() {
    for (words, needs) in [
        ("we sang OH YEAH together", true),
        ("we sang\nOH YEAH", true),
        // One word, letters spelled out, or words apart.
        ("we sang YEAH together", false),
        ("at the Y M C A", false),
        ("OH we sang YEAH", false),
        ("I AM here", false),
        ("I AM HERE now", true),
        ("I A here", false),
        // Names, beside a word of one letter, spelled out, or in a list.
        ("down in LA I met her", false),
        ("it's B-I-G P-O-P-P-A again", false),
        ("born in the U.S.A. OK then", false),
        ("the FBI, CIA and the others", false),
        ("the FBI, A CIA man", false),
        // A shouted phrase, whatever is in it.
        ("we sang\nOH, YEAH", true),
        ("we sang OH, YEAH BABY tonight", true),
        ("we sang STOP I'M HERE", true),
        ("the X-RAY IS on", true),
        ("OH Yeah", false),
        ("1 2 3", false),
    ] {
        assert_eq!(needs_sentence_case(words), needs, "{words}");
    }
}

#[test]
fn letters_said_one_by_one_stay_in_a_phrase() {
    let applied = |line: &str| SentenceCase::of(line).applied(line);
    assert_eq!(applied("we go TO THE Y M C A tonight"), "we go to the y M C A tonight");
    assert_eq!(applied("and I SAID I DO tonight"), "and I said I do tonight");
}

#[test]
fn names_are_as_far_apart_as_the_letters_to_change() {
    /// The same, by trying every way.
    fn least(one: &[char], other: &[char]) -> usize {
        let (Some((first, rest)), Some((theirs, others))) = (one.split_first(), other.split_first()) else {
            return one.len() + other.len();
        };
        let changed = least(rest, others) + usize::from(first != theirs);
        changed.min(least(rest, other) + 1).min(least(one, others) + 1)
    }
    let names = ["", "a", "ab", "ba", "abc", "bca", "cabab", "kitten", "sitting"].map(|name| name.chars().collect::<Vec<char>>());
    for (one, other) in names.iter().flat_map(|one| names.iter().map(move |other| (one, other))) {
        assert_eq!(letters_apart(one, other), least(one, other), "{one:?} {other:?}");
    }
}

#[test]
fn only_what_could_be_a_name_is_compared_with_one() {
    // A letter apart, and as long as a name can be, or longer.
    let cased = |letters: usize| {
        let name = "a".repeat(letters - 1);
        let text = format!("we see {name}b now");
        let cased = Casing::new(&[format!("we see A{} now", name)]).applied(&text);
        cased != text
    };
    assert!(cased(100));
    assert!(!cased(101));
    assert!(!cased(200_000));
}
