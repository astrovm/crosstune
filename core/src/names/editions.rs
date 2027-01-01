//! A title without its guests, its video marks and its edition: "Song (feat. A) - Remastered 2012" is "Song".

use super::word_set;
use crate::cut_title::{CutTitle, Place};
use crate::notes::Notes;
use crate::pattern::{Pattern, caseless};
use crate::phone::reads_as;
use crate::takes;
use crate::text::delimiters::{DASHES, EM_DASH, GUEST, TAG, TAG_DASHES, VERSION, ascii_bracket, ascii_brackets};
use crate::text::{Narrow, is_blank, is_line_break, is_space, letter_at, letter_before, spaces_start, trim};
use std::sync::LazyLock;

/// What a credit's or a title's guests are read in. A credit has no feet: "112 feat. Guest" is 112's.
#[derive(Clone, Copy, PartialEq, Eq)]
enum GuestIn {
    Title,
    Credit,
    Video,
}

/// The most letters the guest's words read: "featuring" and the one after it.
const LONGEST_WORD: usize = 10;
const VIDEO_MARK: [char; 3] = ['m', '/', 'v'];
const EDITION_WORDS: &str = r"original|(?:album|single|short|original|radio)\s+(?:version|edit|mix)";
/// The song a film or show opens, ends or plays it in, in Chinese, Japanese or English, or its soundtrack, as K-pop says.
const TIE_IN: &str = r"主[題题][曲歌]|挿入歌|插曲|片[頭头尾]曲|\bOST\b|\btheme\s+song\b";
/// Words in a tag that make it another recording, though it also says it's remastered or in mono.
const OTHER_RECORDING: [&str; 27] = [
    "live", "vivo", "directo", "concert", "concierto", "remix", "remixes", "acoustic", "acustico", "acustica", "acoustique", "demo",
    "demos", "instrumental", "instrumentals", "unplugged", "karaoke", "cover", "covers", "session", "sessions", "acapella", "acapellas",
    "acappella", "acappellas", "cappella", "cappellas",
];

static FEATURING: LazyLock<Pattern> = LazyLock::new(|| caseless(r"(?:feat|ft|featuring)\b"));
static FEATURING_SAID: LazyLock<Pattern> = LazyLock::new(|| caseless(r"(?:feat\.?|ft\.?|featuring)\s"));
static VIDEO_MARK_ALONE: LazyLock<Pattern> = LazyLock::new(|| caseless(r"M/V\b"));

/// A trailing tag that names no other recording: "Remastered 2012" and "Mono" anywhere in it, a whole "Album Version" or
/// "Original", or what film or show it's the song of. "Live", "Acoustic" or "Remix" are other recordings, so they stay.
static EDITION_TAG: LazyLock<Pattern> = LazyLock::new(|| {
    let in_tag = r"(?:(?!\s[\-–]\s)[^(\[)\]])";
    caseless(&format!(
        r"(?<!\s)(?:\s++[\-–]\s++|\s*+[(\[]\s*+)(?={in_tag}*+\s*+[)\]]?$)(?:{EDITION_WORDS}|{in_tag}*\b(?:remaster(?:ed|iz(?:ed|ado|ada))?|mono|stereo)\b{in_tag}*+|{in_tag}*(?:{TIE_IN}){in_tag}*+)\s*+[)\]]?$"
    ))
});

/// A remaster said by words alone after an album's name.
static REMASTERED_LAST: LazyLock<Pattern> = LazyLock::new(|| caseless(r"(?<=\S)\s++remaster(?:ed|iz(?:ed|ado|ada))?(?:\s++\d{4})?$"));

/// An album's name with its remaster in brackets, as other services write it: Deezer has "Canción Animal Remastered".
#[must_use]
pub fn album_with_its_edition(album: &str) -> String {
    let name = trim(album);
    let last = REMASTERED_LAST.find(name).filter(|_| without_edition_tag(name) == name);
    last.map_or_else(|| album.to_string(), |last| format!("{} ({})", &name[..last.start], trim(&name[last])))
}

/// `title` without its guests, "(feat. A)" or "ft. A".
#[must_use]
pub fn without_featuring(title: &str) -> String {
    without_guests_in(title, GuestIn::Title)
}

