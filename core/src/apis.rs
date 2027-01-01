//! The APIs behind TIDAL's, SoundCloud's, Audiomack's and Presto Music's own sites, which need no account: what each website
//! itself asks with, for songs, albums, artists and playlists' songs. None is a public API, so any of them may stop answering;
//! everything that uses them falls back to what it did before.

use crate::Song;
use crate::json::{self, Json};
use crate::pages::{SpotifyTrack, spotify_embed_track, spotify_embed_url, spotify_track, spotify_track_list};
use crate::pattern::{Pattern, pattern};
use crate::presto;
use crate::services::ItemType;
use crate::song::list_of;
use crate::text::{filled, is_blank, trim};
use crate::web::asking;
use crate::web_access::{Answer, Outside, Request, Trouble};
use base64::Engine;
use base64::prelude::BASE64_STANDARD;
use hmac::{Hmac, KeyInit, Mac};
use percent_encoding::{AsciiSet, NON_ALPHANUMERIC, utf8_percent_encode};
use serde_json::{Value, json};
use sha1::Sha1;
use std::collections::HashMap;
use std::sync::{Arc, LazyLock, Mutex, PoisonError};

const TIDAL_API: &str = "https://api.tidal.com/v1";
/// The token TIDAL's own web player asks its API with.
const TIDAL_TOKEN: &str = "CzET4vdadNUFQ5JU";
const LISTENBRAINZ_SPOTIFY_IDS: &str = "https://labs.api.listenbrainz.org/spotify-id-from-metadata/json";
const SOUNDCLOUD_URL: &str = "https://soundcloud.com/";
const SOUNDCLOUD_API: &str = "https://api-v2.soundcloud.com";
const AUDIOMACK_API: &str = "https://api.audiomack.com/v1";
/// The key and secret Audiomack's own website signs its requests with.
const AUDIOMACK_KEY: &str = "audiomack-web";
const AUDIOMACK_SECRET: &str = "bd8a07e9f23fbe9d808646b730f89b8e";
const BROWSER: &str = "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0 Safari/537.36";
/// As many of a list's songs as are worth listing; a queue plays 50 at a time.
pub(crate) const MAX_TRACKS: usize = 500;
const PAGE: usize = 100;
const SOUNDCLOUD_BATCH: usize = 50;

/// As many of the scripts on SoundCloud's page as are asked for its key: it has about ten.
const MOST_SCRIPTS: usize = 30;

