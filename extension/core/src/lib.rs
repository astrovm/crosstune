//! The shared core, as the browser extension's TypeScript calls it.

mod outside;

use crosstune_core::destination;
use crosstune_core::finder::{Device, Finder};
use crosstune_core::japanese;
use crosstune_core::languages::target_for;
use crosstune_core::latin::is_korean;
use crosstune_core::links::{link_for, service_for};
use crosstune_core::lyrics::{Clock, Lyrics, is_same_length, is_same_recording};
use crosstune_core::matcher;
use crosstune_core::players::page_song;
use crosstune_core::readings;
use crosstune_core::services::{ItemType, Service};
use crosstune_core::translation::Translation;
use crosstune_core::{Song as Named, sheet};
use futures_util::future::{Either, select};
use js_sys::{Promise, Uint8Array};
use outside::{Asker, Browser, Drawer};
use std::borrow::Cow;
use std::pin::pin;
use std::sync::Arc;
use wasm_bindgen::prelude::*;
use wasm_bindgen_futures::JsFuture;

#[wasm_bindgen(typescript_custom_section)]
const PLAYING: &str = r#"
/** What a music site's page says it plays. */
export interface Playing {
  host: string;
  title: string;
  artist: string;
  album: string;
  /** The video playing, on YouTube's two sites. */
  videoId?: string;
  /** How long it lasts, when the page's player says. */
  lengthMs?: number;
}
"#;

#[wasm_bindgen]
extern "C" {
    #[wasm_bindgen(typescript_type = "Playing")]
    pub type Playing;
    #[wasm_bindgen(method, getter)]
    fn host(this: &Playing) -> String;
    #[wasm_bindgen(method, getter)]
    fn title(this: &Playing) -> String;
    #[wasm_bindgen(method, getter)]
    fn artist(this: &Playing) -> String;
    #[wasm_bindgen(method, getter)]
    fn album(this: &Playing) -> String;
    #[wasm_bindgen(method, getter, js_name = videoId)]
    fn video_id(this: &Playing) -> Option<String>;
    #[wasm_bindgen(method, getter, js_name = lengthMs)]
    fn length_ms(this: &Playing) -> Option<f64>;
}

/// A service links can open in.
#[wasm_bindgen(getter_with_clone)]
pub struct ServiceOption {
    /// What the options keep it as: "youtubemusic".
    #[wasm_bindgen(readonly)]
    pub id: String,
    #[wasm_bindgen(readonly)]
    pub name: String,
}

/// The services the extension may ask, so links can open in them. The other four would need the browser to allow more sites.
const OFFERED: [Service; 8] = [
    Service::Spotify,
    Service::YoutubeMusic,
    Service::Youtube,
    Service::AppleMusic,
    Service::Deezer,
    Service::Tidal,
    Service::Soundcloud,
    Service::AmazonMusic,
];

fn id(service: Service) -> String {
    service.key().replace('_', "").to_lowercase()
}

#[wasm_bindgen]
#[must_use]
pub fn services() -> Vec<ServiceOption> {
    OFFERED.iter().map(|&service| ServiceOption { id: id(service), name: service.label().to_string() }).collect()
}

fn offered(id_of: &str) -> Option<Service> {
    OFFERED.into_iter().find(|&service| id(service) == id_of)
}

/// The service whose own site an address is on.
#[wasm_bindgen(js_name = serviceOf)]
#[must_use]
pub fn service_of(url: &str) -> Option<String> {
    service_for(url).map(id)
}

/// What a link is to.
#[wasm_bindgen(getter_with_clone)]
pub struct Link {
    #[wasm_bindgen(readonly)]
    pub service: String,
    /// "track", "album", "artist" or "playlist".
    #[wasm_bindgen(readonly, js_name = type)]
    pub item: String,
    #[wasm_bindgen(readonly)]
    pub id: String,
}

/// What an address is a link to, without asking anyone.
#[wasm_bindgen(js_name = linkOf)]
#[must_use]
pub fn link_of(url: &str) -> Option<Link> {
    link_for(url).map(|link| Link { service: id(link.service), item: link.item.path().to_string(), id: link.id })
}

/// Whether an item of this type can be looked up in a service itself, rather than searched for.
#[wasm_bindgen(js_name = canMatch)]
#[must_use]
pub fn can_match(service: &str, item: &str) -> bool {
    offered(service).zip(ItemType::from_path(item)).is_some_and(|(service, item)| matcher::can_match(service, item))
}

/// The language lyrics are translated into for a reader's own, by its tag.
#[wasm_bindgen(js_name = translatedInto)]
#[must_use]
pub fn translated_into(reader: &str) -> String {
    target_for(reader)
}

