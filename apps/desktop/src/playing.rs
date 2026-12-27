//! What this computer's players play, followed from one look at them to the next.

use crosstune_core::Song;
use crosstune_core::links::{Input, parse, service_for};
use crosstune_core::lyrics::{is_same_length, is_same_recording};
use crosstune_core::players::{music_video, names_no_song, page_song, session_song};
use crosstune_core::services::{ItemType, Service};
use crosstune_device::Session;
use std::time::{Duration, Instant};

/// A player's place that is off by no more than this from where it was going is the same: they round it, each their own way.
const SAME_PLACE: Duration = Duration::from_millis(400);
/// More than any song's names take. They're read each second.
const MOST_BYTES: usize = 3_000;

/// The song a player plays, and where in it.
#[derive(Clone, Debug, PartialEq)]
pub struct Playing {
    pub session: Session,
    pub song: Song,
    /// How long it is, as its player last said.
    length_ms: Option<u64>,
    /// Where in the song it was, in milliseconds, and when; none when the player doesn't say.
    place: Option<(u64, Instant)>,
}

impl Playing {
    /// Where in the song it is at `now`.
    pub fn position_ms(&self, now: Instant) -> Option<u64> {
        let (position, at) = self.place?;
        let gone = if self.session.playing { now.saturating_duration_since(at).as_millis() as f64 * self.speed() } else { 0. };
        let position = position.saturating_add(gone as u64);
        Some(self.session.duration_ms.map_or(position, |length| position.min(length)))
    }

    /// How fast it goes on, as someone can slow a song down to learn it.
    pub fn speed(&self) -> f64 {
        self.session.speed.unwrap_or(1.)
    }

    /// Where it was in the song, and when.
    pub fn place(&self) -> Option<(u64, Instant)> {
        self.place
    }

    /// The song, as long as its player now says it is.
    pub fn song_now(&self) -> Song {
        Song { length_ms: self.length_ms, ..self.song.clone() }
    }

    /// Whether it's this song, as long as the player now says it is.
    pub fn plays(&self, song: &Song) -> bool {
        is_same_recording(&self.song_now(), song)
    }

    /// The song playing among what players say at `now`, the one shown `before` for as long as it plays, and still once all are
    /// paused.
    pub fn among(sessions: Vec<Session>, before: Option<&Self>, now: Instant) -> Option<Self> {
        let is_before = |session: &Session| before.is_some_and(|before| before.session.id == session.id);
        let songs = sessions.into_iter().filter_map(|session| Some((song_of(&session)?, session)));
        // The first of those that rank the same.
        let best = songs.min_by_key(|(_, session)| (!session.playing, !is_before(session)))?;
        let (song, session) = best;
        // A player can say a little more or less of its length later on, and the words shown are still its.
        let is_shown = |before: &&Self| is_before(&session) && is_still(&before.song, &song);
        let song = before.filter(is_shown).map(|before| before.song.clone()).unwrap_or(song);
        let its = before.filter(|before| is_before(&session) && before.song == song);
        let length_ms = session.duration_ms.or_else(|| its?.length_ms);
        let said = session.position_ms.map(|position| (position, now));
        let going = its
            .filter(|before| before.session.playing == session.playing && before.session.speed == session.speed)
            .filter(|before| {
                let (Some(going), Some((said, _))) = (before.position_ms(now), said) else { return false };
                going.abs_diff(said) < SAME_PLACE.as_millis() as u64
            })
            .and_then(|before| before.place);
        Some(Self { session, song, length_ms, place: going.or(said) })
    }

    /// The same song, moved to a place in it, until the player says so itself.
    pub fn moved_to(&self, position_ms: u64, now: Instant) -> Self {
        Self { place: Some((position_ms, now)), ..self.clone() }
    }

    /// The same song playing or paused, until the player says so itself.
    pub fn toggled(&self, now: Instant) -> Self {
        let place = self.position_ms(now).map(|position| (position, now));
        Self { session: Session { playing: !self.session.playing, ..self.session.clone() }, place, ..self.clone() }
    }
}

