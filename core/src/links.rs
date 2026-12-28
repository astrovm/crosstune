//! Links, URIs and IDs from every service Crosstune reads, wherever in a text they are.

use crate::Song;
use crate::pattern::{Pattern, caseless, pattern};
use crate::services::{ItemType, Service};
use crate::text::{is_blank, is_digit, is_letter, is_line_break, trim};
use crate::web::{address, asking, every_segment, host, is_on, path, query, segments};
use std::sync::LazyLock;
use url::Url;

/// A site that shows a service's pages its own way.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum Frontend {
    Invidious,
    Piped,
}

/// A link to one item on one service.
#[derive(Clone, Debug, PartialEq, Eq)]
pub struct Link {
    pub service: Service,
    pub item: ItemType,
    pub id: String,
    /// The service's own address for it, with nothing it doesn't need.
    pub url: String,
    /// Apple Music's storefront.
    pub region: Option<String>,
    /// The address on a frontend such as Invidious or Piped, to open as is when the video isn't music.
    pub frontend_url: Option<String>,
    /// Which one, when it's one of its popular sites.
    pub frontend: Option<Frontend>,
}

impl Link {
    pub(crate) fn new(service: Service, item: ItemType, id: &str, url: String) -> Self {
        Self { service, item, id: id.to_string(), url, region: None, frontend_url: None, frontend: None }
    }

    /// This YouTube or YouTube Music video's or playlist's own page on `service`, if that's one of the two. The two apps play
    /// the same videos, so one opens as itself in the other: a search for the title finds another recording, or none.
    #[must_use]
    pub fn on_youtube(&self, service: Service) -> Option<String> {
        let path = match self.item {
            ItemType::Track => "watch?v=",
            ItemType::Playlist => "playlist?list=",
            _ => return None,
        };
        Some(format!("{}/{path}{}", youtube_base(self.service).and_then(|_| youtube_base(service))?, self.id))
    }
}

/// What a pasted or shared text points at.
#[derive(Clone, Debug, PartialEq, Eq)]
pub enum Input {
    Link(Link),
    /// An address that leads to another, to follow.
    ShortLink(String),
    /// An older Shazam link, whose song is looked up by Shazam's own key.
    ShazamTrack(String),
    /// A song known by name rather than by a service's link: shared by Pixel Now Playing, or Google's own song result. The
    /// address is a Google search for it.
    Song {
        url: String,
        song: Box<Song>,
    },
}

const NOW_PLAYING_SEARCH: &str = "https://www.google.com/search?q=";
const GOOGLE_SEARCH: &str = "https://www.google.com/search";
/// What ends a sentence around a link rather than the link.
const URL_END: [char; 11] = ['.', ',', ';', ':', '!', '?', ')', ']', '}', '。', '、'];
/// What share text wraps a link in, an apostrophe aside.
const QUOTES: [char; 16] = ['"', '<', '>', '“', '”', '„', '«', '»', '「', '」', '『', '』', '（', '）', '【', '】'];
const SHORT_HOSTS: [&str; 6] =
    ["spotify.link", "link.deezer.com", "deezer.page.link", "dzr.page.link", "on.soundcloud.com", "share.google"];
const INVIDIOUS: [&str; 6] =
    ["yewtu.be", "inv.nadeko.net", "invidious.nerdvpn.de", "invidious.f5.si", "invidious.tiekoetter.com", "yt.chocolatemoo53.com"];
const PIPED: [&str; 5] = ["piped.video", "piped.yt", "piped.adminforge.de", "piped.privacy.com.de", "piped.leptons.xyz"];
const SOUNDCLOUD_PAGES: [&str; 18] = [
    "discover", "search", "stream", "you", "upload", "charts", "pages", "settings", "messages", "notifications", "terms-of-use", "mobile",
    "people", "tags", "stations", "feed", "signin", "logout",
];
const SOUNDCLOUD_TABS: [&str; 9] = ["tracks", "albums", "sets", "reposts", "likes", "followers", "following", "popular-tracks", "comments"];
const DOMAINS: [(&str, Service); 11] = [
    ("spotify.com", Service::Spotify),
    ("spotify.link", Service::Spotify),
    ("youtube.com", Service::Youtube),
    ("music.apple.com", Service::AppleMusic),
    ("deezer.com", Service::Deezer),
    ("deezer.page.link", Service::Deezer),
    ("tidal.com", Service::Tidal),
    ("soundcloud.com", Service::Soundcloud),
    ("audiomack.com", Service::Audiomack),
    ("prestomusic.com", Service::PrestoMusic),
    ("prestoclassical.co.uk", Service::PrestoMusic),
];

