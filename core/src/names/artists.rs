//! Who a credit names, and when two credits are one artist's.

use super::MIN_PARTIAL_ARTIST;
use super::editions::without_guests;
use crate::pattern::{Pattern, SPACES_START, caseless};
use crate::text::delimiters::{TAG, VERSION};
use crate::text::{Narrow, is_blank, is_letter, is_space, length, letter_at, letter_before, narrow, normalize, starts_with_word, trim};
use std::collections::BTreeSet;
use std::ops::Range;
use std::sync::LazyLock;

/// After "feat", "ft" or "featuring" in a credit, a dot, a space, a bracket or the end, so "FTISLAND" is no "ft".
static SEPARATOR: LazyLock<Pattern> =
    LazyLock::new(|| caseless(&format!(r"{SPACES_START}\s*+(?:,|&|\+|/|\bx\b|\b(?:featuring|feat|ft)(?=[.\s()\[\]]|$)\.?)\s*+")));
/// "Zion and Lennox" and "Zion & Lennox" are two names, whichever language says so.
static CONJUNCTION: LazyLock<Pattern> = LazyLock::new(|| caseless(&format!(r"{SPACES_START}\s++(?:and|y|und|et)\s++")));
static LEADING_ARTICLE: LazyLock<Pattern> = LazyLock::new(|| caseless(r"^the\s+"));
/// A service may have no result to tell us that a separator belongs to a band. Keep these groups together even then.
static KNOWN_BAND: LazyLock<Pattern> = LazyLock::new(|| caseless(r"\b(?:AC\s*+/\s*+DC|Simon\s*+&\s*+Garfunkel)\b"));

/// What [`LEADING_ARTICLE`] finds, without its spaces.
const ARTICLE: &str = "the";
const GUEST_MARKERS: [&str; 3] = ["featuring", "feat", "ft"];
const LATER_NAME_JOINS: [&str; 5] = ["with", "versus", "vs.", "vs", "con"];
const LEAD_WORD_JOINS: [&str; 10] = ["with", "versus", "vs.", "vs", "con", "x", "and", "y", "und", "et"];

/// What stands for a sign while [`first_names`] looks for a name of signs alone: a private character.
const SIGN: char = '\u{e000}';

fn is_lead_separator(letter: char) -> bool {
    ",&+/;、".contains(letter)
}

/// Whether a letter is a sign: one with no letter or digit of its own that reads narrow as one, as "™" as "TM" or "℃" as
/// "°C". A letter in a circle, as "ⓘ", is a letter written another way.
fn is_sign(letter: char) -> bool {
    if letter.is_ascii() || letter.is_alphabetic() {
        return false;
    }
    let alone = letter.to_string();
    normalize(&alone).is_empty() && !normalize(&narrow(&alone)).is_empty()
}

/// A name read narrow, with each sign `sign` first, so "Song™" reads as "Song" whether the other side writes the sign.
fn narrow_name_with(text: &str, sign: char) -> String {
    narrow(&text.chars().map(|letter| if is_sign(letter) { sign } else { letter }).collect::<String>())
}

pub(crate) fn narrow_name(text: &str) -> String {
    narrow_name_with(text, ' ')
}

/// One name as [`artists`] reads it: "The" only counts as an article when it's a word of its own.
fn artist_name(name: &str) -> String {
    normalize(&without_article(name))
}

/// All of a credit as one name, as [`artists`] reads the whole credit, whatever width, accents, case or spaces write it.
pub(crate) fn whole_artist(credit: &str) -> String {
    artist_name(&narrow_name(credit))
}

pub(crate) fn without_article(name: &str) -> String {
    LEADING_ARTICLE.replaced(name, "")
}

/// "A & B feat. C" is credited as just "A" on some services, so each name counts on its own, and "The" doesn't count. The
/// whole credit counts too, for a name that holds a separator: "125, Rue Montmartre" is one artist.
pub(crate) fn artists(credit: &str) -> BTreeSet<String> {
    let narrow = narrow_name(credit);
    let list = if KNOWN_BAND.is_in(&narrow) { as_list(&narrow) } else { narrow.clone() };
    let mut names = names_in(&list);
    names.push(artist_name(&narrow));
    names.into_iter().filter(|name| !name.is_empty()).collect()
}

