//! Which videos play a song: a video's title names more, "Artist - Song (Official Video)".

use super::judge::Judge;
use super::recordings::{is_a_concerts, is_same_part, names_take, numbered_part_before_notes, says_take};
use super::rows::Row;
use super::same::{SAME_LENGTH_MS, is_in_another_script, is_same_recording_length, outside_brackets};
use super::scripts::{alias_text, has_latin, parenthesized_alias};
use crate::names::{
    artist_names, bare_title, lookup_artists, same, same_version, says_another_version, title_names, with_guests, without_article,
    without_edition_tag, without_featuring,
};
use crate::notes::{LIVE_WORDS, word_list};
use crate::pattern::{Pattern, caseless};
use crate::takes::{says_another, says_live, video_recording_notes};
use crate::text::{is_space, normalize, trim};
use std::collections::{BTreeSet, HashSet};
use std::sync::LazyLock;

/// What YouTube adds to an artist's own channel name.
const CHANNEL_SUFFIXES: [&str; 5] = ["topic", "vevo", "official", "music", "tv"];
/// What a video's title says of it besides the song's name, not another recording: "Official Video", "Lyrics", "Sub Español".
const TAGS: &str = "official video audio music lyric lyrics visualizer visualiser hd hq 4k mv pv clip videoclip full version feat ft \
                    the with on screen high quality remastered remaster sub subs subtitles subtitulado subtitulada legendado letra \
                    traduccion traducida translation espanol english eng romaji kanji";
/// The same, as other scripts write them.
static TAG_MARKS: LazyLock<Vec<String>> = LazyLock::new(|| {
    ["歌詞付き", "歌詞付", "歌詞", "公式", "字幕", "高音質", "日本語", "中日羅", "가사"].into_iter().map(normalize).collect()
});
const PRESENTATIONS: [&str; 4] = ["mv", "musicvideo", "officialmusicvideo", "musicvideo4kupgrade"];
/// The show a song is the theme of.
static SHOW: LazyLock<Pattern> = LazyLock::new(|| {
    caseless(concat!(
        r"[-–—(（]?\s{0,3}+(?:(?:TV ?アニメ|アニメ|映画|ドラマ)[「『][^「」『』]*+[」』](?:オープニング(?:テーマ)?|エンディング(?:テーマ)?|主題歌|OP|ED)|",
        r#"(?:TV Anime "[^"]*+" (?:Opening|Ending) Theme|From "[^"]*+"))[)）]?"#
    ))
});
const FIRST_TAKE: &str = "thefirsttake";

pub(super) fn is_tag(word: &str) -> bool {
    TAGS.split_whitespace().any(|tag| tag == word)
}

/// A year, as a video's title may give the song's: "1984".
fn is_year(word: &str) -> bool {
    word.len() == 4 && (word.starts_with("19") || word.starts_with("20")) && word.bytes().all(|digit| digit.is_ascii_digit())
}

fn is_past_ascii(letter: char) -> bool {
    !letter.is_ascii()
}

/// A title's letters without these names, the longest first.
fn without_names(title: &str, names: impl IntoIterator<Item = String>) -> String {
    let mut names: Vec<String> = names.into_iter().filter(|name| !name.is_empty()).collect();
    names.sort_by_key(|name| std::cmp::Reverse(name.chars().count()));
    names.iter().fold(normalize(title), |left, name| left.replace(name.as_str(), ""))
}

/// Whether `title` is in `name`: all its words, or, written in another script, the whole of it. A title that's only a tag
/// says too little to go on; "桜" says enough, as what else a video's title says in that script is looked at too.
fn is_title_in(title: &str, name: &str) -> bool {
    let bare = without_edition_tag(title);
    let letters = normalize(&bare);
    if letters.contains(is_past_ascii) {
        return normalize(name).contains(&letters);
    }
    let (words, said) = (word_list(&bare), word_list(name));
    !words.is_empty() && words.iter().all(|word| said.contains(word))
}

