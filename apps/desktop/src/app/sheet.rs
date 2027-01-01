//! A song's words, following it as it plays, with how they're read over them, and under each line the same in Latin letters and its
//! translation.

use super::header::tool;
use super::read_over::{ReadOver, Units};
use super::state::{state, waiting};
use crate::texts::{Language, Phrase};
use crosstune_core::Song;
use crosstune_core::finder::Finder;
use crosstune_core::japanese::shipped;
use crosstune_core::lyrics::{Clock, Lyrics};
use crosstune_core::readings::{Readings, units};
use crosstune_core::sheet::{Changed, Lit, Showing};
use crosstune_core::translation::Translation;
use gpui_kit::assets::IconName;
use gpui_kit::component::button::{Button, ButtonVariants};
use gpui_kit::component::scroll::ScrollableElement;
use gpui_kit::component::{ActiveTheme, Selectable, StyledExt};
use gpui_kit::prelude::FluentBuilder;
use gpui_kit::*;
use std::ops::Range;
use std::sync::Arc;
use std::time::{Duration, Instant};

/// Someone scrolling reads somewhere else: the words wait this long before they follow the song again.
const READING_FOR: Duration = Duration::from_secs(5);
const GLIDE: Duration = Duration::from_millis(350);
/// Kept words of another recording, shown as no site answered, are looked for again this much later.
const LOOK_AGAIN: Duration = Duration::from_secs(60);
/// How far down the window the line being sung is, as part of its height.
const SUNG_AT: f32 = 0.35;
const LETTERS: f32 = 20.;

/// How the words are read, by what's chosen.
#[derive(Clone, Debug, PartialEq)]
pub(super) struct Reading {
    pub(super) language: Language,
    pub(super) shows_readings: bool,
    pub(super) shows_latin: bool,
    pub(super) shows_translation: bool,
    /// The language they're translated into.
    pub(super) into: String,
    /// How large they are, 1 as they come.
    pub(super) scale: f32,
}

/// Where the song that plays is.
#[derive(Clone, Copy, Debug, PartialEq)]
pub(super) struct Place {
    pub(super) position_ms: u64,
    pub(super) at: Instant,
    pub(super) speed: f64,
    pub(super) playing: bool,
    pub(super) can_seek: bool,
}

/// What someone did with the words.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub(super) enum Did {
    TurnReadings,
    TurnLatin,
    TurnTranslation,
    /// Wants the song from this many milliseconds in.
    Seek(u64),
}

/// Where the translation is.
#[derive(Clone, Debug, PartialEq)]
enum Layer {
    /// Not asked for.
    None,
    Asking,
    /// The words are in the reader's language already.
    NotNeeded,
    Lines(Vec<Option<String>>),
    Failed,
}

/// Whether the lines are where they were last laid out.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
enum Laid {
    Still,
    /// They say more or less than they did then.
    Changed,
    /// They're laid out as they are now, for the first time.
    Again,
}

/// The words on their way from one place to another.
#[derive(Clone, Copy)]
struct Glide {
    from: Pixels,
    to: Pixels,
    since: Instant,
}

impl Glide {
    /// Where the words are `now`, slower as they get there, and whether they're there.
    fn put(&self, now: Instant) -> (Pixels, bool) {
        let gone = now.saturating_duration_since(self.since).as_secs_f32() / GLIDE.as_secs_f32();
        let is_there = gone >= 1.;
        let left = if is_there { 0. } else { (1. - gone).powi(3) };
        (self.to + (self.from - self.to) * left, is_there)
    }
}

/// A line as it's shown.
#[derive(Clone, Debug, Default, PartialEq, Eq)]
pub(super) struct Shown {
    pub(super) text: String,
    /// The line in parts with their readings over them. None when it has none, or they're off.
    pub(super) over: Option<Units>,
    /// The line in Latin letters and its translation, those there are.
    pub(super) layers: Vec<String>,
    pub(super) is_lit: bool,
    /// Whether another line is the one to look at.
    pub(super) is_dim: bool,
    /// What's still to be sung of the line that's lit, when its words are timed.
    pub(super) left: Option<Range<usize>>,
    /// Where in the song it plays from, when it can be moved there.
    pub(super) seek: Option<u64>,
}

