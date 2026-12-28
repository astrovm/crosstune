//! What Windows' media sessions say, made into what the app reads. windows.rs asks them.
//! Its times are in ticks of 100 nanoseconds, and its dates in ticks since the year 1601.

use crate::Error;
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
        let told = position.saturating_add((since as f64 * rate) as u64);
        // Never past the end, where a song that stopped without a word is.
        Some(
            self.duration_ms()
                .map_or(told, |duration| told.min(duration.max(position))),
        )
    }
}

/// The speed a player [said] it plays at, of which some say none, and some one that no song has.
pub fn speed(said: Option<f64>) -> Option<f64> {
    said.filter(|rate| rate.is_finite() && *rate > 0.0)
}

/// [position_ms] into a song whose timeline starts at [start], in ticks.
pub fn place(start: i64, position_ms: u64) -> i64 {
    i64::try_from(position_ms)
        .unwrap_or(i64::MAX)
        .saturating_mul(TICKS_PER_MS)
        .saturating_add(start)
}

/// What came of a button of the player [id], which says whether it did it.
pub fn outcome(id: &str, done: bool) -> Result<(), Error> {
    if done {
        return Ok(());
    }
    Err(Error::Failed(format!("{} didn't do it", name_of(id))))
}

/// [asked] of what's [kept], which is got again after one that fails, as its service restarted.
pub fn or_anew<T, A, E>(kept: &mut Option<T>, asked: Result<A, E>) -> Result<A, E> {
    if asked.is_err() {
        *kept = None;
    }
    asked
}

fn ms(ticks: i64) -> Option<u64> {
    u64::try_from(ticks / TICKS_PER_MS).ok()
}

/// [time] as Windows' dates are.
pub fn ticks(time: SystemTime) -> i64 {
    let since = time.duration_since(UNIX_EPOCH).unwrap_or_default();
    (since.as_secs() + EPOCH) as i64 * 1000 * TICKS_PER_MS + i64::from(since.subsec_nanos() / 100)
}

/// A session by the id it was given.
#[derive(Debug)]
struct Known<P> {
    id: String,
    app: String,
    player: P,
}

/// The ids of the sessions. Two windows of one app are two sessions with its name and nothing else to tell them apart, in any
/// order, so each is given an id that no other gets after it: a button pressed for one that closes is never another's. Windows can say
/// one anew when another ends, and it then gets a new id.
#[derive(Debug)]
pub struct Ids<P> {
    now: Vec<Known<P>>,
    /// Those that were there one look before, as the last one to be shown can still have a button pressed.
    gone: Vec<Known<P>>,
    /// How many ids each app's sessions were given.
    given: HashMap<String, u32>,
}

impl<P> Default for Ids<P> {
    fn default() -> Self {
        Self {
            now: Vec::new(),
            gone: Vec::new(),
            given: HashMap::new(),
        }
    }
}

impl<P: Clone + PartialEq> Ids<P> {
    /// The [sessions] there are now, each of an app, with their ids.
    pub fn tell(&mut self, sessions: Vec<(String, P)>) -> Vec<(String, String, P)> {
        let mut before = std::mem::take(&mut self.now);
        // With one before and one now, it's the same one, even when Windows says it anew.
        let is_alone = |app: &str| {
            before.iter().filter(|known| known.app == app).count() == 1
                && sessions.iter().filter(|(of, _)| of == app).count() == 1
        };
        let alone: Vec<bool> = sessions.iter().map(|(app, _)| is_alone(app)).collect();
        for ((app, player), is_alone) in sessions.into_iter().zip(alone) {
            let same = before
                .iter()
                .position(|known| known.app == app && (is_alone || known.player == player));
            let id = match same {
                Some(at) => before.remove(at).id,
                None => self.next(&app),
            };
            self.now.push(Known { id, app, player });
        }
        self.gone = before;
        self.now
            .iter()
            .map(|known| (known.id.clone(), known.app.clone(), known.player.clone()))
            .collect()
    }

