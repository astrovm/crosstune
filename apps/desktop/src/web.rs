//! How this computer asks the web, for the shared core and for the covers.

use crate::picture;
use crosstune_core::web_access::{Answer, Outside, Request, Trouble, Waiting};
use http_client::{AsyncBody, HttpClient};
use std::sync::Arc;
use std::time::{Duration, Instant, SystemTime, UNIX_EPOCH};
use ureq::config::Config;
use ureq::http::{HeaderMap, HeaderValue};
use ureq::tls::{RootCerts, TlsConfig, TlsProvider};
use ureq::{Agent, Body, ResponseExt};

/// An address that hasn't answered by then won't.
const PATIENCE: Duration = Duration::from_secs(20);
const REDIRECTS: u32 = 20;

pub struct Web {
    agent: Agent,
    /// What the steady clock counts from.
    since: Instant,
}

impl Web {
    pub fn new() -> Self {
        Self::with(true)
    }

    /// `https_only` refuses any other address, a redirect's too: what's sent and what comes is nobody else's to read or change.
    fn with(https_only: bool) -> Self {
        // As the system trusts them, a company's or an antivirus's own certificates too.
        let tls = TlsConfig::builder()
            .provider(TlsProvider::Rustls)
            .unversioned_rustls_crypto_provider(Arc::new(rustls::crypto::aws_lc_rs::default_provider()))
            .root_certs(RootCerts::PlatformVerifier)
            .build();
        let config = Config::builder()
            .tls_config(tls)
            .https_only(https_only)
            .http_status_as_error(false)
            .timeout_global(Some(PATIENCE))
            .max_redirects(REDIRECTS)
            .user_agent(concat!("Crosstune/", env!("CARGO_PKG_VERSION"), " (https://github.com/astrovm/crosstune)"))
            .build();
        Self { agent: config.into(), since: Instant::now() }
    }
}

fn ask(agent: &Agent, request: &Request) -> Result<ureq::http::Response<Body>, Trouble> {
    // Not followed, the redirect itself is the answer.
    let redirects = if request.follows { REDIRECTS } else { 0 };
    let sent = match (&request.json, &request.form) {
        (Some(json), _) => Some(("application/json; charset=utf-8", json)),
        (None, Some(form)) => Some(("application/x-www-form-urlencoded", form)),
        (None, None) => None,
    };
    let answer = match sent {
        None => {
            let asked = request.headers.iter().fold(agent.get(&request.url), |asked, (name, value)| asked.header(name, value));
            asked.config().max_redirects(redirects).max_redirects_will_error(false).build().call()
        }
        Some((kind, body)) => {
            let asked = agent.post(&request.url).content_type(kind);
            let asked = request.headers.iter().fold(asked, |asked, (name, value)| asked.header(name, value));
            asked.config().max_redirects(redirects).max_redirects_will_error(false).build().send(body)
        }
    };
    answer.map_err(|_| Trouble::Network)
}

fn answer(agent: &Agent, request: &Request) -> Result<Answer, Trouble> {
    let answer = ask(agent, request)?;
    let status = answer.status().as_u16();
    let url = answer.get_uri().to_string();
    let headers = read(answer.headers());
    let body = answer.into_body().into_with_config().limit(request.max_bytes).lossy_utf8(true).read_to_string();
    Ok(Answer { status, url, headers, body: body.map_err(|_| Trouble::Network)? })
}

fn read(headers: &HeaderMap) -> Vec<(String, String)> {
    let said = |(name, value): (_, &HeaderValue)| (ToString::to_string(&name), String::from_utf8_lossy(value.as_bytes()).into_owned());
    headers.iter().map(said).collect()
}

impl Outside for Web {
    fn send(&self, request: Request) -> Waiting<'_, Result<Answer, Trouble>> {
        let agent = self.agent.clone();
        Box::pin(smol::unblock(move || answer(&agent, &request)))
    }

    fn sleep(&self, ms: u64) -> Waiting<'_, ()> {
        Box::pin(async move {
            smol::Timer::after(Duration::from_millis(ms)).await;
        })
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

