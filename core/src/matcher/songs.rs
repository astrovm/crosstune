//! Which of a search's song rows is the song.

use super::judge::{Edition, Judge};
use super::recordings::{
    Disco, adds_a_version_to_a_live_link, album_keys, excuses, is_another_than_the_live_link, is_live_album, is_live_release,
    is_of_karaoke, is_only_a_live_take, is_title_track, numbered_part, numbered_part_before_notes, says_take, takes_of_own_album,
    title_says_live,
};
use super::rows::{Row, all_show_the_same, grouped, ids, of_edition};
use super::same::{SHOWN_MS, album_key, is_by_the_artist, is_in_another_script, is_same_album, is_same_recording_length, within};
use super::scripts::{names_in_another_script, repeats_the_title, take_as_long};
use crate::Song;
use crate::names::{artists, bare_title, same, says_another_version, without_edition_tag, without_featuring};
use crate::notes::word_list;
use crate::takes::{album_versions, says_another_by, says_live};
use crate::text::{is_blank, normalize, trim};
use std::collections::BTreeSet;

type Rows<'r> = Vec<&'r Row>;

/// The only one of these, when there's one.
pub(super) fn only<T>(found: impl IntoIterator<Item = T>) -> Option<T> {
    let mut found = found.into_iter();
    found.next().filter(|_| found.next().is_none())
}

/// Whether a title names the song and no version or part: an explicit title goes ahead of any inference from the length.
pub(super) fn is_plain(song: &Song) -> bool {
    let title = without_edition_tag(&song.title);
    bare_title(&title) == trim(&title) && !says_another_version(&title, "", &song.artist, true) && numbered_part(&title).is_none()
}