/// Whether one of the artist's names is in `name`.
fn is_artist_in(artist: &str, name: &str) -> bool {
    lookup_artists(artist).iter().any(|artist| is_title_in(&without_article(artist), name))
}

/// A song's title without the guests a video doesn't name: "(feat. Little Mix)" makes no "(Club Mix)" the song's.
fn without_guests_unsaid(title: &str, video: &str) -> String {
    let said = word_list(video);
    let is_said = word_list(&with_guests("", title)).iter().all(|word| word == "feat" || said.contains(word));
    if is_said { title.to_string() } else { without_featuring(title) }
}

/// The title a part of a video's gives after one of these artists.
fn credited_title<'t>(part: &'t str, artists: &HashSet<String>) -> Option<&'t str> {
    let (credit, title) = part.split_once(" - ")?;
    artists.contains(&normalize(credit)).then_some(trim(title))
}

/// Whether a name reads as a note, even when the store put it first.
fn is_note(name: &str) -> bool {
    let as_note = format!("Song ({name})");
    without_edition_tag(&as_note) != as_note || says_another(&as_note).is_some()
}

/// The two parts of a title that says itself twice.
fn two_parts(title: &str) -> Option<[&str; 2]> {
    let parts: Vec<&str> = title.split([',', '，']).collect();
    parts.try_into().ok()
}

fn before_trailing_word<'t>(title: &'t str, word: &str) -> Option<&'t str> {
    let start = title.len().checked_sub(word.len())?;
    let is_word = title.get(start..).is_some_and(|end| end.eq_ignore_ascii_case(word)) && title[..start].ends_with(is_space);
    is_word.then(|| title[..start].trim_end_matches(is_space))
}

fn without_lyrics_caption(title: &str) -> &str {
    let before = before_trailing_word(title, "video").unwrap_or(title);
    before_trailing_word(before, "lyrics").unwrap_or(title)
}

