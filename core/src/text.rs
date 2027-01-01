//! How letters, spaces, line ends and brackets in a name are read.

use crate::phone::{self, Runs};
use std::borrow::Cow;
use std::ops::Range;
use std::sync::LazyLock;
use unicode_normalization::{UnicodeNormalization, is_nfkc};
use unicode_segmentation::GraphemeCursor;

/// A space as a pattern's `\s` reads it.
pub(crate) fn is_space(letter: char) -> bool {
    phone::SPACE.contains(letter)
}

/// A space as trimming reads it: U+001C to U+001F too, but not U+0085.
pub(crate) fn is_blank(letter: char) -> bool {
    matches!(letter, '\u{9}'..='\u{d}' | '\u{1c}'..='\u{1f}' | '\u{2028}' | '\u{2029}') || phone::SPACE_SEPARATOR.contains(letter)
}

/// A text with something in it.
pub(crate) fn filled(text: String) -> Option<String> {
    (!text.chars().all(is_blank)).then_some(text)
}

pub(crate) fn is_letter(letter: char) -> bool {
    phone::LETTER.contains(letter)
}

/// Any of Unicode's digits, "２" and "٢" too.
pub(crate) fn is_digit(letter: char) -> bool {
    phone::DIGIT.contains(letter)
}

/// What a digit of any script stands for: each script's ten are together, from its zero.
pub(crate) fn digit_value(letter: char) -> Option<u32> {
    phone::DIGIT.place_in_run(letter).map(|place| place % 10)
}

/// The same where Java reads a number, which it does from no digit that takes it two characters, such as "𝟙".
pub(crate) fn short_digit_value(letter: char) -> Option<u32> {
    digit_value(letter).filter(|_| letter.len_utf16() == 1)
}

/// The number written in `text` with digits alone, in any script, or none for one too long to count.
pub(crate) fn number(text: &str) -> Option<u64> {
    let read = |total: u64, digit: char| total.checked_mul(10)?.checked_add(short_digit_value(digit)?.into());
    (!text.is_empty()).then(|| text.chars().try_fold(0, read)).flatten()
}

/// A letter that ends a line, which a pattern's `.` never reads: a vertical tab and a form feed too.
pub(crate) fn is_line_break(letter: char) -> bool {
    phone::LINE_BREAK.contains(letter)
}

/// A letter as Japanese writes them: kanji, hiragana or katakana.
pub(crate) fn is_japanese(letter: char) -> bool {
    [&phone::HAN, &phone::HIRAGANA, &phone::KATAKANA].into_iter().any(|script| script.contains(letter))
}

pub(crate) fn trim(text: &str) -> &str {
    text.trim_matches(is_blank)
}

pub(crate) fn letter_at(text: &str, at: usize) -> Option<char> {
    text.get(at..)?.chars().next()
}

pub(crate) fn letter_before(text: &str, at: usize) -> Option<char> {
    text.get(..at)?.chars().next_back()
}

/// Where the run of spaces that ends at `at` starts.
pub(crate) fn spaces_start(text: &str, at: usize) -> usize {
    text[..at].trim_end_matches(is_space).len()
}

/// Where the run of spaces from `at` ends.
pub(crate) fn spaces_end(text: &str, at: usize) -> usize {
    text.len() - text[at..].trim_start_matches(is_space).len()
}

/// Where a pattern's `$` first matches: before the one line break that ends `text`, "\r\n" being one, or at its end.
pub(crate) fn line_end(text: &str) -> usize {
    text.strip_suffix("\r\n").or_else(|| text.strip_suffix(is_line_break)).unwrap_or(text).len()
}

/// Where the last line starts, a line break that ends `text` aside.
pub(crate) fn last_line_start(text: &str) -> usize {
    text[..line_end(text)].trim_end_matches(|letter| !is_line_break(letter)).len()
}

/// How many letters `text` is as Android counts them: one past U+FFFF is two.
pub(crate) fn length(text: &str) -> usize {
    text.chars().map(char::len_utf16).sum()
}

/// `letter` as a capital, one letter for one: "ß" stays, as its capitals are two.
pub(crate) fn capital(letter: char) -> char {
    let mut upper = letter.to_uppercase();
    upper.next().filter(|_| upper.next().is_none()).unwrap_or(letter)
}

/// `letter` with its case left out, one letter for one as Kotlin's `ignoreCase` has it: "I", "İ" and "ı" are all "i".
pub(crate) fn anycase(letter: char) -> char {
    let one = capital(letter);
    one.to_lowercase().next().unwrap_or(one)
}

/// `letter` in lower case, one letter for one: "İ" is "i".
pub(crate) fn lower(letter: char) -> char {
    letter.to_lowercase().next().unwrap_or(letter)
}

