//! Which recording of a song is playing, so different performances and video edits don't share words or corrections.

use crate::Song;
use crate::labels::initials;
use crate::links::{Input, Link, parse};
use crate::matcher::signs_alone;
use crate::pattern::{Pattern, caseless};
use crate::services::{ItemType, Service};
use crate::text::{filled, normalize};
use std::sync::LazyLock;

/// Android's local-library players whose media sessions may supply only an opaque ID rather than a file or content URI.
const LOCAL_PLAYERS: [&str; 36] = [
    "ch.blinkenlights.android.vanilla",      // Vanilla Music
    "chr_56.phonograph_plus",                // Phonograph Plus
    "code.name.monkey.retromusic",           // Retro Music
    "com.Project100Pi.themusicplayer",       // Pi Music Player
    "com.aimp.player",                       // AIMP
    "com.android.music",                     // AOSP Music
    "com.foobar2000.foobar2000",             // foobar2000
    "com.frolo.muse",                        // Frolomuse
    "com.jetappfactory.jetaudio",            // jetAudio
    "com.jetappfactory.jetaudioplus",        // jetAudio+
    "com.jrtstudio.AnotherMusicPlayer",      // Rocket Player
    "com.kabouzeid.gramophone",              // Phonograph
    "com.kodarkooperativet.blackplayerex",   // BlackPlayer EX
    "com.kodarkooperativet.blackplayerfree", // BlackPlayer
    "com.mardous.booming",                   // Booming Music
    "com.maxmpz.audioplayer",                // Poweramp
    "com.neutroncode.mp",                    // Neutron Music Player
    "com.neutroncode.mpeval",                // Neutron Music Player (Eval)
    "com.piyush.music",                      // Oto Music
    "com.rhmsoft.pulsar",                    // Pulsar
    "com.rhmsoft.pulsar.pro",                // Pulsar Pro
    "com.sec.android.app.music",             // Samsung Music
    "com.shaiban.audioplayer.mplayer",       // Muzio Player
    "com.simplemobiletools.musicplayer",     // Simple Music Player
    "com.sonyericsson.music",                // Sony Music
    "com.tbig.playerpro",                    // PlayerPro
    "com.tbig.playerprotrial",               // PlayerPro Trial
    "gonemad.gmmp",                          // GoneMAD Music Player
    "in.krosbits.musicolet",                 // Musicolet
    "io.github.muntashirakon.Music",         // Metro
    "org.akanework.gramophone",              // Gramophone
    "org.fossify.musicplayer",               // Fossify Music Player
    "org.lineageos.eleven",                  // LineageOS Eleven
    "org.lineageos.twelve",                  // LineageOS Twelve
    "org.oxycblt.auxio",                     // Auxio
    "player.phonograph.plus",                // Phonograph Plus (Play)
];
const ALBUM: &str = "album:";

static PLURAL_INSTRUMENTAL: LazyLock<Pattern> = LazyLock::new(|| caseless(r"(?<=instrumental)s\b"));

/// Its name, then the recording the player or link names, the length and the instrumental album, each only when known. When none of
/// those tells two takes apart, the same title, artist and length and a player that names neither an album nor its own recording,
/// they share one key and what's kept under it: nothing better can be known about them.
#[must_use]
pub fn recording_key(song: &Song) -> String {
    let recording = song.recording_id.clone().or_else(|| track(song).map(|link| format!("{}:{}", link.service.key(), link.id)));
    let length = song.length_ms.filter(|ms| *ms > 0).map(|ms| ms.to_string());
    [Some(name_key(song)), recording, length, album_key(song)].into_iter().flatten().collect::<Vec<String>>().join("\0")
}

/// The song's name in a key, whichever recording of it. The signs of a name that's nothing else come first: "♪" isn't "★".
pub(super) fn name_key(song: &Song) -> String {
    let (title, artist) = (&song.title, &song.artist);
    format!("{}{}{}\0{}", signs_alone(title), signs_alone(artist), normalize(title), normalize(artist))
}