/// `credit` without its guests.
pub(crate) fn without_guests(credit: &str) -> String {
    without_guests_in(credit, GuestIn::Credit)
}

/// A text without its guests, found in its narrow reading and cut as written.
fn without_guests_in(text: &str, context: GuestIn) -> String {
    let narrow = Narrow::new(text);
    // Read as written, it has no wide bracket to put back, and the cut text is the text kept.
    if narrow.is_as_written() {
        let mut cut = guest_cut(text, context);
        cut_guests(&mut cut, &narrow, &narrow.places(), context, None);
        return cut.kept();
    }
    let mut cut = guest_cut(&guest_brackets_only(&narrow, context == GuestIn::Title), context);
    cut_guests(&mut cut, &narrow, &narrow.places(), context, None);
    narrow.kept(cut.is_kept())
}

/// A title can put the take after the guest in 【】 or 〔〕. An artist credit can put the guest's other name there.
fn guest_cut(text: &str, context: GuestIn) -> CutTitle {
    CutTitle::new(text, if context == GuestIn::Title { &GUEST } else { &TAG })
}

/// A guest is cut only between characters as a person sees them: never a mark from its letter. `places` are those of the reading.
fn cut_guests(cut: &mut CutTitle, narrow: &Narrow, places: &[usize], context: GuestIn, since: Option<usize>) {
    let breaks = |at: Place| usize::try_from(at).ok().and_then(|at| places.get(at)).is_some_and(|&at| narrow.breaks_at(at));
    cut.cut_each(since, |title, at, word| guest_end(title, at, word, context).filter(|&end| breaks(at) && breaks(end)));
}

/// The narrow reading with each bracket it made of a wide one written as in its text again, but one that opens a guest,
/// "（ｆｅａｔ． Guest）", and the one that closes it. Given `takes`, one outside every bracket that holds a take or an edition
/// stays a bracket too, so it ends the guest written out before it: "Song ft. X（Remix）" is "Song（Remix）".
fn guest_brackets_only(narrow: &Narrow, takes: bool) -> String {
    let read = narrow.read.as_ref();
    let mut letters = String::with_capacity(read.len());
    let mut opened = Vec::new();
    // How many of the brackets the guest reader reads are open here: within one, a wide bracket is the guest's.
    let mut depth = 0usize;
    for (at, bracket) in read.char_indices() {
        let written = narrow.written(at).unwrap_or(bracket);
        let wraps = if bracket == written {
            true
        } else if TAG.opens.contains(&bracket) {
            let guest = opens_guest(&read[at + 1..]) || takes && depth == 0 && names_recording_in(narrow, at, written);
            opened.push(guest);
            guest
        } else if TAG.closes.contains(&bracket) {
            opened.pop() == Some(true)
        } else {
            true
        };
        let letter = if wraps { bracket } else { written };
        letters.push(letter);
        if GUEST.opens.contains(&letter) {
            depth += 1;
        } else if GUEST.closes.contains(&letter) {
            depth = depth.saturating_sub(1);
        }
    }
    letters
}

/// Whether the wide bracket `written` that `narrow` reads at `open`, "（" or "［", holds a take, "（Remix）", or an edition,
/// "（Remastered 2011）", up to the one of its kind that closes it, with no bracket between.
fn names_recording_in(narrow: &Narrow, open: usize, written: char) -> bool {
    let closes = match written {
        '（' => '）',
        '［' => '］',
        _ => return false,
    };
    let held = &narrow.read[open + 1..];
    let Some(end) = held.find(|letter| GUEST.has(letter)) else { return false };
    if narrow.written(open + 1 + end) != Some(closes) {
        return false;
    }
    let tag = format!("({})", &held[..end]);
    !takes::in_tags(&tag, false).is_empty() || EDITION_TAG.is_all(&as_edition_reads(&placed(&tag)).0)
}

/// Whether a guest marker starts `read`, or after the spaces there.
fn opens_guest(read: &str) -> bool {
    let word: String = read.trim_start_matches(is_space).chars().take(LONGEST_WORD).collect();
    FEATURING.starts(&word).is_some()
}

/// Where a guest from `at` in a title ends, `word` being where the spaces from there end.
fn guest_end(title: &CutTitle, at: Place, word: Place, context: GuestIn) -> Option<Place> {
    guest_in_brackets(title, word).or_else(|| if word > at { guest_written_out(title, at, word, context) } else { None })
}