/// `letter` as a capital, one letter for one: "ß", which has none, stays, and "ᾳ" is "ᾼ", which is eight or nine letters on.
pub(crate) fn upper(letter: char) -> char {
    let mut capital = letter.to_uppercase();
    match (capital.next(), capital.next()) {
        (Some(one), None) => one,
        _ => (8..=9).filter_map(|on| char::from_u32(u32::from(letter) + on)).find(|one| lower(*one) == letter).unwrap_or(letter),
    }
}

/// Where `word` at the start of `text` ends, whatever case `text` writes it in.
pub(crate) fn starts_with_word(text: &str, word: &str) -> Option<usize> {
    let mut letters = text.char_indices();
    for wanted in word.chars() {
        let (_, letter) = letters.next()?;
        if letter != wanted && anycase(letter) != anycase(wanted) {
            return None;
        }
    }
    Some(letters.next().map_or(text.len(), |(at, _)| at))
}

pub(crate) fn nfc(text: &str) -> String {
    text.nfc().collect()
}

/// `text` with its compatibility forms read as their plain ones: a wide "１１２" as "112", "℃" as "°C", "™" as "TM".
pub(crate) fn narrow(text: &str) -> String {
    text.nfkc().collect()
}

/// `text` with no case and without the marks its letters take apart into: "Édition" as "edition".
pub(crate) fn unaccented(text: &str) -> String {
    without_marks(text, &phone::MARK).to_lowercase()
}

/// `text` with its letters taken apart, without those that are `marks`.
pub(crate) fn without_marks(text: &str, marks: &Runs) -> String {
    text.nfd().filter(|&letter| !marks.contains(letter)).collect()
}

static LETTERS_AND_DIGITS: LazyLock<Runs> = LazyLock::new(|| Runs::of(phone::LETTER.runs().chain(phone::NUMBER.runs())));

/// A letter or a number of any kind: "愛", "7" and "Ⅶ".
pub(crate) fn is_name_letter(letter: char) -> bool {
    LETTERS_AND_DIGITS.contains(letter)
}

/// Letters and digits only, no marks and no case: "Édition" and "Edition" are one word.
pub(crate) fn normalize(text: &str) -> String {
    unaccented(text).chars().filter(|&letter| is_name_letter(letter)).collect()
}

/// A text read as NFKC reads each of its characters alone, where that is one letter: a wide "ｆｅａｔ．" as "feat.", "（" as
/// "(", and a styled "𝐟𝐞𝐚𝐭" as "feat". A character NFKC reads as more, as "™", stays as it is. A guest or a name found in
/// the reading is cut or split from the text as written, so never inside one of its characters.
pub(crate) struct Narrow<'t> {
    text: &'t str,
    pub(crate) read: Cow<'t, str>,
    /// Where in the text each byte of the reading was read from, then the text's end; none where the reading is the text.
    starts: Option<Vec<usize>>,
}

impl<'t> Narrow<'t> {
    pub(crate) fn new(text: &'t str) -> Self {
        if is_nfkc(text) {
            return Self { text, read: Cow::Borrowed(text), starts: None };
        }
        let mut read = String::with_capacity(text.len());
        let mut starts = Vec::with_capacity(text.len() + 1);
        for (at, letter) in text.char_indices() {
            let mut narrow = std::iter::once(letter).nfkc();
            let alone = match (narrow.next(), narrow.next()) {
                (Some(one), None) if one.len_utf16() == 1 => one,
                _ => letter,
            };
            read.push(alone);
            starts.resize(read.len(), at);
        }
        starts.push(text.len());
        Self { text, read: Cow::Owned(read), starts: Some(starts) }
    }

    /// Whether the reading is the text as it's written.
    pub(crate) fn is_as_written(&self) -> bool {
        self.starts.is_none()
    }

    /// Where in the text the letter at `place` in the reading starts: the text's end for the reading's.
    pub(crate) fn start(&self, place: usize) -> usize {
        self.starts.as_ref().map_or(place, |starts| starts[place])
    }

    /// The letter in the text that the one at `place` in the reading was read from.
    pub(crate) fn written(&self, place: usize) -> Option<char> {
        letter_at(self.text, self.start(place))
    }

    /// Where each letter of the reading is in it, then its end.
    pub(crate) fn places(&self) -> Vec<usize> {
        self.read.char_indices().map(|(at, _)| at).chain([self.read.len()]).collect()
    }

    /// The letters of the reading that `kept` keeps, as the text writes them.
    pub(crate) fn kept(&self, kept: impl Iterator<Item = bool>) -> String {
        let places = self.places();
        let written = places.windows(2).map(|place| &self.text[self.start(place[0])..self.start(place[1])]);
        written.zip(kept).filter(|&(_, kept)| kept).map(|(letter, _)| letter).collect()
    }

