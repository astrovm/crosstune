//! What a player says it plays, and what every desktop system's players have in common.

use crate::Error;
use std::time::Duration;

/// Something a player on this computer says it plays, as it says it.
#[derive(Clone, Debug, Default, PartialEq)]
pub struct Session {
    /// The player, the same for as long as it runs, e.g. "org.mpris.MediaPlayer2.spotify" or "apple-music".
    pub id: String,
    /// The player's name as people know it, e.g. "Spotify".
    pub app: String,
    /// Whether it's a web browser, whose title can be any page's video.
    pub browser: bool,
    pub title: String,
    pub artist: String,
    pub album: String,
    /// The page or track playing, when the player says.
    pub url: Option<String>,
    /// What the player calls its track, no other one's, when it says.
    pub track: Option<String>,
    pub duration_ms: Option<u64>,
    /// Where it was when it was asked, None when it doesn't say.
    pub position_ms: Option<u64>,
    pub playing: bool,
    /// How fast it plays, 1 as it was recorded, None when it doesn't say.
    pub speed: Option<f64>,
    /// An ad the player marks as such.
    pub ad: bool,
    pub can: Can,
    /// This as its player says it, when some of it is what another says of the same playback.
    pub itself: Option<Box<Session>>,
}

/// A player that leaves this many looks in a row unanswered is hung. A busy one can miss one or two, and is taken to go on as it was.
pub const HUNG: u32 = 3;

/// How much a player can take off or add to a length by saying it in whole seconds at one time and not at another.
const ROUNDED_MS: u64 = 1_000;

impl Session {
    /// Whether this, what a player says now, is of the song it said [before]. It can say only later what it left out at first, but
    /// two songs of one name are told apart by anything else it says of both.
    pub fn is_still(&self, before: &Session) -> bool {
        let lengths = self.duration_ms.zip(before.duration_ms);
        self.is_named_as(before)
            && lengths.is_none_or(|(now, before)| now.abs_diff(before) <= ROUNDED_MS)
    }

    /// The same by all but the length, which grows while a page plays what it hasn't loaded whole.
    pub(crate) fn is_named_as(&self, before: &Session) -> bool {
        let named = |session: &Session| {
            (
                session.id.clone(),
                session.title.clone(),
                session.artist.clone(),
                session.ad,
            )
        };
        let album =
            |session: &Session| Some(session.album.clone()).filter(|album| !album.is_empty());
        named(self) == named(before)
            && can_be_same(album(self), album(before))
            && can_be_same(self.track.as_ref(), before.track.as_ref())
            && can_be_same(self.url.as_ref(), before.url.as_ref())
    }

    /// This, [gone] later: where it is by then, if it plays.
    pub(crate) fn gone_on(&self, gone: Duration) -> Session {
        let gone = if self.playing {
            gone.as_millis() as f64 * self.speed.unwrap_or(1.0)
        } else {
            0.0
        };
        let position_ms = self
            .position_ms
            .map(|position| position.saturating_add(gone as u64));
        Session {
            position_ms,
            ..self.clone()
        }
    }

    /// An error unless this, what its player says now, is of the song it said [before], as a place in one song is no other's.
    pub(crate) fn or_moved_on(&self, before: &Session) -> Result<(), Error> {
        if self.is_still(before.itself.as_deref().unwrap_or(before)) {
            Ok(())
        } else {
            // With no name for it, as this can end in a log: an id can be a path in someone's own folder, and an app's name "Ann's phone".
            Err(Error::Failed("the player is at another song".into()))
        }
    }
}

/// Whether two things said can be one: they're equal, or one isn't known.
fn can_be_same<T: PartialEq>(one: Option<T>, other: Option<T>) -> bool {
    one.zip(other).is_none_or(|(one, other)| one == other)
}

/// Which of the player's buttons work now.
#[derive(Clone, Debug, Default, PartialEq)]
pub struct Can {
    /// To play when it's paused, and to pause when it plays.
    pub play: bool,
    pub next: bool,
    pub previous: bool,
    pub seek: bool,
}

#[derive(Clone, Copy, Debug, PartialEq)]
pub enum Action {
    /// Plays when it's paused, and pauses when it plays.
    Toggle,
    Next,
    Previous,
    /// Goes to this many milliseconds into the song.
    Seek(u64),
}

