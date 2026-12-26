//! What the scenes don't have: answers that are nearly the song's.

use super::*;
use crate::lyrics::LETRAS;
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

/// YouTube Music's page of a song's words with these lines.
fn page_of(lines: &Value) -> Value {
    json!({"contents": {"elementRenderer": {"newElement": {"type": {
        "componentType": {"model": {"timedLyricsModel": {"lyricsData": {"timedLyricsData": lines}}}},
    }}}}})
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
        let words = page_of(&json!([{"lyricLine": "Sung", "cueRange": {"startTimeMilliseconds": "1000"}}]));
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
fn more_lines_than_any_song_has_are_no_songs() {
    let sheet = |count: usize, between: &str| vec!["Sung"; count].join(between);
    let on_letras = |count| letras(&format!(r#"<div class="lyric-content"><p>{}</p></div>"#, sheet(count, "<br>")));
    let on_genius = |count| genius(&format!(r#"<div data-lyrics-container="true">{}</div>"#, sheet(count, "<br/>")), "Kite");
    let on_youtube_music = |count| youtube_music_words(&page_of(&json!(vec![json!({"lyricLine": "Sung"}); count])));
    let most = 10_000;
    assert_eq!(on_letras(most), Lyrics::Found(Found { words: sheet(most, "\n"), ..Found::from(LETRAS) }));
    assert_eq!(on_genius(most), Some(sheet(most, "\n")));
    assert_eq!(on_youtube_music(most).map(|found| found.words), Some(sheet(most, "\n")));
    assert_eq!((on_letras(most + 1), on_genius(most + 1), on_youtube_music(most + 1)), (Lyrics::None, None, None));
}

#[test]
fn a_line_that_is_no_text_is_blank() {
    let lines = json!([{"lyricLine": "Sung"}, {"lyricLine": false}, {"lyricLine": 7}, {"lyricLine": null}]);
    assert_eq!(youtube_music_words(&page_of(&lines)).map(|found| found.words), Some("Sung".to_string()));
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
