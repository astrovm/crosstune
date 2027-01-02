//! The app's window: what it shows, and what each button does. Each part of it is drawn in a file of its own.

mod card;
mod covers;
mod header;
mod player;
mod read_over;
mod settings_page;
mod sheet;
mod state;
#[cfg(test)]
mod tests;
mod words;

use crate::computer::Computer;
use crate::look;
use crate::menu;
use crate::playing::Playing;
use crate::settings::{LinkOpens, Settings};
use crate::texts::{Language, Phrase};
use crate::updates;
use covers::Covers;
use crosstune_core::Song;
use crosstune_core::destination::{Missing, Opening, named};
use crosstune_core::finder::{Finder, Found};
use crosstune_core::kept::Shelf;
use crosstune_core::languages::target_for;
use crosstune_core::links::{link_for, parse};
use crosstune_core::pages::Failure;
use crosstune_core::resolver::Resolved;
use crosstune_core::services::{ItemType, Service};
use crosstune_core::shazam::{Heard, Listen, Outcome, SAMPLE_RATE};
use crosstune_core::web_access::Outside;
use crosstune_device::{Action, Error, HUNG};
use futures_util::future::{Either, select};
use gpui_kit::component::ActiveTheme;
use gpui_kit::component::input::{InputEvent, InputState};
use gpui_kit::component::slider::{SliderEvent, SliderState, SliderValue};
use gpui_kit::*;
use sheet::{Did, Place, Reading, Sheet};
use std::path::PathBuf;
use std::sync::{Arc, OnceLock};
use std::time::{Duration, Instant};

/// How often the players are asked what they play.
const LOOK_EVERY: Duration = Duration::from_secs(1);
/// How long a passing word stays, as that a link was copied.
const SAID_FOR: Duration = Duration::from_secs(3);
/// Where macOS lists which apps may ask which others what they play.
const MAY_ASK: &str = "x-apple.systempreferences:com.apple.preference.security?Privacy_Automation";

/// What the app is made with.
#[derive(Clone)]
pub struct Tools {
    pub finder: Arc<Finder>,
    pub computer: Arc<dyn Computer>,
    pub settings: Arc<dyn Shelf>,
    pub outside: Arc<dyn Outside>,
    /// Where it's kept when a newer app was last looked for.
    pub updates: Arc<dyn Shelf>,
    /// Where the app keeps its files.
    pub folder: PathBuf,
    /// The system's languages, the most wanted first.
    pub locales: Vec<String>,
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
enum Page {
    Songs,
    Settings,
}

/// What's in the middle of the window, over the words of what plays.
#[derive(Clone, Debug)]
enum Finding {
    /// The songs named like what was typed.
    Songs {
        typed: String,
        songs: Vec<Song>,
    },
    Card(Box<Card>),
    /// The words of the card's song before it.
    Words(Entity<Sheet>),
    Problem {
        said: Phrase,
        retry: Option<Retry>,
    },
}

/// What may turn out otherwise when it's done again.
#[derive(Clone, Debug)]
enum Retry {
    Find { typed: String, from_outside: bool },
    Listen,
}

/// An item, and its place in a service.
#[derive(Clone, Debug)]
struct Card {
    item: Resolved,
    /// Whether it was named by its sound.
    is_heard: bool,
    /// Where the song was then, when that's known.
    heard: Option<Place>,
    /// The one it's opened in, none until one is chosen.
    service: Option<Service>,
    /// Its address there, none while it's looked for.
    opening: Option<Opening>,
    /// Whether it opens as soon as it's found.
    opens: bool,
}

impl Card {
    fn is_missing(&self) -> bool {
        self.opening.as_ref().is_some_and(|opening| opening.is_missing)
    }

    /// The address to copy: its own until a service is chosen, and then the one there, none while it's looked for.
    fn link(&self, missing: Missing) -> Option<&str> {
        match (&self.opening, self.service) {
            (Some(opening), _) => Some(opening.shared(&self.item, missing)),
            (None, Some(_)) => None,
            (None, None) => Some(self.item.url.as_str()).filter(|url| !url.is_empty()),
        }
    }

