//! What a player says it plays, and what every desktop system's players have in common.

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
    pub duration_ms: Option<u64>,
    /// Where it was when it was asked, None when it doesn't say.
    pub position_ms: Option<u64>,
    pub playing: bool,
    /// How fast it plays, 1 as it was recorded, None when it doesn't say.
    pub speed: Option<f64>,
    /// An ad the player marks as such.
    pub ad: bool,
    pub can: Can,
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
