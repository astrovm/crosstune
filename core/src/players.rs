//! The song a player or a browser says it plays, and what it says when it names none.

use crate::Song;
use crate::names::word_set;
use crate::notes::Notes;
use crate::pattern::{Pattern, caseless, pattern};
use crate::phone;
use crate::services::Service;
use crate::text::delimiters::DASHES;
use crate::text::{is_blank, is_digit, is_letter, is_line_break, trim};
use crate::videos::{self, TOPIC, names_no_artist};
use std::ops::Range;
use std::sync::LazyLock;

/// How Spotify titles a song's page in each language it has, with a music video and without, "%s" being the artist: "Song -
/// Song, Lyrics, and Music Video by Artist | Spotify". A browser playing the page names what it plays by that title.
const SPOTIFY_WORDINGS: [&str; 26] = [
    "Song, Lyrics, and Music Video by %s",
    "song and lyrics by %s",
    "Song, Lyrics und Musikvideo von %s",
    "Musik und Lyrics von %s",
    "canción, letra y vídeo musical de %s",
    "letra y música de %s",
    "Canción, letra y video musical de %s",
    "música y letra de %s",
    "Titre, paroles et vidéo de %s",
    "titre et paroles par %s",
    "Lagu, Lirik, dan Video Musik oleh %s",
    "lagu dan lirik oleh %s",
    "brano, testo e video musicale di %s",
    "musica e testo di %s",
    "%sの曲、歌詞、ミュージックビデオ",
    "曲・歌詞：%s",
    "%s의 곡, 가사 및 뮤직비디오",
    "%s의 곡 및 가사",
    "música, letra e videoclipe de %s",
    "música e letra de %s",
    "Şarkı, Şarkı Sözleri ve Müzik Videosu: %s",
    "müzik ve şarkı sözleri: %s",
    "Bài hát, lời bài hát và video nhạc của %s",
    "nhạc và lời của %s",
    "เพลง เนื้อเพลง และมิวสิกวิดีโอจาก %s",
    "เพลงและเนื้อเพลงจาก %s",
];
const ARABIC_WORDINGS: [&str; 2] = ["أغنية وكلمات وفيديو موسيقي من إبداعات %s", "موسيقى وكلمات %s"];
const SPOTIFY: &str = " | Spotify";
/// The dashes Spotify puts between a song and how it describes its page.
const PAGE_DASHES: [&str; 3] = [" - ", " – ", " ‑ "];

/// What every page's title ends with, so the wordings are only read for one.
static PAGE_END: LazyLock<Pattern> = LazyLock::new(|| caseless(&format!(r"{}\z", literal(SPOTIFY))));
static WORDINGS: LazyLock<Vec<Wording>> =
    LazyLock::new(|| SPOTIFY_WORDINGS.iter().chain(&ARABIC_WORDINGS).map(|wording| Wording::new(wording)).collect());

/// One wording, read in time in step with a title's length.
struct Wording {
    /// What it says before the artist, found by a look ahead, so one look along a line finds each place it starts.
    before: Pattern,
    after: Pattern,
}

fn literal(text: &str) -> String {
    text.chars().map(|letter| if r"\|()[]{}^$*+?.".contains(letter) { format!(r"\{letter}") } else { letter.to_string() }).collect()
}

impl Wording {
    fn new(wording: &str) -> Self {
        let (before, after) = wording.split_once("%s").unwrap_or((wording, ""));
        Self {
            before: caseless(&format!("(?=({}))", literal(before))),
            after: caseless(&format!(r"{}\z", literal(&format!("{after}{SPOTIFY}")))),
        }
    }

    /// Each place the wording and an artist after it can be in a page's title, its start and where the artist is.
    fn places(&self, title: &str) -> Vec<(usize, Range<usize>)> {
        if title.contains(is_line_break) {
            return Vec::new();
        }
        let Some(end) = self.after.find(title).map(|after| after.start) else { return Vec::new() };
        let starts = self.before.all_with_group(title).into_iter().map(|(at, said)| (at.start, at.start + said.len()..end));
        starts.filter(|(_, artist)| artist.start < artist.end).collect()
    }