pub(super) struct Sheet {
    finder: Arc<Finder>,
    pub(super) song: Song,
    reading: Reading,
    words: Showing,
    /// What helps read them, once it's worked out.
    readings: Readings,
    /// Of each line, its parts as they're drawn.
    over: Vec<Option<Units>>,
    layer: Layer,
    place: Option<Place>,
    lit: Option<Lit>,
    /// What the clock counts from.
    since: Instant,
    scroll: ScrollHandle,
    glide: Option<Glide>,
    /// Where the words were last put, to tell when someone moves them.
    put: Option<Pixels>,
    read_since: Option<Instant>,
    /// Whether the lit line has yet to be brought into place.
    is_off: bool,
    laid: Laid,
    looking: Option<Task<()>>,
    being_read: Option<Task<()>>,
    lighting: Option<Task<()>>,
    translating: Option<Task<()>>,
}

impl EventEmitter<Did> for Sheet {}

impl Sheet {
    pub(super) fn new(finder: Arc<Finder>, song: Song, reading: Reading, cx: &mut Context<Self>) -> Self {
        let mut this = Self {
            finder,
            words: Showing::new(song.length_ms),
            song,
            reading,
            readings: Readings::default(),
            over: Vec::new(),
            layer: Layer::None,
            place: None,
            lit: None,
            since: cx.background_executor().now(),
            scroll: ScrollHandle::new(),
            glide: None,
            put: None,
            read_since: None,
            is_off: false,
            laid: Laid::Still,
            looking: None,
            being_read: None,
            lighting: None,
            translating: None,
        };
        this.look(cx);
        this
    }

    /// Looks for the words, showing the first found while better timed ones are looked for. Any already shown stay meanwhile.
    fn look(&mut self, cx: &mut Context<Self>) {
        self.words.look();
        let (finder, song) = (self.finder.clone(), self.song.clone());
        self.looking = Some(cx.spawn(async move |this, cx| {
            let first = cx.background_spawn({
                let (finder, song) = (finder.clone(), song.clone());
                async move { finder.lyrics.first_look(&song).await }
            });
            let first = first.await;
            let is_fallback = first.is_fallback;
            let _ = this.update(cx, |this, cx| this.found(first.lyrics.clone(), cx));
            if !first.is_final {
                let better = cx.background_spawn(async move { finder.lyrics.retimed(&song, first.lyrics).await }).await;
                let _ = this.update(cx, |this, cx| this.found(better, cx));
            }
            let _ = this.update(cx, |this, cx| this.look_if_outdated(cx));
            if is_fallback {
                cx.background_executor().timer(LOOK_AGAIN).await;
                let _ = this.update(cx, |this, cx| this.look(cx));
            }
        }));
        cx.notify();
    }

    /// The player says how long the song is, to another second or once it knows better. The words follow a song this long.
    pub(super) fn lasts(&mut self, length_ms: Option<u64>, cx: &mut Context<Self>) {
        if self.words.lasts(length_ms) {
            self.song.length_ms = length_ms;
            self.lit = None;
            self.light(cx);
            self.look_if_outdated(cx);
        }
    }

    /// Looks again for words that may not be the nearest for a song as long as this one is now said to be.
    fn look_if_outdated(&mut self, cx: &mut Context<Self>) {
        if self.words.is_outdated() {
            self.look(cx);
        }
    }

    pub(super) fn found(&mut self, lyrics: Lyrics, cx: &mut Context<Self>) {
        let changed = self.words.found(lyrics);
        if changed == Changed::Nothing {
            return;
        }
        if changed == Changed::Words {
            self.read_lines(cx);
            self.layer = Layer::None;
            self.translating = None;
            self.scroll.set_offset(point(px(0.), px(0.)));
            (self.glide, self.put, self.read_since) = (None, None, None);
            self.laid = Laid::Changed;
        }
        self.lit = None;
        self.light(cx);
        self.translate(cx);
        cx.notify();
    }

