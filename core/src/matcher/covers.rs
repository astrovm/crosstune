//! A song's album cover by its name.

use super::Matcher;
use super::apple::deezer_artist;
use super::memory::{Match, key};
use super::queue::AT_ONCE;
use super::same::is_one_of_the_artists;
use super::search::Search;
use crate::Song;
use crate::json::Json;
use crate::names::{title_names, without_edition_tag};
use crate::pages::deezer_title;
use crate::services::{ItemType, search_query};
use crate::text::normalize;
use crate::web_access::Trouble;
use futures_util::stream::iter;
use futures_util::{FutureExt, StreamExt};

const SPOTIFY_TRACK: &str = "https://open.spotify.com/track/";
const SPOTIFY_COVER: &str = "https://open.spotify.com/oembed";

impl Matcher {
    /// A song's album cover found by its name, for songs that come without one, as those playing, or with a video frame instead,
    /// as YouTube's. A cover doesn't need the exact recording, so "Song (2003 Remaster)" by "The Band" is close enough to
    /// "Song" by "Band". None when no song is close, offline, or slower than a search has.
    pub async fn cover(&self, song: &Song) -> Option<String> {
        let found = async {
            let found = self.search.within(self.search.waits.search_ms, self.search.cover(song)).await;
            found.and_then(|found| found.ok()?).map_or(Match::Failed, |url| Match::Found { url, is_lasting: true }).into()
        };
        match self.remembered(&key("cover", None, song, None), None, found).await.found {
            Match::Found { url, .. } => Some(url),
            _ => None,
        }
    }

    /// Covers for a list's songs that came without one, a few at a time: `on_found` hears each one's place and cover as it's
    /// found.
    pub async fn covers(&self, songs: &[Song], on_found: impl Fn(usize, &str) + Sync) {
        let lookups: Vec<_> = songs.iter().enumerate().map(|(at, song)| self.cover(song).map(move |cover| (at, cover))).collect();
        let mut found = iter(lookups).buffer_unordered(AT_ONCE);
        while let Some((at, cover)) = found.next().await {
            if let Some(cover) = cover {
                on_found(at, &cover);
            }
        }
    }
}

impl Search {
    async fn cover(&self, song: &Song) -> Result<Option<String>, Trouble> {
        // A Spotify song's own cover is known by its link, with no guessing by name. When Spotify doesn't answer, as it's busy
        // with the rest of the playlist, the name still finds it.
        if let Some(url) = song.url.as_deref().filter(|url| url.starts_with(SPOTIFY_TRACK))
            && let Ok(own) = self.get(SPOTIFY_COVER, &[("url", url)]).await
            && let Some(cover) = own.filled("thumbnail_url")
        {
            return Ok(Some(cover.to_string()));
        }
        // Searched for without its edition tag too: Deezer finds nothing for "Song (2018 Remix) (2024 Remaster)", though it has
        // "Song (2018 Remix)", whose cover is the same.
        let named: Vec<Song> = title_names(&song.title)
            .into_iter()
            .map(|title| Song { title: without_edition_tag(&title), item: ItemType::Track, ..song.clone() })
            .collect();
        for song in &named {
            if let Some(cover) = self.cover_on_deezer(song).await? {
                return Ok(Some(cover));
            }
        }
        // Apple has some Deezer doesn't, as The Blue Hearts'.
        for song in &named {
            if let Some(cover) = self.cover_on_apple(song).await? {
                return Ok(Some(cover));
            }
        }
        Ok(None)
    }

    async fn cover_on_deezer(&self, song: &Song) -> Result<Option<String>, Trouble> {
        let found = self.search_deezer("track", &search_query(song)).await?;
        // "Song" by "A, B" is credited to just "A" on Deezer, so any one of the names will do. Being inside a longer name won't:
        // Adele Harley isn't Adele, and has a Hello of their own.
        let close = found.iter().find(|found| is_close(song, &deezer_title(found), &deezer_artist(found)));
        Ok(close.and_then(|found| found["album"].filled("cover_big")).map(str::to_string))
    }

    async fn cover_on_apple(&self, song: &Song) -> Result<Option<String>, Trouble> {
        let found = self.search_apple(&search_query(song), "song", self.country.as_deref()).await?;
        let close = found.iter().find(|found| is_close(song, &found.text("trackName"), &found.text("artistName")));
        Ok(close.and_then(|found| found.filled("artworkUrl100")).map(|cover| cover.replace("100x100bb", "600x600bb")))
    }
}

fn is_close(song: &Song, name: &str, artist: &str) -> bool {
    let title = normalize(&song.title);
    !title.is_empty() && normalize(&without_edition_tag(name)).starts_with(&title) && is_one_of_the_artists(song, artist)
}
