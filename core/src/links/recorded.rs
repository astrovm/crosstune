//! What the core reads in every kind of link, against what the Android app reads in them: `tests/answers/links.tsv.gz`.

use super::*;
use crate::recorded::{cell, compare, escaped, flag, list};
use crate::services::search_query;

fn answers(text: &str, next: &str) -> Vec<String> {
    let read = parse(text);
    // What's handed on of a text says the same as all of it, and the same is handed on of that.
    let handed = link_in(text);
    assert!(handed.is_some() == read.is_some() && handed.and_then(parse) == read && handed.and_then(link_in) == handed, "{text}");
    let link = if let Some(Input::Link(link)) = &read { Some(link) } else { None };
    let other = match &read {
        Some(Input::ShortLink(url)) => Some(vec!["short", url]),
        Some(Input::ShazamTrack(key)) => Some(vec!["shazam", key]),
        Some(Input::Song { url, song }) => Some(vec!["song", url, &song.title, &song.artist]),
        _ => None,
    };
    let by_name = [(Song::new(text, ""), None), (Song::new(text, next), None), (Song::new(text, next), Some(413_000))];
    let named = by_name.iter().map(|(song, length)| match song_by_name(song, *length) {
        Input::Song { url, .. } => url,
        other => format!("{other:?}"),
    });
    let on_youtube = [Service::YoutubeMusic, Service::Youtube, Service::Spotify]
        .map(|service| link.and_then(|link| link.on_youtube(service)).unwrap_or_else(|| "-".to_string()));
    let of = |answer: Option<&str>| cell(answer, text);
    let url = |link: Option<Link>| of(link.as_ref().map(|link| link.url.as_str()));
    vec![
        escaped(text),
        of(link.map(parts).as_deref()),
        of(other.map(|parts| parts.join("\u{1f}")).as_deref()),
        of(service_for(text).map(Service::key)),
        url(link_for(text)),
        of(first_url(text)),
        url(from_page(text)),
        list(on_youtube),
        list(Service::ALL.map(|service| service.search_url(text))),
        of(Some(&search_query(&Song::new(text, next)))),
        list(named),
        flag(looks_like_a_link(text)).to_string(),
    ]
}

fn parts(link: &Link) -> String {
    let frontend = link.frontend.map(|frontend| format!("{frontend:?}").to_uppercase());
    let parts = [
        Some(link.service.key().to_string()),
        Some(format!("{:?}", link.item).to_uppercase()),
        Some(link.id.clone()),
        Some(link.url.clone()),
        link.region.clone(),
        link.frontend_url.clone(),
        frontend,
    ];
    parts.map(|part| part.unwrap_or_else(|| "-".to_string())).join("\u{1f}")
}

#[test]
fn every_link_reads_as_the_android_app_reads_it() -> std::io::Result<()> {
    compare("links", answers)
}

#[test]
fn a_now_playing_song_can_be_named_like_a_place_in_its_wording() {
    let shared = |title: &str, artist: &str| {
        let song = format!("{title} by {artist}");
        parse(&format!("{song}\nhttps://www.google.com/search?q={}", song.replace(' ', "+")))
    };
    // Each place filled with the artist's name would be a gigabyte.
    for (title, artist) in [("{artist}", "Band"), ("Song", "{title}"), (&"{artist}".repeat(10_000), &"x".repeat(100_000))] {
        let Some(Input::Song { song, .. }) = shared(title, artist) else { panic!("{artist:.10}'s is no song") };
        assert!(song.title == title && song.artist == artist, "{artist:.10}");
    }
}

#[test]
fn only_a_texts_link_is_handed_on() {
    let id = "4cOdK2wGLETKBW3PvgPWqT";
    let (uri, now_playing) = (format!("spotify:track:{id}"), "Moon by Luna\n https://www.google.com/search?q=Moon+by+Luna");
    let long = "word\n".repeat(20_000);
    for (text, wanted) in [
        (format!("https://example.com/{long:.4000} {uri}\ndeezer.com/track/1"), uri.as_str()),
        (format!("{long}open.spotify.com?uri={id}\nhttps://www.deezer.com/track/1"), &format!("open.spotify.com?uri={id}")),
        (format!(" {id}\n"), id),
        ("Hear 「deezer.com/track/1」, or https://tidal.com/track/2".to_string(), "deezer.com/track/1"),
        ("see (https://www.deezer.com/track/1).".to_string(), "https://www.deezer.com/track/1"),
        ("soundcloud.com/theweeknd/blinding-lights「private」".to_string(), "soundcloud.com/theweeknd/blinding-lights"),
        (" music.apple.com/us/album/“heroes”/1039796877. ".to_string(), "music.apple.com/us/album/“heroes”/1039796877"),
        (format!("https://example.com/a\n{long}\n \u{2028} {now_playing} \n"), now_playing),
        (format!("Song\r\n{now_playing}"), now_playing),
    ] {
        assert_eq!(link_in(&text), Some(wanted), "{text:.60}");
        assert_eq!(parse(wanted), parse(&text), "{text:.60}");
    }
    let nothing = [
        "",
        "Meet me at 8",
        "music.apple.com/us/album/“heroes”/1039796877 now",
        "https://example.com/private",
        "example.com./private",
        "Moon by Luna\nhttps://www.google.com/search?q=Sun",
    ];
    for text in nothing {
        assert_eq!(link_in(text), None, "{text}");
    }
}

#[test]
fn a_text_is_about_its_first_link_to_music() {
    let url = |text: &str| match parse(text) {
        Some(Input::Link(link)) => link.url,
        other => format!("{other:?}"),
    };
    let id = "4cOdK2wGLETKBW3PvgPWqT";
    let (spotify, deezer) = (format!("https://open.spotify.com/track/{id}"), "https://www.deezer.com/track/1");
    let now_playing = "Moon by Luna\nhttps://www.google.com/search?q=Moon+by+Luna";
    let written = [format!("spotify:track:{id}"), format!("(open.spotify.com/track/{id}),"), format!("「'Spotify:track:{id}'」")];
    for own in &written {
        let texts = [
            format!("{own} {deezer}"),
            format!("Hear {own} or {deezer}"),
            format!("https://example.com/a {own} {deezer}"),
            format!("https://example.com/a or {own}"),
            format!("Hear {own} now"),
            format!("Hear {own}\n{now_playing}"),
        ];
        for text in &texts {
            assert_eq!(url(text), spotify, "{text}");
        }
        assert_eq!(url(&format!("{deezer} {own}")), deezer);
    }
    assert!(matches!(parse(&format!("https://example.com/a\n{now_playing}")), Some(Input::Song { song, .. }) if song.title == "Moon"));
    assert!(parse(&format!("Hear {id} now")).is_none());
}
