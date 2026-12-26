//! What the core reads in the titles and credits the app's tests name, against what the Android app reads in them:
//! `tests/answers/names.tsv.gz`, which the app's `CoreAnswersTest` holds the app to as well, so neither changes alone.

use super::artists::{artist_names, artists, first_artist, lead_artist};
use super::editions::without_guests;
use super::*;
use crate::recorded::{cell, compare, escaped, flag, flags, list, sorted};
use crate::takes::Take;
use crate::videos::{comparison_title, names_no_artist, video, without_file_number};
use crate::{labels, players, takes};

/// The least consonants the app's `soundsAlike` asks for unless told.
const FEWEST_SOUNDS: usize = 3;

fn answers(text: &str, next: &str) -> Vec<String> {
    let of = |answer: &str| cell(Some(answer), text);
    let (alone, on_channel) = (video(text, ""), video(text, &format!("{next} - Topic")));
    let title = |song: &Option<Song>| cell(song.as_ref().map(|song| song.title.as_str()), text);
    let artist = |song: &Option<Song>| cell(song.as_ref().map(|song| song.artist.as_str()), text);
    let (bare, lead) = (bare_title(text), lead_artist(text));
    let by = lead.clone().unwrap_or_default();
    let named = alone.clone().unwrap_or_default();
    let asked = [
        names(text, "", &Song::new(&bare, "")),
        names(text, "", &Song::new(&bare, &by)),
        names(text, &by, &named),
        names(text, next, &Song::new(next, text)),
        words_match(text, &named.title),
        words_match(text, &bare),
        same(text, &bare),
        same_artist(text, &by),
        same_artist(lead.as_deref().unwrap_or(next), text),
        same_artist(text, next),
        compatible_artists(text, &without_guests(text)),
        sounds_alike(&romaji(text), text, FEWEST_SOUNDS),
    ];
    let mut answers = vec![
        escaped(text),
        of(&without_edition_tag(text)),
        of(&without_video_tags(text)),
        of(&without_guests(text)),
        of(&bare),
        of(&normalize(text)),
        list(word_list(text)),
        list(sorted(artists(text))),
        list(artist_names(text)),
        cell(lead.as_deref(), text),
        cell(first_artist(text).as_deref(), text),
        title(&alone),
        artist(&alone),
        title(&on_channel),
        artist(&on_channel),
        of(&comparison_title(text)),
        of(without_file_number(text)),
        takes_named(takes::in_tags(text, false)),
        flag(names_no_artist(text)).to_string(),
        of(&romaji(text)),
        flags(&asked),
        of(&as_china_writes(text)),
    ];
    answers.extend(versions(text, next, &bare, &by, &named));
    answers.extend(player_answers(text, next));
    answers.extend(take_answers(text, next));
    answers.extend(together(text, next));
    answers.push(of(&without_featuring(text)));
    answers
}

/// Whether the text and the next one name the same, as titles, artists and credits.
fn together(text: &str, next: &str) -> [String; 2] {
    let said = [
        same(text, next),
        words_match(text, next),
        same_but_small_words(text, next),
        compatible_artists(text, next),
        same_version(text, next, ""),
        same_version(text, next, next),
        whole_title(text, next, false),
        whole_title(text, next, true),
        says_another_version(text, next, "", false),
        releases_of_one_song(&Song::new(text, ""), &Song::new(next, "")),
        releases_of_one_song(&Song::new("Song", text), &Song::new("Song (Live)", next)),
        names(text, "", &Song::new(next, "")),
        names(text, next, &Song::new(&bare_title(text), next)),
        names(&format!("{text} - {next}"), "", &Song::new(next, text)),
        sounds_alike(text, next, FEWEST_SOUNDS),
        lead_inside(next, text),
        same_version(text, next, text),
        says_instrumental(text, next),
        names(text, "Other Band", &Song::new(&bare_title(text), next)),
        names(text, next, &Song::new(&bare_title(text), "Other Band")),
        names(text, next, &Song::new(&bare_title(text), "")),
    ];
    [flags(&said), cell(labels::initials(text, next).as_deref(), text)]
}

