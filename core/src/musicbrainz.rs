//! What MusicBrainz, which people keep in order, knows of artists and recordings.

use crate::Song;
use crate::json::{self, Json};
use crate::kept::{Answers, DAY_MS, Shelf};
use crate::links::{Link, link_for};
use crate::matcher::{Directory, LinkedArtist, album_name_key};
use crate::names::{artists, narrow_name, same_version};
use crate::pattern::{Pattern, pattern};
use crate::services::{ItemType, Service};
use crate::text::{is_blank, normalize, trim};
use crate::web::asking;
use crate::web_access::{Answer, Outside, Request, Trouble, Waiting};
use futures_util::lock::Mutex as Turn;
use serde_json::{Value, json};
use std::collections::{BTreeSet, HashSet};
use std::sync::{Arc, LazyLock, Mutex, MutexGuard, PoisonError};

const API: &str = "https://musicbrainz.org/ws/2";
/// How long to leave between two requests, as MusicBrainz takes one a second.
const GAP_MS: u64 = 1_100;
/// How long to leave MusicBrainz alone when it's busy and doesn't say for how long.
const BUSY_MS: u64 = 2_000;
/// How long, at least, before each time a busy MusicBrainz is asked again, then once more as soon as it asks for: it turns an
/// address away for a few seconds at a time, and was busy for one lookup in three when asked again after only one.
const AGAIN_MS: [u64; 4] = [1_100, 2_200, 4_400, 0];
/// The longest wait for a date it names, as a clock that's behind would turn half a minute into hours; and for a number of
/// seconds, which don't hang on the clock: an hour is already longer than anyone waits on a link.
const MAX_DATE_MS: u64 = 60_000;
const MAX_SECONDS_MS: u64 = 3_600_000;
/// How many of an artist's recordings with a code are asked for.
const RECORDINGS: &str = "10";
const MOST_KEPT: usize = 1_000;
/// More names than any artist has there.
const MOST_ALIASES: usize = 1_000;
/// The kinds of link an artist's own page is kept under on Spotify, Apple Music, iTunes, YouTube and YouTube Music; other
/// kinds, such as a fan's page, are someone else's.
const PAGE_KINDS: [&str; 5] = ["free streaming", "streaming", "purchase for download", "youtube", "youtube music"];

static SPOTIFY_ARTIST: LazyLock<Pattern> = LazyLock::new(|| pattern(r"^https://open\.spotify\.com/artist/([A-Za-z0-9]{22})$"));
/// HTTP's three forms of a date, each with its weekday.
static FIXDATE: LazyLock<Pattern> =
    LazyLock::new(|| pattern("^(?:Mon|Tue|Wed|Thu|Fri|Sat|Sun), ([0-9]{2}) ([A-Z][a-z]{2}) ([0-9]{4}) ([0-9:]{8}) GMT$"));
static RFC_850: LazyLock<Pattern> =
    LazyLock::new(|| pattern("^(?:Mon|Tues|Wednes|Thurs|Fri|Satur|Sun)day, ([0-9]{2})-([A-Z][a-z]{2})-([0-9]{2}) ([0-9:]{8}) GMT$"));
static ASCTIME: LazyLock<Pattern> =
    LazyLock::new(|| pattern("^(?:Mon|Tue|Wed|Thu|Fri|Sat|Sun) ([A-Z][a-z]{2}) ([ 0-9][0-9]) ([0-9:]{8}) ([0-9]{4})$"));
const MONTHS: [&str; 12] = ["Jan", "Feb", "Mar", "Apr", "May", "Jun", "Jul", "Aug", "Sep", "Oct", "Nov", "Dec"];

/// The addresses MusicBrainz may keep for the artist page a link is: Spotify's, YouTube Music's under both of YouTube's hosts,
/// and Apple Music's under the link's storefront, the US's or the UK's, as editors add them from theirs, and in its older form.
/// None for another service's.
pub(crate) fn artist_pages(link: &Link) -> Vec<String> {
    let id = &link.id;
    match link.service {
        Service::Spotify => vec![format!("https://open.spotify.com/artist/{id}")],
        Service::YoutubeMusic => ["music", "www"].map(|host| format!("https://{host}.youtube.com/channel/{id}")).into(),
        Service::AppleMusic => {
            let own = link.region.as_deref().filter(|region| !matches!(*region, "us" | "gb"));
            let pages =
                |store| [format!("https://music.apple.com/{store}/artist/{id}"), format!("https://itunes.apple.com/{store}/artist/id{id}")];
            let known = if link.region.as_deref() == Some("gb") { ["gb", "us"] } else { ["us", "gb"] };
            own.into_iter().chain(known).flat_map(pages).collect()
        }
        _ => Vec::new(),
    }
}