    /// Works out how the lines are read, away from the window: Japanese has a dictionary to open first.
    fn read_lines(&mut self, cx: &mut Context<Self>) {
        (self.readings, self.over) = (Readings::default(), Vec::new());
        let lines = self.words.sheet().texts();
        let read = cx.background_spawn(async move { Readings::of(&lines, shipped()) });
        self.being_read = Some(cx.spawn(async move |this, cx| {
            let readings = read.await;
            let _ = this.update(cx, |this, cx| {
                this.over = readings.over.iter().flatten().map(|line| line.as_deref().map(|parts| units(parts).into())).collect();
                this.readings = readings;
                this.lines_changed();
                cx.notify();
            });
        }));
    }

    /// Follows the song from this place in it, or none to be only read.
    pub(super) fn follow(&mut self, place: Option<Place>, cx: &mut Context<Self>) {
        if self.place != place {
            self.place = place;
            self.light(cx);
        }
    }

    pub(super) fn read_as(&mut self, reading: Reading, cx: &mut Context<Self>) {
        if self.reading == reading {
            return;
        }
        if self.reading.into != reading.into {
            self.layer = Layer::None;
            self.translating = None;
        }
        self.reading = reading;
        self.lines_changed();
        self.translate(cx);
        cx.notify();
    }

    /// The lines move as their layers come and go.
    fn lines_changed(&mut self) {
        self.is_off = self.lit.is_some();
        self.laid = Laid::Changed;
    }

    fn ms_at(&self, now: Instant) -> i64 {
        let ms = |span: Duration| i64::try_from(span.as_millis()).unwrap_or(i64::MAX);
        now.checked_duration_since(self.since).map_or_else(|| -ms(self.since.saturating_duration_since(now)), ms)
    }

    /// Lights the line being sung, and wakes for the next.
    fn light(&mut self, cx: &mut Context<Self>) {
        self.lighting = None;
        let now = self.ms_at(cx.background_executor().now());
        let clock = self.place.filter(|_| self.words.sheet().is_timed()).map(|place| Clock {
            position_ms: i64::try_from(place.position_ms).unwrap_or(i64::MAX),
            at_ms: self.ms_at(place.at),
            speed: place.speed,
            playing: place.playing,
        });
        let lit = clock.and_then(|clock| self.words.sheet().lit(&clock, now));
        if lit != self.lit {
            self.is_off |= lit.is_some_and(|lit| self.lit.is_none_or(|before| before.line != lit.line));
            self.lit = lit;
            cx.notify();
        }
        self.lighting = clock.and_then(|clock| self.words.sheet().until_next(&clock, now)).map(|ms| {
            cx.spawn(async move |this, cx| {
                cx.background_executor().timer(Duration::from_millis(ms)).await;
                let _ = this.update(cx, |this, cx| this.light(cx));
            })
        });
    }

    /// Asks for the translation once it's wanted.
    fn translate(&mut self, cx: &mut Context<Self>) {
        if !self.reading.shows_translation
            || self.words.sheet().lines.is_empty()
            || matches!(self.layer, Layer::Asking | Layer::NotNeeded | Layer::Lines(_))
        {
            return;
        }
        self.layer = Layer::Asking;
        let (finder, lines, into) = (self.finder.clone(), self.words.sheet().texts(), self.reading.into.clone());
        let asked = cx.background_spawn(async move { finder.translate(&lines, &into).await });
        self.translating = Some(cx.spawn(async move |this, cx| {
            let layer = match asked.await {
                Translation::NotNeeded => Layer::NotNeeded,
                Translation::Lines(lines) => Layer::Lines(lines),
                Translation::Failed => Layer::Failed,
            };
            let _ = this.update(cx, |this, cx| {
                this.layer = layer;
                this.lines_changed();
                cx.notify();
            });
        }));
        cx.notify();
    }

