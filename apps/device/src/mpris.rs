//! What the players on the session bus say, by MPRIS: https://specifications.freedesktop.org/mpris-spec/latest/
//! Nothing here asks them; linux.rs does.

use crate::clock::{Clock, Said};
use crate::session::{Can, HUNG, Session, is_browser, is_spotify_ad};
use std::collections::HashMap;
use std::time::Duration;
use zbus::wire::{OwnedObjectPath, OwnedVariant, Variant};

const PREFIX: &str = "org.mpris.MediaPlayer2.";
/// It says what another player says, a second time.
const MIRROR: &str = "org.mpris.MediaPlayer2.playerctld";
/// Plasma's browser extension says what the browser says too, with the page's link.
const PLASMA: &str = "org.mpris.MediaPlayer2.plasma-browser-integration";
/// The track of a player that has none.
const NO_TRACK: &str = "/org/mpris/MediaPlayer2/TrackList/NoTrack";

/// Two lengths this many milliseconds apart are one song's, said by two.
const SAME_LENGTH_MS: u64 = 2_000;

/// Two places this many milliseconds apart are one playback's, said by two a moment apart.
const SAME_PLACE_MS: u64 = 5_000;

/// A hung player is asked once in this many times, as each waits for as long as a player gets.
const HUNG_ASKED_EVERY: u32 = 10;

pub type Properties = HashMap<String, OwnedVariant>;

/// What a player answered.
pub struct Answer {
    /// Its org.mpris.MediaPlayer2, what it's called.
    pub about: Properties,
    /// Its org.mpris.MediaPlayer2.Player, what it plays.
    pub player: Properties,
    /// The process that's on the bus as it.
    pub pid: Option<u32>,
}

/// Whether [name], on the bus, is a player's.
pub fn is_player(name: &str) -> bool {
    name.starts_with(PREFIX) && name != MIRROR
}

/// What the player [id] plays, by its [answer].
pub fn session(id: &str, answer: &Answer) -> Session {
    let (now, _) = read(id.to_string(), answer);
    now.session
}

/// How to take a player to a place in its song.
#[derive(Debug, PartialEq)]
pub enum Jump {
    /// To so many microseconds into this track.
    To(OwnedObjectPath, i64),
    /// This many microseconds on, or back.
    By(i64),
}

/// How to take a player that says [player] to [position_ms] from [at], where it is by now; None when it doesn't say its track and
/// that isn't known either.
pub fn jump(player: &Properties, position_ms: u64, at: Option<u64>) -> Option<Jump> {
    let micros = |ms: u64| i64::try_from(ms).ok()?.checked_mul(1000);
    let to = micros(position_ms)?;
    if let Some(track) = track_path(player) {
        return Some(Jump::To(track, to));
    }
    Some(Jump::By(to - micros(at?)?))
}

/// The track of [player] as a place in it is asked for by, which isn't every name a player gives one.
fn track_path(player: &Properties) -> Option<OwnedObjectPath> {
    track(player).and_then(|id| OwnedObjectPath::try_from(id).ok())
}

/// What's remembered of a player between two looks at it.
#[derive(Default)]
struct Known {
    /// What it said last, and when.
    last: Option<(Playback, Duration)>,
    clock: Option<Clock>,
    /// How many looks in a row it hasn't answered.
    missed: u32,
}

impl Known {
    /// Where the player is [now], by the [session] it says and what it [said] of its place, and what to remember of it.
    fn tell(&self, session: &Session, said: Said, now: Duration) -> (Option<u64>, Clock) {
        let last = self.last.as_ref();
        let still = last.is_some_and(|(last, _)| session.is_named_as(&last.session));
        Clock::tell(self.clock.as_ref(), still, said, now)
    }
}

/// A session, and what tells whether another one is of the same playback.
#[derive(Clone)]
struct Playback {
    session: Session,
    pid: Option<u32>,
    /// The process of the browser it speaks for, as Plasma's extension says it.
    speaks_for: Option<u32>,
}

/// What's remembered of every player.
#[derive(Default)]
pub struct Memory {
    players: HashMap<String, Known>,
}

impl Memory {
    /// The players to ask, of the [names] on the bus. The ones gone from it are forgotten.
    pub fn worth_asking(&mut self, names: Vec<String>) -> Vec<String> {
        let mut names: Vec<String> = names.into_iter().filter(|name| is_player(name)).collect();
        self.players.retain(|name, _| names.contains(name));
        names.retain(|name| {
            let known = self.players.entry(name.clone()).or_default();
            let ask = known.missed < HUNG || known.missed.is_multiple_of(HUNG_ASKED_EVERY);
            if !ask {
                known.missed += 1;
            }
            ask
        });
        names
    }

    /// What plays, by the [answers] of the players asked, None from one that gave none in time. [now] is any clock's
    /// that never goes back.
    ///
    /// A browser that's busy can miss a question or two. It's taken to go on as it was, so its lyrics don't blink.
    pub fn sessions(
        &mut self,
        answers: Vec<(String, Option<Answer>)>,
        now: Duration,
    ) -> Vec<Session> {
        for (name, answer) in answers {
            let known = self.players.entry(name.clone()).or_default();
            let Some(answer) = answer else {
                known.missed += 1;
                continue;
            };
            known.missed = 0;
            let (mut playback, said) = read(name, &answer);
            let (position, clock) = known.tell(&playback.session, said, now);
            playback.session.position_ms = position;
            // Without its track, it's moved from where it is.
            playback.session.can.seek &= position.is_some() || track_path(&answer.player).is_some();
            known.clock = Some(clock);
            known.last = Some((playback, now));
        }
        let playing = self
            .players
            .values()
            .filter(|known| known.missed < HUNG)
            .filter_map(|known| {
                let (playback, at) = known.last.as_ref()?;
                let session = playback.session.gone_on(now.saturating_sub(*at));
                (!session.title.is_empty() || session.url.is_some()).then_some(Playback {
                    session,
                    ..playback.clone()
                })
            });
        let mut sessions: Vec<Session> = without_doubles(playing.collect())
            .into_iter()
            .map(|playback| playback.session)
            .collect();
        sessions.sort_by(|a, b| a.id.cmp(&b.id));
        sessions
    }

    /// Where the player [name] is [now], by its [answer] and what it said before, as it can say where it was a while ago.
    pub fn place(&self, name: &str, answer: &Answer, now: Duration) -> Option<u64> {
        let (playback, said) = read(name.to_string(), answer);
        let unknown = Known::default();
        let known = self.players.get(name).unwrap_or(&unknown);
        known.tell(&playback.session, said, now).0
    }
}

/// [playing] with one of each two that Plasma's extension and the browser itself say of the same playback: the one that plays, as
/// they may be two tabs after all, then the one that says what it plays, then the one with more buttons that work, as they're
/// pressed on it, then the one that says who plays it, then the one with a link, and the extension's when they say as much. What it
/// leaves out is as the other says, and so is the title when only the other says who plays it, as this one's can be the page's.
fn without_doubles(mut playing: Vec<Playback>) -> Vec<Playback> {
    let (extensions, others): (Vec<Playback>, Vec<Playback>) = playing
        .drain(..)
        .partition(|playback| playback.session.id.starts_with(PLASMA));
    playing = others;
    for extension in extensions {
        // Another browser at a song of the same name is no double when the one it speaks for is there.
        let is_spoken_for = |own: &Playback| own.pid.is_some() && own.pid == extension.speaks_for;
        let is_there = playing.iter().any(is_spoken_for);
        // Each browser has an extension of its own, so no two of them say the same.
        let is_double = |own: &&mut Playback| {
            !own.session.id.starts_with(PLASMA)
                && is_spoken_for(own) == is_there
                && same_playback(&extension, own, is_there)
        };
        // Of two browsers at the song, the one that plays or not as it does.
        let plays = extension.session.playing;
        let doubles = playing.iter_mut().filter(is_double);
        let Some(own) = doubles.min_by_key(|own| own.session.playing != plays) else {
            playing.push(extension);
            continue;
        };
        let says = |Playback { session, .. }: &Playback| {
            let (is_titled, is_named) = (!session.title.is_empty(), !session.artist.is_empty());
            let Can {
                play,
                next,
                previous,
                seek,
            } = session.can;
            let buttons = [play, next, previous, seek]
                .into_iter()
                .filter(|works| *works)
                .count();
            (
                session.playing,
                is_titled,
                buttons,
                is_named,
                session.url.is_some(),
            )
        };
        let is_one = is_one_playback(&extension.session, &own.session, is_there);
        let other = if says(&extension) >= says(own) {
            std::mem::replace(own, extension).session
        } else {
            extension.session
        };
        let left = &mut own.session;
        // One that plays has no link of one that may be another tab's, or another browser's.
        if is_one {
            left.itself = Some(Box::new(left.clone()));
            left.url = left.url.take().or(other.url);
            left.duration_ms = left.duration_ms.or(other.duration_ms);
            // Where it is goes with how fast it plays: the lines follow both.
            match (left.position_ms, other.position_ms) {
                (None, Some(at)) => {
                    left.position_ms = Some(at);
                    left.speed = other.speed.or(left.speed);
                }
                (Some(_), None) => left.speed = left.speed.or(other.speed),
                _ => {}
            }
            if left.artist.is_empty() && !other.artist.is_empty() && !other.title.is_empty() {
                left.title = other.title;
            }
            for (left, other) in [
                (&mut left.artist, other.artist),
                (&mut left.album, other.album),
            ] {
                if left.is_empty() {
                    *left = other;
                }
            }
        }
    }
    playing
}

