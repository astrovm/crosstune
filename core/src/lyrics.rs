//! A song's words, from LRCLIB, which asks for no account and no key, and beside it YouTube Music, NetEase, Letras and Genius. What
//! they give back is checked against the song asked about before it's believed: the words of a song with the same name by someone else
//! are no use at all. Timed words come with when each line is sung, so they can follow the song as it plays.

mod best;
mod borrowed;
mod boxes;
mod copies;
mod credits;
mod follow;
mod gbk_mistake;
mod letter_case;
mod look;
mod lrclib;
mod memory;
mod netease;
#[cfg(test)]
mod recorded;
mod recording;
mod retime;
mod scripts;
mod sheets;
mod sources;
mod spacing;
mod spelling;
mod store;
#[cfg(test)]
mod tests;
mod tidy;
mod timed;

use crate::Song;
use crate::apis::Apis;
use crate::json;
use crate::kana::romaji;
use crate::kept::{Answers, DAY_MS, Shelf};
use crate::links::link_for;
use crate::matcher::{Match, Matcher};
use crate::services::{ItemType, Service};
use crate::text::is_blank;
use crate::web_access::{Outside, Request, Shared, Trouble, Waiting, within};
use best::Best;
use look::Look;
use memory::Saved;
use netease::marks_instrumental;
use recording::album_key;
use scripts::{Script, as_japan_writes, in_japans_kanji, script_of};
use serde_json::Value;
use std::sync::{Arc, Mutex};
use store::ArtistTie;
use tidy::cleaned;
use timed::{lines_of, rushed};

pub use follow::{
    Clock, Playing, Point, adjusted, changes, fingerprint, line_at, next_after, time_of, with_point, without_slips, words_sung_by,
};
pub use recording::recording_key;

/// Where words came from, as reports name them.
const LRCLIB: &str = "lrclib";
const YOUTUBE_MUSIC: &str = "youtube_music";
const NETEASE: &str = "netease";
const LETRAS: &str = "letras";
const GENIUS: &str = "genius";
/// Said after the source of a cover's words that are the original's.
const OF_THE_ORIGINAL: &str = ", the original's";
/// How a source names the place its words borrowed their timing from.
const TIMED_BY: &str = ", timed by ";

/// How far apart two copies of the same take of a song may be in length.
const SAME_LENGTH_MS: u64 = 3_000;
/// How much a page or a player can take off or add to a length by saying it in whole seconds.
const ROUNDED_MS: u64 = 1_000;

/// Whether two lengths can be one recording's, as a site and its player may say it a little differently. One that isn't known can
/// be any's.
#[must_use]
pub fn is_same_length(one: Option<u64>, other: Option<u64>) -> bool {
    one.zip(other).is_none_or(|(one, other)| one.abs_diff(other) <= SAME_LENGTH_MS)
}

/// Whether two lengths are one, said to another second.
fn is_rounded(one: Option<u64>, other: Option<u64>) -> bool {
    one.zip(other).is_some_and(|(one, other)| one.abs_diff(other) <= ROUNDED_MS)
}

/// Whether two songs can be one recording, whose words are sung at the same times: of one name, by the same artist, both on an album
/// without a voice or neither, and as long as far as that's known.
#[must_use]
pub fn is_same_recording(one: &Song, other: &Song) -> bool {
    let named = |song: &Song| (song.title.clone(), song.artist.clone(), album_key(song));
    named(one) == named(other) && is_same_length(one.length_ms, other.length_ms)
}

/// How many songs' words are kept, as each is big.
const MOST_KEPT: usize = 300;

/// A line of a song's words, and when it's sung. The words, when they're timed too, together are the line.
#[derive(Clone, Debug, PartialEq, Eq)]
pub struct Line {
    pub ms: i64,
    pub text: String,
    pub words: Vec<Word>,
    /// When it ends, when that's known.
    pub end_ms: Option<i64>,
}

impl Line {
    /// When a line the timing sheet couldn't place is sung: never, so it's never lit, though it's shown in its place.
    pub const UNMATCHED: i64 = i64::MAX - 1;

    #[must_use]
    pub fn new(ms: i64, text: &str) -> Self {
        Self { ms, text: text.to_string(), words: Vec::new(), end_ms: None }
    }

    /// Whether it's known when it's sung.
    #[must_use]
    pub fn is_timed(&self) -> bool {
        self.ms < Self::UNMATCHED
    }

    fn is_blank(&self) -> bool {
        self.text.chars().all(is_blank)
    }

