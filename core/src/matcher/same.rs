//! When what a service found is the song, album or artist asked for: the same name, by the same lead, as long.

use super::recordings::{AS_LONG_AS_THE_SONG, is_another_than_the_live_link};
use crate::Song;
use crate::names::{
    album_with_its_edition, artists, artists_of, band_name, bare_title, lead_inside, same, same_version, whole_artist, without_guests,
    word_set, words_match,
};
use crate::pattern::{Pattern, caseless};
use crate::services::ItemType;
use crate::takes::{Take, has_unplugged_tag, in_tags, says_live, without_disco_note};
use crate::text::delimiters::{Pairs, TAG, class};
use crate::text::{bracket_tags, is_blank, is_letter, narrow, normalize, trim};
use std::borrow::Cow;
use std::collections::{BTreeSet, HashSet};
use std::sync::LazyLock;
use unicode_script::{Script, UnicodeScript};

/// How far another release of a song, such as a remaster or a video's, may be from its length.
pub(super) const SAME_LENGTH_MS: u64 = 8_000;
/// How far apart two lengths of one recording may be.
pub(super) const SAME_RECORDING_MS: u64 = 3_000;
/// How far a row's length, shown to the second, may be from the recording's, rounded either way.
pub(super) const SHOWN_MS: u64 = 1_000;

/// Guests a title names by "with", as Spotify does: "STAY (with Justin Bieber)".
static BY_WITH: LazyLock<Pattern> = LazyLock::new(|| {
    let (opens, closes) = (class(TAG.opens), class(TAG.closes));
    caseless(&format!(r"[{opens}]\s*with\s+([^\s{opens}{closes}][^{opens}{closes}]*)[{closes}]"))
});
/// Who a song is recorded anew with: "Burning Love (with The Royal Philharmonic Orchestra)" is another than "Burning Love".
static PLAYERS: LazyLock<Pattern> =
    LazyLock::new(|| caseless(r"\b(?:orchest|orquest|orkest|philharmon|filarm|symphon|sinf[oó]n|choir|chorus|quartet|strings)"));
/// An album recorded anew, as "1989 (Taylor's Version)".
static OWN_VERSION: LazyLock<Pattern> = LazyLock::new(|| caseless(r"['’]s version\b"));

/// How long the link says its song is, if it says: a length of 0 is a link that didn't.
pub(super) fn link_length(song: &Song) -> Option<u64> {
    song.length_ms.filter(|&length| length > 0)
}

/// Whether `time` is known and no more than `ms` from `wanted`.
pub(super) fn within(time: Option<u64>, wanted: u64, ms: u64) -> bool {
    time.is_some_and(|time| time.abs_diff(wanted) <= ms)
}

pub(super) fn is_same_recording_length(time: Option<u64>, wanted: u64) -> bool {
    within(time, wanted, SAME_RECORDING_MS)
}

/// Whether what's found is as long as the song, when its length is known; any is, when it isn't.
pub(super) fn is_as_long(song: &Song, length: Option<u64>) -> bool {
    link_length(song).is_none_or(|wanted| within(length, wanted, SAME_LENGTH_MS))
}

/// What a search found under the song's name, with those as long as the song first, each in the order found, as the same name
/// is often on an edit or another mix of it.
pub(super) fn as_long_first<T>(song: &Song, found: Vec<T>, length: impl Fn(&T) -> Option<u64>) -> Vec<T> {
    let (mut as_long, others): (Vec<T>, Vec<T>) = found.into_iter().partition(|one| is_as_long(song, length(one)));
    as_long.extend(others);
    as_long
}

/// What a store found for an album's link, those that say the least more than the link first, each in the order found: "(Super Deluxe
/// Edition)" says all that "(Deluxe Edition)" does, and so does "(20th Anniversary Deluxe Edition)".
pub(super) fn closest_first<T>(song: &Song, mut found: Vec<T>, name: impl Fn(&T) -> String) -> Vec<T> {
    if song.item == ItemType::Album {
        let own = word_set(&song.title);
        found.sort_by_cached_key(|one| {
            let name = name(one);
            if is_the_same_album(&song.title, &name) { 0 } else { word_set(&name).difference(&own).count() }
        });
    }
    found
}

