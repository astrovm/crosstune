//! YouTube Music's search, by its tab of songs, albums, artists or videos. Songs are also watchable on YouTube itself.

use super::Answer;
use super::apple::{AppleSearch, Failed, explicitness};
use super::judge::{Asked, Judge, Names};
use super::recordings::{Disco, adds_a_version_to_a_live_link, album_in_a_songs_words, as_the_store_has_it, is_named_live, part_said};
use super::rows::{BETWEEN, Row, all_show_the_same, grouped, of_edition};
use super::same::{
    SAME_LENGTH_MS, album_key, as_long_first, closest_first, is_by_the_artist, is_same_recording_length, is_titled, matches,
    matches_loosely, of_whole_credit, whole_credit, with_guests_said, within,
};
use super::search::{Search, distinct};
use super::songs::only;
use crate::Song;
use crate::json::Json;
use crate::names::{bare_title, home_store, says_another_version, without_featuring};
use crate::services::{ItemType, Service, search_query};
use crate::takes::names_disco;
use crate::text::{is_blank, normalize, trim, unaccented};
use crate::web_access::Trouble;
use crate::youtube_music::{ALBUMS, ARTISTS, SONGS, VIDEOS};
use futures_util::future::{Either, select, try_join};
use futures_util::stream::{FuturesUnordered, StreamExt};
use serde_json::Value;
use std::collections::BTreeSet;
use std::pin::pin;

const MUSIC_WATCH: &str = "https://music.youtube.com/watch?v=";
const WATCH: &str = "https://www.youtube.com/watch?v=";
const MUSIC_ALBUM: &str = "https://music.youtube.com/browse/";
const MUSIC_ARTIST: &str = "https://music.youtube.com/channel/";
/// How many search results the song is picked from.
const PICK_FROM: usize = 6;
/// How far a picked video may be from the song's length, as a video may open or end with more.
const PICKED_VIDEO_MS: u64 = 45_000;

/// Where a video opens in one of the two apps.
pub(super) fn watch_url(target: Service) -> &'static str {
    if target == Service::Youtube { WATCH } else { MUSIC_WATCH }
}

/// A song no row or video was sure to be, with what's left to try: YouTube Music in the artist's own language, then whoever
/// picks from the rows.
pub(super) struct Unsettled {
    /// The search's rows as they came, to be read again, or none when every store answered.
    to_localize: Option<Vec<Value>>,
    songs: Vec<Row>,
    videos: Vec<Row>,
    names: Names,
    /// The songs that may be picked.
    pickable: BTreeSet<String>,
    conflicting_lengths: Vec<u64>,
    /// Whether a video must name the song to be picked, as another one names another recording of it.
    needs_a_name: bool,
}

/// What a store's search says of a row's own name.
struct Proof<'r> {
    row: Option<&'r Row>,
    failed: bool,
    /// Rows it said are another recording.
    rejected: BTreeSet<String>,
}

/// A song's row, with the one artist its credit links to.
struct Localizable {
    row: Row,
    artist: String,
}

/// A title with its notes after a guest kept: YouTube Music can put "(Live)" after "feat. Guest".
fn with_notes_after_guests(name: &str) -> String {
    let title = trim(name);
    let base = bare_title(title);
    match title.strip_prefix(base.as_str()).filter(|notes| !notes.is_empty()) {
        Some(notes) => without_featuring(&base).trim_end_matches(is_blank).to_string() + notes,
        None => name.to_string(),
    }
}

fn ids(rows: impl IntoIterator<Item = Option<String>>) -> Vec<String> {
    distinct(rows.into_iter().flatten())
}