/// How many letters of the title from `at` on `word` matches.
fn said(title: &CutTitle, at: Place, word: &Pattern) -> Option<usize> {
    // Skip the look when the first letter isn't there.
    if !title.is(at, |letter| reads_as(letter, 'f')) {
        return None;
    }
    let letters = title.letters(at, LONGEST_WORD);
    word.starts(&letters).map(|end| letters[..end].chars().count())
}

/// "(feat. A)", at `open`.
fn guest_in_brackets(title: &CutTitle, open: Place) -> Option<Place> {
    if !title.is(open, |letter| title.pairs.opens.contains(&letter)) {
        return None;
    }
    let start = title.spaces_end(open + 1);
    let close = title.next_bracket(title.after(start, said(title, start, &FEATURING)?));
    title.is(close, |letter| title.pairs.closes.contains(&letter)).then_some(close + 1)
}

/// " ft. A", from the spaces at `at` before `word`: up to the spaces before the next tag, or to the end.
fn guest_written_out(title: &CutTitle, at: Place, word: Place, context: GuestIn) -> Option<Place> {
    if context != GuestIn::Credit && title.after_digit(at) {
        return None;
    }
    let guest = title.spaces_end(title.after(word, said(title, word, &FEATURING_SAID)?));
    let bracket = title.next_bracket(guest);
    let end = match title.at(bracket) {
        // A guest starts on a letter that's no space, so past the line break that ends the title only at its end.
        None => title.line_end().max(guest),
        Some(letter) if title.pairs.closes.contains(&letter) => return None,
        Some(_) => title.spaces_start_from(bracket, guest),
    };
    if context != GuestIn::Title {
        return Some(end);
    }
    let Some(dash) = guest_dash(title, guest, end) else { return Some(end) };
    // A bracket can hide the edition from the end check, as in "ft. X - Remastered (Live)". A second dash starts another
    // tag. Stop there so each guest reads at most one tag ahead.
    let hides = bracket < title.end()
        && guest_dash(title, title.spaces_end(dash + 1), end).is_none()
        && is_edition_before_bracket(&title.between(dash + 1, end));
    Some(if hides { end } else { title.spaces_start_from(dash, guest) })
}

fn guest_dash(title: &CutTitle, after: Place, until: Place) -> Option<Place> {
    let mut at = title.next(after + 1);
    while at < until {
        let following = title.next(at + 1);
        let dash = title.is(at, |letter| DASHES.contains(&letter) || letter == '－') && following < until;
        if dash && title.is(title.previous(at - 1), is_space) && title.is(following, is_space) {
            return Some(at);
        }
        at = following;
    }
    None
}

fn is_edition_before_bracket(tag: &str) -> bool {
    EDITION_TAG.is_all(&format!(" -{tag}")) && !names_other_recording(tag)
}

fn names_other_recording(tag: &str) -> bool {
    word_set(tag).iter().any(|word| OTHER_RECORDING.contains(&word.as_str()))
}

/// Where what marks a title as a music video's from `at` ends, `mark` being where the spaces from there end: "M/V" or
/// "(M/V)", as K-pop has it, which no store has it under.
fn mark_end(title: &CutTitle, at: Place, mark: Place) -> Option<Place> {
    mark_in_brackets(title, mark).or_else(|| {
        let marks = mark > at
            && title.is(mark, |letter| reads_as(letter, 'm'))
            && VIDEO_MARK_ALONE.starts(&title.letters(mark, VIDEO_MARK.len() + 1)).is_some();
        marks.then(|| title.after(mark, VIDEO_MARK.len()))
    })
}

fn mark_in_brackets(title: &CutTitle, open: Place) -> Option<Place> {
    if !title.is(open, |letter| VERSION.opens.contains(&letter)) {
        return None;
    }
    let mark = title.spaces_end(open + 1);
    let letters = title.letters(mark, VIDEO_MARK.len());
    if !letters.chars().zip(VIDEO_MARK).all(|(letter, wanted)| reads_as(letter, wanted)) {
        return None;
    }
    let close = title.spaces_end(title.after(mark, VIDEO_MARK.len()));
    title.is(close, |letter| VERSION.closes.contains(&letter)).then_some(close + 1)
}

