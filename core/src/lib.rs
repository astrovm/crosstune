//! What every Crosstune app shares, so a song is named and matched the same way on each of them.

mod apis;
mod cut_title;
pub mod destination;
mod entities;
pub mod finder;
mod gbk;
mod hangul;
pub mod japanese;
mod json;
mod kana;
pub mod kept;
pub mod labels;
pub mod languages;
pub mod latin;
pub mod links;
pub mod lyrics;
pub mod matcher;
pub mod musicbrainz;
pub mod names;
mod notes;
mod page_parts;
pub mod pages;
mod pattern;
mod phone;
pub mod players;
mod presto;
pub mod readings;
#[cfg(test)]
mod recorded;
#[cfg(test)]
mod replay;
pub mod resolver;
mod room;
pub mod search;
pub mod services;
pub mod shazam;
pub mod sheet;
pub mod shelf;
pub mod takes;
mod text;
mod thai;
pub mod tracking;
mod transform;
pub mod translation;
mod videos;
mod web;
pub mod web_access;
mod youtube_music;

pub use song::Song;

mod song;
