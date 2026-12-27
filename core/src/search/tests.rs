use super::*;
use crate::replay::{Replay, answer};
use crate::web_access::{Answer, Trouble, Waiting};
use serde_json::json;

/// Someone who knows how one Chinese song is said.
struct Speaker;

impl Guide for Speaker {
    fn pick<'a>(&'a self, _: &'a Song, _: &'a [String], _: bool) -> Waiting<'a, Option<usize>> {
        Box::pin(std::future::ready(None))
    }

    fn reads_chinese(&self) -> bool {
        true
    }

    fn pinyin(&self, text: &str) -> Option<String> {
        match text {
            "晴天" => Some("qíng tiān".to_string()),
            "七里香" => Some("qī lǐ xiāng".to_string()),
            "…" => Some("…".to_string()),
            _ => None,
        }
    }
}

/// Someone who knows no Chinese.
struct Foreigner;

impl Guide for Foreigner {
    fn pick<'a>(&'a self, _: &'a Song, _: &'a [String], _: bool) -> Waiting<'a, Option<usize>> {
        Box::pin(std::future::ready(None))
    }
}

const NOTHING: &str = r#"{"results":[],"data":[]}"#;

fn searched(web: &Arc<Replay>, country: &str, typed: &str) -> Result<Vec<Song>, Failure> {
    web.run(Searcher::new(web.clone(), Arc::new(Speaker), country).search(typed))
}

fn found_by(web: &Arc<Replay>, country: &str, typed: &str) -> Vec<Song> {
    searched(web, country, typed).unwrap_or_default()
}

type Said = Result<Answer, Trouble>;

/// Deezer's answer, then Apple's.
fn stores(deezer: impl Into<String>, apple: impl Into<String>) -> Arc<Replay> {
    let (deezer, apple) = (deezer.into(), apple.into());
    Replay::answering(0, move |asked| {
        let body = if !asked.url.starts_with("https://itunes.apple.com/") {
            &deezer
        } else if asked.url.ends_with("country=HK") {
            NOTHING
        } else {
            &apple
        };
        answer(200, body, &[])
    })
}

fn found(deezer: &str, apple: &str, typed: &str) -> Vec<Song> {
    found_by(&stores(deezer, apple), "AR", typed)
}

/// Rows of Deezer's in this order, an earlier one played more.
fn rows(songs: &[(&str, &str)]) -> String {
    let row = |(at, (title, artist)): (usize, &(&str, &str))| json!({"title": title, "rank": 100 - at, "artist": {"name": artist}});
    json!({"data": songs.iter().enumerate().map(row).collect::<Vec<_>>()}).to_string()
}

fn names(songs: &[Song]) -> Vec<(&str, &str)> {
    songs.iter().map(|song| (song.title.as_str(), song.artist.as_str())).collect()
}

fn check(typed: &str, listed: &[(&str, &str)], wanted: &[(&str, &str)]) {
    assert_eq!(names(&found(&rows(listed), NOTHING, typed)), wanted, "{typed}");
}

/// The artist's own song, listed after another, leads it.
fn check_leads(typed: &str, song: (&str, &str), ahead: (&str, &str)) {
    check(typed, &[ahead, song], &[song, ahead]);
}

fn titles(songs: &[Song]) -> Vec<&str> {
    songs.iter().map(|song| song.title.as_str()).collect()
}

