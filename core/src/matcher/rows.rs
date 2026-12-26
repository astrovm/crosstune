//! A YouTube Music search result.

use super::recordings::{NumberedPart, is_live_album, numbered_part_before_notes};
use crate::json::Json;
use crate::names::{bare_title, same, title_names};
use crate::pages::clock_ms;
use crate::takes::says_live;
use crate::text::{normalize, trim};
use serde_json::Value;
use std::sync::OnceLock;

/// What YouTube Music puts between the parts of a row's second line.
pub(super) const BETWEEN: &str = " • ";

/// A row: its video, its name, its second line split up, and its length when it says.
#[derive(Debug, Default)]
pub(super) struct Row {
    pub(super) id: Option<String>,
    pub(super) name: String,
    /// "Artist • Album • 4:46" for songs, "Album • Artist • 2012" for albums and "Channel • 1.2M views • 3:45" for videos.
    pub(super) details: Vec<String>,
    pub(super) length: Option<u64>,
    pub(super) explicit: bool,
    titles: OnceLock<Vec<String>>,
    key: OnceLock<(String, String)>,
}

impl Row {
    pub(super) fn of(item: &Value) -> Self {
        let columns: Vec<String> =
            item.objects("flexColumns").map(|column| column["musicResponsiveListItemFlexColumnRenderer"].runs("text")).collect();
        let details: Vec<String> = columns.get(1).map_or("", String::as_str).split(BETWEEN).map(str::to_string).collect();
        let explicit = item.objects("badges").any(|badge| badge["musicInlineBadgeRenderer"]["icon"]["iconType"] == "MUSIC_EXPLICIT_BADGE");
        Self {
            id: item["playlistItemData"].filled("videoId").map(str::to_string),
            name: columns.into_iter().next().unwrap_or_default(),
            length: details.last().and_then(|length| clock_ms(trim(length))),
            details,
            explicit,
            ..Self::default()
        }
    }

    pub(super) fn artist(&self) -> &str {
        self.details.first().map_or("", String::as_str)
    }

    pub(super) fn album(&self) -> &str {
        self.details.get(1).map_or("", String::as_str)
    }

    /// The names it goes by.
    pub(super) fn titles(&self) -> &[String] {
        self.titles.get_or_init(|| title_names(&self.name))
    }

    /// Its name and artist, which two releases of one song share.
    pub(super) fn key(&self) -> &(String, String) {
        self.key.get_or_init(|| (normalize(&self.name), normalize(self.artist())))
    }

    pub(super) fn is(&self, other: &Self) -> bool {
        std::ptr::eq(self, other)
    }

    pub(super) fn is_live(&self) -> bool {
        says_live(&self.name) || is_live_album(self.album(), &self.name, self.artist())
    }

    /// Whether a row reads the same: an explicit and a clean edition of one recording differ only by the badge.
    pub(super) fn shows_the_same(&self, other: &Self) -> bool {
        self.name == other.name && self.details == other.details
    }

    /// The part its album says it is, for one whose name leaves it out.
    pub(super) fn part_on_album(&self) -> Option<NumberedPart> {
        part_on_album(&self.name, self.album())
    }
}

pub(super) fn part_on_album(name: &str, album: &str) -> Option<NumberedPart> {
    numbered_part_before_notes(album).filter(|part| same(&part.title, &bare_title(name)))
}

pub(super) fn all_show_the_same(rows: &[&Row]) -> bool {
    rows.windows(2).all(|pair| pair[0].shows_the_same(pair[1]))
}

/// The rows by the recording they name, in the order found.
pub(super) fn grouped<'r>(rows: impl IntoIterator<Item = &'r Row>) -> Vec<Vec<&'r Row>> {
    let mut groups: Vec<Vec<&Row>> = Vec::new();
    for row in rows {
        match groups.iter_mut().find(|group| group[0].key() == row.key()) {
            Some(group) => group.push(row),
            None => groups.push(vec![row]),
        }
    }
    groups
}

/// An explicit and a clean edition are one recording: the link's badge picks, or else the first.
pub(super) fn of_edition<'r>(rows: &[&'r Row], explicit: Option<bool>) -> Option<&'r Row> {
    rows.iter().find(|row| Some(row.explicit) == explicit).or(rows.first()).copied()
}

/// How many different videos rows play.
pub(super) fn ids<'r>(rows: impl IntoIterator<Item = &'r Row>) -> usize {
    let mut ids: Vec<&Option<String>> = rows.into_iter().map(|row| &row.id).collect();
    ids.sort();
    ids.dedup();
    ids.len()
}

#[cfg(test)]
pub(super) mod tests {
    use super::*;

    /// A row of a name with its second line, "Band • Album".
    pub(in crate::matcher) fn row(name: &str, line: &str, length: Option<u64>) -> Row {
        let details = line.split(BETWEEN).map(str::to_string).collect();
        Row { id: Some(name.to_string()), name: name.to_string(), details, length, ..Row::default() }
    }

    #[test]
    fn a_part_can_be_on_the_album_alone() {
        let on_album = |name, album: &str| row(name, &format!("Band • {album}"), None).part_on_album().map(|part| part.number);
        assert_eq!(on_album("Song (Live)", "Song, Pt. 2").as_deref(), Some("2"));
        assert_eq!(on_album("Other", "Song, Pt. 2"), None);
        assert_eq!(on_album("Song, Pt. 2", "Album"), None);
    }
}