/// Each name in a credit read narrow, but not the whole of it.
fn names_in(narrow: &str) -> Vec<String> {
    artist_names(narrow).iter().flat_map(|name| CONJUNCTION.split(name)).map(artist_name).collect()
}

/// The same, with `whole`, when a service is known to credit it so, as one name.
pub(crate) fn artists_of(credit: &str, whole: Option<&str>) -> BTreeSet<String> {
    whole.map_or_else(|| artists(credit), |whole| artists_with(credit, whole))
}

/// The same, but `whole`, where `credit` holds it, is one name, separators and all: "AC / DC & Guest" is an "AC/DC" and a
/// "Guest". It's found only from one name's start to another's end: "MAC/DC" holds no "AC/DC".
fn artists_with(credit: &str, whole: &str) -> BTreeSet<String> {
    let name = whole_artist(whole);
    if name.is_empty() {
        return artists(credit);
    }
    let written = narrow_name(credit);
    let narrow = if KNOWN_BAND.is_in(&written) { as_list(&written) } else { written.clone() };
    let cuts = separators_in(&narrow);
    // Where each name between the separators starts, and where it ends.
    let starts: Vec<usize> = std::iter::once(0).chain(cuts.iter().map(|cut| cut.end)).collect();
    let ends: Vec<usize> = cuts.iter().map(|cut| cut.start).chain([narrow.len()]).collect();
    // Their letters, in one text, and where in it each name's are. A credit can list thousands of guests, so what several of
    // them say together is looked up here instead of read again for each.
    let mut said = String::new();
    let mut places = Vec::with_capacity(starts.len());
    for (at, (&start, &end)) in starts.iter().zip(&ends).enumerate() {
        let from = said.len();
        said.push_str(&normalize(&narrow[start..end]));
        places.push(from..said.len());
        said.push_str(&normalize(&narrow[end..starts.get(at + 1).copied().unwrap_or(end)]));
    }
    let mut names = vec![artist_name(&written)];
    let mut at = 0;
    while at < starts.len() {
        // The fewest names from here that together are all of it, with or without an article before.
        let last = [0, ARTICLE.len()].into_iter().find_map(|article| {
            let end = places[at].start + article + name.len();
            let last = at + places[at..].partition_point(|place| place.end < end);
            let is_whole = places.get(last)?.end == end
                && said[places[at].start..end].ends_with(&name)
                && LEADING_ARTICLE.is_in(&narrow[starts[at]..ends[last]]) == (article > 0);
            is_whole.then_some(last)
        });
        if let Some(last) = last {
            names.push(name.clone());
            at = last + 1;
        } else {
            names.extend(CONJUNCTION.split(trim(&narrow[starts[at]..ends[at]])).into_iter().map(artist_name));
            at += 1;
        }
    }
    names.into_iter().filter(|name| !name.is_empty()).collect()
}

/// The band a credit leads with, if it's one of those named with a separator.
pub(crate) fn band_name(credit: &str) -> Option<String> {
    if !credit.contains(['/', '&', '／', '＆']) {
        return None;
    }
    let guestless = without_guests(credit);
    let lead = trim(&guestless);
    KNOWN_BAND.is_all(&without_article(&narrow_name(lead))).then(|| lead.to_string())
}

/// Hide the separator only while finding cuts. Their places still point into the credit as written.
fn keep_bands(read: &str) -> String {
    let mut kept = read.to_string();
    for band in KNOWN_BAND.all_in(read) {
        let hidden = read[band.clone()].replace(['/', '&'], "-");
        kept.replace_range(band, &hidden);
    }
    kept
}

/// The names to look an artist up by: the band itself, never a piece of its name.
pub(crate) fn lookup_artists(credit: &str) -> Vec<String> {
    let band = band_name(credit).or_else(|| lead_artist(credit).and_then(|lead| band_name(&lead)));
    band.map_or_else(|| artist_names(credit), |band| vec![band])
}

/// What to ask for where a service indexes the first artist only.
pub(crate) fn first_artist(credit: &str) -> Option<String> {
    lookup_artists(credit).into_iter().next()
}

