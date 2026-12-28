//! Reads an item's name, artist and songs in each service's page, oEmbed or API answer. None means it can't be used.

use crate::Song;
use crate::entities::Read;
use crate::json::{self, Json};
use crate::page_parts::PageParts;
use crate::pattern::{Pattern, caseless, pattern};
use crate::services::ItemType;
use crate::song::list_of;
use crate::text::{filled, is_blank, number, short_digit_value, trim};
use crate::videos::linked;
use base64::Engine;
use base64::prelude::BASE64_STANDARD;
use serde_json::Value;
use std::collections::HashMap;
use std::sync::LazyLock;

/// Why an item couldn't be read.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum Failure {
    /// The text isn't a link to a song, album, artist or playlist.
    InvalidUrl,
    NotFound,
    RateLimited,
    ServiceUnavailable,
    Network,
    MetadataUnavailable,
}

/// A song's page on Spotify: whether it's its music video, or none when the page doesn't say.
pub(crate) struct SpotifyTrack {
    pub(crate) song: Song,
    pub(crate) video: Option<bool>,
}

type Tags = HashMap<String, String>;

static META: LazyLock<Pattern> = LazyLock::new(|| caseless(r"<meta\s[^>]*>"));
static ATTRIBUTE: LazyLock<Pattern> = LazyLock::new(|| pattern(r#"(?<![A-Za-z:_-])([A-Za-z:_-]++)\s*+=\s*+(?:"([^"]*+)"|'([^']*+)')"#));
static ENTITY: LazyLock<Pattern> = LazyLock::new(|| pattern("&(#[0-9]+|#[xX][0-9A-Fa-f]+|[A-Za-z]+);"));
static TITLE: LazyLock<PageParts> = LazyLock::new(|| PageParts::of_tag(caseless("<title"), caseless("</title>")).without('<'));
static TIDAL_SUFFIX: LazyLock<Pattern> = LazyLock::new(|| pattern(r"(^|\s)on TIDAL$"));
static SPOTIFY_SONG_COUNT: LazyLock<Pattern> = LazyLock::new(|| pattern(r#"<meta name="music:song_count" content="(\d+)""#));
static SPOTIFY_SONG_LENGTH: LazyLock<Pattern> = LazyLock::new(|| pattern(r#"<meta name="music:duration" content="(\d+)""#));
static SPOTIFY_STATE: LazyLock<Pattern> = LazyLock::new(|| pattern(r#"<script id="initialState" type="text/plain">([^<]*)</script>"#));
static SPOTIFY_DATA: LazyLock<PageParts> =
    LazyLock::new(|| PageParts::of_tag(pattern(r#"<script id="__NEXT_DATA__" type="application/json""#), pattern("</script>")));
static YOUTUBE_DATA: LazyLock<PageParts> =
    LazyLock::new(|| PageParts::between(pattern("var ytInitialData = (?=\\{)"), pattern(r"\};</script>")));
static APPLE_DATA: LazyLock<PageParts> =
    LazyLock::new(|| PageParts::between(pattern(r#"<script type="application/json" id="serialized-server-data">"#), pattern("</script>")));
static BANDCAMP_DATA: LazyLock<PageParts> =
    LazyLock::new(|| PageParts::of_tag(pattern(r#"<script type="application/ld\+json""#), pattern("</script>")));

/// The letters a page writes as "&amp;" and the like.
#[must_use]
pub fn without_entities(text: &str) -> String {
    let mut read = Read::default();
    let mut from = 0;
    for (whole, named) in ENTITY.all_with_group(text) {
        let letter = if let Some(number) = named.strip_prefix('#') {
            number.strip_prefix(['x', 'X']).map_or_else(|| number.parse().ok(), |hex| u32::from_str_radix(hex, 16).ok())
        } else {
            let letter = match named.to_ascii_lowercase().as_str() {
                "amp" => Some('&'),
                "lt" => Some('<'),
                "gt" => Some('>'),
                "quot" => Some('"'),
                "apos" => Some('\''),
                "nbsp" => Some(' '),
                _ => None,
            };
            letter.map(u32::from)
        };
        read.push(&text[from..whole.start]);
        let is_read = letter.is_some_and(|code| read.push_code(code));
        from = if is_read { whole.end } else { whole.start };
    }
    read.push(&text[from..]);
    read.text()
}

/// A page's "og:" tags, whatever order and quotes their attributes come in. The first of a name counts.
fn open_graph(html: &str) -> Tags {
    let mut tags = Tags::new();
    for tag in META.all_in(html) {
        let tag = &html[tag];
        let (mut property, mut content) = (None, None);
        let mut from = 0;
        while let Some(groups) = ATTRIBUTE.groups_from(tag, from) {
            let part = |at: usize| groups.get(at).cloned().flatten().unwrap_or_default();
            let value = Some(part(2)).filter(|value| !value.is_empty()).unwrap_or_else(|| part(3));
            let value = &tag[value];
            match tag[part(1)].to_lowercase().as_str() {
                "property" => property = Some(value),
                "content" => content = Some(value),
                _ => {}
            }
            from = part(0).end;
        }
        if let (Some(property), Some(content)) = (property, content) {
            tags.entry(property.to_string()).or_insert_with(|| trim(&without_entities(content)).to_string());
        }
    }
    tags
}

fn tag(tags: &Tags, name: &str) -> Option<String> {
    tags.get(name).cloned().and_then(filled)
}

fn group(found: &Pattern, text: &str) -> Option<String> {
    found.groups_from(text, 0)?.into_iter().nth(1)?.map(|range| text[range].to_string())
}

/// "Name by Artist", by the last of them.
fn split_by(text: &str, separator: &str, item: ItemType) -> Song {
    match text.rsplit_once(separator).filter(|(title, _)| !title.is_empty()) {
        Some((title, artist)) => Song::of(item, trim(title), trim(artist)),
        None => Song::of(item, text, ""),
    }
}

/// A kind of release as Deezer names them, from how a service says it, or none for what isn't one.
fn release_type(said: &str) -> Option<String> {
    let kind = match trim(said).to_lowercase().as_str() {
        "album" => "album",
        "single" => "single",
        "ep" => "ep",
        "compile" | "compilation" => "compile",
        _ => return None,
    };
    Some(kind.to_string())
}

/// Spotify's songs say "Artist · Album · Song · Year" of themselves and its albums "Artist · album · Year · N songs", with a
/// title like "Name - Album by Artist | Spotify". What an artist or a playlist says is free text, so only its title is used.
#[must_use]
pub fn spotify(html: &str, item: ItemType) -> Option<Song> {
    spotify_with(html, item, &open_graph(html))
}

fn spotify_with(html: &str, item: ItemType, tags: &Tags) -> Option<Song> {
    let said = tags.get("og:title")?;
    let title = trim(said.strip_suffix(" | Spotify").unwrap_or(said));
    if title.is_empty() {
        return None;
    }
    let description: Vec<&str> = tags.get("og:description").map_or("", String::as_str).split(" · ").collect();
    let artist = if matches!(item, ItemType::Track | ItemType::Album) { trim(description[0]) } else { "" };
    // "Listen to Discovery - Album by Daft Punk", as Spotify's album pages put it now.
    let album_name = || title.strip_suffix(&format!(" by {artist}")).filter(|_| item == ItemType::Album && title.contains(" - "));
    let title = match album_name() {
        Some(named) => {
            let name = named.rsplit_once(" - ").map_or(named, |(name, _)| name);
            name.strip_prefix("Listen to ").unwrap_or(name)
        }
        None => title,
    };
    let mut song = Song::of(item, title, artist);
    song.artwork = tag(tags, "og:image");
    song.track_count = spotify_song_count(html);
    match item {
        // A song's page says how long it is, in seconds. One with no album says "Artist · Song · Year", and a music video can
        // put its own name in the album's place.
        ItemType::Track => {
            song.length_ms = group(&SPOTIFY_SONG_LENGTH, html).and_then(|length| number(&length)?.checked_mul(1000));
            song.album = description.get(1).filter(|_| description.get(2) == Some(&"Song")).and_then(|name| filled(trim(name).to_string()));
        }
        ItemType::Album => song.release_type = description.get(1).and_then(|kind| release_type(kind)),
        ItemType::Artist | ItemType::Playlist => {}
    }
    Some(song)
}

/// ListenBrainz can list a music video before the song, and both use Spotify's track links.
pub(crate) fn spotify_track(html: &str, id: &str, url: &str) -> Option<SpotifyTrack> {
    let tags = open_graph(html);
    let song = spotify_with(html, ItemType::Track, &tags)?;
    // The kind comes before the year. A record or an artist called Music Video says nothing about the kind.
    let kind = tags.get("og:description").and_then(|said| said.rsplit(" · ").nth(1));
    let video = match kind {
        Some("Music video") => Some(true),
        Some("Song") => Some(false),
        _ => match spotify_entities(html).unwrap_or_default()[format!("spotify:track:{id}")]["mediaType"].as_str() {
            Some("VIDEO") => Some(true),
            Some("AUDIO") => Some(false),
            _ => None,
        },
    };
    Some(SpotifyTrack { song: Song { url: Some(url.to_string()), ..song }, video })
}

/// What a Spotify page is about, by its "spotify:kind:ID", in the page's own data, which is JSON in base64.
fn spotify_entities(html: &str) -> Option<Value> {
    let state = BASE64_STANDARD.decode(trim(&group(&SPOTIFY_STATE, html)?)).ok()?;
    let mut state = json::read(std::str::from_utf8(&state).ok()?)?;
    state.pointer_mut("/entities/items").map(Value::take).filter(Value::is_object)
}

/// How many songs Spotify's embed page lists at most.
const SPOTIFY_EMBED_SONGS: usize = 100;

/// How many songs an album has, by its embed page alone: as many as it lists, unless there may be more.
pub(crate) fn spotify_embed_songs(html: &str) -> Option<u64> {
    let listed = spotify_embed_list(html)?.len();
    u64::try_from(listed).ok().filter(|_| listed < SPOTIFY_EMBED_SONGS)
}

/// The songs a Spotify page counts. More than a phone's whole number holds isn't a count.
fn spotify_song_count(html: &str) -> Option<u64> {
    group(&SPOTIFY_SONG_COUNT, html).and_then(|count| number(&count)).filter(|count| i32::try_from(*count).is_ok())
}

/// How many songs a Spotify album's page says it has: its "music:song_count", or else the album's total in its own data, which
/// stays when the page lists only some of them, unlike the embed page's list, which can be cut.
pub(crate) fn spotify_album_songs(html: &str) -> Option<u64> {
    spotify_song_count(html).or_else(|| {
        let entities = spotify_entities(html)?;
        let albums = entities.as_object()?.iter().filter(|(key, _)| key.starts_with("spotify:album:"));
        albums.into_iter().find_map(|(_, album)| album["tracksV2"].positive("totalCount"))
    })
}

/// A Spotify playlist's page lists its first songs with their albums' covers, by the song's link, in its own data.
pub(crate) fn spotify_covers(html: &str) -> HashMap<String, String> {
    let entities = spotify_entities(html).unwrap_or_default();
    let lists = entities.as_object().into_iter().flat_map(|entities| entities.values());
    let songs = lists.flat_map(|list| list["content"].objects("items")).map(|item| &item["itemV2"]["data"]);
    let covers = songs.filter_map(|song| {
        // The 300px one: sharp in a list without downloading the 640px one.
        let sources = song["albumOfTrack"]["coverArt"].objects("sources");
        let cover = sources.min_by_key(|source| source.whole("width").unwrap_or(0).abs_diff(300))?;
        Some((spotify_track_url(&song.text("uri"))?, filled(cover.text("url"))?))
    });
    covers.collect()
}

/// "spotify:track:ID" as the song's link.
fn spotify_track_url(uri: &str) -> Option<String> {
    let id = uri.strip_prefix("spotify:track:").filter(|id| !id.chars().all(is_blank))?;
    Some(format!("https://open.spotify.com/track/{id}"))
}

/// The page Spotify has of an item for other sites to show, which names it to anyone.
pub(crate) fn spotify_embed_url(item: ItemType, id: &str) -> String {
    format!("https://open.spotify.com/embed/{}/{id}", item.path())
}

/// The item Spotify's embed page is about.
fn spotify_embed_item(html: &str) -> Option<Value> {
    let mut data = json::read(SPOTIFY_DATA.first_in(html)?)?;
    Some(data.pointer_mut("/props/pageProps/state/data/entity")?.take()).filter(Value::is_object)
}

fn spotify_embed_list(html: &str) -> Option<Vec<Value>> {
    match spotify_embed_item(html)?["trackList"].take() {
        Value::Array(list) => Some(list),
        _ => None,
    }
}

/// An item as Spotify's embed page has it, which a browser is shown too: a song says its artists and length, an album its artist
/// under its name, and an artist or a playlist only its name.
pub(crate) fn spotify_embed(html: &str, item: ItemType) -> Option<Song> {
    spotify_embed_track(html, item).map(|track| track.song)
}

/// The same, and whether it's a music video, which the page says of songs.
pub(crate) fn spotify_embed_track(html: &str, item: ItemType) -> Option<SpotifyTrack> {
    let page = spotify_embed_item(html)?;
    let artist = match item {
        ItemType::Track => page.objects("artists").filter_map(|artist| artist.filled("name")).map(trim).collect::<Vec<_>>().join(", "),
        ItemType::Album => trim(&page.text("subtitle")).to_string(),
        ItemType::Artist | ItemType::Playlist => String::new(),
    };
    let length_ms = page.positive("duration").filter(|_| item == ItemType::Track);
    let song = Song { length_ms, ..Song::of(item, trim(page.filled("name")?), &artist) };
    Some(SpotifyTrack { song, video: page["isMusicVideo"].as_bool() })
}

/// Whether Spotify's embed page has data that can't be read, so it says neither what it lists nor that it lists nothing.
pub(crate) fn is_spotify_data_broken(html: &str) -> bool {
    SPOTIFY_DATA.first_in(html).is_some_and(|data| !json::read(data).is_some_and(|data| data.is_object()))
}

/// The first songs of an album, a playlist or an artist, on Spotify's embed page. A missing list isn't an empty one.
#[must_use]
pub fn spotify_track_list(html: &str) -> Option<Vec<Song>> {
    let list = spotify_embed_list(html)?;
    let songs = list.iter().filter(|track| track.is_object()).filter_map(|track| {
        let song = Song::new(&filled(track.text("title"))?, &track.text("subtitle"));
        let (url, explicit) = (spotify_track_url(&track.text("uri")), track["isExplicit"].as_bool());
        Some(Song { url, explicit, length_ms: track.positive("duration"), ..song })
    });
    Some(songs.collect())
}

/// Whether the album on Spotify's embed page is its explicit edition, by its songs: Spotify calls the album itself not explicit
/// even when it is. One explicit song says it is. That none is says it isn't only when the page lists as many as the album
/// says it has, `count`, and says of each: it lists 100 at most, and a list can be cut.
pub(crate) fn spotify_embed_explicit(html: &str, count: Option<u64>) -> Option<bool> {
    let list = spotify_embed_list(html)?;
    let said: Vec<Option<bool>> = list.iter().map(|track| track["isExplicit"].as_bool()).collect();
    if said.contains(&Some(true)) {
        return Some(true);
    }
    (!said.is_empty() && count == u64::try_from(said.len()).ok() && !said.contains(&None)).then_some(false)
}

/// YouTube's oEmbed: "Artist - Song (Official Video)" by "ArtistVEVO", or "Song" by "Artist - Topic".
#[must_use]
pub fn youtube(answer: &Value) -> Option<Song> {
    // "hqdefault" has bars above and below; "mqdefault" is the bare frame, whose centre is the cover on a song's own video.
    let artwork = filled(answer.text("thumbnail_url").replace("/hqdefault.", "/mqdefault."));
    Some(Song { artwork, ..linked(&answer.text("title"), &answer.text("author_name"))? })
}

/// What kind of video YouTube Music says an answer is about: ATV, a song; OMV, an official video; UGC, someone's upload.
pub(crate) fn music_video_type(answer: &Value) -> Option<String> {
    let kind = answer.search(&mut |value| value["musicVideoType"].as_str())?;
    kind.strip_prefix("MUSIC_VIDEO_TYPE_").map(str::to_string)
}

/// A video in YouTube Music's answer for it. A song, or a label's official video, is named as its artist's channel names it,
/// "プラスティック・ラブ - Plastic Love" by Mariya Takeuchi, with a song's length; anyone else's upload is read from its title, as a
/// YouTube link's is.
pub(crate) fn youtube_music_video(answer: &Value, id: &str) -> Option<Song> {
    let playing = answer.search(&mut |value| Some(&value["playlistPanelVideoRenderer"]).filter(|video| video["videoId"] == id))?;
    let title = filled(playing.runs("title"))?;
    let by = playing.runs("longBylineText");
    let channel = trim(by.split_once(" • ").map_or(by.as_str(), |(channel, _)| channel));
    let kind = music_video_type(playing);
    let is_song = kind.as_deref() == Some("ATV");
    let is_official = is_song || kind.as_deref() == Some("OMV");
    let named = if is_official { linked(&title, &format!("{channel} - Topic")) } else { linked(&title, channel) }?;
    let artwork = playing["thumbnail"]["thumbnails"].as_array().and_then(|sizes| filled(sizes.last()?.text("url")));
    let length_ms = if is_song { clock_ms(&playing.runs("lengthText")) } else { None };
    Some(Song { artwork, length_ms, ..named })
}

/// How long "3:45" or "1:02:03" is, as a clock shows a song's length, in any script's digits.
#[must_use]
pub fn clock_ms(text: &str) -> Option<u64> {
    let plain = |letter: char| short_digit_value(letter).and_then(|digit| char::from_digit(digit, 10)).unwrap_or(letter);
    let text: String = text.chars().map(plain).collect();
    let parts: Vec<u32> = text.split(':').map(str::parse).collect::<Result<_, _>>().ok()?;
    matches!(parts.len(), 2..=3).then(|| parts.iter().fold(0, |total, part| total * 60 + u64::from(*part)) * 1000)
}

/// An album's or an artist's page on YouTube Music, by its header: an album's title, artist and cover, and its songs below; an
/// artist's name.
pub(crate) fn youtube_music_page(answer: &Value, item: ItemType) -> Option<Song> {
    let header =
        |names: [&str; 2]| answer.search(&mut |value| names.into_iter().map(|name| &value[name]).find(|header| header.is_object()));
    let header = header(["musicResponsiveHeaderRenderer", "musicDetailHeaderRenderer"])
        .or_else(|| header(["musicImmersiveHeaderRenderer", "musicVisualHeaderRenderer"]))?;
    let title = header.runs("title");
    let title = Some(trim(&title)).filter(|title| !title.is_empty())?;
    if item == ItemType::Artist {
        return Some(Song::of(item, title, ""));
    }
    let artist = header.runs("straplineTextOne");
    let artist = trim(&artist);
    let cover = header.search(&mut |value| value["thumbnails"].as_array().and_then(|sizes| sizes.last()));
    let mut album = Song::of(ItemType::Album, title, artist);
    album.artwork = cover.and_then(|cover| filled(cover.text("url")));
    let mut rows = Vec::new();
    each_object(answer, &mut |value| {
        let row = &value["musicResponsiveListItemRenderer"];
        let [name, by] = [0, 1].map(|at| row["flexColumns"][at]["musicResponsiveListItemFlexColumnRenderer"].runs("text"));
        if !trim(&name).is_empty() {
            rows.push((name, by));
        }
        row.is_object()
    });
    // A song of a collection has its own artist beside its name, where one of the album's artist can say nothing.
    let credit = |by: &str| Some(trim(by)).filter(|by| !by.is_empty()).unwrap_or(artist).to_string();
    album.tracks = list_of(rows.iter().map(|(name, by)| Song::new(trim(name), &credit(by))));
    Some(album)
}

/// Shows each object of an answer to `take`, in order, and what's in those it doesn't take.
fn each_object(value: &Value, take: &mut dyn FnMut(&Value) -> bool) {
    match value {
        Value::Object(object) if !take(value) => object.values().for_each(|value| each_object(value, take)),
        Value::Array(list) => list.iter().for_each(|value| each_object(value, take)),
        _ => {}
    }
}

/// A YouTube playlist's page: its name, its picture and, in the page's own data, its first videos, each read as a single
/// video's title and channel are.
#[must_use]
pub fn youtube_playlist(html: &str) -> Option<Song> {
    let tags = open_graph(html);
    let mut list = Song::of(ItemType::Playlist, &tag(&tags, "og:title")?, "");
    list.artwork = tag(&tags, "og:image");
    // It's up to the bracket that ends it.
    let data = YOUTUBE_DATA.first_in(html).and_then(|data| json::read(&format!("{data}}}"))).unwrap_or_default();
    each_object(&data, &mut |value| {
        let shown = &value["lockupViewModel"];
        if shown["contentType"] != "LOCKUP_CONTENT_TYPE_VIDEO" {
            return false;
        }
        let said = &shown["metadata"]["lockupMetadataViewModel"];
        let channel = said["metadata"]["contentMetadataViewModel"]["metadataRows"][0]["metadataParts"][0]["text"].text("content");
        let id = filled(shown.text("contentId"));
        list.tracks.extend(linked(&said["title"].text("content"), &channel).map(|song| Song {
            artwork: id.as_ref().map(|id| format!("https://i.ytimg.com/vi/{id}/mqdefault.jpg")),
            url: id.as_ref().map(|id| format!("https://www.youtube.com/watch?v={id}")),
            ..song
        }));
        true
    });
    Some(list)
}

/// What iTunes' lookup answers for a song, an album or an artist.
#[must_use]
pub fn apple_music(answer: &Value, item: ItemType) -> Option<Song> {
    let results = answer["results"].as_array()?;
    let result = results.first().filter(|result| result.is_object())?;
    // The lookup offers small sizes only, but the image server draws any size the path asks for.
    let artwork = filled(result.text("artworkUrl100").replace("/100x100bb.", "/600x600bb."));
    let artist = result.text("artistName");
    match item {
        ItemType::Track => return Some(Song { artwork, ..apple_track(result)? }),
        ItemType::Artist | ItemType::Playlist => return filled(artist).map(|name| Song::of(item, &name, "")),
        ItemType::Album => {}
    }
    // Apple names a single or an EP so, and calls each an album.
    let name = result.text("collectionName");
    let title = name.strip_suffix(" - Single").unwrap_or(&name);
    let title = title.strip_suffix(" - EP").unwrap_or(title);
    let kinds = [(" - Single", "single"), (" - EP", "ep")];
    let kind = kinds.into_iter().find(|(end, _)| name.ends_with(end)).map_or("album", |(_, kind)| kind);
    let album = result.filled("collectionName");
    // An album's songs follow it.
    let tracks = results[1..].iter().filter(|song| song["wrapperType"] == "track").filter_map(|song| {
        let track = apple_track(song)?;
        Some(Song {
            url: song.filled("trackViewUrl").map(str::to_string),
            album: track.album.clone().or_else(|| album.map(str::to_string)),
            ..track
        })
    });
    Some(Song {
        artwork,
        tracks: list_of(tracks),
        explicit: apple_explicitness(&result.text("collectionExplicitness")),
        release_type: Some(kind.to_string()),
        ..Song::of(item, &filled(title.to_string())?, &artist)
    })
}

fn apple_track(song: &Value) -> Option<Song> {
    let track = Song::new(&filled(song.text("trackName"))?, &song.text("artistName"));
    let album = song.filled("collectionName").map(str::to_string);
    Some(Song { length_ms: song.positive("trackTimeMillis"), album, ..track })
}

/// Apple's word for an edition: the explicit one, or a clean one, edited or never explicit.
pub(crate) fn apple_explicitness(said: &str) -> Option<bool> {
    match said {
        "explicit" => Some(true),
        "cleaned" | "notExplicit" => Some(false),
        _ => None,
    }
}

/// An Apple Music playlist's page is titled "Name on Apple Music", and lists its songs in the page's own data, each with a
/// title, its artists and "song" as its kind.
#[must_use]
pub fn apple_playlist(html: &str) -> Option<Song> {
    let tags = open_graph(html);
    let said = tags.get("og:title")?;
    let title = trim(said.strip_suffix(" on Apple Music").unwrap_or(said));
    let mut list = Song::of(ItemType::Playlist, Some(title).filter(|title| !title.is_empty())?, "");
    list.artwork = tag(&tags, "og:image");
    let data = APPLE_DATA.first_in(html).and_then(json::read).unwrap_or_default();
    each_object(&data, &mut |value| {
        let about = &value["contentDescriptor"];
        let Some(title) = filled(value.text("title")).filter(|_| about["kind"] == "song") else { return false };
        // The link after a song's artist can name its album.
        let album = value
            .objects("tertiaryLinks")
            .find_map(|link| link.filled("title").filter(|_| link["segue"]["destination"]["contentDescriptor"]["kind"] == "album"));
        list.tracks.push(Song {
            // The cover's address has its size left for the app to fill in.
            artwork: filled(value["artwork"]["dictionary"].text("url").replace("{w}x{h}bb.{f}", "300x300bb.jpg")),
            url: about.filled("url").map(str::to_string),
            length_ms: value.positive("duration"),
            album: album.map(str::to_string),
            ..Song::new(&title, &value.text("artistName"))
        });
        true
    });
    Some(list)
}

/// Deezer's API's answer. An error comes back with HTTP's 200, see [`deezer_error`].
#[must_use]
pub fn deezer(answer: &Value, item: ItemType) -> Option<Song> {
    if answer.get("error").is_some() {
        return None;
    }
    let title = Some(deezer_title(answer)).filter(|title| !title.is_empty()).unwrap_or_else(|| answer.text("name"));
    let title = filled(title)?;
    let (is_song, is_album) = (item == ItemType::Track, item == ItemType::Album);
    // Albums have a cover, and artists and playlists a picture; a song uses its album's cover. The 500px size is sharp at the
    // biggest cover Crosstune shows.
    let album = &answer["album"];
    let covers = [answer.text("cover_big"), answer.text("picture_big"), album.text("cover_big")];
    let album_name = is_album.then_some(title.as_str());
    let tracks = list_of(answer["tracks"].objects("data").filter_map(|track| deezer_track(track, album_name)));
    let listed = u64::try_from(tracks.len()).unwrap_or(u64::MAX);
    let mut found = Song::of(item, &title, "");
    found.artwork = covers.into_iter().find(|cover| !cover.is_empty()).and_then(filled);
    found.track_count = answer.positive("nb_tracks").filter(|count| *count > listed);
    found.tracks = tracks;
    if is_song || is_album {
        found.artist = answer["artist"].text("name");
        found.explicit = answer["explicit_lyrics"].as_bool();
    }
    if is_song {
        found.length_ms = answer.seconds("duration");
        found.album = album.filled("title").map(str::to_string);
        found.isrc = deezer_code(answer, "isrc");
    }
    if is_album {
        found.upc = deezer_code(answer, "upc");
        found.release_type = release_type(&answer.text("record_type"));
    }
    Some(found)
}

fn deezer_track(track: &Value, album_name: Option<&str>) -> Option<Song> {
    let album = &track["album"];
    let linked = || track.positive("id").map(|id| format!("https://www.deezer.com/track/{id}"));
    Some(Song {
        // The 250px size: sharp in a list.
        artwork: album.filled("cover_medium").map(str::to_string),
        url: track.filled("link").map(str::to_string).or_else(linked),
        length_ms: track.seconds("duration"),
        album: album.filled("title").or(album_name).map(str::to_string),
        explicit: track["explicit_lyrics"].as_bool(),
        isrc: deezer_code(track, "isrc"),
        ..Song::new(&filled(deezer_title(track))?, &track["artist"].text("name"))
    })
}

fn deezer_code(answer: &Value, key: &str) -> Option<String> {
    answer.filled(key).map(|code| trim(code).to_string())
}

/// A Deezer song's name with its version in brackets, as other services write it: Deezer joins them with a space, "Matador
/// Remasterizado 2008", which reads as one name.
pub(crate) fn deezer_title(song: &Value) -> String {
    let (title, name, version) = (song.text("title"), song.text("title_short"), song.text("title_version"));
    let version = trim(&version);
    let is_joined = !version.is_empty() && !version.starts_with(['(', '[']) && title == format!("{name} {version}");
    if is_joined { format!("{name} ({version})") } else { title }
}

/// The error in an answer of Deezer's API, <https://developers.deezer.com/api/errors>.
pub(crate) fn deezer_error(answer: &Value) -> Option<Failure> {
    let error = Some(&answer["error"]).filter(|error| error.is_object())?;
    Some(match error.whole("code") {
        Some(4) => Failure::RateLimited,
        Some(700) => Failure::ServiceUnavailable,
        Some(800) => Failure::NotFound,
        _ => Failure::MetadataUnavailable,
    })
}

/// Audiomack's oEmbed: the item's name, its artist and its cover.
#[must_use]
pub fn audiomack(answer: &Value, item: ItemType) -> Option<Song> {
    let artist = if item == ItemType::Playlist { String::new() } else { answer.text("author_name") };
    let named = Song::of(item, &filled(answer.text("title"))?, &artist);
    Some(Song { artwork: filled(answer.text("thumbnail_url")), ..named })
}

/// TIDAL's pages are titled "Name by Artist on TIDAL" or "Name on TIDAL".
#[must_use]
pub fn tidal(html: &str, item: ItemType) -> Option<Song> {
    let said = without_entities(TITLE.first_in(html)?);
    let title = TIDAL_SUFFIX.replaced(trim(&said), "");
    let title = Some(trim(&title)).filter(|title| !title.is_empty())?;
    // Only songs and albums name an artist; "Death by Stereo" is an artist, not "Death" by "Stereo".
    let names_artist = matches!(item, ItemType::Track | ItemType::Album);
    let named = if names_artist { split_by(title, " by ", item) } else { Song::of(item, title, "") };
    Some(Song { artwork: tag(&open_graph(html), "og:image"), ..named })
}

/// SoundCloud's oEmbed: tracks and sets are "Name by Artist", and artists just the name.
#[must_use]
pub fn soundcloud(answer: &Value, item: ItemType) -> Option<Song> {
    let (said, author) = (answer.text("title"), answer.text("author_name"));
    let (title, author) = (trim(&said), trim(&author));
    if title.is_empty() {
        return None;
    }
    let named = if item == ItemType::Artist {
        Song::of(item, if author.is_empty() { title } else { author }, "")
    } else {
        Song::of(item, title.strip_suffix(&format!(" by {author}")).unwrap_or(title), author)
    };
    Some(Song { artwork: filled(answer.text("thumbnail_url")), ..named })
}

/// Bandcamp's pages are titled "Name, by Artist". An album's lists its songs, all by the album's artist, in its own data.
#[must_use]
pub fn bandcamp(html: &str, item: ItemType) -> Option<Song> {
    let tags = open_graph(html);
    let mut named = split_by(&tag(&tags, "og:title")?, ", by ", item);
    named.artwork = tag(&tags, "og:image");
    if item == ItemType::Album {
        let album = BANDCAMP_DATA.first_in(html).and_then(json::read).unwrap_or_default();
        let artist = album["byArtist"].text("name");
        let names = album["track"].objects("itemListElement").filter_map(|song| filled(song["item"].text("name")));
        named.tracks = list_of(names.map(|name| Song::new(&name, &artist)));
    }
    Some(named)
}

#[cfg(test)]
mod recorded;

#[cfg(test)]
mod tests {
    use super::*;
    use serde_json::json;

    #[test]
    fn a_page_writes_some_letters_by_name() {
        assert_eq!(without_entities("&amp;&lt;&GT;&quot;&Apos;&nbsp;|&#233;&#XE9;"), "&<>\"' |éé");
        assert_eq!(without_entities("&eacute; &amp &; &#1114112; &#99999999999;"), "&eacute; &amp &; &#1114112; &#99999999999;");
        // A letter as the two halves UTF-16 has of it, and one alone.
        assert_eq!(without_entities("&#55356;&#xDFB5; &#55356;"), "🎵 \u{fffd}");
    }

    #[test]
    fn a_collections_songs_have_their_own_artists() {
        let column = |text: &str| json!({"musicResponsiveListItemFlexColumnRenderer": {"text": {"runs": [{"text": text}]}}});
        let row = |columns: &[&str]| json!({"musicResponsiveListItemRenderer": {"flexColumns": columns.iter().map(|text| column(text)).collect::<Vec<Value>>()}});
        let header = json!({"title": {"runs": [{"text": "Film"}]}, "straplineTextOne": {"runs": [{"text": "Various Artists"}]}});
        let rows = [row(&["One", "Band", "9 plays"]), row(&["Two", " ", "9 plays"]), row(&["Three"]), row(&["", "Band"])];
        let page = json!({"header": {"musicResponsiveHeaderRenderer": header}, "rows": rows});
        let songs = youtube_music_page(&page, ItemType::Album)
            .map(|album| album.tracks.into_iter().map(|song| (song.title, song.artist)).collect());
        let expected = [("One", "Band"), ("Two", "Various Artists"), ("Three", "Various Artists")];
        assert_eq!(songs, Some(expected.map(|(title, artist)| (title.to_string(), artist.to_string())).to_vec()));
    }

    #[test]
    fn a_videos_song_is_named_by_its_title_and_channel() {
        let answer =
            json!({"title": "Band - Song (8D Audio)", "author_name": "Label", "thumbnail_url": "https://i.ytimg.com/vi/v1/hqdefault.jpg"});
        let artwork = Some("https://i.ytimg.com/vi/v1/mqdefault.jpg".to_string());
        assert_eq!(youtube(&answer), Some(Song { artwork, ..Song::new("Song (8D)", "Band") }));
        // YouTube Music's own song, or a label's official video, has its artist's name beside it, and an upload whoever's it is.
        for (kind, title, artist, length_ms) in
            [("ATV", "One - Two", "Band", Some(185_000)), ("OMV", "One - Two", "Band", None), ("UGC", "Two", "One", None)]
        {
            let runs = |text: &str| json!({"runs": [{"text": text}]});
            let video = json!({"playlistPanelVideoRenderer": {"videoId": "v1", "title": runs("One - Two"), "longBylineText": runs("Band • 9 views"),
                "lengthText": runs("3:05"), "navigationEndpoint": {"musicVideoType": format!("MUSIC_VIDEO_TYPE_{kind}")},
                "thumbnail": {"thumbnails": [{"url": "small"}, {"url": "large"}]}}});
            let song = Song { artwork: Some("large".to_string()), length_ms, ..Song::new(title, artist) };
            assert_eq!(youtube_music_video(&video, "v1"), Some(song), "{kind}");
            assert_eq!(youtube_music_video(&video, "v2"), None);
        }
    }

    #[test]
    fn a_long_playlist_has_its_songs() {
        let video = |title: &str| {
            let said = json!({"title": {"content": title}, "metadata": {"contentMetadataViewModel": {"metadataRows": [{"metadataParts": [{"text": {"content": "Band"}}]}]}}});
            json!({"lockupViewModel": {"contentType": "LOCKUP_CONTENT_TYPE_VIDEO", "metadata": {"lockupMetadataViewModel": said}}})
        };
        let data = json!({"list": [video("First Song"), "};".repeat(1_500_000), video("Last Song")]});
        let page = |end: &str| format!(r#"<meta property="og:title" content="Mix"><script>var ytInitialData = {data}{end}"#);
        let songs = |end: &str| youtube_playlist(&page(end)).map(|list| list.tracks.into_iter().map(|song| song.title).collect::<Vec<_>>());
        assert_eq!(songs(";</script><script>var other = {};</script>"), Some(vec!["First Song".to_string(), "Last Song".to_string()]));
        assert_eq!(songs("</script>"), Some(Vec::new()));
    }

    #[test]
    fn a_songs_cover_is_the_one_nearest_the_size_its_shown() {
        let source = |width: i64| json!({"width": width, "url": format!("https://covers.example/{width}.jpg")});
        let covers = |widths: &[i64]| {
            let sources: Vec<Value> = widths.iter().map(|&width| source(width)).collect();
            let song = json!({"itemV2": {"data": {"uri": "spotify:track:1", "albumOfTrack": {"coverArt": {"sources": sources}}}}});
            let state = json!({"entities": {"items": {"spotify:playlist:1": {"content": {"items": [song]}}}}});
            let state = BASE64_STANDARD.encode(state.to_string());
            spotify_covers(&format!(r#"<script id="initialState" type="text/plain">{state}</script>"#)).into_values().next()
        };
        assert_eq!(covers(&[64, 640, 300]).as_deref(), Some("https://covers.example/300.jpg"));
        assert_eq!(covers(&[i64::MIN, 640, i64::MAX]).as_deref(), Some("https://covers.example/640.jpg"));
    }

    #[test]
    fn a_spotify_page_counts_in_any_scripts_digits() {
        let page = |said: &str| {
            let html = format!(
                r#"<meta property="og:title" content="Song"/><meta name="music:duration" content="{said}"/><meta name="music:song_count" content="{said}"/>"#
            );
            let song = spotify(&html, ItemType::Track);
            (song.as_ref().and_then(|song| song.length_ms), song.and_then(|song| song.track_count), spotify_album_songs(&html))
        };
        assert_eq!(page("120"), (Some(120_000), Some(120), Some(120)));
        assert_eq!(page("١٢٠"), (Some(120_000), Some(120), Some(120)));
        assert_eq!(page("𝟙𝟚𝟘"), (None, None, None));
        assert_eq!(page("2147483647"), (Some(2_147_483_647_000), Some(2_147_483_647), Some(2_147_483_647)));
        assert_eq!(page("2147483648"), (Some(2_147_483_648_000), None, None));
        assert_eq!(page(&u64::MAX.to_string()), (None, None, None));
    }

    #[test]
    fn a_clock_is_read_in_any_scripts_digits() {
        for (text, length) in [
            ("3:45", Some(225_000)),
            ("1:02:03", Some(3_723_000)),
            ("٣:٤٥", Some(225_000)),
            ("३:४५", Some(225_000)),
            // Java reads no number from a digit it takes two characters for.
            ("𝟛:𝟜𝟝", None),
            ("45", None),
            ("1:2:3:4", None),
            ("3:4a", None),
            ("3:", None),
            ("", None),
        ] {
            assert_eq!(clock_ms(text), length, "{text}");
        }
    }
}
