//! The parameters services add to their links to follow who shares them, which open nothing: Spotify's "si", Apple's "uo".

use crate::links::service_for;
use crate::web::address;
use percent_encoding::percent_decode_str;

const NAMES: [&str; 10] = ["si", "uo", "feature", "pp", "from", "ref", "ref_src", "fbclid", "gclid", "igshid"];
const STARTS: [&str; 2] = ["utm_", "search_"];
/// Bandcamp's start as YouTube's search itself does.
const SEARCH: &str = "search_query";

/// A service's link without them, and any other address as it is, as its site may need them.
#[must_use]
pub fn without_tracking(url: &str) -> String {
    let Some(mut read) = address(url).filter(|_| service_for(url).is_some()) else { return url.to_string() };
    let asked = read.query().unwrap_or_default().to_string();
    let kept: Vec<&str> = asked.split('&').filter(|part| !is_tracking(part)).collect();
    if kept.len() == asked.split('&').count() {
        return url.to_string();
    }
    read.set_query(Some(kept.join("&")).as_deref().filter(|kept| !kept.is_empty()));
    read.into()
}

fn is_tracking(part: &str) -> bool {
    let name = part.split('=').next().unwrap_or_default();
    let name = percent_decode_str(name).decode_utf8_lossy().to_lowercase();
    name != SEARCH && (NAMES.contains(&name.as_str()) || STARTS.iter().any(|start| name.starts_with(start)))
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn only_a_services_links_lose_what_follows_them() {
        for (url, clean) in [
            (
                "https://open.spotify.com/track/4cOdK2wGLETKBW3PvgPWqT?si=abc&utm_source=x",
                "https://open.spotify.com/track/4cOdK2wGLETKBW3PvgPWqT",
            ),
            ("https://music.apple.com/us/album/a/1?i=2&uo=4", "https://music.apple.com/us/album/a/1?i=2"),
            ("https://www.youtube.com/watch?v=dQw4w9WgXcQ&FEATURE=share&pp=x#t=1", "https://www.youtube.com/watch?v=dQw4w9WgXcQ#t=1"),
            ("https://www.youtube.com/results?search_query=a+b", "https://www.youtube.com/results?search_query=a+b"),
            ("https://a.bandcamp.com/track/b?from=search&search_item_id=1&search_sig=2", "https://a.bandcamp.com/track/b"),
            ("https://example.com/search?ref=1&q=a", "https://example.com/search?ref=1&q=a"),
            ("not an address", "not an address"),
        ] {
            assert_eq!(without_tracking(url), clean);
        }
    }
}