    /// Brings the line being sung to its place, unless someone's reading elsewhere.
    fn bring_line(&mut self, window: &mut Window, cx: &mut Context<Self>) {
        let now = cx.background_executor().now();
        let at = self.scroll.offset().y;
        if self.laid == Laid::Again {
            // A page that got shorter moves by itself when it was at its end.
            (self.laid, self.put) = (Laid::Still, self.put.map(|_| at));
        } else if self.put.is_some_and(|put| (put - at).abs() > px(1.)) {
            (self.glide, self.put, self.read_since) = (None, Some(at), Some(now));
        }
        if self.laid == Laid::Changed {
            // Where each line will be is known once this frame is laid out.
            (self.laid, self.glide) = (Laid::Again, None);
            return window.request_animation_frame();
        }
        if self.read_since.is_some_and(|since| now.saturating_duration_since(since) < READING_FOR) {
            return;
        }
        if let Some(lit) = self.lit.filter(|_| self.is_off) {
            // Not laid out yet, it's brought once it is.
            let Some(bounds) = self.scroll.bounds_for_item(lit.line) else { return window.request_animation_frame() };
            let shown = self.scroll.bounds();
            let to = shown.top() + shown.size.height * SUNG_AT - bounds.top();
            let to = to.clamp(-self.scroll.max_offset().y.abs(), px(0.));
            self.is_off = false;
            self.read_since = None;
            self.glide = Some(Glide { from: at, to, since: now });
        }
        if let Some(glide) = self.glide {
            let (put, is_there) = if cx.reduce_motion() { (glide.to, true) } else { glide.put(now) };
            self.scroll.set_offset(point(px(0.), put));
            self.put = Some(put);
            if is_there {
                self.glide = None;
            } else {
                window.request_animation_frame();
            }
        }
    }

    fn tools(&self, cx: &mut Context<Self>) -> Div {
        let say = |phrase| self.reading.language.say(phrase);
        let translates = self.layer != Layer::NotNeeded;
        div()
            .absolute()
            .top_1()
            .right_3()
            // The line behind isn't what's clicked.
            .occlude()
            .flex()
            .rounded(cx.theme().radius)
            .bg(cx.theme().background)
            .when_some(self.readings.sign(), |tools, sign| {
                let readings = Button::new("readings")
                    .ghost()
                    .label(sign)
                    .accessibility_label(say(Phrase::LyricsReadings))
                    .tooltip(say(Phrase::LyricsReadings));
                let readings = readings.selected(self.reading.shows_readings);
                tools.child(readings.on_click(cx.listener(|_, _, _, cx| cx.emit(Did::TurnReadings))))
            })
            .when(self.readings.latin.is_some(), |tools| {
                let latin = Button::new("latin")
                    .ghost()
                    .label("Aa")
                    .accessibility_label(say(Phrase::LyricsRomanized))
                    .tooltip(say(Phrase::LyricsRomanized));
                tools.child(latin.selected(self.reading.shows_latin).on_click(cx.listener(|_, _, _, cx| cx.emit(Did::TurnLatin))))
            })
            .when(translates, |tools| {
                let shown = self.reading.shows_translation;
                let button = tool("translate", IconName::Languages, say(Phrase::LyricsTranslation))
                    .selected(shown)
                    .loading(self.layer == Layer::Asking);
                tools.child(button.on_click(cx.listener(|_, _, _, cx| cx.emit(Did::TurnTranslation))))
            })
    }

    /// Said over the words when their translation couldn't be had, to ask again.
    fn failure(&self, cx: &mut Context<Self>) -> Option<impl IntoElement + use<>> {
        let is_failed = self.reading.shows_translation && self.layer == Layer::Failed;
        let says = self.reading.language.say(Phrase::LyricsTranslationFailed);
        is_failed.then(|| {
            div().flex_none().px_4().pt_1().pr(px(100.)).child(
                Button::new("translate-again")
                    .ghost()
                    .icon(IconName::RotateCcw)
                    .label(says)
                    .on_click(cx.listener(|this, _, _, cx| this.translate(cx))),
            )
        })
    }

