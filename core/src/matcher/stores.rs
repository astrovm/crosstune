//! Apple Music, Deezer, Presto Music, SoundCloud, Audiomack, Qobuz and Bandcamp, each by its own search.

use super::Matcher;
use super::apple::{deezer_artist, deezer_length, kind_of};
use super::recordings::{as_the_store_has_it, is_named, is_on_its_unmarked_album, its_take_first, matches_on};
use super::same::{as_long_first, by_whole_credit, closest_first, is_as_long, is_by_the_artist, is_one_of_the_artists, matches};
use super::search::Search;
use crate::apis::soundcloud_track;
use crate::json::Json;
use crate::links::{Link, service_for};
use crate::names::{artists_of, band_name, lookup_artists, whole_artist, without_article, without_edition_tag};
use crate::page_parts::{PageParts, without_tags};
use crate::pages::{deezer_title, without_entities};
use crate::pattern::{Pattern, pattern};
use crate::presto::{album_artists, matches_album_artists};
use crate::services::{ItemType, SLASHES, Service, search_query};
use crate::text::{filled, is_digit, is_letter, is_space, normalize, trim};
use crate::web::{address, host, under};
use crate::web_access::{Request, Trouble};
use crate::{Song, kana};
use futures_util::future::{Either, select};
use serde_json::{Value, json};
use std::borrow::Cow;
use std::collections::BTreeSet;
use std::pin::pin;
use std::sync::LazyLock;
use unicode_normalization::UnicodeNormalization;

const BANDCAMP_SEARCH: &str = "https://bandcamp.com/api/bcsearch_public_api/1/autocomplete_elastic";
/// What an artist's own Bandcamp page name may add to their name.
const PAGE_SUFFIXES: [&str; 5] = ["", "music", "band", "official", "officialmusic"];