    /// The service it's from.
    fn source(&self) -> Option<Service> {
        self.item.link.as_ref().map(|link| link.service)
    }
}

/// What the app is waiting for. Dropping one ends it.
#[derive(Default)]
struct Waits {
    /// Whether it's of a link rather than of a song by its name, and the task.
    finding: Option<(bool, Task<()>)>,
    opening: Option<Task<()>>,
    listening: Option<Task<()>>,
    cover: Option<Task<()>>,
    saying: Option<Task<()>>,
}

pub struct Crosstune {
    tools: Tools,
    settings: Settings,
    page: Page,
    input: Entity<InputState>,
    /// How far into the song it is, from 0 to 1, and what follows it.
    slider: (Entity<SliderState>, Subscription),
    /// What the slider is held in, for as long as it is: it stays under the pointer, and moves no other song or player.
    slides: Option<Playing>,
    /// What's shown last, with what it goes back to before it.
    shown: Vec<Finding>,
    playing: Option<Playing>,
    /// How often a button of the player was pressed: a look from before says how it was then.
    presses: usize,
    /// Whether the person said no to asking the players, on macOS.
    is_refused: bool,
    /// The words of what plays.
    sheet: Option<Entity<Sheet>>,
    /// The cover of what plays, once there's one.
    cover: Option<String>,
    covers: Entity<Covers>,
    said: Option<Phrase>,
    /// The version of a newer app, until it's got or put off.
    newer: Option<String>,
    waits: Waits,
    /// Those that follow the window and the input for as long as it's open.
    _follows: Vec<Subscription>,
    _looks: Task<()>,
}

impl Crosstune {
    pub fn new(tools: Tools, window: &mut Window, cx: &mut Context<Self>) -> Self {
        let settings = Settings::read(&*tools.settings);
        look::show(&settings, window, cx);
        let input = cx.new(|cx| InputState::new(window, cx));
        let typed = cx.subscribe(&input, |this, input, event, cx| {
            let typed = input.read(cx).value().to_string();
            match event {
                InputEvent::PressEnter { .. } => this.find(&typed, false, cx),
                InputEvent::Change if typed.is_empty() => this.show_nothing(cx),
                _ => {}
            }
        });
        let system = cx.observe_window_appearance(window, |this, window, cx| look::show(&this.settings, window, cx));
        let computer = tools.computer.clone();
        let looks = cx.spawn_in(window, async move |this, cx| {
            let mut failed = 0;
            loop {
                let computer = computer.clone();
                let Ok(presses) = this.read_with(cx, |this, _| this.presses) else { return };
                let sessions = cx.background_spawn(async move { computer.sessions().await }).await;
                failed = if matches!(sessions, Err(Error::Failed(_))) { failed + 1 } else { 0 };
                let now = cx.background_executor().now();
                let shown = this.update_in(cx, |this, window, cx| {
                    if this.presses != presses {
                        return;
                    }
                    let is_refused = sessions == Err(Error::MusicDenied);
                    if is_refused != this.is_refused {
                        this.is_refused = is_refused;
                        cx.notify();
                    }
                    // A look can fail when the computer is busy, and what plays goes on.
                    let playing = if (1..HUNG).contains(&failed) {
                        this.playing.clone()
                    } else {
                        // Players that can't be read play nothing that can be shown.
                        Playing::among(sessions.unwrap_or_default(), this.playing.as_ref(), now)
                    };
                    this.plays(playing, window, cx);
                });
                if shown.is_err() {
                    return;
                }
                cx.background_executor().timer(LOOK_EVERY).await;
            }
        });
        let (outside, updates) = (tools.outside.clone(), tools.updates.clone());
        let looked = cx.background_spawn(async move { updates::newer(&*outside, &*updates, env!("CARGO_PKG_VERSION")).await });
        cx.spawn(async move |this, cx| {
            let newer = looked.await;
            let _ = this.update(cx, |this, cx| {
                this.newer = newer;
                cx.notify();
            });
        })
        .detach();
        let mut this = Self {
            tools,
            settings,
            page: Page::Songs,
            input,
            slider: Self::slider(cx),
            slides: None,
            shown: Vec::new(),
            playing: None,
            presses: 0,
            is_refused: false,
            sheet: None,
            cover: None,
            covers: cx.new(|_| Covers::default()),
            said: None,
            newer: None,
            waits: Waits::default(),
            _follows: vec![typed, system],
            _looks: looks,
        };
        this.say_as_chosen(window, cx);
        this
    }