    /// The session that was given an [id].
    pub fn player(&self, id: &str) -> Option<P> {
        let known = self.now.iter().chain(&self.gone);
        known
            .into_iter()
            .find(|known| known.id == id)
            .map(|known| known.player.clone())
    }

    fn next(&mut self, app: &str) -> String {
        let given = self.given.entry(app.into()).or_default();
        *given += 1;
        // Always numbered, as an app can be named "Player#2" itself.
        format!("{app}#{given}")
    }
}

/// The name of the app that a session's [id] is of, without its number, and without its path, which can be in someone's own folder.
pub fn name_of(id: &str) -> &str {
    name_in(id.rsplit_once('#').map_or(id, |(app, _)| app))
}

/// The app [id] without the folders it's in, which can have any name.
pub fn without_folders(id: &str) -> &str {
    id.rsplit('\\').next().unwrap_or(id)
}

/// A name for the app [id] when Windows has none for it: "Spotify" for "Spotify.exe" or "SpotifyAB.SpotifyMusic_zpdnekdrzrea0!Spotify".
pub fn name_in(id: &str) -> &str {
    let name = id.rsplit(['!', '\\']).next().unwrap_or(id);
    name.strip_suffix(".exe").unwrap_or(name)
}

/// What a session says of what it plays.
#[derive(Debug, PartialEq)]
pub struct Names {
    pub title: String,
    pub artist: String,
    pub album: String,
}

/// What the app [id] plays, by what its session [said]. Apple's Apple Music says "Artist — Album" as the artist and no album, and
/// with nothing playing a title in the computer's language, as "Not Playing", by nobody.
pub fn names(id: &str, said: Names, playing: bool) -> Names {
    let app = without_folders(id).to_ascii_lowercase();
    if !app.contains("applemusic") {
        return said;
    }
    let is_nothing = |name: &str| name.chars().all(is_gap);
    if !playing && is_nothing(&said.artist) && is_nothing(&said.album) {
        return Names {
            title: String::new(),
            ..said
        };
    }
    match artist_and_album(&said.artist) {
        Some((artist, album)) if is_nothing(&said.album) => Names {
            artist: artist.into(),
            album: album.into(),
            ..said
        },
        _ => said,
    }
}

/// The two names of "Artist — Album". Some languages have the shorter dash, and an album can have either in its own name. A hyphen
/// is a name's, as in "Jay-Z" or "Hello - Single".
fn artist_and_album(both: &str) -> Option<(&str, &str)> {
    ['—', '–'].into_iter().find_map(|dash| {
        both.match_indices(dash).find_map(|(at, _)| {
            let (artist, album) = (&both[..at], &both[at + dash.len_utf8()..]);
            if !artist.ends_with(is_gap) || !album.starts_with(is_gap) {
                return None;
            }
            let (artist, album) = (artist.trim_matches(is_gap), album.trim_matches(is_gap));
            (!artist.is_empty() && !album.is_empty()).then_some((artist, album))
        })
    })
}

