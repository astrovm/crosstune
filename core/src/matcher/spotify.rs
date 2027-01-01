//! Spotify's search needs an account, but ListenBrainz knows which Spotify songs go by a name, and each song's own page says
//! its name, artist and length, so the one that's this song is picked from the first few. Only songs: ListenBrainz knows no
//! albums or artists.

use super::Answer;
use super::apple::deezer_length;
use super::recordings::{album_of, as_the_store_has_it, is_named, is_titled_on, on_its_live_album};
use super::same::{by_whole_credit, is_as_long, link_length};
use super::search::{Search, distinct, is_rate_limited, or_gone};
use super::songs::only;
use crate::Song;
use crate::json::Json;
use crate::links::link_for;
use crate::names::first_artist;
use crate::pages::{SpotifyTrack, deezer};
use crate::services::{ItemType, Service};
use crate::text::trim;
use crate::web_access::{Trouble, Waiting};
use futures_util::future::{FutureExt, Shared, select};
use serde_json::Value;
use std::pin::pin;

/// How many of the songs ListenBrainz knows by a name are looked at.
const PAGES: usize = 6;
/// How long ListenBrainz has before the artist is asked about too, for a list.
const HEAD_START_MS: u64 = 1_500;

/// The pages of the songs that go by a name.
struct Pages {
    tracks: Vec<SpotifyTrack>,
    failure: Option<Trouble>,
    /// Those that are the audio recording, as long as the link. An unknown kind can open in the service's order, but only
    /// confirmed audio can replace a saved link while a page is down.
    audio: Vec<Option<String>>,
}

impl Pages {
    /// The first of `eligible`, unless Spotify confirms both a video and its audio alternative.
    fn preferred(&self, eligible: &[&Song]) -> Option<String> {
        let is_video = |url: &Option<String>| self.tracks.iter().rfind(|track| track.song.url == *url).and_then(|track| track.video);
        let first = eligible.first()?.url.clone();
        if is_video(&first) != Some(true) {
            return first;
        }
        let audio = eligible.iter().map(|song| &song.url).find(|url| is_video(url) == Some(false));
        audio.cloned().flatten().or(first)
    }

    fn songs(&self) -> impl Iterator<Item = &Song> + Clone {
        self.tracks.iter().map(|track| &track.song)
    }

    fn answer(&self, url: Option<String>) -> Answer {
        Answer { is_provisional: self.failure.is_some(), is_audio: self.audio.contains(&url), ..Answer::of(url) }
    }

    fn rate_limit(&self) -> Result<(), Trouble> {
        self.failure.filter(|trouble| is_rate_limited(*trouble)).map_or(Ok(()), Err)
    }
}

type Artist<'a> = Shared<Waiting<'a, Result<Option<String>, Trouble>>>;