    /// A slider that takes the player to where it's let go.
    fn slider(cx: &mut Context<Self>) -> (Entity<SliderState>, Subscription) {
        let slider = cx.new(|_| SliderState::new().min(0.).max(1.).step(0.001));
        let slid = cx.subscribe(&slider, |this, _, event, cx| match event {
            SliderEvent::Change(_) => {
                this.slides = this.slides.take().or(this.playing.clone());
            }
            SliderEvent::Release(to) => {
                let (Some(slid), Some(playing)) = (this.slides.take(), &this.playing) else { return };
                let Some(length) = playing.session.duration_ms.filter(|_| playing.session.is_still(&slid.session)) else { return };
                this.press(Action::Seek((f64::from(to.start()) * length as f64) as u64), cx);
            }
        });
        (slider, slid)
    }

    /// The language chosen, or the closest there is to the system's.
    fn language(&self) -> Language {
        Language::closest(self.settings.language.iter().chain(&self.tools.locales).map(String::as_str))
    }

    fn text(&self, text: Phrase) -> &'static str {
        self.language().say(text)
    }

    /// A text that names a service.
    fn text_of(&self, text: Phrase, service: Service) -> String {
        self.language().say_with(text, &[service.label()])
    }

    /// Says in the language chosen what isn't drawn anew each time.
    fn say_as_chosen(&mut self, window: &mut Window, cx: &mut Context<Self>) {
        menu::show(self.language(), cx);
        let asks = self.text(Phrase::SpotifyLinkPlaceholder);
        self.input.update(cx, |input, cx| input.set_placeholder(asks, window, cx));
    }

    /// Changes what's chosen, and keeps it.
    fn choose(&mut self, change: impl FnOnce(&mut Settings), window: &mut Window, cx: &mut Context<Self>) {
        let before = self.settings.service();
        change(&mut self.settings);
        self.settings.keep(&*self.tools.settings);
        look::show(&self.settings, window, cx);
        self.say_as_chosen(window, cx);
        self.read_as_chosen(cx);
        let service = self.settings.service();
        if service != before {
            for shown in &mut self.shown {
                if let Finding::Card(card) = shown {
                    // Nor does it still open by itself where it was asked to in the service there was.
                    (card.service, card.opening, card.opens) = (service, None, card.opens && before.is_none());
                }
            }
            self.look_for_opening(cx);
        }
        cx.notify();
    }

    /// How the words are read, by what's chosen.
    fn reading(&self) -> Reading {
        let language = self.language();
        Reading {
            language,
            shows_readings: self.settings.shows_readings,
            shows_latin: self.settings.shows_latin,
            shows_translation: self.settings.shows_translation,
            into: self.settings.translate_into.clone().unwrap_or_else(|| self.own_target()),
            scale: self.settings.words_scale,
        }
    }

    /// What words are translated into unless something else is chosen: the app's language, as it's spoken where the person is.
    fn own_target(&self) -> String {
        let language = self.language();
        let spoken = || self.tools.locales.iter().filter(|locale| Language::of(locale) == Some(language));
        // "pt" says less than the "pt-PT" after it.
        let system = spoken().find(|locale| locale.contains('-')).or_else(|| spoken().next());
        target_for(system.map_or(language.tag(), String::as_str))
    }

    fn read_as_chosen(&mut self, cx: &mut Context<Self>) {
        let reading = self.reading();
        let shown = self.shown.iter().filter_map(|shown| if let Finding::Words(sheet) = shown { Some(sheet) } else { None });
        for sheet in shown.chain(&self.sheet) {
            sheet.update(cx, |sheet, cx| sheet.read_as(reading.clone(), cx));
        }
    }

    /// The words of a song, whose buttons do as chosen here.
    fn words_of(&self, song: Song, window: &mut Window, cx: &mut Context<Self>) -> Entity<Sheet> {
        let (finder, reading) = (self.tools.finder.clone(), self.reading());
        let sheet = cx.new(|cx| Sheet::new(finder, song, reading, cx));
        cx.subscribe_in(&sheet, window, |this, _, did, window, cx| match did {
            Did::TurnReadings => this.choose(|settings| settings.shows_readings = !settings.shows_readings, window, cx),
            Did::TurnLatin => this.choose(|settings| settings.shows_latin = !settings.shows_latin, window, cx),
            Did::TurnTranslation => this.choose(|settings| settings.shows_translation = !settings.shows_translation, window, cx),
            Did::Seek(to) => this.press(Action::Seek(*to), cx),
        })
        .detach();
        sheet
    }