pub(super) fn has_several_recordings(lengths: &[u64]) -> bool {
    lengths.iter().max().zip(lengths.iter().min()).is_some_and(|(longest, shortest)| longest - shortest > SAME_RECORDING_MS)
}

fn some_letter(letter: char) -> Option<Script> {
    // The app reads a letter past U+FFFF as the two halves it's kept in, and neither is a letter.
    Some(letter).filter(|&letter| is_letter(letter) && letter <= '\u{ffff}').map(|letter| letter.script())
}

/// Whether a name has a letter that isn't Latin.
pub(super) fn is_in_another_script(name: &str) -> bool {
    let latin = [Script::Latin, Script::Common, Script::Inherited, Script::Unknown];
    name.chars().filter(|&letter| is_letter(letter)).any(|letter| !latin.contains(&letter.script()))
}

/// Whether some name of `one` and of `other` is in the same script, so the two can be told apart. A name with no letters of
/// a script of its own, "112", is written as Latin credits write it: it isn't "Band" or "702", but it may be a name written
/// in Han elsewhere. Leads that are all signs, "!!!", are told apart from any: another writing of them is rare.
fn are_in_one_script(one: &BTreeSet<String>, other: &BTreeSet<String>) -> bool {
    // A sign more than one script writes with, as the long vowel mark "ー", says nothing of which script a name is in.
    let own = |name: &String| {
        let own: HashSet<Script> =
            name.chars().filter_map(some_letter).filter(|script| !matches!(script, Script::Common | Script::Inherited)).collect();
        if own.is_empty() { HashSet::from([Script::Latin]) } else { own }
    };
    let scripts = |names: &BTreeSet<String>| names.iter().flat_map(own).collect::<HashSet<Script>>();
    let (ours, theirs) = (scripts(one), scripts(other));
    ours.is_empty() || theirs.is_empty() || !ours.is_disjoint(&theirs)
}

/// The same of the artists two credits lead with.
pub(crate) fn are_credits_in_one_script(one: &str, other: &str) -> bool {
    are_in_one_script(&individual_leads(one), &individual_leads(other))
}

/// The artists of a credit before its guests: "Band" of "Band feat. Guest", "112" of "112 feat. Guest".
pub(super) fn lead_artists(credit: &str, whole: Option<&str>) -> BTreeSet<String> {
    artists_of(&without_guests(credit), whole)
}

/// Each lead artist of a credit on its own, without the joined whole credit when it lists several.
fn individual_leads(credit: &str) -> BTreeSet<String> {
    let lead = without_guests(credit);
    let mut names = artists(&lead);
    if names.len() > 1 {
        names.remove(&whole_artist(&lead));
    }
    names
}

/// A lead in another script is let by only when no known length contradicts the link by more than 3 seconds.
fn could_be_another_script(wanted: Option<u64>, found: Option<u64>) -> bool {
    wanted.zip(found.filter(|&found| found > 0)).is_none_or(|(wanted, found)| is_same_recording_length(Some(found), wanted))
}

/// A credit's artists, or its signs when it has nothing else, as "!!!" does.
fn names_or_signs(credit: &str, whole: Option<&str>) -> BTreeSet<String> {
    let names = artists_of(credit, whole);
    if names.is_empty() && !trim(credit).is_empty() { [signs_alone(credit)].into() } else { names }
}

/// The artists a song is known by.
#[derive(Clone, Debug, Default)]
pub(super) struct Wanted {
    pub(super) all: BTreeSet<String>,
    leads: BTreeSet<String>,
    /// Those credited alone.
    solo: BTreeSet<String>,
    script_leads: BTreeSet<String>,
}