    /// Whether `place` in the reading is between two of the text's characters as a person sees them, so a cut there leaves
    /// no mark apart from its letter: an "&" with an accent on it is no "&". A line break is no mark: "\r" and "\n", which
    /// go as one, are cut apart.
    pub(crate) fn breaks_at(&self, place: usize) -> bool {
        let at = self.start(place);
        let Some(before) = letter_before(self.text, at) else { return true };
        before == '\r' || GraphemeCursor::new(at, self.text.len(), true).is_boundary(self.text, 0).unwrap_or(true)
    }
}

/// The dashes and brackets titles are read by. The positions of opens and closes correspond.
pub(crate) mod delimiters {
    pub(crate) const OPENS: [char; 7] = ['(', '[', '【', '「', '〔', '（', '［'];
    pub(crate) const CLOSES: [char; 7] = [')', ']', '】', '」', '〕', '）', '］'];
    pub(crate) const DASHES: [char; 3] = ['-', '–', '—'];
    pub(crate) const SPACED_DASHES: [&str; 3] = [" - ", " – ", " — "];
    /// The dashes the older readers know.
    pub(crate) const TAG_DASHES: [char; 2] = ['-', '–'];
    pub(crate) const EM_DASH: char = '—';

    /// Brackets, in pairs.
    pub(crate) struct Pairs {
        pub(crate) opens: &'static [char],
        pub(crate) closes: &'static [char],
    }

    /// The ASCII brackets.
    pub(crate) static TAG: Pairs = Pairs { opens: &['(', '['], closes: &[')', ']'] };
    /// Those the guest reader reads, which has narrowed （） and ［］ where they open and close a guest.
    pub(crate) static GUEST: Pairs = Pairs { opens: &['(', '[', '【', '〔'], closes: &[')', ']', '】', '〕'] };
    /// Those a version, an edition or a guest is written in after a song's name. Not 「」, which Japanese quotes a name in.
    pub(crate) static VERSION: Pairs =
        Pairs { opens: &['(', '[', '【', '〔', '（', '［'], closes: &[')', ']', '】', '〕', '）', '］'] };

    impl Pairs {
        pub(crate) fn has(&self, letter: char) -> bool {
            self.opens.contains(&letter) || self.closes.contains(&letter)
        }
    }

    /// Brackets as NFKC leaves them: it folds "（" and "［" into "(" and "[".
    pub(crate) static NORMALIZED: Pairs = Pairs { opens: &['(', '[', '【', '「', '〔'], closes: &[')', ']', '】', '」', '〕'] };

    /// Letters as a pattern's class holds them.
    pub(crate) fn class(letters: &[char]) -> String {
        letters.iter().map(|&letter| if "[]-\\".contains(letter) { format!("\\{letter}") } else { letter.to_string() }).collect()
    }

    /// Whether a dash between `left` and `right` is inside a tag: in "Thunderstruck (Live - 1991)", "1991)" is no other song.
    pub(crate) fn inside_version_brackets(left: &str, right: &str) -> bool {
        VERSION.opens.iter().zip(VERSION.closes).any(|(&open, &close)| {
            let count = |bracket| left.chars().filter(|&letter| letter == bracket).count();
            right.contains(close) && count(open) > count(close)
        })
    }

    /// `letter`, or the ASCII bracket it's written as, if it's a version bracket.
    pub(crate) fn ascii_bracket(letter: char) -> char {
        match letter {
            '（' => '(',
            '【' | '〔' | '［' => '[',
            '）' => ')',
            '】' | '〕' | '］' => ']',
            _ => letter,
        }
    }

    pub(crate) fn ascii_brackets(text: &str) -> String {
        text.chars().map(ascii_bracket).collect()
    }
}

/// The tags in brackets in `text`, brackets and all. Where every bracket closes in order, each with its own kind, a tag
/// holds the ones inside it, "(Acoustic Cover (Live [2019]))". Where one doesn't, each closes any other: a tag runs from
/// the first bracket that opens after the last tag to the next that closes, so "Song (Lyrics()" has "(Lyrics()".
pub(crate) fn bracket_tags(text: &str, pairs: &delimiters::Pairs) -> Vec<Range<usize>> {
    let in_order = brackets_in_order(text, pairs);
    let mut tags = Vec::new();
    let mut start = None;
    let mut depth = 0;
    for (at, letter) in text.char_indices() {
        if pairs.opens.contains(&letter) {
            start = start.or(Some(at));
            depth += usize::from(in_order);
        } else if let Some(open) = start.filter(|_| pairs.closes.contains(&letter)) {
            depth -= usize::from(in_order);
            if depth == 0 {
                tags.push(open..at + letter.len_utf8());
                start = None;
            }
        }
    }
    tags
}

