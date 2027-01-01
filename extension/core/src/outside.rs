//! What the browser does for the core: the web, the clock, what's kept and which language a text is in.

use crosstune_core::kept::Shelf;
use crosstune_core::languages::{Linguist, Told};
use crosstune_core::web_access::{Answer, Outside, Request, Trouble, Waiting};
use js_sys::{Date, Promise};
use std::sync::Arc;
use wasm_bindgen::prelude::*;
use wasm_bindgen_futures::JsFuture;

#[wasm_bindgen(typescript_custom_section)]
const BROWSER: &str = r#"
/** Something under way, which can be given up. */
export interface Asked<T> {
  done: Promise<T>;
  cancel(): void;
}

/** What a server answered, after any redirect. */
export interface Reply {
  status: number;
  /** Where it came from in the end. */
  url: string;
  /** Each header's name, then its value. */
  headers: string[];
  body: string;
}

/** What the browser tells of a text's language, the likeliest first. */
export interface Detected {
  isReliable: boolean;
  languages: { language: string; percentage: number }[];
}

/** What the browser does for the core. */
export interface Browser {
  /** Fails when no answer comes whole. */
  send(request: Sent): Asked<Reply>;
  sleep(ms: number): Asked<void>;
  /** Letters and digits no one else has, 32 of them. */
  nonce(): string;
  detectLanguage(text: string): Promise<Detected>;
  /** What's kept under a name, if anything. */
  read(name: string): string | undefined;
  write(name: string, text: string): void;
  /** Whether there's surely no network. */
  isOffline(): boolean;
}
"#;

#[wasm_bindgen]
extern "C" {
    /// Milliseconds since the page or the worker began, whatever is done to the computer's clock.
    #[wasm_bindgen(js_namespace = performance, js_name = now)]
    fn steady() -> f64;

    #[wasm_bindgen(typescript_type = "Browser")]
    pub type Browser;
    #[wasm_bindgen(method)]
    fn send(this: &Browser, request: Sent) -> Asked;
    #[wasm_bindgen(method)]
    fn sleep(this: &Browser, ms: f64) -> Asked;
    #[wasm_bindgen(method)]
    fn nonce(this: &Browser) -> String;
    #[wasm_bindgen(method, js_name = detectLanguage)]
    fn detect_language(this: &Browser, text: &str) -> Promise;
    #[wasm_bindgen(method)]
    fn read(this: &Browser, name: &str) -> Option<String>;
    #[wasm_bindgen(method)]
    fn write(this: &Browser, name: &str, text: &str);
    #[wasm_bindgen(method, js_name = isOffline)]
    fn is_offline(this: &Browser) -> bool;

    type Asked;
    #[wasm_bindgen(method, getter)]
    fn done(this: &Asked) -> Promise;
    #[wasm_bindgen(method)]
    fn cancel(this: &Asked);

    type Reply;
    #[wasm_bindgen(method, getter)]
    fn status(this: &Reply) -> u16;
    #[wasm_bindgen(method, getter)]
    fn url(this: &Reply) -> String;
    #[wasm_bindgen(method, getter)]
    fn headers(this: &Reply) -> Vec<String>;
    #[wasm_bindgen(method, getter)]
    fn body(this: &Reply) -> String;

    type Detected;
    #[wasm_bindgen(method, getter, js_name = isReliable)]
    fn is_reliable(this: &Detected) -> bool;
    #[wasm_bindgen(method, getter)]
    fn languages(this: &Detected) -> Vec<Language>;

    type Language;
    #[wasm_bindgen(method, getter)]
    fn language(this: &Language) -> String;
    #[wasm_bindgen(method, getter)]
    fn percentage(this: &Language) -> f32;
}

/// What's asked of a server.
#[wasm_bindgen(getter_with_clone)]
pub struct Sent {
    #[wasm_bindgen(readonly)]
    pub url: String,
    /// Each header's name, then its value.
    #[wasm_bindgen(readonly)]
    pub headers: Vec<String>,
    /// JSON to send, which makes it a POST.
    #[wasm_bindgen(readonly)]
    pub json: Option<String>,
    /// What to send as a web page's form does, which makes it a POST.
    #[wasm_bindgen(readonly)]
    pub form: Option<String>,
    /// An answer with more than this is none.
    #[wasm_bindgen(readonly, js_name = maxBytes)]
    pub max_bytes: u32,
}

impl From<Request> for Sent {
    fn from(request: Request) -> Self {
        // A browser goes where a redirect leads by itself, and says only where it landed.
        let Request { url, headers, json, form, follows: _, max_bytes } = request;
        let headers = headers.into_iter().flat_map(|(name, value)| [name, value]).collect();
        Self { url, headers, json, form, max_bytes: u32::try_from(max_bytes).unwrap_or(u32::MAX) }
    }
}

/// What's under way, given up when it's dropped. Once it's done, there's nothing left to give up.
struct Held(Asked);

impl Drop for Held {
    fn drop(&mut self) {
        self.0.cancel();
    }
}

/// The browser, as the core asks it.
pub struct Asker(Browser);

impl Asker {
    pub fn new(browser: Browser) -> Self {
        Self(browser)
    }
}

impl Outside for Asker {
    fn send(&self, request: Request) -> Waiting<'_, Result<Answer, Trouble>> {
        Box::pin(async move {
            let held = Held(self.0.send(request.into()));
            let reply: Reply = JsFuture::from(held.0.done()).await.map_err(|_| Trouble::Network)?.unchecked_into();
            let mut said = reply.headers().into_iter();
            let headers = std::iter::from_fn(|| said.next().zip(said.next())).collect();
            Ok(Answer { status: reply.status(), url: reply.url(), headers, body: reply.body() })
        })
    }

    fn sleep(&self, ms: u64) -> Waiting<'_, ()> {
        Box::pin(async move {
            let held = Held(self.0.sleep(ms as f64));
            let _ = JsFuture::from(held.0.done()).await;
        })
    }

    fn now_ms(&self) -> u64 {
        Date::now() as u64
    }

    fn steady_ms(&self) -> u64 {
        steady() as u64
    }

    fn nonce(&self) -> String {
        self.0.nonce()
    }

    fn is_browser(&self) -> bool {
        true
    }

    fn is_offline(&self) -> bool {
        self.0.is_offline()
    }
}

impl Linguist for Asker {
    fn language_of<'a>(&'a self, text: &'a str) -> Waiting<'a, Option<Told>> {
        Box::pin(async move {
            let told: Detected = JsFuture::from(self.0.detect_language(text)).await.ok()?.unchecked_into();
            let likeliest = told.languages().into_iter().next().filter(|_| told.is_reliable())?;
            Some(Told { tag: likeliest.language(), confidence: likeliest.percentage() / 100. })
        })
    }
}

/// Where the browser keeps one kind of what was found.
pub struct Drawer {
    browser: Arc<Asker>,
    name: String,
}

impl Drawer {
    pub fn new(browser: Arc<Asker>, name: &str) -> Self {
        Self { browser, name: name.to_string() }
    }
}

impl Shelf for Drawer {
    fn read(&self) -> Option<String> {
        self.browser.0.read(&self.name)
    }

    fn write(&self, text: &str) {
        self.browser.0.write(&self.name, text);
    }
}