impl Search {
    pub(super) async fn on_youtube(&self, target: Service, song: &Song, loosely: bool, last_call: u64) -> Result<Answer, Trouble> {
        if song.item == ItemType::Track {
            let items = self.search_youtube(&search_query(song), SONGS, "en").await?;
            // Boxed, as a phone gives a lookup little stack.
            let song = Box::pin(self.song_among(items, target, song, loosely));
            if self.waits.help_ms.is_none() {
                return song.await;
            }
            // YouTube has answered, so what's slow after it are the stores that could name the song.
            return self.within(last_call.saturating_sub(self.now()), song).await.unwrap_or(Err(Trouble::Unhelped));
        }
        let (tab, page) = if song.item == ItemType::Album { (ALBUMS, MUSIC_ALBUM) } else { (ARTISTS, MUSIC_ARTIST) };
        let found = self.search_youtube(&search_query(song), tab, "en").await?;
        // The second line is "Album • Artist • 2012".
        let named: Vec<(&str, Row)> = found
            .iter()
            .filter_map(|item| Some((item["navigationEndpoint"]["browseEndpoint"].filled("browseId")?, Row::of(item))))
            .filter(|(_, row)| {
                let artist = Some(row.album()).filter(|artist| !artist.is_empty()).unwrap_or(&row.name);
                matches(song, &row.name, artist, None)
            })
            .collect();
        let asked = Asked::of(song, self.guide.as_ref());
        let could_be = named.iter().filter(|(_, row)| asked.fits_a_release(row) && asked.disco.allows(row, false));
        let whole = whole_credit(song, could_be.map(|(_, row)| row.album()));
        let credited = of_whole_credit(named, whole.as_deref(), |(_, row)| row.album().to_string());
        let credited = closest_first(song, credited, |(_, row)| row.name.clone());
        let first = as_long_first(song, credited, |(_, row)| row.length).into_iter().next();
        Ok(Answer::of(first.map(|(id, _)| format!("{page}{id}"))))
    }