fn whole(ms: f64) -> u64 {
    ms.max(0.) as u64
}

/// Whether two lengths can be one recording's. One that isn't known can be any's.
#[wasm_bindgen(js_name = fitsLength)]
#[must_use]
pub fn fits_length(one: Option<f64>, other: Option<f64>) -> bool {
    is_same_length(one.map(whole), other.map(whole))
}

/// A song a page plays.
#[wasm_bindgen]
pub struct Song(Named);

#[wasm_bindgen]
impl Song {
    /// The song a page names, or none for anything else, whose name then goes nowhere.
    pub fn of(playing: &Playing) -> Option<Song> {
        let site = format!("https://{}/", playing.host());
        let song = page_song(service_for(&site), &playing.title(), &playing.artist(), &playing.album())?;
        // The very video that plays, whose own words are timed for it.
        let url = playing.video_id().map(|id| format!("{site}watch?v={id}"));
        Some(Self(Named { url, length_ms: playing.length_ms().map(whole), ..song }))
    }

    #[wasm_bindgen(getter)]
    #[must_use]
    pub fn title(&self) -> String {
        self.0.title.clone()
    }

    #[wasm_bindgen(getter)]
    #[must_use]
    pub fn artist(&self) -> String {
        self.0.artist.clone()
    }

    /// Whether both can be one recording, as far as their names and albums tell. How long each is, the page follows itself.
    #[wasm_bindgen(js_name = isSameSong)]
    #[must_use]
    pub fn is_same_song(&self, other: &Song) -> bool {
        is_same_recording(&Named { length_ms: None, ..self.0.clone() }, &other.0)
    }
}

/// What the looks for a song's words came to.
#[wasm_bindgen]
pub enum Outcome {
    Words = "words",
    /// The lyrics sites have none.
    None = "none",
    Instrumental = "instrumental",
    /// They wouldn't answer, which says nothing of the song.
    Unavailable = "unavailable",
}

/// What a look for a song's words came to, for `Showing` to show.
#[wasm_bindgen]
pub struct Look {
    lyrics: Lyrics,
    is_final: bool,
    is_fallback: bool,
}

#[wasm_bindgen]
impl Look {
    /// Whether that's all there is to find, so `retimed` has nothing to add.
    #[wasm_bindgen(getter, js_name = isFinal)]
    #[must_use]
    pub fn is_final(&self) -> bool {
        self.is_final
    }
}

/// The words a page shows of one song, which stay there while nearer ones are looked for.
#[wasm_bindgen]
pub struct Showing {
    words: sheet::Showing,
    is_fallback: bool,
}

#[wasm_bindgen]
impl Showing {
    /// Nothing yet, of a song this long.
    #[wasm_bindgen(constructor)]
    #[must_use]
    pub fn new(length_ms: Option<f64>) -> Self {
        Self { words: sheet::Showing::new(length_ms.map(whole)), is_fallback: false }
    }

    /// What the look for them came to, or none while they're looked for.
    #[wasm_bindgen(getter)]
    #[must_use]
    pub fn outcome(&self) -> Option<Outcome> {
        self.words.lyrics().map(|lyrics| match lyrics {
            Lyrics::Found(_) => Outcome::Words,
            Lyrics::None => Outcome::None,
            Lyrics::Instrumental | Lyrics::LikelyInstrumental => Outcome::Instrumental,
            Lyrics::Unavailable => Outcome::Unavailable,
        })
    }

    /// Whether they're words kept for another recording, as no site could be reached.
    #[wasm_bindgen(getter, js_name = isFallback)]
    #[must_use]
    pub fn is_fallback(&self) -> bool {
        self.is_fallback
    }

    /// Whether they're timed, for this song or for another recording of it.
    #[wasm_bindgen(getter, js_name = hasTimes)]
    #[must_use]
    pub fn has_times(&self) -> bool {
        self.words.has_times()
    }

    /// Whether other words may be nearer for a song as long as this one is now said to be, once some look came to an end.
    #[wasm_bindgen(getter, js_name = isOutdated)]
    #[must_use]
    pub fn is_outdated(&self) -> bool {
        self.words.is_outdated()
    }

    /// Words are looked for, for a song as long as it's said to be now. Any already shown stay meanwhile.
    pub fn look(&mut self) {
        self.words.look();
    }

    /// The player says how long the song is, and the words follow a song this long. False when it says nothing new.
    pub fn lasts(&mut self, length_ms: Option<f64>) -> bool {
        self.words.lasts(length_ms.map(whole))
    }

    /// Shows what was found, unless what's there is better.
    pub fn found(&mut self, look: &Look) {
        self.words.found(look.lyrics.clone());
        if self.words.lyrics() == Some(&look.lyrics) {
            self.is_fallback = look.is_fallback;
        }
    }