/// A text as a phrase in a search; quotes and backslashes are all that mean anything inside one.
fn quoted(text: &str) -> String {
    format!("\"{}\"", text.replace(['"', '\\'], ""))
}

/// Milliseconds from 1970 to a time of a date, or none for one that isn't.
fn time_of(year: u64, month: &str, day: u64, time: &str) -> Option<u64> {
    let month = MONTHS.iter().position(|known| *known == month)? as u64 + 1;
    let parts: Vec<u64> = time.split(':').map(|part| part.parse().ok().filter(|_| part.len() == 2)).collect::<Option<_>>()?;
    let [hour, minute, second] = parts.try_into().ok()?;
    let is_leap = year.is_multiple_of(4) && !year.is_multiple_of(100) || year.is_multiple_of(400);
    let most = match month {
        2 => 28 + u64::from(is_leap),
        4 | 6 | 9 | 11 => 30,
        _ => 31,
    };
    if year < 1970 || !(1..=most).contains(&day) || hour > 23 || minute > 59 || second > 59 {
        return None;
    }
    // Years are counted from March, so a leap day is the last of one.
    let (years, months) = if month > 2 { (year, month - 3) } else { (year - 1, month + 9) };
    let days = years * 365 + years / 4 - years / 100 + years / 400 + (153 * months + 2) / 5 + day - 1 - 719_468;
    Some((((days * 24 + hour) * 60 + minute) * 60 + second) * 1000)
}

/// The time an HTTP date names, in one of its three forms, and none for anything else.
fn http_date(said: &str, now: u64) -> Option<u64> {
    let groups = |form: &Pattern| -> Option<[String; 4]> {
        let groups = form.groups_from(said, 0)?;
        groups.into_iter().skip(1).map(|range| Some(said[range?].to_string())).collect::<Option<Vec<_>>>()?.try_into().ok()
    };
    if let Some([day, month, year, time]) = groups(&FIXDATE) {
        return time_of(year.parse().ok()?, &month, day.parse().ok()?, &time);
    }
    if let Some([day, month, year, time]) = groups(&RFC_850) {
        // A two-digit year more than 50 years after this one's is the century before.
        let this_year = 1970 + now / DAY_MS * 400 / 146_097;
        let year = this_year - this_year % 100 + year.parse::<u64>().ok()?;
        return time_of(if year > this_year + 50 { year - 100 } else { year }, &month, day.parse().ok()?, &time);
    }
    let [month, day, time, year] = groups(&ASCTIME)?;
    time_of(year.parse().ok()?, &month, day.trim().parse().ok()?, &time)
}

/// How long a busy MusicBrainz asks to be left alone: seconds, only digits, or a date, where one gone by is no wait.
fn busy_for(answer: &Answer, now: u64) -> u64 {
    let Some(said) = answer.header("retry-after").map(trim).filter(|said| !said.is_empty()) else { return BUSY_MS };
    if said.bytes().all(|digit| digit.is_ascii_digit()) {
        return said.parse::<u64>().map_or(MAX_SECONDS_MS, |seconds| seconds.saturating_mul(1000).min(MAX_SECONDS_MS));
    }
    http_date(said, now).map_or(BUSY_MS, |at| at.saturating_sub(now).min(MAX_DATE_MS))
}

/// When the next request may go.
#[derive(Default)]
struct Next {
    from: u64,
    wait: u64,
}

impl Next {
    /// How long is left to wait: nothing with the clock set back, as a wait must end.
    fn left(&self, now: u64) -> u64 {
        now.checked_sub(self.from).map_or(0, |gone| self.wait.saturating_sub(gone))
    }

    /// Leaves MusicBrainz alone from now, or longer when it's already left alone for longer.
    fn wait_for(&mut self, now: u64, ms: u64) {
        *self = Self { from: now, wait: self.left(now).max(ms) };
    }
}