/// The song a player plays, or none for anything else: a name longer than any song's, which would take long to read, an ad, a radio's or a recording's name, or a video that doesn't say it's
/// music, so nobody's other videos are looked up.
pub fn song_of(session: &Session) -> Option<Song> {
    let (title, artist) = (&session.title, &session.artist);
    if session.ad || [title, artist, &session.album].iter().any(|name| name.len() > MOST_BYTES) {
        return None;
    }
    let song = if session.browser {
        let service = session.url.as_deref().map(service_for);
        match service {
            Some(Some(service)) => page_song(Some(service), title, artist, &session.album),
            // Only a song has an album.
            None if !session.album.trim().is_empty() => named(title, artist),
            _ => music_video(title, artist, false),
        }
    } else {
        named(title, artist)
    }?;
    let album = Some(session.album.trim()).filter(|album| !album.is_empty()).map(str::to_string);
    Some(Song { album: song.album.clone().or(album), length_ms: session.duration_ms, url: address_of(session), ..song })
}

/// The address of the song a player plays, on its service's site: Spotify's app only says "spotify:track:...". A page's is one only on
/// YouTube, where the page is what plays: elsewhere someone can look at one song while another plays, and an album's or a playlist's is
/// no song's anywhere.
fn address_of(session: &Session) -> Option<String> {
    let url = session.url.as_ref()?;
    let Some(Input::Link(link)) = parse(url) else { return (!session.browser).then(|| url.clone()) };
    let is_what_plays = !session.browser || matches!(link.service, Service::Youtube | Service::YoutubeMusic);
    (link.item == ItemType::Track && is_what_plays).then_some(link.url)
}

/// Whether `now` is the song `before` was, but for a length that's off by no more than two sites' are, or no longer said.
fn is_still(before: &Song, now: &Song) -> bool {
    let is_as_long = before.length_ms.is_some() && is_same_length(before.length_ms, now.length_ms);
    is_as_long && *now == Song { length_ms: now.length_ms, ..before.clone() }
}

fn named(title: &str, artist: &str) -> Option<Song> {
    session_song(title, artist).filter(|_| !names_no_song(title, artist))
}

#[cfg(test)]
mod tests {
    use super::*;

    fn session(id: &str, playing: bool) -> Session {
        Session {
            id: id.to_string(),
            title: format!("Song {id}"),
            artist: "Band".to_string(),
            duration_ms: Some(200_000),
            position_ms: Some(10_000),
            playing,
            ..Session::default()
        }
    }

    fn page(title: &str, artist: &str, album: &str, url: Option<&str>) -> Session {
        let (title, artist, album) = (title.to_string(), artist.to_string(), album.to_string());
        Session { browser: true, title, artist, album, url: url.map(str::to_string), ..Session::default() }
    }

    fn title(session: &Session) -> Option<(String, String)> {
        song_of(session).map(|song| (song.title, song.artist))
    }

    fn song(title: &str, artist: &str) -> Option<(String, String)> {
        Some((title.to_string(), artist.to_string()))
    }

    #[test]
    fn a_player_says_its_song() {
        let uri = "spotify:track:4aawyAB9vmqN3uQ7FjRGTy";
        let playing = Session { album: " Album ".to_string(), url: Some(uri.to_string()), ..session("a", true) };
        let named = song_of(&playing);
        assert_eq!(named.as_ref().map(|song| (song.title.as_str(), song.artist.as_str())), Some(("Song a", "Band")));
        assert_eq!(named.as_ref().and_then(|song| song.album.as_deref()), Some("Album"));
        let page = "https://open.spotify.com/track/4aawyAB9vmqN3uQ7FjRGTy".to_string();
        assert_eq!(named.map(|song| (song.length_ms, song.url)), Some((Some(200_000), Some(page))));
        assert_eq!(song_of(&Session { ad: true, ..session("a", true) }), None);
        // A file with no artist, or a radio.
        assert_eq!(song_of(&Session { title: "AUD-20240101-WA0003".to_string(), artist: String::new(), ..session("a", true) }), None);
        assert_eq!(song_of(&Session::default()), None);
    }