    /// The song by what YouTube's search for it found, and its videos.
    async fn song_among(&self, items: Vec<Value>, target: Service, song: &Song, loosely: bool) -> Result<Answer, Trouble> {
        let watch = watch_url(target);
        let read = |item: &Value| {
            let row = Row::of(item);
            Song { album: Some(row.album().to_string()), length_ms: row.length, ..Song::new(&row.name, row.artist()) }
        };
        let (song, items) = as_the_store_has_it(song, items, read);
        let song = &*song;
        let rows: Vec<Row> = items.iter().map(Row::of).collect();
        let asked = Asked::of(song, self.guide.as_ref());
        let unnamed = Names::default();
        let by_length = Judge { asked: &asked, names: &unnamed };
        let play = |row: &Row| Answer::of(row.id.as_ref().map(|id| format!("{watch}{id}")));
        let is_it = |row: &&Row, loose: bool, other_label: bool| {
            if row.id.is_none() || !asked.recording.is_row(row) || adds_a_version_to_a_live_link(&row.name, song) {
                return false;
            }
            let (song, name) = with_guests_said(song, &row.name, row.artist(), row.length);
            let song = &*song;
            let named = if asked.length.is_some() { with_notes_after_guests(&name) } else { name.into_owned() };
            let title = if other_label && asked.disco.is_titled(&named) { &song.title } else { &named };
            if loose {
                return matches_loosely(song, title, row.artist(), row.length);
            }
            let artist = if row.artist().is_empty() { &named } else { row.artist() };
            let album = album_in_a_songs_words(title, row.album(), row.artist());
            let read = Song { album: Some(row.album().to_string()), length_ms: row.length, ..Song::new(title, artist) };
            (is_titled(song, title, &album) || asked.recording.is_titled_as_the_album(song, title) || is_named_live(song, &read))
                && is_by_the_artist(song, artist, row.length)
        };
        let matching = |loose, other_label| rows.iter().filter(|row| is_it(row, loose, other_label)).collect::<Vec<&Row>>();
        // An exact match anywhere in the results beats a close one at the top.
        let mut matched = matching(false, false);
        // A different disco label can supply the requested length. If neither edit fits, the link's own label stays first.
        if asked.disco.title.is_some() && !matched.iter().any(|row| asked.fits_a_release(row)) {
            let mut other = matching(false, true);
            other.retain(|row| matched.is_empty() || asked.fits_a_release(row));
            matched.extend(other);
        }
        // A row that could open, credited to all of the link's artist, says it's one name: then a row by a part of it is another's.
        let whole_in = |rows: &[&Row]| {
            whole_credit(
                song,
                rows.iter().filter(|row| asked.fits_a_release(row) && asked.disco.allows(row, false)).map(|row| row.artist()),
            )
        };
        let whole = whole_in(&matched);
        let exact = of_whole_credit(matched, whole.as_deref(), |row| row.artist().to_string());
        let direct = self.direct_song(by_length, &exact).await;
        // Unsure of the row, the link's length is held to the first as long as the link.
        let allowed = || exact.iter().copied().filter(|row| asked.disco.allows(row, false)).collect();
        let nearest = direct.or_else(|| as_long_first(song, allowed(), |row| row.length).first().copied());
        let edition = by_length.linked_live_edition(&rows, nearest.and_then(|row| row.length));
        if let Some(row) = edition.filter(|row| asked.disco.allows(row, false)).or(direct) {
            return Ok(play(row));
        }
        if loosely {
            let close = matching(true, false);
            let whole = whole.clone().or_else(|| whole_in(&close));
            let close = of_whole_credit(close, whole.as_deref(), |row| row.artist().to_string());
            if let Some(row) = self.direct_song(by_length, &close).await {
                return Ok(play(row));
            }
        }
        // Not there by its name, it may be by another, as in Japanese, or only as a video, as one never released, or only put up
        // by others, as The Blue Hearts' are.
        let query = search_query(song);
        let names = async { Ok(self.names_of(song, whole.clone()).await) };
        let (videos, names) = try_join(self.search_youtube(&query, VIDEOS, "en"), names).await?;
        let listed: Vec<Row> = videos.iter().map(Row::of).collect();
        let judge = Judge { asked: &asked, names: &names };
        // As the link and Apple tell the song's length: Deezer can have another take of it.
        let conflicting_lengths = judge.conflicting_lengths(&rows);
        let videos = playable_videos(judge, &rows, &listed, &conflicting_lengths);
        let apples = judge.apples_song(&rows);
        let provisional = |row: &Row, names: &Names| Answer { is_provisional: !names.every_store_answered(), ..play(row) };
        if let Some(row) = apples.or_else(|| own_video(judge, &rows, &videos)).filter(|_| names.is_on_apple) {
            return Ok(provisional(row, &names));
        }
        let (answer, mut available) = self.named_by_stores(judge, &rows, &videos, &play).await;
        if let Some(answer) = answer {
            return Ok(answer);
        }
        let judge = Judge { asked: &asked, names: &available };
        if let Some(row) = apples.or_else(|| judge.any_song(&rows, &videos)) {
            let mut chosen = row;
            if apples.is_none() && available.deezer.is_empty() {
                let (closer, failed) = self.closer_take(judge, row, &rows).await;
                chosen = closer.unwrap_or(row);
                available.complete &= !failed;
            }
            return Ok(provisional(chosen, &available));
        }
        // A song row nothing told apart from its like still comes before a video.
        if let Some(row) = judge.plain_recording(&exact, &rows) {
            return Ok(provisional(row, &available));
        }
        if let Some(answer) = matching_video(judge, &rows, &videos, &play) {
            return Ok(answer);
        }
        if let Some(row) = judge.named_fallback(&exact, &rows, &listed) {
            return Ok(provisional(row, &available));
        }
        let (is_unsure, is_provisional) = (!available.complete, !available.every_store_answered());
        let left = Some(Box::new(unsettled(&asked, available, items, rows, listed, conflicting_lengths)));
        Ok(Answer { left, is_unsure, is_provisional, ..Answer::default() })
    }