impl Judge<'_> {
    /// Whether a channel is the artist's own by its whole name, maybe with what YouTube adds to one: "Band - Topic",
    /// "BandVEVO".
    pub(super) fn is_the_artists(&self, row: &Row) -> bool {
        let uploader = normalize(&without_article(row.artist()));
        let mut names = self.names.wanted.all.iter();
        names.any(|name| uploader.strip_prefix(name.as_str()).is_some_and(|rest| rest.is_empty() || CHANNEL_SUFFIXES.contains(&rest)))
    }

    /// Whether a video, "Title | Channel • 1.2M views • 3:45", plays the song: one of its names in the title, nothing in it
    /// saying it's another version, and its artist the one who put it up, or named in the title of one as long as the song, as
    /// with its lyrics.
    pub(super) fn is_the_songs_video(&self, row: &Row, by_alias: bool) -> bool {
        row.id.is_some()
            && self.is_titled_as_a_video(&row.name, by_alias)
            && (self.is_the_artists(row)
                || self.names.artists.iter().any(|artist| is_artist_in(artist, &row.name))
                    && row.length.is_some()
                    && !self.names.lengths.is_empty()
                    && self.is_as_long(row))
    }

    /// Whether a video's title is the song's name and nothing else but such tags outside brackets, so "Perfect Day" isn't
    /// "Perfect"; what's in them, "(終わらない歌 An Endless Song)", is what it's called elsewhere or said of it.
    pub(super) fn is_titled_as_a_video(&self, title: &str, by_alias: bool) -> bool {
        let (titles, artists) = (&self.names.titles, &self.names.artists);
        if !titles.iter().any(|name| is_title_in(name, title) && self.is_as_live(name, title))
            || self.is_another_version_of_a_video(title)
            || self.has_an_unexpected_part(&[title.to_string()])
        {
            return false;
        }
        let untagged: Vec<String> = titles.iter().map(|name| without_edition_tag(name)).collect();
        let said: HashSet<String> = untagged.iter().chain(artists).flat_map(|name| word_list(name)).collect();
        let outside = outside_brackets(title);
        if word_list(&outside).iter().any(|word| !said.contains(word) && !is_tag(word) && !is_year(word)) {
            return false;
        }
        // Nor anything in another script, which has no words to tell apart: "桜の雨" isn't "桜". Named both ways,
        // "プラスティック・ラブ - Plastic Love", the other way is the song's name too.
        let known: Vec<String> = untagged.iter().map(|name| normalize(name)).collect();
        let mut halves: Vec<String> = title_names(trim(&outside)).iter().skip(1).map(|half| normalize(half)).collect();
        if !halves.iter().any(|half| known.contains(half)) {
            halves.clear();
        }
        let credited = artists.iter().flat_map(|artist| artist_names(artist)).map(|name| normalize(&without_article(&name)));
        let written = known.into_iter().chain(halves).chain(credited).chain(TAG_MARKS.iter().cloned());
        !without_names(&outside, written).contains(is_past_ascii)
            || self.repeats_a_bilingual_title(title)
            || by_alias && self.repeats_an_alias(title)
    }

    /// Whether a video is live when a name of the song is. A live word in the song's own name or its band's says nothing of a
    /// concert: "Live Forever" isn't "Live Forever (Live)", nor is Live's "Live - Song" their "Song (Live)".
    fn is_as_live(&self, name: &str, title: &str) -> bool {
        let live_words = |text: &str| word_list(text).iter().filter(|word| LIVE_WORDS.contains(&word.as_str())).count();
        let credits: HashSet<String> = self.names.artists.iter().map(|artist| normalize(artist)).collect();
        let is_credit = |field: &&str| credits.contains(&normalize(field));
        let of_the_song = live_words(&bare_title(name));
        let credited: usize = title.split(" - ").filter(is_credit).map(live_words).sum();
        of_the_song + credited == 0 || !says_live(name) || says_live(title) || live_words(title) > of_the_song + credited
    }

    /// Whether a store's bracketed alias proves a video, when both whole names and both credits agree.
    fn repeats_an_alias(&self, title: &str) -> bool {
        let Some(parts) = two_parts(title) else { return false };
        let artist = alias_text(&self.names.requested_artist);
        let credited = parts.map(|part| {
            let (credit, title) = part.split_once(" - ")?;
            (alias_text(credit).to_lowercase() == artist.to_lowercase()).then(|| alias_text(title))
        });
        let [Some(first), Some(second)] = credited else { return false };
        let requested = alias_text(&self.names.requested_title);
        self.names.titles.iter().filter_map(|name| parenthesized_alias(name)).any(|(native, alias)| {
            let (native, alias) = (alias_text(&native), alias_text(&alias));
            native != alias
                && alias == requested
                && BTreeSet::from([&native, &alias]) == BTreeSet::from([&first, &second])
                && self.is_plainly_named(&native)
                && self.is_plainly_named(&alias)
        })
    }

    /// Ask the ordinary video check about a name alone, with the requested title still known.
    fn is_plainly_named(&self, name: &str) -> bool {
        let mut plain = self.names.clone();
        plain.titles = vec![plain.requested_title.clone(), name.to_string()];
        let title = format!("{} - {name}", plain.requested_artist);
        Judge { asked: self.asked, names: &plain }.is_titled_as_a_video(&title, false)
    }

    /// Whether a video repeats the artist before each store name. Whole names are compared, so 愛 can't explain 愛愛.
    fn repeats_a_bilingual_title(&self, title: &str) -> bool {
        let artists: HashSet<String> = self.names.artists.iter().map(|artist| normalize(artist)).collect();
        let Some([first, second]) = two_parts(title) else { return false };
        let Some((first, second)) = credited_title(first, &artists).zip(credited_title(second, &artists)) else { return false };
        let (latin, other) = if is_in_another_script(first) { (second, first) } else { (first, second) };
        if is_in_another_script(latin) || !is_in_another_script(other) || !has_latin(latin) {
            return false;
        }
        let titles = BTreeSet::from([normalize(latin), normalize(other)]);
        self.names.titles.iter().any(|name| {
            let pair: Vec<&str> = name.split(" - ").map(trim).collect();
            pair.len() == 2
                && pair.iter().map(|half| normalize(half)).collect::<BTreeSet<_>>() == titles
                && !pair.iter().any(|half| is_note(half))
        })
    }

    pub(super) fn is_another_version_of_a_video(&self, name: &str) -> bool {
        let artists = self.names.artists.join(" ");
        let unfeatured = without_featuring(name);
        let is_another = |title: &String| {
            says_another_version(name, title, &artists, true)
                || says_another_version(&unfeatured, &without_guests_unsaid(title, &unfeatured), &artists, true)
        };
        self.is_another_edition_of_a_video(name) || self.names.titles.iter().all(is_another)
    }

    pub(super) fn is_another_edition_of_a_video(&self, name: &str) -> bool {
        let mut notes = video_recording_notes(name);
        if notes.contains(FIRST_TAKE) && normalize(&self.names.requested_title).contains("fromthefirsttake") {
            notes.remove(FIRST_TAKE);
        }
        !notes.is_empty() && !self.names.titles.iter().any(|title| video_recording_notes(title).is_superset(&notes))
    }

    /// With a catalog recording to compare to, a video less than half as long cannot be the whole song.
    pub(super) fn is_too_short(&self, row: &Row) -> bool {
        let shortest = self.names.lengths.iter().min();
        row.length.zip(shortest).is_some_and(|(length, recorded)| length < recorded / 2)
            && !self.names.titles.iter().any(|title| says_take(title))
    }

    /// Whether a video is too short for a link to a concert's song: a song has as many lengths as concerts, and one of another
    /// is titled alike. A longer one can hold the applause.
    pub(super) fn is_of_a_shorter_concert(&self, row: &Row) -> bool {
        is_a_concerts(self.asked.song)
            && self.asked.length.zip(row.length).is_some_and(|(wanted, length)| wanted.saturating_sub(length) > SAME_LENGTH_MS)
    }

    pub(super) fn is_a_different_recording(&self, row: &Row) -> bool {
        self.is_another_edition_of_a_video(&row.name) || self.is_too_short(row)
    }

    /// Whether a video names the song. It can give the artist, title and recording label in three fields.
    pub(super) fn is_a_video_of_the_song(&self, row: &Row) -> bool {
        self.names_the_title(row) || row.name.split(" - ").any(|field| self.names.titles.iter().any(|title| same(title, field)))
    }

    /// A video's title without a whole known artist before it; recording and language labels stay.
    fn recording_title(&self, title: &str) -> String {
        let known: HashSet<String> =
            self.names.artists.iter().map(|artist| normalize(artist)).filter(|artist| !artist.is_empty()).collect();
        let is_after_the_artist = |at: &usize| known.contains(&normalize(&title[..*at]));
        if let Some(open) = title.find(['「', '『']).filter(is_after_the_artist) {
            let close = if title[open..].starts_with('「') { '」' } else { '』' };
            let inside = &title[open + '「'.len_utf8()..];
            if let Some((name, after)) = inside.split_once(close) {
                let after = if PRESENTATIONS.contains(&normalize(after).as_str()) { "" } else { after };
                return normalize(&format!("{name}{after}"));
            }
        }
        let mut dashes = title.match_indices(['-', '–', '—']);
        if let Some((at, dash)) = dashes.find(|(at, _)| is_after_the_artist(at)) {
            return normalize(&title[at + dash.len()..]);
        }
        let video = title.to_ascii_lowercase().find(" mv ").filter(is_after_the_artist);
        normalize(video.map_or(title, |at| &title[at + " MV ".len()..]))
    }

    /// Whether two videos play one recording, by their titles and every known length.
    pub(super) fn is_one_recording(&self, first: &Row, other: &Row) -> bool {
        let (title, others) = (self.recording_title(&first.name), self.recording_title(&other.name));
        let known: Vec<String> = self.names.titles.iter().map(|title| normalize(title)).collect();
        if title != others && !(known.contains(&title) && known.contains(&others)) {
            return false;
        }
        let Some(length) = other.length else { return first.length.is_none() && title == others };
        let wanted = self.asked.length.map_or_else(|| self.names.lengths.clone(), |length| vec![length]);
        first.length.is_none_or(|first| is_same_recording_length(Some(length), first))
            && (wanted.is_empty() || wanted.iter().any(|&wanted| is_same_recording_length(Some(length), wanted)))
    }

    /// Whether a video is titled just as the song and as long, so it's sure beside song rows nothing tells apart.
    pub(super) fn is_a_sure_video(&self, video: &Row) -> bool {
        let title = self.recording_title(&video.name);
        let is_as_long = |&wanted: &u64| is_same_recording_length(video.length, wanted);
        video.length.is_some()
            && self.names.titles.iter().any(|name| normalize(name) == title)
            && !self.is_another_version_of_a_video(&video.name)
            && self.asked.length.as_ref().map_or_else(|| self.names.lengths.iter().any(is_as_long), is_as_long)
    }

    /// Whether a video may be the song when the song rows' lengths, `rejected`, aren't the link's.
    pub(super) fn is_a_video_as_long(&self, row: &Row, rejected: &[u64]) -> bool {
        let Some(length) = row.length.filter(|_| !self.is_another_edition_of_a_video(&row.name)) else { return false };
        // Without a matching catalog length, only the artist's own video can be the shorter edit.
        if !self.names.lengths.is_empty() && !self.is_as_long(row) {
            let shorter_by = rejected.iter().min().map_or(0, |shortest| shortest.saturating_sub(length));
            return shorter_by > SAME_LENGTH_MS && self.asked.fits(row) && self.is_the_songs_video(row, false);
        }
        let is_own = self.is_the_artists(row);
        if is_own && self.names.is_on_apple && self.recording_title(&row.name) == normalize(&self.names.requested_title) {
            return true;
        }
        self.asked.length.is_some_and(|wanted| length.abs_diff(wanted) <= SAME_LENGTH_MS)
            && (self.is_titled_as_a_video(&row.name, true) || is_own && self.is_explicitly_named(row))
            && (is_own || !rejected.iter().any(|&other| is_same_recording_length(Some(length), other)))
    }

    /// Whether a video's title gives the song's whole name among what else it says.
    pub(super) fn is_explicitly_named(&self, row: &Row) -> bool {
        // A show called ライブ does not make its theme a live recording. Keep separate recording notes.
        let named = SHOW.replaced(&row.name, " ");
        title_names(trim(&named)).iter().any(|title| {
            let bare = bare_title(title);
            let base = bare_title(without_lyrics_caption(&bare));
            let base = base.split('～').next().unwrap_or_default();
            let part = numbered_part_before_notes(title);
            let is_known = |known: &String| {
                same_version(known, title, "")
                    || same(known, base)
                    || is_same_part(numbered_part_before_notes(known).as_ref(), part.as_ref())
            };
            (self.names.titles.iter().any(is_known) || self.is_another_latin_spelling(base) || self.is_the_japanese_title(base))
                && !self.is_another_edition_of_a_video(title)
        })
    }

    /// Whether a title all in kana reads as the song's Japanese one.
    fn is_the_japanese_title(&self, title: &str) -> bool {
        !title.is_empty()
            && title.chars().all(|letter| ('\u{3040}'..='\u{30ff}').contains(&letter))
            && self.names.romanized(self.asked.guide).is_some_and(|known| same(known, &self.asked.guide.japanese(title)))
    }

    /// What remains of a video's title, brackets too, after removing known names and tags.
    fn unconfirmed_text(&self, title: &str) -> String {
        let untagged = self.names.titles.iter().map(|title| without_edition_tag(title));
        let known: Vec<String> = untagged.chain(self.names.artists.iter().flat_map(|artist| artist_names(artist))).collect();
        let said: HashSet<String> = known.iter().flat_map(|name| word_list(name)).collect();
        let mut words = word_list(title);
        words.retain(|word| !said.contains(word) && !is_tag(word));
        let left = without_names(title, known.iter().map(|name| normalize(name)).chain(TAG_MARKS.iter().cloned()));
        left.chars().filter(|&letter| is_past_ascii(letter)).collect::<String>() + &words.join(" ")
    }

    /// Whether a store that failed could have said that a fan's video isn't the song's. A title can hide an unconfirmed name in
    /// brackets, as on a piano upload.
    pub(super) fn could_be_unconfirmed(&self, title: &str) -> bool {
        self.names.could_be_named(&self.unconfirmed_text(title))
    }

    /// Whether a video could be the artist's own, by a name a store that failed would have given.
    pub(super) fn could_be_the_artists(&self, row: &Row) -> bool {
        if row.id.is_none() || !self.asked.recording.is_video(row) {
            return false;
        }
        let is_known = self.is_the_artists(row);
        let channel = row.artist().strip_suffix(crate::videos::TOPIC).unwrap_or(row.artist());
        if !is_known && !self.names.could_be_named(channel) {
            return false;
        }
        if self.is_titled_as_a_video(&row.name, false) {
            return true;
        }
        if self.is_another_version_of_a_video(&row.name) || !self.could_be_unconfirmed(&row.name) {
            return false;
        }
        // Close videos can need both names. An artist's video may run long when one name is already known.
        is_known || row.length.is_some() && self.is_as_long(row) || self.reads_as_the_title(&row.name)
    }

    /// Whether a video says a take of the song none of its names do.
    pub(super) fn is_a_take_the_song_is_not(&self, row: &Row) -> bool {
        self.takes_of_a_video(&row.name).into_iter().any(|take| !self.names.titles.iter().any(|title| names_take(title, take)))
    }

    /// Whether the song is only known by Latin names while a video's title is in another script.
    pub(super) fn could_be_a_translation(&self, row: &Row) -> bool {
        is_in_another_script(&bare_title(&row.name)) && !self.names.titles.iter().any(|title| is_in_another_script(&bare_title(title)))
    }
}

