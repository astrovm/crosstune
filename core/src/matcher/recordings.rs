//! Which recording of a song a title or an album says it is: a part, a live take, a new performance.

use super::rows::{Row, part_on_album};
use super::same::{
    SAME_RECORDING_MS, SHOWN_MS, album_key, closest_first, disco_album_key, is_as_long, is_by_the_artist, is_same_album,
    is_same_recording_length, is_titled, link_length, matches, outside_brackets, with_guests_said, within,
};
use super::videos::is_tag;
use crate::Song;
use crate::names::{bare_title, narrow_name, same, same_version, with_guests, without_edition_tag, without_featuring};
use crate::notes::{LIVE_WORDS, word_list, written_words};
use crate::services::ItemType;
use crate::takes::{
    Take, after_dashes, album_versions, has_unplugged_tag, in_brackets, in_tags, in_tags_by, is_bare_live, is_live_tag, live_at_end, loose,
    names_disco, names_only_live, names_unplugged_show, notes_a_concert, notes_apart, requests_disco, says_another,
    says_another_besides_live, says_another_than_live, says_in_concert, says_live, says_live_on_album, sounds, sounds_but_in,
    without_added_songs,
};
use crate::text::delimiters::{CLOSES, DASHES, OPENS};
use crate::text::{is_blank, is_digit, is_letter, letter_at, letter_before, narrow, normalize, trim};
use std::borrow::Cow;
use std::collections::BTreeSet;
use std::sync::LazyLock;
use unicode_normalization::UnicodeNormalization;

/// These labels name a new performance, even when it runs as long as the original.
static RERECORDINGS: LazyLock<[String; 2]> = LazyLock::new(|| ["From THE FIRST TAKE", "重生版"].map(normalize));
/// What Deezer has at the end of the name of each song of a concert, in no brackets.
const LOOSE_SHOW: &str = " MTV Unplugged";
const LIVE_ALBUM_STARTS: [&str; 3] = ["live at ", "live in ", "live from "];
/// What Apple Music adds to a release named after its song.
const RELEASE_KINDS: [&str; 2] = [" - single", " - ep"];
const NEUTRAL_NOTES: [&str; 4] = ["mono", "stereo", "original", "album version"];
const REMASTERS: [&str; 4] = ["remaster", "remastered", "remasterizado", "remasterizada"];

/// The takes an unplugged concert is, whichever of them it says.
const OF_A_CONCERT: [Take; 2] = [Take::Live, Take::Acoustic];

/// The takes whose albums also have songs as they first came out: the original beside its remixes, or an artist's own cover.
const WITH_ORIGINALS: [Take; 2] = [Take::Remix, Take::Cover];
/// The takes with no singer, or nobody else. They last as long as the song, so its length says nothing of which it is.
pub(super) const AS_LONG_AS_THE_SONG: [Take; 3] = [Take::Instrumental, Take::Karaoke, Take::ACappella];
/// What a tag that names a part of a song starts with: "(Pt. 2)", "(Parts 1 & 2)".
const PART_LABELS: [&str; 4] = ["part", "pt", "parts", "pts"];
/// What comes before how many parts there are: "Part 2 of 3", "Pt. 2/3".
const OF_ALL_PARTS: [&str; 2] = ["of", "/"];
/// What comes between two parts named together: "Pt. 1 & 2".
const TOGETHER: [&str; 3] = ["&", "+", "and"];
/// What comes before the last of a run of parts, with all between them: "Pt. 1-5".
const UP_TO: [&str; 6] = ["-", "–", "~", "〜", "to", "through"];
/// What names a film's or a show's music: "(Show OST Part 2)".
const SOUNDTRACKS: [&str; 2] = ["ost", "soundtrack"];
/// How a part's number is written, from the first, but for its digits.
const PART_NUMBERS: [[&str; 2]; 10] = [
    ["i", "one"],
    ["ii", "two"],
    ["iii", "three"],
    ["iv", "four"],
    ["v", "five"],
    ["vi", "six"],
    ["vii", "seven"],
    ["viii", "eight"],
    ["ix", "nine"],
    ["x", "ten"],
];

/// How a song's name says a take that its album can say in other words: an unplugged concert is a live one, whichever it says,
/// and "(Instrumentals)" are each an "(Instrumental)".
const SAID_OF_A_SONG: [(Take, &str); 4] = [
    (Take::Live, " Live Unplugged"),
    (Take::Instrumental, " Instrumental"),
    (Take::Demo, " Demo"),
    (Take::ACappella, " Acapella Acappella"),
];

/// Whether an album of `title` by `artist` says it's a live one: by a live note, "Live at ...", "Ao Vivo Em ...", an unplugged
/// concert's name, or a live word and nothing else, as "En Vivo" is. Not when that's the title's own name too: "Live" on "Live" is a single
/// named after its song, in wide letters or with a sign, "Live™", too, as "Live in Harmony" on "Live in Harmony - Single" is, with a
/// guest or without.
pub(super) fn is_live_album(album: &str, title: &str, artist: &str) -> bool {
    let album = without_added_songs(trim(album)).to_lowercase();
    if !album_versions(&album).is_empty() {
        return false;
    }
    let named = RELEASE_KINDS.iter().find_map(|kind| album.strip_suffix(kind)).unwrap_or(&album);
    let letters = |name: &str| normalize(&narrow_name(&bare_title(&without_featuring(name))));
    let is_the_title = || letters(named) == letters(title);
    let starts_live = || LIVE_ALBUM_STARTS.iter().any(|start| album.starts_with(start));
    says_live(&album)
        || has_unplugged_tag(&album)
        || names_unplugged_show(&album, artist)
        || (names_only_live(&album) || says_in_concert(&album) || starts_live()) && !is_the_title()
}

/// A live album as a link names it, with its edition: "Hits (Live) (2019 Remaster)".
pub(super) fn is_live_release(album: &str, title: &str, artist: &str) -> bool {
    is_live_album(album, title, artist) || is_live_album(&without_edition_tag(album), title, artist)
}

/// The takes an album says its songs are: live, by its name or a tag, or karaoke, a remix or another, by a tag. An unplugged
/// concert is both live and acoustic, as its rows may be tagged "(Live)", "(Unplugged)" or "(アンプラグド)".
pub(super) fn takes_of_album(album: &str, title: &str, artist: &str) -> BTreeSet<Take> {
    let mut takes = album_versions(album);
    let is_live_on_album = says_live_on_album(album);
    if is_live_on_album || is_live_album(album, title, artist) {
        takes.insert(Take::Live);
    }
    if names_unplugged_show(trim(album), artist) || is_live_on_album && in_tags(&without_added_songs(album), true).contains(&Take::Acoustic)
    {
        takes.insert(Take::Acoustic);
    }
    takes
}

/// The same, and live too when a tag or the name before it says so beside another take, as "Hits (Live) (Instrumental)" and "Live at
/// Wembley (Instrumental)" do. Elsewhere a live remix is a remix, so a store's album of them excuses no live row. Karaoke too when it
/// only says it in its name.
fn all_takes_of_album(album: &str, title: &str, artist: &str) -> BTreeSet<Take> {
    let mut takes = takes_of_album(album, title, artist);
    if in_tags(&without_added_songs(album), false).contains(&Take::Live) || is_live_album(&bare_title(album), title, artist) {
        takes.insert(Take::Live);
    }
    if is_of_karaoke(album, title, artist) {
        takes.insert(Take::Karaoke);
    }
    takes
}

/// The takes the album of a link says.
pub(super) fn takes_of_own_album(song: &Song) -> BTreeSet<Take> {
    let album = song.album.as_deref().unwrap_or_default();
    let mut takes = takes_of_album(album, &song.title, &song.artist);
    if is_of_karaoke(album, &song.title, &song.artist) {
        takes.insert(Take::Karaoke);
    }
    takes
}

/// Whether an album says its songs are karaoke in its name, "Karaoke Hits", and neither the song nor the artist is only named so.
pub(super) fn is_of_karaoke(album: &str, title: &str, artist: &str) -> bool {
    is_karaoke_album(album) && ![title, artist].into_iter().any(is_karaoke_album)
}

/// The takes an album says, as a song's own name would say them.
fn in_a_songs_words(takes: &BTreeSet<Take>) -> String {
    SAID_OF_A_SONG.iter().filter(|(take, _)| takes.contains(take)).map(|(_, words)| *words).collect()
}

/// An album's name with how its song's own would say its takes, so "Song" on "Hits (アンプラグド)" is "Song (Live)".
pub(super) fn album_in_a_songs_words(name: &str, album: &str, artist: &str) -> String {
    format!("{album}{}", in_a_songs_words(&takes_of_album(album, name, artist)))
}

/// One that only has the karaoke too, "Song (Original & Karaoke)", isn't.
pub(super) fn is_karaoke_album(album: &str) -> bool {
    word_list(&without_added_songs(album)).iter().any(|word| word == "karaoke")
}

/// The takes a row says it is, by its tags and by its album.
pub(super) fn row_takes(name: &str, album: &str, artist: &str, artists: &[&str]) -> BTreeSet<Take> {
    let is_live = is_live_album(album, name, artist);
    let mut takes = in_tags_by(name, artists, true);
    if (is_live || takes.contains(&Take::Live)) && is_karaoke_album(album) {
        takes.insert(Take::Karaoke);
    }
    if is_live {
        takes.insert(Take::Live);
    }
    takes.extend(album_versions(album));
    takes
}

/// Whether a title says it's this take, so a row that is it may be the song. A loose "Remix" excuses only a remix; a word
/// such as "mix" alone still leaves the kind open.
pub(super) fn excuses(title: &str, take: Take) -> bool {
    let tags = in_tags(title, true);
    let has_other = tags.iter().any(|&tag| tag != Take::Live);
    if take == Take::Live {
        return says_live(title) && !has_other;
    }
    if has_other {
        return tags.contains(&take);
    }
    let loose = loose(title);
    loose.contains(&take) || loose.is_empty() && says_another_besides_live(title)
}

/// A title with a tag, or a word, that says it's a take of the song and not the song itself, in any script.
pub(super) fn says_take(title: &str) -> bool {
    says_live(title) || says_another(title).is_some() || says_another_besides_live(title)
}

pub(super) fn names_take(title: &str, take: Take) -> bool {
    in_tags(title, true).contains(&take) || take == Take::Live && says_live(title)
}

/// A live link's rows are live: only a version the link doesn't say itself, "Song (Live Remix)", is another. A guest's name
/// says none, as "(feat. Little Mix)", but a note right after it does, "feat. Guest（Club Mix）", which wide brackets hide. One
/// that says a version itself can be given another still, "Song (Live) (Acoustic) [Instrumental]". One sped up or slowed is
/// another too, whichever of the two says it.
pub(super) fn is_another_than_the_live_link(name: &str, song: &Song) -> bool {
    let is_another = |title: &str| says_another_than_live(&without_featuring(&narrow(title)));
    let is_unsaid = |take: &Take| *take != Take::Live && !names_take(&song.title, *take) && !loose(&song.title).contains(take);
    is_another(name) && (!is_another(&song.title) || in_tags(name, true).iter().any(is_unsaid))
        || sounds_but_in(name, &bare_title(&song.title)) != sounds(&song.title)
}

/// Whether a name is another version than the live take a live link names.
pub(super) fn adds_a_version_to_a_live_link(name: &str, song: &Song) -> bool {
    says_live(&song.title) && is_another_than_the_live_link(name, song)
}

/// The note of a remaster, and only that: "2009 Remaster".
fn is_remaster(words: &[String]) -> bool {
    words.iter().any(|word| REMASTERS.contains(&word.as_str()))
}

/// The song's name with a live note and nothing else: no remix, no re-recording, as "Song - Live" is.
pub(super) fn is_only_a_live_take(row: &Row, title: &str) -> bool {
    let bare = bare_title(&row.name);
    let notes = normalize(&format!("{}{}", row.name, row.album()));
    // A live remaster on an unmarked album does not rule out the named fallback. Its length also belongs to another edition.
    let is_remastered_live = row.is_live()
        && !is_live_album(row.album(), &row.name, row.artist())
        && is_remaster(&word_list(row.name.strip_prefix(bare.as_str()).unwrap_or(&row.name)));
    same(&bare, title)
        && !is_remastered_live
        && !says_another_besides_live(&row.name)
        && RERECORDINGS.iter().all(|label| !notes.contains(label.as_str()))
}