/// Stops at quotes, angle brackets and CJK brackets, which share text often wraps links in. An apostrophe with more of the address
/// after it is no quote: ".../don't-stop-me-now/1440806041", ".../rock-'n'-roll/1". A letter of another script is no more of it, as
/// Korean says "'https://…'를".
static URL: LazyLock<Pattern> = LazyLock::new(|| {
    caseless(
        r#"https?://[^\s"'<>“”„‘’«»「」『』（）【】]++(?:(?<=[\p{L}\p{N}-])['’](?=[a-zÀ-ɏ0-9/-])[^\s"'<>“”„‘’«»「」『』（）【】]++)*+"#,
    )
});
static GOOGLE_HOST: LazyLock<Pattern> = LazyLock::new(|| pattern(r"(www\.)?google\.[a-z]{2,3}(\.[a-z]{2})?"));
static SPOTIFY_IN_PAGE: LazyLock<Pattern> =
    LazyLock::new(|| pattern(r"https://open\.spotify\.com/(?:intl-[A-Za-z-]+/)?((?:track|album|artist|playlist)/[A-Za-z0-9]{22})"));
/// A scheme with its "//", or one of the few that go without. A colon alone is no scheme: "Re:make" and "Re:Zero" are songs.
static SCHEME: LazyLock<Pattern> =
    LazyLock::new(|| caseless(r"^(?:[a-z][a-z0-9+.-]*://|(?:spotify|mailto|tel|sms|geo|data|intent|market|javascript|about|file):)"));
/// How Pixel Now Playing words a shared song in each of its languages, then what it searches Google for.
static NOW_PLAYING: LazyLock<Vec<(&str, &str)>> =
    LazyLock::new(|| include_str!("../data/now-playing.tsv").lines().filter_map(|line| line.split_once('\t')).collect());

/// Whether `id` is `length` letters and digits, or one of `marks`.
fn is_id(id: &str, length: std::ops::RangeFrom<usize>, marks: &str) -> bool {
    length.contains(&id.len()) && id.chars().all(|letter| letter.is_ascii_alphanumeric() || marks.contains(letter))
}

fn is_spotify_id(id: &str) -> bool {
    id.len() == 22 && is_id(id, 22.., "")
}

fn is_number(id: &str) -> bool {
    !id.is_empty() && id.chars().all(is_digit)
}

/// What a text is a link to. One with more than one link, as a post sharing a song, is about the first that's music.
#[must_use]
pub fn parse(text: &str) -> Option<Input> {
    first_in(text).map(|(_, input)| input)
}

/// The part of a text that makes it a link, and links to the same alone: an address, an ID, or a song Now Playing shares with
/// its search. What's around it stays out of what one app hands to another.
#[must_use]
pub fn link_in(text: &str) -> Option<&str> {
    first_in(text).map(|(part, _)| part)
}

fn first_in(text: &str) -> Option<(&str, Input)> {
    // A bare ID is taken for a Spotify track's, the most commonly shared item, but only as the whole text: a line of a post can
    // be a word as long.
    let alone = trim(text);
    let by_id = spotify(ItemType::Track, alone).map(|link| (alone, Input::Link(link)));
    by_id.or_else(|| text.split(['\n', '\r']).find_map(first_in_line)).or_else(|| now_playing_song(text))
}