impl Wanted {
    pub(super) fn of<'c>(credits: impl IntoIterator<Item = &'c str>, whole: Option<&str>) -> Self {
        let mut wanted = Self::default();
        for credit in credits {
            let names = names_or_signs(credit, whole);
            if names.len() == 1 {
                wanted.solo.extend(names.iter().cloned());
            }
            wanted.all.extend(names);
            wanted.leads.extend(lead_artists(credit, whole));
            wanted.script_leads.extend(individual_leads(credit));
        }
        wanted
    }

    /// Whether a credit shares an artist with these that leads both, unless one side credits a solo artist: a guest both
    /// credits share, "Other Band feat. Guest" for "Band feat. Guest", is another band's song. Unless the unshared leads
    /// share no script, as "米津玄師" and "Kenshi Yonezu", and the lengths agree. The credit holds `whole`, where known, as
    /// one name.
    pub(super) fn shares_lead(&self, credit: &str, whole: Option<&str>, wanted: Option<u64>, found: Option<u64>) -> bool {
        let theirs = names_or_signs(credit, whole);
        let shared: BTreeSet<String> = theirs.intersection(&self.all).cloned().collect();
        if shared.is_empty() {
            return false;
        }
        if theirs.len() == 1 || !shared.is_disjoint(&self.solo) {
            return true;
        }
        let leads = lead_artists(credit, whole);
        if shared.iter().any(|name| leads.contains(name) && self.leads.contains(name)) {
            return true;
        }
        let without_shared = |names: &BTreeSet<String>| names.difference(&shared).cloned().collect::<BTreeSet<String>>();
        could_be_another_script(wanted, found)
            && !are_in_one_script(&without_shared(&individual_leads(credit)), &without_shared(&self.script_leads))
    }
}

/// Whether what's found by this name is what's asked for by its artist. With no artist to check, as for a Google link that
/// only names the song, any song of that name would do, so none is taken for it: it's searched for instead.
pub(super) fn is_by_the_artist(song: &Song, artist: &str, length: Option<u64>) -> bool {
    song.item == ItemType::Artist || Wanted::of([song.artist.as_str()], None).shares_lead(artist, None, link_length(song), length)
}

/// What's asked for and what a store names, each with the guests it names by "with" said by "feat.", as other services do. That's
/// when both credit them, or one does and both last as long: "Song (with Guest)" can be sung anew, years after "Song".
pub(super) fn with_guests_said<'s>(song: &'s Song, name: &'s str, artist: &str, length: Option<u64>) -> (Cow<'s, Song>, Cow<'s, str>) {
    let are_credited = |guests: &str| {
        let names = individual_leads(guests);
        let is_as_long = link_length(song).is_some_and(|wanted| is_same_recording_length(length, wanted));
        let [ours, theirs] = [&song.artist, artist].map(|credit| !names.is_empty() && names.is_subset(&artists(credit)));
        !PLAYERS.is_in(guests) && (ours && theirs || is_as_long && (ours || theirs))
    };
    let said = |title: &str| {
        let (tag, guests) = BY_WITH.all_with_group(title).into_iter().next()?;
        are_credited(guests).then(|| format!("{}(feat. {guests}){}", &title[..tag.start], &title[tag.end..]))
    };
    let title = said(&song.title).map(|title| Song { title, ..song.clone() });
    (title.map_or(Cow::Borrowed(song), Cow::Owned), said(name).map_or(Cow::Borrowed(name), Cow::Owned))
}

/// Whether something found is titled as what's asked for, or its album says what its name leaves out: "Song" on "Hits (Live)" for "Song
/// (Live)". Not when it says one take more, as "Song (Remix) [Instrumental]" for "Song (Remix)", or "Song (Instrumental)" there.
pub(super) fn is_titled(song: &Song, name: &str, album: &str) -> bool {
    let is_it = same(&song.title, name) || same_version(&song.title, name, album) && !says_another_take(name, song);
    if song.item != ItemType::Album {
        return is_it;
    }
    (is_it || is_the_same_album(&song.title, name)) && signs_alone(&song.title) == signs_alone(name)
}

/// Whether two albums' names are the same but for a remaster's note.
fn is_the_same_album(one: &str, other: &str) -> bool {
    same(&album_with_its_edition(one), &album_with_its_edition(other))
}

