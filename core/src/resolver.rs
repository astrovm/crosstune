//! Reads an item's name and artist from its service, using official endpoints that need no key where they exist, YouTube's and
//! SoundCloud's oEmbed, iTunes' lookup and Deezer's API, and what a public page says of itself otherwise.

use crate::Song;
use crate::apis::{Apis, soundcloud_track};
use crate::json::{self, Json};
use crate::links::{Input, Link, from_page, from_url, google_song, search_by_name};
use crate::pages::{self, Failure, spotify_embed_url};
use crate::presto;
use crate::services::{ItemType, Service};
use crate::song::list_of;
use crate::text::is_blank;
use crate::web::{address, asking};
use crate::web_access::{Answer, Outside, Request, Trouble};
use crate::youtube_music;
use serde_json::Value;
use std::borrow::Cow;
use std::sync::Arc;

/// An item read from its service.
#[derive(Clone, Debug, PartialEq, Eq)]
pub struct Resolved {
    /// Its link, or none for a song known by name alone.
    pub link: Option<Link>,
    /// Its address, or a search for a song known by name.
    pub url: String,
    pub song: Song,
}

impl Resolved {
    /// Its address in the service it's from, when that's known.
    #[must_use]
    pub fn original(&self) -> Option<&str> {
        self.link.as_ref().map(|link| link.url.as_str())
    }
}

/// Why an item couldn't be read, and which, when that much is known.
#[derive(Clone, Debug, PartialEq, Eq)]
pub struct Unresolved {
    pub failure: Failure,
    pub link: Option<Link>,
}

impl From<Trouble> for Failure {
    fn from(trouble: Trouble) -> Self {
        match trouble {
            Trouble::Network | Trouble::Refused(_) | Trouble::Said(_) | Trouble::Unhelped => Self::Network,
            Trouble::Unreadable => Self::MetadataUnavailable,
        }
    }
}

impl From<Failure> for Unresolved {
    fn from(failure: Failure) -> Self {
        Self { failure, link: None }
    }
}

/// What a short link leads to: an item to read, or a song known by name alone.
enum Landed {
    On(Link),
    ByName(Box<Resolved>),
}

pub struct Resolver {
    outside: Arc<dyn Outside>,
    apis: Arc<Apis>,
}

impl Resolver {
    #[must_use]
    pub fn new(outside: Arc<dyn Outside>, country: &str) -> Self {
        let apis = Arc::new(Apis::new(outside.clone(), country));
        Self { outside, apis }
    }

    /// The item a text points at.
    ///
    /// # Errors
    ///
    /// When it's not one, or its service doesn't say what it is.
    pub async fn resolve(&self, input: &Input) -> Result<Resolved, Unresolved> {
        match input {
            Input::Link(link) => self.link(link).await,
            Input::ShortLink(url) => match self.short_link(url).await? {
                Landed::On(link) => self.link(&link).await,
                Landed::ByName(found) => Ok(*found),
            },
            Input::ShazamTrack(key) => self.shazam_track(key).await,
            Input::Song { url, song } => Ok(by_name(url.clone(), (**song).clone())),
        }
    }

    async fn fetch(&self, url: &str) -> Result<Answer, Failure> {
        Ok(self.outside.send(Request::get(url)).await?)
    }

    /// The item a short link leads to, or none when it can't be told or leads elsewhere.
    pub async fn follow(&self, url: &str) -> Option<Link> {
        match self.short_link(url).await {
            Ok(Landed::On(link)) => Some(link),
            _ => None,
        }
    }

    async fn short_link(&self, url: &str) -> Result<Landed, Failure> {
        let answer = self.fetch(url).await?;
        let landed = address(&answer.url);
        // A shared Google result leads to a search for it, which names the song.
        if let Some(Input::Song { url, song }) = landed.as_ref().and_then(google_song) {
            return Ok(Landed::ByName(Box::new(by_name(url, *song))));
        }
        let link = landed.as_ref().and_then(from_url).or_else(|| from_page(&answer.body));
        link.map(Landed::On).ok_or_else(|| http_failure(&answer, true).unwrap_or(Failure::InvalidUrl))
    }

    /// An older Shazam link's song, from Shazam's public API. It opens as the song on Apple Music, like newer Shazam links, or
    /// else by its name.
    async fn shazam_track(&self, key: &str) -> Result<Resolved, Unresolved> {
        let answer = self.fetch(&format!("https://cdn.shazam.com/discovery/v5/en-US/US/web/-/track/{key}")).await?;
        if let Some(failure) = http_failure(&answer, true) {
            return Err(failure.into());
        }
        // It answers an unknown key with no content.
        if answer.body.chars().all(is_blank) {
            return Err(Failure::NotFound.into());
        }
        let track = json::read(&answer.body).filter(Value::is_object).ok_or(Failure::MetadataUnavailable)?;
        let id = track.text("trackadamid");
        if !id.is_empty() {
            let link = Link::new(Service::AppleMusic, ItemType::Track, &id, format!("https://music.apple.com/us/song/{id}"));
            return self.link(&Link { region: Some("us".to_string()), ..link }).await;
        }
        let title = track.filled("title").ok_or(Failure::MetadataUnavailable)?;
        let cover = Some(track["images"].text("coverart")).filter(|cover| !cover.is_empty());
        let song = Song { artwork: cover, ..Song::new(title, &track.text("subtitle")) };
        Ok(by_name(search_by_name(&song), song))
    }