    #[test]
    fn a_name_longer_than_any_songs_is_none() {
        let named = |bytes: usize| "a".repeat(bytes);
        assert!(song_of(&Session { title: named(3_000), ..session("a", true) }).is_some());
        assert_eq!(song_of(&Session { title: named(3_001), ..session("a", true) }), None);
        assert_eq!(song_of(&Session { artist: named(3_001), ..session("a", true) }), None);
        assert_eq!(song_of(&Session { album: named(3_001), ..session("a", true) }), None);
    }

    #[test]
    fn only_what_says_it_is_music_is_a_song_in_a_browser() {
        let youtube = Some("https://www.youtube.com/watch?v=dQw4w9WgXcQ");
        assert_eq!(title(&page("How to fix a door", "Someone", "", youtube)), None);
        assert_eq!(title(&page("Band - Song (Official Video)", "Band", "", youtube)), song("Song", "Band"));
        assert_eq!(title(&page("Band - Song", "Someone", "", youtube)), song("Song", "Band"));
        // Nothing says where it is: only one that says it's music.
        assert_eq!(title(&page("Band - Song", "Someone", "", None)), None);
        assert_eq!(title(&page("Band - Song (Official Video)", "Band", "", None)), song("Song", "Band"));
        assert_eq!(title(&page("Song", "Band", "Album", None)), song("Song", "Band"));
        assert_eq!(title(&page("Song", "Band", "", Some("https://music.youtube.com/watch?v=dQw4w9WgXcQ"))), song("Song", "Band"));
        assert_eq!(title(&page("Song", "Band", "", Some("https://open.spotify.com/"))), song("Song", "Band"));
        // Someone's upload names who plays in its title, a release is named as it is.
        for site in ["https://music.youtube.com/watch?v=dQw4w9WgXcQ", "https://soundcloud.com/someone/song"] {
            assert_eq!(title(&page("Band - Song (Official Video)", "Someone", "", Some(site))), song("Song", "Band"), "{site}");
            assert_eq!(title(&page("One - Two", "Band", "Album", Some(site))), song("One - Two", "Band"), "{site}");
            assert_eq!(title(&page("Advertisement", "", "", Some(site))), None, "{site}");
        }
        assert_eq!(title(&page("The news", "Channel", "Today", Some("https://example.com/news"))), None);
    }

    fn ids(sessions: &[(&str, bool)], before: Option<&Playing>) -> Option<String> {
        let sessions = sessions.iter().map(|(id, playing)| session(id, *playing)).collect();
        Playing::among(sessions, before, Instant::now()).map(|playing| playing.session.id)
    }

    #[test]
    fn the_one_playing_is_shown_and_kept() {
        assert_eq!(ids(&[("a", false), ("b", true), ("c", true)], None).as_deref(), Some("b"));
        let before = Playing::among(vec![session("c", true)], None, Instant::now());
        assert_eq!(ids(&[("a", false), ("b", true), ("c", true)], before.as_ref()).as_deref(), Some("c"));
        assert_eq!(ids(&[("b", true), ("c", false)], before.as_ref()).as_deref(), Some("b"));
        assert_eq!(ids(&[("b", false), ("c", false)], before.as_ref()).as_deref(), Some("c"));
        assert_eq!(ids(&[("b", false)], before.as_ref()).as_deref(), Some("b"));
        assert_eq!(ids(&[], before.as_ref()), None);
        // Whatever plays that's no song is passed over.
        let ad = Session { ad: true, ..session("ad", true) };
        assert_eq!(
            Playing::among(vec![ad, session("a", false)], None, Instant::now()).map(|playing| playing.session.id).as_deref(),
            Some("a")
        );
    }

