//! What the scenes don't have: names that are nearly right, each with one thing wrong.

use super::*;
use crate::lyrics::Guide;
use crate::lyrics::tests::{finder, web_with};
use crate::web_access::Waiting;
use serde_json::json;
use std::sync::{Arc, Mutex, PoisonError};

/// A song in the store.
fn in_store(id: i64, title: &str, artist: &str) -> Value {
    json!({
        "wrapperType": "track", "kind": "song", "trackId": id, "trackName": title, "artistId": id, "artistName": artist,
        "trackTimeMillis": 200_000, "collectionName": "Film (Original Motion Picture Soundtrack)",
    })
}

fn results(found: &[Value]) -> Value {
    json!({"results": found})
}

fn copy(title: &str, artist: &str, seconds: u64, words: &str) -> Value {
    json!({"trackName": title, "artistName": artist, "duration": seconds, "plainLyrics": words, "syncedLyrics": format!("[00:01.00]{words}")})
}

/// A page of Apple Music's crediting someone.
fn written_by(name: &str, role: &str) -> Value {
    format!(r#"{{"credits":[{{"name":"{name}","roleNames":["{role}"]}}]}}"#).into()
}

#[test]
fn a_channel_or_no_one_isnt_a_singer() {
    assert!(names_a_singer("Lake Choir"));
    for name in ["Topic", "TOPIC", "Various Artists", "!!!", " "] {
        assert!(!names_a_singer(name), "{name}");
    }
}

#[test]
fn another_song_keeps_only_the_recordings_length() {
    let song = Song {
        url: Some("https://open.spotify.com/track/x".to_string()),
        recording_id: Some("x".to_string()),
        length_ms: Some(200_000),
        ..Song::new("Kite", "Lake Choir")
    };
    assert_eq!(renamed(&song, "Boat", "Someone"), Song { length_ms: Some(200_000), ..Song::new("Boat", "Someone") });
}

#[test]
fn a_label_says_which_language_its_words_are_in() {
    assert!(says_language_lyrics(" Song With Telugu Lyrics"));
    assert!(says_language_lyrics(" song with telugu lyrics"));
    for tail in [" Song With Telugu Lyric", " Song With Two Tongues Lyrics", " Song Telugu Lyrics", " Full Song", ""] {
        assert!(!says_language_lyrics(tail), "{tail}");
    }
}

#[test]
fn a_soundtracks_song_may_be_named_with_less() {
    let is_prefix = |track: &str, song: &str| is_soundtrack_prefix(track, song);
    // Two words, or six letters, are enough of a name.
    assert!(is_prefix("Oh My", "Oh My Heart"));
    assert!(is_prefix("Dreams", "Dreams Of Home"));
    assert!(!is_prefix("Dream", "Dream Of Home"));
    assert!(is_prefix("One Two Three", "One Two Three Four"));
    assert!(!is_prefix("Dreams", "Dreamscape"));
    assert!(!is_prefix("Dreams", "Boat Of Dreams"));
    // What's left out can't name another version.
    for left_out in ["Reprise", "(Live)", "- Live", "Part 2", "Pt. 2", "Of Home Version"] {
        assert!(!is_prefix("Dreams", &format!("Dreams {left_out}")), "{left_out}");
    }
}

#[test]
fn a_cover_is_of_the_song_its_writers_wrote() {
    let covered = |title: &str, times: usize, theirs: Option<Value>, own: Option<Value>| {
        let sung = [vec![in_store(1, "Kite", "First Singer"); 5], vec![in_store(2, "Kite", "Another"); times]].concat();
        let own_song = in_store(9, title, "Lake Choir");
        let answers = [("search term=Kite&", Some(results(&sung))), ("search Lake%20Choir", Some(results(&[own_song])))];
        let pages = [("music.apple.com/us/song/1", theirs), ("music.apple.com/us/song/9", own)];
        let web = web_with(answers.into_iter().chain(pages).filter_map(|(words, said)| Some((words, said?))));
        let cover = Song::new(title, "Lake Choir");
        web.run(finder(&web).covered_artist(&cover, &Look::default(), &ArtistTie::of(&cover)))
    };
    let by = |name: &str| Some(written_by(name, "Songwriter"));
    let first = Some("First Singer".to_string());
    // Far ahead of any other, whoever wrote it.
    assert_eq!(covered("Kite (Cover)", 1, None, None), first);
    assert_eq!(covered("Kite (Cover)", 2, by("Someone"), by("SOMEONE")), first);
    assert_eq!(covered("Kite", 1, by("Someone"), by("Someone")), first);
    // Only one of the two, and written by others, or no one says by whom.
    for title in ["Kite (Cover)", "Kite"] {
        let times = if title == "Kite" { 1 } else { 2 };
        assert_eq!(covered(title, times, by("Someone"), by("Someone Else")), None);
        assert_eq!(covered(title, times, None, None), None);
        assert_eq!(covered(title, times, by("Someone"), None), None);
        assert_eq!(covered(title, times, Some(written_by("Someone", "Producer")), Some(written_by("Someone", "Producer"))), None);
    }
    // Neither.
    assert_eq!(covered("Kite", 2, by("Someone"), by("Someone")), None);
}

#[test]
fn an_artists_place_names_a_singer_only_with_the_songs_own_title() {
    let looked = |title: &str, artist: &str| {
        let sung = |title: &str, by: &str| json!([copy(title, by, 200, "Sung by the water")]);
        let web = web_with([
            ("lrclib track_name=Kite& artist_name=Lake%20Choir", sung("Kite", "Lake Choir")),
            ("lrclib track_name=Boat& artist_name=Lake%20Choir", sung("Boat", "Lake Choir")),
            ("lrclib track_name=Kite& artist_name=Various%20Artists", sung("Kite", "Various Artists")),
        ]);
        web.run(finder(&web).embedded_credit(&Song::new(title, artist), &Look::default())).map(|found| found.words)
    };
    assert_eq!(looked("Kite", "Kite - Lake Choir").as_deref(), Some("Sung by the water"));
    assert_eq!(looked("Boat", "Kite - Lake Choir"), None);
    assert_eq!(looked("Kite", "Kite - Various Artists"), None);
}

/// A guide who knows no song, and who it was asked about.
#[derive(Default)]
struct Asked(Mutex<Vec<String>>);

impl Guide for Asked {
    fn youtube_song<'a>(&'a self, song: &'a Song) -> Waiting<'a, Option<String>> {
        self.0.lock().unwrap_or_else(PoisonError::into_inner).push(format!("{} by {}", song.title, song.artist));
        Box::pin(std::future::ready(None))
    }
}

#[test]
fn a_labels_song_is_asked_for_under_each_name_once() {
    let web = web_with([]);
    let asked = |title: &str, artist: &str| {
        let guide = Arc::new(Asked::default());
        web.run(Finder::new(web.clone(), guide.clone(), "test").label_song(&Song::new(title, artist)));
        std::mem::take(&mut *guide.0.lock().unwrap_or_else(PoisonError::into_inner))
    };
    let title = "Film: Kite Full Song | LAKE-CHOIR | *** | Singer (feat. Other) | Film";
    assert_eq!(asked(title, "Lake Choir"), ["Kite by Lake Choir", "Kite by Singer (feat. Other)", "Kite by Film"]);
    assert_eq!(asked(title, "***"), ["Kite by LAKE-CHOIR", "Kite by Singer (feat. Other)", "Kite by Film"]);
}

#[test]
fn a_line_in_the_title_confirms_the_song_by_the_artist() {
    let looked = |title: &str, artist: &str, length_ms: Option<u64>| {
        let line = title.to_string();
        let copies = move |song: &str, by: &str| json!([copy(song, by, 260, &line), copy(song, by, 200, &line)]);
        let web = web_with([
            ("lrclib track_name=Kite& artist_name=Lake%20Choir", copies("Kite", "Lake Choir")),
            ("lrclib track_name=I%20Fly%20My%20Kite& artist_name=Lake%20Choir", copies("I Fly My Kite", "Lake Choir")),
            ("lrclib track_name=Kite& artist_name=The%20Old%20Lake%20Choir", copies("Kite", "The Old Lake Choir")),
            ("lrclib track_name=Kite& artist_name=Various%20Artists", copies("Kite", "Various Artists")),
        ]);
        let song = Song { length_ms, ..Song::new(title, artist) };
        web.run(finder(&web).lyric_in_title(&song)).and_then(|found| found.length_ms)
    };
    // The copy as long as the one playing.
    assert_eq!(looked("Fly over the water", "Kite - Lake Choir", Some(200_000)), Some(200_000));
    assert_eq!(looked("Fly over the water", "Kite - Lake Choir", Some(230_000)), None);
    // Three words or more, and ten letters.
    assert_eq!(looked("Everlasting waters", "Kite - Lake Choir", Some(200_000)), None);
    assert_eq!(looked("Oh oh oh", "Kite - Lake Choir", Some(200_000)), None);
    assert_eq!(looked("I Fly My Kite", "I Fly My Kite - Lake Choir", Some(200_000)), None);
    assert_eq!(looked("The Old Lake Choir", "Kite - The Old Lake Choir", Some(200_000)), None);
    assert_eq!(looked("Fly over the water", "Kite - Various Artists", Some(200_000)), None);
}

#[test]
fn a_soundtracks_song_is_read_only_from_a_labels_own_title() {
    let looked = |title: &str, artist: &str| {
        let web = web_with([("search Kite", results(&[in_store(3, "Kite", "Lake Choir")]))]);
        let track = web.run(finder(&web).soundtrack(&Song::new(title, artist), &Look::default()));
        (track.map(|track| track.map(|track| track.songs)), web.asked().len())
    };
    let song = Song { length_ms: Some(200_000), ..Song::new("Kite", "Lake Choir") };
    assert_eq!(looked("Kite Song With Telugu Lyrics | Film | One, Two | Label", "Label"), (Ok(Some(vec![song])), 1));
    // Another channel's, one that credits no actors, and one that doesn't say its words' language.
    assert_eq!(looked("Kite Song With Telugu Lyrics | Film | One, Two | Label", "Lake Choir"), (Ok(None), 0));
    assert_eq!(looked("Kite Song With Telugu Lyrics | Film | One | Label", "Label"), (Ok(None), 0));
    assert_eq!(looked("Kite Full Song | Film | One, Two | Label", "Label"), (Ok(None), 0));
}

#[test]
fn a_soundtracks_words_are_for_a_recording_as_long_as_its_own() {
    let looked = |seconds: u64, length_ms: Option<u64>| {
        let timed = "[00:01.00]First\n[03:20.00]<03:20.00>Very <03:24.00>last";
        let words = json!([{"trackName": "Kite", "artistName": "Lake Choir", "duration": seconds, "syncedLyrics": timed}]);
        let web = web_with([
            ("itunes search Kite", results(&[in_store(3, "Kite", "Lake Choir")])),
            ("lrclib track_name=Kite& artist_name=Lake%20Choir", words),
        ]);
        let song = Song { length_ms, ..Song::new("Kite Song With Telugu Lyrics | Film | One, Two | Label", "Label") };
        web.run(finder(&web).verified_credit(&song, &Look::default())).is_some()
    };
    // The soundtrack's lasts 200 s, and the words are sung until the 204th.
    assert!(looked(203, None));
    assert!(!looked(204, None));
    // Of the one playing, they're not sung past its end.
    assert!(looked(203, Some(201_000)));
    assert!(!looked(203, Some(200_000)));
}

#[test]
fn a_master_is_known_by_its_title_in_two_stores() {
    const US: &str = "Kite (1984 Master)";
    const JAPAN: &str = "たこ (1984 Master)";
    let looked = |title: &str, artist: &str, us: Value, in_japan: Value| {
        let web = web_with([("search country=us", us), ("lookup country=jp id=3", in_japan)]);
        let track = web.run(finder(&web).translated_master(&Song::new(title, artist), &Look::default()));
        let names = track.map(|track| track.map(|track| track.songs.into_iter().map(|song| (song.title, song.artist)).collect::<Vec<_>>()));
        (names, web.asked().len())
    };
    let us = || results(&[in_store(3, US, "Lake Choir")]);
    let japan = |id: i64, title: &str| results(&[in_store(id, title, "湖")]);
    let named = |title: &str, artist: &str| (title.to_string(), artist.to_string());
    let all = vec![named(US, "Lake Choir"), named("Kite", "Lake Choir"), named("たこ", "Lake Choir"), named("たこ", "湖")];
    assert_eq!(looked(US, JAPAN, us(), japan(3, JAPAN)), (Ok(Some(all)), 2));
    // Another recording there, or this one under another title: then Japan's own search is asked too.
    assert_eq!(looked(US, JAPAN, us(), japan(4, JAPAN)), (Ok(None), 3));
    assert_eq!(looked(US, JAPAN, us(), japan(3, "ふね (1984 Master)")), (Ok(None), 3));
    // Neither place names another master, or one with no other script.
    assert_eq!(looked(US, "たこ", us(), japan(3, "たこ")), (Ok(None), 0));
    assert_eq!(looked(US, "Tako (1984 Master)", us(), japan(3, "Tako (1984 Master)")), (Ok(None), 0));
    assert_eq!(looked("たこ (1984 Master)", JAPAN, us(), japan(3, JAPAN)), (Ok(None), 0));
}

#[test]
fn an_error_page_says_nothing_and_an_answer_cut_short_ends_the_look() {
    let asked = |page: &str| {
        let web = web_with([("search country=us", page.into())]);
        let song = Song::new("Kite (1984 Master)", "たこ (1984 Master)");
        let track = web.run(finder(&web).translated_master(&song, &Look::default()));
        (track.map(|track| track.is_some()), web.asked().len())
    };
    assert_eq!(asked("<html>Busy</html>"), (Ok(false), 2));
    assert_eq!(asked(r#" {"results":["#), (Err(Trouble::Unreadable), 1));
    assert_eq!(asked(""), (Err(Trouble::Unreadable), 1));
}
