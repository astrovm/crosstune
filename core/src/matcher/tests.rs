//! What the recorded scenes can't show: what's asked again, what's remembered, and what a slow or failed service comes to.

use super::memory::key;
use super::same::matches;
use super::*;
use crate::kept::{DAY_MS, tests::Paper};
use crate::replay::{Replay, answer};
use crate::web::{address, query};
use crate::web_access::{Answer as Page, Request};
use serde_json::Value;

pub(super) type Said = Result<Page, Trouble>;

/// No one who knows more.
pub(super) struct NoOne;

fn soon<'a, T: Send + 'a>(answer: T) -> Waiting<'a, T> {
    Box::pin(std::future::ready(answer))
}

impl Guide for NoOne {
    fn pick<'a>(&'a self, _: &'a Song, _: &'a [String], _: bool) -> Waiting<'a, Option<usize>> {
        soon(None)
    }
}

impl Directory for NoOne {
    fn spotify_artist<'a>(&'a self, _: &'a str) -> Waiting<'a, Result<Option<String>, Trouble>> {
        soon(Ok(None))
    }
    fn artist_aliases<'a>(&'a self, _: &'a str) -> Waiting<'a, Option<Vec<String>>> {
        soon(Some(Vec::new()))
    }
    fn linked_artist<'a>(&'a self, _: &'a Link) -> Waiting<'a, Result<Option<LinkedArtist>, Trouble>> {
        soon(Ok(None))
    }
    fn spotify_album<'a>(&'a self, _: &'a Song) -> Waiting<'a, Result<Option<String>, Trouble>> {
        soon(Ok(None))
    }
}

pub(super) fn matcher(web: &Arc<Replay>) -> Matcher {
    Matcher::new(web.clone(), Arc::new(NoOne), Arc::new(NoOne), "US")
}

pub(super) fn json(value: &Value) -> Said {
    answer(200, &value.to_string(), &[])
}

fn song(title: &str) -> Song {
    Song::of(ItemType::Track, title, "Band")
}

fn found(url: &str) -> Match {
    Match::Found { url: url.to_string(), is_lasting: true }
}

/// Deezer with a song of each name in a search, by the number at its end.
fn deezer(request: &Request) -> Said {
    let asked = address(&request.url).and_then(|url| query(&url, "q")).unwrap_or_default();
    let title = asked.trim_end_matches(" Band");
    let number: String = title.chars().filter(char::is_ascii_digit).collect();
    json(&json!({"data": [{"title": title, "artist": {"name": "Band"}, "link": format!("https://www.deezer.com/track/{number}")}]}))
}

fn asked(web: &Replay) -> usize {
    web.asked().len()
}

#[test]
fn only_what_a_service_can_look_up_is_looked_up() {
    use ItemType::{Album, Artist, Playlist, Track};
    let items = [Track, Album, Artist, Playlist];
    let matched = |target| items.map(|item| can_match(target, item));
    assert_eq!(matched(Service::Deezer), [true, true, true, false]);
    assert_eq!(matched(Service::Spotify), [true, false, false, false]);
    assert_eq!(matched(Service::Youtube), [true, false, false, false]);
    assert_eq!(matched(Service::YoutubeMusic), [true, true, true, false]);
    assert_eq!(matched(Service::Qobuz), [true, true, false, false]);
    assert_eq!(matched(Service::PrestoMusic), [false, true, false, false]);
    assert_eq!(matched(Service::AmazonMusic), [false; 4]);
    let web = Replay::answering(0, |_| Err(Trouble::Network));
    let matcher = matcher(&web);
    for (target, item) in
        [(Service::AmazonMusic, Track), (Service::Qobuz, Artist), (Service::Youtube, Album), (Service::PrestoMusic, Playlist)]
    {
        let song = Song { item, ..song("Song") };
        assert_eq!(web.run(matcher.lookup(target, &song, None, None)), Match::Missing.into());
    }
    let listed = Song { item: Playlist, tracks: vec![song("Song")], ..song("Mix") };
    assert_eq!(web.run(matcher.lookup(Service::Deezer, &listed, None, None)), Match::Missing.into());
    let found = web.run(matcher.search.find_on(Service::AmazonMusic, &song("Song"), How::default(), 0));
    assert_eq!(found.map(|answer| answer.url), Ok(None));
    assert_eq!(asked(&web), 0);
}

#[test]
fn a_miss_is_only_worth_saying_where_the_song_would_have_been_found() {
    let song = song("Song");
    let missing = |song: &Song| Service::ALL.into_iter().filter(|target| can_be_missing(*target, song)).collect::<Vec<_>>();
    let sure = [Service::AppleMusic, Service::Deezer, Service::Qobuz, Service::Youtube, Service::YoutubeMusic];
    assert!(missing(&song).iter().all(|target| sure.contains(target)) && missing(&song).len() == sure.len(), "{:?}", missing(&song));
    // YouTube is never asked for an album or an artist, so it can't say it has none.
    for item in [ItemType::Album, ItemType::Artist] {
        let missing = missing(&Song { item, ..song.clone() });
        assert!(missing.contains(&Service::YoutubeMusic) && !missing.contains(&Service::Youtube), "{item:?}: {missing:?}");
    }
    let mix = Song { item: ItemType::Playlist, ..song.clone() };
    assert_eq!(missing(&mix), Service::ALL);
    assert_eq!(missing(&Song { tracks: vec![song], ..mix }), []);
}

#[test]
fn an_edition_still_unread_waits() {
    let unread = Song { edition_unread: true, item: ItemType::Album, ..song("Album") };
    let apple = link_for("https://music.apple.com/us/album/album/1");
    let spotify = link_for("https://open.spotify.com/album/2cCgsczHC4dG2TSSPSxzL5");
    assert!(waits_for_edition(Service::Tidal, &unread, None));
    assert!(waits_for_edition(Service::Deezer, &unread, apple.as_ref()));
    assert!(!waits_for_edition(Service::Deezer, &unread, spotify.as_ref()));
    assert!(!waits_for_edition(Service::Qobuz, &unread, apple.as_ref()));
    assert!(!waits_for_edition(Service::Tidal, &Song { edition_unread: false, ..unread.clone() }, None));
    let web = Replay::answering(0, |_| Err(Trouble::Network));
    assert_eq!(web.run(matcher(&web).lookup(Service::Tidal, &unread, None, None)), Match::Failed.into());
    assert_eq!(asked(&web), 0);
}