/// Each name in a credit, split on the separators services use between them, wide ones too, as "＆" or "ｆｅａｔ．".
pub(crate) fn artist_names(credit: &str) -> Vec<String> {
    let mut names = Vec::new();
    let mut start = 0;
    for separator in separators_in(credit).into_iter().chain(std::iter::once(credit.len()..credit.len())) {
        let name = trim(&credit[start..separator.start]);
        if !name.is_empty() {
            names.push(name.to_string());
        }
        start = separator.end;
    }
    names
}

/// Where in a credit as written each separator between its names is. An "x" or a sign with no name before it is part of the
/// first name: "X JAPAN" and "&TEAM" are one name each. But a guest's "feat" there says a guest, so "feat Corvo" is Corvo,
/// and a credit of only separators, "&", names no one.
pub(crate) fn separators_in(credit: &str) -> Vec<Range<usize>> {
    let narrow = Narrow::new(credit);
    // Where the first name starts, as trimming reads it, and where the last name ends.
    let named = credit.find(|letter| !is_blank(letter));
    let ended = credit.trim_end_matches(is_blank).len();
    let read = keep_bands(&narrow.read);
    let mut separators = Vec::new();
    for found in SEPARATOR.all_in(&read) {
        let (start, end) = (narrow.start(found.start), narrow.start(found.end));
        // A guest's marker is the one separator of more than a letter: "x" is one, and the signs none.
        let splits = named.is_none_or(|named| named < start)
            || read[found.clone()].chars().filter(|&letter| is_letter(letter)).count() > 1
            || ended <= end;
        if splits && narrow.breaks_at(found.start) && narrow.breaks_at(found.end) {
            separators.push(start..end);
        }
    }
    separators
}

/// Two credits can share an exact name anywhere, but only leads can stand for longer names. With no artist to check
/// against, even a credit of signs alone counts.
#[must_use]
pub fn same_artist(one: &str, other: &str) -> bool {
    one == other || artists(other).is_empty() || lead_inside(one, other)
}

/// Playback and readings can be missing the artist on either side.
#[must_use]
pub fn compatible_artists(one: &str, other: &str) -> bool {
    same_artist(one, other) || artists(one).is_empty()
}

/// Whether two credits share a name, or one's lead is written inside the other's: "Randy" is in "Randy Nota Loca", while the
/// guest of "Band feat. Nicki" is no "Nicki Minaj", nor is the "Nicki" of "Band, Nicki". A name still counts by its whole
/// name wherever it is, as a store may credit the song to the guest alone.
pub fn lead_inside(name: &str, credit: &str) -> bool {
    let theirs = listed_artists(name);
    if theirs.is_empty() {
        return false;
    }
    let ours = listed_artists(credit);
    if ours.is_empty() || !ours.is_disjoint(&theirs) {
        return true;
    }
    let leads = listed_artists(&without_guests(name));
    let (lead_names, our_names) = (first_names(name), first_names(credit));
    listed_artists(&without_guests(credit)).iter().any(|our| {
        leads.iter().any(|lead| {
            lead == our || leads_in_lead(lead, our, &lead_names, &our_names) || leads_in_lead(our, lead, &our_names, &lead_names)
        })
    })
}

/// Whether a credit has a name long enough to count when it's inside another's.
#[must_use]
pub fn could_match_part(credit: &str) -> bool {
    artists(credit).iter().any(|name| length(name) >= MIN_PARTIAL_ARTIST)
}

/// Whether `candidate` is one of `theirs`, or one is written inside the other, when both are long enough to say so.
pub(crate) fn is_one_of<'n>(candidate: &str, theirs: impl IntoIterator<Item = &'n String>) -> bool {
    theirs.into_iter().any(|wanted| {
        let long = length(candidate).min(length(wanted)) >= MIN_PARTIAL_ARTIST;
        wanted == candidate || long && (wanted.contains(candidate) || candidate.contains(wanted.as_str()))
    })
}

/// Whether `short`, the first name of its credit or the whole of it, is written inside `long`, the first name of its own,
/// and is long enough to say so.
fn leads_in_lead(short: &str, long: &str, short_names: &[String], long_names: &[String]) -> bool {
    short_names.iter().any(|name| name == short)
        && long_names.first().is_some_and(|name| name == long)
        && length(short) >= MIN_PARTIAL_ARTIST
        && long.contains(short)
}