    #[test]
    fn it_plays_a_song_as_long_as_its_player_says_now() {
        let song = |length_ms| Song { title: "Song a".to_string(), artist: "Band".to_string(), length_ms, ..Song::default() };
        let first = Playing::among(vec![session("a", true)], None, Instant::now());
        assert!(first.as_ref().is_some_and(|playing| playing.plays(&song(Some(198_000))) && playing.plays(&song(None))));
        // The song shown is still the first said, and not what it's told by.
        let corrected = Session { duration_ms: Some(202_000), ..session("a", true) };
        let now = Playing::among(vec![corrected], first.as_ref(), Instant::now());
        assert_eq!(now.as_ref().and_then(|playing| playing.song.length_ms), Some(200_000));
        assert_eq!(now.as_ref().and_then(|playing| playing.song_now().length_ms), Some(202_000));
        assert!(now.as_ref().is_some_and(|playing| playing.plays(&song(Some(204_000))) && !playing.plays(&song(Some(198_000)))));
        // Once it says none, the last it said counts, for that song alone.
        let unsaid = Session { duration_ms: None, ..session("a", true) };
        let still = Playing::among(vec![unsaid.clone()], now.as_ref(), Instant::now());
        assert_eq!(still.as_ref().and_then(|playing| playing.song_now().length_ms), Some(202_000));
        assert!(still.is_some_and(|playing| playing.plays(&song(None)) && playing.plays(&song(Some(204_000)))));
        let another = Session { title: "Song b".to_string(), ..unsaid };
        assert_eq!(Playing::among(vec![another], now.as_ref(), Instant::now()).and_then(|playing| playing.song_now().length_ms), None);
        assert!(!now.is_some_and(|playing| playing.plays(&Song { title: "Song b".to_string(), ..song(None) })));
    }

    fn at(start: Instant, ms: u64) -> Instant {
        start + Duration::from_millis(ms)
    }

    fn looked(position: Option<u64>, playing: bool, before: Option<&Playing>, now: Instant) -> Option<Playing> {
        Playing::among(vec![Session { position_ms: position, ..session("a", playing) }], before, now)
    }

    fn position(playing: &Option<Playing>, now: Instant) -> Option<u64> {
        playing.as_ref().and_then(|playing| playing.position_ms(now))
    }

    #[test]
    fn a_pages_address_is_the_songs_only_where_the_page_plays_it() {
        let address = |browser: bool, url: &str| {
            song_of(&Session { browser, ..page("Song", "Band - Topic", "Album", Some(url)) }).map(|song| song.url)
        };
        let video = "https://www.youtube.com/watch?v=dQw4w9WgXcQ";
        let track = "https://www.deezer.com/track/3135556";
        for own in [video, "https://music.youtube.com/watch?v=dQw4w9WgXcQ"] {
            assert_eq!(address(true, own), Some(Some(own.to_string())));
        }
        // What's looked at while something plays, which can be another song.
        for other in [
            track,
            "https://www.deezer.com/album/7",
            "https://music.youtube.com/playlist?list=PL12345678901234567",
            "https://band.example/song",
        ] {
            assert_eq!(address(true, other), Some(None), "{other}");
        }
        // A player says its song's own, but for one that says its album's.
        for own in [track, video, "file:///song.flac"] {
            assert_eq!(address(false, own), Some(Some(own.to_string())));
        }
        assert_eq!(address(false, "https://www.deezer.com/album/7"), Some(None));
    }

    #[test]
    fn its_place_moves_with_the_clock() {
        let start = Instant::now();
        let playing = looked(Some(10_000), true, None, start);
        assert_eq!(position(&playing, at(start, 1500)), Some(11_500));
        // It ends where the song does.
        assert_eq!(position(&playing, at(start, 500_000)), Some(200_000));
        assert_eq!(position(&looked(Some(10_000), false, None, start), at(start, 1500)), Some(10_000));
        assert_eq!(position(&looked(None, true, None, start), at(start, 1500)), None);
        // A place rounded by the player doesn't take the words back and forth; a jump does.
        let next = looked(Some(10_700), true, playing.as_ref(), at(start, 1000));
        assert_eq!(position(&next, at(start, 1000)), Some(11_000));
        let jumped = looked(Some(60_000), true, playing.as_ref(), at(start, 1000));
        assert_eq!(position(&jumped, at(start, 1000)), Some(60_000));
        let back = looked(Some(10_600), true, playing.as_ref(), at(start, 1000));
        assert_eq!(position(&back, at(start, 1000)), Some(10_600));
        assert_eq!(position(&looked(None, true, playing.as_ref(), at(start, 1000)), at(start, 1000)), None);
        // One that was paused goes on from where the player says.
        let paused = looked(Some(10_000), false, None, start);
        // Until then nothing changes, so nothing is drawn again.
        assert_eq!(looked(Some(10_000), false, paused.as_ref(), at(start, 1000)), paused);
        let on = looked(Some(10_300), true, paused.as_ref(), at(start, 1000));
        assert_eq!(position(&on, at(start, 1000)), Some(10_300));
    }