/// Whether a name says a take the link's title doesn't. A store can say more of an album than another does, as "[Live]" or "[2019
/// Remix & Remaster]" after "(Deluxe Edition)", so only one without its singer or its band is another, or one recorded anew.
fn says_another_take(name: &str, song: &Song) -> bool {
    let is_album = song.item == ItemType::Album;
    if !is_album && says_live(&song.title) {
        return is_another_than_the_live_link(name, song);
    }
    let own = in_tags(&song.title, true);
    let is_said = |take: &Take| own.contains(take) || *take == Take::Live && has_unplugged_tag(&song.title);
    is_album && OWN_VERSION.is_in(name) && !OWN_VERSION.is_in(&song.title)
        || in_tags(name, true).iter().any(|take| !is_said(take) && (!is_album || AS_LONG_AS_THE_SONG.contains(take)))
}

/// Whether something found is what's asked for: the same name and at least one artist in common, so remixes, covers and
/// deluxe editions don't win by rank. Whole names are compared: "Sia" isn't "Asia".
pub(super) fn matches(song: &Song, name: &str, artist: &str, length: Option<u64>) -> bool {
    let (song, name) = with_guests_said(song, name, artist, length);
    is_titled(&song, &name, "") && is_by_the_artist(&song, artist, length)
}

/// The same words, and an artist of the song's, or a lead's name written inside a lead's: "Randy" for "Randy Nota Loca". A
/// guest that is not a solo credit still leads neither, unless the leads are in different scripts and the length fits. A live
/// link's is live too: "Live Forever" has the words of "Live Forever (Live)", and is another recording.
pub(super) fn matches_loosely(song: &Song, name: &str, artist: &str, length: Option<u64>) -> bool {
    let (song, name) = with_guests_said(song, name, artist, length);
    let (theirs, ours) = (artists(artist), artists(&song.artist));
    let is_named = words_match(&name, &song.title) && (says_live(&name) || !says_live(&song.title));
    if ours.is_empty() || !is_named || !lead_inside(artist, &song.artist) {
        return false;
    }
    if theirs.len() == 1 || ours.len() == 1 || lead_inside(&without_guests(artist), &without_guests(&song.artist)) {
        return true;
    }
    let unshared =
        |credit: &str| individual_leads(credit).into_iter().filter(|name| !(theirs.contains(name) && ours.contains(name))).collect();
    could_be_another_script(link_length(&song), length) && !are_in_one_script(&unshared(artist), &unshared(&song.artist))
}

/// Whether `name` is one of the song's artists, as the account an upload is on.
pub(super) fn is_one_of_the_artists(song: &Song, name: &str) -> bool {
    let band = band_name(&song.artist);
    !artists_of(name, band.as_deref()).is_disjoint(&artists_of(&song.artist, band.as_deref()))
}

/// The song's credit before its guests as one name, when one of `credits`, of candidates found to be the song, is credited to
/// all of it: a service crediting "AC/DC" whole says it's one band, not an "AC" and a "DC". A known band needs no such
/// evidence. Otherwise "X/Y" may credit two artists, and a row by either is theirs. Guests aren't part of it: a guest's song
/// is often credited to its lead alone, and that's the lead's, not a part's.
pub(super) fn whole_credit<C: AsRef<str>>(song: &Song, credits: impl IntoIterator<Item = C>) -> Option<String> {
    band_name(&song.artist).or_else(|| {
        let lead = without_guests(&song.artist);
        let whole = whole_artist(&lead);
        let is_whole = !whole.is_empty() && credits.into_iter().any(|credit| whole_artist(&without_guests(credit.as_ref())) == whole);
        is_whole.then_some(lead)
    })
}

