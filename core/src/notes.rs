//! The notes a title adds to a song's name to say which recording it is: "Live 2024", "Radio Edit", "カバー".

use crate::text::delimiters::{DASHES, OPENS};
use crate::text::{is_digit, is_name_letter, is_space, letter_before, normalize, unaccented};
use crate::{phone, videos};
use std::collections::{HashMap, HashSet};
use std::ops::Range;
use std::sync::LazyLock;

/// Live notes have the same vocabulary when they identify a take or are ignored by a broader version check.
pub(crate) const LIVE_WORDS: [&str; 3] = ["live", "vivo", "directo"];

/// Live as other scripts write it, and whether it counts anywhere in a title. The others count only in an explicit note.
const LIVE_MARKS: [(&str, bool); 7] =
    [("ライブ", true), ("ライヴ", false), ("现场", false), ("現場", false), ("演唱会", false), ("演唱會", false), ("라이브", true)];

/// Live as other scripts write it, where it counts anywhere in a title.
pub(crate) fn live_marks_anywhere() -> impl Iterator<Item = &'static str> {
    LIVE_MARKS.iter().filter(|(_, anywhere)| *anywhere).map(|(mark, _)| *mark)
}

pub(crate) static NORMALIZED_LIVE_MARKS: LazyLock<Vec<String>> =
    LazyLock::new(|| LIVE_MARKS.iter().map(|(mark, _)| normalize(mark)).collect());

/// Words a video's title has when it's another version of the song, or not the song at all.
pub(crate) const VERSION_WORDS: &str = "cover covers covered karaoke unplugged mtv session sessions concert tour remix mix instrumental inst acoustic acustico \
    piano pianos guitar guitars bass drum drums chords tab tabs tutorial lesson practice reaction slowed reverb sped nightcore 8d demo medley \
    mashup amv mmd ver tribute ktv acapella acappella cappella capella 8bit orgel musicbox";

/// The same, as other scripts write them, found anywhere in a title.
pub(crate) const VERSION_MARKS: &str = "カラオケ 弾き語り 歌ってみた 演奏してみた 弾いてみた 叩いてみた ピアノ ギター カバー メドレー 練習 オルゴール アカペラ \
    翻唱 伴奏 伴唱 卡拉ok 커버 노래방";

const LEADS: &str = "part pt reprise interlude extended explicit clean original album single radio mono stereo remaster remastered recorded stripped \
    vip mv version ver audio video visualizer visualiser official lyric lyrics animated hd hq 4k";

const QUALIFIERS: [&str; 38] = [
    "a", "en", "ao", "re", "at", "in", "of", "by", "from", "the", "and", "to", "with", "version", "ver", "edit", "record", "original",
    "album", "single", "short", "radio", "recorded", "stripped", "alternate", "extended", "take", "s", "up", "off", "vocal", "full",
    "music", "clip", "club", "studio", "acustica", "akustik",
];
const PLACES: [&str; 5] = ["at", "in", "from", "by", "of"];
const VERSION_LABELS: [&str; 2] = ["version", "ver"];
const ENDS: [&str; 6] = ["version", "ver", "mix", "take", "edit", "recorded"];
const RECORDINGS: [&str; 10] = ["cover", "covers", "covered", "remix", "mix", "version", "ver", "take", "edit", "recorded"];
const DESCRIPTORS: [&str; 5] = ["alternate", "akustik", "acustica", "club", "studio"];
const CREDITS: [&[&str]; 6] = [
    &["in", "the", "style", "of"],
    &["made", "famous", "by"],
    &["originally", "performed", "by"],
    &["originally", "by"],
    &["made", "popular", "by"],
    &["cover", "of"],
];

static MARKS: LazyLock<HashSet<String>> = LazyLock::new(|| {
    let words = VERSION_WORDS.split_whitespace().chain(LIVE_WORDS).chain(LEADS.split_whitespace());
    let marks = VERSION_MARKS.split_whitespace().chain(live_marks_anywhere());
    words.chain(marks).map(normalize).collect()
});

static MARK_STARTS: LazyLock<HashMap<char, Vec<&'static str>>> = LazyLock::new(|| {
    let mut starts: HashMap<char, Vec<&'static str>> = HashMap::new();
    for mark in MARKS.iter() {
        if let Some(first) = mark.chars().next() {
            starts.entry(first).or_default().push(mark);
        }
    }
    starts
});

/// Every language's name, in English and in itself, a line each, as Java gives them.
static LANGUAGES: LazyLock<HashSet<String>> =
    LazyLock::new(|| include_str!("../data/languages.txt").lines().flat_map(tokens).map(|token| token.letters).collect());

/// A word of a title: where it starts, and its letters as [`normalize`] reads them.
struct Token {
    start: usize,
    letters: String,
}

/// Unicode words retain the title's script; a later Latin word cannot stand in for the word inspected.
fn tokens(text: &str) -> Vec<Token> {
    let mut words = Vec::new();
    let mut start = None;
    for (at, letter) in text.char_indices().chain([(text.len(), ' ')]) {
        match start {
            None if is_name_letter(letter) => start = Some(at),
            Some(from) if !is_name_letter(letter) && !phone::MARK.contains(letter) => {
                words.push(Token { start: from, letters: normalize(&text[from..at]) });
                start = None;
            }
            _ => {}
        }
    }
    words
}