/// A space of any width, or a mark of which way a text is written, as there is around the dash in Arabic or Hebrew.
fn is_gap(letter: char) -> bool {
    letter.is_whitespace()
        || matches!(letter, '\u{61c}' | '\u{200e}' | '\u{200f}' | '\u{202a}'..='\u{202e}' | '\u{2066}'..='\u{2069}')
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
    fn a_button_that_did_nothing_says_whose_without_where_it_is() {
        assert_eq!(outcome("Spotify.exe#1", true), Ok(()));
        for (id, name) in [
            (r"C:\Users\Someone\Player.exe#1", "Player"),
            ("MSEdge#12", "MSEdge"),
            ("Player#2.exe#1", "Player#2"),
            ("Player", "Player"),
        ] {
            let refused = Error::Failed(format!("{name} didn't do it"));
            assert_eq!(outcome(id, false), Err(refused));
        }
    }

    const APPLE_MUSIC: &str = "AppleInc.AppleMusicWin_nzyj5cx40ttqa!App";

    fn said(title: &str, artist: &str, album: &str) -> Names {
        Names {
            title: title.into(),
            artist: artist.into(),
            album: album.into(),
        }
    }

    #[test]
    fn apple_music_says_the_album_in_the_artist() {
        for (both, artist, album) in [
            ("The Weeknd — After Hours", "The Weeknd", "After Hours"),
            ("Adele – 25", "Adele", "25"),
            (
                "Queen & David Bowie — Hot Space",
                "Queen & David Bowie",
                "Hot Space",
            ),
            ("JAY-Z — The Blueprint", "JAY-Z", "The Blueprint"),
            ("Adele — Hello - Single", "Adele", "Hello - Single"),
            // The spaces of other languages, and the marks of those written from the right.
            ("Stromae\u{a0}— Multitude", "Stromae", "Multitude"),
            ("Aimer\u{3000}—\u{202f}Walpurgis", "Aimer", "Walpurgis"),
            (
                "\u{200f}Amr Diab \u{200f}—\u{200f} \u{2068}Sahran\u{2069}",
                "Amr Diab",
                "Sahran",
            ),
            (
                "\u{202b}Amr Diab\u{202c}\u{61c} — \u{200e}Sahran",
                "Amr Diab",
                "Sahran",
            ),
            // A dash in a name.
            ("Lorde — Melodrama – Live", "Lorde", "Melodrama – Live"),
            ("Lorde — Melodrama — Live", "Lorde", "Melodrama — Live"),
            ("Mike—Will — Ransom", "Mike—Will", "Ransom"),
            ("Mike— Will — Ransom", "Mike— Will", "Ransom"),
            ("Mike —Will — Ransom", "Mike —Will", "Ransom"),
            // Nothing to take apart.
            ("The Weeknd", "The Weeknd", ""),
            ("Jay-Z", "Jay-Z", ""),
            ("Earth - Wind", "Earth - Wind", ""),
            ("Mike—Will", "Mike—Will", ""),
            (" — After Hours", " — After Hours", ""),
            ("The Weeknd — ", "The Weeknd — ", ""),
        ] {
            for id in [APPLE_MUSIC, r"C:\Apps\AppleMusic.exe"] {
                for playing in [true, false] {
                    assert_eq!(
                        names(id, said("Song", both, ""), playing),
                        said("Song", artist, album)
                    );
                }
            }
        }
    }

    #[test]
    fn a_name_of_a_million_letters_is_read_at_once() {
        let long = " ".repeat(500_000) + &"—".repeat(500_000);
        let from = std::time::Instant::now();
        assert_eq!(
            names(APPLE_MUSIC, said("Song", &long, ""), true).artist,
            long
        );
        assert!(from.elapsed() < Duration::from_secs(2));
    }

    #[test]
    fn an_album_that_is_said_leaves_the_artist_whole() {
        let song = || said("Song", "Earth — Wind", "Fire");
        assert_eq!(names(APPLE_MUSIC, song(), true), song());
        let blank = said("Song", "Earth — Wind", " ");
        assert_eq!(
            names(APPLE_MUSIC, blank, true),
            said("Song", "Earth", "Wind")
        );
    }

    #[test]
    fn apple_music_with_nothing_playing_names_no_song() {
        assert_eq!(
            names(APPLE_MUSIC, said("Not Playing", "", " "), false),
            said("", "", " ")
        );
        // A file of one's own can name nobody.
        for (song, playing) in [
            (said("Demo", "", ""), true),
            (said("Demo", "", "Tapes"), false),
            (said("Demo", "Someone", ""), false),
        ] {
            let before = said(&song.title, &song.artist, &song.album);
            assert_eq!(names(APPLE_MUSIC, song, playing), before);
        }
    }

    #[test]
    fn other_apps_are_taken_at_their_word() {
        for id in [
            "Spotify.exe",
            "MSEdge",
            r"C:\AppleMusic\player.exe",
            "Microsoft.ZuneMusic_8wekyb3d8bbwe!Microsoft.ZuneMusic",
        ] {
            let song = || said("Song", "Earth — Wind", "");
            assert_eq!(names(id, song(), false), song());
            assert_eq!(names(id, said("Demo", "", ""), false), said("Demo", "", ""));
        }
    }

    #[test]
    fn a_folder_says_nothing_of_the_app_in_it() {
        assert_eq!(without_folders(r"C:\Zen\Music\player.exe"), "player.exe");
        assert_eq!(
            without_folders("Microsoft.MicrosoftEdge_8wekyb3d8bbwe!App"),
            "Microsoft.MicrosoftEdge_8wekyb3d8bbwe!App"
        );
    }

    #[test]
    fn what_no_longer_answers_is_got_again() {
        let mut kept = Some("service");
        assert_eq!(or_anew(&mut kept, Ok::<_, ()>(1)), Ok(1));
        assert_eq!(kept, Some("service"));
        assert_eq!(
            or_anew(&mut kept, Err::<(), _>("restarted")),
            Err("restarted")
        );
        assert_eq!(kept, None);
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
        for rate in [1.0, f64::MAX] {
            assert_eq!(
                timeline().position_ms(true, rate, 5000 * SECOND),
                Some(200_000)
            );
        }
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
    fn only_a_speed_a_song_can_have_is_one() {
        for said in [0.75, 1.25] {
            assert_eq!(speed(Some(said)), Some(said));
        }
        for said in [
            None,
            Some(0.0),
            Some(-1.0),
            Some(f64::NAN),
            Some(f64::INFINITY),
        ] {
            assert_eq!(speed(said), None, "{said:?}");
        }
    }

    #[test]
    fn a_session_keeps_its_id_and_none_gets_it_after() {
        let mut ids = Ids::default();
        let mut told = |sessions: &[(&str, u8)]| -> Vec<String> {
            let sessions = sessions
                .iter()
                .map(|(app, player)| (app.to_string(), *player));
            let told = ids.tell(sessions.collect());
            told.into_iter().map(|(id, _, _)| id).collect()
        };
        assert_eq!(
            told(&[("Chrome", 1), ("Spotify", 2), ("Chrome", 3)]),
            ["Chrome#1", "Spotify#1", "Chrome#2"]
        );
        // In any order.
        assert_eq!(
            told(&[("Chrome", 3), ("Chrome", 1), ("Spotify", 2)]),
            ["Chrome#2", "Chrome#1", "Spotify#1"]
        );
        // One closed.
        assert_eq!(
            told(&[("Chrome", 3), ("Spotify", 2)]),
            ["Chrome#2", "Spotify#1"]
        );
        // Another opened, and then both are said anew.
        assert_eq!(
            told(&[("Chrome", 4), ("Chrome", 3)]),
            ["Chrome#3", "Chrome#2"]
        );
        assert_eq!(
            told(&[("Chrome", 5), ("Chrome", 6)]),
            ["Chrome#4", "Chrome#5"]
        );
        assert_eq!(told(&[("Chrome", 5)]), ["Chrome#4"]);
        // The only one of an app is the same when it's said anew, and not when it closed in between.
        assert_eq!(told(&[("Chrome", 7)]), ["Chrome#4"]);
        assert!(told(&[]).is_empty());
        assert_eq!(told(&[("Chrome", 7)]), ["Chrome#6"]);
        // An app can have a name like such an id.
        assert_eq!(
            told(&[("Player", 1), ("Player", 2), ("Player#2", 3)]),
            ["Player#1", "Player#2", "Player#2#1"]
        );
    }

    #[test]
    fn a_session_is_found_by_its_id_for_one_look_after_its_gone() {
        let mut ids = Ids::default();
        let of = |player: u8| ("Chrome".to_string(), player);
        assert_eq!(ids.player("Chrome#1"), None);
        ids.tell(vec![of(1), of(2)]);
        assert_eq!(
            (ids.player("Chrome#1"), ids.player("Chrome#2")),
            (Some(1), Some(2))
        );
        for gone in [Some(1), None] {
            ids.tell(vec![of(2)]);
            assert_eq!(
                (ids.player("Chrome#1"), ids.player("Chrome#2")),
                (gone, Some(2))
            );
        }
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