    /// Shows the words of the card's song, those already there when it's the one that plays. A player that hasn't said how long its
    /// song is may yet have another recording, and then the card's own stay.
    fn show_words(&mut self, window: &mut Window, cx: &mut Context<Self>) {
        let Some(card) = self.card() else { return };
        // To read them is to stay here.
        card.opens = false;
        let card = card.clone();
        let is_sure =
            card.item.song.length_ms.is_none() || self.playing.as_ref().is_some_and(|playing| playing.song_now().length_ms.is_some());
        if self.is_playing(&card) && is_sure {
            return self.show_nothing(cx);
        }
        let sheet = self.words_of(card.item.song, window, cx);
        self.shown.push(Finding::Words(sheet));
        self.follow(cx);
        cx.notify();
    }

    /// Whether it's a card's song that the player plays. One heard while the player has it paused plays somewhere else.
    fn is_playing(&self, card: &Card) -> bool {
        self.playing.as_ref().is_some_and(|playing| playing.plays(&card.item.song) && (!card.is_heard || playing.session.playing))
    }

    /// Says something for a moment.
    fn say(&mut self, text: Phrase, cx: &mut Context<Self>) {
        self.said = Some(text);
        self.waits.saying = Some(cx.spawn(async move |this, cx| {
            cx.background_executor().timer(SAID_FOR).await;
            let _ = this.update(cx, |this, cx| {
                this.said = None;
                cx.notify();
            });
        }));
        cx.notify();
    }

    /// Looks for what a text says. One `from_outside` is a link opened with the app, which does with it what was chosen.
    pub fn find(&mut self, text: &str, from_outside: bool, cx: &mut Context<Self>) {
        let typed = text.trim().to_string();
        if typed.is_empty() {
            return;
        }
        self.stop_listening();
        self.page = Page::Songs;
        self.shown.clear();
        self.waits.opening = None;
        let finder = self.tools.finder.clone();
        let asked = typed.clone();
        let is_link = parse(&typed).is_some();
        let looked = cx.background_spawn(async move {
            // What's handed over with no music in it names no song.
            if from_outside && !is_link {
                return Ok(Found::Problem(Failure::InvalidUrl));
            }
            // A video that isn't music isn't the app's to open elsewhere.
            let other = if from_outside { finder.other_video(&asked).await } else { None };
            match other {
                Some(address) => Err(address),
                None => Ok(finder.find(&asked).await),
            }
        });
        let finding = cx.spawn(async move |this, cx| {
            let found = looked.await;
            let _ = this.update(cx, |this, cx| {
                this.waits.finding = None;
                match found {
                    Err(address) => cx.open_url(&address),
                    Ok(Found::Item(item)) => {
                        let opens = from_outside && this.settings.link_opens == LinkOpens::InService;
                        this.show_card(*item, opens, cx);
                    }
                    Ok(Found::Songs(songs)) => this.shown.push(Finding::Songs { typed, songs }),
                    Ok(Found::Problem(failure)) => {
                        let retry = can_change(failure).then_some(Retry::Find { typed, from_outside });
                        this.shown.push(Finding::Problem { said: said_of(failure), retry });
                    }
                }
                cx.notify();
            });
        });
        self.waits.finding = Some((is_link, finding));
        cx.notify();
    }

    /// Shows an item over what's shown, and looks for it in the service chosen.
    fn show_card(&mut self, item: Resolved, opens: bool, cx: &mut Context<Self>) {
        // One picked from an album takes the album's place, which no longer opens by itself.
        if let Some(under) = self.card() {
            under.opens = false;
        }
        let service = self.settings.service();
        self.shown.push(Finding::Card(Box::new(Card { item, is_heard: false, heard: None, service, opening: None, opens })));
        self.look_for_opening(cx);
        cx.notify();
    }

    /// Shows the song that plays, in place of what's shown.
    fn show_playing(&mut self, cx: &mut Context<Self>) {
        let Some(song) = self.playing.as_ref().map(Playing::song_now) else { return };
        self.stop_listening();
        self.waits.finding = None;
        self.page = Page::Songs;
        self.shown.clear();
        self.show_song(Song { artwork: self.cover.clone().or(song.artwork.clone()), ..song }, cx);
    }

    fn show_song(&mut self, song: Song, cx: &mut Context<Self>) {
        let link = song.url.as_deref().and_then(link_for);
        let item = match link {
            Some(link) => Resolved { url: link.url.clone(), link: Some(link), song },
            None => named(song),
        };
        self.show_card(item, false, cx);
    }