/// Whether a title says a live take, each note read on its own so a guest credit cannot hide a later recording label. None
/// when it has a note that says something else.
pub(super) fn title_says_live(name: &str) -> Option<bool> {
    // A line break at the end that trimming leaves, U+0085, would stay after the bare title and hide its notes.
    let title = name.trim_matches(|letter: char| is_blank(letter) || letter.is_control());
    let base = bare_title(title);
    let mut at = title.starts_with(base.as_str()).then_some(base.len())?;
    let mut live = false;
    while let Some(letter) = letter_at(title, at) {
        if is_blank(letter) {
            at += letter.len_utf8();
            continue;
        }
        let bracket = OPENS.iter().position(|&open| open == letter);
        let end = note_end(title, at, bracket)?;
        let note = &title[at..end];
        let label = note.trim_matches(|letter| !(is_letter(letter) || is_digit(letter))).to_lowercase();
        let is_guest = || {
            let has_dash = note.char_indices().any(|(place, _)| is_spaced_dash(title, at + place));
            bracket.is_some() && !trim(&with_guests("", note)).is_empty() && !has_dash
        };
        if is_live_tag(&label) && says_another(&format!("({label})")) == Some(Take::Live) {
            live = true;
        } else if !is_guest() && !is_neutral_note(&label) {
            return None;
        }
        at = end;
    }
    Some(live)
}

fn note_end(title: &str, at: usize, bracket: Option<usize>) -> Option<usize> {
    let after = at + letter_at(title, at).map_or(0, char::len_utf8);
    if let Some(kind) = bracket {
        return title[after..].find(CLOSES[kind]).map(|close| after + close + CLOSES[kind].len_utf8());
    }
    if !is_spaced_dash(title, at) {
        return None;
    }
    let next = title[after..].char_indices().find(|&(place, letter)| OPENS.contains(&letter) || is_spaced_dash(title, after + place));
    Some(next.map_or(title.len(), |(place, _)| after + place))
}

fn is_spaced_dash(title: &str, at: usize) -> bool {
    letter_at(title, at).is_some_and(|dash| {
        DASHES.contains(&dash)
            && letter_before(title, at).is_some_and(is_blank)
            && letter_at(title, at + dash.len_utf8()).is_some_and(is_blank)
    })
}

fn is_neutral_note(label: &str) -> bool {
    let words = word_list(label);
    let is_year = |word: &str| word.len() == 4 && word.chars().all(is_digit);
    NEUTRAL_NOTES.contains(&label) || is_remaster(&words) && words.iter().all(|word| REMASTERS.contains(&word.as_str()) || is_year(word))
}

/// A part of a longer song, "Song Pt. 2".
#[derive(Clone, Debug, PartialEq, Eq)]
pub(super) struct NumberedPart {
    pub(super) title: String,
    pub(super) number: String,
}

/// The part a title says it is at its end.
pub(super) fn numbered_part(title: &str) -> Option<NumberedPart> {
    let text = title.trim_end_matches(|letter| is_blank(letter) || CLOSES.contains(&letter) || letter == '»');
    let before = text.trim_end_matches(|letter: char| letter.is_ascii_digit());
    let part = if before.len() == text.len() {
        roman_part(text)
    } else {
        let number = text[before.len()..].trim_start_matches('0');
        part_with_label(before, if number.is_empty() { "0" } else { number })
    };
    part.filter(|part| !is_in_a_films_tag(&part.title))
}

/// Whether a text ends within a tag that says what film or show the song is from, "Song (From Film", "Song [Show OST": its parts
/// aren't the song's.
fn is_in_a_films_tag(text: &str) -> bool {
    let mut opened = Vec::new();
    for (at, letter) in text.char_indices() {
        if OPENS.contains(&letter) {
            opened.push(at + letter.len_utf8());
        } else if CLOSES.contains(&letter) {
            opened.pop();
        }
    }
    opened.first().is_some_and(|&at| {
        let tag = pieces(&text[at..]);
        tag.first().is_some_and(|word| word == "from") || tag.iter().any(|word| SOUNDTRACKS.contains(&word.as_str()))
    })
}

fn is_part_label(word: &str) -> bool {
    word.eq_ignore_ascii_case("part") || word.eq_ignore_ascii_case("pt")
}

fn part_with_label(before: &str, number: &str) -> Option<NumberedPart> {
    let before = before.trim_end_matches(is_blank);
    let before = before.strip_suffix('.').unwrap_or(before);
    let name = before.trim_end_matches(is_letter);
    let label = &before[name.len()..];
    if !is_part_label(label) {
        return None;
    }
    let title = name.trim_end_matches(|letter| is_blank(letter) || OPENS.contains(&letter) || ",:«".contains(letter));
    Some(NumberedPart { title: title.to_string(), number: number.to_string() })
}

/// A localized title may spell the same part with a Unicode Roman numeral after its name.
fn roman_part(title: &str) -> Option<NumberedPart> {
    let numeral = title.chars().next_back()?;
    let number = match numeral {
        'Ⅰ'..='Ⅻ' => u32::from(numeral) - u32::from('Ⅰ') + 1,
        'ⅰ'..='ⅻ' => u32::from(numeral) - u32::from('ⅰ') + 1,
        _ => return None,
    }
    .to_string();
    let before = &title[..title.len() - numeral.len_utf8()];
    let ends = |letter: char| is_blank(letter) || OPENS.contains(&letter);
    part_with_label(before, &number)
        .or_else(|| before.ends_with(ends).then(|| NumberedPart { title: before.trim_end_matches(ends).to_string(), number }))
}

pub(super) fn numbered_part_before_notes(title: &str) -> Option<NumberedPart> {
    numbered_part(title).or_else(|| numbered_part(&bare_title(title)))
}

/// Whether a title says it's one part of the song, after its name or in any of its tags: "Song, Pt. II", "Song (Part II) (Official
/// Video)". One with all, "Song (Pt. 1 & 2)", is the whole song.
pub(super) fn says_a_part(title: &str) -> bool {
    !numbers_every_part(title)
        && (numbered_part_before_notes(title).is_some()
            || in_brackets(title).into_iter().any(is_one_part)
            || after_dashes(&outside_brackets(title)).into_iter().any(|tag| numbered_part(tag).is_some() || is_one_part(tag))
            || ends_as_one_part(&bare_title(title)))
}

/// A title's words in ASCII letters and digits, in small, with each sign between them, as wide as they may be written.
fn pieces(title: &str) -> Vec<String> {
    let mut pieces: Vec<String> = Vec::new();
    let mut is_in_word = false;
    for letter in title.nfkc() {
        let goes_on = letter.is_ascii_alphanumeric();
        match pieces.last_mut().filter(|_| goes_on && is_in_word) {
            Some(word) => word.push(letter.to_ascii_lowercase()),
            None if is_blank(letter) => (),
            None => pieces.push(letter.to_ascii_lowercase().to_string()),
        }
        is_in_word = goes_on;
    }
    pieces
}

/// The part a label at the start of `pieces` numbers, "Pt. 2", and what follows it.
fn after_a_part(pieces: &[String]) -> Option<(i32, &[String])> {
    let (_, rest) = pieces.split_first().filter(|(label, _)| PART_LABELS.contains(&label.as_str()))?;
    after_a_number(rest.strip_prefix(&[".".to_string()]).unwrap_or(rest))
}

/// The number of a part that `pieces` start with, and what follows it.
fn after_a_number(pieces: &[String]) -> Option<(i32, &[String])> {
    let (word, rest) = pieces.split_first()?;
    let written = PART_NUMBERS.iter().zip(1..=10).find(|(words, _)| words.contains(&word.as_str())).map(|(_, number)| number);
    Some((written.or_else(|| word.parse().ok())?, rest))
}

/// The words before the first part a title names, its number, and what follows it.
fn around_a_part(pieces: &[String]) -> Option<(&[String], i32, &[String])> {
    (0..pieces.len()).find_map(|at| after_a_part(&pieces[at..]).map(|(number, rest)| (&pieces[..at], number, rest)))
}

/// The part that `pieces` join to the one before them, whether all between the two are meant too, and what follows it: "& 2", "and
/// Part Two", "-5".
fn joined_part(pieces: &[String]) -> Option<(i32, bool, &[String])> {
    // "1, 2, and 3" is "1, 2 and 3".
    let after_a_comma =
        pieces.strip_prefix(&[",".to_string()]).filter(|rest| rest.first().is_some_and(|with| TOGETHER.contains(&with.as_str())));
    let (with, next) = after_a_comma.unwrap_or(pieces).split_first()?;
    let (number, rest) = after_a_part(next).or_else(|| after_a_number(next))?;
    // A dash or a comma also comes before what's said of one part: "(Part 1, 2024)", "Part 1 - Two Hearts".
    let goes_on = |piece: &String| is_a_word(piece) && ![&TOGETHER[..], &UP_TO, &OF_ALL_PARTS].concat().contains(&piece.as_str());
    let is_part = || number < 100 && !rest.first().is_some_and(goes_on);
    let is_run = UP_TO.contains(&with.as_str());
    (TOGETHER.contains(&with.as_str()) || (is_run || with == ",") && is_part()).then_some((number, is_run, rest))
}

/// Whether a title names the parts of a song from the first on, and leaves none out: "(Pt. 1 & 2)", "(Part One and Part Two)", "(Pt.
/// 1-5)", not "(Part 1 & 2 of 3)", nor "(Part 1 & 3)".
fn numbers_every_part(title: &str) -> bool {
    let pieces = pieces(title);
    let Some((_, first, mut rest)) = around_a_part(&pieces) else { return false };
    let mut last = first;
    while let Some((next, is_run, after)) = joined_part(rest) {
        if next <= last || !is_run && next - 1 != last {
            return false;
        }
        (last, rest) = (next, after);
    }
    let all = rest.split_first().filter(|(of, _)| OF_ALL_PARTS.contains(&of.as_str())).and_then(|(_, all)| after_a_number(all));
    first == 1 && last > first && all.is_none_or(|(all, _)| all == last)
}

fn is_a_word(piece: &str) -> bool {
    piece.starts_with(|letter: char| letter.is_ascii_alphanumeric())
}

/// Whether a tag names one part of the song: with nothing before it but what a video is, "(Official Video Part 2 of 3)", or in a
/// concert, "(Live at Home, Part 2)". The part of anything else is a film's or a show's: "(Film: The End Part 2)".
fn is_one_part(tag: &str) -> bool {
    let is_the_songs = |before: &[String]| {
        let is_in_no_script = |piece: &String| !piece.starts_with(|letter| is_letter(letter) && letter <= '\u{ffff}');
        before.iter().all(|piece| is_tag(piece) || !is_a_word(piece) && is_in_no_script(piece))
            || before.iter().any(|piece| LIVE_WORDS.contains(&piece.as_str()))
    };
    around_a_part(&pieces(tag)).is_some_and(|(before, ..)| is_the_songs(before))
        || numbered_part(tag).is_some_and(|part| is_the_songs(&pieces(&part.title)))
}

/// Whether a name ends with a part's: "Song, Pt. II", "Song Part 2 of 3". A song's own can start with the word: "Part of Me".
fn ends_as_one_part(name: &str) -> bool {
    around_a_part(&pieces(name)).is_some_and(|(.., after)| match after {
        [] => true,
        [of, _] => OF_ALL_PARTS.contains(&of.as_str()),
        _ => false,
    })
}

/// Whether two titles are the same part, which each can spell with Part or Pt.
pub(super) fn is_same_part(wanted: Option<&NumberedPart>, other: Option<&NumberedPart>) -> bool {
    wanted
        .zip(other)
        .is_some_and(|(wanted, other)| !wanted.title.is_empty() && wanted.number == other.number && same(&wanted.title, &other.title))
}

