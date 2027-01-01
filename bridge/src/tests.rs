//! The bridge from the app's side, with a phone that isn't one.

use super::*;
use crosstune_core::destination::How;
use crosstune_core::languages::Told;
use crosstune_core::lyrics::Line;
use crosstune_core::readings::Ruby;
use crosstune_core::services::ItemType;
use crosstune_core::sheet::Changed;
use futures_util::FutureExt;
use std::path::Path;
use std::sync::atomic::{AtomicUsize, Ordering};
use std::sync::{Mutex as Lock, PoisonError};

const LINK: &str = "https://www.deezer.com/track/3135556";
const SEARCH: &str = "https://listen.tidal.com/search?q=song";
const SONG: &str = r#"{"id":3135556,"title":"Song","duration":200,"link":"https://www.deezer.com/track/3135556","artist":{"name":"Band"},"album":{"title":"Album"}}"#;

const HEARD: &str = r#"{"matches":[{"id":"1","offset":10.0}],"track":{"title":"Heard","subtitle":"Singer"}}"#;

/// A phone whose web gives the first answer whose address is in what's asked, and has nothing else.
#[derive(Default)]
struct Pretend {
    answers: Vec<(&'static str, String)>,
    is_offline: bool,
    /// Never says anything.
    is_silent: bool,
    asked: Lock<Vec<WebRequest>>,
    /// How many requests are out.
    out: AtomicUsize,
}

impl Pretend {
    fn asked(&self) -> usize {
        self.asked.lock().unwrap_or_else(PoisonError::into_inner).len()
    }
}

/// A request that's out, until it's answered or dropped.
struct Out<'a>(&'a AtomicUsize);

impl<'a> Out<'a> {
    fn new(out: &'a AtomicUsize) -> Self {
        out.fetch_add(1, Ordering::Relaxed);
        Self(out)
    }
}

impl Drop for Out<'_> {
    fn drop(&mut self) {
        self.0.fetch_sub(1, Ordering::Relaxed);
    }
}

#[async_trait::async_trait]
impl Phone for Pretend {
    async fn send(&self, request: WebRequest) -> Result<WebAnswer, WebError> {
        let found = self.answers.iter().find(|(at, _)| request.url.contains(at));
        let (status, body) = found.map_or((404, String::new()), |(_, said)| (200, said.clone()));
        let headers = vec![Header { name: "X-Said".to_string(), value: "yes".to_string() }];
        let answer = WebAnswer { status, url: request.url.clone(), headers, body };
        self.asked.lock().unwrap_or_else(PoisonError::into_inner).push(request);
        let _out = Out::new(&self.out);
        if self.is_silent {
            std::future::pending::<()>().await;
        }
        if self.is_offline { Err(WebError::Unreachable) } else { Ok(answer) }
    }

    /// Everything answers at once, so nothing is ever waited for.
    async fn sleep(&self, _: u64) {
        std::future::pending().await
    }

    fn language_of(&self, _: String) -> Option<Told> {
        Some(Told { tag: "es".to_string(), confidence: 1. })
    }
}