/// The first of a line's addresses that's music. One of Spotify's own, or one without its scheme, is a word of the line, or all of it.
fn first_in_line(line: &str) -> Option<(&str, Input)> {
    let urls = URL.all_in(line);
    if urls.is_empty() {
        // With a blank in it, it's no address alone: what's written beside one is no part of it. Nor is it in quotes or brackets.
        let alone = Some(trim(line)).filter(|line| !line.contains(is_blank) && !line.starts_with(is_put_before));
        return alone.and_then(|line| link_at(line.trim_end_matches(URL_END))).or_else(|| first_in_words(line));
    }
    let mut from = 0;
    for url in urls {
        let words = &line[std::mem::replace(&mut from, url.end)..url.start];
        if let Some(found) = first_in_words(words).or_else(|| link_at(line[url].trim_end_matches(URL_END))) {
            return Some(found);
        }
    }
    first_in_words(&line[from..])
}

/// Whether a sentence puts `letter` before a link, and it's no part of it.
fn is_put_before(letter: char) -> bool {
    QUOTES.contains(&letter) || matches!(letter, '(' | '[' | '{' | '\'' | '‘' | '’')
}

/// The first of some words that's a link, without what a sentence puts around it.
fn first_in_words(words: &str) -> Option<(&str, Input)> {
    let around = |letter: char| URL_END.contains(&letter) || is_put_before(letter);
    words.split(|letter| is_blank(letter) || QUOTES.contains(&letter)).find_map(|word| link_at(word.trim_matches(around)))
}

fn link_at(value: &str) -> Option<(&str, Input)> {
    parse_address(value).map(|input| (value, input))
}

/// What an address alone is a link to. With nothing around it, as a browser says where it goes, a quote in it is its own.
pub(crate) fn parse_address(value: &str) -> Option<Input> {
    if let Some(link) = spotify_uri(value) {
        return Some(Input::Link(link));
    }
    // People sometimes copy a link without its scheme, "open.spotify.com/track/...".
    let is_known = |url: &Url| service_of(host(url)).is_some() || is_on(host(url), "shazam.com") || from_url(url).is_some();
    let bare = || address(&format!("https://{value}")).filter(is_known);
    let mut url = address(value).or_else(bare)?;
    if let Some(input) = shazam_track(&url).or_else(|| google_song(&url)).or_else(|| from_url(&url).map(Input::Link)) {
        return Some(input);
    }
    // g.co also shortens Google's other links; its shared results are under /kgs.
    let is_shared = host(&url) == "g.co" && every_segment(&url).next().is_some_and(|first| first == "kgs");
    let is_short = SHORT_HOSTS.contains(&host(&url)) || is_on(host(&url), "spotify.link");
    // Short links are always served over HTTPS.
    (is_shared || is_short).then(|| url.set_scheme("https")).and_then(Result::ok).map(|()| Input::ShortLink(url.into()))
}

/// A song as Now Playing shares it: the song in the phone's language, then a Google search for it. The search isn't encoded,
/// only its spaces become "+", so it's compared as text. Any other search isn't a song. What an app shares beside it, as the
/// search alone, comes on the lines before, where a link to music is the first of the text.
fn now_playing_song(text: &str) -> Option<(&str, Input)> {
    let (before, search) = text.rsplit_once(NOW_PLAYING_SEARCH)?;
    let before = before.trim_end_matches(is_blank);
    let line = before.rsplit(is_line_break).next()?;
    let (song, search, both) = (trim(line), trim(search), trim(&text[before.len() - line.len()..]));
    NOW_PLAYING.iter().find_map(|(shared, searched)| {
        let (title, artist) = said_as(shared, song)?;
        let asked = said(searched, title, artist)?.replace(' ', "+");
        let is_name = |name: &str| !name.chars().all(is_blank);
        (is_name(title) && is_name(artist) && search == asked).then(|| (both, song_by_name(&Song::new(title, artist), None)))
    })
}

/// The words before, between and after the names in `wording`, and whether the artist's comes first.
fn worded(wording: &str) -> Option<([&str; 3], bool)> {
    let artist_first = wording.split_once("{title}").is_some_and(|(before, _)| before.contains("{artist}"));
    let (one, other) = if artist_first { ("{artist}", "{title}") } else { ("{title}", "{artist}") };
    let (before, rest) = wording.split_once(one)?;
    let (between, after) = rest.split_once(other)?;
    Some(([before, between, after], artist_first))
}

