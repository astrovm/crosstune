//! Finds a direct link to the same song, album or artist on another service, with the searches that need no account: Apple's
//! iTunes Search API and Deezer's public API, plus the search behind Bandcamp's, YouTube Music's, TIDAL's, SoundCloud's,
//! Audiomack's and Presto Music's own sites, and Qobuz's store pages, which have no documented API. With any failure or
//! uncertain match there's none, so whoever asked falls back to a search.

mod apple;
mod covers;
mod judge;
mod memory;
mod queue;
#[cfg(test)]
mod recorded;
mod recordings;
mod rows;
mod same;
mod scripts;
mod search;
mod songs;
mod spotify;
mod stores;
#[cfg(test)]
mod tests;
mod tidal;
mod videos;
mod youtube;

use crate::Song;
use crate::apis::Apis;
use crate::kept::Shelf;
use crate::links::{Link, link_for};
use crate::pages::music_video_type;
use crate::services::{ItemType, Service};
use crate::web_access::{Outside, Shared, Trouble, Waiting};
use crate::youtube_music;
use memory::{Looked, Memory, Saved};
use search::{Search, is_rate_limited};
use serde_json::json;
use std::sync::{Arc, Mutex, MutexGuard, PoisonError};
use youtube::Unsettled;

pub use memory::{Lookup, Match, Retry};
pub use queue::Queue;
pub(crate) use same::{album_key as album_name_key, are_credits_in_one_script as are_in_one_script, signs_alone};
pub use search::Waits;
pub use stores::Found;

/// Songs (ATV), official music videos (OMV) and labels' uploads; UGC and podcasts aren't music.
const MUSIC_VIDEOS: [&str; 3] = ["ATV", "OMV", "OFFICIAL_SOURCE_MUSIC"];
const PLAYER_URL: &str = "https://www.youtube.com/youtubei/v1/player?prettyPrint=false";
const PLAYER_VERSION: &str = "2.20240101.00.00";

/// How rows are matched, so what was found another way is looked for again: a fix that changes what a lookup finds must go
/// past every kind's own version, or the answers kept at those stay.
mod versions {
    /// The latest that applies to every kind of answer.
    pub(super) const BASE: u32 = 32;
    /// Every service's songs: the take the link's album says it is, "Song" on "Hits (Live)", not the studio song of the name.
    pub(super) const SONG: u32 = 40;
    pub(super) const BARCODE_ALBUM: u32 = 35;
    pub(super) const APPLE_ALBUM: u32 = 36;
}

/// Whoever knows more than the services say.
pub trait Guide: Shared {
    /// The one of `rows`, a service's search results as "title | details", that is the song, by its index, or none. A row left
    /// blank is none to pick. `videos` says they're videos anyone put up. Asked last, when nothing matches by name.
    fn pick<'a>(&'a self, song: &'a Song, rows: &'a [String], videos: bool) -> Waiting<'a, Option<usize>>;

    /// A Japanese text as it's typed in Latin letters.
    fn japanese(&self, text: &str) -> String {
        crate::kana::romaji(text)
    }

    /// Whether it can tell how Chinese is said.
    fn reads_chinese(&self) -> bool {
        false
    }

    /// How a text's Chinese is said, "晴天" as "qing tian", or none when it has none or that can't be told.
    fn pinyin(&self, _text: &str) -> Option<String> {
        None
    }
}

/// An artist another catalogue keeps a page as.
#[derive(Clone, Debug, PartialEq, Eq)]
pub struct LinkedArtist {
    pub name: String,
    /// The codes of recordings by them alone.
    pub isrcs: Vec<String>,
}

/// An open catalogue of who is who, as MusicBrainz is.
pub trait Directory: Shared {
    /// A Spotify artist's ID by their name.
    fn spotify_artist<'a>(&'a self, name: &'a str) -> Waiting<'a, Result<Option<String>, Trouble>>;
    /// Every name of one artist, or none when who it is can't be told.
    fn artist_aliases<'a>(&'a self, name: &'a str) -> Waiting<'a, Option<Vec<String>>>;
    /// The artist whose own page on another service a link is.
    fn linked_artist<'a>(&'a self, link: &'a Link) -> Waiting<'a, Result<Option<LinkedArtist>, Trouble>>;
    /// The ID of a Spotify album known to have the link's recording.
    fn spotify_album<'a>(&'a self, song: &'a Song) -> Waiting<'a, Result<Option<String>, Trouble>>;
}

