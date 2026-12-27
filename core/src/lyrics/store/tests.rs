//! What the scenes don't have: answers that are nearly right, each with one thing wrong.

use super::*;
use crate::lyrics::tests::{finder, web_with};
use serde_json::json;

/// A song in the store, by the artist of an ID.
fn song(title: &str, artist: &str, by: i64) -> Value {
    json!({
        "wrapperType": "track", "kind": "song", "trackId": 7, "trackName": title, "artistId": by, "artistName": artist,
        "trackTimeMillis": 200_000, "primaryGenreName": "Rock",
    })
}

/// `value` with `key` as `to`.
fn but(mut value: Value, key: &str, to: Value) -> Value {
    value[key] = to;
    value
}

fn results(found: &[Value]) -> Value {
    json!({"results": found})
}

fn namesake(id: i64, name: &str, genre: &str, is_profiled: bool) -> Value {
    let artist = json!({"artistId": id, "artistName": name, "primaryGenreName": genre});
    if is_profiled { but(artist, "amgArtistId", json!(5)) } else { artist }
}

#[test]
fn only_songs_of_the_title_played_say_who_first_had_it() {
    let playing = Song::new("Kite", "Lake Choir");
    let tie = ArtistTie::of(&playing);
    let found = [
        song("Kite", "Lake Choir", 1),
        but(song("Kite", "Lake Choir", 2), "wrapperType", json!("collection")),
        but(song("Kite", "Lake Choir", 3), "kind", json!("music-video")),
        but(song("Kite", "Lake Choir", 4), "trackId", json!(0)),
        but(song("Kite", "Lake Choir", 5), "trackName", json!(" ")),
        song("Kite", "Lake Choir", 6),
    ];
    let found: Vec<&Value> = found.iter().collect();
    tie.searched("Kite", &found, false);
    assert_eq!(tie.known().original, [1, 6]);
    // Under another title they say nothing, and once the song's found there's no tie.
    tie.searched("Boat", &found[..1], false);
    assert_eq!(tie.known().original, [1, 6]);
    tie.searched("Boat", &found, true);
    assert!(tie.known().original.is_empty());
}

#[test]
fn a_namesake_is_taken_for_the_one_playing_only_when_all_says_so() {
    let playing = Song::new("Kite", "Lake Choir");
    let taken = |playing: &Song, namesakes: &[Value], leaders: &[&str]| {
        let tie = ArtistTie::of(playing);
        let leaders: Vec<String> = leaders.iter().map(|genre| (*genre).to_string()).collect();
        tie.consider(&namesakes.iter().collect::<Vec<&Value>>(), &leaders);
        let known = tie.known();
        (known.candidate, known.namesakes.clone())
    };
    let jazz = namesake(1, "Lake Choir", "Jazz", true);
    let other = namesake(2, "Lake Choir", "Rock", false);
    assert_eq!(taken(&playing, &[jazz.clone(), other.clone()], &["Jazz", "Rock"]), (Some(1), vec![1, 2]));
    let none = (None, Vec::new());
    assert_eq!(taken(&playing, &[jazz.clone(), other.clone()], &["Rock"]), none);
    assert_eq!(taken(&playing, &[jazz.clone(), namesake(2, "Lake Choir", "Rock", true)], &["Jazz"]), none);
    assert_eq!(taken(&playing, &[namesake(1, "Lake Choir", "Rock", true)], &["Rock"]), none);
    assert_eq!(taken(&playing, &[namesake(1, "The Lake Choir Band", "Jazz", true)], &["Jazz"]), none);
    // Names of no letters are all the same.
    assert_eq!(taken(&Song::new("Kite", "!!!"), &[namesake(1, "???", "Jazz", true)], &["Jazz"]), none);
    assert_eq!(taken(&playing, &[namesake(0, "Lake Choir", "Jazz", true), other], &["Jazz"]).0, None);
}

#[test]
fn a_rival_leaves_no_one_to_ask_for_albums() {
    let playing = Song::new("Kite", "Lake Choir");
    let asked = |hits: &[Value]| {
        let tie = ArtistTie::of(&playing);
        *tie.known() = Known { original: vec![1], candidate: Some(1), namesakes: vec![1, 2], ..Known::default() };
        tie.check_rivals(hits.iter());
        tie.album_artist()
    };
    assert_eq!(asked(&[song("Kite", "Lake Choir", 1)]), Some(1));
    // Another of the name, whether by its ID or by how it's written; not someone else, or a song by no one the store knows.
    assert_eq!(asked(&[song("Kite", "L. Choir", 2)]), None);
    assert_eq!(asked(&[song("Kite", "Lake Choir", 3)]), None);
    assert_eq!(asked(&[song("Kite", "Someone Else", 3)]), Some(1));
    assert_eq!(asked(&[song("Kite", "Lake Choir", 0)]), Some(1));
    assert_eq!(asked(&[song("Kite", "Lake Choir", -1)]), Some(1));
}