    /// Its timed words, together.
    fn sung_words(&self) -> String {
        self.words.iter().map(|word| word.text.as_str()).collect()
    }
}

impl AsRef<str> for Line {
    fn as_ref(&self) -> &str {
        &self.text
    }
}

/// A word of a line, with the spaces after it, and when it's sung.
#[derive(Clone, Debug, PartialEq, Eq)]
pub struct Word {
    pub ms: i64,
    pub text: String,
}

impl Word {
    fn is_blank(&self) -> bool {
        self.text.chars().all(is_blank)
    }
}

/// A song's words.
#[derive(Clone, Debug, Default, PartialEq, Eq)]
pub struct Found {
    pub words: String,
    /// Their lines with when each is sung, when the service has them timed.
    pub lines: Vec<Line>,
    /// How long the recording they're timed for lasts, when the service says.
    pub length_ms: Option<u64>,
    /// Where they came from, and their timing when it was borrowed, so a report can say.
    pub source: Option<String>,
    /// Whether LRCLIB's copies of the very recording, or its title, say no one sings in it, which can be wrong: they're to be hidden
    /// only once a listen hears sound in it and no voice.
    pub marked_instrumental: bool,
    /// Whether some of their lines are timed as another sheet has them, not as the place they came from does.
    pub times_borrowed: bool,
    /// Whether the alternate timed sheet couldn't be checked, so the plain words aren't final.
    pub retry_timing: bool,
}

impl Found {
    fn from(source: &str) -> Self {
        Self { source: Some(source.to_string()), ..Self::default() }
    }

    fn is_from(&self, source: &str) -> bool {
        self.source.as_ref().is_some_and(|from| from.starts_with(source))
    }

    /// Whether they're timed for a recording as long as this, or there's no telling they aren't. Where their own length isn't known, as
    /// YouTube Music's never is, a last line past the recording's end says they're another's, as a whole song's are for the half minute
    /// of it a site plays.
    #[must_use]
    pub fn is_timed_for(&self, length_ms: Option<u64>) -> bool {
        let last = self.lines.iter().rfind(|line| line.is_timed() && !line.is_blank()).map_or(0, |line| line.ms);
        let ends_by = |length: u64| i64::try_from(length.saturating_add(SAME_LENGTH_MS)).unwrap_or(i64::MAX);
        is_same_length(self.length_ms, length_ms) && length_ms.is_none_or(|length| last <= ends_by(length))
    }

    /// Whether they're the words of the song a cover covers, it having none of its own.
    #[must_use]
    pub fn is_of_the_original(&self) -> bool {
        self.source.as_ref().is_some_and(|from| from.ends_with(OF_THE_ORIGINAL))
    }

    /// These, as the words of the song `cover` covers: timed only when that recording is as long as this one, as a cover is sung in
    /// its own time.
    fn of_the_original(mut self, cover: &Song) -> Self {
        if self.length_ms.is_none() || cover.length_ms.is_none() || !self.is_timed_for(cover.length_ms) {
            self.lines.clear();
        }
        self.source = Some(format!("{}{OF_THE_ORIGINAL}", self.source.unwrap_or_default()));
        self
    }

    fn timing(&self) -> Timing {
        if self.lines.is_empty() {
            Timing::None
        } else if rushed(&self.lines) {
            Timing::Rushed
        } else if self.lines.iter().all(|line| line.is_blank() || !line.words.is_empty()) {
            Timing::WordByWord
        } else {
            Timing::Well
        }
    }

    /// Words in Japanese as Japan writes them, as NetEase, a Chinese site, often has them written China's way.
    fn written_for_japan(self) -> Self {
        if script_of(lines_of(&self.words)) != Some(Script::Japanese) {
            return self;
        }
        let words = lines_of(&self.words).map(as_japan_writes).collect::<Vec<String>>().join("\n");
        let lines = self.lines.into_iter().map(|line| {
            let mut words: Vec<Word> = line.words.iter().map(|word| Word { ms: word.ms, text: in_japans_kanji(&word.text) }).collect();
            // The comma left off a line is left off its last word.
            if let Some(last) = words.iter_mut().rfind(|word| !word.is_blank()) {
                last.text = as_japan_writes(&last.text);
            }
            Line { text: as_japan_writes(&line.text), words, ..line }
        });
        Self { words, lines: lines.collect(), ..self }
    }
}

