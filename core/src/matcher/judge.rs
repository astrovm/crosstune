//! What a song goes by, and which rows are it by that.

use super::Guide;
use super::recordings::{
    Disco, Recording, album_in_a_songs_words, excuses, is_karaoke_album, is_live_album, is_same_part, live_arrangement, names_take,
    numbered_part_before_notes, row_takes, says_a_part,
};
use super::rows::{Row, all_show_the_same, grouped, ids};
use super::same::{
    SAME_LENGTH_MS, SAME_RECORDING_MS, Wanted, has_several_recordings, is_in_another_script, is_same_album, is_same_recording_length,
    link_length, within,
};
use crate::Song;
use crate::names::{artists, artists_of, bare_title, same, same_version, stores_writing, without_featuring};
use crate::notes::word_list;
use crate::takes::{Take, album_versions, in_tags_by};
use crate::text::{is_blank, is_letter, length};
use std::collections::BTreeSet;
use std::sync::OnceLock;

/// More letters than two names together have.
const MOST_LETTERS: usize = 200;

/// An edition of the song, by what tells it apart from another.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub(super) struct Edition {
    pub(super) length: u64,
    pub(super) live: bool,
}

/// A name Deezer has for the song.
#[derive(Clone, Debug)]
pub(super) struct DeezerName {
    pub(super) title: String,
    pub(super) artist: String,
    pub(super) length: u64,
    pub(super) album: String,
}

/// What a song goes by and how long it is. Apple Music names it in each store as it's written there, so its Japanese, Korean
/// and Chinese stores give 終わらない歌 for Owaranai Uta, 봄날 for Spring Day and 松原みき for Miki Matsubara. Deezer can name a
/// song row when its title and length match.
#[derive(Clone, Debug, Default)]
pub(super) struct Names {
    pub(super) titles: Vec<String>,
    pub(super) artists: Vec<String>,
    pub(super) lengths: Vec<u64>,
    pub(super) japanese_title: Option<String>,
    pub(super) requested_title: String,
    pub(super) requested_artist: String,
    /// The one edition of several as long as the link.
    pub(super) linked_edition: Option<Edition>,
    pub(super) corroborating_album: Option<String>,
    pub(super) deezer: Vec<DeezerName>,
    pub(super) is_on_apple: bool,
    pub(super) apple_ids: BTreeSet<u64>,
    pub(super) is_edition_ambiguous: bool,
    pub(super) primary_edition: Option<Edition>,
    /// Whether Apple's editions as long as the link are all explicit, or all clean; none when not one or the other.
    pub(super) explicit: Option<bool>,
    /// The takes an album Apple has the song on, or the link's own album, says it is. Each album says only its own take.
    pub(super) takes_on_album: BTreeSet<Take>,
    /// A failed Apple search could have supplied a length.
    pub(super) search_failed: bool,
    /// No store that could prove a row failed to answer: when one did, a name or a length that would have proved the artist's
    /// own row may be missing.
    pub(super) complete: bool,
    /// The stores that didn't say what they call the song.
    pub(super) unanswered: BTreeSet<&'static str>,
    /// The one album Apple has the song on, among its editions as long as the link, whoever it credits.
    pub(super) edition_album: Option<String>,
    /// The link's credit before its guests, when a row is credited to all of it, as one name.
    pub(super) whole_credit: Option<String>,
    /// Apple Music's ID for the song's artist, to confirm the artist's name in another store's script.
    pub(super) apple_artist: Option<u64>,
    /// Videos a store said are another recording.
    pub(super) rejected: BTreeSet<String>,
    pub(super) wanted: Wanted,
    pub(super) romanized: OnceLock<Option<String>>,
}

impl Names {
    /// With who the song is by read out of its artists, which don't change after.
    pub(super) fn read(mut self) -> Self {
        self.wanted = Wanted::of(self.artists.iter().map(String::as_str), self.whole_credit.as_deref());
        self
    }

