//! What the scenes don't have: how long lookups wait, what's kept between them, and what an app is told.

use super::look::Marks;
use super::*;
use crate::kept::tests::Paper;
use crate::links::Link;
use crate::matcher::{self, Directory, LinkedArtist};
use crate::replay::{Replay, answer};
use crate::web::asking;
use crate::web_access::Answer;
use serde_json::json;

type Said = Result<Answer, Trouble>;

const TIMED: &str = "[00:01.00]First line of it\n[00:09.00]Second line of it";

struct NoGuide;

impl Guide for NoGuide {
    fn youtube_song<'a>(&'a self, _song: &'a Song) -> Waiting<'a, Option<String>> {
        Box::pin(std::future::ready(None))
    }
}

/// A guide who knows the video, after a while.
struct Slow(Arc<Replay>, u64);

impl Guide for Slow {
    fn youtube_song<'a>(&'a self, _song: &'a Song) -> Waiting<'a, Option<String>> {
        Box::pin(async {
            self.0.sleep(self.1).await;
            None
        })
    }
}

/// A catalogue that knows no one.
struct NoDirectory;

impl Directory for NoDirectory {
    fn spotify_artist<'a>(&'a self, _name: &'a str) -> Waiting<'a, Result<Option<String>, Trouble>> {
        Box::pin(std::future::ready(Ok(None)))
    }

    fn artist_aliases<'a>(&'a self, _name: &'a str) -> Waiting<'a, Option<Vec<String>>> {
        Box::pin(std::future::ready(None))
    }

    fn linked_artist<'a>(&'a self, _link: &'a Link) -> Waiting<'a, Result<Option<LinkedArtist>, Trouble>> {
        Box::pin(std::future::ready(Ok(None)))
    }

    fn spotify_album<'a>(&'a self, _song: &'a Song) -> Waiting<'a, Result<Option<String>, Trouble>> {
        Box::pin(std::future::ready(Ok(None)))
    }
}

impl matcher::Guide for NoGuide {
    fn pick<'a>(&'a self, _song: &'a Song, _rows: &'a [String], _videos: bool) -> Waiting<'a, Option<usize>> {
        Box::pin(std::future::ready(None))
    }
}

/// The web, with an answer late when `late` says so.
struct Late(Arc<Replay>, fn(&Request) -> bool);

impl Outside for Late {
    fn send(&self, request: Request) -> Waiting<'_, Said> {
        Box::pin(async {
            if (self.1)(&request) {
                self.0.sleep(1_000).await;
            }
            self.0.send(request).await
        })
    }

    fn sleep(&self, ms: u64) -> Waiting<'_, ()> {
        self.0.sleep(ms)
    }

    fn now_ms(&self) -> u64 {
        self.0.now_ms()
    }

    fn nonce(&self) -> String {
        self.0.nonce()
    }
}

/// A device that knows it has no network.
struct Offline(Arc<Replay>);

impl Outside for Offline {
    fn send(&self, request: Request) -> Waiting<'_, Said> {
        self.0.send(request)
    }

    fn sleep(&self, ms: u64) -> Waiting<'_, ()> {
        self.0.sleep(ms)
    }

    fn now_ms(&self) -> u64 {
        self.0.now_ms()
    }

    fn nonce(&self) -> String {
        self.0.nonce()
    }

    fn is_offline(&self) -> bool {
        true
    }
}

/// What YouTube Music answers for a video whose page has these lines, each with when it starts.
fn video_with(lines: &[(&str, &str)], request: &Request) -> Option<Said> {
    let sent = request.json.as_deref().unwrap_or_default();
    let line = |(text, start): &(&str, &str)| json!({"lyricLine": text, "cueRange": {"startTimeMilliseconds": start}});
    let lines = json!({"timedLyricsData": lines.iter().map(line).collect::<Vec<Value>>()});
    let answered = match request.url.split(['/', '?']).nth(5) {
        Some("next") if sent.contains("songvideo00") => json!({"tabs": [{"browseEndpoint": {"browseId": "MPLYt_words"}}]}),
        Some("browse") if sent.contains("MPLYt_words") => json!({"contents": {"elementRenderer": {"newElement": {"type": {
            "componentType": {"model": {"timedLyricsModel": {"lyricsData": lines}}},
        }}}}}),
        _ => return None,
    };
    Some(answer(200, &answered.to_string(), &[]))
}

pub(super) fn finder(web: &Arc<Replay>) -> Finder {
    Finder::new(web.clone(), Arc::new(NoGuide), "2.3.3")
}

fn song() -> Song {
    Song { length_ms: Some(200_000), ..Song::new("Song", "Band") }
}

fn is_lrclib(request: &Request) -> bool {
    request.url.starts_with("https://lrclib.net/")
}

fn copy(words: &str, timed: &str) -> Said {
    let copy = json!([{"trackName": "Song", "artistName": "Band", "duration": 200, "plainLyrics": words, "syncedLyrics": timed}]);
    answer(200, &copy.to_string(), &[])
}