    /// Goes back to what was shown before, or to the words of what plays.
    fn go_back(&mut self, cx: &mut Context<Self>) {
        if self.page == Page::Settings {
            self.page = Page::Songs;
        } else {
            self.stop_listening();
            self.waits.finding = None;
            self.waits.opening = None;
            self.shown.pop();
            self.look_for_opening(cx);
        }
        cx.notify();
    }

    /// Leaves only the words of what plays.
    fn show_nothing(&mut self, cx: &mut Context<Self>) {
        self.shown.clear();
        self.stop_listening();
        self.waits.finding = None;
        self.waits.opening = None;
        cx.notify();
    }

    /// The card shown, or the one its words are shown over, where it's still looked for.
    fn card(&mut self) -> Option<&mut Card> {
        self.shown.iter_mut().rev().find_map(|shown| match shown {
            Finding::Card(card) => Some(&mut **card),
            _ => None,
        })
    }

    /// Looks for the card's item in its service, unless that's known.
    fn look_for_opening(&mut self, cx: &mut Context<Self>) {
        self.waits.opening = None;
        let finder = self.tools.finder.clone();
        let Some(card) = self.card() else { return };
        let Some(service) = card.service else { return };
        let before = match &card.opening {
            Some(opening) if !opening.is_unsure => return,
            before => before.clone(),
        };
        let item = card.item.clone();
        let looked = cx.background_spawn(async move { finder.opening(service, &item, before.as_ref()).await });
        self.waits.opening = Some(cx.spawn(async move |this, cx| {
            let opening = looked.await;
            let _ = this.update(cx, |this, cx| {
                this.waits.opening = None;
                // A card that goes takes its wait with it, so it's still there.
                let opens = this.card().is_some_and(|card| {
                    card.opening = Some(opening);
                    std::mem::take(&mut card.opens)
                });
                if opens {
                    this.open(cx);
                }
                cx.notify();
            });
        }));
    }

    /// Opens the card's item in a service, as soon as it's found there.
    fn open_in(&mut self, service: Service, cx: &mut Context<Self>) {
        let is_looking = self.waits.opening.is_some();
        let Some(card) = self.card() else { return };
        let is_another = card.service != Some(service);
        if is_another {
            (card.service, card.opening) = (Some(service), None);
        }
        if card.opening.as_ref().is_some_and(|opening| !opening.is_unsure) {
            self.open(cx);
        } else {
            card.opens = true;
            // One that's looked for there already goes on, as another look would start over.
            if is_another || !is_looking {
                self.look_for_opening(cx);
            }
        }
        cx.notify();
    }

    /// Opens the card's item where it was found, or does what was chosen for one that isn't there.
    fn open(&mut self, cx: &mut Context<Self>) {
        let missing = self.settings.not_found.into();
        let Some(card) = self.card() else { return };
        if let Some(address) = card.opening.as_ref().and_then(|opening| opening.address(&card.item, missing)) {
            cx.open_url(address);
        }
    }

    fn open_search(&mut self, cx: &mut Context<Self>) {
        if let Some(opening) = self.card().and_then(|card| card.opening.as_ref()) {
            cx.open_url(&opening.url);
        }
    }

    fn open_original(&mut self, cx: &mut Context<Self>) {
        if let Some(address) = self.card().and_then(|card| card.item.original()) {
            cx.open_url(address);
        }
    }

    fn copy_link(&mut self, cx: &mut Context<Self>) {
        let missing = self.settings.not_found.into();
        let Some(link) = self.card().and_then(|card| card.link(missing).map(str::to_string)) else { return };
        cx.write_to_clipboard(ClipboardItem::new_string(link));
        self.say(Phrase::LinkCopiedToClipboard, cx);
    }