static SOUNDCLOUD_SCRIPT: LazyLock<Pattern> =
    LazyLock::new(|| pattern(r#"<script crossorigin src="(https://a-v2\.sndcdn\.com/assets/[^"]+\.js)""#));
static SOUNDCLOUD_ID: LazyLock<Pattern> = LazyLock::new(|| pattern(r#"client_id:"([A-Za-z0-9]{32})""#));
/// What OAuth 1.0 leaves as it is.
const OAUTH: &AsciiSet = &NON_ALPHANUMERIC.remove(b'-').remove(b'.').remove(b'_').remove(b'~');

pub(crate) struct Apis {
    outside: Arc<dyn Outside>,
    /// The user's country, two letters.
    country: String,
    /// The key SoundCloud's website asks its API with.
    soundcloud_id: Mutex<Option<String>>,
}

impl Apis {
    pub(crate) fn new(outside: Arc<dyn Outside>, country: &str) -> Self {
        let country = if country.chars().count() == 2 { country } else { "US" };
        Self { outside, country: country.to_string(), soundcloud_id: Mutex::default() }
    }

    pub(crate) async fn page(&self, request: Request) -> Result<Answer, Trouble> {
        let answer = self.outside.send(request).await?;
        if answer.is_success() { Ok(answer) } else { Err(Trouble::Refused(answer.status)) }
    }

    async fn read(&self, request: Request) -> Result<Value, Trouble> {
        json::read(&self.page(request).await?.body).ok_or(Trouble::Unreadable)
    }

    /// An answer as the object it should be; anything else, such as an error page, is none.
    pub(crate) async fn object(&self, request: Request) -> Result<Value, Trouble> {
        self.read(request).await.and_then(only_object)
    }

    async fn tidal(&self, path: &str, asked: &[(&str, &str)]) -> Result<Value, Trouble> {
        let url = asking(&format!("{TIDAL_API}/{path}"), &[asked, &[("countryCode", &self.country)]].concat());
        self.object(Request::get(url).with("x-tidal-token", TIDAL_TOKEN)).await
    }

    /// TIDAL's copies of a recording by its code, one on each release it's on, the first 100 of them: TIDAL gives 10 unless
    /// asked. Its search answers only a signed-in user; its lookups by code answer anyone.
    pub(crate) async fn tidal_tracks_by_isrc(&self, isrc: &str) -> Result<Vec<Value>, Trouble> {
        Ok(self.tidal("tracks", &[("isrc", isrc), ("limit", "100")]).await?.objects("items").cloned().collect())
    }

    /// TIDAL's albums with a barcode.
    pub(crate) async fn tidal_albums_by_upc(&self, upc: &str) -> Result<Vec<Value>, Trouble> {
        Ok(self.tidal("albums", &[("upc", upc)]).await?.objects("items").cloned().collect())
    }

    /// An album's or a playlist's songs, a page at a time.
    pub(crate) async fn tidal_tracks(&self, item: ItemType, id: &str) -> Result<Vec<Song>, Trouble> {
        let kind = if item == ItemType::Album { "albums" } else { "playlists" };
        let mut tracks = Vec::new();
        // Each page starts after the last one's songs, those with no name too, so none is asked for twice.
        for offset in (0..MAX_TRACKS).step_by(PAGE) {
            let page = self.tidal(&format!("{kind}/{id}/tracks"), &[("limit", &PAGE.to_string()), ("offset", &offset.to_string())]).await?;
            // No more than were asked for, whatever it sends.
            let items: Vec<&Value> = page.objects("items").take(PAGE).collect();
            let listed = items.len();
            tracks.extend(items.into_iter().filter_map(tidal_track));
            let total = page.positive("totalNumberOfItems").and_then(|total| usize::try_from(total).ok()).unwrap_or(0);
            if listed < PAGE || offset + listed >= total {
                break;
            }
        }
        Ok(tracks)
    }

    fn kept_soundcloud_id(&self) -> Option<String> {
        self.soundcloud_id.lock().unwrap_or_else(PoisonError::into_inner).clone()
    }

    /// The key SoundCloud's website asks its API with, read from the website's own code.
    async fn read_soundcloud_id(&self) -> Result<String, Trouble> {
        let page = self.outside.send(Request::get(SOUNDCLOUD_URL).with("User-Agent", BROWSER)).await?.body;
        // The key sits in one of the last scripts the page loads.
        for (_, script) in SOUNDCLOUD_SCRIPT.all_with_group(&page).into_iter().rev().take(MOST_SCRIPTS) {
            let code = self.outside.send(Request::get(script)).await?.body;
            if let Some((_, id)) = SOUNDCLOUD_ID.all_with_group(&code).first() {
                *self.soundcloud_id.lock().unwrap_or_else(PoisonError::into_inner) = Some((*id).to_string());
                return Ok((*id).to_string());
            }
        }
        Err(Trouble::Unreadable)
    }

    async fn soundcloud(&self, path: &str, asked: &[(&str, &str)]) -> Result<Value, Trouble> {
        let ask = async |id: &str| {
            self.read(Request::get(asking(&format!("{SOUNDCLOUD_API}/{path}"), &[asked, &[("client_id", id)]].concat()))).await
        };
        let id = match self.kept_soundcloud_id() {
            Some(id) => id,
            None => self.read_soundcloud_id().await?,
        };
        match ask(&id).await {
            // An old key is turned away; the website's code has the new one.
            Err(Trouble::Refused(401 | 403)) => ask(&self.read_soundcloud_id().await?).await,
            answered => answered,
        }
    }

    /// What SoundCloud finds for `query` among its "tracks", "albums" or "users".
    pub(crate) async fn soundcloud_search(&self, kind: &str, query: &str) -> Result<Vec<Value>, Trouble> {
        listed(&self.soundcloud(&format!("search/{kind}"), &[("q", query), ("limit", "10")]).await?, "collection")
    }

    /// What a SoundCloud link is, a track, a set or an account.
    pub(crate) async fn soundcloud_item(&self, url: &str) -> Result<Value, Trouble> {
        self.soundcloud("resolve", &[("url", url)]).await
    }

    /// A set's songs. Its own answer has the first few in full and only the others' numbers, which are asked for in batches;
    /// they come back in any order, so they're put back in the set's.
    pub(crate) async fn soundcloud_tracks(&self, url: &str) -> Result<Vec<Song>, Trouble> {
        let set = self.soundcloud_item(url).await?;
        let listed: Vec<&Value> = set.objects("tracks").take(MAX_TRACKS).collect();
        let id = |track: &Value| track.whole("id").unwrap_or(0);
        let mut known: HashMap<i64, Value> =
            listed.iter().filter(|track| track.get("title").is_some()).map(|track| (id(track), (*track).clone())).collect();
        let missing: Vec<String> =
            listed.iter().map(|track| id(track)).filter(|id| !known.contains_key(id)).map(|id| id.to_string()).collect();
        for ids in missing.chunks(SOUNDCLOUD_BATCH) {
            let found = self.soundcloud("tracks", &[("ids", &ids.join(","))]).await?;
            known.extend(found.as_array().into_iter().flatten().filter(|track| track.is_object()).map(|track| (id(track), track.clone())));
        }
        Ok(list_of(listed.iter().filter_map(|track| known.get(&id(track)).and_then(soundcloud_track))))
    }

    /// The Spotify songs ListenBrainz knows by title and artist, the likeliest first: Spotify's own search needs an account.
    pub(crate) async fn spotify_ids(&self, title: &str, artist: &str) -> Result<Vec<String>, Trouble> {
        let asked = json!([{"artist_name": artist, "release_name": "", "track_name": title}]).to_string();
        let answer = self.read(Request::post(LISTENBRAINZ_SPOTIFY_IDS, asked)).await?;
        let ids = answer[0]["spotify_track_ids"].as_array().ok_or(Trouble::Unreadable)?;
        Ok(ids.iter().filter_map(Value::as_str).filter(|id| !id.chars().all(is_blank)).map(str::to_string).collect())
    }

    /// A missing page is final. A rate limit or an unreadable answer must not hide a song for half an hour.
    async fn spotify_page<T>(&self, url: String, read: impl FnOnce(&str) -> Option<T>) -> Result<Option<T>, Trouble> {
        let answer = self.outside.send(Request::get(url)).await?;
        match answer.status {
            404 | 410 => Ok(None),
            200 => read(&answer.body).map(Some).ok_or(Trouble::Unreadable),
            status => Err(Trouble::Refused(status)),
        }
    }

    /// A Spotify song's name, artist, length and kind, from its public page.
    pub(crate) async fn spotify_song(&self, id: &str) -> Result<Option<SpotifyTrack>, Trouble> {
        let url = format!("https://open.spotify.com/track/{id}");
        if !self.outside.is_browser() {
            return self.spotify_page(url.clone(), |page| spotify_track(page, id, &url)).await;
        }
        let found = self.spotify_page(spotify_embed_url(ItemType::Track, id), |page| spotify_embed_track(page, ItemType::Track)).await?;
        Ok(found.map(|SpotifyTrack { song, video }| SpotifyTrack { song: Song { url: Some(url), ..song }, video }))
    }

    /// An artist's most played songs on Spotify, or an album's, from the embed page anyone can read.
    pub(crate) async fn spotify_songs(&self, item: ItemType, id: &str) -> Result<Vec<Song>, Trouble> {
        let page = self.spotify_page(spotify_embed_url(item, id), spotify_track_list).await?;
        Ok(page.unwrap_or_default())
    }

    /// Audiomack's API wants each request signed, OAuth 1.0 style, with the key its website signs with; no account, so no token.
    async fn audiomack(&self, path: &str, asked: &[(&str, &str)]) -> Result<Value, Trouble> {
        let url = format!("{AUDIOMACK_API}/{path}");
        let signed = signed("GET", &url, asked, &self.outside.nonce(), self.outside.now_ms() / 1000);
        let values: Vec<(&str, &str)> = signed.iter().map(|(name, value)| (name.as_str(), value.as_str())).collect();
        self.object(Request::get(asking(&url, &values))).await
    }

    /// What Audiomack finds for `query` among its "songs", "albums" or "artists".
    pub(crate) async fn audiomack_search(&self, kind: &str, query: &str) -> Result<Vec<Value>, Trouble> {
        listed(&self.audiomack("search", &[("q", query), ("show", kind), ("limit", "10")]).await?, "results")
    }

    /// An album's or a playlist's songs; `id` is "artist/name", as its link has it.
    pub(crate) async fn audiomack_tracks(&self, item: ItemType, id: &str) -> Result<Vec<Song>, Trouble> {
        let path = if item == ItemType::Album { format!("music/album/{id}") } else { format!("playlist/{id}") };
        let list = self.audiomack(&path, &[]).await?;
        let list = &list["results"];
        // An album's songs share its cover and uploader.
        let (cover, uploader) = (unless_null(list, "image"), filled(list["uploader"].text("url_slug")).unwrap_or_default());
        let tracks = list.objects("tracks").take(MAX_TRACKS);
        Ok(list_of(tracks.filter_map(|track| audiomack_track(track, &uploader, cover.as_deref()))))
    }

    /// Presto's album results, or none when the page doesn't show every one.
    pub(crate) async fn presto_albums(&self, query: &str) -> Result<Option<Vec<Value>>, Trouble> {
        let asked = [("search", query), ("limit", "50"), ("offset", "0"), ("sort", "recommended"), ("type", "album")];
        let answer = self.object(Request::get(asking(&format!("{}/explore/search", presto::API), &asked))).await?;
        if answer["status"] != "ok" {
            return Err(Trouble::Network);
        }
        let found =
            answer["payload"]["results"].as_array().filter(|found| found.iter().all(Value::is_object)).ok_or(Trouble::Unreadable)?;
        let is_whole = answer["payload"].text("totalCount").parse() == Ok(found.len());
        Ok(is_whole.then(|| found.clone()))
    }

    /// The songs of the Presto Music album with this code, by its leader where they play, with its cover.
    pub(crate) async fn presto_tracks(&self, code: &str, album: &Song) -> Result<Vec<Song>, Trouble> {
        let answer = self.object(Request::get(format!("{}/tracks/{code}", presto::API))).await?;
        Ok(presto::tracks(&answer, album))
    }
}

fn only_object(answer: Value) -> Result<Value, Trouble> {
    if answer.is_object() { Ok(answer) } else { Err(Trouble::Unreadable) }
}

/// The items of a search's own list. An answer without one, as an error can be, doesn't say that nothing was found.
fn listed(answer: &Value, key: &str) -> Result<Vec<Value>, Trouble> {
    let list = answer[key].as_array().ok_or(Trouble::Unreadable)?;
    Ok(list.iter().filter(|item| item.is_object()).cloned().collect())
}

/// What's asked, with OAuth's fields and their signature, as Audiomack checks them.
fn signed(method: &str, url: &str, asked: &[(&str, &str)], nonce: &str, now: u64) -> Vec<(String, String)> {
    let now = now.to_string();
    let fields = [
        ("oauth_consumer_key", AUDIOMACK_KEY),
        ("oauth_nonce", nonce),
        ("oauth_signature_method", "HMAC-SHA1"),
        ("oauth_timestamp", &now),
        ("oauth_version", "1.0"),
    ];
    let encode = |text: &str| utf8_percent_encode(text, OAUTH).to_string();
    let mut all: Vec<(String, String)> =
        asked.iter().chain(&fields).map(|(name, value)| ((*name).to_string(), (*value).to_string())).collect();
    let mut sorted: Vec<String> = all.iter().map(|(name, value)| format!("{}={}", encode(name), encode(value))).collect();
    sorted.sort();
    let base = [method.to_string(), encode(url), encode(&sorted.join("&"))].join("&");
    // Any key works for HMAC, whatever its length, so there's always a signature.
    all.extend(Hmac::<Sha1>::new_from_slice(format!("{}&", encode(AUDIOMACK_SECRET)).as_bytes()).map(|mut mac| {
        mac.update(base.as_bytes());
        ("oauth_signature".to_string(), BASE64_STANDARD.encode(mac.finalize().into_bytes()))
    }));
    all
}

/// A version or a cover at `key`, which some answers leave out by the word "null".
fn unless_null(answer: &Value, key: &str) -> Option<String> {
    filled(answer.text(key)).filter(|said| said != "null")
}

/// A TIDAL song, with its version, such as "Remix", as TIDAL shows it, its album and that one's cover.
pub(crate) fn tidal_track(answer: &Value) -> Option<Song> {
    let title = filled(answer.text("title"))?;
    let title = unless_null(answer, "version").map_or_else(|| title.clone(), |version| format!("{title} ({version})"));
    let artists: Vec<String> = answer.objects("artists").filter_map(|artist| filled(artist.text("name"))).collect();
    let artist = if artists.is_empty() { filled(answer["artist"].text("name")).unwrap_or_default() } else { artists.join(", ") };
    let album = &answer["album"];
    Some(Song {
        artwork: unless_null(album, "cover").as_deref().map(tidal_cover),
        url: Some(format!("https://tidal.com/browse/track/{}", answer.whole("id").unwrap_or(0))),
        length_ms: answer.seconds("duration"),
        album: filled(album.text("title")),
        explicit: answer["explicit"].as_bool(),
        isrc: unless_null(answer, "isrc").map(|code| trim(&code).to_string()),
        ..Song::new(&title, &artist)
    })
}

/// TIDAL names a cover by an id, whose dashes are folders on its image server.
pub(crate) fn tidal_cover(id: &str) -> String {
    format!("https://resources.tidal.com/images/{}/320x320.jpg", id.replace('-', "/"))
}

/// A SoundCloud upload, by the artist it credits, or else by whoever uploaded it.
pub(crate) fn soundcloud_track(answer: &Value) -> Option<Song> {
    let title = filled(answer.text("title"))?;
    let artist =
        filled(answer["publisher_metadata"].text("artist")).or_else(|| filled(answer["user"].text("username"))).unwrap_or_default();
    // SoundCloud's covers come small; the same picture is there bigger.
    let artwork = unless_null(answer, "artwork_url").map(|cover| cover.replace("-large.", "-t500x500."));
    Some(Song { artwork, url: filled(answer.text("permalink_url")), ..Song::new(&title, &artist) })
}

pub(crate) fn audiomack_track(answer: &Value, uploader: &str, cover: Option<&str>) -> Option<Song> {
    let title = filled(answer.text("title"))?;
    let own = &answer["uploader"];
    let owner = if own.is_object() {
        filled(own.text("url_slug")).unwrap_or_default()
    } else {
        filled(answer.text("uploader_url_slug")).unwrap_or_else(|| uploader.to_string())
    };
    let slug = filled(answer.text("url_slug")).unwrap_or_default();
    let url = (!owner.is_empty() && !slug.is_empty()).then(|| format!("https://audiomack.com/{owner}/song/{slug}"));
    let artwork = unless_null(answer, "image").or_else(|| cover.map(str::to_string));
    Some(Song { artwork, url, ..Song::new(&title, &filled(answer.text("artist")).unwrap_or_default()) })
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::replay::{Replay, answer};
    use std::sync::atomic::AtomicUsize;
    use std::sync::atomic::Ordering::Relaxed;

    #[test]
    fn an_uploader_and_a_cover_audiomack_leaves_out_are_not_its_songs() -> Result<(), Trouble> {
        let list = r#"{"results":{"image":"null","uploader":{"url_slug":null},"tracks":[{"title":"One","artist":"X","url_slug":"one"}]}}"#;
        let web = Replay::answering(0, |_| answer(200, list, &[]));
        let songs = web.run(Apis::new(web.clone(), "US").audiomack_tracks(ItemType::Playlist, "dj/mix"))?;
        assert_eq!(songs, [Song::new("One", "X")]);
        Ok(())
    }

    #[test]
    fn what_a_list_says_once_for_all_its_songs_cant_fill_the_memory() -> Result<(), Trouble> {
        let long = "x".repeat(1024 * 1024);
        let songs = vec![json!({"id": 1, "title": "Song"}); 100];
        let list = json!({"results": {"image": long, "tracks": songs}}).to_string();
        let web = Replay::answering(0, move |_| answer(200, &list, &[]));
        let read = web.run(Apis::new(web.clone(), "US").audiomack_tracks(ItemType::Playlist, "dj/mix"))?;
        assert_eq!(read.len(), 31);
        // A set can list one song many times, and has it in full once.
        let songs = [songs, vec![json!({"id": 1, "title": long})]].concat();
        let set = json!({"tracks": songs}).to_string();
        let code =
            r#"<script crossorigin src="https://a-v2.sndcdn.com/assets/1.js"></script>,client_id:"0123456789abcdef0123456789abcdef""#;
        let web = Replay::answering(0, move |request| answer(200, if request.url.contains("resolve?") { &set } else { code }, &[]));
        let read = web.run(Apis::new(web.clone(), "US").soundcloud_tracks("https://soundcloud.com/band/sets/set"))?;
        assert_eq!(read.len(), 32);
        Ok(())
    }

    #[test]
    fn a_page_of_scripts_without_the_key_ends_the_search_for_it() {
        let page = r#"<script crossorigin src="https://a-v2.sndcdn.com/assets/1.js"></script>"#.repeat(100);
        let web = Replay::answering(0, move |_| answer(200, &page, &[]));
        assert_eq!(
            web.run(Apis::new(web.clone(), "US").soundcloud_tracks("https://soundcloud.com/band/sets/set")),
            Err(Trouble::Unreadable)
        );
        assert_eq!(web.asked().len(), 1 + MOST_SCRIPTS);
    }

    #[test]
    fn soundclouds_key_is_read_once_and_again_when_its_turned_away() {
        let page = r#"<script crossorigin src="https://a-v2.sndcdn.com/assets/1.js"></script>"#;
        let code = |key: &str| format!(r#"x={{client_id:"{}"}}"#, key.repeat(32));
        // The key each reading of the website has, what the API says to each request, and how many of each are made.
        for (keys, said, pages, requests, is_found) in [
            ("ab", &[200, 200][..], 1, 2, true),
            // Turned away the first time it's asked, as when the website's page is an old copy.
            ("ab", &[401, 200, 200], 2, 3, true),
            ("ab", &[403, 200, 200], 2, 3, true),
            // Or later on.
            ("ab", &[200, 401, 200], 2, 3, true),
            // A second key is the last one tried, and other refusals aren't the key's fault.
            ("abc", &[401, 403], 2, 2, false),
            ("ab", &[500], 1, 1, false),
        ] {
            let (keys, asked) = (keys.to_string(), said.to_vec());
            let (read, answered) = (AtomicUsize::new(0), AtomicUsize::new(0));
            let web = Replay::answering(0, move |request| match &request.url {
                url if url.ends_with(".js") => answer(200, &code(&keys[read.fetch_add(1, Relaxed)..][..1]), &[]),
                url if url.starts_with(SOUNDCLOUD_API) => {
                    let status = asked.get(answered.fetch_add(1, Relaxed)).copied().unwrap_or(418);
                    answer(status, r#"{"collection":[{"title":"Song"}]}"#, &[])
                }
                _ => answer(200, page, &[]),
            });
            let apis = Apis::new(web.clone(), "US");
            let found = web.run(async {
                apis.soundcloud_search("tracks", "Song").await?;
                apis.soundcloud_search("users", "Band").await
            });
            let asked = web.asked();
            let count = |start: &str| asked.iter().filter(|(_, request)| request.url.starts_with(start)).count();
            if is_found {
                assert_eq!(found.map(|found| found.len()), Ok(1), "{said:?}");
                let last = asked.last().map(|(_, request)| request.url.as_str()).unwrap_or_default();
                let key = if pages == 1 { "a" } else { "b" };
                assert!(last.contains(&format!("client_id={}", key.repeat(32))), "{said:?}: {last}");
            } else {
                assert!(found.is_err(), "{said:?}");
            }
            assert_eq!((count("https://a-v2.sndcdn.com"), count(SOUNDCLOUD_API)), (pages, requests), "{said:?}");
        }
    }

    /// The recorded links can't show it: what a request is sent with besides its address is no part of it there.
    #[test]
    fn tidal_is_asked_with_its_webs_key() -> Result<(), Trouble> {
        let web = Replay::answering(0, |_| answer(200, r#"{"items":[{"id":1}]}"#, &[]));
        let apis = Apis::new(web.clone(), "AR");
        assert_eq!(web.run(apis.tidal_tracks_by_isrc("GBARL9300135"))?.len(), 1);
        assert_eq!(web.run(apis.tidal_albums_by_upc("724384960650"))?.len(), 1);
        let asked: Vec<_> = web.asked().into_iter().map(|(_, request)| (request.url, request.headers)).collect();
        let key = vec![("x-tidal-token".to_string(), TIDAL_TOKEN.to_string())];
        assert_eq!(
            asked,
            [
                (format!("{TIDAL_API}/tracks?isrc=GBARL9300135&limit=100&countryCode=AR"), key.clone()),
                (format!("{TIDAL_API}/albums?upc=724384960650&countryCode=AR"), key),
            ]
        );
        Ok(())
    }

    /// The same signature any OAuth 1.0 library gives for these fields.
    #[test]
    fn audiomack_is_asked_as_its_website_asks_it() {
        let asked = [("q", "lose yourself"), ("show", "songs"), ("limit", "10")];
        let signed = signed("GET", "https://api.audiomack.com/v1/search", &asked, "abc", 1_700_000_000);
        let said = |name: &str| signed.iter().find(|(asked, _)| asked == name).map(|(_, value)| value.as_str());
        assert_eq!(said("oauth_signature"), Some("dfreO/7OGDNPsk6qznX8JJ1+4P0="));
        assert_eq!((said("oauth_consumer_key"), said("oauth_nonce"), said("q")), (Some(AUDIOMACK_KEY), Some("abc"), Some("lose yourself")));
    }

    /// The recorded links can't show it: which seconds a request is signed with is no part of its address there.
    #[test]
    fn audiomack_is_asked_with_the_time_in_seconds() -> Result<(), Trouble> {
        let web = Replay::answering(1_700_000_000_999, |_| answer(200, "{}", &[]));
        web.run(Apis::new(web.clone(), "US").audiomack("music/song/band/song", &[]))?;
        assert!(web.asked().iter().all(|(_, request)| request.url.contains("oauth_timestamp=1700000000&")));
        Ok(())
    }
}