    /// The song and the artist of a whole page's title. The song is all before the last dash or colon the wording follows, as
    /// a song's name may have one too.
    fn song_and_artist<'t>(&self, title: &'t str) -> Option<(&'t str, &'t str)> {
        self.places(title).into_iter().rev().find_map(|(at, artist)| {
            let song = PAGE_DASHES.iter().chain(&[": "]).find_map(|dash| title[..at].strip_suffix(dash))?;
            (!song.is_empty()).then(|| (song, &title[artist]))
        })
    }

    /// The artist of a title that is only the wording, as a page's title is once a player has cut it at its dash.
    fn artist<'t>(&self, title: &'t str) -> Option<&'t str> {
        self.places(title).into_iter().find(|&(at, _)| at == 0).map(|(_, artist)| &title[artist])
    }
}

/// Some languages' titles keep the dash and the bar off the line's end with a no-break space.
fn page_title(said: &str) -> String {
    trim(&said.chars().map(|letter| if phone::SPACE_SEPARATOR.contains(letter) { ' ' } else { letter }).collect::<String>()).to_string()
}

/// The song a Spotify page's title names, by no artist when it's worded in a way not known, rather than a wrong one.
fn spotify_page(said: &str) -> Option<Song> {
    let title = page_title(said);
    let page = title.strip_suffix(SPOTIFY)?;
    let known = WORDINGS.iter().find_map(|wording| wording.song_and_artist(&title));
    let (song, artist) = known.unwrap_or_else(|| (before_description(page), ""));
    // Arabic quotes the song.
    let song = trim(song);
    let quoted = song.strip_prefix('"').and_then(|song| song.strip_suffix('"'));
    Some(Song::new(trim(quoted.unwrap_or(song)), trim(artist)))
}

/// A page's title a player cut at its dash, so that the song is the artist and the title is only how Spotify describes the
/// page, "música, letra e videoclipe de Artist | Spotify" by "Song".
fn spotify_page_cut_at_its_dash(said: &str, song: &str) -> Option<Song> {
    let title = page_title(said);
    if !PAGE_END.is_in(&title) {
        return None;
    }
    // A whole title, song and all, is read as itself.
    if WORDINGS.iter().any(|wording| wording.song_and_artist(&title).is_some()) {
        return None;
    }
    let artist = trim(WORDINGS.iter().find_map(|wording| wording.artist(&title))?);
    let song = trim(song);
    (!song.is_empty() && !artist.is_empty()).then(|| Song::new(song, artist))
}

/// A page's song, before what it says it is: after the last dash, or else a colon.
fn before_description(page: &str) -> &str {
    let dash = PAGE_DASHES.iter().filter_map(|dash| page.rfind(dash)).max();
    dash.or_else(|| page.find(": ")).filter(|&at| at > 0).map_or(page, |at| &page[..at])
}

/// A video that says it's music, read as its song: "Artist - Song", "Artist「Song」", a tag like "(Official Video)", or a
/// "- Topic" or VEVO channel. Any other video is no song. Not `by_dash`, "Artist - Song" alone doesn't say it.
#[must_use]
pub fn music_video(said: &str, channel: &str, by_dash: bool) -> Option<Song> {
    let title = videos::without_blank_song(said);
    let line = videos::song_line(&title);
    spotify_page_cut_at_its_dash(line, channel)
        .or_else(|| spotify_page(line))
        .or_else(|| videos::video(&title, channel).filter(|_| videos::says_music(&title, channel, by_dash)))
}

/// The song a player names. One that names no artist, as Android's "<unknown>" for a file with none, or many, as a
/// compilation's "Various Artists", may name it in the title, "Artist - Song", as a video does. A title alone still
/// identifies what is playing, even if it cannot say who made it.
#[must_use]
pub fn player_song(said: &str, artist: &str) -> Option<Song> {
    said_by_player(said, artist, false)
}

/// A media session also uses the title for station captions and recording notes.
#[must_use]
pub fn session_song(said: &str, artist: &str) -> Option<Song> {
    said_by_player(said, artist, true)
}

