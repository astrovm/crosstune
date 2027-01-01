//! The words the finder finds against what the Android app's own finds in the same scenes, and what each step reads in a sheet of
//! words or a page.

use super::borrowed::{AGREE_MS, agrees, matching_lines, sound};
use super::boxes::{genius_boxes, letras_original, without_ads, without_not_words};
use super::follow::{Playing, Point, adjusted, changes, fingerprint, line_at, next_after, with_point, words_sung_by};
use super::gbk_mistake::is_misread;
use super::letter_case::{Casing, as_a_sentence, case_evidence, has_dotless_i, is_in_capitals, needs_sentence_case};
use super::memory::key;
use super::recording::{is_local_file, is_same_album, recording_key, youtube_id};
use super::scripts::{as_japan_writes, romanized_script, script_of};
use super::spacing::Spacing;
use super::tidy::{cleaned, mended};
use super::timed::{lines_of, parse, parse_word_by_word, rushed, usable, with_pauses};
use super::{Finder, FirstLook, Found, Guide, LRCLIB, Line, Lyrics, NETEASE, Waits, Word, borrowed};
use crate::Song;
use crate::entities;
use crate::hangul::romaja;
use crate::json::Json;
use crate::kana::romaji;
use crate::kept::tests::Paper;
use crate::recorded::{self, cell, escaped, flags, list, readings};
use crate::replay::{Replay, compare, differing, read_song, write_song};
use crate::text::{lower, upper};
use crate::web_access::Waiting;
use serde_json::{Value, json};
use std::collections::{BTreeSet, HashMap};
use std::sync::{Arc, Mutex, PoisonError};

/// Whoever knew more in a scene.
struct Told {
    told: Vec<Value>,
    /// How the app reads texts in Japanese and in Chinese, with dictionaries the core doesn't have; none to read them without.
    dictionaries: Option<Dictionaries>,
    /// The texts the file of those doesn't have.
    unread: Mutex<Vec<String>>,
}

#[derive(Clone)]
struct Dictionaries {
    japanese: Arc<HashMap<String, String>>,
    chinese: Arc<HashMap<String, String>>,
}

impl Told {
    fn reading(&self, readings: &HashMap<String, String>, line: &str) -> String {
        readings.get(line).cloned().unwrap_or_else(|| {
            self.unread.lock().unwrap_or_else(PoisonError::into_inner).push(line.to_string());
            String::new()
        })
    }
}

impl Guide for Told {
    fn youtube_song<'a>(&'a self, song: &'a Song) -> Waiting<'a, Option<String>> {
        let asked = write_song(song);
        let told = self.told.iter().find(|told| told["asked"] == asked);
        Box::pin(std::future::ready(told.and_then(|told| told["answer"].as_str()).map(str::to_string)))
    }

    fn japanese(&self, line: &str) -> String {
        self.dictionaries.as_ref().map_or_else(|| romaji(line), |read| self.reading(&read.japanese, line))
    }

    fn chinese(&self, line: &str) -> String {
        self.dictionaries.as_ref().map_or_else(|| line.to_string(), |read| self.reading(&read.chinese, line))
    }
}

fn write(lyrics: &Lyrics) -> Value {
    let found = match lyrics {
        Lyrics::Found(found) => found,
        Lyrics::None => return "none".into(),
        Lyrics::Instrumental => return "instrumental".into(),
        Lyrics::LikelyInstrumental => return "likely_instrumental".into(),
        Lyrics::Unavailable => return "unavailable".into(),
    };
    let line = |line: &Line| {
        let mut written = json!({"ms": line.ms, "text": line.text});
        if let Some(end) = line.end_ms {
            written["end"] = end.into();
        }
        if !line.words.is_empty() {
            written["words"] = line.words.iter().map(|word| json!([word.ms, word.text])).collect();
        }
        written
    };
    let mut written = json!({
        "words": found.words, "marked_instrumental": found.marked_instrumental, "times_borrowed": found.times_borrowed,
        "retry_timing": found.retry_timing, "lines": found.lines.iter().map(line).collect::<Vec<Value>>(),
    });
    if let Some(length) = found.length_ms {
        written["length_ms"] = length.into();
    }
    if let Some(source) = &found.source {
        written["source"] = source.as_str().into();
    }
    written
}

fn read(value: &Value) -> Lyrics {
    let word = |word: &Value| Word { ms: word[0].as_i64().unwrap_or_default(), text: word[1].as_str().unwrap_or_default().to_string() };
    let line = |line: &Value| Line {
        ms: line.whole("ms").unwrap_or_default(),
        text: line.text("text"),
        words: line["words"].as_array().into_iter().flatten().map(word).collect(),
        end_ms: line.whole("end"),
    };
    Lyrics::Found(Found {
        words: value.text("words"),
        lines: value.objects("lines").map(line).collect(),
        length_ms: value.positive("length_ms"),
        source: value["source"].as_str().map(str::to_string),
        marked_instrumental: value["marked_instrumental"] == true,
        times_borrowed: value["times_borrowed"] == true,
        retry_timing: value["retry_timing"] == true,
    })
}