/// What a link's title asks for besides the song.
#[derive(Debug)]
pub(super) struct Recording {
    pub(super) live: bool,
    pub(super) part: Option<NumberedPart>,
    title: String,
    /// The song's own name, without the title's notes.
    name: String,
    /// A live remix asks for both labels. Neither the concert alone nor a different live arrangement will do.
    arrangement: Option<BTreeSet<Take>>,
    /// The takes only the link's album says it is: "Song" on "Hits (Live)". The studio recording has the same name, and often lasts
    /// as long, so a row has to say one of them, by its name or its album.
    on_album: BTreeSet<Take>,
    /// That album's name, with how a song's own name says those takes.
    album: String,
    /// Whether the link's album is known, and neither it nor the title says a take.
    is_the_studios: bool,
    /// Whether the link's album says it's live in its own words, and not only by being unplugged.
    is_at_a_concert: bool,
    /// Whether the title says it's from a concert in a way that names no take, as "Song (MTV Unplugged)" does.
    notes_a_concert: bool,
    /// The takes that any word of the title, or its album, can name.
    may_be_on: BTreeSet<Take>,
    /// What the title says was done to its sound. Labels sell "Song (Sped Up)" next to the song.
    sounds: BTreeSet<String>,
}

/// Whether a row says it's this part of the song, by its name or its album, or a video by any of its names.
pub(super) fn part_said(part: &NumberedPart, row: &Row, is_video: bool) -> bool {
    let is_it = |other: Option<NumberedPart>| is_same_part(Some(part), other.as_ref());
    if is_video {
        return row.titles().iter().any(|name| is_it(numbered_part_before_notes(name)));
    }
    is_it(numbered_part_before_notes(&row.name)) || is_it(row.part_on_album())
}

/// Whether a store's song, album or artist is named as what's asked for. A song whose link's album alone says it's a take,
/// "Song" on "Hits (Live)", may say it in its name too, and has to say it there or by its own album. A blank album is one the
/// store doesn't say.
pub(super) fn is_titled_on(song: &Song, name: &str, album: &str, artist: &str) -> bool {
    if song.item != ItemType::Track {
        return is_titled(song, name, "");
    }
    let recording = Recording::of_link(song);
    let takes = in_a_songs_words(&takes_of_album(album, name, artist));
    (is_titled(song, name, &takes) || recording.is_titled_as_the_album(song, name))
        && (album.chars().all(is_blank) || recording.is_the_albums_take(name, album, artist))
}

/// The takes only a link's album says its song is, so a store may name another recording by the same name.
pub(super) fn takes_by_its_album(song: &Song) -> BTreeSet<Take> {
    if song.item == ItemType::Track { Recording::of_link(song).on_album } else { BTreeSet::new() }
}

/// The same, by one of its artists.
pub(super) fn matches_on(song: &Song, name: &str, album: &str, artist: &str, length: Option<u64>) -> bool {
    let (song, name) = with_guests_said(song, name, artist, length);
    is_titled_on(&song, &name, album, artist) && is_by_the_artist(&song, artist, length)
}

/// The album a store says its song is on, blank when it says none.
pub(super) fn album_of(found: &Song) -> &str {
    found.album.as_deref().unwrap_or_default()
}

/// Whether a store's song is what's asked for, by its names and one of its artists.
pub(super) fn is_named(song: &Song, found: &Song) -> bool {
    is_named_as_told(song, found) || is_named_by_its_own_word(song, found)
}

fn is_named_as_told(song: &Song, found: &Song) -> bool {
    is_named_alike(song, found) || is_named_acoustic(song, found) || is_named_live(song, found)
}

/// Whether a store doesn't say that the song is live, which its name alone can seem to say: "Live Is Life" for "Live Is Life
/// (Live)". The studio's goes by that name too, so it has to be about as long.
fn is_named_by_its_own_word(song: &Song, found: &Song) -> bool {
    let name = bare_title(&song.title);
    let is_left_out = says_live(&song.title) && word_list(&name).iter().any(|word| word == "live") && same(&name, &found.title);
    let title = || format!("{} (Live)", found.title);
    is_left_out
        && link_length(song).is_some()
        && is_as_long(song, found.length_ms)
        && matches_on(song, &title(), album_of(found), &found.artist, found.length_ms)
}

fn is_named_alike(song: &Song, found: &Song) -> bool {
    matches_on(song, &found.title, album_of(found), &found.artist, found.length_ms)
}

/// Whether it's named as [`matches_acoustic`] says. Only its length tells it's not another take, as a link may name no album, or
/// one of hits.
fn is_named_acoustic(song: &Song, found: &Song) -> bool {
    recordings_gap(song, found).is_some() && matches_acoustic(song, &found.title, album_of(found), &found.artist, found.length_ms)
}

/// Whether a store's name is the live song's once both say it was acoustic too, where one says it and the other only that it's live:
/// "Song (Live Acoustic)" for "Song (Live)" on "Unplugged", or the other way. All else they say has to match.
pub(super) fn matches_acoustic(song: &Song, name: &str, album: &str, artist: &str, length: Option<u64>) -> bool {
    let is_only_live = |title: &str| in_tags(title, true) == BTreeSet::from([Take::Live]);
    let with_it = |title: &str| format!("{title} (Acoustic)");
    if is_only_live(&song.title) {
        return matches_on(&Song { title: with_it(&song.title), ..song.clone() }, name, album, artist, length);
    }
    is_only_live(name) && matches_on(song, &with_it(name), album, artist, length)
}

/// Whether it's named as [`matches_live`] says. One concert's song can be told by its place only where both are on its album.
pub(super) fn is_named_live(song: &Song, found: &Song) -> bool {
    let is_one_concert = song.album.as_deref().zip(found.album.as_deref()).is_some_and(|(own, album)| is_one_concerts(own, album));
    recordings_gap(song, found).is_some()
        && matches_live(song, &found.title, album_of(found), &found.artist, found.length_ms, is_one_concert)
}

/// Whether a store's name is the song's once each that only says it's from a concert says so as "(Live)": "Luna (En Vivo)" for "Luna"
/// on "MTV Unplugged", or the other way. All else they say has to match.
pub(super) fn matches_live(song: &Song, name: &str, album: &str, artist: &str, length: Option<u64>, is_one_concert: bool) -> bool {
    let (ours, theirs) = (read_as_live(&song.title, is_one_concert), read_as_live(name, is_one_concert));
    let is_read = ours.is_some() || theirs.is_some();
    let link = Song { title: ours.unwrap_or_else(|| song.title.clone()), ..song.clone() };
    is_read && matches_on(&link, theirs.as_deref().unwrap_or(name), album, artist, length)
}

/// A title that only says it's from a concert, with that said as "(Live)": "Song (En Vivo)" and, when it's known to be the
/// `one_concert`, "Song (Live from MTV Unplugged, Brooklyn)" and "Song MTV Unplugged".
fn read_as_live(title: &str, one_concert: bool) -> Option<String> {
    let title = trim(title);
    let show = title.len().checked_sub(LOOSE_SHOW.len()).filter(|&at| one_concert && title.is_char_boundary(at));
    let is_note = |tag: &str| is_bare_live(tag) || one_concert && notes_a_concert(&format!("({tag})"));
    let note = || title.rfind([in_brackets(title), after_dashes(title)].concat().into_iter().rfind(|tag| is_note(tag))?);
    let at = show.filter(|&at| title[at..].eq_ignore_ascii_case(LOOSE_SHOW)).or_else(note)?;
    let name = trim(title[..at].trim_end_matches(OPENS));
    // A part said after the note is lost with it: "Song (En Vivo) (Part 2)".
    let loses_a_part = says_a_part(title) && !says_a_part(name);
    let says_more = says_another_than_live(title) || loses_a_part || !sounds(title).is_empty();
    (!name.is_empty() && !says_more).then(|| format!("{name} (Live)"))
}

/// Whether two albums are one concert's, by a name that holds all the words of the other: "Comfort y Música Para Volar" and "MTV
/// Unplugged: Comfort y Música para Volar". One word alone, "Live", can be any's.
fn is_one_concerts(own: &str, album: &str) -> bool {
    let words = |name: &str| written_words(&without_edition_tag(name)).into_iter().collect::<BTreeSet<String>>();
    let (own, album) = (words(own), words(album));
    own == album && !own.is_empty() || own.len().min(album.len()) > 1 && (own.is_subset(&album) || album.is_subset(&own))
}

/// How far a store's length is from the link's, when it may be the same recording by it.
fn recordings_gap(song: &Song, found: &Song) -> Option<u64> {
    let gap = link_length(song)?.abs_diff(found.length_ms?);
    (gap <= SAME_RECORDING_MS).then_some(gap)
}

/// Whether a link is to a concert's song, by its title or its album.
pub(super) fn is_a_concerts(song: &Song) -> bool {
    says_live(&song.title) || takes_by_its_album(song).contains(&Take::Live)
}

/// What a store found for a concert's song, with those named so that may be the same recording first, the nearest one first:
/// another concert's goes by the same name, and can last about as long. Of two as near, the one of the link's own name comes
/// first. One that doesn't say it's live comes last.
pub(super) fn nearest_concert_first<F>(song: &Song, mut found: Vec<F>, read: impl Fn(&F) -> Song) -> Vec<F> {
    if is_a_concerts(song) {
        found.sort_by_cached_key(|one| {
            let one = read(one);
            let gap = recordings_gap(song, &one).filter(|_| is_named_as_told(song, &one));
            gap.map_or_else(|| (u64::MAX, is_named_by_its_own_word(song, &one)), |gap| (gap, !is_named_alike(song, &one)))
        });
    }
    found
}

/// Whether a store's song is the one on the link's live album, by an album the store doesn't say is live: "Song" on "Hits" for
/// "Song" on "Hits (Live)". Only as long as the link's, to the second it's shown to, as the studio's may have those names too.
pub(super) fn is_on_its_unmarked_album(song: &Song, found: &Song) -> bool {
    let (name, album, artist) = (&found.title, album_of(found), &found.artist);
    takes_by_its_album(song) == BTreeSet::from([Take::Live])
        && matches(song, name, artist, found.length_ms)
        && link_length(song).is_some_and(|wanted| within(found.length_ms, wanted, SHOWN_MS))
        && is_on_an_album_named_so(song, found)
        && song.album.as_deref().is_some_and(|own| says_no_more(album, own))
        && takes_of_album(album, name, artist).is_empty()
}

/// The link's song on its album as a store calls it, when only the store says that album is live: "Hits (Live)" for "Hits". By a
/// song of that album as long as the link's, to the second it's shown to, as the studio's may have those names too.
pub(super) fn on_its_live_album(song: &Song, found: &Song) -> Option<Song> {
    let (own, album) = (song.album.as_deref()?, found.album.as_deref()?);
    let there = Song { album: Some(album.to_string()), ..song.clone() };
    let is_it = takes_by_its_album(&there) == BTreeSet::from([Take::Live])
        && is_on_an_album_named_so(song, found)
        && says_no_more(own, album)
        && link_length(song).is_some_and(|wanted| within(found.length_ms, wanted, SHOWN_MS))
        && is_named(&there, found);
    is_it.then_some(there)
}

/// What a store is asked for, and which of what it found may be that. When it finds the song only on the link's album and says that
/// one is live, it's asked for by its own name for the album, and is one of those, as another concert's may be as long. One the
/// link's album allows comes first, when it may be the same recording by its length, or is on that album. So does the album closest
/// to the link's.
pub(super) fn as_the_store_has_it<F>(song: &Song, mut found: Vec<F>, read: impl Fn(&F) -> Song) -> (Cow<'_, Song>, Vec<F>) {
    found = closest_first(song, found, |found| read(found).title);
    found = its_take_first(song, nearest_concert_first(song, found, &read), |found| read(found).album);
    let Some(wanted) = link_length(song) else { return (Cow::Borrowed(song), found) };
    let is_the_links = |found: &Song| {
        is_named(song, found)
            && (is_same_recording_length(found.length_ms, wanted)
                || is_as_long(song, found.length_ms) && is_on_an_album_named_so(song, found))
    };
    let all: Vec<Song> = found.iter().map(&read).collect();
    let live = if all.iter().any(is_the_links) { None } else { all.iter().find_map(|found| on_its_live_album(song, found)) };
    let Some(live) = live else { return (Cow::Borrowed(song), found) };
    found.retain(|found| on_its_live_album(song, &read(found)).is_some());
    (Cow::Owned(live), found)
}

/// Whether two songs' albums go by one name but for their notes.
fn is_on_an_album_named_so(song: &Song, found: &Song) -> bool {
    let bare = |song: &Song| song.album.as_deref().map(bare_title);
    bare(song).zip(bare(found)).is_some_and(|(own, album)| is_same_album(&own, &album))
}