/// How well words are timed: well, so they follow the song, and best word by word; badly; or not at all.
#[derive(Clone, Copy, Debug, PartialEq, Eq, PartialOrd, Ord)]
enum Timing {
    None,
    Rushed,
    Well,
    WordByWord,
}

/// A song's words, or why there are none to show.
#[derive(Clone, Debug, PartialEq, Eq)]
pub enum Lyrics {
    Found(Found),
    /// The services answered, and hold none for this song.
    None,
    /// A service says the song has no words: it's an instrumental.
    Instrumental,
    /// No service has words, and the store files the song under a genre that has none, or LRCLIB's marks or the title say no one sings
    /// in it: most likely an instrumental, though a singer may still sing it.
    LikelyInstrumental,
    /// The services wouldn't answer, or were too slow: worth saying rather than claiming none.
    Unavailable,
}

impl Lyrics {
    /// Whether what was found for a recording said to be `asked_ms` long is to be looked for again, now that it's said to be
    /// `length_ms`. Unless they're words that say they're for one this long, another copy can be nearer, or have words where the one
    /// found had none. A length that's the same said to another second only tells which is nearer of copies that say theirs.
    #[must_use]
    pub fn is_outdated(&self, asked_ms: Option<u64>, length_ms: Option<u64>) -> bool {
        if length_ms.is_none() || length_ms == asked_ms {
            return false;
        }
        let own = if let Self::Found(found) = self { found.length_ms } else { None };
        !is_rounded(own, length_ms) && (own.is_some() || !is_rounded(asked_ms, length_ms))
    }

    fn found(self) -> Option<Found> {
        match self {
            Self::Found(found) => Some(found),
            _ => None,
        }
    }
}

impl From<Option<Found>> for Lyrics {
    fn from(found: Option<Found>) -> Self {
        found.map_or(Self::None, Self::Found)
    }
}

/// What's found first.
#[derive(Clone, Debug, PartialEq, Eq)]
pub struct FirstLook {
    pub lyrics: Lyrics,
    /// Whether that's all there is to find, so [`Finder::retimed`] has nothing to add.
    pub is_final: bool,
    /// Whether no service could be reached, so these are words kept for another recording of the song.
    pub is_fallback: bool,
}

/// Whoever knows more than the services say.
pub trait Guide: Shared {
    /// The ID of the song's video on YouTube Music, whose own words come timed for it, or none when it isn't there, as
    /// [`Matcher::lookup`](crate::matcher::Matcher::lookup) finds it.
    fn youtube_song<'a>(&'a self, song: &'a Song) -> Waiting<'a, Option<String>>;

    /// A line in Japanese as it's said, in Latin letters. Without a dictionary only its kana are.
    fn japanese(&self, line: &str) -> String {
        romaji(line)
    }

    /// A line in Chinese as it's said, in Latin letters: pinyin. The core has no dictionary for it.
    fn chinese(&self, _line: &str) -> String {
        String::new()
    }
}

/// A matcher finds a song's video. An app that has a dictionary too needs a guide of its own.
impl Guide for Matcher {
    fn youtube_song<'a>(&'a self, song: &'a Song) -> Waiting<'a, Option<String>> {
        Box::pin(async {
            let Match::Found { url, .. } = self.lookup(Service::YoutubeMusic, song, None, None).await.found else { return None };
            link_for(&url).filter(|link| link.item == ItemType::Track).map(|link| link.id)
        })
    }
}

/// How long lookups may take.
#[derive(Clone, Copy, Debug)]
pub struct Waits {
    /// Each service.
    pub service_ms: u64,
    /// Before a busy LRCLIB is asked again.
    pub busy_ms: u64,
    /// A song's whole first look.
    pub total_ms: u64,
}

impl Default for Waits {
    fn default() -> Self {
        Self { service_ms: 5_000, busy_ms: 1_000, total_ms: 30_000 }
    }
}

pub struct Finder {
    outside: Arc<dyn Outside>,
    apis: Apis,
    guide: Arc<dyn Guide>,
    /// Who asks.
    asker: String,
    waits: Waits,
    /// What songs' words were, so a song shown again needs no lookup. Only words found are kept: a song without any is asked about
    /// again, since the places with words keep getting more.
    kept: Option<Mutex<Answers>>,
}

