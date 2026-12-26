//! How the core asks the web: each app brings its own way to send a request.

use std::pin::Pin;

/// Pages and answers are far smaller; anything bigger isn't what Crosstune asked for.
pub const MAX_ANSWER_BYTES: u64 = 8 * 1024 * 1024;

#[derive(Clone, Debug, PartialEq, Eq)]
pub struct Request {
    pub url: String,
    pub headers: Vec<(String, String)>,
    /// JSON to send, which makes it a POST; none makes it a GET.
    pub json: Option<String>,
    /// An answer with more than this is none.
    pub max_bytes: u64,
}

impl Request {
    #[must_use]
    pub fn get(url: impl Into<String>) -> Self {
        Self { url: url.into(), headers: Vec::new(), json: None, max_bytes: MAX_ANSWER_BYTES }
    }

    #[must_use]
    pub fn post(url: impl Into<String>, json: String) -> Self {
        Self { json: Some(json), ..Self::get(url) }
    }

    #[must_use]
    pub fn with(mut self, name: &str, value: &str) -> Self {
        self.headers.push((name.to_string(), value.to_string()));
        self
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
}

/// Why a question has no answer.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum Trouble {
    /// The network failed, or the answer never came whole.
    Network,
    /// The service turned it down, with this status.
    Refused(u16),
    /// What came back isn't what it should be.
    Unreadable,
}

#[cfg(not(target_arch = "wasm32"))]
pub type Waiting<'a, T> = Pin<Box<dyn Future<Output = T> + Send + 'a>>;
#[cfg(target_arch = "wasm32")]
pub type Waiting<'a, T> = Pin<Box<dyn Future<Output = T> + 'a>>;

/// What the core asks of the app around it: the web, a clock and a die. Dropping what `send` or `sleep` returns cancels it.
#[cfg(not(target_arch = "wasm32"))]
pub trait Outside: Send + Sync {
    fn send(&self, request: Request) -> Waiting<'_, Result<Answer, Trouble>>;
    fn sleep(&self, ms: u64) -> Waiting<'_, ()>;
    /// Milliseconds since 1970.
    fn now_ms(&self) -> u64;
    /// A string no one else has, of 32 letters and digits.
    fn nonce(&self) -> String;
}
#[cfg(target_arch = "wasm32")]
pub trait Outside {
    fn send(&self, request: Request) -> Waiting<'_, Result<Answer, Trouble>>;
    fn sleep(&self, ms: u64) -> Waiting<'_, ()>;
    /// Milliseconds since 1970.
    fn now_ms(&self) -> u64;
    /// A string no one else has, of 32 letters and digits.
    fn nonce(&self) -> String;
}