    async fn link(&self, link: &Link) -> Result<Resolved, Unresolved> {
        let song = self.read(link).await.map_err(|failure| Unresolved { failure, link: Some(link.clone()) })?;
        let song = if link.item == ItemType::Album { with_its_album(song) } else { song };
        Ok(Resolved { link: Some(link.clone()), url: link.url.clone(), song })
    }

    async fn read(&self, link: &Link) -> Result<Song, Failure> {
        let (service, item) = (link.service, link.item);
        if service == Service::YoutubeMusic && matches!(item, ItemType::Album | ItemType::Artist) {
            let page = self.youtube_music(youtube_music::BROWSE_URL, "browseId", &link.id).await;
            return page.and_then(|page| pages::youtube_music_page(&page, item)).ok_or(Failure::MetadataUnavailable);
        }
        // Spotify's own page shows a browser an empty player.
        let is_embed = service == Service::Spotify && self.outside.is_browser();
        let url = if is_embed { spotify_embed_url(item, &link.id) } else { metadata_url(link) };
        let answer = self.fetch(&url).await?;
        if matches!(answer.status, 401 | 403)
            && let Some(song) = self.refused(link).await
        {
            return Ok(song);
        }
        if let Some(failure) = http_failure(&answer, asks_oembed(link)) {
            return Err(failure);
        }
        let song = if is_embed { pages::spotify_embed(&answer.body, item) } else { read_answer(link, &answer.body)? };
        // iTunes' lookup says a missing item by an empty answer.
        let is_lookup = service == Service::AppleMusic && item != ItemType::Playlist;
        let song = song.ok_or(if is_lookup { Failure::NotFound } else { Failure::MetadataUnavailable })?;
        Ok(self.with_tracks(link, song, &answer.body).await)
    }

    /// A video or an upload its owner keeps from being shown elsewhere, as many labels' are, has no oEmbed, but YouTube Music's
    /// and SoundCloud's own APIs still say what it is.
    async fn refused(&self, link: &Link) -> Option<Song> {
        match (link.service, link.item) {
            (Service::Youtube | Service::YoutubeMusic, ItemType::Track) => {
                let answer = self.youtube_music(youtube_music::NEXT_URL, "videoId", &link.id).await?;
                pages::youtube_music_video(&answer, &link.id)
            }
            (Service::Soundcloud, ItemType::Track) => {
                let item = self.apis.soundcloud_item(&link.url).await.ok()?;
                soundcloud_track(&item).filter(|_| item["kind"] == "track")
            }
            _ => None,
        }
    }

    async fn youtube_music(&self, url: &str, key: &str, id: &str) -> Option<Value> {
        let mut body = youtube_music::body(youtube_music::WEB, Some("en"));
        body[key] = id.into();
        let answer = self.outside.send(Request::post(url, body.to_string())).await.ok()?;
        json::read(&answer.body).filter(|read| answer.is_success() && read.is_object())
    }

    /// The songs of an album or a playlist whose page doesn't list them, from where its service's own website gets them. They're
    /// extra, so the list still shows without them when they can't be read.
    async fn with_tracks(&self, link: &Link, song: Song, page: &str) -> Song {
        if !matches!(link.item, ItemType::Album | ItemType::Playlist) {
            return song;
        }
        let mut song = song;
        let tracks = match link.service {
            Service::Spotify => {
                let is_album = link.item == ItemType::Album;
                song.explicit = None;
                // An album's edition, which only its songs say: unread until its embed page is.
                song.edition_unread = is_album;
                // A browser has read its embed page already, and no other.
                let is_embed = self.outside.is_browser();
                let embed = if is_embed {
                    Ok(Some(Cow::Borrowed(page)))
                } else {
                    let answer = self.fetch(&spotify_embed_url(link.item, &link.id)).await;
                    answer.map(|answer| answer.is_success().then_some(Cow::Owned(answer.body)))
                };
                match embed {
                    Ok(Some(embed)) => {
                        // Against how many songs its page says it has, as a cut list of only clean ones isn't a clean album.
                        if is_album {
                            let count = if is_embed { pages::spotify_embed_songs(page) } else { pages::spotify_album_songs(page) };
                            song.explicit = pages::spotify_embed_explicit(&embed, count);
                        }
                        song.edition_unread &= pages::is_spotify_data_broken(&embed);
                        let tracks = pages::spotify_track_list(&embed);
                        // A playlist's own page has its first songs' covers.
                        let covers = if is_album { Default::default() } else { pages::spotify_covers(page) };
                        let covered = |track: Song| {
                            let cover = track.url.as_ref().and_then(|url| covers.get(url)).cloned();
                            Song { artwork: cover.or(track.artwork.clone()), ..track }
                        };
                        Ok(list_of(tracks.unwrap_or_default().into_iter().map(covered)))
                    }
                    Ok(None) => Ok(Vec::new()),
                    Err(_) => Err(Trouble::Network),
                }
            }
            Service::Tidal => self.apis.tidal_tracks(link.item, &link.id).await,
            Service::Soundcloud => self.apis.soundcloud_tracks(&link.url).await,
            Service::Audiomack => self.apis.audiomack_tracks(link.item, &link.id).await,
            Service::PrestoMusic => self.apis.presto_tracks(&link.id, &song).await,
            _ => return song,
        };
        song.tracks = tracks.unwrap_or_default();
        let listed = u64::try_from(song.tracks.len()).unwrap_or(u64::MAX);
        song.track_count = song.track_count.filter(|count| *count > listed);
        song
    }
}

