//! Words found by reading a song's names again: a cover's original, and the song and singer a title or an artist's place names both.

#[cfg(test)]
mod tests;

use super::best::{Best, is_better_named};
use super::copies::Copy;
use super::look::{Look, Marks};
use super::recording::is_local_file;
use super::scripts::{has_japanese, has_latin, romanized_script};
use super::store::ArtistTie;
use super::timed::lines_of;
use super::{Finder, Found, Lyrics, Timing, distinct_by, is_same_length};
use crate::Song;
use crate::json::Json;
use crate::labels;
use crate::names::{artists, bare_title, cover_of, same, says_another_version};
use crate::notes::{Notes, word_list};
use crate::pattern::{Pattern, pattern};
use crate::players::credited_song;
use crate::text::{anycase, is_letter, is_space, normalize, starts_with_word, trim};
use crate::videos::names_no_artist;
use crate::web_access::Trouble;
use serde_json::Value;
use std::collections::BTreeSet;
use std::sync::LazyLock;

/// How many of a title's other parts are asked about with its first, as its artist; the song's singers come early.
const MAX_TITLE_PARTS: usize = 3;
const MAX_LABEL_CREDITS: usize = 4;
const MIN_LINE_LETTERS: usize = 10;
const MIN_LINE_WORDS: usize = 3;
const MIN_SOUNDTRACK_PREFIX_WORDS: usize = 2;
const MIN_SOUNDTRACK_PREFIX_LETTERS: usize = 6;
const SOUNDTRACK_ALTERNATE_WORDS: [&str; 4] = ["reprise", "version", "part", "pt"];
/// " (1984 Master)".
const MASTER_TAG_LENGTH: usize = 14;