    /// Apple is asked only when the badge alone tells the explicit and the clean edition apart: none when it has both, can't say
    /// or doesn't answer in time, and then the first row opens.
    async fn direct_song<'r>(&self, judge: Judge<'_>, named: &[&'r Row]) -> Option<&'r Row> {
        let (first, editions) = judge.direct_song(named)?;
        let Some(editions) = editions else { return Some(first) };
        let search = AppleSearch::default();
        let found = self.within(self.waits.explicit_ms, self.apple_song(judge.asked.song, &search, None)).await.flatten();
        judge.of_link(&editions, found.and_then(|found| explicitness(judge.asked.song, &found.editions)))
    }

    /// What more the stores say when nothing they've said yet names the song: Apple, that a row is it by the same recording's ID,
    /// or Deezer, by its own names for it. Apple's proof wins when it comes first or soon after. With no answer, the names to go on
    /// with.
    async fn named_by_stores(
        &self,
        judge: Judge<'_>,
        rows: &[Row],
        videos: &[&Row],
        play: &impl Fn(&Row) -> Answer,
    ) -> (Option<Answer>, Names) {
        let names = judge.names;
        let proof = pin!(self.apples_proof(judge, rows));
        let deezer = pin!(self.with_deezer_names(judge, rows));
        let is_proved =
            |proof: &Proof<'_>| proof.row.map(|row| Answer { is_provisional: proof.failed || !names.every_store_answered(), ..play(row) });
        match select(proof, deezer).await {
            Either::Left((proof, deezer)) => match is_proved(&proof) {
                Some(answer) => (Some(answer), names.clone()),
                None => (None, proof.on(deezer.await)),
            },
            Either::Right((available, proof)) => {
                let judge = Judge { asked: judge.asked, names: &available };
                let fallback = judge.deezers_song(rows).map(play).or_else(|| matching_video(judge, rows, videos, play));
                let Some(fallback) = fallback.filter(|fallback| fallback.url.is_some()) else {
                    let proof = proof.await;
                    return (is_proved(&proof), proof.on(available));
                };
                match self.within(self.waits.apple_proof_ms, proof).await {
                    Some(proof) => (is_proved(&proof), proof.on(available)),
                    None => (Some(Answer { is_provisional: true, ..fallback }), available),
                }
            }
        }
    }

    /// A store can connect a row's own name to the song by the same recording's ID.
    async fn apples_proof<'r>(&self, judge: Judge<'_>, rows: &'r [Row]) -> Proof<'r> {
        let mut proof = Proof { row: None, failed: false, rejected: BTreeSet::new() };
        if judge.names.apple_ids.is_empty() {
            return proof;
        }
        let groups = grouped(rows.iter().filter(|row| judge.could_be_proved(row))).into_iter().filter(|group| all_show_the_same(group));
        let candidates = groups.filter_map(|group| of_edition(&group, judge.names.explicit)).take(2);
        let mut asked: FuturesUnordered<_> = candidates.map(|row| self.apples_word(judge.names, row)).collect();
        while let Some((row, is_it, failed)) = asked.next().await {
            proof.failed |= failed;
            match is_it {
                Some(true) if judge.asked.disco.allows(row, false) => {
                    proof.row = Some(row);
                    break;
                }
                Some(false) => proof.rejected.extend(row.id.clone()),
                _ => {}
            }
        }
        proof
    }

    /// Whether Apple says a row is the song, or another recording, when it says; and whether it failed to answer.
    async fn apples_word<'r>(&self, names: &Names, row: &'r Row) -> (&'r Row, Option<bool>, bool) {
        let Some(store) = home_store(&format!("{}{}", row.name, row.artist())) else { return (row, None, false) };
        let wanted = Song { length_ms: row.length, ..Song::new(&row.name, row.artist()) };
        let search = AppleSearch::default();
        let found = self.apple_song_in(&wanted, Some(store), &search, None).await;
        let is_it = |edition: &&Value| {
            let length = edition.positive("trackTimeMillis");
            matches(&wanted, &edition.text("trackName"), &edition.text("artistName"), length)
                && length.unwrap_or(0).abs_diff(row.length.unwrap_or(0)) <= super::same::SAME_RECORDING_MS
        };
        let mut is_song = false;
        for edition in found.iter().flat_map(|found| &found.editions).filter(is_it) {
            if edition.positive("trackId").is_some_and(|id| names.apple_ids.contains(&id)) {
                is_song = true;
            } else if says_another_version(&edition.text("collectionName"), &wanted.title, &wanted.artist, true) {
                return (row, Some(false), search.failed.get());
            }
        }
        (row, is_song.then_some(true), search.failed.get())
    }