fn is_number(word: &str) -> bool {
    word.chars().all(is_digit)
}

fn without_year(word: &str) -> &str {
    word.trim_end_matches(is_digit)
}

/// A mark can join scripts, as カバーLive, without lending its Latin part to the song title.
fn is_mark(word: &str) -> bool {
    MARKS.contains(word) || videos::is_caption_word(word) || is_marks_joined(word) || is_language_version(word)
}

/// Whether `word` is marks and digits, one after another, from a mark on.
fn is_marks_joined(word: &str) -> bool {
    if !word.chars().next().is_some_and(|first| MARK_STARTS.contains_key(&first)) {
        return false;
    }
    let mut reached = vec![false; word.len() + 1];
    reached[0] = true;
    for (at, letter) in word.char_indices() {
        if !reached[at] {
            continue;
        }
        if is_digit(letter) {
            reached[at + letter.len_utf8()] = true;
        }
        for mark in MARK_STARTS.get(&letter).into_iter().flatten().filter(|mark| word[at..].starts_with(**mark)) {
            reached[at + mark.len()] = true;
        }
    }
    reached[word.len()]
}

fn is_language_version(word: &str) -> bool {
    without_year(word).strip_suffix("version").is_some_and(|language| LANGUAGES.contains(language))
}

/// What each word of a title can be in a note.
#[derive(Default)]
struct Kind {
    numeric: bool,
    year: bool,
    mark: bool,
    qualifier: bool,
    language: bool,
}

impl Kind {
    fn known(&self) -> bool {
        self.mark || self.numeric || self.qualifier
    }
}

/// The notes in a text. Prefix counts make each nested bracket and suffix a constant-time question.
pub(crate) struct Notes<'t> {
    text: &'t str,
    tokens: Vec<Token>,
    kinds: Vec<Kind>,
    /// How many words start before each place.
    before: Vec<usize>,
    /// The last letter that's no space before each place.
    nonspace: Vec<Option<char>>,
    quotes: Vec<usize>,
    /// How many words up to each are none a note knows, and none but a language's name.
    unknown: Vec<usize>,
    language_unknown: Vec<usize>,
    /// The last word up to each that's no number, and the last "s" after an apostrophe.
    last_word: Vec<Option<usize>>,
    possessive: Vec<Option<usize>>,
}

impl<'t> Notes<'t> {
    pub(crate) fn new(text: &'t str) -> Self {
        let tokens = tokens(text);
        let kinds: Vec<Kind> = tokens
            .iter()
            .map(|token| {
                let word = token.letters.as_str();
                let numeric = is_number(word);
                Kind {
                    numeric,
                    year: numeric && word.chars().count() == 4,
                    mark: !numeric && is_mark(word),
                    qualifier: QUALIFIERS.contains(&word),
                    language: LANGUAGES.contains(word),
                }
            })
            .collect();
        let mut notes = Self {
            text,
            before: Vec::with_capacity(text.len() + 1),
            nonspace: Vec::with_capacity(text.len() + 1),
            quotes: Vec::with_capacity(text.len() + 1),
            unknown: vec![0],
            language_unknown: vec![0],
            last_word: vec![None],
            possessive: vec![None],
            tokens,
            kinds,
        };
        notes.count_places();
        notes.count_words();
        notes
    }

    fn count_places(&mut self) {
        let (mut word, mut last, mut quoted) = (0, None, 0);
        for at in 0..=self.text.len() {
            word += self.tokens[word..].iter().take_while(|token| token.start < at).count();
            self.before.push(word);
            self.nonspace.push(last);
            self.quotes.push(quoted);
            if let Some(letter) = self.text.get(at..).and_then(|rest| rest.chars().next()) {
                if !is_space(letter) {
                    last = Some(letter);
                }
                quoted += usize::from(matches!(letter, '\'' | '"'));
            }
        }
    }

    fn count_words(&mut self) {
        let (mut unknown, mut language_unknown, mut last_word, mut possessive) = (0, 0, None, None);
        for (at, (token, kind)) in self.tokens.iter().zip(&self.kinds).enumerate() {
            unknown += usize::from(!kind.known());
            language_unknown += usize::from(!kind.known() && !kind.language);
            last_word = if kind.numeric { last_word } else { Some(at) };
            if token.letters == "s" && matches!(letter_before(self.text, token.start), Some('\'' | '’')) {
                possessive = Some(at);
            }
            self.unknown.push(unknown);
            self.language_unknown.push(language_unknown);
            self.last_word.push(last_word);
            self.possessive.push(possessive);
        }
    }

    /// Where each word starts.
    pub(crate) fn starts(&self) -> impl Iterator<Item = usize> {
        self.tokens.iter().map(|token| token.start)
    }

    pub(crate) fn after_dash(&self, at: usize) -> bool {
        self.nonspace[at].is_some_and(|letter| DASHES.contains(&letter))
    }