    /// A failed lookup can leave a name missing even where the names are complete, as for Lemon (Music Box).
    pub(super) fn every_store_answered(&self) -> bool {
        self.complete && self.unanswered.is_empty()
    }

    /// Whether a store that failed could have named the song this way.
    pub(super) fn could_be_named(&self, text: &str) -> bool {
        !self.unanswered.is_disjoint(&stores_writing(text))
            || self.unanswered.contains("US") && word_list(text).iter().any(|word| word.contains(is_letter))
    }

    pub(super) fn is_rejected(&self, row: &Row) -> bool {
        row.id.as_ref().is_some_and(|id| self.rejected.contains(id))
    }

    /// The Japanese title in Latin letters.
    pub(super) fn romanized(&self, guide: &dyn Guide) -> Option<&str> {
        self.romanized.get_or_init(|| self.japanese_title.as_deref().map(|title| guide.japanese(title))).as_deref()
    }
}

/// A lookup of a song: what's asked for, however it's named.
pub(super) struct Asked<'a> {
    pub(super) song: &'a Song,
    /// How long the link's song is.
    pub(super) length: Option<u64>,
    pub(super) disco: Disco,
    pub(super) recording: Recording,
    pub(super) guide: &'a dyn Guide,
}

impl<'a> Asked<'a> {
    pub(super) fn of(song: &'a Song, guide: &'a dyn Guide) -> Self {
        Self { song, length: link_length(song), disco: Disco::of(song), recording: Recording::of_link(song), guide }
    }

    /// Whether a row is as long as the link, to the second. A displayed second is rounded, unlike the source's length. An
    /// untimed row remains possible.
    pub(super) fn fits(&self, row: &Row) -> bool {
        self.length.zip(row.length).is_none_or(|(wanted, length)| is_same_recording_length(Some(length), (wanted + 500) / 1000 * 1000))
    }

    /// Whether a row is as long as another release of the link's song may be.
    pub(super) fn fits_a_release(&self, row: &Row) -> bool {
        self.length.zip(row.length).is_none_or(|(wanted, length)| within(Some(length), wanted, SAME_LENGTH_MS))
    }

    pub(super) fn is_as_long(&self, row: &Row) -> bool {
        self.length.is_none_or(|wanted| is_same_recording_length(row.length, wanted))
    }

    /// Whether a row may be an edit of the link's song: over twice as long, the name alone cannot identify it.
    pub(super) fn is_compatible_edit(&self, length: u64) -> bool {
        self.length.is_none_or(|wanted| length.saturating_sub(wanted) <= wanted.max(SAME_LENGTH_MS))
    }

    /// The names of rows as long as the link that more than one release has.
    pub(super) fn indistinguishable<'r>(&self, rows: impl IntoIterator<Item = &'r Row>) -> BTreeSet<&'r (String, String)> {
        let possible = rows.into_iter().filter(|row| row.id.is_some() && self.fits(row));
        let groups = grouped(possible).into_iter().filter(|group| ids(group.iter().copied()) > 1 && !all_show_the_same(group));
        groups.map(|group| group[0].key()).collect()
    }
}

/// Reads rows by the names a song goes by.
#[derive(Clone, Copy)]
pub(super) struct Judge<'a> {
    pub(super) asked: &'a Asked<'a>,
    pub(super) names: &'a Names,
}

