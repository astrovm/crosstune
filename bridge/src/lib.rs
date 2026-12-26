//! The shared core, as an app in Swift calls it.

mod phone;
#[cfg(test)]
mod tests;
mod types;
mod words;

pub use phone::{Header, Phone, WebAnswer, WebError, WebRequest};
pub use words::{Lit, Parts, Place, Sheet, is_line_timed};

use crosstune_core::Song;
use crosstune_core::destination::{Missing, Opening, named};
use crosstune_core::finder::{Device, Finder, Found as Item};
use crosstune_core::languages::{TRANSLATED_INTO, target_for};
use crosstune_core::links::{Input, looks_like_a_link, parse};
use crosstune_core::lyrics::{FirstLook, Lyrics};
use crosstune_core::pages::Failure;
use crosstune_core::players::{names_no_song, session_song};
use crosstune_core::resolver::Resolved;
use crosstune_core::services::Service;
use crosstune_core::shazam::{Heard, Listen, Outcome, SAMPLE_RATE, SAMPLES};
use crosstune_core::shelf::FileShelf;
use crosstune_core::translation::Translation;
use crosstune_core::web_access::MAX_ANSWER_BYTES;
use futures_util::lock::Mutex;
use phone::ThisPhone;
use std::path::PathBuf;
use std::sync::Arc;

uniffi::setup_scaffolding!();

/// What a text came to.
#[derive(Clone, Debug, PartialEq, uniffi::Enum)]
pub enum Found {
    Item {
        item: Box<Resolved>,
    },
    /// The songs named like it, the likeliest first.
    Songs {
        songs: Vec<Song>,
    },
    Problem {
        failure: Failure,
    },
}

/// Finds songs, where they open, and their words.
#[derive(uniffi::Object)]
pub struct Crosstune {
    finder: Arc<Finder>,
}

#[uniffi::export]
impl Crosstune {
    /// What it finds is kept in `folder`. `country` is the person's, two letters, or blank when unknown.
    #[uniffi::constructor]
    pub fn new(phone: Arc<dyn Phone>, folder: String, country: String, version: String) -> Self {
        let phone = Arc::new(ThisPhone::new(phone));
        let folder = PathBuf::from(folder);
        let device = Device { outside: phone.clone(), linguist: phone, country, version };
        Self { finder: Arc::new(Finder::new(device, |name| Arc::new(FileShelf::new(&folder, name)))) }
    }

    /// The item a link is to, the first that's music when there's more than one, or the songs named like anything else.
    pub async fn find(&self, text: String) -> Found {
        if is_other_links(&text) {
            return Found::Problem { failure: Failure::InvalidUrl };
        }
        match self.finder.find(&text).await {
            Item::Item(item) => Found::Item { item },
            Item::Songs(songs) => Found::Songs { songs },
            Item::Problem(failure) => Found::Problem { failure },
        }
    }

    /// The address of an item in a service. `before` is what was found there the last time.
    pub async fn opening(&self, service: Service, item: Resolved, before: Option<Opening>) -> Opening {
        self.finder.opening(service, &item, before.as_ref()).await
    }

    /// Where a link to a YouTube video that isn't music leads, or none for anything else. It's the link `find` takes, whatever is
    /// around it.
    pub async fn other_video(&self, text: String) -> Option<String> {
        let Some(Input::Link(link)) = parse(&text) else { return None };
        self.finder.other_video(&link.frontend_url.unwrap_or(link.url)).await
    }

    /// Its cover's address, looked up when nothing says it.
    pub async fn cover(&self, song: Song) -> Option<String> {
        self.finder.cover(&song).await
    }

    /// The first words found. When they aren't final, `retimed` may find better timed ones.
    pub async fn first_look(&self, song: Song) -> FirstLook {
        self.finder.lyrics.first_look(&song).await
    }

    pub async fn retimed(&self, song: Song, lyrics: Lyrics) -> Lyrics {
        self.finder.lyrics.retimed(&song, lyrics).await
    }

    /// A song's lines in the language `into`.
    pub async fn translate(&self, lines: Vec<String>, into: String) -> Translation {
        self.finder.translate(&lines, &into).await
    }

