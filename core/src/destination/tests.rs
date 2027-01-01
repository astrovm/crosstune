use super::*;
use crate::matcher::{Directory, Guide, LinkedArtist, Waits};
use crate::replay::{Replay, answer};
use crate::web_access::{Answer, Trouble, Waiting};
use serde_json::json;
use std::sync::Arc;

/// Someone who knows nothing.
struct Nobody;

fn now<T: Send + 'static>(value: T) -> Waiting<'static, T> {
    Box::pin(std::future::ready(value))
}

impl Guide for Nobody {
    fn pick<'a>(&'a self, _: &'a Song, _: &'a [String], _: bool) -> Waiting<'a, Option<usize>> {
        now(None)
    }
}

impl Directory for Nobody {
    fn spotify_artist<'a>(&'a self, _: &'a str) -> Waiting<'a, Result<Option<String>, Trouble>> {
        now(Ok(None))
    }
    fn artist_aliases<'a>(&'a self, _: &'a str) -> Waiting<'a, Option<Vec<String>>> {
        now(None)
    }
    fn linked_artist<'a>(&'a self, _: &'a Link) -> Waiting<'a, Result<Option<LinkedArtist>, Trouble>> {
        now(Ok(None))
    }
    fn spotify_album<'a>(&'a self, _: &'a Song) -> Waiting<'a, Result<Option<String>, Trouble>> {
        now(Ok(None))
    }
}

type Said = Result<Answer, Trouble>;