/// Loads the covers shown.
impl HttpClient for Web {
    fn user_agent(&self) -> Option<&HeaderValue> {
        None
    }

    fn proxy(&self) -> Option<&http_client::Url> {
        None
    }

    fn send(
        &self,
        request: ureq::http::Request<AsyncBody>,
    ) -> futures_util::future::BoxFuture<'static, anyhow::Result<ureq::http::Response<AsyncBody>>> {
        let (agent, request) = (self.agent.clone(), Request::get(request.uri().to_string()));
        Box::pin(smol::unblock(move || {
            let asked = ask(&agent, &request).map_err(|_| anyhow::anyhow!("couldn't connect"))?;
            let (head, body) = asked.into_parts();
            let bytes = body.into_with_config().limit(request.max_bytes).read_to_vec()?;
            Ok(ureq::http::Response::from_parts(head, AsyncBody::from(picture::drawn(&bytes)?)))
        }))
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use image::ImageFormat;
    use std::io::{Read, Write};
    use std::net::TcpListener;

    /// A server that answers each address with what's given for it, and says what it was asked.
    fn server(answers: Vec<(&'static str, &'static [u8])>) -> std::io::Result<(String, std::thread::JoinHandle<Vec<String>>)> {
        let listener = TcpListener::bind("127.0.0.1:0")?;
        let at = format!("http://{}", listener.local_addr()?);
        let asked = std::thread::spawn(move || {
            let mut asked = Vec::new();
            for (path, answer) in answers {
                let Ok((mut socket, _)) = listener.accept() else { break };
                let mut read = vec![0; 4096];
                let mut heard = String::new();
                while !heard.contains("\r\n\r\n") || heard.starts_with("POST") && !(heard.ends_with('}') || heard.ends_with("%7D")) {
                    match socket.read(&mut read) {
                        Ok(count) if count > 0 => heard.push_str(&String::from_utf8_lossy(&read[..count])),
                        _ => break,
                    }
                }
                assert!(heard.contains(path), "{heard}");
                let _ = socket.write_all(answer);
                asked.push(heard);
            }
            asked
        });
        Ok((at, asked))
    }

    fn sent(web: &Web, request: Request) -> Result<Answer, Trouble> {
        smol::block_on(Outside::send(web, request))
    }

    #[test]
    fn an_answer_is_read_where_it_leads() -> std::io::Result<()> {
        let moved: &[u8] = b"HTTP/1.1 302 Found\r\nLocation: /there\r\nContent-Length: 4\r\nConnection: close\r\n\r\nhere";
        let (at, asked) = server(vec![
            ("GET /here", moved),
            ("GET /there", b"HTTP/1.1 404 Not Found\r\nX-Said: yes\r\nContent-Type: text/html; charset=iso-8859-1\r\nContent-Length: 4\r\nConnection: close\r\n\r\ncaf\xe9"),
            ("GET /here", moved),
        ])?;
        let web = Web::with(false);
        let answer = sent(&web, Request::get(format!("{at}/here")).with("X-Asked", "why"));
        let answer = answer.map(|answer| (answer.status, answer.url.clone(), answer.header("x-said").map(str::to_string), answer.body));
        assert_eq!(answer, Ok((404, format!("{at}/there"), Some("yes".to_string()), "café".to_string())));
        let answer = sent(&web, Request { follows: false, ..Request::get(format!("{at}/here")) });
        assert_eq!(answer.map(|answer| (answer.status, answer.body)), Ok((302, "here".to_string())));
        let asked = asked.join().unwrap_or_default();
        assert!(asked.len() == 3 && asked[0].to_lowercase().contains("x-asked: why") && asked[0].contains("Crosstune/"));
        Ok(())
    }