/// A credit's artists, and each name of it read as a list. Not the whole of that list, as it drops the word that joined it:
/// "DJ vs. Ozo" read as one name is no "DJ Ozo".
fn listed_artists(credit: &str) -> BTreeSet<String> {
    if let Some(band) = band_name(credit) {
        return artists_with(credit, &band);
    }
    let listed = as_list(credit);
    let mut names = artists(credit);
    if listed != credit {
        names.extend(names_in(&narrow_name(&listed)).into_iter().filter(|name| !name.is_empty()));
    }
    names
}

/// A credit with a join after the lead, even one inside brackets or written in wide letters, written as a list's comma:
/// "Fake Duo with Corvo", "DJ vs. Band" and "Corvo con Lantern" are a lead and a later name to [`lead_inside`].
fn as_list(text: &str) -> String {
    let narrow = Narrow::new(text);
    let credit = narrow.read.as_ref();
    let mut listed = String::with_capacity(credit.len());
    let mut named = false;
    let mut resume = 0;
    for (at, letter) in credit.char_indices() {
        if at < resume {
            continue;
        }
        if let Some(end) = later_name_join(credit, at, &LATER_NAME_JOINS).filter(|_| named) {
            listed.push(',');
            resume = end;
        } else {
            // The word that starts a credit is its name's own, as "With Corvo", however many spaces come first.
            named = named || !is_space(letter);
            listed.push(letter);
        }
    }
    listed
}

/// Where a join at `at` ends. A sign joins without spaces. A word can follow an opening bracket, as in "(with Guest)".
fn later_name_join(credit: &str, at: usize, joins: &[&str]) -> Option<usize> {
    let rest = &credit[at..];
    if rest.starts_with('×') {
        return Some(at + '×'.len_utf8());
    }
    if !letter_before(credit, at).is_some_and(|before| is_space(before) || VERSION.opens.contains(&before)) {
        return None;
    }
    // A capital V. is a middle initial, as in "Corvo V. Lantern".
    let join = if rest.starts_with("v.") { 2 } else { joins.iter().find_map(|word| starts_with_word(rest, word))? };
    letter_at(rest, join).filter(|&letter| is_space(letter)).map(|_| at + join)
}

/// The first name of a credit without its guests, then the whole of it. None when the first name is nothing [`artists`]
/// reads, as "!!!", an emoji or "™": the whole credit then reads as its later names.
fn first_names(credit: &str) -> Vec<String> {
    if band_name(lead_artist(credit).as_deref().unwrap_or(credit)).is_some() {
        return Vec::new();
    }
    let guestless = without_guests(credit);
    let listed = as_list(&guestless);
    // A sign reads as a space, so a first name of signs alone, as "™", is a blank its split drops, and the next name would be
    // the first. With each sign kept as a mark of its own, that name is still there to find.
    let signs_alone =
        first_of(&narrow_name_with(&listed, SIGN)).is_some_and(|name| name.chars().all(|letter| letter == SIGN || is_blank(letter)));
    let first = first_of(&narrow_name(&listed)).map(|name| artist_name(&name));
    if signs_alone || first.as_ref().is_some_and(String::is_empty) {
        return Vec::new();
    }
    first.into_iter().chain([artist_name(&narrow_name(&guestless))]).collect()
}

/// The first name in a credit, before any "and", as it's written there.
fn first_of(credit: &str) -> Option<String> {
    let first = artist_names(credit).into_iter().next()?;
    CONJUNCTION.split(&first).first().map(|name| (*name).to_string())
}

/// The first artist credited, when a credit names more than one.
pub(crate) fn lead_artist(credit: &str) -> Option<String> {
    let trimmed = credit.trim_matches(is_space);
    if guest_marker_end(&Narrow::new(trimmed).read, 0).is_some() {
        return None;
    }
    let lead = first_before_join(first_listed(&without_lead_guests(trimmed))).to_string();
    let key = normalize(&lead);
    (lead != trimmed && !key.is_empty() && key != normalize(credit)).then_some(lead)
}

/// Where the word of a guest marker at `at` ends. Requires a dot or space after it so "FTISLAND" and "Feature" never match.
fn guest_marker_end(read: &str, at: usize) -> Option<usize> {
    let rest = read.get(at..)?;
    let after = GUEST_MARKERS.iter().find_map(|word| starts_with_word(rest, word))?;
    letter_at(rest, after).filter(|&letter| letter == '.' || is_space(letter)).map(|_| at + after)
}

