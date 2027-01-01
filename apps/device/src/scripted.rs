//! What Apple Music and Spotify say on macOS, made into what the app reads. macos.rs asks them.

use crate::Error;
use crate::session::{Can, Session, is_spotify_ad};

/// The four letters Apple events name everything by, as a number.
pub const fn code(letters: &[u8; 4]) -> u32 {
    u32::from_be_bytes(*letters)
}

const PLAYING: u32 = code(b"kPSP");
pub const STOPPED: u32 = code(b"kPSS");
/// The person said no, now or before.
const NOT_PERMITTED: isize = -1743;

/// A player that can be asked, as its scripting dictionary has it.
#[derive(Debug, PartialEq)]
pub struct Scripted {
    pub id: &'static str,
    pub app: &'static str,
    pub bundle: &'static str,
    /// The suite its buttons are in.
    pub suite: u32,
    /// The property with its track's link, for the one that has it.
    pub url: Option<u32>,
    /// What its track's length is counted in, in milliseconds.
    pub length_in_ms: f64,
}

pub const PLAYERS: [Scripted; 2] = [
    Scripted {
        id: "apple-music",
        app: "Apple Music",
        bundle: "com.apple.Music",
        suite: code(b"hook"),
        url: None,
        length_in_ms: 1000.0,
    },
    Scripted {
        id: "spotify",
        app: "Spotify",
        bundle: "com.spotify.client",
        suite: code(b"spfy"),
        url: Some(code(b"spur")),
        length_in_ms: 1.0,
    },
];

/// What a player answered.
#[derive(Clone, Debug, Default)]
pub struct Told {
    pub state: u32,
    pub title: String,
    pub artist: String,
    pub album: String,
    pub url: Option<String>,
    pub length: Option<f64>,
    /// In seconds.
    pub position: Option<f64>,
}

/// What [player] plays, None when it's stopped or has no song.
pub fn session(player: &Scripted, told: Told) -> Option<Session> {
    if told.state == STOPPED || told.title.is_empty() {
        return None;
    }
    let duration_ms = told
        .length
        .map(|length| (length * player.length_in_ms) as u64)
        .filter(|length| *length > 0);
    Some(Session {
        id: player.id.into(),
        app: player.app.into(),
        browser: false,
        ad: told.url.as_deref().is_some_and(is_spotify_ad),
        title: told.title,
        artist: told.artist,
        album: told.album,
        url: told.url,
        // Music has no name for it that's asked for, and Spotify's is in its link.
        track: None,
        duration_ms,
        position_ms: told.position.map(|position| (position * 1000.0) as u64),
        playing: told.state == PLAYING,
        speed: None,
        // A radio station has no length, and nowhere to go to in it.
        can: Can {
            play: true,
            next: true,
            previous: true,
            seek: duration_ms.is_some(),
        },
        itself: None,
    })
}

/// Why a player didn't answer, by the [number] macOS gives.
pub fn why(number: isize, message: &str) -> Error {
    if number == NOT_PERMITTED {
        Error::MusicDenied
    } else {
        Error::Failed(format!("{message} ({number})"))
    }
}

/// Whether a player did as asked, by the error [number] in its answer, if there's one.
pub fn answered(number: Option<i32>) -> Result<(), Error> {
    match number {
        None | Some(0) => Ok(()),
        Some(number) => Err(why(number as isize, "the player said no")),
    }
}