    /// When a song's row is off the link's length by more than a second, a later take within a second that shares a name in
    /// another script may credit the same artist in that script, which Apple's regional artist page can confirm by ID. And
    /// whether Apple failed to say.
    async fn closer_take<'r>(&self, judge: Judge<'_>, song: &Row, rows: &'r [Row]) -> (Option<&'r Row>, bool) {
        let Some(artist) = judge.names.apple_artist else { return (None, false) };
        let takes = judge.closer_takes(song, rows);
        let failed = Failed::default();
        for take in &takes {
            if self.is_artist_at_home(take.artist(), artist, &failed).await {
                return (judge.closest_take(take, &takes), false);
            }
        }
        (None, failed.get())
    }

    /// When a store couldn't name the artist, YouTube Music is asked how it credits its own song. The same video and one linked
    /// artist must agree in both answers. A second artist is not another spelling of the first.
    pub(super) async fn localized(&self, song: &Song, left: &Unsettled) -> Option<String> {
        let items = left.to_localize.as_ref()?;
        let languages: &[&str] = match home_store(&song.artist)? {
            "JP" => &["ja"],
            "KR" => &["ko"],
            // Han alone does not say whether an artist is Japanese or Chinese.
            _ => &["ja", "zh-TW"],
        };
        let asked = Asked::of(song, self.guide.as_ref());
        let judge = Judge { asked: &asked, names: &left.names };
        let candidates: Vec<Localizable> =
            items.iter().filter_map(localizable).filter(|found| could_be_localized(judge, &found.row)).collect();
        if candidates.is_empty() {
            return None;
        }
        for language in languages {
            let items = self.search_youtube(&search_query(song), SONGS, language).await.unwrap_or_default();
            let proved: Vec<(&Localizable, Localizable)> = items
                .iter()
                .filter_map(localizable)
                .filter(|local| could_be_localized(judge, &local.row))
                .filter_map(|local| Some((candidates.iter().rfind(|known| known.row.id == local.row.id)?, local)))
                .filter(|(original, local)| credits_the_same(&song.artist, original, local))
                .collect();
            if !proved.is_empty() {
                return localized_id(&asked.disco, &proved);
            }
        }
        None
    }

    /// The song whoever knows more picks among the songs, then the videos. Titles are anyone's, and may say anything, so one far
    /// from all of the song's lengths isn't taken: a few seconds for a song, more for a video, which may open with more.
    pub(super) async fn picked(&self, song: &Song, left: &Unsettled) -> Option<String> {
        let asked = Asked::of(song, self.guide.as_ref());
        let judge = Judge { asked: &asked, names: &left.names };
        for (rows, is_video) in [(&left.songs, false), (&left.videos, true)] {
            let is_offered = |row: &&Row| {
                let could_be = if is_video {
                    could_be_picked_video(judge, row, left)
                } else {
                    row.id.as_ref().is_some_and(|id| left.pickable.contains(id))
                };
                asked.disco.allows(row, is_video)
                    && if is_video { asked.recording.is_video(row) } else { asked.recording.is_row(row) }
                    && could_be
                    && asked.recording.part.as_ref().is_none_or(|part| part_said(part, row, is_video))
            };
            // The rows keep their numbers without those already ruled out.
            let offered: Vec<Option<&Row>> = rows.iter().map(|row| Some(row).filter(is_offered)).collect();
            if offered.iter().all(Option::is_none) {
                continue;
            }
            let show = |row: &Option<&Row>| row.map(|row| format!("{} | {}", row.name, row.details.join(BETWEEN))).unwrap_or_default();
            let shown: Vec<String> = offered.iter().map(show).collect();
            let picked = self.guide.pick(song, &shown, is_video).await.and_then(|at| *offered.get(at)?);
            let is_close = |row: &&Row| {
                let away = row.length.and_then(|length| left.names.lengths.iter().map(|known| known.abs_diff(length)).min());
                away.unwrap_or(0) <= if is_video { PICKED_VIDEO_MS } else { SAME_LENGTH_MS }
            };
            if let Some(row) = picked.filter(is_close) {
                return row.id.clone();
            }
        }
        None
    }
}