/// A credit without bracketed or trailing guests that have both a lead before them and an actual guest after the marker.
fn without_lead_guests(credit: &str) -> String {
    let narrow = Narrow::new(credit);
    let read = narrow.read.as_ref();
    let mut kept = String::with_capacity(credit.len());
    let mut resume = 0;
    for (at, letter) in read.char_indices() {
        if at < resume {
            continue;
        }
        let after = at + letter.len_utf8();
        if !kept.is_empty() && narrow.breaks_at(at) {
            if let Some(end) = bracketed_guest_end(&narrow, at, letter) {
                resume = end;
                continue;
            }
            if is_space(letter) && guest_marker_end(read, after).is_some_and(|guest| !normalize(&read[guest..]).is_empty()) {
                break;
            }
        }
        kept.push_str(&credit[narrow.start(at)..narrow.start(after)]);
    }
    kept.trim_matches(is_space).to_string()
}

/// Where a bracketed guest that `bracket` at `at` opens ends when it holds a real guest, and the credit can be cut there.
fn bracketed_guest_end(narrow: &Narrow<'_>, at: usize, bracket: char) -> Option<usize> {
    let read = narrow.read.as_ref();
    let kind = TAG.opens.iter().position(|&open| open == bracket)?;
    let guest = guest_marker_end(read, crate::text::spaces_end(read, at + 1))?;
    let close = guest + read[guest..].find(TAG.closes[kind])?;
    (narrow.breaks_at(close + 1) && !normalize(&read[guest..close]).is_empty()).then_some(close + 1)
}

/// The first artist before a list separator with an artist on both sides.
fn first_listed(credit: &str) -> &str {
    let narrow = Narrow::new(credit);
    let read = keep_bands(&narrow.read);
    let is_content = |letter: char| !is_space(letter) && !is_lead_separator(letter);
    let (Some(first), Some(last)) = (read.find(is_content), read.rfind(is_content)) else { return credit };
    let separator = read[first..last]
        .char_indices()
        .map(|(at, letter)| (first + at, letter))
        .find(|&(at, letter)| is_lead_separator(letter) && narrow.breaks_at(at) && narrow.breaks_at(at + letter.len_utf8()));
    separator.map_or(credit, |(at, _)| credit[..narrow.start(at)].trim_matches(is_space))
}

