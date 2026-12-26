use super::*;

const WORDS: [&str; 4] = ["one two three", "four five six", "seven eight nine", "ten eleven twelve"];

fn sheet(lines: &[(i64, &str)]) -> Vec<Line> {
    lines.iter().map(|&(ms, text)| Line::new(ms, text)).collect()
}

fn each_second(lines: &[&str]) -> Vec<Line> {
    lines.iter().zip(1..).map(|(text, second)| Line::new(second * 1_000, text)).collect()
}

fn starts(lines: Option<Vec<Line>>) -> Option<Vec<i64>> {
    lines.map(|lines| lines.iter().map(|line| line.ms).collect())
}

/// When each of the four lines is sung, as `other` times them.
fn retimed_as(other: &[(i64, &str)]) -> Option<Vec<i64>> {
    let sounds = |lines: &[&str]| lines.iter().map(|line| sound(line)).collect::<Vec<String>>();
    let said = sounds(&other.iter().map(|(_, text)| *text).collect::<Vec<&str>>());
    starts(retimed(&WORDS, &sounds(&WORDS), &sheet(other), &said))
}

fn letters_lined_up(one: &str, other: &str) -> Option<Vec<Option<usize>>> {
    lined_up(one.as_bytes(), other.as_bytes(), -1)
}

#[test]
fn the_same_words_prove_a_song_even_with_other_line_breaks() {
    let timed = sheet(&[(1_000, "One two three four. Fivé six"), (3_000, WORDS[2]), (4_000, WORDS[3])]);
    let matched = matching_lines(&WORDS, &timed);
    assert_eq!(starts(matched), Some(vec![1_000, Line::UNMATCHED, 3_000, 4_000]));
    let changed = sheet(&[(1_000, "One two three four. Fivé six"), (3_000, WORDS[2]), (4_000, "ten elevent twelve")]);
    assert_eq!(starts(matching_lines(&WORDS, &changed)), Some(vec![1_000, Line::UNMATCHED, 3_000, Line::UNMATCHED]));
    let backwards: Vec<&str> = WORDS.into_iter().rev().collect();
    assert_eq!(matching_lines(&backwards, &timed), None);
    assert_eq!(matching_lines(&WORDS[..1], &timed), None);
    // All in one line, no other can be told from it.
    assert_eq!(matching_lines(&[&WORDS.join(" ")], &timed), None);
    let long = "word ".repeat(4_000);
    assert_eq!(matching_lines(&[&long], &sheet(&[(1_000, &long)])), None);
}

#[test]
fn twelve_words_in_common_are_the_fewest_that_prove_a_song() {
    assert_eq!(starts(matching_lines(&WORDS, &each_second(&WORDS))), Some(vec![1_000, 2_000, 3_000, 4_000]));
    let eleven = [WORDS[0], WORDS[1], WORDS[2], "ten eleven"];
    assert_eq!(matching_lines(&eleven, &each_second(&eleven)), None);
}

#[test]
fn nine_words_in_ten_prove_a_song() {
    let ours = [
        "alpha bravo charlie delta echo",
        "foxtrot golf hotel india juliet",
        "kilo lima mike november oscar",
        "papa quebec romeo sierra tango",
    ];
    let matched = |first: &str| starts(matching_lines(&ours, &each_second(&[first, ours[1], ours[2], ours[3]])));
    assert_eq!(matched("alpha other one delta echo"), Some(vec![Line::UNMATCHED, 2_000, 3_000, 4_000]));
    assert_eq!(matched("alpha other one more echo"), None);
}

#[test]
fn a_line_ends_just_before_the_one_after_its_last_word() {
    // A millisecond apart: each ends the millisecond it starts, and the last never ends.
    let near: Vec<Line> = WORDS.iter().zip(1_000..).map(|(text, ms)| Line::new(ms, text)).collect();
    let ends = matching_lines(&WORDS, &near).map(|lines| lines.iter().map(|line| line.end_ms).collect::<Vec<Option<i64>>>());
    assert_eq!(ends, Some(vec![Some(1_000), Some(1_001), Some(1_002), None]));
    let blank = [WORDS[0], "", WORDS[1], WORDS[2], WORDS[3]];
    assert_eq!(starts(matching_lines(&blank, &each_second(&WORDS))), Some(vec![1_000, Line::UNMATCHED, 2_000, 3_000, 4_000]));
}

#[test]
fn lines_take_their_times_from_the_same_ones_elsewhere() {
    let same = [(10_000, "One two three"), (20_000, "Four five six"), (30_000, "Seven eight nine"), (40_000, "Ten eleven twelve")];
    assert_eq!(retimed_as(&same), Some(vec![10_000, 20_000, 30_000, 40_000]));
    let with_note: Vec<(i64, &str)> = [(5_000, "♪")].into_iter().chain(same).collect();
    assert_eq!(retimed_as(&with_note), retimed_as(&same));
    // Past what a fraction holds to the millisecond, as an exact time needs no estimate.
    let far = [(9_007_199_254_741_993, "One two three four five six"), (9_007_199_254_744_993, "Seven eight nine ten eleven twelve")];
    assert_eq!(retimed_as(&far).map(|starts| [starts[0], starts[2]]), Some([9_007_199_254_741_993, 9_007_199_254_744_993]));
}

#[test]
fn two_lines_sung_as_one_there_split_it_where_the_second_starts() {
    let slip = [(10_000, "One-two three, four five sicks"), (30_000, "Seven eight nine ten eleven twelve")];
    // "four" starts halfway through "onetwothreefourfivesix", and past the last line there it's as far on as the letters say.
    assert_eq!(retimed_as(&slip), Some(vec![10_000, 20_000, 30_000, 42_727]));
}

