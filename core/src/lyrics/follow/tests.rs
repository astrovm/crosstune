use super::*;

fn line(ms: i64, text: &str) -> Line {
    Line::new(ms, text)
}

fn lines() -> Vec<Line> {
    vec![line(10_000, "One"), line(20_000, "Two"), line(30_000, "Three"), line(40_000, "Four")]
}

/// A line timed word by word, with its end.
fn last_words(ms: i64, second_ms: i64, end_ms: i64) -> Line {
    let words = vec![Word { ms, text: "Last ".to_string() }, Word { ms: second_ms, text: "words".to_string() }];
    Line { words, end_ms: Some(end_ms), ..line(ms, "Last words") }
}

fn points(of: &[(i64, i64)]) -> Vec<Point> {
    of.iter().map(|&(line_ms, song_ms)| Point { line_ms, song_ms }).collect()
}

fn starts(lines: &[Line]) -> Vec<i64> {
    lines.iter().map(|line| line.ms).collect()
}

fn playing(length_ms: u64, take_ms: u64) -> Playing {
    Playing { length_ms: Some(length_ms), take_ms: Some(take_ms), ..Playing::default() }
}

#[test]
fn a_line_is_lit_until_the_next() {
    let lines = lines();
    assert_eq!([0, 9_999, 10_000, 19_999, 20_000, 500_000].map(|ms| line_at(&lines, ms)), [None, None, Some(0), Some(0), Some(1), Some(3)]);
    assert_eq!(line_at(&[], 10_000), None);
    assert_eq!(changes(&lines), [10_000, 20_000, 30_000, 40_000]);
}

#[test]
fn a_line_goes_dark_at_its_end_only_before_one_with_no_time() {
    let unknown = line(Line::UNMATCHED, "Who knows when");
    let lines =
        [last_words(10_000, 10_500, 12_000), last_words(20_000, 20_500, 22_000), unknown.clone(), last_words(40_000, 40_500, 42_000)];
    let lit = |ms: i64| line_at(&lines[..3], ms);
    assert_eq!([12_001, 22_000, 22_001].map(lit), [Some(0), Some(1), None]);
    assert_eq!(changes(&lines), [10_000, 20_000, 22_001, 40_000]);
    // With no end of its own there's no telling when it's over.
    assert_eq!(changes(&[line(10_000, "One"), unknown]), [10_000]);
}

#[test]
fn a_word_is_sung_from_its_time_on() {
    let words = last_words(10_000, 10_500, 12_000).words;
    assert_eq!([9_999, 10_000, 10_499, 10_500].map(|ms| words_sung_by(&words, ms)), [0, 1, 1, 2]);
}

#[test]
fn the_next_change_is_the_nearest_after_now() {
    let times = [30_000, 10_000, 20_000];
    assert_eq!([0, 10_000, 19_999, 30_000].map(|ms| next_after(&times, ms)), [Some(10_000), Some(20_000), Some(20_000), None]);
}

#[test]
fn a_clock_goes_on_only_while_the_song_does() {
    let clock = Clock { position_ms: 5_000, at_ms: 1_000_000, speed: 1.5, playing: true };
    assert_eq!([1_000_000, 1_002_000, 999_000].map(|now| clock.position_at(now)), [5_000, 8_000, 3_500]);
    assert_eq!(clock.until_next(1_002_000, &[8_000, 11_000]), Some(2_000));
    // It never wakes before the change, nor at once again and again.
    assert_eq!(clock.until_next(1_002_000, &[8_001]), Some(1));
    assert_eq!(clock.until_next(1_002_000, &[8_002]), Some(2));
    assert_eq!(clock.until_next(1_002_000, &[8_000]), None);
    let paused = Clock { playing: false, ..clock };
    assert_eq!((paused.position_at(1_002_000), paused.until_next(1_002_000, &[8_000])), (5_000, None));
    let stuck = Clock { speed: 0.0, ..clock };
    assert_eq!((stuck.position_at(1_002_000), stuck.until_next(1_002_000, &[8_000])), (5_000, None));
    let crawling = Clock { speed: 1e-300, ..clock };
    assert_eq!(crawling.until_next(1_000_000, &[8_000]), Some(3_600_000));
    // A speed or a place no song has leads past either end.
    let hurried = Clock { speed: f64::MAX, ..clock };
    assert_eq!((hurried.position_at(1_000_001), hurried.until_next(1_000_001, &[8_000])), (i64::MAX, None));
    assert_eq!((hurried.position_at(i64::MIN), hurried.until_next(999_999, &[i64::MAX])), (i64::MIN + 5_000, Some(1)));
}