/// `wording` with a song's names in it, whatever they are: "{artist}" can be a title.
fn said(wording: &str, title: &str, artist: &str) -> Option<String> {
    let ([before, between, after], artist_first) = worded(wording)?;
    let (first, second) = if artist_first { (artist, title) } else { (title, artist) };
    Some([before, first, between, second, after].concat())
}

/// The title and the artist in `song`, worded as `wording`: the first name runs to the last words between that leave the
/// second a letter.
fn said_as<'t>(wording: &str, song: &'t str) -> Option<(&'t str, &'t str)> {
    let ([before, between, after], artist_first) = worded(wording)?;
    let names = song.strip_prefix(before)?.strip_suffix(after)?;
    let (last, _) = names.char_indices().next_back()?;
    let (first, second) =
        names[..last].rfind(between).map(|at| (&names[..at], &names[at + between.len()..])).filter(|(first, _)| !first.is_empty())?;
    Some(if artist_first { (second, first) } else { (first, second) })
}

/// A song known only by name, kept as a Google search for it, as Now Playing shares it. Its length, when the app playing it
/// says, comes after, as a single and an album take can share a name.
#[must_use]
pub fn song_by_name(song: &Song, length_ms: Option<u64>) -> Input {
    let length = length_ms.map(|length| format!("#length={length}")).unwrap_or_default();
    Input::Song { url: search_by_name(song) + &length, song: Box::new(song.clone()) }
}

/// The Google search for a song that stands for one known only by name.
pub(crate) fn search_by_name(song: &Song) -> String {
    let name = if song.artist.chars().all(is_blank) { song.title.clone() } else { format!("{} by {}", song.title, song.artist) };
    asking(GOOGLE_SEARCH, &[("q", &name)])
}

/// A Google result for one thing, such as a song its song search found: a search with the thing's Knowledge Graph ID,
/// "kgmid". It only says the song's title, so it's searched by that.
pub(crate) fn google_song(url: &Url) -> Option<Input> {
    if !GOOGLE_HOST.is_all(host(url)) || path(url) != "/search" {
        return None;
    }
    let id = query(url, "kgmid").filter(|id| !trim(id).is_empty())?;
    let asked = query(url, "q")?;
    let title = trim(&asked);
    (!title.is_empty())
        .then(|| Input::Song { url: asking(GOOGLE_SEARCH, &[("q", title), ("kgmid", &id)]), song: Box::new(Song::new(title, "")) })
}

/// Older Shazam links, shazam.com/track/{key}/{name}, use Shazam's own key for the song.
fn shazam_track(url: &Url) -> Option<Input> {
    let segments = segments(url);
    let [first, key, ..] = segments.as_slice() else { return None };
    (is_on(host(url), "shazam.com") && first == "track" && is_number(key)).then(|| Input::ShazamTrack(key.clone()))
}

/// The service an address belongs to, even when it isn't a song, album, artist or playlist.
#[must_use]
pub fn service_for(text: &str) -> Option<Service> {
    address(text).and_then(|url| service_of(host(&url)))
}

fn service_of(host: &str) -> Option<Service> {
    match host {
        "music.youtube.com" => Some(Service::YoutubeMusic),
        "youtu.be" => Some(Service::Youtube),
        "dzr.page.link" => Some(Service::Deezer),
        _ => {
            let on = DOMAINS.iter().find(|(domain, _)| is_on(host, domain)).map(|(_, service)| *service);
            on.or_else(|| host.ends_with(".bandcamp.com").then_some(Service::Bandcamp))
        }
    }
}

/// What a text is a link to, without fetching anything about it.
#[must_use]
pub fn link_for(text: &str) -> Option<Link> {
    address(text).and_then(|url| from_url(&url))
}

/// The first address in a text.
#[must_use]
pub fn first_url(text: &str) -> Option<&str> {
    URL.find(text).map(|found| text[found].trim_end_matches(URL_END))
}