#[test]
fn a_line_before_the_first_there_is_as_far_before_it() {
    assert_eq!(retimed_as(&[(30_000, "Seven eight nine"), (40_000, "Ten eleven twelve")]), Some(vec![14_285, 22_142, 30_000, 40_000]));
    // Never before the song starts.
    assert_eq!(retimed_as(&[(1_000, "Four five six"), (30_000, "Seven eight nine")]).map(|starts| starts[0]), Some(0));
}

#[test]
fn a_line_there_counts_with_three_fifths_of_its_letters() {
    // "fourfi" of "fourfizzzz" lines up: 6 of its 10 letters, just enough to lend its own time.
    let near =
        |second: &'static str| [(10_000, "One two three"), (25_000, second), (30_000, "Seven eight nine"), (40_000, "Ten eleven twelve")];
    assert_eq!(retimed_as(&near("Four fizzzz")), Some(vec![10_000, 25_000, 30_000, 40_000]));
    assert_eq!(retimed_as(&near("Four fizzzzz")), Some(vec![10_000, 20_000, 30_000, 40_000]));
}

#[test]
fn another_copy_lends_times_once_three_fifths_of_its_lines_line_up() {
    let junk = "Zzzz zzz";
    let three = [(10_000, "One two three"), (15_000, junk), (20_000, "Four five six"), (25_000, junk), (30_000, "Seven eight nine")];
    assert_eq!(retimed_as(&three).map(|starts| starts[..3].to_vec()), Some(vec![10_000, 20_000, 30_000]));
    let two = [(10_000, "One two three"), (15_000, junk), (20_000, junk), (30_000, junk), (40_000, "Ten eleven twelve")];
    assert_eq!(retimed_as(&two), None);
    // A blank line there is no line that fails to line up.
    let blanks = [(10_000, "One two three"), (15_000, ""), (15_000, ""), (15_000, ""), (20_000, "Four five six")];
    assert_eq!(retimed_as(&blanks).map(|starts| starts[..2].to_vec()), Some(vec![10_000, 20_000]));
}

#[test]
fn another_songs_words_lend_no_times() {
    let other = [(10_000, "Yesterday all my troubles"), (20_000, "Seemed so far away"), (30_000, "Now it looks as though")];
    assert_eq!(retimed_as(&other), None);
    assert_eq!(retimed_as(&[]), None);
    assert_eq!(retimed(&["…"], &[String::new()], &sheet(&[(1, "One")]), &["one".to_string()]), None);
    // A single line to time from, or lines out of order in time, which count once.
    assert_eq!(retimed_as(&[(10_000, "One two three four five six seven eight nine ten eleven twelve")]), None);
    assert_eq!(retimed_as(&[(30_000, "One two three"), (20_000, "Four five six"), (10_000, "Seven eight nine")]), None);
}

#[test]
fn two_lines_starting_together_count_once() {
    let together = [(10_000, "One two three"), (20_000, "Four five six"), (20_000, "Seven eight nine"), (40_000, "Ten eleven twelve")];
    // The third is placed by the letters between the second and the last.
    assert_eq!(retimed_as(&together), Some(vec![10_000, 20_000, 28_800, 40_000]));
}

#[test]
fn words_too_long_to_line_up_are_left_as_they_are() {
    let long = "la".repeat(2_500);
    let lines = [long.as_str(), long.as_str()];
    let said = [long.clone(), long.clone()];
    assert_eq!(retimed(&lines, &said, &sheet(&[(1_000, &long), (2_000, &long)]), &said), None);
    let lined_up = |one: usize, other: usize| letters_lined_up(&"a".repeat(one), &"a".repeat(other)).map(|matched| matched.len());
    assert_eq!([lined_up(3_000, 4_000), lined_up(3_001, 4_000), lined_up(3_000, 4_001)], [Some(4_000), None, None]);
}

#[test]
fn of_ways_as_close_the_later_letter_lines_up() {
    let cases: [(&str, &str, &[Option<usize>]); 10] = [
        ("a", "ab", &[Some(0), None]),
        ("ab", "a", &[Some(0)]),
        ("a", "abb", &[Some(0), None, None]),
        ("aa", "a", &[Some(1)]),
        ("a", "aa", &[None, Some(0)]),
        ("ab", "ba", &[None, Some(0)]),
        ("abc", "xy", &[None, None]),
        ("abc", "", &[]),
        ("", "ab", &[None, None]),
        ("abcd", "acd", &[Some(0), Some(2), Some(3)]),
    ];
    for (one, other, matched) in cases {
        assert_eq!(letters_lined_up(one, other).as_deref(), Some(matched), "{one} and {other}");
    }
}

#[test]
fn sounds_are_the_letters_said() {
    assert_eq!(sound("Kin'iro búresu, ō-Shokku!"), "kiniroburesuoshokku");
}

#[test]
fn times_agree_when_the_middle_line_is_close() {
    let rough = [(10_000, "a"), (20_000, "b"), (30_000, "c")];
    let later = |ms: i64| sheet(&rough.map(|(at, text)| (at + ms, text)));
    let agrees = |other: &[Line]| agrees(&sheet(&rough), other, AGREE_MS);
    let limit = AGREE_MS as i64;
    assert_eq!([4_000, limit, limit + 1, 60_000].map(|ms| agrees(&later(ms))), [true, true, false, false]);
    // One far off is a slip in the rough ones.
    assert!(agrees(&sheet(&[(14_000, "a"), (80_000, "b"), (31_000, "c")])));
    assert!(!agrees(&later(0)[..2]) && !super::agrees(&[], &[], AGREE_MS));
}