#[cfg(test)]
mod tests {
    use super::super::judge::{Asked, Names};
    use super::super::rows::tests::row;
    use super::super::tests::NoOne;
    use super::*;
    use crate::Song;

    /// What a judge of a song by Band that goes by `titles` says.
    fn judged<T>(titles: &[&str], say: impl Fn(Judge<'_>) -> T) -> T {
        let song = Song::new(titles[0], "Band");
        let titles = titles.iter().map(|title| (*title).to_string()).collect();
        let names = Names { titles, artists: vec!["Band".to_string()], requested_title: song.title.clone(), ..Names::default() }.read();
        say(Judge { asked: &Asked::of(&song, &NoOne), names: &names })
    }

    #[test]
    fn a_year_is_four_digits_of_the_last_hundred_years_or_so() {
        assert!(is_year("1984") && is_year("2020"));
        for word in ["3000", "19845", "198", "19ab", "song"] {
            assert!(!is_year(word), "{word}");
        }
    }

    #[test]
    fn a_lyrics_video_is_captioned_so() {
        for title in ["Song Lyrics", "Song Lyrics Video", "Song lyrics　VIDEO"] {
            assert_eq!(without_lyrics_caption(title), "Song", "{title}");
        }
        for title in ["Song Video", "SongLyrics", "Lyrics", "愛"] {
            assert_eq!(without_lyrics_caption(title), title);
        }
    }

    #[test]
    fn a_title_said_twice_is_once_in_each_script() {
        let repeats = |name: &str, title: &str| judged(&["Love", name], |judge| judge.repeats_a_bilingual_title(title));
        assert!(repeats("愛 - Love", "Band - 愛, Band - Love") && repeats("Love - 愛", "Band - 愛, Band - Love"));
        assert!(!repeats("愛 - 恋 Love", "Band - 愛, Band - 恋 Love"));
        assert!(!repeats("Ai - Love", "Band - Ai, Band - Love"));
        assert!(!repeats("愛 - Love", "Band - 愛愛, Band - Love"));
        assert!(!repeats("愛 - Love", "Other - 愛, Band - Love"));
        assert!(!repeats("愛 - Live", "Band - 愛, Band - Live"));
    }

    #[test]
    fn a_note_the_song_has_too_makes_no_other_edition() {
        let is_another = |title: &str, video: &str| judged(&[title], |judge| judge.is_another_edition_of_a_video(video));
        assert!(is_another("Song", "Song - From THE FIRST TAKE") && !is_another("Song", "Song"));
        assert!(!is_another("Song - From THE FIRST TAKE", "Song - From THE FIRST TAKE"));
        assert!(!is_another("Song (2019 Remaster)", "Song (2019 Remaster)"));
        assert!(is_another("Song", "Song (Reprise)") && !is_another("Song (Reprise)", "Song (Reprise)"));
    }

    #[test]
    fn a_title_can_be_typed_with_long_marks_or_in_other_kana() {
        let is_named = |video: &str| {
            judged(&["Goodbye"], |judge| {
                let names = Names { japanese_title: Some("さようなら".to_string()), ..judge.names.clone() };
                Judge { names: &names, ..judge }.is_explicitly_named(&row(video, "Band", None))
            })
        };
        assert!(is_named("Goodbye (Official Video)") && is_named("Sayōnara") && is_named("サヨウナラ"));
        assert!(!is_named("Sayonara") && !is_named("サヨナラ") && !is_named("サヨウナラ 2"));
    }

    #[test]
    fn a_video_of_another_recording_isnt_sure_nor_could_be_the_artists() {
        let long = |name| row(name, "Band", Some(200_000));
        let judged_as_long = |title: &str, say: &dyn Fn(Judge<'_>)| {
            judged(&[title], |judge| {
                let names = Names { lengths: vec![200_000], ..judge.names.clone() };
                say(Judge { names: &names, ..judge });
            });
        };
        judged_as_long("Song: Live", &|judge| {
            assert!(judge.could_be_the_artists(&long("Song: Live")) && !judge.could_be_the_artists(&long("Song")));
        });
        // The same letters can say it's live.
        judged_as_long("Alive", &|judge| {
            assert!(judge.is_a_sure_video(&long("Alive")) && !judge.is_a_sure_video(&long("A Live")));
        });
    }

    #[test]
    fn the_artists_own_video_may_say_more_than_the_name() {
        let song = Song { length_ms: Some(200_000), ..Song::new("Song", "Band") };
        let names = Names { titles: vec!["Song".to_string()], artists: vec!["Band".to_string()], ..Names::default() }.read();
        let judge = Judge { asked: &Asked::of(&song, &NoOne), names: &names };
        let is_it = |name: &str, channel: &str| judge.is_a_video_as_long(&row(name, channel, Some(200_000)), &[]);
        assert!(is_it("Song", "Band") && is_it("Song - Film Theme", "Band"));
        assert!(!is_it("Band: Song - Film Theme", "Fan") && !is_it("Other", "Band"));
        // Every store answered, so none can have another name for this one.
        assert!(!judge.could_be_the_artists(&row("Other", "Band", Some(200_000))));
    }

    #[test]
    fn videos_with_no_length_are_one_recording_by_their_title_alone() {
        let is_one = |first: &str, other: &str| {
            judged(&["Love", "愛"], |judge| judge.is_one_recording(&row(first, "Band", None), &row(other, "Fan", None)))
        };
        assert!(is_one("Band - Love", "Love"));
        assert!(!is_one("Love", "愛"));
        judged(&["Love", "愛"], |judge| {
            assert!(judge.is_one_recording(&row("Love", "Band", None), &row("愛", "Fan", Some(200_000))));
            assert!(!judge.is_one_recording(&row("Love", "Band", Some(200_000)), &row("Love", "Fan", None)));
        });
    }
}