/// Whether each bracket in `text` closes, in order, with the bracket of its own kind.
pub(crate) fn brackets_in_order(text: &str, pairs: &delimiters::Pairs) -> bool {
    let mut open = Vec::new();
    for letter in text.chars() {
        if let Some(kind) = pairs.opens.iter().position(|&bracket| bracket == letter) {
            open.push(pairs.closes[kind]);
        } else if pairs.closes.contains(&letter) && open.pop() != Some(letter) {
            return false;
        }
    }
    open.is_empty()
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn a_reading_leads_back_to_what_was_written() {
        let narrow = Narrow::new("Ａ™ 𝐟（é");
        assert_eq!(narrow.read, "A™ f(é");
        assert_eq!(narrow.start(0), 0);
        assert_eq!(narrow.written(1), Some('™'));
        assert_eq!(narrow.written(narrow.read.len() - "(é".len()), Some('（'));
        assert_eq!(narrow.start(narrow.read.len()), "Ａ™ 𝐟（é".len());
        assert!(!narrow.is_as_written() && Narrow::new("plain é").is_as_written());
    }

    #[test]
    fn a_number_is_read_in_any_scripts_digits() {
        assert_eq!(["42", "٤٢", "४२", "１0"].map(number), [Some(42), Some(42), Some(42), Some(10)]);
        // Java reads none from digits it takes two characters for.
        assert_eq!(["", "4x", "-4", "+4", " 4", "𝟜𝟚"].map(number), [None; 6]);
        assert_eq!([u64::MAX.to_string(), format!("{}0", u64::MAX)].map(|text| number(&text)), [Some(u64::MAX), None]);
        assert_eq!(number(&(u128::from(u64::MAX) + 1).to_string()), None);
    }

    #[test]
    fn a_cut_never_parts_a_mark_from_its_letter() {
        let accented = Narrow::new("&\u{301} \r\nb");
        assert!(!accented.breaks_at(1) && accented.breaks_at(0) && accented.breaks_at(3) && accented.breaks_at("&\u{301} \r".len()));
        assert!(accented.breaks_at("&\u{301} \r\nb".len()));
    }

    #[test]
    fn spaces_lines_and_words_end_where_a_phone_says() {
        assert_eq!((spaces_start("a \u{3000}b", 5), spaces_end("a \u{3000}b", 1)), (1, 5));
        assert_eq!((line_end("a\r\n"), line_end("a\n\n"), line_end("a")), (1, 2, 1));
        assert_eq!((last_line_start("a\nbc\n"), last_line_start("abc")), (2, 0));
        assert_eq!(trim("\u{1c} a\u{85} "), "a\u{85}");
        assert_eq!(
            (starts_with_word("Wİth", "with"), starts_with_word("WITH x", "with"), starts_with_word("wi", "with")),
            (Some(5), Some(4), None)
        );
        assert_eq!((length("𝐟a"), normalize("Édi-tion Ⅶ"), narrow("℃")), (3, "editionⅶ".to_string(), "°C".to_string()));
        assert!(is_japanese('ー') == phone::KATAKANA.contains('ー') && is_japanese('愛') && !is_japanese('a'));
    }

    #[test]
    fn a_letter_changes_case_only_for_one_other() {
        assert_eq!(['a', 'ß', 'ᾳ', 'ᾀ', 'ŉ', 'ǆ', 'ı', '1'].map(upper), ['A', 'ß', 'ᾼ', 'ᾈ', 'ŉ', 'Ǆ', 'I', '1']);
        assert_eq!(['A', 'İ', 'ẞ', 'ᾼ', 'ǅ', '1'].map(lower), ['a', 'i', 'ß', 'ᾳ', 'ǆ', '1']);
        assert_eq!((without_marks("Édi̇tion", &phone::MARK), unaccented("ÉDI")), ("Edition".to_string(), "edi".to_string()));
    }

    #[test]
    fn tags_hold_the_tags_inside_them_only_in_order() {
        let tags = |text: &'static str| bracket_tags(text, &delimiters::TAG).into_iter().map(|tag| &text[tag]).collect::<Vec<_>>();
        assert_eq!(tags("Song (Cover (Live [2019])) [HD]"), ["(Cover (Live [2019]))", "[HD]"]);
        assert_eq!(tags("Song (Lyrics()"), ["(Lyrics()"]);
        assert_eq!(tags("Song [Video :(] (feat. X) :)"), ["[Video :(]", "(feat. X)"]);
        assert_eq!(delimiters::ascii_brackets("（a）【b】〔c〕［d］「e」"), "(a)[b][c][d]「e」");
    }
}
