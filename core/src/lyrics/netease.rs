//! What NetEase says of a song, and what its contributors add to the words: credits, a heading, notes, parts' names.

use super::gbk_mistake::is_misread;
use super::scripts::has_latin;
use super::spelling::{TOO_MANY_MARKS, with_letters_of};
use super::timed::{could_be_sung, is_timed, lines_of, parse, parse_word_by_word, with_pauses};
use super::{Found, Line, Lyrics, NETEASE};
use crate::Song;
use crate::json::Json as _;
use crate::names::{artists, bare_title, narrow_name};
use crate::pattern::{Pattern, caseless, pattern};
use crate::phone::HAN;
use crate::text::{is_digit, is_letter, length, normalize, starts_with_word, trim};
use serde_json::Value;
use std::cmp::Reverse;
use std::sync::LazyLock;

/// What it writes for a song without words: "pure music, please enjoy".
const INSTRUMENTAL: &str = "纯音乐，请欣赏";
/// How quick a word it times is, at most, to be no singing; all of a song's opening credits and headings are, in its word-by-word
/// words.
const MOMENT_MS_A_WORD: i64 = 150;

/// A credit line: who wrote, composed, arranged, produced or published it, in Chinese, Japanese or English: "SP：…". A Chinese label
/// of two characters or more needs no colon: "编曲 Someone".
static CREDIT: LazyLock<Pattern> = LazyLock::new(|| {
    let labels = "作词|作詞|作曲|编曲|編曲|制作人|製作人";
    caseless(&format!(r"^\s*(?:(?:{labels})\s+\S|(?:{labels}|词|詞|曲|Lyricist|Lyrics|Composer|Arranger|Producer|OP|SP)\s*[:：])"))
});
/// What a contributor ends a song with, not sung: "END", "THE END", "music...".
static CLOSING_FILLER: LazyLock<Pattern> = LazyLock::new(|| caseless(r"(?:the\s+)?end\.?|music\s*(?:\.{2,}|…)"));
/// A note under a heading, not sung: wholly in brackets, "（Some Writer / Another）", or who it's by, "BY SOMEONE".
static HEADING_NOTE: LazyLock<Pattern> = LazyLock::new(|| caseless(r"(?:[（(\[].*[）)\]]|by\s+\S.*)"));
/// A year, as after the artist under a heading: "The Band（1972）".
static YEAR: LazyLock<Pattern> = LazyLock::new(|| pattern(r"(?:19|20)\d\d"));
/// A credit some songs open with, a short label and who: "Producers: …", "Writers：…", "母帯工程師：…".
static OPENING_CREDIT: LazyLock<Pattern> = LazyLock::new(|| pattern(r"^([^:：]{1,40}?)\s*[:：]\s*\S"));
/// A credit some songs close with, a part and who played it: "Bass Guitar : John Deacon", "贝斯：Someone".
static CLOSING_CREDIT: LazyLock<Pattern> = LazyLock::new(|| pattern(r"^([^:：]{1,60})\s*[:：]\s*\S"));
/// Where it was made, or who published it, which can come among those credits: "Recorded at Rockfield Studio, …".
static STUDIO: LazyLock<Pattern> = LazyLock::new(|| caseless(r"^(?:(?:Recorded|Mixed|Mastered)\b[^:：]*\bat|Published by)\b"));
/// Who sings a line, in a duet's words, rather than who played on it: "Male : …", "Chorus : …".
static SUNG_PART: LazyLock<Pattern> =
    LazyLock::new(|| caseless(r"(?:male|female|both|all|verse|chorus|hook|bridge|rap|intro|outro|pre-?chorus|男|女|合)(?:\s*\d+)?"));
/// A line an intro or an outro is filled with, not sung: the song's name, "♪Artist - Song", or a dash.
static FILLER: LazyLock<Pattern> = LazyLock::new(|| pattern(r"(?:♪.*\s[-–]\s.*|[-–—]+)"));
/// A part's name, which some contributors head each part with: "[Verse 1]", "[Chorus: Drake]".
static PART: LazyLock<Pattern> =
    LazyLock::new(|| caseless(r"\[(?:intro|verse|pre-?chorus|chorus|post-?chorus|hook|bridge|interlude|refrain|outro)\b[^\]]*\]"));