/// Whether Crosstune can look an item up in a service itself. A playlist is someone's own, and is never anywhere else.
/// Spotify songs are found through ListenBrainz, YouTube only opens the songs found on YouTube Music, Qobuz's artists aren't told
/// apart, and Presto Music only lists albums.
#[must_use]
pub fn can_match(target: Service, item: ItemType) -> bool {
    match target {
        Service::PrestoMusic => item == ItemType::Album,
        Service::Qobuz => matches!(item, ItemType::Album | ItemType::Track),
        Service::Spotify | Service::Youtube => item == ItemType::Track,
        Service::AmazonMusic => false,
        _ => item != ItemType::Playlist,
    }
}

/// Whether an item not being on a service is worth saying, rather than searching for it: a song or album that could have been
/// matched, or a playlist whose songs aren't known, which is someone's own. On Bandcamp, SoundCloud and Audiomack only the
/// artist's own page or a verified account counts, ListenBrainz doesn't know every Spotify song, TIDAL is looked up by the codes
/// Deezer gives, and Presto Music may find more than one edition of an album: there a song not found may still be.
#[must_use]
pub fn can_be_missing(target: Service, song: &Song) -> bool {
    let is_partly_known = matches!(
        target,
        Service::Bandcamp | Service::Soundcloud | Service::Audiomack | Service::Spotify | Service::Tidal | Service::PrestoMusic
    );
    can_match(target, song.item) && !is_partly_known || song.item == ItemType::Playlist && song.tracks.is_empty()
}

fn is_youtube(target: Option<Service>) -> bool {
    matches!(target, Some(Service::YoutubeMusic | Service::Youtube))
}

/// Whether an album's edition on `target` is told by the Apple Music album the link is.
fn checks_apple_album(link: Option<&Link>, target: Option<Service>) -> bool {
    matches!(target, Some(Service::Deezer | Service::Tidal))
        && link.is_some_and(|link| link.service == Service::AppleMusic && link.item == ItemType::Album)
}

/// The latest rule that applies to what was found for an item on a service.
#[must_use]
pub fn match_version(target: Option<Service>, item: ItemType, link: Option<&Link>) -> u32 {
    match (target, item) {
        _ if checks_apple_album(link, target) => versions::APPLE_ALBUM,
        (Some(Service::Tidal), ItemType::Album) => versions::BARCODE_ALBUM,
        (Some(_), ItemType::Track) => versions::SONG,
        _ => versions::BASE,
    }
}

/// Whether a link's edition is still to be read: TIDAL needs it, as does Deezer for an Apple album. While its service is down,
/// an old match may open the wrong edition, and a new one would save that mistake after the service recovers.
#[must_use]
pub fn waits_for_edition(target: Service, song: &Song, link: Option<&Link>) -> bool {
    song.edition_unread && (target == Service::Tidal || checks_apple_album(link, Some(target)))
}

/// A search's answer: what it found, or else, on YouTube, the songs and videos it turned up to pick from.
#[derive(Default)]
struct Answer {
    url: Option<String>,
    /// What's left to try with it not found.
    left: Option<Box<Unsettled>>,
    /// A store that could have named the song failed, so none found is no answer.
    is_unsure: bool,
    /// Whether what's found is only for now, as a store that could have named the song better failed.
    is_provisional: bool,
    waits_for_names: bool,
    artist_video: Option<String>,
    /// Whether it's the audio recording a source says, over a saved video.
    is_audio: bool,
}

impl Answer {
    fn of(url: Option<String>) -> Self {
        Self { url, ..Self::default() }
    }
}

/// How a song is looked for.
#[derive(Clone, Copy, Default)]
struct How<'a> {
    /// By the first song by the same artist whose title has all the words of the other's, as a title written in another script
    /// or a classical work's long name.
    loosely: bool,
    /// Asked again when a search failed or timed out, for a queue, where one song in fifty must not be lost to a slow moment.
    /// An answer of "none" is final.
    again: bool,
    /// The Apple Music album whose edition is wanted.
    apple: Option<&'a Link>,
}

pub struct Matcher {
    search: Search,
    /// How long a song looked for and not found stays not found, so it isn't looked for again each time it's opened.
    missing_for_ms: u64,
    memory: Mutex<Memory>,
}

impl Matcher {
    /// `country` is the user's, two letters.
    #[must_use]
    pub fn new(outside: Arc<dyn Outside>, guide: Arc<dyn Guide>, directory: Arc<dyn Directory>, country: &str) -> Self {
        let apis = Apis::new(outside.clone(), country);
        let country = Some(country).filter(|country| country.chars().count() == 2).map(str::to_string);
        let search = Search { outside, apis, guide, directory, country, waits: Waits::default() };
        Self { search, missing_for_ms: 0, memory: Mutex::default() }
    }