fn version(said: &Value) -> u32 {
    said.as_u64().and_then(|version| u32::try_from(version).ok()).unwrap_or_default()
}

#[test]
fn songs_have_the_words_the_app_finds() -> std::io::Result<()> {
    let read = Dictionaries { japanese: Arc::new(readings("said")?), chinese: Arc::new(readings("pinyin")?) };
    compare("lyrics", find_words(Some(read)))
}

/// The apps have no dictionaries yet. Of all the songs that changes one, whose words in Japanese are timed well only in Latin letters.
#[test]
fn songs_have_the_same_words_without_dictionaries() -> std::io::Result<()> {
    let songs: BTreeSet<String> = differing("lyrics", find_words(None))?.into_iter().map(|(song, _)| song.to_lowercase()).collect();
    assert_eq!(songs, ["asphalt lady", "asphalt lady (2018 remix) (2024 remaster)"].map(str::to_string).into());
    Ok(())
}

/// What the finder finds in a scene.
fn find_words(dictionaries: Option<Dictionaries>) -> impl Fn(&Value, &Arc<Replay>) -> Value + Sync {
    move |scene, web| {
        let given = &scene["given"];
        let told = scene.objects("told").cloned().collect();
        let told = Arc::new(Told { told, dictionaries: dictionaries.clone(), unread: Mutex::default() });
        let waits = Waits {
            service_ms: given["timeout_ms"].as_u64().unwrap_or_default(),
            busy_ms: given["busy_pause_ms"].as_u64().unwrap_or_default(),
            ..Waits::default()
        };
        let mut finder = Finder::new(web.clone(), told.clone(), "test").waiting(waits);
        if !given["kept"].is_null() {
            finder = finder.remembering(Arc::new(Paper::default()));
        }
        // What earlier versions kept, each a version, the song it was for and its words.
        for earlier in given["kept"].as_array().into_iter().flatten() {
            let words = earlier[2].as_str().unwrap_or_default().to_string();
            finder.with_kept(|kept| kept.put(&key(&read_song(&earlier[1]), version(&earlier[0])), words, 0));
        }
        let song = read_song(&given["song"]);
        let found = match scene["ask"].as_str() {
            Some("first_look") => {
                let FirstLook { lyrics, is_final, is_fallback } = web.run(finder.first_look(&song));
                json!({"lyrics": write(&lyrics), "final": is_final, "fallback": is_fallback})
            }
            Some("retimed") => write(&web.run(finder.retimed(&song, read(&given["found"])))),
            _ => write(&web.run(finder.lyrics_of(&song))),
        };
        let entry = |(key, words): (&str, &str)| {
            json!([key, serde_json::from_str(words).ok().filter(Value::is_object).unwrap_or_else(|| Value::from(words))])
        };
        let kept = finder.with_kept(|kept| kept.entries().into_iter().map(entry).collect::<Vec<Value>>());
        let found = kept.map_or(found.clone(), |kept| json!({"found": found, "kept": kept}));
        let unread = std::mem::take(&mut *told.unread.lock().unwrap_or_else(PoisonError::into_inner));
        if unread.is_empty() { found } else { json!({"not in readings.tsv.gz": unread}) }
    }
}

fn sheet(lines: &[Line]) -> Vec<String> {
    let written = lines.iter().map(|line| {
        let words: Vec<String> = line.words.iter().map(|word| format!("{} {}", word.ms, word.text)).collect();
        let end = line.end_ms.map_or("-".to_string(), |end| end.to_string());
        format!("{}|{end}|{}|{}", line.ms, line.text, words.join("|"))
    });
    written.collect()
}

/// `text` with each of its lines as `reads` has it.
fn by_line(text: &str, reads: impl Fn(&str) -> String) -> String {
    lines_of(text).map(reads).collect::<Vec<String>>().join("\n")
}

fn found(words: &str, lines: Vec<Line>, source: &str) -> Found {
    Found { words: words.to_string(), lines, ..Found::from(source) }
}

fn clean_sheet(found: &Found, song: &Song, copies: &[&str]) -> String {
    let copies: Vec<Found> = copies.iter().map(|copy| self::found(copy, Vec::new(), LRCLIB)).collect();
    let clean = cleaned(found, song, &copies);
    list([clean.words].into_iter().chain(sheet(&clean.lines)))
}

fn script_name(script: Option<super::Script>) -> Option<String> {
    script.map(|script| format!("{script:?}").to_uppercase())
}