impl Search {
    pub(super) async fn on_spotify(&self, song: &Song, last_call: u64, is_queued: bool) -> Result<Answer, Trouble> {
        let is_it = |found: &Song| is_named(song, found) || on_its_live_album(song, found).is_some();
        let pages = pin!(self.spotify_pages(song, last_call, is_it));
        // On a slow list the album lookup can run out of time, so MusicBrainz is asked for the artist while ListenBrainz is still
        // busy. Spotify is asked for the artist's songs only if they're needed.
        let artist = async { or_gone(self.spotify_artist_id(&song.artist, last_call).await) };
        let artist: Artist<'_> = (Box::pin(artist) as Waiting<'_, _>).shared();
        let asked = artist.clone();
        let head_start = async {
            if is_queued {
                self.outside.sleep(HEAD_START_MS).await;
                let _ = asked.await;
            }
        };
        // It only runs beside the pages, and is never what they come to.
        let head_start = pin!(head_start.then(|()| std::future::pending()));
        let (pages, _) = select(pages, head_start).await.factor_first();
        let pages = match (pages, artist.peek()) {
            (Ok(pages), _) => pages,
            // A failed list must not hide an earlier rate limit. An unfinished request isn't waited for just to check for one.
            (Err(_), Some(Err(limit))) if is_rate_limited(*limit) => return Err(*limit),
            (Err(trouble), _) => return Err(trouble),
        };
        self.spotify_answer(song, last_call, &pages, artist).await
    }

    async fn spotify_answer(&self, song: &Song, last_call: u64, pages: &Pages, artist: Artist<'_>) -> Result<Answer, Trouble> {
        // ListenBrainz learns of a song a while after it's out; a new one is among its artist's most played.
        let most_played;
        let mut found = named(song, pages.songs());
        if found.is_empty() {
            pages.rate_limit()?;
            // Spotify's own trouble is told over its helper's, which only means a search.
            let artist = artist.await.map_err(|trouble| pages.failure.filter(|_| trouble == Trouble::Unhelped).unwrap_or(trouble))?;
            most_played = self.artists_songs(artist).await?;
            found = named(song, &most_played);
        }
        let close: Vec<&Song> = found.iter().copied().filter(|found| is_as_long(song, found.length_ms)).collect();
        if let Some(url) = pages.preferred(if close.is_empty() { &found } else { &close }) {
            return Ok(pages.answer(Some(url)));
        }
        if let Some(trouble) = pages.failure {
            return Err(trouble);
        }
        if let Some(collaboration) = self.spotify_collaboration(song, last_call).await?.filter(|answer| answer.url.is_some()) {
            return Ok(collaboration);
        }
        Ok(Answer::of(self.spotify_album_track(song, last_call).await?))
    }

    /// An album can have the same song twice, as a live take, a clean edit or a bonus track, so there must be one playable copy.
    async fn spotify_album_track(&self, song: &Song, last_call: u64) -> Result<Option<String>, Trouble> {
        let Some(id) = self.helped(last_call, self.directory.spotify_album(song)).await? else { return Ok(None) };
        let tracks = self.apis.spotify_songs(ItemType::Album, &id).await?;
        let is_it = |track: &&Song| {
            track.explicit == song.explicit
                && track.artist == song.artist
                && is_titled_on(song, &track.title, "", &track.artist)
                && is_as_long(song, track.length_ms)
        };
        Ok(only(distinct(tracks.iter().filter(is_it).filter_map(|track| Some(link_for(track.url.as_deref()?)?.url)))))
    }

    async fn spotify_pages(&self, song: &Song, last_call: u64, accepts: impl Fn(&Song) -> bool + Sync) -> Result<Pages, Trouble> {
        let mut ids: Vec<String> = Vec::new();
        for id in self.apis.spotify_ids(&song.title, &song.artist).await? {
            if ids.len() < PAGES && !ids.contains(&id) {
                ids.push(id);
            }
        }
        let accepts = &accepts;
        let find =
            |id: String| async move { Ok(self.apis.spotify_song(&id).await?.filter(|found| accepts(&found.song)).into_iter().collect()) };
        let pages = self.copies_under(ids.into_iter().map(find).collect(), last_call, self.waits.search_ms).await;
        let failures: Vec<Trouble> = pages.iter().filter_map(|page| page.as_ref().err().copied()).collect();
        let failure = failures.iter().find(|trouble| is_rate_limited(**trouble)).or(failures.first()).copied();
        let tracks: Vec<SpotifyTrack> = pages.into_iter().flatten().flatten().collect();
        let is_audio = |track: &&SpotifyTrack| track.video == Some(false) && is_as_long(song, track.song.length_ms);
        let audio = tracks.iter().filter(is_audio).map(|track| track.song.url.clone()).collect();
        Ok(Pages { tracks, failure, audio })
    }

    /// Deezer lists one artist on a playlist, even when two made the recording. Its own page says both.
    async fn spotify_collaboration(&self, song: &Song, last_call: u64) -> Result<Option<Answer>, Trouble> {
        let Some((other, is_lead)) = self.deezers_second_credit(song).await? else { return Ok(None) };
        let together = Song { artist: format!("{}, {other}", song.artist), ..song.clone() };
        // A solo page cannot open this collaboration, so it must not start the cutoff for other pages.
        let is_it = |found: &Song| {
            found.url.is_some()
                && found.artist.split(',').map(trim).eq([song.artist.as_str(), &other])
                && is_titled_on(song, &found.title, album_of(found), &found.artist)
                && is_as_long(song, found.length_ms)
        };
        let pages = self.spotify_pages(&together, last_call, is_it).await?;
        let url = if !pages.tracks.is_empty() {
            pages.preferred(&pages.songs().collect::<Vec<_>>())
        } else if is_lead {
            // Only a second lead has the song on their artist page: not every contributor's catalogue is searched.
            pages.rate_limit()?;
            let songs = self.artists_songs(self.spotify_artist_id(&other, last_call).await?).await?;
            songs.into_iter().find(is_it).and_then(|song| song.url)
        } else {
            None
        };
        match pages.failure {
            Some(trouble) if url.is_none() => Err(trouble),
            _ => Ok(Some(pages.answer(url))),
        }
    }

    /// Whom Deezer credits a Deezer link's song to besides its artist, and whether as another lead, when it's the same song and
    /// that's one artist.
    async fn deezers_second_credit(&self, song: &Song) -> Result<Option<(String, bool)>, Trouble> {
        let link = song.url.as_deref().and_then(link_for).filter(|link| link.service == Service::Deezer && link.item == ItemType::Track);
        let Some(link) = link.filter(|_| song.isrc.is_some() && link_length(song).is_some()) else { return Ok(None) };
        let Some(data) = or_gone(self.deezer(&format!("track/{}", link.id), &[]).await.map(Some))? else { return Ok(None) };
        let is_it = deezer(&data, ItemType::Track).is_some_and(|track| {
            data.text("id") == link.id
                && track.isrc == song.isrc
                && deezer_length(&data) == link_length(song)
                && track.explicit == song.explicit
                && track.title == song.title
                && track.artist == song.artist
        });
        let role = |person: &Value| Some(person["role"] == "Main").filter(|is_lead| *is_lead || person["role"] == "Featured");
        let mut credits: Vec<(&str, bool)> = Vec::new();
        for (name, is_lead) in data.objects("contributors").filter_map(|person| Some((person.filled("name")?, role(person)?))) {
            if !credits.iter().any(|(known, _)| *known == name) {
                credits.push((name, is_lead));
            }
        }
        Ok(match credits.as_slice() {
            [(first, _), (other, is_lead)] if is_it && *first == song.artist => Some(((*other).to_string(), *is_lead)),
            _ => None,
        })
    }

    async fn spotify_artist_id(&self, credit: &str, last_call: u64) -> Result<Option<String>, Trouble> {
        match first_artist(credit) {
            Some(artist) => self.helped(last_call, self.directory.spotify_artist(&artist)).await,
            None => Ok(None),
        }
    }

    async fn artists_songs(&self, id: Option<String>) -> Result<Vec<Song>, Trouble> {
        match id {
            Some(id) => self.apis.spotify_songs(ItemType::Artist, &id).await,
            None => Ok(Vec::new()),
        }
    }
}

/// Those that are the song, by all of its credit when one that opens says so.
fn named<'s>(song: &Song, found: impl IntoIterator<Item = &'s Song>) -> Vec<&'s Song> {
    let (song, found) = as_the_store_has_it(song, found.into_iter().collect(), |found| Song::clone(found));
    let song = &*song;
    let is_it = |found: &&Song| is_named(song, found);
    let opens = |found: &&Song| is_as_long(song, found.length_ms) && found.url.is_some();
    by_whole_credit(song, found.into_iter().filter(is_it).collect(), opens, |found| found.artist.clone())
}
