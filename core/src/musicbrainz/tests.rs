use super::*;
use crate::kept::tests::Paper;
use crate::replay::{Replay, answer};
use crate::web::{address, query};
use crate::web_access::within;
use futures_util::future::join;
use std::collections::VecDeque;

type Said = Result<Answer, Trouble>;

/// Monday, 21 October 2030, 07:28:00.
const DAY: u64 = 1_918_798_080_000;
const LOVE: &str = "https://open.spotify.com/artist/3Q6OOkfssqoMSTtl11J5Uk";
const LOVES_ID: &str = "34ec9a8d-c65b-48fd-bcdd-aad2f72fdb47";

fn asker(web: &Arc<Replay>) -> MusicBrainz {
    MusicBrainz::new(web.clone(), "2.3.3", None)
}

fn json(value: &Value) -> Said {
    answer(200, &value.to_string(), &[])
}

fn busy(retry_after: &str) -> Said {
    answer(503, r#"{"error":"Your requests are exceeding the allowable rate limit."}"#, &[("Retry-After", retry_after)])
}

/// Each of `first` in turn, then `rest` for all after them.
fn first_then(
    first: Vec<Said>,
    rest: impl Fn(&Request) -> Said + Send + Sync + 'static,
) -> impl Fn(&Request) -> Said + Send + Sync + 'static {
    let first = Mutex::new(VecDeque::from(first));
    move |request| first.lock().unwrap_or_else(PoisonError::into_inner).pop_front().unwrap_or_else(|| rest(request))
}

fn asked_for(request: &Request, name: &str) -> Option<String> {
    query(&address(&request.url)?, name)
}

fn asks(request: &Request, path: &str) -> bool {
    request.url.starts_with(&format!("{API}/{path}?"))
}

/// Artists by name, each an ID to their name, and one link of the one with an ID.
fn knowing(artists: &'static [(&str, &str)], page: &'static str) -> impl Fn(&Request) -> Said + Send + Sync + 'static {
    move |request| {
        if asks(request, "artist") {
            return json(&json!({"artists": artists.iter().map(|(id, name)| json!({"id": id, "name": name})).collect::<Vec<_>>()}));
        }
        json(&json!({"relations": [{"url": {"resource": "https://www.instagram.com/stellalefty/"}}, {"url": {"resource": page}}]}))
    }
}

/// The page of the band Love, and the band's recordings.
fn love_page() -> Value {
    json!({"resource": LOVE, "relations": [{"type": "free streaming", "ended": false, "artist": {"id": LOVES_ID, "name": "Love"}}]})
}

fn by(artists: &[&str]) -> Value {
    artists.iter().map(|id| json!({"artist": {"id": id}})).collect()
}

fn linking(page: Value, recordings: Value) -> impl Fn(&Request) -> Said + Send + Sync + 'static {
    move |request| json(if asks(request, "url") { &page } else { &recordings })
}

fn loves_recordings() -> Value {
    json!({"recordings": [
        {"artist-credit": by(&[LOVES_ID]), "isrcs": [" USEE10180966 ", ""]},
        {"artist-credit": by(&[LOVES_ID]), "isrcs": ["USEE10180966", "USEE10180954"]},
        {"artist-credit": by(&[LOVES_ID, "arthur-lee"]), "isrcs": ["WITHGUEST"]},
        {"artist-credit": by(&["arthur-lee"]), "isrcs": ["ANOTHERS"]},
        {"artist-credit": by(&[LOVES_ID])},
    ]})
}

fn love() -> Result<Link, Trouble> {
    link_for(LOVE).ok_or(Trouble::Unreadable)
}

fn loves_codes() -> LinkedArtist {
    LinkedArtist { name: "Love".to_string(), isrcs: vec!["USEE10180966".to_string(), "USEE10180954".to_string()] }
}