/// The item a short link's page leads to with JavaScript: its address is still in the page.
#[must_use]
pub fn from_page(html: &str) -> Option<Link> {
    let found = SPOTIFY_IN_PAGE.groups_from(html, 0)?.into_iter().nth(1)??;
    let (item, id) = html[found].split_once('/')?;
    spotify(ItemType::from_path(item)?, id)
}

/// Whether a text was meant as a link rather than as a song's name: it carries a scheme, or a host with a dot in it, or it is
/// an ID pasted on its own. A link Crosstune can't open is still a link, so it's reported as one instead of being looked up
/// as a song that happens to be named "open.spotify.com/track/x". The dot on its own proves nothing, since names carry them
/// too, "Mr.Big" and "S.O.S": a dotted name counts only as an address Crosstune knows, or one with something past its host.
/// Several links together are links as well, and a message with a web address in it names no song: nothing of either is looked up.
#[must_use]
pub fn looks_like_a_link(text: &str) -> bool {
    let words = || text.split(is_blank).filter(|word| !word.is_empty());
    // "www.memory" is a song, and an address goes on past its host.
    let is_an_address = |word: &str| word.get(..4).is_some_and(|start| start.eq_ignore_ascii_case("www.")) && is_a_link(word);
    // It can be in brackets or quotes, "(www.example.com/news)".
    let bare = || words().map(|word| word.trim_start_matches(|letter: char| !(is_letter(letter) || is_digit(letter))));
    URL.is_in(text) || bare().any(is_an_address) || words().next().is_some() && words().all(is_a_link)
}

fn is_a_link(value: &str) -> bool {
    // Twenty characters is well past any title anyone types, and an ID mixes letters and digits, while a long one-word title is
    // letters only.
    let is_bare_id = is_id(value, 20.., "")
        && value.contains(|letter: char| letter.is_ascii_digit())
        && value.contains(|letter: char| letter.is_ascii_alphabetic());
    if SCHEME.is_in(value) || value.starts_with('/') || is_bare_id {
        return true;
    }
    let host = value.split(['/', '?', '#', ':']).next().unwrap_or_default();
    // A host can end in a dot, "example.com./news".
    let name = host.strip_suffix('.').unwrap_or(host);
    let has_domain = name.rsplit_once('.').is_some_and(|(_, last)| last.chars().count() >= 2);
    has_domain && (value.len() > host.len() || service_of(name).is_some())
}

/// The item an address is of, on any service Crosstune reads.
#[must_use]
pub fn from_url(url: &Url) -> Option<Link> {
    let segments = segments(url);
    let parts: Vec<&str> = segments.iter().map(String::as_str).collect();
    let host = host(url);
    match host {
        "deezer.com" | "www.deezer.com" => typed(&parts, deezer),
        "tidal.com" | "www.tidal.com" | "listen.tidal.com" => tidal(&parts),
        "soundcloud.com" | "www.soundcloud.com" | "m.soundcloud.com" => soundcloud(&parts),
        "audiomack.com" | "www.audiomack.com" => audiomack(&parts),
        "streaming.prestomusic.com"
        | "prestomusic.com"
        | "www.prestomusic.com"
        | "prestoclassical.co.uk"
        | "www.prestoclassical.co.uk"
        | "secure.prestoclassical.co.uk" => presto(&parts),
        "shazam.com" | "www.shazam.com" => shazam_song(&parts),
        "youtu.be" => youtube(Service::Youtube, parts.first()?),
        "music.youtube.com" => youtube_page(Service::YoutubeMusic, url, &parts),
        "youtube.com" | "www.youtube.com" | "m.youtube.com" => youtube_page(Service::Youtube, url, &parts),
        "music.apple.com" | "geo.music.apple.com" | "itunes.apple.com" => apple_music(url, &parts),
        "daily.bandcamp.com" => frontend_video(url, &parts),
        _ if is_on(host, "spotify.com") => query(url, "uri")
            .and_then(|uri| spotify_uri(&uri).or_else(|| spotify(ItemType::Track, &uri)))
            .or_else(|| typed(&parts, spotify)),
        _ if host.ends_with(".bandcamp.com") => bandcamp(host, &parts),
        // Invidious and Piped, on any of their many sites, use YouTube's own watch links.
        _ => frontend_video(url, &parts),
    }
}

