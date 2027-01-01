//! Web addresses, read and written as the app's links are: each part encoded as a browser takes it.

use percent_encoding::percent_decode_str;
use std::fmt::Write as _;
use url::Url;

/// An `http` or `https` address, or none.
pub(crate) fn address(text: &str) -> Option<Url> {
    let url = Url::parse(text.trim()).ok().filter(|url| matches!(url.scheme(), "http" | "https"))?;
    let has_gap = host(&url).trim_end_matches('.').split('.').any(str::is_empty);
    (!has_gap).then_some(url)
}

/// The host of an address.
pub(crate) fn host(url: &Url) -> &str {
    url.host_str().unwrap_or_default()
}

/// An address's whole path, decoded.
pub(crate) fn path(url: &Url) -> String {
    percent_decode_str(url.path()).decode_utf8_lossy().into_owned()
}

/// The parts of an address's path that say anything, decoded.
pub(crate) fn segments(url: &Url) -> Vec<String> {
    every_segment(url).filter(|part| !part.is_empty()).collect()
}

/// The same with the empty ones, as after each "/" of "//song".
pub(crate) fn every_segment(url: &Url) -> impl Iterator<Item = String> {
    url.path_segments().into_iter().flatten().map(|part| percent_decode_str(part).decode_utf8_lossy().into_owned())
}

/// The first value a query has for `name`. One named with no "=" has none.
pub(crate) fn query(url: &Url, name: &str) -> Option<String> {
    url.query_pairs().find(|(one, _)| one == name).map(|(_, value)| value.into_owned())
}

/// `text` with every letter but the plain ones, and those in `kept`, encoded, a space as "%20".
fn encoded(text: &str, kept: &str) -> String {
    let mut written = String::with_capacity(text.len());
    for letter in text.chars() {
        if letter.is_ascii_alphanumeric() || "-_.*".contains(letter) || kept.contains(letter) {
            written.push(letter);
        } else {
            for byte in letter.encode_utf8(&mut [0; 4]).bytes() {
                let _ = write!(written, "%{byte:02X}");
            }
        }
    }
    written
}

/// An address with each of these names and values asked for in its query.
pub(crate) fn asking(address: &str, values: &[(&str, &str)]) -> String {
    let query: Vec<String> = values.iter().map(|(name, value)| format!("{name}={}", encoded(value, ""))).collect();
    format!("{address}?{}", query.join("&"))
}

/// An address with `text` as the last part of its path.
pub(crate) fn under(address: &str, text: &str) -> String {
    format!("{address}/{}", encoded(text, "!$&'()+,:;=@~[]"))
}

/// Whether `host` is `domain` itself or under it, but not a look-alike such as "notdeezer.com".
pub(crate) fn is_on(host: &str, domain: &str) -> bool {
    host.strip_suffix(domain).is_some_and(|under| under.is_empty() || under.ends_with('.'))
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn an_address_is_read_in_parts() {
        let read = address(" https://Example.com/a%20b//c?q=x+y%26&q=z&flag ");
        let read = read.as_ref();
        assert_eq!(read.map(host), Some("example.com"));
        assert_eq!(read.map(segments), Some(vec!["a b".to_string(), "c".to_string()]));
        assert_eq!(read.and_then(|url| query(url, "q")).as_deref(), Some("x y&"));
        assert_eq!(read.and_then(|url| query(url, "none")), None);
        assert!(address("ftp://example.com").is_none() && address("example.com").is_none());
    }

    #[test]
    fn an_address_is_written_encoded() {
        assert_eq!(
            asking("https://e.com/s", &[("q", "Mrs. Robinson & Co+1/愛"), ("id", "/g/1")]),
            "https://e.com/s?q=Mrs.%20Robinson%20%26%20Co%2B1%2F%E6%84%9B&id=%2Fg%2F1"
        );
        assert_eq!(under("https://e.com/s", "a b?#%;+愛"), "https://e.com/s/a%20b%3F%23%25;+%E6%84%9B");
        assert!(is_on("a.e.com", "e.com") && is_on("e.com", "e.com") && !is_on("note.com", "e.com"));
    }
}