/// Words browsers are called by, in a name such as "Google Chrome", "firefox-esr" or "MSEdge".
#[cfg(any(not(target_os = "macos"), test))]
const BROWSERS: [&str; 22] = [
    "arc",
    "brave",
    "browser",
    "chrome",
    "chromium",
    "duckduckgo",
    "edge",
    "epiphany",
    "falkon",
    "firefox",
    "floorp",
    "konqueror",
    "librewolf",
    "midori",
    "msedge",
    "opera",
    "qtwebengine",
    "qutebrowser",
    "thorium",
    "vivaldi",
    "waterfox",
    "zen",
];

/// Whether any of [names], what a player is called by, is a browser's.
#[cfg(any(not(target_os = "macos"), test))]
pub fn is_browser(names: &[&str]) -> bool {
    names
        .iter()
        .flat_map(|name| name.split(|letter: char| !letter.is_alphanumeric()))
        .any(|word| BROWSERS.contains(&word.to_lowercase().as_str()))
}

/// Whether [id], a track's id or link, is one Spotify gives its ads.
#[cfg(any(not(windows), test))]
pub fn is_spotify_ad(id: &str) -> bool {
    id.contains("/com/spotify/ad/") || id.contains("spotify:ad:")
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn a_player_can_be_at_another_song_by_now() {
        let song = Session {
            id: r"C:\Users\Someone\VLC.exe".into(),
            app: "VLC".into(),
            title: "Song".into(),
            artist: "Artist".into(),
            album: "Album".into(),
            url: Some("https://a.b/1".into()),
            track: Some("/1".into()),
            duration_ms: Some(200_000),
            ..Session::default()
        };
        let but = |change: fn(&mut Session)| {
            let mut other = song.clone();
            change(&mut other);
            other
        };
        let same = [
            song.clone(),
            but(|now| now.duration_ms = Some(201_000)),
            but(|now| now.duration_ms = Some(199_000)),
            // It hasn't said all yet.
            but(|now| now.duration_ms = None),
            but(|now| now.album.clear()),
            but(|now| now.url = None),
            but(|now| now.track = None),
            // Where it is in the song and what it's called tell no song apart.
            but(|now| {
                now.position_ms = Some(9);
                now.playing = true;
                now.app = "Player".into();
            }),
        ];
        for now in &same {
            assert!(now.is_still(&song) && song.is_still(now), "{now:?}");
            assert_eq!(now.or_moved_on(&song), Ok(()));
        }
        let others = [
            but(|now| now.id = "b".into()),
            but(|now| now.title = "Other".into()),
            but(|now| now.artist = "Other".into()),
            but(|now| now.album = "Other".into()),
            but(|now| now.url = Some("https://a.b/2".into())),
            but(|now| now.track = Some("/2".into())),
            but(|now| now.duration_ms = Some(201_001)),
            but(|now| now.duration_ms = Some(198_999)),
            but(|now| now.ad = true),
        ];
        for now in &others {
            assert!(!now.is_still(&song) && !song.is_still(now), "{now:?}");
            assert_eq!(
                now.or_moved_on(&song),
                Err(Error::Failed("the player is at another song".into()))
            );
        }
    }

    #[test]
    fn tells_browsers_by_any_of_their_names() {
        for name in [
            "Firefox",
            "firefox-esr",
            "org.mozilla.firefox",
            "Google Chrome",
            "chromium.instance4242",
            "Brave Browser",
            "Microsoft Edge",
            "MSEdge",
            "vivaldi-stable",
            "Opera",
            "LibreWolf",
            "GNOME Web Browser",
            "TheBrowserCompany.Arc",
            "qutebrowser",
            "Thorium",
        ] {
            assert!(is_browser(&["", name]), "{name}");
        }
        for name in [
            "Spotify",
            "VLC media player",
            "Operator",
            "Edgelord Radio",
            "YouTube Music",
            "",
        ] {
            assert!(!is_browser(&[name]), "{name}");
        }
        assert!(!is_browser(&[]));
    }

    #[test]
    fn tells_spotify_ads_by_their_id() {
        assert!(is_spotify_ad("/com/spotify/ad/4a1b"));
        assert!(is_spotify_ad("spotify:ad:4a1b"));
        assert!(!is_spotify_ad("/com/spotify/track/4a1b"));
        assert!(!is_spotify_ad("spotify:track:4a1b"));
    }
}