/// The song a music site's page says it plays, as a browser reads it there; `service` is whose page it is, when that's known. None
/// for anything else: an ad, which names no artist, or a video that doesn't say it's music, so nobody's other videos are looked up.
#[must_use]
pub fn page_song(service: Option<Service>, said: &str, artist: &str, album: &str) -> Option<Song> {
    let album = Some(trim(album)).filter(|album| !album.is_empty());
    if trim(artist).is_empty() {
        return None;
    }
    let song = match service {
        Some(Service::Youtube) => music_video(said, artist, true),
        // An album says it's a release, named as it is. Without one these two play people's uploads too, all of them music.
        Some(Service::YoutubeMusic | Service::Soundcloud) if album.is_none() => videos::video(said, artist),
        _ => session_song(said, artist),
    }?;
    let is_named = !song.unnamed && [&song.title, &song.artist].iter().all(|name| !name.chars().all(is_blank));
    is_named.then(|| Song { album: album.map(str::to_string), ..song })
}

fn said_by_player(said: &str, artist: &str, session: bool) -> Option<Song> {
    let title = videos::without_blank_song(said);
    let known = spotify_page_cut_at_its_dash(videos::song_line(&title), artist).or_else(|| song_in_artist(&title, artist));
    let named = match known {
        Some(song) => song,
        None if names_no_artist(artist) => {
            let name = videos::without_audio_extension(&title);
            videos::read(&name, "", session && name == title)?
        }
        None => Song::new(&title, artist),
    };
    let title = without_player_separators(&named.title);
    let artist = if names_no_artist(&named.artist) { String::new() } else { named.artist };
    // A browser playing a bare file names it by its address, under its site, "example.com/song.mp3" by "example.com".
    let is_file = artist.contains('.') && title.strip_prefix(artist.as_str()).is_some_and(|rest| rest.starts_with('/'));
    (!title.chars().all(is_blank) && !is_file).then_some(Song { title, artist, ..named })
}

/// A player that names a song with a note alone, "♪", puts it all in the artist, "Song (From "Film") - Singer & Singer": a
/// title of marks alone names no song, so the song is before the artist's dash. A blank title is no song at all.
fn song_in_artist(title: &str, artist: &str) -> Option<Song> {
    let names_none = !title.chars().all(is_blank) && !title.contains(|letter| is_letter(letter) || is_digit(letter));
    names_none.then(|| credited_song(artist)).flatten()
}

/// The song and singers in an artist's place, "Song - Singer". A dash in a channel's name, "Singer - Topic", is none, nor is
/// one before a station's caption or a recording's note, "Song - Live 2024", which names no singer.
#[must_use]
pub fn credited_song(artist: &str) -> Option<Song> {
    // Trimmed, a spaced dash has a name on each side of it.
    let named = trim(artist);
    let dash = videos::spaced_separator(named)?;
    let (song, singers) = (trim(&named[..dash.start]), trim(&named[dash.end..]));
    (!named.ends_with(TOPIC) && !is_caption(song, singers)).then(|| Song::new(song, singers))
}

/// A radio app can leave the separator of its next empty field on the title, "Song - ".
fn without_player_separators(title: &str) -> String {
    let mut kept = title.to_string();
    while let Some(dash) = videos::dangling_dash(&kept, &DASHES) {
        kept.replace_range(dash, "");
    }
    kept
}

/// Whether the part after a dash is a recording's label or a radio's caption.
pub(crate) fn is_caption(prefix: &str, suffix: &str) -> bool {
    Notes::new(suffix).is_label() || is_broadcast_caption(prefix, suffix)
}

/// A station can put its format and airtime after its name, such as "Fake FM - Hits 24/7".
fn is_broadcast_caption(station: &str, caption: &str) -> bool {
    const HOURS: &str = "24/7";
    const FORMATS: [&str; 8] = ["hits", "music", "musica", "musique", "musik", "exitos", "noticias", "news"];
    const RADIO: [&str; 3] = ["am", "fm", "radio"];
    let Some(format) = caption.strip_suffix(HOURS).or_else(|| caption.strip_prefix(HOURS)) else { return false };
    let words = word_set(format);
    let says = |known: &[&str], word: &String| known.contains(&word.as_str());
    !words.is_empty() && words.iter().all(|word| says(&FORMATS, word)) && word_set(station).iter().any(|word| says(&RADIO, word))
}

static EXTENSION: LazyLock<Pattern> = LazyLock::new(|| pattern(r"\.[A-Za-z0-9]{2,4}$"));
/// Where a file is rather than what it is: "/storage/emulated/0/Music/…", "file:///…" or "content://…".
static PATH: LazyLock<Pattern> = LazyLock::new(|| pattern(r"^(?:/|[a-z]+://)"));
/// A title that names a file rather than a song: a recording a phone app named with its date, "AUD-20240101-WA0003".
static RECORDING: LazyLock<Pattern> = LazyLock::new(|| pattern(r"[A-Za-z]{2,10}[-_ ]\d{6}[A-Za-z0-9_-]*"));