/// What all the [answers] come to. A player that isn't allowed only counts when no other says anything.
pub fn sessions(answers: Vec<Result<Option<Session>, Error>>) -> Result<Vec<Session>, Error> {
    let denied = answers.contains(&Err(Error::MusicDenied));
    let sessions: Vec<Session> = answers
        .into_iter()
        .filter_map(|answer| answer.ok().flatten())
        .collect();
    if sessions.is_empty() && denied {
        Err(Error::MusicDenied)
    } else {
        Ok(sessions)
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    const MUSIC: &Scripted = &PLAYERS[0];
    const SPOTIFY: &Scripted = &PLAYERS[1];

    fn song() -> Told {
        Told {
            state: PLAYING,
            title: "Song".into(),
            artist: "Artist".into(),
            album: "Album".into(),
            url: None,
            length: Some(200.5),
            position: Some(12.25),
        }
    }

    #[test]
    fn reads_what_apple_music_plays() {
        let played = Session {
            id: "apple-music".into(),
            app: "Apple Music".into(),
            browser: false,
            title: "Song".into(),
            artist: "Artist".into(),
            album: "Album".into(),
            url: None,
            track: None,
            duration_ms: Some(200_500),
            position_ms: Some(12_250),
            playing: true,
            speed: None,
            ad: false,
            can: Can {
                play: true,
                next: true,
                previous: true,
                seek: true,
            },
            itself: None,
        };
        assert_eq!(session(MUSIC, song()), Some(played.clone()));
        assert_eq!(
            session(
                MUSIC,
                Told {
                    state: code(b"kPSp"),
                    ..song()
                }
            ),
            Some(Session {
                playing: false,
                ..played
            })
        );
    }

    #[test]
    fn reads_what_spotify_plays() {
        let told = Told {
            length: Some(200_500.0),
            url: Some("spotify:track:1".into()),
            ..song()
        };
        let played = session(SPOTIFY, told.clone()).unwrap();
        assert_eq!(
            (played.id.as_str(), played.app.as_str(), played.duration_ms),
            ("spotify", "Spotify", Some(200_500))
        );
        assert_eq!(
            (played.url.as_deref(), played.ad),
            (Some("spotify:track:1"), false)
        );
        assert!(
            session(
                SPOTIFY,
                Told {
                    url: Some("spotify:ad:1".into()),
                    ..told
                }
            )
            .unwrap()
            .ad
        );
    }

    #[test]
    fn a_player_with_nothing_on_says_nothing() {
        assert_eq!(
            session(
                MUSIC,
                Told {
                    state: STOPPED,
                    ..song()
                }
            ),
            None
        );
        assert_eq!(
            session(
                MUSIC,
                Told {
                    title: String::new(),
                    ..song()
                }
            ),
            None
        );
    }

    #[test]
    fn a_station_has_no_length_to_seek_in() {
        for length in [None, Some(0.0)] {
            let station = session(
                MUSIC,
                Told {
                    length,
                    position: None,
                    ..song()
                },
            )
            .unwrap();
            assert_eq!(
                (station.duration_ms, station.position_ms, station.can.seek),
                (None, None, false)
            );
        }
    }

    #[test]
    fn tells_a_no_from_the_other_failures() {
        assert_eq!(why(-1743, "no"), Error::MusicDenied);
        assert_eq!(
            why(-1712, "timed out"),
            Error::Failed("timed out (-1712)".into())
        );
        assert_eq!(answered(None), Ok(()));
        assert_eq!(answered(Some(0)), Ok(()));
        assert_eq!(answered(Some(-1743)), Err(Error::MusicDenied));
        assert_eq!(
            answered(Some(-1728)),
            Err(Error::Failed("the player said no (-1728)".into()))
        );
    }

    #[test]
    fn a_no_counts_only_when_nothing_else_is_said() {
        let played = session(MUSIC, song());
        assert_eq!(
            sessions(vec![Ok(played.clone()), Err(Error::MusicDenied)]),
            Ok(played.into_iter().collect())
        );
        assert_eq!(
            sessions(vec![Ok(None), Err(Error::MusicDenied)]),
            Err(Error::MusicDenied)
        );
        assert_eq!(
            sessions(vec![Ok(None), Err(Error::Failed("timed out".into()))]),
            Ok(vec![])
        );
    }

    #[test]
    fn a_code_is_its_letters() {
        assert_eq!(code(b"prop"), 0x7072_6f70);
    }
}