/// Whether [theirs] and [its], which can be of the same playback, surely are: both play or neither does. When one says a moment later
/// that it's paused, they're of the browser the extension [speaks_for], and both say how long the song is and where in it they are.
fn is_one_playback(theirs: &Session, its: &Session, speaks_for: bool) -> bool {
    let both_say =
        |said: fn(&Session) -> Option<u64>| said(theirs).is_some() && said(its).is_some();
    let is_told =
        || both_say(|session| session.duration_ms) && both_say(|session| session.position_ms);
    theirs.playing == its.playing || speaks_for && is_told()
}

/// Whether [extension], Plasma's, says what the browser [own] says itself, the one it [speaks_for] or one that can be.
fn same_playback(extension: &Playback, own: &Playback, speaks_for: bool) -> bool {
    let (theirs, its) = (&extension.session, &own.session);
    let plays_alike = theirs.playing == its.playing;
    // Two links are two tabs, and so are two albums, or two lengths or places of which only one plays.
    let is_another_link = theirs.url.is_some() && its.url.is_some() && theirs.url != its.url;
    let says_album = !theirs.album.is_empty() && !its.album.is_empty();
    let is_another = is_another_link || says_album && theirs.album != its.album;
    let lengths = theirs.duration_ms.zip(its.duration_ms);
    let is_as_long = lengths.is_none_or(|(one, other)| one.abs_diff(other) <= SAME_LENGTH_MS);
    let places = theirs.position_ms.zip(its.position_ms);
    let is_as_far = places.is_none_or(|(one, other)| one.abs_diff(other) <= SAME_PLACE_MS);
    if !its.browser || is_another || !plays_alike && !(is_as_long && is_as_far) {
        return false;
    }
    if speaks_for {
        // One of the two can have the page's title in it, or none yet. Two tabs' songs can have such names too, "Home" and "Home Again",
        // and only one of them plays.
        let is_in = theirs.title.contains(&its.title) || its.title.contains(&theirs.title);
        let is_named = theirs.title == its.title || is_in && plays_alike;
        let is_anyones = theirs.artist.is_empty() || its.artist.is_empty();
        return is_named && (is_anyones || theirs.artist == its.artist);
    }
    // A browser in a sandbox has another process on the bus.
    theirs.title == its.title && theirs.artist == its.artist
}

/// What the player [name] plays, by its [answer], but where it is, which takes what it said before.
fn read(name: String, answer: &Answer) -> (Playback, Said) {
    let player = &answer.player;
    let told = |key: &str| {
        metadata(player, key)
            .and_then(text)
            .unwrap_or_default()
            .to_string()
    };
    let about = |key: &str| {
        answer
            .about
            .get(key)
            .and_then(|value| text(value))
            .unwrap_or_default()
    };
    let (identity, entry) = (about("Identity"), about("DesktopEntry"));
    // An app made with Chromium is on the bus as "chromium" too, so that name only counts without another.
    let on_the_bus = name.strip_prefix(PREFIX).unwrap_or(&name);
    let app = [identity, entry, on_the_bus]
        .into_iter()
        .find(|name| !name.is_empty())
        .unwrap_or_default();
    let browser = name.starts_with(PLASMA)
        || if identity.is_empty() && entry.is_empty() {
            is_browser(&[on_the_bus])
        } else {
            is_browser(&[identity, entry])
        };

    let (title, artist, track) = (told("xesam:title"), artists(player), track(player));
    let url = Some(told("xesam:url")).filter(|url| !url.is_empty());
    let status = player.get("PlaybackStatus").and_then(|status| text(status));
    let playing = status == Some("Playing");
    let can = |key: &str| flag(player, "CanControl", true) && flag(player, key, false);
    let duration_ms = metadata(player, "mpris:length")
        .and_then(number)
        .map(|length| length / 1000.0)
        .filter(|length| *length >= 1.0);
    let speed = player
        .get("Rate")
        .and_then(|rate| number(rate))
        .filter(|rate| *rate > 0.0);
    let said = Said {
        playing,
        rate: speed.unwrap_or(1.0),
        position_ms: player
            .get("Position")
            .and_then(|at| number(at))
            .map(|at| at / 1000.0),
        duration_ms,
    };
    let session = Session {
        app: app.to_string(),
        browser,
        album: told("xesam:album"),
        duration_ms: duration_ms.map(|length| length as u64),
        position_ms: None,
        playing,
        speed,
        ad: track.is_some_and(is_spotify_ad) || url.as_deref().is_some_and(is_spotify_ad),
        can: Can {
            play: can(if playing { "CanPause" } else { "CanPlay" }),
            next: can("CanGoNext"),
            previous: can("CanGoPrevious"),
            seek: can("CanSeek"),
        },
        itself: None,
        id: name,
        title,
        artist,
        url,
        track: track.map(String::from),
    };
    let speaks_for = metadata(player, "kde:pid")
        .and_then(number)
        .map(|pid| pid as u32);
    (
        Playback {
            session,
            pid: answer.pid,
            speaks_for,
        },
        said,
    )
}

/// What [player] calls its track, if it does.
fn track(player: &Properties) -> Option<&str> {
    metadata(player, "mpris:trackid")
        .and_then(text)
        .filter(|id| !id.is_empty() && *id != NO_TRACK)
}

/// The artists, a list by the specification and one name from some players.
fn artists(player: &Properties) -> String {
    match metadata(player, "xesam:artist") {
        Some(Variant::Array(names)) => {
            let names: Vec<&str> = names
                .iter()
                .filter_map(text)
                .filter(|name| !name.is_empty())
                .collect();
            names.join(", ")
        }
        Some(name) => text(name).unwrap_or_default().to_string(),
        None => String::new(),
    }
}

/// What [player] says of its track under [key].
fn metadata<'a>(player: &'a Properties, key: &str) -> Option<&'a Variant<'a>> {
    let Variant::Dict(track) = plain(player.get("Metadata")?) else {
        return None;
    };
    track
        .iter()
        .find(|(name, _)| text(name) == Some(key))
        .map(|(_, value)| plain(value))
}

fn flag(properties: &Properties, key: &str, unsaid: bool) -> bool {
    match properties.get(key).map(|value| plain(value)) {
        Some(Variant::Bool(on)) => *on,
        _ => unsaid,
    }
}

/// A value out of the variants it's in.
fn plain<'a>(value: &'a Variant<'a>) -> &'a Variant<'a> {
    match value {
        Variant::Variant(inner) => plain(inner),
        value => value,
    }
}

fn text<'a>(value: &'a Variant<'a>) -> Option<&'a str> {
    match plain(value) {
        Variant::Str(text) => Some(text.as_str()),
        Variant::ObjectPath(path) => Some(path.as_str()),
        _ => None,
    }
}

/// A number, whatever kind the player says it as: the specification's is i64, and others send u64 or f64.
fn number(value: &Variant<'_>) -> Option<f64> {
    match plain(value) {
        Variant::I64(number) => Some(*number as f64),
        Variant::U64(number) => Some(*number as f64),
        Variant::I32(number) => Some(f64::from(*number)),
        Variant::U32(number) => Some(f64::from(*number)),
        Variant::F64(number) if number.is_finite() => Some(*number),
        _ => None,
    }
}

#[cfg(test)]
pub mod tests {
    use super::*;
    use zbus::wire::{Array, ObjectPath};