/// Someone credited on an Apple Music song page, and their roles.
static CREDIT: LazyLock<Pattern> = LazyLock::new(|| pattern(r#""name":"([^"]+)","roleNames":\[([^\]]*)\]"#));
static WRITER: LazyLock<Pattern> = LazyLock::new(|| pattern("Songwriter|Composer|Lyricist"));

fn letters_in(text: &str) -> usize {
    text.chars().filter(|letter| is_letter(*letter)).count()
}

/// The words of a title that a pattern's spaces part.
fn words_in(text: &str) -> usize {
    text.split(is_space).filter(|word| !word.is_empty()).count()
}

fn names_a_singer(artist: &str) -> bool {
    !artist.chars().map(anycase).eq("topic".chars()) && !names_no_artist(artist) && !artists(artist).is_empty()
}

/// Another song, for which nothing is known of the recording but its length.
fn renamed(song: &Song, title: &str, artist: &str) -> Song {
    Song { title: title.to_string(), artist: artist.to_string(), url: None, recording_id: None, ..song.clone() }
}

/// Store-verified credits for one recording, with the store's track length.
struct VerifiedTrack {
    songs: Vec<Song>,
    length_ms: u64,
}

impl VerifiedTrack {
    fn of(track: &Value) -> Option<Self> {
        let artist = track.filled("artistName").filter(|artist| names_a_singer(artist))?;
        let length_ms = track.positive("trackTimeMillis")?;
        Some(Self { songs: vec![Song { length_ms: Some(length_ms), ..Song::new(&track.text("trackName"), artist) }], length_ms })
    }
}

/// " Song With Telugu Lyrics".
fn says_language_lyrics(tail: &str) -> bool {
    const LYRICS: &str = " Lyrics";
    let Some(rest) = starts_with_word(tail, " Song With ").map(|length| &tail[length..]) else { return false };
    let ends = rest.char_indices().rev().nth(LYRICS.len() - 1).filter(|(at, _)| starts_with_word(&rest[*at..], LYRICS).is_some());
    ends.is_some_and(|(at, _)| rest[..at].chars().all(is_letter))
}

/// Whether the store names a soundtrack's song with less than the label does, and what's left out names no other version.
fn is_soundtrack_prefix(track: &str, song: &str) -> bool {
    let name = trim(track);
    let words = name.split(is_space).filter(|word| word.contains(is_letter)).count();
    if words < MIN_SOUNDTRACK_PREFIX_WORDS && letters_in(name) < MIN_SOUNDTRACK_PREFIX_LETTERS {
        return false;
    }
    let Some(length) = starts_with_word(song, &format!("{name} ")) else { return false };
    let tail = &song[length..];
    !says_another_version(tail, "", "", true) && !word_list(tail).iter().any(|word| SOUNDTRACK_ALTERNATE_WORDS.contains(&word.as_str()))
}

fn master_tag(title: &str) -> Option<&str> {
    let tag = title.get(title.len().checked_sub(MASTER_TAG_LENGTH)?..)?;
    let year = tag.strip_prefix(" (")?.strip_suffix(" Master)")?;
    year.bytes().all(|digit| digit.is_ascii_digit()).then_some(tag)
}

/// The only one of these, or none.
fn only<T>(all: impl IntoIterator<Item = T>) -> Option<T> {
    let mut all = all.into_iter();
    all.next().filter(|_| all.next().is_none())
}

impl Finder {
    /// With no words of its own for a cover, the words of the song it covers.
    pub(super) async fn or_original(&self, found: Best, song: &Song, look: &Look, tie: &ArtistTie<'_>) -> Best {
        if matches!(found.lyrics, Lyrics::Found(_) | Lyrics::Unavailable) {
            return found;
        }
        self.original(song, look, tie).await.map_or(found, |original| Lyrics::Found(original).into())
    }

    /// The words of the song a cover covers, by its first singer: timed only when that recording is as long as this one, as a cover is
    /// sung in its own time.
    async fn original(&self, cover: &Song, look: &Look, tie: &ArtistTie<'_>) -> Option<Found> {
        let artist = self.covered_artist(cover, look, tie).await?;
        let title = cover_of(&cover.title).map_or_else(|| cover.title.clone(), |covered| covered.title);
        look.is_for_the_cover(Some(cover));
        let found = self.anywhere(&renamed(cover, &title, &artist), look, None).await.found();
        look.is_for_the_cover(None);
        Some(found?.of_the_original(cover))
    }

    /// Who first sang the song a cover covers: named in its title, or the first singer of a song of its name. A title that doesn't say
    /// it's a cover, as Marc Strain's "Smalltown Boy", may be the singer's own song of a famous name, as Haley Reinhart's "Creep" is
    /// next to Stone Temple Pilots': it's a cover only when that singer is far ahead and Apple credits their song to a writer of this
    /// one. One that says it is takes either: covers of a famous song can come close to its singer's own count, and the writers still
    /// tell.
    async fn covered_artist(&self, cover: &Song, look: &Look, tie: &ArtistTie<'_>) -> Option<String> {
        let covered = cover_of(&cover.title);
        let says_so = covered.is_some();
        let (title, artist) = covered.map_or_else(|| (cover.title.clone(), None), |covered| (covered.title, covered.artist));
        if artist.is_some() {
            return artist;
        }
        let first = self.first_singer(&title, cover, look, tie).await?;
        let is_theirs =
            says_so && first.is_far_ahead || (says_so || first.is_far_ahead) && self.is_written_by_the_same(cover, first.id, tie).await;
        is_theirs.then_some(first.artist)
    }

    /// Whether Apple credits a cover, as the iTunes Store has it, and another of the store's songs to a writer in common.
    async fn is_written_by_the_same(&self, cover: &Song, id: i64, tie: &ArtistTie<'_>) -> bool {
        let Some(own) = self.in_store(cover, Some(tie)).await else { return false };
        let theirs = self.writers_of(id).await;
        !theirs.is_empty() && !self.writers_of(own.id).await.is_disjoint(&theirs)
    }

    /// Who Apple Music's page for one of the store's songs says wrote it; none when it says none, or won't answer.
    async fn writers_of(&self, id: i64) -> BTreeSet<String> {
        let page = self.browser_page(format!("https://music.apple.com/us/song/{id}")).await.unwrap_or_default();
        let credits = CREDIT.all_in(&page).into_iter().filter_map(|credit| CREDIT.two_groups(&page[credit]));
        credits.filter(|(_, roles)| WRITER.is_in(roles)).map(|(name, _)| name.to_lowercase()).collect()
    }

    /// A video title or a player's artist field can name both the song and the singer.
    pub(super) async fn or_embedded_credit(&self, found: Best, song: &Song, look: &Look) -> Best {
        if found.lyrics != Lyrics::None {
            return found;
        }
        let words = match labels::video_file_names(&song.title).filter(|_| is_local_file(song)) {
            Some((artist, title)) => self.full_credit(&Song { title: title.to_string(), artist: artist.to_string(), ..song.clone() }).await,
            None => self.embedded_credit(song, look).await,
        };
        words.map_or(found, |words| Lyrics::Found(words).into())
    }

    async fn embedded_credit(&self, song: &Song, look: &Look) -> Option<Found> {
        if let Some(names) = self.in_time(self.named_in_title(song)).await.flatten() {
            let found = self.anywhere(&names, look, None).await.found();
            if found.is_some() {
                return found;
            }
        }
        let found = self.label_song(song).await;
        if found.is_some() {
            return found;
        }
        // A dash can belong to the artist. "Song - Singer" is only tried after the full credit failed.
        let credit = credited_song(&song.artist).filter(|credit| credit.title == song.title && names_a_singer(&credit.artist))?;
        self.anywhere(&Song { artist: credit.artist, ..song.clone() }, look, None).await.found()
    }

    /// The song and artist a title names, as LRCLIB has them: the whole title as one of its artists' names then one of their songs, or
    /// the other way around, or, for a title in parts apart by bars, its first part and another, one the song and the other the
    /// artist. None when none is, or the title is one word.
    async fn named_in_title(&self, song: &Song) -> Option<Song> {
        // A title of one word can't name both an artist and a song, so LRCLIB isn't asked again for it. One in parts has the bars'
        // spaces.
        if words_in(trim(&song.title)) < 2 {
            return None;
        }
        let parts = labels::parts(&song.title);
        // "Love Song (Live)" can also read as "Love Song" by Live. A version tag is not an artist credit.
        let bare = bare_title(&song.title);
        let is_version = bare != song.title && Notes::new(trim(&song.title).strip_prefix(bare.as_str()).unwrap_or(&song.title)).is_label();
        let is_theirs = |copy: &Copy| !(is_version && same(&bare, &copy.title));
        if parts.len() < 2 {
            let copies = self.copies_saying(&song.title).await.ok().flatten()?;
            let copy = copies.iter().find(|copy| copy.is_named_in(&song.title) && is_theirs(copy))?;
            return Some(renamed(song, &copy.title, &copy.artist));
        }
        for other in parts[1..].iter().take(MAX_TITLE_PARTS) {
            let copies = self.copies_saying(&format!("{} {other}", parts[0])).await.ok().flatten()?;
            if let Some(copy) = copies.iter().find(|copy| copy.is_named_by(parts[0], other) && is_theirs(copy)) {
                return Some(renamed(song, &copy.title, &copy.artist));
            }
        }
        None
    }

    /// The words of the song a label's title names first, without what it says of the upload, "Film: Song Full Song | Singers", on
    /// YouTube Music, where film songs have theirs and nothing else has any. Asked by the player's artist first, a singer or the
    /// channel that uploads it, then by the title's other parts in turn, until one has words: a film's name may be credited with
    /// another take. A part that is the player's artist, in any case, accents or punctuation, isn't asked twice; one that holds more
    /// names than it, or another name with it, "Singer (feat. Other)", is. A player's artist or a part with no letter or digit names no
    /// one, and asked under it, another artist's song of the same name could be taken: it isn't asked.
    async fn label_song(&self, song: &Song) -> Option<Found> {
        let parts = labels::parts(&song.title);
        let title = labels::song_of(&parts)?;
        let names_someone = |name: &str| !artists(name).is_empty();
        let player = Some(song.artist.as_str()).filter(|artist| names_someone(artist));
        let is_another = |part: &&str| names_someone(part) && player.is_none_or(|player| normalize(part) != normalize(player));
        for artist in player.into_iter().chain(parts[1..].iter().copied().filter(is_another).take(MAX_LABEL_CREDITS)) {
            let found = self.words_on_youtube_music(&renamed(song, &title, artist), false).await;
            if found.is_some() {
                return found;
            }
        }
        None
    }

    /// When both player fields need reinterpreting, it takes evidence independent of the proposed credit.
    pub(super) async fn verified_credit(&self, song: &Song, look: &Look) -> Option<Found> {
        let verified = async {
            match self.soundtrack(song, look).await {
                Ok(None) => self.translated_master(song, look).await,
                track => track,
            }
        };
        let Some(Ok(Some(track))) = self.in_time(verified).await else { return self.lyric_in_title(song).await };
        // Where its last line is sung is held against the recording playing alone, which can be the longer one.
        let is_it = |found: &Found| {
            found.length_ms.is_some() && is_same_length(found.length_ms, Some(track.length_ms)) && found.is_timed_for(song.length_ms)
        };
        let mut best: Option<Found> = None;
        for credit in &track.songs {
            let Some(found) = self.verified_words(credit, is_it).await else { continue };
            let best = match &mut best {
                Some(best) if !is_better_named(best, &found, song) => best,
                best => best.insert(found),
            };
            // The time can run out while the other names are asked for.
            look.saw(best);
            if romanized_script(&best.words).is_none() && best.timing() >= Timing::Well {
                return Some(best.clone());
            }
        }
        best
    }

    /// Some players put a sung line in the title. Only a complete line can confirm the song in the artist field.
    async fn lyric_in_title(&self, song: &Song) -> Option<Found> {
        let credit = credited_song(&song.artist)?;
        let line = trim(&song.title);
        let is_line = letters_in(line) >= MIN_LINE_LETTERS && words_in(line) >= MIN_LINE_WORDS;
        if !is_line || same(line, &credit.title) || same(line, &credit.artist) || !names_a_singer(&credit.artist) {
            return None;
        }
        let has_line = |found: &Found| {
            found.is_timed_for(song.length_ms)
                && lines_of(&found.words).any(|sung| trim(sung) == line)
                && (found.lines.is_empty() || found.lines.iter().any(|sung| trim(&sung.text) == line))
        };
        self.verified_words(&Song { length_ms: song.length_ms, ..credit.clone() }, has_line).await
    }

    async fn verified_words(&self, song: &Song, accepts: impl Fn(&Found) -> bool) -> Option<Found> {
        match self.words_on_youtube_music(song, true).await.filter(&accepts) {
            None => self.full_credit(song).await.filter(accepts),
            found => found,
        }
    }

    /// Only LRCLIB answers naming both fields in full may lend words to a reconstructed credit.
    async fn full_credit(&self, song: &Song) -> Option<Found> {
        let looked = async {
            let mut copies = self.copies_of(song).await.ok().flatten()?;
            copies.retain(|copy| copy.is_full_credit(song));
            self.words_among(&copies, song, false, None, &Marks::default()).await?.found()
        };
        self.in_time(looked).await.flatten()
    }

    /// A label may credit just the actors and its channel. The film has to be in the soundtrack album itself.
    async fn soundtrack(&self, song: &Song, look: &Look) -> Result<Option<VerifiedTrack>, Trouble> {
        let parts = labels::parts(&song.title);
        let [first, film, actors, channel] = parts[..] else { return Ok(None) };
        if channel != song.artist || !actors.contains(',') {
            return Ok(None);
        }
        let Some(title) = labels::song_of(&parts).filter(|title| says_language_lyrics(first.strip_prefix(title.as_str()).unwrap_or(first)))
        else {
            return Ok(None);
        };
        let album = format!("{film} (Original Motion Picture Soundtrack)");
        let releases = [album.clone(), format!("{album} - EP"), format!("{album} - Single")];
        let found = self.songs_named(&format!("{title} {film}"), "us", look).await?;
        let on_album: Vec<&Value> = found.iter().filter(|track| releases.contains(&track.text("collectionName"))).collect();
        let exact: Vec<&&Value> = on_album.iter().filter(|track| track.text("trackName") == title).collect();
        let track = if exact.is_empty() {
            only(on_album.iter().filter(|track| is_soundtrack_prefix(&track.text("trackName"), &title)))
        } else {
            only(exact)
        };
        Ok(track.and_then(|track| VerifiedTrack::of(track)))
    }

    /// The artist field may be the Japanese title. It takes the same master, track and artist in both stores.
    async fn translated_master(&self, song: &Song, look: &Look) -> Result<Option<VerifiedTrack>, Trouble> {
        let Some(tag) = master_tag(&song.title) else { return Ok(None) };
        let is_in_latin = has_latin(&song.title[..song.title.len() - tag.len()]);
        if !song.artist.ends_with(tag) || !has_japanese(&song.artist) || !is_in_latin {
            return Ok(None);
        }
        let Some((in_us, in_japan)) = self.translated_master_pair(song, look).await? else { return Ok(None) };
        let Some(verified) = VerifiedTrack::of(&in_us) else { return Ok(None) };
        let primary = &verified.songs[0];
        let bare = |title: &str| title.strip_suffix(tag).unwrap_or(title).to_string();
        let by = in_japan.filled("artistName").filter(|artist| names_a_singer(artist));
        let singers = distinct_by([Some(primary.artist.as_str()), by].into_iter().flatten(), |artist| (*artist).to_string());
        let mut songs = vec![primary.clone(), Song { title: bare(&primary.title), ..primary.clone() }];
        songs.extend(singers.into_iter().map(|artist| Song {
            title: bare(&in_japan.text("trackName")),
            artist: artist.to_string(),
            ..primary.clone()
        }));
        Ok(Some(VerifiedTrack { songs, length_ms: verified.length_ms }))
    }

    async fn translated_master_pair(&self, song: &Song, look: &Look) -> Result<Option<(Value, Value)>, Trouble> {
        let of_name = |found: Vec<Value>, name: &str| only(found.into_iter().filter(|track| track.text("trackName") == name));
        if let Some(in_us) = of_name(self.songs_named(&song.title, "us", look).await?, &song.title)
            && let Some(in_japan) = self.verified_in_store(&in_us, "jp", &song.artist).await?
        {
            return Ok(Some((in_us, in_japan)));
        }
        let Some(in_japan) = of_name(self.songs_named(&song.artist, "jp", look).await?, &song.artist) else { return Ok(None) };
        Ok(self.verified_in_store(&in_japan, "us", &song.title).await?.map(|in_us| (in_us, in_japan)))
    }

    /// A track in another store, there under this title, with the same track and artist IDs.
    async fn verified_in_store(&self, track: &Value, store: &str, title: &str) -> Result<Option<Value>, Trouble> {
        let ids = |track: &Value| track.positive("trackId").zip(track.positive("artistId"));
        let Some(id) = track.whole("trackId").filter(|_| ids(track).is_some()) else { return Ok(None) };
        let found = self.itunes_lookup(id, store).await?;
        let other = only(found.objects("results")).filter(|other| ids(other) == ids(track) && other.text("trackName") == title);
        Ok(other.cloned())
    }
}
