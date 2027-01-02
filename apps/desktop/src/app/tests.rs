//! The window as it's used: typed in, clicked, and read by what each part says it is.

use super::settings_page::LICENSES;
use super::sheet::Shown;
use super::*;
use crate::finder::finder;
use crate::picture::tests::of as picture_of;
use crate::pretend::{Desk, Folder, Paper, Pretend};
use crate::settings::NotFound;
use crosstune_core::destination::How;
use crosstune_core::lyrics::{Found, Line, Lyrics};
use crosstune_core::readings::Ruby;
use crosstune_device::{Can, Error, Session};
use futures_util::future::BoxFuture;
use gpui_kit::base::Root;
use gpui_kit::test::TestWindowExt;
use gpui_kit::{TestAppContext, WindowHandle};
use http_client::{AsyncBody, HttpClient};
use image::ImageFormat;
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::{Mutex, PoisonError};
use ureq::http::{HeaderValue, Request, Response};
// GPUI has one of the same name, which a test of it can't be marked with.
use std::prelude::v1::test;

const SONG: &str = r#"{"id":3135556,"title":"Song","duration":200,"link":"https://www.deezer.com/track/3135556","artist":{"id":1,"name":"Band"},"album":{"title":"Album","cover_big":"https://covers.example/1.jpg","cover_medium":"https://covers.example/1.jpg"}}"#;
const LINK: &str = "https://www.deezer.com/track/3135556";
const ALBUM: &str = r#"{"id":7,"title":"Album","artist":{"id":1,"name":"Band"},"nb_tracks":2,"tracks":{"data":[
    {"id":3135556,"title":"Song","duration":200,"artist":{"name":"Band"}},{"id":8,"title":"Other","duration":100,"artist":{"name":"Band"}}]}}"#;

const SELECT_ALL: &str = if cfg!(target_os = "macos") { "cmd-a" } else { "ctrl-a" };

/// What macOS's menu bar says.
fn menus(cx: &mut TestAppContext) -> Vec<String> {
    cx.update(|cx| cx.get_menus()).into_iter().flatten().map(|menu| menu.name.to_string()).collect()
}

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
    folder: Folder,
}

impl App {
    fn open(name: &str, settings: &str, cx: &mut TestAppContext) -> Self {
        Self::open_where(&["en-US", "es-AR"], name, settings, cx)
    }

    /// On a computer in these languages.
    fn open_where(locales: &[&str], name: &str, settings: &str, cx: &mut TestAppContext) -> Self {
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
                    r#"[{"trackName":"Heard","artistName":"Singer","syncedLyrics":"[00:19.00] One line\n[00:22.00] Another line"}]"#,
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
            locales: locales.iter().map(ToString::to_string).collect(),
        };
        let mut app = None;
        let window = cx.open_window(size(px(440.), px(760.)), |window, cx| {
            let view = cx.new(|cx| Crosstune::new(tools, window, cx));
            app = Some(view.clone());
            Root::new(view, window, cx)
        });
        let Some(app) = app else { panic!("no window") };
        let this = Self { window, app, web, desk, settings: paper, folder };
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
            window.press(SELECT_ALL, cx);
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

    /// The player says its song is this long, 12 seconds in.
    fn lasts(&self, seconds: u64, cx: &mut TestAppContext) {
        self.desk.plays(vec![Session { duration_ms: Some(seconds * 1000), position_ms: Some(12_000), ..session(false) }]);
        self.look(cx);
    }

    fn says(&self, id: impl Into<ElementId>, cx: &mut TestAppContext) -> Option<String> {
        self.on(cx, |window, _| window.try_find(id).and_then(|part| part.label().map(str::to_string)))
    }

    /// What the field asks for while it's empty.
    fn asks(&self, cx: &mut TestAppContext) -> Option<String> {
        self.on(cx, |window, _| window.find("find").placeholder().map(str::to_string))
    }