#[test]
fn a_recording_the_store_has_no_id_for_isnt_found() {
    let playing = Song::new("Kite", "Lake Choir");
    for (id, is_found) in [(json!(7), true), (json!(0), false), (Value::Null, false)] {
        let web = web_with([("search Kite%20Lake%20Choir", results(&[but(song("Kite", "Lake Choir", 1), "trackId", id)]))]);
        assert_eq!(web.run(finder(&web).in_store(&playing, None)).is_some(), is_found);
    }
}

#[test]
fn an_artist_in_another_script_is_the_one_playing_unless_the_song_is_as_long_as_another() {
    let in_store = |length_ms: Option<u64>, said: Value| {
        let web = web_with([("search Kite%20Lake%20Choir", results(&[but(song("Kite", "湖の合唱団", 1), "trackTimeMillis", said)]))]);
        web.run(finder(&web).in_store(&Song { length_ms, ..Song::new("Kite", "Lake Choir") }, None)).map(|recording| recording.names.artist)
    };
    for (length_ms, is_theirs) in [(Some(203_000), true), (Some(203_001), false), (Some(260_000), false), (None, true)] {
        assert_eq!(in_store(length_ms, json!(200_000)).as_deref(), is_theirs.then_some("湖の合唱団"), "{length_ms:?}");
    }
    assert!(in_store(Some(200_000), Value::Null).is_some());
}

/// Two names in one script can be told apart, so one as long as the song isn't the other's.
#[test]
fn the_artist_playing_is_the_one_of_their_name() {
    let in_store = |playing: &str, listed: &[&str]| {
        let songs: Vec<Value> = listed.iter().map(|artist| but(song("春", artist, 1), "trackTimeMillis", json!(200_000))).collect();
        let web = web_with([("search", results(&songs))]);
        let playing = Song { length_ms: Some(200_000), ..Song::new("春", playing) };
        web.run(finder(&web).in_store(&playing, None)).map(|recording| recording.names.artist)
    };
    for (playing, listed, theirs) in [
        ("田中太郎", &["山田花子", "田中太郎"][..], Some("田中太郎")),
        ("田中太郎", &["Hanako", "田中太郎"], Some("田中太郎")),
        ("田中太郎", &["山田花子", "Taro"], Some("Taro")),
        ("田中太郎", &["山田花子"], None),
        ("田中太郎", &["ハナコ"], Some("ハナコ")),
        ("Taro", &["Hanako", "山田花子", "Taro"], Some("Taro")),
        ("Taro", &["Hanako", "山田花子"], Some("山田花子")),
        ("Taro", &["Hanako"], None),
    ] {
        assert_eq!(in_store(playing, listed).as_deref(), theirs, "{playing}: {listed:?}");
    }
}

#[test]
fn another_title_is_the_songs_only_when_its_own_store_has_it_so() {
    let playing = Song { length_ms: Some(200_000), ..Song::new("체포하겠어", "사운드베리 시어터") };
    let here = results(&[song("You're Under Arrest", "Soundberry Theater", 1)]);
    for (title, artist, is_it) in [
        ("체포하겠어", "사운드베리 시어터", true),
        ("체포하겠어", "다른 사람", false),
        ("다른 노래", "사운드베리 시어터", false),
        ("다른 노래", "다른 사람", false),
    ] {
        let web = web_with([("search country=us", here.clone()), ("lookup country=KR id=7", results(&[song(title, artist, 1)]))]);
        let named = web.run(finder(&web).in_store(&playing, None)).map(|recording| recording.names.title);
        assert_eq!(named.as_deref(), is_it.then_some("You're Under Arrest"), "{title} {artist}");
    }
    let web = web_with([("search country=us", here)]);
    assert!(web.run(finder(&web).in_store(&playing, None)).is_none());
}

#[test]
fn a_songs_own_names_are_both_there_and_not_the_ones_given() {
    let playing = Song::new("Kite", "Lake Choir");
    let own = |title: &str, artist: &str| {
        let web = web_with([("lookup country=jp id=7", results(&[song(title, artist, 1)]))]);
        web.run(finder(&web).own_names(&playing, 7)).map(|song| (song.title, song.artist))
    };
    assert_eq!(own(" 凧 ", "湖の合唱団"), Some(("凧".to_string(), "湖の合唱団".to_string())));
    assert_eq!(own("凧", "Lake Choir"), Some(("凧".to_string(), "Lake Choir".to_string())));
    assert_eq!(own("Kite", "Lake Choir"), None);
    assert_eq!(own("凧", " "), None);
    assert_eq!(own(" ", "湖の合唱団"), None);
}