/// An album with its name on each song its service says none of: picked from it, "Song" on "Hits (Live)" isn't the studio's.
fn with_its_album(mut album: Song) -> Song {
    let named = |song: Song| match song.album {
        Some(name) if !name.chars().all(is_blank) => Song { album: Some(name), ..song },
        _ => Song { album: Some(album.title.clone()), ..song },
    };
    album.tracks = list_of(std::mem::take(&mut album.tracks).into_iter().map(named));
    album
}

fn by_name(url: String, song: Song) -> Resolved {
    Resolved { link: None, url, song }
}

fn oembed(endpoint: &str, link: &Link) -> String {
    asking(endpoint, &[("format", "json"), ("url", &link.url)])
}

/// Where a link's item is read.
fn metadata_url(link: &Link) -> String {
    match (link.service, link.item) {
        // A playlist's page lists its videos; YouTube Music's own pages don't, but share its lists.
        (Service::Youtube | Service::YoutubeMusic, ItemType::Playlist) => format!("https://www.youtube.com/playlist?list={}", link.id),
        (Service::Youtube | Service::YoutubeMusic, _) => oembed("https://www.youtube.com/oembed", link),
        (Service::Soundcloud, _) => oembed("https://soundcloud.com/oembed", link),
        (Service::Audiomack, _) => oembed("https://audiomack.com/oembed", link),
        (Service::AppleMusic, ItemType::Track | ItemType::Album | ItemType::Artist) => {
            let mut asked = vec![("id", link.id.as_str()), ("country", link.region.as_deref().unwrap_or("us"))];
            // An album's songs come with it.
            if link.item == ItemType::Album {
                asked.push(("entity", "song"));
            }
            asking("https://itunes.apple.com/lookup", &asked)
        }
        (Service::Deezer, item) => format!("https://api.deezer.com/{}/{}", item.path(), link.id),
        // Its website asks a browser to prove it's one; the API behind its app doesn't.
        (Service::PrestoMusic, _) => format!("{}/album/{}", presto::API, link.id),
        _ => link.url.clone(),
    }
}

/// Whether a link's item is read by oEmbed, which turns away what's private.
fn asks_oembed(link: &Link) -> bool {
    match link.service {
        Service::Youtube | Service::YoutubeMusic => link.item != ItemType::Playlist,
        Service::Soundcloud | Service::Audiomack => true,
        _ => false,
    }
}

fn read_answer(link: &Link, body: &str) -> Result<Option<Song>, Failure> {
    let item = link.item;
    let answer = || json::read(body).filter(Value::is_object).ok_or(Failure::MetadataUnavailable);
    Ok(match link.service {
        Service::Spotify => pages::spotify(body, item),
        Service::Youtube | Service::YoutubeMusic if item == ItemType::Playlist => pages::youtube_playlist(body),
        Service::Youtube | Service::YoutubeMusic => pages::youtube(&answer()?),
        Service::AppleMusic if item == ItemType::Playlist => pages::apple_playlist(body),
        Service::AppleMusic => pages::apple_music(&answer()?, item),
        Service::Deezer => {
            // Deezer reports errors, such as a missing item or its rate limit, inside a successful answer.
            let answer = answer()?;
            if let Some(failure) = pages::deezer_error(&answer) {
                return Err(failure);
            }
            pages::deezer(&answer, item)
        }
        Service::Tidal => pages::tidal(body, item),
        Service::Soundcloud => pages::soundcloud(&answer()?, item),
        Service::Audiomack => pages::audiomack(&answer()?, item),
        Service::PrestoMusic => presto::album(&answer()?),
        // Amazon Music and Qobuz are never a source.
        Service::Bandcamp | Service::AmazonMusic | Service::Qobuz => pages::bandcamp(body, item),
    })
}

/// Error pages still say something of themselves, so an answer that isn't a success fails before it's read. Turned away, an
/// oEmbed endpoint means it's private; a page means the service won't answer, which says nothing about the song.
fn http_failure(answer: &Answer, is_private_when_refused: bool) -> Option<Failure> {
    Some(match answer.status {
        200..=299 => return None,
        404 | 410 => Failure::NotFound,
        401 | 403 if is_private_when_refused => Failure::NotFound,
        401 | 403 | 500.. => Failure::ServiceUnavailable,
        429 => Failure::RateLimited,
        _ => Failure::MetadataUnavailable,
    })
}

#[cfg(test)]
mod recorded;

#[cfg(test)]
mod tests;