/// What a look for an edition found, looking from `start`: its first and last letter, or none. None holds until a cut takes
/// a letter from `start` on.
struct Look {
    start: Place,
    tag: Option<(Place, Place)>,
}

/// The edition that ends a title. A tag starts at the last bracket that opens, or after it at one of the last two dashes,
/// and holds no bracket that closes but one it ends on, so it's looked for from there, and each pass of a long title's loop
/// reads its end only.
fn edition_in(title: &CutTitle) -> Look {
    let first = title.next(0);
    let last_closer = title.previous(title.line_end() - 1);
    let mut dashes = 0;
    let mut at = title.previous(title.end() - 1);
    while at > first {
        let spaced = title.is(at, |letter| TAG_DASHES.contains(&letter))
            && title.is(title.previous(at - 1), is_space)
            && title.is(title.next(at + 1), is_space);
        let dash = spaced || title.at(at) == Some(EM_DASH);
        dashes += usize::from(dash);
        // A tag holds no bracket but the one that opens it and the one that closes it at the end.
        let bracket = title.is(at, |letter| VERSION.opens.contains(&letter) || VERSION.closes.contains(&letter) && at != last_closer);
        if bracket || dash && dashes == 2 {
            break;
        }
        at = title.previous(at - 1);
    }
    let start = title.spaces_start(at.max(first));
    let end = title.letters_from(start);
    let (read, places) = as_edition_reads(&end);
    Look { start, tag: EDITION_TAG.find(&read).map(|tag| (places[tag.start], places[tag.end - 1])) }
}

fn placed(text: &str) -> Vec<(char, Place)> {
    text.chars().zip(0..).collect()
}

/// Letters and where each is, as the edition's pattern reads them, with the place of each byte: each version bracket as an
/// ASCII one, and an em dash as a dash between spaces, with the spaces it lacks, which are at its place.
fn as_edition_reads(letters: &[(char, Place)]) -> (String, Vec<Place>) {
    let mut read = String::with_capacity(letters.len());
    let mut places = Vec::with_capacity(letters.len());
    let mut add = |letter: char, place: Place| {
        read.push(letter);
        places.resize(read.len(), place);
    };
    // Before the first letter is read as a space, so a dash there gets none: it starts the title, "—Remastered", or it's
    // where the look for a tag stopped.
    let mut before = ' ';
    for (index, &(letter, place)) in letters.iter().enumerate() {
        if letter == EM_DASH {
            if !is_space(before) {
                add(' ', place);
            }
            add('-', place);
            if letters.get(index + 1).is_some_and(|&(next, _)| !is_space(next)) {
                add(' ', place);
            }
        } else {
            add(ascii_bracket(letter), place);
        }
        before = letter;
    }
    (read, places)
}

/// "Song - Remastered 2012", "Song (2003 Remaster)" and "Song (feat. A)" are the song itself; "Song (Live; 2013 Remaster)"
/// and "Song - Stereo MC's Remix" are other recordings, so they keep their tags.
#[must_use]
pub fn without_edition_tag(title: &str) -> String {
    without_tags(title, GuestIn::Title)
}

/// The same when looking for an artist separator: a dash in "Song feat. A - Remix" belongs to the title.
pub(crate) fn without_video_tags(title: &str) -> String {
    without_tags(title, GuestIn::Video)
}

fn without_tags(title: &str, context: GuestIn) -> String {
    let narrow = Narrow::new(title);
    // A styled letter elsewhere in the title must not change the order in which guests and editions are cut.
    if !has_wide_guest(title, &narrow) {
        return cut_tags(CutTitle::new(title, &VERSION), context);
    }
    let mut cut = CutTitle::new(&narrow.read, &VERSION);
    // Read once, as each guest inside another takes a pass of its own.
    let places = narrow.places();
    let mut since = None;
    loop {
        let pass = cut.cuts();
        cut_guests(&mut cut, &narrow, &places, context, since);
        since = Some(pass);
        if cut.cuts() == pass {
            break;
        }
    }
    let kept = if cut.is_blank() { title.to_string() } else { narrow.kept(cut.is_kept()) };
    cut_tags(CutTitle::new(&kept, &VERSION), context)
}