impl Finder {
    /// `version` is the app's own, which LRCLIB asks a caller to give so a problem can be traced back.
    #[must_use]
    pub fn new(outside: Arc<dyn Outside>, guide: Arc<dyn Guide>, version: &str) -> Self {
        let asker = format!("Crosstune/{version} (https://github.com/astrovm/crosstune)");
        // Nothing asked for here goes by the user's country.
        let apis = Apis::new(outside.clone(), "US");
        Self { outside, apis, guide, asker, waits: Waits::default(), kept: None }
    }

    #[must_use]
    pub fn waiting(mut self, waits: Waits) -> Self {
        self.waits = waits;
        self
    }

    /// Remembers the words found on a shelf.
    #[must_use]
    pub fn remembering(mut self, shelf: Arc<dyn Shelf>) -> Self {
        self.kept = Some(Mutex::new(Answers::on(shelf, MOST_KEPT, self.today())));
        self
    }

    fn today(&self) -> u64 {
        self.outside.now_ms() / DAY_MS
    }

    /// What a service answers in time, or none.
    async fn in_time<T>(&self, asked: impl Future<Output = T>) -> Option<T> {
        within(&*self.outside, self.waits.service_ms, asked).await
    }

    /// What there is to show for a song: YouTube Music's own words, which come from the labels' lyrics services and are timed for the
    /// song as released, beside LRCLIB's. A song from Japan, say, is often on LRCLIB under its own names, not the ones in Latin letters
    /// a music app shows, so those are asked for too, and NetEase, which has many more such songs, last. Words found anywhere win;
    /// otherwise "none" from any of them is believed over one that wouldn't answer.
    pub async fn lyrics_of(&self, song: &Song) -> Lyrics {
        let first = self.first_look(song).await;
        if first.is_final { first.lyrics } else { self.retimed(song, first.lyrics).await }
    }

    /// The first of [`Finder::lyrics_of`]'s two steps, so the words can show as soon as they're found: what's kept, or found. Then
    /// [`Finder::retimed`] may take a while longer.
    pub async fn first_look(&self, song: &Song) -> FirstLook {
        // Only a song has words, and without an artist there's nothing to check an answer against.
        if song.item != ItemType::Track || [&song.artist, &song.title].iter().any(|name| name.chars().all(is_blank)) {
            return FirstLook { lyrics: Lyrics::None, is_final: true, is_fallback: false };
        }
        match self.saved(song) {
            // Kept for this very recording, since its length is in the key, so even words timed for another take are the best found for it.
            Saved::Shown { words, is_provisional } => {
                FirstLook { lyrics: as_kept(&words, song), is_final: !is_provisional, is_fallback: false }
            }
            Saved::Checked { in_a_miss } => self.look_for_new_words(song, in_a_miss).await,
        }
    }

    /// The services may have better words now. An older sheet is still useful when they have none.
    async fn look_for_new_words(&self, song: &Song, in_a_miss: Option<Found>) -> FirstLook {
        let look = Look::default();
        let tie = ArtistTie::of(song);
        // The names in the title are looked up with whatever time is left. If that runs out, what was found before it stays.
        let mut before = Best::from(Lyrics::Unavailable);
        // On the heap, here and in each step of it, as all it holds while it waits is too much for the stacks of iOS's threads.
        let pick = Box::pin(self.pick(song, in_a_miss.is_some(), &look, &tie, &mut before));
        let picked = within(&*self.outside, self.waits.total_ms, pick).await;
        let is_late = picked.is_none();
        let Best { lyrics, is_own } = picked.unwrap_or(before);
        // One place that never answers doesn't take away what another found long before, under any of the song's names. The time only
        // runs out while there are no words to show.
        let lyrics = match look.best_seen(song) {
            Lyrics::Found(seen) if is_late || lyrics == Lyrics::Unavailable => Lyrics::Found(seen),
            _ => lyrics,
        };
        let lyrics = match (lyrics, in_a_miss) {
            (Lyrics::None, Some(earlier)) => Lyrics::Found(earlier),
            (lyrics, _) => lyrics,
        };
        let lyrics = match lyrics {
            Lyrics::Found(found) => {
                let clean = cleaned(&found, song, &look.copies());
                // All there was is a note on how it's sung, "(x2)".
                if clean.words.chars().all(is_blank) { Lyrics::None } else { Lyrics::Found(clean) }
            }
            lyrics => lyrics,
        };
        if lyrics == Lyrics::Unavailable
            && let Some(kept) = self.kept_under_name(song)
        {
            return FirstLook { lyrics: as_kept(&kept, song), is_final: true, is_fallback: true };
        }
        if lyrics == Lyrics::Instrumental {
            // Once this recording is confirmed instrumental, none of NetEase's old lyrics for it may return offline.
            self.discard_netease(song);
        }
        let said = if is_own { lyrics } else { look.said_instrumental(song, lyrics) };
        // Kept at once, so the song shown again soon, or offline, needs no lookup; still to be timed better, unless they're the
        // recording's own, which no copy found elsewhere times better.
        self.keep_for(song, &said, !is_own);
        FirstLook { lyrics: as_shown(said), is_final: is_own, is_fallback: false }
    }