#[test]
fn lines_with_none_put_in_time_stay_as_found() {
    assert_eq!(adjusted(&lines(), &[], &playing(30_000, 60_000)), lines());
    assert_eq!(time_of(12_345, &[], 0.5), 12_345);
}

#[test]
fn one_line_put_in_time_moves_them_all() {
    let moved = |song_ms: i64| starts(&adjusted(&lines(), &points(&[(20_000, song_ms)]), &Playing::default()));
    assert_eq!(moved(23_000), [13_000, 23_000, 33_000, 43_000]);
    assert_eq!(moved(18_000), [8_000, 18_000, 28_000, 38_000]);
}

#[test]
fn a_line_moves_with_its_words_and_one_with_no_time_stays() {
    let sheet = [last_words(20_000, 20_500, 21_000), line(Line::UNMATCHED, "Who knows when")];
    let moved = adjusted(&sheet, &points(&[(20_000, 23_000)]), &Playing::default());
    assert_eq!(moved, [last_words(23_000, 23_500, 24_000), sheet[1].clone()]);
}

#[test]
fn a_longer_takes_ending_is_not_brought_into_the_recording() {
    let sheet = [line(10_000, "One"), line(20_000, "Two"), line(30_000, "Three"), last_words(40_000, 40_500, 41_000)];
    let earlier = points(&[(20_000, 10_000)]);
    // The words' take is 60 s: moved 10 s earlier it still ends 20 s past this 30 s recording.
    let limited = adjusted(&sheet, &earlier, &playing(30_000, 60_000));
    assert_eq!((starts(&limited), &limited[3]), (vec![0, 10_000, 30_000, 40_000], &sheet[3]));
    // A known faster recording can place the ending before its own end without an offset's guess.
    let last = |points: &[Point], playing: Playing| adjusted(&sheet, points, &playing)[3].ms;
    assert_eq!(last(&earlier, Playing { pace: 0.5, ..playing(30_000, 60_000) }), 20_000);
    // Moving later never brings an impossible time into the recording.
    assert_eq!(last(&points(&[(20_000, 30_000)]), playing(30_000, 60_000)), 50_000);
    // One heard there is there, and the last before the end still follows the correction.
    assert_eq!(
        starts(&adjusted(&sheet, &points(&[(20_000, 10_000), (40_000, 20_000)]), &playing(30_000, 60_000))),
        [0, 10_000, 15_000, 20_000]
    );
    assert_eq!(starts(&adjusted(&[line(29_999, "Before the end")], &earlier, &playing(30_000, 60_000))), [19_999]);
    // A take longer only by where its words start ends with the recording, give or take a copy's rounding.
    assert_eq!([41_000, 43_000, 43_001].map(|take| last(&earlier, playing(30_000, take))), [30_000, 30_000, 40_000]);
    // Not knowing either length, there's no telling it has a stretch this recording doesn't.
    assert_eq!(last(&earlier, Playing { take_ms: None, ..playing(30_000, 60_000) }), 30_000);
    assert_eq!(last(&earlier, Playing { length_ms: None, ..playing(30_000, 60_000) }), 30_000);
}

#[test]
fn a_line_past_a_slower_recordings_end_stays_past_it() {
    // At 1.05 the line at 300 s is sung at 315 s, past this 309 s recording; heard 10 s earlier, it'd land at 300 s, inside it.
    let slower = Playing { pace: 1.05, ..playing(309_000, 477_000) };
    let kept = adjusted(&[last_words(300_000, 302_000, 304_000)], &points(&[(100_000, 90_000)]), &slower);
    assert_eq!(kept, [last_words(315_000, 317_100, 319_200)]);
    // A correction that leaves the line where it was still moves its words.
    let sheet = [last_words(250_000, 251_000, 252_000)];
    let corrected = adjusted(&sheet, &points(&[(0, 5_000), (100_000, 103_000)]), &playing(240_000, 300_000));
    assert_eq!(corrected, [last_words(250_000, 250_980, 251_960)]);
}