pub struct MusicBrainz {
    outside: Arc<dyn Outside>,
    /// Who asks, which MusicBrainz wants said, so a problem can be traced back.
    asker: String,
    kept: Option<Mutex<Answers>>,
    turn: Turn<Next>,
}

impl MusicBrainz {
    /// `version` is the app's own. One is shared by all of an app, so it keeps to one request a second.
    #[must_use]
    pub fn new(outside: Arc<dyn Outside>, version: &str, shelf: Option<Arc<dyn Shelf>>) -> Self {
        let today = outside.now_ms() / DAY_MS;
        let kept = shelf.map(|shelf| Mutex::new(Answers::on(shelf, MOST_KEPT, today)));
        let asker = format!("Crosstune/{version} (https://github.com/astrovm/crosstune)");
        Self { outside, asker, kept, turn: Turn::default() }
    }

    fn kept(&self) -> Option<MutexGuard<'_, Answers>> {
        self.kept.as_ref().map(|kept| kept.lock().unwrap_or_else(PoisonError::into_inner))
    }

    fn known(&self, key: &str) -> Option<String> {
        self.kept()?.get(key, self.outside.now_ms() / DAY_MS).map(str::to_string)
    }

    fn keep(&self, key: &str, value: String) {
        if let Some(mut kept) = self.kept() {
            kept.put(key, value, self.outside.now_ms() / DAY_MS);
            kept.save();
        }
    }

    /// What MusicBrainz answers, none for a 404. A busy one is asked again. The turn is held all along, so the app's other
    /// lookups wait behind it.
    async fn ask(&self, path: &str, asked: &[(&str, &str)]) -> Result<Option<Value>, Trouble> {
        let request =
            Request::get(asking(&format!("{API}/{path}"), asked)).with("User-Agent", &self.asker).with("Accept", "application/json");
        let mut next = self.turn.lock().await;
        for again in AGAIN_MS {
            self.outside.sleep(next.left(self.outside.steady_ms())).await;
            // Asked and then dropped, it still counts.
            next.wait_for(self.outside.steady_ms(), GAP_MS);
            let answer = self.outside.send(request.clone()).await;
            let now = self.outside.steady_ms();
            next.wait_for(now, GAP_MS);
            let answer = answer?;
            match answer.status {
                503 => next.wait_for(now, busy_for(&answer, self.outside.now_ms()).max(again)),
                404 => return Ok(None),
                _ if answer.is_success() => {
                    let read = json::read(&answer.body).filter(Value::is_object);
                    return read.map(Some).ok_or(Trouble::Unreadable);
                }
                status => return Err(Trouble::Refused(status)),
            }
        }
        Err(Trouble::Refused(503))
    }

    async fn get(&self, path: &str, asked: &[(&str, &str)]) -> Result<Value, Trouble> {
        self.ask(path, asked).await?.ok_or(Trouble::Refused(404))
    }

    async fn find_aliases(&self, name: &str) -> Result<Vec<String>, Trouble> {
        let wanted = normalize(name);
        let found = self.get("artist", &[("query", &format!("artist:{}", quoted(name))), ("limit", "10")]).await?;
        let names = |artist: &Value| {
            let aliases = artist.objects("aliases").filter(|alias| alias["type"] == "Artist name").map(|alias| alias.text("name"));
            let mut known = HashSet::new();
            let names = std::iter::once(artist.text("name")).chain(aliases).filter(|name| !name.chars().all(is_blank));
            names.filter(|name| known.insert(name.clone())).take(MOST_ALIASES).collect::<Vec<String>>()
        };
        let mut named = listed(&found, "artists")?
            .filter(|artist| artist.filled("id").is_some())
            .map(names)
            .filter(|names| names.iter().any(|name| normalize(name) == wanted));
        let first = named.next().filter(|_| named.next().is_none());
        Ok(first.unwrap_or_default())
    }

    async fn find_spotify_artist(&self, name: &str) -> Result<Option<String>, Trouble> {
        let found = self.get("artist", &[("query", &format!("artist:{}", quoted(name))), ("limit", "5")]).await?;
        // The first called just that, not one with more to their name, as a tribute act has. Should it be another artist who goes
        // by it, the song isn't among their songs, so none is found.
        let wanted = normalize(name);
        let Some(artist) = listed(&found, "artists")?.find(|artist| normalize(&artist.text("name")) == wanted) else { return Ok(None) };
        let id = artist.filled("id").ok_or(Trouble::Unreadable)?;
        let known = self.get(&format!("artist/{id}"), &[("inc", "url-rels")]).await?;
        let page = |relation: &Value| Some(SPOTIFY_ARTIST.all_with_group(&relation["url"].text("resource")).first()?.1.to_string());
        Ok(listed(&known, "relations")?.find_map(page))
    }

    /// The artist whose own page MusicBrainz keeps any of these as.
    async fn find_linked_artist(&self, pages: &[String]) -> Result<Option<LinkedArtist>, Trouble> {
        let mut asked: Vec<(&str, &str)> = pages.iter().map(|page| ("resource", page.as_str())).collect();
        asked.push(("inc", "artist-rels"));
        // Asked for one page, MusicBrainz answers that one, or 404; asked for more, a list of those it has.
        let answer = self.ask("url", &asked).await?.unwrap_or_default();
        let urls: Vec<&Value> = if answer["urls"].is_array() { answer.objects("urls").collect() } else { vec![&answer] };
        // Only a page MusicBrainz keeps as the artist's own, as their Spotify page or YouTube channel, and still theirs.
        let is_own = |relation: &&Value| PAGE_KINDS.contains(&relation.text("type").as_str()) && !relation.is("ended");
        let owners = urls.into_iter().flat_map(|url| url.objects("relations")).filter(is_own).map(|relation| &relation["artist"]);
        let mut owners: Vec<&Value> = owners.filter(|artist| artist.filled("id").is_some()).collect();
        owners.dedup_by(|one, other| one["id"] == other["id"]);
        let Some(id) = owners.first().map(|artist| artist.text("id")).filter(|id| owners.iter().all(|artist| artist["id"] == *id)) else {
            return Ok(None);
        };
        let found = self.get("recording", &[("query", &format!("arid:{id} AND isrc:*")), ("limit", RECORDINGS)]).await?;
        // Only those credited to the artist alone: a song with another is often under the other's name on TIDAL.
        let is_theirs = |recording: &&Value| recording.objects("artist-credit").map(|credit| credit["artist"].text("id")).eq([id.clone()]);
        let isrcs = codes(found.objects("recordings").filter(is_theirs));
        Ok((!isrcs.is_empty()).then(|| LinkedArtist { name: owners[0].text("name"), isrcs }))
    }

    /// Finds the recording by title and artist, then compares the source's code here. A release on Spotify must be both that
    /// recording's and the same album. It doesn't pick between conflicting album links.
    async fn find_spotify_album(&self, song: &Song) -> Result<Option<String>, Trouble> {
        let filled = |text: &Option<String>| text.clone().filter(|text| !text.chars().all(is_blank));
        let is_known = song.length_ms.is_some_and(|length| length > 0) && !song.artist.chars().all(is_blank);
        let Some((code, album)) = filled(&song.isrc).zip(filled(&song.album)).filter(|_| is_known) else { return Ok(None) };
        let query = format!("recording:{} AND artist:{}", quoted(&song.title), quoted(&song.artist));
        let found = self.get("recording", &[("query", &query), ("limit", RECORDINGS)]).await?;
        let wanted = artists(&song.artist);
        let is_it = |recording: &&Value| {
            recording["isrcs"].as_array().is_some_and(|codes| codes.iter().any(|known| *known == code.as_str()))
                && same_version(&song.title, &recording.text("title"), "")
                && !credited(recording).is_disjoint(&wanted)
        };
        let recordings: BTreeSet<&str> = listed(&found, "recordings")?.filter(is_it).filter_map(|one| one.filled("id")).collect();
        let Some(recording) = recordings.first().filter(|_| recordings.len() == 1) else { return Ok(None) };
        let found = self.get("release", &[("recording", recording), ("inc", "url-rels"), ("limit", "100")]).await?;
        let named = album_name_key(&album);
        let is_the_album = |release: &&Value| release["status"] == "Official" && album_name_key(&release.text("title")) == named;
        let id = |relation: &Value| {
            link_for(&relation["url"].text("resource"))
                .filter(|link| link.service == Service::Spotify && link.item == ItemType::Album)
                .map(|link| link.id)
        };
        let albums: BTreeSet<String> =
            listed(&found, "releases")?.filter(is_the_album).flat_map(|release| release.objects("relations")).filter_map(id).collect();
        Ok(albums.first().filter(|_| albums.len() == 1).cloned())
    }
}

