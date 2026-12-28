//! The music services Crosstune opens things in and reads links from.

use crate::Song;
use crate::names::{album_with_its_edition, without_edition_tag};
use crate::pattern::{Pattern, SPACES_START, pattern};
use crate::text::{is_blank, trim};
use crate::web;
use std::sync::LazyLock;

/// What a link points at.
#[derive(Clone, Copy, Debug, Default, PartialEq, Eq, Hash, PartialOrd, Ord)]
pub enum ItemType {
    #[default]
    Track,
    Album,
    Artist,
    Playlist,
}

impl ItemType {
    /// Its name in a service's own addresses: "track".
    #[must_use]
    pub fn path(self) -> &'static str {
        match self {
            Self::Track => "track",
            Self::Album => "album",
            Self::Artist => "artist",
            Self::Playlist => "playlist",
        }
    }

    /// The item an address's path names, whatever case it's in.
    #[must_use]
    pub fn from_path(path: &str) -> Option<Self> {
        [Self::Track, Self::Album, Self::Artist, Self::Playlist].into_iter().find(|item| item.path() == path.to_lowercase())
    }
}

/// A music service. Amazon Music's and Qobuz's links render with JavaScript and expose no metadata, so nothing is read from
/// them.
#[derive(Clone, Copy, Debug, PartialEq, Eq, Hash, PartialOrd, Ord)]
pub enum Service {
    Spotify,
    YoutubeMusic,
    Youtube,
    AppleMusic,
    Deezer,
    Tidal,
    Soundcloud,
    Bandcamp,
    Audiomack,
    AmazonMusic,
    Qobuz,
    /// Classical and jazz. Its search finds albums only, by what's on them too.
    PrestoMusic,
}

/// How a service's address asks for a search.
enum Search {
    Path(&'static str),
    Query(&'static str, &'static str),
}

/// A "/" and the spaces around it.
pub(crate) static SLASHES: LazyLock<Pattern> = LazyLock::new(|| pattern(&format!(r"{SPACES_START}\s*+/\s*+")));

impl Service {
    pub const ALL: [Self; 12] = [
        Self::Spotify,
        Self::YoutubeMusic,
        Self::Youtube,
        Self::AppleMusic,
        Self::Deezer,
        Self::Tidal,
        Self::Soundcloud,
        Self::Bandcamp,
        Self::Audiomack,
        Self::AmazonMusic,
        Self::Qobuz,
        Self::PrestoMusic,
    ];

    /// Its name as the app keeps it in its settings and history: "YOUTUBE_MUSIC".
    #[must_use]
    pub fn key(self) -> &'static str {
        match self {
            Self::Spotify => "SPOTIFY",
            Self::YoutubeMusic => "YOUTUBE_MUSIC",
            Self::Youtube => "YOUTUBE",
            Self::AppleMusic => "APPLE_MUSIC",
            Self::Deezer => "DEEZER",
            Self::Tidal => "TIDAL",
            Self::Soundcloud => "SOUNDCLOUD",
            Self::Bandcamp => "BANDCAMP",
            Self::Audiomack => "AUDIOMACK",
            Self::AmazonMusic => "AMAZON_MUSIC",
            Self::Qobuz => "QOBUZ",
            Self::PrestoMusic => "PRESTO_MUSIC",
        }
    }

    /// The service kept by this name.
    #[must_use]
    pub fn from_key(key: &str) -> Option<Self> {
        Self::ALL.into_iter().find(|service| service.key() == key)
    }