    /// Each line, by where the song is and what's chosen.
    pub(super) fn shown(&self) -> Vec<Shown> {
        let place = self.place.filter(|_| self.words.sheet().is_timed());
        let over = if self.reading.shows_readings { self.over.as_slice() } else { &[] };
        let latin = self.readings.latin.as_deref().filter(|_| self.reading.shows_latin).unwrap_or_default();
        let translated = match &self.layer {
            Layer::Lines(lines) if self.reading.shows_translation => lines.as_slice(),
            _ => &[],
        };
        let shown = self.words.sheet().lines.iter().enumerate().map(|(at, line)| {
            let lit = self.lit.filter(|lit| lit.line == at);
            let layers = [latin.get(at).cloned().flatten(), translated.get(at).cloned().flatten()];
            let can_seek = line.is_timed() && place.is_some_and(|place| place.can_seek);
            Shown {
                text: line.text.clone(),
                over: over.get(at).cloned().flatten(),
                layers: layers.into_iter().flatten().collect(),
                is_lit: lit.is_some(),
                is_dim: place.is_some() && lit.is_none(),
                left: lit
                    .and_then(|lit| self.words.sheet().parts(lit))
                    .map(|(sung, _)| sung.len()..line.text.len())
                    .filter(|left| !left.is_empty()),
                seek: u64::try_from(line.ms).ok().filter(|_| can_seek),
            }
        });
        shown.collect()
    }

    fn words(&self, cx: &mut Context<Self>) -> impl IntoElement + use<> {
        let dim = cx.theme().muted_foreground;
        let letters = px(LETTERS * self.reading.scale);
        let lines = self.shown().into_iter().enumerate().map(|(at, line)| {
            let says = std::iter::once(&line.text).chain(&line.layers).map(String::as_str).collect::<Vec<_>>().join("\n");
            let words = match line.over {
                Some(units) => ReadOver { units, left: line.left, dim }.into_any_element(),
                None => {
                    StyledText::new(line.text).with_highlights(line.left.map(|left| (left, HighlightStyle::color(dim)))).into_any_element()
                }
            };
            div()
                .id(("line", at))
                .test_support()
                .role(Role::ListItem)
                .aria_label(says)
                .aria_selected(line.is_lit)
                .py_1()
                .min_h(letters)
                .text_color(if line.is_dim { dim } else { cx.theme().foreground })
                .when(line.is_lit, |shown| shown.font_semibold())
                .child(words)
                .children(line.layers.into_iter().map(|layer| div().text_size(letters * 0.75).font_normal().text_color(dim).child(layer)))
                .when_some(line.seek, |shown, from| {
                    shown.cursor_pointer().on_click(cx.listener(move |_, _, _, cx| cx.emit(Did::Seek(from))))
                })
        });
        div()
            .id("lines")
            .role(Role::List)
            .size_full()
            .px_4()
            // Below the tools, which would hide the end of a long first line.
            .pt(px(44.))
            .pb(px(240.))
            .overflow_y_scroll()
            .track_scroll(&self.scroll)
            .text_size(letters)
            .line_height(relative(1.35))
            .children(lines)
            .test_support()
    }
}

impl Render for Sheet {
    fn render(&mut self, window: &mut Window, cx: &mut Context<Self>) -> impl IntoElement {
        let say = |phrase| self.reading.language.say(phrase);
        let sheet = div().flex().flex_col().flex_1().min_h_0();
        let says = match self.words.lyrics() {
            None => waiting(say(Phrase::LyricsLoading), false),
            Some(Lyrics::None) => state(IconName::SearchX, say(Phrase::LyricsNone), None),
            Some(Lyrics::Instrumental | Lyrics::LikelyInstrumental) => state(IconName::Music, say(Phrase::LyricsInstrumental), None),
            Some(Lyrics::Unavailable) => {
                let again =
                    Button::new("retry").primary().label(say(Phrase::RetryButton)).on_click(cx.listener(|this, _, _, cx| this.look(cx)));
                state(IconName::CircleAlert, say(Phrase::ErrorServiceUnavailable), Some(again))
            }
            Some(Lyrics::Found(_)) => {
                self.bring_line(window, cx);
                let words =
                    div().relative().flex_1().min_h_0().child(self.words(cx)).vertical_scrollbar(&self.scroll).child(self.tools(cx));
                return sheet.children(self.failure(cx)).child(words);
            }
        };
        sheet.child(says)
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::prelude::v1::test;

    #[test]
    fn the_words_slow_down_as_they_get_there() {
        let since = Instant::now();
        let glide = Glide { from: px(100.), to: px(20.), since };
        let put = |ms| glide.put(since + Duration::from_millis(ms));
        assert_eq!(put(0), (px(100.), false));
        assert_eq!(put(175), (px(30.), false));
        for later in [350, 351, 9000] {
            assert_eq!(put(later), (px(20.), true));
        }
    }
}