#[test]
fn songs_of_the_name_tell_who_may_be_a_rival() {
    let cover = Song::new("Kite (Cover)", "Lake Choir");
    let hits = |title: &str, named: &str| {
        let web = web_with([("search term=Kite", results(&[song(named, "Lake Choir", 4)]))]);
        let tie = ArtistTie::of(&cover);
        web.run(finder(&web).first_singer(title, &cover, &Look::default(), &tie));
        tie.known().hits.len()
    };
    assert_eq!(hits("Kite", "Kite"), 1);
    // Under the title as played too.
    assert_eq!(hits("Kite", "Kite (Cover)"), 1);
    assert_eq!(hits("Kite", "Boat"), 0);
}

#[test]
fn a_movements_index_is_written_the_other_way() {
    let other_way = |index: &str| with_movement_the_other_way(&format!("Fake Piece: {index}. Allegro"));
    for (index, other) in [("4", "IV"), ("xi", "11"), ("39", "XXXIX")] {
        assert_eq!(other_way(index), Some(format!("Fake Piece: {other}. Allegro")));
    }
    for index in ["40", "0", "01", "IIII", "1𝟙", "𝟙1", "٣"] {
        assert_eq!(other_way(index), None, "{index}");
    }
}

#[test]
fn a_songs_first_singer_has_most_of_its_name() {
    let cover = Song::new("Kite", "Lake Choir");
    let first = |sung: &[(&str, &str, usize)]| {
        let songs = sung.iter().flat_map(|(title, artist, times)| std::iter::repeat_n(song(title, artist, 1), *times));
        FirstSinger::of(&songs.collect::<Vec<Value>>(), "Kite", &cover).map(|singer| (singer.artist, singer.is_far_ahead))
    };
    let someone = |is_far_ahead: bool| Some(("Someone".to_string(), is_far_ahead));
    assert_eq!(first(&[("Kite", "Another", 1), ("Kite", "Someone", 5)]), someone(true));
    assert_eq!(first(&[("Kite", "Another", 2), ("Kite", "Someone", 6)]), someone(true));
    assert_eq!(first(&[("Kite", "Another", 2), ("Kite", "Someone", 5)]), someone(false));
    assert_eq!(first(&[("Kite", "Someone", 4)]), None);
    // Songs of another name don't count, nor the singer's own or no one's.
    assert_eq!(first(&[("Kite", "Someone", 4), ("Boat", "Someone", 1)]), None);
    assert_eq!(first(&[("Kite", "Lake Choir", 9), ("Kite (Live)", "Someone", 5)]), someone(true));
    assert_eq!(first(&[("Kite", " ", 5)]), None);
}

#[test]
fn an_artist_has_no_words_when_most_of_two_albums_or_more_havent() {
    let album = |id: i64, genre: &str| {
        json!({
            "wrapperType": "collection", "collectionType": "Album", "collectionId": id, "artistId": 9, "trackCount": 8,
            "primaryGenreName": genre,
        })
    };
    let has_none = |albums: &[Value]| {
        let web = web_with([("lookup id=9 entity=album", results(albums))]);
        web.run(finder(&web).has_wordless_albums(9))
    };
    let jazz: Vec<Value> = (1..=3).map(|id| album(id, "Jazz")).collect();
    let rock = |ids: std::ops::Range<i64>| ids.map(|id| album(id, "Rock")).collect::<Vec<Value>>();
    assert!(has_none(&jazz[..2]));
    assert!(!has_none(&jazz[..1]));
    assert!(has_none(&[jazz.clone(), rock(4..6)].concat()));
    assert!(!has_none(&[jazz.clone(), rock(4..7)].concat()));
    // Not an album listed twice, a single, one by another artist, or one with no ID.
    assert!(!has_none(&[jazz[0].clone(), jazz[0].clone()]));
    assert!(!has_none(&[jazz[0].clone(), but(jazz[1].clone(), "trackCount", json!(1))]));
    assert!(!has_none(&[jazz[0].clone(), but(jazz[1].clone(), "artistId", json!(8))]));
    assert!(!has_none(&[jazz[0].clone(), but(jazz[1].clone(), "collectionId", json!(0))]));
}