/// Of `found`, those whose artist holds all of `whole`, when it's one name. Then a "DC"'s song of the same name is no "AC/DC"
/// song. One whose leads are in another script may be all of it written another way, so it stays.
pub(super) fn of_whole_credit<T>(found: Vec<T>, whole: Option<&str>, artist: impl Fn(&T) -> String) -> Vec<T> {
    let Some(whole) = whole else { return found };
    // Signs alone, as "!!!", are a name too.
    let name = Some(whole_artist(whole)).filter(|name| !name.is_empty()).unwrap_or_else(|| signs_alone(whole));
    let holds_it = |one: &T| {
        let credit = artist(one);
        names_or_signs(&credit, Some(whole)).contains(&name)
            || !are_in_one_script(&lead_artists(&credit, None), &BTreeSet::from([name.clone()]))
    };
    found.into_iter().filter(holds_it).collect()
}

/// The same, with those that open first: one by all of the credit with no link may come before the one that said so.
pub(super) fn opening_first<T>(found: Vec<T>, whole: Option<&str>, opens: impl Fn(&T) -> bool, artist: impl Fn(&T) -> String) -> Vec<T> {
    if whole.is_none() {
        return found;
    }
    let mut kept = of_whole_credit(found, whole, artist);
    kept.sort_by_key(|one| !opens(one));
    kept
}

/// The same, with the credit read as one name from those of `found` that open: as long as the song, with what opens them. A
/// song of another length isn't the link's, and one with no link can't open: neither can rule out the one that can.
pub(super) fn by_whole_credit<T>(song: &Song, found: Vec<T>, opens: impl Fn(&T) -> bool, artist: impl Fn(&T) -> String) -> Vec<T> {
    let whole = whole_credit(song, found.iter().filter(|one| opens(one)).map(&artist));
    opening_first(found, whole.as_deref(), opens, artist)
}

/// Whether a credit is to a part of the song's, with all of it known as one name: it shares a name with it, without holding
/// all of it, as "Bea" for "Ann/Bea". One in another script shares none.
pub(super) fn is_credited_to_a_part(song: &Song, credit: &str, whole: Option<&str>) -> bool {
    whole.is_some_and(|whole| {
        !artists(credit).is_disjoint(&artists(&song.artist)) && !artists_of(credit, Some(whole)).contains(&whole_artist(whole))
    })
}

/// An album's name as two services' are compared. The signs in a name like "÷ (Deluxe)" stay: the edition alone would put it
/// on "+ (Deluxe)" too.
pub(crate) fn album_key(name: &str) -> String {
    signs_alone(name) + &normalize(name)
}

/// The same, whatever way its disco note is written.
pub(super) fn disco_album_key(name: &str) -> String {
    signs_alone(name) + &without_disco_note(name)
}

pub(super) fn is_same_album(one: &str, other: &str) -> bool {
    album_key(one) == album_key(other)
}

/// The signs of a name that has nothing else, and nothing for any other.
pub(crate) fn signs_alone(name: &str) -> String {
    let title = bare_title(&narrow(name));
    if !normalize(&title).is_empty() {
        return String::new();
    }
    // Stores can print a minus as a dash, and a heart as either text or emoji.
    let kept = title.chars().filter(|&letter| !is_blank(letter) && !matches!(letter, '\u{fe0e}' | '\u{fe0f}'));
    kept.map(|letter| if matches!(letter, '−' | '–') { '-' } else { letter }).chain([':']).collect()
}

/// Brackets of any kind a title uses.
static ANY_BRACKETS: Pairs =
    Pairs { opens: &['(', '[', '（', '【', '「', '『', '［'], closes: &[')', ']', '）', '】', '」', '』', '］'] };

/// `name` with what's in brackets put as a space: "Song (An Endless Song (1987))" is "Song  ".
pub(super) fn outside_brackets(name: &str) -> String {
    let mut kept = String::with_capacity(name.len());
    let mut from = 0;
    for tag in bracket_tags(name, &ANY_BRACKETS) {
        kept.push_str(&name[from..tag.start]);
        kept.push(' ');
        from = tag.end;
    }
    kept.push_str(&name[from..]);
    kept
}

#[cfg(test)]
mod tests {
    use super::*;