/// Finds "{track|album|artist|playlist}/{id}" anywhere in a path, as after a locale's prefix.
fn typed(parts: &[&str], build: fn(ItemType, &str) -> Option<Link>) -> Option<Link> {
    parts.windows(2).find_map(|pair| build(ItemType::from_path(pair[0])?, pair[1]))
}

/// Spotify's own address for an item, "spotify:track:...".
fn spotify_uri(value: &str) -> Option<Link> {
    let parts: Vec<&str> = value.split(':').collect();
    let [scheme, item, id] = parts.as_slice() else { return None };
    scheme.eq_ignore_ascii_case("spotify").then(|| spotify(ItemType::from_path(item)?, id)).flatten()
}

fn spotify(item: ItemType, id: &str) -> Option<Link> {
    is_spotify_id(id).then(|| Link::new(Service::Spotify, item, id, format!("https://open.spotify.com/{}/{id}", item.path())))
}

fn deezer(item: ItemType, id: &str) -> Option<Link> {
    is_number(id).then(|| Link::new(Service::Deezer, item, id, format!("https://www.deezer.com/{}/{id}", item.path())))
}

/// A song's link may be under its album's, "album/123/track/456": the song is what's meant.
fn tidal(parts: &[&str]) -> Option<Link> {
    let last = parts.iter().rposition(|part| ItemType::from_path(part).is_some())?;
    let (item, id) = (ItemType::from_path(parts[last])?, parts.get(last + 1)?);
    is_id(id, 1.., "-").then(|| Link::new(Service::Tidal, item, id, format!("https://tidal.com/{}/{id}", item.path())))
}

fn youtube_base(service: Service) -> Option<&'static str> {
    match service {
        Service::YoutubeMusic => Some("https://music.youtube.com"),
        Service::Youtube => Some("https://www.youtube.com"),
        _ => None,
    }
}

fn youtube(service: Service, id: &str) -> Option<Link> {
    let base = youtube_base(service)?;
    (id.len() == 11 && is_id(id, 11.., "_-")).then(|| Link::new(service, ItemType::Track, id, format!("{base}/watch?v={id}")))
}

fn youtube_page(service: Service, url: &Url, parts: &[&str]) -> Option<Link> {
    let base = youtube_base(service)?;
    match parts {
        ["watch"] => youtube(service, &query(url, "v")?),
        ["shorts" | "live", id] => youtube(service, id),
        // Playlist IDs, PL… for user playlists or OLAK5uy_… for albums on YouTube Music.
        ["playlist"] => query(url, "list")
            .filter(|list| is_id(list, 12.., "_-"))
            .map(|list| Link::new(service, ItemType::Playlist, &list, format!("{base}/playlist?list={list}"))),
        ["browse", id] if service == Service::YoutubeMusic && id.starts_with("MPREb_") => {
            Some(Link::new(service, ItemType::Album, id, format!("{base}/browse/{id}")))
        }
        ["channel", id] if service == Service::YoutubeMusic && id.starts_with("UC") => {
            Some(Link::new(service, ItemType::Artist, id, format!("{base}/channel/{id}")))
        }
        _ => None,
    }
}

/// A frontend's video: by YouTube's own watch path on any site, and by its other paths on a popular one.
fn frontend_video(url: &Url, parts: &[&str]) -> Option<Link> {
    let host = host(url);
    let known = if INVIDIOUS.contains(&host) { Some(Frontend::Invidious) } else { PIPED.contains(&host).then_some(Frontend::Piped) };
    let link = match parts {
        ["watch"] => youtube(Service::Youtube, &query(url, "v")?),
        ["shorts" | "live" | "embed", id] if known.is_some() => youtube(Service::Youtube, id),
        _ => None,
    };
    Some(Link { frontend_url: Some(url.to_string()), frontend: known, ..link? })
}