/// The first artist before a join, as written, without a bracket that introduces the next name.
fn first_before_join(credit: &str) -> &str {
    let narrow = Narrow::new(credit);
    let join = narrow.read.char_indices().skip(1).map(|(at, _)| at).find(|&at| {
        later_name_join(&narrow.read, at, &LEAD_WORD_JOINS).is_some_and(|after| narrow.breaks_at(at) && narrow.breaks_at(after))
    });
    join.map_or(credit, |at| credit[..narrow.start(at)].trim_end_matches(|letter| is_space(letter) || VERSION.opens.contains(&letter)))
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn a_credit_names_each_of_its_artists() {
        for (credit, names) in [
            ("A & B feat. C", vec!["A", "B", "C"]),
            ("X JAPAN", vec!["X JAPAN"]),
            ("&TEAM", vec!["&TEAM"]),
            ("feat Corvo", vec!["Corvo"]),
            ("&", vec![]),
            ("FTISLAND", vec!["FTISLAND"]),
            ("Ａ ＆ Ｂ", vec!["Ａ", "Ｂ"]),
            ("A &\u{301} B", vec!["A &\u{301} B"]),
            ("AC/DC & Guest", vec!["AC/DC", "Guest"]),
        ] {
            assert_eq!(artist_names(credit), names, "{credit}");
        }
        let read = |credit: &str| artists(credit).into_iter().collect::<Vec<_>>();
        assert_eq!(read("The Band™ and Co"), ["band", "bandandco", "co"]);
        assert_eq!(artists_with("AC / DC & Guest", "AC/DC").into_iter().collect::<Vec<_>>(), ["acdc", "acdcguest", "guest"]);
        assert_eq!(artists_with("MAC/DC", ""), artists("MAC/DC"));
    }

    #[test]
    fn a_bands_whole_name_is_found_among_a_credits_names() {
        let read = |credit: &str, whole: &str| artists_with(credit, whole).into_iter().collect::<Vec<_>>();
        for (credit, whole, names) in [
            ("AC/DC", "AC/DC", vec!["acdc"]),
            ("Guest, The AC/DC", "AC/DC", vec!["acdc", "guest", "guesttheacdc"]),
            ("The, AC/DC", "AC/DC", vec!["acdc", "the", "theacdc"]),
            ("The Salt & Pepper & Guest", "Salt & Pepper", vec!["guest", "saltpepper", "saltpepperguest"]),
            ("Guest, The Salt & Pepper", "Salt & Pepper", vec!["guest", "guestthesaltpepper", "saltpepper"]),
            ("Zion y Lennox", "Zion y Lennox", vec!["zionylennox"]),
            ("TheAC/DC", "AC/DC", vec!["dc", "theac", "theacdc"]),
            ("AC/DCX", "AC/DC", vec!["ac", "acdcx", "dcx"]),
            ("ACD/C & D", "AC/DC", vec!["acdc", "acdcd", "d"]),
            ("AC/DC, ?, AC/DC", "AC/DC", vec!["acdc", "acdcacdc"]),
            ("Earth, Wind & Fire & Guest", "Earth, Wind & Fire", vec!["earthwindfire", "earthwindfireguest", "guest"]),
            ("Earth, Wind", "Earth, Wind & Fire", vec!["earth", "earthwind", "wind"]),
            ("The The & Guest", "The The", vec!["guest", "the", "theguest"]),
            ("The & Guest", "The", vec!["guest", "the"]),
        ] {
            assert_eq!(read(credit, whole), names, "{credit}");
        }
    }

    /// A credit made to be long is read in one go: each of its names with all after it would take minutes.
    #[test]
    fn a_credit_of_thousands_is_read_in_time() {
        let guests = |many: usize| format!("AC/DC feat. {}", vec!["Z"; many].join(", "));
        assert_eq!(artists_with(&guests(100_000), "AC/DC").len(), 3);
        // Nor does it matter how long the name looked for is.
        assert_eq!(artists_with(&guests(100_000), &format!("{}Y", "Z, ".repeat(50_000))).len(), 3);
        // Nor one of brackets that all end where a mark is joined to the last.
        assert_eq!(lead_artist(&format!("A{})\u{301}", "(feat. A".repeat(20_000))), None);
    }

    #[test]
    fn the_first_artist_leads() {
        for (credit, lead) in [
            ("Band with Guest", Some("Band")),
            ("A; B", Some("A")),
            ("A (feat. B)", Some("A")),
            ("A [ft. ]", None),
            ("A ft. B", Some("A")),
            ("Band (with Guest)", Some("Band")),
            ("Band×Guest", Some("Band")),
            ("Corvo V. Lantern", None),
            ("Corvo v. Lantern", Some("Corvo")),
            ("feat. A", None),
            ("Band", None),
            (" ", None),
            ("&;", None),
        ] {
            assert_eq!(lead_artist(credit).as_deref(), lead, "{credit}");
        }
        assert_eq!(first_artist("AC/DC feat. Guest").as_deref(), Some("AC/DC"));
        assert_eq!(first_artist("Simon & Garfunkel, Guest").as_deref(), Some("Simon & Garfunkel"));
        assert_eq!(first_artist("A, B").as_deref(), Some("A"));
    }

    #[test]
    fn a_lead_can_stand_for_a_longer_name() {
        for (one, other, same) in [
            ("Randy", "Randy Nota Loca", true),
            ("Nicki Minaj", "Band feat. Nicki", false),
            ("Nicki", "Band, Nicki Minaj", false),
            ("Al & Bo feat. Q", "Al-Bo", true),
            ("Corvo", "Fake Duo with Corvo Lantern", false),
            ("DJ Ozo", "DJ vs. Ozo", false),
            ("Tom Petty", "Tom Petty and the Heartbreakers", true),
            ("AC/DC", "AC/DC feat. Guest", true),
            ("A/CDC", "AC/DC", true),
            ("™ & Corvo", "Corvo Lantern", false),
            ("Name™", "Name", true),
            ("Someone", "", true),
            ("", "Someone", false),
        ] {
            assert_eq!(same_artist(one, other), same, "{one} {other}");
        }
        assert!(compatible_artists("", "Someone") && !compatible_artists("Other", "Someone"));
    }
}
