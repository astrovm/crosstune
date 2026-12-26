//! What Crosstune knows of a song, or of another item a link is to.

use crate::names::album_of_instrumentals;
use crate::services::ItemType;

/// A song, as a service, a player or a video names it, or an album, an artist or a playlist. The artist is blank for artists
/// and playlists.
#[derive(Clone, Debug, Default, PartialEq, Eq)]
pub struct Song {
    pub title: String,
    pub artist: String,
    pub item: ItemType,
    /// Cover art, a thumbnail or an artist's picture, when the service gives one.
    pub artwork: Option<String>,
    /// A list's songs, as far as its service shows them without signing in.
    pub tracks: Vec<Song>,
    /// How many songs a list has, when its service says and lists fewer of them.
    pub track_count: Option<u64>,
    /// A list's song on its own service, which some covers are looked up by.
    pub url: Option<String>,
    /// How long it lasts, when its service or the app playing it says, to tell its versions apart.
    pub length_ms: Option<u64>,
    /// How long it lasts where it was heard or opened, when the app playing it says nothing: enough to tell apart timed copies
    /// of its takes, but not to say this recording is that one.
    pub heard_length_ms: Option<u64>,
    /// The playing app's recording, when it identifies it.
    pub recording_id: Option<String>,
    /// What an app plays with no song named: had only by its app, by what it's called there, never as a song by its name.
    /// Never kept or sent anywhere.
    pub unnamed: bool,
    pub album: Option<String>,
    /// Whether it's the explicit edition, when its service says: an explicit and a clean one go by one name.
    pub explicit: Option<bool>,
    /// Whether the link says its edition but it couldn't be read: no answer yet, unlike a service that doesn't say.
    pub edition_unread: bool,
    /// The recording's code.
    pub isrc: Option<String>,
    /// An album's barcode: the edition itself, which TIDAL looks up.
    pub upc: Option<String>,
    /// An album's kind of release, as Deezer names them: album, single, ep or compile.
    pub release_type: Option<String>,
    /// The app that plays it, by package, when it was named by what that app says. Never sent anywhere.
    pub played_by: Option<String>,
}

impl Song {
    #[must_use]
    pub fn new(title: &str, artist: &str) -> Self {
        Self { title: title.to_string(), artist: artist.to_string(), ..Self::default() }
    }

    /// An item of another kind.
    #[must_use]
    pub fn of(item: ItemType, title: &str, artist: &str) -> Self {
        Self { item, ..Self::new(title, artist) }
    }

    /// Its album, when that's one of instrumentals.
    #[must_use]
    pub fn instrumental_album(&self) -> Option<&str> {
        self.album.as_deref().filter(|album| album_of_instrumentals(album))
    }

    /// Which song this is on a screen, to keep what was done for it until another comes: all of it but its cover, which can
    /// come later for the same song.
    #[must_use]
    pub fn is_same_as(&self, other: &Self) -> bool {
        *self == Self { artwork: self.artwork.clone(), ..other.clone() }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn a_song_is_the_same_whatever_its_cover() {
        let song = Song { album: Some("Album".to_string()), ..Song::new("Song", "Band") };
        assert!(song.is_same_as(&Song { artwork: Some("cover.jpg".to_string()), ..song.clone() }));
        assert!(!song.is_same_as(&Song::new("Song", "Band")));
    }
}