/// A line that's only a guest's credit: "（feat. Dwele）", "ft. Someone".
static GUEST_CREDIT: LazyLock<Pattern> = LazyLock::new(|| caseless(r"\s*+[(（\[]?\s*+(?:feat\.?|ft\.?|featuring)\s[^)）\]]++[)）\]]?\s*+"));
/// A tag of the LRC format on a line of its own, as "[ar: Artist]" or "[artist: Artist [live]]", which names, and isn't sung. Only
/// those, and only alone: "[Chorus: Ana]" opens a line that is, and so does a tag with words after it.
static LRC_TAG: LazyLock<Pattern> = LazyLock::new(|| {
    caseless(concat!(
        r"\s*\[(?:ar|ti|al|au|by|re|ve|la|id|length|offset|tool|#|artist|artiste|title|titre|album|author)\s*:",
        r"[^\[\]]*+(?:\[[^\[\]]*+\][^\[\]]*+)*+\]\s*"
    ))
});
/// What a heading may say besides the names.
const HEADING_WORDS: [&str; 7] = ["lyrics", "explicit", "featuring", "feat", "ft", "and", "the"];
/// The brackets a line uses, in matching pairs.
const BRACKETS: [(char, char); 4] = [('(', ')'), ('[', ']'), ('（', '）'), ('【', '】')];

/// A line of its plain timed sheet, and when it's sung, when it says.
pub(super) struct Written {
    pub(super) text: String,
    pub(super) ms: Option<i64>,
}

impl AsRef<str> for Written {
    fn as_ref(&self) -> &str {
        &self.text
    }
}

/// What its answer about one recording's words says.
pub(super) fn read(answer: &Value, song: &Song, length_ms: Option<u64>) -> Lyrics {
    let said = |kind: &str| answer[kind].filled("lyric").unwrap_or_default();
    let (lrc, by_word) = (said("lrc"), said("yrc"));
    // It flags an instrumental itself, and its note takes the words' place. Its credits go on to name the players, so they're not
    // looked at once it says so.
    if answer.is("pureMusic") || lrc.contains(INSTRUMENTAL) {
        return Lyrics::Instrumental;
    }
    let mut sheets = [word_by_word(by_word, lrc, song), line_by_line(lrc, song)].into_iter().flatten().peekable();
    let has_none = sheets.peek().is_none();
    // More words than any song has are no song's.
    let mut sung =
        sheets.filter(|found| !is_misread(&found.words) && could_be_sung(&found.words)).map(|found| Found { length_ms, ..found });
    match sung.next() {
        // One sung past the song's end, as another recording's is, gives way to one that isn't.
        Some(first) if first.is_timed_for(song.length_ms) => Lyrics::Found(first),
        Some(first) => Lyrics::Found(sung.find(|found| !found.lines.is_empty() && found.is_timed_for(song.length_ms)).unwrap_or(first)),
        // A mark such as "[Instrumental]" and nothing sung is an instrumental. Words it keeps garbled are none, so another site's are
        // looked for, even when a mark is among them.
        None if has_none && has_instrumental_mark(lrc, by_word) => Lyrics::Instrumental,
        None => Lyrics::None,
    }
}

/// Words timed word by word, spelled as `lrc` spells them, without credits; none when it hasn't them so.
fn word_by_word(yrc: &str, lrc: &str, song: &Song) -> Option<Found> {
    let lines = without_opening_moments(without_extras(parse_word_by_word(yrc), song));
    if lines.is_empty() {
        return None;
    }
    let spelled: Vec<&str> = lines_of(lrc).filter(|line| !TOO_MANY_MARKS.is_in(line)).collect();
    let mut sung = written_lines(&spelled.join("\n"), song);
    sung.retain(|line| !LRC_TAG.is_all(&line.text));
    let lines = with_letters_of(lines, &sung);
    Some(Found { words: joined(&lines), lines, ..Found::from(NETEASE) })
}

/// The words of its plain sheet, without the credits, such as "作词 : …", it puts first or last; none for none.
fn line_by_line(lrc: &str, song: &Song) -> Option<Found> {
    let words = trim(&joined(&written_lines(lrc, song))).to_string();
    let lines = with_pauses(without_extras(parse(lrc), song));
    (!words.is_empty()).then(|| Found { words, lines, ..Found::from(NETEASE) })
}

/// The lines sung, without its tags and credits: those with timings, or all when none has one.
fn written_lines(lrc: &str, song: &Song) -> Vec<Written> {
    let lines = if lines_of(lrc).any(is_timed) {
        parse(lrc).into_iter().map(|line| Written { text: line.text, ms: Some(line.ms) }).collect()
    } else {
        lines_of(lrc).map(|line| Written { text: line.to_string(), ms: None }).collect()
    };
    without_extras(lines, song)
}