#[test]
fn an_answer_without_its_list_isnt_an_empty_one() {
    let song = json!({"results": [{"trackName": "Song", "artistName": "Band"}]}).to_string();
    for (deezer, apple) in [("{}", "{}"), (r#"{"data":"none"}"#, r#"{"results":null}"#), ("<html>", "{}")] {
        assert_eq!(searched(&stores(deezer, apple), "AR", "Song"), Err(Failure::ServiceUnavailable), "{deezer} and {apple}");
        // One service that answers is enough.
        assert_eq!(names(&found(deezer, &song, "Song")), [("Song", "Band")], "{deezer}");
        assert_eq!(names(&found(&rows(&[("Song", "Band")]), apple, "Song")), [("Song", "Band")], "{apple}");
        assert_eq!(searched(&stores(NOTHING, apple), "AR", "Song"), Ok(vec![]), "{apple}");
    }
}

#[test]
fn a_song_is_found_with_its_own_link_and_cover() {
    let deezer = json!({"data": [{"title": "Dakare Ni Kita Onna", "link": "https://www.deezer.com/track/608098722",
        "artist": {"name": " Kingo Hamada "}, "album": {"cover_big": "https://cdn/1.jpg", "title": "Midnight Cruisin'"}, "duration": 257}]});
    let web = stores(deezer.to_string(), NOTHING);
    let wanted = Song {
        url: Some("https://www.deezer.com/track/608098722".to_string()),
        artwork: Some("https://cdn/1.jpg".to_string()),
        album: Some("Midnight Cruisin'".to_string()),
        length_ms: Some(257_000),
        ..Song::new("Dakare Ni Kita Onna", "Kingo Hamada")
    };
    assert_eq!(found_by(&web, "AR", " Dakare Ni Kita Onna "), [wanted]);
    let asked: Vec<String> = web.asked().into_iter().map(|(_, asked)| asked.url).collect();
    assert_eq!(
        asked,
        [
            "https://api.deezer.com/search/track?q=Dakare%20Ni%20Kita%20Onna&limit=20",
            "https://itunes.apple.com/search?term=Dakare%20Ni%20Kita%20Onna&entity=song&limit=20&country=AR",
            "https://itunes.apple.com/search?term=Dakare%20Ni%20Kita%20Onna&entity=song&limit=20&country=HK",
        ]
    );
    // No store is asked of when the country is unknown.
    let web = stores(NOTHING, NOTHING);
    assert_eq!(found_by(&web, "", "Song"), []);
    assert!(web.asked().iter().any(|(_, asked)| asked.url == "https://itunes.apple.com/search?term=Song&entity=song&limit=20"));
}

#[test]
fn hong_kong_is_only_asked_when_what_it_says_can_be_read() {
    let web = stores(NOTHING, NOTHING);
    assert_eq!(web.run(Searcher::new(web.clone(), Arc::new(Foreigner), "AR").search("qing tian")), Ok(Vec::new()));
    assert!(web.asked().iter().all(|(_, asked)| !asked.url.ends_with("country=HK")));
}

#[test]
fn apple_adds_what_deezer_does_not_have() {
    let apple = r#"{"results":[{"trackName":"Love Me Do","artistName":"The Beatles","trackViewUrl":"https://music.apple.com/us/song/1"},
        {"trackName":"Yesterday","artistName":"The Beatles","trackViewUrl":"https://music.apple.com/us/song/2","artworkUrl100":"https://is1/c.jpg",
        "collectionName":"Help! (Remastered)","trackTimeMillis":125000}]}"#;
    let songs = found(&rows(&[("Love me do", "Beatles"), ("Love Me Do", "The Beatles")]), apple, "Love Me Do");
    assert_eq!(names(&songs), [("Love me do", "Beatles"), ("Love Me Do", "The Beatles"), ("Yesterday", "The Beatles")]);
    // The same song from both is one, and Deezer's comes first.
    assert_eq!(songs[1].url, None);
    assert_eq!(
        (songs[2].url.as_deref(), songs[2].artwork.as_deref()),
        (Some("https://music.apple.com/us/song/2"), Some("https://is1/c.jpg"))
    );
    // Its album and length tell the recording in another store.
    assert_eq!((songs[2].album.as_deref(), songs[2].length_ms), (Some("Help! (Remastered)"), Some(125_000)));
    assert_eq!((songs[1].album.as_deref(), songs[1].length_ms), (None, None));
    assert_eq!(titles(&found("{}", apple, "Love Me Do")), ["Love Me Do", "Yesterday"]);
    // Names of signs alone have no letters to tell them apart.
    let signs = [("♪", "Band"), ("★", "Band"), ("♪", "!!!"), ("♪", "???")];
    check("Band", &[&signs[..], &signs[..1]].concat(), &signs);
}