fn takes_named(takes: impl IntoIterator<Item = Take>) -> String {
    list(sorted(takes.into_iter().map(|take| format!("{take:?}").to_lowercase())))
}

/// What the names of a song say of its version, its cover and its stores.
fn versions(text: &str, next: &str, bare: &str, lead: &str, alone: &Song) -> [String; 7] {
    let cover = cover_of(text);
    let said = [
        says_another_version(text, bare, "", true),
        says_another_version(text, next, lead, true),
        says_another_version(text, bare, "", false),
        many_songs(&Song::new(text, "")),
        many_songs(&Song::new(bare, next)),
        same_but_kanji(text, next),
        same_version(text, bare, ""),
        same_version(bare, text, ""),
        same_version(text, bare, text),
        same_version(&format!("{text} (Remix)"), &format!("{bare} Remix"), ""),
        says_instrumental(text, ""),
        says_instrumental(text, lead),
        says_instrumental(&format!("{text} (Instrumental)"), next),
        says_instrumental(&format!("{text} - Instrumental"), lead),
        sung_along(text, ""),
        sung_along("", text),
        album_of_instrumentals(text),
        could_match_part(text),
        whole_title(text, bare, false),
        whole_title(text, bare, true),
        whole_title(text, &alone.title, false),
        same_but_small_words(text, bare),
        same_but_small_words(&format!("{text} de la"), &format!("{text} the of")),
        releases_of_one_song(&Song::new(text, next), &Song::new(bare, "")),
        lead_inside(text, next),
    ];
    [
        cell(cover.as_ref().map(|cover| cover.title.as_str()), text),
        cell(cover.as_ref().and_then(|cover| cover.artist.as_deref()), text),
        list(title_names(text)),
        cell(Some(&with_guests(bare, text)), text),
        cell(home_store(text), text),
        list(stores_writing(text).into_iter().map(str::to_string)),
        flags(&said),
    ]
}

/// What a player, a browser or a label's video says it plays by the text.
fn player_answers(text: &str, next: &str) -> Vec<String> {
    let parts = labels::parts(text);
    let of = |answer: Option<String>| cell(answer.as_deref(), text);
    let songs = [
        players::music_video(text, "", true),
        players::music_video(text, next, false),
        players::player_song(text, ""),
        players::player_song(text, next),
        players::session_song(text, "<unknown>"),
        players::player_song("♪", text),
        players::credited_song(text),
    ];
    let artist = text.split_once(" - ").map_or(text, |(artist, _)| artist);
    let songs =
        songs.into_iter().map(|song| of(song.map(|song| format!("{}\u{1f}{}\u{1f}{}", song.title, song.artist, flag(song.unnamed)))));
    let labelled = [
        list(parts.iter().map(|part| (*part).to_string())),
        cell(Some(labels::without_video_note(text)), text),
        of(labels::video_file_names(text).map(|(artist, song)| format!("{artist}\u{1f}{song}"))),
        of(labels::initials(text, artist)),
        of(labels::song_in(text)),
        of(labels::song_of(&parts)),
        flags(&[players::names_no_song(text, ""), players::names_no_song(text, next), players::is_caption(next, text)]),
    ];
    songs.chain(labelled).collect()
}

/// What the text says of a recording's take, as a title, an album or a link.
fn take_answers(text: &str, next: &str) -> [String; 7] {
    let said = [
        takes::says_live(text),
        takes::names_only_live(text),
        takes::says_live_on_album(text),
        takes::live_at_end(text),
        takes::says_another_besides_live(text),
        takes::says_another_than_live(text),
        takes::names_unplugged_show(text, ""),
        takes::names_unplugged_show(&format!("{next}: {text}"), next),
        takes::names_disco(text),
        takes::requests_disco(text),
    ];
    [
        takes_named(takes::says_another(text)),
        takes_named(takes::in_tags_by(text, &[text, next, "Live Crew"], true)),
        takes_named(takes::album_versions(text)),
        takes_named(takes::loose(text)),
        list(sorted(takes::video_recording_notes(text))),
        cell(Some(&takes::without_disco_note(text)), text),
        flags(&said),
    ]
}

#[test]
fn every_title_reads_as_the_android_app_reads_it() -> std::io::Result<()> {
    compare("names", answers)
}