fn joined<T: AsRef<str>>(lines: &[T]) -> String {
    lines.iter().map(AsRef::as_ref).collect::<Vec<&str>>().join("\n")
}

fn has_instrumental_mark(lrc: &str, yrc: &str) -> bool {
    let timed = parse(lrc);
    let has_mark = if timed.is_empty() { marks_instrumental(lrc) } else { timed.iter().any(|line| is_instrumental_mark(&line.text)) };
    has_mark || parse_word_by_word(yrc).iter().any(|line| is_instrumental_mark(&line.text))
}

/// Whether one of the lines only marks an instrumental.
pub(super) fn marks_instrumental(words: &str) -> bool {
    lines_of(words).any(is_instrumental_mark)
}

/// A line that only marks an instrumental stretch, in either case, optionally inside one pair of brackets: "[Instrumental]",
/// "（instrumental）". A sung line that merely says the word stays.
fn is_instrumental_mark(line: &str) -> bool {
    let is_word = |text: &str| starts_with_word(text, "instrumental") == Some(text.len());
    let text = trim(line);
    let inside = BRACKETS.iter().find_map(|(open, close)| text.strip_prefix(*open)?.strip_suffix(*close));
    is_word(text) || inside.is_some_and(|inside| is_word(trim(inside)))
}

/// The lines without all that contributors add to a song's words: credits, a heading, notes, parts' names and an instrumental mark.
pub(super) fn without_extras<T: AsRef<str>>(mut lines: Vec<T>, song: &Song) -> Vec<T> {
    lines.retain(|line| !CREDIT.is_in(line.as_ref()) && !is_instrumental_mark(line.as_ref()));
    let trimmed: Vec<&str> = lines.iter().map(|line| trim(line.as_ref())).collect();
    let from = opening_lines(&trimmed, song);
    let sung = &trimmed[from..];
    let sung = &sung[..before_closing_credits(sung)];
    let sung = &sung[..before_closing_heading(sung, song)];
    let notes = notes_in(sung);
    lines.into_iter().skip(from).zip(notes).filter(|(_, is_note)| !is_note).map(|(line, _)| line).collect()
}

/// How many lines some songs open with before anything sung: credits in any language, and the song's name and its artist's, one on
/// each line, with more credits after them. A sung line that looks like a credit, "Me : still here", only comes after something sung.
fn opening_lines(lines: &[&str], song: &Song) -> usize {
    let credits = after_credits(lines, 0);
    after_credits(lines, credits + heading_lines(&lines[credits..], song))
}

/// Where the credits from `from` on end: blank lines and "Label: name", with a label that isn't a sung part.
fn after_credits(lines: &[&str], from: usize) -> usize {
    from + lines[from..].iter().take_while(|line| is_opening_credit(line)).count()
}

/// What a credit's label says, the part before its colon.
fn label<'l>(credit: &Pattern, line: &'l str) -> Option<&'l str> {
    let place = credit.groups_from(line, 0)?.get(1)?.clone()?;
    Some(trim(&line[place]))
}

fn is_opening_credit(line: &str) -> bool {
    let is_label = |label: &str| label.contains(is_letter) && !SUNG_PART.is_all(label) && label.split(' ').count() <= 3;
    line.is_empty() || label(&OPENING_CREDIT, line).is_some_and(is_label)
}

/// `text` as a heading's names are compared, as a credit is read: narrow and without signs, so a wide "Ｈｉｒｏｋｏ Ｍｉｔａ" is
/// "Hiroko Mita", "℃-ute" is "ute" and "Song™" is "Song", on either side.
fn name_key(text: &str) -> String {
    normalize(&narrow_name(text))
}

/// The song's name without what the store adds to it: "Let Down" for "Let Down (Remastered)". Narrowed before its tag goes, so a tag
/// in wide brackets, "（Ｌｉｖｅ）", goes too.
fn bare_key(song: &Song) -> String {
    name_key(&bare_title(&narrow_name(&song.title)))
}