/// The objects in the list MusicBrainz always answers with at `key`. An answer without it says nothing.
fn listed<'v>(answer: &'v Value, key: &str) -> Result<impl Iterator<Item = &'v Value>, Trouble> {
    answer[key].is_array().then(|| answer.objects(key)).ok_or(Trouble::Unreadable)
}

/// The codes of these recordings, each once.
fn codes<'v>(recordings: impl Iterator<Item = &'v Value>) -> Vec<String> {
    let mut known = HashSet::new();
    let codes = recordings.filter_map(|recording| recording["isrcs"].as_array()).flatten().filter_map(Value::as_str).map(trim);
    codes.filter(|code| !code.is_empty() && known.insert(*code)).map(str::to_string).collect()
}

/// Whom a recording is credited to, and the other names its artists go by.
fn credited(recording: &Value) -> BTreeSet<String> {
    let credit: String = recording.objects("artist-credit").map(|part| part.text("name") + &part.text("joinphrase")).collect();
    let names = recording.objects("artist-credit").flat_map(|part| {
        std::iter::once(part["artist"].text("name")).chain(part["artist"].objects("aliases").map(|alias| alias.text("name")))
    });
    let names: BTreeSet<String> = names.map(|name| normalize(&narrow_name(&name))).collect();
    &artists(&credit) | &names
}