/// What's on no album of the link's own album's name.
pub(super) const ELSEWHERE: usize = usize::MAX;

/// How far what a store found is from the link's own album, by its name, when the link is to a take, as a concert's. Another
/// concert's song goes by the same name and can last about as long, so only its album tells the two apart, or only a note after
/// that: "Hits (Live at Paris)" lacks the one of "Hits (Live at Wembley)".
pub(super) fn far_from_its_album<'s, F>(song: &'s Song, album: impl Fn(&F) -> Option<String> + 's) -> impl Fn(&F) -> usize + 's {
    let own = song.album.as_deref().filter(|_| says_a_take(&song.title) || !takes_by_its_album(song).is_empty());
    move |found| {
        let named_so = own.zip(album(found)).filter(|(own, album)| is_same_album(&bare_title(own), &bare_title(album)));
        named_so.map_or(ELSEWHERE, |(own, album)| tags_lacked(own, &album))
    }
}

/// What a store found with the nearest to the link's album first, each in the order found.
pub(super) fn its_take_first<'s, F>(song: &'s Song, mut found: Vec<F>, album: impl Fn(&F) -> Option<String> + 's) -> Vec<F> {
    found.sort_by_cached_key(far_from_its_album(song, album));
    found
}

/// Whether an album's tags, but for its edition, are all the `other`'s too: not "Hits (Studio Version)" for "Hits (Live)", nor
/// "Hits (Studio)" for "Hits (Live at Studio 54)".
fn says_no_more(album: &str, other: &str) -> bool {
    tags_lacked(album, other) == 0
}

/// How many of an album's tags, but for its edition, the `other` doesn't have.
fn tags_lacked(album: &str, other: &str) -> usize {
    let tags = |name: &str| {
        let (name, bare) = (trim(name), bare_title(name));
        notes_apart(name.strip_prefix(bare.as_str()).unwrap_or(name))
    };
    tags(&without_edition_tag(album)).difference(&tags(other)).count()
}

/// Whether a title says it's a take, and not only its album.
fn says_a_take(title: &str) -> bool {
    says_live(title) || says_another(title).is_some()
}

/// The takes of a title that says it's live and something else too.
pub(super) fn live_arrangement(title: &str) -> Option<BTreeSet<Take>> {
    Some(in_tags(title, true)).filter(|takes| takes.len() > 1 && takes.contains(&Take::Live))
}

impl Recording {
    pub(super) fn of(title: &str) -> Self {
        let title = trim(title);
        let (live, part, arrangement) = (live_at_end(title), numbered_part(title), live_arrangement(title));
        Self {
            live,
            part,
            title: normalize(title),
            name: bare_title(title),
            arrangement,
            on_album: BTreeSet::new(),
            album: String::new(),
            is_the_studios: false,
            is_at_a_concert: false,
            notes_a_concert: notes_a_concert(title),
            may_be_on: loose(title).union(&in_tags(title, true)).copied().collect(),
            sounds: sounds(title),
        }
    }

    /// The same, with what the link's album says when its title says nothing. A word of the title that can be in a song's own
    /// name, as in "Piano Man", only says the take it names.
    pub(super) fn of_link(song: &Song) -> Self {
        let takes = song.album.as_ref().map(|album| all_takes_of_album(album, &song.title, &song.artist)).unwrap_or_default();
        let mut named = Self::of(&song.title);
        named.may_be_on.extend(&takes);
        let Some(album) = song.album.as_ref().filter(|_| !says_a_take(&song.title)) else { return named };
        let on_album: BTreeSet<Take> = takes.difference(&loose(&song.title)).copied().collect();
        let is_the_studios = on_album.is_empty() && !album.chars().all(is_blank);
        let is_unplugged = has_unplugged_tag(album) || names_unplugged_show(trim(album), &song.artist);
        let is_at_a_concert = on_album.contains(&Take::Live) && !is_unplugged;
        let album = format!("{album}{}", in_a_songs_words(&on_album));
        Self { on_album, album, is_the_studios, is_at_a_concert, ..named }
    }

    /// Whether the link's album says it's another take than a live one, which a live row isn't.
    pub(super) fn is_another_take_by_its_album(&self) -> bool {
        self.on_album.iter().any(|take| *take != Take::Live)
    }

    /// Whether a title says what only the link's album does: "Song (Live)" for "Song" on "Hits (Live)", but no take that's only a word
    /// of the album's own name, as "Song (Live) (Instrumental)" does for "Song" on "Live Forever (Instrumental)".
    pub(super) fn is_titled_as_the_album(&self, song: &Song, title: &str) -> bool {
        let is_the_albums = |take: Take| {
            self.on_album.contains(&take) || loose(&song.title).contains(&take) || take == Take::Karaoke && is_karaoke_album(&self.album)
        };
        !self.on_album.is_empty()
            && same_version(title, &song.title, &self.album)
            && in_tags(title, true).into_iter().all(is_the_albums)
            && (!says_live(title) || is_the_albums(Take::Live))
    }

    /// Whether a name or its album says the takes the link's album does, when only that says some, and its album no more: not
    /// "Hits (Acoustic) (Instrumental)" for "Hits (Acoustic)", nor the other way, though an album that's either is live and acoustic alike
    /// when it's a concert unplugged, and only then: a studio session is no "Hits (Live at Wembley) (Acoustic)". A name that says one
    /// itself may be on an album of remixes or covers, as "Song (Live)" on "Song (Remix)" is. When the link's says none, "Hits", theirs
    /// says no other recording, as "Hits (Live)" does: remixes come with their original, and covers are the artist's own. When it isn't
    /// known, the length tells most of them apart, but no "Hits (Instrumental)".
    fn is_the_albums_take(&self, name: &str, album: &str, artist: &str) -> bool {
        let (mut ours, mut theirs) = (self.on_album.clone(), all_takes_of_album(album, name, artist));
        // A concert that both names say, as "(MTV Unplugged)", needs no album to say it too.
        if self.notes_a_concert && notes_a_concert(name) {
            for takes in [&mut ours, &mut theirs] {
                takes.retain(|take| !OF_A_CONCERT.contains(take));
            }
        }
        if self.on_album.is_empty() {
            let may_be = |take: &Take| !self.is_the_studios && (!AS_LONG_AS_THE_SONG.contains(take) || self.may_be_on.contains(take));
            let is_the_same = |take: &Take| WITH_ORIGINALS.contains(take) || loose(name).contains(take) || may_be(take);
            return theirs.iter().all(is_the_same);
        }
        let is_said = |take: &&Take| names_take(name, **take) || theirs.contains(take);
        let (concert, others): (Vec<&Take>, Vec<&Take>) = ours.iter().partition(|take| OF_A_CONCERT.contains(take));
        let is_the_concert = concert.iter().any(|take| theirs.contains(take));
        let is_the_performance = match concert.iter().find(|take| ***take == Take::Live) {
            Some(live) if self.is_at_a_concert => is_said(live),
            _ => concert.is_empty() || concert.iter().any(is_said),
        };
        let mut more = theirs.difference(&ours).filter(|take| !(is_the_concert && OF_A_CONCERT.contains(take)));
        is_the_performance
            && others.iter().all(is_said)
            && more.all(|take| loose(name).contains(take) || says_a_take(name) && WITH_ORIGINALS.contains(take))
    }

    /// Whether a name and its album say no new performance the link doesn't.
    pub(super) fn is_no_rerecording(&self, name: &str, album: &str) -> bool {
        let labels = normalize(&format!("{name} {album}"));
        RERECORDINGS.iter().all(|label| !labels.contains(label.as_str()) || self.title.contains(label.as_str()))
    }

    /// Whether a row whose name can't be read against the link's says it's no other recording. An album such as "Karaoke Hits" can be
    /// any collection, so only a link that names its own album is held to it.
    pub(super) fn may_be(&self, row: &Row) -> bool {
        self.is_no_rerecording(&row.name, row.album())
            && (self.on_album.is_empty() && !self.is_the_studios || self.is_the_albums_take(&row.name, row.album(), row.artist()))
    }

    /// Whether a result is the recording asked for. `full` is all of its name, when `name` is one of those it goes by.
    pub(super) fn is(&self, name: &str, album: &str, artist: &str, full: &str) -> bool {
        let is_the_part = self.part.as_ref().is_none_or(|part| {
            numbered_part_before_notes(name).or_else(|| part_on_album(name, album)).is_some_and(|theirs| theirs.number == part.number)
        });
        self.arrangement.as_ref().is_none_or(|takes| *takes == row_takes(full, album, artist, &[artist]))
            && self.is_no_rerecording(full, album)
            && sounds_but_in(full, &self.name).is_subset(&self.sounds)
            && is_the_part
            && (!self.live || says_live(name) || is_live_album(album, name, artist))
            && self.is_the_albums_take(name, album, artist)
    }

    pub(super) fn is_row(&self, row: &Row) -> bool {
        self.is(&row.name, row.album(), row.artist(), &row.name)
    }

    /// Whether the link asks for a new performance, and a name says it too.
    pub(super) fn is_the_same_rerecording(&self, name: &str) -> bool {
        let name = normalize(name);
        RERECORDINGS.iter().any(|label| self.title.contains(label.as_str()) && name.contains(label.as_str()))
    }

    /// The same for a video, by any of the names in its title.
    pub(super) fn is_video(&self, row: &Row) -> bool {
        row.titles().iter().any(|name| self.is(name, "", row.artist(), &row.name))
    }
}

pub(super) fn asks_for_disco(song: &Song) -> bool {
    requests_disco(&song.title) || song.album.as_deref().is_some_and(requests_disco)
}

/// Whether a link is to a disco version, which can rule out opening a row, not using it as evidence.
#[derive(Debug)]
pub(super) struct Disco {
    pub(super) named: bool,
    /// The song's name without the note its title has.
    pub(super) title: Option<String>,
    /// The same of its album.
    pub(super) album: Option<String>,
    length: Option<u64>,
}

impl Disco {
    pub(super) fn of(song: &Song) -> Self {
        let title = Some(&song.title).filter(|title| song.item == ItemType::Track && requests_disco(title));
        Self {
            named: asks_for_disco(song),
            title: title.map(|title| disco_album_key(title)).filter(|title| !title.is_empty()),
            album: song.album.as_deref().filter(|album| requests_disco(album)).map(disco_album_key),
            length: link_length(song),
        }
    }

    pub(super) fn is_titled(&self, name: &str) -> bool {
        requests_disco(name) && self.title.as_ref() == Some(&disco_album_key(name))
    }

    pub(super) fn is_on_album(&self, name: &str) -> bool {
        requests_disco(name) && self.album.as_ref() == Some(&disco_album_key(name))
    }

    pub(super) fn marks(row: &Row, video: bool) -> bool {
        names_disco(&row.name) || !video && names_disco(row.album())
    }

    pub(super) fn allows(&self, row: &Row, video: bool) -> bool {
        if self.title.is_some() {
            return Self::marks(row, video) || requests_disco(&row.name);
        }
        self.named
            || !Self::marks(row, video)
            || self.length.is_some_and(|wanted| is_same_recording_length(row.length.filter(|&length| length > 0), wanted))
    }

    /// For a link that names no disco take, the row without the note that's nearest the link, within 3 seconds of it, over a
    /// marked one listed first; not when a marked row is nearer. Only allowed rows come here, and a marked row is allowed only
    /// by the link's length, so there's always one.
    pub(super) fn unmarked_as_long<'r>(&self, rows: &[&'r Row]) -> Option<&'r Row> {
        let wanted = self.length?;
        let away = |row: &Row| row.length.map_or(u64::MAX, |length| length.abs_diff(wanted));
        let unmarked = rows.iter().filter(|row| !Self::marks(row, false) && is_same_recording_length(row.length, wanted));
        let nearest = unmarked.min_by_key(|row| away(row)).copied()?;
        (!rows.iter().any(|row| Self::marks(row, false) && away(row) < away(nearest))).then_some(nearest)
    }

    /// Whether a song row's own video, the same one in the videos, says it's a disco take the link isn't.
    pub(super) fn marks_its_video(&self, row: &Row, videos: &[Row]) -> bool {
        !self.named && videos.iter().any(|video| video.id == row.id && !self.allows(video, true))
    }
}