/// What's read in a song's words as the places that have them send them, timed or not, or in the page that has them, and what they
/// become timed by themselves, two lines sung as one, and with the words after them.
fn sheets(text: &str, next: &str) -> Vec<String> {
    let (timed, by_word, other) = (parse(text), parse_word_by_word(text), parse(next));
    let best = if by_word.is_empty() { timed.clone() } else { by_word.clone() };
    let sung: Vec<&str> = best.iter().map(|line| line.text.as_str()).collect();
    let lines = if sung.is_empty() { lines_of(text).collect() } else { sung };
    let pairs: Vec<String> = lines.chunks(2).map(|pair| pair.join(" ")).collect();
    let pairs: Vec<&str> = pairs.iter().map(String::as_str).collect();
    let halves: Vec<&str> = lines.iter().flat_map(|line| line.split(", ")).collect();
    let last = other.last().map(|line| line.ms);
    let length = |ms: Option<i64>| ms.and_then(|ms| u64::try_from(ms).ok());
    let song = Song {
        length_ms: length(best.last().map(|line| line.ms)),
        album: lines.last().map(|line| format!("{line} (Instrumentals)")),
        url: Some(text.to_string()),
        ..Song::new(lines[0], lines.get(1).copied().unwrap_or_default())
    };
    let player = Song { recording_id: Some(format!("app:{text}")), ..Song::new("", "") };
    let sounds = |lines: &[&str]| lines.iter().map(|line| sound(line)).collect::<Vec<String>>();
    let theirs: Vec<&str> = other.iter().map(|line| line.text.as_str()).collect();
    let retimed = |lines: &[&str], other: &[Line], said: &[&str]| {
        list(sheet(&borrowed::retimed(lines, &sounds(lines), other, &sounds(said)).unwrap_or_default()))
    };
    let capitals = |words: &str| words.chars().map(upper).collect::<String>();
    let words = lines.join("\n");
    let shouted = best.iter().map(|line| Line {
        text: capitals(&line.text),
        words: line.words.iter().map(|word| Word { ms: word.ms, text: capitals(&word.text) }).collect(),
        ..line.clone()
    });
    let shouted = Found { words: capitals(&words), lines: shouted.collect(), ..Found::default() };
    let spaceless: Vec<String> =
        lines.iter().enumerate().map(|(at, line)| if at % 2 == 0 { line.replace(' ', "") } else { (*line).to_string() }).collect();
    let spaceless = spaceless.join("\n");
    let copy = format!("{text}\n");
    let points = best
        .iter()
        .zip(&other)
        .fold(Vec::new(), |points: Vec<Point>, (line, heard)| with_point(&points, Point { line_ms: line.ms, song_ms: heard.ms }));
    let longer = Playing { pace: 1.02, length_ms: length(last), take_ms: length(best.last().map(|line| line.ms + 9_000)) };
    let lit = changes(&best);
    let places = best.iter().flat_map(|line| [line.ms, line.end_ms.unwrap_or(line.ms), line.ms + 700]);
    let shown = places.map(|at| {
        let line = line_at(&best, at).map_or("-1".to_string(), |line| line.to_string());
        let then = next_after(&lit, at).map_or("null".to_string(), |then| then.to_string());
        format!("{line} {then} {}", best.iter().map(|line| words_sung_by(&line.words, at)).sum::<usize>())
    });
    let said = [
        rushed(&best),
        usable(&best, None),
        usable(&best, last),
        is_in_capitals(text),
        needs_sentence_case(text),
        is_misread(text),
        is_local_file(&song),
        is_local_file(&player),
        is_same_album(text, next),
        agrees(&best, &other, AGREE_MS),
        agrees(&best, &other, 1_500),
    ];
    let own = |answer: &str| cell(Some(answer), text);
    vec![
        escaped(text),
        list(sheet(&timed)),
        list(sheet(&by_word)),
        list(sheet(&with_pauses(best.clone()))),
        flags(&said),
        cell(script_name(romanized_script(text)).as_deref(), text),
        cell(script_name(script_of(lines_of(text))).as_deref(), text),
        own(&romaja(text)),
        own(&by_line(text, as_japan_writes)),
        own(&sound(text)),
        own(&by_line(text, mended)),
        own(&by_line(text, |line| as_a_sentence(line, has_dotless_i(text)).into_iter().collect())),
        own(&case_evidence(text)),
        own(&Casing::new(&[text.to_string(), next.to_string()]).applied(&text.chars().map(lower).collect::<String>())),
        own(&Spacing::new([text, &copy, &spaceless]).applied(&spaceless)),
        clean_sheet(&found(&words, best.clone(), LRCLIB), &song, &[next]),
        clean_sheet(&found(&words, best.clone(), NETEASE), &song, &[]),
        clean_sheet(&shouted, &song, &[text]),
        retimed(&pairs, &best, &lines),
        retimed(&lines, &other, &theirs),
        list(sheet(&matching_lines(&halves, &best).unwrap_or_default())),
        own(&fingerprint(&best)),
        list(points.iter().map(|point| format!("{} {}", point.line_ms, point.song_ms))),
        list(sheet(&adjusted(&best, &points, &Playing::default()))),
        list(sheet(&adjusted(&best, &points, &longer))),
        list(lit.iter().map(i64::to_string)),
        list(shown),
        own(&recording_key(&song)),
        cell(youtube_id(&song).as_deref(), text),
        own(&entities::read(text)),
        cell(letras_original(text), text),
        own(&without_ads(text)),
        own(&without_not_words(text)),
        list(genius_boxes(text).into_iter().map(str::to_string)),
    ]
}

#[test]
fn sheets_of_words_are_read_as_the_app_reads_them() -> std::io::Result<()> {
    recorded::compare("sheets", sheets)
}