/// One song in Qobuz's search: its title and "artist • album", and the numbers of the song and its album.
static QOBUZ_ITEMS: LazyLock<PageParts> = LazyLock::new(|| PageParts::between(pattern(r#"<div class="ListItem">"#), pattern("</li>")));
static QOBUZ_TITLE: LazyLock<PageParts> =
    LazyLock::new(|| PageParts::of_tag(pattern(r#"class="ListItem__title""#), pattern(r#"</a>\s*+<p class="ListItem__artists">"#)));
static QOBUZ_TRACK: LazyLock<Pattern> = LazyLock::new(|| pattern(r"track&#x2F;(\d+)"));
static QOBUZ_ALBUM: LazyLock<Pattern> = LazyLock::new(|| pattern(r#"href="/[a-z]{2}-[a-z]{2}/album/[^"/]+/([A-Za-z0-9]+)""#));

/// A song on Apple Music, and how long it is there.
#[derive(Clone, Debug, PartialEq, Eq)]
pub struct Found {
    pub url: String,
    pub length_ms: Option<u64>,
}

/// An address, when it's a link to this service: an answer that has something else where its link goes has none.
pub(super) fn link_to(url: String, service: Service) -> Option<String> {
    (service_for(&url) == Some(service)).then_some(url)
}

/// What a radio's song title is compared by: accents don't count in Latin names, but a voiced kana and its unvoiced form spell
/// different words.
fn radio_title(title: &str) -> String {
    let mut key = String::new();
    let mut is_after_kana = false;
    // A full-width tilde would be read as a plain one. It's kept with the Japanese wave dash.
    let wide: String = without_edition_tag(title).replace('～', "〜").nfkc().collect();
    for letter in wide.nfd().collect::<String>().to_lowercase().chars() {
        if matches!(letter, '\u{3099}' | '\u{309a}') {
            key.push(letter);
            continue;
        }
        let is_long = is_after_kana && letter == '〜';
        if is_long {
            key.push('ー');
        } else if is_letter(letter) || is_digit(letter) {
            key.push(letter);
        }
        is_after_kana = is_long || is_letter(letter) && kana::is_kana(letter);
    }
    key
}

fn html_text(html: &str) -> String {
    let text = without_entities(&without_tags(html, " "));
    trim(&text.split(is_space).filter(|word| !word.is_empty()).collect::<Vec<_>>().join(" ")).to_string()
}

struct QobuzSong {
    title: String,
    artist: String,
    album: String,
    ids: [Option<String>; 2],
}

/// The title up to the first link's end that the credit follows, then the credit up to the end of its paragraph.
fn qobuz_song(html: &str) -> Option<QobuzSong> {
    let title = QOBUZ_TITLE.all_in(html).next()?;
    let (credit, _) = html[title.whole.end..].split_once("</p>")?;
    let credit = html_text(credit);
    let mut credits = credit.split('•').map(trim);
    let id = |ids: &Pattern| ids.all_with_group(html).first().map(|(_, id)| (*id).to_string());
    Some(QobuzSong {
        title: html_text(&html[title.between]),
        artist: credits.next().unwrap_or_default().to_string(),
        album: credits.next().unwrap_or_default().to_string(),
        ids: [id(&QOBUZ_TRACK), id(&QOBUZ_ALBUM)],
    })
}

/// Anyone can upload to Bandcamp under any artist name, so a fan's cover credited to "Rick Astley" would match. Real artists sit
/// on a page named after them, like catpower.bandcamp.com, or with a usual suffix, like catpowermusic. A whole name is
/// required: "sia" must not pass on asia.bandcamp.com. Anything else, as a label's page, is left to the search.
fn is_on_the_artists_page(song: &Song, credit: &str, page: &str) -> bool {
    let page = address(page).map(|url| normalize(host(&url).strip_suffix(".bandcamp.com").unwrap_or(host(&url)))).unwrap_or_default();
    // The whole credit counts too: "Lena&Linus" and "AC/DC" are on pages named for all of it. The name must be the song's own
    // credit's too: a "DC"'s song is on no "AC/DC" page.
    let theirs = artists_of(credit, band_name(&song.artist).as_deref());
    let is_named = |name: &str| {
        let name = normalize(name);
        !name.is_empty() && page.strip_prefix(&name).is_some_and(|suffix| PAGE_SUFFIXES.contains(&suffix))
    };
    // "The" only counts as an article when it is a word of its own: not in "Thelonious".
    let mut names =
        lookup_artists(&song.artist).into_iter().chain([song.artist.clone()]).filter(|name| theirs.contains(&whole_artist(name)));
    names.any(|name| is_named(&name) || is_named(&without_article(&name)))
}

/// What Deezer says of a song, an album or an artist it found.
pub(super) fn read_on_deezer(found: &Value) -> Song {
    let name = Some(deezer_title(found)).filter(|title| !title.is_empty()).unwrap_or_else(|| found.text("name"));
    let artist = if found["artist"].is_object() { deezer_artist(found) } else { name.clone() };
    Song { album: Some(found["album"].text("title")), length_ms: deezer_length(found), ..Song::new(&name, &artist) }
}

/// What's asked for, by the name Deezer has for its album, and which of what it found may be that.
pub(super) fn as_deezer_has_it<'s, 'f>(song: &'s Song, found: Vec<&'f Value>) -> (Cow<'s, Song>, Vec<&'f Value>) {
    as_the_store_has_it(song, found, |found| read_on_deezer(found))
}

/// What `is_it` says is the song, of what Deezer found. When none is as long, also the song on the link's live album that Deezer
/// doesn't say is live.
pub(super) fn those_on_deezer<'f>(song: &Song, found: Vec<&'f Value>, is_it: impl Fn(&Song) -> bool) -> Vec<&'f Value> {
    let found: Vec<(&Value, Song)> = found.into_iter().map(|found| (found, read_on_deezer(found))).collect();
    let those = |is_it: &dyn Fn(&Song) -> bool| found.iter().filter(|(_, read)| is_it(read)).map(|(found, _)| *found).collect::<Vec<_>>();
    let mut named = those(&is_it);
    if !named.iter().any(|found| is_as_long(song, deezer_length(found))) {
        named.extend(those(&|found| is_on_its_unmarked_album(song, found)));
    }
    named
}

/// Whether something Deezer found is what's asked for.
pub(super) fn is_on_deezer(song: &Song, found: Vec<&Value>) -> bool {
    let (song, there) = as_deezer_has_it(song, found);
    !those_on_deezer(&song, there, |found| is_named(&song, found)).is_empty()
}

impl Search {
    /// A radio's song needs its own title check.
    pub(super) async fn on_apple_music(&self, song: &Song, is_on_radio: bool) -> Result<Option<Found>, Trouble> {
        let entity = kind_of(song.item, ["song", "album", "musicArtist"]);
        let name_key = kind_of(song.item, ["trackName", "collectionName", "artistName"]);
        let url_key = kind_of(song.item, ["trackViewUrl", "collectionViewUrl", "artistLinkUrl"]);
        let length = |found: &Value| Some(found.positive("trackTimeMillis").unwrap_or(0));
        let link = |found: &Value| link_to(found.text(url_key), Service::AppleMusic);
        let title = radio_title(&song.title);
        let read = |found: &Value| {
            // Apple marks some albums in their name, as "Name - Single", which the source doesn't.
            let name = found.text(name_key);
            let name = name.strip_suffix(" - Single").unwrap_or(&name);
            let name = name.strip_suffix(" - EP").unwrap_or(name);
            let (album, length_ms) = (Some(found.text("collectionName")), found.positive("trackTimeMillis"));
            Song { album, length_ms, ..Song::new(name, &found.text("artistName")) }
        };
        let found = self.search_apple(&search_query(song), entity, self.country.as_deref()).await?;
        let (song, mut found) = as_the_store_has_it(song, found, read);
        let song = &*song;
        found.retain(|found| {
            let found = read(found);
            if is_on_radio {
                radio_title(&found.title) == title && is_by_the_artist(song, &found.artist, found.length_ms)
            } else {
                is_named(song, &found)
            }
        });
        let opens = |found: &Value| is_as_long(song, length(found)) && link(found).is_some();
        let named = by_whole_credit(song, found, opens, |found| found.text("artistName"));
        // A player counts up to so much.
        let playable = |found: &Value| found.positive("trackTimeMillis").filter(|&length| i32::try_from(length).is_ok());
        let opened = |found: Value| Some(Found { url: link(&found)?, length_ms: playable(&found) });
        Ok(as_long_first(song, named, length).into_iter().find_map(opened))
    }

    pub(super) async fn on_deezer(&self, song: &Song, apple: Option<&Link>, last_call: u64) -> Result<Option<String>, Trouble> {
        let link = |found: &Value| link_to(found.text("link"), Service::Deezer);
        let found = self.by_name_on_deezer(song, |found| is_on_deezer(song, found.iter().collect())).await?;
        let (song, there) = as_deezer_has_it(song, found.iter().collect());
        let song = &*song;
        let named = by_whole_credit(
            song,
            those_on_deezer(song, there, |found| is_named(song, found)),
            |found| is_as_long(song, deezer_length(found)) && link(found).is_some(),
            |found| read_on_deezer(found).artist,
        );
        if song.item != ItemType::Album {
            return Ok(as_long_first(song, named, |found| deezer_length(found)).into_iter().find_map(link));
        }
        let (ranked, codes, preferred) = self.ranked_releases(song, named, &found, apple, last_call).await?;
        // Only a confirmed removal rules out a search hit. Deezer can still open an album without a barcode.
        let is_there = |found: &&&Value| found.positive("id").and_then(|id| codes.get(&id)).is_none_or(Option::is_some);
        Ok(preferred.into_iter().chain(ranked.iter().filter(is_there).copied()).find_map(link))
    }

    /// An album link must name the same edition and lead artist, and one release must fit those credits.
    pub(super) async fn on_presto(&self, song: &Song) -> Result<Option<String>, Trouble> {
        let title = normalize(&song.title);
        let Some(artists) = album_artists(&song.artist).filter(|_| !title.is_empty()) else { return Ok(None) };
        let Some(found) = self.apis.presto_albums(&search_query(song)).await? else { return Ok(None) };
        // A row without its title or credits can't be ruled out as another release of the same album.
        if found.iter().any(|row| row.filled("title").is_none() || row.filled("artists").is_none()) {
            return Ok(None);
        }
        let is_it = |row: &&Value| normalize(&row.text("title")) == title && matches_album_artists(&artists, &row.text("artists"));
        // A row with no code can still be a different release from one with a code.
        let codes: BTreeSet<Option<u64>> = found.iter().filter(is_it).map(|row| row.positive("prestoCode")).collect();
        let code = codes.first().copied().flatten().filter(|_| codes.len() == 1);
        Ok(code.map(|code| format!("https://streaming.prestomusic.com/album/{code}")))
    }

    /// Anyone can upload to SoundCloud under any name, so a song or album counts only when it's the artist's own, or a verified
    /// account's, and an artist only when verified.
    pub(super) async fn on_soundcloud(&self, song: &Song) -> Result<Option<String>, Trouble> {
        let kind = kind_of(song.item, ["tracks", "albums", "users"]);
        let found = self.apis.soundcloud_search(kind, &search_query(song)).await?;
        let link = |found: &Value| link_to(found.text("permalink_url"), Service::Soundcloud);
        if song.item == ItemType::Artist {
            let own = found.iter().find(|user| user.is("verified") && matches(song, &user.text("username"), "", None));
            return Ok(own.and_then(link));
        }
        let read = |found: &Value| {
            // SoundCloud gives milliseconds. Older uploads can omit the duration.
            let length = found.positive("duration");
            let is_track = song.item == ItemType::Track;
            if is_track && length.is_some() && !is_as_long(song, length) {
                return None;
            }
            let user = Some(&found["user"]).filter(|user| user.is_object())?;
            let uploader = user.text("username");
            if !user.is("verified") && !is_one_of_the_artists(song, &uploader) {
                return None;
            }
            let read = if is_track { soundcloud_track(found)? } else { Song::new(&found.text("title"), &uploader) };
            Some(Song { album: Some(found["publisher_metadata"].text("album_title")), length_ms: length, url: Some(link(found)?), ..read })
        };
        let (song, mut found) = as_the_store_has_it(song, found.iter().filter_map(read).collect(), Song::clone);
        let song = &*song;
        found.retain(|found| is_named(song, found));
        Ok(by_whole_credit(song, found, |_| true, |found| found.artist.clone()).into_iter().next().and_then(|found| found.url))
    }

    /// Like SoundCloud, anyone can upload to Audiomack, so only the artist's own or a verified account's upload counts.
    pub(super) async fn on_audiomack(&self, song: &Song) -> Result<Option<String>, Trouble> {
        let kind = kind_of(song.item, ["songs", "albums", "artists"]);
        let mut found = self.apis.audiomack_search(kind, &search_query(song)).await?;
        found.retain(|found| {
            if song.item == ItemType::Artist {
                return found["verified"] == "yes" && matches(song, &found.text("name"), "", None);
            }
            let uploader = &found["uploader"];
            // One that can't be played here is no use, as one kept from this country by its rights holder.
            matches_on(song, &found.text("title"), &found.text("album"), &found.text("artist"), None)
                && uploader.is_object()
                && (uploader["verified"] == "yes" || is_one_of_the_artists(song, &uploader.text("name")))
                && !found.is("geo_restricted")
        });
        let opens = |found: &Value| found.filled("url_slug").is_some() && found["uploader"].filled("url_slug").is_some();
        let found = its_take_first(song, closest_first(song, found, |found| found.text("title")), |found| Some(found.text("album")));
        let named = by_whole_credit(song, found, opens, |found| found.text("artist"));
        let page = |found: &Value| {
            let slug = filled(found.text("url_slug"))?;
            if song.item == ItemType::Artist {
                return Some(format!("https://audiomack.com/{slug}"));
            }
            Some(format!(
                "https://audiomack.com/{}/{}/{slug}",
                filled(found["uploader"].text("url_slug"))?,
                kind_of(song.item, ["song", "album", ""])
            ))
        };
        Ok(named.first().and_then(page))
    }

    /// Qobuz's API needs an account, but its store's search page lists each song with its album: enough for songs and albums.
    /// Its artists aren't told apart there, so they're left to the search. It answers only a phone's browser: anything else, a
    /// desktop browser too, gets a 403. The US has its own store; the rest share the UK's, but Japan's store names songs in
    /// Japanese, so they'd never match, and Latin America's stores and Portugal's list none.
    pub(super) async fn on_qobuz(&self, song: &Song) -> Result<Option<String>, Trouble> {
        self.in_qobuz_store(self.qobuz_stores()[0], song).await
    }

    /// The store asked, and the other.
    fn qobuz_stores(&self) -> [&'static str; 2] {
        if self.country.as_deref() == Some("US") { ["us-en", "gb-en"] } else { ["gb-en", "us-en"] }
    }

    async fn in_qobuz_store(&self, store: &str, song: &Song) -> Result<Option<String>, Trouble> {
        let asked = SLASHES.replaced(&search_query(song), " ");
        let url = under(&format!("https://www.qobuz.com/{store}/search/tracks"), trim(&asked));
        let page = self.apis.page(Request::get(url).like_a_phone()).await?.body;
        let at = usize::from(song.item != ItemType::Track);
        let is_it = |found: &QobuzSong| {
            found.ids[at].is_some()
                && matches_on(song, if at == 0 { &found.title } else { &found.album }, &found.album, &found.artist, None)
        };
        let found = QOBUZ_ITEMS.all_in(&page).filter_map(|item| qobuz_song(&page[item.whole])).filter(is_it).collect();
        let found = its_take_first(song, closest_first(song, found, |found| found.album.clone()), |found| Some(found.album.clone()));
        let named = by_whole_credit(song, found, |_| true, |found| found.artist.clone());
        let id = named.into_iter().next().and_then(|found| found.ids.into_iter().nth(at).flatten());
        Ok(id.map(|id| format!("https://play.qobuz.com/{}/{id}", song.item.path())))
    }

    /// Songs and albums only. An artist match would rest on the name alone, and anyone can register a page named after a famous
    /// artist, or share their name, so artists are left to the search.
    pub(super) async fn on_bandcamp(&self, song: &Song) -> Result<Option<String>, Trouble> {
        let kind = kind_of(song.item, ["t", "a", ""]);
        if kind.is_empty() {
            return Ok(None);
        }
        let asked = json!({"search_text": search_query(song), "search_filter": kind, "fan_id": null, "full_page": false});
        let found = self.post(BANDCAMP_SEARCH, &asked).await?;
        let credit = |found: &Value| Some(found.text("band_name")).filter(|name| !name.is_empty()).unwrap_or_else(|| found.text("name"));
        let link = |found: &Value| link_to(found.text("item_url_path"), Service::Bandcamp);
        let is_it = |found: &&Value| {
            matches_on(song, &found.text("name"), &found.text("album_name"), &credit(found), None)
                && is_on_the_artists_page(song, &credit(found), &found.text("item_url_root"))
        };
        let named = found["auto"].objects("results").filter(is_it).collect();
        let named = its_take_first(song, closest_first(song, named, |found| found.text("name")), |found| Some(found.text("album_name")));
        Ok(by_whole_credit(song, named, |found| link(found).is_some(), |found| credit(found)).first().and_then(|found| link(found)))
    }
}

impl Matcher {
    /// A radio's song on Apple Music, by its own title check and never by what's remembered.
    pub async fn radio_song(&self, song: &Song) -> Option<Found> {
        self.search.within(self.search.waits.search_ms, self.search.on_apple_music(song, true)).await?.ok()?
    }

    /// The number of a song in the Qobuz store that isn't asked first, when it isn't `link`'s: stores differ on about one song
    /// in four, Qobuz's app shows only a loading page for one the account can't play, and which store an account follows can't
    /// be told. None with no other, or no answer.
    ///
    /// One try that failed isn't evidence that the store has no song, so a second goes out at once; one that is only slow goes
    /// on, with a second beside it in case it's stuck. Whoever asks says when to give up.
    pub async fn other_qobuz_link(&self, song: &Song, link: &str) -> Option<String> {
        let search = &self.search;
        let ask = async || search.in_qobuz_store(search.qobuz_stores()[1], song).await.ok();
        let slow = search.outside.sleep(search.waits.search_ms);
        let first = pin!(ask());
        let first = match select(first, slow).await {
            Either::Left((Some(found), _)) => return found.filter(|url| url != link),
            Either::Left((None, _)) => None,
            Either::Right((_, first)) => Some(first),
        };
        let second = pin!(ask());
        let found = match first {
            None => second.await,
            Some(first) => match select(first, second).await {
                Either::Left((None, second)) => second.await,
                Either::Right((None, first)) => first.await,
                Either::Left((found, _)) | Either::Right((found, _)) => found,
            },
        };
        found.flatten().filter(|url| url != link)
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn the_song_of_a_live_album_is_found_where_deezer_doesnt_say_its_live() {
        const NONE: [usize; 0] = [];
        let link = Song { album: Some("Hits (Remastered) [Live]".to_string()), length_ms: Some(243_500), ..Song::new("Song", "Band") };
        let on = |title: &str, album: &str, seconds: u64| json!({"title": title, "artist": {"name": "Band"}, "album": {"title": album}, "duration": seconds});
        let found = |song: &Song, kept: &[Value]| -> Vec<usize> {
            let those = those_on_deezer(song, kept.iter().collect(), |found| is_named(song, found));
            those.iter().filter_map(|one| kept.iter().position(|kept| std::ptr::eq(kept, *one))).collect()
        };
        let own = on("Song", "Hits (Remastered 2018)", 243);
        assert_eq!(found(&link, std::slice::from_ref(&own)), [0]);
        // One that says it's live is the link's when it's as long, and otherwise comes first but isn't alone.
        assert_eq!(found(&link, &[own.clone(), on("Song (Live)", "Best", 245)]), [1]);
        assert_eq!(found(&link, &[own.clone(), on("Song (Live)", "Best", 300)]), [1, 0]);
        // The studio's has another length, or is on another album; another take says so.
        let others = [("Song", "Hits", 245), ("Song", "Hits", 242), ("Song", "Hits", 0), ("Song", "Best", 243), ("Other", "Hits", 243)];
        let other_takes = [("Song", "Hits (Acoustic)", 243), ("Song", "Hits (Studio Version)", 243), ("Song", "Hits (Deluxe)", 243)];
        for (title, album, seconds) in others.into_iter().chain(other_takes) {
            assert_eq!(found(&link, &[on(title, album, seconds)]), NONE, "{title}, {album}, {seconds}");
        }
        // An album's note is its own when the link's has it too, wherever it's put.
        let deluxe = Song { album: Some("Hits (Live) [Deluxe]".to_string()), ..link.clone() };
        assert_eq!(found(&deluxe, &[on("Song", "Hits (Deluxe) [2018 Remaster]", 243)]), [0]);
        assert_eq!(found(&deluxe, &[on("Song", "Hits (Studio)", 243)]), NONE);
        // An album can say two takes, and the song is both.
        let both = "Hits (Acoustic) (Instrumental)";
        for (wanted, kept, is_it) in [
            (both, both, true),
            (both, "Hits (Acoustic)", false),
            (both, "Hits (Instrumental)", false),
            ("Hits (Acoustic)", both, false),
            ("Hits (Live)", "Hits (Live) (Instrumental)", false),
            ("Hits (Instrumental)", both, false),
            ("Hits (Instrumental)", "Hits (Live) (Instrumental)", false),
            ("Hits (Live) (Instrumental)", "Hits (Live) (Instrumental)", true),
            ("Hits (Live) (Instrumental)", "Hits (Instrumental)", false),
            ("Hits (Live Instrumental)", "Hits (Instrumentals)", false),
            ("Hits (Live Instrumental)", "Hits (Live) [Instrumentals]", true),
            ("Hits (Instrumentals 2024 Remaster)", "Hits", false),
            ("Hits (Instrumentals 2024 Remaster)", "Hits (Instrumentals)", true),
            ("Hits (Demos Remastered)", "Hits", false),
            ("Hits (Live)", "Hits (Live) (Acoustic)", true),
            ("Hits (Acoustic)", "Hits (Live) (Acoustic)", true),
        ] {
            let link = Song { album: Some(wanted.to_string()), ..link.clone() };
            assert_eq!(!found(&link, &[on("Song", kept, 243)]).is_empty(), is_it, "{wanted}, {kept}");
        }
        // The name before the note is no note.
        let sessions = Song { album: Some("Studio Sessions (Live)".to_string()), ..link.clone() };
        assert_eq!(found(&sessions, &[on("Song", "Studio Sessions (Studio)", 243)]), NONE);
        assert_eq!(found(&sessions, &[on("Song", "Studio Sessions", 243)]), [0]);
        let by_another = json!({"title": "Song", "artist": {"name": "Other"}, "album": {"title": "Hits"}, "duration": 243});
        assert_eq!(found(&link, &[by_another]), NONE);
        // An instrumental may be as long as the sung song, a link may not say its length, and an album isn't on one.
        let own = [own];
        assert_eq!(found(&Song { album: Some("Hits (Instrumental)".to_string()), ..link.clone() }, &own), NONE);
        assert_eq!(found(&Song { album: Some("Hits (Unplugged)".to_string()), ..link.clone() }, &own), NONE);
        assert_eq!(found(&Song { length_ms: None, ..link }, &own), NONE);
    }

    #[test]
    fn a_radios_wave_dash_after_kana_is_a_long_vowel() {
        for (title, key) in [
            ("ラブ〜〜 2", "ラフ\u{3099}ーー2"),
            ("ラヴ～", "ラウ\u{3099}ー"),
            ("Love〜", "love"),
            ("Lové 愛〜", "love愛"),
            ("か・〜", "か"),
        ] {
            assert_eq!(radio_title(title), key, "{title}");
        }
    }
}