/// The two ways two albums' names are compared: as named, and then without their "(2019 Remaster)".
pub(super) fn album_keys(name: &str) -> [String; 2] {
    [album_key(name), album_key(&without_edition_tag(name))]
}

/// Whether the song is its album's title track. The store may add an edition to the album alone; a different take, such as
/// "(Live)", still matters.
pub(super) fn is_title_track(album: &str, song: &str) -> bool {
    if album_keys(album).iter().zip(&album_keys(song)).any(|(album, song)| album == song) {
        return true;
    }
    let bare = bare_title(album);
    let note = normalize(trim(album).strip_prefix(bare.as_str()).unwrap_or(trim(album)));
    album_key(&bare) == album_key(song) && matches!(note.as_str(), "deluxe" | "deluxeedition")
}

#[cfg(test)]
mod tests {
    use super::super::rows::tests::row;
    use super::super::same::as_long_first;
    use super::*;

    #[test]
    fn a_guests_name_is_no_version_of_a_live_link() {
        let adds = |link: &str, name: &str| adds_a_version_to_a_live_link(name, &Song::new(link, "Band"));
        assert!(!adds("Song (Live)", "Song (Live) (feat. Little Mix)"));
        assert!(adds("Song (Live)", "Song (Live) (feat. Little Mix) (Club Mix)"));
        assert!(!adds("Song (Live)", "Song (Live)（feat. Little Mix）"));
        assert!(adds("Song (Live)", "Song (Live) feat. Guest（Club Mix）"));
        assert!(adds("Song (Live) (feat. Little Mix)", "Song (Live) (Club Mix)"));
        assert!(!adds("Song (Live) (Club Mix)", "Song (Live) (Club Mix)"));
        assert!(!adds("Song", "Song (Club Mix)"));
    }

    #[test]
    fn a_live_row_on_a_karaoke_album_is_karaoke_too() {
        let takes = |name: &str, album: &str| row_takes(name, album, "Band", &["Band"]);
        let both = BTreeSet::from([Take::Live, Take::Karaoke]);
        assert_eq!(takes("Song (Live)", "Karaoke Hits"), both);
        assert_eq!(takes("Song", "Karaoke Hits (Live)"), both);
        assert_eq!(takes("Song (Live)", "Hits"), BTreeSet::from([Take::Live]));
        // Of a plain row, its album's name alone says nothing.
        assert!(takes("Song", "Karaoke Hits").is_empty());
    }

    #[test]
    fn a_take_is_said_by_any_of_a_titles_words_or_tags() {
        for title in ["Song: Live", "Song - Live [Explicit]", "Song (Sped Up)"] {
            assert!(says_take(title), "{title}");
        }
        assert!(!says_take("Song") && !says_take("Song [Explicit]"));
    }

    #[test]
    fn a_version_of_a_live_versions_own_is_another() {
        let adds = |link: &str, name: &str| adds_a_version_to_a_live_link(name, &Song::new(link, "Band"));
        for (link, name, is_another) in [
            ("Song (Live) (Acoustic)", "Song (Live) (Acoustic) [Instrumental]", true),
            ("Song (Live) (Acoustic)", "Song (Acoustic) (Instrumental)", true),
            ("Song (Live) (Remix)", "Song (Live) (Remix) (Karaoke)", true),
            ("Song (Live) (Acoustic)", "Song (Live) (Acoustic)", false),
            ("Song (Live Acoustic)", "Song (Live) (Acoustic)", false),
            ("Song (Live at Home, Acoustic)", "Song (Live) (Acoustic)", false),
            ("Song (Live) (Acoustic)", "Song (Live) [Unplugged]", false),
            ("Song (Live) (Off Vocal)", "Song (Live) (Instrumental)", false),
            ("Song (Live)", "Song (Live) (Off Vocal)", true),
            ("Song (ライブ)", "Song (Live) (인스트)", true),
        ] {
            assert_eq!(adds(link, name), is_another, "{link}: {name}");
        }
    }

    #[test]
    fn a_changed_sound_is_another_version_of_a_live_link() {
        let adds = |link: &str, name: &str| adds_a_version_to_a_live_link(name, &Song::new(link, "Band"));
        for (link, name, is_another) in [
            ("Song (Live)", "Song (Live) [Sped Up]", true),
            ("Song (Live) - Sped Up", "Song (Live)", true),
            ("Song (Live) - Sped Up", "Song (Live) [Sped Up]", false),
            ("Song (Live) - Sped Up", "Song (Live) [Slowed]", true),
            ("Song (Live) feat. Speed", "Song (Live)", false),
        ] {
            assert_eq!(adds(link, name), is_another, "{link}: {name}");
        }
    }

    #[test]
    fn what_is_on_a_takes_own_album_comes_first() {
        let first = |title: &str, album: Option<&str>| {
            let link = Song { album: album.map(str::to_string), ..Song::new(title, "Band") };
            let found =
                vec![None, Some("Best"), Some("Hits"), Some("Live at Home"), Some("Hits (Live)"), Some("LIVE AT HOME (Remastered)")];
            its_take_first(&link, found, |album| album.map(str::to_string)).into_iter().flatten().collect::<Vec<_>>()
        };
        let as_found = ["Best", "Hits", "Live at Home", "Hits (Live)", "LIVE AT HOME (Remastered)"];
        assert_eq!(first("Song", Some("Live at Home")), ["Live at Home", "LIVE AT HOME (Remastered)", "Best", "Hits", "Hits (Live)"]);
        assert_eq!(first("Song", Some("Hits (Live)")), ["Hits (Live)", "Hits", "Best", "Live at Home", "LIVE AT HOME (Remastered)"]);
        assert_eq!(first("Song (Live)", Some("Hits")), ["Hits", "Hits (Live)", "Best", "Live at Home", "LIVE AT HOME (Remastered)"]);
        for (title, album) in [("Song", Some("Hits")), ("Song", None), ("Song (Live)", None), ("Song (Live)", Some("Live at Work"))] {
            assert_eq!(first(title, album), as_found, "{title} on {album:?}");
        }
    }

    #[test]
    fn a_concerts_song_is_it_where_a_store_says_its_acoustic_too() {
        let on = |title: &str, album: &str, seconds: u64| Song {
            album: Some(album.to_string()),
            length_ms: Some(seconds * 1000),
            ..Song::new(title, "Band")
        };
        let unplugged = "Unplugged In New York";
        let theirs = "Unplugged In New York (Live Acoustic)";
        for (title, name, album, seconds, is_it) in [
            ("Song (Live)", "Song (Live Acoustic)", theirs, 254, true),
            ("Song - Live", "Song (Live) [Acoustic]", unplugged, 254, true),
            ("Song (Live Acoustic)", "Song (Live)", theirs, 254, true),
            ("Song (Live)", "Song (Live Acoustic)", theirs, 257, true),
            // Of another length, it may be another take, whatever its album.
            ("Song (Live)", "Song (Live Acoustic)", theirs, 258, false),
            ("Song (Live Acoustic)", "Song (Live)", theirs, 250, false),
            ("Song (Live)", "Song (Live Acoustic)", "Best (Live Acoustic)", 254, true),
            ("Song (Live)", "Song (Live Acoustic)", "Best (Live Acoustic)", 258, false),
            ("Song (Live)", "Song (Live Remix)", unplugged, 254, false),
            ("Song (Live)", "Song (Live Acoustic) [Instrumental]", unplugged, 254, false),
            ("Song (Live Acoustic) [Sped Up]", "Song (Live)", unplugged, 254, false),
            ("Song (Live Acoustic) (Part 2)", "Song (Live)", unplugged, 254, false),
            ("Song (Live Acoustic) [Sped Up]", "Song (Live) [Sped Up]", unplugged, 254, true),
            ("Song (Live)", "Other (Live Acoustic)", unplugged, 254, false),
            ("Song (Live Remix)", "Song (Live)", unplugged, 254, false),
            ("Song (Acoustic)", "Song (Live)", unplugged, 254, false),
            ("Song", "Song (Live Acoustic)", unplugged, 254, false),
        ] {
            assert_eq!(is_named(&on(title, unplugged, 254), &on(name, album, seconds)), is_it, "{title}: {name} on {album}, {seconds}");
        }
        // An album that says it's a concert says so for its songs.
        for (album, is_it) in [(unplugged, true), ("Hits (Live)", true), ("Hits", false)] {
            assert_eq!(is_named(&on("Song (Live)", album, 254), &on("Song (Acoustic)", album, 254)), is_it, "{album}");
        }
        let own = on("Song (Live Acoustic)", theirs, 254);
        let link = on("Song (Live)", unplugged, 254);
        assert!(is_named(&Song { album: None, ..link.clone() }, &own));
        assert!(is_named(&link, &Song { album: None, ..own.clone() }));
        assert!(!is_named(&Song { length_ms: None, ..link.clone() }, &own));
        assert!(!is_named(&link, &Song { length_ms: None, ..own }));
    }

    /// One store writes the concert after each song's name, in the language it was sung in or by its place, and another only on the album.
    #[test]
    fn a_concerts_song_is_it_however_a_store_says_its_live() {
        let on = |title: &str, album: Option<&str>, seconds: u64| Song {
            album: album.map(str::to_string),
            length_ms: Some(seconds * 1000),
            ..Song::new(title, "Band")
        };
        let (music, show) = (Some("MTV Unplugged: Música de Fondo"), Some("MTV Unplugged"));
        for (title, album, name, theirs, is_it) in [
            ("Luna", music, "Luna (En Vivo)", Some("MTV Unplugged Música De Fondo"), true),
            ("Song", show, "Song (Live from MTV Unplugged, Brooklyn, NY - May 1997)", show, true),
            ("Song", show, "Song - Live from MTV Unplugged, Brooklyn, NY - May 1997", show, true),
            ("Song", music, "Song MTV Unplugged", Some("Música De Fondo"), true),
            ("Song", show, "Song (Unplugged) [2012 Remaster]", show, true),
            ("Song (You and Me)", show, "Song (You and Me) (En Vivo)", show, true),
            ("Song (Live at Wembley)", Some("Wembley 1986"), "Song (Live)", Some("Wembley 1986 (Live)"), true),
            // However it's written, live is live, on any album or none.
            ("Song (Live)", Some("Hits"), "Song (En Vivo)", Some("Best"), true),
            ("Song (ライブ)", None, "Song (Ao Vivo)", Some("Best"), true),
            ("Song", show, "Song (En Vivo)", Some("Best"), true),
            ("Song", show, "Song - En Vivo - Remastered", Some("Best"), true),
            ("Song, Pt. 2", show, "Song, Pt. 2 (En Vivo)", Some("Best"), true),
            // A place says which concert it is.
            ("Song", show, "Song (Live from MTV Unplugged, Brooklyn)", Some("Best"), false),
            ("Song (Live at Wembley)", Some("Live at Wembley"), "Song (Live in Rio)", Some("Live in Rio"), false),
            ("Song (Live at Wembley)", Some("Live"), "Song (Live in Rio)", Some("Live in Rio"), false),
            ("Song", show, "Song MTV Unplugged", None, false),
            // All else they say has to match.
            ("Song", show, "Song (You and Me) (En Vivo)", show, false),
            ("Song", show, "Song (En Vivo) (Remix)", show, false),
            ("Song", show, "Song (En Vivo) (Part 2)", show, false),
            ("Song", show, "Song (En Vivo) (Part 2) [Remastered]", show, false),
            ("Song", show, "Song (En Vivo), Pt. 2", show, false),
            ("Song", show, "Song (En Vivo) [Sped Up]", show, false),
            ("Song", show, "Other (En Vivo)", show, false),
            ("Song", show, "(En Vivo)", show, false),
            ("Song", Some("Hits"), "Song (En Vivo)", Some("Hits"), false),
            ("Song", None, "Song (En Vivo)", None, false),
        ] {
            let (one, other) = (on(title, album, 254), on(name, theirs, 257));
            assert_eq!(is_named(&one, &other), is_it, "{title} on {album:?}: {name} on {theirs:?}");
            assert_eq!(is_named(&other, &one), is_it, "{name} on {theirs:?}: {title} on {album:?}");
            assert!(
                !is_named_live(&one, &on(name, theirs, 258)) && !is_named_live(&one, &Song { length_ms: None, ..other }),
                "{title}: {name}"
            );
        }
        for (title, read) in [
            ("Song (En Vivo)", Some("Song (Live)")),
            ("Song - En Vivo", Some("Song (Live)")),
            ("Song ((En Vivo))", Some("Song (Live)")),
            ("Song [Ao Vivo] (En Vivo)", Some("Song [Ao Vivo] (Live)")),
            ("Song - En Vivo - Remastered", Some("Song (Live)")),
            ("Song (En Vivo) (Part 2) [Remastered]", None),
            ("Song, Pt. 2 (En Vivo)", Some("Song, Pt. 2 (Live)")),
            ("(En Vivo)", None),
            ("En Vivo", None),
        ] {
            assert_eq!(read_as_live(title, false).as_deref(), read, "{title}");
        }
        for (own, album, is_it) in [
            ("Live", "live", true),
            ("Live", "Live in Rio", false),
            ("Best Hits", "The Best Hits (Deluxe Edition)", true),
            ("Best Hits", "Best Songs", false),
            ("", "", false),
        ] {
            assert_eq!((is_one_concerts(own, album), is_one_concerts(album, own)), (is_it, is_it), "{own}, {album}");
        }
    }

