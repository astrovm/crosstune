//! YouTube Music's own API, which its website and app ask.

use crate::json::Json as _;
use crate::text::{filled, normalize};
use serde_json::{Value, json};
use std::collections::BTreeSet;

pub(crate) const NEXT_URL: &str = "https://music.youtube.com/youtubei/v1/next?prettyPrint=false";
pub(crate) const BROWSE_URL: &str = "https://music.youtube.com/youtubei/v1/browse?prettyPrint=false";

pub(crate) const SEARCH_URL: &str = "https://music.youtube.com/youtubei/v1/search?prettyPrint=false";

/// Its search's tabs, as it encodes them itself.
pub(crate) const SONGS: &str = "EgWKAQIIAWoKEAoQAxAEEAkQBQ==";
pub(crate) const ALBUMS: &str = "EgWKAQIYAWoKEAoQAxAEEAkQBQ==";
pub(crate) const ARTISTS: &str = "EgWKAQIgAWoKEAoQAxAEEAkQBQ==";
pub(crate) const VIDEOS: &str = "EgWKAQIQAWoKEAoQAxAEEAkQBQ==";

/// Who asks: a client's name and version.
pub(crate) type Client = (&'static str, &'static str);
/// The website, which answers anyone.
pub(crate) const WEB: Client = ("WEB_REMIX", "1.20240101.01.00");
/// The Android app: only it is given words timed.
pub(crate) const APP: Client = ("ANDROID_MUSIC", "7.21.50");

/// A request as a client sends it, answered in `language` when there's one; what's asked is put in after.
pub(crate) fn body((name, version): Client, language: Option<&str>) -> Value {
    let mut client = json!({"clientName": name, "clientVersion": version});
    if let Some(language) = language {
        client["hl"] = language.into();
    }
    json!({"context": {"client": client}})
}

/// The result rows, which sit at varying depths depending on how the answer is sectioned.
pub(crate) fn rows(answer: &Value) -> Vec<&Value> {
    let row = answer.get("musicResponsiveListItemRenderer").filter(|row| row.is_object());
    let inside: Vec<&Value> = match answer {
        Value::Object(object) => object.values().collect(),
        Value::Array(list) => list.iter().collect(),
        _ => Vec::new(),
    };
    row.into_iter().chain(inside.into_iter().flat_map(rows)).collect()
}

/// One recording named by initials, with the artist credited as a whole or as a linked collaborator.
pub(crate) fn initial_video(answer: &Value, title: &str, artist: &str) -> Option<String> {
    let (name, credit) = (normalize(title), normalize(artist));
    let mut ids: BTreeSet<String> = rows(answer).into_iter().filter_map(|row| initial_id(row, &name, &credit)).collect();
    ids.pop_first().filter(|_| ids.is_empty())
}

fn initial_id(row: &Value, name: &str, credit: &str) -> Option<String> {
    let column = |at: usize| &row["flexColumns"][at]["musicResponsiveListItemFlexColumnRenderer"];
    let credited: Vec<&Value> = column(1)["text"].objects("runs").take_while(|run| run["text"] != " • ").collect();
    let is_credit = |said: &str| normalize(said) == credit;
    let is_linked = |run: &&Value| run["navigationEndpoint"]["browseEndpoint"].filled("browseId").is_some() && is_credit(&run.text("text"));
    let is_theirs = is_credit(&credited.iter().map(|run| run.text("text")).collect::<String>()) || credited.iter().any(is_linked);
    filled(row["playlistItemData"].text("videoId")).filter(|_| is_theirs && normalize(&column(0).runs("text")) == name)
}

#[cfg(test)]
mod tests {
    use super::*;

    fn row(id: &str, title: &str, credit: &[Value]) -> Value {
        let column = |runs: Value| json!({"musicResponsiveListItemFlexColumnRenderer": {"text": {"runs": runs}}});
        let columns = [column(json!([{"text": title}])), column(credit.iter().cloned().collect())];
        json!({"musicResponsiveListItemRenderer": {"flexColumns": columns, "playlistItemData": {"videoId": id}}})
    }

    #[test]
    fn a_song_named_by_its_initials_is_found_only_when_its_one() {
        let said = |text: &str| json!({"text": text});
        let linked = |text: &str| json!({"text": text, "navigationEndpoint": {"browseEndpoint": {"browseId": "UC1"}}});
        let length = [said(" • "), said("Cloud Harbor")];
        let found = |rows: &[Value]| initial_video(&json!({"rows": rows}), "W X T", "Cloud Harbor");
        let whole = row("whole", "w x t", &[&[said("Cloud "), said("Harbor")][..], &length].concat());
        assert_eq!(found(&[whole.clone(), row("other", "W X", &[said("Cloud Harbor")])]).as_deref(), Some("whole"));
        // The same video twice is one, and two are none.
        assert_eq!(found(&[whole.clone(), whole.clone()]).as_deref(), Some("whole"));
        assert_eq!(found(&[whole, row("second", "W X T", &[said("Cloud Harbor")])]), None);
        // One of many counts by the link to its page, and never what comes after the credit.
        assert_eq!(found(&[row("linked", "W X T", &[linked("Cloud Harbor"), said(" & Guest")])]).as_deref(), Some("linked"));
        assert_eq!(found(&[row("named", "W X T", &[said("Cloud Harbor"), said(" & Guest")])]), None);
        assert_eq!(found(&[row("later", "W X T", &[&[said("Guest")][..], &length].concat())]), None);
        assert_eq!(found(&[row("", "W X T", &[said("Cloud Harbor")])]), None);
    }
}