/// audiomack.com/{artist}/{song|album|playlist}/{slug}; the ID keeps the artist and slug.
fn audiomack(parts: &[&str]) -> Option<Link> {
    let [artist, kind, slug] = parts else { return None };
    let item = match *kind {
        "song" => ItemType::Track,
        "album" => ItemType::Album,
        "playlist" => ItemType::Playlist,
        _ => return None,
    };
    Some(Link::new(Service::Audiomack, item, &format!("{artist}/{slug}"), format!("https://audiomack.com/{artist}/{kind}/{slug}")))
}

/// A Presto Music album, as its app shares it, streaming.prestomusic.com/album/{code}, or as its shop links it,
/// www.prestomusic.com/{genre}/products/{code}--{name}, whatever the shop puts before that. Either opens as the app's.
fn presto(parts: &[&str]) -> Option<Link> {
    let code = match parts {
        ["album", code] => code,
        [before @ .., "products", product] if !before.is_empty() && !before.contains(&"products") => product.split("--").next()?,
        _ => return None,
    };
    is_number(code)
        .then(|| Link::new(Service::PrestoMusic, ItemType::Album, code, format!("https://streaming.prestomusic.com/album/{code}")))
}

/// music.apple.com/{region}/{song|album|artist|playlist}/{slug}/{id}, where album?i= is a song.
fn apple_music(url: &Url, parts: &[&str]) -> Option<Link> {
    let region = parts.first().filter(|region| region.chars().count() == 2).map_or("us".to_string(), |region| region.to_lowercase());
    let kind = parts.iter().position(|part| matches!(*part, "song" | "album" | "artist" | "playlist"))?;
    let last = parts.last().filter(|_| kind + 1 < parts.len())?;
    let id = last.strip_prefix("id").unwrap_or(last);
    // An empty or broken "i" still leaves a valid album link.
    let song = query(url, "i").filter(|song| is_number(song));
    let (item, id) = match (parts[kind], &song) {
        ("song", _) => (ItemType::Track, id),
        ("album", Some(song)) => (ItemType::Track, song.as_str()),
        ("album", None) => (ItemType::Album, id),
        ("artist", _) => (ItemType::Artist, id),
        _ => (ItemType::Playlist, id),
    };
    let is_valid = if item == ItemType::Playlist { id.starts_with("pl.") } else { is_number(id) };
    let mut canonical = url.clone();
    canonical.set_scheme("https").ok()?;
    canonical.set_path(&url.path().replace('|', "%7C"));
    canonical.set_query(song.as_ref().map(|song| format!("i={song}")).as_deref());
    is_valid.then(|| Link { region: Some(region), ..Link::new(Service::AppleMusic, item, id, canonical.into()) })
}

/// Shazam's song pages, shazam.com/song/{id}/{name}, go by the song's Apple Music ID, so one opens as that song.
fn shazam_song(parts: &[&str]) -> Option<Link> {
    let ["song", id, ..] = parts else { return None };
    let link =
        is_number(id).then(|| Link::new(Service::AppleMusic, ItemType::Track, id, format!("https://music.apple.com/us/song/{id}")))?;
    Some(Link { region: Some("us".to_string()), ..link })
}

/// soundcloud.com/{artist}, /{artist}/{track} and /{artist}/sets/{playlist}.
fn soundcloud(parts: &[&str]) -> Option<Link> {
    let artist = parts.first().filter(|artist| !SOUNDCLOUD_PAGES.contains(artist))?;
    let (item, id) = match parts {
        [_] => (ItemType::Artist, (*artist).to_string()),
        [_, tab] if SOUNDCLOUD_TABS.contains(tab) => (ItemType::Artist, (*artist).to_string()),
        [_, _] => (ItemType::Track, parts.join("/")),
        [_, "sets", _] => (ItemType::Playlist, parts.join("/")),
        _ => return None,
    };
    Some(Link::new(Service::Soundcloud, item, &id, format!("https://soundcloud.com/{id}")))
}

fn bandcamp(host: &str, parts: &[&str]) -> Option<Link> {
    let [kind @ ("track" | "album"), slug] = parts else { return None };
    let id = format!("{host}/{kind}/{slug}");
    Some(Link::new(Service::Bandcamp, ItemType::from_path(kind)?, &id, format!("https://{id}")))
}

#[cfg(test)]
mod recorded;