impl Judge<'_> {
    fn song(&self) -> &Song {
        self.asked.song
    }

    pub(super) fn link_says_live(&self) -> bool {
        says_live(&self.song().title)
    }

    fn says_another(&self, name: &str) -> bool {
        says_another_version(name, &self.song().title, &self.song().artist, true)
    }

    /// The row among those of one name that the link's album, its badge or its length picks, or the first when nothing tells
    /// them apart.
    fn chosen<'r>(&self, rows: &[&'r Row], album: Option<&str>, explicit: Option<bool>) -> Option<&'r Row> {
        let disco = &self.asked.disco;
        let first = *rows.first()?;
        if let Some(marked) = rows.iter().find(|row| Disco::marks(row, false)) {
            return if disco.named { Some(marked) } else { disco.unmarked_as_long(rows).or(Some(first)) };
        }
        let edition = of_edition(rows, explicit);
        if all_show_the_same(rows) {
            return edition;
        }
        let on_album = album.filter(|album| !album.chars().all(is_blank)).and_then(|album| {
            let wanted = album_keys(album);
            (0..wanted.len()).find_map(|way| only(rows.iter().filter(|row| album_keys(row.album())[way] == wanted[way])))
        });
        if let Some(row) = on_album {
            return Some(row);
        }
        if self.link_says_live() {
            // One recording can be on two albums. Another concert's song has the same name.
            let live = || rows.iter().copied().filter(|row| row.is_live());
            let is_as_long = |row: &&Row| self.asked.length.is_some_and(|wanted| is_same_recording_length(row.length, wanted));
            return only(live()).or_else(|| live().find(is_as_long));
        }
        let length = first.length?;
        // A different release may carry the same studio recording. A version or time disagreement is evidence against that.
        let is_the_same = |row: &&&Row| {
            is_same_recording_length(row.length, length) && !row.is_live() && !says_take(&row.name) && !says_take(row.album())
        };
        edition.filter(|_| same(&self.song().title, &first.name) && rows.iter().filter(is_the_same).count() == rows.len())
    }

    /// The first title and credit that fits decides. A later credit, as a collaboration's version, is another recording: an
    /// unclear first one goes on to the catalogs, never to it. Second, what tells its explicit and clean editions apart, when
    /// only the badge does.
    pub(super) fn direct_song<'r>(&self, named: &[&'r Row]) -> Option<(&'r Row, Option<Rows<'r>>)> {
        let fitting = named.iter().copied().filter(|row| self.asked.fits_a_release(row) && self.asked.disco.allows(row, false));
        let rows = grouped(fitting).into_iter().next()?;
        let album = self.song().album.as_deref();
        // Leave different albums for the catalog to tell apart, unless a live link has one live row to pick.
        let has_album = album.is_some_and(|album| !album.chars().all(is_blank));
        if !has_album && !self.link_says_live() && rows.iter().any(|row| row.details.get(1) != rows[0].details.get(1)) {
            return None;
        }
        let first = self.chosen(&rows, album, None)?;
        let own = takes_of_own_album(self.song());
        if album_versions(first.album()).into_iter().any(|take| !excuses(&self.song().title, take) && !own.contains(&take)) {
            return None;
        }
        let [explicit, clean] = [true, false].map(|explicit| self.chosen(&rows, album, Some(explicit)));
        let is_told_by_badge = explicit.map(std::ptr::from_ref) != clean.map(std::ptr::from_ref);
        Some((first, is_told_by_badge.then_some(rows)))
    }

    /// Of a direct song's editions, the link's.
    pub(super) fn of_link<'r>(&self, rows: &[&'r Row], explicit: Option<bool>) -> Option<&'r Row> {
        self.chosen(rows, self.song().album.as_deref(), explicit)
    }

    /// The link's length can tell which recording it plays when a plain title left its recording off.
    pub(super) fn linked_live_edition<'r>(&self, rows: &'r [Row], first: Option<u64>) -> Option<&'r Row> {
        let (link, first) = self.asked.length.zip(first)?;
        if within(Some(first), link, super::same::SAME_LENGTH_MS)
            || !is_plain(self.song())
            || self.asked.recording.is_another_take_by_its_album()
        {
            return None;
        }
        only(rows.iter().filter(|row| {
            row.id.is_some()
                && self.asked.recording.is_no_rerecording(&row.name, row.album())
                && is_same_recording_length(row.length, link)
                && is_by_the_artist(self.song(), row.artist(), row.length)
                && same(&self.song().title, &bare_title(&row.name))
                && title_says_live(&row.name) == Some(true)
                && is_live_album(row.album(), &row.name, row.artist())
                && !is_of_karaoke(row.album(), &row.name, row.artist())
        }))
    }

    /// The row of the song Apple names, of the recording the link asks for, and no other take or version of it.
    pub(super) fn apples_song<'r>(&self, rows: &'r [Row]) -> Option<&'r Row> {
        let (names, disco) = (self.names, &self.asked.disco);
        let matching: Rows = rows
            .iter()
            .filter(|row| {
                self.is_the_song(row)
                    && self.asked.recording.is_row(row)
                    && !self.is_another_take(row)
                    && !adds_a_version_to_a_live_link(&row.name, self.song())
            })
            .collect();
        let first = *matching.first()?;
        let fitting = matching.iter().filter(|row| row.key() == first.key() && disco.allows(row, false) && self.fits_the_named_song(row));
        let same_name: Rows = fitting.copied().collect();
        let recording = &self.asked.recording;
        let abroad: Rows = rows.iter().filter(|row| self.is_the_song_in_another_script(row) && recording.may_be(row)).collect();
        let base = same_name.first().copied().unwrap_or(first);
        if let Some(edition) = names.linked_edition.and_then(|edition| edition_in_another_script(base, &abroad, edition))
            && disco.allows(edition, false)
        {
            return Some(edition);
        }
        let album = self.song().album.as_deref().or(names.corroborating_album.as_deref());
        let named = self.chosen(&same_name, album, names.explicit).filter(|row| !self.another_is_as_long(row, &same_name));
        named.or_else(|| only(self.equivalent_releases(&same_name, recording.live)))
    }

    /// Whether a store's album, not the link's own, picks a row seconds off the link while another row is as long as it.
    fn another_is_as_long(&self, row: &Row, rows: &[&Row]) -> bool {
        self.asked.length.filter(|_| self.song().album.is_none()).is_some_and(|link| {
            !is_same_recording_length(row.length, link) && rows.iter().any(|row| is_same_recording_length(row.length, link))
        })
    }

    fn fits_the_named_song(&self, row: &Row) -> bool {
        if let Some(edition) = self.names.linked_edition {
            return is_of(row, edition);
        }
        self.asked.length.zip(row.length).is_none_or(|(_, length)| {
            self.asked.is_compatible_edit(length)
                && (self.asked.fits_a_release(row) || self.has_another_name_for_the_artist() && same(&self.song().title, &row.name))
        })
    }

    /// The row of the song by its names, or by what else the results say of those in another script.
    pub(super) fn any_song<'r>(&self, rows: &'r [Row], videos: &[&Row]) -> Option<&'r Row> {
        if let Some(row) = self.deezers_song(rows) {
            return Some(row);
        }
        let abroad = self.beside_the_artists_video(rows, videos);
        let allowed = |row: &Row| self.asked.disco.allows(row, false);
        let title = &self.song().title;
        let in_catalog = only(abroad.iter().filter(|row| allowed(row) && self.is_in_the_catalog(row)));
        let repeated = || only(abroad.iter().filter(|row| allowed(row) && repeats_the_title(&row.name, title, self.asked.guide)));
        if let Some(row) = in_catalog.or_else(repeated) {
            return Some(row);
        }
        // A row the song's name names, but that says it's a take, is the song's, not its studio recording: no row only known by
        // its artist and length takes its place, as the song may be written otherwise, and this one is the song by name.
        let has_a_named_take = rows.iter().any(|row| {
            (self.is_the_song(row) || self.is_deezers_song(row))
                && self.asked.recording.is_row(row)
                && !self.has_an_unexpected_part(row.titles())
        });
        let shorter = self.by_length(if has_a_named_take { Vec::new() } else { abroad.clone() }, rows, videos);
        self.named_by_a_video(&abroad, videos).or_else(|| self.of_another_script(&shorter)).filter(|row| allowed(row))
    }

    /// The song's row Deezer names.
    pub(super) fn deezers_song<'r>(&self, rows: &'r [Row]) -> Option<&'r Row> {
        let ambiguous = self.asked.indistinguishable(rows);
        let eligible: Rows = rows
            .iter()
            .filter(|row| {
                self.is_deezers_song(row)
                    && self.asked.recording.is_row(row)
                    && !self.is_another_take(row)
                    && !self.says_another(&row.name)
                    && !self.says_another(row.album())
            })
            .collect();
        let is_on_its_album =
            |row: &&Row| self.names.deezer.iter().any(|name| !name.album.chars().all(is_blank) && same(&name.album, row.album()));
        let by_album: Rows = grouped(eligible.iter().copied().filter(is_on_its_album)).into_iter().filter_map(only).collect();
        // A row that credits someone more than the link does, "Artist, Rapper", is their version when another row doesn't.
        let credits = |row: &Row| artists(row.artist()).len();
        let credited = eligible.iter().map(|row| credits(row)).min().unwrap_or(0).max(artists(&self.song().artist).len());
        eligible.into_iter().find(|row| {
            self.asked.disco.allows(row, false)
                && credits(row) <= credited
                && (!ambiguous.contains(row.key()) || by_album.iter().any(|on_album| on_album.key() == row.key() && on_album.id == row.id))
        })
    }

    fn beside_the_artists_video<'r>(&self, rows: &'r [Row], videos: &[&Row]) -> Rows<'r> {
        let has_video =
            videos.iter().any(|video| self.is_the_artists(video) && self.is_a_sure_video(video) && self.asked.recording.is_video(video));
        let ambiguous = self.asked.indistinguishable(rows);
        let mut abroad = self.abroad(rows);
        abroad.retain(|row| !has_video || self.names_the_title(row) || !ambiguous.contains(row.key()));
        abroad
    }

    /// Rows known only by their artist and length, in another script.
    fn abroad<'r>(&self, rows: &'r [Row]) -> Rows<'r> {
        let names = self.names;
        let by_artist: Rows = rows.iter().filter(|row| self.is_by_the_artist(row)).collect();
        let is_plausible = |row: &&&Row| {
            row.id.is_some() && !names.is_rejected(row) && self.is_the_song_in_another_script(row) && self.asked.recording.may_be(row)
        };
        let plausible: Rows = by_artist.iter().filter(is_plausible).copied().collect();
        let is_live = self.link_says_live();
        let ignores_takes = !is_live && names.takes_on_album.is_empty() && names.corroborating_album.is_some();
        let ambiguous = self.asked.indistinguishable(by_artist.iter().copied().filter(|row| !ignores_takes || !self.is_another_take(row)));
        let eligible = self.eligible_untranslated(&plausible, rows);
        let by_release = self.equivalent_releases(&eligible, is_live);
        let live: Rows = if is_live {
            grouped(eligible.iter().copied().filter(|row| row.is_live())).into_iter().filter_map(only).collect()
        } else {
            Vec::new()
        };
        let is_told = |row: &Row| by_release.iter().chain(&live).any(|told| told.is(row));
        eligible.iter().copied().filter(|row| !ambiguous.contains(row.key()) || is_told(row)).collect()
    }

    fn eligible_untranslated<'r>(&self, plausible: &[&'r Row], rows: &[Row]) -> Rows<'r> {
        let credits: Vec<&str> = self.names.artists.iter().map(String::as_str).collect();
        let marked: Vec<_> =
            rows.iter().filter(|row| self.is_another_take(row) && says_another_by(&row.name, &credits).is_some()).map(Row::key).collect();
        let is_eligible = |row: &&&Row| {
            self.fits_untranslated(row) && !marked.contains(&row.key()) && !self.is_an_unproved_substitute(row, plausible, rows)
        };
        plausible.iter().filter(is_eligible).copied().collect()
    }

    fn fits_untranslated(&self, row: &Row) -> bool {
        if self.has_an_unproved_alias(row) || self.names.is_edition_ambiguous && !self.names_the_title(row) {
            return false;
        }
        self.names.linked_edition.map_or_else(|| self.asked.fits(row), |edition| is_of(row, edition))
    }

    /// Keep the usual release beside a compilation when both carry the same unmarked studio take.
    fn equivalent_releases<'r>(&self, rows: &[&'r Row], is_live: bool) -> Rows<'r> {
        if is_live || !self.names.is_on_apple {
            return Vec::new();
        }
        let usual = |group: Rows<'r>| {
            if let Some(primary) = self.names.primary_edition.filter(|_| group.len() > 1)
                && let Some(row) = only(group.iter().filter(|row| is_of(row, primary)))
                && group.iter().any(|row| row.is_live() != primary.live)
            {
                return Some(*row);
            }
            let first = group[0];
            let is_best = group.iter().any(|row| word_list(row.album()).iter().any(|word| word == "best"));
            let is_one = group.len() > 1 && group.iter().all(|row| !row.is_live() && row.length == first.length);
            (first.length.is_some() && is_best && is_one).then_some(first)
        };
        grouped(rows.iter().copied()).into_iter().filter_map(usual).collect()
    }

    /// Whether a row in another script comes after one that says the song has another length or another name.
    fn is_an_unproved_substitute(&self, row: &Row, plausible: &[&Row], rows: &[Row]) -> bool {
        if self.asked.length.is_none() {
            return false;
        }
        let first = plausible.iter().take_while(|other| !other.is(row)).find(|other| !self.asked.fits(other));
        // A live take's length says nothing of the studio recording's, nor the other way round.
        let has_conflict = rows.iter().any(|other| self.disproves_a_length(other) && other.is_live() == row.is_live())
            || first.is_some_and(|first| first.key() != row.key());
        if !has_conflict
            || self.names_the_title(row)
            || self.is_in_the_catalog(row)
            || repeats_the_title(&row.name, &self.names.requested_title, self.asked.guide)
        {
            return false;
        }
        self.names.linked_edition.is_none_or(|edition| row.is_live() != edition.live)
            || first.is_none_or(|first| !same(&bare_title(&first.name), &bare_title(&row.name)))
    }

    /// Rows known only by artist and length, without those whose kanji conflict with a known store title already seen, and
    /// without uncorroborated ones when competing titles in another script sit beside the artist's own matching video.
    fn by_length<'r>(&self, candidates: Rows<'r>, rows: &[Row], videos: &[&Row]) -> Rows<'r> {
        let mut left = self.without_named_otherwise(candidates, rows, videos);
        left.retain(|row| !self.is_ruled_out_in_another_script(row, rows));
        if self.has_a_sure_own_video(videos) && self.has_competing_titles(rows) {
            left.retain(|row| self.is_another_latin_spelling(&row.name));
        }
        left
    }

    /// Whether the first playable matching video is the artist's own exact-title upload at the recording's length.
    fn has_a_sure_own_video(&self, videos: &[&Row]) -> bool {
        let is_it = |video: &&&Row| {
            self.is_the_songs_video(video, false) && self.asked.recording.is_video(video) && self.asked.disco.allows(video, true)
        };
        let song = self.song();
        let is_live = self.names.linked_edition.or(self.names.primary_edition).is_some_and(|edition| edition.live)
            || is_live_release(song.album.as_deref().unwrap_or_default(), &song.title, &song.artist);
        videos
            .iter()
            .find(is_it)
            .is_some_and(|first| (!is_live || says_live(&first.name)) && self.is_the_artists(first) && self.is_a_sure_video(first))
    }

    /// Two or more titles in another script by the artist at the recording's length leave no row known only by length sure.
    fn has_competing_titles(&self, rows: &[Row]) -> bool {
        let possible = rows.iter().filter(|row| self.is_a_song_in_another_script(row) && self.asked.fits(row));
        possible.map(|row| normalize(&bare_title(&row.name))).collect::<BTreeSet<_>>().len() > 1
    }

    /// The recording asked for among rows known only by artist and length.
    fn of_another_script<'r>(&self, rows: &[&'r Row]) -> Option<&'r Row> {
        let recording = &self.asked.recording;
        // A numbered song needs a known name with that part. A candidate can add a recording note after its number.
        if let Some(wanted) = &recording.part {
            let is_the_part = |row: &&&Row| {
                numbered_part_before_notes(&row.name).is_some_and(|part| part.number == wanted.number && self.is_named_as_part(&part))
            };
            return rows.iter().find(is_the_part).copied();
        }
        let first = *rows.first()?;
        if recording.live && !recording.is_row(first) {
            let base = bare_title(&first.name);
            return only(rows.iter().filter(|row| recording.is_row(row) && bare_title(&row.name) == base)).copied();
        }
        let chosen = take_as_long(first, rows, self.asked.length).unwrap_or(first);
        self.shown_as(chosen, rows)
    }

    /// The link's edition of those that read as `chosen` does.
    fn shown_as<'r>(&self, chosen: &Row, rows: &[&'r Row]) -> Option<&'r Row> {
        let alike: Rows = rows.iter().copied().filter(|row| row.shows_the_same(chosen)).collect();
        of_edition(&alike, self.names.explicit)
    }

    /// Later takes than `song` within a second of the link, when it's off by more, that share a name in another script but not
    /// a known artist: Apple's regional artist page can confirm the credit by ID.
    pub(super) fn closer_takes<'r>(&self, song: &Row, rows: &'r [Row]) -> Rows<'r> {
        let Some(wanted) = self.asked.length.filter(|&wanted| !within(song.length, wanted, SHOWN_MS)) else { return Vec::new() };
        let shared = names_in_another_script(song);
        let is_closer = |row: &&Row| {
            row.id.is_some()
                && !self.names.is_rejected(row)
                && within(row.length, wanted, SHOWN_MS)
                && !self.is_by_the_artist(row)
                && !names_in_another_script(row).is_disjoint(&shared)
                && !self.is_another_take(row)
                && self.asked.recording.is_row(row)
                && self.asked.disco.allows(row, false)
        };
        rows.iter().filter(is_closer).collect()
    }

    pub(super) fn closest_take<'r>(&self, take: &Row, takes: &[&'r Row]) -> Option<&'r Row> {
        self.shown_as(take, takes)
    }

    /// The row an artist's video names as the store's recording both ways, when its album and length also match.
    fn named_by_a_video<'r>(&self, rows: &[&'r Row], videos: &[&Row]) -> Option<&'r Row> {
        let album = self.names.corroborating_album.as_deref().filter(|_| rows.len() > 1 && is_plain(self.song()))?;
        let title = normalize(&self.song().title);
        let is_it = |video: &&&Row| {
            self.is_the_songs_video(video, false) && self.is_the_artists(video) && video.length.is_some() && self.is_as_long(video)
        };
        let alias = |video: &&Row| {
            let halves: Vec<String> = video.name.split(" - ").map(normalize).collect();
            let own = (halves.len() == 2).then(|| halves.iter().position(|half| *half == title))??;
            halves.into_iter().nth(1 - own)
        };
        let aliases: Vec<String> = videos.iter().filter(is_it).filter_map(alias).collect();
        only(rows.iter().filter(|row| aliases.contains(&normalize(&row.name)) && is_same_album(row.album(), album))).copied()
    }

    /// The song's rows that nothing told apart, as the album's and a collection's: one still opens, as the first did before.
    /// A take the link doesn't say is left out, by its title or its album. Then the row on the link's album, or on a store's,
    /// that's as long as the link picks, then the link's album alone, then the link's length, then the order.
    pub(super) fn plain_recording<'r>(&self, exact: &[&'r Row], rows: &'r [Row]) -> Option<&'r Row> {
        // A row known only by a store's name for the song has no title of the link's to go by, so its length is held closer.
        let is_known =
            |row: &&Row| self.is_the_song(row) && self.asked.recording.is_row(row) && !self.is_another_take(row) && self.asked.fits(row);
        let named: Rows = if exact.is_empty() { rows.iter().filter(is_known).collect() } else { exact.to_vec() };
        let fitting = named.into_iter().filter(|row| {
            row.id.is_some() && !self.names.is_rejected(row) && self.asked.fits_a_release(row) && self.asked.disco.allows(row, false)
        });
        let group = grouped(fitting).into_iter().next()?;
        let plain = self.without_other_takes(group);
        // Names a store didn't finish prove no row by its place in the list: there, only an album picks.
        let listed: &[&Row] = if exact.is_empty() && !self.names.complete { &[] } else { &plain };
        let first = self.picked_by_album(&plain).or_else(|| self.nearest(listed))?;
        self.shown_as(first, &plain)
    }

    /// Rows without the takes the link doesn't say: the live ones of a studio link, the studio ones of a live one.
    fn without_other_takes<'r>(&self, mut group: Rows<'r>) -> Rows<'r> {
        let song = self.song();
        let is_live = self.link_says_live()
            || self.names.linked_edition.is_some_and(|edition| edition.live)
            || is_live_release(song.album.as_deref().unwrap_or_default(), &song.title, &song.artist);
        let is_another = |row: &Row| if is_live { is_another_than_the_live_link(&row.name, song) } else { self.is_a_different_take(row) };
        group.retain(|row| row.is_live() == is_live && !is_another(row));
        group
    }

    fn nearest<'r>(&self, rows: &[&'r Row]) -> Option<&'r Row> {
        let as_long: Rows = rows.iter().copied().filter(|row| self.asked.is_as_long(row)).collect();
        let fitting = if as_long.is_empty() { rows } else { &as_long };
        // A live title identifies a take, not which of two equally plausible live releases has it.
        let albums = || fitting.iter().map(|row| album_key(row.album())).collect::<BTreeSet<_>>().len();
        if self.link_says_live() && ids(fitting.iter().copied()) > 1 && albums() > 1 {
            return None;
        }
        fitting.first().copied()
    }

    /// The row on the link's album, or on a store's, as it's named and then without its "(2019 Remaster)". A store's album only
    /// picks a row as long as the link; the link's own picks one a few seconds off too.
    fn picked_by_album<'r>(&self, plain: &[&'r Row]) -> Option<&'r Row> {
        let own: Vec<&str> = self.song().album.as_deref().filter(|album| !album.chars().all(is_blank)).into_iter().collect();
        let stores = [&self.names.corroborating_album, &self.names.edition_album].into_iter().filter_map(Option::as_deref);
        let on = |albums: &[&str], any_length: bool| {
            let is_on = |row: &Row, album: &str, way: usize| {
                (any_length || self.asked.is_as_long(row)) && album_keys(row.album())[way] == album_keys(album)[way]
            };
            (0..2).find_map(|way| albums.iter().find_map(|album| plain.iter().find(|row| is_on(row, album, way)).copied()))
        };
        on(&own.iter().copied().chain(stores).collect::<Vec<_>>(), false).or_else(|| on(&own, true))
    }

    /// The first row of the song's exact name when none is as long as the link: a radio edit's link finds only the album's
    /// take. A duration is no edition name, but a live recording is another: not when the link or the catalog's edition as long
    /// as it says live and the row doesn't, or the other way round; nor when the artist's live take of the song is as long as
    /// the link, and so is the link's take. Nor a row whose own video says it's a disco take, as YouTube Music can leave the
    /// note off the song's row.
    pub(super) fn named_fallback<'r>(&self, exact: &[&'r Row], rows: &[Row], videos: &[Row]) -> Option<&'r Row> {
        let (disco, title) = (&self.asked.disco, &self.song().title);
        let link = self.asked.length?;
        if exact.iter().any(|row| row.length.is_none() || self.asked.fits_a_release(row)) {
            return None;
        }
        // A radio edit may find only the album track. Over twice as long, the name alone cannot identify it.
        let mut alternatives = exact.iter().filter(|row| row.length.is_some_and(|length| self.asked.is_compatible_edit(length)));
        let primary = self.names.primary_edition.filter(|edition| is_same_recording_length(Some(link), edition.length));
        let is_live = self.link_says_live() || self.names.linked_edition.or(primary).is_some_and(|edition| edition.live);
        let is_the_other_take = |row: &Row| {
            exact.iter().any(|named| named.artist() == row.artist())
                && row.is_live() != is_live
                && self.asked.fits_a_release(row)
                && is_only_a_live_take(row, title)
        };
        if rows.iter().any(is_the_other_take) {
            return None;
        }
        let is_it = |row: &&&Row| {
            disco.allows(row, false) && !disco.marks_its_video(row, videos) && row.is_live() == is_live && !self.is_another_take(row)
        };
        alternatives.find(is_it).copied()
    }

    /// Whether whoever picks the song may take a row for it.
    pub(super) fn could_be_picked(&self, row: &Row, rows: &[Row], ambiguous: bool) -> bool {
        let song = self.song();
        let could_name_artist = self.is_by_the_artist(row) || is_in_another_script(row.artist()) || is_in_another_script(&song.artist);
        if !could_name_artist && !(self.link_says_live() && row.is_live())
            || self.asked.recording.part.is_none() && numbered_part_before_notes(&row.name).is_some()
            || self.names.linked_edition.is_some_and(|edition| edition.live != row.is_live())
            || self.is_an_unproved_single(row)
            || self.is_ruled_out_in_another_script(row, rows)
        {
            return false;
        }
        !ambiguous || self.names_the_title(row) && !row.is_live()
    }

    /// Without a length to compare, a single named for the song cannot prove a different album's recording.
    fn is_an_unproved_single(&self, row: &Row) -> bool {
        let Some(album) = self.song().album.as_deref().filter(|album| !album.chars().all(is_blank)) else { return false };
        self.asked.length.is_none()
            && self.names.lengths.is_empty()
            && is_same_album(row.album(), &row.name)
            && !is_title_track(album, &self.song().title)
            && !is_title_track(album, &row.name)
    }

    /// Whether a row names the song when a video names another recording of it.
    pub(super) fn is_surely_named(&self, row: &Row) -> bool {
        let hiragana = crate::kana::hiragana;
        self.names_the_title(row)
            || self.is_the_song(row)
            || self.is_by_the_artist(row) && {
                let title = hiragana(&bare_title(&row.name));
                self.names.titles.iter().any(|known| same(&hiragana(known), &title))
            }
    }

    /// Whether a store's search could prove a row's own name for the song, by the same recording's ID.
    pub(super) fn could_be_proved(&self, row: &Row) -> bool {
        row.id.is_some()
            && self.is_as_long_as_a_recording(row)
            && self.asked.fits(row)
            && is_in_another_script(&row.name)
            && !self.is_another_take(row)
            && self.asked.recording.is_row(row)
            && !self.says_another(&row.name)
            && !self.says_another(row.album())
    }

    /// The lengths of rows that are the song and not as long as the link.
    pub(super) fn conflicting_lengths(&self, rows: &[Row]) -> Vec<u64> {
        let conflicts =
            rows.iter().filter(|row| self.disproves_a_length(row) || self.is_a_song_in_another_script(row) && !self.asked.fits(row));
        conflicts.filter_map(|row| row.length).collect()
    }
}