    pub fn properties<const N: usize>(properties: [(&str, Variant<'static>); N]) -> Properties {
        properties
            .into_iter()
            .map(|(key, value)| (key.to_string(), OwnedVariant::try_from(value).unwrap()))
            .collect()
    }

    fn with<const N: usize>(
        mut all: Properties,
        some: [(&str, Variant<'static>); N],
    ) -> Properties {
        all.extend(properties(some));
        all
    }

    pub fn track<const N: usize>(track: [(&'static str, Variant<'static>); N]) -> Variant<'static> {
        Variant::from(HashMap::from(track))
    }

    /// What Spotify says while it plays.
    pub fn spotify() -> Properties {
        properties([
            ("PlaybackStatus", "Playing".into()),
            ("Rate", 1.0.into()),
            ("Position", 12_345_678_i64.into()),
            ("CanControl", true.into()),
            ("CanPlay", true.into()),
            ("CanPause", true.into()),
            ("CanGoNext", true.into()),
            ("CanGoPrevious", true.into()),
            ("CanSeek", true.into()),
            (
                "Metadata",
                track([
                    (
                        "mpris:trackid",
                        ObjectPath::from_static_str_unchecked("/com/spotify/track/1").into(),
                    ),
                    ("mpris:length", 200_000_000_u64.into()),
                    ("xesam:title", "Song".into()),
                    ("xesam:artist", vec!["Artist", "Guest"].into()),
                    ("xesam:album", "Album".into()),
                    ("xesam:url", "https://open.spotify.com/track/1".into()),
                ]),
            ),
        ])
    }

    fn answer(name: &str, player: Properties) -> Answer {
        Answer {
            about: properties([("Identity", Variant::from(name.to_string()))]),
            player,
            pid: None,
        }
    }

    /// What one look finds, by what each player answers.
    fn look(memory: &mut Memory, answers: Vec<(&str, Option<Answer>)>, now: u64) -> Vec<Session> {
        memory.sessions(
            answers
                .into_iter()
                .map(|(id, answer)| (format!("{PREFIX}{id}"), answer))
                .collect(),
            Duration::from_millis(now),
        )
    }

    fn one(id: &str, answer: Answer) -> Session {
        look(&mut Memory::default(), vec![(id, Some(answer))], 0).remove(0)
    }

    #[test]
    fn a_player_is_told_by_its_name_on_the_bus() {
        assert!(is_player("org.mpris.MediaPlayer2.spotify"));
        assert!(!is_player("org.mpris.MediaPlayer2.playerctld"));
        assert!(!is_player("org.freedesktop.Notifications"));
        assert!(!is_player(":1.42"));
    }

    #[test]
    fn reads_what_spotify_says() {
        assert_eq!(
            one("spotify", answer("Spotify", spotify())),
            Session {
                id: "org.mpris.MediaPlayer2.spotify".into(),
                app: "Spotify".into(),
                browser: false,
                title: "Song".into(),
                artist: "Artist, Guest".into(),
                album: "Album".into(),
                url: Some("https://open.spotify.com/track/1".into()),
                track: Some("/com/spotify/track/1".into()),
                duration_ms: Some(200_000),
                position_ms: Some(12_345),
                playing: true,
                speed: Some(1.0),
                ad: false,
                can: Can {
                    play: true,
                    next: true,
                    previous: true,
                    seek: true
                },
                itself: None,
            }
        );
    }

    #[test]
    fn only_a_tracks_own_name_is_its_name() {
        for (id, name) in [
            (Variant::from("spotify:track:1"), Some("spotify:track:1")),
            (ObjectPath::from_static_str_unchecked(NO_TRACK).into(), None),
            ("".into(), None),
            (1_i64.into(), None),
        ] {
            let said = track([("xesam:title", "Song".into()), ("mpris:trackid", id)]);
            let player = with(spotify(), [("Metadata", said)]);
            assert_eq!(one("a", answer("A", player)).track.as_deref(), name);
        }
    }

    #[test]
    fn marks_an_ad_by_its_track_or_its_link() {
        for ad in [
            track([
                ("xesam:title", "Song".into()),
                (
                    "mpris:trackid",
                    ObjectPath::from_static_str_unchecked("/com/spotify/ad/1").into(),
                ),
            ]),
            track([
                ("xesam:title", "Song".into()),
                ("mpris:trackid", "spotify:ad:1".into()),
            ]),
            track([
                ("xesam:title", "Song".into()),
                ("xesam:url", "spotify:ad:1".into()),
            ]),
        ] {
            assert!(
                one(
                    "spotify",
                    answer("Spotify", with(spotify(), [("Metadata", ad)]))
                )
                .ad
            );
        }
    }

    #[test]
    fn names_a_player_by_the_best_it_says() {
        let about = |identity: &'static str, entry: &'static str| Answer {
            about: properties([
                ("Identity", identity.into()),
                ("DesktopEntry", entry.into()),
            ]),
            ..answer("", spotify())
        };
        let named = |id, answer| {
            let session = one(id, answer);
            (session.app, session.browser)
        };
        assert_eq!(
            named("vlc", about("VLC media player", "vlc")),
            ("VLC media player".into(), false)
        );
        assert_eq!(
            named("firefox.instance_1_2", about("", "firefox")),
            ("firefox".into(), true)
        );
        assert_eq!(
            named("chromium.instance42", about("Google Chrome", "")),
            ("Google Chrome".into(), true)
        );
        // YouTube Music's app is made with Chromium, and is on the bus under its name.
        assert_eq!(
            named("chromium.instance42", about("YouTube Music", "")),
            ("YouTube Music".into(), false)
        );
        assert_eq!(
            named("chromium.instance42", about("", "")),
            ("chromium.instance42".into(), true)
        );
        assert_eq!(
            named(
                "mpv",
                Answer {
                    about: Properties::new(),
                    ..about("", "")
                }
            ),
            ("mpv".into(), false)
        );
        assert_eq!(
            named("plasma-browser-integration", about("Web", "")),
            ("Web".into(), true)
        );
    }

    #[test]
    fn the_play_button_is_the_pause_one_while_it_plays() {
        let can = |some: [(&str, Variant<'static>); 3]| {
            one("a", answer("A", with(spotify(), some))).can.play
        };
        assert!(can([
            ("PlaybackStatus", "Playing".into()),
            ("CanPlay", false.into()),
            ("CanPause", true.into())
        ]));
        assert!(!can([
            ("PlaybackStatus", "Playing".into()),
            ("CanPlay", true.into()),
            ("CanPause", false.into())
        ]));
        assert!(can([
            ("PlaybackStatus", "Paused".into()),
            ("CanPlay", true.into()),
            ("CanPause", false.into())
        ]));
        assert!(!can([
            ("PlaybackStatus", "Paused".into()),
            ("CanPlay", false.into()),
            ("CanPause", true.into())
        ]));
    }

    #[test]
    fn a_button_the_player_does_not_name_does_not_work() {
        let none = Can::default();
        assert_eq!(
            one(
                "a",
                answer("A", with(spotify(), [("CanControl", false.into())]))
            )
            .can,
            none
        );
        let mut unsaid = spotify();
        unsaid.retain(|key, _| !key.starts_with("Can"));
        assert_eq!(one("a", answer("A", unsaid)).can, none);
        let mut no_control = spotify();
        no_control.remove("CanControl");
        assert!(one("a", answer("A", no_control)).can.next);
    }

    #[test]
    fn reads_numbers_and_artists_of_any_kind() {
        let of =
            |length: Variant<'static>, position: Variant<'static>, artist: Variant<'static>| {
                let song = track([
                    ("mpris:length", length),
                    ("xesam:title", "Song".into()),
                    ("xesam:artist", artist),
                ]);
                let session = one(
                    "a",
                    answer(
                        "A",
                        with(spotify(), [("Metadata", song), ("Position", position)]),
                    ),
                );
                (session.duration_ms, session.position_ms, session.artist)
            };
        assert_eq!(
            of(9_000_000_i64.into(), 1_000_000_u64.into(), "One".into()),
            (Some(9_000), Some(1_000), "One".into())
        );
        assert_eq!(
            of(
                9_000_000_i32.into(),
                1_000_000_u32.into(),
                vec!["", "One"].into()
            ),
            (Some(9_000), Some(1_000), "One".into())
        );
        assert_eq!(
            of(9_000_000.0.into(), f64::NAN.into(), 1_i64.into()),
            (Some(9_000), None, String::new())
        );
        assert_eq!(
            of("long".into(), "far".into(), Array::from(vec![1_i64]).into()),
            (None, None, String::new())
        );
        assert_eq!(
            of(f64::INFINITY.into(), 1_000_000.0.into(), "One".into()),
            (None, Some(1_000), "One".into())
        );
        // Chrome says 0 for a song it doesn't know the length of.
        assert_eq!(
            of(0_i64.into(), 1_000_000_i64.into(), "One".into()),
            (None, Some(1_000), "One".into())
        );
        assert_eq!(
            of(1_000_i64.into(), 1_000_i64.into(), "One".into()),
            (Some(1), Some(1), "One".into())
        );
    }

    #[test]
    fn goes_on_without_a_position_or_a_rate() {
        let mut quiet = spotify();
        quiet.retain(|key, _| key != "Position" && key != "Rate");
        let session = one("a", answer("A", quiet));
        assert_eq!(
            (session.title.as_str(), session.position_ms),
            ("Song", None)
        );
    }

    #[test]
    fn a_position_that_stands_still_gets_the_time_since_at_its_rate() {
        for (rate, speed, then) in [
            (Variant::from(2.0), Some(2.0), 34_345),
            (Variant::from(0.0), None, 33_345),
            (Variant::from(-1.0), None, 33_345),
            (Variant::from("fast"), None, 33_345),
        ] {
            let mut memory = Memory::default();
            let mut at = |position: i64, now| {
                let player = with(
                    spotify(),
                    [("Position", position.into()), ("Rate", rate.clone())],
                );
                let session =
                    look(&mut memory, vec![("a", Some(answer("A", player)))], now).remove(0);
                assert_eq!(session.speed, speed, "{rate:?}");
                session.position_ms
            };
            at(12_345_678, 0);
            assert_eq!(at(32_345_678, 1_000), Some(32_345));
            assert_eq!(at(32_345_678, 2_000), Some(then), "{rate:?}");
        }
    }

    #[test]
    fn any_of_the_tracks_id_title_and_artist_makes_it_another_song() {
        let song = |id: &'static str, title: &'static str, artist: &'static str| {
            let song = track([
                ("mpris:trackid", id.into()),
                ("xesam:title", title.into()),
                ("xesam:artist", artist.into()),
            ]);
            with(
                spotify(),
                [("Metadata", song), ("Position", 32_345_678_i64.into())],
            )
        };
        for (next, position) in [
            (song("1", "a", "b"), 33_345),
            (song("2", "a", "b"), 32_345),
            (song("1", "c", "b"), 32_345),
            (song("1", "a", "c"), 32_345),
        ] {
            let mut memory = Memory::default();
            look(&mut memory, vec![("a", Some(answer("A", spotify())))], 0);
            look(
                &mut memory,
                vec![("a", Some(answer("A", song("1", "a", "b"))))],
                1_000,
            );
            assert_eq!(
                look(&mut memory, vec![("a", Some(answer("A", next)))], 2_000)[0].position_ms,
                Some(position)
            );
        }
    }

    #[test]
    fn another_recording_of_the_song_is_another_song() {
        let song = |details: &[(&'static str, Variant<'static>)]| {
            let mut song = HashMap::from([
                ("xesam:title", Variant::from("Home")),
                ("xesam:artist", "Artist".into()),
            ]);
            song.extend(details.iter().cloned());
            let says = [
                ("Metadata", song.into()),
                ("Position", 32_345_678_i64.into()),
            ];
            answer("A", with(spotify(), says))
        };
        let album = |album: &'static str| ("xesam:album", Variant::from(album));
        let link = |link: &'static str| ("xesam:url", Variant::from(link));
        let length = |seconds: u64| ("mpris:length", Variant::from(seconds * 1_000_000));
        let id = |id: &'static str| ("mpris:trackid", Variant::from(id));
        for (before, next, position) in [
            (vec![album("Studio")], vec![album("Live")], 32_345),
            (vec![link("https://a/1")], vec![link("https://a/2")], 32_345),
            (vec![album("Live")], vec![album("Live")], 33_345),
            // What it says only later, or no more, and a length that grows as the page loads tell no song apart.
            (vec![], vec![album("Live"), link("https://a/1")], 33_345),
            (vec![], vec![id("1"), length(200)], 33_345),
            (vec![album("Live"), id("1")], vec![], 33_345),
            (vec![length(200)], vec![length(400)], 33_345),
        ] {
            let mut memory = Memory::default();
            look(&mut memory, vec![("a", Some(answer("A", spotify())))], 0);
            look(&mut memory, vec![("a", Some(song(&before)))], 1_000);
            let said = memory.place(
                "org.mpris.MediaPlayer2.a",
                &song(&next),
                Duration::from_secs(2),
            );
            assert_eq!(said, Some(position), "{before:?} {next:?}");
            let told = look(&mut memory, vec![("a", Some(song(&next)))], 2_000);
            assert_eq!(told[0].position_ms, Some(position), "{before:?} {next:?}");
        }
    }

    #[test]
    fn a_player_with_nothing_on_is_left_out() {
        let with_song = |song| {
            look(
                &mut Memory::default(),
                vec![(
                    "a",
                    Some(answer("A", with(spotify(), [("Metadata", song)]))),
                )],
                0,
            )
            .len()
        };
        assert_eq!(with_song(track([("xesam:artist", "Artist".into())])), 0);
        assert_eq!(with_song("none".into()), 0);
        assert_eq!(with_song(track([("xesam:title", "Song".into())])), 1);
        assert_eq!(
            with_song(track([("xesam:url", "file:///song.ogg".into())])),
            1
        );
        assert_eq!(
            look(
                &mut Memory::default(),
                vec![("a", Some(answer("A", Properties::new())))],
                0
            ),
            []
        );
    }

    #[test]
    fn a_player_that_misses_a_question_goes_on_as_it_was() {
        let mut memory = Memory::default();
        let names = || {
            vec![
                "org.mpris.MediaPlayer2.a".to_string(),
                "org.freedesktop.DBus".to_string(),
            ]
        };
        let mut position = |answer: Option<Answer>, now| {
            assert_eq!(memory.worth_asking(names()), ["org.mpris.MediaPlayer2.a"]);
            look(&mut memory, vec![("a", answer)], now)
                .first()
                .map(|session| session.position_ms)
        };
        assert_eq!(
            position(Some(answer("A", spotify())), 0),
            Some(Some(12_345))
        );
        assert_eq!(position(None, 1_000), Some(Some(13_345)));
        assert_eq!(position(None, 2_000), Some(Some(14_345)));
        assert_eq!(position(None, 3_000), None);
    }

    #[test]
    fn a_player_that_misses_a_question_goes_on_at_its_speed() {
        for (rate, then) in [(2.0, 14_345), (0.5, 12_845)] {
            let mut memory = Memory::default();
            let player = with(spotify(), [("Rate", rate.into())]);
            look(&mut memory, vec![("a", Some(answer("A", player)))], 0);
            let session = look(&mut memory, vec![("a", None)], 1_000).remove(0);
            assert_eq!(session.position_ms, Some(then), "{rate}");
        }
    }

    #[test]
    fn a_paused_player_that_misses_a_question_stays_where_it_was() {
        let mut memory = Memory::default();
        let paused = with(spotify(), [("PlaybackStatus", "Paused".into())]);
        look(&mut memory, vec![("a", Some(answer("A", paused)))], 0);
        assert_eq!(
            look(&mut memory, vec![("a", None)], 1_000)[0].position_ms,
            Some(12_345)
        );
    }

    #[test]
    fn a_hung_player_is_asked_once_in_ten_times() {
        let mut memory = Memory::default();
        let names = || vec!["org.mpris.MediaPlayer2.hung".to_string()];
        let mut asked = Vec::new();
        for time in 0..22 {
            if !memory.worth_asking(names()).is_empty() {
                asked.push(time);
                assert_eq!(look(&mut memory, vec![("hung", None)], time * 1000), []);
            }
        }
        assert_eq!(asked, [0, 1, 2, 10, 20]);
        // One that answers again is asked each time again.
        for time in 22..31 {
            if !memory.worth_asking(names()).is_empty() {
                look(
                    &mut memory,
                    vec![("hung", Some(answer("A", spotify())))],
                    time * 1000,
                );
            }
        }
        assert_eq!(memory.worth_asking(names()).len(), 1);
    }

    #[test]
    fn a_player_that_left_is_forgotten() {
        let mut memory = Memory::default();
        look(&mut memory, vec![("a", Some(answer("A", spotify())))], 0);
        assert!(memory.worth_asking(vec![]).is_empty());
        assert_eq!(look(&mut memory, vec![], 1_000), []);
    }

    #[test]
    fn players_are_in_the_same_order_each_time() {
        let all = ["c", "a", "b"].map(|id| (id, Some(answer(id, spotify()))));
        let ids: Vec<String> = look(&mut Memory::default(), all.into(), 0)
            .into_iter()
            .map(|session| session.app)
            .collect();
        assert_eq!(ids, ["a", "b", "c"]);
    }

    /// A browser's answer, with what tells it from Plasma's: its [title] and [artist], [link], process, and whose it speaks for.
    fn browser(
        title: &'static str,
        artist: &'static str,
        link: Option<&'static str>,
        pid: Option<u32>,
        speaks_for: Option<i32>,
    ) -> Answer {
        let mut song = HashMap::from([
            ("xesam:title", Variant::from(title)),
            ("xesam:artist", artist.into()),
        ]);
        song.extend(link.map(|link| ("xesam:url", link.into())));
        song.extend(speaks_for.map(|pid| ("kde:pid", pid.into())));
        Answer {
            pid,
            ..answer("Firefox", with(spotify(), [("Metadata", song.into())]))
        }
    }

    /// The ids left of the browser's own answer and Plasma's, in both orders they can come in.
    fn left(own: impl Fn() -> Answer, plasma: impl Fn() -> Answer) -> Vec<String> {
        let ids = |sessions: Vec<Session>| {
            sessions
                .into_iter()
                .map(|session| session.id[PREFIX.len()..].to_string())
                .collect::<Vec<_>>()
        };
        let (own_id, plasma_id) = ("firefox.instance_1", "plasma-browser-integration");
        let one = ids(look(
            &mut Memory::default(),
            vec![(own_id, Some(own())), (plasma_id, Some(plasma()))],
            0,
        ));
        assert_eq!(
            one,
            ids(look(
                &mut Memory::default(),
                vec![(plasma_id, Some(plasma())), (own_id, Some(own()))],
                0
            ))
        );
        one
    }

    const PAGE: Option<&str> = Some("https://music.youtube.com/watch?v=1");

    #[test]
    fn of_a_browser_and_plasma_the_one_with_a_link_is_left() {
        let (own, plasma) = (["firefox.instance_1"], ["plasma-browser-integration"]);
        let says = |link, pid, speaks_for| move || browser("Song", "Artist", link, pid, speaks_for);
        assert_eq!(
            left(says(None, Some(7), None), says(PAGE, Some(8), Some(7))),
            plasma
        );
        assert_eq!(
            left(says(PAGE, Some(7), None), says(None, Some(8), Some(7))),
            own
        );
        assert_eq!(
            left(says(PAGE, Some(7), None), says(PAGE, Some(8), Some(7))),
            plasma
        );
        assert_eq!(
            left(says(None, Some(7), None), says(None, Some(8), Some(7))),
            plasma
        );
        // One that says whose song it is comes first.
        let by = |artist, link, pid, speaks_for| {
            move || browser("Song", artist, link, Some(pid), speaks_for)
        };
        assert_eq!(
            left(by("Artist", None, 7, None), by("", PAGE, 8, Some(7))),
            own
        );
        assert_eq!(
            left(by("", PAGE, 7, None), by("Artist", None, 8, Some(7))),
            plasma
        );
        assert_eq!(left(by("", PAGE, 7, None), by("", None, 8, Some(7))), own);
    }

    #[test]
    fn of_a_browser_and_plasma_the_one_whose_buttons_work_is_left() {
        let (own, plasma) = (["firefox.instance_1"], ["plasma-browser-integration"]);
        let says = |artist, link, (pid, speaks_for), off| {
            move || {
                let mut answer = browser("Song", artist, link, Some(pid), speaks_for);
                answer.player = with(answer.player, [(off, false.into())]);
                answer
            }
        };
        let (its, theirs) = ((7, None), (8, Some(7)));
        for off in [
            "CanControl",
            "CanPause",
            "CanGoNext",
            "CanGoPrevious",
            "CanSeek",
        ] {
            let (works, not) = (says("", None, its, ""), says("Artist", PAGE, theirs, off));
            assert_eq!(left(works, not), own, "{off}");
            let (works, not) = (says("", None, theirs, ""), says("Artist", PAGE, its, off));
            assert_eq!(left(not, works), plasma, "{off}");
        }
        // Nor does one move that says neither its track nor where it is.
        let song = ("Home", "Artist");
        let one = one_of(
            tab(song, None, false, "Playing", (true, true)),
            tab(song, PAGE, true, "Playing", (true, false)),
        );
        assert_eq!(
            (one.id.as_str(), one.can.seek),
            ("org.mpris.MediaPlayer2.firefox.instance_1", true)
        );
        assert_eq!((one.url.as_deref(), one.position_ms), (PAGE, Some(12_345)));
    }

    #[test]
    fn a_place_can_be_asked_for_with_a_track_or_a_place_to_go_from() {
        let seeks = |id: &'static str, has_place: bool| {
            let mut player = with(
                spotify(),
                [(
                    "Metadata",
                    track([("xesam:title", "Song".into()), ("mpris:trackid", id.into())]),
                )],
            );
            if !has_place {
                player.remove("Position");
            }
            one("a", answer("A", player)).can.seek
        };
        for (id, has_place, does) in [
            ("/track/1", true, true),
            ("/track/1", false, true),
            ("spotify:track:1", true, true),
            ("spotify:track:1", false, false),
            ("", false, false),
        ] {
            assert_eq!(seeks(id, has_place), does, "{id} {has_place}");
        }
    }

    #[test]
    fn one_browser_says_its_page_in_two_ways() {
        let both = ["firefox.instance_1", "plasma-browser-integration"];
        let own = |title| move || browser(title, "", PAGE, Some(7), None);
        let plasma = |title| move || browser(title, "Artist", PAGE, Some(8), Some(7));
        assert_eq!(left(own("Song - YouTube"), plasma("Song")).len(), 1);
        assert_eq!(left(own("Song"), plasma("Song - YouTube")).len(), 1);
        // Two tabs, each said by one of them.
        assert_eq!(left(own("Song"), plasma("Another")), both);
        let by = |title, artist| move || browser(title, artist, None, Some(7), None);
        assert_eq!(left(by("Song Again", "Someone"), plasma("Song")), both);
        assert_eq!(left(by("Song Again", "Artist"), plasma("Song")).len(), 1);
        assert_eq!(left(own("Song Again"), plasma("Song")).len(), 1);
    }

    #[test]
    fn two_tabs_whose_songs_have_like_names_are_two() {
        let both = ["firefox.instance_1", "plasma-browser-integration"];
        let tab = |title, link, pid, speaks_for, plays: &'static str| {
            move || {
                let said = browser(title, "Artist", link, Some(pid), speaks_for);
                Answer {
                    player: with(said.player, [("PlaybackStatus", plays.into())]),
                    ..said
                }
            }
        };
        let other = Some("https://music.youtube.com/watch?v=2");
        let own = |title, link, plays| tab(title, link, 7, None, plays);
        let plasma = |link, plays| tab("Home", link, 8, Some(7), plays);
        // By their links, whatever each is named.
        for title in ["Home Again", "Home"] {
            assert_eq!(
                left(own(title, PAGE, "Playing"), plasma(other, "Playing")),
                both
            );
        }
        // Without them, by which plays. The very same name is one song's, said by one of the two a moment later.
        for link in [None, PAGE] {
            assert_eq!(
                left(own("Home Again", None, "Playing"), plasma(link, "Paused")),
                both
            );
            assert_eq!(
                left(own("Home Again", None, "Playing"), plasma(link, "Playing")),
                both[1..]
            );
            assert_eq!(
                left(own("Home", None, "Playing"), plasma(link, "Paused")),
                both[..1]
            );
        }
    }

