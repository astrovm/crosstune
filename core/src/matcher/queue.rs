//! One queue for a playlist's songs on YouTube.

use super::memory::{Match, key};
use super::youtube::watch_url;
use super::{How, Matcher, is_youtube};
use crate::Song;
use crate::links::link_for;
use crate::services::{ItemType, Service};
use crate::web::{address, asking, query};
use crate::web_access::Request;
use futures_util::StreamExt;
use futures_util::stream::iter;

/// Looked up at once, so a long playlist takes seconds.
pub(super) const AT_ONCE: usize = 6;
const WATCH_VIDEOS: &str = "https://www.youtube.com/watch_videos";

/// A queue in YouTube or YouTube Music: its address, and the songs it plays, as asked for, those found there.
#[derive(Clone, Debug, PartialEq, Eq)]
pub struct Queue {
    pub url: String,
    pub songs: Vec<Song>,
}

impl Matcher {
    /// One queue for these songs in YouTube Music or YouTube: each is matched to its video, then YouTube makes a temporary
    /// playlist of those videos, opened at the first. No account needed. `on_progress` hears how many have been looked up. None
    /// when none match.
    pub async fn youtube_queue(&self, target: Service, songs: &[Song], on_progress: impl Fn(usize) + Sync) -> Option<Queue> {
        let lookups: Vec<_> = songs.iter().map(|song| self.for_queue(target, song)).collect();
        let mut looked = iter(lookups).buffered(AT_ONCE);
        let mut found: Vec<(String, &Song)> = Vec::new();
        for (at, song) in songs.iter().enumerate() {
            let url = looked.next().await.flatten();
            on_progress(at + 1);
            let id = url.and_then(|url| query(&address(&url)?, "v"));
            if let Some(id) = id.filter(|id| !found.iter().any(|(other, _)| other == id)) {
                found.push((id, song));
            }
        }
        let first = found.first()?.0.clone();
        let list = self.temporary_playlist(&found).await;
        // Without the playlist, the first song still plays, on its own.
        found.truncate(if list.is_some() { found.len() } else { 1 });
        let url = format!("{}{first}{}", watch_url(target), list.map(|list| format!("&list={list}")).unwrap_or_default());
        Some(Queue { url, songs: found.into_iter().map(|(_, song)| song.clone()).collect() })
    }

    /// For a queue, where a song that plays beats one that is left out: its exact match, or else one found loosely. Kept apart
    /// from the answers a single song is opened with.
    async fn for_queue(&self, target: Service, song: &Song) -> Option<String> {
        if !is_youtube(Some(target)) || song.item != ItemType::Track {
            return found(self.look_for(target, song, None, None, false).await.found);
        }
        if let Some(own) =
            song.url.as_deref().and_then(link_for).filter(|link| link.item == ItemType::Track).and_then(|link| link.on_youtube(target))
        {
            return Some(own);
        }
        let single = self.memory().saved(&key("find", Some(target), song, None), self.search.date());
        if let Some(url) = single.as_ref().filter(|single| single.retry.is_none()).and_then(|single| single.url.clone()) {
            return Some(url);
        }
        let how = How { loosely: true, again: true, ..How::default() };
        found(self.remembered(&key("queue", Some(target), song, None), single, self.look_up(target, song, how)).await.found)
    }

    /// YouTube answers a list of videos with a redirect to a temporary playlist of them.
    async fn temporary_playlist(&self, songs: &[(String, &Song)]) -> Option<String> {
        let ids: Vec<&str> = songs.iter().map(|(id, _)| id.as_str()).collect();
        let request = Request { follows: false, ..Request::get(asking(WATCH_VIDEOS, &[("video_ids", &ids.join(","))])) };
        let answer = self.search.outside.send(request).await.ok()?;
        // A browser follows a redirect itself, and says only where it landed.
        query(&address(answer.header("location").unwrap_or(&answer.url))?, "list")
    }
}

fn found(found: Match) -> Option<String> {
    match found {
        Match::Found { url, .. } => Some(url),
        _ => None,
    }
}