    /// Whether all of the text is a label a recording has, "Live 2024".
    pub(crate) fn is_label(&self) -> bool {
        !self.tokens.is_empty() && self.unknown.last() == Some(&0) && self.lead(0, self.tokens.len()).is_some()
    }

    /// Whether what's in `range` is a note: `explicit` when a bracket or a dash sets it apart.
    pub(crate) fn is_note(&self, range: Range<usize>, explicit: bool) -> bool {
        let (first, end) = (self.before[range.start], self.before[range.end]);
        if first == end {
            return false;
        }
        let all_known = self.unknown[end] == self.unknown[first];
        if self.lead(first, end).is_some_and(|lead| all_known || self.is_place(lead, end)) {
            return true;
        }
        self.is_bracketed_recording(range.start, first, end)
            || self.is_descriptor(first, end, &range, explicit)
            || self.is_language(first, end)
    }

    fn word(&self, at: usize) -> &str {
        &self.tokens[at].letters
    }

    fn is_bracketed_recording(&self, from: usize, first: usize, end: usize) -> bool {
        letter_before(self.text, from).is_some_and(|letter| OPENS.contains(&letter))
            && self.last_word[end].is_some_and(|ending| ending >= first && RECORDINGS.contains(&without_year(self.word(ending))))
    }

    fn lead(&self, first: usize, end: usize) -> Option<usize> {
        if self.kinds[first].mark {
            return Some(first);
        }
        if first + 1 == end {
            return None;
        }
        let next = self.word(first + 1);
        let paired = match self.word(first) {
            "en" | "ao" => next == "vivo",
            "a" => next == "cappella" || next == "capella",
            "re" => next == "recorded",
            "music" => next == "video",
            _ => false,
        };
        (self.kinds[first + 1].mark && (self.kinds[first].year || paired)).then_some(first + 1)
    }

    /// "Live at Wembley": where it was, after the note's first word.
    fn is_place(&self, lead: usize, end: usize) -> bool {
        lead + 2 < end && PLACES.contains(&self.word(lead + 1))
    }

    fn is_descriptor(&self, first: usize, end: usize, range: &Range<usize>, explicit: bool) -> bool {
        if explicit && self.is_credit(first, end, range) {
            return true;
        }
        let Some(ending) = self.last_word[end].filter(|&ending| ending > first && ENDS.contains(&self.word(ending))) else { return false };
        if DESCRIPTORS.contains(&self.word(first)) && self.unknown[end] == self.unknown[first] {
            return true;
        }
        // "Taylor's Version": a version its first word owns.
        self.possessive[ending].is_some_and(|owner| owner == first + 1 && self.unknown[end] == self.unknown[owner + 1])
    }

    fn is_credit(&self, first: usize, end: usize, range: &Range<usize>) -> bool {
        self.word(first) == "from" && self.quotes[range.end] > self.quotes[range.start]
            || CREDITS
                .iter()
                .any(|credit| credit.len() < end - first && credit.iter().enumerate().all(|(at, word)| self.word(first + at) == *word))
    }

    fn is_language(&self, first: usize, end: usize) -> bool {
        self.last_word[end].is_some_and(|version| {
            version > first
                && VERSION_LABELS.contains(&without_year(self.word(version)))
                && self.kinds[first].language
                && self.language_unknown[end] == self.language_unknown[first]
        })
    }
}

/// The words of a title in letters and digits, in order.
/// A title's words in every script, without accents or case.
pub(crate) fn written_words(title: &str) -> Vec<String> {
    unaccented(title).split(|letter| !is_name_letter(letter)).filter(|word| !word.is_empty()).map(str::to_string).collect()
}

pub(crate) fn word_list(title: &str) -> Vec<String> {
    unaccented(title).split(|letter: char| !letter.is_ascii_alphanumeric()).filter(|word| !word.is_empty()).map(str::to_string).collect()
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn a_note_says_which_recording_it_is() {
        for note in [
            "Live 2024", "Live at Wembley", "カバー", "カバーLive", "Radio Edit", "En Vivo", "2011 Remaster", "Spanish Version",
            "Japanese Ver.", "Taylor's Version", "From \"Film\"", "Alternate Take", "In the Style of Band", "Music Video", "A Cappella",
            "日本語Version", "Re-Recorded",
        ] {
            assert!(Notes::new(note).is_note(0..note.len(), true), "{note}");
        }
        for name in ["", "Forever", "Love Song", "From Film", "2024", "Live Forever", "Swift Version Two", "a b", "Club"] {
            assert!(!Notes::new(name).is_note(0..name.len(), true), "{name}");
        }
    }

    #[test]
    fn a_bracket_may_name_the_recording_by_its_last_word() {
        let text = "Song (Band Remix 2024)";
        assert!(Notes::new(text).is_note("Song (".len()..text.len() - 1, true));
        assert!(!Notes::new(text).is_note("Song ".len()..text.len() - 1, true));
        assert!(Notes::new("Song - Live").after_dash("Song - ".len()) && !Notes::new("Song Live").after_dash("Song ".len()));
    }
}
