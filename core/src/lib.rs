//! What every Crosstune app shares, so a song is named and matched the same way on each of them.

mod apis;
mod cut_title;
mod entities;
mod gbk;
mod hangul;
mod json;
mod kana;
pub mod kept;
pub mod labels;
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
#[cfg(test)]
mod recorded;
#[cfg(test)]
mod replay;
pub mod resolver;
pub mod services;
pub mod takes;
mod text;
mod videos;
mod web;
pub mod web_access;
mod youtube_music;

pub use song::Song;

mod song;