impl Judge<'_> {
    pub(super) fn has_several_recordings(&self) -> bool {
        has_several_recordings(&self.names.lengths)
    }

    /// Whether a row is by the song's artist. A credit can put two known names together, as "G.E.M. 鄧紫棋"; both whole names
    /// must be known.
    pub(super) fn is_by_the_artist(&self, row: &Row) -> bool {
        let is_known = |name: &str| self.names.wanted.shares_lead(name, self.names.whole_credit.as_deref(), self.asked.length, row.length);
        let credit = row.artist();
        let mut halves = credit.match_indices(is_blank).map(|(at, blank)| (&credit[..at], &credit[at + blank.len()..]));
        is_known(credit) || length(credit) <= MOST_LETTERS && halves.any(|(one, other)| is_known(one) && is_known(other))
    }

    /// As long as the song, or one of its editions, give or take what another release of it adds; true when either isn't known.
    pub(super) fn is_as_long(&self, row: &Row) -> bool {
        row.length.is_none_or(|length| {
            self.names.lengths.is_empty() || self.names.lengths.iter().any(|known| length.abs_diff(*known) <= SAME_LENGTH_MS)
        })
    }

    pub(super) fn is_as_long_as_a_recording(&self, row: &Row) -> bool {
        self.names.lengths.iter().any(|&length| is_same_recording_length(row.length, length))
    }

    /// Whether a row goes by one of the song's names whole, in either of its halves.
    pub(super) fn names_the_title(&self, row: &Row) -> bool {
        row.titles().iter().any(|part| self.names.titles.iter().any(|title| same(title, part) || same(title, &bare_title(part))))
    }

    /// Whether a row is the song under any of its names, by any of its artist's.
    pub(super) fn is_the_song(&self, row: &Row) -> bool {
        let is_titled = |name: &str| {
            let album = album_in_a_songs_words(name, row.album(), row.artist());
            self.names.titles.iter().any(|title| same_version(title, name, &album))
        };
        row.id.is_some() && row.titles().iter().any(|name| is_titled(name)) && self.is_by_the_artist(row) && self.is_as_long(row)
    }

    /// Deezer's searched name proves only a song row of the same title, artist and recording length.
    pub(super) fn is_deezers_song(&self, row: &Row) -> bool {
        let whole = self.names.whole_credit.as_deref();
        row.id.is_some()
            && self.names.deezer.iter().any(|name| {
                let is_on_album = || {
                    !name.album.chars().all(is_blank)
                        && same(&name.album, row.album())
                        && row.titles().iter().any(|title| same(&name.title, title))
                };
                (same(&name.title, &row.name) || is_on_album())
                    && !artists_of(row.artist(), whole).is_disjoint(&artists_of(&name.artist, whole))
                    && is_same_recording_length(row.length, name.length)
            })
    }

    pub(super) fn has_an_unexpected_part(&self, titles: &[String]) -> bool {
        titles.iter().any(|title| says_a_part(title)) && !self.names.titles.iter().any(|title| says_a_part(title))
    }

    /// Whether a row says it's a live, karaoke or other take, by a tag or by the album it's on, and nothing says the song is
    /// that take: not its names, nor the albums Apple has it on. An album or a name says only its own take. A live take may be
    /// as long as the studio's, a karaoke one always is, so its length shows nothing; but where Apple knows recordings of
    /// different lengths, a live row may be one of them.
    pub(super) fn is_another_take(&self, row: &Row) -> bool {
        // One half can name the song while the other says it is part two.
        if self.has_an_unexpected_part(row.titles()) {
            return true;
        }
        let artists: Vec<&str> = self.names.artists.iter().map(String::as_str).chain([row.artist()]).collect();
        let takes = row_takes(&row.name, row.album(), row.artist(), &artists);
        if let Some(wanted) = live_arrangement(&self.names.requested_title) {
            return wanted != takes;
        }
        takes.into_iter().any(|take| {
            !self.names.takes_on_album.contains(&take)
                && self.names.titles.iter().all(|title| !excuses(title, take))
                && (take != Take::Live || !self.has_several_recordings())
        })
    }

    /// Whether a row says a take of the song that the picker must not take for it.
    pub(super) fn is_a_different_take(&self, row: &Row) -> bool {
        let titles = &self.names.titles;
        let has = |take: &Take| self.names.takes_on_album.contains(take);
        if self.is_another_edition_of_a_video(&row.name) || self.has_an_unexpected_part(row.titles()) {
            return true;
        }
        if is_karaoke_album(row.album()) && !has(&Take::Karaoke) && !titles.iter().any(|title| is_karaoke_album(title)) {
            return true;
        }
        if album_versions(row.album()).iter().any(|take| !has(take) && !titles.iter().any(|title| excuses(title, *take))) {
            return true;
        }
        let mut takes = self.takes_of_a_video(&row.name);
        if is_live_album(row.album(), &row.name, row.artist()) {
            takes.insert(Take::Live);
        }
        // "Quiet Rooms (Unplugged)" names a live take too: a tag reads "Unplugged" as another take, and as how a live one was
        // played.
        let is_the_live_one = || {
            self.names.linked_edition.is_some_and(|edition| edition.live)
                || has(&Take::Live) && self.names.corroborating_album.as_deref().is_some_and(|album| is_same_album(album, row.album()))
        };
        takes.into_iter().any(|take| !titles.iter().any(|title| names_take(title, take)) && (take != Take::Live || !is_the_live_one()))
    }

    /// The takes a video's title says. A dash can introduce the title, not a take: "Artist - Short Hair" is no short version.
    pub(super) fn takes_of_a_video(&self, name: &str) -> BTreeSet<Take> {
        let title = name
            .split_once(" - ")
            .map(|(_, right)| right)
            .filter(|right| !right.contains(" - ") && self.names.titles.iter().any(|title| same(&bare_title(title), &bare_title(right))));
        let artists: Vec<&str> = self.names.artists.iter().map(String::as_str).collect();
        in_tags_by(title.unwrap_or(name), &artists, false)
    }

    /// Whether a row rules a length out: it's the song by name, and not as long as the link.
    pub(super) fn disproves_a_length(&self, row: &Row) -> bool {
        row.id.is_some()
            && !self.asked.fits_a_release(row)
            && self.is_by_the_artist(row)
            && self.names.titles.iter().any(|title| same(title, &row.name) || same(title, &bare_title(&row.name)))
    }

    /// Whether a store writes the song's artist otherwise than the link does.
    pub(super) fn has_another_name_for_the_artist(&self) -> bool {
        let wanted = artists(&self.asked.song.artist);
        self.names.artists.iter().any(|artist| artists(artist).is_disjoint(&wanted))
    }

    /// A row in another script, or in a Latin spelling of a known title, by the song's artist and within three seconds of a
    /// known recording: "残酷な天使のテーゼ - Zankoku na Tenshi no Thesis" for "A Cruel Angel's Thesis". A guest says
    /// nothing of how it's written: "Other (feat. 강승원)" is named in Latin. One that's another take still shows a length that conflicts.
    pub(super) fn is_a_song_in_another_script(&self, row: &Row) -> bool {
        let Some(length) = row.length.filter(|_| row.id.is_some()) else { return false };
        self.names.lengths.iter().any(|known| length.abs_diff(*known) <= SAME_RECORDING_MS)
            && row.name.chars().any(|letter| is_letter(letter) && ('\u{80}'..='\u{ffff}').contains(&letter))
            && (is_in_another_script(&without_featuring(&row.name)) || self.is_another_latin_spelling(&row.name))
            && self.is_by_the_artist(row)
    }

    pub(super) fn is_the_song_in_another_script(&self, row: &Row) -> bool {
        self.is_a_song_in_another_script(row) && !self.is_another_take(row)
    }

    pub(super) fn is_named_as_part(&self, part: &super::recordings::NumberedPart) -> bool {
        self.names.titles.iter().any(|title| is_same_part(numbered_part_before_notes(title).as_ref(), Some(part)))
    }
}

