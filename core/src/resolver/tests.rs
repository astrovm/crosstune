//! What the recorded scenes, an app's, don't have: what a browser is shown of an item, and an answer that's no text.

use super::*;
use crate::links::link_for;
use crate::replay::{Replay, answer};
use base64::Engine;
use base64::prelude::BASE64_STANDARD;
use serde_json::json;

const PAGE: &str = "https://open.spotify.com/embed/";

/// Spotify's embed page of an item.
fn embed(entity: &Value) -> String {
    let data = json!({"props": {"pageProps": {"state": {"data": {"entity": entity}}}}});
    format!(r#"<html><script id="__NEXT_DATA__" type="application/json">{data}</script></html>"#)
}

/// What a browser reads of a link, and the pages it asked for.
fn read(url: &str, page: String) -> (Result<Song, Failure>, Vec<String>) {
    let web = Replay::answering(
        0,
        move |request: &Request| if request.url.starts_with(PAGE) { answer(200, &page, &[]) } else { answer(404, "", &[]) },
    );
    web.be_a_browser();
    let link = link_for(url);
    let found = link.map_or(Err(Failure::InvalidUrl), |link| {
        let resolver = Resolver::new(web.clone(), "US");
        web.run(resolver.resolve(&Input::Link(link))).map(|item| item.song).map_err(|unresolved| unresolved.failure)
    });
    (found, web.asked().into_iter().map(|(_, request)| request.url).collect())
}

const TRACK: &str = "https://open.spotify.com/track/4cOdK2wGLETKBW3PvgPWqT";
const ALBUM: &str = "https://open.spotify.com/album/2noRn2Aes5aoNVsU6iWThc";
const ARTIST: &str = "https://open.spotify.com/artist/0gxyHStUsqpMadRV0Di1Qt";
const PLAYLIST: &str = "https://open.spotify.com/playlist/37i9dQZF1DXcBWIGoYBM5M";

#[test]
fn a_browser_reads_a_song_from_its_embed_page_alone() {
    let song =
        json!({"name": " Song ", "artists": [{"name": "A"}, {"name": " "}, {"name": "B "}], "duration": 213_573, "subtitle": "Other"});
    let (found, asked) = read(TRACK, embed(&song));
    let expected = Song { length_ms: Some(213_573), ..Song::of(ItemType::Track, "Song", "A, B") };
    assert_eq!(found, Ok(expected));
    assert_eq!(asked, ["https://open.spotify.com/embed/track/4cOdK2wGLETKBW3PvgPWqT"]);
}

#[test]
fn an_artist_or_a_playlist_is_only_its_name_there() {
    let name = json!({"name": "Name", "subtitle": "Top tracks", "artists": [{"name": "A"}], "duration": 200_000});
    for (link, item) in [(ARTIST, ItemType::Artist), (PLAYLIST, ItemType::Playlist)] {
        let (found, asked) = read(link, embed(&name));
        let found = found.map(|song| (song.title, song.artist, song.item, song.length_ms));
        assert_eq!(found, Ok(("Name".to_string(), String::new(), item, None)));
        assert_eq!(asked.len(), 1);
    }
}

#[test]
fn an_album_says_its_artist_its_songs_and_whether_it_is_the_clean_one() {
    let album = |songs: usize, explicit: Option<bool>| {
        let list: Vec<Value> = (0..songs)
            .map(|at| json!({"uri": format!("spotify:track:{at:022}"), "title": "Song", "subtitle": "Band", "duration": 1000, "isExplicit": explicit}))
            .collect();
        read(ALBUM, embed(&json!({"name": "Album", "subtitle": " Band ", "trackList": list})))
    };
    let (found, asked) = album(3, Some(false));
    let found = found.map(|song| (song.title, song.artist, song.explicit, song.edition_unread, song.tracks.len()));
    assert_eq!(found, Ok(("Album".to_string(), "Band".to_string(), Some(false), false, 3)));
    assert_eq!(asked, ["https://open.spotify.com/embed/album/2noRn2Aes5aoNVsU6iWThc"]);
    let explicit = |songs: usize, said: Option<bool>| album(songs, said).0.map(|song| song.explicit);
    assert_eq!(explicit(3, Some(true)), Ok(Some(true)));
    assert_eq!(explicit(3, None), Ok(None));
    // A hundred is as many as the page lists, so there may be more, and one of those explicit.
    assert_eq!(explicit(99, Some(false)), Ok(Some(false)));
    assert_eq!(explicit(100, Some(false)), Ok(None));
    assert_eq!(explicit(100, Some(true)), Ok(Some(true)));
}

/// Picked from its album, "Song" on "Hits (Live)" isn't the studio's, though the page says so only once.
#[test]
fn an_albums_songs_are_on_it() {
    let track = |title: &str, album: Option<&str>| Song { album: album.map(str::to_string), ..Song::new(title, "Band") };
    let list = [track("One", None), track("Two", Some(" ")), track("Three", Some("Hits"))];
    let album = with_its_album(Song { tracks: list.to_vec(), ..Song::of(ItemType::Album, "Hits (Live)", "Band") });
    let albums: Vec<Option<&str>> = album.tracks.iter().map(|song| song.album.as_deref()).collect();
    assert_eq!(albums, [Some("Hits (Live)"), Some("Hits (Live)"), Some("Hits")]);

    let page = embed(&json!({"name": "Hits (Live)", "trackList": [{"title": "Song", "subtitle": "Band"}]}));
    let on = |link: &str| read(link, page.clone()).0.map(|list| list.tracks);
    assert_eq!(on(ALBUM), Ok(vec![track("Song", Some("Hits (Live)"))]));
    assert_eq!(on(PLAYLIST), Ok(vec![track("Song", None)]));
}

#[test]
fn an_albums_name_on_its_songs_cant_fill_the_memory() {
    let song = "spotify:track:4cOdK2wGLETKBW3PvgPWqT";
    let page = embed(&json!({"name": "x".repeat(1024 * 1024), "trackList": vec![json!({"uri": song, "title": "a"}); 64]}));
    assert_eq!(read(ALBUM, page).0.map(|album| album.tracks.len()), Ok(31));
}

#[test]
fn an_embed_page_that_names_nothing_is_no_item() {
    let nothing = embed(&json!({"name": " "}));
    for page in [nothing, embed(&Value::Null), "<html></html>".to_string(), r#"<script id="__NEXT_DATA__">{</script>"#.to_string()] {
        assert_eq!(read(TRACK, page).0, Err(Failure::MetadataUnavailable));
    }
}

#[test]
fn an_answer_that_cant_be_read_says_nothing_of_the_item() {
    assert_eq!(Failure::from(Trouble::Unreadable), Failure::MetadataUnavailable);
    assert_eq!(Failure::from(Trouble::Refused(500)), Failure::Network);
}

#[test]
fn a_playlists_one_cover_cant_fill_the_memory() {
    let song = "spotify:track:4cOdK2wGLETKBW3PvgPWqT";
    let list = json!({"name": "List", "trackList": vec![json!({"uri": song, "title": "a"}); 100]});
    let cover = json!({"url": "x".repeat(1024 * 1024), "width": 300});
    let shown = json!({"itemV2": {"data": {"uri": song, "albumOfTrack": {"coverArt": {"sources": [cover]}}}}});
    let state = json!({"entities": {"items": {"list": {"content": {"items": [shown]}}}}});
    let page = format!(
        r#"<meta property="og:title" content="List"><script id="initialState" type="text/plain">{}</script>{}"#,
        BASE64_STANDARD.encode(state.to_string()),
        embed(&list)
    );
    let (found, _) = read(PLAYLIST, page);
    assert_eq!(found.map(|list| list.tracks.len()), Ok(31));
}