/// A web where addresses that start this way answer this, and no other does.
fn web(said: &[(&'static str, Said)]) -> Arc<Replay> {
    let said = said.to_vec();
    Replay::answering(0, move |asked| {
        let found = said.iter().find(|(start, _)| asked.url.starts_with(start));
        found.map_or(Err(Trouble::Network), |(_, said)| said.clone())
    })
}

fn matcher(web: &Arc<Replay>) -> Matcher {
    Matcher::new(web.clone(), Arc::new(Nobody), Arc::new(Nobody), "US").waiting(Waits::default())
}

fn redirected(web: &Arc<Replay>, url: &str, service: Service) -> Option<(String, How)> {
    let (resolver, matcher) = (Resolver::new(web.clone(), "US"), matcher(web));
    web.run(redirect(&resolver, &matcher, url, service)).map(|opening| (opening.url, opening.how))
}

const TRACK: &str = "https://open.spotify.com/track/4cOdK2wGLETKBW3PvgPWqT";
const DEEZER: &str = "https://www.deezer.com/track/14408104";

fn body(body: &serde_json::Value) -> Said {
    answer(200, &body.to_string(), &[])
}

/// Deezer's song, as its API says.
fn song() -> (&'static str, Said) {
    ("https://api.deezer.com/track/14408104", body(&json!({"title": "Quiet Thing", "duration": 200, "artist": {"name": "Nobody Known"}})))
}

/// Apple's answer to a search.
fn apple(rows: &serde_json::Value) -> (&'static str, Said) {
    ("https://itunes.apple.com/search", body(&json!({"results": rows})))
}

fn there() -> serde_json::Value {
    json!([{"trackName": "Quiet Thing", "artistName": "Nobody Known", "trackTimeMillis": 200_000, "trackViewUrl": "https://music.apple.com/us/album/q/1?i=2&uo=4"}])
}

const SEARCH: &str = "https://music.apple.com/search?term=Quiet%20Thing%20Nobody%20Known";

fn to(url: &str, how: How) -> Option<(String, How)> {
    Some((url.to_string(), how))
}

#[test]
fn a_song_opens_as_itself_there_or_as_a_search() {
    assert_eq!(
        redirected(&web(&[song(), apple(&there())]), DEEZER, Service::AppleMusic),
        to("https://music.apple.com/us/album/q/1?i=2", How::Matched)
    );
    assert_eq!(redirected(&web(&[song(), apple(&json!([]))]), DEEZER, Service::AppleMusic), to(SEARCH, How::Search));
    // A service that can't be looked up is searched, without asking it.
    assert_eq!(
        redirected(&web(&[song()]), DEEZER, Service::AmazonMusic),
        to("https://music.amazon.com/search/Quiet%20Thing%20Nobody%20Known", How::Search)
    );
}

/// A store can list a song it doesn't open, before one it does.
#[test]
fn a_row_with_no_link_hides_no_other() {
    let row =
        |url: &str| json!({"trackName": "Quiet Thing", "artistName": "Nobody Known", "trackTimeMillis": 220_000, "trackViewUrl": url});
    let rows = json!([row(""), row("https://music.apple.com/us/album/q/1?i=2"), row("https://music.apple.com/us/album/q/1?i=3")]);
    assert_eq!(
        redirected(&web(&[song(), apple(&rows)]), DEEZER, Service::AppleMusic),
        to("https://music.apple.com/us/album/q/1?i=2", How::Matched)
    );
    assert_eq!(redirected(&web(&[song(), apple(&json!([row("")]))]), DEEZER, Service::AppleMusic), to(SEARCH, How::Search));
}

/// A browser says where it goes as it is, with a quote in it at times.
#[test]
fn an_address_is_read_whole() {
    let lookup = ("https://itunes.apple.com/lookup", body(&json!({"results": there()})));
    let deezer = json!({"title": "Quiet Thing", "duration": 200, "artist": {"name": "Nobody Known"}, "link": DEEZER});
    let web = web(&[lookup, ("https://api.deezer.com/search", body(&json!({"data": [deezer]})))]);
    let url = "https://music.apple.com/us/album/don't-stop-me-now/1440806041?i=1440806600";
    assert_eq!(redirected(&web, url, Service::Deezer), to(DEEZER, How::Matched));
}

#[test]
fn what_can_not_be_told_is_left_alone() {
    let silent = web(&[]);
    for (url, service) in [
        (DEEZER, Service::Deezer),
        ("https://open.spotify.com/", Service::Deezer),
        ("https://www.youtube.com/@someone", Service::Deezer),
        ("https://open.spotify.com/playlist/37i9dQZF1DXcBWIGoYBM5M", Service::Deezer),
        ("not an address", Service::Deezer),
        ("https://www.google.com/search?q=Song+Artist&kgmid=/g/1", Service::Deezer),
    ] {
        assert_eq!(redirected(&silent, url, service), None, "{url}");
    }
    assert!(silent.asked().is_empty());
    // Its own service not answering, or the other one.
    assert_eq!(redirected(&silent, DEEZER, Service::AppleMusic), None);
    assert_eq!(redirected(&web(&[song()]), DEEZER, Service::AppleMusic), None);
    assert_eq!(redirected(&web(&[song(), ("https://itunes.apple.com/search", answer(503, "", &[]))]), DEEZER, Service::AppleMusic), None);
}

#[test]
fn soundcloud_is_not_searched_for_elsewhere() {
    let upload = "https://soundcloud.com/nobody-known/quiet-thing";
    let oembed = ("https://soundcloud.com/oembed", body(&json!({"title": "Quiet Thing by Nobody Known", "author_name": "Nobody Known"})));
    assert_eq!(redirected(&web(&[oembed.clone(), apple(&json!([]))]), upload, Service::AppleMusic), None);
    assert_eq!(
        redirected(&web(&[oembed, apple(&there())]), upload, Service::AppleMusic),
        to("https://music.apple.com/us/album/q/1?i=2", How::Matched)
    );
}

/// A video's link is to the recording it has, which its title may say in one tag with what the video is.
#[test]
fn a_videos_changed_copy_opens_no_other_recording() {
    let titled = |title: &str| {
        let said = json!({"title": title, "author_name": "Someone"});
        let web = web(&[next("MUSIC_VIDEO_TYPE_OMV"), ("https://www.youtube.com/oembed", body(&said)), apple(&there())]);
        redirected(&web, "https://www.youtube.com/watch?v=dQw4w9WgXcQ", Service::AppleMusic)
    };
    let copied = |tag: &str| titled(&format!("Nobody Known - Quiet Thing {tag}"));
    let search = |take: &str| to(&SEARCH.replace("%20Nobody", &format!("%20{take}%20Nobody")), How::Search);
    assert_eq!(copied("(8D AUDIO)"), search("%288D%29"));
    assert_eq!(copied("(Official Live Video)"), search("%28Live%29"));
    assert_eq!(copied("(Official Audio)"), to("https://music.apple.com/us/album/q/1?i=2", How::Matched));
    // Korean labels may say it before the artist or after the video's word.
    assert_eq!(titled("[STATION] Nobody Known (노바디) 'Quiet Thing' MV"), to("https://music.apple.com/us/album/q/1?i=2", How::Matched));
    assert_eq!(titled("[Karaoke] Nobody Known (노바디) 'Quiet Thing' MV"), search("%5BKaraoke%5D"));
    assert_eq!(titled("Nobody Known 'Quiet Thing' MV (Sped Up)"), search("%28Sped%20Up%29"));
}

fn next(kind: &str) -> (&'static str, Said) {
    ("https://music.youtube.com/youtubei/v1/next", body(&json!({"videoType": {"musicVideoType": kind}})))
}

#[test]
fn a_video_goes_to_youtubes_other_app_as_itself() {
    let (video, there) = ("https://www.youtube.com/watch?v=dQw4w9WgXcQ&feature=share", "https://music.youtube.com/watch?v=dQw4w9WgXcQ");
    assert_eq!(redirected(&web(&[next("MUSIC_VIDEO_TYPE_OMV")]), video, Service::YoutubeMusic), to(there, How::Itself));
    // One that isn't music, or can't be told, is left alone.
    let player = (
        "https://www.youtube.com/youtubei/v1/player",
        body(&json!({"microformat": {"playerMicroformatRenderer": {"category": "Gaming"}}})),
    );
    assert_eq!(redirected(&web(&[next("MUSIC_VIDEO_TYPE_UGC"), player]), video, Service::YoutubeMusic), None);
    assert_eq!(redirected(&web(&[]), video, Service::YoutubeMusic), None);
    // On YouTube Music, it's music.
    let silent = web(&[]);
    assert_eq!(redirected(&silent, there, Service::Youtube), to("https://www.youtube.com/watch?v=dQw4w9WgXcQ", How::Itself));
    let playlist = "https://www.youtube.com/playlist?list=PLx0sYbCqOb8TBPRdmBHs5Iftvv9TPboYG";
    let same = "https://music.youtube.com/playlist?list=PLx0sYbCqOb8TBPRdmBHs5Iftvv9TPboYG";
    assert_eq!(redirected(&silent, playlist, Service::YoutubeMusic), to(same, How::Itself));
    assert!(silent.asked().is_empty());
}

#[test]
fn a_short_link_is_followed() {
    let landed = |url: &str| Ok(Answer { status: 200, url: url.to_string(), headers: Vec::new(), body: String::new() });
    let short = "https://link.deezer.com/s/abc";
    assert_eq!(
        redirected(&web(&[(short, landed(DEEZER)), song(), apple(&json!([]))]), short, Service::AppleMusic),
        to(SEARCH, How::Search)
    );
    // To the service preferred, it opens there by itself.
    assert_eq!(redirected(&web(&[(short, landed(DEEZER))]), short, Service::Deezer), None);
    for elsewhere in ["https://example.com/", "https://www.google.com/search?q=Song+Artist&kgmid=/g/1"] {
        assert_eq!(redirected(&web(&[(short, landed(elsewhere))]), short, Service::AppleMusic), None);
    }
}

fn item(link: Option<Link>) -> Resolved {
    Resolved { link, ..named(Song::new("Quiet Thing", "Nobody Known")) }
}

#[test]
fn an_app_always_gets_somewhere_to_open() {
    let open =
        |web: &Arc<Replay>, service, item: &Resolved, before: Option<&Opening>| web.run(opening(&matcher(web), service, item, before));
    let search = |is_unsure, is_missing| Opening { url: SEARCH.to_string(), how: How::Search, is_unsure, is_missing, retry: None };
    assert_eq!(open(&web(&[apple(&json!([]))]), Service::AppleMusic, &item(None), None), search(false, true));
    // Nothing answered, it isn't known not to be there.
    let unsure = open(&web(&[]), Service::AppleMusic, &item(None), None);
    assert_eq!(unsure, search(true, false));
    let found = open(&web(&[apple(&there())]), Service::AppleMusic, &item(None), Some(&unsure));
    assert_eq!((found.how, found.is_unsure, found.is_missing), (How::Matched, false, false));
    // A link already there is itself, even a playlist.
    let link = crate::links::link_for(&format!("{TRACK}?si=1"));
    assert_eq!(open(&web(&[]), Service::Spotify, &item(link), None), Opening::itself(TRACK));
    let list = Resolved { song: Song::of(ItemType::Playlist, "Mine", ""), ..item(None) };
    for (service, known) in [
        (Service::AppleMusic, apple(&json!([]))),
        // TIDAL's albums are found by the codes of Deezer's.
        (Service::Tidal, ("https://api.deezer.com/search/album?q=Mine", body(&json!({"data": []})))),
    ] {
        let missing = open(&web(&[known]), service, &list, None);
        assert_eq!((missing.how, missing.is_missing, missing.is_unsure), (How::Search, true, false));
        let unanswered = open(&web(&[]), service, &list, None);
        assert_eq!((unanswered.is_missing, unanswered.is_unsure), (false, true));
    }
}

#[test]
fn a_set_with_no_songs_listed_opens_as_the_album_it_may_be() {
    let link = crate::links::link_for("https://soundcloud.com/band/sets/record");
    let album =
        json!([{"collectionName": "Record", "artistName": "Band", "collectionViewUrl": "https://music.apple.com/us/album/record/7?uo=4"}]);
    let open = |song: Song, service| {
        let item = Resolved { song, link: link.clone(), url: "https://soundcloud.com/band/sets/record".to_string() };
        let web = web(&[apple(&album)]);
        let found = web.run(opening(&matcher(&web), service, &item, None));
        (found.url, found.how, found.is_missing)
    };
    let set = Song::of(ItemType::Playlist, "Record", "Band");
    assert_eq!(open(set.clone(), Service::AppleMusic), ("https://music.apple.com/us/album/record/7".to_string(), How::Matched, false));
    // One whose songs are known is someone's own, and Amazon Music can't be asked.
    let listed = Song { tracks: vec![Song::new("Song", "Band")], ..set.clone() };
    let search = |url: &str, is_missing| (url.to_string(), How::Search, is_missing);
    assert_eq!(open(listed, Service::AppleMusic), search("https://music.apple.com/search?term=Record%20Band", false));
    assert_eq!(open(set, Service::AmazonMusic), search("https://music.amazon.com/search/Record%20Band", true));
}

/// YouTube is only asked for songs, so it can't say it lacks an album or an artist.
#[test]
fn an_album_or_an_artist_opens_youtubes_search_whatever_was_chosen() {
    let from_deezer = item(crate::links::link_for(DEEZER));
    let web = Replay::answering(0, |request| panic!("asked {}", request.url));
    let results = "https://www.youtube.com/results?search_query=";
    for (kind, search) in [(ItemType::Album, "Record%20Band"), (ItemType::Artist, "Record%20Band")] {
        let of = Resolved { song: Song::of(kind, "Record", "Band"), ..from_deezer.clone() };
        let found = web.run(opening(&matcher(&web), Service::Youtube, &of, None));
        assert_eq!((found.how, found.is_missing, found.is_unsure), (How::Search, false, false), "{kind:?}");
        for chosen in [Missing::Ask, Missing::Original, Missing::Search] {
            assert_eq!(found.address(&of, chosen), Some(format!("{results}{search}").as_str()), "{kind:?} {chosen:?}");
        }
    }
}

#[test]
fn one_that_is_missing_opens_and_is_shared_as_was_chosen() {
    let from_deezer = item(crate::links::link_for(DEEZER));
    let nameless = item(None);
    let there = |is_missing| Opening { url: SEARCH.to_string(), how: How::Search, is_unsure: false, is_missing, retry: None };
    for (item, is_missing, chosen, opens, shared) in [
        (&from_deezer, true, Missing::Ask, None, DEEZER),
        (&from_deezer, true, Missing::Original, Some(DEEZER), DEEZER),
        (&from_deezer, true, Missing::Search, Some(SEARCH), SEARCH),
        // Nobody knows where it's from.
        (&nameless, true, Missing::Ask, None, SEARCH),
        (&nameless, true, Missing::Original, Some(SEARCH), SEARCH),
        // It may be there, and one who's given the address can tell.
        (&from_deezer, false, Missing::Ask, Some(SEARCH), SEARCH),
        (&from_deezer, false, Missing::Original, Some(SEARCH), SEARCH),
        (&from_deezer, false, Missing::Search, Some(SEARCH), SEARCH),
    ] {
        assert_eq!(there(is_missing).address(item, chosen), opens, "{is_missing} {chosen:?}");
        assert_eq!(there(is_missing).shared(item, chosen), shared, "{is_missing} {chosen:?}");
    }
}

#[test]
fn only_an_address_on_the_web_is_one_to_open() {
    let of = |url: &str| {
        let item = named(Song { url: Some(url.to_string()), ..Song::new("Quiet Thing", "Nobody Known") });
        (item.url.clone(), item.original().map(str::to_string))
    };
    assert_eq!(of(TRACK), (TRACK.to_string(), Some(TRACK.to_string())));
    assert_eq!(of("https://example.com/song"), ("https://example.com/song".to_string(), None));
    for no_address in ["file:///home/me/Music/tune.ogg", "/home/me/tune.ogg", "javascript:alert(1)", ""] {
        assert_eq!(of(no_address), (String::new(), None), "{no_address}");
    }
}

#[test]
fn a_wait_for_a_store_goes_on_where_it_was_left() {
    let held = |url: &str| {
        let retry = Some(Retry { held_at_ms: Some(0) });
        Opening { url: url.to_string(), how: How::Search, is_unsure: true, is_missing: false, retry }
    };
    // Nothing answered, and the store still has its short while.
    let silent = web(&[]);
    let again = |web: &Arc<Replay>, before: &Opening| web.run(opening(&matcher(web), Service::Youtube, &item(None), Some(before)));
    let before = held("https://www.youtube.com/results?search_query=Quiet%20Thing%20Nobody%20Known");
    assert_eq!(again(&silent, &before), before);
    // YouTube doesn't have it and the while is over, but a store that could write its name otherwise still doesn't answer.
    let nothing = Replay::answering(100_000, |asked| match asked.url.as_str() {
        url if url.contains("country=JP") => Err(Trouble::Network),
        url if url.starts_with("https://itunes.apple.com/search") => {
            let mut rows = there();
            rows[0]["trackId"] = json!(2);
            apple(&rows).1
        }
        _ => body(&json!({"results": [], "data": []})),
    });
    let after = again(&nothing, &before);
    assert_eq!(after, Opening { is_unsure: false, is_missing: true, ..before });
}

#[test]
fn a_song_known_by_name_keeps_its_own_link() {
    let song = Song { url: Some(DEEZER.to_string()), ..Song::new("Quiet Thing", "Nobody Known") };
    let known = named(song);
    assert_eq!((known.url.as_str(), known.link.map(|link| link.service)), (DEEZER, Some(Service::Deezer)));
    assert_eq!(named(Song::default()).link, None);
}

#[test]
fn only_a_video_found_for_now_is_given_back() {
    let found = |url: &str, how| Opening { how, ..Opening::itself(url) };
    let video = "https://music.youtube.com/watch?v=dQw4w9WgXcQ";
    assert_eq!(provisional(&found(video, How::Matched), Service::Youtube).as_deref(), Some("https://www.youtube.com/watch?v=dQw4w9WgXcQ"));
    assert_eq!(provisional(&found(video, How::Search), Service::Youtube), None);
    assert_eq!(provisional(&found(DEEZER, How::Matched), Service::Youtube), None);
}
