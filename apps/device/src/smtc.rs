//! What Windows' media sessions say, made into what the app reads. windows.rs asks them.
//! Its times are in ticks of 100 nanoseconds, and its dates in ticks since the year 1601.

use std::collections::HashMap;
use std::time::{SystemTime, UNIX_EPOCH};

const TICKS_PER_MS: i64 = 10_000;
/// Seconds from 1601 to 1970.
const EPOCH: u64 = 11_644_473_600;

#[derive(Clone, Copy, Debug)]
pub struct Timeline {
    pub start: i64,
    pub end: i64,
    pub position: i64,
    /// When the player said the position; 0 when it never did.
    pub updated: i64,
}

impl Timeline {
    pub fn duration_ms(&self) -> Option<u64> {
        ms(self.end.checked_sub(self.start)?).filter(|duration| *duration > 0)
    }

    /// Where the player is [now], which it last said a while ago: the time since is added while it plays, at its [rate].
    pub fn position_ms(&self, playing: bool, rate: f64, now: i64) -> Option<u64> {
        if self.updated <= 0 {
            return None;
        }
        let position = ms(self.position.checked_sub(self.start)?)?;
        let since = if playing {
            ms(now.saturating_sub(self.updated)).unwrap_or(0)
        } else {
            0
        };
        let told = position + (since as f64 * rate) as u64;
        // Never past the end, where a song that stopped without a word is.
        Some(
            self.duration_ms()
                .map_or(told, |duration| told.min(duration.max(position))),
        )
    }
}

/// [position_ms] into a song whose timeline starts at [start], in ticks.
pub fn place(start: i64, position_ms: u64) -> i64 {
    i64::try_from(position_ms)
        .unwrap_or(i64::MAX)
        .saturating_mul(TICKS_PER_MS)
        .saturating_add(start)
}

fn ms(ticks: i64) -> Option<u64> {
    u64::try_from(ticks / TICKS_PER_MS).ok()
}

/// [time] as Windows' dates are.
pub fn ticks(time: SystemTime) -> i64 {
    let since = time.duration_since(UNIX_EPOCH).unwrap_or_default();
    (since.as_secs() + EPOCH) as i64 * 1000 * TICKS_PER_MS + i64::from(since.subsec_nanos() / 100)
}

/// An id for each session of the apps [apps]. Two windows of one app are two sessions with its id, so the second gets a number,
/// and the first's once that one closes. So a button goes to what had the id when it was read, never by the id alone.
pub fn ids(apps: &[String]) -> Vec<String> {
    let mut seen: HashMap<&str, u32> = HashMap::new();
    apps.iter()
        .map(|app| {
            let times = seen.entry(app).and_modify(|times| *times += 1).or_insert(1);
            if *times == 1 {
                app.clone()
            } else {
                format!("{app}#{times}")
            }
        })
        .collect()
}

/// A name for the app [id] when Windows has none for it: "Spotify" for "Spotify.exe" or "SpotifyAB.SpotifyMusic_zpdnekdrzrea0!Spotify".
pub fn name_in(id: &str) -> &str {
    let name = id.rsplit(['!', '\\']).next().unwrap_or(id);
    name.strip_suffix(".exe").unwrap_or(name)
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::time::Duration;

    const SECOND: i64 = 1000 * TICKS_PER_MS;

    fn timeline() -> Timeline {
        Timeline {
            start: 0,
            end: 200 * SECOND,
            position: 30 * SECOND,
            updated: 1000 * SECOND,
        }
    }

    #[test]
    fn adds_the_time_since_it_was_said_while_it_plays() {
        let now = 1010 * SECOND;
        assert_eq!(timeline().position_ms(true, 1.0, now), Some(40_000));
        assert_eq!(timeline().position_ms(true, 1.5, now), Some(45_000));
        assert_eq!(timeline().position_ms(false, 1.0, now), Some(30_000));
    }

    #[test]
    fn a_position_said_later_than_now_is_where_it_is() {
        assert_eq!(
            timeline().position_ms(true, 1.0, 999 * SECOND),
            Some(30_000)
        );
    }

    #[test]
    fn never_goes_past_the_end() {
        assert_eq!(
            timeline().position_ms(true, 1.0, 5000 * SECOND),
            Some(200_000)
        );
        assert_eq!(
            Timeline {
                end: 0,
                ..timeline()
            }
            .position_ms(true, 1.0, 1300 * SECOND),
            Some(330_000)
        );
        assert_eq!(
            Timeline {
                end: 10 * SECOND,
                ..timeline()
            }
            .position_ms(true, 1.0, 1001 * SECOND),
            Some(30_000)
        );
    }

    #[test]
    fn counts_from_the_start_the_player_gives() {
        let live = Timeline {
            start: 10 * SECOND,
            ..timeline()
        };
        assert_eq!(live.position_ms(false, 1.0, 0), Some(20_000));
        assert_eq!(live.duration_ms(), Some(190_000));
        assert_eq!(
            Timeline {
                start: 31 * SECOND,
                ..timeline()
            }
            .position_ms(false, 1.0, 0),
            None
        );
    }

    #[test]
    fn a_player_that_never_said_has_no_position() {
        for updated in [0, -1] {
            assert_eq!(
                Timeline {
                    updated,
                    ..timeline()
                }
                .position_ms(true, 1.0, SECOND),
                None
            );
        }
        assert_eq!(
            Timeline {
                updated: 1,
                ..timeline()
            }
            .position_ms(false, 1.0, SECOND),
            Some(30_000)
        );
    }

    #[test]
    fn a_song_with_no_length_has_none() {
        assert_eq!(timeline().duration_ms(), Some(200_000));
        assert_eq!(
            Timeline {
                end: 0,
                ..timeline()
            }
            .duration_ms(),
            None
        );
        assert_eq!(
            Timeline {
                start: 1,
                end: i64::MIN,
                ..timeline()
            }
            .duration_ms(),
            None
        );
        assert_eq!(
            Timeline {
                start: i64::MIN,
                ..timeline()
            }
            .position_ms(true, 1.0, SECOND),
            None
        );
    }

    #[test]
    fn tells_the_date_as_windows_does() {
        assert_eq!(ticks(UNIX_EPOCH), 116_444_736_000_000_000);
        assert_eq!(
            ticks(UNIX_EPOCH + Duration::new(1, 500_000_700)),
            116_444_736_015_000_007
        );
    }

    #[test]
    fn a_place_to_go_to_counts_from_the_start_too() {
        assert_eq!(place(10 * SECOND, 20_000), 30 * SECOND);
        assert_eq!(place(0, u64::MAX), i64::MAX);
    }

    #[test]
    fn numbers_the_sessions_of_one_app() {
        let apps = ["Chrome", "Spotify.exe", "Chrome", "Chrome"].map(String::from);
        assert_eq!(
            ids(&apps),
            ["Chrome", "Spotify.exe", "Chrome#2", "Chrome#3"]
        );
    }

    #[test]
    fn names_an_app_by_its_id() {
        assert_eq!(name_in("Spotify.exe"), "Spotify");
        assert_eq!(
            name_in("SpotifyAB.SpotifyMusic_zpdnekdrzrea0!Spotify"),
            "Spotify"
        );
        assert_eq!(
            name_in(r"{6D809377-6AF0-444B-8957-A3773F02200E}\VideoLAN\VLC\vlc.exe"),
            "vlc"
        );
        assert_eq!(name_in("MSEdge"), "MSEdge");
    }
}