impl Directory for MusicBrainz {
    /// Let a failed request reach whoever asked, so it isn't remembered as a miss.
    fn spotify_artist<'a>(&'a self, name: &'a str) -> Waiting<'a, Result<Option<String>, Trouble>> {
        Box::pin(async move {
            let key = format!("spotify-artist|{name}");
            if let Some(known) = self.known(&key) {
                return Ok(Some(known).filter(|id| !id.is_empty()));
            }
            let id = self.find_spotify_artist(name).await?;
            self.keep(&key, id.clone().unwrap_or_default());
            Ok(id)
        })
    }

    /// Names MusicBrainz gives one exact artist; ambiguous names do not establish an identity.
    fn artist_aliases<'a>(&'a self, name: &'a str) -> Waiting<'a, Option<Vec<String>>> {
        Box::pin(async move {
            if normalize(name).is_empty() {
                return Some(Vec::new());
            }
            let key = format!("artist-aliases|{name}");
            if let Some(Value::Array(known)) = self.known(&key).and_then(|known| json::read(&known)) {
                return Some(known.iter().filter_map(Value::as_str).take(MOST_ALIASES).map(str::to_string).collect());
            }
            let aliases = self.find_aliases(name).await.ok()?;
            self.keep(&key, json!(aliases).to_string());
            Some(aliases)
        })
    }

    /// Finding none isn't kept: the matcher keeps its own miss for a while, and MusicBrainz's editors may link the page after
    /// that.
    fn linked_artist<'a>(&'a self, link: &'a Link) -> Waiting<'a, Result<Option<LinkedArtist>, Trouble>> {
        Box::pin(async move {
            let pages = artist_pages(link);
            let Some(first) = pages.first() else { return Ok(None) };
            let key = format!("linked-artist|{first}");
            if let Some(known) = self.known(&key).and_then(|known| json::read(&known)) {
                return Ok(Some(LinkedArtist { name: known.text("name"), isrcs: codes(std::iter::once(&known)) }));
            }
            let artist = self.find_linked_artist(&pages).await?;
            if let Some(artist) = &artist {
                self.keep(&key, json!({"name": artist.name, "isrcs": artist.isrcs}).to_string());
            }
            Ok(artist)
        })
    }

    fn spotify_album<'a>(&'a self, song: &'a Song) -> Waiting<'a, Result<Option<String>, Trouble>> {
        Box::pin(self.find_spotify_album(song))
    }
}

#[cfg(test)]
mod tests;