    #[test]
    fn one_slowed_down_goes_on_as_slowly() {
        let start = Instant::now();
        let looked = |position_ms: u64, speed: Option<f64>, before: Option<&Playing>, now: Instant| {
            Playing::among(vec![Session { position_ms: Some(position_ms), speed, ..session("a", true) }], before, now)
        };
        let slow = looked(10_000, Some(0.75), None, start);
        assert_eq!(slow.as_ref().map(Playing::speed), Some(0.75));
        assert_eq!(position(&slow, at(start, 2000)), Some(11_500));
        // Where it was going, so what the player says a little off changes nothing.
        let next = looked(11_600, Some(0.75), slow.as_ref(), at(start, 2000));
        assert_eq!(position(&next, at(start, 2000)), Some(11_500));
        // At another speed it goes on from where the player says.
        let faster = looked(11_600, Some(1.5), slow.as_ref(), at(start, 2000));
        assert_eq!(position(&faster, at(start, 4000)), Some(14_600));
        assert_eq!(looked(10_000, None, None, start).as_ref().map(Playing::speed), Some(1.));
        // One no player has leaves it at the end.
        assert_eq!(position(&looked(10_000, Some(f64::MAX), None, start), at(start, 2000)), Some(200_000));
    }

    #[test]
    fn a_length_said_a_little_otherwise_is_no_other_song() {
        let start = Instant::now();
        let looked = |id: &str, title: &str, duration_ms: Option<u64>, before: Option<&Playing>| {
            Playing::among(vec![Session { title: title.to_string(), duration_ms, ..session(id, true) }], before, start)
        };
        let length = |playing: &Option<Playing>| playing.as_ref().and_then(|playing| playing.song.length_ms);
        let first = looked("a", "Song", Some(200_000), None);
        for (said, kept) in [(Some(203_000), 200_000), (Some(197_000), 200_000), (None, 200_000), (Some(203_001), 203_001)] {
            let next = looked("a", "Song", said, first.as_ref());
            assert_eq!(length(&next), Some(kept), "{said:?}");
            // What the player says is still what its slider goes by.
            assert_eq!(next.and_then(|next| next.session.duration_ms), said);
        }
        // Another song or player is told by its own, and so is a length said only later.
        assert_eq!(length(&looked("a", "Another", Some(201_000), first.as_ref())), Some(201_000));
        assert_eq!(length(&looked("b", "Song", Some(201_000), first.as_ref())), Some(201_000));
        assert_eq!(length(&looked("a", "Song", Some(201_000), looked("a", "Song", None, None).as_ref())), Some(201_000));
    }

    #[test]
    fn a_button_shows_at_once() {
        let start = Instant::now();
        let playing = looked(Some(10_000), true, None, start);
        let paused = playing.as_ref().map(|playing| playing.toggled(at(start, 1000)));
        assert_eq!(position(&paused, at(start, 5000)), Some(11_000));
        let again = paused.as_ref().map(|paused| paused.toggled(at(start, 5000)));
        assert_eq!(position(&again, at(start, 6000)), Some(12_000));
        let moved = playing.map(|playing| playing.moved_to(90_000, at(start, 1000)));
        assert_eq!(position(&moved, at(start, 2000)), Some(91_000));
    }
}
