//! What the recorded scenes can't show: what's asked again, what's remembered, and what a slow or failed service comes to.

use super::memory::key;
use super::*;
use crate::kept::{DAY_MS, tests::Paper};
use crate::replay::{Replay, answer};
use crate::web::{address, query};
use crate::web_access::{Answer as Page, Request};
use serde_json::Value;

type Said = Result<Page, Trouble>;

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

fn matcher(web: &Arc<Replay>) -> Matcher {
    Matcher::new(web.clone(), Arc::new(NoOne), Arc::new(NoOne), "US")
}

fn json(value: &Value) -> Said {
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
    assert_eq!(matched(Service::Qobuz), [true, true, false, false]);
    assert_eq!(matched(Service::PrestoMusic), [false, true, false, false]);
    assert_eq!(matched(Service::AmazonMusic), [false; 4]);
    let web = Replay::answering(0, |_| Err(Trouble::Network));
    let matcher = matcher(&web);
    for (target, item) in [(Service::AmazonMusic, Track), (Service::Qobuz, Artist), (Service::PrestoMusic, Playlist)] {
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
        (Some(Service::Qobuz), &track, None, "find@40|QOBUZ|TRACK|Song|Band|https://x|1000"),
        (Some(Service::Spotify), &track, None, "find@40|SPOTIFY|TRACK|Song|Band|https://x|1000|edition|false|CODE|The Album"),
        (Some(Service::Tidal), &track, None, "find@40|TIDAL|TRACK|Song|Band|https://x|1000|edition|false|CODE"),
        (Some(Service::Qobuz), &live, None, "find@40|QOBUZ|TRACK|Song|Band||album=hitslive|take=Live"),
        (Some(Service::Qobuz), &named_live, None, "find@40|QOBUZ|TRACK|Song (Live)|Band|"),
        (Some(Service::Qobuz), &live_album, None, "find@32|QOBUZ|ALBUM|Song|Band|"),
        (None, &live, None, "find@32||TRACK|Song|Band|"),
        (Some(Service::Tidal), &album, None, "find@35|TIDAL|ALBUM|Album|Band||edition|null|7|kind=EP"),
        (Some(Service::Deezer), &album, None, "find@32|DEEZER|ALBUM|Album|Band||edition|null|EP"),
        (
            Some(Service::Deezer),
            &album,
            apple.as_ref(),
            "find@36|DEEZER|ALBUM|Album|Band||from=APPLE_MUSIC/ALBUM/1|store=ar/null|edition|null|EP",
        ),
        (
            Some(Service::Tidal),
            &album,
            apple_us.as_ref(),
            "find@36|TIDAL|ALBUM|Album|Band||from=APPLE_MUSIC/ALBUM/1|store=us/null|edition|null|7|kind=EP",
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
    assert_eq!(by_album("Alive"), "find@40|QOBUZ|TRACK|Song|Band|");
    let on_youtube = |album: &str| key("find", Some(Service::YoutubeMusic), &Song { album: Some(album.to_string()), ..song("Song") }, None);
    assert_eq!(on_youtube("Alive"), "find@40|YOUTUBE_MUSIC|TRACK|Song|Band||album=alive");
    assert_eq!(on_youtube("A (Live)"), "find@40|YOUTUBE_MUSIC|TRACK|Song|Band||album=alive|take=Live");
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