/// Whether a guest's word, or the dot after it, is written in wide or styled letters.
fn has_wide_guest(title: &str, narrow: &Narrow) -> bool {
    !narrow.is_as_written()
        && FEATURING.all_in(&narrow.read).into_iter().any(|word| {
            let end = word.end;
            !title[narrow.start(word.start)..].starts_with(&narrow.read[word])
                || narrow.read[end..].starts_with('.') && narrow.written(end) != Some('.')
        })
}

fn cut_tags(mut cut: CutTitle, context: GuestIn) -> String {
    let (mut guests_since, mut marks_since) = (None, None);
    let mut look: Option<Look> = None;
    // How many cuts there were when the look was last found to hold.
    let mut looked_at = 0;
    // "Song - 2012 Remaster (Mono)" has two, and a title that's only a tag is left as it is.
    loop {
        let pass = cut.cuts();
        cut.cut_each(guests_since, |title, at, word| guest_end(title, at, word, context));
        guests_since = Some(pass);
        let marks = cut.cuts();
        cut.cut_each(marks_since, mark_end);
        marks_since = Some(marks);
        let found = look.filter(|look| !cut.cut_since(looked_at, look.start)).unwrap_or_else(|| edition_in(&cut));
        looked_at = cut.cuts();
        if let Some((first, last)) = found.tag {
            if names_other_recording(&cut.between(first, last + 1)) {
                return cut.kept();
            }
            // An em dash after another reads as one with the spaces it lacks, so a tag can start at the dash past the spaces
            // before it, "Song —— Remastered 2011": those spaces go with the tag, as they do before one dash.
            cut.cut(cut.spaces_start(first), last + 1);
        }
        look = Some(found);
        if cut.cuts() == pass || cut.is_blank() {
            return cut.before(pass);
        }
    }
}

/// The name without what it adds in brackets or after a dash: "Song (2018 Remix) (2024 Remaster)" is "Song".
#[must_use]
pub fn bare_title(title: &str) -> String {
    let text = trim(title);
    // It's text up to `end`, and the line break that ended it if a tag ended before that, as "$" may. Kept in place as each
    // tag goes, with where each bracket and dash before a place is, so a long title is read once.
    let marks = TrailingMarks::new(text);
    let mut end = before_line_break(text);
    let mut line_break = &text[end..];
    while let Some((start, after_dash)) = marks.tag_start(end, line_break) {
        // A tag that runs to the very end takes the spaces before it, and leaves the line break before those, if any.
        if !after_dash && !line_break.is_empty() {
            end = start;
            continue;
        }
        let kept = text[..start].trim_end_matches(is_blank);
        if kept.is_empty() {
            break;
        }
        end = before_line_break(kept);
        line_break = &kept[end..];
    }
    format!("{}{line_break}", &text[..end])
}

/// Where the line break that ends `text` starts, or its end.
fn before_line_break(text: &str) -> usize {
    text.strip_suffix(is_line_break).unwrap_or(text).len()
}

/// Whether a text after a dash says which recording it is: a recording note, "Live at Wembley", or an edition.
pub(super) fn names_recording(text: &str) -> bool {
    Notes::new(text).is_note(0..text.len(), true) || EDITION_TAG.is_in(&format!("x - {}", ascii_brackets(text)))
}

/// The first of the em dashes that end at `dash`, one after another, as Chinese writes a dash: "——".
pub(super) fn em_dashes_start(text: &str, dash: usize) -> usize {
    text[..dash].trim_end_matches(EM_DASH).len()
}

/// Where a bare title's last tag starts: a tag in brackets ends right before the text's end, or before the line break that
/// ends it, and a part after a dash runs from the last dash to the very end, line break and all. Between spaces an em dash
/// sets a tag apart, as a dash does; unspaced on a side, only where a recording note or an edition follows it, "Song—Live",
/// as it joins two words otherwise, "Love—Hate".
struct TrailingMarks<'t> {
    text: &'t str,
    /// The last bracket before each place, and the last dash that sets a tag apart.
    last_bracket: Vec<Option<usize>>,
    last_dash: Vec<Option<usize>>,
}