    /// Takes what a look at the players found.
    fn plays(&mut self, playing: Option<Playing>, window: &mut Window, cx: &mut Context<Self>) {
        let place = playing.as_ref().and_then(|playing| {
            let length = playing.session.duration_ms.filter(|length| *length > 0)?;
            Some(playing.position_ms(cx.background_executor().now())? as f32 / length as f32)
        });
        // A slider that's held as it goes away can't say it was let go, so another takes its place.
        let can_slide = place.is_some() && playing.as_ref().is_some_and(|playing| playing.session.can.seek);
        if !can_slide && self.slides.take().is_some() {
            self.slider = Self::slider(cx);
        }
        if let Some(place) = place.filter(|_| self.slides.is_none()) {
            self.slider.0.update(cx, |slider, cx| slider.set_value(SliderValue::Single(place), window, cx));
        }
        if playing == self.playing {
            return;
        }
        let song = playing.as_ref().map(|playing| playing.song.clone());
        if song.as_ref() != self.playing.as_ref().map(|playing| &playing.song) {
            self.cover = None;
            self.sheet = song.clone().map(|song| self.words_of(song, window, cx));
            self.waits.cover = song.map(|song| {
                let finder = self.tools.finder.clone();
                // By its name alone: with its link, Spotify would be told what plays, which no one asked for.
                let named = Song { url: None, ..song };
                let looked = cx.background_spawn(async move { finder.cover(&named).await });
                cx.spawn(async move |this, cx| {
                    let cover = looked.await;
                    let _ = this.update(cx, |this, cx| {
                        this.cover = cover;
                        cx.notify();
                    });
                })
            });
        }
        let length_ms = playing.as_ref().and_then(|playing| playing.session.duration_ms);
        if let Some(sheet) = &self.sheet {
            sheet.update(cx, |sheet, cx| sheet.lasts(length_ms, cx));
        }
        self.playing = playing;
        self.follow(cx);
        cx.notify();
    }

    /// Keeps the words where the song is.
    fn follow(&self, cx: &mut Context<Self>) {
        let place = self.playing.as_ref().and_then(|playing| {
            let (position_ms, at) = playing.place()?;
            Some(Place { position_ms, at, speed: playing.speed(), playing: playing.session.playing, can_seek: playing.session.can.seek })
        });
        if let Some(sheet) = &self.sheet {
            sheet.update(cx, |sheet, cx| sheet.follow(place, cx));
        }
        // A card's words follow the player too once it plays their song, and until then where the song was heard.
        if let [.., Finding::Card(card), Finding::Words(sheet)] = self.shown.as_slice() {
            let playing = self.playing.as_ref().filter(|_| self.is_playing(card));
            let its = if playing.is_some() { place } else { card.heard };
            // It's as long as the player says, which has the recording that's heard.
            let length_ms = playing.and_then(|playing| playing.session.duration_ms);
            sheet.update(cx, |sheet, cx| {
                sheet.lasts(length_ms, cx);
                sheet.follow(its, cx);
            });
        }
    }

    /// Presses a button of the player, and shows it pressed until the player says so.
    fn press(&mut self, action: Action, cx: &mut Context<Self>) {
        let Some(playing) = &self.playing else { return };
        let (now, shown) = (cx.background_executor().now(), playing.clone());
        match action {
            Action::Toggle => self.playing = Some(playing.toggled(now)),
            Action::Seek(to) => self.playing = Some(playing.moved_to(to, now)),
            Action::Next | Action::Previous => {}
        }
        self.presses += 1;
        self.follow(cx);
        let computer = self.tools.computer.clone();
        cx.background_spawn(async move {
            if let Err(error) = computer.control(&shown.session, action).await {
                eprintln!("the player's button didn't work: {error}");
            }
        })
        .detach();
        cx.notify();
    }

    fn is_listening(&self) -> bool {
        self.waits.listening.is_some()
    }

    fn stop_listening(&mut self) {
        self.waits.listening = None;
    }

    /// Names the song the microphone hears.
    fn listen(&mut self, cx: &mut Context<Self>) {
        if self.is_listening() {
            self.stop_listening();
            return cx.notify();
        }
        self.page = Page::Songs;
        self.shown.clear();
        self.waits.finding = None;
        self.waits.opening = None;
        let (computer, finder) = (self.tools.computer.clone(), self.tools.finder.clone());
        let clock = cx.background_executor().clone();
        let heard = cx.background_spawn(async move { name_what_plays(&*computer, &finder, &clock).await });
        self.waits.listening = Some(cx.spawn(async move |this, cx| {
            let heard = heard.await;
            let _ = this.update(cx, |this, cx| {
                this.waits.listening = None;
                match heard {
                    Ok((heard, started)) => {
                        // It plays on something else, which can't be moved from here.
                        let place = heard.offset_ms.map(|position_ms| Place {
                            position_ms,
                            at: started,
                            speed: f64::from(heard.speed),
                            playing: true,
                            can_seek: false,
                        });
                        this.show_song(heard.song, cx);
                        if let Some(card) = this.card() {
                            (card.is_heard, card.heard) = (true, place);
                        }
                    }
                    Err(said) => this.shown.push(Finding::Problem { said, retry: Some(Retry::Listen) }),
                }
                cx.notify();
            });
        }));
        cx.notify();
    }
}

