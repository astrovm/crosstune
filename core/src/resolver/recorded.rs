//! What the core resolves links to, against what the Android app does with the same answers: `tests/answers/resolver.jsonl.gz`.

use super::*;
use crate::links::Input;
use crate::replay::{compare, read_link, read_song, write_link, write_song};
use serde_json::json;

fn input(given: &Value) -> Option<Input> {
    Some(if let Some(link) = read_link(&given["link"]) {
        Input::Link(link)
    } else if let Some(url) = given["short"].as_str() {
        Input::ShortLink(url.to_string())
    } else if let Some(key) = given["shazam"].as_str() {
        Input::ShazamTrack(key.to_string())
    } else {
        Input::Song { url: given["url"].as_str()?.to_string(), song: Box::new(read_song(&given["song"])) }
    })
}

fn failure(failure: Failure) -> &'static str {
    match failure {
        Failure::InvalidUrl => "INVALID_URL",
        Failure::NotFound => "NOT_FOUND",
        Failure::RateLimited => "RATE_LIMITED",
        Failure::ServiceUnavailable => "SERVICE_UNAVAILABLE",
        Failure::Network => "NETWORK",
        Failure::MetadataUnavailable => "METADATA_UNAVAILABLE",
    }
}

#[test]
fn every_link_resolves_as_in_the_android_app() -> std::io::Result<()> {
    compare("resolver", |scene, web| {
        let input = input(&scene["given"]).filter(|_| scene["ask"] == "resolve")?;
        Some(match web.run(Resolver::new(web.clone(), "US").resolve(&input)) {
            Ok(found) => {
                // The app keeps a song known by name as a link to a search for it, of no service.
                let by_name = json!({"item": "TRACK", "id": found.url, "url": found.url});
                json!({"link": found.link.as_ref().map_or(by_name, write_link), "song": write_song(&found.song)})
            }
            Err(Unresolved { failure: why, link: Some(link) }) => json!({"failed": failure(why), "link": write_link(&link)}),
            Err(Unresolved { failure: why, link: None }) => json!({"failed": failure(why)}),
        })
    })
}