impl<'t> TrailingMarks<'t> {
    fn new(text: &'t str) -> Self {
        // Where what follows each place stops, at the next dash or the next bracket that opens: what an em dash sets apart is
        // read to there, so each letter is read for one em dash at most.
        let mut stops = text
            .char_indices()
            .filter(|(_, letter)| DASHES.contains(letter) || VERSION.opens.contains(letter))
            .map(|(at, _)| at)
            .peekable();
        let mut marks = Self { text, last_bracket: vec![None; text.len() + 1], last_dash: vec![None; text.len() + 1] };
        let (mut bracket, mut dash) = (None, None);
        for (at, letter) in text.char_indices() {
            while stops.next_if(|&stop| stop <= at).is_some() {}
            if VERSION.has(letter) {
                bracket = Some(at);
            }
            if DASHES.contains(&letter) && !marks.joins_words(at, letter, stops.peek().copied()) {
                dash = Some(at);
            }
            let after = at + letter.len_utf8();
            marks.last_bracket[at + 1..=after].fill(bracket);
            marks.last_dash[at + 1..=after].fill(dash);
        }
        marks
    }

    /// Whether the dash at `at` is an em dash that joins two words: unspaced on a side, with no note or edition after it.
    fn joins_words(&self, at: usize, dash: char, stop: Option<usize>) -> bool {
        let after = at + dash.len_utf8();
        let spaced = letter_before(self.text, at).is_some_and(is_space) && letter_at(self.text, after).is_some_and(is_space);
        dash == EM_DASH && !spaced && !names_recording(&self.text[after..stop.unwrap_or(self.text.len())])
    }

    /// In the text up to `end`, then `line_break`: where the last tag starts, and whether it's after a dash.
    fn tag_start(&self, end: usize, line_break: &str) -> Option<(usize, bool)> {
        let opens = |at: &usize| letter_at(self.text, *at).is_some_and(|letter| VERSION.opens.contains(&letter));
        let closer = letter_before(self.text, end).filter(|letter| VERSION.closes.contains(letter));
        let open = closer.and_then(|closer| self.last_bracket[end - closer.len_utf8()]).filter(opens);
        let in_brackets = open.map(|open| spaces_start(self.text, open));
        let after_dash = self.last_dash[end].filter(|&dash| dash > 0).and_then(|dash| self.dash_tag_start(dash, end, line_break));
        [after_dash.map(|dash| (dash, true)), in_brackets.map(|bracket| (bracket, false))].into_iter().flatten().min()
    }