#[cfg(test)]
mod tests {
    use super::super::rows::tests::row;
    use super::super::tests::NoOne;
    use super::*;

    /// What a judge of "Short Hair" by Band says.
    fn judged<T>(names: Names, say: impl Fn(Judge<'_>) -> T) -> T {
        let song = Song::new("Short Hair", "Band");
        let of = |text: &str| vec![text.to_string()];
        let names = Names { titles: of("Short Hair"), artists: of("Band"), requested_title: song.title.clone(), ..names }.read();
        say(Judge { asked: &Asked::of(&song, &NoOne), names: &names })
    }

    #[test]
    fn the_japanese_title_is_read_once_its_asked_for() {
        let names = Names { japanese_title: Some("あい".to_string()), ..Names::default() };
        assert_eq!(names.romanized(&NoOne), Some("ai"));
        assert_eq!(Names::default().romanized(&NoOne), None);
    }

    #[test]
    fn a_credit_can_be_two_known_names() {
        let is_it = |credit: &str| {
            judged(Names::default(), |judge| {
                let names = Names { artists: vec!["Band".to_string(), "樂團".to_string()], ..judge.names.clone() }.read();
                Judge { names: &names, ..judge }.is_by_the_artist(&row("Short Hair", credit, None))
            })
        };
        assert!(is_it("Band 樂團") && is_it("Band　樂團") && is_it("樂團"));
        assert!(!is_it("Band Other") && !is_it("Other 樂團"));
        // A longer one is no two names, and each space of it could part them. Its first does here.
        let long = |spaces: usize| format!("Band{}樂團", " ".repeat(spaces));
        assert!(is_it(&long(MOST_LETTERS - 6)) && !is_it(&long(MOST_LETTERS - 5)));
    }

    #[test]
    fn a_name_after_another_is_read_without_the_blank_between() {
        judged(Names::default(), |judge| {
            let names = Names { artists: vec!["Band feat. Guest".to_string()], ..judge.names.clone() }.read();
            let judge = Judge { names: &names, ..judge };
            assert!(judge.is_by_the_artist(&row("Short Hair", "Band the Guest", None)));
            assert!(!judge.is_by_the_artist(&row("Short Hair", "Band the Other", None)));
        });
    }

    #[test]
    fn a_part_the_song_isnt_is_another_take() {
        judged(Names::default(), |judge| {
            assert!(judge.is_a_different_take(&row("Short Hair Pt. 2", "Band", None)));
            assert!(judge.is_a_different_take(&row("Short Hair (Karaoke)", "Band", None)));
            assert!(!judge.is_a_different_take(&row("Short Hair", "Band", None)));
        });
    }

    #[test]
    fn a_live_row_is_the_song_when_the_edition_as_long_as_the_link_is_live() {
        let is_another = |live: bool| {
            let linked_edition = Some(Edition { length: 200_000, live });
            judged(Names { linked_edition, ..Names::default() }, |judge| {
                judge.is_a_different_take(&row("Short Hair (Live)", "Band • Album", None))
            })
        };
        assert!(is_another(false) && !is_another(true));
    }

    #[test]
    fn a_dash_can_introduce_a_title_that_starts_as_a_take_does() {
        judged(Names::default(), |judge| {
            assert_eq!(judge.takes_of_a_video("Band - Short Hair"), BTreeSet::new());
            assert_eq!(judge.takes_of_a_video("Band - Short Hair (Live)"), BTreeSet::from([Take::Live]));
            assert!(!judge.takes_of_a_video("Other - Short Version").is_empty());
        });
    }

    #[test]
    fn a_name_in_another_script_has_a_letter_the_app_reads() {
        judged(Names { lengths: vec![200_000], ..Names::default() }, |judge| {
            let is_it = |name| judge.is_a_song_in_another_script(&row(name, "Band", Some(201_000)));
            assert!(is_it("髪"));
            assert!(!is_it("𠮷") && !is_it("Other") && !is_it("…"));
            assert!(!judge.is_a_song_in_another_script(&row("髪", "Band", Some(210_000))));
            // Nor is one with only its guest written so.
            assert!(!is_it("Other (feat. 강승원)"));
            assert!(is_it("髪 (feat. 강승원)") && is_it("Kami (髪)"));
        });
    }
}
