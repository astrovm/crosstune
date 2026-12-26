//! The window as it's used: typed in, clicked, and read by what each part says it is.

use super::*;
use crate::finder::finder;
use crate::pretend::{Desk, Folder, Paper, Pretend};
use crosstune_device::{Can, Session};
use gpui_kit::base::Root;
use gpui_kit::test::TestWindowExt;
use gpui_kit::{TestAppContext, WindowHandle};
// GPUI has one of the same name, which a test of it can't be marked with.
use std::prelude::v1::test;

const SONG: &str = r#"{"id":3135556,"title":"Song","duration":200,"link":"https://www.deezer.com/track/3135556","artist":{"id":1,"name":"Band"},"album":{"title":"Album"}}"#;
const LINK: &str = "https://www.deezer.com/track/3135556";
const ALBUM: &str = r#"{"id":7,"title":"Album","artist":{"id":1,"name":"Band"},"nb_tracks":2,"tracks":{"data":[
    {"id":3135556,"title":"Song","duration":200,"artist":{"name":"Band"}},{"id":8,"title":"Other","duration":100,"artist":{"name":"Band"}}]}}"#;

/// The words of the song that plays, a line every two seconds from 40 seconds in.
fn tune() -> String {
    let words = ["Привет, мир", "Это моя песня", "Всё хорошо"];
    let lines = (0..60).map(|at| format!("[{:02}:{:02}.00] {}", (40 + at * 2) / 60, (40 + at * 2) % 60, words[at % 3]));
    let copy = |timed: &str| format!(r#"[{{"trackName":"Tune","artistName":"Singer","duration":200,"syncedLyrics":"{timed}"}}]"#);
    copy(&lines.collect::<Vec<_>>().join("\\n"))
}

/// The app in a window, and all there is around it.
struct App {
    window: WindowHandle<Root>,
    app: Entity<Crosstune>,
    web: Arc<Pretend>,
    desk: Arc<Desk>,
    settings: Arc<Paper>,
    _folder: Folder,
}

impl App {
    fn open(name: &str, settings: &str, cx: &mut TestAppContext) -> Self {
        cx.update(gpui_kit::init);
        let search = format!(r#"{{"data":[{SONG}]}}"#);
        let web = Pretend::answering(
            cx.executor(),
            &[
                ("api.deezer.com/track/3135556", SONG),
                ("api.deezer.com/album/7", ALBUM),
                ("api.deezer.com/search/track", &search),
                ("amp.shazam.com", r#"{"matches":[{"id":"1","offset":10.0}],"track":{"title":"Heard","subtitle":"Singer"}}"#),
                ("api.github.com/repos/astrovm/crosstune/", r#"[{"ref":"refs/tags/desktop-99.0.0"}]"#),
                ("lrclib.net/api/search?track_name=Tune", &tune()),
                (
                    "lrclib.net/api/search?track_name=Heard",
                    r#"[{"trackName":"Heard","artistName":"Singer","syncedLyrics":"[00:09.00] One line\n[00:12.00] Another line"}]"#,
                ),
                ("lrclib.net/api/search", "[]"),
                ("translate_a/t", r#"[["Hello, world","ru"],["This is my song","ru"],["All is well","ru"]]"#),
            ],
        );
        let web = Arc::new(web);
        let folder = Folder::new(name);
        let (desk, paper) = (Arc::new(Desk::default()), Arc::new(Paper::default()));
        paper.write(settings);
        let tools = Tools {
            finder: Arc::new(finder(web.clone(), folder.path(), "US")),
            computer: desk.clone(),
            settings: paper.clone(),
            outside: web.clone(),
            updates: Arc::new(Paper::default()),
            folder: folder.path().to_path_buf(),
            locales: vec!["en-US".to_string()],
        };
        let mut app = None;
        let window = cx.open_window(size(px(440.), px(760.)), |window, cx| {
            let view = cx.new(|cx| Crosstune::new(tools, window, cx));
            app = Some(view.clone());
            Root::new(view, window, cx)
        });
        let Some(app) = app else { panic!("no window") };
        let this = Self { window, app, web, desk, settings: paper, _folder: folder };
        this.settle(cx);
        this
    }

    /// Lets everything that's ready be done, and draws it.
    fn settle(&self, cx: &mut TestAppContext) {
        cx.run_until_parked();
        self.on(cx, |window, cx| window.render_frame(cx));
    }

    fn on<R>(&self, cx: &mut TestAppContext, act: impl FnOnce(&mut Window, &mut gpui_kit::App) -> R) -> R {
        match cx.update_window(self.window.into(), |_, window, cx| act(window, cx)) {
            Ok(done) => done,
            Err(error) => panic!("the window closed: {error}"),
        }
    }

    fn click(&self, id: impl Into<ElementId>, cx: &mut TestAppContext) {
        self.on(cx, |window, cx| window.click(id, cx));
        self.settle(cx);
    }

    /// Picks one of an open menu.
    fn pick(&self, says: &str, cx: &mut TestAppContext) {
        self.on(cx, |window, cx| {
            let at = window.within("popup-menu").find_by_label(says).path().last().cloned();
            let Some(at) = at else { panic!("no {says}") };
            window.within("popup-menu").click(at, cx);
        });
        self.settle(cx);
    }

    fn type_in(&self, text: &str, cx: &mut TestAppContext) {
        self.on(cx, |window, cx| {
            window.click("find", cx);
            window.press("ctrl-a", cx);
            window.input(text, cx);
            window.press("enter", cx);
        });
        self.settle(cx);
    }

    /// A look at the players later.
    fn look(&self, cx: &mut TestAppContext) {
        cx.executor().advance_clock(LOOK_EVERY);
        self.settle(cx);
    }

    fn says(&self, id: impl Into<ElementId>, cx: &mut TestAppContext) -> Option<String> {
        self.on(cx, |window, _| window.try_find(id).and_then(|part| part.label().map(str::to_string)))
    }

    fn song(&self, cx: &mut TestAppContext) -> Option<String> {
        self.app.read_with(cx, |app, _| match app.shown.last() {
            Some(Finding::Card(card)) => Some(card.item.song.title.clone()),
            _ => None,
        })
    }

    /// What a line of the words says, and whether it's the one being sung.
    fn line(&self, at: usize, cx: &mut TestAppContext) -> Option<(String, bool)> {
        self.on(cx, |window, _| {
            let line = window.try_find(("line", at))?;
            Some((line.label()?.to_string(), line.selected() == Some(true)))
        })
    }

    /// The line being sung.
    fn lit(&self, cx: &mut TestAppContext) -> Option<usize> {
        (0..60).find(|at| self.line(*at, cx).is_some_and(|(_, is_lit)| is_lit))
    }

    fn top_of(&self, at: usize, cx: &mut TestAppContext) -> Pixels {
        self.on(cx, |window, _| window.find(("line", at)).bounds().top())
    }

    /// Lets a while go by, drawing as it does.
    fn pass(&self, span: Duration, cx: &mut TestAppContext) {
        for _ in 0..span.as_millis() / 100 {
            let step = Duration::from_millis(100);
            self.desk.plays_on(step);
            cx.executor().advance_clock(step);
            self.settle(cx);
        }
    }

    fn kept(&self) -> String {
        self.settings.read().unwrap_or_default()
    }
}

fn session(playing: bool) -> Session {
    Session {
        id: "player".to_string(),
        title: "Tune".to_string(),
        artist: "Singer".to_string(),
        duration_ms: Some(200_000),
        position_ms: Some(50_000),
        playing,
        can: Can { play: true, next: true, previous: false, seek: true },
        ..Session::default()
    }
}

/// Ten seconds of a sound.
fn tone() -> Vec<i16> {
    (0..160_000).map(|at| ((f64::from(at) * 0.3).sin() * 8000.) as i16).collect()
}

#[gpui_kit::test]
fn a_song_is_searched_and_opened(cx: &mut TestAppContext) {
    let app = App::open("search", r#"{"service":"DEEZER"}"#, cx);
    assert_eq!(app.says("state", cx).as_deref(), Some("Play something, and its lyrics show here."));
    app.type_in("song band", cx);
    assert_eq!(app.says(("song", 0_usize), cx).as_deref(), Some("Song, Band"));
    app.click(("song", 0_usize), cx);
    assert_eq!(app.song(cx).as_deref(), Some("Song"));
    app.click("open", cx);
    assert_eq!(cx.opened_url().as_deref(), Some(LINK));
    app.click("copy", cx);
    assert_eq!(cx.read_from_clipboard().and_then(|item| item.text()).as_deref(), Some(LINK));
    assert_eq!(app.says("said", cx).as_deref(), Some("Link copied"));
    cx.executor().advance_clock(SAID_FOR);
    app.settle(cx);
    assert_eq!(app.says("said", cx), None);
    // Back to the songs, then to the words.
    app.click("back", cx);
    assert_eq!(app.says(("song", 0_usize), cx).as_deref(), Some("Song, Band"));
    app.click("back", cx);
    assert!(app.says("state", cx).is_some());
}

#[gpui_kit::test]
fn a_link_shows_what_it_is_to(cx: &mut TestAppContext) {
    let app = App::open("link", "", cx);
    app.type_in(LINK, cx);
    assert_eq!(app.song(cx).as_deref(), Some("Song"));
    assert_eq!(cx.opened_url(), None);
    // With no service chosen yet, choosing one here keeps it.
    app.click("choose", cx);
    app.pick("Deezer", cx);
    assert!(app.kept().contains(r#""service": "DEEZER""#), "{}", app.kept());
    app.click("open", cx);
    assert_eq!(cx.opened_url().as_deref(), Some(LINK));
}

#[gpui_kit::test]
fn an_albums_songs_open_on_their_own(cx: &mut TestAppContext) {
    let app = App::open("album", "", cx);
    app.type_in("https://www.deezer.com/album/7", cx);
    assert_eq!(app.song(cx).as_deref(), Some("Album"));
    app.click(("song", 1_usize), cx);
    assert_eq!(app.song(cx).as_deref(), Some("Other"));
    app.click("back", cx);
    assert_eq!(app.song(cx).as_deref(), Some("Album"));
}

#[gpui_kit::test]
fn a_link_opened_with_the_app_plays_where_its_chosen(cx: &mut TestAppContext) {
    let app = App::open("outside", r#"{"service":"DEEZER"}"#, cx);
    app.app.update(cx, |this, cx| this.find(LINK, true, cx));
    app.settle(cx);
    assert_eq!(cx.opened_url().as_deref(), Some(LINK));
    let shows = App::open("outside-shows", r#"{"service":"DEEZER","link_opens":"Here"}"#, cx);
    shows.app.update(cx, |this, cx| this.find("https://www.deezer.com/album/7", true, cx));
    shows.settle(cx);
    assert_eq!(shows.song(cx).as_deref(), Some("Album"));
    assert_eq!(cx.opened_url().as_deref(), Some(LINK));
}

#[gpui_kit::test]
fn a_service_without_it_offers_the_rest(cx: &mut TestAppContext) {
    let app = App::open("missing", r#"{"service":"DEEZER"}"#, cx);
    app.type_in("https://www.deezer.com/album/7", cx);
    let missing = |app: &App, cx: &mut TestAppContext| {
        app.app.update(cx, |this, _| {
            if let Some(card) = this.card() {
                let url = "https://listen.tidal.com/search?q=album".to_string();
                card.service = Some(Service::Tidal);
                card.opening = Some(Opening { url, how: How::Search, is_unsure: false, is_missing: true, retry: None });
            }
        });
        app.settle(cx);
    };
    missing(&app, cx);
    assert_eq!(app.says("missing", cx).as_deref(), Some("Not on TIDAL"));
    app.click("original", cx);
    assert_eq!(cx.opened_url().as_deref(), Some("https://www.deezer.com/album/7"));
    app.click("search", cx);
    assert_eq!(cx.opened_url().as_deref(), Some("https://listen.tidal.com/search?q=album"));
    // What's copied is the link there is, not a search.
    app.click("copy", cx);
    assert_eq!(cx.read_from_clipboard().and_then(|item| item.text()).as_deref(), Some("https://www.deezer.com/album/7"));
    for (chosen, opened) in [
        (NotFound::Original, "https://www.deezer.com/album/7"),
        (NotFound::Search, "https://listen.tidal.com/search?q=album"),
        (NotFound::Ask, "https://listen.tidal.com/search?q=album"),
    ] {
        app.app.update(cx, |this, cx| {
            this.settings.not_found = chosen;
            this.open(cx);
        });
        assert_eq!(cx.opened_url().as_deref(), Some(opened), "{chosen:?}");
    }
    // Another service is asked for from the menu, and opens by itself.
    app.click("more", cx);
    app.pick("Deezer", cx);
    assert_eq!(cx.opened_url().as_deref(), Some("https://www.deezer.com/album/7"));
}

#[gpui_kit::test]
fn what_goes_wrong_is_said_and_tried_again(cx: &mut TestAppContext) {
    let app = App::open("wrong", "", cx);
    app.type_in("https://example.com/page", cx);
    assert_eq!(app.says("state", cx).as_deref(), Some("That's not a song, album, artist or playlist link."));
    assert_eq!(app.says("retry", cx), None);
    app.web.go_offline(true);
    app.type_in(LINK, cx);
    assert_eq!(app.says("state", cx).as_deref(), Some("Couldn't connect."));
    app.web.go_offline(false);
    app.click("retry", cx);
    assert_eq!(app.song(cx).as_deref(), Some("Song"));
    app.type_in(" ", cx);
    assert_eq!(app.song(cx).as_deref(), Some("Song"));
}

#[gpui_kit::test]
fn emptying_the_field_goes_back_to_the_words(cx: &mut TestAppContext) {
    let app = App::open("empty", "", cx);
    app.type_in("song band", cx);
    app.on(cx, |window, cx| {
        window.press("ctrl-a", cx);
        window.press("backspace", cx);
    });
    app.settle(cx);
    assert!(app.says("state", cx).is_some());
    assert_eq!(app.says("back", cx), None);
}

#[gpui_kit::test]
fn what_plays_shows_with_its_buttons(cx: &mut TestAppContext) {
    let app = App::open("plays", r#"{"service":"DEEZER"}"#, cx);
    assert_eq!(app.says("playing", cx), None);
    app.desk.plays(vec![session(true)]);
    app.look(cx);
    assert_eq!(app.says("playing", cx).as_deref(), Some("Tune, Singer"));
    assert_eq!(app.says("play", cx).as_deref(), Some("Pause"));
    app.click("play", cx);
    // It shows before the player says so.
    assert_eq!(app.says("play", cx).as_deref(), Some("Play"));
    app.click("next", cx);
    // One that can't go back has a button that does nothing.
    app.click("previous", cx);
    assert_eq!(app.desk.pressed(), [Action::Toggle, Action::Next]);
    app.app.update(cx, |this, cx| {
        this.slider.update(cx, |_, cx| cx.emit(SliderEvent::Change(SliderValue::Single(0.5))));
    });
    app.settle(cx);
    assert!(app.app.read_with(cx, |this, _| this.is_sliding));
    app.app.update(cx, |this, cx| {
        this.slider.update(cx, |_, cx| cx.emit(SliderEvent::Release(SliderValue::Single(0.5))));
    });
    app.settle(cx);
    assert_eq!(app.desk.pressed().last(), Some(&Action::Seek(100_000)));
    app.click("playing", cx);
    assert_eq!(app.song(cx).as_deref(), Some("Tune"));
    app.desk.plays(Vec::new());
    app.look(cx);
    assert_eq!(app.says("playing", cx), None);
}

#[gpui_kit::test]
fn a_song_is_named_by_its_sound(cx: &mut TestAppContext) {
    let app = App::open("sound", "", cx);
    app.click("listen", cx);
    assert_eq!(app.says("state", cx).as_deref(), Some("Listening…"));
    assert_eq!(app.says("listen", cx).as_deref(), Some("Stop listening"));
    app.click("listen", cx);
    assert_eq!(app.says("listen", cx).as_deref(), Some("Recognize a song"));
    app.desk.hears(Ok(tone()));
    app.click("listen", cx);
    assert_eq!(app.song(cx).as_deref(), Some("Heard"));
    app.desk.hears(Err(Error::MicrophoneDenied));
    app.click("listen", cx);
    assert_eq!(app.says("state", cx).as_deref(), Some("Crosstune needs the microphone to recognize songs."));
    app.desk.hears(Ok(Vec::new()));
    app.click("retry", cx);
    assert_eq!(app.says("state", cx).as_deref(), Some("Couldn't recognize the song."));
}

#[gpui_kit::test]
fn settings_are_chosen_and_kept(cx: &mut TestAppContext) {
    let app = App::open("settings", "", cx);
    app.click("settings", cx);
    assert_eq!(app.says("service", cx).as_deref(), Some("Music app: Choose app"));
    assert_eq!(app.says("link-opens", cx), None);
    app.click("service", cx);
    app.pick("Qobuz", cx);
    assert_eq!(app.says("link-opens", cx).as_deref(), Some("When I open a link: Play it in Qobuz"));
    for (setting, picked, said) in [
        ("link-opens", "Show it in Crosstune", "When I open a link: Show it in Crosstune"),
        ("not-found", "Search anyway", "When a song isn't found: Search anyway"),
        ("look", "Dark", "Theme: Dark"),
        ("color", "Ocean", "Color: Ocean"),
        ("translate-into", "Português (Brasil)", "Translate into: Português (Brasil)"),
        ("words-size", "150%", "Words size: 150%"),
        ("language", "Español", "Idioma: Español"),
    ] {
        app.click(setting, cx);
        app.pick(picked, cx);
        assert_eq!(app.says(setting, cx).as_deref(), Some(said));
    }
    assert!(cx.update(|cx| cx.theme().is_dark()));
    let kept = Settings::read(&*app.settings);
    let chosen = (kept.service(), kept.link_opens, kept.not_found, kept.language.as_deref());
    assert_eq!(chosen, (Some(Service::Qobuz), LinkOpens::Here, NotFound::Search, Some("es")));
    app.click("privacy", cx);
    assert_eq!(cx.opened_url().as_deref(), Some("https://crosstune.cc/privacy/"));
    app.click("back", cx);
    assert!(app.says("find", cx).is_some());
}

#[gpui_kit::test]
fn the_words_follow_what_plays(cx: &mut TestAppContext) {
    let app = App::open("words", "", cx);
    app.desk.plays(vec![session(true)]);
    app.look(cx);
    // 50 seconds in, at a line's start.
    assert_eq!(app.lit(cx), Some(5));
    app.pass(Duration::from_secs(2), cx);
    assert_eq!(app.lit(cx), Some(6));
    let sung_at = app.top_of(6, cx);
    app.pass(Duration::from_secs(20), cx);
    assert_eq!(app.lit(cx), Some(16));
    assert!((app.top_of(16, cx) - sung_at).abs() < px(80.), "{:?} {sung_at:?}", app.top_of(16, cx));
    // Someone who reads elsewhere is left alone for a while.
    app.on(cx, |window, cx| window.scroll("lines", ScrollDelta::Pixels(point(px(0.), px(300.))), cx));
    app.settle(cx);
    let read_at = app.top_of(16, cx);
    assert!(read_at > sung_at + px(200.));
    app.pass(Duration::from_secs(3), cx);
    assert_eq!(app.top_of(16, cx), read_at);
    app.pass(Duration::from_secs(5), cx);
    assert!(app.top_of(16, cx) < sung_at);
    // A line plays from where it's sung.
    app.click(("line", 18_usize), cx);
    assert_eq!(app.desk.pressed(), [Action::Seek(76_000)]);
    assert_eq!(app.lit(cx), Some(18));
}

#[gpui_kit::test]
fn the_words_are_read_in_latin_letters_and_translated(cx: &mut TestAppContext) {
    let app = App::open("layers", "", cx);
    app.desk.plays(vec![session(false)]);
    app.look(cx);
    let says = |app: &App, cx: &mut TestAppContext| app.line(6, cx).map(|(says, _)| says).unwrap_or_default();
    assert_eq!(says(&app, cx), "Привет, мир");
    app.click("latin", cx);
    assert_eq!(says(&app, cx), "Привет, мир\nPrivet, mir");
    app.click("latin", cx);
    app.web.go_offline(true);
    app.click("translate", cx);
    assert_eq!(app.says("translate-again", cx).as_deref(), Some("Couldn't translate just now."));
    app.web.go_offline(false);
    app.click("translate-again", cx);
    assert_eq!(says(&app, cx), "Привет, мир\nHello, world");
    assert!(app.kept().contains(r#""shows_translation": true"#), "{}", app.kept());
    app.click("translate", cx);
    assert_eq!(says(&app, cx), "Привет, мир");
    // The lines behind the buttons weren't clicked.
    assert_eq!(app.desk.pressed(), []);
}

#[gpui_kit::test]
fn a_cards_words_are_read(cx: &mut TestAppContext) {
    let app = App::open("card-words", "", cx);
    // Nobody has this one's.
    app.type_in(LINK, cx);
    app.click("words", cx);
    assert_eq!(app.says("state", cx).as_deref(), Some("No lyrics found for this song."));
    app.click("back", cx);
    assert_eq!(app.song(cx).as_deref(), Some("Song"));
    app.web.go_offline(true);
    app.click("words", cx);
    assert_eq!(app.says("state", cx).as_deref(), Some("Getting lyrics…"));
    app.pass(Duration::from_secs(5), cx);
    assert_eq!(app.says("state", cx).as_deref(), Some("The service isn't responding. Try again in a moment."));
    app.web.go_offline(false);
    app.click("retry", cx);
    assert_eq!(app.says("state", cx).as_deref(), Some("No lyrics found for this song."));
    // What plays has its words already.
    app.desk.plays(vec![session(true)]);
    app.look(cx);
    app.click("playing", cx);
    app.click("words", cx);
    assert_eq!(app.lit(cx), Some(5));
    assert_eq!(app.says("back", cx), None);
}

#[gpui_kit::test]
fn a_heard_songs_words_follow_it(cx: &mut TestAppContext) {
    let app = App::open("heard-words", "", cx);
    app.desk.hears(Ok(tone()));
    app.click("listen", cx);
    app.click("words", cx);
    assert_eq!(app.line(0, cx), Some(("One line".to_string(), true)));
    app.pass(Duration::from_secs(2), cx);
    assert_eq!(app.lit(cx), Some(1));
    // It plays on something else, which can't be moved from here.
    app.click(("line", 0_usize), cx);
    assert_eq!((app.lit(cx), app.desk.pressed()), (Some(1), Vec::new()));
}

#[gpui_kit::test]
fn a_newer_app_is_told_of(cx: &mut TestAppContext) {
    let app = App::open("newer", "", cx);
    assert_eq!(app.says("newer", cx).as_deref(), Some("Crosstune 99.0.0 is out"));
    app.click("update", cx);
    assert_eq!(cx.opened_url().as_deref(), Some("https://github.com/astrovm/crosstune/releases/tag/desktop-99.0.0"));
    assert_eq!(app.says("newer", cx), None);
    let app = App::open("later", "", cx);
    app.click("later", cx);
    assert_eq!(app.says("newer", cx), None);
}