    fn dash_tag_start(&self, dash: usize, end: usize, line_break: &str) -> Option<usize> {
        let letter = letter_at(self.text, dash)?;
        // The space after the dash is in the text up to `end`, not one a tag in brackets after it had, or it's the line
        // break. An em dash left here needs no spaces, only something after it.
        let after = letter_at(&self.text[..end], dash + letter.len_utf8()).or_else(|| line_break.chars().next())?;
        let spaced = letter_before(self.text, dash).is_some_and(is_space) && is_space(after);
        (spaced || letter == EM_DASH).then(|| spaces_start(self.text, em_dashes_start(self.text, dash)))
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::text::narrow;

    #[test]
    fn an_albums_remaster_is_said_in_brackets() {
        for (album, name) in [
            ("Canción Animal Remastered", "Canción Animal (Remastered)"),
            (" El Rito  remasterizado 2007 ", "El Rito (remasterizado 2007)"),
            ("Remastered", "Remastered"),
            ("Hits - Remastered", "Hits - Remastered"),
            ("Hits (2007 Remaster)", "Hits (2007 Remaster)"),
            ("Hits Remastered Again", "Hits Remastered Again"),
            ("Hits Remaster2007", "Hits Remaster2007"),
        ] {
            assert_eq!(album_with_its_edition(album), name, "{album}");
        }
    }

    #[test]
    fn guests_leave_the_name() {
        for (title, name) in [
            ("Despacito ft. Daddy Yankee", "Despacito"),
            ("6 ft. Under", "6 ft. Under"),
            ("Song（ｆｅａｔ． Guest）", "Song"),
            ("Song ft. X（Remix）", "Song（Remix）"),
            ("Song ft. 나비（NAVi）", "Song"),
            ("Song 𝐟𝐞𝐚𝐭. A (Live)", "Song (Live)"),
            ("Song (feat. a(feat. b(feat. c)))", "Song"),
            ("Song ft. X - Remix", "Song - Remix"),
            ("Song ft. X - Remastered (Live)", "Song (Live)"),
            ("Song (feat. A)\u{301}", "Song (feat. A)\u{301}"),
            ("Song feat. A)", "Song feat. A)"),
        ] {
            assert_eq!(
                without_guests_in(title, GuestIn::Title),
                if title.contains("a(feat") { "Song (feat. a(feat. b))" } else { name },
                "{title}"
            );
        }
        assert_eq!(without_guests("112 feat. Guest"), "112");
        assert_eq!(without_guests("Ｂａｎｄ ｆｅａｔ．Ｇｕｅｓｔ"), "Ｂａｎｄ ｆｅａｔ．Ｇｕｅｓｔ");
        assert_eq!(without_guests("Ｂａｎｄ ｆｅａｔ． Ｇｕｅｓｔ"), "Ｂａｎｄ");
    }

    #[test]
    fn editions_and_video_marks_leave_the_name() {
        for (title, name) in [
            ("Song - Remastered 2012", "Song"),
            ("Song (2003 Remaster) [Mono]", "Song"),
            ("Song—Remastered", "Song"),
            ("Song —— Remastered 2011", "Song"),
            ("Song (Live; 2013 Remaster)", "Song (Live; 2013 Remaster)"),
            ("Song - Stereo MC's Remix", "Song - Stereo MC's Remix"),
            ("Hits (Instrumentals, Remastered)", "Hits (Instrumentals, Remastered)"),
            ("Hits (Demos 2024 Remaster)", "Hits (Demos 2024 Remaster)"),
            ("Song (Mono Acapella)", "Song (Mono Acapella)"),
            ("Song (En Vivo; 2020 Remasterizado)", "Song (En Vivo; 2020 Remasterizado)"),
            ("Song (Ao Vivo Remasterizado)", "Song (Ao Vivo Remasterizado)"),
            ("Song (En Directo / Remastered 2003)", "Song (En Directo / Remastered 2003)"),
            ("Song - In Concert Remastered", "Song - In Concert Remastered"),
            ("Song (En Concierto) [Mono]", "Song (En Concierto)"),
            ("Song (En Concierto, Mono)", "Song (En Concierto, Mono)"),
            ("Song (Acústico, Remasterizado)", "Song (Acústico, Remasterizado)"),
            ("Song (Versión Acústica Remasterizada)", "Song (Versión Acústica Remasterizada)"),
            ("Song (Acoustique, Remastered)", "Song (Acoustique, Remastered)"),
            ("(電影《我的少女時代》主題曲)", "(電影《我的少女時代》主題曲)"),
            ("小幸運 (電影《我的少女時代》主題曲)", "小幸運"),
            ("Song (M/V)", "Song"),
            ("Song M/V (feat. A)", "Song"),
            ("Song ｆｔ. A - Mono", "Song"),
            ("ｆｔ. A", "ｆｔ. A"),
            ("（ｆｔ. A）", "（ｆｔ. A）"),
            ("Song [Radio Edit]\n", "Song\n"),
            ("Song ft. X - Remastered 2011)", "Song"),
        ] {
            assert_eq!(without_edition_tag(title), name, "{title}");
        }
        assert_eq!(without_video_tags("Song feat. A - Remix"), "Song");
    }

    #[test]
    fn a_long_title_of_guests_inside_guests_is_read_at_once() {
        let title = format!("Song {}{}", "(ｆｔ. a".repeat(50_000), ")".repeat(50_000));
        assert_eq!(without_edition_tag(&title), "Song");
    }

    #[test]
    fn a_bare_title_has_no_tags() {
        for (title, name) in [
            ("Song (2018 Remix) (2024 Remaster)", "Song"),
            ("Song - Live - Remix", "Song"),
            ("Song—Live", "Song"),
            ("Love—Hate", "Love—Hate"),
            ("后来——Live", "后来"),
            ("(Live)", "(Live)"),
            ("Song (Live)\u{85}", "Song\u{85}"),
            ("Song - \u{85}", "Song"),
            ("Song —", "Song —"),
            ("Song )", "Song )"),
        ] {
            assert_eq!(bare_title(title), name, "{title}");
        }
        assert_eq!(narrow("Ａ"), "A");
    }
}
