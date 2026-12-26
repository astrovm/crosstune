//! What the scenes don't have: answers that are nearly the song's.

use super::*;
use crate::lyrics::tests::{finder, web_with};
use serde_json::json;

#[test]
fn a_name_is_another_only_in_letters_that_are_read_so() {
    assert!(is_same_in_latin("BoA", "보아"));
    assert!(is_same_in_latin("ひかる", "Hikaru"));
    assert!(is_same_in_latin("Piper", "パイパー"));
    assert!(!is_same_in_latin("Hikaru", "보아"));
    // Two in Latin letters, none, or one in letters read in many ways.
    assert!(!is_same_in_latin("Hikaru", "Hikaru"));
    assert!(!is_same_in_latin("ひかる", "ひかる"));
    assert!(!is_same_in_latin("Hikaru", "光"));
    // Nor a sign that looks like letters, though its letters are those.
    assert!(!is_same_in_latin("No", "№"));
}

#[test]
fn a_title_in_its_own_script_may_have_its_latin_name_after() {
    let is_it = |played: &str, title: &str| is_alternate_title(&Song::new(played, "Lake Choir"), title);
    assert!(is_it("Hikari", "光(Hikari)"));
    assert!(is_it("Hikari No", "光の (Hikari no)"));
    assert!(!is_it("Hikari", "光(Hikaru)"));
    // From seven letters on, one may be misspelled.
    assert!(is_it("Hikaria", "光(Hikarie)"));
    assert!(!is_it("Hikaria", "光(Hikaree)"));
    assert!(!is_it("Hikaria", "光(Boat)"));
    // Latin letters alone, a title that isn't in them, and another take.
    assert!(!is_it("Hikari", "Light(Hikari)"));
    assert!(!is_it("光", "光(光)"));
    assert!(!is_it("!!!", "光(???)"));
    assert!(!is_it("Hikari", "光 Remix(Hikari)"));
    assert!(!is_it("Hikari", "光(Hikari) Live"));
}

#[test]
fn a_videos_words_are_the_songs_only_with_its_credit() {
    let looked = |title: &str, artist: &str| {
        let video = json!({"playlistPanelVideoRenderer": {
            "videoId": "songvideo00", "title": {"runs": [{"text": title}]}, "longBylineText": {"runs": [{"text": artist}]},
            "navigationEndpoint": {"watchEndpoint": {"watchEndpointMusicSupportedConfigs": {"watchEndpointMusicConfig": {
                "musicVideoType": "MUSIC_VIDEO_TYPE_ATV",
            }}}},
        }});
        let lines = json!({"timedLyricsData": [{"lyricLine": "Sung", "cueRange": {"startTimeMilliseconds": "1000"}}]});
        let words = json!({"contents": {"elementRenderer": {"newElement": {"type": {
            "componentType": {"model": {"timedLyricsModel": {"lyricsData": lines}}},
        }}}}});
        let web = web_with([
            ("next songvideo00", json!({"tabs": [{"browseEndpoint": {"browseId": "MPLYt_words"}}, video]})),
            ("browse MPLYt_words", words),
        ]);
        let found = web.run(finder(&web).words_of_video("songvideo00", Some(&Song::new("Kite", "Lake Choir"))));
        found.map(|found| found.map(|found| found.words))
    };
    assert_eq!(looked("Kite", "Lake Choir"), Ok(Some("Sung".to_string())));
    assert_eq!(looked("Kite", "Someone Else"), Ok(None));
    assert_eq!(looked("Boat", "Lake Choir"), Ok(None));
}

#[test]
fn geniuss_song_is_by_the_artist() {
    let looked = |artist: &str, primary: &str| {
        let hit = json!({"type": "song", "result": {
            "title": "Kite", "artist_names": artist, "primary_artist_names": primary, "path": "/kite", "instrumental": true,
        }});
        let web = web_with([("genius.com/api/search", json!({"response": {"sections": [{"hits": [hit]}]}}))]);
        web.run(finder(&web).words_on_genius(&Song::new("Kite", "Lake Choir")))
    };
    assert_eq!(looked("Lake Choir", ""), Lyrics::Instrumental);
    assert_eq!(looked("Lake Choir (Ft. Someone)", "Lake Choir"), Lyrics::Instrumental);
    assert_eq!(looked("", "Lake Choir"), Lyrics::Instrumental);
    assert_eq!(looked("Someone Else", "Another"), Lyrics::None);
    assert_eq!(looked("", ""), Lyrics::None);
}