impl Proof<'_> {
    /// Names with what this learned.
    fn on(self, mut names: Names) -> Names {
        names.complete &= !self.failed;
        names.rejected.extend(self.rejected);
        names
    }
}

/// The videos that could be the song beside its rows.
fn playable_videos<'v>(judge: Judge<'_>, rows: &[Row], listed: &'v [Row], conflicting: &[u64]) -> Vec<&'v Row> {
    let (asked, names) = (judge.asked, judge.names);
    let is_plausible = |row: &&Row| {
        judge.is_by_the_artist(row) && (names.lengths.is_empty() || row.length.is_none() || judge.is_as_long_as_a_recording(row))
    };
    let is_ambiguous = !asked.indistinguishable(rows.iter().filter(is_plausible)).is_empty();
    let is_another_first = listed.first().is_some_and(|first| judge.is_a_video_of_the_song(first) && judge.is_a_different_recording(first));
    let linked = asked.length.or(names.primary_edition.map(|edition| edition.length)).or(names.lengths.first().copied());
    let could_be = |video: &&Row| {
        (conflicting.is_empty() || judge.is_a_video_as_long(video, conflicting))
            && (!is_ambiguous || judge.is_a_sure_video(video))
            && !judge.is_too_short(video)
            && !judge.is_of_a_shorter_concert(video)
            && (!is_another_first || linked.is_none_or(|linked| video.length.is_none() || within(video.length, linked, SAME_LENGTH_MS)))
    };
    listed.iter().filter(could_be).collect()
}

