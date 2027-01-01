//! How the core asks the web: each app brings its own way to send a request.

use futures_util::future::{Either, select};
use std::pin::{Pin, pin};
use url::form_urlencoded;

/// Pages and answers are far smaller; anything bigger isn't what Crosstune asked for.
pub const MAX_ANSWER_BYTES: u64 = 8 * 1024 * 1024;

#[derive(Clone, Debug, PartialEq, Eq)]
pub struct Request {
    pub url: String,
    pub headers: Vec<(String, String)>,
    /// JSON to send, which makes it a POST; none makes it a GET, unless there's a `form`.
    pub json: Option<String>,
    /// What to send as a web page's form does, `application/x-www-form-urlencoded` and encoded as that already, which makes it
    /// a POST.
    pub form: Option<String>,
    /// Whether to go where a redirect leads, or answer the redirect itself.
    pub follows: bool,
    /// An answer with more than this is none.
    pub max_bytes: u64,
}

impl Request {
    #[must_use]
    pub fn get(url: impl Into<String>) -> Self {
        Self { url: url.into(), headers: Vec::new(), json: None, form: None, follows: true, max_bytes: MAX_ANSWER_BYTES }
    }

    #[must_use]
    pub fn post(url: impl Into<String>, json: String) -> Self {
        Self { json: Some(json), ..Self::get(url) }
    }

    /// Fields to send, each a name and its value. One name can have many.
    #[must_use]
    pub fn form<'f>(url: impl Into<String>, fields: impl IntoIterator<Item = (&'f str, String)>) -> Self {
        Self { form: Some(form_urlencoded::Serializer::new(String::new()).extend_pairs(fields).finish()), ..Self::get(url) }
    }

    #[must_use]
    pub fn with(mut self, name: &str, value: &str) -> Self {
        self.headers.push((name.to_string(), value.to_string()));
        self
    }

    /// As a phone's browser asks: Qobuz and Letras answer no other.
    pub(crate) fn like_a_phone(self) -> Self {
        [
            ("User-Agent", "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Mobile Safari/537.36"),
            ("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,image/avif,image/webp,*/*;q=0.8"),
            ("Accept-Language", "es-AR,es;q=0.9,en;q=0.8"),
            ("Upgrade-Insecure-Requests", "1"),
            ("Sec-Fetch-Mode", "navigate"),
            ("Sec-Fetch-Dest", "document"),
            ("Sec-Fetch-Site", "none"),
        ]
        .into_iter()
        .fold(self, |request, (name, value)| request.with(name, value))
    }
}

/// What a server answered, after any redirect.
#[derive(Clone, Debug, PartialEq, Eq)]
pub struct Answer {
    pub status: u16,
    /// Where it came from in the end.
    pub url: String,
    pub headers: Vec<(String, String)>,
    pub body: String,
}

impl Answer {
    #[must_use]
    pub fn is_success(&self) -> bool {
        matches!(self.status, 200..=299)
    }

    /// A header's value, whatever case its name is in.
    #[must_use]
    pub fn header(&self, name: &str) -> Option<&str> {
        self.headers.iter().find(|(known, _)| known.eq_ignore_ascii_case(name)).map(|(_, value)| value.as_str())
    }
}

/// Why a question has no answer.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum Trouble {
    /// The network failed, or the answer never came whole.
    Network,
    /// The service turned it down, with this status.
    Refused(u16),
    /// The service answered with an error of its own, by this number, or 0 when it didn't say.
    Said(i64),
    /// What came back isn't what it should be.
    Unreadable,
    /// Only one a lookup asks for help, as MusicBrainz, didn't say, see `matcher::Waits::help_ms`.
    Unhelped,
}

#[cfg(not(target_arch = "wasm32"))]
pub type Waiting<'a, T> = Pin<Box<dyn Future<Output = T> + Send + 'a>>;
#[cfg(target_arch = "wasm32")]
pub type Waiting<'a, T> = Pin<Box<dyn Future<Output = T> + 'a>>;

/// Something every thread can use, where there are threads.
#[cfg(not(target_arch = "wasm32"))]
pub trait Shared: Send + Sync {}
#[cfg(not(target_arch = "wasm32"))]
impl<T: Send + Sync + ?Sized> Shared for T {}
#[cfg(target_arch = "wasm32")]
pub trait Shared {}
#[cfg(target_arch = "wasm32")]
impl<T: ?Sized> Shared for T {}

/// What the core asks of the app around it: the web, a clock and a die. Dropping what `send` or `sleep` returns cancels it.
pub trait Outside: Shared {
    fn send(&self, request: Request) -> Waiting<'_, Result<Answer, Trouble>>;
    fn sleep(&self, ms: u64) -> Waiting<'_, ()>;
    /// Milliseconds since 1970.
    fn now_ms(&self) -> u64;
    /// Milliseconds on a clock no one sets, to time a lookup by. An app without one gives the time of day.
    fn steady_ms(&self) -> u64 {
        self.now_ms()
    }
    /// A string no one else has, of 32 letters and digits.
    fn nonce(&self) -> String;
    /// Whether it asks as a person's browser does. Spotify's pages name their item to anyone but a browser.
    fn is_browser(&self) -> bool {
        false
    }
    /// Whether it knows there's no network, so nothing asked again would be answered.
    fn is_offline(&self) -> bool {
        false
    }
}

/// What `asked` answers within `ms`, or none. With no time at all, it isn't even asked.
pub(crate) async fn within<T>(outside: &dyn Outside, ms: u64, asked: impl Future<Output = T>) -> Option<T> {
    if ms == 0 {
        return None;
    }
    match select(pin!(asked), outside.sleep(ms)).await {
        Either::Left((answer, _)) => Some(answer),
        Either::Right(_) => None,
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    /// A phone's or a computer's app, which says only what it must.
    struct App;

    impl Outside for App {
        fn send(&self, _: Request) -> Waiting<'_, Result<Answer, Trouble>> {
            Box::pin(std::future::pending())
        }
        fn sleep(&self, _: u64) -> Waiting<'_, ()> {
            Box::pin(std::future::pending())
        }
        fn now_ms(&self) -> u64 {
            1_700_000_000_000
        }
        fn nonce(&self) -> String {
            String::new()
        }
    }

    #[test]
    fn an_answer_has_room_for_eight_megabytes_unless_a_request_says_otherwise() {
        assert_eq!(Request::get("https://example.com").max_bytes, 8_388_608);
    }

    #[test]
    fn an_app_that_says_no_more_has_one_clock_and_is_no_browser() {
        assert_eq!(App.steady_ms(), App.now_ms());
        assert!(!App.is_browser() && !App.is_offline());
    }

    #[test]
    fn a_request_says_what_it_sends_and_how_much_it_reads() {
        let url = "https://a.com".to_string();
        let asked = Request { url, headers: Vec::new(), json: None, form: None, follows: true, max_bytes: 8_388_608 };
        assert_eq!(Request::get("https://a.com"), asked);
        assert_eq!(Request::post("https://a.com", "{}".to_string()), Request { json: Some("{}".to_string()), ..asked.clone() });
        let form = Request::form("https://a.com", [("q", "a b&c".to_string()), ("q", "é".to_string())]);
        assert_eq!(form, Request { form: Some("q=a+b%26c&q=%C3%A9".to_string()), ..asked });
    }
}