/// Whether a row is this edition: as live and as long.
fn is_of(row: &Row, edition: Edition) -> bool {
    row.length.map_or_else(
        || !row.is_live() || edition.live,
        |length| row.is_live() == edition.live && is_same_recording_length(Some(length), edition.length),
    )
}

/// Compare the matched row with one alternate take of its own title, at the other known recording's time.
fn edition_in_another_script<'r>(first: &Row, rows: &[&'r Row], edition: Edition) -> Option<&'r Row> {
    if !rows.iter().any(|row| row.is(first)) || is_same_recording_length(first.length, edition.length) {
        return None;
    }
    let base = bare_title(&first.name);
    let other = *only(rows.iter().filter(|row| !row.is(first) && same(&bare_title(&row.name), &base)))?;
    if !is_same_recording_length(other.length, edition.length) {
        return None;
    }
    let is_live = title_says_live(&other.name)? || is_live_album(other.album(), &other.name, other.artist());
    let is_marked = first.is_live() || says_another_version(&without_featuring(&first.name), &base, "", true);
    (is_live == edition.live && is_marked != edition.live).then_some(other)
}

#[cfg(test)]
mod tests {
    use super::super::judge::{Asked, DeezerName, Names};
    use super::super::rows::tests::row;
    use super::super::tests::NoOne;
    use super::*;
    use crate::takes::Take;