#[test]
fn an_artists_page_gives_the_codes_of_the_one_artist_it_is_linked_to() -> Result<(), Trouble> {
    let web = Replay::answering(DAY, linking(love_page(), loves_recordings()));
    let paper = Arc::new(Paper::default());
    let launched = || MusicBrainz::new(web.clone(), "2.3.3", Some(paper.clone()));
    let love = love()?;
    assert_eq!(web.run(launched().linked_artist(&love)), Ok(Some(loves_codes())));
    let asked = web.asked();
    let [(0, page), (GAP_MS, recordings)] = &asked.iter().map(|(at, asked)| (at - DAY, asked)).collect::<Vec<_>>()[..] else {
        panic!("{asked:?}")
    };
    assert_eq!((asked_for(page, "resource").as_deref(), asked_for(page, "inc").as_deref()), (Some(LOVE), Some("artist-rels")));
    assert_eq!(asked_for(recordings, "query"), Some(format!("arid:{LOVES_ID} AND isrc:*")));
    assert_eq!(asked_for(recordings, "limit").as_deref(), Some("10"));
    // It says who is asking, with a way to be told about a problem.
    let headers = [("User-Agent", "Crosstune/2.3.3 (https://github.com/astrovm/crosstune)"), ("Accept", "application/json")];
    assert_eq!(page.headers, headers.map(|(name, value)| (name.to_string(), value.to_string())));
    // Kept, also after the app starts again.
    assert_eq!(web.run(launched().linked_artist(&love)), Ok(Some(loves_codes())));
    assert_eq!(web.asked(), []);
    Ok(())
}

#[test]
fn a_list_of_pages_gives_the_one_artist_they_share() -> Result<(), Trouble> {
    let web = Replay::answering(DAY, linking(json!({"urls": [love_page(), love_page()]}), loves_recordings()));
    assert_eq!(web.run(asker(&web).linked_artist(&love()?)), Ok(Some(loves_codes())));
    Ok(())
}

#[test]
fn only_an_artists_own_page_names_them() -> Result<(), Trouble> {
    let love = love()?;
    let with = |change: &[(&str, Value)]| {
        let mut page = love_page();
        for (key, value) in change {
            page["relations"][0][key] = value.clone();
        }
        page
    };
    let mut two = love_page();
    if let Some(relations) = two["relations"].as_array_mut() {
        relations.push(json!({"type": "free streaming", "artist": {"id": "another", "name": "Love"}}));
        relations.push(json!({"type": "free streaming", "artist": {"id": LOVES_ID, "name": "Love"}}));
    }
    for page in [
        json!({"urls": []}),
        two,
        with(&[("artist", json!({"id": " "}))]),
        with(&[("type", "fanpage".into())]),
        with(&[("ended", true.into())]),
    ] {
        let web = Replay::answering(DAY, linking(page.clone(), loves_recordings()));
        let paper = Arc::new(Paper::default());
        let asker = MusicBrainz::new(web.clone(), "2.3.3", Some(paper.clone()));
        // Not kept: the page may be linked later.
        for _ in 0..2 {
            assert_eq!(web.run(asker.linked_artist(&love)), Ok(None), "{page}");
            assert_eq!(web.asked().len(), 1, "{page}");
        }
        assert_eq!(paper.take(), None);
    }
    for kind in PAGE_KINDS {
        let web = Replay::answering(DAY, linking(with(&[("type", kind.into())]), loves_recordings()));
        assert_eq!(web.run(asker(&web).linked_artist(&love)), Ok(Some(loves_codes())), "{kind}");
    }
    let none = Replay::answering(DAY, linking(love_page(), json!({"recordings": []})));
    assert_eq!(none.run(asker(&none).linked_artist(&love)), Ok(None));
    Ok(())
}

#[test]
fn an_artist_is_asked_about_under_each_address_they_may_be_kept_under() {
    let link = |service, id: &str, region: Option<&str>| Link {
        service,
        item: ItemType::Artist,
        id: id.to_string(),
        url: String::new(),
        region: region.map(str::to_string),
        frontend_url: None,
        frontend: None,
    };
    let apple = |stores: &[&str]| -> Vec<String> {
        let pages =
            |store: &&str| [format!("https://music.apple.com/{store}/artist/7"), format!("https://itunes.apple.com/{store}/artist/id7")];
        stores.iter().flat_map(pages).collect()
    };
    for (region, stores) in
        [(Some("ar"), &["ar", "us", "gb"][..]), (Some("gb"), &["gb", "us"]), (Some("us"), &["us", "gb"]), (None, &["us", "gb"])]
    {
        assert_eq!(artist_pages(&link(Service::AppleMusic, "7", region)), apple(stores), "{region:?}");
    }
    let channel = "UCs1lMnTZ5QWnvlSGSaeod2g";
    let youtube = [format!("https://music.youtube.com/channel/{channel}"), format!("https://www.youtube.com/channel/{channel}")];
    assert_eq!(artist_pages(&link(Service::YoutubeMusic, channel, None)), youtube);
    let web = Replay::answering(DAY, |_| Err(Trouble::Network));
    assert_eq!(web.run(asker(&web).linked_artist(&link(Service::Soundcloud, "love", None))), Ok(None));
    assert_eq!(web.asked(), []);
}