    fn names<const N: usize>(names: [&str; N]) -> BTreeSet<String> {
        BTreeSet::from(names.map(str::to_string))
    }

    #[test]
    fn a_name_is_in_the_scripts_of_its_letters() {
        for (name, is_latin) in [("Band", true), ("112", true), ("ー", true), ("愛", false), ("१", true), ("𠮷", true)] {
            assert_eq!(are_in_one_script(&names([name]), &names(["Artist"])), is_latin, "{name}");
        }
        assert!(are_in_one_script(&names(["愛", "Band"]), &names(["Artist"])));
        assert!(are_in_one_script(&names([]), &names(["愛"])));
    }

    #[test]
    fn albums_named_by_signs_alone_are_told_apart_by_them() {
        let album = |title: &str| Song { item: ItemType::Album, ..Song::new(title, "Ann") };
        assert!(matches(&album("÷ (Deluxe)"), "÷ (Deluxe)", "Ann", None));
        assert!(!matches(&album("÷ (Deluxe)"), "+ (Deluxe)", "Ann", None));
        // Its edition is no name: "Deluxe" is another album.
        assert!(!matches(&album("Deluxe"), "÷ (Deluxe)", "Ann", None));
        assert!(!matches(&album("÷ (Deluxe)"), "Deluxe", "Ann", None));
        // Letters name the rest, whatever signs go with them.
        assert!(matches(&album("Hits ★ (Deluxe)"), "Hits (Deluxe)", "Ann", None));
        assert!(matches(&Song::new("Deluxe", "Ann"), "÷ (Deluxe)", "Ann", None));
    }

    #[test]
    fn a_name_that_says_one_take_more_is_another_song() {
        for (title, name, is_it) in [
            ("Song (Diplo Remix)", "Song [Diplo Remix]", true),
            ("Song (Diplo Remix)", "Song (Diplo Remix) [Instrumental]", false),
            ("Song (Da Capo Version)", "Song (Da Capo Version Instrumental)", false),
            ("Song (Da Capo Version)", "Song (Da Capo Version) [Live]", false),
            ("Song - Twin Ver.", "Song (Twin Version)", true),
            ("Song - Twin Ver.", "Song (Twin Version) [Karaoke]", false),
            ("Song (Unplugged)", "Song (Unplugged) [Live]", true),
            ("Song (Unplugged)", "Song (Unplugged) [Instrumental]", false),
            ("Song (Live)", "Song (Live) [Acoustic]", false),
            ("Song (Acoustic)", "Song (Acoustic) [Sped Up]", false),
            ("Song (Dance Remix)", "Song (Dance Remix) - Slowed + Reverb", false),
            ("Song (Diplo Remix)", "Song (Diplo Remix) [Speed Up Ver.]", false),
            ("Song (Diplo Remix)", "Song (Diplo Remix) (Nightcore)", false),
            ("Song (Diplo Remix)", "Song (Diplo Remix) (8D Audio)", false),
            ("Song (Live)", "Song (Live) [Slowed]", false),
            ("Song (Acoustic) [Sped Up]", "Song (Acoustic) - Sped Up", true),
            ("Song (Acoustic) [Sped Up]", "Song (Acoustic)", false),
            ("Song (Live) [Sped Up]", "Song - Live (Sped Up)", true),
            // Nor does a guest's name change the sound, or a song's own.
            ("Song (Acoustic)", "Song (Acoustic) [feat. Speed]", true),
            ("Speed (Acoustic)", "Speed - Acoustic", true),
            // A song's short edit is the song.
            ("Song", "Song (Short Version)", true),
        ] {
            assert_eq!(is_titled(&Song::new(title, "Ann"), name, ""), is_it, "{title}: {name}");
        }
    }