    #[test]
    fn a_concerts_song_comes_first_by_its_length() {
        let on = |title: &str, seconds: u64| Song { length_ms: Some(seconds * 1000), ..Song::new(title, "Band") };
        let ordered = |link: &Song, rows: &[(&str, u64)]| {
            let found = rows.iter().map(|(title, seconds)| on(title, *seconds)).collect();
            let found = nearest_concert_first(link, found, Song::clone);
            found.into_iter().map(|one| (one.title, one.length_ms.unwrap_or_default() / 1000)).collect::<Vec<_>>()
        };
        let [far, near, alike] = [221, 247, 257].map(|seconds| ("Song (Live)", seconds));
        let [acoustic, as_long] = ["Song (Live Acoustic)", "Song (Live)"].map(|title| (title, 253));
        let said = |rows: &[(&str, u64)]| rows.iter().map(|(title, seconds)| ((*title).to_string(), *seconds)).collect::<Vec<_>>();
        let link = on("Song (Live)", 254);
        // The others stay as the store has them. As near, the link's own name counts.
        assert_eq!(ordered(&link, &[near, far, alike, acoustic, as_long]), said(&[as_long, acoustic, alike, near, far]));
        let another = ("Song (Mono)", 254);
        assert_eq!(ordered(&link, &[another, near, alike]), said(&[alike, another, near]));
        assert_eq!(ordered(&Song { length_ms: None, ..link }, &[alike, as_long]), said(&[alike, as_long]));
        // Its album may be all that says so. A studio song's other releases can be a second longer.
        let on_album = |album: &str| Song { album: Some(album.to_string()), ..on("Song", 254) };
        assert_eq!(ordered(&on_album("Hits (Live)"), &[alike, as_long]), said(&[as_long, alike]));
        assert_eq!(ordered(&on_album("Hits"), &[alike, as_long]), said(&[alike, as_long]));
    }

    #[test]
    fn a_name_with_the_word_live_can_leave_out_that_it_is_live() {
        let of = |title: &str, seconds: u64| Song { length_ms: (seconds > 0).then_some(seconds * 1000), ..Song::new(title, "Opus") };
        let hit = "Live Is Life (Digitally Remastered) [Single Version]";
        let marked = "Live Is Life (Digitally Remastered) [Live] (Single Version)";
        for (title, seconds, name, theirs, is_it) in [
            ("Live Is Life (Live)", 247, hit, 249, true),
            ("Live Is Life (Live)", 255, hit, 249, true),
            (marked, 249, hit, 249, true),
            ("Live Is Life (Live)", 247, "Live Is Life", 255, true),
            // Another length is the studio's, and no length says nothing.
            ("Live Is Life (Live)", 247, "Live Is Life", 256, false),
            ("Live Is Life (Live)", 0, hit, 249, false),
            ("Live Is Life (Live)", 247, hit, 0, false),
            // It has to be the link that is live, by a name with the word, and the same song in all else.
            ("Live Is Life", 249, "Live Is Life (Opera)", 249, false),
            ("Song (Live)", 249, "Song", 249, false),
            ("Song (Live)", 249, "Live Song", 249, false),
            ("Live Is Life (Live)", 249, "Live Is Life (Rock Version)", 249, false),
            ("Live Is Life (Live)", 249, "Life Is Life", 249, false),
        ] {
            assert_eq!(is_named(&of(title, seconds), &of(name, theirs)), is_it, "{title} {seconds}: {name} {theirs}");
        }
        assert!(!is_named(&of("Live Is Life (Live)", 249), &Song { artist: "Hermes House Band".to_string(), ..of("Live Is Life", 249) }));
        // Its album can say it's another.
        for (album, is_it) in [("Karaoke Hits", false), ("Live Is Life", true)] {
            let found = Song { album: Some(album.to_string()), ..of(hit, 249) };
            assert_eq!(is_named(&of("Live Is Life (Live)", 249), &found), is_it, "{album}");
        }
        // One that says it's live comes before it, and it before another concert's.
        let concert = of("Live Is Life (Live)", 465);
        let ordered = |rows: [&Song; 3]| {
            let link = of("Live Is Life (Live)", 247);
            let found = nearest_concert_first(&link, rows.into_iter().cloned().collect(), Song::clone);
            as_long_first(&link, found, |one| one.length_ms).into_iter().map(|one| one.length_ms).collect::<Vec<_>>()
        };
        for seconds in [249, 255] {
            let said = of("Live Is Life (Live)", seconds);
            assert_eq!(ordered([&of(hit, 247), &concert, &said]), [said.length_ms, Some(247_000), concert.length_ms], "{seconds}");
        }
    }

    #[test]
    fn a_link_to_a_concert_album_is_to_the_one_a_store_says_is_live() {
        let on = |album: &str, seconds: u64| Song {
            album: Some(album.to_string()),
            length_ms: (seconds > 0).then_some(seconds * 1000),
            ..Song::new("Song", "Band")
        };
        let link = on("Último Concierto", 425);
        let own = on("Ultimo Concierto (En Vivo)", 425);
        let asked = |song: &Song, found: &[Song]| {
            let (song, found) = as_the_store_has_it(song, found.to_vec(), Song::clone);
            (song.album.clone().unwrap_or_default(), found)
        };
        let album = |song: &Song, found: &[Song]| asked(song, found).0;
        for found in [
            vec![own.clone()],
            vec![on("Signos", 366), own.clone()],
            vec![Song { title: "Song (En Vivo)".to_string(), ..own.clone() }],
            vec![on("Ultimo Concierto (En Vivo)", 424)],
            vec![own.clone(), on("Ultimo Concierto (Live)", 425)],
        ] {
            assert_eq!(album(&link, &found), "Ultimo Concierto (En Vivo)", "{found:?}");
        }
        assert_eq!(album(&on("Hits (Remaster 2018)", 425), &[on("Hits (Remastered) [Live]", 425)]), "Hits (Remastered) [Live]");
        // Another concert's song may be as long, and so may the studio's be nearly.
        let others = [on("Paris (Live)", 425), Song { title: "Song (Live)".to_string(), ..on("Paris (Live)", 432) }, on("Signos", 418)];
        for (at, seconds) in [(0, 425), (1, 424), (3, 426)] {
            let mut found = others.to_vec();
            found.insert(at, on("Ultimo Concierto (En Vivo)", seconds));
            assert_eq!(asked(&link, &found), ("Ultimo Concierto (En Vivo)".to_string(), vec![found[at].clone()]), "{at}");
        }
        assert_eq!(asked(&link, &others), ("Último Concierto".to_string(), others.to_vec()));
        for found in [
            // One as long that the link's album allows is the link's, on whichever album.
            vec![own.clone(), on("Signos", 425)],
            vec![own.clone(), on("Signos", 422)],
            vec![on("Signos", 428), own.clone()],
            // On the link's own album, it's as long as another release may be.
            vec![own.clone(), on("Ultimo Concierto", 417)],
            vec![on("Último Concierto (Remastered)", 433), own.clone()],
            vec![on("Ultimo Concierto (En Vivo)", 423)],
            vec![on("Ultimo Concierto (En Vivo)", 0)],
            vec![on("Otro Concierto (En Vivo)", 425)],
            vec![on("Ultimo Concierto (En Vivo) [Instrumental]", 425)],
            vec![on("Ultimo Concierto (Acoustic)", 425)],
            vec![Song { album: None, ..own.clone() }],
            vec![Song { title: "Other".to_string(), ..own.clone() }],
            vec![Song { artist: "Other".to_string(), ..own.clone() }],
            vec![],
        ] {
            assert_eq!(album(&link, &found), "Último Concierto", "{found:?}");
        }
        let sessions = on("Último Concierto (Studio Sessions)", 425);
        assert_eq!(album(&sessions, std::slice::from_ref(&own)), "Último Concierto (Studio Sessions)");
        for unknown in [Song { length_ms: None, ..link.clone() }, Song { album: None, ..link }] {
            assert_eq!(*as_the_store_has_it(&unknown, vec![own.clone()], Song::clone).0, unknown);
        }
    }

    #[test]
    fn a_title_says_its_live_by_its_notes_one_by_one() {
        for (title, live) in [
            (" Song (Live)\u{85}", Some(true)),
            ("Song", Some(false)),
            ("Song (Live) (Mono) - 2011 Remaster", Some(true)),
            ("Song - Live - Mono", Some(true)),
            ("Song (feat. Guest) [Live]", Some(true)),
            ("Song (feat. Guest)", Some(false)),
            ("Song (feat. Guest - Live)", None),
            ("Song (Live) (Karaoke)", None),
            ("Song (Live Remix)", None),
            ("Song (Live Demo)", None),
            ("Song (Live) (Remaster Demo)", None),
            ("Song (Live) (2011)", None),
            ("Song (feat. Jay-Z)", Some(false)),
            ("Song (feat. Guest -Live)", Some(false)),
            ("Song (feat. Guest- Live)", Some(false)),
            ("Song (feat. A B C)", Some(false)),
            ("Song - Live (Mono)", Some(true)),
            ("Song —Live", None),
            ("Song (Live) (Remaster 10)", None),
        ] {
            assert_eq!(title_says_live(title), live, "{title}");
        }
    }

    #[test]
    fn a_live_take_is_only_that_when_no_note_says_another_recording() {
        let is_only_live = |name, line| is_only_a_live_take(&row(name, line, None), "Song");
        assert!(is_only_live("Song (Live)", "Band • Album"));
        assert!(is_only_live("Song", "Band • Album"));
        assert!(is_only_live("Song (Live) [2009 Remaster]", "Band • Live at the Hall"));
        assert!(!is_only_live("Song (Live) [2009 Remaster]", "Band • Album"));
        assert!(!is_only_live("Song (Live) (Acoustic)", "Band • Album"));
        assert!(!is_only_live("Other (Live)", "Band • Album"));
        assert!(!is_only_live("Song (Live) - From THE FIRST TAKE", "Band • Album"));
    }

    #[test]
    fn a_part_is_a_name_and_a_number_however_theyre_written() {
        for (title, part) in [
            ("Song: Part 02", Some(("Song", "2"))),
            ("Song «Pt. 0»", Some(("Song", "0"))),
            // A film's part isn't the song's.
            ("Song (From Film Part 2)", None),
            ("Song (Show(Drama) OST Part.9)", None),
            ("Song (From Film) Pt. 2", Some(("Song (From Film)", "2"))),
            ("From Here Pt. 2", Some(("From Here", "2"))),
            ("Song (A Night From Home Pt. 2)", Some(("Song (A Night From Home", "2"))),
            ("Song (pt 11)", Some(("Song", "11"))),
            ("Song Ⅰ", Some(("Song", "1"))),
            ("Song (Ⅻ)", Some(("Song", "12"))),
            ("Song Part ⅲ", Some(("Song", "3"))),
            ("Song ⅳ", Some(("Song", "4"))),
            ("SongⅣ", None),
            ("Song 2", None),
            ("Song Part 2 [Live]", Some(("Song", "2"))),
        ] {
            let found = numbered_part_before_notes(title);
            assert_eq!(found.as_ref().map(|part| (part.title.as_str(), part.number.as_str())), part, "{title}");
        }
    }

