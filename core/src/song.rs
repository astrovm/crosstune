//! What Crosstune knows of a song, or of another item a link is to.

use crate::names::album_of_instrumentals;
use crate::room::as_many_as_fit;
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

    /// How long its names and links are, in bytes.
    fn bytes(&self) -> usize {
        [Some(&self.title), Some(&self.artist), self.artwork.as_ref(), self.url.as_ref(), self.album.as_ref()]
            .into_iter()
            .flatten()
            .map(String::len)
            .sum()
    }
}

/// A list's songs, as many as there's room for.
pub(crate) fn list_of(songs: impl IntoIterator<Item = Song>) -> Vec<Song> {
    as_many_as_fit(songs, Song::bytes)
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::{pages, presto};
    use serde_json::{Value, json};

    #[test]
    fn a_song_is_the_same_whatever_its_cover() {
        let song = Song { album: Some("Album".to_string()), ..Song::new("Song", "Band") };
        assert!(song.is_same_as(&Song { artwork: Some("cover.jpg".to_string()), ..song.clone() }));
        assert!(!song.is_same_as(&Song::new("Song", "Band")));
    }

    #[test]
    fn a_list_keeps_the_songs_there_is_room_for() {
        let mebi = "x".repeat(1024 * 1024);
        let said = || Some(mebi.clone());
        for (song, most) in [
            (Song::new(&mebi, ""), 32),
            (Song::new("", &mebi), 32),
            (Song { artwork: said(), ..Song::default() }, 32),
            (Song { url: said(), ..Song::default() }, 32),
            (Song { album: said(), ..Song::default() }, 32),
            (Song { artwork: said(), url: said(), album: said(), ..Song::new(&mebi, &mebi) }, 6),
            (Song::new("Song", "Band"), 1_000),
        ] {
            let list = list_of(std::iter::repeat_n(&song, 1_000).cloned());
            assert_eq!(list.len(), most);
            assert!(list.iter().all(|kept| *kept == song));
        }
        // One there's no room for leaves it to the rest.
        let (long, song) = (Song::new(&mebi.repeat(32), "Band"), Song::new("Song", "Band"));
        assert_eq!(list_of([song.clone(), long, song.clone()]), [song.clone(), song]);
    }

    #[test]
    fn a_presto_album_has_so_many_songs_and_musicians() {
        // The writer is told from the title when a musician has the name, so the last one read says how many are.
        let title = |musicians: usize| {
            let mut played: Vec<Value> = vec![json!({"artistName": "Someone Else"}); musicians - 1];
            played.push(json!({"artistName": "Miles Davis"}));
            let work = json!({"artistData": played, "tracks": vec![json!({"trackTitle": "Davis, M: So What"}); 501]});
            let songs = presto::tracks(&json!({"payload": {"works": [work]}}), &Song::default());
            assert_eq!(songs.len(), 500);
            songs.first().map(|song| song.artist.contains("Davis"))
        };
        assert_eq!((title(100), title(101)), (Some(true), Some(false)));
    }

    /// A credit of thousands of names, each read against thousands of words, would take minutes.
    #[test]
    fn no_ones_name_has_more_than_two_hundred_letters() {
        for (letters, is_theirs) in [(200, true), (201, false)] {
            let name = format!("Davis {}", "B".repeat(letters - 6));
            let read = |title: String, musician: &str, composer: Option<&str>| {
                let song = presto::song(&title, &[musician.to_string()], composer);
                assert_eq!((song.title == "Song", song.title == title), (is_theirs, !is_theirs), "{title} by {musician}");
                assert_eq!(song.artist, musician);
            };
            read(format!("{name}: Song"), &name, None);
            // Nor is whoever has one the writer named shortly.
            let credit = format!("D. {}: Song", "B".repeat(letters - 6));
            read(credit.clone(), &name, None);
            read(credit, "A", Some(&name));
        }
    }

    /// Songs with a letter for a name each, and what the list says once a mebibyte long.
    #[test]
    fn what_a_list_says_once_for_all_its_songs_cant_fill_the_memory() {
        let long = "x".repeat(1024 * 1024);
        let hundred = |song: Value| vec![song; 100];
        let row = json!({"musicResponsiveListItemRenderer": {"flexColumns": [{"musicResponsiveListItemFlexColumnRenderer": {"text": {"runs": [{"text": "a"}]}}}]}});
        let header = json!({"title": {"runs": [{"text": "Album"}]}, "straplineTextOne": {"runs": [{"text": long}]}});
        let youtube = json!({"header": {"musicResponsiveHeaderRenderer": header}, "rows": hundred(row)});
        let apple = [vec![json!({"collectionName": long})], hundred(json!({"wrapperType": "track", "trackName": "a"}))].concat();
        let deezer = json!({"title": long, "tracks": {"data": hundred(json!({"title": "a"}))}});
        let named = json!({"byArtist": {"name": long}, "track": {"itemListElement": hundred(json!({"item": {"name": "a"}}))}});
        let bandcamp = format!(r#"<meta property="og:title" content="Album, by Band"><script type="application/ld+json">{named}</script>"#);
        let presto = json!({"payload": {"works": [{"tracks": hundred(json!({"trackTitle": "a"}))}]}});
        let tracks = |list: Option<Song>| list.map(|list| list.tracks.len());
        assert_eq!(tracks(pages::youtube_music_page(&youtube, ItemType::Album)), Some(31));
        assert_eq!(tracks(pages::apple_music(&json!({"results": apple}), ItemType::Album)), Some(31));
        assert_eq!(tracks(pages::deezer(&deezer, ItemType::Album)), Some(31));
        assert_eq!(tracks(pages::bandcamp(&bandcamp, ItemType::Album)), Some(31));
        assert_eq!(presto::tracks(&presto, &Song { artwork: Some(long), ..Song::default() }).len(), 31);
    }
}