#[test]
fn a_chinese_song_typed_as_it_is_said_is_found() {
    let hong_kong = r#"{"results":[{"trackName":"七里香","artistName":"周杰倫"},{"trackName":"晴天","artistName":"周杰倫"},
        {"trackName":"…","artistName":"周杰倫"},{"trackName":"Qing Tian","artistName":"Someone"}]}"#;
    let web = || Replay::answering(0, move |asked| answer(200, if asked.url.ends_with("country=HK") { hong_kong } else { NOTHING }, &[]));
    assert_eq!(names(&found_by(&web(), "AR", "qing tian jay chou\u{7f}")), [("晴天", "周杰倫")]);
    // Typed in Chinese, there's no pinyin to look it up by.
    let web = web();
    assert_eq!(found_by(&web, "AR", "晴天"), []);
    assert_eq!(web.asked().len(), 2);
    // It leads even the artist typed.
    let web = Replay::answering(0, move |asked| {
        let deezer = rows(&[("Song", "Jay Chou"), ("稻香", "Jay Chou")]);
        answer(
            200,
            if asked.url.ends_with("country=HK") {
                hong_kong
            } else if asked.url.contains("deezer") {
                &deezer
            } else {
                NOTHING
            },
            &[],
        )
    });
    assert_eq!(names(&found_by(&web, "AR", "qing tian jay chou")), [("晴天", "周杰倫"), ("稻香", "Jay Chou"), ("Song", "Jay Chou")]);
}

#[test]
fn a_song_comes_before_a_cover_named_just_like_it() {
    let row = |title: &str, rank: u64, artist: &str| json!({"title": title, "rank": rank, "artist": {"name": artist}});
    let deezer = json!({"data": [
        row("Quevedo BZRP Music Sessions, Vol. 52", 39_919, "Carlos Ro Violin"),
        row("Shakira: Bzrp Music Sessions, Vol. 53", 900_000, "Bizarrap"),
        row("Quevedo: Bzrp Music Sessions, Vol. 52/66", 764_325, "Bizarrap"),
    ]});
    let wanted =
        ["Quevedo: Bzrp Music Sessions, Vol. 52/66", "Quevedo BZRP Music Sessions, Vol. 52", "Shakira: Bzrp Music Sessions, Vol. 53"];
    assert_eq!(titles(&found(&deezer.to_string(), NOTHING, "Quevedo Bzrp Music Sessions Vol 52")), wanted);
}