    #[test]
    fn two_titles_are_the_same_part_by_name_and_number() {
        let same_part = |one, other| is_same_part(numbered_part(one).as_ref(), numbered_part(other).as_ref());
        assert!(same_part("Song Pt. 2", "Song (Part 2)"));
        for other in ["Song Pt. 3", "Other Pt. 2", "Song"] {
            assert!(!same_part("Song Pt. 2", other), "{other}");
        }
        assert!(!same_part("Pt. 2", "Pt. 2"));
        let Some(second) = numbered_part("Song Pt. 2") else { panic!("no part") };
        assert!(part_said(&second, &row("Song", "Band • Song (Part 2)", None), false));
        assert!(!part_said(&second, &row("Song", "Band • Song (Part 2)", None), true));
        assert!(part_said(&second, &row("Band - Song Pt. 2", "Band", None), true));
        assert!(!part_said(&second, &row("Song Pt. 3", "Band", None), false));
        assert!(part_said(&second, &row("Song Pt. 2", "Band", None), false));
    }

    #[test]
    fn a_concert_both_names_say_needs_no_album_to_say_it() {
        for (title, own, name, album, is_it) in [
            ("Song (MTV Unplugged)", "MTV Unplugged - Hits", "Song (MTV Unplugged)", "", true),
            ("Song (MTV Unplugged)", "Hits (MTV Unplugged)", "Song (MTV Unplugged)", "Hits", true),
            ("Song (MTV Unplugged)", "Hits", "Song (MTV Unplugged)", "Hits (MTV Unplugged)", true),
            ("Song (Acústico)", "Hits (En Vivo)", "Song (Acústico)", "Hits (Acústico)", true),
            // Only one of them says it, or the row's album says another take.
            ("Song", "Hits (MTV Unplugged)", "Song", "", false),
            ("Song (MTV Unplugged)", "Hits (MTV Unplugged)", "Song", "", false),
            ("Song", "Hits (MTV Unplugged)", "Song (BBC Session)", "", false),
            ("Song", "Hits", "Song (BBC Session)", "Hits (Live)", false),
            ("Song (BBC Session)", "Hits (Live)", "Song (BBC Session)", "Hits (Instrumental)", false),
            ("Song (BBC Session)", "Hits (Instrumental)", "Song (BBC Session)", "Hits", false),
            ("Song (BBC Session)", "Hits (Instrumental)", "Song (BBC Session)", "Hits (Live) (Instrumental)", true),
        ] {
            let link = Recording::of_link(&Song { album: Some(own.to_string()), ..Song::new(title, "Band") });
            assert_eq!(link.is_the_albums_take(name, album, "Band"), is_it, "{title} on {own}, {name} on {album}");
        }
    }

    #[test]
    fn a_name_in_another_script_is_held_to_the_links_own_album() {
        for (own, album, may_be) in [
            (None, "Karaoke Hits", true),
            (None, "Hits (Live)", true),
            (Some("Best"), "Karaoke Hits", false),
            (Some("Best"), "Hits", true),
            (Some("Hits (Live)"), "Hits", false),
            (Some("Hits (Live)"), "Hits (Live)", true),
        ] {
            let link = Recording::of_link(&Song { album: own.map(str::to_string), ..Song::new("Song", "Band") });
            assert_eq!(link.may_be(&row("歌", &format!("Band • {album}"), None)), may_be, "{own:?}: {album}");
        }
        assert!(!Recording::of_link(&Song::new("Song", "Band")).may_be(&row("歌 (From THE FIRST TAKE)", "Band • Hits", None)));
    }

    #[test]
    fn a_title_says_what_only_the_links_album_does() {
        for (link, own, title, is_it) in [
            ("Song", "Hits (Live)", "Song (Live)", true),
            ("Song", "Hits (Acoustic)", "Song (Live)", false),
            ("Song", "Hits", "Song (Live)", false),
            // A word of the album's own name is no take, unless the song's title says it too or it's a karaoke album.
            ("Song", "Live Forever (Instrumental)", "Song (Live) (Instrumental)", false),
            ("Song (Acústico)", "Acoustic Nights (Live)", "Song (Live) (Acoustic)", true),
            ("Song", "Karaoke Hits (Live)", "Song (Live) (Karaoke)", true),
            ("Song", "Karaoke Instrumental Hits (Live)", "Song (Live) (Instrumental)", false),
            ("Song", "Karaoke Hits", "Song (Karaoke)", true),
            ("Song (MTV Unplugged) - Sped Up", "Hits (MTV Unplugged)", "Song (MTV Unplugged)", false),
            ("Song (MTV Unplugged) - Sped Up", "Hits (MTV Unplugged)", "Song (MTV Unplugged) [Sped Up]", true),
        ] {
            let song = Song { album: Some(own.to_string()), ..Song::new(link, "Band") };
            assert_eq!(Recording::of_link(&song).is_titled_as_the_album(&song, title), is_it, "{link} on {own}: {title}");
        }
    }

    #[test]
    fn a_title_says_a_part_at_its_end_or_in_a_tag() {
        for title in [
            "Song Part 2",
            "Song (Part 2)",
            "Song Pt. 2 (Live)",
            "Song (Pt.2) (Official Video)",
            "Song (Part II) [HD]",
            "Song (Live, Part 2)",
            "Song (Part Two) [HD]",
            "Song (Part 2 of 3, Live)",
            "Song (Official Video Part 2 of 3)",
            "Song (Official Video, Part 2 of 3)",
            "Song (Part 1/2) [HD]",
            "Song (Part ２)",
            "Song (Ｐａｒｔ ＩＩ) [HD]",
            "Song, Pt. II",
            "Song Part Two [HD]",
            "Song Part 2 of 3",
            "Song Part 1/2",
            "Song (Part 1 and Only)",
            // Two of more are still not all of it.
            "Song (Part 1 & 2 of 3)",
            "Song (Pt. 2 & Pt. 3 of 4)",
            "Song (Part One + Two / Three)",
            "Song (Pt. 2 & 3)",
            "Song (Pt. 6-9)",
            "Song (Pt. 6~9)",
            "Song (Part 1-3 of 4)",
            // What's said of one part.
            "Song (Part 1, 2024)",
            "Song (Part 1, 1 & 2)",
            "Song (Part 02 of 03)",
            "Song (Part 1, Live)",
            "Song Part 1 - Two Hearts",
            "Song (Part 1 - 100)",
            "Song (Part 2 & 1)",
            // Nor is a list that skips one.
            "Song (Part 1 & 3)",
            "Song (Part 1-1 & 2)",
            "Song (Part 1 & 3 of 3)",
            "Song (Pt. I & III)",
            "Song (Part 1, 3 and 4 of 4)",
            "Song (Part 1 & 2 & 4)",
            "Song (Part 1-3, 5)",
            "Song (Part 1-3 & 3)",
            "Song (Parts 1, 2, and 3 of 4)",
            "Song (Parts 1, 2, and 4)",
            "Song (Parts 2 & 3)",
            "Song (Pts. 2 & 3) [HD]",
            "Song (Parts VI-IX)",
            // In a concert, or after a dash or a tag of its own.
            "Song (Live at Home, Part 2) [HD]",
            "Song (En Vivo - Part 2) [HD]",
            "Song (Official Video - Part 2) [HD]",
            "Song (Pt2) [HD]",
            "Band - Song Pt. 2 - Official Video",
            "Band - Song Pt. 2 [HD] - Official Video",
            "Band - Song - Part 2 (Tonight) - Official Video",
            "Song (From Film) Part 2",
            "Song (Another Name, Pt. 2)",
        ] {
            assert!(says_a_part(title), "{title}");
        }
        for title in [
            "Song",
            "Song 2",
            "Song (Official Video)",
            "Song (Party Mix)",
            "Part of Your World",
            "Song (feat. Part)",
            "Band - Part of Me",
            "Band - Song (Part) [HD]",
            "Band - Part-Time Lover (Live)",
            "Song (Party 2 Night, HD)",
            "Song (Part ٢)",
            // With all, it's the whole song.
            "Song (Pt. 1 & 2)",
            "Song (Part 1 And 2) (Official Audio)",
            "Song (Part One + Two)",
            "Song (Part 1 & Part 2)",
            "Song Pt. 1 & Pt. 2",
            "Song (Part 1 & 2 of 2)",
            "Song (Part One & Part Two of Two)",
            "Song (Pt. I & II / II)",
            "Song (Pt. 1 & 2 / Official Video)",
            "Song (Pt. 1 & 2 of Song)",
            "Song (Pt. 1 & 2, 2024)",
            "Song (Pt. 1-5)",
            "Song (Part I–V)",
            "Song (Pt. 1~3)",
            "Song (Pt. 1〜3)",
            "Song (Pt. 1～3)",
            "Song (Part 1 to 5) [HD]",
            "Song (Part One Through Five)",
            "Song (Part 1, 2 & 3)",
            "Song (Parts 1, 2, and 3)",
            "Song (Parts 1, 2, & 3 of 3)",
            "Song (Part 1, 2, 3 and Pt. 4 of 4)",
            "Song Pt. 1-99",
            "Song (Pt. 01-03)",
            "Song (Pt. 1-9)",
            "Song (Pt. 1-3 & 4)",
            "Song (Pt. 1 & 2-5)",
            "Song (Parts 1 & 2)",
            "Song (Pts. 1-5) [HD]",
            "Body Parts",
            // The part of something else the song is from.
            "Song (From Film: The End Part 1)",
            "Song (From Film: The End Part 1) (Audio)",
            "Song (From \"Film - Part 1\" Soundtrack) (Official Video)",
            "Song (From Film Ⅱ)",
            "Song (Film Ⅱ) [HD]",
            "Song (Film: The End Part 1) [HD]",
            "Song (映画 Part 2) [HD]",
            "[도깨비 OST Part 9] Song (Official Audio)",
            "[Show OST Part 9] Band - Song",
            "Song (Show(도깨비) OST Part.9)",
            "Song [Film Original Soundtrack Part 2]",
            "Song (From Film Part 2 Soundtrack)",
            "Song Part II of the Night",
            "Part Two Hearts",
            "Song Part",
            "Song Part.",
        ] {
            assert!(!says_a_part(title), "{title}");
        }
    }

    #[test]
    fn a_new_performance_is_one_the_link_and_the_name_both_say() {
        let is_it = |link, name| Recording::of(link).is_the_same_rerecording(name);
        assert!(is_it("Song - From THE FIRST TAKE", "Song / From The First Take"));
        assert!(!is_it("Song - From THE FIRST TAKE", "Song"));
        assert!(!is_it("Song", "Song - From THE FIRST TAKE"));
        assert!(!is_it("Song - From THE FIRST TAKE", "Song 重生版"));
    }