/// Every place but LRCLIB answers with none.
fn nowhere_else(request: &Request, lrclib: impl Fn() -> Said) -> Said {
    if is_lrclib(request) { lrclib() } else { answer(200, r#"{"results":[],"response":{"sections":[]}}"#, &[]) }
}

/// A web that has each of these answers for what asks for all the words before it, wherever they are, and nothing for the rest.
pub(super) fn web_with(answers: impl IntoIterator<Item = (&'static str, Value)>) -> Arc<Replay> {
    let answers: Vec<(&str, Value)> = answers.into_iter().collect();
    Replay::answering(0, move |request| {
        let asked = format!("{} {}", request.url, request.json.as_deref().unwrap_or_default());
        match answers.iter().find(|(words, _)| words.split(' ').all(|word| asked.contains(word))) {
            // A page that isn't an answer.
            Some((_, Value::String(page))) => answer(200, page, &[]),
            Some((_, said)) => answer(200, &said.to_string(), &[]),
            None => nowhere_else(request, || answer(200, "[]", &[])),
        }
    })
}

fn found(lyrics: &Lyrics) -> Option<&Found> {
    match lyrics {
        Lyrics::Found(found) => Some(found),
        _ => None,
    }
}

fn words(lyrics: &Lyrics) -> Option<&str> {
    found(lyrics).map(|found| found.words.as_str())
}

#[test]
fn a_recording_is_told_by_its_names_and_its_length() {
    let song = |title: &str, artist: &str, length_ms: Option<u64>| Song { length_ms, ..Song::new(title, artist) };
    let one = song("Song", "Band", Some(200_000));
    for (other, is_same) in [
        (song("Song", "Band", Some(203_000)), true),
        (song("Song", "Band", Some(203_001)), false),
        (song("Song", "Band", None), true),
        (song("Song", "Singer", Some(200_000)), false),
        (song("Other", "Band", Some(200_000)), false),
    ] {
        assert_eq!(is_same_recording(&one, &other), is_same, "{other:?}");
    }
    let on = |album: &str| Song { album: Some(album.to_string()), ..one.clone() };
    for (album, is_same) in [("Hits", true), ("Hits (Live)", true), ("Hits (Instrumentals)", false)] {
        assert_eq!((is_same_recording(&one, &on(album)), is_same_recording(&on(album), &one)), (is_same, is_same), "{album}");
        assert!(is_same_recording(&on(album), &on(album)), "{album}");
    }
}

#[test]
fn words_are_looked_for_again_when_others_can_be_nearer() {
    let words = |length_ms: Option<u64>| Lyrics::Found(Found { words: "Sung".to_string(), length_ms, ..Found::from(LRCLIB) });
    for (found, asked_ms, length_ms, is_outdated) in [
        // Nothing new is said.
        (words(Some(197_000)), Some(200_000), Some(200_000), false),
        (words(Some(197_000)), Some(200_000), None, false),
        (words(Some(197_000)), None, None, false),
        // They say they're for one this long.
        (words(Some(197_000)), Some(200_000), Some(198_000), false),
        (words(Some(197_000)), Some(200_000), Some(198_001), true),
        (words(Some(197_000)), Some(200_000), Some(201_000), true),
        // They don't say, or there are none: only a length that isn't the same said to another second tells more.
        (words(None), Some(200_000), Some(201_000), false),
        (words(None), Some(200_000), Some(201_001), true),
        (words(None), None, Some(200_000), true),
        (Lyrics::None, Some(200_000), Some(199_000), false),
        (Lyrics::None, Some(200_000), Some(198_999), true),
        (Lyrics::Unavailable, None, Some(200_000), true),
    ] {
        assert_eq!(found.is_outdated(asked_ms, length_ms), is_outdated, "{found:?} {asked_ms:?} {length_ms:?}");
    }
    assert!(
        is_rounded(Some(1_000), Some(2_000))
            && !is_rounded(Some(1_000), Some(2_001))
            && !is_rounded(None, Some(1))
            && !is_rounded(None, None)
    );
}

/// LRCLIB with a song of the band's by each of these names, its words sung until so many seconds.
fn lrclib_by_name(songs: &'static [(&'static str, &'static str, u64)]) -> Arc<Replay> {
    Replay::answering(0, |request| {
        let copy = |(name, words, last): &(&str, &str, u64)| {
            let timed = format!("[00:01.00]{words}\n[{:02}:{:02}.00]The end of it", last / 60, last % 60);
            json!({"trackName": name, "artistName": "Band", "duration": last + 20, "syncedLyrics": timed})
        };
        let is_asked = |name: &str| request.url.contains(&format!("{}&", asking("search", &[("track_name", name)])));
        let copies: Vec<Value> = songs.iter().filter(|(name, ..)| is_asked(name)).map(copy).collect();
        nowhere_else(request, || answer(200, &json!(copies).to_string(), &[]))
    })
}

#[test]
fn a_version_in_a_title_is_no_other_songs_name() {
    let web = lrclib_by_name(&[("Live", "Words of another song", 180), ("Live Version", "Words of another song", 180)]);
    for (title, sung) in [("Kite - Live", None), ("凧 - Live Version", None), ("Live", Some("Words of another song\nThe end of it"))] {
        let song = Song { title: title.to_string(), ..song() };
        assert_eq!(words(&web.run(finder(&web).lyrics_of(&song))), sung, "{title}");
    }
}

#[test]
fn words_sung_past_the_end_under_one_name_dont_end_the_search_under_the_other() {
    let web = lrclib_by_name(&[("Kite - 凧", "Of a longer one", 240), ("Kite", "Of this one", 180)]);
    let song = Song { title: "Kite - 凧".to_string(), ..song() };
    assert_eq!(words(&web.run(finder(&web).first_look(&song)).lyrics), Some("Of this one\nThe end of it"));
    assert_eq!(words(&web.run(finder(&web).lyrics_of(&song))), Some("Of this one\nThe end of it"));
}

#[test]
fn a_lookup_can_move_between_threads() {
    fn moves<T: Send>(one: T) -> T {
        one
    }
    fn is_shared<T: Send + Sync>(_: &T) {}
    let web = Replay::answering(0, |request| nowhere_else(request, || copy("First line of it", "")));
    let finder = finder(&web);
    is_shared(&finder);
    let song = song();
    let first = web.run(moves(finder.first_look(&song)));
    assert_eq!(words(&web.run(moves(finder.retimed(&song, first.lyrics)))), Some("First line of it"));
    assert_eq!(words(&web.run(moves(finder.lyrics_of(&song)))), Some("First line of it"));
}

#[test]
fn a_lookup_takes_little_of_a_threads_stack() {
    let finder = finder(&Replay::silent());
    let song = song();
    let sizes =
        [size_of_val(&finder.first_look(&song)), size_of_val(&finder.lyrics_of(&song)), size_of_val(&finder.retimed(&song, Lyrics::None))];
    // Swift runs one on a thread with 512 KB for all of its calls.
    assert!(sizes.iter().all(|size| *size < 4_096), "{sizes:?}");
}

#[test]
fn it_says_who_asks() {
    let web = Replay::answering(0, |request| nowhere_else(request, || copy("", TIMED)));
    web.run(finder(&web).lyrics_of(&song()));
    let asked = web.asked();
    let (_, search) = asked.iter().find(|(_, request)| is_lrclib(request)).cloned().unwrap_or_else(|| panic!("LRCLIB wasn't asked"));
    assert_eq!(search.url, "https://lrclib.net/api/search?track_name=Song&artist_name=Band");
    let says = ("User-Agent".to_string(), "Crosstune/2.3.3 (https://github.com/astrovm/crosstune)".to_string());
    assert!(search.headers.contains(&says), "{:?}", search.headers);
}

#[test]
fn a_busy_lrclib_is_asked_again_a_moment_later() {
    let tries = Mutex::new(0);
    let web = Replay::answering(1_000, move |request| {
        nowhere_else(request, || {
            let mut tries = tries.lock().unwrap_or_else(std::sync::PoisonError::into_inner);
            *tries += 1;
            match *tries {
                1 => answer(503, "", &[]),
                // Its errors can come as an answer too.
                2 => answer(200, r#"{"code":429,"name":"TooManyRequests"}"#, &[]),
                _ => copy("", TIMED),
            }
        })
    });
    let looked = web.run(finder(&web).waiting(Waits { busy_ms: 700, ..Waits::default() }).lyrics_of(&song()));
    assert_eq!(words(&looked), Some("First line of it\nSecond line of it"));
    let asked: Vec<u64> = web.asked().iter().filter(|(_, request)| is_lrclib(request)).map(|(at, _)| *at).collect();
    assert_eq!(asked, [1_000, 1_700, 2_400]);
}

#[test]
fn a_device_with_no_network_doesnt_wait_for_a_busy_lrclib() {
    let web = Replay::answering(0, |_| Err(Trouble::Network));
    let kept = Song { length_ms: Some(320_000), ..song() };
    let offline = Finder::new(Arc::new(Offline(web.clone())), Arc::new(NoGuide), "test").remembering(Arc::new(Paper::default()));
    offline.keep(&kept, &Lyrics::Found(Found { words: "Kept".to_string(), ..Found::default() }));
    // Those kept are another recording's, which are only shown as no one answers.
    assert!(offline.is_kept(&kept) && !offline.is_kept(&song()));
    assert_eq!(words(&web.run(offline.lyrics_of(&song()))), Some("Kept"));
    assert_eq!(web.now_ms(), 0);
}

#[test]
fn a_song_lrclib_stays_busy_for_isnt_said_to_have_no_words() {
    let web = Replay::answering(0, |request| nowhere_else(request, || answer(503, "", &[])));
    assert_eq!(web.run(finder(&web).lyrics_of(&song())), Lyrics::Unavailable);
    let asked: Vec<u64> = web.asked().iter().filter(|(_, request)| is_lrclib(request)).map(|(at, _)| *at).collect();
    // Five tries, and once the others had none, five more.
    assert_eq!(asked, [0, 1_000, 2_000, 3_000, 4_000, 4_000, 5_000, 6_000, 7_000, 8_000]);
    let web = Replay::answering(0, |request| nowhere_else(request, || answer(200, "[]", &[])));
    assert_eq!(web.run(finder(&web).lyrics_of(&song())), Lyrics::None);
}

#[test]
fn words_lrclib_gives_at_last_are_shown_when_the_time_runs_out() {
    let tries = Mutex::new(0);
    let web = Replay::answering(0, move |request| {
        nowhere_else(request, || {
            let mut tries = tries.lock().unwrap_or_else(std::sync::PoisonError::into_inner);
            *tries += 1;
            if *tries <= 5 { answer(503, "", &[]) } else { copy("First line of it", "") }
        })
    });
    let slow = Finder::new(web.clone(), Arc::new(Slow(web.clone(), 60_000)), "test");
    let waits = Waits { service_ms: 5_000, busy_ms: 10, total_ms: 900 };
    assert_eq!(words(&web.run(slow.waiting(waits).lyrics_of(&song()))), Some("First line of it"));
    assert_eq!(web.now_ms(), 900);
}

#[test]
fn a_web_that_never_answers_ends_a_lookup_in_time() {
    let waits = Waits::default();
    assert_eq!((waits.service_ms, waits.busy_ms, waits.total_ms), (5_000, 1_000, 30_000));
    let web = Replay::silent();
    assert_eq!(web.run(finder(&web).lyrics_of(&song())), Lyrics::Unavailable);
    let took = web.now_ms();
    // LRCLIB's tries have 12 seconds together, before and after the others.
    assert!((24_000..=30_000).contains(&took), "{took}");
    let web = Replay::silent();
    assert_eq!(web.run(finder(&web).waiting(Waits { total_ms: 9_000, ..waits }).lyrics_of(&song())), Lyrics::Unavailable);
    assert_eq!(web.now_ms(), 9_000);
}

#[test]
fn a_slow_guide_is_given_the_time_of_one_service() {
    let web = Replay::answering(0, |request| nowhere_else(request, || copy("First line of it", "")));
    let slow =
        Finder::new(web.clone(), Arc::new(Slow(web.clone(), 60_000)), "test").waiting(Waits { service_ms: 4_000, ..Waits::default() });
    let first = web.run(slow.first_look(&song()));
    assert_eq!(words(&first.lyrics), Some("First line of it"));
    assert_eq!(web.now_ms(), 4_000);
}

#[test]
fn whats_known_before_the_time_runs_out_stays() {
    // No place has words under its names, and the guide is too slow for all the singers its title may name.
    let web = Replay::answering(0, |request| nowhere_else(request, || answer(200, "[]", &[])));
    let slow =
        Finder::new(web.clone(), Arc::new(Slow(web.clone(), 60_000)), "test").waiting(Waits { service_ms: 8_000, ..Waits::default() });
    let song = Song::new("Kite Full Song | First Singer | Second Singer", "Label");
    assert_eq!(web.run(slow.first_look(&song)).lyrics, Lyrics::None);
    assert_eq!(web.now_ms(), 30_000);
}

#[test]
fn words_found_before_the_time_runs_out_are_shown() {
    let copy = json!({"id": 1, "name": "Song", "duration": 200_000, "artists": [{"name": "Band"}], "album": {"name": "Album"}});
    let web = web_with([
        ("music.163.com/api/search", json!({"result": {"songs": [copy]}})),
        ("music.163.com/api/song/lyric id=1&", json!({"lrc": {"lyric": TIMED}})),
    ]);
    // LRCLIB is asked at once, and hasn't answered yet when the time is up.
    let late = Finder::new(Arc::new(Late(web.clone(), |request| !request.url.contains("music.163.com"))), Arc::new(NoGuide), "test");
    let late = late.waiting(Waits { total_ms: 900, ..Waits::default() });
    let first = web.run(late.first_look(&song()));
    assert_eq!((words(&first.lyrics), web.now_ms()), (Some("First line of it\nSecond line of it"), 900));
}

#[test]
fn words_for_another_take_are_shown_when_a_busy_lrclib_may_have_this_ones() {
    // With no length to go by, NetEase's first is found; then the store says the song is as long as its other one, with no words.
    let recording = json!({"trackId": 7, "trackName": "Song", "artistName": "Band", "trackTimeMillis": 200_000});
    let copies = [(1, 260_000), (2, 200_000)].map(|(id, length_ms)| {
        json!({"id": id, "name": "Song", "duration": length_ms, "artists": [{"name": "Band"}], "album": {"name": "Album"}})
    });
    let looked = |lrclib: u16| {
        let (recording, copies) = (recording.clone(), copies.clone());
        let web = Replay::answering(0, move |request| match &request.url {
            url if url.contains("itunes.apple.com/search") => answer(200, &json!({"results": [recording]}).to_string(), &[]),
            url if url.contains("music.163.com/api/search") => answer(200, &json!({"result": {"songs": copies}}).to_string(), &[]),
            url if url.contains("music.163.com/api/song/lyric") && url.contains("id=1&") => {
                answer(200, &json!({"lrc": {"lyric": TIMED}}).to_string(), &[])
            }
            _ => nowhere_else(request, || answer(lrclib, "[]", &[])),
        });
        web.run(finder(&web).lyrics_of(&Song::new("Song", "Band")))
    };
    assert_eq!(words(&looked(503)), Some("First line of it\nSecond line of it"));
    assert_eq!(looked(200), Lyrics::None);
}

#[test]
fn a_store_slow_to_say_how_long_a_song_is_loses_no_words() {
    let copies = json!([200, 260].map(|seconds| {
        let timed = format!("[00:10.00]Sung for {seconds}\n[00:20.00]Second line of it");
        json!({"trackName": "Song", "artistName": "Band", "duration": seconds, "syncedLyrics": timed})
    }));
    let copies = copies.to_string();
    let looked = |after_ms: u64, busy: usize, total_ms: u64| {
        let (copies, tries) = (copies.clone(), Mutex::new(0));
        let web = Replay::answering_after(0, move |request| {
            if request.url.contains("itunes.apple.com") {
                return None;
            }
            if !is_lrclib(request) {
                return Some((after_ms, nowhere_else(request, || answer(200, "[]", &[]))));
            }
            let mut tries = tries.lock().unwrap_or_else(std::sync::PoisonError::into_inner);
            *tries += 1;
            Some((after_ms, if *tries <= busy { answer(503, "", &[]) } else { answer(200, &copies, &[]) }))
        });
        let finder = finder(&web).waiting(Waits { total_ms, ..Waits::default() });
        web.run(finder.lyrics_of(&Song::new("Song", "Band")))
    };
    const FIRST: Option<&str> = Some("Sung for 200\nSecond line of it");
    assert_eq!(words(&looked(100, 0, 30_000)), FIRST);
    // LRCLIB was busy first, so its own time runs out before the store's, and so does the whole lookup's here.
    assert_eq!(words(&looked(4_000, 1, 30_000)), FIRST);
    assert_eq!(words(&looked(4_000, 1, 10_000)), FIRST);
}

#[test]
fn words_under_the_whole_credit_are_kept_while_the_lead_artists_are_asked_for() {
    // LRCLIB is busy at first, the others take their time to have none, and it never answers for the lead artist.
    let tries = Mutex::new(0);
    let web = Replay::answering_after(0, move |request| {
        if !is_lrclib(request) {
            return Some((4_000, nowhere_else(request, || answer(200, "[]", &[]))));
        }
        if !request.url.contains("Second") {
            return None;
        }
        let mut tries = tries.lock().unwrap_or_else(std::sync::PoisonError::into_inner);
        *tries += 1;
        let copy =
            json!([{"trackName": "Kite", "artistName": "Lake Choir, Second, Third", "duration": 200, "plainLyrics": "First line of it"}]);
        Some(if *tries <= 5 { (1_000, answer(503, "", &[])) } else { (100, answer(200, &copy.to_string(), &[])) })
    });
    let song = Song { length_ms: Some(200_000), ..Song::new("Kite", "Lake Choir, Second, Third") };
    let first = web.run(finder(&web).first_look(&song));
    assert_eq!((words(&first.lyrics), web.now_ms()), (Some("First line of it"), 30_000));
}

#[test]
fn a_cover_says_its_words_are_the_originals_when_the_time_runs_out_too() {
    // Timed too fast to sing, so others are asked for better.
    let rushed: Vec<String> = (10..16).map(|at| format!("[00:01.{at}]Line {at} of the words to sing")).collect();
    let rushed = rushed.join("\n");
    let web = Replay::answering(0, move |request| {
        nowhere_else(request, || if request.url.contains("artist_name=Band") { copy("", &rushed) } else { answer(200, "[]", &[]) })
    });
    // NetEase is slow to say it has none for the original.
    let is_late = |request: &Request| request.url.contains("music.163.com") && request.url.contains("s=Song%20Band&");
    let shown = |title: &str, artist: &str, length_ms: u64| {
        let late = Finder::new(Arc::new(Late(web.clone(), is_late)), Arc::new(NoGuide), "test");
        let started = web.now_ms();
        let cover = Song { length_ms: Some(length_ms), ..Song::new(title, artist) };
        let lyrics = web.run(late.waiting(Waits { total_ms: 900, ..Waits::default() }).lyrics_of(&cover));
        assert_eq!(web.now_ms() - started, 900);
        found(&lyrics).map(|found| (found.source.clone().unwrap_or_default(), found.lines.len()))
    };
    // As when there was time: with the original's times only when it's as long.
    let cover = "Song (In the Style of Band)";
    assert_eq!(shown(cover, "Singer", 200_000), Some(("lrclib, the original's".to_string(), 6)));
    assert_eq!(shown(cover, "Singer", 261_000), Some(("lrclib, the original's".to_string(), 0)));
    // With none for the original, those of the singer its artist field names are its own.
    let of_no_one = "Song (In the Style of No One)";
    assert_eq!(shown(of_no_one, &format!("{of_no_one} - Band"), 200_000), Some(("lrclib".to_string(), 6)));
}

#[test]
fn words_found_need_no_second_lookup_even_after_a_restart() {
    let web = Replay::answering(DAY_MS, |request| nowhere_else(request, || copy("", TIMED)));
    let paper = Arc::new(Paper::default());
    let launched = || finder(&web).remembering(paper.clone());
    let first = web.run(launched().lyrics_of(&song()));
    assert_eq!(found(&first).map(|found| found.lines.len()), Some(2));
    assert!(!web.asked().is_empty());
    let again = web.run(launched().first_look(&song()));
    assert_eq!(again, FirstLook { lyrics: first, is_final: true, is_fallback: false });
    // Another recording of it has its own.
    assert_eq!(web.asked(), []);
    web.run(launched().lyrics_of(&Song { length_ms: Some(260_000), ..song() }));
    assert!(!web.asked().is_empty());
}

#[test]
fn words_show_at_once_and_are_timed_better_later() {
    let web = Replay::answering(0, |request| nowhere_else(request, || copy("First line of it", "")));
    let paper = Arc::new(Paper::default());
    let finder = finder(&web).remembering(paper.clone());
    let first = web.run(finder.first_look(&song()));
    assert!(!first.is_final);
    // Shown again before that's done, they're still to be timed.
    web.asked();
    assert_eq!(web.run(finder.first_look(&song())), first);
    assert_eq!(web.asked(), []);
    let better = web.run(finder.retimed(&song(), first.lyrics.clone()));
    assert_eq!(better, first.lyrics);
    assert!(web.run(finder.first_look(&song())).is_final);
}

#[test]
fn a_song_without_words_is_asked_about_again() {
    let web = Replay::answering(0, |request| nowhere_else(request, || answer(200, "[]", &[])));
    let finder = finder(&web).remembering(Arc::new(Paper::default()));
    for _ in 0..2 {
        assert_eq!(web.run(finder.lyrics_of(&song())), Lyrics::None);
        assert!(web.asked().iter().any(|(_, request)| is_lrclib(request)));
    }
}

#[test]
fn words_kept_by_an_app_are_the_ones_shown() {
    let web = Replay::silent();
    let paper = Arc::new(Paper::default());
    let mine = Found { lines: vec![Line::new(1_000, "Mine")], words: "Mine".to_string(), ..Found::from(LRCLIB) };
    let kept = |retry_timing: bool| {
        let finder = finder(&web).remembering(paper.clone());
        finder.keep(&song(), &Lyrics::Found(Found { retry_timing, ..mine.clone() }));
        web.run(finder.first_look(&song()))
    };
    let shown = Lyrics::Found(mine.clone());
    assert_eq!(kept(false), FirstLook { lyrics: shown.clone(), is_final: true, is_fallback: false });
    assert_eq!(kept(true), FirstLook { lyrics: shown.clone(), is_final: false, is_fallback: false });
    assert_eq!(web.now_ms(), 0);
    // With nothing else reachable, another recording of the song shows them too, timed for one as long as this one's app said.
    let finder = finder(&web).remembering(paper);
    // They're only read by one that doesn't say how long it is.
    for (length_ms, lines) in [(Some(300_000), mine.lines.clone()), (None, Vec::new())] {
        let look = web.run(finder.first_look(&Song { length_ms, ..song() }));
        let lent = Lyrics::Found(Found { length_ms: Some(200_000), lines, ..mine.clone() });
        assert_eq!(look, FirstLook { lyrics: lent, is_final: true, is_fallback: true });
    }
}

#[test]
fn offline_a_recording_as_long_lends_its_words_first() {
    let web = Replay::silent();
    let finder = finder(&web).remembering(Arc::new(Paper::default()));
    let kept = |words: &str, length_ms: Option<u64>, said_ms: Option<u64>| {
        let lines = vec![Line::new(1_000, words)];
        let found = Found { words: words.to_string(), lines, length_ms: said_ms, ..Found::from(LRCLIB) };
        finder.keep(&Song { length_ms, ..song() }, &Lyrics::Found(found));
    };
    let shown = |length_ms: Option<u64>| {
        let look = web.run(finder.first_look(&Song { length_ms, ..song() }));
        assert!(look.is_fallback, "{length_ms:?}");
        // They say when they're sung only where it's known how long both are.
        let is_told = length_ms.is_some() && words(&look.lyrics) != Some("Unknown");
        assert!(matches!(&look.lyrics, Lyrics::Found(found) if found.lines.is_empty() != is_told), "{length_ms:?}");
        words(&look.lyrics).map(str::to_string)
    };
    kept("Studio, before", Some(202_000), None);
    kept("Studio", Some(200_000), None);
    kept("Live", Some(300_000), None);
    // The sheet itself says how long its recording is, whatever the app said.
    kept("Edit", Some(400_000), Some(150_000));
    assert_eq!(shown(None).as_deref(), Some("Edit"));
    kept("Unknown", None, None);
    for (length_ms, expected) in [
        // As near both, the newest is it.
        (Some(201_000), "Studio"),
        (Some(201_001), "Studio, before"),
        (Some(205_000), "Studio, before"),
        (Some(303_000), "Live"),
        (Some(151_000), "Edit"),
        // None is as long, or the song doesn't say: the newest.
        (Some(401_000), "Unknown"),
        (Some(250_000), "Unknown"),
    ] {
        assert_eq!(shown(length_ms).as_deref(), Some(expected), "{length_ms:?}");
    }
    let look = web.run(finder.first_look(&Song { length_ms: None, ..song() }));
    assert_eq!((words(&look.lyrics), look.is_fallback), (Some("Unknown"), false));
    // Nearer, words that don't say when they're sung still can't be followed.
    let read = Found { words: "Read".to_string(), ..Found::from(LRCLIB) };
    finder.keep(&Song { length_ms: Some(300_500), ..song() }, &Lyrics::Found(read.clone()));
    assert_eq!(shown(Some(300_600)).as_deref(), Some("Live"));
    let look = web.run(finder.first_look(&Song { length_ms: Some(303_200), ..song() }));
    assert_eq!(words(&look.lyrics), Some("Read"));
    // Nor can words sung past the song's end.
    let longer = Found { lines: vec![Line::new(1_000, "Longer"), Line::new(330_000, "Longer")], words: "Longer".to_string(), ..read };
    finder.keep(&Song { length_ms: Some(300_700), ..song() }, &Lyrics::Found(longer));
    assert_eq!(shown(Some(300_690)).as_deref(), Some("Live"));
}

/// Their letters alone, they'd all be one song with no name, by one band with none.
#[test]
fn offline_a_song_named_by_signs_lends_nothing_to_another() {
    let web = Replay::silent();
    let finder = finder(&web).remembering(Arc::new(Paper::default()));
    let note = Song { recording_id: Some("app:one".to_string()), length_ms: Some(200_000), ..Song::new("♪", "Band") };
    let other_app = Song { recording_id: Some("app:two".to_string()), ..note.clone() };
    finder.keep(&note, &Lyrics::Found(Found { words: "Of the note".to_string(), ..Found::default() }));
    for same in [note.clone(), other_app, Song::new("♪", "Band")] {
        assert_eq!(words(&web.run(finder.lyrics_of(&same))), Some("Of the note"), "{same:?}");
    }
    let named = |title: &str, artist: &str| Song { title: title.to_string(), artist: artist.to_string(), ..note.clone() };
    for other in [named("★", "Band"), Song { recording_id: None, ..named("★", "Band") }, named("♪", "!!!"), named("Song", "Band")] {
        assert_eq!(web.run(finder.lyrics_of(&other)), Lyrics::Unavailable, "{other:?}");
    }
}

/// A kept file can say anything, so it's read only as far as what's found is.
#[test]
fn kept_words_that_are_no_songs_are_looked_for_again() {
    let web = Replay::silent();
    let lines = |count: usize| "a\n".repeat(count - 1) + "a";
    let marks = ["♪", "(x2)", ""].map(|mark| (mark.to_string(), false));
    for (words, is_kept) in [(lines(10_000), true), (lines(10_001), false)].into_iter().chain(marks) {
        let finder = finder(&web).remembering(Arc::new(Paper::default()));
        finder.keep(&song(), &Lyrics::Found(Found { words, ..Found::default() }));
        assert_eq!(finder.is_kept(&song()), is_kept);
    }
    // One of NetEase's can be only credits. Another place's that reads the same is words, as it adds none.
    let of_netease = |words: &str| Found { words: words.to_string(), ..Found::from("netease") };
    for (kept, is_kept) in [
        (of_netease("作词 : Someone"), false),
        (of_netease("作词 : Someone\nSung"), true),
        (of_netease("[Instrumental]"), true),
        (Found { source: Some(LRCLIB.to_string()), ..of_netease("作词 : Someone") }, true),
    ] {
        let finder = finder(&web).remembering(Arc::new(Paper::default()));
        finder.keep(&song(), &Lyrics::Found(kept.clone()));
        assert_eq!(finder.is_kept(&song()), is_kept, "{kept:?}");
        let look = web.run(finder.first_look(&song()));
        assert_eq!((look.lyrics == Lyrics::Unavailable, look.is_fallback), (!is_kept, false), "{kept:?}");
    }
    // A recording with words lends them, though ones with none are nearer and newer.
    let finder = finder(&web).remembering(Arc::new(Paper::default()));
    let of = |length_ms: u64| Song { length_ms: Some(length_ms), ..song() };
    for (length_ms, words) in [(200_000, "Words"), (201_000, "♪"), (201_100, "作词 : Someone")] {
        finder.keep(&of(length_ms), &Lyrics::Found(of_netease(words)));
    }
    assert_eq!(words(&web.run(finder.first_look(&of(201_500))).lyrics), Some("Words"));
}

#[test]
fn only_a_song_by_someone_has_words() {
    let web = Replay::silent();
    let finder = finder(&web);
    let none = FirstLook { lyrics: Lyrics::None, is_final: true, is_fallback: false };
    for song in [Song::new(" ", "Band"), Song::new("Song", "\u{a0}"), Song { item: ItemType::Album, ..song() }] {
        assert_eq!(web.run(finder.first_look(&song)), none, "{song:?}");
        assert_eq!(web.run(finder.lyrics_of(&song)), Lyrics::None, "{song:?}");
    }
    assert_eq!(web.now_ms(), 0);
}

#[test]
fn letters_misread_as_windows_1252_are_read_as_a_phone_does() {
    // The five bytes it has no letter for are read as Latin-1's, which the JVM that wrote sheets.tsv.gz can't.
    assert_eq!(tidy::mended("â€œWordsâ€\u{9d}"), "“Words”");
    assert_eq!(["Ã\u{81}", "Ã\u{8d}", "Ã\u{8f}", "Ã\u{90}"].map(tidy::mended), ["Á", "Í", "Ï", "Ð"]);
    // Latin-1's own from 0x80 to 0x9F, and neither: a real "â" next to a letter neither has.
    assert_eq!(["Ã\u{89}", "Ã© €\u{89}", "Ã© 歌"].map(tidy::mended), ["É", "Ã© €\u{89}", "Ã© 歌"]);
}

#[test]
fn a_guide_without_dictionaries_reads_only_kana() {
    assert_eq!(NoGuide.japanese("さくら 桜"), "sakura 桜");
    assert_eq!(NoGuide.chinese("我听见"), "我听见");
}

/// The same words have the same characters, so LRCLIB's times fit NetEase's words without a dictionary.
#[test]
fn chinese_words_are_timed_without_a_dictionary() {
    let words = ["我听见雨滴落在青青草地", "我听见远方下课钟声响起", "可是我没有听见你的声音", "认真呼唤我姓名"];
    let timed = |lines: [&str; 4]| {
        let sheet: Vec<String> = lines.iter().enumerate().map(|(at, line)| format!("[00:{}0.00]{line}", at + 1)).collect();
        let copies = json!([{"trackName": "Song", "artistName": "Band", "duration": 200, "syncedLyrics": sheet.join("\n")}]);
        let web = Replay::answering(0, move |request| match is_lrclib(request) {
            true => answer(200, &copies.to_string(), &[]),
            false => answer(404, "", &[]),
        });
        let plain = Found { words: words.join("\n"), ..Found::from("netease") };
        let Lyrics::Found(found) = web.run(finder(&web).retimed(&song(), Lyrics::Found(plain))) else { panic!("no words") };
        found.lines.iter().map(|line| (line.ms, line.text.clone())).collect::<Vec<(i64, String)>>()
    };
    let expected: Vec<(i64, String)> = (1..).map(|at| at * 10_000).zip(words.map(str::to_string)).collect();
    assert_eq!(timed(words), expected);
    // Another song's say nothing of these.
    assert_eq!(timed(["天空灰得像哭过", "离开你以后并没有更自由", "酸酸的空气", "嗅出我们的距离"]), []);
}

#[test]
fn a_look_says_whose_words_they_are() {
    let words = |source: &str, length_ms: Option<u64>| Found { length_ms, ..Found::from(source) };
    assert!(words("lrclib, the original's", None).is_of_the_original());
    assert!(!words("lrclib", None).is_of_the_original() && !Found::default().is_of_the_original());
    for (timed, playing, is) in [
        (Some(200_000), Some(203_000), true),
        (Some(203_000), Some(200_000), true),
        (Some(200_000), Some(203_001), false),
        (None, Some(1), true),
        (Some(1), None, true),
    ] {
        assert_eq!(words("lrclib", timed).is_timed_for(playing), is, "{timed:?} {playing:?}");
    }
    assert!(Line::new(5, "Sung").is_timed() && !Line::new(Line::UNMATCHED, "Sung").is_timed());
    // Sung past the recording's end, they're another's, however long theirs is.
    for (lines, playing, is) in [
        (vec![Line::new(203_000, "Sung")], Some(200_000), true),
        (vec![Line::new(203_001, "Sung")], Some(200_000), false),
        (vec![Line::new(203_001, "Sung")], None, true),
        (vec![Line::new(1_000, "Sung"), Line::new(203_001, " "), Line::new(Line::UNMATCHED, "Sung")], Some(200_000), true),
        (vec![Line::new(203_001, "Sung"), Line::new(204_000, "")], Some(200_000), false),
        (vec![Line::new(i64::MAX, "Sung")], Some(u64::MAX), true),
        (vec![], Some(0), true),
    ] {
        let timed = Found { lines: lines.clone(), ..Found::default() };
        assert_eq!(timed.is_timed_for(playing), is, "{lines:?} {playing:?}");
        assert_eq!(Found { length_ms: playing, ..timed }.is_timed_for(playing), is, "{lines:?} {playing:?}");
    }
}

#[test]
fn words_sung_past_the_recordings_end_give_way_to_ones_that_fit() {
    let on_lrclib =
        json!([{"trackName": "Song", "artistName": "Band", "syncedLyrics": "[00:30.00]First of the whole\n[04:00.00]Last of the whole"}]);
    let on_netease = json!({"id": 1, "name": "Song", "duration": 200_000, "artists": [{"name": "Band"}], "album": {"name": "Album"}});
    let web = web_with([
        ("lrclib", on_lrclib),
        ("music.163.com/api/search", json!({"result": {"songs": [on_netease]}})),
        ("music.163.com/api/song/lyric id=1&", json!({"lrc": {"lyric": "[00:30.00]First of this one\n[03:00.00]Last of this one"}})),
    ]);
    let first = |length_ms: Option<u64>| {
        let looked = web.run(finder(&web).lyrics_of(&Song { length_ms, ..song() }));
        words(&looked).map(|words| words.lines().next().unwrap_or_default().to_string())
    };
    assert_eq!(first(Some(200_000)).as_deref(), Some("First of this one"));
    assert_eq!(first(Some(260_000)).as_deref(), Some("First of the whole"));
    assert_eq!(first(None).as_deref(), Some("First of the whole"));
}

#[test]
fn words_under_the_songs_own_name_are_bettered_as_any_others() {
    let timed = |ms: u64| {
        let (minutes, seconds) = (ms / 60_000, ms / 1_000 % 60);
        format!("[00:30.00]夜の川を渡る\n[{minutes:02}:{seconds:02}.00]灯りがひとつ")
    };
    // What LRCLIB has under the name the song has at home, how long its recording is, and whether NetEase's copy is better.
    for (seconds, plain, synced, gives_way) in [
        (200, "", timed(180_000), false),
        (260, "", timed(240_000), true),
        (200, "夜の川を渡る\n灯りがひとつ", String::new(), true),
        (200, "", "[00:30.00]kimi no koe ga kikoeru\n[03:00.00]boku wa zutto matte iru yo".to_string(), true),
    ] {
        for has_netease in [true, false] {
            let at_home = json!([{"trackName": "初恋", "artistName": "三田 寛子", "duration": seconds, "plainLyrics": plain, "syncedLyrics": synced}]);
            let on_netease =
                json!({"id": 1, "name": "Hatsukoi", "duration": 200_000, "artists": [{"name": "Hiroko Mita"}], "album": {"name": "Album"}});
            let songs = if has_netease { json!([on_netease]) } else { json!([]) };
            let web = web_with([
                ("itunes.apple.com/search", json!({"results": [{"trackId": 42, "trackName": "Hatsukoi", "artistName": "三田 寛子"}]})),
                ("itunes.apple.com/lookup", json!({"results": [{"trackName": "初恋", "artistName": "三田 寛子"}]})),
                ("lrclib track_name=%E5%88%9D%E6%81%8B", at_home),
                ("music.163.com/api/search", json!({"result": {"songs": songs}})),
                ("music.163.com/api/song/lyric id=1&", json!({"lrc": {"lyric": timed(181_000)}})),
            ]);
            let looked = web.run(finder(&web).lyrics_of(&Song { length_ms: Some(200_000), ..Song::new("Hatsukoi", "Hiroko Mita") }));
            let source = if has_netease && gives_way { "netease" } else { "lrclib" };
            assert_eq!(
                found(&looked).map(|found| found.source.clone()),
                Some(Some(source.to_string())),
                "{seconds} {plain} {synced} {has_netease}"
            );
        }
    }
}

#[test]
fn untimed_words_give_way_to_ones_timed_under_the_songs_own_name() {
    let words = "夜の川を渡る\n灯りがひとつ";
    let as_played = json!([{"trackName": "Hatsukoi", "artistName": "Hiroko Mita", "duration": 200, "plainLyrics": words}]);
    let latin = "[00:30.00]kimi no koe ga kikoeru\n[03:00.00]boku wa zutto matte iru yo";
    let at_home = json!([{"trackName": "初恋", "artistName": "三田 寛子", "duration": 200, "syncedLyrics": latin}]);
    let on_netease =
        json!({"id": 1, "name": "Hatsukoi", "duration": 200_000, "artists": [{"name": "Hiroko Mita"}], "album": {"name": "Album"}});
    let web = web_with([
        ("itunes.apple.com/search", json!({"results": [{"trackId": 42, "trackName": "Hatsukoi", "artistName": "三田 寛子"}]})),
        ("itunes.apple.com/lookup", json!({"results": [{"trackName": "初恋", "artistName": "三田 寛子"}]})),
        ("lrclib track_name=Hatsukoi", as_played),
        ("lrclib track_name=%E5%88%9D%E6%81%8B", at_home),
        ("music.163.com/api/search", json!({"result": {"songs": [on_netease]}})),
        ("music.163.com/api/song/lyric id=1&", json!({"lrc": {"lyric": "[00:30.00]夜の川を渡る\n[03:01.00]灯りがひとつ"}})),
    ]);
    let looked = web.run(finder(&web).lyrics_of(&Song { length_ms: Some(200_000), ..Song::new("Hatsukoi", "Hiroko Mita") }));
    assert_eq!(
        found(&looked).map(|found| (found.source.as_deref(), found.words.as_str())),
        Some((Some("lrclib"), "kimi no koe ga kikoeru\nboku wa zutto matte iru yo"))
    );
}

#[test]
fn a_note_on_how_its_sung_is_no_words() {
    for (plain, timed) in [("(x2)", ""), ("♪", ""), ("♪♪\n♫ Music ♫", ""), ("", "[00:01.00]♪\n[00:09.00]♫"), ("", "[00:01.00](x2)")]
    {
        let web = Replay::answering(0, move |request| nowhere_else(request, || copy(plain, timed)));
        assert_eq!(web.run(finder(&web).lyrics_of(&song())), Lyrics::None, "{plain} {timed}");
    }
    let web = Replay::answering(0, |request| nowhere_else(request, || copy("La la (x2)", "")));
    assert!(words(&web.run(finder(&web).lyrics_of(&song()))).is_some());
    // Nor does it hide the words timed beside it, or another copy's.
    let copy = |plain: &str, timed: &str| json!({"trackName": "Song", "artistName": "Band", "duration": 200, "plainLyrics": plain, "syncedLyrics": timed});
    for copies in
        [json!([copy("(x2)", TIMED)]), json!([copy("", "[00:01.00](x2)"), copy("", TIMED)]), json!([copy("(x2)", ""), copy("", TIMED)])]
    {
        let web = web_with([("lrclib", copies.clone())]);
        let looked = web.run(finder(&web).lyrics_of(&song()));
        assert_eq!(
            found(&looked).map(|found| (found.words.as_str(), found.lines.len())),
            Some(("First line of it\nSecond line of it", 2)),
            "{copies}"
        );
    }
}

/// A master whose song and singer only the stores tell apart: its words in full are found, and those of its other name are slow.
#[test]
fn a_masters_words_are_shown_when_the_time_runs_out_for_its_other_names() {
    let track = |name: &str, by: &str| json!({"results": [{"trackName": name, "artistName": by, "trackId": 71, "artistId": 5, "trackTimeMillis": 210_000}]});
    let (title, artist) = ("Copper Carousel (2021 Master)", "銅色の回転木馬 (2021 Master)");
    let (in_us, in_japan) = (track(title, "Lake Choir"), track(artist, "湖の合唱団"));
    let words_of = json!([{"trackName": title, "artistName": "Lake Choir", "duration": 210, "plainLyrics": "A silver pine"}]);
    let web = Replay::answering(0, move |request| match &request.url {
        url if url.contains("country=us") && url.contains("term=Copper") => answer(200, &in_us.to_string(), &[]),
        url if url.contains("/lookup") && url.contains("country=jp") => answer(200, &in_japan.to_string(), &[]),
        url if url.contains("lrclib") && url.contains("Master") && url.contains("artist_name=Lake") => {
            answer(200, &words_of.to_string(), &[])
        }
        _ => nowhere_else(request, || answer(200, "[]", &[])),
    });
    let is_late = |request: &Request| request.url.contains("track_name=Copper%20Carousel&") && request.url.contains("artist_name=Lake");
    let late = Finder::new(Arc::new(Late(web.clone(), is_late)), Arc::new(NoGuide), "test");
    let started = web.now_ms();
    let looked = web.run(late.waiting(Waits { total_ms: 900, ..Waits::default() }).lyrics_of(&Song::new(title, artist)));
    assert_eq!((words(&looked), web.now_ms() - started), (Some("A silver pine"), 900));
}

#[test]
fn no_more_copies_are_read_than_a_song_could_have() {
    let sung = |others: usize| {
        let copy = |title: &str| json!({"trackName": title, "artistName": "Band", "duration": 200, "plainLyrics": "First line of it"});
        let mut copies = vec![copy("Another"); others];
        copies.push(copy("Song"));
        let web = web_with([("lrclib", json!(copies))]);
        web.run(finder(&web).lyrics_of(&song()))
    };
    assert_eq!((words(&sung(49)), sung(50)), (Some("First line of it"), Lyrics::None));
}

#[test]
fn a_matcher_finds_the_video_whose_own_words_are_shown() {
    let column = |text: &str| json!({"musicResponsiveListItemFlexColumnRenderer": {"text": {"runs": [{"text": text}]}}});
    let row = json!({"musicResponsiveListItemRenderer": {
        "flexColumns": [column("Song"), column("Band • Album • 3:20")], "playlistItemData": {"videoId": "songvideo00"},
    }});
    let web = Replay::answering(0, move |request| {
        if request.url.starts_with("https://music.youtube.com/youtubei/v1/search") {
            return answer(200, &json!({"rows": [row]}).to_string(), &[]);
        }
        let video = video_with(&[("Its own line", "1000"), ("And its second", "9000")], request);
        video.unwrap_or_else(|| nowhere_else(request, || answer(200, "[]", &[])))
    });
    let matcher = Arc::new(Matcher::new(web.clone(), Arc::new(NoGuide), Arc::new(NoDirectory), "US"));
    let looked = web.run(Finder::new(web.clone(), matcher.clone(), "test").lyrics_of(&song()));
    assert_eq!(
        found(&looked).map(|found| (found.words.as_str(), found.source.as_deref())),
        Some(("Its own line\nAnd its second", Some("youtube_music")))
    );
    assert_eq!(web.run(lyrics_guide(&matcher).youtube_song(&Song::new("Another", "Someone"))), None);
}

fn lyrics_guide(matcher: &Matcher) -> &dyn Guide {
    matcher
}

#[test]
fn words_in_capitals_take_names_from_whichever_copy_comes_first() {
    let web = Replay::answering(0, |request| {
        let video = video_with(&[("I SAW BERLIN AGAIN", "1000"), ("AND IT RAINED", "9000")], request);
        video.unwrap_or_else(|| nowhere_else(request, || copy("I saw Berlin again\nand it rained", "")))
    });
    let song = Song { url: Some("https://music.youtube.com/watch?v=songvideo00".to_string()), ..song() };
    let is_video = |request: &Request| request.url.starts_with("https://music.youtube.com/");
    for late in [is_video, is_lrclib, |_: &Request| false] {
        let slow = Finder::new(Arc::new(Late(web.clone(), late)), Arc::new(NoGuide), "test");
        assert_eq!(words(&web.run(slow.first_look(&song)).lyrics), Some("I saw Berlin again\nAnd it rained"));
    }
}

#[test]
fn a_known_videos_times_past_the_songs_end_give_way_to_ones_that_fit() {
    let source = |last: &'static str| {
        let web = Replay::answering(0, move |request| {
            let video = video_with(&[("First line of it", "1000"), ("Second line of it", last)], request);
            video.unwrap_or_else(|| nowhere_else(request, || copy("", TIMED)))
        });
        let song = Song { url: Some("https://music.youtube.com/watch?v=songvideo00".to_string()), ..song() };
        found(&web.run(finder(&web).lyrics_of(&song))).and_then(|found| found.source.clone())
    };
    assert_eq!(source("199000").as_deref(), Some("youtube_music"));
    assert_eq!(source("240000").as_deref(), Some("lrclib"));
}

#[test]
fn words_are_kept_with_the_day_they_were_found() {
    let web = Replay::answering(3 * DAY_MS + 5, |request| nowhere_else(request, || copy("", TIMED)));
    let paper = Arc::new(Paper::default());
    web.run(finder(&web).remembering(paper.clone()).lyrics_of(&song()));
    let kept: Value = serde_json::from_str(&paper.take().unwrap_or_default()).unwrap_or_default();
    assert_eq!((&kept[0][2], &kept[0][3]), (&json!(1), &json!(3)), "{kept}");
}

#[test]
fn words_timed_better_are_still_marked_instrumental() {
    let web = Replay::answering(0, |request| nowhere_else(request, || copy("", TIMED)));
    let marked = Found { words: "First line of it\nSecond line of it".to_string(), marked_instrumental: true, ..Found::from(NETEASE) };
    let timed = web.run(finder(&web).retimed(&song(), Lyrics::Found(marked.clone())));
    let expected = Found {
        lines: timed::parse(TIMED),
        length_ms: Some(200_000),
        times_borrowed: true,
        source: Some("netease, timed by lrclib".to_string()),
        ..marked
    };
    assert_eq!(timed, Lyrics::Found(expected));
}

#[test]
fn words_take_no_times_from_a_copy_of_another_length() {
    // The copy LRCLIB has is of a recording of 200 seconds.
    let web = Replay::answering(0, |request| nowhere_else(request, || copy("", TIMED)));
    let plain = |length_ms| Found { words: "First line of it\nSecond line of it".to_string(), length_ms, ..Found::from(NETEASE) };
    for (length_ms, heard_length_ms, of_words, is_timed) in [
        (Some(203_000), None, None, true),
        (Some(204_000), None, None, false),
        (None, Some(260_000), None, false),
        (None, None, Some(197_000), true),
        (None, None, Some(196_000), false),
        (Some(200_000), None, Some(260_000), false),
        (None, None, None, true),
    ] {
        let song = Song { length_ms, heard_length_ms, ..song() };
        let Lyrics::Found(found) = web.run(finder(&web).retimed(&song, Lyrics::Found(plain(of_words)))) else { panic!("no words") };
        assert_eq!(!found.lines.is_empty(), is_timed, "{length_ms:?} {heard_length_ms:?} {of_words:?}");
        // They're then of a recording as long as the copy's.
        assert_eq!(found.length_ms, if is_timed { Some(200_000) } else { of_words });
    }
}

#[test]
fn a_line_in_the_title_is_only_looked_for_when_nothing_else_is_there() {
    let picked = |line: &str, has_earlier: bool, others: u16| {
        let copy = json!([{"trackName": "Kite", "artistName": "Lake Choir", "duration": 200, "plainLyrics": line}]).to_string();
        let web = Replay::answering(0, move |request| {
            if request.url.contains("track_name=Kite&artist_name=Lake%20Choir") {
                answer(200, &copy, &[])
            } else {
                nowhere_else(request, || answer(others, "[]", &[])).and_then(|said| answer(others, &said.body, &[]))
            }
        });
        let song = Song { length_ms: Some(200_000), ..Song::new(line, "Kite - Lake Choir") };
        let (look, tie, mut before) = (Look::default(), ArtistTie::of(&song), Best::from(Lyrics::Unavailable));
        web.run(finder(&web).pick(&song, has_earlier, &look, &tie, &mut before)).lyrics
    };
    let line = "Fly over the water";
    assert_eq!(words(&picked(line, false, 200)), Some(line));
    // Not with words kept from before, for an instrumental, or when the others wouldn't answer.
    assert_eq!(picked(line, true, 200), Lyrics::None);
    assert_eq!(picked("Fly over the water (Instrumental)", false, 200), Lyrics::None);
    assert_eq!(picked(line, false, 503), Lyrics::Unavailable);
}

#[test]
fn under_the_lead_artist_a_copy_is_chosen_by_the_name_looked_up() {
    let song = Song { length_ms: Some(200_000), ..Song::new("Kite", "Lake Choir, Second, Third") };
    let copy = |title: &str, words: &str| json!({"trackName": title, "artistName": "Lake Choir", "duration": 200, "plainLyrics": words});
    let copies = json!([copy("Kite (feat. Second)", "As a guest sings it"), copy("Kite", "As it's sung")]);
    // None under the full credit.
    let web = web_with([("artist_name=Lake%20Choir%2C", json!([])), ("artist_name=Lake%20Choir", copies)]);
    let sung = |whole: &str| {
        let asked = Song { title: whole.to_string(), ..song.clone() };
        web.run(finder(&web).words_on_lrclib(&song, &asked, &Marks::default(), &Look::default()))
    };
    // A guest names no other take, so the song's bare name is still the one checked.
    assert_eq!(words(&sung("Kite (feat. Second)")), Some("As it's sung"));
    assert_eq!(words(&sung("Kite")), Some("As it's sung"));
    assert_eq!(sung("Kite (Live)"), Lyrics::None);
}

#[test]
fn well_timed_words_give_way_only_far_from_what_two_copies_agree_on() {
    const LINES: [&str; 3] = ["The light is low beside the water", "I count the boats beyond the harbor", "And nothing here is ever lost"];
    let timed =
        |late: i64| -> Vec<Line> { LINES.iter().zip([10_000, 20_000, 30_000]).map(|(text, ms)| Line::new(ms + late, text)).collect() };
    let sheet = |late: i64| {
        let lines = timed(late).into_iter().map(|line| format!("[00:{:02}.{:02}]{}", line.ms / 1_000, line.ms % 1_000 / 10, line.text));
        lines.collect::<Vec<String>>().join("\n")
    };
    let song = Song::new("Kite (Live)", "Lake Choir");
    let starts = |late: i64, song: &Song, copies_seconds: f64| {
        let copy =
            |late: i64| json!({"trackName": "Kite", "artistName": "Lake Choir", "duration": copies_seconds, "syncedLyrics": sheet(late)});
        let in_store = json!({"trackId": 7, "trackName": "Kite (Live)", "artistName": "Lake Choir", "trackTimeMillis": 200_000});
        let web = web_with([
            ("lrclib track_name=Kite& artist_name=Lake%20Choir", json!([copy(late), copy(late + 1_000)])),
            ("itunes.apple.com/search", json!({"results": [in_store]})),
        ]);
        let found = Found { words: LINES.join("\n"), lines: timed(0), ..Found::from(LRCLIB) };
        let better = web.run(finder(&web).timed_better(song, found));
        better.lines.first().map(|line| line.ms)
    };
    let long = |length_ms: u64| Song { length_ms: Some(length_ms), ..song.clone() };
    assert_eq!(starts(5_000, &long(200_000), 200.0), Some(10_000));
    assert_eq!(starts(5_010, &long(200_000), 200.0), Some(15_010));
    // Copies of a take as long, by the song's own length, or what's heard of it, or else a store's.
    for (song, at) in [(long(260_000), 260.0), (Song { heard_length_ms: Some(260_000), ..song.clone() }, 260.0), (song.clone(), 200.0)] {
        for (seconds, start) in [(at - 15.001, 10_000), (at - 15.0, 15_010), (at + 15.0, 15_010), (at + 15.001, 10_000)] {
            assert_eq!(starts(5_010, &song, seconds), Some(start), "{seconds} {song:?}");
        }
    }
}

/// A longer take can have two copies that agree, with a last line sung after this one's end, where nothing would be followed.
#[test]
fn words_take_no_times_past_the_end_of_the_song() {
    let sheet = |ends: &str| format!("[00:10.00]The light is low\n[01:42.00]I count the boats\n[{ends}]Nothing is ever lost");
    let starts = |ends: [&str; 2], length_ms: Option<u64>, of_words: Option<u64>| {
        let copy = |ends| json!({"trackName": "Kite", "artistName": "Lake Choir", "duration": 214, "syncedLyrics": sheet(ends)});
        let web = web_with([("lrclib track_name=Kite& artist_name=Lake%20Choir", json!(ends.map(copy)))]);
        let own = ["The light is low", "I count the boats", "Nothing is ever lost"].into_iter().zip([10_000, 90_000, 190_000]);
        let lines: Vec<Line> = own.map(|(text, ms)| Line::new(ms, text)).collect();
        let words = lines.iter().map(|line| line.text.as_str()).collect::<Vec<&str>>().join("\n");
        let song = Song { length_ms, ..Song::new("Kite (Live)", "Lake Choir") };
        let found = Found { words, lines, length_ms: of_words, ..Found::from(LRCLIB) };
        web.run(finder(&web).timed_better(&song, found)).lines.last().map(|line| line.ms)
    };
    assert_eq!(starts(["03:25.00", "03:26.00"], Some(200_000), None), Some(190_000));
    assert_eq!(starts(["03:22.00", "03:23.00"], Some(200_000), None), Some(202_000));
    assert_eq!(starts(["03:25.00", "03:26.00"], None, Some(200_000)), Some(190_000));
    assert_eq!(starts(["03:25.00", "03:26.00"], None, None), Some(205_000));
}

#[test]
fn words_timed_word_by_word_show_when_nothing_else_has_any() {
    // With no length to go by, NetEase's first is taken; then one as long as the store says the song is, which has no words.
    let song = Song::new("Song", "Band");
    let recording = json!({"trackId": 7, "trackName": "Song", "artistName": "Band", "trackTimeMillis": 200_000});
    let kept =
        |id: i64, ms: i64| json!({"id": id, "name": "Song", "duration": ms, "artists": [{"name": "Band"}], "album": {"name": "Album"}});
    let by_word = "[1000,2000](1000,1000,0)First (2000,1000,0)line\n[9000,2000](9000,1000,0)Second (10000,1000,0)line";
    let web = web_with([
        ("itunes.apple.com/search term=Song%20Band", json!({"results": [recording]})),
        ("music.163.com/api/search", json!({"result": {"songs": [kept(1, 260_000), kept(2, 200_000)]}})),
        ("music.163.com/api/song/lyric id=1&", json!({"yrc": {"lyric": by_word}})),
        ("music.163.com/api/song/lyric id=2&", json!({"lrc": {"lyric": ""}})),
    ]);
    let looked = web.run(finder(&web).lyrics_of(&song));
    assert_eq!(found(&looked).map(|found| (found.words.as_str(), found.timing())), Some(("First line\nSecond line", Timing::WordByWord)));
}