/// The artist's own video of a song Apple has, with no row for it.
fn own_video<'v>(judge: Judge<'_>, rows: &[Row], videos: &[&'v Row]) -> Option<&'v Row> {
    let names = judge.names;
    if !names.is_on_apple
        || judge.any_song(rows, videos).is_some()
        || names.every_store_answered() && judge.has_another_name_for_the_artist()
    {
        return None;
    }
    let is_eligible = |video: &&&Row| {
        judge.is_the_songs_video(video, false)
            && (names.complete || judge.is_the_artists(video))
            && judge.asked.recording.is_video(video)
            && judge.asked.disco.allows(video, true)
    };
    let first = videos.iter().find(is_eligible)?;
    let is_it =
        |video: &&&Row| is_eligible(video) && judge.is_the_artists(video) && (video.is(first) || judge.is_one_recording(first, video));
    videos.iter().find(is_it).copied()
}

/// The first video that plays the song, with the artist's own of the same recording, which a later lookup can use to replace
/// what an outage left it with.
fn matching_video(judge: Judge<'_>, rows: &[Row], videos: &[&Row], play: &impl Fn(&Row) -> Answer) -> Option<Answer> {
    let allows = |video: &&&Row| judge.asked.disco.allows(video, true);
    let matching = |by_alias: bool| -> Vec<&Row> {
        let is_it = |video: &&&Row| judge.is_the_songs_video(video, by_alias) && judge.asked.recording.is_video(video);
        videos.iter().filter(is_it).copied().collect()
    };
    let mut known = matching(false);
    if !known.iter().any(|video| allows(&video)) {
        known = matching(true);
    }
    let first = *known.iter().find(allows)?;
    let is_own = |video: &&&Row| judge.is_the_artists(video) && allows(video) && (video.is(first) || judge.is_one_recording(first, video));
    let own = known.iter().find(is_own).copied();
    if judge.names.every_store_answered() {
        return Some(Answer { artist_video: own.and_then(|own| play(own).url), ..play(first) });
    }
    if let Some(own) = own {
        return Some(Answer { is_provisional: true, ..play(own) });
    }
    // A failed search may have lost a length, even if there is no song row.
    if judge.names.search_failed {
        return None;
    }
    let fans: Vec<&Row> = known.into_iter().filter(|video| !judge.could_be_unconfirmed(&video.name)).collect();
    let Some(fan) = fans.iter().find(allows) else { return Some(Answer { is_unsure: true, ..Answer::default() }) };
    // A lookup can prove a playable song in its length window, or a video that could be the artist's.
    let is_competing = |video: &&&Row| video.id != fan.id && !fans.iter().any(|fan| fan.is(video)) && judge.could_be_the_artists(video);
    let waits_for_names = !judge.names.complete && rows.iter().any(|row| row.id.is_some() && judge.is_as_long(row))
        || videos.iter().any(|video| is_competing(&video));
    Some(Answer { is_provisional: true, waits_for_names, ..play(fan) })
}

/// What whoever picks may pick from: the first songs and videos, of those that name the song when its rows can't be told apart.
fn unsettled(
    asked: &Asked<'_>,
    names: Names,
    items: Vec<Value>,
    songs: Vec<Row>,
    videos: Vec<Row>,
    conflicting_lengths: Vec<u64>,
) -> Unsettled {
    let judge = Judge { asked, names: &names };
    let ambiguous = asked.indistinguishable(&songs);
    // A video of another take or part of the song says how it's named here, so a song named nothing like it isn't the one.
    let is_another = |video: &Row| judge.is_a_different_recording(video) || judge.has_an_unexpected_part(video.titles());
    let needs_a_name = videos.iter().any(|video| judge.is_a_video_of_the_song(video) && is_another(video));
    let could_be = |row: &&Row| {
        !names.is_rejected(row)
            && asked.fits_a_release(row)
            && judge.could_be_picked(row, &songs, ambiguous.contains(row.key()))
            && !judge.is_a_different_take(row)
            && (!needs_a_name || judge.is_surely_named(row))
            && (conflicting_lengths.is_empty() || judge.names_the_title(row))
    };
    let pickable = songs.iter().filter(could_be).filter_map(|row| row.id.clone()).collect();
    let is_named = |video: &Row| judge.is_titled_as_a_video(&video.name, false);
    let only_named = !ambiguous.is_empty() && videos.iter().any(is_named);
    let videos = videos.into_iter().filter(|video| video.id.is_some() && (!only_named || is_named(video))).take(PICK_FROM).collect();
    let to_localize = (!names.complete || asked.disco.album.is_some()).then_some(items);
    let songs = songs.into_iter().filter(|row| row.id.is_some()).take(PICK_FROM).collect();
    Unsettled { to_localize, songs, videos, names, pickable, conflicting_lengths, needs_a_name }
}

fn could_be_picked_video(judge: Judge<'_>, video: &Row, left: &Unsettled) -> bool {
    if judge.is_a_different_recording(video)
        || judge.is_of_a_shorter_concert(video)
        || judge.has_an_unexpected_part(video.titles())
        || judge.is_a_take_the_song_is_not(video)
    {
        return false;
    }
    if !left.conflicting_lengths.is_empty() {
        return judge.is_a_video_as_long(video, &left.conflicting_lengths);
    }
    judge.asked.recording.is_the_same_rerecording(&video.name)
        || judge.is_titled_as_a_video(&video.name, true)
        || judge.is_explicitly_named(video)
        || !left.needs_a_name && judge.could_be_a_translation(video)
}

/// A song's credit is before the first bullet. Collaborators have separate parts, even in Japanese.
fn localizable(item: &Value) -> Option<Localizable> {
    let row = Row::of(item);
    row.id.as_ref()?;
    let line = &item["flexColumns"][1]["musicResponsiveListItemFlexColumnRenderer"]["text"];
    let credit = only(line.objects("runs").take_while(|part| part["text"] != BETWEEN))?;
    let artist = credit["navigationEndpoint"]["browseEndpoint"].filled("browseId")?.to_string();
    Some(Localizable { row, artist })
}

fn could_be_localized(judge: Judge<'_>, row: &Row) -> bool {
    let (asked, album) = (judge.asked, row.album());
    let is_as_long = if asked.length.is_some() { asked.is_as_long(row) } else { judge.is_as_long(row) };
    let is_another =
        says_another_version(album, &asked.song.title, &asked.song.artist, true) || asked.disco.album.is_some() && names_disco(album);
    // One side of a dash could be a recording label, as in "First Love - 2022 Mix".
    is_as_long
        && (!is_another || asked.disco.is_on_album(album))
        && album_key(&asked.song.title) == album_key(&row.name)
        && asked.recording.is_row(row)
        && !judge.is_another_take(row)
}

fn credits_the_same(wanted: &str, original: &Localizable, local: &Localizable) -> bool {
    if original.artist != local.artist {
        return false;
    }
    let (english, native, credit) = (unaccented(original.row.artist()), unaccented(wanted), unaccented(local.row.artist()));
    // One linked credit can keep both names, as in "BTS (방탄소년단)". The separator of a collaboration still counts.
    normalize(local.row.artist()) == normalize(wanted)
        || [format!("{english} ({native})"), format!("{native} ({english})"), format!("{english} {native}"), format!("{native} {english}")]
            .contains(&credit)
}

fn localized_id(disco: &Disco, proved: &[(&Localizable, Localizable)]) -> Option<String> {
    let id = |(_, local): &(&Localizable, Localizable)| local.row.id.clone();
    if disco.album.is_some() {
        let is_the_mix = |(original, local): &&(&Localizable, Localizable)| {
            disco.is_on_album(local.row.album())
                && original.row.length.is_some_and(|length| is_same_recording_length(local.row.length, length))
        };
        return only(ids(proved.iter().filter(is_the_mix).map(id)));
    }
    let only_id = only(ids(proved.iter().map(id)))?;
    let is_allowed = proved.iter().any(|(_, local)| disco.allows(&local.row, false)) && disco.allows(&proved[0].0.row, false);
    is_allowed.then_some(only_id)
}

#[cfg(test)]
mod tests {
    use super::super::rows::tests::row;
    use super::super::tests::{json, matcher};
    use super::*;
    use crate::replay::Replay;
    use serde_json::json;

    #[test]
    fn a_row_is_the_song_by_apples_number_only_as_long_as_apple_has_it() {
        let shown = row("愛の歌", "歌手 • アルバム", Some(200_000));
        for (seconds, is_song) in [(200, Some(true)), (203, Some(true)), (205, None)] {
            let web = Replay::answering(0, move |_| {
                let song = json!({"trackId": 7, "trackName": "愛の歌", "artistName": "歌手", "trackTimeMillis": seconds * 1_000});
                json(&json!({"results": [song]}))
            });
            let names = Names { apple_ids: [7].into(), ..Names::default() };
            let (_, said, failed) = web.run(matcher(&web).search.apples_word(&names, &shown));
            assert_eq!((said, failed), (is_song, false), "{seconds}");
        }
    }

    #[test]
    fn a_titles_notes_stay_when_its_guest_goes() {
        assert_eq!(with_notes_after_guests("Song feat. Guest (Live)"), "Song (Live)");
        assert_eq!(with_notes_after_guests("Song (Live)"), "Song (Live)");
        assert_eq!(with_notes_after_guests(" Song feat. Guest "), " Song feat. Guest ");
    }
}