#[test]
fn when_it_cant_say_whose_a_page_is_theres_no_answer() -> Result<(), Trouble> {
    let love = love()?;
    let page = |said: Said| first_then(vec![said], |_| json(&json!({})));
    let recordings = |said: Said| first_then(vec![json(&love_page()), said], |_| json(&json!({})));
    for (web, trouble) in [
        (Replay::answering(DAY, page(Err(Trouble::Network))), Trouble::Network),
        (Replay::answering(DAY, page(answer(200, "<html>Sign in</html>", &[]))), Trouble::Unreadable),
        (Replay::answering(DAY, page(answer(200, "[]", &[]))), Trouble::Unreadable),
        (Replay::answering(DAY, page(answer(429, "", &[]))), Trouble::Refused(429)),
        // None is "none" only for a page looked up.
        (Replay::answering(DAY, recordings(answer(404, "{}", &[]))), Trouble::Refused(404)),
        (Replay::answering(DAY, |_: &Request| busy("1")), Trouble::Refused(503)),
    ] {
        assert_eq!(web.run(asker(&web).linked_artist(&love)), Err(trouble));
    }
    let none = Replay::answering(DAY, page(answer(404, r#"{"error":"Not Found"}"#, &[])));
    assert_eq!(none.run(asker(&none).linked_artist(&love)), Ok(None));
    Ok(())
}

#[test]
fn an_artists_spotify_page_is_the_one_linked_to_the_artist_of_that_name() {
    let known: &[(&str, &str)] = &[("tribute", "Stella Lefty Tribute"), ("her", "STELLA LEFTY")];
    let web = Replay::answering(DAY, knowing(known, "https://open.spotify.com/artist/6hp2uD84OrQ3u3ukmTjLz2"));
    let paper = Arc::new(Paper::default());
    let launched = || MusicBrainz::new(web.clone(), "2.3.3", Some(paper.clone()));
    let id = Ok(Some("6hp2uD84OrQ3u3ukmTjLz2".to_string()));
    assert_eq!(web.run(launched().spotify_artist("Stella \"Lefty\"")), id);
    let asked = web.asked();
    assert_eq!(asked_for(&asked[0].1, "query").as_deref(), Some("artist:\"Stella Lefty\""));
    assert_eq!(asked[1].1.url, format!("{API}/artist/her?inc=url-rels"));
    // Kept, and so is having none.
    assert_eq!(web.run(launched().spotify_artist("Stella \"Lefty\"")), id);
    assert_eq!(web.asked(), []);
    for _ in 0..2 {
        assert_eq!(web.run(launched().spotify_artist("Somebody Else")), Ok(None));
    }
    assert_eq!(web.asked().len(), 1);
    // The next day, it counts as used on two.
    let next_day = Replay::answering(DAY + DAY_MS, |_| Err(Trouble::Network));
    let brainz = MusicBrainz::new(next_day.clone(), "2.3.3", Some(paper.clone()));
    assert_eq!(next_day.run(brainz.spotify_artist("Stella \"Lefty\"")), id);
    brainz.keep("spotify-artist|Low", String::new());
    let kept = paper.take().and_then(|kept| json::read(&kept)).unwrap_or_default();
    let days: Vec<_> = kept.as_array().into_iter().flatten().map(|entry| (&entry[2], &entry[3])).collect();
    assert_eq!(days, [(&json!(1), &json!(22_208)), (&json!(2), &json!(22_209)), (&json!(1), &json!(22_209))]);
    let elsewhere = Replay::answering(DAY, knowing(known, "https://open.spotify.com/album/6hp2uD84OrQ3u3ukmTjLz2"));
    assert_eq!(elsewhere.run(asker(&elsewhere).spotify_artist("Stella Lefty")), Ok(None));
    let nameless = Replay::answering(DAY, knowing(&[("", "Stella Lefty")], ""));
    assert_eq!(nameless.run(asker(&nameless).spotify_artist("Stella Lefty")), Err(Trouble::Unreadable));
}

/// "{}" says neither that there are none nor which they are, so nothing is made of it.
#[test]
fn an_answer_without_its_list_says_nothing() {
    let search = json!({"artists": [{"id": "her", "name": "Stella Lefty"}]});
    let recordings = json!({"recordings": [recorded(&[])]});
    let nothing = json!({});
    for (first, asked) in [(nothing.clone(), 1), (search, 2)] {
        let nothing = nothing.clone();
        let web = Replay::answering(DAY, move |request| json(if asks(request, "artist") { &first } else { &nothing }));
        assert_eq!((web.run(asker(&web).spotify_artist("Stella Lefty")), web.asked().len()), (Err(Trouble::Unreadable), asked));
    }
    for (first, asked) in [(nothing.clone(), 1), (recordings, 2)] {
        let nothing = nothing.clone();
        let web = Replay::answering(DAY, move |request| json(if asks(request, "recording") { &first } else { &nothing }));
        assert_eq!((web.run(asker(&web).spotify_album(&ashanti())), web.asked().len()), (Err(Trouble::Unreadable), asked));
    }
}

#[test]
fn an_artists_other_names_need_one_artist_who_goes_by_the_name() {
    let kenshi = json!({"id": "artist-1", "name": "米津玄師", "aliases": [
        {"name": "Kenshi Yonezu", "type": "Artist name"}, {"name": "Kenshi Yonezu", "type": "Artist name"}, {"name": " ", "type": "Artist name"},
        {"name": "Unrelated", "type": "Search hint"}
    ]});
    let names = Some(vec!["米津玄師".to_string(), "Kenshi Yonezu".to_string()]);
    let none = Some(Vec::new());
    for (asked, artists, expected) in [
        ("米津玄師", json!([kenshi]), &names),
        ("kenshi yonezu", json!([kenshi]), &names),
        ("Another", json!([kenshi]), &none),
        ("Same", json!([{"id": "artist-1", "name": "Same"}, {"id": "artist-2", "name": "Same"}]), &none),
        ("No ID", json!([{"name": "No ID"}]), &none),
    ] {
        let web = Replay::answering(DAY, move |_| json(&json!({"artists": artists})));
        let asker = MusicBrainz::new(web.clone(), "2.3.3", Some(Arc::new(Paper::default())));
        for _ in 0..2 {
            assert_eq!(web.run(asker.artist_aliases(asked)), *expected, "{asked}");
        }
        assert_eq!(web.asked().len(), 1, "{asked}");
    }
    let untold = vec![Err(Trouble::Network), json(&json!({}))];
    let web = Replay::answering(DAY, first_then(untold, move |_| json(&json!({"artists": [kenshi]}))));
    let asker = asker(&web);
    assert_eq!(web.run(asker.artist_aliases("&")), none);
    assert_eq!(web.asked(), []);
    // No one has so many names, neither in an answer nor in what was kept, which may be anything.
    let many = |count: usize| -> Vec<String> { (0..count).map(|at| format!("Name {at}")).collect() };
    let aliases: Vec<Value> = many(1_002).iter().map(|name| json!({"name": name, "type": "Artist name"})).collect();
    let crowd = json!({"id": "artist-1", "name": "Name 0", "aliases": aliases});
    for (kept, asked) in [(None, 1), (Some(json!(many(1_002)).to_string()), 0), (Some("[".to_string()), 1)] {
        let answer = json(&json!({"artists": [crowd]}));
        let web = Replay::answering(DAY, move |_| answer.clone());
        let shelf = Arc::new(Paper::default());
        if let Some(kept) = kept {
            shelf.write(&json!([["artist-aliases|Name 0", kept, 1, 1]]).to_string());
        }
        let asker = MusicBrainz::new(web.clone(), "2.3.3", Some(shelf));
        assert_eq!(web.run(asker.artist_aliases("Name 0")), Some(many(1_000)));
        assert_eq!(web.asked().len(), asked);
    }
    // No answer isn't kept, nor one without its list: it's asked again.
    for _ in 0..2 {
        assert_eq!(web.run(asker.artist_aliases("米津玄師")), None);
    }
    assert_eq!(web.run(asker.artist_aliases("米津玄師")), names);
}

const RECORDING: &str = "d91c4c18-6c3d-4a43-80bc-f32599db4a9f";
const ALBUM: &str = "2cCgsczHC4dG2TSSPSxzL5";

fn ashanti() -> Song {
    Song {
        length_ms: Some(95_000),
        album: Some("Ashanti's Christmas".to_string()),
        isrc: Some("USDJ20301176".to_string()),
        ..Song::of(ItemType::Track, "We Wish You A Merry Christmas", "Ashanti")
    }
}

fn recorded(change: &[(&str, Value)]) -> Value {
    let mut recording = json!({
        "id": RECORDING, "isrcs": ["other", "USDJ20301176"], "title": "We Wish You A Merry Christmas",
        "artist-credit": [{"name": "Ashanti", "joinphrase": ""}]
    });
    for (key, value) in change {
        recording[key] = value.clone();
    }
    recording
}

fn edition(title: &str, status: &str, page: &str) -> Value {
    json!({"title": title, "status": status, "relations": [{"url": {"resource": page}}]})
}

fn album_page(id: &str) -> String {
    format!("https://open.spotify.com/album/{id}")
}

/// The album these recordings and releases give, and how many times MusicBrainz was asked.
fn album(song: &Song, recordings: Vec<Value>, releases: Vec<Value>) -> (Result<Option<String>, Trouble>, usize) {
    let web = Replay::answering(DAY, move |request| {
        json(&if asks(request, "release") { json!({"releases": releases}) } else { json!({"recordings": recordings}) })
    });
    let found = web.run(asker(&web).spotify_album(song));
    let asked = web.asked();
    if let Some((_, search)) = asked.first() {
        // The code never leaves the device.
        assert_eq!(asked_for(search, "query"), Some(format!("recording:\"{}\" AND artist:\"{}\"", song.title, song.artist)));
    }
    if let Some((_, releases)) = asked.get(1) {
        assert_eq!(
            (asked_for(releases, "recording").as_deref(), asked_for(releases, "inc").as_deref()),
            (Some(RECORDING), Some("url-rels"))
        );
    }
    (found, asked.len())
}

#[test]
fn an_album_is_found_by_the_recording_with_the_songs_own_code() {
    let own = || edition("Ashanti’s Christmas", "Official", &album_page(ALBUM));
    let found = (Ok(Some(ALBUM.to_string())), 2);
    let hits = || edition("Hits for Kids", "Official", &album_page("1cCgsczHC4dG2TSSPSxzL5"));
    assert_eq!(
        album(&ashanti(), vec![recorded(&[("isrcs", json!(["other"]))]), recorded(&[]), recorded(&[])], vec![hits(), own(), own()]),
        found
    );
    // The credit may be under another of the artist's names, as written wide.
    let known_as = json!([{"name": "アシャンティ", "artist": {"name": "アシャンティ", "aliases": [{"name": "Ａｓｈａｎｔｉ"}]}}]);
    assert_eq!(album(&ashanti(), vec![recorded(&[("artist-credit", known_as)])], vec![own()]), found);
    // Or under the name they go by, as most are.
    let as_known = json!([{"name": "Ashanti", "artist": {"name": "Ashanti"}}]);
    assert_eq!(album(&ashanti(), vec![recorded(&[("artist-credit", as_known)])], vec![own()]), found);
    let none = |asked| (Ok(None), asked);
    for recordings in [
        vec![recorded(&[("isrcs", json!(["wrong"]))])],
        vec![recorded(&[("isrcs", json!("USDJ20301176"))])],
        vec![recorded(&[("id", " ".into())])],
        vec![recorded(&[]), recorded(&[("id", "another".into())])],
        vec![recorded(&[("title", "Other".into())])],
        vec![recorded(&[("artist-credit", json!([]))])],
    ] {
        assert_eq!(album(&ashanti(), recordings.clone(), vec![own()]), none(1), "{recordings:?}");
    }
    for releases in [
        vec![hits()],
        vec![edition("Ashanti's Christmas", "Bootleg", &album_page(ALBUM))],
        vec![edition("Ashanti's Christmas", "Official", &album_page("bad"))],
        vec![own(), edition("Ashanti's Christmas", "Official", &album_page("50o3Wm98DQENFLiiX3zd5B"))],
        vec![edition("Ashanti's Christmas", "Official", "https://www.deezer.com/album/123")],
        vec![edition("Ashanti's Christmas", "Official", "https://open.spotify.com/track/40Csl9mJYjxBlu4pl2CHTG")],
    ] {
        assert_eq!(album(&ashanti(), vec![recorded(&[])], releases.clone()), none(2), "{releases:?}");
    }
    let text = |text: &str| Some(text.to_string());
    for song in [
        Song { isrc: None, ..ashanti() },
        Song { isrc: text(" "), ..ashanti() },
        Song { album: None, ..ashanti() },
        Song { album: text(" "), ..ashanti() },
        Song { length_ms: None, ..ashanti() },
        Song { length_ms: Some(0), ..ashanti() },
        Song { artist: " ".to_string(), ..ashanti() },
    ] {
        assert_eq!(album(&song, vec![recorded(&[])], vec![own()]), none(0), "{song:?}");
    }
}

/// When each request goes, from the first.
fn times(web: &Replay) -> Vec<u64> {
    web.asked().iter().map(|(at, _)| at - DAY).collect()
}

#[test]
fn a_busy_one_is_asked_again_after_waits_that_grow() -> Result<(), Trouble> {
    let love = love()?;
    let known = || linking(love_page(), loves_recordings());
    // Longer than the second it asks for; then the recordings, at the usual gap.
    let web = Replay::answering(DAY, first_then(vec![busy("1"), busy("1")], known()));
    assert_eq!(web.run(asker(&web).linked_artist(&love)), Ok(Some(loves_codes())));
    assert_eq!(times(&web), [0, 1_100, 3_300, 4_400]);
    // Left alone for as long as it asks when that's longer.
    let web = Replay::answering(DAY, first_then(vec![busy("3"), busy("1")], known()));
    assert_eq!(web.run(asker(&web).linked_artist(&love)), Ok(Some(loves_codes())));
    assert_eq!(times(&web), [0, 3_000, 5_200, 6_300]);
    // Busy four times in a row is no answer, and the next to ask still waits as long as it said.
    let web = Replay::answering(DAY, first_then(vec![busy("1"), busy("1"), busy("1"), busy("3")], known()));
    let asker = asker(&web);
    assert_eq!(web.run(asker.linked_artist(&love)), Err(Trouble::Refused(503)));
    assert_eq!(times(&web), [0, 1_100, 3_300, 7_700]);
    assert_eq!(web.run(asker.linked_artist(&love)), Ok(Some(loves_codes())));
    assert_eq!(times(&web), [10_700, 11_800]);
    Ok(())
}

#[test]
fn two_lookups_at_once_take_turns() {
    let web = Replay::answering(DAY, knowing(&[("her", "Stella Lefty")], ""));
    let asker = asker(&web);
    assert_eq!(web.run(join(asker.spotify_artist("Stella Lefty"), asker.spotify_artist("STELLA LEFTY"))), (Ok(None), Ok(None)));
    assert_eq!(times(&web), [0, 1_100, 2_200, 3_300]);
}

#[test]
fn a_clock_set_ahead_does_not_shorten_the_gap() {
    let web = Replay::answering(DAY, knowing(&[], ""));
    let asker = asker(&web);
    assert_eq!(web.run(asker.spotify_artist("Stella Lefty")), Ok(None));
    web.set_clock(DAY, 2 * DAY);
    assert_eq!(web.run(asker.spotify_artist("Stella Righty")), Ok(None));
    assert_eq!(times(&web), [0, 1_100]);
}

#[test]
fn a_clock_set_back_ends_the_wait() {
    let next = Next { from: 5_000, wait: 1_100 };
    assert_eq!([4_999, 5_000, 6_099, 6_100, 9_000].map(|now| next.left(now)), [0, 1_100, 1, 0, 0]);
}

#[test]
fn a_lookup_given_up_on_asks_no_more_and_holds_no_one_up() -> Result<(), Trouble> {
    let web = Replay::answering(DAY, |_| busy("1"));
    let asker = asker(&web);
    let love = love()?;
    // Its time runs out during the wait after the second ask, which another then waits out.
    assert_eq!(web.run(within(web.as_ref(), 2_000, asker.linked_artist(&love))), None);
    assert_eq!(times(&web), [0, 1_100]);
    assert_eq!(web.run(asker.linked_artist(&love)), Err(Trouble::Refused(503)));
    assert_eq!(times(&web).first(), Some(&3_300));
    Ok(())
}

#[test]
fn it_is_left_alone_until_the_time_it_names() -> Result<(), Trouble> {
    let love = love()?;
    for (retry_after, wait) in [
        ("3", 3_000),
        ("0", GAP_MS),
        ("3600", MAX_SECONDS_MS),
        ("7200", MAX_SECONDS_MS),
        ("9223372036854775807", MAX_SECONDS_MS),
        ("999999999999999999999999", MAX_SECONDS_MS),
        // Only digits are seconds, and only HTTP's three forms are a date: anything else is as if it hadn't said.
        ("-1", BUSY_MS),
        ("1.5", BUSY_MS),
        ("", BUSY_MS),
        ("+5", BUSY_MS),
        ("2030-10-21", BUSY_MS),
        ("1/2", BUSY_MS),
        ("1:00", BUSY_MS),
        ("Mon, 21 Oct 2030 07:28:03 GMT", 3_000),
        // Gone by, it's no wait, and never one of over a minute, as a date hangs on the clock.
        ("Mon, 21 Oct 2030 07:27:00 GMT", GAP_MS),
        ("Mon, 21 Oct 2030 09:28:30 GMT", MAX_DATE_MS),
        ("Monday, 21-Oct-30 07:28:03 GMT", 3_000),
        ("Mon Oct 21 07:28:03 2030", 3_000),
        ("Mon Oct  1 07:28:03 2030", GAP_MS),
        // A two-digit year over 50 years ahead is the century before.
        ("Monday, 21-Oct-80 07:28:03 GMT", MAX_DATE_MS),
        ("Monday, 21-Oct-81 07:28:03 GMT", GAP_MS),
        ("21 Oct 2030 07:28:03 GMT", BUSY_MS),
        ("Mon, 21 Oct 2030 07:28:03 PST", BUSY_MS),
        ("mon, 21 oct 2030 07:28:03 gmt", BUSY_MS),
        ("Mon, 21 Oct 2030 07:28:03 GMT and on", BUSY_MS),
        ("Mon, 21 Oct 30 07:28:03 GMT", BUSY_MS),
        ("Mon, 21 Okt 2030 07:28:03 GMT", BUSY_MS),
        ("Mon, 00 Oct 2030 07:28:03 GMT", BUSY_MS),
        ("Mon, 32 Oct 2030 07:28:03 GMT", BUSY_MS),
        ("Mon, 21 Oct 1969 07:28:03 GMT", BUSY_MS),
        ("Mon, 21 Oct 2030 24:00:00 GMT", BUSY_MS),
        ("Mon, 21 Oct 2030 07:60:00 GMT", BUSY_MS),
        ("Mon, 21 Oct 2030 07:28:60 GMT", BUSY_MS),
        ("Mon, 21 Oct 2030 7:28:03: GMT", BUSY_MS),
    ] {
        let web = Replay::answering(DAY, first_then(vec![busy(retry_after)], linking(json!({}), Value::Null)));
        assert_eq!(web.run(asker(&web).linked_artist(&love)), Ok(None));
        assert_eq!(times(&web), [0, wait], "{retry_after}");
    }
    let silent = Replay::answering(DAY, first_then(vec![answer(503, "", &[])], linking(json!({}), Value::Null)));
    assert_eq!(silent.run(asker(&silent).linked_artist(&love)), Ok(None));
    assert_eq!(times(&silent), [0, BUSY_MS]);
    Ok(())
}

#[test]
fn dates_are_counted_as_the_calendar_does() {
    for (said, seconds) in [
        ("Thu, 01 Jan 1970 00:00:00 GMT", 0),
        ("Thu, 31 Dec 1970 23:59:59 GMT", 31_535_999),
        ("Tue, 29 Feb 2000 12:00:00 GMT", 951_825_600),
        ("Wed, 01 Mar 2000 00:00:00 GMT", 951_868_800),
        ("Thu, 29 Feb 2024 01:02:03 GMT", 1_709_168_523),
        ("Fri, 30 Apr 2027 00:00:00 GMT", 1_809_043_200),
        ("Mon, 21 Oct 2030 07:28:00 GMT", DAY / 1000),
        ("Mon, 01 Mar 2100 00:00:00 GMT", 4_107_542_400),
    ] {
        assert_eq!(http_date(said, DAY), Some(seconds * 1000), "{said}");
    }
    for said in
        ["Fri, 29 Feb 2030 07:28:03 GMT", "Mon, 29 Feb 2100 00:00:00 GMT", "Sat, 31 Apr 2027 00:00:00 GMT", "Sun, 31 Nov 2027 00:00:00 GMT"]
    {
        assert_eq!(http_date(said, DAY), None, "{said}");
    }
}