#[test]
fn only_whole_rows_are_songs() {
    let web = stores(NOTHING, NOTHING);
    assert_eq!((searched(&web, "AR", "   "), web.asked().len()), (Ok(Vec::new()), 0));
    let deezer = r#"{"data":[null,"x",7,{"title":"No artist"},{"title":"","artist":{"name":"Band"}},{"title":"Blank","artist":{"name":" "}},
        {"title":"Odd artist","artist":"Band"},{"title":"Whole","artist":{"name":"Band"},"album":"none","link":""}]}"#;
    assert_eq!(found(deezer, r#"["not","an","object"]"#, " Whole ! "), [Song::new("Whole", "Band")]);
    let apple = r#"{"results":[1,"two",{"trackName":"","artistName":"Band"},{"trackName":"Song","artistName":""},{"trackName":"Whole","artistName":"Band"}]}"#;
    assert_eq!(found(r#"{"data":"none"}"#, apple, "Whole"), [Song::new("Whole", "Band")]);
    assert!(found("<html>Error</html>", "", "Whole").is_empty());
    // Its version in brackets, as other services write it.
    let version = r#"{"data":[{"title":"Matador Remasterizado 2008","title_short":"Matador","title_version":"Remasterizado 2008","artist":{"name":"Los Fabulosos Cadillacs"}}]}"#;
    assert_eq!(titles(&found(version, NOTHING, "Matador")), ["Matador (Remasterizado 2008)"]);
}

#[test]
fn a_service_that_does_not_answer_costs_only_its_part() {
    let song =
        r#"{"results":[{"trackName":"Yesterday","artistName":"The Beatles"}],"data":[{"title":"Help!","artist":{"name":"The Beatles"}}]}"#;
    let but = |silent: &'static str, said: fn(&str) -> Said| {
        Replay::answering(0, move |asked| if asked.url.contains(silent) { said(song) } else { answer(200, song, &[]) })
    };
    for said in [|_: &str| Err(Trouble::Network), |song: &str| answer(503, song, &[])] {
        assert_eq!(titles(&found_by(&but("deezer", said), "AR", "Beatles")), ["Yesterday"]);
        assert_eq!(titles(&found_by(&but("apple", said), "AR", "Beatles")), ["Help!"]);
    }
}

#[test]
fn a_song_no_one_was_asked_of_isnt_said_to_be_nowhere() {
    let both = |deezer: Said, apple: Said| {
        let web = Replay::answering(0, move |asked| if asked.url.contains("deezer") { deezer.clone() } else { apple.clone() });
        searched(&web, "", "Beatles")
    };
    let (silent, refused, none) = (|| Err(Trouble::Network), || answer(403, NOTHING, &[]), || answer(200, NOTHING, &[]));
    assert_eq!(searched(&Replay::silent(), "AR", "Beatles"), Err(Failure::Network));
    assert_eq!(both(silent(), silent()), Err(Failure::Network));
    assert_eq!(both(refused(), silent()), Err(Failure::ServiceUnavailable));
    assert_eq!(both(answer(200, "<html>Error</html>", &[]), refused()), Err(Failure::ServiceUnavailable));
    let quota = r#"{"error":{"type":"Exception","message":"Quota limit exceeded","code":4}}"#;
    assert_eq!(both(answer(200, quota, &[]), silent()), Err(Failure::RateLimited));
    // One of them saying it has none is enough.
    assert_eq!((both(none(), silent()), both(silent(), none())), (Ok(Vec::new()), Ok(Vec::new())));
    // A song found by how it's said is found all the same.
    let web = Replay::answering(0, |asked| {
        let is_hong_kong = asked.url.ends_with("country=HK");
        if is_hong_kong {
            answer(200, r#"{"results":[{"trackName":"晴天","artistName":"周杰倫"}]}"#, &[])
        } else {
            Err(Trouble::Network)
        }
    });
    assert_eq!(searched(&web, "AR", "qing tian"), Ok(vec![Song::new("晴天", "周杰倫")]));
}

#[test]
fn the_artists_song_leads_karaoke_and_covers() {
    let apple =
        r#"{"results":[{"trackName":"Lemon","artistName":"Kenshi Yonezu"},{"trackName":"Paper Flower","artistName":"Kenshi Yonezu"}]}"#;
    let deezer = [
        ("Lemon Key+2(原曲歌手:米津玄師)[ガイド無しカラオケ]", "歌っちゃ王"),
        ("Lemon (Piano Version)", "Piano Echoes"),
        ("Lemon (オルゴール)", "angel music box"),
        ("Lemon (米津玄師)", "コロムビアオルゴール"),
    ];
    let wanted = [("Lemon", "Kenshi Yonezu"), ("Paper Flower", "Kenshi Yonezu"), deezer[0], deezer[3], deezer[1], deezer[2]];
    assert_eq!(names(&found(&rows(&deezer), apple, "Lemon 米津玄師")), wanted);
    for (typed, song, ahead) in [
        ("Song", ("Song", "Artist"), ("Song (Piano Version)", "Piano Echoes")),
        ("Song", ("Song", "Artist"), ("Song (In the Style of Artist)", "Cover Band")),
        ("Song", ("Song", "Artist"), ("Song Originally Performed By Artist", "Cover Band")),
        ("Song", ("Song", "Artist"), ("Song originally by Artist", "Cover Band")),
        ("Song", ("Song", "Artist"), ("Song (原曲歌手:誰か)", "Artist")),
        ("花束を君に", ("花束を君に", "宇多田ヒカル"), ("花束を君に (宇多田ヒカル)", "コロムビアオルゴール")),
        ("粉雪", ("粉雪", "レミオロメン"), ("粉雪（オルゴール）", "Band")),
        ("Lemon", ("Lemon", "Kenshi Yonezu"), ("Lemon", "Columbia Music Box")),
        ("Song", ("Song", "Artist"), ("Song KARAOKE guide", "Band")),
        ("粉雪", ("粉雪", "レミオロメン"), ("粉雪", "Orgel Sound")),
        ("Группа крови", ("Группа крови", "Кино"), ("Группа крови караоке", "Кино")),
        ("노래", ("노래", "아이유"), ("노래（노래방）", "아이유")),
        ("노래", ("노래", "아이유"), ("노래（커버）", "아이유")),
        ("Song", ("Song", "Artist"), ("Song +3Key", "Band")),
        ("Song", ("Song", "Artist"), ("Song Key-1", "Band")),
        ("チェリー", ("チェリー", "スピッツ"), ("チェリー REMAKE", "Yuzu")),
        ("Song", ("Song", "Artist"), ("Song [2 pianos version]", "Pianist")),
        ("Song", ("Song", "Artist"), ("Song (Two Guitars)", "Duo")),
    ] {
        check_leads(typed, song, ahead);
    }
    // A song whose whole name is one of those words is a song.
    for name in ["Karaoke", "Remake"] {
        check(name, &[(name, "Artist"), ("Other", "Artist")], &[(name, "Artist"), ("Other", "Artist")]);
    }
}

#[test]
fn the_artist_typed_leads_a_cover_that_spells_out_a_name_in_another_script() {
    let pianist = ("YOASOBI - Racing Into The Night - 夜に駆ける - Yoru Ni Kakeru [2 pianos version]", "KayThePianist");
    let (other, song, idol) = (("Racing into the Night [Yoru Ni Kaeru]", "Vangakuz"), ("夜に駆ける", "YOASOBI"), ("Idol", "YOASOBI"));
    check("Yoru ni Kakeru YOASOBI", &[pianist, other, song, idol], &[song, other, idol, pianist]);
    for (typed, listed, wanted) in [
        // A cover named "Song - Artist" isn't a song named what was typed: its name is the song's.
        (
            "Yoru ni Kakeru YOASOBI",
            [("Yoru Ni Kakeru - YOASOBI", "Cover Artist"), song],
            [song, ("Yoru Ni Kakeru - YOASOBI", "Cover Artist")],
        ),
        // "The" needn't be typed.
        (
            "Ue o Muite Arukou Peanuts",
            [("Ue o Muite Arukou", "Cover Band"), ("上を向いて歩こう", "The Peanuts")],
            [("上を向いて歩こう", "The Peanuts"), ("Ue o Muite Arukou", "Cover Band")],
        ),
        // Half an artist's name isn't the artist, and one written with no letters isn't named by any search.
        ("Lemon Kenshi", [("Lemon", "Cover Band"), ("レモン", "Kenshi Yonezu")], [("Lemon", "Cover Band"), ("レモン", "Kenshi Yonezu")]),
        ("Song Thing", [("Song", "Someone"), ("歌", "…")], [("Song", "Someone"), ("歌", "…")]),
        // The artist's own music box is still another recording.
        (
            "Yoru ni Kakeru YOASOBI",
            [("Yoru ni Kakeru", "Someone"), ("夜に駆ける（オルゴール）", "YOASOBI")],
            [("Yoru ni Kakeru", "Someone"), ("夜に駆ける（オルゴール）", "YOASOBI")],
        ),
        // "Heart" is a band, but "Heart of Glass" is Blondie's, its tag aside too.
        (
            "Heart of Glass",
            [("Heart of Glass", "Blondie"), ("ハート・オブ・グラス", "Heart")],
            [("Heart of Glass", "Blondie"), ("ハート・オブ・グラス", "Heart")],
        ),
        (
            "Heart of Glass",
            [("Heart Of Glass (Single Version / Remastered)", "Blondie"), ("ハート・オブ・グラス", "Heart")],
            [("Heart Of Glass (Single Version / Remastered)", "Blondie"), ("ハート・オブ・グラス", "Heart")],
        ),
        // Not in another order: "Glass of Heart" is a song by Heart, called that in Japanese.
        ("Glass of Heart", [("Of Heart Glass", "Band"), ("ガラスの心", "Heart")], [("ガラスの心", "Heart"), ("Of Heart Glass", "Band")]),
        // Nor does a song of theirs whose name has none of the rest of what was typed.
        ("Heart Glass", [("Glass", "Cover Band"), ("Alone", "Heart")], [("Glass", "Cover Band"), ("Alone", "Heart")]),
        // An artist of two words, typed in full.
        (
            "Kanden Kenshi Yonezu",
            [("Kanden Kenshi", "Band"), ("感電", "Kenshi Yonezu")],
            [("感電", "Kenshi Yonezu"), ("Kanden Kenshi", "Band")],
        ),
    ] {
        check(typed, &listed, &wanted);
    }
    // A karaoke named just as typed is no reason to think the song was named in Latin letters.
    let (karaoke, cover) = (("Yoru ni Kakeru YOASOBI (Karaoke)", "Sing King"), ("Yoru Ni Kakeru", "Cover Band"));
    check("Yoru ni Kakeru YOASOBI", &[karaoke, cover, song], &[song, cover, karaoke]);
    let (theirs, other, cover) = (("Love Me Do", "The Beatles"), ("Can't Buy Me Love", "The Beatles"), ("Love Me Do", "BPC"));
    check("Love Me Do Beatles", &[theirs, cover, other], &[theirs, cover, other]);
    check("Idol YOASOBI", &[("Idol", "Cover Band"), idol, song], &[idol, song, ("Idol", "Cover Band")]);
    check("YOASOBI", &[("Yoasobi Night", "Band"), idol, song], &[idol, song, ("Yoasobi Night", "Band")]);
}