    /// A new listen, for one opening of the microphone.
    pub fn listening(&self) -> Arc<Listening> {
        Arc::new(Listening { finder: self.finder.clone(), listen: Mutex::default() })
    }
}

/// What a listen came to.
#[derive(Clone, Debug, PartialEq, uniffi::Enum)]
pub enum Naming {
    Named {
        heard: Box<Heard>,
    },
    /// Nobody knows a song like it.
    Nothing,
    Offline,
    Unavailable,
}

/// One listen, from the microphone's opening to a song's name.
#[derive(uniffi::Object)]
pub struct Listening {
    finder: Arc<Finder>,
    listen: Mutex<Listen>,
}

#[uniffi::export]
impl Listening {
    /// What there is to say with all the `sound` so far, or none when more of it may tell. It's 16,000 samples a second, each
    /// two bytes, the low one first. `is_over` when no more will come.
    pub async fn hear(&self, sound: Vec<u8>, is_over: bool) -> Option<Naming> {
        let sound: Vec<i16> = sound.as_chunks().0.iter().map(|sample| i16::from_le_bytes(*sample)).collect();
        let outcome = self.listen.lock().await.hear(&self.finder.shazam, &sound, is_over).await?;
        Some(match outcome {
            Outcome::Named(heard) => Naming::Named { heard },
            Outcome::Nothing => Naming::Nothing,
            Outcome::Offline(_) => Naming::Offline,
            Outcome::Unavailable => Naming::Unavailable,
        })
    }
}

/// How many seconds of sound a song is named by, at most.
#[uniffi::export]
pub fn seconds_to_hear() -> f64 {
    SAMPLES as f64 / SAMPLE_RATE as f64
}

/// A song known by its name, to find where it opens.
#[uniffi::export]
pub fn item_of(song: Song) -> Resolved {
    named(song)
}

/// The address to open for an item, or none when the person is to say first what's done with one the service doesn't have.
#[uniffi::export]
pub fn address_of(item: &Resolved, opening: &Opening, missing: Missing) -> Option<String> {
    opening.address(item, missing).map(str::to_string)
}

/// A song with only a name.
#[uniffi::export]
pub fn song_named(title: &str, artist: &str) -> Song {
    Song::new(title, artist)
}

/// The song a player says it plays, or none for anything else, as an ad or a radio's name.
#[uniffi::export]
pub fn song_played(title: &str, artist: &str) -> Option<Song> {
    session_song(title, artist).filter(|_| !names_no_song(title, artist))
}

/// Whether a text is a link to something that can be found, rather than a song's name.
#[uniffi::export]
pub fn is_link(text: &str) -> bool {
    parse(text).is_some()
}

/// Whether a text is links and nothing else, and none is to something that can be found. The core tells it of one link: more of
/// them have a space, so they'd be looked up as a song's name.
fn is_other_links(text: &str) -> bool {
    let mut words = text.split_whitespace().peekable();
    words.peek().is_some() && words.all(looks_like_a_link) && !is_link(text)
}

/// The most bytes of an answer that are read, for what an app asks the web on its own.
#[uniffi::export]
pub fn most_bytes() -> u64 {
    MAX_ANSWER_BYTES
}

/// Every service, in the order they're shown.
#[uniffi::export]
pub fn services() -> Vec<Service> {
    Service::ALL.to_vec()
}

/// A service's name.
#[uniffi::export]
pub fn service_label(service: Service) -> String {
    service.label().to_string()
}

/// What a service is kept as in the settings.
#[uniffi::export]
pub fn service_key(service: Service) -> String {
    service.key().to_string()
}

#[uniffi::export]
pub fn service_from_key(key: &str) -> Option<Service> {
    Service::from_key(key)
}

/// The languages words are translated into.
#[uniffi::export]
pub fn translated_into() -> Vec<String> {
    TRANSLATED_INTO.map(str::to_string).to_vec()
}

/// The one of them for a reader of this language, as "es-AR".
#[uniffi::export]
pub fn translated_for(reader: &str) -> String {
    target_for(reader)
}