    async fn pick(&self, song: &Song, has_earlier: bool, look: &Look, tie: &ArtistTie<'_>, before: &mut Best) -> Best {
        let found = Box::pin(self.best(song, look, tie)).await;
        *before = Box::pin(self.or_original(found, song, look, tie)).await;
        let answer = Box::pin(self.or_embedded_credit(before.clone(), song, look)).await;
        // A title may still name a singer. Albums are only asked for once all the searches for words have missed.
        if answer.lyrics != Lyrics::None || has_earlier || look.said_instrumental(song, Lyrics::None) != Lyrics::None {
            return answer;
        }
        if let Some(artist) = tie.album_artist()
            && self.has_wordless_albums(artist).await
        {
            return Best::from(Lyrics::LikelyInstrumental);
        }
        self.verified_credit(song, look).await.map_or(answer, |found| Best::from(Lyrics::Found(found)))
    }

    /// `found`, timed as a well-timed copy of the song times them when they're timed badly or not at all and there's one, and kept so.
    pub async fn retimed(&self, song: &Song, found: Lyrics) -> Lyrics {
        let answer = match found {
            Lyrics::Found(found) => {
                let marked_instrumental = found.marked_instrumental;
                let better = Box::pin(self.timed_better(song, found)).await;
                Lyrics::Found(Box::pin(self.timed_by_initials(song, Found { marked_instrumental, ..better })).await)
            }
            lyrics => lyrics,
        };
        self.keep(song, &answer);
        as_shown(answer)
    }

    /// Keeps `lyrics` for a song for good, timed as they are: words put in time by hand keep the lines that timing is saved for, not
    /// the ones [`Finder::retimed`] found meanwhile.
    pub fn keep(&self, song: &Song, lyrics: &Lyrics) {
        self.keep_for(song, lyrics, matches!(lyrics, Lyrics::Found(found) if found.retry_timing));
    }

    /// What a page answers a request with, who asks being said, as LRCLIB turns away one that doesn't.
    async fn answer(&self, request: Request) -> Result<Value, Trouble> {
        let body = self.apis.page(request.with("User-Agent", &self.asker)).await?.body;
        match json::read(&body) {
            // An error page sent as an answer says nothing, unlike an answer that was cut short.
            None if body.trim_start().starts_with(|first| !"{[".contains(first)) => Ok(Value::Null),
            answer => answer.ok_or(Trouble::Unreadable),
        }
    }

    /// A page that only answers a request that looks like a browser's.
    async fn browser_page(&self, url: String) -> Result<String, Trouble> {
        Ok(self.apis.page(Request::get(url).like_a_phone()).await?.body)
    }
}

/// `found` as it would be shown now. A sheet kept when a mark such as "[Instrumental]" was still taken for words, and that mark is all
/// it holds, is an instrumental: looking it up again can't say more, and a blank sheet would show nothing. Nor are only credits words.
fn as_kept(found: &Found, song: &Song) -> Lyrics {
    let clean = cleaned(found, song, &[]).written_for_japan();
    let is_empty = clean.words.chars().all(is_blank) && clean.lines.iter().all(Line::is_blank);
    match is_empty {
        true if marks_instrumental(&found.words) => Lyrics::Instrumental,
        true => Lyrics::None,
        false => Lyrics::Found(clean),
    }
}

fn as_shown(lyrics: Lyrics) -> Lyrics {
    match lyrics {
        Lyrics::Found(found) => Lyrics::Found(found.written_for_japan()),
        lyrics => lyrics,
    }
}

/// These without any whose `key` one before has.
fn distinct_by<T, K: PartialEq>(all: impl IntoIterator<Item = T>, key: impl Fn(&T) -> K) -> Vec<T> {
    let mut kept: Vec<(K, T)> = Vec::new();
    for one in all {
        let key = key(&one);
        if kept.iter().all(|(known, _)| *known != key) {
            kept.push((key, one));
        }
    }
    kept.into_iter().map(|(_, one)| one).collect()
}
