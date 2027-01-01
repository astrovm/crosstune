//! The core's own types, told again for UniFFI, which can't see into another crate. Each must be as it is there, or this won't compile.

use crosstune_core::Song;
use crosstune_core::destination::{How, Missing, Opening};
use crosstune_core::languages::Told;
use crosstune_core::links::{Frontend, Link};
use crosstune_core::lyrics::{FirstLook, Found as Words, Line, Lyrics, Word};
use crosstune_core::matcher::Retry;
use crosstune_core::pages::Failure;
use crosstune_core::readings::Ruby;
use crosstune_core::resolver::Resolved;
use crosstune_core::services::{ItemType, Service};
use crosstune_core::shazam::Heard;
use crosstune_core::sheet::Changed;
use crosstune_core::translation::Translation;

#[uniffi::remote(Enum)]
pub enum ItemType {
    Track,
    Album,
    Artist,
    Playlist,
}

#[uniffi::remote(Enum)]
pub enum Service {
    Spotify,
    YoutubeMusic,
    Youtube,
    AppleMusic,
    Deezer,
    Tidal,
    Soundcloud,
    Bandcamp,
    Audiomack,
    AmazonMusic,
    Qobuz,
    PrestoMusic,
}

#[uniffi::remote(Enum)]
pub enum Frontend {
    Invidious,
    Piped,
}

#[uniffi::remote(Record)]
pub struct Link {
    pub service: Service,
    pub item: ItemType,
    pub id: String,
    pub url: String,
    pub region: Option<String>,
    pub frontend_url: Option<String>,
    pub frontend: Option<Frontend>,
}

#[uniffi::remote(Record)]
pub struct Song {
    pub title: String,
    pub artist: String,
    pub item: ItemType,
    pub artwork: Option<String>,
    pub tracks: Vec<Song>,
    pub track_count: Option<u64>,
    pub url: Option<String>,
    pub length_ms: Option<u64>,
    pub heard_length_ms: Option<u64>,
    pub recording_id: Option<String>,
    pub unnamed: bool,
    pub album: Option<String>,
    pub explicit: Option<bool>,
    pub edition_unread: bool,
    pub isrc: Option<String>,
    pub upc: Option<String>,
    pub release_type: Option<String>,
    pub played_by: Option<String>,
}

#[uniffi::remote(Record)]
pub struct Resolved {
    pub link: Option<Link>,
    pub url: String,
    pub song: Song,
}

#[uniffi::remote(Enum)]
pub enum How {
    Itself,
    Matched,
    Search,
}

#[uniffi::remote(Record)]
pub struct Retry {
    pub held_at_ms: Option<u64>,
}

#[uniffi::remote(Record)]
pub struct Opening {
    pub url: String,
    pub how: How,
    pub is_unsure: bool,
    pub is_missing: bool,
    pub retry: Option<Retry>,
}

#[uniffi::remote(Enum)]
pub enum Missing {
    Ask,
    Original,
    Search,
}

#[uniffi::remote(Enum)]
pub enum Failure {
    InvalidUrl,
    NotFound,
    RateLimited,
    ServiceUnavailable,
    Network,
    MetadataUnavailable,
}

#[uniffi::remote(Record)]
pub struct Heard {
    pub song: Song,
    pub apple_music_id: Option<String>,
    pub offset_ms: Option<u64>,
    pub match_id: Option<String>,
    pub speed: f32,
}

#[uniffi::remote(Record)]
pub struct Told {
    pub tag: String,
    pub confidence: f32,
}

#[uniffi::remote(Record)]
pub struct Word {
    pub ms: i64,
    pub text: String,
}

#[uniffi::remote(Record)]
pub struct Line {
    pub ms: i64,
    pub text: String,
    pub words: Vec<Word>,
    pub end_ms: Option<i64>,
}

#[uniffi::remote(Record)]
pub struct Words {
    pub words: String,
    pub lines: Vec<Line>,
    pub length_ms: Option<u64>,
    pub source: Option<String>,
    pub marked_instrumental: bool,
    pub times_borrowed: bool,
    pub retry_timing: bool,
}

#[uniffi::remote(Enum)]
pub enum Lyrics {
    Found(Words),
    None,
    Instrumental,
    LikelyInstrumental,
    Unavailable,
}

#[uniffi::remote(Enum)]
pub enum Changed {
    Nothing,
    Times,
    Words,
}

#[uniffi::remote(Record)]
pub struct FirstLook {
    pub lyrics: Lyrics,
    pub is_final: bool,
    pub is_fallback: bool,
}

#[uniffi::remote(Enum)]
pub enum Translation {
    NotNeeded,
    Lines(Vec<Option<String>>),
    Failed,
}

#[uniffi::remote(Record)]
pub struct Ruby {
    pub text: String,
    pub reading: Option<String>,
}