    #[test]
    fn a_paused_tab_with_another_recording_of_the_song_that_plays_is_another() {
        let tab = |link: Option<&'static str>,
                   speaks_for: Option<i32>,
                   seconds: u64,
                   plays: &'static str| {
            move || {
                let mut song = HashMap::from([
                    ("xesam:title", Variant::from("Home")),
                    ("xesam:artist", "Artist".into()),
                    ("mpris:length", (seconds * 1_000_000).into()),
                ]);
                song.extend(link.map(|link| ("xesam:url", link.into())));
                song.extend(speaks_for.map(|pid| ("kde:pid", pid.into())));
                let says = [("Metadata", song.into()), ("PlaybackStatus", plays.into())];
                Answer {
                    pid: Some(if speaks_for.is_some() { 8 } else { 7 }),
                    ..answer("Firefox", with(spotify(), says))
                }
            }
        };
        let both = ["firefox.instance_1", "plasma-browser-integration"];
        let own = |plays| tab(None, None, 180, plays);
        // By its process, and in a sandbox, by its song.
        for pid in [7, 9] {
            let plasma = |seconds, plays| tab(PAGE, Some(pid), seconds, plays);
            assert_eq!(left(own("Playing"), plasma(240, "Paused")), both);
            assert_eq!(left(own("Paused"), plasma(240, "Playing")), both);
            assert_eq!(left(own("Playing"), plasma(183, "Paused")), both);
            // One of the two says a moment later that it's paused, or how long the page's next song is.
            assert_eq!(left(own("Playing"), plasma(182, "Paused")), both[..1]);
            assert_eq!(left(own("Playing"), plasma(178, "Paused")), both[..1]);
            assert_eq!(left(own("Paused"), plasma(182, "Playing")), both[1..]);
            assert_eq!(left(own("Playing"), plasma(240, "Playing")), both[1..]);
        }
    }

    #[test]
    fn a_paused_tab_elsewhere_in_the_song_that_plays_is_another() {
        let at = |seconds: Option<i64>, plays: &'static str, link, speaks_for| {
            move || {
                let pid = if speaks_for == Some(7) { 8 } else { 7 };
                let said = browser("Home", "Artist", link, Some(pid), speaks_for);
                let mut player = with(said.player, [("PlaybackStatus", plays.into())]);
                player.remove("Position");
                if let Some(seconds) = seconds {
                    player = with(player, [("Position", (seconds * 1_000_000).into())]);
                }
                Answer { player, ..said }
            }
        };
        let both = ["firefox.instance_1", "plasma-browser-integration"];
        for (own, theirs, plays, expected) in [
            (Some(120), Some(30), "Paused", &both[..]),
            (Some(120), Some(126), "Paused", &both),
            // The same one, said a moment later, or another that doesn't say where it is: either way, the one that plays.
            (Some(120), Some(115), "Paused", &both[..1]),
            (Some(120), None, "Paused", &both[..1]),
            (None, Some(30), "Paused", &both[..1]),
            // One of two that play says where it was a while ago.
            (Some(120), Some(30), "Playing", &both[1..]),
        ] {
            let left = left(
                at(own, "Playing", None, None),
                at(theirs, plays, PAGE, Some(7)),
            );
            assert_eq!(left, expected, "{own:?} {theirs:?} {plays}");
        }
    }

    #[test]
    fn what_one_of_the_two_leaves_out_the_other_says() {
        let tab = |artist: &'static str,
                   album: &'static str,
                   more: &[(&'static str, Variant<'static>)]| {
            let mut song = HashMap::from([
                ("xesam:title", Variant::from("Band - Song")),
                ("xesam:artist", artist.into()),
                ("xesam:album", album.into()),
            ]);
            song.extend(more.iter().cloned());
            ("Metadata", Variant::from(song))
        };
        let said = |pid, plays: &'static str, metadata| Answer {
            pid: Some(pid),
            ..answer(
                "Firefox",
                with(spotify(), [metadata, ("PlaybackStatus", plays.into())]),
            )
        };
        let look = |own: Answer, plasma: Answer| {
            let answers = vec![
                ("firefox.instance_1", Some(own)),
                ("plasma-browser-integration", Some(plasma)),
            ];
            look(&mut Memory::default(), answers, 0)
        };
        let length = || ("mpris:length", Variant::from(200_000_000_u64));
        let link = || {
            (
                "xesam:url",
                Variant::from("https://www.youtube.com/watch?v=1"),
            )
        };
        let speaks_for = |pid: i32| ("kde:pid", Variant::from(pid));
        // Firefox knows who, and Plasma which page.
        let own = said(7, "Playing", tab("Someone", "", &[]));
        let sessions = look(
            own,
            said(
                8,
                "Playing",
                tab("", "Album", &[link(), length(), speaks_for(7)]),
            ),
        );
        let [one] = &sessions[..] else {
            panic!("{sessions:?}")
        };
        assert_eq!(one.id, "org.mpris.MediaPlayer2.firefox.instance_1");
        assert_eq!(
            (one.artist.as_str(), one.album.as_str()),
            ("Someone", "Album")
        );
        assert_eq!(
            one.url.as_deref(),
            Some("https://www.youtube.com/watch?v=1")
        );
        assert_eq!(one.duration_ms, Some(200_000));
        // The other way round, and what the one that's left says stays.
        let own = said(7, "Playing", tab("Someone", "Album", &[length()]));
        let sessions = look(
            own,
            said(8, "Playing", tab("Someone", "", &[link(), speaks_for(7)])),
        );
        let [one] = &sessions[..] else {
            panic!("{sessions:?}")
        };
        assert_eq!(one.id, "org.mpris.MediaPlayer2.plasma-browser-integration");
        assert_eq!(
            (one.album.as_str(), one.duration_ms),
            ("Album", Some(200_000))
        );
        // One that's paused may be another tab, or in a sandbox another browser. Told by its process and by where it is in a song of
        // that length, it's the one that plays, said a moment later.
        for (pid, artist, plays, long, has_link) in [
            (42, "Someone", "Paused", true, false),
            (42, "Someone", "Playing", false, true),
            (7, "", "Paused", true, true),
            (7, "", "Paused", false, false),
            (7, "Someone", "Paused", false, false),
            (7, "Someone", "Playing", false, true),
        ] {
            let long = if long { vec![length()] } else { vec![] };
            let own = said(7, "Playing", tab("Someone", "Album", &long));
            let more = [vec![link(), speaks_for(pid)], long].concat();
            let sessions = look(own, said(8, plays, tab(artist, "Album", &more)));
            let [one] = &sessions[..] else {
                panic!("{sessions:?}")
            };
            assert_eq!(one.url.is_some(), has_link, "{pid} {plays} {more:?}");
        }
    }

    /// What a tab of Firefox's says, or Plasma's extension of it: [says] are its song's length and its place.
    fn tab(
        (title, artist): (&'static str, &'static str),
        link: Option<&'static str>,
        by_plasma: bool,
        plays: &'static str,
        says: (bool, bool),
    ) -> Answer {
        let mut song = HashMap::from([
            ("xesam:title", Variant::from(title)),
            ("xesam:artist", artist.into()),
        ]);
        song.extend(link.map(|link| ("xesam:url", link.into())));
        song.extend(says.0.then(|| ("mpris:length", 200_000_000_u64.into())));
        song.extend(by_plasma.then(|| ("kde:pid", 7.into())));
        let mut player = with(
            spotify(),
            [("Metadata", song.into()), ("PlaybackStatus", plays.into())],
        );
        if !says.1 {
            player.remove("Position");
        }
        Answer {
            pid: Some(if by_plasma { 8 } else { 7 }),
            ..answer("Firefox", player)
        }
    }

    /// The one session left of the browser's own and Plasma's.
    fn one_of(own: Answer, plasma: Answer) -> Session {
        let answers = vec![
            ("firefox.instance_1", Some(own)),
            ("plasma-browser-integration", Some(plasma)),
        ];
        let sessions = look(&mut Memory::default(), answers, 0);
        let [one] = &sessions[..] else {
            panic!("{sessions:?}")
        };
        one.clone()
    }

    #[test]
    fn a_paused_tab_lends_nothing_when_one_of_the_two_does_not_say_where_it_is() {
        let song = ("Home", "Artist");
        for (own, theirs, link) in [
            ((true, true), (true, true), PAGE),
            ((false, true), (true, true), None),
            ((true, true), (false, true), None),
            ((true, false), (true, true), None),
            ((true, true), (true, false), None),
        ] {
            let one = one_of(
                tab(song, None, false, "Playing", own),
                tab(song, PAGE, true, "Paused", theirs),
            );
            assert_eq!(one.url.as_deref(), link, "{own:?} {theirs:?}");
        }
    }

    #[test]
    fn one_that_does_not_say_where_the_song_is_leaves_it_as_the_other_says_it() {
        let at = |link, by_plasma, has_place, speed: Option<f64>| {
            let mut tab = tab(
                ("Home", "Artist"),
                link,
                by_plasma,
                "Playing",
                (true, has_place),
            );
            tab.player.remove("Rate");
            if let Some(speed) = speed {
                tab.player = with(tab.player, [("Rate", speed.into())]);
            }
            tab
        };
        for (own, theirs, place) in [
            (
                at(None, false, true, Some(1.5)),
                at(PAGE, true, false, Some(1.0)),
                (Some(12_345), Some(1.5)),
            ),
            (
                at(PAGE, false, true, Some(1.5)),
                at(PAGE, true, false, None),
                (Some(12_345), Some(1.5)),
            ),
            (
                at(PAGE, false, false, None),
                at(None, true, true, Some(1.5)),
                (Some(12_345), Some(1.5)),
            ),
            // One that says where it is but not how fast says nothing against what the other does.
            (
                at(None, false, true, None),
                at(PAGE, true, false, Some(2.0)),
                (Some(12_345), Some(2.0)),
            ),
            // What's shown as it says it stays so.
            (
                at(None, false, true, Some(1.5)),
                at(PAGE, true, true, None),
                (Some(12_345), None),
            ),
            (
                at(None, false, false, Some(1.5)),
                at(PAGE, true, false, None),
                (None, None),
            ),
        ] {
            let one = one_of(own, theirs);
            assert_eq!((one.position_ms, one.speed), place);
            assert_eq!(one.url.as_deref(), PAGE);
        }
        // One that's moved by its track alone has as many buttons, and its place is the other's.
        let mut theirs = at(PAGE, true, false, None);
        let song = track([
            ("xesam:title", "Home".into()),
            ("xesam:artist", "Artist".into()),
            ("mpris:trackid", "/track/1".into()),
            ("kde:pid", 7.into()),
        ]);
        theirs.player = with(theirs.player, [("Metadata", song)]);
        let one = one_of(at(None, false, true, Some(1.5)), theirs);
        assert_eq!(one.id, "org.mpris.MediaPlayer2.plasma-browser-integration");
        assert_eq!((one.position_ms, one.speed), (Some(12_345), Some(1.5)));
    }

    #[test]
    fn one_that_says_no_title_yet_leaves_the_song_as_the_other_says_it() {
        for (own, theirs, id) in [
            (("Home", None), ("", PAGE), "firefox.instance_1"),
            (("", PAGE), ("Home", None), "plasma-browser-integration"),
        ] {
            let says = (true, true);
            let one = one_of(
                tab((own.0, "Artist"), own.1, false, "Playing", says),
                tab((theirs.0, "Artist"), theirs.1, true, "Playing", says),
            );
            assert_eq!((one.title.as_str(), one.url.as_deref()), ("Home", PAGE));
            assert_eq!(&one.id[PREFIX.len()..], id);
        }
    }

    #[test]
    fn the_one_that_says_who_plays_the_song_says_its_name() {
        let says = (true, true);
        for (own, theirs, song) in [
            (
                ("Home - YouTube Music", ""),
                ("Home", "Band"),
                ("Home", "Band"),
            ),
            (("Home", "Band"), ("Home - YouTube", ""), ("Home", "Band")),
            (("Home", ""), ("", "Band"), ("Home", "Band")),
            (("Home - YouTube", ""), ("Home", ""), ("Home - YouTube", "")),
            // With who plays it, each is the song's own name, as a page gives both or neither.
            (
                ("Home - Live", "Band"),
                ("Home", "Band"),
                ("Home - Live", "Band"),
            ),
        ] {
            // The browser's own is the one with more buttons that work, so it's the one left.
            let mut plasma = tab(theirs, PAGE, true, "Playing", says);
            plasma.player = with(plasma.player, [("CanGoNext", false.into())]);
            let one = one_of(tab(own, None, false, "Playing", says), plasma);
            assert_eq!(&one.id[PREFIX.len()..], "firefox.instance_1");
            assert_eq!((one.title.as_str(), one.artist.as_str()), song, "{own:?}");
            assert_eq!(one.url.as_deref(), PAGE);
            // Pressed, it's still the browser's own that's asked, by what it says itself.
            let now = session(&one.id, &tab(own, None, false, "Playing", says));
            assert_eq!(now.or_moved_on(&one), Ok(()), "{own:?}");
        }
    }

    #[test]
    fn a_player_is_at_the_song_shown_when_another_said_who_plays_it() {
        let own = |title, artist| tab((title, artist), PAGE, false, "Playing", (true, true));
        let plasma = tab(("Home", "Artist"), None, true, "Paused", (true, true));
        let one = one_of(own("Home", ""), plasma);
        assert_eq!((one.artist.as_str(), one.url.as_deref()), ("Artist", PAGE));
        let now = |title, artist| session(&one.id, &own(title, artist)).or_moved_on(&one);
        assert_eq!(now("Home", ""), Ok(()));
        assert!(now("Home", "Someone").is_err() && now("Away", "").is_err());
    }

    #[test]
    fn songs_of_two_albums_are_of_two_tabs() {
        let both = ["firefox.instance_1", "plasma-browser-integration"];
        let tab =
            |album: &'static str, link: Option<&'static str>, pid: u32, speaks_for: Option<i32>| {
                move || {
                    let mut song = HashMap::from([
                        ("xesam:title", Variant::from("Home")),
                        ("xesam:artist", "Artist".into()),
                        ("xesam:album", album.into()),
                    ]);
                    song.extend(link.map(|link| ("xesam:url", link.into())));
                    song.extend(speaks_for.map(|pid| ("kde:pid", pid.into())));
                    Answer {
                        pid: Some(pid),
                        ..answer("Firefox", with(spotify(), [("Metadata", song.into())]))
                    }
                }
            };
        // By its process, and in a sandbox, by its song.
        for pid in [7, 9] {
            let plasma = |album| tab(album, PAGE, 8, Some(pid));
            let own = |album| tab(album, None, 7, None);
            assert_eq!(left(own("Studio"), plasma("Live")), both);
            assert_eq!(left(own("Studio"), plasma("Studio")), both[1..]);
            // One of the two may not say it.
            assert_eq!(left(own(""), plasma("Live")), both[1..]);
            assert_eq!(left(own("Studio"), plasma("")), both[1..]);
        }
    }

    #[test]
    fn a_browser_in_a_sandbox_is_told_by_its_song() {
        let both = ["firefox.instance_1", "plasma-browser-integration"];
        for (pid, speaks_for) in [
            (Some(2), Some(7)),
            (None, Some(7)),
            (Some(2), None),
            (None, None),
        ] {
            let own = |title, artist| move || browser(title, artist, None, pid, None);
            let plasma = move || browser("Song", "Artist", PAGE, Some(8), speaks_for);
            assert_eq!(left(own("Song", "Artist"), plasma), both[1..]);
            assert_eq!(left(own("Song", "Someone"), plasma), both);
            assert_eq!(left(own("Song - YouTube", "Artist"), plasma), both);
        }
    }

    #[test]
    fn of_two_browsers_plasma_says_what_the_one_it_speaks_for_does() {
        let ids = |firefox: &'static str, chrome: &'static str| {
            let own = |title, pid| Some(browser(title, "Artist", None, Some(pid), None));
            let plasma = browser("Song", "Artist", PAGE, Some(9), Some(8));
            let answers = vec![
                ("firefox.instance_1", own(firefox, 7)),
                ("google-chrome.instance8", own(chrome, 8)),
                ("plasma-browser-integration", Some(plasma)),
            ];
            let sessions = look(&mut Memory::default(), answers, 0).into_iter();
            let names = sessions.map(|session| session.id[PREFIX.len()..].to_string());
            names.collect::<Vec<_>>()
        };
        let (firefox, plasma) = ("firefox.instance_1", "plasma-browser-integration");
        for _ in 0..20 {
            assert_eq!(ids("Song", "Song"), [firefox, plasma]);
            assert_eq!(ids("Song", "Song - YouTube"), [firefox, plasma]);
            // The one it speaks for is at another tab's.
            assert_eq!(
                ids("Song", "Another"),
                [firefox, "google-chrome.instance8", plasma]
            );
        }
    }

    #[test]
    fn two_browsers_plasma_speaks_for_are_two() {
        let plasma = |link, speaks_for| browser("Song", "Artist", link, None, Some(speaks_for));
        let answers = vec![
            ("plasma-browser-integration", Some(plasma(None, 7))),
            (
                "plasma-browser-integration.instance9",
                Some(plasma(PAGE, 9)),
            ),
        ];
        let sessions = look(&mut Memory::default(), answers, 0);
        let urls: Vec<Option<&str>> = sessions
            .iter()
            .map(|session| session.url.as_deref())
            .collect();
        assert_eq!(urls, [None, PAGE]);
    }

    #[test]
    fn a_paused_browser_doesnt_hide_the_one_that_plays() {
        // In a sandbox, neither has the process Plasma speaks for.
        let at = |status: &'static str, pid, speaks_for: Option<i32>| {
            linked(
                status,
                pid,
                speaks_for,
                PAGE.filter(|_| speaks_for.is_some()),
            )
        };
        fn linked(
            status: &'static str,
            pid: u32,
            speaks_for: Option<i32>,
            link: Option<&'static str>,
        ) -> Option<Answer> {
            let said = browser("Song", "Artist", link, Some(pid), speaks_for);
            let player = with(said.player, [("PlaybackStatus", status.into())]);
            Some(Answer { player, ..said })
        }
        let (firefox, chromium, plasma) = (
            "firefox.instance_1",
            "chromium.instance2",
            "plasma-browser-integration",
        );
        let (plays, paused) = ("Playing", "Paused");
        let ids = |answers| {
            let sessions = look(&mut Memory::default(), answers, 0).into_iter();
            let names = sessions.map(|session| session.id[PREFIX.len()..].to_string());
            names.collect::<Vec<_>>()
        };
        for _ in 0..20 {
            for (first, second, left) in [
                (plays, paused, [firefox, plasma]),
                (paused, plays, [chromium, plasma]),
            ] {
                let own = [
                    (firefox, at(first, 7, None)),
                    (chromium, at(second, 8, None)),
                ];
                let mut answers = Vec::from(own);
                answers.push((plasma, at(paused, 9, Some(42))));
                assert_eq!(ids(answers), left);
            }
        }
        // With only the one that plays, nothing says it's the paused one's.
        let alone = |own, theirs| {
            ids(vec![
                (firefox, at(own, 7, None)),
                (plasma, at(theirs, 9, Some(42))),
            ])
        };
        assert_eq!(alone(plays, paused), [firefox]);
        assert_eq!(alone(paused, plays), [plasma]);
        assert_eq!(alone(plays, plays), [plasma]);
        // Nor with a link that the one that plays doesn't say.
        for (own, theirs, left) in [
            (paused, plays, plasma),
            (plays, paused, firefox),
            (plays, plays, firefox),
        ] {
            let answers = vec![
                (firefox, linked(own, 7, None, PAGE)),
                (plasma, linked(theirs, 9, Some(42), None)),
            ];
            assert_eq!(ids(answers), [left], "{own} {theirs}");
        }
        // The browser it speaks for may say it a moment later.
        let own = |own| {
            ids(vec![
                (firefox, at(own, 7, None)),
                (plasma, at(paused, 9, Some(7))),
            ])
        };
        assert_eq!(own(plays), [firefox]);
        assert_eq!(own(paused), [plasma]);
    }

    #[test]
    fn what_plays_goes_on_beside_a_paused_tab_that_does_not_say_where_it_is() {
        let mut memory = Memory::default();
        for (seconds, position) in [(0, 120_u64), (1, 121), (2, 122)] {
            let own = browser("Home", "Artist", None, Some(7), None);
            let place = ("Position", Variant::from(position as i64 * 1_000_000));
            let own = Answer {
                player: with(own.player, [("PlaybackStatus", "Playing".into()), place]),
                ..own
            };
            let theirs = browser("Home", "Artist", PAGE, Some(8), Some(7));
            let mut paused = with(theirs.player, [("PlaybackStatus", "Paused".into())]);
            paused.remove("Position");
            let answers = vec![
                ("firefox.instance_1", Some(own)),
                (
                    "plasma-browser-integration",
                    Some(Answer {
                        player: paused,
                        ..theirs
                    }),
                ),
            ];
            let sessions = look(&mut memory, answers, seconds);
            let [one] = &sessions[..] else {
                panic!("{sessions:?}")
            };
            assert!(one.id.ends_with("firefox.instance_1") && one.playing);
            assert_eq!(one.position_ms, Some(position * 1000));
        }
    }

    #[test]
    fn a_player_that_is_no_browser_is_no_double() {
        let own = || Answer {
            pid: Some(7),
            ..answer(
                "Spotify",
                with(
                    spotify(),
                    [(
                        "Metadata",
                        track([
                            ("xesam:title", "Song".into()),
                            ("xesam:artist", "Artist".into()),
                        ]),
                    )],
                ),
            )
        };
        assert_eq!(
            left(own, || browser("Song", "Artist", PAGE, Some(8), Some(7))).len(),
            2
        );
    }

    #[test]
    fn plasma_alone_is_left_as_it_is() {
        let sessions = look(
            &mut Memory::default(),
            vec![(
                "plasma-browser-integration",
                Some(browser("Song", "Artist", PAGE, Some(8), Some(7))),
            )],
            0,
        );
        assert_eq!((sessions.len(), sessions[0].url.as_deref()), (1, PAGE));
    }

    #[test]
    fn seeks_to_a_place_in_the_track_when_it_has_an_id() {
        let to = |us| {
            Some(Jump::To(
                OwnedObjectPath::try_from("/com/spotify/track/1").unwrap(),
                us,
            ))
        };
        for at in [None, Some(12_345)] {
            assert_eq!(jump(&spotify(), 60_000, at), to(60_000_000));
            assert_eq!(jump(&spotify(), 0, at), to(0));
            assert_eq!(jump(&spotify(), u64::MAX, at), None);
            assert_eq!(jump(&spotify(), i64::MAX as u64, at), None);
        }
    }

    #[test]
    fn seeks_from_where_it_is_when_it_has_none() {
        for id in [
            Variant::from("spotify:track:1"),
            ObjectPath::from_static_str_unchecked(NO_TRACK).into(),
            1_i64.into(),
        ] {
            let player = with(spotify(), [("Metadata", track([("mpris:trackid", id)]))]);
            assert_eq!(
                jump(&player, 60_000, Some(12_345)),
                Some(Jump::By(47_655_000))
            );
            assert_eq!(jump(&player, 0, Some(12_345)), Some(Jump::By(-12_345_000)));
            assert_eq!(jump(&player, 60_000, None), None);
            assert_eq!(jump(&player, 60_000, Some(u64::MAX)), None);
        }
        assert_eq!(jump(&Properties::new(), 0, None), None);
    }

    #[test]
    fn where_a_player_is_counts_the_time_since_it_said_so() {
        let mut memory = Memory::default();
        let at = |us: i64| answer("A", with(spotify(), [("Position", us.into())]));
        let place = |memory: &Memory, us: i64, now| {
            memory.place(
                "org.mpris.MediaPlayer2.a",
                &at(us),
                Duration::from_millis(now),
            )
        };
        // Nothing is known of it but what it says.
        assert_eq!(place(&memory, 12_345_678, 0), Some(12_345));
        // It was moved to 40 seconds, and says so for as long as it plays on.
        look(&mut memory, vec![("a", Some(at(5_000_000)))], 0);
        look(&mut memory, vec![("a", Some(at(40_000_000)))], 1_000);
        assert_eq!(place(&memory, 40_000_000, 31_000), Some(70_000));
        // That's not something to remember: the next look counts it by itself.
        assert_eq!(place(&memory, 40_000_000, 31_000), Some(70_000));
        assert_eq!(place(&memory, 90_000_000, 31_000), Some(90_000));
        // One that says 0 while it plays doesn't say where it is.
        assert_eq!(place(&memory, 0, 31_000), None);
    }

    #[test]
    fn reads_a_value_in_more_than_one_variant() {
        let wrapped = Variant::Variant(Box::new(Variant::Variant(Box::new("Paused".into()))));
        assert!(
            !one(
                "a",
                answer("A", with(spotify(), [("PlaybackStatus", wrapped)]))
            )
            .playing
        );
        let wrapped = Variant::Variant(Box::new(Variant::Variant(Box::new(false.into()))));
        assert!(
            !one("a", answer("A", with(spotify(), [("CanSeek", wrapped)])))
                .can
                .seek
        );
    }
}
