//! What the core asks of the phone.

use crosstune_core::languages::{Linguist, Told};
use crosstune_core::web_access::{Answer, Outside, Request, Trouble, Waiting};
use std::fmt;
use std::sync::Arc;
use std::time::{Instant, SystemTime, UNIX_EPOCH};

#[derive(Clone, Debug, PartialEq, Eq, uniffi::Record)]
pub struct Header {
    pub name: String,
    pub value: String,
}

/// What to ask the web.
#[derive(Clone, Debug, PartialEq, Eq, uniffi::Record)]
pub struct WebRequest {
    pub url: String,
    pub headers: Vec<Header>,
    /// What to send, which makes it a POST, with its kind among the headers. None makes it a GET.
    pub body: Option<String>,
    /// Whether to go where a redirect leads, or answer the redirect itself.
    pub follows: bool,
    /// An answer with more than this is an error.
    pub max_bytes: u64,
}

/// What a server answered, after any redirect.
#[derive(Clone, Debug, PartialEq, Eq, uniffi::Record)]
pub struct WebAnswer {
    pub status: u16,
    /// Where it was found in the end.
    pub url: String,
    pub headers: Vec<Header>,
    pub body: String,
}

/// The web couldn't be reached, or the answer never came whole.
#[derive(Clone, Copy, Debug, PartialEq, Eq, uniffi::Error)]
pub enum WebError {
    Unreachable,
}

impl fmt::Display for WebError {
    fn fmt(&self, to: &mut fmt::Formatter<'_>) -> fmt::Result {
        to.write_str("the web couldn't be reached")
    }
}

impl std::error::Error for WebError {}

impl From<uniffi::UnexpectedUniFFICallbackError> for WebError {
    fn from(_: uniffi::UnexpectedUniFFICallbackError) -> Self {
        Self::Unreachable
    }
}

/// The phone, as its app has it.
#[uniffi::export(foreign)]
#[async_trait::async_trait]
pub trait Phone: Send + Sync {
    async fn send(&self, request: WebRequest) -> Result<WebAnswer, WebError>;
    async fn sleep(&self, ms: u64);
    /// What language a text is in, or none when there's no telling. It never leaves the phone.
    fn language_of(&self, text: String) -> Option<Told>;
}

pub(crate) struct ThisPhone {
    phone: Arc<dyn Phone>,
    /// What the steady clock counts from.
    since: Instant,
}

impl ThisPhone {
    pub(crate) fn new(phone: Arc<dyn Phone>) -> Self {
        Self { phone, since: Instant::now() }
    }
}

fn asked(request: Request) -> WebRequest {
    let mut headers: Vec<Header> = request.headers.into_iter().map(|(name, value)| Header { name, value }).collect();
    let (body, kind) = match (request.json, request.form) {
        (Some(json), _) => (Some(json), "application/json; charset=utf-8"),
        (None, form) => (form, "application/x-www-form-urlencoded"),
    };
    if body.is_some() {
        headers.push(Header { name: "Content-Type".to_string(), value: kind.to_string() });
    }
    WebRequest { url: request.url, headers, body, follows: request.follows, max_bytes: request.max_bytes }
}

impl Outside for ThisPhone {
    fn send(&self, request: Request) -> Waiting<'_, Result<Answer, Trouble>> {
        Box::pin(async move {
            let WebAnswer { status, url, headers, body } = self.phone.send(asked(request)).await.map_err(|_| Trouble::Network)?;
            let headers = headers.into_iter().map(|header| (header.name, header.value)).collect();
            Ok(Answer { status, url, headers, body })
        })
    }

    fn sleep(&self, ms: u64) -> Waiting<'_, ()> {
        self.phone.sleep(ms)
    }

    fn now_ms(&self) -> u64 {
        let since = SystemTime::now().duration_since(UNIX_EPOCH).unwrap_or_default();
        u64::try_from(since.as_millis()).unwrap_or(u64::MAX)
    }

    fn steady_ms(&self) -> u64 {
        u64::try_from(self.since.elapsed().as_millis()).unwrap_or(u64::MAX)
    }

    fn nonce(&self) -> String {
        uuid::Uuid::new_v4().simple().to_string()
    }
}

impl Linguist for ThisPhone {
    fn language_of<'a>(&'a self, text: &'a str) -> Waiting<'a, Option<Told>> {
        Box::pin(std::future::ready(self.phone.language_of(text.to_string())))
    }
}