    #[test]
    fn what_is_sent_is_posted_and_too_much_is_no_answer() -> std::io::Result<()> {
        let said: &[u8] = b"HTTP/1.1 200 OK\r\nContent-Length: 9\r\nConnection: close\r\n\r\n123456789";
        let (at, asked) = server(vec![("POST /ask", said), ("POST /form", said), ("GET /much", said)])?;
        let web = Web::with(false);
        let answer = sent(&web, Request::post(format!("{at}/ask"), r#"{"a":1}"#.to_string()));
        assert_eq!(answer.map(|answer| answer.body), Ok("123456789".to_string()));
        let form = [("q", "a b".to_string()), ("q", "{}".to_string())];
        assert!(sent(&web, Request::form(format!("{at}/form"), form)).is_ok());
        let much = Request { max_bytes: 8, ..Request::get(format!("{at}/much")) };
        assert_eq!(sent(&web, much), Err(Trouble::Network));
        let asked = asked.join().unwrap_or_default();
        assert!(asked[0].contains(r#"{"a":1}"#) && asked[0].to_lowercase().contains("content-type: application/json"));
        let form = asked[1].to_lowercase();
        assert!(form.contains("content-type: application/x-www-form-urlencoded") && form.ends_with("q=a+b&q=%7b%7d"), "{form}");
        // Nobody is there any more.
        assert_eq!(sent(&web, Request::get(format!("{at}/gone"))), Err(Trouble::Network));
        Ok(())
    }

    #[test]
    fn a_cover_comes_as_its_drawn() -> anyhow::Result<()> {
        let cover = [b"HTTP/1.1 200 OK\r\nConnection: close\r\n\r\n", &picture::tests::of(600, 600, ImageFormat::Jpeg)?[..]].concat();
        let page = b"HTTP/1.1 200 OK\r\nContent-Length: 4\r\nConnection: close\r\n\r\nPage";
        let (at, _asked) = server(vec![("GET /cover", cover.leak()), ("GET /page", page)])?;
        let web = Web::with(false);
        let mut answer = smol::block_on(web.get(&format!("{at}/cover"), AsyncBody::empty(), true))?;
        let mut bytes = Vec::new();
        smol::block_on(smol::io::AsyncReadExt::read_to_end(answer.body_mut(), &mut bytes))?;
        let drawn = image::load_from_memory_with_format(&bytes, ImageFormat::Png)?;
        assert_eq!((drawn.width(), drawn.height()), (512, 512));
        assert!(smol::block_on(web.get(&format!("{at}/page"), AsyncBody::empty(), true)).is_err());
        assert!(smol::block_on(web.get("http://127.0.0.1:1/", AsyncBody::empty(), true)).is_err());
        // Both are the web's own to say.
        assert!(HttpClient::user_agent(&web).is_none() && web.proxy().is_none());
        Ok(())
    }

    #[test]
    fn only_a_safe_address_is_asked() -> std::io::Result<()> {
        let listener = TcpListener::bind("127.0.0.1:0")?;
        listener.set_nonblocking(true)?;
        let web = Web::new();
        let at = format!("http://{}/", listener.local_addr()?);
        assert_eq!(sent(&web, Request::get(at.clone())), Err(Trouble::Network));
        assert!(smol::block_on(web.get(&at, AsyncBody::empty(), true)).is_err());
        assert!(listener.accept().is_err());
        Ok(())
    }

    #[test]
    fn no_two_nonces_are_alike() {
        let web = Web::with(false);
        let (one, other) = (web.nonce(), web.nonce());
        assert!(one != other && one.len() == 32 && one.chars().all(|letter| letter.is_ascii_alphanumeric()));
    }

    #[test]
    fn time_goes_on() {
        let web = Web::with(false);
        assert!(web.now_ms() > 1_700_000_000_000);
        let before = web.steady_ms();
        smol::block_on(web.sleep(20));
        // Counted from when this was made, whatever the computer's clock says.
        assert!((before + 20..5_000).contains(&web.steady_ms()));
    }
}
