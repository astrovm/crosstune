//! YouTube Music's own API, which its website and app ask.

use serde_json::{Value, json};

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