/// How many of the first lines are a heading, none when they open with none: the name then the artist, or the other way round; a
/// whole heading line; or the artist alone. The name alone only with credits or a note under it, as a song may open with its name.
fn heading_lines(lines: &[&str], song: &Song) -> usize {
    let Some(first) = lines.first() else { return 0 };
    let titles = [name_key(&song.title), bare_key(song)];
    let artist = name_key(&song.artist);
    let mut written = lines.iter().enumerate().filter(|(_, line)| !line.is_empty()).map(|(at, line)| (at, name_key(line)));
    let (one, two) = (written.next(), written.next());
    if let (Some((_, one)), Some((at, two))) = (one, two)
        && titles.iter().any(|title| *title == one && artist == two || *title == two && artist == one)
    {
        return at + 1;
    }
    if is_heading(first, song) {
        // A guest, under it: "（feat. Dwele）".
        return 1 + lines[1..].iter().take_while(|line| GUEST_CREDIT.is_all(line)).count();
    }
    let first = name_key(first);
    // The artist alone: a song may open with its own name, but not with its singer's.
    if first == artist {
        1
    } else if titles.contains(&first) {
        title_alone_lines(lines, &artist)
    } else {
        0
    }
}

/// How many lines the song's name alone, the first of `lines`, heads them with: none unless credits or a note under it make it a
/// heading.
fn title_alone_lines(lines: &[&str], artist: &str) -> usize {
    let is_note = |line: &str| HEADING_NOTE.is_all(line) || YEAR.is_in(line) && !artist.is_empty() && name_key(line).contains(artist);
    let Some(next) = lines.iter().skip(1).position(|line| !line.is_empty()) else { return 0 };
    if !is_opening_credit(lines[next + 1]) && !is_note(lines[next + 1]) {
        return 0;
    }
    1 + lines[1..].iter().take_while(|line| line.is_empty() || is_note(line)).count()
}

/// Where the lines end before a heading or a filler a contributor ends a song with: "END", or the names again.
fn before_closing_heading(lines: &[&str], song: &Song) -> usize {
    let mut end = lines.len();
    while let Some(last) = lines[..end].iter().rposition(|line| !line.is_empty()) {
        if !CLOSING_FILLER.is_all(lines[last]) && !is_heading(lines[last], song) {
            break;
        }
        end = last;
    }
    end
}

/// Whether a line is only the song's name and its artist's, as a heading, with what contributors write around them: their names in
/// Chinese, guests, "lyrics" and "Explicit", spaced or not, brackets closed or not. "Leif Erikson （夫·埃里克森）-Interpol （国际刑警
/// 乐队）", "Kanye West - Flashing Lights lyrics", "MeAcostumbre（feat.BadBunny（我习惯了（Explicit-Arcangel/BadBunny（坏痞兔", "晴天 -
/// 周杰伦 (Jay Chou)".
fn is_heading(line: &str, song: &Song) -> bool {
    let title = bare_key(song);
    let artists = artists(&song.artist);
    let mut said = vec![title.clone()];
    said.extend(artists.iter().cloned());
    let mut rest = name_key(&without_latin_names(line, &said));
    if title.is_empty() || !rest.contains(&title) || !artists.iter().any(|artist| rest.contains(artist)) {
        return false;
    }
    said.extend(narrow_name(&song.title).split(' ').map(normalize));
    said.extend(HEADING_WORDS.map(str::to_string));
    // Longest first, so a name doesn't break up a longer one holding it.
    said.sort_by_key(|name| Reverse(length(name)));
    for name in said {
        rest = rest.replace(&name, "");
    }
    rest.chars().all(|letter| HAN.contains(letter))
}

/// `line` without what brackets after one of `names` in another script say in Latin letters: the same name in them, as "周杰伦 (Jay
/// Chou)".
fn without_latin_names(line: &str, names: &[String]) -> String {
    let others: Vec<&String> = names.iter().filter(|name| !has_latin(name)).collect();
    let line = narrow_name(line);
    let parts: Vec<&str> = line.split('(').collect();
    let mut kept = parts[..1].concat();
    for (before, part) in parts.iter().zip(&parts[1..]) {
        let said = part.split(')').next().unwrap_or(part);
        let before = name_key(before);
        let is_same_name =
            name_key(said).chars().all(|letter| letter.is_ascii_lowercase()) && others.iter().any(|name| before.ends_with(*name));
        kept.push(' ');
        kept.push_str(if is_same_name { &part[said.len()..] } else { part });
    }
    kept
}