fn track(song: &Song) -> Option<Link> {
    match parse(song.url.as_deref()?)? {
        Input::Link(link) => Some(link).filter(|link| link.item == ItemType::Track),
        _ => None,
    }
}

/// YouTube's exact video, when the link is known. A search match isn't the playing video.
pub(super) fn youtube_id(song: &Song) -> Option<String> {
    track(song).filter(|link| matches!(link.service, Service::Youtube | Service::YoutubeMusic)).map(|link| link.id)
}

/// A file's address, or the media session of a local-library player that may supply only an opaque ID.
pub(super) fn is_local_file(song: &Song) -> bool {
    let is_file = |address: &str| {
        let address = address.to_lowercase();
        address.starts_with('/') && !address.starts_with("//") || address.starts_with("file://") || address.starts_with("content://")
    };
    if let Some(url) = song.url.clone().and_then(filled) {
        return is_file(&url);
    }
    let (app, id) = match &song.recording_id {
        Some(recording) => recording.split_once(':').unwrap_or((recording, "")),
        None => (song.played_by.as_deref().unwrap_or_default(), ""),
    };
    LOCAL_PLAYERS.contains(&app) || is_file(id)
}

/// The name a song's initials make, for a file whose name spells them out.
pub(super) fn initials_of_file(song: &Song) -> Option<String> {
    is_local_file(song).then(|| initials(&song.title, &song.artist)).flatten()
}

/// The length a key says, ahead of the album it may end with.
pub(super) fn length_in(key: &str) -> Option<u64> {
    key.split('\0').skip(2).filter(|part| !part.starts_with(ALBUM)).last()?.parse().ok()
}

/// Words from another take can only be borrowed offline within the same instrumental album, or with none known for either.
pub(super) fn has_same_instrumental_album(key: &str, song: &Song) -> bool {
    let kept = key.rsplit('\0').next().filter(|last| last.starts_with(ALBUM));
    kept == album_key(song).as_deref()
}

/// Whether both name one album, as "Album (Instrumental)" and "Album (Instrumentals)" do.
pub(super) fn is_same_album(one: &str, other: &str) -> bool {
    album_name(one) == album_name(other)
}

fn album_name(album: &str) -> String {
    normalize(&PLURAL_INSTRUMENTAL.replaced(album, ""))
}

/// The album of a song without a voice, or none for one that's sung as far as its album tells.
pub(super) fn album_key(song: &Song) -> Option<String> {
    song.instrumental_album().map(|album| format!("{ALBUM}{}", album_name(album)))
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn a_key_names_the_recording_only_by_a_link_to_a_song() {
        let key = |url: &str| recording_key(&Song { url: Some(url.to_string()), ..Song::new("Sóng", "Band") });
        assert_eq!(key("https://www.youtube.com/watch?v=dQw4w9WgXcQ"), "song\0band\0YOUTUBE:dQw4w9WgXcQ");
        assert_eq!(key("https://open.spotify.com/album/4aawyAB9vmqN3uQ7FjRGTy"), "song\0band");
        assert_eq!(key("just some words"), "song\0band");
        // Where a short link leads isn't known here.
        assert_eq!(key("https://spotify.link/abcDEF"), "song\0band");
    }

    #[test]
    fn a_key_says_how_long_its_recording_is() {
        let song = Song { length_ms: Some(200_000), ..Song::new("1999", "311") };
        let on = |album: &str| Song { album: Some(album.to_string()), ..song.clone() };
        let link = Some("https://www.youtube.com/watch?v=dQw4w9WgXcQ".to_string());
        for (song, length) in [
            (song.clone(), Some(200_000)),
            (Song { url: link.clone(), ..song.clone() }, Some(200_000)),
            (on("Hits (Instrumental)"), Some(200_000)),
            (Song { length_ms: None, ..song.clone() }, None),
            (Song { length_ms: None, ..on("Hits (Instrumental)") }, None),
            (Song { length_ms: None, url: link, ..song.clone() }, None),
        ] {
            assert_eq!(length_in(&recording_key(&song)), length, "{song:?}");
        }
    }
}