fn phone(answers: &[(&'static str, &str)]) -> Pretend {
    Pretend { answers: answers.iter().map(|(at, said)| (*at, said.to_string())).collect(), ..Pretend::default() }
}

/// What the app gets with this phone. What it keeps goes where nothing can be written.
fn app(phone: &Arc<Pretend>) -> Crosstune {
    let nowhere = Path::new(env!("CARGO_MANIFEST_DIR")).join("Cargo.toml").display().to_string();
    Crosstune::new(phone.clone(), nowhere, "AR".to_string(), "1.0".to_string())
}

/// So many samples of a sound.
fn sound(samples: u32) -> Vec<u8> {
    (0..samples).flat_map(|at| (((f64::from(at) * 0.3).sin() * 8_000.) as i16).to_le_bytes()).collect()
}

/// What it comes to, when all it waits for is its next turn: a listen lets go of the thread once.
fn now<T>(asked: impl Future<Output = T>) -> T {
    let mut asked = pin!(asked);
    let Some(answer) = (0..2).find_map(|_| asked.as_mut().now_or_never()) else { panic!("it waits for something") };
    answer
}

#[test]
fn a_text_is_a_link_a_song_or_neither() {
    let songs = format!(r#"{{"data":[{SONG}]}}"#);
    let app = app(&Arc::new(phone(&[("api.deezer.com/track/3135556", SONG), ("api.deezer.com/search", &songs)])));
    let Found::Item { item } = now(app.find(LINK.to_string())) else { panic!("not an item") };
    assert_eq!((item.song.title.as_str(), item.song.artist.as_str(), item.song.item), ("Song", "Band", ItemType::Track));
    assert_eq!(now(app.opening(Service::Deezer, *item.clone(), None)).url, LINK);
    // One the service doesn't have opens as was chosen.
    let missing = Opening { url: SEARCH.to_string(), how: How::Search, is_unsure: false, is_missing: true, retry: None };
    for (chosen, opens, shared) in
        [(Missing::Ask, None, LINK), (Missing::Original, Some(LINK), LINK), (Missing::Search, Some(SEARCH), SEARCH)]
    {
        assert_eq!(address_of(&item, &missing, chosen).as_deref(), opens);
        assert_eq!(shared_address_of(&item, &missing, chosen), shared);
    }
    let Found::Songs { songs } = now(app.find("song band".to_string())) else { panic!("not songs") };
    assert_eq!(songs[0].title, "Song");
    assert_eq!(now(app.cover(songs[0].clone())), None);
    let covered = Song { artwork: Some("https://covers.example/1.jpg".to_string()), ..songs[0].clone() };
    assert_eq!(now(app.cover(covered)).as_deref(), Some("https://covers.example/1.jpg"));
    for text in [LINK, "song band"] {
        assert_eq!(now(app.other_video(text.to_string())), None);
    }
    let gone = now(app.find("https://www.deezer.com/track/404".to_string()));
    assert_eq!(gone, Found::Problem { failure: Failure::NotFound });
    assert_eq!(now(app.find("https://example.com/page".to_string())), Found::Problem { failure: Failure::InvalidUrl });
}

#[test]
fn of_several_links_the_first_that_is_music_is_taken() {
    let app = app(&Arc::new(phone(&[("api.deezer.com/track/3135556", SONG), ("api.deezer.com/search", r#"{"data":[]}"#)])));
    let news = "https://example.com/news";
    for text in [format!("{news} {LINK}"), format!("More info {news}\nListen: ({LINK}).")] {
        let Found::Item { item } = now(app.find(text.clone())) else { panic!("not an item: {text}") };
        assert_eq!(item.song.title, "Song");
        assert!(is_link(&text));
        assert_eq!(now(app.other_video(text)), None);
    }
    // None is a song's name either.
    for text in [format!("{news} https://example.org"), format!(" {news}\n"), format!("Meet me at 8, details {news}")] {
        assert_eq!(now(app.find(text.clone())), Found::Problem { failure: Failure::InvalidUrl }, "{text}");
        assert!(!is_link(&text));
    }
    for text in ["Mr.Big S.O.S", "song example.com/news", ""] {
        assert_eq!(now(app.find(text.to_string())), Found::Songs { songs: Vec::new() }, "{text}");
    }
}

#[test]
fn a_song_is_the_one_that_plays_by_its_names_and_its_length() {
    let song = |title: &str, length_ms: Option<u64>| Song { length_ms, ..song_named(title, "Band") };
    let linked = song("Song", Some(200_000));
    assert!(is_same_recording(&linked, &song("Song", Some(203_000))) && is_same_recording(&linked, &song("Song", None)));
    assert!(!is_same_recording(&linked, &song("Song", Some(203_001))) && !is_same_recording(&linked, &song("Other", Some(200_000))));
    assert!(!is_same_recording(&linked, &Song { artist: "Singer".to_string(), ..linked.clone() }));
}

#[test]
fn an_answer_is_read_as_far_as_the_cores_own() {
    assert_eq!(most_bytes(), crosstune_core::web_access::Request::get("https://example.com").max_bytes);
}

#[test]
fn a_lesson_on_youtube_leads_to_its_page() {
    let next = r#"{"currentVideoEndpoint":{"watchEndpoint":{"watchEndpointMusicSupportedConfigs":{"watchEndpointMusicConfig":{"musicVideoType":"MUSIC_VIDEO_TYPE_UGC"}}}}}"#;
    let player = r#"{"microformat":{"playerMicroformatRenderer":{"category":"Education"}}}"#;
    let app = app(&Arc::new(phone(&[("youtubei/v1/next", next), ("youtubei/v1/player", player)])));
    let leads = |text: String| now(app.other_video(text));
    let page = Some("https://www.youtube.com/watch?v=dQw4w9WgXcQ".to_string());
    let link = "https://youtu.be/dQw4w9WgXcQ";
    assert_eq!(leads(link.to_string()), page);
    assert_eq!(leads(format!("https://example.com/news {link} {LINK}")), page);
    assert_eq!(leads(format!("{LINK} {link}")), None);
    // On the site it was shared from.
    let elsewhere = "https://yewtu.be/watch?v=dQw4w9WgXcQ";
    assert_eq!(leads(format!("https://example.com/news {elsewhere}")).as_deref(), Some(elsewhere));
}

#[test]
fn the_time_is_the_phones_and_no_nonce_comes_twice() {
    use crosstune_core::web_access::Outside;
    let phone = phone::ThisPhone::new(Arc::new(Pretend::default()));
    let since = std::time::SystemTime::now().duration_since(std::time::UNIX_EPOCH).unwrap_or_default();
    assert!(u128::from(phone.now_ms()).abs_diff(since.as_millis()) < 60_000);
    let started = phone.steady_ms();
    std::thread::sleep(std::time::Duration::from_millis(5));
    assert!(started < 5_000 && (started + 5..5_000).contains(&phone.steady_ms()));
    let (one, other) = (phone.nonce(), phone.nonce());
    assert!(one != other && one.len() == 32 && one.chars().all(|digit| digit.is_ascii_hexdigit()), "{one} {other}");
}

#[test]
fn a_songs_words_are_found_followed_and_translated() {
    let copy = r#"[{"trackName":"Song","artistName":"Band","duration":200,"syncedLyrics":"[00:01.00] Привет\n[00:03.00] Мир"}]"#;
    let phone = Arc::new(phone(&[("lrclib.net/api/search", copy), ("translate_a/t", r#"[["Hi","ru"],["World","ru"]]"#)]));
    let app = app(&phone);
    let song = Song { length_ms: Some(200_000), ..song_named("Song", "Band") };
    let first = now(app.first_look(song.clone()));
    let Lyrics::Found(words) = now(app.retimed(song, first.lyrics)) else { panic!("no words") };
    let showing = Showing::new(Some(200_000));
    showing.look();
    assert_eq!((showing.lyrics(), showing.sheet().is_timed()), (None, false));
    assert_eq!(showing.found(Lyrics::Found(words.clone())), Changed::Words);
    assert_eq!(showing.lyrics(), Some(Lyrics::Found(words)));
    assert!(!showing.lasts(Some(200_000)) && !showing.is_outdated());
    let sheet = showing.sheet();
    assert!(sheet.is_timed());
    let lines: Vec<String> = sheet.lines().iter().map(|line| line.text.clone()).collect();
    assert_eq!(lines, ["Привет", "Мир"]);
    assert!(is_line_timed(&sheet.lines()[0]) && !is_line_timed(&Line::new(Line::UNMATCHED, "")));
    let place = Place { position_ms: 1_500, at_ms: 0, speed: 1., playing: true };
    assert_eq!(sheet.lit(place, 0), Some(Lit { line: 0, parts: None }));
    assert_eq!(sheet.until_next(place, 0), Some(1_200));
    let latin = Some(vec![Some("Privet".to_string()), Some("Mir".to_string())]);
    assert_eq!(sheet.readings(), Readings { latin, ..Readings::default() });
    // Spanish by the phone, so there's something to translate only into another language.
    assert_eq!(now(app.translate(lines.clone(), "es-AR".to_string())), Translation::NotNeeded);
    let hello = vec![Some("Hi".to_string()), Some("World".to_string())];
    assert_eq!(now(app.translate(lines, "en-US".to_string())), Translation::Lines(hello));
    let asked = phone.asked.lock().unwrap_or_else(PoisonError::into_inner);
    let Some(form) = asked.iter().find(|request| request.url.contains("translate_a/t")) else { panic!("not asked") };
    let kind = Header { name: "Content-Type".to_string(), value: "application/x-www-form-urlencoded".to_string() };
    assert!(form.headers.contains(&kind) && form.body.as_ref().is_some_and(|body| body.starts_with("q=")), "{form:?}");
}

#[test]
fn a_japanese_song_has_kana_over_its_kanji() {
    let lines = ["君が、明ける", "Hello"].map(|text| Line::new(Line::UNMATCHED, text)).to_vec();
    let showing = Showing::new(None);
    showing.found(Lyrics::Found(crosstune_core::lyrics::Found { lines, ..Default::default() }));
    let read = showing.sheet().readings();
    let ruby = |text: &str, reading: Option<&str>| Ruby { text: text.to_string(), reading: reading.map(str::to_string) };
    let units = [ruby("君", Some("きみ")), ruby("が、", None), ruby("明", Some("あ")), ruby("け", None), ruby("る", None)];
    let units = units.map(|ruby| vec![ruby]).to_vec();
    assert_eq!((read.sign.as_deref(), read.over), (Some("あ"), Some(vec![Some(units), None])));
    assert_eq!(read.latin, Some(vec![Some("kimi ga、 akeru".to_string()), None]));
}

#[test]
fn a_word_lights_as_its_sung() {
    let word = |ms, text: &str| crosstune_core::lyrics::Word { ms, text: text.to_string() };
    let line = Line { words: vec![word(1_000, "One "), word(2_000, "two")], ..Line::new(1_000, "One two") };
    let showing = Showing::new(None);
    showing.found(Lyrics::Found(crosstune_core::lyrics::Found { lines: vec![line], ..Default::default() }));
    assert!(showing.lasts(Some(300_000)) && showing.is_outdated());
    // They're looked for again, for the song as long as it is.
    showing.look();
    assert!(!showing.is_outdated());
    let sheet = showing.sheet();
    let place = Place { position_ms: 1_000, at_ms: 0, speed: 1., playing: false };
    let parts = Parts { sung: "One ".to_string(), left: "two".to_string() };
    assert_eq!(sheet.lit(place, 5_000), Some(Lit { line: 0, parts: Some(parts) }));
    assert_eq!(sheet.until_next(place, 5_000), None);
}

#[test]
fn a_song_is_named_by_its_sound() {
    let heard = |phone: Pretend, sound: Vec<u8>, is_over| now(app(&Arc::new(phone)).listening().hear(sound, is_over));
    let Some(Naming::Named { heard: song }) = heard(phone(&[("amp.shazam.com", HEARD)]), sound(160_000), false) else {
        panic!("not named")
    };
    assert_eq!((song.song.title.as_str(), song.offset_ms), ("Heard", Some(10_000)));
    assert_eq!(heard(phone(&[("amp.shazam.com", "{}")]), sound(160_000), true), Some(Naming::Nothing));
    assert_eq!(heard(phone(&[]), sound(160_000), true), Some(Naming::Unavailable));
    assert_eq!(heard(Pretend { is_offline: true, ..Pretend::default() }, sound(160_000), true), Some(Naming::Offline));
    assert_eq!(heard(phone(&[]), Vec::new(), false), None);
    assert_eq!(seconds_to_hear(), 12.);
}

#[test]
fn a_listen_told_to_stop_asks_nothing_more() {
    // At once, while it's making a fingerprint, and once that's sent.
    for (turns, asked) in [(0, 0), (1, 0), (2, 1)] {
        for is_over in [false, true] {
            let phone = Arc::new(Pretend { is_silent: true, ..Pretend::default() });
            let listening = app(&phone).listening();
            let mut hearing = pin!(listening.hear(sound(48_000), is_over));
            for _ in 0..turns {
                assert_eq!(hearing.as_mut().now_or_never(), None);
            }
            assert_eq!((phone.asked(), phone.out.load(Ordering::Relaxed)), (asked, asked));
            listening.stop();
            assert_eq!(hearing.now_or_never(), Some(None));
            assert_eq!(phone.out.load(Ordering::Relaxed), 0);
            assert_eq!(listening.hear(sound(160_000), true).now_or_never(), Some(None));
            assert_eq!(phone.asked(), asked);
        }
    }
}

#[test]
fn services_and_languages_are_told() {
    assert_eq!(services().len(), 12);
    for service in services() {
        assert_eq!(service_from_key(&service_key(service)), Some(service));
    }
    assert_eq!(service_from_key("nobody"), None);
    assert_eq!(service_label(Service::Tidal), "TIDAL");
    assert!(translated_into().contains(&translated_for("es-419")));
    let song = Song { url: Some(LINK.to_string()), ..song_named("Song", "Band") };
    assert_eq!(item_of(song).link.map(|link| link.service), Some(Service::Deezer));
}

#[test]
fn a_player_names_a_song_or_none() {
    let Some(song) = song_played("Song", "Band") else { panic!("not a song") };
    assert_eq!((song.title.as_str(), song.artist.as_str()), ("Song", "Band"));
    assert_eq!((song_played("", ""), song_played("AUD-20240101-WA0003", "")), (None, None));
    assert_eq!((is_link(LINK), is_link("song band"), is_link("https://example.com/page")), (true, false, false));
    assert_eq!((link_in(&format!("Hear {LINK}, now")), link_in("https://example.com/page")), (Some(LINK.to_string()), None));
}

#[test]
fn a_phone_that_breaks_is_offline() {
    let broken = WebError::from(uniffi::UnexpectedUniFFICallbackError::new("why"));
    assert_eq!((broken, broken.to_string().as_str()), (WebError::Unreachable, "the web couldn't be reached"));
}

/// Swift asks from threads with half a megabyte of stack, a quarter of what tests have.
#[test]
fn it_fits_in_a_phones_threads() {
    let all = || {
        a_text_is_a_link_a_song_or_neither();
        a_song_is_named_by_its_sound();
        a_songs_words_are_found_followed_and_translated();
        a_japanese_song_has_kana_over_its_kanji();
    };
    let run = std::thread::Builder::new().stack_size(512 * 1024).spawn(all);
    assert!(run.is_ok_and(|thread| thread.join().is_ok()));
}