/// Where the lines end before the credits that close some songs: at least two, with nothing sung after them up to the end, where the
/// studios and publishers can be among them.
fn before_closing_credits(lines: &[&str]) -> usize {
    let mut start = lines.len();
    let mut credits = 0;
    for (at, line) in lines.iter().enumerate().rev().filter(|(_, line)| !line.is_empty()) {
        if label(&CLOSING_CREDIT, line).is_some_and(is_closing_label) {
            credits += 1;
        } else if !STUDIO.is_in(line) {
            break;
        }
        start = at;
    }
    if credits >= 2 { start } else { lines.len() }
}

/// Whether a label names who played, rather than a time or who sings the line. A time ends on a digit, as "7" in "7:30" and "When
/// it's 11" in "When it's 11:30".
fn is_closing_label(label: &str) -> bool {
    label.contains(is_letter) && !label.ends_with(is_digit) && !SUNG_PART.is_all(label)
}

/// Which lines fill a song's quiet parts: a note in 【】, which may run over a few lines, as the artist's own words on the song in a
/// solo, a filler and a part's name. Who sings a line, "【A】" before it, is no note, and one never closed is left be.
fn notes_in(lines: &[&str]) -> Vec<bool> {
    let mut notes: Vec<bool> = lines.iter().map(|line| FILLER.is_all(line) || PART.is_all(line)).collect();
    let mut opened = None;
    for (at, line) in lines.iter().enumerate() {
        let opens = line.starts_with('【') && line.find('】').is_none_or(|close| close + '】'.len_utf8() == line.len());
        opened = opened.or(opens.then_some(at));
        if let Some(from) = opened.filter(|_| line.ends_with('】')) {
            notes[from..=at].fill(true);
            opened = None;
        }
    }
    notes
}

/// The lines without those that open a song and pass in a moment, quicker than anything is sung: credits, headings and a
/// contributor's notes, like "Lucky guy" in 105 ms a word. Once the song has begun, a quick line is sung.
fn without_opening_moments(lines: Vec<Line>) -> Vec<Line> {
    let is_moment = |line: &Line| {
        let words = i64::try_from(line.words.len()).unwrap_or(i64::MAX).max(1);
        line.end_ms.unwrap_or(line.ms) - line.ms < MOMENT_MS_A_WORD * words
    };
    lines.into_iter().skip_while(is_moment).collect()
}

#[cfg(test)]
mod tests {
    use super::*;
    use serde_json::json;

    #[test]
    fn more_lines_than_any_song_has_are_no_songs() {
        let read = |kind: &str, sheet: &str| read(&json!({kind: {"lyric": sheet}}), &Song::new("Kite", "Lake Choir"), None);
        let by_word = "[1000,900](1000,900,0)Fly on\n";
        for (kind, line) in [("lrc", "Fly on\n"), ("lrc", "[00:01.00]Fly on\n"), ("yrc", by_word)] {
            let Lyrics::Found(found) = read(kind, line.repeat(10_000).trim_end()) else { panic!("{line}") };
            assert_eq!(found.words.lines().count(), 10_000, "{line}");
            assert_eq!(read(kind, line.repeat(10_001).trim_end()), Lyrics::None, "{line}");
        }
        // Nor is a line sung that often, whose times aren't words either.
        assert_eq!(read("lrc", &format!("{}Fly on", "[00:01.00]".repeat(10_001))), Lyrics::None);
    }

    #[test]
    fn a_sheet_with_nothing_sung_gives_way_to_the_other() {
        let song = Song::new("Kite", "Lake Choir");
        let of = |yrc: &str, lrc: &str| read(&json!({"yrc": {"lyric": yrc}, "lrc": {"lyric": lrc}}), &song, None);
        let words = |yrc: &str, lrc: &str| match of(yrc, lrc) {
            Lyrics::Found(found) => found.words,
            _ => String::new(),
        };
        let (note, sung) = ("[1000,900](1000,900,0)(x2)", "[1000,900](1000,900,0)Fly high");
        assert_eq!(words(note, "[00:01.00]Fly on"), "Fly on");
        assert_eq!(words(sung, "[00:01.00]Fly on"), "Fly high");
        assert_eq!(words(sung, "[00:01.00](x2)"), "Fly high");
        // With words in neither, there are none, and only a sheet that's all a mark says no one sings.
        assert_eq!(of(note, "[00:01.00](x2)"), Lyrics::None);
        assert_eq!(of(note, "[00:01.00][Instrumental]"), Lyrics::None);
        assert_eq!(of("", "[00:01.00][Instrumental]"), Lyrics::Instrumental);
    }