#[test]
fn between_two_lines_put_in_time_the_others_stretch_to_fit() {
    // "One" is right, "Three" came 10 seconds later: "Two" falls halfway, past "Three" all move by 10.
    let stretched = adjusted(&lines(), &points(&[(10_000, 10_000), (30_000, 40_000)]), &Playing::default());
    assert_eq!(starts(&stretched), [10_000, 25_000, 40_000, 50_000]);
    assert_eq!(time_of(5_000, &points(&[(10_000, 7_000), (30_000, 40_000)]), 1.0), 2_000);
}

#[test]
fn past_the_lines_put_in_time_the_others_go_on_at_their_pace() {
    let at = |line_ms: i64, of: &[(i64, i64)]| time_of(line_ms, &points(of), 1.0);
    // Timed for a take sung 5% slower: each line heard a little off, but along one pace.
    let slower = [(10_000, 13_100), (20_000, 22_400), (40_000, 41_600)];
    assert_eq!([20_000, 60_000, 0].map(|ms| at(ms, &slower)), [22_400, 60_585, 3_500]);
    // Just past the last, where the pace would put it before that one, it stays after it; and just as well before the first.
    assert_eq!(at(40_100, &[(10_000, 10_000), (20_000, 19_000), (40_000, 41_000)]), 41_000);
    assert_eq!(at(9_900, &[(10_000, 10_000), (30_000, 32_000), (40_000, 41_000)]), 10_000);
    // The first one isn't moved by the pace.
    assert_eq!(at(0, &[(0, 1_000), (100_000, 101_000), (200_000, 207_000)]), 1_000);
    // So far off a pace it's lines timed out of place: past the last, they keep to it.
    assert_eq!(at(40_100, &[(10_000, 10_000), (20_000, 20_000), (40_000, 41_600)]), 41_700);
    // Too close together to tell a pace, they keep to the nearest.
    assert_eq!(at(50_000, &[(30_000, 30_000), (40_000, 41_600)]), 51_600);
}

#[test]
fn lines_must_drift_a_second_to_tell_a_pace() {
    let at = |line_ms: i64, of: &[(i64, i64)]| time_of(line_ms, &points(of), 1.0);
    assert_eq!(at(55_000, &[(10_000, 10_000), (35_000, 36_000)]), 56_800);
    assert_eq!(at(52_000, &[(10_000, 10_000), (42_000, 43_000)]), 53_312);
    assert_eq!(at(55_000, &[(10_000, 10_000), (35_000, 35_900)]), 55_900);
    // Only a pace of 0 lets the lines lie along exactly 0.05 of it to the last bit; any other is off by one.
    assert_eq!([2_000, 2_002].map(|song_ms| time_of(80_000, &points(&[(0, 0), (40_000, song_ms)]), 0.0)), [4_000, 2_002]);
}

#[test]
fn a_recording_known_to_play_faster_goes_on_at_its_pace() {
    // Bizarre Love Triangle's upload plays 3.5% faster than the release its words are timed for.
    let pace = 1.0 / 1.035;
    let at = |line_ms: i64, of: &[(i64, i64)]| time_of(line_ms, &points(of), pace);
    let paced = |ms: f64| (ms * pace) as i64;
    assert_eq!(at(130_000, &[(30_000, 50_000)]), 50_000 + paced(100_000.0));
    assert_eq!(at(10_000, &[(30_000, 50_000)]), 50_000 - paced(20_000.0));
    // As it is with lines too close together to tell a pace of their own.
    assert_eq!(at(50_000, &[(30_000, 30_000), (40_000, 41_600)]), 41_600 + paced(10_000.0));
    // Lines drifting from it far enough to tell, at a pace near it, go on at their own: they were heard.
    assert_eq!(at(70_000, &[(10_000, 10_000), (60_000, 60_000)]), 70_000);
    // Further from it than a take is sung, they were heard a little off, and it goes on at the known pace.
    assert_eq!(at(55_000, &[(10_000, 10_000), (35_000, 36_000)]), 36_000 + paced(20_000.0));
    // Between two lines put in time they still stretch to fit.
    assert_eq!(at(20_000, &[(10_000, 10_000), (30_000, 40_000)]), 25_000);
}