    #[test]
    fn a_stores_song_says_the_take_the_links_album_does() {
        let on = |album: &str, item| Song { album: Some(album.to_string()), ..Song::of(item, "Song", "Band") };
        let (live, studio) = (on("Hits (Live)", ItemType::Track), on("Hits", ItemType::Track));
        for (name, album, is_live, is_studio) in [
            ("Song", "Hits (Live)", true, false),
            ("Song", "Hits (アンプラグド)", true, false),
            ("Song", "Live at the Hall", true, false),
            ("Song", "Hits (Karaoke)", false, false),
            ("Song", "Karaoke Hits", false, false),
            ("Song", "Hits (Instrumental)", false, false),
            // Live songs an edition adds say so themselves.
            ("Song", "Hits (Live EP Bonus Edition)", false, true),
            ("Song (Live)", "Hits (Live EP Bonus Edition)", true, false),
            // Remixes come with their original, and covers are the artist's own.
            ("Song", "Song (Remixes)", false, true),
            ("Song", "Hits (Covers)", false, true),
            ("Song", "Hits", false, true),
            ("Song", " ", true, true),
            ("Song (Live)", "Best", true, false),
            ("Song (Live)", "", true, false),
            ("Song (Remix)", "Hits (Live)", false, false),
            ("Other", "Hits (Live)", false, false),
        ] {
            assert_eq!(is_titled_on(&live, name, album, "Band"), is_live, "{name} on {album}");
            assert_eq!(is_titled_on(&studio, name, album, "Band"), is_studio, "{name} on {album}");
        }
        // Acoustic at a concert is live, and a studio session isn't. Unplugged, it's either.
        for (own, album, is_it) in [
            ("Hits (Live at Wembley) (Acoustic)", "Sessions (Acoustic)", false),
            ("Hits (Live at Wembley) (Acoustic)", "Hits (Live)", true),
            ("Hits (Live Acoustic)", "Hits (Live Acoustic)", true),
            ("Hits (Live Acoustic)", "Hits (Unplugged)", true),
            ("Hits (Unplugged)", "Hits (Acoustic)", true),
            ("MTV Unplugged", "Hits (Acoustic)", true),
            ("Hits (Acoustic)", "Hits (Live) (Acoustic)", true),
        ] {
            assert_eq!(is_titled_on(&on(own, ItemType::Track), "Song", album, "Band"), is_it, "{own}: {album}");
        }
        // A link whose album no one knows, or whose own title says the take, takes the live album's song.
        assert!(is_titled_on(&Song::new("Song", "Band"), "Song", "Hits (Live)", "Band"));
        assert!(is_titled_on(&on(" ", ItemType::Track), "Song", "Hits (Live)", "Band"));
        for album in ["Hits (Live)", "Hits (Unplugged)", "Hits (アンプラグド)", "Live at the Hall"] {
            let link = Song { album: Some("Best".to_string()), ..Song::new("Song (Live)", "Band") };
            assert!(is_titled_on(&link, "Song", album, "Band"), "{album}");
            assert!(!is_titled_on(&link, "Other", album, "Band"), "{album}");
        }
        // But not one of an album with no singer, or nobody else, as its length can't tell: only when the link or the name says so.
        for (title, own, name, album, is_it) in [
            ("Song", "", "Song", "Hits (Instrumental)", false),
            ("Song", "", "Song", "Karaoke Hits", false),
            ("Song", "", "Song", "Hits (Acapellas)", false),
            ("Song", " ", "Song", "Hits (Instrumental)", false),
            ("Song", "", "Song", "Hits (Acoustic)", true),
            ("Song", "", "Song", "Hits (Demo)", true),
            ("Song", "", "Song", "Song (Remixes)", true),
            ("Song", "", "Song", "Hits", true),
            ("Karaoke Queen", "", "Karaoke Queen", "Karaoke Hits", true),
            ("Song (Instrumental)", "", "Song", "Hits (Instrumental)", true),
            ("Song (Instrumental)", "", "Song (Instrumental)", "Hits (Instrumental)", true),
            ("Song (Off Vocal)", "", "Song (Off Vocal)", "Hits (Instrumental)", true),
            ("Song (Live)", "", "Song (Live)", "Hits (Instrumental)", false),
            ("Song (Live)", "Best", "Song (Live)", "Karaoke Hits", false),
            ("Song (Live)", "Hits (Instrumental)", "Song (Live)", "Hits (Instrumental)", true),
        ] {
            let link = Song { album: Some(own.to_string()).filter(|own| !own.is_empty()), ..Song::new(title, "Band") };
            assert_eq!(is_titled_on(&link, name, album, "Band"), is_it, "{title} on {own}: {name} on {album}");
        }
        // The album says what the song's name leaves out, and not that another recording is it.
        let link = Song::new("Song (Live)", "Band");
        for note in ["(Instrumental)", "(Karaoke Version)", "(Remix)", "(Demo)", "(Cover)", "(Acoustic)"] {
            assert!(!is_titled_on(&link, &format!("Song {note}"), "Live at Wembley", "Band"), "{note}");
        }
        for name in ["Song", "Song (feat. Guest)", "Song (Live at Wembley)", "Song (En Vivo)", "Song (Unplugged)"] {
            assert!(is_titled_on(&link, name, "Live at Wembley", "Band"), "{name}");
        }
        for (title, name, album, is_it) in [
            ("Song (Demo)", "Song", "Hits (Demo)", true),
            ("Song (Demo)", "Song (Instrumental)", "Hits (Demo)", false),
            ("Song (Demo)", "Song (Live)", "Hits (Demo)", false),
            ("Song (Unplugged)", "Song", "MTV Unplugged", true),
            ("Song (Unplugged)", "Song (Live)", "MTV Unplugged", true),
            ("Song (Unplugged)", "Song (Karaoke)", "MTV Unplugged", false),
        ] {
            assert_eq!(is_titled_on(&Song::new(title, "Band"), name, album, "Band"), is_it, "{title}: {name}");
        }
        // A name that says the take itself may be on an album of remixes or covers, and on no other.
        assert!(is_titled_on(&on("Hits", ItemType::Track), "Song", "Song (Remix)", "Band"));
        let acoustic = on("Hits (Acoustic)", ItemType::Track);
        for (album, is_it) in
            [("Song (Remix)", true), ("Hits (Covers)", true), ("Hits", true), ("Hits (Instrumental)", false), ("Hits (Karaoke)", false)]
        {
            assert_eq!(is_titled_on(&acoustic, "Song (Acoustic)", album, "Band"), is_it, "{album}");
        }
        assert!(!is_titled_on(&acoustic, "Song (Acoustic)", "Karaoke Hits", "Band"));
        // A song on an album of karaoke is found as karaoke alone, by its name or its album.
        let karaoke = on("Karaoke Hits", ItemType::Track);
        for (name, album, is_it) in [
            ("Song", "Karaoke Hits (Deluxe)", true),
            ("Song", "Hits (Karaoke)", true),
            ("Song (Karaoke)", "Hits", true),
            ("Song", "Hits", false),
            ("Song", "Hits (Live)", false),
        ] {
            assert_eq!(is_titled_on(&karaoke, name, album, "Band"), is_it, "{name} on {album}");
        }
        // Nor is a name with the word any take: the artist's, or the song's.
        let singers = Song { artist: "Karaoke Stars".to_string(), ..karaoke };
        assert!(is_titled_on(&singers, "Song", "Hits", "Karaoke Stars"));
        assert!(is_titled_on(&Song { album: Some("Hits".to_string()), ..singers.clone() }, "Song", "Karaoke Hits", "Karaoke Stars"));
        let stage = Song { album: Some("Karaoke Hits (Live)".to_string()), ..singers };
        assert!(is_titled_on(&stage, "Song (Live) (Karaoke)", "Best", "Karaoke Stars"));
        let queen = Song { title: "Karaoke Queen".to_string(), ..on("Karaoke Queen", ItemType::Track) };
        assert!(is_titled_on(&queen, "Karaoke Queen", "Hits", "Band"));
        assert_eq!(takes_of_own_album(&queen), BTreeSet::new());
        assert_eq!(takes_of_own_album(&on("Karaoke Hits", ItemType::Track)), BTreeSet::from([Take::Karaoke]));
        // An album is live by its name too, whatever take a tag after it says.
        for (link, other) in
            [("Hits (Instrumental)", "Live at Wembley (Instrumental)"), ("Hits (Instrumental)", "Hits (Live) (Instrumental)")]
        {
            assert!(!is_titled_on(&on(link, ItemType::Track), "Song", other, "Band"), "{link} {other}");
            assert!(!is_titled_on(&on(other, ItemType::Track), "Song", link, "Band"), "{other} {link}");
            assert!(is_titled_on(&on(other, ItemType::Track), "Song", other, "Band"), "{other}");
        }
        assert!(matches_on(&live, "Song", "Hits (Live)", "Band", None));
        assert!(!matches_on(&live, "Song", "Hits (Live)", "Another", None));
        assert!(!matches_on(&live, "Song", "Hits", "Band", None));
        let named = |title: &str, album: &str| takes_by_its_album(&Song { album: Some(album.to_string()), ..Song::new(title, "Band") });
        assert_eq!([&live, &studio, &on("Hits (Live)", ItemType::Album)].map(|song| takes_by_its_album(song).len()), [1, 0, 0]);
        // A word of the song's own name says nothing of a take it doesn't name.
        for (title, album, takes) in [
            ("Piano Man", "Hits (Live)", vec![Take::Live]),
            ("Piano Man", "Hits (Instrumental)", vec![Take::Instrumental]),
            ("Song Remix", "Hits (Remix)", vec![]),
            ("Song Remix", "Hits (Live)", vec![Take::Live]),
            ("Song (Remix)", "Hits (Live)", vec![]),
            ("Song (Live)", "Hits (Remix)", vec![]),
            ("Live Forever", "Hits (Live)", vec![Take::Live]),
        ] {
            assert_eq!(named(title, album).into_iter().collect::<Vec<Take>>(), takes, "{title} on {album}");
        }
        // A link to a song of an edition that adds live ones is the studio's, and its album no live take.
        for edition in [
            "Hits (Live EP Bonus Edition)",
            "Hits (Live Sessions Bonus Disc)",
            "Hits (Live at Wembley Bonus Tracks)",
            "Hits (ライブ・ボーナストラック)",
            "Hits (Bonus Disc: MTV Unplugged)",
        ] {
            let bonus = on(edition, ItemType::Track);
            assert!(is_titled_on(&bonus, "Song", "Hits", "Band"), "{edition}");
            assert!(!is_titled_on(&bonus, "Song", "Hits (Live)", "Band"), "{edition}");
            assert!(is_titled_on(&studio, "Song", edition, "Band"), "{edition}");
        }
        // What's added to a concert's album is no arrangement of its songs.
        assert_eq!(takes_of_album("Hits (Live) (Acoustic Bonus Tracks)", "Song", "Band"), BTreeSet::from([Take::Live]));
        // An album is only its name.
        assert!(is_titled_on(&on("Hits (Live)", ItemType::Album), "Song", "Hits", "Band"));
    }

    #[test]
    fn an_album_says_no_more_than_another_tag_by_tag() {
        for (album, other, is_it) in [
            ("Hits", "Hits (Live)", true),
            ("Hits (Live)", "Hits (Live)", true),
            ("Hits [Live] (2019 Remaster)", "Hits (Live)", true),
            ("Hits (Studio)", "Hits (Live at Studio 54)", false),
            ("Hits (Studio Version)", "Hits (Live)", false),
            ("Hits (Live)", "Hits (Live) (Volume 2)", true),
            ("Hits (Live) (Volume 2)", "Hits (Live)", false),
            ("Hits—Live", "Hits - Live", true),
            ("Hits - Studio", "Hits - Live", false),
        ] {
            assert_eq!(says_no_more(album, other), is_it, "{album} by {other}");
        }
    }

    #[test]
    fn a_live_album_says_so_in_its_name_or_a_tag() {
        for (album, is_live) in [
            ("Hits (Live)", true),
            ("Hits (Unplugged)", true),
            ("Hits (アンプラグド)", true),
            ("Hits (Unplugged Remix)", false),
            ("Hits (Live Sessions Bonus Disc)", false),
            ("Live at Wembley (Bonus Tracks)", true),
            ("Hits- Ao Vivo Em Salvador", true),
            ("En Vivo Desde Madrid", true),
            ("Lo Mejor En Directo 2019", true),
            ("Ao Vivo (Remix)", false),
            ("Vivo En Madrid", false),
            ("Hits", false),
        ] {
            assert_eq!(is_live_album(album, "Song", "Band"), is_live, "{album}");
        }
        // It's also a single's name.
        assert!(!is_live_album("Ao Vivo Em Mim - Single", "Ao Vivo Em Mim", "Band"));
        // Its guest is in either name, in brackets or not.
        for (album, title) in [
            ("Live from Within - EP", "Live from Within feat. Ann"),
            ("Live from Within - EP", "Live from Within (feat. Ann)"),
            ("Live from Within feat. Ann - Single", "Live from Within"),
            ("Live from Within feat. Ann", "Live from Within feat. Ann"),
        ] {
            assert!(!is_live_album(album, title, "Band"), "{title} on {album}");
        }
        assert!(is_live_album("Live from Within - EP", "Song feat. Ann", "Band"));
    }

    #[test]
    fn a_title_track_is_on_an_album_of_its_name_or_its_deluxe_edition() {
        for (album, is_it) in [
            ("Song", true),
            ("Song (2019 Remaster)", true),
            ("Song (Deluxe)", true),
            ("Song (Deluxe Edition)", true),
            ("Song (Live)", false),
            ("Other", false),
            ("Other (Deluxe)", false),
        ] {
            assert_eq!(is_title_track(album, "Song"), is_it, "{album}");
        }
    }
}