    const SECOND: u64 = 1_000;

    /// What a judge of a song by Band, as `names` say, 200 seconds long, says.
    fn judged<T>(title: &str, names: Names, say: impl Fn(Judge<'_>) -> T) -> T {
        let song = Song { length_ms: Some(200 * SECOND), ..Song::new(title, "Band") };
        let mut titles = names.titles.clone();
        titles.insert(0, title.to_string());
        let (artists, requested_title) = (vec!["Band".to_string()], title.to_string());
        let names = Names { titles, artists, requested_title, lengths: vec![200 * SECOND], ..names }.read();
        say(Judge { asked: &Asked::of(&song, &NoOne), names: &names })
    }

    /// One by Band, as long as the song.
    fn on(name: &str, album: &str) -> Row {
        timed(name, album, Some(200 * SECOND))
    }

    fn timed(name: &str, album: &str, length: Option<u64>) -> Row {
        let mut row = row(name, &format!("Band • {album}"), length);
        row.id = Some(format!("{name} on {album}"));
        row
    }

    fn video(name: &str, channel: &str) -> Row {
        row(name, &format!("{channel} • 1M views"), Some(200 * SECOND))
    }

    fn ids_of(rows: &[&Row]) -> Vec<String> {
        rows.iter().filter_map(|row| row.id.clone()).collect()
    }

    fn id_of(row: Option<&Row>) -> Option<&str> {
        row?.id.as_deref()
    }

    #[test]
    fn deezers_album_tells_two_rows_of_one_name_apart() {
        let named = |album: &str| DeezerName {
            title: "Song".to_string(),
            artist: "Band".to_string(),
            length: 200 * SECOND,
            album: album.to_string(),
        };
        let rows = [on("Song", "One"), on("Song", "Two")];
        for (album, picked) in [("Two", Some("Song on Two")), ("One", Some("Song on One")), ("Three", None)] {
            let names = Names { deezer: vec![named(album)], ..Names::default() };
            assert_eq!(judged("Song", names, |judge| judge.deezers_song(&rows).and_then(|row| row.id.clone())).as_deref(), picked);
        }
        // One of another name on Deezer's album says nothing of those two.
        let rows = [on("Song", "One"), on("Song", "Two"), on("愛 - Song", "Three")];
        let picked = judged("Song", Names { deezer: vec![named("Three")], ..Names::default() }, |judge| {
            id_of(judge.deezers_song(&rows)).map(str::to_string)
        });
        assert_eq!(picked.as_deref(), Some("愛 - Song on Three"));
    }

    #[test]
    fn a_row_on_another_album_is_the_song_unless_its_name_says_a_take() {
        for (title, is_told) in [("Song", true), ("Song (Acoustic)", false)] {
            let rows = [on(title, "One"), on(title, "Two")];
            let names = Names { titles: vec!["Song".to_string()], ..Names::default() };
            let chosen = judged(title, names, |judge| judge.chosen(&rows.iter().collect::<Vec<_>>(), None, None).is_some());
            assert_eq!(chosen, is_told, "{title}");
        }
    }

    #[test]
    fn a_link_as_long_as_the_live_take_is_that_one() {
        let is_it = |row: &[Row]| judged("Song", Names::default(), |judge| judge.linked_live_edition(row, Some(240 * SECOND)).is_some());
        let mut silent = on("Song (Live)", "Live at Hall");
        silent.id = None;
        assert!(is_it(&[on("Song (Live)", "Live at Hall")]));
        assert!(!is_it(&[on("Song", "Live at Hall")]) && !is_it(&[silent]));
        assert!(!is_it(&[on("Song (Live)", "Karaoke Hits Ao Vivo Em Salvador")]));
        // Its lead is the link's, not another who has the same guest.
        for (artists, is_it) in [("Band", true), ("Band feat. Choir", true), ("Another feat. Choir", false)] {
            let song = Song { length_ms: Some(200 * SECOND), ..Song::new("Song", "Band feat. Choir") };
            let judge = Judge { asked: &Asked::of(&song, &NoOne), names: &Names::default().read() };
            let mut live = row("Song (Live)", &format!("{artists} • Live at Hall"), Some(200 * SECOND));
            live.id = Some("live".to_string());
            assert_eq!(judge.linked_live_edition(&[live], Some(240 * SECOND)).is_some(), is_it, "{artists}");
        }
        // An album of another take than a live one has none of its live rows.
        for (album, is_it) in [("Hits", true), ("Hits (Live)", true), ("Hits (Instrumental)", false)] {
            let song = Song { length_ms: Some(200 * SECOND), album: Some(album.to_string()), ..Song::new("Song", "Band") };
            let judge = Judge { asked: &Asked::of(&song, &NoOne), names: &Names::default().read() };
            assert_eq!(judge.linked_live_edition(&[on("Song (Live)", "Live at Hall")], Some(240 * SECOND)).is_some(), is_it, "{album}");
        }
    }

    #[test]
    fn a_live_title_picks_a_video_but_not_one_of_two_releases() {
        let nearest = |id: &str, album: &str| {
            let mut second = on("Song (Live)", album);
            second.id = Some(id.to_string());
            let rows = [on("Song (Live)", "Live at Hall"), second];
            judged("Song (Live)", Names::default(), |judge| id_of(judge.nearest(&[&rows[0], &rows[1]])).map(str::to_string))
        };
        let first = "Song (Live) on Live at Hall";
        assert_eq!(nearest("second", "Live at Home"), None);
        // One video listed on two albums is one take.
        assert_eq!(nearest(first, "Live at Home").as_deref(), Some(first));
        assert_eq!(nearest("second", "Live at Hall").as_deref(), Some(first));
    }

    #[test]
    fn deezers_song_on_a_disco_album_isnt_the_plain_links() {
        let named = |album: &str| {
            let (title, artist) = ("Song".to_string(), "Band".to_string());
            let deezer = vec![DeezerName { title, artist, length: 240 * SECOND, album: album.to_string() }];
            let rows = [timed("Song", album, Some(240 * SECOND))];
            judged("Song", Names { deezer, ..Names::default() }, |judge| judge.deezers_song(&rows).is_some())
        };
        assert!(named("Album") && !named("Song (Disco Version)"));
    }

    #[test]
    fn a_row_in_another_script_fits_when_nothing_leaves_its_name_unproved() {
        let fits = |row: &Row, names: Names| judged("Love", names, |judge| judge.fits_untranslated(row));
        let known = |is_edition_ambiguous| Names { titles: vec!["愛".to_string()], is_edition_ambiguous, ..Names::default() };
        assert!(fits(&on("恋", "Album"), known(false)) && !fits(&on("恋", "Album"), known(true)) && fits(&on("愛", "Album"), known(true)));
        assert!(!fits(&on("恋 (Love)", "Album"), Names::default()) && fits(&on("愛 (Love)", "Album"), known(false)));
    }

    #[test]
    fn deezers_name_for_a_live_song_needs_a_live_row() {
        let deezer = |album: &str| {
            let (title, artist) = ("Song".to_string(), "Band".to_string());
            vec![DeezerName { title, artist, length: 200 * SECOND, album: album.to_string() }]
        };
        for (album, is_it) in [("Album", false), ("Live at Hall", true)] {
            let names = Names { deezer: deezer(album), ..Names::default() };
            assert_eq!(judged("Song: Live", names, |judge| judge.deezers_song(&[on("Song", album)]).is_some()), is_it, "{album}");
        }
    }

    #[test]
    fn apples_song_gives_way_to_the_stores_edition_unless_thats_a_disco_take() {
        let edition = Edition { length: 240 * SECOND, live: false };
        let names = Names { linked_edition: Some(edition), ..Names::default() };
        let picked = |album: &str| {
            let rows = [on("愛", "Live at Hall"), timed("愛", album, Some(240 * SECOND))];
            judged("Love: Live", names.clone(), |judge| {
                let titles = vec!["Love: Live".to_string(), "愛".to_string()];
                let names = Names { titles, lengths: vec![200 * SECOND, 240 * SECOND], ..judge.names.clone() };
                id_of(Judge { names: &names, ..judge }.apples_song(&rows)).map(str::to_string)
            })
        };
        assert_eq!(picked("Best").as_deref(), Some("愛 on Best"));
        assert_eq!(picked("愛 (Disco Version)"), None);
    }

    #[test]
    fn a_take_the_song_is_says_nothing_when_a_row_of_it_is_another_take_too() {
        let rows = [on("愛 (Acoustic)", "Album"), on("愛 (Acoustic)", "Live at Hall")];
        let eligible = |count: usize| {
            let names = Names { takes_on_album: BTreeSet::from([Take::Acoustic]), ..Names::default() };
            judged("Love", names, |judge| ids_of(&judge.eligible_untranslated(&[&rows[0]], &rows[..count])))
        };
        assert_eq!(eligible(1), ["愛 (Acoustic) on Album"]);
        assert!(eligible(2).is_empty());
    }

    #[test]
    fn a_numbered_song_in_another_script_is_the_part_asked_for() {
        let rows = [on("愛 Pt. 1", "Album"), on("愛 Pt. 2", "Album")];
        let titles = vec!["愛 Pt. 1".to_string(), "愛 Pt. 2".to_string()];
        let picked = judged("Love Pt. 2", Names { titles, ..Names::default() }, |judge| {
            id_of(judge.of_another_script(&rows.iter().collect::<Vec<_>>())).map(str::to_string)
        });
        assert_eq!(picked.as_deref(), Some("愛 Pt. 2 on Album"));
    }

    #[test]
    fn a_best_album_repeats_a_song_only_where_apple_has_it() {
        let rows = [on("愛", "Album"), on("愛", "Best")];
        let usual = |is_on_apple, is_live| {
            judged("Love", Names { is_on_apple, ..Names::default() }, |judge| {
                ids_of(&judge.equivalent_releases(&rows.iter().collect::<Vec<_>>(), is_live))
            })
        };
        assert_eq!(usual(true, false), ["愛 on Album"]);
        assert!(usual(false, false).is_empty() && usual(true, true).is_empty());
        // One row alone is told from nothing.
        let untimed = timed("愛", "Album", None);
        let primary_edition = Some(Edition { length: 200 * SECOND, live: true });
        let names = Names { is_on_apple: true, primary_edition, ..Names::default() };
        assert!(judged("Love", names, |judge| judge.equivalent_releases(&[&untimed], false).is_empty()));
    }

    #[test]
    fn the_links_own_release_is_the_usual_one_only_beside_another_kind_of_take() {
        let studio = Edition { length: 200 * SECOND, live: false };
        let names = Names { is_on_apple: true, primary_edition: Some(studio), ..Names::default() };
        let usual = |other: Row| {
            let rows = [timed("愛", other.album(), other.length), on("愛", "Album")];
            judged("Love", names.clone(), |judge| ids_of(&judge.equivalent_releases(&[&rows[0], &rows[1]], false)))
        };
        assert_eq!(usual(timed("愛", "Live at Hall", Some(240 * SECOND))), ["愛 on Album"]);
        assert!(usual(timed("愛", "Second Album", Some(240 * SECOND))).is_empty());
    }

    #[test]
    fn only_the_artists_own_sure_video_leaves_out_rows_nothing_tells_apart() {
        let rows = [on("愛", "Album"), on("愛", "Best")];
        let left = |videos: &[Row]| {
            judged("Love", Names { is_on_apple: true, ..Names::default() }, |judge| {
                ids_of(&judge.beside_the_artists_video(&rows, &videos.iter().collect::<Vec<_>>()))
            })
        };
        assert_eq!(left(&[]), ["愛 on Album"]);
        assert_eq!(left(&[video("Love", "Fan"), video("Other", "Fan"), video("Other", "Band")]), ["愛 on Album"]);
        assert!(left(&[video("Love", "Band")]).is_empty());
    }

    #[test]
    fn a_live_take_makes_its_studio_one_unclear_unless_a_store_has_its_album() {
        let rows = [on("愛", "Album"), on("愛", "Live at Hall")];
        let known = |album: Option<&str>, takes_on_album: BTreeSet<Take>| {
            let names = Names { corroborating_album: album.map(str::to_string), takes_on_album, ..Names::default() };
            judged("Love", names, |judge| ids_of(&judge.abroad(&rows)))
        };
        assert_eq!(known(Some("Album"), BTreeSet::new()), ["愛 on Album"]);
        assert!(known(None, BTreeSet::new()).is_empty());
        // Nor when the album is of a take, which may be the one the row says.
        assert!(known(Some("Album"), BTreeSet::from([Take::Acoustic])).is_empty());
    }

    #[test]
    fn a_row_the_catalog_has_replaces_one_of_another_length() {
        let rows = [timed("Love", "Other", Some(300 * SECOND)), on("愛 (Love)", "Love"), on("恋", "Love")];
        let is_unproved = |at: usize| {
            judged("Love", Names { is_on_apple: true, ..Names::default() }, |judge| {
                judge.is_an_unproved_substitute(&rows[at], &[&rows[1], &rows[2]], &rows)
            })
        };
        assert!(!is_unproved(1) && is_unproved(2));
        // So does one that repeats a title with a note of its own, beside the other name and its reading.
        let rows = [timed("Love – Remix", "Other", Some(300 * SECOND)), on("Love – Remix (あい) - Love – Remix (Ai)", "Other")];
        let other = on("Love – Remix (あい) - Love – Remix (Koi)", "Other");
        judged("Love – Remix", Names::default(), |judge| {
            assert!(!judge.is_an_unproved_substitute(&rows[1], &[&rows[1]], &rows));
            assert!(judge.is_an_unproved_substitute(&other, &[&other], &rows));
        });
    }

    #[test]
    fn a_fans_other_video_isnt_the_first_of_the_song() {
        let is_sure =
            |videos: &[Row]| judged("Love", Names::default(), |judge| judge.has_a_sure_own_video(&videos.iter().collect::<Vec<_>>()));
        assert!(is_sure(&[video("Other", "Fan"), video("Love", "Band")]));
        assert!(!is_sure(&[video("Band - Love", "Fan"), video("Love", "Band")]));
        // The studio take's own is no video of a live one.
        judged("Love: Live", Names { titles: vec!["Love".to_string()], ..Names::default() }, |judge| {
            assert!(!judge.has_a_sure_own_video(&[&video("Love", "Band")]));
        });
        // Nor of one only the link says is live.
        let live = Edition { length: 200 * SECOND, live: true };
        judged("Love", Names { linked_edition: Some(live), ..Names::default() }, |judge| {
            assert!(!judge.has_a_sure_own_video(&[&video("Love", "Band")]));
        });
    }

    #[test]
    fn a_video_names_one_of_several_rows_of_a_plain_song() {
        let rows = [on("愛", "Album"), on("恋", "Album")];
        let named = |title: &str, count: usize| {
            let names = Names { titles: vec!["Love".to_string()], corroborating_album: Some("Album".to_string()), ..Names::default() };
            judged(title, names, |judge| {
                let own = video("Love - 愛", "Band");
                id_of(judge.named_by_a_video(&rows.iter().take(count).collect::<Vec<_>>(), &[&own])).map(str::to_string)
            })
        };
        assert_eq!(named("Love", 2).as_deref(), Some("愛 on Album"));
        assert_eq!(named("Love", 1), None);
        assert_eq!(named("Love (Live)", 2), None);
        // Not when a fan's names it, nor one that doesn't say how long it is.
        let rows = [on("愛 Band", "Album"), on("恋", "Album")];
        let names = Names { corroborating_album: Some("Album".to_string()), ..Names::default() };
        judged("Love", names, |judge| {
            let named = |video: &Row| judge.named_by_a_video(&rows.iter().collect::<Vec<_>>(), &[video]).is_some();
            assert!(named(&video("Love - 愛 Band", "Band")) && !named(&video("Love - 愛 Band", "Fan")));
            assert!(!named(&row("Love - 愛 Band", "Band • 1M views", None)));
        });
    }

    #[test]
    fn a_row_a_store_ruled_out_isnt_the_plain_recording() {
        let rows = [on("Song", "Album"), on("Song", "Album")];
        let rejected = BTreeSet::from(["Song on Album".to_string()]);
        let plain = |names| judged("Song", names, |judge| judge.plain_recording(&[&rows[0]], &rows).is_some());
        assert!(plain(Names { complete: true, ..Names::default() }));
        assert!(!plain(Names { complete: true, rejected, ..Names::default() }));
        // Nor is one with nothing to play.
        let mut silent = on("Song", "Album");
        silent.id = None;
        assert!(judged("Song", Names::default(), |judge| judge.plain_recording(&[&silent], &rows).is_none()));
    }

    #[test]
    fn a_row_is_surely_named_by_the_title_or_by_the_artist_in_other_kana() {
        judged("あい", Names::default(), |judge| {
            assert!(judge.is_surely_named(&row("あい", "Other", None)));
            assert!(judge.is_surely_named(&row("アイ", "Band", None)));
            assert!(!judge.is_surely_named(&row("アイ", "Other", None)));
            assert!(!judge.is_surely_named(&row("こい", "Band", None)));
        });
        // An album can say the note a title has.
        judged("Song (Live)", Names::default(), |judge| {
            assert!(judge.is_surely_named(&on("Song", "Live at Hall")) && !judge.is_surely_named(&on("Song", "Album")));
        });
    }

    #[test]
    fn another_take_of_a_row_is_the_stores_edition_when_only_one_of_them_says_live() {
        let studio = on("愛", "Album");
        let edition = |name: &str, album: &str, live| {
            let other = timed(name, album, Some(240 * SECOND));
            edition_in_another_script(&studio, &[&studio, &other], Edition { length: 240 * SECOND, live }).is_some()
        };
        assert!(edition("愛 (Live)", "Album", true));
        assert!(edition("愛", "Live at Hall", true));
        assert!(!edition("愛", "Best", true));
        assert!(!edition("愛", "Best", false));
        assert!(!edition("愛 (Live)", "Album", false));
        let longer = timed("愛 (Live)", "Album", Some(260 * SECOND));
        assert!(edition_in_another_script(&studio, &[&studio, &longer], Edition { length: 240 * SECOND, live: true }).is_none());
    }
}