/// The song the microphone hears, with its cover, and when the sound of it starts, or why there's none.
async fn name_what_plays(computer: &dyn Computer, finder: &Finder, clock: &BackgroundExecutor) -> Result<(Heard, Instant), Phrase> {
    let (tell, told) = smol::channel::unbounded::<Vec<i16>>();
    let listening = computer.listen(Box::new(move |sound| {
        // Nobody listens any more once it's named.
        let _ = tell.try_send(sound);
    }));
    let mut listen = Listen::default();
    // The microphone can take a while to open, as when the person is asked first.
    let started = OnceLock::new();
    let starts = |sound: &[i16]| *started.get_or_init(|| started_at(clock.now(), sound.len()));
    let along = async {
        while let Ok(sound) = told.recv().await {
            starts(&sound);
            if let Some(outcome) = listen.hear(&finder.shazam, &sound, false).await {
                return outcome;
            }
        }
        std::future::pending().await
    };
    // Both go on at once; a song named before the end needs no more of the microphone.
    let outcome = match select(Box::pin(along), listening).await {
        Either::Left((outcome, _)) => outcome,
        Either::Right((sound, _)) => {
            let sound = sound.map_err(|_| Phrase::ErrorMicrophone)?;
            starts(&sound);
            Listen::default().hear(&finder.shazam, &sound, true).await.unwrap_or(Outcome::Nothing)
        }
    };
    match outcome {
        Outcome::Named(heard) => {
            let mut heard = *heard;
            heard.song.artwork = finder.cover(&heard.song).await;
            // The sound that named it has said when by now.
            Ok((heard, starts(&[])))
        }
        Outcome::Nothing => Err(Phrase::ErrorNoMatch),
        Outcome::Offline(_) => Err(Phrase::ErrorNetwork),
        Outcome::Unavailable => Err(Phrase::ErrorRecognitionUnavailable),
    }
}

/// When the first of so many `samples` was heard, the last of them `now`.
fn started_at(now: Instant, samples: usize) -> Instant {
    let lasted = Duration::from_millis((samples * 1000 / SAMPLE_RATE) as u64);
    now.checked_sub(lasted).unwrap_or(now)
}

fn said_of(failure: Failure) -> Phrase {
    match failure {
        Failure::InvalidUrl => Phrase::ErrorInvalidUrl,
        Failure::NotFound => Phrase::ErrorNotFound,
        Failure::RateLimited => Phrase::ErrorRateLimited,
        Failure::ServiceUnavailable => Phrase::ErrorServiceUnavailable,
        Failure::Network => Phrase::ErrorNetwork,
        Failure::MetadataUnavailable => Phrase::ErrorMetadataUnavailable,
    }
}

/// Whether asking again may get another answer.
fn can_change(failure: Failure) -> bool {
    !matches!(failure, Failure::InvalidUrl | Failure::NotFound)
}

/// What an item is, when it's not just a song.
fn kind(item: ItemType) -> Option<Phrase> {
    match item {
        ItemType::Track => None,
        ItemType::Album => Some(Phrase::TypeAlbum),
        ItemType::Artist => Some(Phrase::TypeArtist),
        ItemType::Playlist => Some(Phrase::TypePlaylist),
    }
}

impl Render for Crosstune {
    fn render(&mut self, window: &mut Window, cx: &mut Context<Self>) -> impl IntoElement {
        self.covers.update(cx, |covers, cx| covers.forget_unseen(window, cx));
        let body = match self.page {
            Page::Settings => self.settings_page(cx).into_any_element(),
            Page::Songs => self.body(window, cx),
        };
        div()
            .flex()
            .flex_col()
            .size_full()
            .bg(cx.theme().background)
            .text_color(cx.theme().foreground)
            .child(self.header(window, cx))
            .children(self.newer.as_ref().map(|version| self.newer_app(version, cx)))
            .child(body)
            .children(self.said.map(|said| header::passing_word(self.text(said), cx)))
            .children(self.player_bar(window, cx))
    }
}