    /// The words as they're shown for the song, with no lines when there are none.
    #[must_use]
    pub fn sheet(&self) -> Sheet {
        Sheet(self.words.sheet().clone())
    }
}

/// A line of a song's words.
#[wasm_bindgen(getter_with_clone)]
pub struct Line {
    #[wasm_bindgen(readonly)]
    pub text: String,
    /// Whether it breaks only between its words.
    #[wasm_bindgen(readonly, js_name = isKorean)]
    pub is_korean: bool,
}

#[wasm_bindgen]
pub struct Sheet(sheet::Sheet);

#[wasm_bindgen]
impl Sheet {
    #[must_use]
    pub fn lines(&self) -> Vec<Line> {
        self.0.texts().into_iter().map(|text| Line { is_korean: is_korean(&text), text }).collect()
    }

    /// Whether it takes a `Japanese` to read it.
    #[wasm_bindgen(getter, js_name = isJapanese)]
    #[must_use]
    pub fn is_japanese(&self) -> bool {
        self.0.is_japanese()
    }

    /// What helps read its lines. Japanese has nothing here.
    #[must_use]
    pub fn readings(&self) -> Readings {
        Readings(self.0.readings(|| None))
    }

    /// Whether they can follow the song.
    #[wasm_bindgen(getter, js_name = isTimed)]
    #[must_use]
    pub fn is_timed(&self) -> bool {
        self.0.is_timed()
    }

    #[wasm_bindgen(js_name = hasSameWords)]
    #[must_use]
    pub fn has_same_words(&self, other: &Self) -> bool {
        self.0.has_same_words(&other.0)
    }

    /// The line being sung where the song is, or none before the first.
    #[must_use]
    pub fn lit(&self, position_ms: f64) -> Option<usize> {
        let clock = Clock { position_ms: position_ms as i64, at_ms: 0, speed: 1., playing: false };
        self.0.lit(&clock, 0).map(|lit| lit.line)
    }
}

/// A piece of a line, and how it's read when that isn't plain from it.
#[wasm_bindgen(getter_with_clone)]
#[derive(Clone)]
pub struct Ruby {
    #[wasm_bindgen(readonly)]
    pub text: String,
    #[wasm_bindgen(readonly)]
    pub reading: Option<String>,
}

/// What helps read a song's lines.
#[wasm_bindgen]
pub struct Readings(readings::Readings);

#[wasm_bindgen]
impl Readings {
    /// What a button for those over the line shows, or none when there are none.
    #[wasm_bindgen(getter)]
    #[must_use]
    pub fn sign(&self) -> Option<String> {
        self.0.sign().map(str::to_string)
    }

    /// A line in parts, some with their reading, or none when it has nothing to read.
    #[must_use]
    pub fn over(&self, line: usize) -> Option<Vec<Ruby>> {
        let parts = self.0.over.as_ref()?.get(line)?.as_ref()?;
        Some(parts.iter().map(|part| Ruby { text: part.text.clone(), reading: part.reading.clone() }).collect())
    }

    /// Whether any line can be written in Latin letters and isn't.
    #[wasm_bindgen(getter, js_name = hasLatin)]
    #[must_use]
    pub fn has_latin(&self) -> bool {
        self.0.latin.is_some()
    }

    /// A line in Latin letters, or none for one that's in them already.
    #[must_use]
    pub fn latin(&self, line: usize) -> Option<String> {
        self.0.latin.as_ref()?.get(line)?.clone()
    }
}

/// Reads Japanese, by a dictionary too large to load with the rest.
#[wasm_bindgen]
pub struct Japanese(japanese::Japanese);

#[wasm_bindgen]
impl Japanese {
    /// The names of the files it's read from.
    #[must_use]
    pub fn files() -> Vec<String> {
        japanese::files().map(str::to_string).collect()
    }

    /// Opens `files`, in the order of their names, or none when they aren't those.
    #[must_use]
    pub fn open(files: Vec<Uint8Array>) -> Option<Self> {
        let file = |name: &str| japanese::files().zip(&files).find(|(each, _)| *each == name).map(|(_, file)| Cow::Owned(file.to_vec()));
        japanese::Japanese::open(file).map(Self)
    }

    /// What helps read a song's lines.
    #[must_use]
    pub fn readings(&self, sheet: &Sheet) -> Readings {
        Readings(sheet.0.readings(|| Some(&self.0)))
    }
}

/// What came of a translation.
#[wasm_bindgen]
#[derive(Clone, Copy)]
pub enum Translated {
    /// They're in the reader's language already.
    NotNeeded = "notNeeded",
    Lines = "lines",
    Failed = "failed",
}