/// Whether what a player says it plays names no song, so the song is named by listening instead: no title, or one with no one
/// named as its artist, as a radio station's or a file's, or a recording's file name or a file's path. A title with an artist
/// is always a song, and so is "Artist - Song" alone.
#[must_use]
pub fn names_no_song(title: &str, artist: &str) -> bool {
    // Read before it's split at a dash, which "AUD-20240101-WA0003" has.
    let bare = EXTENSION.replaced(trim(title), "");
    if names_no_artist(artist) && (RECORDING.is_all(&bare) || PATH.is_in(&bare)) {
        return true;
    }
    session_song(title, artist).is_none_or(|song| song.artist.chars().all(is_blank))
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::links::service_for;

    fn on(site: &str, said: &str, artist: &str, album: &str) -> Option<(String, String)> {
        let song = page_song(service_for(&format!("https://{site}/")), said, artist, album)?;
        assert_eq!(song.album.unwrap_or_default(), album);
        Some((song.title, song.artist))
    }

    fn named(title: &str, artist: &str) -> Option<(String, String)> {
        Some((title.to_string(), artist.to_string()))
    }

    #[test]
    fn a_music_sites_own_names_stay_as_they_are() {
        assert_eq!(on("open.spotify.com", "Song - Remastered 2011", "Band", ""), named("Song - Remastered 2011", "Band"));
        assert_eq!(on("www.deezer.com", "Top Of The World", "Carpenters", "Singles"), named("Top Of The World", "Carpenters"));
        // Its links aren't read, but its player is.
        assert_eq!(on("music.amazon.com", "Africa", "Toto", ""), named("Africa", "Toto"));
    }

    #[test]
    fn an_upload_is_read_from_its_title_and_a_release_is_not() {
        assert_eq!(on("music.youtube.com", "Song - Part 2", "Band", "An Album"), named("Song - Part 2", "Band"));
        assert_eq!(on("music.youtube.com", "Africa", "Toto", ""), named("Africa", "Toto"));
        assert_eq!(on("music.youtube.com", "Queen - Bohemian Rhapsody (Lyrics)", "7clouds", ""), named("Bohemian Rhapsody", "Queen"));
        assert_eq!(on("soundcloud.com", "Toto - Africa", "some uploader", ""), named("Africa", "Toto"));
        assert_eq!(on("soundcloud.com", "Toto - Africa", "Toto", "IV"), named("Toto - Africa", "Toto"));
    }

    #[test]
    fn a_video_on_youtube_is_a_song_when_it_says_it_is_music() {
        assert_eq!(on("www.youtube.com", "Toto - Africa (Official HD Video)", "TotoVEVO", ""), named("Africa", "Toto"));
        assert_eq!(on("www.youtube.com", "Africa", "Toto - Topic", ""), named("Africa", "Toto"));
        assert_eq!(on("m.youtube.com", "YOASOBI「アイドル」 Official Music Video", "Ayase / YOASOBI", ""), named("アイドル", "YOASOBI"));
        assert_eq!(on("www.youtube.com", "A New Approach To An Ancient Linux Terminal Problem", "Brodie Robertson", ""), None);
        assert_eq!(on("www.youtube.com", "My cat sleeping", "Someone", ""), None);
    }

    #[test]
    fn what_names_no_title_or_no_artist_is_no_song() {
        for (said, artist) in [("", "Band"), ("Advertisement", ""), ("Brand - Slogan", " "), ("  ", "  ")] {
            for site in ["open.spotify.com", "music.youtube.com", "www.youtube.com"] {
                assert_eq!(on(site, said, artist, ""), None, "{said} by {artist} on {site}");
            }
        }
        // Many artists name none, and the title may.
        assert_eq!(on("open.spotify.com", "Song", "Various Artists", ""), None);
        assert_eq!(on("open.spotify.com", "Band - Song", "Various Artists", ""), named("Song", "Band"));
        // Nor does a radio's name for its hours.
        assert_eq!(on("open.spotify.com", "Fake FM - Hits 24/7", "Various Artists", ""), None);
    }
}
