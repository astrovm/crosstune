//! What the core reads in every kind of service page and answer, against what the Android app reads in them:
//! `tests/answers/pages.tsv.gz`.

use super::*;
use crate::apis::{audiomack_track, soundcloud_track, tidal_track};
use crate::presto;
use crate::recorded::{cell, compare, escaped, list, sorted};

const ALL: [ItemType; 4] = [ItemType::Track, ItemType::Album, ItemType::Artist, ItemType::Playlist];

fn said<T: ToString>(answer: Option<T>, none: &str) -> String {
    answer.map_or_else(|| none.to_string(), |answer| answer.to_string())
}

/// All that's known of a song, its list's songs after it.
fn song(read: Option<&Song>) -> String {
    let Some(read) = read else { return "-".to_string() };
    let known = [
        read.title.clone(),
        read.artist.clone(),
        read.item.path().to_uppercase(),
        said(read.artwork.as_ref(), "-"),
        said(read.url.as_ref(), "-"),
        said(read.track_count, "-"),
        said(read.length_ms, "-"),
        said(read.album.as_ref(), "-"),
        said(read.explicit, "-"),
        said(read.isrc.as_ref(), "-"),
        said(read.upc.as_ref(), "-"),
        said(read.release_type.as_ref(), "-"),
        said(read.instrumental_album(), "-"),
    ];
    let tracks: String = read.tracks.iter().map(|track| format!("\u{1e}{}", song(Some(track)))).collect();
    known.join("\u{1d}") + &tracks
}

fn songs(read: impl IntoIterator<Item = Option<Song>>) -> String {
    list(read.into_iter().map(|read| song(read.as_ref())))
}

fn first(text: &str, letters: usize) -> String {
    String::from_utf16_lossy(&text.encode_utf16().take(letters).collect::<Vec<_>>())
}

fn answers(text: &str, next: &str) -> Vec<String> {
    let answer = json::read(text).filter(Value::is_object);
    let by = |items: &[ItemType], read: &dyn Fn(&Value, ItemType) -> Option<Song>| {
        songs(items.iter().map(|item| answer.as_ref().and_then(|answer| read(answer, *item))))
    };
    let id = text.split_once("\"videoId\"").and_then(|(_, rest)| rest.split_once('"')).map_or("", |(_, rest)| rest);
    let id = id.split_once('"').map_or(id, |(id, _)| id);
    let track = spotify_track(text, "4cOdK2wGLETKBW3PvgPWqT", "url");
    let count = spotify_album_songs(text);
    let listed = spotify_track_list(text);
    let size = listed.as_ref().and_then(|list| u64::try_from(list.len()).ok());
    let covers = spotify_covers(text).into_iter().map(|(url, cover)| format!("{url} {cover}"));
    let album = Song { artwork: Some("cover".to_string()), ..Song::new("Album", "Miles Davis") };
    let mut musicians = presto::musicians(&first(next, 200));
    let known = ["Miles Davis", "Johann Sebastian Bach", "Eddie van Halen", "Al Di Meola", "Jean-Pierre Rampal", "T. Swift"];
    musicians.extend(known.map(str::to_string));
    let composer = first(next, 20);
    let presto_songs = answer.as_ref().map(|answer| presto::tracks(answer, &album)).unwrap_or_default();
    vec![
        escaped(text),
        songs(ALL.map(|item| spotify(text, item))),
        list([song(track.as_ref().map(|track| &track.song)), said(track.as_ref().and_then(|track| track.video), "null")]),
        list(std::iter::once(said(size, "null")).chain(listed.iter().flatten().map(|track| song(Some(track))))),
        list([said(count, "null"), said(spotify_embed_explicit(text, count), "null"), said(spotify_embed_explicit(text, size), "null")]),
        list(sorted(covers)),
        by(&[ItemType::Track], &|answer, _| youtube(answer)),
        by(&ALL[..3], &|answer, item| {
            if item == ItemType::Track { youtube_music_video(answer, id) } else { youtube_music_page(answer, item) }
        }),
        songs([youtube_playlist(text)]),
        by(&ALL[..3], &apple_music),
        songs([apple_playlist(text)]),
        by(&ALL, &deezer),
        cell(
            answer.as_ref().and_then(deezer_error).map(|failure| match failure {
                Failure::RateLimited => "RATE_LIMITED",
                Failure::ServiceUnavailable => "SERVICE_UNAVAILABLE",
                Failure::NotFound => "NOT_FOUND",
                _ => "METADATA_UNAVAILABLE",
            }),
            text,
        ),
        by(&[ItemType::Track, ItemType::Playlist], &audiomack),
        songs([ItemType::Track, ItemType::Artist].map(|item| tidal(text, item))),
        by(&[ItemType::Track, ItemType::Artist], &soundcloud),
        songs([ItemType::Track, ItemType::Album].map(|item| bandcamp(text, item))),
        songs([
            answer.as_ref().and_then(tidal_track),
            answer.as_ref().and_then(soundcloud_track),
            answer.as_ref().and_then(|answer| audiomack_track(answer, "up", Some("cover"))),
        ]),
        songs(std::iter::once(answer.as_ref().and_then(presto::album)).chain(presto_songs.into_iter().map(Some))),
        songs(musicians.into_iter().map(|musician| Some(presto::song(text, &[musician], Some(&composer))))),
        cell(Some(&without_entities(text)), text),
    ]
}

#[test]
fn every_service_reads_as_the_android_app_reads_it() -> std::io::Result<()> {
    compare("pages", answers)
}