#[test]
fn lines_heard_a_little_off_do_not_stretch_the_rest() {
    // Tell It to My Heart's first minute, heard: its last line, two and a half minutes on, is as far off as the last heard.
    let heard = points(&[(18_550, 18_530), (26_680, 26_450), (49_450, 48_940), (59_470, 58_870)]);
    assert_eq!(time_of(214_150, &heard, 1.0), 213_550);
}

#[test]
fn a_line_put_in_time_replaces_what_it_contradicts() {
    let with = |of: &[(i64, i64)], line_ms: i64, song_ms: i64| with_point(&points(of), Point { line_ms, song_ms });
    assert_eq!(with(&[(20_000, 23_000)], 40_000, 45_000), points(&[(20_000, 23_000), (40_000, 45_000)]));
    // The same line again: the newer one counts.
    assert_eq!(with(&[(20_000, 23_000), (40_000, 45_000)], 20_000, 21_000), points(&[(20_000, 21_000), (40_000, 45_000)]));
    // "Three" heard after where "Four" was put: "Four" goes, so the words keep their order. "One" after "Two": "Two" goes.
    assert_eq!(with(&[(20_000, 21_000), (40_000, 45_000)], 30_000, 46_000), points(&[(20_000, 21_000), (30_000, 46_000)]));
    assert_eq!(with(&[(20_000, 21_000), (30_000, 46_000)], 10_000, 22_000), points(&[(10_000, 22_000), (30_000, 46_000)]));
    // Two lines heard at the same moment are in no order at all.
    assert_eq!(with(&[(10_000, 22_000)], 20_000, 22_000), points(&[(20_000, 22_000)]));
    assert_eq!(with(&[(20_000, 22_000)], 10_000, 22_000), points(&[(10_000, 22_000)]));
}

#[test]
fn a_slip_of_the_finger_changes_nothing() {
    let heard = [(10_000, 10_000), (20_000, 20_000), (40_000, 40_000)];
    // Heard 2.6 s off where those around it agree it is, and 2.5 s off, which it may be.
    assert_eq!(with_point(&points(&heard), Point { line_ms: 30_000, song_ms: 32_501 }), points(&heard));
    let near = with_point(&points(&heard), Point { line_ms: 30_000, song_ms: 32_500 });
    assert_eq!(near, points(&[heard[0], heard[1], (30_000, 32_500), heard[2]]));
    // The ends need the next two to agree, and so does any other: lines further apart than that tell nothing of it.
    assert_eq!(
        without_slips(&points(&[(10_000, 20_000), (30_000, 30_000), (40_000, 40_000)])),
        points(&[(30_000, 30_000), (40_000, 40_000)])
    );
    assert_eq!(
        without_slips(&points(&[(10_000, 10_000), (20_000, 20_000), (40_000, 50_000)])),
        points(&[(10_000, 10_000), (20_000, 20_000)])
    );
    let apart = |song_ms: i64| without_slips(&points(&[(10_000, 10_000), (20_000, 26_000), (40_000, song_ms)])).len();
    assert_eq!([41_500, 41_501].map(apart), [2, 3]);
    let alone = points(&[(10_000, 10_000), (20_000, 90_000)]);
    assert_eq!(without_slips(&alone), alone);
}

#[test]
fn a_fingerprint_tells_words_and_their_times() {
    // As the Android app and the extension have them.
    assert_eq!(fingerprint(&[]), "0");
    let told = [fingerprint(&lines()), fingerprint(&lines()[..3]), fingerprint(&[line(10_001, "One")])];
    assert!(told[0] != told[1] && told[1] != told[2], "{told:?}");
}