#[wasm_bindgen(getter_with_clone)]
pub struct Translations {
    #[wasm_bindgen(readonly)]
    pub outcome: Translated,
    /// Each line's, blank for one that needs none.
    #[wasm_bindgen(readonly)]
    pub lines: Vec<String>,
}

/// How a link's destination was found.
#[wasm_bindgen]
#[derive(Clone, Copy)]
pub enum How {
    /// It's the same item, looked up there.
    Exact = "exact",
    /// It's the same video or playlist, which both of YouTube's apps have.
    Direct = "direct",
    /// It's that service's own search for it.
    Search = "search",
}

/// Where a link goes.
#[wasm_bindgen(getter_with_clone)]
pub struct Destination {
    #[wasm_bindgen(readonly)]
    pub url: String,
    #[wasm_bindgen(readonly)]
    pub how: How,
}

/// How long MusicBrainz has to help with a link. A tab waits eight seconds in all, and opens the service's search when nobody
/// knows more.
const HELP_MS: u64 = 5_000;

/// Everything the extension asks about songs and links.
#[wasm_bindgen]
pub struct Core(Finder);

#[wasm_bindgen]
impl Core {
    /// `country` is the person's, two letters, or blank when unknown. `version` is the extension's.
    #[wasm_bindgen(constructor)]
    pub fn new(browser: Browser, country: &str, version: &str) -> Core {
        let browser = Arc::new(Asker::new(browser));
        let device = Device {
            outside: browser.clone(),
            linguist: browser.clone(),
            // It would take longer to load than most songs take to find, and hardly any is found only by it.
            dictionary: || None,
            country: country.to_string(),
            version: version.to_string(),
            waits: matcher::Waits { help_ms: Some(HELP_MS), ..matcher::Waits::default() },
        };
        Self(Finder::new(device, |name| Arc::new(Drawer::new(browser.clone(), name))))
    }

    /// Where a link goes for someone who prefers `service`, found within `ms`, or nowhere, to leave it alone.
    pub async fn redirect(&self, url: &str, service: &str, ms: u32) -> Option<Destination> {
        let opening = self.0.redirect(url, offered(service)?, ms.into()).await?;
        let how = match opening.how {
            destination::How::Matched => How::Exact,
            destination::How::Itself => How::Direct,
            destination::How::Search => How::Search,
        };
        Some(Destination { url: opening.url, how })
    }

    /// Whether a song's words were found before, for a recording as long, so a look for them shows them at once.
    #[wasm_bindgen(js_name = isKept)]
    #[must_use]
    pub fn is_kept(&self, song: &Song) -> bool {
        self.0.lyrics.is_kept(&song.0)
    }

    /// Looks for a song's words. Once `dropped` settles it stops, and comes to nothing, as each of these does.
    pub async fn look(&self, song: &Song, dropped: Promise) -> Option<Look> {
        let first = unless(dropped, self.0.lyrics.first_look(&song.0)).await?;
        Some(Look { lyrics: first.lyrics, is_final: first.is_final, is_fallback: first.is_fallback })
    }

    /// The words found, timed better when they can be.
    pub async fn retimed(&self, song: &Song, look: &Look, dropped: Promise) -> Option<Look> {
        let lyrics = unless(dropped, self.0.lyrics.retimed(&song.0, look.lyrics.clone())).await?;
        Some(Look { lyrics, is_final: true, is_fallback: false })
    }

    /// Whether lines may be in another language than `into`, told on the device.
    #[wasm_bindgen(js_name = isTranslatable)]
    pub async fn is_translatable(&self, lines: Vec<String>, into: &str) -> bool {
        self.0.is_translatable(&lines, into).await
    }

    pub async fn translate(&self, lines: Vec<String>, into: &str, dropped: Promise) -> Option<Translations> {
        let translation = unless(dropped, self.0.translate(&lines, into)).await?;
        let (outcome, lines) = match translation {
            Translation::NotNeeded => (Translated::NotNeeded, Vec::new()),
            Translation::Lines(lines) => (Translated::Lines, lines.into_iter().map(Option::unwrap_or_default).collect()),
            Translation::Failed => (Translated::Failed, Vec::new()),
        };
        Some(Translations { outcome, lines })
    }
}

/// What `work` comes to, or none once `dropped` settles, which gives up what it still asks.
async fn unless<T>(dropped: Promise, work: impl Future<Output = T>) -> Option<T> {
    match select(pin!(work), JsFuture::from(dropped)).await {
        Either::Left((done, _)) => Some(done),
        Either::Right(_) => None,
    }
}