    /// Those marked as chosen in the menu that's open.
    fn marked(&self, among: &[&str], cx: &mut TestAppContext) -> Vec<String> {
        let is_marked = |says: &&&str| self.on(cx, |window, _| window.within("popup-menu").find_by_label(says).checked() == Some(true));
        among.iter().filter(is_marked).map(ToString::to_string).collect()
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

    /// Each line of the words on the page, as it's shown.
    fn lines(&self, cx: &mut TestAppContext) -> Vec<Shown> {
        self.app.read_with(cx, |app, cx| match app.shown.last() {
            Some(Finding::Words(sheet)) => sheet.read(cx).shown(),
            _ => app.sheet.as_ref().map(|sheet| sheet.read(cx).shown()).unwrap_or_default(),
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
    assert_eq!(app.asks(cx).as_deref(), Some("Link or song"));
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
fn a_song_can_be_opened_before_its_known_where(cx: &mut TestAppContext) {
    let app = App::open("early", r#"{"service":"DEEZER"}"#, cx);
    app.type_in(LINK, cx);
    app.app.update(cx, |this, cx| {
        if let Some(card) = this.card() {
            card.opening = None;
        }
        this.look_for_opening(cx);
    });
    app.on(cx, |window, cx| {
        window.render_frame(cx);
        window.click("open", cx);
    });
    assert_eq!(cx.opened_url(), None);
    app.settle(cx);
    assert_eq!(cx.opened_url().as_deref(), Some(LINK));
}

/// The look there is goes on, rather than starting over.
#[gpui_kit::test]
fn open_pressed_while_its_looked_for_waits_for_that_look(cx: &mut TestAppContext) {
    // Nobody can say, so each look asks for it anew.
    let app = App::open("once", r#"{"service":"APPLE_MUSIC"}"#, cx);
    app.type_in(LINK, cx);
    app.web.slow_down(1_000);
    // How often the web is asked until it opens, and how long that takes, pressed this long after the look starts.
    let mut opened_after = |pressed_ms: Option<u64>| {
        cx.update(|cx| cx.open_url("about:blank"));
        let before = app.web.asked_for("://");
        app.app.update(cx, |this, cx| {
            if let Some(card) = this.card() {
                (card.opening, card.opens) = (None, pressed_ms.is_none());
            }
            this.look_for_opening(cx);
        });
        let mut ms = 0;
        while cx.opened_url().as_deref() == Some("about:blank") {
            if pressed_ms == Some(ms) {
                app.app.update(cx, |this, cx| this.open_in(Service::AppleMusic, cx));
            }
            assert!(ms < 60_000, "never opened");
            cx.executor().advance_clock(Duration::from_millis(100));
            cx.run_until_parked();
            ms += 100;
        }
        (app.web.asked_for("://") - before, ms)
    };
    let unpressed = opened_after(None);
    assert!(unpressed.0 > 0 && unpressed.1 >= 1_000, "{unpressed:?}");
    for ms in [100, 900] {
        assert_eq!(opened_after(Some(ms)), unpressed, "{ms}");
    }
    // Another service has nothing to wait for, so it's looked in at once.
    cx.update(|cx| cx.open_url("about:blank"));
    app.app.update(cx, |this, cx| {
        if let Some(card) = this.card() {
            (card.opening, card.opens) = (None, false);
        }
        this.look_for_opening(cx);
    });
    cx.executor().advance_clock(Duration::from_millis(100));
    cx.run_until_parked();
    app.app.update(cx, |this, cx| this.open_in(Service::Deezer, cx));
    app.settle(cx);
    assert_eq!(cx.opened_url().as_deref(), Some(LINK));
}

#[gpui_kit::test]
fn one_asked_to_open_does_so_when_its_found_and_no_later(cx: &mut TestAppContext) {
    let app = App::open("soon", r#"{"service":"DEEZER"}"#, cx);
    let opened_before = |link: &str, then: ElementId, cx: &mut TestAppContext| {
        cx.update(|cx| cx.open_url("about:blank"));
        app.type_in(link, cx);
        app.app.update(cx, |this, cx| {
            if let Some(card) = this.card() {
                card.opening = None;
            }
            this.look_for_opening(cx);
        });
        for id in ["open".into(), then] {
            app.on(cx, |window, cx| {
                window.render_frame(cx);
                window.click(id, cx);
            });
        }
        app.settle(cx);
        cx.opened_url()
    };
    assert_eq!(opened_before(LINK, "open".into(), cx).as_deref(), Some(LINK));
    // Its words are read instead, so it stays here, and has its place once they're left.
    assert_eq!(opened_before(LINK, "words".into(), cx).as_deref(), Some("about:blank"));
    assert_eq!(app.song(cx), None);
    app.click("back", cx);
    assert_eq!(app.song(cx).as_deref(), Some("Song"));
    assert_eq!(cx.opened_url().as_deref(), Some("about:blank"));
    app.click("open", cx);
    assert_eq!(cx.opened_url().as_deref(), Some(LINK));
    // A song picked from an album is what's wanted now, so the album doesn't open, not even once it's back.
    assert_eq!(opened_before("https://www.deezer.com/album/7", ("song", 1_usize).into(), cx).as_deref(), Some("about:blank"));
    app.click("back", cx);
    assert_eq!(app.song(cx).as_deref(), Some("Album"));
    assert_eq!(cx.opened_url().as_deref(), Some("about:blank"));
}

#[gpui_kit::test]
fn an_albums_songs_open_on_their_own(cx: &mut TestAppContext) {
    let app = App::open("album", r#"{"service":"DEEZER"}"#, cx);
    app.type_in("https://www.deezer.com/album/7", cx);
    assert_eq!(app.song(cx).as_deref(), Some("Album"));
    app.click(("song", 1_usize), cx);
    assert_eq!(app.song(cx).as_deref(), Some("Other"));
    app.click("back", cx);
    assert_eq!(app.song(cx).as_deref(), Some("Album"));
    // It's known where it opens, so nothing's looked for again.
    app.app.update(cx, |this, cx| {
        this.look_for_opening(cx);
        assert!(this.waits.opening.is_none());
    });
    app.web.go_offline(true);
    app.click("open", cx);
    assert_eq!(cx.opened_url().as_deref(), Some("https://www.deezer.com/album/7"));
}

#[gpui_kit::test]
fn a_link_opened_with_the_app_plays_where_its_chosen(cx: &mut TestAppContext) {
    let app = App::open("outside", r#"{"service":"DEEZER"}"#, cx);
    app.app.update(cx, |this, cx| this.find(LINK, true, cx));
    app.settle(cx);
    assert_eq!(cx.opened_url().as_deref(), Some(LINK));
    // Tried again, it still goes there.
    const OTHER: &str = "https://www.deezer.com/album/7";
    app.web.go_offline(true);
    app.app.update(cx, |this, cx| this.find(OTHER, true, cx));
    app.settle(cx);
    app.web.go_offline(false);
    app.click("retry", cx);
    assert_eq!(cx.opened_url().as_deref(), Some(OTHER));
    // A text with no music in it isn't looked for as a song's name.
    app.app.update(cx, |this, cx| this.find("typed band, more at https://example.com/news", true, cx));
    app.settle(cx);
    assert_eq!(app.says("state", cx).as_deref(), Some("That's not a song, album, artist or playlist link."));
    let shows = App::open("outside-shows", r#"{"service":"DEEZER","link_opens":"Here"}"#, cx);
    shows.app.update(cx, |this, cx| this.find("https://www.deezer.com/album/7", true, cx));
    shows.settle(cx);
    assert_eq!(shows.song(cx).as_deref(), Some("Album"));
    assert_eq!(cx.opened_url().as_deref(), Some(OTHER));
}

/// The first link a person opens can come before any service is chosen.
#[gpui_kit::test]
fn a_link_opened_with_the_app_opens_once_a_service_is_chosen(cx: &mut TestAppContext) {
    let app = App::open("first", "", cx);
    let choose = |service: Service, cx: &mut TestAppContext| {
        app.on(cx, |window, cx| {
            app.app.update(cx, |this, cx| this.choose(|settings| settings.service = Some(service.key().to_string()), window, cx));
        });
        app.settle(cx);
    };
    app.app.update(cx, |this, cx| this.find(LINK, true, cx));
    app.settle(cx);
    assert_eq!(cx.opened_url(), None);
    choose(Service::Deezer, cx);
    assert_eq!(cx.opened_url().as_deref(), Some(LINK));
    // It opened, so another service only shows where it would.
    cx.update(|cx| cx.open_url("about:blank"));
    choose(Service::Tidal, cx);
    assert_eq!(cx.opened_url().as_deref(), Some("about:blank"));
}

/// A look that failed is done again once it's asked to open there.
#[gpui_kit::test]
fn a_service_that_couldnt_be_asked_is_asked_again(cx: &mut TestAppContext) {
    let app = App::open("unsure", r#"{"service":"DEEZER"}"#, cx);
    app.type_in("https://www.deezer.com/album/7", cx);
    app.app.update(cx, |this, cx| {
        this.waits.opening = None;
        if let Some(opening) = this.card().and_then(|card| card.opening.as_mut()) {
            (opening.is_unsure, opening.url) = (true, "https://www.deezer.com/search/album".to_string());
        }
        this.open_in(Service::Deezer, cx);
    });
    app.settle(cx);
    assert_eq!(cx.opened_url().as_deref(), Some("https://www.deezer.com/album/7"));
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
    app.app.update(cx, |this, _| {
        if let Some(card) = this.card() {
            let url = "https://tidal.com/album/9".to_string();
            card.opening = Some(Opening { url, how: How::Matched, is_unsure: false, is_missing: false, retry: None });
        }
    });
    app.click("copy", cx);
    assert_eq!(cx.read_from_clipboard().and_then(|item| item.text()).as_deref(), Some("https://tidal.com/album/9"));
    for chosen in [NotFound::Ask, NotFound::Original, NotFound::Search] {
        cx.update(|cx| cx.open_url("about:blank"));
        app.app.update(cx, |this, cx| {
            this.settings.not_found = chosen;
            this.open(cx);
            assert_eq!(this.card().and_then(|card| card.link(chosen.into())), Some("https://tidal.com/album/9"), "{chosen:?}");
        });
        assert_eq!(cx.opened_url().as_deref(), Some("https://tidal.com/album/9"), "{chosen:?}");
    }
    missing(&app, cx);
    assert_eq!(app.says("missing", cx).as_deref(), Some("Not on TIDAL"));
    app.click("original", cx);
    assert_eq!(cx.opened_url().as_deref(), Some("https://www.deezer.com/album/7"));
    app.click("search", cx);
    assert_eq!(cx.opened_url().as_deref(), Some("https://listen.tidal.com/search?q=album"));
    for (chosen, opened) in [
        (NotFound::Original, "https://www.deezer.com/album/7"),
        (NotFound::Search, "https://listen.tidal.com/search?q=album"),
        (NotFound::Ask, "about:blank"),
    ] {
        cx.update(|cx| cx.open_url("about:blank"));
        app.app.update(cx, |this, cx| {
            this.settings.not_found = chosen;
            this.open(cx);
        });
        assert_eq!(cx.opened_url().as_deref(), Some(opened), "{chosen:?}");
    }
    // Copied, it's the link there is, unless it's searched for anyway.
    for (chosen, copied) in [
        (NotFound::Search, "https://listen.tidal.com/search?q=album"),
        (NotFound::Original, "https://www.deezer.com/album/7"),
        (NotFound::Ask, "https://www.deezer.com/album/7"),
    ] {
        app.app.update(cx, |this, cx| {
            this.settings.not_found = chosen;
            this.copy_link(cx);
        });
        assert_eq!(cx.read_from_clipboard().and_then(|item| item.text()).as_deref(), Some(copied), "{chosen:?}");
    }
    // One from no service there's a link to, such as a file a player plays, is searched for.
    let file = named(Song { url: Some("file:///music/tune.ogg".to_string()), ..Song::new("Tune", "Band") });
    let album = app.app.update(cx, |this, cx| {
        this.settings.not_found = NotFound::Original;
        let album = this.card().map(|card| std::mem::replace(&mut card.item, file));
        this.open_original(cx);
        album
    });
    assert_eq!(cx.opened_url().as_deref(), Some("about:blank"));
    app.app.update(cx, |this, cx| {
        this.open(cx);
        if let Some((card, album)) = this.card().zip(album) {
            card.item = album;
        }
    });
    assert_eq!(cx.opened_url().as_deref(), Some("https://listen.tidal.com/search?q=album"));
    // One found only for now is looked for again when it's next shown, and a song by nobody is named alone.
    app.app.update(cx, |this, cx| {
        if let Some(opening) = this.card().and_then(|card| card.opening.as_mut()) {
            (opening.is_unsure, opening.is_missing) = (true, false);
        }
        let nobody = Song { title: "Untitled".to_string(), ..Song::default() };
        this.shown.insert(0, Finding::Songs { typed: "untitled".to_string(), songs: vec![nobody] });
        this.look_for_opening(cx);
    });
    assert!(app.app.read_with(cx, |this, _| this.waits.opening.is_some()));
    app.settle(cx);
    // Another service is asked for from the menu, and opens by itself.
    app.click("more", cx);
    assert_eq!(app.marked(&["Deezer", "Qobuz", "Spotify", "TIDAL"], cx), ["TIDAL"]);
    app.pick("Deezer", cx);
    assert_eq!(cx.opened_url().as_deref(), Some("https://www.deezer.com/album/7"));
    app.click("back", cx);
    assert_eq!(app.says(("song", 0_usize), cx).as_deref(), Some("Untitled"));
}

#[gpui_kit::test]
fn what_was_to_open_in_one_service_opens_in_no_other(cx: &mut TestAppContext) {
    let app = App::open("changed", r#"{"service":"SPOTIFY"}"#, cx);
    app.type_in("https://www.deezer.com/album/7", cx);
    cx.update(|cx| cx.open_url("about:blank"));
    // Another service is chosen for good while this one is still looked in.
    app.on(cx, |window, cx| {
        app.app.update(cx, |this, cx| {
            this.open_in(Service::Tidal, cx);
            assert!(this.waits.opening.is_some());
            this.choose(|settings| settings.service = Some(Service::Deezer.key().to_string()), window, cx);
        });
    });
    app.settle(cx);
    assert_eq!(cx.opened_url().as_deref(), Some("about:blank"));
    app.click("open", cx);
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
    assert_eq!(cx.opened_url(), None);
    app.type_in(" ", cx);
    assert_eq!(app.song(cx).as_deref(), Some("Song"));
    for (status, said) in [
        (404, "Not found. It may be private or deleted."),
        (429, "The service is busy."),
        (503, "The service isn't responding. Try again in a moment."),
        (200, "Couldn't read the details of this link."),
    ] {
        app.web.answer("api.deezer.com/track/3135556", status, "");
        app.type_in(LINK, cx);
        app.pass(Duration::from_secs(5), cx);
        assert_eq!(app.says("state", cx).as_deref(), Some(said), "{status}");
        assert_eq!(app.says("retry", cx).is_some(), status != 404, "{status}");
    }
    // With no one to ask there can be such a song.
    app.web.go_offline(true);
    app.type_in("nobody's song", cx);
    assert_eq!(app.says("state", cx).as_deref(), Some("Couldn't connect."));
    app.web.go_offline(false);
    app.web.answer("api.deezer.com/search/track", 200, r#"{"data":[]}"#);
    app.click("retry", cx);
    assert_eq!(app.says("state", cx).as_deref(), Some("No songs found for “nobody's song”."));
}

/// Where the covers are, and how often each was asked for.
#[derive(Default)]
struct Gallery {
    asked: Mutex<Vec<String>>,
    is_closed: AtomicBool,
}

impl HttpClient for Gallery {
    fn user_agent(&self) -> Option<&HeaderValue> {
        None
    }

    fn proxy(&self) -> Option<&http_client::Url> {
        None
    }

    fn send(&self, request: Request<AsyncBody>) -> BoxFuture<'static, anyhow::Result<Response<AsyncBody>>> {
        self.asked.lock().unwrap_or_else(PoisonError::into_inner).push(request.uri().path().to_string());
        let is_closed = self.is_closed.load(Ordering::Relaxed);
        Box::pin(async move {
            anyhow::ensure!(!is_closed, "closed");
            Ok(Response::new(AsyncBody::from(picture_of(8, 8, ImageFormat::Png)?)))
        })
    }
}

#[gpui_kit::test]
fn covers_are_kept_while_theyre_shown(cx: &mut TestAppContext) {
    let app = App::open("covers", "", cx);
    let gallery = Arc::new(Gallery::default());
    cx.update(|cx| cx.set_http_client(gallery.clone()));
    let asked = |path: &str| gallery.asked.lock().unwrap_or_else(PoisonError::into_inner).iter().filter(|asked| *asked == path).count();
    let show = |cover: &str, cx: &mut TestAppContext| {
        let song = Song { artwork: Some(format!("https://covers.example/{cover}")), ..Song::new("Song", "Band") };
        app.app.update(cx, |this, cx| this.show_song(song, cx));
        // Its picture comes, and then it's drawn.
        for _ in 0..3 {
            app.settle(cx);
            app.app.update(cx, |_, cx| cx.notify());
        }
    };
    for at in 0..40 {
        show(&at.to_string(), cx);
    }
    assert_eq!(app.app.read_with(cx, |this, cx| this.covers.read(cx).count()), 1);
    // One that stays is asked for once, and one that comes back again.
    assert_eq!((asked("/39"), asked("/0")), (1, 1));
    show("0", cx);
    assert_eq!(asked("/0"), 2);
    // One that couldn't be loaded isn't asked for over and over while it's there, but it is the next time.
    gallery.is_closed.store(true, Ordering::Relaxed);
    show("lost", cx);
    assert_eq!(asked("/lost"), 1);
    show("1", cx);
    show("lost", cx);
    assert_eq!(asked("/lost"), 2);
}

#[gpui_kit::test]
fn a_long_playlists_covers_come_as_its_scrolled(cx: &mut TestAppContext) {
    let app = App::open("many-covers", "", cx);
    let gallery = Arc::new(Gallery::default());
    cx.update(|cx| cx.set_http_client(gallery.clone()));
    let track = |at: usize| Song { artwork: Some(format!("https://covers.example/{at}")), ..Song::new(&format!("Song {at}"), "Band") };
    let list = Song { item: ItemType::Playlist, tracks: (0..500).map(track).collect(), ..Song::new("Mix", "Someone") };
    app.app.update(cx, |this, cx| this.show_song(list, cx));
    app.settle(cx);
    let asked = || {
        let asked = std::mem::take(&mut *gallery.asked.lock().unwrap_or_else(PoisonError::into_inner));
        let mut asked: Vec<usize> = asked.iter().filter_map(|path| path.strip_prefix('/')?.parse().ok()).collect();
        asked.sort_unstable();
        asked
    };
    let first = asked();
    assert!((8..30).contains(&first.len()) && first.iter().copied().eq(0..first.len()), "{first:?}");
    // The next one down is there before it's seen, and those far above are let go.
    app.on(cx, |window, cx| window.scroll(("song", 0_usize), ScrollDelta::Pixels(point(px(0.), px(-120.))), cx));
    app.settle(cx);
    let next = asked();
    assert!((1..5).contains(&next.len()) && next.first() == Some(&first.len()), "{next:?}");
    app.on(cx, |window, cx| window.scroll(("song", 2_usize), ScrollDelta::Pixels(point(px(0.), px(-1_000_000.))), cx));
    app.settle(cx);
    let last = asked();
    assert!((8..30).contains(&last.len()) && last.last() == Some(&499), "{last:?}");
    app.app.update(cx, |_, cx| cx.notify());
    app.settle(cx);
    assert_eq!(app.app.read_with(cx, |this, cx| this.covers.read(cx).count()), last.len());
}

#[gpui_kit::test]
fn an_item_says_what_it_is(cx: &mut TestAppContext) {
    let app = App::open("kinds", "", cx);
    let picture = r#""picture_xl":"https://covers.example/1.jpg","cover_xl":"https://covers.example/1.jpg""#;
    app.web.answer("api.deezer.com/artist/9", 200, &format!(r#"{{"id":9,"name":"Band",{picture}}}"#));
    app.web.answer("api.deezer.com/playlist/9", 200, r#"{"id":9,"title":"Mix","creator":{"name":"Someone"},"tracks":{"data":[]}}"#);
    for (link, title, about) in [
        ("https://www.deezer.com/artist/9", "Band", "Artist"),
        ("https://www.deezer.com/playlist/9", "Mix", "Playlist"),
        ("https://www.deezer.com/album/7", "Album", "Album · Band"),
        (LINK, "Song", "Band · Album"),
    ] {
        app.type_in(link, cx);
        assert_eq!(app.song(cx).as_deref(), Some(title));
        assert_eq!(app.says("item", cx), Some(format!("{title}, {about}")));
    }
}

#[gpui_kit::test]
fn a_video_that_is_no_music_opens_in_the_browser(cx: &mut TestAppContext) {
    let app = App::open("video", r#"{"service":"DEEZER"}"#, cx);
    let kind = r#"{"contents":{"watchEndpointMusicConfig":{"musicVideoType":"MUSIC_VIDEO_TYPE_UGC"}}}"#;
    app.web.answer("youtubei/v1/next", 200, kind);
    app.web.answer("youtubei/v1/player", 200, r#"{"microformat":{"playerMicroformatRenderer":{"category":"Education"}}}"#);
    for id in ["dQw4w9WgXcQ", "dQw4w9WgXcR"] {
        // Whatever is around it.
        let around = if id.ends_with('R') { "https://example.com/news " } else { "" };
        app.app.update(cx, |this, cx| this.find(&format!("{around}https://youtu.be/{id}"), true, cx));
        app.settle(cx);
        assert_eq!(cx.opened_url(), Some(format!("https://www.youtube.com/watch?v={id}")));
        assert_eq!(app.song(cx), None);
    }
}

#[gpui_kit::test]
fn another_service_is_looked_in_at_once(cx: &mut TestAppContext) {
    let app = App::open("another", r#"{"service":"TIDAL"}"#, cx);
    app.type_in("song band", cx);
    app.click(("song", 0_usize), cx);
    app.click("settings", cx);
    app.click("service", cx);
    app.pick("Deezer", cx);
    app.click("back", cx);
    app.click("open", cx);
    assert_eq!(cx.opened_url().as_deref(), Some(LINK));
}

/// Amazon Music says of no song whether it has it, so there's only its search to open, and to give someone who's there.
#[gpui_kit::test]
fn whats_copied_is_the_address_in_the_service_chosen(cx: &mut TestAppContext) {
    let app = App::open("copied", r#"{"service":"AMAZON_MUSIC"}"#, cx);
    app.type_in(LINK, cx);
    app.click("open", cx);
    let search = cx.opened_url();
    assert_eq!(search.as_deref(), Some("https://music.amazon.com/search/Song%20Band"));
    app.click("copy", cx);
    assert_eq!(cx.read_from_clipboard().and_then(|item| item.text()), search);
    // While it's looked for, the only one known is another's, so there's none to copy yet.
    app.app.update(cx, |this, cx| {
        let Some(card) = this.card() else { panic!("no card") };
        card.opening = None;
        assert_eq!(card.link(Missing::Search), None);
        cx.write_to_clipboard(ClipboardItem::new_string("before".to_string()));
        this.copy_link(cx);
    });
    app.click("copy", cx);
    assert_eq!(cx.read_from_clipboard().and_then(|item| item.text()).as_deref(), Some("before"));
    // It's its own until a service is chosen, when it has one.
    app.app.update(cx, |this, _| {
        let Some(card) = this.card() else { panic!("no card") };
        card.service = None;
        assert_eq!(card.link(Missing::Search), Some(LINK));
        card.item = named(Song::new("Song", "Band"));
        assert_eq!(card.link(Missing::Search), None);
    });
}

/// Another recording can be as long as the player said at first, and not as it says now.
#[gpui_kit::test]
fn the_song_playing_is_looked_for_as_long_as_its_player_says_now(cx: &mut TestAppContext) {
    let app = App::open("corrected", "", cx);
    for seconds in [200, 202] {
        app.lasts(seconds, cx);
        app.app.update(cx, |this, cx| {
            this.show_playing(cx);
            let [Finding::Card(card)] = this.shown.as_slice() else { panic!("no card") };
            assert_eq!(card.item.song.length_ms, Some(seconds * 1000));
        });
    }
}

/// Something may end between the frame someone clicks in and the click.
#[gpui_kit::test]
fn a_button_whose_song_is_gone_does_nothing(cx: &mut TestAppContext) {
    let app = App::open("gone", r#"{"service":"DEEZER"}"#, cx);
    let press_all = |this: &mut Crosstune, window: &mut Window, cx: &mut Context<Crosstune>| {
        this.show_words(window, cx);
        this.show_playing(cx);
        this.open_in(Service::Deezer, cx);
        this.open(cx);
        this.open_search(cx);
        this.open_original(cx);
        this.copy_link(cx);
        this.press(Action::Toggle, cx);
    };
    app.on(cx, |window, cx| app.app.update(cx, |this, cx| press_all(this, window, cx)));
    app.settle(cx);
    assert_eq!((cx.opened_url(), app.desk.pressed()), (None, Vec::new()));
    assert!(app.says("state", cx).is_some() && app.says("said", cx).is_none());
    // Nor does one pressed before it's known where the song is.
    app.web.go_offline(true);
    app.app.update(cx, |this, cx| {
        this.show_song(Song { title: "Song".to_string(), artist: "Band".to_string(), ..Song::default() }, cx);
        this.open(cx);
        this.open_search(cx);
    });
    assert_eq!(cx.opened_url(), None);
}

#[gpui_kit::test]
fn words_read_before_its_known_where_the_song_is(cx: &mut TestAppContext) {
    let app = App::open("before", r#"{"service":"DEEZER"}"#, cx);
    app.on(cx, |window, cx| {
        app.app.update(cx, |this, cx| {
            this.show_song(Song { title: "Song".to_string(), artist: "Band".to_string(), ..Song::default() }, cx);
            this.show_words(window, cx);
        });
    });
    app.settle(cx);
    app.click("back", cx);
    app.click("open", cx);
    assert_eq!(cx.opened_url().as_deref(), Some(LINK));
}

#[gpui_kit::test]
fn a_closed_window_looks_at_nothing(cx: &mut TestAppContext) {
    let app = App::open("closed", "", cx);
    app.look(cx);
    let looks = app.desk.looks();
    assert!(looks > 1);
    app.on(cx, |window, _| window.remove_window());
    for _ in 0..5 {
        cx.executor().advance_clock(LOOK_EVERY);
        cx.run_until_parked();
    }
    // The one already waiting finds the window gone.
    assert!(app.desk.looks() <= looks + 1);
}

#[gpui_kit::test]
fn emptying_the_field_goes_back_to_the_words(cx: &mut TestAppContext) {
    let app = App::open("empty", "", cx);
    app.type_in("song band", cx);
    app.on(cx, |window, cx| {
        window.press(SELECT_ALL, cx);
        window.press("backspace", cx);
    });
    app.settle(cx);
    assert!(app.says("state", cx).is_some());
    assert_eq!(app.says("back", cx), None);
}

#[gpui_kit::test]
fn the_slider_moves_only_the_song_its_held_in(cx: &mut TestAppContext) {
    let app = App::open("slider", "", cx);
    let slides = |event: SliderEvent, cx: &mut TestAppContext| {
        app.app.update(cx, |this, cx| this.slider.0.update(cx, |_, cx| cx.emit(event)));
        app.settle(cx);
    };
    let to = |far: f32| SliderValue::Single(far);
    let other = Session { title: "Other".to_string(), ..session(true) };
    app.desk.plays(vec![session(true)]);
    app.look(cx);
    // Let go of only once the next song plays.
    slides(SliderEvent::Change(to(0.5)), cx);
    app.desk.plays(vec![other.clone()]);
    app.look(cx);
    assert_eq!(app.says("playing", cx).as_deref(), Some("Other, Singer"));
    slides(SliderEvent::Change(to(0.6)), cx);
    slides(SliderEvent::Release(to(0.6)), cx);
    assert_eq!(app.desk.pressed(), []);
    // The player went on to the next one, and nobody has looked yet.
    slides(SliderEvent::Change(to(0.5)), cx);
    app.desk.plays(vec![session(true)]);
    slides(SliderEvent::Release(to(0.5)), cx);
    assert_eq!(app.desk.pressed(), []);
    app.look(cx);
    // Nobody can say what it plays.
    slides(SliderEvent::Change(to(0.5)), cx);
    app.desk.refuses(true);
    slides(SliderEvent::Release(to(0.5)), cx);
    assert_eq!(app.desk.pressed(), []);
    app.desk.refuses(false);
    app.look(cx);
    // Another player is at the same song by now, somewhere else in it.
    slides(SliderEvent::Change(to(0.5)), cx);
    app.desk.plays(vec![session(false), Session { id: "another".to_string(), ..session(true) }]);
    app.look(cx);
    slides(SliderEvent::Release(to(0.5)), cx);
    assert_eq!(app.desk.pressed(), []);
    // Another track, of the same name.
    let track = |id: &str| Session { track: Some(id.to_string()), ..session(true) };
    app.desk.plays(vec![track("1")]);
    app.look(cx);
    slides(SliderEvent::Change(to(0.5)), cx);
    app.desk.plays(vec![track("2")]);
    app.look(cx);
    slides(SliderEvent::Release(to(0.5)), cx);
    assert_eq!(app.desk.pressed(), []);
    // Its player no longer says how long it is, so nobody can say where half of it is.
    slides(SliderEvent::Change(to(0.5)), cx);
    app.desk.plays(vec![Session { duration_ms: None, ..track("2") }]);
    app.look(cx);
    slides(SliderEvent::Release(to(0.5)), cx);
    assert_eq!(app.desk.pressed(), []);
    app.desk.plays(vec![session(true)]);
    app.look(cx);
    slides(SliderEvent::Change(to(0.5)), cx);
    // Its album comes late.
    app.desk.plays(vec![Session { album: "Album".to_string(), ..session(true) }]);
    app.look(cx);
    slides(SliderEvent::Release(to(0.5)), cx);
    assert_eq!(app.desk.pressed(), [Action::Seek(100_000)]);
    // Let go of where it wasn't held.
    slides(SliderEvent::Release(to(0.6)), cx);
    assert_eq!(app.desk.pressed().len(), 1);
}

#[gpui_kit::test]
fn a_slider_that_goes_away_while_its_held_lets_go(cx: &mut TestAppContext) {
    let app = App::open("held", "", cx);
    let ad = Session { ad: true, ..session(true) };
    let stuck = Session { can: Can::default(), ..session(true) };
    let timeless = Session { duration_ms: None, ..session(true) };
    for gone in [vec![], vec![ad], vec![stuck], vec![timeless]] {
        app.desk.plays(vec![session(true)]);
        app.look(cx);
        let held = app.app.read_with(cx, |this, _| this.slider.0.clone());
        let far = |cx: &mut TestAppContext| app.app.read_with(cx, |this, cx| this.slider.0.read(cx).value());
        held.update(cx, |_, cx| cx.emit(SliderEvent::Change(SliderValue::Single(0.75))));
        app.look(cx);
        assert_eq!(app.app.read_with(cx, |this, _| this.slider.0.clone()), held);
        app.desk.plays(gone);
        app.look(cx);
        // Let go of where no one can see it, it says so only at the next click.
        app.desk.plays(vec![session(true)]);
        app.look(cx);
        assert_eq!(far(cx), SliderValue::Single(0.25));
        held.update(cx, |_, cx| cx.emit(SliderEvent::Release(SliderValue::Single(0.75))));
        app.settle(cx);
        assert_eq!(app.desk.pressed(), []);
    }
}

#[gpui_kit::test]
fn what_plays_goes_on_when_a_look_fails(cx: &mut TestAppContext) {
    let app = App::open("fails", "", cx);
    app.desk.plays(vec![session(true)]);
    app.look(cx);
    let words = |cx: &mut TestAppContext| app.app.read_with(cx, |this, _| this.sheet.clone());
    let shown = words(cx);
    assert!(shown.is_some());
    // Twice in a row, and again once it has answered.
    for _ in 0..2 {
        app.desk.fails(2);
        for _ in 0..3 {
            app.look(cx);
            assert_eq!(words(cx), shown);
        }
    }
    // It hangs.
    app.desk.fails(3);
    app.look(cx);
    app.look(cx);
    assert_eq!(app.says("playing", cx).as_deref(), Some("Tune, Singer"));
    app.look(cx);
    assert_eq!(app.says("playing", cx), None);
}

/// The players are asked every second, and one asked just before a button was pressed says how it was then.
#[gpui_kit::test]
fn a_look_from_before_a_button_was_pressed_changes_nothing(cx: &mut TestAppContext) {
    let app = App::open("slow-look", "", cx);
    app.desk.plays(vec![session(true)]);
    app.look(cx);
    let (answer, waits) = smol::channel::bounded(1);
    app.desk.looks_slowly(waits);
    app.look(cx);
    app.click("play", cx);
    assert!(answer.try_send(()).is_ok());
    app.settle(cx);
    assert_eq!(app.says("play", cx).as_deref(), Some("Play"));
    // The next one says how it is.
    app.look(cx);
    assert_eq!(app.says("play", cx).as_deref(), Some("Pause"));
}

#[gpui_kit::test]
fn what_plays_shows_with_its_buttons(cx: &mut TestAppContext) {
    let app = App::open("plays", r#"{"service":"DEEZER"}"#, cx);
    assert_eq!(app.says("playing", cx), None);
    app.desk.plays(vec![session(true)]);
    app.look(cx);
    assert_eq!(app.says("playing", cx).as_deref(), Some("Tune, Singer"));
    assert_eq!(app.app.read_with(cx, |this, cx| this.slider.0.read(cx).value()), SliderValue::Single(0.25));
    assert_eq!(app.says("play", cx).as_deref(), Some("Pause"));
    app.click("play", cx);
    // It shows before the player says so.
    assert_eq!(app.says("play", cx).as_deref(), Some("Play"));
    app.click("next", cx);
    // One that can't go back has a button that does nothing.
    app.click("previous", cx);
    assert_eq!(app.desk.pressed(), [Action::Toggle, Action::Next]);
    app.desk.plays(vec![Session { can: Can { previous: true, ..session(true).can }, ..session(true) }]);
    app.look(cx);
    app.click("previous", cx);
    assert_eq!(app.desk.pressed(), [Action::Toggle, Action::Next, Action::Previous]);
    app.app.update(cx, |this, cx| {
        this.slider.0.update(cx, |_, cx| cx.emit(SliderEvent::Change(SliderValue::Single(0.5))));
    });
    app.settle(cx);
    assert!(app.app.read_with(cx, |this, _| this.slides.is_some()));
    app.app.update(cx, |this, cx| {
        this.slider.0.update(cx, |_, cx| cx.emit(SliderEvent::Release(SliderValue::Single(0.5))));
    });
    app.settle(cx);
    assert_eq!(app.desk.pressed().last(), Some(&Action::Seek(100_000)));
    assert!(app.app.read_with(cx, |this, _| this.slides.is_none()));
    app.app.update(cx, |this, _| this.cover = Some("https://covers.example/2.jpg".to_string()));
    app.click("playing", cx);
    assert_eq!(app.song(cx).as_deref(), Some("Tune"));
    let cover = app.app.update(cx, |this, _| this.card().and_then(|card| card.item.song.artwork.clone()));
    assert_eq!(cover.as_deref(), Some("https://covers.example/2.jpg"));
    // A player that's gone or can't be moved changes nothing here.
    app.desk.gets_stuck();
    app.click("next", cx);
    assert_eq!(app.desk.pressed().last(), Some(&Action::Next));
    let far = |app: &App, cx: &mut TestAppContext| app.on(cx, |window, _| window.try_find("progress").and_then(|bar| bar.numeric_value()));
    assert_eq!(far(&app, cx), None);
    app.desk.plays(vec![Session { can: Can::default(), ..session(false) }]);
    app.look(cx);
    assert_eq!(app.says("playing", cx).as_deref(), Some("Tune, Singer"));
    assert_eq!(far(&app, cx), Some(25.));
    assert_eq!(app.says("progress", cx).as_deref(), Some("Tune"));
    app.desk.plays(vec![Session { can: Can::default(), duration_ms: Some(0), ..session(false) }]);
    app.look(cx);
    assert_eq!(far(&app, cx), None);
    assert_eq!(app.app.read_with(cx, |this, cx| this.slider.0.read(cx).value()), SliderValue::Single(0.25));
    app.desk.plays(Vec::new());
    app.look(cx);
    assert_eq!(app.says("playing", cx), None);
}

#[gpui_kit::test]
fn a_song_on_spotify_has_its_link_and_a_cover_spotify_isnt_asked_for(cx: &mut TestAppContext) {
    let app = App::open("uri", "", cx);
    app.web.answer("open.spotify.com/oembed", 200, r#"{"thumbnail_url":"https://covers.example/told.jpg"}"#);
    let uri = Some("spotify:track:4aawyAB9vmqN3uQ7FjRGTy".to_string());
    app.desk.plays(vec![Session { title: "Song".to_string(), artist: "Band".to_string(), url: uri, ..session(true) }]);
    app.look(cx);
    assert_eq!(app.app.read_with(cx, |this, _| this.cover.clone()).as_deref(), Some("https://covers.example/1.jpg"));
    app.click("playing", cx);
    app.click("copy", cx);
    let page = Some("https://open.spotify.com/track/4aawyAB9vmqN3uQ7FjRGTy");
    assert_eq!(cx.read_from_clipboard().and_then(|item| item.text()).as_deref(), page);
    app.app.update(cx, |this, cx| this.open_original(cx));
    assert_eq!(cx.opened_url().as_deref(), page);
}

#[gpui_kit::test]
fn players_it_may_not_ask_are_said_so(cx: &mut TestAppContext) {
    let app = App::open("refused", "", cx);
    app.desk.refuses(true);
    app.look(cx);
    assert_eq!(app.says("state", cx).as_deref(), Some("Let Crosstune see and control the song playing in your music app."));
    assert_eq!(app.says("allow", cx).as_deref(), Some("Open settings"));
    app.click("allow", cx);
    assert_eq!(cx.opened_url().as_deref(), Some("x-apple.systempreferences:com.apple.preference.security?Privacy_Automation"));
    // Allowed, it shows what plays with nothing else to press.
    app.desk.refuses(false);
    app.look(cx);
    assert_eq!(app.says("state", cx).as_deref(), Some("Play something, and its lyrics show here."));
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
    app.web.go_offline(true);
    app.desk.hears(Ok(tone()));
    app.click("retry", cx);
    assert_eq!(app.says("state", cx).as_deref(), Some("Couldn't connect."));
    app.web.go_offline(false);
    app.web.answer("amp.shazam.com", 429, "");
    app.desk.hears(Ok(tone()));
    app.click("retry", cx);
    assert_eq!(app.says("state", cx).as_deref(), Some("Song recognition isn't available right now."));
}

#[gpui_kit::test]
fn a_song_is_named_before_the_microphone_ends(cx: &mut TestAppContext) {
    let app = App::open("along", "", cx);
    // Nobody speaks for the first step of it.
    let mut sound = vec![0; 48_000];
    sound.extend(tone());
    app.desk.hears_so_far(sound);
    app.click("listen", cx);
    assert_eq!(app.song(cx).as_deref(), Some("Heard"));
    assert_eq!(app.says("listen", cx).as_deref(), Some("Recognize a song"));
    // The first step of it, three seconds, was heard by then.
    let place = app.app.update(cx, |this, cx| {
        let now = cx.background_executor().now();
        this.card().and_then(|card| card.heard.as_ref()).map(|place| (place.position_ms, now - place.at))
    });
    assert_eq!(place, Some((10_000, Duration::from_secs(3))));
}

#[gpui_kit::test]
fn settings_are_chosen_and_kept(cx: &mut TestAppContext) {
    let app = App::open("settings", "", cx);
    app.click("settings", cx);
    assert_eq!(app.says("service", cx).as_deref(), Some("Music app: Choose app"));
    assert_eq!(app.says("link-opens", cx), None);
    assert_eq!(app.says("title", cx).as_deref(), Some("Settings"));
    app.click("service", cx);
    assert!(app.marked(&["Deezer", "Qobuz"], cx).is_empty());
    app.pick("Qobuz", cx);
    app.click("service", cx);
    assert_eq!(app.marked(&["Deezer", "Qobuz"], cx), ["Qobuz"]);
    app.pick("Qobuz", cx);
    assert_eq!(app.says("link-opens", cx).as_deref(), Some("When I open a link: Play it in Qobuz"));
    for (setting, picked, said) in [
        ("link-opens", "Show it in Crosstune", "When I open a link: Show it in Crosstune"),
        ("not-found", "Search anyway", "When a song isn't found: Search anyway"),
        ("link-opens", "Play it in Qobuz", "When I open a link: Play it in Qobuz"),
        ("link-opens", "Show it in Crosstune", "When I open a link: Show it in Crosstune"),
        ("look", "Light", "Theme: Light"),
        ("look", "Dark", "Theme: Dark"),
        ("color", "Ocean", "Color: Ocean"),
        ("translate-into", "App language", "Translate into: App language"),
        ("translate-into", "Português (Brasil)", "Translate into: Português (Brasil)"),
        ("words-size", "150%", "Words size: 150%"),
        ("language", "Español", "Idioma: Español"),
    ] {
        app.click(setting, cx);
        app.pick(picked, cx);
        assert_eq!(app.says(setting, cx).as_deref(), Some(said));
    }
    assert!(cx.update(|cx| cx.theme().is_dark()));
    assert_eq!(menus(cx), ["Crosstune", "Ventana"]);
    // Back to the system's own, the first of a menu that opens at what's chosen.
    app.click("language", cx);
    app.on(cx, |window, cx| {
        let chosen = window.within("popup-menu").find_by_label("Español").path().last().cloned();
        let Some(chosen) = chosen else { panic!("nothing is chosen") };
        window.within("popup-menu").scroll(chosen, ScrollDelta::Pixels(point(px(0.), px(2_000.))), cx);
    });
    app.pick("Predeterminado del sistema", cx);
    assert_eq!(app.says("language", cx).as_deref(), Some("Language: System default"));
    assert_eq!(Settings::read(&*app.settings).language, None);
    assert_eq!(menus(cx), ["Crosstune", "Window"]);
    app.click("language", cx);
    app.pick("Español", cx);
    let kept = Settings::read(&*app.settings);
    let chosen = (kept.service(), kept.link_opens, kept.not_found, kept.language.as_deref());
    assert_eq!(chosen, (Some(Service::Qobuz), LinkOpens::Here, NotFound::Search, Some("es")));
    app.click("privacy", cx);
    assert_eq!(cx.opened_url().as_deref(), Some("https://crosstune.cc/privacy/"));
    // Only a release has them.
    assert_eq!(app.says("licenses", cx).is_none(), LICENSES.is_empty());
    let page = app.folder.path().join("licenses.html");
    // A pipe that no one reads can be in its place.
    #[cfg(unix)]
    assert!(
        std::fs::create_dir_all(app.folder.path()).is_ok()
            && std::process::Command::new("mkfifo").arg(&page).status().is_ok_and(|made| made.success())
    );
    app.app.update(cx, |this, cx| this.show_licenses(cx));
    assert!(page.is_file() && cx.opened_path() == Some(page.clone()));
    // With nowhere to write it, there's nothing to open.
    assert!(std::fs::remove_dir_all(app.folder.path()).and_then(|()| std::fs::write(app.folder.path(), "")).is_ok());
    app.app.update(cx, |this, cx| this.show_licenses(cx));
    assert!(!page.exists() && std::fs::remove_file(app.folder.path()).is_ok());
    app.click("back", cx);
    assert_eq!((app.asks(cx).as_deref(), app.says("title", cx)), (Some("Link o canción"), None));
    // Its own language is the one spoken where the person is.
    app.app.update(cx, |this, _| {
        for (language, into) in [("es", "es-AR"), ("en", "en-US"), ("de", "de")] {
            (this.settings.language, this.settings.translate_into) = (Some(language.to_string()), None);
            assert_eq!(this.reading().into, into);
        }
    });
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
    // Five seconds, and no longer.
    for wait in [2_000, 100] {
        app.pass(Duration::from_millis(wait), cx);
        app.on(cx, |window, cx| window.render_frame(cx));
    }
    assert!(app.top_of(16, cx) < read_at);
    app.pass(Duration::from_secs(3), cx);
    assert!(app.top_of(16, cx) < sung_at);
    // A line plays from where it's sung.
    app.click(("line", 18_usize), cx);
    assert_eq!(app.desk.pressed(), [Action::Seek(76_000)]);
    assert_eq!(app.lit(cx), Some(18));
}

#[gpui_kit::test]
fn a_page_moved_by_a_rounding_is_no_one_reading_elsewhere(cx: &mut TestAppContext) {
    for (name, moved, is_followed) in [("moved-little", 1., true), ("moved-more", 2., false)] {
        let app = App::open(name, "", cx);
        app.desk.plays(vec![Session { position_ms: Some(100_000), ..session(true) }]);
        app.look(cx);
        app.pass(Duration::from_millis(3_500), cx);
        assert_eq!(app.lit(cx), Some(31), "{name}");
        let sung_at = app.top_of(31, cx);
        app.on(cx, |window, cx| window.scroll("lines", ScrollDelta::Pixels(point(px(0.), px(moved))), cx));
        app.pass(Duration::from_secs(2), cx);
        assert_eq!((app.lit(cx), app.top_of(32, cx) == sung_at), (Some(32), is_followed), "{name}");
    }
}

#[gpui_kit::test]
fn the_line_being_sung_stays_in_place_as_what_goes_with_it_comes_and_goes(cx: &mut TestAppContext) {
    // Halfway, by its top, and at the end, where a page that gets shorter moves by itself, by its foot.
    for (name, seconds, line, is_last) in [("place-top", 100, 30, false), ("place-foot", 190, 59, true)] {
        let app = App::open(name, "", cx);
        app.desk.plays(vec![Session { position_ms: Some(seconds * 1000), ..session(false) }]);
        app.look(cx);
        app.pass(Duration::from_secs(1), cx);
        assert_eq!(app.lit(cx), Some(line), "{name}");
        let place = |cx: &mut TestAppContext| {
            let bounds = app.on(cx, |window, _| window.find(("line", line)).bounds());
            if is_last { bounds.bottom() } else { bounds.top() }
        };
        let sung_at = place(cx);
        for tool in ["latin", "translate", "latin", "translate"] {
            app.click(tool, cx);
            app.pass(Duration::from_secs(1), cx);
            let now_at = place(cx);
            assert!((now_at - sung_at).abs() < px(2.), "{name} {tool}: {now_at:?} {sung_at:?}");
        }
        // Someone who reads elsewhere still is after it.
        app.on(cx, |window, cx| window.scroll("lines", ScrollDelta::Pixels(point(px(0.), px(300.))), cx));
        app.settle(cx);
        app.click("latin", cx);
        app.pass(Duration::from_secs(3), cx);
        assert!(place(cx) > sung_at + px(200.), "{name}");
        app.pass(Duration::from_secs(3), cx);
        assert!((place(cx) - sung_at).abs() < px(2.), "{name}");
    }
}

/// Copies of the song's words, by how long each says its recording is, with a line from the 48th second on.
fn copies(of: &[(Option<u32>, &str)]) -> String {
    let copy = |(seconds, line): &(Option<u32>, &str)| {
        let length = seconds.map_or("null".to_string(), |seconds| seconds.to_string());
        let timed = format!("[00:48.00] {line}\\n[00:52.00] Next\\n[00:56.00] Last");
        format!(r#"{{"trackName":"Tune","artistName":"Singer","duration":{length},"syncedLyrics":"{timed}"}}"#)
    };
    format!("[{}]", of.iter().map(copy).collect::<Vec<_>>().join(","))
}

#[gpui_kit::test]
fn a_length_said_better_gets_the_words_that_follow_it(cx: &mut TestAppContext) {
    const LRCLIB: &str = "lrclib.net/api/search?track_name=Tune";
    let app = App::open("lengths", "", cx);
    app.web.answer(LRCLIB, 200, &copies(&[(Some(197), "Shorter"), (Some(204), "Longer")]));
    let lasts = |ms: u64, cx: &mut TestAppContext| {
        app.desk.plays(vec![Session { duration_ms: Some(ms), ..session(false) }]);
        app.look(cx);
        (app.line(0, cx).map(|(line, _)| line), app.lit(cx))
    };
    assert_eq!(lasts(200_000, cx), (Some("Shorter".to_string()), Some(0)));
    let asked = app.web.asked_for(LRCLIB);
    // Still as long as the copy that's shown.
    assert_eq!(lasts(198_000, cx), (Some("Shorter".to_string()), Some(0)));
    assert_eq!(app.web.asked_for(LRCLIB), asked);
    // Nearer the other, which is shown in its place.
    assert_eq!(lasts(202_500, cx), (Some("Longer".to_string()), Some(0)));
    // No longer saying, it's the same song.
    app.desk.plays(vec![Session { duration_ms: None, ..session(false) }]);
    app.look(cx);
    assert_eq!(app.line(0, cx).map(|(line, _)| line).as_deref(), Some("Longer"));
}

#[gpui_kit::test]
fn words_shown_stay_until_nearer_ones_are_found(cx: &mut TestAppContext) {
    const LRCLIB: &str = "lrclib.net/api/search?track_name=Tune";
    let plain = r#"[{"trackName":"Tune","artistName":"Singer","duration":199,"plainLyrics":"Plain\nNext\nLast"}]"#.to_string();
    // The length said later, what a second look finds, and what's shown after it: which words, and whether they follow the song.
    for (name, ms, second, shown) in [
        ("length-none", 202_000, "[]".to_string(), (None, false)),
        ("length-other", 202_000, copies(&[(None, "Another")]), (Some("Another"), true)),
        ("length-near", 199_000, copies(&[(Some(199), "Nearer")]), (Some("Nearer"), true)),
        // Words that follow the song are worth more than nearer ones that can't.
        ("length-plain", 199_000, plain, (Some("Shorter"), true)),
        // They're of a recording 5 seconds shorter, though the length they were looked for by is only 2 from this one's.
        ("length-marked", 202_000, instrumental(202), (None, false)),
    ] {
        let app = App::open(name, "", cx);
        app.web.answer(LRCLIB, 200, &copies(&[(Some(197), "Shorter")]));
        app.desk.plays(vec![session(false)]);
        app.look(cx);
        assert_eq!(app.lit(cx), Some(0), "{name}");
        app.web.answer(LRCLIB, 200, &second);
        app.desk.plays(vec![Session { duration_ms: Some(ms), ..session(false) }]);
        app.look(cx);
        assert_eq!(app.line(0, cx).map(|(line, _)| line).as_deref(), shown.0, "{name}");
        // Those of a shorter recording can't follow this one, so they're only read.
        assert_eq!(app.lit(cx).is_some(), shown.1, "{name}");
        // Nor can they once the player stops saying how long it is.
        app.desk.plays(vec![Session { duration_ms: None, ..session(false) }]);
        app.look(cx);
        assert_eq!(app.lit(cx).is_some(), shown.1, "{name}");
    }
}

#[gpui_kit::test]
fn words_found_without_times_are_timed_by_a_later_copy(cx: &mut TestAppContext) {
    const LRCLIB: &str = "lrclib.net/api/search?track_name=Tune";
    let app = App::open("timed-later", "", cx);
    app.web.answer(LRCLIB, 200, &copies(&[(Some(200), "First")]));
    app.web.answer_once(LRCLIB, r#"[{"trackName":"Tune","artistName":"Singer","duration":200,"plainLyrics":"First\nNext\nLast"}]"#);
    app.desk.plays(vec![session(false)]);
    app.look(cx);
    assert_eq!((app.line(0, cx).map(|(line, _)| line).as_deref(), app.lit(cx)), (Some("First"), Some(0)));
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
    // With no translation shown, there's nothing to say of it.
    app.click("translate", cx);
    assert_eq!(app.says("translate-again", cx), None);
    app.web.go_offline(true);
    app.click("translate", cx);
    app.web.go_offline(false);
    app.click("translate-again", cx);
    assert_eq!(says(&app, cx), "Привет, мир\nHello, world");
    assert_eq!(app.says("translate-again", cx), None);
    assert!(app.kept().contains(r#""shows_translation": true"#), "{}", app.kept());
    app.click("translate", cx);
    assert_eq!(says(&app, cx), "Привет, мир");
    // The lines behind the buttons weren't clicked.
    assert_eq!(app.desk.pressed(), []);
    // Another language is asked for as soon as it's chosen, and a color changes nothing in them.
    app.click("translate", cx);
    app.web.answer("translate_a/t", 200, r#"[["Hola, mundo","ru"],["Esta es mi canción","ru"],["Todo está bien","ru"]]"#);
    app.click("settings", cx);
    for (setting, picked) in [("translate-into", "Español (Argentina)"), ("color", "Rose")] {
        app.click(setting, cx);
        app.pick(picked, cx);
    }
    app.click("back", cx);
    assert_eq!(says(&app, cx), "Привет, мир\nHola, mundo");
    // It's there already, so it stays while the lines change around it.
    app.on(cx, |window, cx| window.click("latin", cx));
    app.on(cx, |window, cx| window.render_frame(cx));
    assert_eq!(says(&app, cx), "Привет, мир\nPrivet, mir\nHola, mundo");
}

#[gpui_kit::test]
fn words_in_chinese_are_read_in_pinyin(cx: &mut TestAppContext) {
    let app = App::open("pinyin", r#"{"shows_latin":true}"#, cx);
    app.web.answer(
        "lrclib.net/api/search?track_name=Tune",
        200,
        r#"[{"trackName":"Tune","artistName":"Singer","duration":200,"plainLyrics":"我听见\n晴天"}]"#,
    );
    app.desk.plays(vec![session(true)]);
    app.look(cx);
    let says = |line, cx: &mut TestAppContext| app.line(line, cx).map(|(says, _)| says);
    assert_eq!([says(0, cx), says(1, cx)], ["我听见\nwǒ tīng jiàn", "晴天\nqíng tiān"].map(|line| Some(line.to_string())));
}

#[gpui_kit::test]
fn readings_go_over_the_words(cx: &mut TestAppContext) {
    for (name, words, read) in [("kana", "君が明ける", "君:きみ|が|明:あ|け|る"), ("hanzi", "我爱你, baby", "我:wǒ|爱:ài|你:nǐ+, |baby")]
    {
        let app = App::open(name, "", cx);
        let found = format!(r#"[{{"trackName":"Tune","artistName":"Singer","duration":200,"plainLyrics":"{words}\nHello"}}]"#);
        app.web.answer("lrclib.net/api/search?track_name=Tune", 200, &found);
        app.desk.plays(vec![session(true)]);
        app.look(cx);
        let part = |part: &Ruby| part.reading.as_ref().map_or_else(|| part.text.clone(), |reading| format!("{}:{reading}", part.text));
        let unit = |unit: &Vec<Ruby>| unit.iter().map(part).collect::<Vec<_>>().join("+");
        let line = |line: Shown| line.over.map(|units| units.iter().map(unit).collect::<Vec<_>>().join("|"));
        let over = |cx: &mut TestAppContext| app.lines(cx).into_iter().map(line).collect::<Vec<_>>();
        let height = |line: usize, cx: &mut TestAppContext| app.on(cx, |window, _| window.find(("line", line)).bounds().size.height);
        assert_eq!((app.says("readings", cx).as_deref(), over(cx)), (Some("Readings over the words"), vec![None, None]), "{name}");
        let before = [height(0, cx), height(1, cx)];
        app.click("readings", cx);
        assert_eq!(over(cx), [Some(read.to_string()), None], "{name}");
        // They take a row of their own, half as high as the words', over a line that has them.
        let took = height(0, cx) - before[0];
        assert!(took >= px(11.) && took <= px(13.), "{name}: {took:?}");
        assert_eq!(height(1, cx), before[1], "{name}");
        assert!(app.kept().contains(r#""shows_readings": true"#), "{name}");
        // Read aloud, the line is still only the song's own.
        assert_eq!(app.line(0, cx).map(|(says, _)| says).as_deref(), Some(words), "{name}");
        app.click("readings", cx);
        assert_eq!((over(cx), height(0, cx)), (vec![None, None], before[0]), "{name}");
    }
    // A song with none has no button for them.
    let app = App::open("none-over", r#"{"shows_readings":true}"#, cx);
    app.desk.plays(vec![session(false)]);
    app.look(cx);
    assert_eq!(app.says("readings", cx), None);
    assert!(app.says("latin", cx).is_some() && app.lines(cx).iter().all(|line| line.over.is_none()));
}

#[gpui_kit::test]
fn words_someone_reads_have_nothing_to_translate_into_their_language(cx: &mut TestAppContext) {
    let app = App::open("own", r#"{"shows_translation":true}"#, cx);
    let words =
        "I walk along the river and I think about the summer that we had\\nAnd nobody knows how long it will be until you come home again";
    app.web.answer(
        "lrclib.net/api/search?track_name=Tune",
        200,
        &format!(r#"[{{"trackName":"Tune","artistName":"Singer","duration":200,"plainLyrics":"{words}"}}]"#),
    );
    app.desk.plays(vec![session(true)]);
    app.look(cx);
    // They have no times, so none is lit, and there's no button for a translation.
    assert!(app.line(1, cx).is_some_and(|(says, is_lit)| says.starts_with("And nobody") && !is_lit));
    assert_eq!(app.says("translate", cx), None);
}

#[gpui_kit::test]
fn words_are_translated_into_the_apps_language_as_its_spoken_there(cx: &mut TestAppContext) {
    for (at, (locales, settings, target)) in [
        (&["en-US", "es-AR"][..], "{}", "en-US"),
        (&["zh-Hant-HK"], "{}", "zh-TW"),
        // One the app doesn't speak says nothing of the one it shows instead.
        (&["sv-SE", "en-GB"], r#"{"language":"en"}"#, "en-GB"),
        (&["sv-SE"], "{}", "en-US"),
        (&["sv-SE", "es-AR"], r#"{"language":"de"}"#, "de"),
        // The language alone says less than the same one with a place after it, as "LANGUAGE=pt" and "LANG=pt_PT.UTF-8".
        (&["pt", "pt-PT", "pt-BR"], "{}", "pt-PT"),
        (&["pt", "en-GB"], "{}", "pt-BR"),
    ]
    .into_iter()
    .enumerate()
    {
        let app = App::open_where(locales, &format!("target-{at}"), settings, cx);
        assert_eq!(app.app.read_with(cx, |app, _| app.own_target()), target, "{locales:?}");
    }
}

#[gpui_kit::test]
fn a_song_with_no_words_says_so(cx: &mut TestAppContext) {
    let app = App::open("instrumental", r#"{"shows_translation":true}"#, cx);
    app.web.answer(
        "lrclib.net/api/search?track_name=Tune",
        200,
        &format!("[{}]", [r#"{"trackName":"Tune","artistName":"Singer","duration":200,"instrumental":true}"#; 3].join(",")),
    );
    app.desk.plays(vec![session(true)]);
    app.look(cx);
    assert_eq!(app.says("state", cx).as_deref(), Some("This song has no words."));
}

#[gpui_kit::test]
fn a_song_that_does_not_play_is_only_read(cx: &mut TestAppContext) {
    let app = App::open("read", "", cx);
    app.web.answer("lrclib.net/api/search?track_name=Song", 200, &tune().replace("Tune", "Song").replace("Singer", "Band"));
    app.type_in(LINK, cx);
    app.click("words", cx);
    assert_eq!(app.line(6, cx), Some(("Привет, мир".to_string(), false)));
    app.pass(Duration::from_secs(3), cx);
    assert_eq!(app.lit(cx), None);
    // Its buttons keep what they choose, and do it here.
    app.click("latin", cx);
    assert_eq!(app.line(6, cx).map(|(says, _)| says).as_deref(), Some("Привет, мир\nPrivet, mir"));
    assert!(app.kept().contains(r#""shows_latin": true"#));
    // Read again, they're there with nobody asked.
    app.click("back", cx);
    app.web.go_offline(true);
    app.click("words", cx);
    assert_eq!(app.line(6, cx).map(|(says, _)| says).as_deref(), Some("Привет, мир\nPrivet, mir"));
}

#[gpui_kit::test]
fn another_recordings_words_shown_offline_are_looked_for_again(cx: &mut TestAppContext) {
    let app = App::open("kept-words", "", cx);
    let plays = |title: &str, seconds: u64, cx: &mut TestAppContext| {
        app.desk.plays(vec![Session { title: title.to_string(), duration_ms: Some(seconds * 1000), ..session(false) }]);
        app.look(cx);
        app.pass(Duration::from_secs(8), cx);
    };
    plays("Tune", 200, cx);
    plays("Heard", 200, cx);
    app.web.go_offline(true);
    plays("Tune", 300, cx);
    let first = |cx: &mut TestAppContext| app.lines(cx).first().map(|line| line.text.clone());
    assert_eq!(first(cx).as_deref(), Some("Привет, мир"));
    app.web.go_offline(false);
    let own =
        r#"[{"trackName":"Tune","artistName":"Singer","duration":300,"syncedLyrics":"[00:19.00] One line\n[04:22.00] Another line"}]"#;
    app.web.answer("lrclib.net/api/search?track_name=Tune", 200, own);
    app.pass(Duration::from_secs(40), cx);
    assert_eq!(first(cx).as_deref(), Some("Привет, мир"));
    app.pass(Duration::from_secs(30), cx);
    assert_eq!(first(cx).as_deref(), Some("One line"));
}

#[gpui_kit::test]
fn the_words_jump_for_whom_nothing_should_move(cx: &mut TestAppContext) {
    let app = App::open("still", "", cx);
    cx.update(|cx| cx.set_reduce_motion(true));
    app.desk.plays(vec![Session { position_ms: Some(50_000), ..session(true) }]);
    app.look(cx);
    app.pass(Duration::from_secs(20), cx);
    let before = app.top_of(15, cx);
    app.desk.plays(vec![Session { position_ms: Some(120_000), ..session(false) }]);
    app.look(cx);
    // It's there in the first frame drawn.
    assert_eq!(app.lit(cx), Some(40));
    assert!((app.top_of(40, cx) - before).abs() < px(80.), "{:?} {before:?}", app.top_of(40, cx));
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
fn a_cards_words_follow_the_player_once_it_plays_their_song(cx: &mut TestAppContext) {
    let app = App::open("card-plays", "", cx);
    app.web.answer("lrclib.net/api/search?track_name=Song", 200, &tune().replace("Tune", "Song").replace("Singer", "Band"));
    app.type_in(LINK, cx);
    app.click("words", cx);
    assert_eq!(app.lit(cx), None);
    let its = |playing| Session { title: "Song".to_string(), artist: "Band".to_string(), ..session(playing) };
    app.desk.plays(vec![its(true)]);
    app.look(cx);
    assert_eq!(app.lit(cx), Some(5));
    // Still the card's own, with a way back, and a line plays the song from there.
    assert!(app.says("back", cx).is_some());
    app.click(("line", 1_usize), cx);
    assert_eq!((app.lit(cx), app.desk.pressed().len()), (Some(1), 1));
    // The next song isn't theirs.
    app.desk.plays(vec![session(true)]);
    app.look(cx);
    assert_eq!(app.lit(cx), None);
    app.click("back", cx);
    assert_eq!(app.song(cx).as_deref(), Some("Song"));
}

#[gpui_kit::test]
fn each_line_shows_where_the_song_is(cx: &mut TestAppContext) {
    let app = App::open("shown", "", cx);
    let sung = "[00:44.00] Before\\n[00:48.00]<00:48.00>All <00:49.00>the <00:55.00>words\\n[00:58.00] After";
    let copy = format!(r#"[{{"trackName":"Tune","artistName":"Singer","duration":200,"syncedLyrics":"{sung}"}}]"#);
    app.web.answer("lrclib.net/api/search?track_name=Tune", 200, &copy);
    app.web.answer("lrclib.net/api/search?track_name=Song", 200, &copy.replace("Tune", "Song").replace("Singer", "Band"));
    let shown = |text: &str| Shown { text: text.to_string(), ..Shown::default() };
    let dim = |text: &str, seek| Shown { is_dim: true, seek: Some(seek), ..shown(text) };
    app.desk.plays(vec![session(false)]);
    app.look(cx);
    let lit = Shown { is_lit: true, left: Some(8..13), seek: Some(48_000), ..shown("All the words") };
    assert_eq!(app.lines(cx), [dim("Before", 44_000), lit.clone(), dim("After", 58_000)]);
    // All of it sung, there's nothing left to dim. A player that can't be moved has no line to click.
    app.desk.plays(vec![Session { position_ms: Some(56_000), can: Can { seek: false, ..session(false).can }, ..session(false) }]);
    app.look(cx);
    let still = |line: Shown| Shown { seek: None, ..line };
    let done = Shown { left: None, ..lit };
    assert_eq!(app.lines(cx), [still(dim("Before", 0)), still(done), still(dim("After", 0))]);
    // One that doesn't play is read all alike.
    app.type_in(LINK, cx);
    app.click("words", cx);
    assert_eq!(app.lines(cx), ["Before", "All the words", "After"].map(shown));
}

#[gpui_kit::test]
fn the_words_are_as_large_as_chosen(cx: &mut TestAppContext) {
    let app = App::open("size", "", cx);
    app.desk.plays(vec![session(false)]);
    app.look(cx);
    // Twenty pixels a letter, a line a third higher than its letters, eight pixels around it, and a smaller line under it.
    let is_high = |app: &App, wanted: f32, cx: &mut TestAppContext| {
        app.settle(cx);
        let high = app.on(cx, |window, _| window.find(("line", 6_usize)).bounds().size.height);
        assert!((high - px(wanted)).abs() < px(1.), "{high:?} {wanted}");
    };
    is_high(&app, 20. * 1.35 + 8., cx);
    app.click("latin", cx);
    is_high(&app, 20. * 1.35 * 1.75 + 8., cx);
    app.click("latin", cx);
    app.app.update(cx, |this, cx| {
        this.settings.words_scale = 1.5;
        this.read_as_chosen(cx);
    });
    is_high(&app, 30. * 1.35 + 8., cx);
}

#[gpui_kit::test]
fn a_heard_songs_words_follow_it(cx: &mut TestAppContext) {
    let app = App::open("heard-words", "", cx);
    let (end, waits) = smol::channel::bounded(1);
    app.desk.hears_after(waits, tone());
    app.click("listen", cx);
    // The person is asked for the microphone for five seconds, and it hears the next ten.
    app.pass(Duration::from_secs(15), cx);
    assert!(end.try_send(()).is_ok());
    app.settle(cx);
    // The song goes on until they're asked for.
    app.pass(Duration::from_millis(1500), cx);
    app.click("words", cx);
    assert_eq!(app.line(0, cx), Some(("One line".to_string(), true)));
    app.pass(Duration::from_secs(1), cx);
    assert_eq!(app.lit(cx), Some(1));
    // It plays on something else, which can't be moved from here.
    app.click(("line", 0_usize), cx);
    assert_eq!((app.lit(cx), app.desk.pressed()), (Some(1), Vec::new()));
}

#[gpui_kit::test]
fn a_song_heard_while_the_player_has_it_paused_is_followed_as_heard(cx: &mut TestAppContext) {
    for (name, playing) in [("heard-paused", false), ("heard-playing", true)] {
        let app = App::open(name, "", cx);
        app.desk.plays(vec![Session { title: "Heard".to_string(), position_ms: Some(0), ..session(playing) }]);
        app.look(cx);
        app.desk.hears(Ok(tone()));
        app.click("listen", cx);
        assert_eq!(app.song(cx).as_deref(), Some("Heard"), "{name}");
        app.click("words", cx);
        app.pass(Duration::from_secs(10), cx);
        // The player is at the start of it, and what was heard was well into it.
        assert_eq!(app.lit(cx).is_some(), !playing, "{name}");
        // Started from there, it's the player's place that counts.
        app.desk.plays(vec![Session { title: "Heard".to_string(), position_ms: Some(0), ..session(true) }]);
        app.look(cx);
        assert_eq!(app.lit(cx), None, "{name}");
    }
}

#[gpui_kit::test]
fn a_song_heard_with_no_place_is_not_the_one_the_player_has_paused(cx: &mut TestAppContext) {
    for (name, playing) in [("unplaced-paused", false), ("unplaced-playing", true)] {
        let app = App::open(name, "", cx);
        app.web.answer("amp.shazam.com", 200, r#"{"matches":[{"id":"1"}],"track":{"title":"Heard","subtitle":"Singer"}}"#);
        app.desk.plays(vec![Session { title: "Heard".to_string(), position_ms: Some(20_000), ..session(playing) }]);
        app.look(cx);
        app.desk.hears(Ok(tone()));
        app.click("listen", cx);
        assert_eq!(app.song(cx).as_deref(), Some("Heard"), "{name}");
        app.click("words", cx);
        app.app.read_with(cx, |this, _| assert_eq!(this.shown.is_empty(), playing, "{name}"));
        // Nobody knows where what was heard is, so nothing is lit until the player goes on with it.
        assert_eq!(app.lit(cx).is_some(), playing, "{name}");
        app.desk.plays(vec![Session { title: "Heard".to_string(), position_ms: Some(20_000), ..session(true) }]);
        app.look(cx);
        assert_eq!(app.lit(cx), Some(0), "{name}");
    }
}

#[gpui_kit::test]
fn a_cards_words_are_as_long_as_the_player_says(cx: &mut TestAppContext) {
    let app = App::open("as-long", "", cx);
    let copy = |length: u32, says: &str| {
        format!(r#"{{"trackName":"Tune","artistName":"Singer","duration":{length},"syncedLyrics":"[00:10.00] {says}\n[00:20.00] More"}}"#)
    };
    app.web.answer(
        "lrclib.net/api/search?track_name=Tune",
        200,
        &format!("[{},{}]", copy(300, "The long one"), copy(200, "The short one")),
    );
    let song = Song { title: "Tune".to_string(), artist: "Singer".to_string(), ..Song::default() };
    app.app.update(cx, |this, cx| this.show_song(song, cx));
    app.settle(cx);
    app.click("words", cx);
    for (seconds, says) in [(200, "The short one"), (300, "The long one")] {
        app.desk.plays(vec![Session { duration_ms: Some(seconds * 1000), position_ms: Some(12_000), ..session(false) }]);
        app.look(cx);
        assert_eq!(app.line(0, cx), Some((says.to_string(), true)));
    }
    // So is one that came with its own length: the player has the recording that's heard.
    app.web.answer(
        "lrclib.net/api/search?track_name=Air",
        200,
        &copies(&[(Some(197), "Shorter"), (Some(204), "Longer")]).replace("Tune", "Air"),
    );
    let known = Song { title: "Air".to_string(), artist: "Singer".to_string(), length_ms: Some(200_000), ..Song::default() };
    app.app.update(cx, |this, cx| this.show_song(known, cx));
    app.settle(cx);
    app.click("words", cx);
    assert_eq!(app.line(0, cx).map(|(line, _)| line).as_deref(), Some("Shorter"));
    app.desk.plays(vec![Session { title: "Air".to_string(), duration_ms: Some(202_500), ..session(false) }]);
    app.look(cx);
    assert_eq!(app.line(0, cx), Some(("Longer".to_string(), true)));
}

/// The words of a song nobody said the length of, a line at 10 seconds in what LRCLIB has for one of 200, with a player 12 seconds in.
fn words_of_no_length(name: &str, cx: &mut TestAppContext) -> App {
    let app = App::open(name, "", cx);
    let copy = r#"[{"trackName":"Tune","artistName":"Singer","duration":200,"syncedLyrics":"[00:10.00] Sung\n[00:20.00] More"}]"#;
    app.web.answer("lrclib.net/api/search?track_name=Tune", 200, copy);
    let song = Song { title: "Tune".to_string(), artist: "Singer".to_string(), ..Song::default() };
    app.app.update(cx, |this, cx| this.show_song(song, cx));
    app.settle(cx);
    app.click("words", cx);
    app.lasts(200, cx);
    assert_eq!(app.line(0, cx), Some(("Sung".to_string(), true)), "{name}");
    app
}

fn instrumental(seconds: u32) -> String {
    let marked = format!(r#"{{"trackName":"Tune","artistName":"Singer","duration":{seconds},"instrumental":true}}"#);
    format!("[{marked},{marked},{marked}]")
}

#[gpui_kit::test]
fn another_recordings_words_give_way_to_anything_said_of_this_one(cx: &mut TestAppContext) {
    let app = words_of_no_length("anothers", cx);
    // While nobody answers they're there to be read.
    app.web.go_offline(true);
    app.lasts(400, cx);
    assert_eq!(app.line(0, cx), Some(("Sung".to_string(), false)));
    app.web.go_offline(false);
    app.web.answer("lrclib.net/api/search?track_name=Tune", 200, &instrumental(500));
    app.lasts(500, cx);
    assert_eq!((app.line(0, cx), app.says("state", cx).as_deref()), (None, Some("This song has no words.")));
}

#[gpui_kit::test]
fn a_recordings_words_stay_while_it_plays(cx: &mut TestAppContext) {
    let plain = r#"[{"trackName":"Tune","artistName":"Singer","duration":202,"plainLyrics":"Sung otherwise\nMore"}]"#;
    for (name, then) in [("stay-marked", instrumental(202)), ("stay-plain", plain.to_string())] {
        let app = words_of_no_length(name, cx);
        app.web.answer("lrclib.net/api/search?track_name=Tune", 200, &then);
        let asked = app.web.asked_for("lrclib.net/api/search?track_name=Tune");
        app.lasts(202, cx);
        assert!(app.web.asked_for("lrclib.net/api/search?track_name=Tune") > asked, "{name}");
        assert_eq!(app.line(0, cx), Some(("Sung".to_string(), true)), "{name}");
    }
}

#[gpui_kit::test]
fn words_that_do_not_say_how_long_theirs_is_are_for_the_one_they_were_found_for(cx: &mut TestAppContext) {
    let app = words_of_no_length("no-length", cx);
    app.web.go_offline(true);
    let sheet = app.app.read_with(cx, |this, _| match this.shown.last() {
        Some(Finding::Words(sheet)) => sheet.clone(),
        _ => panic!("no words"),
    });
    let lines = vec![Line::new(10_000, "Its own"), Line::new(20_000, "More")];
    let found = Lyrics::Found(Found { words: "Its own\nMore".to_string(), lines, ..Found::default() });
    sheet.update(cx, |sheet, cx| sheet.found(found.clone(), cx));
    app.settle(cx);
    for (seconds, is_lit) in [(200, true), (201, true), (400, false)] {
        app.lasts(seconds, cx);
        assert_eq!(app.line(0, cx), Some(("Its own".to_string(), is_lit)), "{seconds}");
    }
    // Found again for the longer one, the same words are its own.
    sheet.update(cx, |sheet, cx| sheet.found(found, cx));
    app.settle(cx);
    assert_eq!(app.line(0, cx), Some(("Its own".to_string(), true)));
}

#[gpui_kit::test]
fn the_words_of_another_recording_are_its_own(cx: &mut TestAppContext) {
    // The link's song lasts 200 seconds.
    for (name, duration_ms, is_shown) in
        [("take-longer", Some(300_000), true), ("take-same", Some(201_000), false), ("take-unsaid", None, true)]
    {
        let app = App::open(name, "", cx);
        let player = Session { title: "Song".to_string(), artist: "Band".to_string(), duration_ms, ..session(false) };
        app.desk.plays(vec![player]);
        app.look(cx);
        app.type_in(LINK, cx);
        app.click("words", cx);
        app.app.update(cx, |this, _| assert_eq!(matches!(this.shown.last(), Some(Finding::Words(_))), is_shown, "{name}"));
    }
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