    #[test]
    fn an_album_is_the_same_with_all_a_store_says_of_it() {
        let abbey = "Abbey Road (Super Deluxe Edition)";
        for (title, name, is_it) in [
            (abbey, "Abbey Road (Super Deluxe Edition) [2019 Remix & Remaster]", true),
            ("The Beatles (White Album / Super Deluxe)", "The Beatles (White Album) [Super Deluxe] [2018 Mix]", true),
            ("MTV Unplugged In New York (25th Anniversary)", "MTV Unplugged In New York (25th Anniversary) [Live Acoustic]", true),
            ("At San Quentin (Legacy Edition)", "At San Quentin (Legacy Edition) [Live]", true),
            ("Hits (Live)", "Hits (Live) [Acoustic]", true),
            // Without its singer, or its band, it's another.
            (abbey, "Abbey Road (Super Deluxe Edition) [Instrumental]", false),
            ("Hits (Live)", "Hits (Live) [Karaoke]", false),
            ("Hits (Instrumental)", "Hits (Instrumental) [Deluxe]", true),
            // Recorded anew, too.
            ("1989 (Deluxe)", "1989 (Taylor's Version) [Deluxe]", false),
            ("1989 (Deluxe)", "1989 (Taylor’s version) [Deluxe]", false),
            ("1989 (Taylor's Version)", "1989 (Taylor’s Version) [Deluxe]", true),
        ] {
            let album = Song { item: ItemType::Album, ..Song::new(title, "Ann") };
            assert_eq!(is_titled(&album, name, ""), is_it, "{title}: {name}");
        }
        assert!(!is_titled(&Song::new(abbey, "Ann"), "Abbey Road (Super Deluxe Edition) [2019 Remix & Remaster]", ""));
    }

    #[test]
    fn an_album_that_says_the_least_more_than_the_link_comes_first() {
        let order = |item: ItemType, title: &str, found: &[&str]| {
            closest_first(&Song { item, ..Song::new(title, "Ann") }, found.to_vec(), ToString::to_string).join(", ")
        };
        let (larger, own) = ("In Utero (20th Anniversary Super Deluxe Edition)", "In Utero (20th Anniversary Deluxe Edition)");
        let link = "In Utero (Deluxe Edition)";
        assert_eq!(order(ItemType::Album, link, &[larger, own]), [own, larger].join(", "));
        assert_eq!(order(ItemType::Album, link, &[larger, own, link]), [link, own, larger].join(", "));
        // A remaster says no more of an album than its name does, and two of one name stay in the order found.
        assert_eq!(order(ItemType::Album, "Hits", &["Hits (Remastered)", "Hits"]), "Hits (Remastered), Hits");
        // Songs are told apart by more than their names.
        assert_eq!(order(ItemType::Track, link, &[larger, own]), [larger, own].join(", "));
    }

    #[test]
    fn a_loose_match_is_by_a_lead_or_by_an_artist_credited_alone() {
        let is_it = |credit: &str, found: &str| matches_loosely(&Song::new("Song", credit), "Song", found, None);
        assert!(is_it("Randy Nota Loca", "Randy"));
        assert!(is_it("Ann feat. Randy", "Randy"));
        assert!(is_it("Randy", "Ann feat. Randy"));
        assert!(!is_it("Ann feat. Randy", "Bea feat. Randy"));
        assert!(is_it("Ann feat. Randy", "愛 feat. Randy"));
        assert!(!is_it("Ann", "Bea"));
        assert!(!is_it("", "Bea"));
        // A guest said by "with" is no word of its title.
        let link = Song { length_ms: Some(240_000), ..Song::new("Old Song (with Bea)", "Ann, Bea") };
        assert!(matches_loosely(&link, "The Old Song", "Ann", Some(240_000)));
        assert!(!matches_loosely(&link, "The Old Song", "Ann", None));
    }

    #[test]
    fn a_loose_match_for_a_live_link_is_live() {
        let is_it = |title: &str, found: &str| matches_loosely(&Song::new(title, "Ann"), found, "Ann", None);
        assert!(is_it("Live Forever (Live)", "Live Forever [Live]"));
        assert!(!is_it("Live Forever (Live)", "Live Forever"));
        assert!(!is_it("Live Forever (Live)", "Another (Live)"));
        // A studio link may open what there is.
        assert!(is_it("Live Forever", "Live Forever (Live)"));
    }
}