    #[must_use]
    pub fn waiting(mut self, waits: Waits) -> Self {
        self.search.waits = waits;
        self
    }

    /// Remembers what's found on a shelf, and for so long what isn't.
    #[must_use]
    pub fn remembering(mut self, shelf: Option<Arc<dyn Shelf>>, missing_for_ms: u64) -> Self {
        self.memory = Mutex::new(Memory::on(shelf, self.search.date()));
        self.missing_for_ms = missing_for_ms;
        self
    }

    fn memory(&self) -> MutexGuard<'_, Memory> {
        self.memory.lock().unwrap_or_else(PoisonError::into_inner)
    }

    /// What a service has for a song, telling one that isn't there from one that couldn't be looked for. `link` is what was
    /// opened, when it was a link. `retry` is what an earlier lookup said to try again with, and the address it found, kept by
    /// whoever asks in case what's remembered was cleared.
    pub async fn lookup(&self, target: Service, song: &Song, retry: Option<(Retry, Option<&str>)>, link: Option<&Link>) -> Lookup {
        let previous = retry.map(|(retry, url)| Saved { url: url.map(str::to_string), retry: Some(retry) });
        // An artist's link is kept with the artist on its way to TIDAL, which finds a Deezer artist by the link's own songs, and
        // another service's through MusicBrainz when Deezer doesn't settle who: Deezer has other artists of most names, as the
        // band Low's. Only there: a song or an album has its own code, and other apps look for the name.
        let artist = link.filter(|link| target == Service::Tidal && link.item == ItemType::Artist);
        let linked = artist.map(|link| Song { url: Some(link.url.clone()), ..song.clone() });
        self.look_for(target, linked.as_ref().unwrap_or(song), previous, link, false).await
    }

    /// The same for a list, where a short outage needn't cost a song. Both tries share one deadline.
    pub async fn lookup_for_list(&self, target: Service, song: &Song) -> Match {
        if target != Service::Spotify {
            return self.lookup(target, song, None, None).await.found;
        }
        let found = self.search.within(self.search.waits.search_ms, self.look_for(target, song, None, None, true)).await;
        found.map_or(Match::Failed, |lookup| lookup.found)
    }

    async fn look_for(&self, target: Service, song: &Song, previous: Option<Saved>, link: Option<&Link>, again: bool) -> Lookup {
        // A playlist whose songs aren't known may be an album put up as one, as a SoundCloud set, so it's found as that album,
        // by the same artist, or not at all. Presto only looks up album links.
        let is_set = target != Service::PrestoMusic && song.item == ItemType::Playlist && song.tracks.is_empty();
        let album = is_set.then(|| Song { item: ItemType::Album, ..song.clone() });
        let song = album.as_ref().unwrap_or(song);
        // Other apps need an account to search, so there's nothing to look up or remember.
        if !can_match(target, song.item) {
            return Match::Missing.into();
        }
        if waits_for_edition(target, song, link) {
            return Match::Failed.into();
        }
        let key = memory::key("find", Some(target), song, link);
        let how = How { again, apple: link.filter(|_| checks_apple_album(link, Some(target))), ..How::default() };
        self.remembered(&key, previous, self.look_up(target, song, how)).await
    }

    /// What was found before, or `look_up`'s answer, which is kept when it found something, and for a while when it didn't.
    async fn remembered(&self, key: &str, previous: Option<Saved>, look_up: impl Future<Output = Looked>) -> Lookup {
        let before = match self.memory().before(key, previous, self.missing_for_ms, self.search.date()) {
            Ok(lookup) => return lookup,
            Err(before) => before,
        };
        let looked = look_up.await;
        self.memory().after(key, before, looked, self.search.date())
    }

    async fn look_up(&self, target: Service, song: &Song, how: How<'_>) -> Looked {
        let ms = self.try_ms(target, song);
        // A second try for a Spotify list has the same deadline as the first.
        let last_call = self.search.last_call(ms);
        for _ in 0..=u8::from(how.again) {
            if let Some(looked) = self.look_up_once(ms, target, song, how, last_call).await {
                return looked;
            }
        }
        Match::Failed.into()
    }

    /// One search: none when it failed or timed out, which is no answer.
    async fn look_up_once(&self, ms: u64, target: Service, song: &Song, how: How<'_>, last_call: u64) -> Option<Looked> {
        let search = &self.search;
        let start = search.now();
        let answer = match search.within(ms, search.find_on(target, song, how, last_call)).await? {
            Ok(answer) => answer,
            // The service has nothing under what's known, but MusicBrainz or another store may know more in a while.
            Err(Trouble::Unhelped) => return Some(Looked { is_unsure: true, ..Match::Missing.into() }),
            // A queue must leave a rate-limited service alone, even when there's time to try again.
            Err(trouble) => return is_rate_limited(trouble).then(|| Match::Failed.into()),
        };
        let watch = youtube::watch_url(target);
        let found = |url: String| Match::Found { url, is_lasting: !answer.is_provisional };
        let found = match (answer.url, &answer.left) {
            (Some(url), _) => found(url),
            (None, None) => Match::Missing,
            (None, Some(left)) => {
                // A stalled localized search spends only what's left of the search time and doesn't lose the picker.
                let time_left = (start + ms).saturating_sub(search.now());
                match search.within(time_left, search.localized(song, left)).await.flatten() {
                    Some(id) => found(format!("{watch}{id}")),
                    None => match search.within(search.waits.pick_ms, search.picked(song, left)).await {
                        Some(picked) => picked.map_or(Match::Missing, |id| found(format!("{watch}{id}"))),
                        None => Match::Failed,
                    },
                }
            }
        };
        if found == Match::Missing && answer.is_unsure {
            let without_help = if search.waits.help_ms.is_some() { Match::Missing } else { Match::Failed };
            return Some(Looked { is_unsure: true, ..without_help.into() });
        }
        Some(Looked {
            found,
            is_unsure: answer.is_provisional,
            waits_for_names: answer.waits_for_names,
            artist_video: answer.artist_video,
            is_audio: answer.is_audio,
        })
    }

    /// How long one try has: more for an artist on TIDAL whose link MusicBrainz may be asked about, as a busy MusicBrainz is
    /// asked again after up to 7.7 s of waits.
    fn try_ms(&self, target: Service, song: &Song) -> u64 {
        let ms = self.search.waits.search_ms;
        let link = song.url.as_deref().filter(|_| target == Service::Tidal && song.item == ItemType::Artist).and_then(link_for);
        let is_linked = link.is_some_and(|link| !crate::musicbrainz::artist_pages(&link).is_empty());
        if is_linked { ms * tidal::LINKED_ARTIST_FIFTHS / 5 } else { ms }
    }

    /// Whether a YouTube video is music: a song or an official music video, as YouTube Music counts them, or someone's own
    /// upload they put under Music, like a concert they filmed; not a tutorial or a vlog. None when it can't be told.
    pub async fn is_music_video(&self, id: &str) -> Option<bool> {
        let search = &self.search;
        let asked = async {
            let mut body = youtube_music::body(youtube_music::WEB, None);
            body["videoId"] = id.into();
            let kind = music_video_type(&search.post(youtube_music::NEXT_URL, &body).await.ok()?)?;
            if MUSIC_VIDEOS.contains(&kind.as_str()) {
                return Some(true);
            }
            let body = json!({"context": {"client": {"clientName": "WEB", "clientVersion": PLAYER_VERSION}}, "videoId": id});
            let video = search.post(PLAYER_URL, &body).await.ok()?;
            Some(video["microformat"]["playerMicroformatRenderer"]["category"] == "Music")
        };
        search.within(search.waits.search_ms, asked).await.flatten()
    }
}

impl Search {
    async fn find_on(&self, target: Service, song: &Song, how: How<'_>, last_call: u64) -> Result<Answer, Trouble> {
        let url = match target {
            Service::AppleMusic => self.on_apple_music(song, false).await?.map(|found| found.url),
            Service::Deezer => self.on_deezer(song, how.apple, last_call).await?,
            Service::Bandcamp => self.on_bandcamp(song).await?,
            Service::Tidal => self.on_tidal(song, how.apple, last_call).await?,
            Service::Spotify => return self.on_spotify(song, last_call, how.again).await,
            Service::Soundcloud => self.on_soundcloud(song).await?,
            Service::Audiomack => self.on_audiomack(song).await?,
            Service::PrestoMusic => self.on_presto(song).await?,
            Service::Qobuz => self.on_qobuz(song).await?,
            Service::YoutubeMusic | Service::Youtube => return self.on_youtube(target, song, how.loosely, last_call).await,
            Service::AmazonMusic => None,
        };
        Ok(Answer::of(url))
    }
}