    #[test]
    fn a_sheet_timed_for_the_song_comes_before_one_sung_past_its_end() {
        let song = Song { length_ms: Some(200_000), ..Song::new("Kite", "Lake Choir") };
        let first = |yrc: &str, lrc: &str, length_ms: u64| {
            let Lyrics::Found(found) = read(&json!({"yrc": {"lyric": yrc}, "lrc": {"lyric": lrc}}), &song, Some(length_ms)) else {
                panic!("{yrc} {lrc}");
            };
            assert_eq!(found.length_ms, Some(length_ms));
            found.words.lines().next().map(str::to_string)
        };
        let by_word = |ms: i64| format!("[10000,900](10000,900,0)Fly high\n[{ms},900]({ms},900,0)So high");
        let (fits, goes_on) = ("[00:10.00]Fly on\n[03:00.00]So on", "[00:10.00]Fly on\n[04:00.00]So on");
        assert_eq!(first(&by_word(180_000), fits, 200_000).as_deref(), Some("Fly high"));
        assert_eq!(first(&by_word(240_000), fits, 200_000).as_deref(), Some("Fly on"));
        // Neither fits, or the other has no times: word by word they're followed best.
        assert_eq!(first(&by_word(240_000), goes_on, 200_000).as_deref(), Some("Fly high"));
        assert_eq!(first(&by_word(240_000), "Fly on\nSo on", 200_000).as_deref(), Some("Fly high"));
        assert_eq!(first(&by_word(180_000), fits, 260_000).as_deref(), Some("Fly high"));
    }

    #[test]
    fn words_that_are_no_text_are_none() {
        for said in [json!(false), json!(7), json!(null), json!(["Fly on"])] {
            let answer = json!({"lrc": {"lyric": said}, "yrc": {"lyric": said}});
            assert_eq!(read(&answer, &Song::new("Kite", "Lake Choir"), None), Lyrics::None, "{said}");
        }
    }

    #[test]
    fn a_name_alone_is_a_heading_only_with_credits_or_a_note_under_it() {
        let song = Song::new("Kite", "Lake Choir");
        for (lines, heading) in [
            (&["Kite", "Written by: Someone Else", "Fly on"][..], 1),
            (&["Kite", "", "(From the film)", "", "Fly on"], 4),
            (&["Kite", "Lake Choir 1972", "Fly on"], 2),
            // A year with no artist next to it is sung, as the name is when words follow it.
            (&["Kite", "Summer of 1972", "Fly on"], 0),
            (&["Kite", "Fly on"], 0),
            (&["Kite", "", ""], 0),
            (&["Kite"], 0),
        ] {
            assert_eq!(heading_lines(lines, &song), heading, "{lines:?}");
        }
        // Everything has the name of an artist with none.
        assert_eq!(heading_lines(&["Kite", "Summer of 1972", "Fly on"], &Song::new("Kite", "!!!")), 0);
    }

    #[test]
    fn a_heading_can_say_a_name_in_latin_letters_too() {
        let is = |line: &str| is_heading(line, &Song::new("晴天", "周杰伦"));
        for line in
            ["晴天 - 周杰伦 (Jay Chou)", "晴天（Sunny Day）-周杰伦（Jay Chou", "周杰伦 (Jay Chou) - 晴天 (Explicit)", "晴天 - 周杰伦"]
        {
            assert!(is(line), "{line}");
        }
        // Not without the brackets, after anything else, or with more in them than a name has.
        for line in [
            "晴天 周杰伦 Jay Chou",
            "(Jay Chou) 晴天 - 周杰伦",
            "晴天 - 周杰伦 sings (Jay Chou)",
            "晴天 - 周杰伦 (ジェイ)",
            "晴天 - 周杰伦 (1979)",
        ] {
            assert!(!is(line), "{line}");
        }
        // A name in Latin letters has no other in them.
        assert!(!is_heading("Kite - Lake Choir (Oh yeah)", &Song::new("Kite", "Lake Choir")));
    }

    #[test]
    fn guests_under_a_heading_are_part_of_it() {
        let song = Song::new("Kite", "Lake Choir");
        assert_eq!(heading_lines(&["Kite - Lake Choir", "Fly on"], &song), 1);
        assert_eq!(heading_lines(&["Kite - Lake Choir", "(feat. Someone)", "(feat. Another)", "Fly on"], &song), 3);
    }
}
