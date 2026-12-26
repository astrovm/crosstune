//! YouTube Music's own API, which its website and app ask.

use serde_json::{Value, json};

pub(crate) const NEXT_URL: &str = "https://music.youtube.com/youtubei/v1/next?prettyPrint=false";
pub(crate) const BROWSE_URL: &str = "https://music.youtube.com/youtubei/v1/browse?prettyPrint=false";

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