    /// Its own name, as it writes it.
    #[must_use]
    pub fn label(self) -> &'static str {
        match self {
            Self::Spotify => "Spotify",
            Self::YoutubeMusic => "YouTube Music",
            Self::Youtube => "YouTube",
            Self::AppleMusic => "Apple Music",
            Self::Deezer => "Deezer",
            Self::Tidal => "TIDAL",
            Self::Soundcloud => "SoundCloud",
            Self::Bandcamp => "Bandcamp",
            Self::Audiomack => "Audiomack",
            Self::AmazonMusic => "Amazon Music",
            Self::Qobuz => "Qobuz",
            Self::PrestoMusic => "Presto Music",
        }
    }

    /// Whether its links say what they are, so they can be read.
    #[must_use]
    pub fn can_be_source(self) -> bool {
        !matches!(self, Self::AmazonMusic | Self::Qobuz)
    }

    fn search(self) -> Search {
        match self {
            Self::Spotify => Search::Path("https://open.spotify.com/search"),
            Self::YoutubeMusic => Search::Query("https://music.youtube.com/search", "q"),
            Self::Youtube => Search::Query("https://www.youtube.com/results", "search_query"),
            Self::AppleMusic => Search::Query("https://music.apple.com/search", "term"),
            Self::Deezer => Search::Path("https://www.deezer.com/search"),
            Self::Tidal => Search::Query("https://listen.tidal.com/search", "q"),
            Self::Soundcloud => Search::Query("https://soundcloud.com/search", "q"),
            Self::Bandcamp => Search::Query("https://bandcamp.com/search", "q"),
            Self::Audiomack => Search::Query("https://audiomack.com/search", "q"),
            Self::AmazonMusic => Search::Path("https://music.amazon.com/search"),
            Self::Qobuz => Search::Query("https://play.qobuz.com/search", "q"),
            Self::PrestoMusic => Search::Query("https://streaming.prestomusic.com/explore/results/albums", "search"),
        }
    }

    /// Its own search page for `query`. A "/" can't be in an address's path, as services read even its "%2F" as a separator
    /// and find nothing, so it's a space, which finds the same songs.
    #[must_use]
    pub fn search_url(self, query: &str) -> String {
        match self.search() {
            Search::Path(address) => web::under(address, trim(&SLASHES.replaced(query, " "))),
            Search::Query(address, name) => web::asking(address, &[(name, query)]),
        }
    }
}

/// What to search a service for: the song without a tag that names no other recording, which some services' names leave out,
/// and then find nothing.
#[must_use]
pub fn search_query(song: &Song) -> String {
    let title = if song.item == ItemType::Album { album_with_its_edition(&song.title) } else { song.title.clone() };
    let title = without_edition_tag(&title);
    let parts = [title.as_str(), &song.artist].into_iter().filter(|part| !part.chars().all(is_blank));
    parts.collect::<Vec<_>>().join(" ")
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn each_service_is_searched_its_own_way() {
        let query = search_query(&Song::new("Back in Black (Remastered 2003)", "AC/DC"));
        assert_eq!(query, "Back in Black AC/DC");
        assert_eq!(search_query(&Song::new("Song", " ")), "Song");
        // Only an album says a remaster by words alone.
        for (item, words) in [(ItemType::Album, "Hits Band"), (ItemType::Track, "Hits Remastered 2007 Band")] {
            assert_eq!(search_query(&Song::of(item, "Hits Remastered 2007", "Band")), words);
        }
        assert_eq!(Service::Spotify.search_url(&query), "https://open.spotify.com/search/Back%20in%20Black%20AC%20DC");
        assert_eq!(Service::YoutubeMusic.search_url(&query), "https://music.youtube.com/search?q=Back%20in%20Black%20AC%2FDC");
        let hosts: std::collections::BTreeSet<_> = Service::ALL.iter().map(|service| service.search_url("x")).collect();
        assert_eq!(hosts.len(), Service::ALL.len());
        let labels: std::collections::BTreeSet<_> = Service::ALL.iter().map(|service| service.label()).collect();
        assert_eq!(labels.len(), Service::ALL.len());
    }

    #[test]
    fn a_service_and_an_item_keep_their_names() {
        assert!(Service::ALL.iter().all(|service| Service::from_key(service.key()) == Some(*service)));
        assert_eq!(Service::from_key("NAPSTER"), None);
        assert_eq!(Service::ALL.iter().filter(|service| !service.can_be_source()).count(), 2);
        assert_eq!((ItemType::from_path("Album"), ItemType::from_path("podcast")), (Some(ItemType::Album), None));
        assert_eq!([ItemType::Track, ItemType::Artist, ItemType::Playlist].map(ItemType::path), ["track", "artist", "playlist"]);
    }
}