#[test]
fn whats_remembered_is_kept_apart_by_what_tells_items_apart() {
    let apple = link_for("https://music.apple.com/ar/album/album/1");
    let apple_us = link_for("https://music.apple.com/album/album/1");
    let track = Song {
        url: Some("https://x".to_string()),
        length_ms: Some(1_000),
        album: Some("The Album".to_string()),
        isrc: Some("CODE".to_string()),
        explicit: Some(false),
        ..song("Song")
    };
    let album = Song { upc: Some("7".to_string()), release_type: Some("EP".to_string()), ..Song::of(ItemType::Album, "Album", "Band") };
    let artist = Song::of(ItemType::Artist, "Band", "");
    let disco = song("Song (Disco Version)");
    // Only a take the song's name doesn't say is told by its album.
    let on_hits = |song: Song| Song { album: Some("Hits (Live)".to_string()), ..song };
    let [live, named_live, live_album] = [song("Song"), song("Song (Live)"), Song::of(ItemType::Album, "Song", "Band")].map(on_hits);
    for (target, song, link, expected) in [
        (Some(Service::YoutubeMusic), &track, None, "find@40|YOUTUBE_MUSIC|TRACK|Song|Band|https://x|1000|album=thealbum"),
        (Some(Service::Qobuz), &track, None, "find@40|QOBUZ|TRACK|Song|Band|https://x|1000|album=thealbum"),
        (
            Some(Service::Spotify),
            &track,
            None,
            "find@40|SPOTIFY|TRACK|Song|Band|https://x|1000|album=thealbum|edition|false|CODE|The Album",
        ),
        (Some(Service::Tidal), &track, None, "find@40|TIDAL|TRACK|Song|Band|https://x|1000|album=thealbum|edition|false|CODE"),
        (Some(Service::Qobuz), &live, None, "find@40|QOBUZ|TRACK|Song|Band||album=hitslive|take=Live"),
        (Some(Service::Qobuz), &named_live, None, "find@40|QOBUZ|TRACK|Song (Live)|Band||album=hitslive"),
        (Some(Service::Qobuz), &live_album, None, "find@40|QOBUZ|ALBUM|Song|Band||album=hitslive"),
        (None, &live, None, "find@32||TRACK|Song|Band|"),
        (Some(Service::Tidal), &album, None, "find@40|TIDAL|ALBUM|Album|Band||edition|null|7|kind=EP"),
        (Some(Service::Deezer), &album, None, "find@40|DEEZER|ALBUM|Album|Band||edition|null|EP"),
        (
            Some(Service::Deezer),
            &album,
            apple.as_ref(),
            "find@40|DEEZER|ALBUM|Album|Band||from=APPLE_MUSIC/ALBUM/1|store=ar/null|edition|null|EP",
        ),
        (
            Some(Service::Tidal),
            &album,
            apple_us.as_ref(),
            "find@40|TIDAL|ALBUM|Album|Band||from=APPLE_MUSIC/ALBUM/1|store=us/null|edition|null|7|kind=EP",
        ),
        (Some(Service::Deezer), &artist, None, "find@32|DEEZER|ARTIST|Band||"),
        (Some(Service::Deezer), &disco, None, "find@40/disco|DEEZER|TRACK|Song (Disco Version)|Band|"),
        (None, &artist, None, "find@32||ARTIST|Band||"),
    ] {
        assert_eq!(key("find", target, song, link), expected);
    }
    // A bar in a name isn't one between two.
    let named = |title: &str, artist: &str| key("find", None, &Song::new(title, artist), None);
    assert_eq!(named("A|B", "C"), r"find@32||TRACK|A\|B|C|");
    assert_eq!(named("A", "B|C"), r"find@32||TRACK|A|B\|C|");
    assert_ne!(named(r"A\", "B"), named("A", r"\B"));
    assert_ne!(named(r"A\", "|B"), named(r"A\|", "B"));
    // Nor is one album another whose name has the same letters, when only one of them says its songs are live.
    let by_album = |album: &str| key("find", Some(Service::Qobuz), &Song { album: Some(album.to_string()), ..song("Song") }, None);
    assert_eq!(by_album("A (Live)"), "find@40|QOBUZ|TRACK|Song|Band||album=alive|take=Live");
    assert_eq!(by_album("Alive"), "find@40|QOBUZ|TRACK|Song|Band||album=alive");
    // An album nothing says is no studio's: a live album's song may be the one.
    assert_eq!(by_album(" "), "find@40|QOBUZ|TRACK|Song|Band||album=:");
    let on_youtube = |album: &str| key("find", Some(Service::YoutubeMusic), &Song { album: Some(album.to_string()), ..song("Song") }, None);
    assert_eq!(on_youtube("Alive"), "find@40|YOUTUBE_MUSIC|TRACK|Song|Band||album=alive");
    assert_eq!(on_youtube("A (Live)"), "find@40|YOUTUBE_MUSIC|TRACK|Song|Band||album=alive|take=Live");
}

/// A song only a live album has may be the link's until the link's own album is known.
#[test]
fn whats_found_before_an_album_is_known_isnt_its_songs() {
    let web = Replay::answering(0, |_| {
        json(
            &json!({"data": [{"title": "Song", "artist": {"name": "Band"}, "album": {"title": "Hits (Live)"}, "link": "https://www.deezer.com/track/1"}]}),
        )
    });
    let on = |album: Option<&str>| Song { album: album.map(str::to_string), ..song("Song") };
    for lookups in [[(None, true), (Some("Hits"), false)], [(Some("Hits"), false), (None, true)]] {
        let matcher = matcher(&web).remembering(Some(Arc::new(Paper::default())), 60_000);
        for (album, is_there) in lookups {
            let looked = web.run(matcher.lookup(Service::Deezer, &on(album), None, None)).found;
            assert_eq!(looked == found("https://www.deezer.com/track/1"), is_there, "{album:?}: {looked:?}");
        }
    }
}

/// Only the store says the concert's album is live, so its song is found by the album's name, and kept by it.
#[test]
fn a_concerts_song_isnt_kept_for_the_studios() {
    let web = Replay::answering(0, |_| {
        json(&json!({"data": [{"title": "Song", "artist": {"name": "Band"}, "album": {"title": "Ultimo Concierto (En Vivo)"},
            "duration": 425, "link": "https://www.deezer.com/track/2"}]}))
    });
    let on = |album: &str| Song { album: Some(album.to_string()), length_ms: Some(425_000), ..song("Song") };
    let mut lookups = [("Último Concierto", true), ("Signos", false)];
    for _ in 0..lookups.len() {
        let matcher = matcher(&web).remembering(Some(Arc::new(Paper::default())), 60_000);
        for (album, is_there) in lookups {
            let looked = web.run(matcher.lookup(Service::Deezer, &on(album), None, None)).found;
            assert_eq!(looked == found("https://www.deezer.com/track/2"), is_there, "{lookups:?}: {album}: {looked:?}");
        }
        lookups.reverse();
    }
}

/// Deezer writes a version after the song's name with nothing between them: "El Rito Remasterizado 2007".
#[test]
fn a_version_deezer_joins_to_a_songs_name_is_read() {
    let row = |id: u64, version: &str, album: &str, seconds: u64| {
        json!({"title": format!("Song {version}"), "title_short": "Song", "title_version": version, "artist": {"name": "Band"},
            "album": {"title": album}, "duration": seconds, "link": format!("https://www.deezer.com/track/{id}")})
    };
    let another = row(1, "(En Vivo)", "En Vivo", 407);
    for (version, album, link, is_it) in [
        ("Remasterizado 2007", "Ultimo Concierto A", "Último Concierto A (En Vivo)", true),
        ("Remasterizado 2008", "Hits", "Hits", true),
        ("Remix", "Hits", "Hits", false),
    ] {
        let own = row(2, version, album, 425);
        for rows in [[&another, &own], [&own, &another]] {
            let answer = json!({"data": rows});
            let web = Replay::answering(0, move |_| json(&answer));
            let link = Song { album: Some(link.to_string()), length_ms: Some(425_000), ..song("Song") };
            let looked = web.run(matcher(&web).lookup(Service::Deezer, &link, None, None)).found;
            assert_eq!(looked == found("https://www.deezer.com/track/2"), is_it, "{version}: {looked:?}");
        }
    }
}

/// Each space of a credit could part two names, and each part is read whole.
#[test]
fn a_credit_made_to_be_long_is_read_in_time() {
    let credit = "Z ".repeat(200_000);
    let web = Replay::answering(0, move |_| {
        json(&json!({"data": [{"title": "Song", "artist": {"name": credit}, "link": "https://www.deezer.com/track/1"}]}))
    });
    let matcher = matcher(&web);
    assert_eq!(web.run(matcher.lookup(Service::Deezer, &song("Song"), None, None)).found, Match::Missing);
}

#[test]
fn an_upgrade_looks_for_what_older_rules_found_again() {
    let web = Replay::answering(0, |_| deezer(&Request::get("https://api.deezer.com/search/track?q=Song%202%20Band")));
    let paper = Paper::saying(
        r#"[["find@39|DEEZER|TRACK|Song 2|Band|","https://www.deezer.com/track/9"],["find@40|DEEZER|TRACK|Song 1|Band|","https://www.deezer.com/track/1"]]"#,
    );
    let matcher = matcher(&web).remembering(Some(paper), 0);
    let look = |title| web.run(matcher.lookup(Service::Deezer, &song(title), None, None)).found;
    assert_eq!(look("Song 1"), found("https://www.deezer.com/track/1"));
    assert_eq!(asked(&web), 0);
    assert_eq!(look("Song 2"), found("https://www.deezer.com/track/2"));
    assert_eq!(asked(&web), 1);
    assert_eq!(look("Song 2"), found("https://www.deezer.com/track/2"));
    assert_eq!(asked(&web), 0);
}

#[test]
fn only_on_tidal_is_an_artist_told_apart_by_the_address_of_their_link() {
    let apple = link_for("https://music.apple.com/us/artist/band/5");
    let track = link_for("https://www.deezer.com/track/7");
    let url = apple.as_ref().map(|link| link.url.clone());
    let artist = Song::of(ItemType::Artist, "Band", "");
    let linked = Song { url, ..artist.clone() };
    for (target, wanted, link, kept) in [
        (Service::Deezer, &artist, &apple, &artist),
        (Service::Tidal, &artist, &apple, &linked),
        (Service::Tidal, &song("Song"), &track, &song("Song")),
    ] {
        let paper = Paper::saying(&json!([[key("find", Some(target), kept, link.as_ref()), "https://found"]]).to_string());
        let web = Replay::answering(0, |_| Err(Trouble::Network));
        let matcher = matcher(&web).remembering(Some(paper), 0);
        assert_eq!(web.run(matcher.lookup(target, wanted, None, link.as_ref())).found, found("https://found"), "{target:?}");
        assert_eq!(asked(&web), 0);
    }
}

#[test]
fn a_store_thats_down_isnt_asked_again_at_once() {
    let web =
        Replay::answering(
            0,
            |request| {
                if request.url.contains("itunes.apple.com") { answer(503, "", &[]) } else { json(&json!({"data": []})) }
            },
        );
    let matcher = matcher(&web).remembering(None, 60_000);
    let look = || web.run(matcher.lookup(Service::YoutubeMusic, &song("Song"), None, None));
    assert_eq!(look().found, Match::Failed);
    assert!(asked(&web) > 0);
    assert_eq!(look().found, Match::Failed);
    assert_eq!(asked(&web), 0);
}

#[test]
fn whats_kept_is_dated_by_the_time_of_day_as_the_apps_own_clock_starts_with_it() {
    const HELD: u64 = 1_800_000_000_000;
    let started = |now: u64, value: &str| {
        let kept = |name: &str| json!([key("find", Some(Service::YoutubeMusic), &song(name), None), value, 1, HELD / DAY_MS]);
        let paper = Paper::saying(&json!([kept("Song"), kept("Queued")]).to_string());
        let web = Replay::answering(700, |_| Err(Trouble::Network));
        web.set_clock(0, now);
        let matcher = matcher(&web).remembering(Some(paper.clone()), 0);
        let found = web.run(matcher.lookup(Service::YoutubeMusic, &song("Song"), None, None)).found;
        let count = asked(&web);
        web.run(matcher.youtube_queue(Service::YoutubeMusic, &[song("Queued")], |_| ()));
        web.run(matcher.lookup(Service::YoutubeMusic, &song("Song"), None, None));
        let kept: Value = paper.take().and_then(|text| serde_json::from_str(&text).ok()).unwrap_or_default();
        let days: Vec<Value> = kept.as_array().into_iter().flatten().map(|entry| json!([entry[2], entry[3]])).collect();
        (found, count > 0, days)
    };
    // The wait for a store that was down goes on after a restart, and ends when it would have.
    let wait = json!({"heldAtMs": HELD}).to_string();
    assert_eq!(started(HELD + 29_000, &wait).0, Match::WaitingForNames);
    assert!(!started(HELD + 29_000, &wait).1);
    assert!(started(HELD + 30_000, &wait).1);
    // Used on another day, which counts toward being kept.
    let next = HELD / DAY_MS + 1;
    let (used, _, days) = started(HELD + DAY_MS, "https://music.youtube.com/watch?v=dQw4w9WgXcQ");
    assert_eq!(used, found("https://music.youtube.com/watch?v=dQw4w9WgXcQ"));
    assert_eq!(days, [json!([2, next]), json!([2, next])]);
}

#[test]
fn a_service_that_fails_or_never_answers_is_no_miss() {
    let nothing = |_: &Request| json(&json!({"data": []}));
    let down = |_: &Request| answer(503, "", &[]);
    for (web, came_to, asked_again) in [
        (Replay::answering(0, nothing), Match::Missing, 0),
        (Replay::answering(0, down), Match::Failed, 1),
        (Replay::answering(0, |_| Err(Trouble::Network)), Match::Failed, 1),
    ] {
        let matcher = matcher(&web).remembering(None, 60_000);
        assert_eq!(web.run(matcher.lookup(Service::Deezer, &song("Song"), None, None)).found, came_to);
        web.asked();
        assert_eq!(web.run(matcher.lookup(Service::Deezer, &song("Song"), None, None)).found, came_to);
        assert_eq!(asked(&web), asked_again);
    }
    let silent = Replay::silent();
    let waits = Waits { search_ms: 700, ..Waits::default() };
    assert_eq!(silent.run(matcher(&silent).waiting(waits).lookup(Service::Deezer, &song("Song"), None, None)).found, Match::Failed);
    assert_eq!(silent.now_ms(), 700);
    assert_eq!(silent.run(matcher(&silent).is_music_video("4NRXx6U8ABQ")), None);
    assert_eq!(silent.now_ms(), 5_700);
}

/// One who says this much of who is who, and nothing at all of what's left out, however long it's waited for.
#[derive(Clone)]
struct Knows {
    artist: Option<Result<Option<String>, Trouble>>,
    album: Option<Result<Option<String>, Trouble>>,
    linked: Option<Result<Option<LinkedArtist>, Trouble>>,
}

fn if_said<'a, T: Clone + Send + 'a>(answer: Option<&T>) -> Waiting<'a, T> {
    answer.cloned().map_or_else(|| Box::pin(std::future::pending()) as Waiting<'a, T>, soon)
}

impl Directory for Knows {
    fn spotify_artist<'a>(&'a self, _: &'a str) -> Waiting<'a, Result<Option<String>, Trouble>> {
        if_said(self.artist.as_ref())
    }
    fn artist_aliases<'a>(&'a self, _: &'a str) -> Waiting<'a, Option<Vec<String>>> {
        soon(None)
    }
    fn linked_artist<'a>(&'a self, _: &'a Link) -> Waiting<'a, Result<Option<LinkedArtist>, Trouble>> {
        if_said(self.linked.as_ref())
    }
    fn spotify_album<'a>(&'a self, _: &'a Song) -> Waiting<'a, Result<Option<String>, Trouble>> {
        if_said(self.album.as_ref())
    }
}

/// MusicBrainz is often busy. An app can say so and be asked again, but a browser's tab only waits once.
#[test]
fn a_lookup_can_do_without_musicbrainz() {
    let knows_nothing = Knows { artist: Some(Ok(None)), album: Some(Ok(None)), linked: Some(Ok(None)) };
    let nothing = |request: &Request| {
        let is_listed = request.url.contains("listenbrainz.org");
        json(&if is_listed { json!([{"spotify_track_ids": []}]) } else { json!({"data": []}) })
    };
    let page = "https://open.spotify.com/artist/3Q6OOkfssqoMSTtl11J5Uk";
    let artist = Song { url: Some(page.to_string()), ..Song::of(ItemType::Artist, "Love", "") };
    let track = song("Song");
    let helped = Waits { help_ms: Some(3_000), ..Waits::default() };
    let look = |web: &Arc<Replay>, directory: &Knows, waits: Waits, target: Service| {
        let song = if target == Service::Tidal { &artist } else { &track };
        let matcher = Matcher::new(web.clone(), Arc::new(NoOne), Arc::new(directory.clone()), "US").waiting(waits);
        let start = web.now_ms();
        (web.run(matcher.lookup(target, song, None, link_for(page).as_ref())).found, web.now_ms() - start)
    };
    let busy = Err(Trouble::Refused(503));
    let artist_untold = |artist| (Service::Spotify, Knows { artist, ..knows_nothing.clone() });
    let album_untold = |album| (Service::Spotify, Knows { album, ..knows_nothing.clone() });
    let link_untold = |linked| (Service::Tidal, Knows { linked, ..knows_nothing.clone() });
    for ((target, directory), (gives_up, goes_on)) in [
        (artist_untold(Some(busy.clone())), (0, 0)),
        (album_untold(Some(busy)), (0, 0)),
        (link_untold(Some(Err(Trouble::Network))), (0, 0)),
        // Until the last call of five seconds, or for the time it has of twelve.
        (artist_untold(None), (5_000, 4_500)),
        (album_untold(None), (5_000, 4_500)),
        (link_untold(None), (12_000, 3_000)),
    ] {
        let web = Replay::answering(0, nothing);
        assert_eq!(look(&web, &directory, Waits::default(), target), (Match::Failed, gives_up));
        assert_eq!(look(&web, &directory, helped, target), (Match::Missing, goes_on));
        // A service that's down still can't be told from one that hasn't got it, but TIDAL is only asked by what Deezer says.
        let down = Replay::answering(0, |_| answer(503, "", &[]));
        assert_eq!(look(&down, &directory, helped, target).0, if target == Service::Tidal { Match::Missing } else { Match::Failed });
    }
    // It isn't taken for a miss for as long as one.
    let web = Replay::answering(0, nothing);
    let (_, directory) = artist_untold(Some(Err(Trouble::Network)));
    let matcher = Matcher::new(web.clone(), Arc::new(NoOne), Arc::new(directory), "US").waiting(helped).remembering(None, 1_800_000);
    let looks = |after: u64| {
        web.run(web.sleep(after));
        assert_eq!(web.run(matcher.lookup(Service::Spotify, &track, None, None)).found, Match::Missing);
        asked(&web) > 0
    };
    assert_eq!([0, 29_000, 2_000].map(looks), [true, false, true]);
}

/// Apple only tells two of Deezer's albums of one name apart, by their barcodes.
#[test]
fn a_browser_can_do_without_apple_telling_deezers_albums_apart() {
    let url = "https://music.apple.com/us/album/hits/123456789";
    let album = Song { url: Some(url.to_string()), explicit: Some(false), ..Song::of(ItemType::Album, "Hits", "Band") };
    let look = |apple: Option<Said>, waits: Waits| {
        let web = Replay::answering_after(0, move |request| {
            let listed = |id: u64| {
                json!({"id": id, "title": "Hits", "artist": {"name": "Band"}, "record_type": "album", "explicit_lyrics": false,
                    "link": format!("https://www.deezer.com/album/{id}"), "nb_tracks": 9, "upc": format!("00000000000{id}")})
            };
            match &request.url {
                url if url.contains("apple.com") => apple.clone().map(|answer| (0, answer)),
                url if url.contains("/album/1") => Some((0, json(&listed(1)))),
                url if url.contains("/album/2") => Some((0, json(&listed(2)))),
                _ => Some((0, json(&json!({"data": [listed(1), listed(2)]})))),
            }
        });
        let matcher = matcher(&web).waiting(waits);
        (web.run(matcher.lookup(Service::Deezer, &album, None, link_for(url).as_ref())).found, web.now_ms())
    };
    let helped = Waits { help_ms: Some(3_000), ..Waits::default() };
    for (apple, gives_up, goes_on) in [(Some(answer(503, "", &[])), 0, 0), (None, 5_000, 4_500)] {
        assert_eq!(look(apple.clone(), Waits::default()), (Match::Failed, gives_up));
        assert_eq!(look(apple, helped), (Match::Missing, goes_on));
    }
    // One of the two is the album the link opens.
    let own = json!({"results": [{"wrapperType": "collection", "collectionId": 123_456_789}]});
    let found = Match::Found { url: "https://www.deezer.com/album/1".to_string(), is_lasting: true };
    assert_eq!(look(Some(json(&json!({"results": []}))), helped).0, found);
    assert_eq!(look(Some(json(&own)), helped).0, found);
}

/// Only MusicBrainz being busy leaves a search to open. Spotify's own page failing says nothing of whether it has the song.
#[test]
fn spotify_that_fails_is_told_over_musicbrainz_that_fails() {
    for (status, came_to) in [(503, Match::Failed), (404, Match::Missing)] {
        let web = Replay::answering(0, move |request| match &request.url {
            url if url.contains("listenbrainz.org") => json(&json!([{"spotify_track_ids": ["one"]}])),
            url if url.contains("open.spotify.com") => answer(status, "", &[]),
            _ => json(&json!({"data": []})),
        });
        let directory = Knows { artist: Some(Err(Trouble::Refused(503))), album: Some(Ok(None)), linked: None };
        let helped = Waits { help_ms: Some(3_000), ..Waits::default() };
        let matcher = Matcher::new(web.clone(), Arc::new(NoOne), Arc::new(directory), "US").waiting(helped);
        assert_eq!(web.run(matcher.lookup(Service::Spotify, &song("Song"), None, None)).found, came_to, "{status}");
    }
}

/// What YouTube Music lists for a search: each row by its name and the line under it.
fn youtube_list(kind: &str, rows: &[(&str, &str)], line: &dyn Fn(&str) -> String) -> Value {
    let column = |text: &str| json!({"musicResponsiveListItemFlexColumnRenderer": {"text": {"runs": [{"text": text}]}}});
    let row = |(at, (name, about)): (usize, &(&str, &str))| {
        let id = format!("{kind} {at}");
        json!({"musicResponsiveListItemRenderer": {"flexColumns": [column(name), column(&line(about))], "playlistItemData": {"videoId": id}}})
    };
    let rows: Vec<Value> = rows.iter().enumerate().map(row).collect();
    json!({"contents": {"sectionListRenderer": {"contents": [{"musicShelfRenderer": {"contents": rows}}]}}})
}

/// Those who could only have named the song for YouTube say nothing of whether it has it.
#[test]
fn a_browser_can_do_without_the_stores_that_name_a_song_for_youtube() {
    /// Who answers what: YouTube's songs, then its videos, Apple, and Deezer, with an artist only MusicBrainz could tell is theirs.
    type Answers = [Option<Said>; 4];
    let songs = json(&youtube_list("song", &[("Elsewhere", "Someone • Album • 4:00")], &str::to_string));
    let named = json!({"title": "Song", "artist": {"id": 7, "name": "Another"}, "id": 7, "name": "Another", "duration": 240});
    let all: Answers = [Some(songs), Some(json(&json!({}))), Some(json(&json!({"results": []}))), Some(json(&json!({"data": [named]})))];
    let no_one = [None, None, None, Some(json(&json!({"data": []})))];
    let but = |at: usize, answer: Option<Said>| {
        let mut answers = all.clone();
        answers[3].clone_from(&no_one[3]);
        answers[at] = answer;
        answers
    };
    let knows_nothing = Knows { artist: None, album: None, linked: None };
    let look = |answers: &Answers, waits: Waits, target: Service| {
        let answers = answers.clone();
        let web = Replay::answering_after(0, move |request| {
            let is_for_videos = || request.json.as_deref().unwrap_or_default().contains(youtube_music::VIDEOS);
            let at = match &request.url {
                url if url.contains("youtube.com") => usize::from(is_for_videos()),
                url if url.contains("apple.com") => 2,
                _ => 3,
            };
            answers[at].clone().map(|answer| (0, answer))
        });
        let matcher = Matcher::new(web.clone(), Arc::new(NoOne), Arc::new(knows_nothing.clone()), "US").waiting(waits);
        (web.run(matcher.lookup(target, &song("Song"), None, None)).found, web.now_ms())
    };
    let helped = Waits { help_ms: Some(3_000), ..Waits::default() };
    let refused = |status| Some(answer(status, "", &[]));
    for target in [Service::Youtube, Service::YoutubeMusic] {
        assert_eq!(look(&but(3, no_one[3].clone()), Waits::default(), target), (Match::Missing, 0));
        for (answers, gives_up, goes_on) in [
            // MusicBrainz, which says nothing of Deezer's artist.
            (all.clone(), 0, 0),
            (but(2, refused(503)), 0, 0),
            (but(2, refused(403)), 0, 0),
            (but(3, Some(Err(Trouble::Network))), 0, 0),
            (but(2, None), 5_000, 4_500),
            (but(3, None), 5_000, 4_500),
        ] {
            assert_eq!(look(&answers, Waits::default(), target), (Match::Failed, gives_up));
            assert_eq!(look(&answers, helped, target), (Match::Missing, goes_on));
        }
        // Not without YouTube itself, though it's slow only once it has answered.
        for (at, answer, came_to) in [
            (0, refused(503), (Match::Failed, 0)),
            (0, None, (Match::Failed, 5_000)),
            (1, refused(503), (Match::Failed, 0)),
            (1, None, (Match::Missing, 4_500)),
        ] {
            assert_eq!(look(&but(at, answer), helped, target), came_to);
        }
    }
}

#[test]
fn a_queue_plays_what_it_finds_in_order_and_says_how_far_it_is() {
    let web = Replay::answering(0, |request| {
        if request.url.starts_with("https://www.youtube.com/watch_videos") {
            assert!(!request.follows);
            assert!(request.url.ends_with("video_ids=dQw4w9WgXcQ%2C4NRXx6U8ABQ"), "{}", request.url);
            return answer(303, "", &[("Location", "https://www.youtube.com/watch?v=dQw4w9WgXcQ&list=TLGGtemp")]);
        }
        json(&json!({}))
    });
    let own = |id: &str, title| Song { url: Some(format!("https://youtu.be/{id}")), ..song(title) };
    let songs = [own("dQw4w9WgXcQ", "First"), song("Nowhere"), own("4NRXx6U8ABQ", "Third"), own("dQw4w9WgXcQ", "First again")];
    let heard = Mutex::new(Vec::new());
    let progress = |at| heard.lock().unwrap_or_else(PoisonError::into_inner).push(at);
    let queue = web.run(matcher(&web).youtube_queue(Service::YoutubeMusic, &songs, progress));
    let url = "https://music.youtube.com/watch?v=dQw4w9WgXcQ&list=TLGGtemp".to_string();
    assert_eq!(queue, Some(Queue { url, songs: vec![songs[0].clone(), songs[2].clone()] }));
    assert_eq!(heard.into_inner().unwrap_or_else(PoisonError::into_inner), [1, 2, 3, 4]);
    // Without the playlist, the first song still plays, on its own.
    let web = Replay::answering(0, |_| Err(Trouble::Network));
    let queue = web.run(matcher(&web).youtube_queue(Service::Youtube, &songs[2..], |_| ()));
    let url = "https://www.youtube.com/watch?v=4NRXx6U8ABQ".to_string();
    assert_eq!(queue, Some(Queue { url, songs: vec![songs[2].clone()] }));
    assert_eq!(web.run(matcher(&web).youtube_queue(Service::Youtube, &songs[1..2], |_| ())), None);
    // An album has no video of its own to play.
    let album = Song { item: ItemType::Album, ..songs[0].clone() };
    assert_eq!(web.run(matcher(&web).youtube_queue(Service::Youtube, &[album], |_| ())), None);
}

#[test]
fn a_lists_covers_are_heard_as_they_are_found() {
    let web = Replay::answering(0, |request| {
        let title = if request.url.contains("Second") { "Second" } else { "Another" };
        json(&json!({"data": [{"title": title, "artist": {"name": "Band"}, "album": {"cover_big": "https://cdn/second.jpg"}}]}))
    });
    let heard = Mutex::new(Vec::new());
    let on_found = |at, cover: &str| heard.lock().unwrap_or_else(PoisonError::into_inner).push((at, cover.to_string()));
    web.run(matcher(&web).covers(&[song("First"), song("Second")], on_found));
    assert_eq!(heard.into_inner().unwrap_or_else(PoisonError::into_inner), [(1, "https://cdn/second.jpg".to_string())]);
}

#[test]
fn a_queue_plays_what_the_song_was_opened_with() {
    let paper = Paper::saying(
        r#"[["find@40|YOUTUBE_MUSIC|TRACK|Kept|Band|","https://music.youtube.com/watch?v=dQw4w9WgXcQ"],["find@40|YOUTUBE_MUSIC|TRACK|For now|Band|","{\"url\":\"https://music.youtube.com/watch?v=4NRXx6U8ABQ\"}"]]"#,
    );
    let web = Replay::answering(0, |_| Err(Trouble::Network));
    let matcher = matcher(&web).remembering(Some(paper), 0);
    let play = |title| web.run(matcher.youtube_queue(Service::YoutubeMusic, &[song(title)], |_| ())).map(|queue| queue.url);
    assert_eq!(play("Kept").as_deref(), Some("https://music.youtube.com/watch?v=dQw4w9WgXcQ"));
    // Only the playlist was asked for.
    assert_eq!(asked(&web), 1);
    // One found for now is looked for again, and plays when nothing answers.
    assert_eq!(play("For now").as_deref(), Some("https://music.youtube.com/watch?v=4NRXx6U8ABQ"));
    assert!(asked(&web) > 1);
}

#[test]
fn a_guide_reads_kana_with_no_dictionary() {
    assert_eq!(NoOne.japanese("さくら"), "sakura");
}

/// Whoever picks takes the first there is.
struct First;

impl Guide for First {
    fn pick<'a>(&'a self, _: &'a Song, _: &'a [String], _: bool) -> Waiting<'a, Option<usize>> {
        soon(Some(0))
    }
}

/// Which of these songs, each a name on an album, or else which video a link opens on YouTube Music, by its place in its list.
fn opened_on_youtube(link: &Song, songs: &[(&str, &str)], videos: &[(&str, &str)]) -> Option<String> {
    opened_with(Arc::new(NoOne), link, songs, videos)
}

fn opened_with(guide: Arc<dyn Guide>, link: &Song, songs: &[(&str, &str)], videos: &[(&str, &str)]) -> Option<String> {
    let songs = youtube_list("song", songs, &|album| format!("Band • {album} • 4:00"));
    let videos = youtube_list("video", videos, &|channel| format!("{channel} • 1M views • 4:00"));
    opened_from(guide, link, songs, videos)
}

fn opened_from(guide: Arc<dyn Guide>, link: &Song, songs: Value, videos: Value) -> Option<String> {
    let web = Replay::answering(0, move |request| match &request.url {
        url if url.contains("music.youtube.com") => {
            json(if request.json.as_deref().unwrap_or_default().contains(youtube_music::VIDEOS) { &videos } else { &songs })
        }
        url if url.contains("itunes.apple.com") => json(&json!({"results": []})),
        _ => json(&json!({"data": []})),
    });
    let matcher = Matcher::new(web.clone(), guide, Arc::new(NoOne), "US");
    match web.run(matcher.lookup(Service::YoutubeMusic, link, None, None)).found {
        Match::Found { url, .. } => Some(url.trim_start_matches("https://music.youtube.com/watch?v=").to_string()),
        _ => None,
    }
}

/// "Live" in a song's own name, or its band's, says nothing of a concert.
#[test]
fn a_live_link_opens_no_studio_song_with_live_in_its_name() {
    let link = |title: &str| Song { length_ms: Some(240_000), ..song(title) };
    let songs = |title: &str, rows: &[(&str, &str)]| opened_on_youtube(&link(title), rows, &[]);
    let (studio, live) = (("Live Forever", "Album"), ("Live Forever (Live)", "Live at X"));
    assert_eq!(songs("Live Forever (Live)", &[studio]), None);
    assert_eq!(songs("Live Forever (Live)", &[studio, live]).as_deref(), Some("song 1"));
    assert_eq!(songs("Live Forever (Live)", &[studio, ("Live Forever", "Album (Live)")]).as_deref(), Some("song 1"));
    // Nor does a studio link open its live take.
    assert_eq!(songs("Live Forever", &[live]), None);
    assert_eq!(songs("Live Forever", &[live, studio]).as_deref(), Some("song 1"));

    let is_opened = |title: &str, artist: &str, video: &str| {
        let link = Song { artist: artist.to_string(), ..link(title) };
        opened_on_youtube(&link, &[], &[(video, artist)]).is_some()
    };
    for (title, artist, video, expected) in [
        ("Live Forever (Live)", "Band", "Live Forever", false),
        ("Live Forever (Live)", "Band", "Band - Live Forever (Official Video)", false),
        ("Live Forever (Live)", "Band", "Band - Live Forever (Live at X)", true),
        ("Live Forever (Live)", "Band", "Band - Live Forever Live", true),
        ("Live Forever", "Band", "Band - Live Forever", true),
        ("Song (Live)", "Band", "Band - Song Live", true),
        ("Song (Live)", "Live", "Live - Song (Official Video)", false),
        ("Song (Live)", "Live", "Live - Song (Live)", true),
        ("Song (Live)", "Live", "Live - Song Live", true),
        ("Song", "Live", "Live - Song", true),
    ] {
        assert_eq!(is_opened(title, artist, video), expected, "{title} by {artist}: {video}");
    }
}

/// Another concert's song goes by the same name, can be listed first and last about as long. One recording can be on two albums.
#[test]
fn a_concerts_song_opens_by_its_length_when_the_link_names_no_album() {
    let opened = |link: &Song, rows: &[(&str, &str)]| {
        let songs = youtube_list("song", rows, &|details| format!("Band • {details}"));
        opened_from(Arc::new(NoOne), link, songs, youtube_list("video", &[], &str::to_string))
    };
    let link = |title: &str, seconds: u64| Song { length_ms: Some(seconds * 1000), ..song(title) };
    let concerts = [
        ("Song (Live From Red Rocks / 1983)", "The Virtual Road • 5:40"),
        ("Song (Live at Live Aid, 13th July 1985)", "Live Aid (Live) • 5:25"),
        ("Song (Live)", "Under A Blood Red Sky • 5:19"),
    ];
    assert_eq!(opened(&link("Song - Live", 318), &concerts).as_deref(), Some("song 2"));
    assert_eq!(opened(&link("Song - Live", 326), &concerts).as_deref(), Some("song 1"));
    let twice =
        [("Song (Ao Vivo)", "Hits • 3:07"), ("Song (Ao Vivo)", "Prenda Minha • 3:02"), ("Song (Ao Vivo)", "Prenda Minha Ao Vivo • 3:02")];
    let of_brazil = |seconds: u64| link("Song - Ao Vivo", seconds);
    assert_eq!(opened(&of_brazil(181), &twice).as_deref(), Some("song 1"));
    assert_eq!(opened(&of_brazil(186), &twice).as_deref(), Some("song 0"));
    // As long as none of them, or with no length to go by, it's not clear which.
    assert_eq!(opened(&of_brazil(191), &twice[..2]).as_deref(), Some("song 0"));
    assert_eq!(opened(&of_brazil(178), &twice[1..]), None);
    assert_eq!(opened(&song("Song - Ao Vivo"), &twice), None);
    // Two on one album are that concert's either way.
    let of_one = [("Song (Ao Vivo)", "Prenda Minha • 3:02"), ("Song (Ao Vivo)", "Prenda Minha • 3:40")];
    assert_eq!(opened(&song("Song - Ao Vivo"), &of_one).as_deref(), Some("song 0"));
}

/// Spotify writes the place after a dash, and YouTube Music in brackets: "Song (BBC Radio 1 Live Version)".
#[test]
fn a_live_version_named_for_its_place_opens() {
    for note in ["BBC Radio 1 Live Version", "Acoustic Live Version", "MTV Unplugged Live Version"] {
        let (dashed, tagged) = (format!("Song - {note}"), format!("Song ({note})"));
        for title in [dashed.as_str(), tagged.as_str()] {
            for album in [None, Some("Hits".to_string()), Some(tagged.clone())] {
                let link = Song { album: album.clone(), length_ms: Some(240_000), ..song(title) };
                let rows = [("Song", "Hits"), (tagged.as_str(), "Hits")];
                assert_eq!(opened_on_youtube(&link, &rows, &[]).as_deref(), Some("song 1"), "{title} on {album:?}");
                assert_eq!(opened_on_youtube(&link, &rows[..1], &[]), None, "{title} on {album:?}");
                let video = format!("Band - {tagged}");
                assert_eq!(opened_on_youtube(&link, &[], &[(&video, "Band")]).as_deref(), Some("video 0"), "{title} on {album:?}");
            }
        }
        assert_eq!(opened_on_youtube(&song("Song"), &[(&tagged, "Hits")], &[]), None, "{note}");
    }
}

/// A single is often named for all it has: the song, and the song without its words.
#[test]
fn a_song_opens_from_an_album_that_has_its_instrumental_too() {
    for note in ["Main + Instrumental", "2 Tracks mit Instrumental Version", "Original Vocals & Karaoke", "Incl. Karaoke Version"] {
        let link = Song { album: Some(format!("Song ({note})")), length_ms: Some(240_000), ..song("Song") };
        let wordless = if note.contains("Karaoke") { "Song (Karaoke)" } else { "Song (Instrumental)" };
        let rows = [listed(1, wordless, "Hits", 240), listed(2, "Song", "Hits", 240)];
        assert_eq!(on_deezer_and_tidal(&link, &rows, &rows), [Some("2".to_string()), Some("2".to_string())], "{note}");
        assert_eq!(on_deezer_and_tidal(&link, &rows[..1], &rows[..1]), [None, None], "{note}");
        // The album's own songs too, when the store names it so.
        let own = [listed(1, wordless, &format!("Song ({note})"), 240), listed(2, "Song", &format!("Song ({note})"), 240)];
        let plain = Song { album: Some("Hits".to_string()), ..link };
        assert_eq!(on_deezer_and_tidal(&plain, &own, &own), [Some("2".to_string()), Some("2".to_string())], "{note}");
    }
}

/// "!!!" has no letters to tell it by, and isn't "???" or a credit that says nothing.
#[test]
fn an_artist_named_in_signs_is_told_by_them() {
    let opened = |artist: &str, credit: &str| {
        let link = Song { artist: artist.to_string(), length_ms: Some(240_000), ..song("Song") };
        let details = format!("{credit} • Hits • 4:00");
        let songs = youtube_list("song", &[("Song", "")], &|_| details.clone());
        opened_from(Arc::new(NoOne), &link, songs, youtube_list("video", &[], &str::to_string)).is_some()
    };
    for (artist, credit, is_it) in [
        ("!!!", "!!!", true),
        ("!!!", "！！！", true),
        ("!!!", "???", false),
        ("!!!", "Band", false),
        ("Band", "!!!", false),
        ("  ", " ", false),
    ] {
        assert_eq!(opened(artist, credit), is_it, "{artist} {credit}");
    }
    // Deezer names the recording, and TIDAL's copies of it are held to all of the credit.
    let named = |id: u64, artist: &str| {
        let mut row = listed(id, "Song", "Hits", 240);
        (row["artist"]["name"], row["artists"][0]["name"]) = (json!(artist), json!(artist));
        row
    };
    for (artist, credit, is_it) in [("!!!", "！！！", true), ("!!!", "???", false), ("!!!", "Band", false), ("Band", "!!!", false)] {
        let link = Song { artist: artist.to_string(), length_ms: Some(240_000), isrc: Some("X2".to_string()), ..song("Song") };
        let opens = is_it.then(|| "2".to_string());
        assert_eq!(on_deezer_and_tidal(&link, &[named(2, artist)], &[named(2, credit)])[1], opens, "{artist} {credit}");
        // A link that says no recording's code finds it by its name.
        let unnamed = Song { isrc: None, ..link };
        assert_eq!(on_deezer_and_tidal(&unnamed, &[named(2, artist)], &[named(2, credit)])[1], opens, "{artist} {credit}");
    }
}

/// Spotify names a guest by "with", which others name by "feat.", or only credit.
#[test]
fn a_guest_said_by_with_is_one_the_credits_name() {
    let both = "Ann, Bea & Cam";
    for (title, artist, name, credit, seconds, is_it) in [
        ("Song (with Bea)", both, "Song", "Ann", 243, true),
        ("Song", "Ann", "Song (With Bea & Cam)", both, 243, true),
        ("Song [with Bea] (Remix)", both, "Song (feat. Bea) [Remix]", both, 300, true),
        ("Song (with Bea)", "Ann", "Song (with Bea)", both, 300, true),
        // Sung anew with a guest, it's another recording, as "with" anyone no one credits, or with an orchestra.
        ("Song (with Bea)", both, "Song", "Ann", 244, false),
        ("Song (with Dan)", both, "Song", both, 240, false),
        ("Song (with Strings)", "Ann, Strings", "Song", "Ann, Strings", 240, false),
        ("Song (with The Royal Philharmonic Orchestra)", "Ann, Royal Philharmonic Orchestra", "Song", "Ann", 240, false),
        ("Song (with !)", "Ann", "Song", "Ann", 240, false),
        ("Song (with Bea)", both, "Song (Live)", both, 240, false),
    ] {
        let row = json!({"id": 2, "title": name, "artist": {"name": credit}, "artists": [{"name": credit}], "duration": 240, "isrc": "X2",
            "link": "https://www.deezer.com/track/2"});
        let link = Song { length_ms: Some(seconds * 1000), ..Song::new(title, artist) };
        let on_youtube = opened_from(
            Arc::new(NoOne),
            &link,
            youtube_list("song", &[(name, "")], &|_| format!("{credit} • Hits • 4:00")),
            youtube_list("video", &[], &str::to_string),
        );
        let opens = is_it.then(|| "2".to_string());
        let case = format!("{title}, {artist}, {seconds}: {name}, {credit}");
        let row = std::slice::from_ref(&row);
        assert_eq!(on_deezer_and_tidal(&link, row, row), [opens.clone(), opens], "{case}");
        assert_eq!(on_youtube.is_some(), is_it, "{case}");
    }
}

/// With all of a duet's artists, Deezer lists covers of it alone.
#[test]
fn a_duet_deezer_lists_only_covers_of_is_asked_for_by_its_first_artist() {
    let row = |id: u64, artist: &str| {
        json!({"id": id, "title": "Song", "artist": {"name": artist}, "artists": [{"name": artist}], "duration": 240, "isrc": format!("X{id}"),
            "link": format!("https://www.deezer.com/track/{id}")})
    };
    let looked_up = |credit: &str, item: ItemType, by_all: &str, by_lead: Option<&str>| {
        let (all, lead) = (row(1, by_all), by_lead.map(|artist| row(2, artist)));
        let web = Replay::answering(0, move |request| {
            if request.url.contains("tidal.com") {
                let isrc = if request.url.contains("isrc=X1") { &all } else { lead.as_ref().unwrap_or(&all) };
                return json(&json!({"items": [isrc]}));
            }
            if request.url.contains("q=Song+Ann&") || request.url.contains("q=Song%20Ann&") {
                return lead.as_ref().map_or_else(|| json(&json!({"error": {"code": 700}})), |lead| json(&json!({"data": [lead]})));
            }
            json(&json!({"data": [all]}))
        });
        let link = Song { item, length_ms: Some(240_000), ..Song::new("Song", credit) };
        let found = [Service::Deezer, Service::Tidal].map(|service| web.run(matcher(&web).lookup(service, &link, None, None)).found);
        let searches = web.asked().iter().filter(|(_, request)| request.url.contains("api.deezer.com/search")).count();
        let opened = found.map(|found| match found {
            Match::Found { url, .. } => url.rsplit('/').next().unwrap_or_default().to_string(),
            other => format!("{other:?}"),
        });
        (opened, searches)
    };
    let same = |answer: &str| [answer, answer].map(str::to_string);
    let track = ItemType::Track;
    assert_eq!(looked_up("Ann, Bea", track, "Karaoke Hits", Some("Ann")), (same("2"), 4));
    // Found at once, by one artist, or not even by the first, there's no more to ask, or to open.
    assert_eq!(looked_up("Ann, Bea", track, "Bea", Some("Ann")), (same("1"), 2));
    assert_eq!(looked_up("Ann", track, "Karaoke Hits", Some("Ann")).1, 2);
    assert_eq!(looked_up("Ann, Bea", track, "Karaoke Hits", Some("Dan")), (same("Missing"), 4));
    // Deezer failing isn't its having nothing.
    assert_eq!(looked_up("Ann, Bea", track, "Karaoke Hits", None).0, same("Failed"));
}

/// Deezer writes a remaster after an album's name with nothing between them.
#[test]
fn an_album_remastered_is_the_album() {
    for (title, name, is_it) in [
        ("Hits", "Hits Remastered", true),
        ("Hits Remasterizado 2007", "Hits", true),
        ("Hits Remastered", "Hits Remastered", true),
        ("Hits Remastered", "Hits (2007 Remaster)", true),
        ("Hits (Live)", "Hits Remastered", false),
        ("Hits", "Hits Remixed", false),
        ("÷ Remastered", "+", false),
    ] {
        let album = Song::of(ItemType::Album, title, "Band");
        assert_eq!(matches(&album, name, "Band", None), is_it, "{title}: {name}");
        assert!(!matches(&Song::new("Hits", "Band"), "Hits Remastered", "Band", None));
    }
}

/// A song has as many lengths as concerts, and only its title says which one a video is of.
#[test]
fn a_shorter_video_of_a_concert_isnt_the_links() {
    let opens_on = |album: Option<&str>, title: &str, video: &str, seconds: u64| {
        let link = Song { length_ms: Some(seconds * 1000), album: album.map(str::to_string), ..song(title) };
        let [alone, picked] =
            [Arc::new(NoOne) as Arc<dyn Guide>, Arc::new(First)].map(|guide| opened_with(guide, &link, &[], &[(video, "Band")]));
        assert_eq!(alone, picked, "{title}: {video}, {seconds}");
        alone.is_some()
    };
    let opens = |title: &str, video: &str, seconds: u64| opens_on(None, title, video, seconds);
    let (live, another) = ("Song (Live)", "Song (Live And Loud, Seattle / 1993)");
    // Every video is 4:00 here. A longer one than the link can hold the applause.
    for (seconds, is_it) in [(200, true), (240, true), (248, true), (249, false), (281, false)] {
        assert_eq!(opens(live, another, seconds), is_it, "{seconds}");
        assert!(opens("Song", "Song (Official Video)", seconds), "{seconds}");
    }
    assert!(opened_on_youtube(&song(live), &[], &[(another, "Band")]).is_some());
    // Its album may be all that says so.
    let on_album = |seconds| opens_on(Some("Hits (Live)"), "Live Forever", "Live Forever (Live)", seconds);
    assert_eq!((on_album(248), on_album(249)), (true, false));
}

/// Another concert's song goes by the same name, and can be found first, last about as long and be played more.
#[test]
fn a_changed_copy_of_a_song_is_not_it() {
    let mut wrong = Vec::new();
    for title in ["Song", "Song (Acoustic)", "Song (Dance Remix)", "Song (Live)"] {
        for copy in ["[Sped Up]", "- Slowed + Reverb", "(8D Audio)", "- Sped Up", "- Nightcore"] {
            for length_ms in [None, Some(240_000)] {
                let link = Song { length_ms, ..song(title) };
                let named = format!("{title} {copy}");
                let on_video = format!("Band - {named}");
                let (changed, own) = ((named.as_str(), "Hits"), (title, "Hits"));
                for (songs, videos, expected) in [
                    (vec![changed], vec![], None),
                    (vec![], vec![(on_video.as_str(), "Band")], None),
                    (vec![changed, own], vec![], Some("song 1")),
                ] {
                    let opened = opened_on_youtube(&link, &songs, &videos);
                    if opened.as_deref() != expected {
                        wrong.push(format!("{title} {length_ms:?} {songs:?} {videos:?}: {opened:?}"));
                    }
                }
            }
        }
    }
    assert_eq!(wrong, Vec::<String>::new(), "{}", wrong.join("\n"));
}

#[test]
fn a_song_named_for_its_speed_has_its_own_video() {
    let opened = |title: &str, video: &str| opened_on_youtube(&song(title), &[], &[(video, "Band")]);
    for title in ["Speed Of Sound", "Speed Of Sound (Remastered 2020)", "Speed Of Sound (Sped Up)"] {
        let sped = title.ends_with("(Sped Up)");
        let notes =
            if sped { ["(Sped Up)", "[Sped Up] (Official Audio)", "- Sped Up"] } else { ["", "(Official Video)", "[HD] - Official Video"] };
        for note in notes {
            let video = format!("Band - Speed Of Sound {note}");
            assert_eq!(opened(title, &video).as_deref(), Some("video 0"), "{title}: {video}");
        }
        for note in ["(Speed Up)", "- Slowed + Reverb", "[8D Audio]", "Nightcore"] {
            assert_eq!(opened(title, &format!("Band - Speed Of Sound {note}")), None, "{title}: {note}");
        }
    }
    assert_eq!(opened("Speed Of Sound (Live)", "Band - Speed Of Sound (Live)").as_deref(), Some("video 0"));
    assert_eq!(opened("Speed Of Sound (Live)", "Band - Speed Of Sound (Live) [Slowed]"), None);
}

/// A band's song as Deezer lists it, and as TIDAL has it under its code.
fn listed(id: u64, title: &str, album: &str, seconds: u64) -> Value {
    json!({"id": id, "title": title, "artist": {"name": "Band"}, "artists": [{"name": "Band"}], "album": {"title": album}, "duration": seconds,
        "isrc": format!("X{id}"), "popularity": 100 - id, "link": format!("https://www.deezer.com/track/{id}")})
}

/// The numbers of the songs Deezer and TIDAL open.
fn on_deezer_and_tidal(link: &Song, on_deezer: &[Value], on_tidal: &[Value]) -> [Option<String>; 2] {
    let (rows, copies) = (on_deezer.to_vec(), on_tidal.to_vec());
    let web = Replay::answering(0, move |request| {
        let is_asked = |row: &&Value| row["isrc"].as_str().is_some_and(|isrc| request.url.contains(&format!("isrc={isrc}&")));
        let copies: Vec<&Value> = copies.iter().filter(is_asked).collect();
        json(&if request.url.contains("tidal.com") { json!({"items": copies}) } else { json!({"data": rows}) })
    });
    [Service::Deezer, Service::Tidal].map(|service| match web.run(matcher(&web).lookup(service, link, None, None)).found {
        Match::Found { url, .. } => url.rsplit('/').next().map(str::to_string),
        _ => None,
    })
}

/// Deezer can list a band's song under one part of its name: its code leads to the band's on TIDAL, which says whose it is.
#[test]
fn a_band_listed_under_a_part_of_its_name_is_found_on_tidal() {
    let row = |id: u64, artist: &str| {
        let mut row = listed(id, "Song", "Hits", 240);
        row["artist"] = json!({"name": artist});
        row["artists"] = json!([{"name": artist}]);
        row
    };
    let link = |artist: &str| Song { length_ms: Some(240_000), ..Song::new("Song", artist) };
    let opened = |credit: &str, listed: &str| on_deezer_and_tidal(&link(credit), &[row(1, listed)], &[row(1, credit)]);
    assert_eq!(opened("AC/DC", "DC"), [None, Some("1".to_string())]);
    assert_eq!(opened("AC/DC", "Nobody"), [None, None]);
    assert_eq!(opened("Ann", "DC"), [None, None]);
}

/// Deezer may say neither that an album is live, nor who's the guest that a link names.
#[test]
fn a_guests_song_opens_on_a_live_album_deezer_doesnt_say_is_live() {
    let mut found = listed(1, "Song", "Hits", 240);
    found["artist"] = json!({"name": "Ann"});
    for (title, album, seconds, is_it) in [
        ("Song (with Bea)", "Hits (Live)", 240, true),
        ("Song (with Dan)", "Hits (Live)", 240, false),
        // The studio's may be as long as this.
        ("Song (with Bea)", "Hits (Live)", 242, false),
        ("Song (with Bea)", "Best (Live)", 240, false),
    ] {
        let link = Song { album: Some(album.to_string()), length_ms: Some(seconds * 1000), ..Song::new(title, "Ann, Bea") };
        let [opened, _] = on_deezer_and_tidal(&link, std::slice::from_ref(&found), &[]);
        assert_eq!(opened.is_some(), is_it, "{title}, {album}, {seconds}");
    }
}

/// By both of a duet's artists, Deezer can find only the clean song, and the explicit one by the first of them.
#[test]
fn a_duets_other_edition_doesnt_end_the_look_for_the_links_on_tidal() {
    let row = |id: u64, is_explicit: bool| {
        let mut row = listed(id, "Song", "Hits", 240);
        for (key, said) in [("artist", json!({"name": "Ann"})), ("artists", json!([{"name": "Ann"}, {"name": "Bea"}]))] {
            row[key] = said;
        }
        (row["explicit"], row["explicit_lyrics"]) = (is_explicit.into(), is_explicit.into());
        row
    };
    let opened = |explicit: Option<bool>| {
        let web = Replay::answering(0, move |request| {
            let asks = |text: &str| request.url.contains(text);
            json(&match (asks("tidal.com"), asks("Bea"), asks("isrc=X1&")) {
                (true, _, is_clean) => json!({"items": [if is_clean { row(1, false) } else { row(2, true) }]}),
                (false, by_both, _) => json!({"data": [if by_both { row(1, false) } else { row(2, true) }]}),
            })
        });
        let link = Song { explicit, length_ms: Some(240_000), ..Song::new("Song", "Ann, Bea") };
        match web.run(matcher(&web).lookup(Service::Tidal, &link, None, None)).found {
            Match::Found { url, .. } => url.rsplit('/').next().map(str::to_string),
            _ => None,
        }
    };
    assert_eq!(opened(Some(true)).as_deref(), Some("2"));
    for clean in [Some(false), None] {
        assert_eq!(opened(clean).as_deref(), Some("1"));
    }
}

/// One service writes the concert after each song's name, in the language it was sung in or by its place, and another only on the album.
#[test]
fn a_concerts_song_opens_on_youtube_music_however_its_said_live() {
    let (own, theirs) = ("MTV Unplugged: Hits", "MTV Unplugged Hits");
    for (title, name, album, is_it) in [
        ("Song", "Song (En Vivo)", theirs, true),
        ("Song (En Vivo)", "Song", theirs, true),
        ("Song (Live)", "Song (En Vivo)", "Best", true),
        ("Song", "Song (Live from MTV Unplugged, Brooklyn)", theirs, true),
        ("Song", "Song (Live at Wembley)", "Best", false),
        ("Song", "Song (En Vivo) (Remix)", theirs, false),
    ] {
        // Every row is 4:00 here.
        for (seconds, opens) in [(243, is_it), (244, false)] {
            let link = Song { album: Some(own.to_string()), length_ms: Some(seconds * 1000), ..song(title) };
            assert_eq!(opened_on_youtube(&link, &[(name, album)], &[]).is_some(), opens, "{title}, {seconds}: {name} on {album}");
        }
    }
}

/// One service calls an unplugged concert's songs "(Live)", and another "(Live Acoustic)".
#[test]
fn a_concerts_song_opens_where_a_store_says_its_acoustic_too() {
    let link = |title: &str| Song { album: Some("Unplugged".to_string()), length_ms: Some(254_000), ..song(title) };
    let another = listed(1, "Song (Live)", "Live and Loud", 221);
    let own = |title: &str| listed(2, title, "Unplugged (Live Acoustic)", 254);
    let opened = |link: &Song, there: &str, on_tidal: &str| {
        on_deezer_and_tidal(link, &[another.clone(), own(there)], &[another.clone(), own(on_tidal)]).map(Option::unwrap_or_default)
    };
    let titles = ["Song (Live)", "Song (Live Acoustic)"];
    for title in titles {
        for there in titles {
            for on_tidal in titles {
                assert_eq!(opened(&link(title), there, on_tidal), ["2", "2"], "{title}: {there}, {on_tidal}");
                // By its own code, too.
                let coded = Song { isrc: Some("X2".to_string()), ..link(title) };
                assert_eq!(opened(&coded, there, on_tidal), ["2", "2"], "{title}: {there}, {on_tidal}");
            }
        }
    }
    assert_eq!(opened(&link("Song (Live)"), "Song (Live Acoustic)", "Song (Live Remix)"), ["2", "1"]);
    // Many a link names no album, or one of hits: its length tells it from another concert's, even one about as long.
    for (title, name) in [("Song (Live)", "Song (Live Acoustic)"), ("Song (Live Acoustic)", "Song (Live)")] {
        for album in [None, Some("Best".to_string())] {
            let link = Song { album, ..link(title) };
            assert_eq!(opened(&link, name, name), ["2", "2"], "{link:?}");
            let first = |rows: &[Value]| on_deezer_and_tidal(&link, rows, rows).map(Option::unwrap_or_default);
            for (seconds, opens) in [(247, "2"), (255, "2"), (254, "1")] {
                let rows = [listed(1, title, "Live and Loud", seconds), own(name)];
                assert_eq!(first(&rows), [opens; 2], "{link:?}, {seconds}");
            }
        }
    }
    // TIDAL's copy goes by its code, whatever album it's on there.
    let rows = |album: &str| [listed(1, "Song (Live)", "Live and Loud", 255), listed(2, "Song (Live)", album, 254)];
    let link_alone = Song { album: None, ..link("Song (Live)") };
    assert_eq!(on_deezer_and_tidal(&link_alone, &rows("Unplugged"), &rows("Karaoke Hits"))[1].as_deref(), Some("2"));
    // All else a title says still counts, whichever of the two says it was acoustic.
    for note in ["[Sped Up]", "- Slowed + Reverb", "[Nightcore]", "(Part 2)"] {
        for (title, plain) in [("Song (Live Acoustic)", "Song (Live)"), ("Song (Live)", "Song (Live Acoustic)")] {
            let (title, there) = (format!("{title} {note}"), format!("{plain} {note}"));
            let only = |name: &str| on_deezer_and_tidal(&link(&title), &[own(name)], &[own(name)]).map(|id| id.is_some());
            assert_eq!([only(plain), only(&there)], [[false; 2], [true; 2]], "{title}");
        }
    }
}

#[test]
fn a_concerts_song_opens_over_another_concerts() {
    let row = listed;
    let opened = |album: &str, rows: &[Value]| {
        on_deezer_and_tidal(&Song { album: Some(album.to_string()), length_ms: Some(240_000), ..song("Song") }, rows, rows)
    };
    let everywhere = |id: &str| [Some(id.to_string()), Some(id.to_string())];
    let paris = row(1, "Song (Live)", "Live at Paris", 247);
    let wembley = |seconds: u64| row(2, "Song", "Live at Wembley", seconds);
    assert_eq!(opened("Live at Wembley", &[paris.clone(), wembley(240)]), everywhere("2"));
    // With none on the link's album, the one as long as the link, and with none as long, the first.
    assert_eq!(opened("Live at Rome", &[paris.clone(), wembley(240)]), everywhere("2"));
    assert_eq!(opened("Live at Rome", &[paris.clone(), wembley(247)]), everywhere("1"));
    assert_eq!(opened("Live at Wembley", &[paris, wembley(400)]), everywhere("1"));
    // Concerts can go by one album's name, each by its own note, which an edition doesn't change.
    let on = |id: u64, album: &str| row(id, "Song", album, 240);
    for album in ["Hits (Live at Wembley)", "Hits (Live at Wembley) [Deluxe Edition]"] {
        assert_eq!(opened("Hits (Live at Wembley)", &[on(1, "Hits (Live at Paris)"), on(2, album)]), everywhere("2"), "{album}");
        assert_eq!(opened(album, &[on(1, "Hits (Live at Paris)"), on(2, "Hits (Live at Wembley)")]), everywhere("2"), "{album}");
    }
    assert_eq!(opened("Hits (Live)", &[on(1, "Hits (Live at Paris)"), on(2, "Hits (Live at Rome)")]), everywhere("1"));
    assert_eq!(opened("Hits (Live)", &[on(1, "Live at Paris"), on(2, "Hits (Live at Rome)")]), everywhere("2"));
    // A studio song is on many albums, and any of them has it.
    assert_eq!(opened("Hits", &[row(1, "Song", "Best", 240), row(2, "Song", "Hits", 240)]), everywhere("1"));
}

/// TIDAL is only asked by the codes Deezer gives, so Deezer failing says nothing of whether TIDAL has it.
#[test]
fn a_browser_can_search_tidal_when_deezer_is_down() {
    let helped = Waits { help_ms: Some(3_000), ..Waits::default() };
    let no_one = Knows { artist: Some(Ok(None)), album: Some(Ok(None)), linked: Some(Ok(None)) };
    let look = |song: &Song, waits: Waits, deezer: Option<Said>, tidal: u16| {
        let web = Replay::answering_after(0, move |request| {
            if request.url.contains("tidal.com") {
                Some((0, answer(tidal, "{\"items\": []}", &[])))
            } else {
                deezer.clone().map(|said| (0, said))
            }
        });
        let matcher = Matcher::new(web.clone(), Arc::new(NoOne), Arc::new(no_one.clone()), "US").waiting(waits);
        (web.run(matcher.lookup(Service::Tidal, song, None, None)).found, web.now_ms())
    };
    let coded = Song { isrc: Some("X1".to_string()), upc: Some("1".to_string()), ..song("Song") };
    for item in [ItemType::Track, ItemType::Album, ItemType::Artist] {
        let named = Song { item, ..song("Song") };
        // An artist's lookup can take longer, for all that those who help are asked, so it's them that are waited for so long.
        let no_longer = if item == ItemType::Artist { 3_000 } else { 4_500 };
        for (deezer, gives_up, goes_on) in [(Some(answer(503, "", &[])), 0, 0), (None, 5_000, no_longer)] {
            assert_eq!(look(&named, Waits::default(), deezer.clone(), 200), (Match::Failed, gives_up), "{item:?}");
            assert_eq!(look(&named, helped, deezer, 200), (Match::Missing, goes_on), "{item:?}");
        }
        // TIDAL's own trouble, asked by the link's code, is still that.
        if item != ItemType::Artist {
            assert_eq!(look(&Song { item, ..coded.clone() }, helped, Some(answer(503, "", &[])), 503).0, Match::Failed, "{item:?}");
        }
    }
}

/// Deezer is asked twice for an artist, each time for as long as a browser waits for the whole answer.
#[test]
fn an_artist_a_slow_deezer_knows_leaves_time_to_search_tidal() {
    let artist =
        Song { item: ItemType::Artist, url: Some("https://open.spotify.com/artist/3Q6OOkfssqoMSTtl11J5Uk".to_string()), ..song("Love") };
    let no_one = Knows { artist: Some(Ok(None)), album: Some(Ok(None)), linked: Some(Ok(None)) };
    let look = |waits: Waits| {
        let web = Replay::answering_after(0, |request| {
            let known = json!({"data": [{"id": 1, "name": "Love"}]});
            Some(match &request.url {
                url if url.contains("/search/artist") => (3_500, answer(200, &known.to_string(), &[])),
                url if url.contains("/search") => (3_500, answer(200, "{\"data\": []}", &[])),
                _ => (3_500, answer(503, "", &[])),
            })
        });
        let matcher = Matcher::new(web.clone(), Arc::new(NoOne), Arc::new(no_one.clone()), "US").waiting(waits);
        (web.run(matcher.lookup(Service::Tidal, &artist, None, None)).found, web.now_ms())
    };
    assert_eq!(look(Waits { help_ms: Some(5_000), ..Waits::default() }), (Match::Missing, 5_000));
    assert_eq!(look(Waits::default()), (Match::Failed, 7_000));
}

/// A guest whose name has "Mix" in it makes no mix the song's.
#[test]
fn a_guests_name_makes_no_mix_the_songs_video() {
    let is_opened =
        |title: &str, video: &str| opened_on_youtube(&Song { length_ms: Some(240_000), ..song(title) }, &[], &[(video, "Band")]).is_some();
    for (title, video, expected) in [
        ("Song (feat. Little Mix)", "Band - Song (Club Mix)", false),
        ("Song (feat. Little Mix)", "Band - Song (feat. Little Mix) [Club Mix]", false),
        ("Song (feat. Little Mix)", "Band - Song (feat. Little Mix)", true),
        ("Song (feat. Little Mix)", "Band - Song (with Little Mix)", true),
        ("Song (feat. Little Mix)", "Band - Song", true),
        ("Song (Club Mix) (feat. Little Mix)", "Band - Song (Club Mix)", true),
    ] {
        assert_eq!(is_opened(title, video), expected, "{title}: {video}");
    }
}

/// "(Part 2)" is of another recording, however the part is written and whatever tag comes after it.
#[test]
fn a_video_of_a_part_isnt_the_whole_song() {
    for (title, video, expected) in [
        ("Song", "Band - Song (Part 2)", false),
        ("Song", "Band - Song (Pt. 2) (Official Video)", false),
        ("Song", "Band - Song [Part II]", false),
        ("Song", "Band - Song (Part 1 & 3 of 3)", false),
        ("Song", "Band - Song (Parts 2 & 3)", false),
        ("Song", "Band - Song (Part 1-3 of 3)", true),
        ("Song", "Band - Song (Official Video)", true),
        ("Song (Part 2)", "Band - Song (Part 2)", true),
    ] {
        let link = Song { length_ms: Some(240_000), ..song(title) };
        assert_eq!(opened_on_youtube(&link, &[], &[(video, "Band")]).is_some(), expected, "{title}: {video}");
    }
}

/// An instrumental lasts as long as the song, so a link that says no album doesn't open one whose album alone says it.
#[test]
fn a_link_with_no_album_opens_no_album_without_the_singer() {
    let link = Song { length_ms: Some(240_000), ..song("Song") };
    let opened = |rows: &[(&str, &str)]| opened_on_youtube(&link, rows, &[]);
    for album in ["Karaoke Hits", "Hits (Instrumental)"] {
        assert_eq!(opened(&[("Song", album)]), None, "{album}");
        assert_eq!(opened(&[("Song", album), ("Song", "Best")]).as_deref(), Some("song 1"), "{album}");
    }
    assert_eq!(opened(&[("Song", "Hits (Live)")]).as_deref(), Some("song 0"));
}

/// A video of another part says the song goes by its name here, so whoever picks isn't offered one named nothing like it.
#[test]
fn a_song_known_here_by_its_name_is_no_song_of_another() {
    let link = Song { length_ms: Some(240_000), ..song("Song") };
    let picked = |name: &str, video: &str| opened_with(Arc::new(First), &link, &[(name, "Album")], &[(video, "Band")]);
    assert_eq!(picked("歌", "Band - Another"), Some("song 0".to_string()));
    for video in ["Band - Song (Part 2)", "Band - Song [Pt. II]"] {
        assert_eq!(picked("歌", video), None, "{video}");
        assert_eq!(picked("Song", video), Some("song 0".to_string()), "{video}");
    }
}

/// YouTube Music's list of one song, which names its artist by their page.
fn song_with_its_artists_page(name: &str, artist: &str) -> Value {
    let column = |runs: Value| json!({"musicResponsiveListItemFlexColumnRenderer": {"text": {"runs": runs}}});
    let credit = json!({"text": artist, "navigationEndpoint": {"browseEndpoint": {"browseId": "UCband"}}});
    let about = json!([credit, {"text": " • "}, {"text": "Album"}, {"text": " • "}, {"text": "4:00"}]);
    let row = json!({"musicResponsiveListItemRenderer": {
        "flexColumns": [column(json!([{"text": name}])), column(about)],
        "playlistItemData": {"videoId": "song"},
    }});
    json!({"contents": {"sectionListRenderer": {"contents": [{"musicShelfRenderer": {"contents": [row]}}]}}})
}

/// When the stores are down, a song may be found by its artist's name in their own script, and by nothing else of it.
#[test]
fn an_artists_name_in_two_scripts_makes_no_other_song_theirs() {
    let opened = |link: &str, listed: &str| {
        let (english, japanese) = (song_with_its_artists_page(listed, "Band"), song_with_its_artists_page(listed, "バンド"));
        let web = Replay::answering(0, move |request| {
            let asked = request.json.as_deref().unwrap_or_default();
            match &request.url {
                url if !url.contains("music.youtube.com") => Err(Trouble::Network),
                _ if asked.contains(youtube_music::VIDEOS) => json(&json!({})),
                _ => json(if asked.contains("\"hl\":\"ja\"") { &japanese } else { &english }),
            }
        });
        let link = Song { length_ms: Some(240_000), ..Song::new(link, "バンド") };
        matches!(web.run(matcher(&web).lookup(Service::YoutubeMusic, &link, None, None)).found, Match::Found { .. })
    };
    assert!(opened("Song", "Song") && opened("♪", "♪"));
    assert!(!opened("Song", "Other") && !opened("♪", "★"));
}

#[test]
fn a_song_apple_has_with_no_length_has_no_usual_edition() {
    let usual = |length: Option<u64>| {
        let found = json!({"results": [{"trackId": 7, "trackName": "Song", "artistName": "Band", "trackTimeMillis": length}]});
        let web = Replay::answering(0, move |_| json(&found));
        let names = web.run(matcher(&web).search.names_of(&song("Song"), None));
        (names.is_on_apple, names.primary_edition.map(|edition| edition.length))
    };
    assert_eq!(usual(Some(240_000)), (true, Some(240_000)));
    assert_eq!(usual(None), (true, None));
}

#[test]
fn a_links_edition_is_in_doubt_when_apple_has_two_as_long() {
    let is_in_doubt = |editions: [(u64, u64); 2], link: Option<u64>| {
        let found = editions.map(|(id, ms)| json!({"trackId": id, "trackName": "Song", "artistName": "Band", "trackTimeMillis": ms}));
        let web = Replay::answering(0, move |_| json(&json!({"results": found})));
        web.run(matcher(&web).search.names_of(&Song { length_ms: link, ..song("Song") }, None)).is_edition_ambiguous
    };
    assert!(is_in_doubt([(7, 240_000), (8, 241_000)], Some(240_000)));
    assert!(!is_in_doubt([(7, 240_000), (8, 300_000)], Some(240_000)));
    assert!(!is_in_doubt([(7, 240_000), (7, 240_000)], Some(240_000)));
    assert!(!is_in_doubt([(7, 240_000), (8, 241_000)], None));
}

/// Only Chinese characters leave it open which of two languages an artist's own is.
#[test]
fn an_artist_is_looked_for_in_the_languages_their_name_is_written_in() {
    for (artist, own) in [("バンド", &["ja"][..]), ("밴드", &["ko"]), ("樂團", &["ja", "zh-TW"])] {
        let web = Replay::answering(0, |request| {
            if !request.url.contains("music.youtube.com") {
                return Err(Trouble::Network);
            }
            let is_for_songs = !request.json.as_deref().unwrap_or_default().contains(youtube_music::VIDEOS);
            json(&if is_for_songs { song_with_its_artists_page("Song", "Band") } else { json!({}) })
        });
        let link = Song { length_ms: Some(240_000), ..Song::new("Song", artist) };
        web.run(matcher(&web).lookup(Service::YoutubeMusic, &link, None, None));
        let bodies: Vec<Value> = web.asked().iter().filter_map(|(_, request)| crate::json::read(request.json.as_deref()?)).collect();
        let languages = bodies.iter().filter_map(|body| body["context"]["client"]["hl"].as_str());
        assert_eq!(languages.filter(|language| *language != "en").collect::<Vec<_>>(), own, "{artist}");
    }
}

/// Whoever asks may be on any thread, so what they're given to wait for must go between them.
#[cfg(not(target_arch = "wasm32"))]
#[test]
fn every_lookup_can_wait_on_any_thread() {
    fn goes_between<T: Send>(_: &T) {}
    let web = Replay::answering(0, |_| Err(Trouble::Network));
    let matcher = matcher(&web);
    let song = song("Song");
    goes_between(&matcher);
    goes_between(&matcher.lookup(Service::Deezer, &song, None, None));
    goes_between(&matcher.lookup_for_list(Service::Spotify, &song));
    goes_between(&matcher.youtube_queue(Service::Youtube, std::slice::from_ref(&song), |_| ()));
    goes_between(&matcher.cover(&song));
    goes_between(&matcher.covers(std::slice::from_ref(&song), |_, _| ()));
    goes_between(&matcher.radio_song(&song));
    goes_between(&matcher.other_qobuz_link(&song, ""));
    goes_between(&matcher.is_music_video(""));
}

#[test]
fn a_clock_set_during_a_lookup_changes_nothing() {
    // Two codes, the first copy's after `first` ms, and the other's, which more people play, after `second`, or never.
    let web = |first: u64, second: Option<u64>| {
        Replay::answering_after(1_800_000_000_000, move |request: &Request| {
            let copy = |id: u32, popularity: u32| {
                json(
                    &json!({"items": [{"id": id, "title": "Song", "artists": [{"name": "Band"}], "popularity": popularity, "duration": 200}]}),
                )
            };
            let row = |isrc: &str| json!({"title": "Song", "artist": {"name": "Band"}, "duration": 200, "isrc": isrc});
            match &request.url {
                url if url.contains("isrc=QZ0000000001") => Some((first, copy(1, 20))),
                url if url.contains("isrc=QZ0000000002") => Some((second?, copy(2, 80))),
                url if url.contains("api.deezer.com/search") => {
                    Some((0, json(&json!({"data": [row("QZ0000000001"), row("QZ0000000002")]}))))
                }
                _ => Some((0, answer(404, "", &[]))),
            }
        })
    };
    let on_tidal = |web: &Arc<Replay>| {
        let song = Song { length_ms: Some(200_000), ..song("Song") };
        let start = web.steady_ms();
        let found = web.run(matcher(web).lookup_for_list(Service::Tidal, &song));
        (found, web.steady_ms() - start)
    };
    let start = 1_800_000_000_000;
    // Set back: the copy found still opens by the lookup's last call, not past its limit.
    let back = web(3_000, None);
    back.set_clock(start + 1_000, start - 9_000);
    assert_eq!(on_tidal(&back), (found("https://tidal.com/browse/track/1"), 4_500));
    // Set ahead: the more played copy, found soon after the first, is still waited for.
    let ahead = web(100, Some(300));
    ahead.set_clock(start + 50, start + 10_000);
    assert_eq!(on_tidal(&ahead), (found("https://tidal.com/browse/track/2"), 300));
}

#[test]
fn a_browser_is_told_of_songs_on_spotify_by_their_embed_pages() {
    let web = Replay::answering(0, |request: &Request| {
        let embed = |entity: Value| {
            let data = json!({"props": {"pageProps": {"state": {"data": {"entity": entity}}}}});
            answer(200, &format!(r#"<script id="__NEXT_DATA__" type="application/json">{data}</script>"#), &[])
        };
        let song = |is_video: bool| json!({"name": "Song", "artists": [{"name": "Band"}, {"name": " "}, {"name": "Guest"}], "duration": 200_000, "isMusicVideo": is_video});
        match &request.url {
            url if url.contains("listenbrainz.org") => json(&json!([{"spotify_track_ids": ["video", "audio"]}])),
            url if url.ends_with("/embed/track/video") => embed(song(true)),
            url if url.ends_with("/embed/track/audio") => embed(song(false)),
            _ => answer(404, "", &[]),
        }
    });
    web.be_a_browser();
    let song = Song { length_ms: Some(200_000), ..Song::of(ItemType::Track, "Song", "Band, Guest") };
    assert_eq!(web.run(matcher(&web).lookup_for_list(Service::Spotify, &song)), found("https://open.spotify.com/track/audio"));
    // Its own page would show a browser an empty player.
    let pages: Vec<String> =
        web.asked().into_iter().map(|(_, request)| request.url).filter(|url| url.contains("open.spotify.com")).collect();
    assert_eq!(pages, ["https://open.spotify.com/embed/track/video", "https://open.spotify.com/embed/track/audio"]);
}

/// However many there are, the first few are asked for, each once.
#[test]
fn a_song_with_many_pages_on_spotify_is_looked_for_on_a_few() {
    let web = Replay::answering(0, |request: &Request| match &request.url {
        url if url.contains("listenbrainz.org") => {
            json(&json!([{"spotify_track_ids": ["1", "1", "2", "3", "2", "4", "5", "6", "7", "8"]}]))
        }
        _ => answer(404, "", &[]),
    });
    web.be_a_browser();
    let song = Song { length_ms: Some(200_000), ..Song::of(ItemType::Track, "Song", "Band") };
    let _ = web.run(matcher(&web).lookup_for_list(Service::Spotify, &song));
    let mut pages: Vec<String> =
        web.asked().into_iter().filter_map(|(_, request)| Some(request.url.split_once("/embed/track/")?.1.to_string())).collect();
    pages.sort();
    pages.dedup();
    assert_eq!(pages, ["1", "2", "3", "4", "5", "6"]);
}
