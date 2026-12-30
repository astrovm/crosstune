//! The song and the artist a video's title and its channel name.

use crate::Song;
use crate::hangul::{is_syllable, romaja};
use crate::labels;
use crate::names;
use crate::notes::{word_list, written_words};
use crate::pattern::{Pattern, SPACES_START, caseless, pattern};
use crate::players;
use crate::takes::{Take, in_brackets, in_tags, sounds};
use crate::text::delimiters::{DASHES, Pairs, SPACED_DASHES, TAG, TAG_DASHES, VERSION};
use crate::text::{
    bracket_tags, digit_value, is_blank, is_digit, is_japanese, is_letter, is_line_break, is_space, last_line_start, letter_at,
    letter_before, line_end, normalize, spaces_end, spaces_start, trim,
};
use std::collections::HashSet;
use std::ops::Range;
use std::sync::LazyLock;

/// What YouTube adds to an artist's name for the channel of their songs, "Singer - Topic".
pub(crate) const TOPIC: &str = " - Topic";
const SONG_CLOSES: [char; 2] = ['」', '』'];
const MUSIC_TAG_WORDS: &str = r"\b(?:official|oficial|officiel|offiziell\w*|ufficiale|oficjalny|resmi|videoclip|videoclipe|clipe|audio|lyrics?|letra|visuali[sz]er|mv|m/v)\b|клип|официальн|رسمي|كليب|公式|官方|歌詞|歌词|가사|뮤직비디오";
const MAX_FILE_TRACK_DIGITS: usize = 3;
const SAYS_VERSION: [&str; 2] = ["ver", "version"];
/// The languages a song is sung in, as Korean labels write them after a video's name: "MV (Chinese ver.)", "MV (JPN Ver.)".
const SUNG_IN: [&str; 17] = [
    "chinese", "china", "chn", "cn", "mandarin", "english", "eng", "en", "japanese", "japan", "jpn", "jp", "korean", "kor", "kr",
    "spanish", "thai",
];
/// The words of an edition: "2009 Stereo Mix", "Original Mono Single Version", "En Vivo Remasterizado".
const EDITION_NOTES: &str = "mono stereo mix mixes mixdown version ver original album single edit master mastered recording take promo lp ep digital \
    audio sound true full in high quality hq hd uk us short extended early alternate enhanced inch rpm live en ao vivo directo concert \
    concierto acoustic acustico acustica acoustique unplugged instrumental demo";

/// The artist on the first line, and the song in the first 「」 or 『』 after them with something in it: "YOASOBI「アイドル」".
static BRACKETED_SONG: LazyLock<Pattern> =
    LazyLock::new(|| pattern(&format!(r"^(?>(.*?){SPACES_START}\s*+[「『](?![」』]))([^」』]++)[」』](?s:.*)")));
static MUSIC_TAG: LazyLock<Pattern> = LazyLock::new(|| caseless(&format!("(?:{MUSIC_TAG_WORDS})")));
static VIDEO_NOISE: LazyLock<Pattern> =
    LazyLock::new(|| caseless(&format!(r"{MUSIC_TAG_WORDS}|\b(?:video|subtitulado|sub\.?\s*esp\w*|sub\.?\s+español|hd|hq|4k)\b")));
/// The same said without brackets at the end, "Song Official Music Video", maybe after a "|" or a dash.
static TRAILING_VIDEO_NOISE: LazyLock<Pattern> = LazyLock::new(|| {
    caseless(
        r"(?<!\s)\s*(?:[|\-–]\s*)?\b(?:official\s+(?:music\s+|lyric\s+)?(?:video|audio|visuali[sz]er)|lyric\s+video|music\s+video|animated\s+video|video\s*oficial|video\s*clip(?:\s+oficial)?|audio\s+oficial)\s*$",
    )
});
/// What a title may end on after its song: "- Lyrics |HD|", a bare "Lyrics", "HD" or "4K".
static TRAILING_QUALITY: LazyLock<Pattern> =
    LazyLock::new(|| caseless(r"(?<!\s)(?:(?:\s*[|\-–]\s*|\s+)lyrics?\s*(?:\|?\s*(?:hd|4k)\s*\|?)?|\s+(?:full\s+)?(?:hd|hq|4k))\s*$"));
/// A subtitles tag and what follows it, "Song // Sub Español + Lyrics // Video Oficial".
static SUBTITLES: LazyLock<Pattern> = LazyLock::new(|| caseless(r"(?<!\s)\s*+(?://|\|\|?)\s*+sub\.?\s*+(?:esp|español).*$"));
/// A track number before "Artist - Song" on an album upload, "07 - Song - Artist" but not "2814 - Song".
static TRACK_NUMBER: LazyLock<Pattern> = LazyLock::new(|| pattern(r"^\d{1,2}\s*-\s+(?=.*\s-\s)"));
/// A zero-padded track number glued to the song, "06 Una señal".
static PADDED_TRACK: LazyLock<Pattern> = LazyLock::new(|| pattern(r"^0\d\s+"));
static MUSIC_SIGN: LazyLock<Pattern> =
    LazyLock::new(|| caseless(r"\b(official|lyrics?|visuali[sz]er|mv|m/v|audio|music\s+video|remaster(ed)?|remix|feat\.|ft\.)(\b|\s|$)"));
static AUDIO_EXTENSION: LazyLock<Pattern> = LazyLock::new(|| caseless(r"\.(?:mp3|m4a|aac|flac|ogg|opus|wav|wma|aiff|ape)$"));
/// A dash after a name's last letter and before a space, "Artist- Song"; one in a name has none after it.
static GLUED_DASH: LazyLock<Pattern> = LazyLock::new(|| pattern(r"(?<=[\p{L}\p{N}.])[-–—]\s+(?=\S)"));
/// No artist, or a compilation's many, as music stores and taggers name them.
static NO_ONE: LazyLock<Pattern> = LazyLock::new(|| {
    caseless(
        "<unknown>|unknown(?: artist)?|various(?: artists?)?|v\\.?\\s?a\\.?|v/a|varios(?: artistas)?|vários artistas|\
         verschiedene(?: interpreten| künstler)?|artistes (?:divers|variés)|artisti vari|diverse artiesten|różni wykonawcy|\
         çeşitli sanatçılar|разные исполнители|विभिन्न कलाकार|berbagai artis|ヴァリアス・アーティスト|여러 아티스트|群星|羣星",
    )
});

pub(crate) fn names_no_artist(artist: &str) -> bool {
    let artist = trim(artist);
    artist.is_empty() || NO_ONE.is_all(artist)
}

/// Whether `word` is one a caption says, "Lyrics" or "Official Video", with no arbitrary word beside it.
pub(crate) fn is_caption_word(word: &str) -> bool {
    MUSIC_TAG.is_in(word) || TRAILING_VIDEO_NOISE.is_in(&format!("x {word}"))
}

/// Keep title words when reading a file's name. Recording captions are classified separately.
pub(crate) fn comparison_title(title: &str) -> String {
    without_audio_extension(&without_subtitles(title))
}

pub(crate) fn without_audio_extension(title: &str) -> String {
    AUDIO_EXTENSION.replaced(title, "")
}

/// A video's title says it's music: by a word for it, a "- Topic" or VEVO channel, a song in 「」, or a dash if `by_dash`.
pub(crate) fn says_music(title: &str, channel: &str, by_dash: bool) -> bool {
    channel.ends_with(TOPIC)
        || channel.ends_with("VEVO")
        || MUSIC_SIGN.is_in(title)
        || bracketed_song(title).is_some()
        || by_dash && spaced_separator(title).is_some_and(|dash| dash.start > 0)
        || bracket_tags(title, &TAG).into_iter().any(|tag| MUSIC_TAG.is_in(&title[tag]))
        || TRAILING_VIDEO_NOISE.is_in(title)
}

/// A title, with no blank song, to the end of the line its song in 「」 or 『』 closes on: the lines after it say nothing of
/// the song, so a Spotify page's title on that line is read as one.
pub(crate) fn song_line(title: &str) -> &str {
    let song = BRACKETED_SONG.groups_from(title, 0).and_then(|groups| groups.get(2).cloned().flatten());
    let Some(song) = song.filter(|song| names_one(&title[song.clone()])) else { return title };
    let after = song.end + '」'.len_utf8();
    title[after..].find(is_line_break).map_or(title, |at| &title[..after + at])
}

/// Read the track prefix after captions, so a song named "01 (Audio)" keeps its numeric title.
pub(crate) fn without_file_number(title: &str) -> &str {
    let rest = title.trim_start_matches(is_digit);
    let digits = title.len() - rest.len();
    let count = title[..digits].chars().count();
    if !(1..=MAX_FILE_TRACK_DIGITS).contains(&count) {
        return title;
    }
    let punctuation = rest.starts_with(['.', ')', '-']);
    let padded = count > 1 && title.starts_with(|letter| digit_value(letter) == Some(0));
    let after = digits + usize::from(punctuation);
    if !punctuation && !padded || !letter_at(title, after).is_some_and(is_space) {
        return title;
    }
    let start = spaces_end(title, after);
    let dashed = padded && title[start..].starts_with('-') && letter_at(title, start + 1).is_some_and(is_space);
    &title[if dashed { spaces_end(title, start + 1) } else { start }..]
}

/// A title without a subtitles tag and what follows it. Only the last line may follow it.
fn without_subtitles(title: &str) -> String {
    /// How many letters, not counting spaces, the tag reads before the rest of the line: "|| sub. español".
    const LETTERS: usize = 16;
    match SUBTITLES.find_from(title, before_letters(title, last_line_start(title), LETTERS)) {
        Some(found) => without(title, &found),
        None => title.to_string(),
    }
}

fn without(text: &str, range: &Range<usize>) -> String {
    format!("{}{}", &text[..range.start], &text[range.end..])
}

/// Where `text` is `letters` letters before `end`, not counting spaces: a pattern that reads no more of them from where it
/// starts starts after there.
fn before_letters(text: &str, end: usize, letters: usize) -> usize {
    let mut counted = text[..end].char_indices().rev().filter(|(_, letter)| !is_space(*letter));
    counted.nth(letters - 1).map_or(0, |(at, _)| at)
}

/// A title without the tags that say what the video is, and the spaces before each: "Song (Official Video)" is "Song".
fn without_video_noise(text: &str, pairs: &Pairs) -> String {
    let mut kept = String::with_capacity(text.len());
    let mut from = 0;
    for tag in bracket_tags(text, pairs) {
        kept.push_str(&text[from..tag.start]);
        if VIDEO_NOISE.is_in(&text[tag.clone()]) {
            kept.truncate(spaces_start(&kept, kept.len()));
        } else {
            kept.push_str(&text[tag.clone()]);
        }
        from = tag.end;
    }
    kept.push_str(&text[from..]);
    kept
}

/// A title without what it ends on after the song, again until it ends on none: "Song Official Video HD" is "Song".
fn without_trailing_noise(text: &str) -> String {
    /// How many letters each pattern reads before the end, not counting spaces: "|Lyrics|HD|", "|OfficialMusicVisualizer".
    const QUALITY: usize = 12;
    const VIDEO: usize = 25;
    let mut kept = text.to_string();
    loop {
        let before = kept.len();
        for (noise, letters) in [(&TRAILING_QUALITY, QUALITY), (&TRAILING_VIDEO_NOISE, VIDEO)] {
            if let Some(found) = noise.find_from(&kept, before_letters(&kept, line_end(&kept), letters)) {
                kept.replace_range(found, "");
            }
        }
        if let Some(dash) = dangling_dash(&kept, &TAG_DASHES) {
            kept.replace_range(dash, "");
        }
        kept.truncate(kept.trim_end_matches(is_blank).len());
        if kept.len() == before {
            return kept;
        }
    }
}

/// Where a dash `text` ends on starts, with the spaces before it, "Song -".
pub(crate) fn dangling_dash(text: &str, dashes: &[char]) -> Option<Range<usize>> {
    let after = spaces_start(text, line_end(text));
    let dash = after - letter_before(text, after).filter(|letter| dashes.contains(letter))?.len_utf8();
    let start = spaces_start(text, dash);
    (start < dash).then(|| start..spaces_end(text, after))
}

/// A title without the 「」 or 『』 its song would be read in while that has only spaces, "A「 」『Song』" being "A『Song』".
pub(crate) fn without_blank_song(title: &str) -> String {
    let mut kept = String::new();
    let mut from = 0;
    let mut at = 0;
    // Past the first line, a song's bracket opens only after spaces.
    let mut past_line = false;
    while let Some(letter) = letter_at(title, at) {
        let after = at + letter.len_utf8();
        let mut next = after;
        if matches!(letter, '「' | '『') {
            // From the open, which isn't a close.
            let Some(close) = title[after..].find(SONG_CLOSES).map(|found| after + found) else { break };
            let end = close + '」'.len_utf8();
            if close > after {
                if !title[after..close].chars().all(is_blank) {
                    break;
                }
                kept.push_str(&title[from..at]);
                from = end;
                at = end;
                continue;
            }
            next = end;
        }
        past_line = past_line || is_line_break(letter);
        if past_line && !is_space(letter) {
            break;
        }
        at = next;
    }
    kept + &title[from..]
}

/// Whether `song`, in 「」 or 『』, names one: anything but spaces and the bar that parts a title, "「|」".
fn names_one(song: &str) -> bool {
    song.chars().any(|letter| letter != '|' && !is_blank(letter))
}

/// The artist and the song of a title that names the song in 「」 or 『』. A "|" alone names none.
pub(crate) fn bracketed_song(title: &str) -> Option<(String, String)> {
    let text = without_blank_song(title);
    let (artist, song) = BRACKETED_SONG.two_groups(&text)?;
    let (artist, song) = if names_one(song) { (artist, song) } else { song_read_whole(&text)? };
    names_one(song).then(|| (artist.to_string(), song.to_string()))
}

/// The artist and the song in the first 「 or 『 on the first line, or after only spaces past it, that closes with no line
/// after it.
fn song_read_whole(text: &str) -> Option<(&str, &str)> {
    let last_break = text.rfind(is_line_break).unwrap_or(0);
    // The next close, one for all the opens before it.
    let mut close = 0;
    let mut past_line = false;
    for (at, letter) in text.char_indices() {
        if matches!(letter, '「' | '『') {
            let song = at + letter.len_utf8();
            if close < song {
                close = song + text[song..].find(SONG_CLOSES)?;
            }
            if close >= last_break {
                return Some((&text[..spaces_start(text, at)], &text[song..close]));
            }
        }
        past_line = past_line || is_line_break(letter);
        if past_line && !is_space(letter) {
            return None;
        }
    }
    None
}

/// The artist and the song of a title as Korean labels write a video's: "BTS (방탄소년단) 'Dynamite' Official MV", "BLACKPINK - 'How You
/// Like That' M/V". Only the word for its video right after them tells that the quotes hold the whole song.
fn quoted_song(title: &str) -> Option<(String, String)> {
    const QUOTES: [(char, char); 4] = [('\'', '\''), ('"', '"'), ('‘', '’'), ('“', '”')];
    let title = without_handle(title.trim_end_matches(is_blank));
    let mut said = title;
    // Past what says which of its videos it is, "Official MV (side A)".
    for tag in bracket_tags(title, &TAG).into_iter().rev() {
        if tag.end != said.len() {
            break;
        }
        said = title[..tag.start].trim_end_matches(is_blank);
    }
    let notes = trim(&title[said.len()..]);
    let said = without_last_word(said, &["mv", "m/v"])?;
    let said = without_last_word(said, &["official"]).unwrap_or(said);
    let (open, close) = QUOTES.into_iter().find(|&(_, close)| said.ends_with(close))?;
    let said = said.strip_suffix(close)?;
    let starts_a_word = |at: usize| letter_before(said, at).is_none_or(|before| is_blank(before) || TAG.closes.contains(&before));
    let (at, _) = said.match_indices(open).find(|&(at, _)| starts_a_word(at))?;
    let song = Some(trim(&said[at + open.len_utf8()..])).filter(|song| names_one(song))?;
    let before = trim(said[..at].trim_end_matches(|letter| is_blank(letter) || DASHES.contains(&letter)));
    // What says which recording it's of is the song's, beside the artist or after its video's word: "[Karaoke] Band", "MV (Live)".
    let beside = sounds_beside(before);
    let mut says = vec![song];
    says.extend(beside.iter().map(|tag| &before[tag.clone()]));
    if !in_tags(notes, true).is_empty() || !sounds(notes).is_empty() || says_language_sung(notes) {
        says.push(notes);
    }
    let artist = between(before, &beside).join(" ");
    Some((without_hangul_names(out_of_brackets(without_series(trim(&artist)))), says.join(" ")))
}

/// Whether a video's notes say it's sung in another language, "(Chinese ver.)". Languages alone, "(ENG/CHN)", are its subtitles'.
fn says_language_sung(notes: &str) -> bool {
    in_brackets(notes).into_iter().map(word_list).any(|words| {
        let has = |one: &[&str]| words.iter().any(|word| one.contains(&word.as_str()));
        has(&SAYS_VERSION) && has(&SUNG_IN)
    })
}

/// The tags in what's before a video's song that say which recording it is. One that says the name beside it is a name, "스피드 (SPEED)",
/// and so is one with nothing beside it, "[Karaoke] 'Star' MV".
fn sounds_beside(before: &str) -> Vec<Range<usize>> {
    let mut tags = bracket_tags(before, &TAG);
    tags.retain(|tag| says_another_sound(&before[tag.clone()]) || says_language_sung(&before[tag.clone()]));
    let beside: Vec<&str> = between(before, &tags).into_iter().map(|text| without_series(trim(text))).collect();
    let is_a_name = |tag: &str, at: usize| {
        // In a list each name is the one at the same place in the other, "Band & DAY6 (밴드 & 데이식스)", or else the one next to it.
        let said = every_name_in(&tag[1..tag.len() - 1]);
        let are_one = |(one, other): (&String, &String)| {
            is_surely_said_as(one, other) || is_surely_said_as(other, one) || !one.is_empty() && one.to_lowercase() == other.to_lowercase()
        };
        beside[at..at + 2]
            .iter()
            .map(|text| every_name_in(text))
            .any(|names| said.iter().zip(&names).any(are_one) || said.iter().rev().zip(names.iter().rev()).any(are_one))
    };
    // "[Guitar ver.]" is never one, though it can sound like it.
    let is_sound = |(at, tag): &(usize, &Range<usize>)| {
        let tag = &before[(*tag).clone()];
        word_list(tag).iter().any(|word| SAYS_VERSION.contains(&word.as_str())) || !is_a_name(tag, *at)
    };
    let sounds: Vec<Range<usize>> = tags.iter().enumerate().filter(is_sound).map(|(_, tag)| tag.clone()).collect();
    if between(before, &sounds).iter().any(|text| !trim(text).is_empty()) { sounds } else { Vec::new() }
}

/// The names in a text, parted at signs with no spaces too, "Band&DAY6".
fn every_name_in(text: &str) -> Vec<String> {
    names_in(&words_of(&SIGNS.iter().fold(text.to_string(), |text, &sign| text.replace(sign, &format!(" {sign} ")))))
}

/// What a text has before, between and after some places in it.
fn between<'t>(text: &'t str, places: &[Range<usize>]) -> Vec<&'t str> {
    let starts = std::iter::once(0).chain(places.iter().map(|place| place.end));
    let ends = places.iter().map(|place| place.start).chain([text.len()]);
    starts.zip(ends).map(|(start, end)| &text[start..end]).collect()
}

/// A video's artist without the series that some labels say first, "[STATION] aespa". One with no name after it is the name, "[Band]",
/// and so is one joined to the next, "[Band] & aespa".
fn without_series(artist: &str) -> &str {
    let first = bracket_tags(artist, &TAG).into_iter().next().filter(|tag| tag.start == 0 && artist.starts_with('['));
    let Some(tag) = first else { return artist };
    let after = &artist[tag.end..];
    let name = after.trim_start_matches(is_blank);
    let is_joined = name.split(' ').next().is_some_and(|word| ONLY_JOINS.contains(&word));
    if name == after || is_joined { artist } else { name }
}

/// A name that is all in brackets without them, "[Band]".
fn out_of_brackets(name: &str) -> &str {
    let is_a_tag = bracket_tags(name, &TAG).first().is_some_and(|tag| tag.len() == name.len());
    if is_a_tag { &name[1..name.len() - 1] } else { name }
}

fn has_hangul(text: &str) -> bool {
    text.contains(is_syllable)
}

/// What joins two names with no spaces too, right after a tag or between two scripts.
const SIGNS: [char; 5] = ['×', '&', '+', '/', ','];

/// A space inside a tag that's read as one word.
const IN_A_TAG: char = '\u{a0}';

/// An artist with each sign between two scripts as a word, "십센치&MONSTA X".
fn with_signs_apart(artist: &str) -> String {
    let is_latin = |letter: char| letter.is_ascii_alphanumeric();
    let letters: Vec<char> = artist.chars().collect();
    let is_between = |at: usize, is_before: &dyn Fn(char) -> bool, is_after: &dyn Fn(char) -> bool| {
        let before = at.checked_sub(1).is_some_and(|before| is_before(letters[before]));
        SIGNS.contains(&letters[at]) && before && letters.get(at + 1).is_some_and(|&after| is_after(after))
    };
    // One list written twice has a sign between two in Latin letters too, "로꼬&GRAY (Loco&GRAY)".
    if (0..letters.len()).any(|at| is_between(at, &is_latin, &is_latin)) {
        return artist.to_string();
    }
    let is_apart = |at: usize| is_between(at, &is_syllable, &is_latin) || is_between(at, &is_latin, &is_syllable);
    letters.iter().enumerate().map(|(at, letter)| if is_apart(at) { format!(" {letter} ") } else { letter.to_string() }).collect()
}

/// Whether what comes after a tag ends its name, as in "(G)I-DLE" it doesn't.
fn ends_a_name(next: Option<char>) -> bool {
    next.is_none_or(|next| is_blank(next) || SIGNS.contains(&next) || "([".contains(next))
}

/// Whether a name goes on after a tag that starts it, in Latin letters both, "(G)I-DLE".
fn starts_with_a_latin_tag(name: &str) -> bool {
    let is_latin = |letter: char| letter.is_ascii_alphabetic();
    let tag = name.strip_prefix(['(', '[']).map(|name| name.trim_start_matches(is_latin));
    tag.and_then(|after| after.strip_prefix([')', ']'])).is_some_and(|name| name.starts_with(is_latin))
}

/// The words of an artist's names, with each comma apart. A tag in Hangul is one word, with what's in Hangul right after it, as in
/// "(여자)아이들", and one in Latin letters after Hangul is read without its brackets. A number after a word in Hangul is left out when the
/// other name says it too, "NCT 127 엔시티 127".
fn words_of(artist: &str) -> Vec<String> {
    let artist = with_signs_apart(artist);
    let artist = artist.as_str();
    let (mut kept, mut from) = (String::new(), 0);
    let (mut last, mut is_after_hangul) = (0, false);
    let is_listed_twice = artist.split(SIGNS).skip(1).any(starts_with_a_latin_tag);
    for tag in bracket_tags(artist, &TAG) {
        kept.push_str(&artist[from..tag.start].replace(is_blank, " "));
        if let Some(letter) = artist[last..tag.start].chars().rfind(|&letter| is_syllable(letter) || letter.is_ascii_alphabetic()) {
            is_after_hangul = is_syllable(letter);
        }
        last = tag.start;
        let (said, next) = (&artist[tag.clone()], artist[tag.end..].chars().next());
        if has_hangul(said) {
            let name = kept.strip_suffix(SIGNS).filter(|_| next.is_some_and(is_syllable)).map(str::len);
            // "Loco&(여자)아이들". One list written twice has one in Latin letters there too, "뉴진스&(여자)아이들 (NewJeans&(G)I-DLE)".
            if let Some(name) = name.filter(|_| !is_listed_twice) {
                kept.insert(name, ' ');
            }
            kept.push_str(if name.is_some() && is_listed_twice { "" } else { " " });
            kept.push_str(&said.replace(is_blank, "\u{a0}"));
            kept.push_str(if next.is_some_and(is_syllable) { "" } else { " " });
        } else if is_after_hangul && ends_a_name(next) {
            kept.push_str(&format!(" {} ", said[1..said.len() - 1].replace(is_blank, " ")));
        } else {
            kept.push_str(&said.replace(is_blank, " "));
        }
        from = tag.end;
        // "로꼬(Loco)&화사(Hwasa)".
        if let Some(sign) = next.filter(|next| SIGNS.contains(next)) {
            kept.push_str(&format!(" {sign} "));
            from += sign.len_utf8();
        }
    }
    kept.push_str(&artist[from..].replace(is_blank, " "));
    let kept = kept.replace(", ", " , ");
    let words: Vec<&str> = kept.split(' ').filter(|word| !word.is_empty()).collect();
    let is_after_hangul = |at: usize| at.checked_sub(1).is_some_and(|before| has_hangul(words[before]));
    let others: HashSet<&str> =
        (0..words.len()).filter(|&at| !is_after_hangul(at)).map(|at| words[at].trim_matches(['(', ')', '[', ']'])).collect();
    let is_said_again = |at: usize| words[at].chars().all(is_digit) && is_after_hangul(at) && others.contains(words[at]);
    (0..words.len()).filter(|&at| !is_said_again(at)).map(|at| words[at].to_string()).collect()
}

fn has_latin(text: &str) -> bool {
    text.contains(|letter: char| letter.is_ascii_alphabetic())
}

/// What only joins two artists' names, as "X" doesn't always.
const ONLY_JOINS: [&str; 2] = ["×", "&"];
const OTHER_JOINS: [&str; 11] = ["x", "+", "/", ",", "and", "with", "feat", "feat.", "ft", "ft.", "featuring"];

/// An artist with each name in Hangul left out where one in Latin letters is beside it, as other services write it: "BTS (방탄소년단)",
/// "지코 (ZICO)", "Crush 크러쉬 X 태연".
fn without_hangul_names(artist: &str) -> String {
    let words = words_of(artist);
    let of_names = signs_of_names(&words);
    // One before another, or before a tag in Hangul, is of the name too: "MONSTA X & Crush", "MONSTA X (몬엑)".
    let joins_two = |at: usize| of_names.contains(&at) || !is_a_join(&words[at]) && !is_a_tag_in_hangul(&words[at]);
    let is_a_sign = |at: &usize| is_a_join(&words[*at]) && !of_names.contains(at) && joins_two(at + 1);
    let mut joins: Vec<usize> = (1..words.len().saturating_sub(1)).filter(is_a_sign).collect();
    let in_tags = names_in_tags(artist);
    // "태연 & 비 (RAIN) & BoA".
    let of_lists =
        if in_tags.contains(&1) { HashSet::new() } else { signs_of_lists(&words, &joins, in_tags.iter().any(|&names| names != 0)) };
    joins.retain(|join| !of_lists.contains(join));
    let (mut kept, mut has_one) = (String::with_capacity(artist.len()), false);
    let mut start = 0;
    for end in joins.into_iter().chain([words.len()]) {
        let latin = (start..end).filter(|at| !has_hangul(&words[*at]) && !of_lists.contains(at));
        let latin: Vec<usize> = latin.collect();
        let is_an_end = |at: usize| at == 0 || at + 1 == words.len();
        let is_a_name = latin.iter().any(|&at| has_latin(&words[at]) && (!is_a_join(&words[at]) || is_an_end(at)));
        let latin: Vec<&str> = latin.iter().map(|&at| words[at].as_str()).collect();
        has_one |= is_a_name;
        let is_beside_another = is_a_name && latin.len() < end - start;
        kept.push_str(&if is_beside_another { out_of_brackets(&latin.join(" ")).to_string() } else { words[start..end].join(" ") });
        if let Some(join) = words.get(end) {
            kept.push_str(&format!(" {join} "));
        }
        start = end + 1;
    }
    if has_one { out_of_brackets(&kept.replace(" ,", ",").replace(IN_A_TAG, " ")).to_string() } else { artist.to_string() }
}

fn is_a_join(word: &str) -> bool {
    ONLY_JOINS.iter().chain(&OTHER_JOINS).any(|join| word.eq_ignore_ascii_case(join))
}

fn is_a_tag_in_hangul(word: &str) -> bool {
    has_hangul(word) && out_of_brackets(word) != word
}

/// The names among some words, each without its spaces, parted at every word that can join two.
fn names_in(words: &[String]) -> Vec<String> {
    words.split(|word| is_a_join(word)).map(<[String]>::concat).collect()
}

/// Which of an artist's words are the "X" of a name, as one in Hangul says: "MONSTA X 몬스타엑스".
fn signs_of_names(words: &[String]) -> HashSet<usize> {
    const X_IN_HANGUL: &str = "엑스";
    let names = names_in(words);
    let in_hangul: Vec<String> = names.iter().map(|name| name.chars().filter(|&letter| is_syllable(letter)).collect()).collect();
    let before = in_hangul.iter().find_map(|name| name.strip_suffix(X_IN_HANGUL)).map(sounds_of).unwrap_or_default();
    let after = in_hangul.iter().find_map(|name| name.strip_prefix(X_IN_HANGUL)).map(sounds_of).unwrap_or_default();
    let joins = (0..words.len()).filter(|&at| is_a_join(&words[at]));
    let is_of_a_name = |(beside, sign): &(&[String], usize)| {
        words[*sign].eq_ignore_ascii_case("x") && (is_said_as(&beside[0], &before) || is_said_as(&beside[1], &after))
    };
    names.windows(2).zip(joins).filter(is_of_a_name).map(|(_, sign)| sign).collect()
}

/// How many names an artist's tags in Latin letters have, each right after a name in Hangul: one is of that name, "비 (RAIN)", and more are a
/// list's, "로꼬, 화사 (Loco, Hwasa)".
fn names_in_tags(artist: &str) -> Vec<usize> {
    let is_after_hangul = |tag: &Range<usize>| artist[..tag.start].trim_end_matches(is_blank).ends_with(is_syllable);
    let tags = bracket_tags(artist, &TAG).into_iter().filter(|tag| is_after_hangul(tag) && ends_a_name(artist[tag.end..].chars().next()));
    tags.map(|tag| every_name_in(&artist[tag]).iter().filter(|name| has_latin(name)).count()).collect()
}

/// Which of the joins among an artist's words are inside a list in Hangul of the names in Latin letters beside it, "로꼬, 화사 (Loco,
/// Hwasa)". Those can have more signs, of their own: "로꼬 X 투모로우바이투게더 (Loco X TOMORROW X TOGETHER)".
fn signs_of_lists(words: &[String], joins: &[usize], is_a_list_in_brackets: bool) -> HashSet<usize> {
    let starts = std::iter::once(0).chain(joins.iter().map(|join| join + 1));
    let ends = joins.iter().copied().chain([words.len()]);
    let names: Vec<&[String]> = starts.zip(ends).map(|(start, end)| &words[start..end]).collect();
    let is_in_hangul = |name: &&[String]| name.first().is_some_and(|word| has_hangul(word));
    let in_hangul: HashSet<usize> =
        joins.iter().copied().zip(&names[1..]).filter(|(_, name)| is_in_hangul(name)).map(|(join, _)| join).collect();
    let mut scripts: Vec<bool> = names.iter().copied().flatten().map(|word| has_hangul(word)).collect();
    scripts.dedup();
    let are_two_lists = in_hangul.len() * 2 <= joins.len() && scripts.len() == 2 && !is_one_in_both(&names, is_a_list_in_brackets);
    if are_two_lists { in_hangul } else { HashSet::new() }
}

/// Whether the name where an artist's names go from one script to the other is one written in both, "Crush X Dean 딘 X 태연".
fn is_one_in_both(names: &[&[String]], is_a_list_in_brackets: bool) -> bool {
    let part = |name: &[String], in_hangul: bool| name.iter().filter(|word| has_hangul(word) == in_hangul).cloned().collect::<String>();
    let is_both = |name: &&&[String]| !part(name, false).is_empty() && !part(name, true).is_empty();
    // "Loco & Hwasa & 태연" has none.
    let Some(both) = names.iter().find(is_both) else { return true };
    // Whether one name can be the other, and how many letters it starts with as that is said.
    let alike = |latin: &[String], hangul: &[String]| {
        let (latin, hangul) = (part(latin, false).to_lowercase(), part(hangul, true));
        let (letters, read) = (latin.chars().filter(char::is_ascii_alphabetic), romaja(&hangul));
        (is_said_as(&latin, &sounds_of(&hangul)), letters.zip(read.chars()).take_while(|(one, other)| one == other).count())
    };
    // In two lists it's the first or the last of one that is the same of the other, "BoA, B.I 보아, 비아이".
    let own = alike(both, both);
    let ends = [names.first(), names.last()].into_iter().flatten();
    let is_closer = |end: (bool, usize)| if is_a_list_in_brackets { end.0 || !own.0 } else { end > own };
    let is_at_an_end = ends.flat_map(|name| [alike(name, both), alike(both, name)]).any(is_closer);
    // A tag that ends before the next name is only of the one before it, "Crush X BTS (방탄소년단) X 태연".
    !is_at_an_end || both.iter().any(|word| is_a_tag_in_hangul(word))
}

/// The consonants of a name in Hangul, each as the letters that Latin names write it with.
fn sounds_of(hangul: &str) -> Vec<&'static str> {
    /// Those letters, by the ones it's romanized with.
    const WRITTEN_AS: [(&str, &str); 10] = [
        ("gk", "gkcq"),
        ("n", "n"),
        ("d", "dt"),
        ("t", "t"),
        ("rl", "rl"),
        ("m", "m"),
        ("b", "bpvf"),
        ("p", "pfb"),
        ("s", "sctz"),
        ("jc", "jzgsct"),
    ];
    let written = |letter: char| WRITTEN_AS.iter().find(|(sound, _)| sound.contains(letter)).map(|&(_, letters)| letters);
    let mut sounds: Vec<&str> = romaja(hangul).chars().filter_map(written).collect();
    sounds.dedup();
    sounds
}

/// Whether a name in Latin letters has the sounds of one in Hangul, in order: "MONSTA" those of "몬스타".
fn is_said_as(name: &str, sounds: &[&str]) -> bool {
    const ALWAYS_SAID: &str = "bcdfgjklmnpqstvz";
    let mut said = 0;
    let says_all = name.to_lowercase().replace('x', "ks").chars().all(|letter| {
        let is_next = sounds.get(said).is_some_and(|sound| sound.contains(letter));
        said += usize::from(is_next);
        // One written twice is said once, "Class", and an "r" can go unsaid, "Monster".
        is_next || !ALWAYS_SAID.contains(letter) || sounds[..said].last().is_some_and(|sound| sound.contains(letter))
    });
    // One of vowels alone tells nothing.
    says_all && said == sounds.len() && said > 0
}

/// Whether a name in Latin letters is the one in Hangul beyond doubt, "SPEED" and "스피드", as a word for a recording can sound like a
/// short one, "[Live] 라비", or like one that starts otherwise, "스테이씨 (Acoustic)".
fn is_surely_said_as(name: &str, hangul: &str) -> bool {
    // With an "i", another vowel or neither.
    let start =
        |name: &str| ["i", "aeouwy"].iter().position(|vowels| name.starts_with(|first: char| vowels.contains(first.to_ascii_lowercase())));
    let said: String = hangul.chars().filter(|&letter| is_syllable(letter)).collect();
    let sounds = sounds_of(&said);
    sounds.len() > 2 && is_said_as(name, &sounds) && start(name) == start(&romaja(&said))
}

/// A title without the channel's handle that some labels end it with: "ITZY "WANNABE" M/V @ITZY".
fn without_handle(title: &str) -> &str {
    let kept = title.trim_end_matches(|letter| !is_blank(letter));
    if title[kept.len()..].starts_with('@') { kept.trim_end_matches(is_blank) } else { title }
}

/// A text without its last word and the spaces before it, when it's one of `words`.
fn without_last_word<'t>(text: &'t str, words: &[&str]) -> Option<&'t str> {
    let kept = text.trim_end_matches(|letter| !is_blank(letter));
    words.iter().any(|word| text[kept.len()..].eq_ignore_ascii_case(word)).then(|| kept.trim_end_matches(is_blank))
}

/// The song of a video a link is to, whose recording is the video's: "Song (8D AUDIO)" is no "Song".
pub(crate) fn linked(title: &str, channel: &str) -> Option<Song> {
    let mut kept = String::with_capacity(title.len());
    let mut from = 0;
    for tag in bracket_tags(title, &TAG) {
        if let Some(take) = take_beside_noise(&title[tag.clone()]) {
            kept.push_str(&title[from..tag.start]);
            kept.push_str(&take);
            from = tag.end;
        }
    }
    kept.push_str(&title[from..]);
    video(&kept, channel)
}

/// What a tag that says what the video is says of the recording too, "(8D)" for "(8D AUDIO)" and "(Live)" for "(Official Live
/// Video)".
fn take_beside_noise(tag: &str) -> Option<String> {
    /// What only goes with the noise, a sign of no letters too: "(Karaoke with Lyrics)", "(Live Music Video)", "(Live - HD)".
    const BESIDE_NOISE: [&str; 4] = ["", "with", "con", "music"];
    if !VIDEO_NOISE.is_in(tag) {
        return None;
    }
    let noiseless = VIDEO_NOISE.replaced(tag, " ");
    let words = noiseless.split(|letter| " ,;:|/()[]".contains(letter)).filter(|word| !word.is_empty());
    let mut words: Vec<&str> = words.skip_while(|word| normalize(word).is_empty()).collect();
    while words.last().is_some_and(|word| BESIDE_NOISE.contains(&normalize(word).as_str())) {
        words.pop();
    }
    let take = format!("({})", words.join(" "));
    says_another_sound(&take).then_some(take)
}

/// Whether a tag says the recording isn't the song's own: a dance's practice and a short cut have its sound.
fn says_another_sound(tag: &str) -> bool {
    !sounds(tag).is_empty() || in_tags(tag, true).iter().any(|take| !matches!(take, Take::Short | Take::Practice))
}

/// A song from a video's title and channel, which often put "Artist - Song" in the title.
pub(crate) fn video(title: &str, channel: &str) -> Option<Song> {
    read(title, channel, false)
}

/// The same, where a media session's title may be a station's caption or a recording's note, when `session_caption`.
pub(crate) fn read(title: &str, channel: &str, session_caption: bool) -> Option<Song> {
    // Removing one suffix can expose another: "Song Official Video HD" or "Song HD (Lyrics)". A blank song goes wherever
    // the title is cut down to one: as it's read, then once trimmed and cut of its noise.
    let quiet = without_video_noise(&without_subtitles(&without_blank_song(title)), &TAG);
    let raw = without_blank_song(&without_trailing_noise(trim(&quiet)));
    let raw = TRACK_NUMBER.replaced(trim(&raw), "");
    (!raw.is_empty()).then(|| named_with(&raw, channel, session_caption))
}

/// Split an artist credit without first discarding the title's bracketed words.
pub(crate) fn named(title: &str, channel: &str) -> Song {
    named_with(title, channel, false)
}

fn named_with(title: &str, channel: &str, session_caption: bool) -> Song {
    let author = channel.strip_suffix(TOPIC).unwrap_or(channel);
    let author = trim(author.strip_suffix("VEVO").unwrap_or(author));
    // Japanese videos name the song in brackets after the artist: "YOASOBI「アイドル」 Official Music Video".
    if let Some((artist, song)) = bracketed_song(title) {
        let artist = trim(&artist);
        return Song::new(trim(&song), if artist.is_empty() { author } else { artist });
    }
    if let Some((artist, song)) = quoted_song(title) {
        return Song::new(&song, if artist.is_empty() { author } else { &artist });
    }
    // Topic channels title songs by name alone, so a dash there is part of it, "Song - Remastered 2011"; anywhere, a dash
    // before only such a tag is. The tag is read past what a full-width bracket says of the video.
    let read = without_video_noise(title, &VERSION);
    let untagged = names::without_video_tags(&read);
    // On the artist's own channel it's their song named so, "Pavement - Stereo".
    let is_its_song = |dash: &Range<usize>| {
        ["mono", "stereo"].iter().any(|name| trim(&title[dash.end..]).eq_ignore_ascii_case(name))
            && names::same(&title[..dash.start], author)
    };
    let is_edition = separator(title).and_then(|dash| if is_its_song(&dash) { Some(false) } else { is_an_edition(&title[dash.end..]) });
    let tag_only = is_edition.unwrap_or_else(|| untagged != read && !SPACED_DASHES.iter().any(|dash| untagged.contains(dash)));
    let splits = !channel.ends_with(TOPIC) && (!tag_only || session_caption);
    let Some(dash) = separator(title).filter(|_| splits) else { return Song::new(title, author) };
    let (left, right) = (trim(&title[..dash.start]), trim(&title[dash.end..]));
    if session_caption && players::is_caption(left, right) {
        return Song { unnamed: true, ..Song::new(title, "") };
    }
    if tag_only { Song::new(title, author) } else { credited(title, author, left, right) }
}

/// Whether what follows a dash is an edition, "2009 Stereo Mix" or "En Vivo Remasterizado", or else a song named with a word of
/// one, "Stereo Love". None when its words, up to a bracket or another dash, don't say.
fn is_an_edition(text: &str) -> Option<bool> {
    let named = names::without_featuring(text);
    let note = named.split(|letter| TAG.opens.contains(&letter)).next().unwrap_or_default();
    let dash = SPACED_DASHES.iter().filter_map(|dash| note.find(dash)).min();
    // In every script, as "アイドル Stereo" is no edition either.
    let words = written_words(&note[..dash.unwrap_or(note.len())]);
    let is_remaster = |word: &String| word.starts_with("remaster");
    let is_an_editions =
        |word: &String| is_remaster(word) || word.chars().all(is_digit) || EDITION_NOTES.split_whitespace().any(|note| note == word);
    let is_remastered = words.iter().any(is_remaster);
    let says_its_sound = words.iter().any(|word| word == "mono" || word == "stereo");
    match words.iter().all(is_an_editions) {
        true => (dash.is_none() && (is_remastered || says_its_sound)).then_some(true),
        false => (says_its_sound && !is_remastered).then_some(false),
    }
}

fn credited(title: &str, author: &str, left: &str, right: &str) -> Song {
    /// Two sounds are enough here, as "アイドル - Idol", since a dash pairing two names is already a sign.
    const SOUNDS: usize = 2;
    // One song by two names, as YouTube Music titles Japanese ones, "プラスティック・ラブ - Plastic Love": by the channel.
    if names::sounds_alike(right, left, SOUNDS) || names::sounds_alike(left, right, SOUNDS) {
        return Song::new(title, author);
    }
    let left_is_author = names::same(left, author);
    // A label's multi-part upload ("Song - Film | Actors | Singers") names the song before the dash, not an artist.
    if labels::is_multi_part(title) && !left_is_author {
        return Song::new(title, author);
    }
    // "Song - Artist" when the artist is the channel and the left isn't: "Luz - Ciro y los Persas".
    let named_last = right.split_once(" - ").map_or(right, |(first, _)| first);
    if !author.is_empty() && names::same(trim(named_last), author) && !left_is_author {
        return Song::new(left, author);
    }
    let song = before_it_in_japanese(right).unwrap_or(right);
    let song = PADDED_TRACK.replaced(song, "");
    let quoted = song.strip_prefix('"').and_then(|song| song.strip_suffix('"'));
    Song::new(trim(quoted.unwrap_or(&song)), left)
}

/// The song, when the title says it all again in Japanese after it, artist and all: "Plastic Love 竹内まりや -
/// プラスティック・ラブ 1984" is "Plastic Love".
pub(crate) fn before_it_in_japanese(title: &str) -> Option<&str> {
    let dash = spaced_separator(title)?.start;
    let (first, rest) = title.split_at(dash);
    let artist = first.find(is_japanese)?;
    if !first[artist..].chars().all(|letter| is_japanese(letter) || is_blank(letter) || letter == '・') || !rest.contains(is_japanese) {
        return None;
    }
    let song = trim(&first[..artist]);
    song.contains(is_letter).then_some(song)
}

/// Where "Artist - Song" splits, or else at a dash typed right after the artist, "Artist- Song", as uploads often have it.
fn separator(title: &str) -> Option<Range<usize>> {
    spaced_separator(title).filter(|dash| dash.start > 0).or_else(|| match GLUED_DASH.all_in(&credit_dashes(title, false)).as_slice() {
        [dash] => Some(dash.clone()),
        _ => None,
    })
}

/// Where "Artist - Song" splits, but not at a dash inside brackets: "NOFX [Reggae & Ska - 2014 Mixtape]" is one name.
pub(crate) fn spaced_separator(title: &str) -> Option<Range<usize>> {
    let credit = credit_dashes(title, true);
    SPACED_DASHES.iter().filter_map(|dash| credit.find(dash).map(|at| at..at + dash.len())).min_by_key(|dash| dash.start)
}

/// A title with what's inside matched brackets hidden, and when `open_ascii` is set, what's inside unclosed ASCII ones too,
/// each byte in its place.
fn credit_dashes(title: &str, open_ascii: bool) -> String {
    let mut opens = vec![Vec::new(); VERSION.opens.len()];
    let mut opened = vec![0usize; title.len() + 1];
    let mut closed = vec![0usize; title.len() + 1];
    for (at, letter) in title.char_indices() {
        if let Some(kind) = VERSION.opens.iter().position(|&bracket| bracket == letter) {
            opens[kind].push(at + letter.len_utf8());
        } else if let Some(start) = VERSION.closes.iter().position(|&bracket| bracket == letter).and_then(|kind| opens[kind].pop()) {
            opened[start] += 1;
            closed[at] += 1;
        }
    }
    let mut credit = String::with_capacity(title.len());
    let (mut depth, mut ascii_depth) = (0, 0usize);
    for (at, letter) in title.char_indices() {
        depth = depth + opened[at] - closed[at];
        if open_ascii {
            ascii_depth = match letter {
                '[' | '(' => ascii_depth + 1,
                ']' | ')' => ascii_depth.saturating_sub(1),
                _ => ascii_depth,
            };
        }
        if depth > 0 || ascii_depth > 0 {
            credit.extend(std::iter::repeat_n('_', letter.len_utf8()));
        } else {
            credit.push(letter);
        }
    }
    credit
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::text::delimiters::DASHES;

    /// A title made to be long is read in one go: each tag or name with all after it would take minutes.
    #[test]
    fn a_title_of_thousands_of_tags_or_names_is_read_in_time() {
        let read = |before: &str| video(&format!("{before}'Star' MV"), "Label").map(|song| (song.title, song.artist.len()));
        assert_eq!(read(&"[a] ".repeat(100_000)), Some(("Star".to_string(), "[a] ".len() * 99_999 - 1)));
        assert_eq!(read(&"a X 몬엑스 ".repeat(50_000)), Some(("Star".to_string(), "a X ".len() * 50_000 + "몬엑스".len())));
        let long = format!("{}엑스 X {}", "가".repeat(50_000), "Dean X ".repeat(50_000));
        assert_eq!(read(&format!("{long}BoA ")), Some(("Star".to_string(), long.len() + "BoA".len())));
    }

    #[test]
    fn a_video_names_its_song_and_artist() {
        for (title, channel, song, artist) in [
            ("YOASOBI「アイドル」 Official Music Video", "Ayase / YOASOBI", "アイドル", "YOASOBI"),
            ("「アイドル」", "Band - Topic", "アイドル", "Band"),
            ("Band「 」『Song』", "", "Song", "Band"),
            ("Band - Song (Official Video) [HD]", "BandVEVO", "Song", "Band"),
            ("Song - Remastered 2011", "Band - Topic", "Song - Remastered 2011", "Band"),
            ("Song - Remastered 2011", "Band", "Song - Remastered 2011", "Band"),
            // Korean labels put the song in quotes right before the word for its video.
            ("BTS (방탄소년단) 'Dynamite' Official MV", "Label", "Dynamite", "BTS"),
            ("ILLIT (아일릿) ‘Magnetic’ Official MV", "Label", "Magnetic", "ILLIT"),
            ("BLACKPINK - '뚜두뚜두 (DDU-DU DDU-DU)' M/V", "Label", "뚜두뚜두 (DDU-DU DDU-DU)", "BLACKPINK"),
            ("Stray Kids \"神메뉴(God's Menu)\" M/V", "Label", "神메뉴(God's Menu)", "Stray Kids"),
            ("NewJeans (뉴진스)“Ditto” official mv (side A) [4K]", "Label", "Ditto", "NewJeans"),
            ("Guns N' Roses – 'Don't Cry'  MV ", "Label", "Don't Cry", "Guns N' Roses"),
            // What says which recording it is stays the song's.
            ("Band - 'Song' Official MV (Live)", "Label", "Song (Live)", "Band"),
            ("Band - 'Song' M/V [4K] (Instrumental) ", "Label", "Song (Instrumental)", "Band"),
            ("Band - 'Song' MV (Performance ver.)", "Label", "Song", "Band"),
            ("Band - 'Song' MV (Slowed + Reverb)", "Label", "Song (Slowed + Reverb)", "Band"),
            ("Band - 'Song' MV (Chinese ver.)", "Label", "Song (Chinese ver.)", "Band"),
            ("Band - 'Song' Official MV [ENG.Version] [4K]", "Label", "Song [ENG.Version]", "Band"),
            // Languages alone are of its subtitles, and another version isn't of a language.
            ("Band - 'Song' Official MV (ENG/CHN)", "Label", "Song", "Band"),
            ("Band - 'Song' MV (Drama ver.) [ENG]", "Label", "Song", "Band"),
            ("Band - ' ' MV (Live)", "Label", "' ' MV (Live)", "Band"),
            ("'Song' MV", "Label", "Song", "Label"),
            // Some end with their channel's handle.
            ("ITZY “LOCO” M/V @ITZY", "Label", "LOCO", "ITZY"),
            ("ITZY \"달라달라(DALLA DALLA)\" M/V (side A)  @ITZY ", "Label", "달라달라(DALLA DALLA)", "ITZY"),
            ("Band 'Song' M/V Band", "Label", "Band 'Song' M/V Band", "Label"),
            ("Band 'Song' M/V x@Band", "Label", "Band 'Song' M/V x@Band", "Label"),
            ("@Band", "Label", "@Band", "Label"),
            // The artist goes by their name in Latin letters alone, when there is one.
            ("aespa 에스파 'Supernova' MV", "Label", "Supernova", "aespa"),
            ("지코 (ZICO) '아무노래' MV", "Label", "아무노래", "ZICO"),
            ("Band (밴드 the Band) 'Song' MV", "Label", "Song", "Band"),
            ("밴드 (Band 밴드) 'Song' MV", "Label", "Song", "밴드 (Band 밴드)"),
            // The first letter and the last of each alphabet, and what comes after it.
            ("A 가 'Song' MV", "Label", "Song", "A"),
            ("Z 힣 'Song' MV", "Label", "Song", "Z"),
            ("a (가) 'Song' MV", "Label", "Song", "a"),
            ("z (힣) 'Song' MV", "Label", "Song", "z"),
            ("Band \u{d7a4} 'Song' MV", "Label", "Song", "Band \u{d7a4}"),
            ("밴드 [ 'Song' MV", "Label", "Song", "밴드 ["),
            ("밴드 { 'Song' MV", "Label", "Song", "밴드 {"),
            ("(G)I-DLE ((여자)아이들) 'TOMBOY' MV", "Label", "TOMBOY", "(G)I-DLE"),
            ("(여자)아이들 'TOMBOY' MV", "Label", "TOMBOY", "(여자)아이들"),
            ("아이유 'Palette' MV", "Label", "Palette", "아이유"),
            ("B1A4(비원에이포) 'Solo Day' M/V", "Label", "Solo Day", "B1A4"),
            // A name's number is in both of its names.
            ("NCT 127 엔시티 127 'Sticker' MV", "Label", "Sticker", "NCT 127"),
            ("엔시티 127 NCT 127 'Sticker' MV", "Label", "Sticker", "NCT 127"),
            ("엔시티 127 (NCT 127) 'Sticker' MV", "Label", "Sticker", "NCT 127"),
            ("엔시티 127 NCT 'Sticker' MV", "Label", "Sticker", "127 NCT"),
            ("127 NCT 127 엔시티 'Sticker' MV", "Label", "Sticker", "127 NCT 127"),
            ("Band 𝟙 밴드 𝟙 'Star' MV", "Label", "Star", "Band 𝟙"),
            ("A 가 and B 나 and C 'Song' MV", "Label", "Song", "A and B and C"),
            ("이달의 소녀 [LOONA] 'Star' MV", "Label", "Star", "LOONA"),
            ("(A) x (B) 'Star' MV", "Label", "Star", "(A) x (B)"),
            ("Band (밴드) and (그룹) Group 'Star' MV", "Label", "Star", "Band and Group"),
            ("박진영(J.Y. Park) \"WET\" M/V", "Label", "WET", "J.Y. Park"),
            // Two who sing together are both named, also when only one has a name in Latin letters.
            ("유리 X 서현 'Secret' MV", "Label", "Secret", "유리 X 서현"),
            ("Band x 밴드 'Star' MV", "Label", "Star", "Band x 밴드"),
            ("밴드 × Band 'Star' MV", "Label", "Star", "밴드 × Band"),
            ("Band & 밴드 'Star' MV", "Label", "Star", "Band & 밴드"),
            ("Band X Group 그룹 'Star' MV", "Label", "Star", "Band X Group"),
            // The X is the name's own, in brackets or said in Hangul too.
            ("MONSTA X (몬스타엑스) ‘Love Killa’ MV", "Label", "Love Killa", "MONSTA X"),
            ("MONSTA X 몬스타엑스 'GAMBLER' MV", "Label", "GAMBLER", "MONSTA X"),
            ("몬스타엑스 MONSTA X 'GAMBLER' MV", "Label", "GAMBLER", "MONSTA X"),
            ("X Band (엑스밴드) 'Star' MV", "Label", "Star", "X Band"),
            ("엑스 밴드 X Band 'Star' MV", "Label", "Star", "X Band"),
            ("Gang X 갱엑스 'Star' MV", "Label", "Star", "Gang X"),
            ("Hype x 하이프엑스 'Star' MV", "Label", "Star", "Hype x"),
            ("X 엑스 'Star' MV", "Label", "Star", "X"),
            ("Black X (블랙엑스) 'Star' MV", "Label", "Star", "Black X"),
            ("Monster X 몬스터엑스 'Star' MV", "Label", "Star", "Monster X"),
            ("엑스재팬 X JAPAN 'Star' MV", "Label", "Star", "X JAPAN"),
            ("엑스클래스 X Class 'Star' MV", "Label", "Star", "X Class"),
            ("Nana X 나나엑스 'Star' MV", "Label", "Star", "Nana X"),
            ("TOMORROW X TOGETHER 투모로우바이투게더 'Star' MV", "Label", "Star", "TOMORROW X TOGETHER"),
            // It isn't where the name in Hangul is of the other who sings.
            ("Crush X 몬스타엑스 'Star' MV", "Label", "Star", "Crush X 몬스타엑스"),
            ("Mars X 몬스타엑스 'Star' MV", "Label", "Star", "Mars X 몬스타엑스"),
            ("엑스디너리 히어로즈 X Dreamer 'Star' MV", "Label", "Star", "엑스디너리 히어로즈 X Dreamer"),
            ("Band X 엑스 'Star' MV", "Label", "Star", "Band X 엑스"),
            ("Crush X 태연 X Dean 'Star' MV", "Label", "Star", "Crush X 태연 X Dean"),
            ("Crush & MONSTA X 몬스타엑스 X Dean 'Star' MV", "Label", "Star", "Crush & MONSTA X X Dean"),
            ("Crush X 태연 TAEYEON 'Star' MV", "Label", "Star", "Crush X TAEYEON"),
            ("Masta Wu X 몬스타엑스 'Star' MV", "Label", "Star", "Masta Wu X 몬스타엑스"),
            ("Mist X 몬스타엑스 'Star' MV", "Label", "Star", "Mist X 몬스타엑스"),
            ("BoA X 빅스 'Star' MV", "Label", "Star", "BoA X 빅스"),
            ("빅스 X BoA 'Star' MV", "Label", "Star", "빅스 X BoA"),
            ("IU X 아이유엑스 'Star' MV", "Label", "Star", "IU X 아이유엑스"),
            ("Monsta Boo X 몬스타엑스 'Star' MV", "Label", "Star", "Monsta Boo X 몬스타엑스"),
            ("MONSTA & 몬스타엑스 'Star' MV", "Label", "Star", "MONSTA & 몬스타엑스"),
            ("IU X 엑스 'Star' MV", "Label", "Star", "IU X 엑스"),
            ("MONSTA X Monsta Ks 'Star' MV", "Label", "Star", "MONSTA X Monsta Ks"),
            ("몬스타엑스 X Dean 'Star' MV", "Label", "Star", "몬스타엑스 X Dean"),
            ("Band X 엔시티 127 'Star' MV", "Label", "Star", "Band X 엔시티 127"),
            ("Crush X 태연, Dean 'Star' MV", "Label", "Star", "Crush X 태연, Dean"),
            ("Crush 크러쉬, Dean 딘 feat. 태연 'Star' MV", "Label", "Star", "Crush, Dean feat. 태연"),
            ("Dean X 유리, 서현 'Star' MV", "Label", "Star", "Dean X 유리, 서현"),
            ("Crush + 태연 'Star' MV", "Label", "Star", "Crush + 태연"),
            ("Crush / 태연 'Star' MV", "Label", "Star", "Crush / 태연"),
            ("Crush with 태연 'Star' MV", "Label", "Star", "Crush with 태연"),
            ("Band (A × 밴드, B) 'Star' MV", "Label", "Star", "Band"),
            ("Band (A+) 밴드 'Star' MV", "Label", "Star", "Band (A+)"),
            ("SUPER JUNIOR-D&E 슈퍼주니어-D&E 'Star' MV", "Label", "Star", "SUPER JUNIOR-D&E"),
            ("EXO-SC 세훈&찬열 'Star' MV", "Label", "Star", "EXO-SC"),
            ("Crush 크러쉬, 태연 'Star' MV", "Label", "Star", "Crush, 태연"),
            ("BoA, MONSTA X 보아, 몬스타엑스 'Star' MV", "Label", "Star", "BoA, MONSTA X"),
            ("갓세븐 & 엑스재팬 GOT7 & X JAPAN 'Star' MV", "Label", "Star", "GOT7 & X JAPAN"),
            ("화사 X X JAPAN 'Star' MV", "Label", "Star", "화사 X X JAPAN"),
            ("로꼬 X 투모로우바이투게더 (Loco X TOMORROW X TOGETHER) 'Star' MV", "Label", "Star", "Loco X TOMORROW X TOGETHER"),
            ("로꼬 & 화사 X TAEYEON & Crush & BoA 'Star' MV", "Label", "Star", "로꼬 & 화사 X TAEYEON & Crush & BoA"),
            ("TAEYEON & Crush & BoA X 로꼬 & 화사 'Star' MV", "Label", "Star", "TAEYEON & Crush & BoA X 로꼬 & 화사"),
            ("&TEAM (앤팀), 비아이 (B.I) 'Star' MV", "Label", "Star", "&TEAM, B.I"),
            ("장기하와 얼굴들 (Kiha & The Faces), Loco 로꼬 'Star' MV", "Label", "Star", "Kiha & The Faces, Loco"),
            ("로꼬(Loco)&마마무+(MAMAMOO+) 'Star' MV", "Label", "Star", "Loco & MAMAMOO+"),
            ("Loco(로꼬),Hwasa(화사) 'Star' MV", "Label", "Star", "Loco, Hwasa"),
            ("(여자)아이들 (G)I-DLE 'Star' MV", "Label", "Star", "(G)I-DLE"),
            ("밴드 (2)NE1 'Star' MV", "Label", "Star", "(2)NE1"),
            ("[Karaoke] 혁오 'Star' MV", "Label", "Star [Karaoke]", "혁오"),
            ("[Live] 라비 (RAVI) 'Star' MV", "Label", "Star [Live]", "RAVI"),
            ("[Cover] aespa 'Star' MV", "Label", "Star [Cover]", "aespa"),
            ("화사 (Acoustic) 'Star' MV", "Label", "Star (Acoustic)", "화사"),
            ("스테이씨 (Acoustic) 'Star' MV", "Label", "Star (Acoustic)", "스테이씨"),
            ("NCT (인스트) 'Star' MV", "Label", "Star (인스트)", "NCT"),
            ("케플러 [Cover] 'Star' MV", "Label", "Star [Cover]", "케플러"),
            ("엔시티 (Inst.) 'Star' MV", "Label", "Star (Inst.)", "엔시티"),
            ("Crush X Dean 딘 X 태연 'Star' MV", "Label", "Star", "Crush X Dean X 태연"),
            ("화사 X 로꼬 (Loco) X AKMU 'Star' MV", "Label", "Star", "화사 X Loco X AKMU"),
            ("BoA, B.I 보아, 비아이 'Star' MV", "Label", "Star", "BoA, B.I"),
            ("엑스 X 'Star' MV", "Label", "Star", "X"),
            ("Crush X 꽃잠프로젝트 Ggotjam Project X 태연 'Star' MV", "Label", "Star", "Crush X Ggotjam Project X 태연"),
            ("갓세븐 & 조이 (GOT7 & JOY) 'Star' MV", "Label", "Star", "GOT7 & JOY"),
            ("뉴진스,(여자)아이들 (NewJeans,(G)I-DLE) 'Star' MV", "Label", "Star", "NewJeans,(G)I-DLE"),
            ("Loco&(여자)아이들 (Loco&(G)I-DLE) 'Star' MV", "Label", "Star", "Loco&(G)I-DLE"),
            ("(G)I-DLE&(여자)친구 'Star' MV", "Label", "Star", "(G)I-DLE & (여자)친구"),
            ("Band& 'Star' MV", "Label", "Star", "Band&"),
            ("태연 & 보아 (BoA) & B.I 'Star' MV", "Label", "Star", "태연 & BoA & B.I"),
            ("태연 & 보아 BoA & B.I 'Star' MV", "Label", "Star", "태연 & BoA & B.I"),
            ("태연 & 비(RAIN) & BoA 'Star' MV", "Label", "Star", "태연 & RAIN & BoA"),
            ("이달의 소녀 X 린(LOONA X LYn) 'Star' MV", "Label", "Star", "LOONA X LYn"),
            ("태연 & 현아&던 (HyunA&DAWN) & B.I 'Star' MV", "Label", "Star", "태연 & HyunA&DAWN & B.I"),
            ("아이유 X 이달의 소녀 (IU X LOONA) 'Star' MV", "Label", "Star", "IU X LOONA"),
            ("갓세븐, 방탄소년단 GOT7, BTS 'Star' MV", "Label", "Star", "GOT7, BTS"),
            ("화사 X 비 Rain X Gummy 'Star' MV", "Label", "Star", "화사 X Rain X Gummy"),
            ("태연 & 앤팀 (&TEAM) & BoA 'Star' MV", "Label", "Star", "태연 & &TEAM & BoA"),
            ("크러쉬, 태연 Crush, TAEYEON (SNSD) 'Star' MV", "Label", "Star", "Crush, TAEYEON (SNSD)"),
            ("(여자)아이들, 뉴진스 (G)I-DLE, NewJeans 'Star' MV", "Label", "Star", "(G)I-DLE, NewJeans"),
            ("태연 & 비(RAIN)&BoA 'Star' MV", "Label", "Star", "태연 & RAIN & BoA"),
            ("린 X 태연 X 이달의 소녀 LOONA 'Star' MV", "Label", "Star", "린 X 태연 X LOONA"),
            ("Loco & Hwasa & BoA & 태연 'Star' MV", "Label", "Star", "Loco & Hwasa & BoA & 태연"),
            ("Crush X Coogie 쿠기 X 태연 'Star' MV", "Label", "Star", "Crush X Coogie X 태연"),
            ("선미 & 헤이즈 (Heize) & ZICO 'Star' MV", "Label", "Star", "선미 & Heize & ZICO"),
            ("에이치오티, 티 H.O.T., T 'Star' MV", "Label", "Star", "H.O.T., T"),
            ("Loco&(여자)아이들 X Dean&[Alexandros] 'Star' MV", "Label", "Star", "Loco & (여자)아이들 X Dean&[Alexandros]"),
            ("뉴진스&(여자)아이들 (NewJeans&(G)I-DLE) 'Star' MV", "Label", "Star", "NewJeans&(G)I-DLE"),
            ("보이넥스트도어 & 키 (KEY) & GRAY 'Star' MV", "Label", "Star", "보이넥스트도어 & KEY & GRAY"),
            ("Crush X TAEYEON 태연 (소녀시대) X 화사 'Star' MV", "Label", "Star", "Crush X TAEYEON X 화사"),
            ("[Live] LİVE 'Star' MV", "Label", "Star [Live]", "LİVE"),
            ("[STATION] Acoustic Collabo (어쿠스틱 콜라보) 'Star' MV", "Label", "Star", "Acoustic Collabo"),
            ("갓세븐, 이하이, 코요태 GOT7, Lee Hi, Koyote 'Star' MV", "Label", "Star", "GOT7, Lee Hi, Koyote"),
            ("GOT7, Lee Hi, Koyote 갓세븐, 이하이, 코요태 'Star' MV", "Label", "Star", "GOT7, Lee Hi, Koyote"),
            ("보아, 비아이 (BoA, B.I) 'Star' MV", "Label", "Star", "BoA, B.I"),
            ("십센치&MONSTA X 'Star' MV", "Label", "Star", "십센치 & MONSTA X"),
            ("로꼬&GRAY (Loco&GRAY) 'Star' MV", "Label", "Star", "Loco&GRAY"),
            ("DEAN&태연 (DEAN&TAEYEON) 'Star' MV", "Label", "Star", "DEAN&TAEYEON"),
            ("현아&NCT 127&위아이 'Star' MV", "Label", "Star", "현아 & NCT 127 & 위아이"),
            ("Crush X BTS (방탄소년단) X 태연 'Star' MV", "Label", "Star", "Crush X BTS X 태연"),
            ("[Guitar ver.] QWER (큐더블유이알) 'Star' MV", "Label", "Star [Guitar ver.]", "QWER"),
            ("MAMAMOO & SPEED (마마무 & Speed) 'Star' MV", "Label", "Star", "MAMAMOO & SPEED"),
            ("(& Live) 크러쉬 'Star' MV", "Label", "Star (& Live)", "크러쉬"),
            ("Loco&(여자)아이들 'Star' MV", "Label", "Star", "Loco & (여자)아이들"),
            ("MAMAMOO+(마마무+) 'Star' MV", "Label", "Star", "MAMAMOO+"),
            ("Acoustic Collabo&DAY6 (어쿠스틱 콜라보&DAY6) 'Star' MV", "Label", "Star", "Acoustic Collabo&DAY6"),
            ("Crush&태연 'Star' MV", "Label", "Star", "Crush & 태연"),
            ("아이들 (G)𝐈-DLE 'Star' MV", "Label", "Star", "(G)𝐈-DLE"),
            ("지코 (ZICO)(Block B) 'Star' MV", "Label", "Star", "ZICO (Block B)"),
            ("Acoustic Collabo X (G)I-DLE (어쿠스틱 콜라보 X (여자)아이들) 'Star' MV", "Label", "Star", "Acoustic Collabo X (G)I-DLE"),
            ("STAYC, Acoustic Collabo (어쿠스틱 콜라보) 'Star' MV", "Label", "Star", "STAYC, Acoustic Collabo"),
            ("Acoustic Collabo & DAY6 (어쿠스틱 콜라보 & 데이식스) 'Star' MV", "Label", "Star", "Acoustic Collabo & DAY6"),
            ("투모로우바이투게더, 스피드 (TOMORROW X TOGETHER, SPEED) 'Star' MV", "Label", "Star", "TOMORROW X TOGETHER, SPEED"),
            ("스피드, 투모로우바이투게더 (SPEED, TOMORROW X TOGETHER) 'Star' MV", "Label", "Star", "SPEED, TOMORROW X TOGETHER"),
            ("현아&던 (HyunA&DAWN) 'Star' MV", "Label", "Star", "HyunA&DAWN"),
            ("마마무+ (MAMAMOO+) 'Star' MV", "Label", "Star", "MAMAMOO+"),
            ("앤팀 &TEAM 'Star' MV", "Label", "Star", "&TEAM"),
            ("로꼬, 화사 (Loco, Hwasa) 'Star' MV", "Label", "Star", "Loco, Hwasa"),
            ("Loco & Hwasa 로꼬 & 화사 'Star' MV", "Label", "Star", "Loco & Hwasa"),
            ("화사 X 로꼬 (Loco) 'Star' MV", "Label", "Star", "화사 X Loco"),
            ("TAEYEON 태연 X 멜로망스 MeloMance X Dean 'Star' MV", "Label", "Star", "TAEYEON X MeloMance X Dean"),
            ("NCT 127, MONSTA X (엔시티 127, 몬스타엑스) 'Star' MV", "Label", "Star", "NCT 127, MONSTA X"),
            ("GOT7 갓세븐 & X JAPAN 'Star' MV", "Label", "Star", "GOT7 & X JAPAN"),
            ("몬스타엑스, 블락비 (MONSTA X, Block B) 'Star' MV", "Label", "Star", "MONSTA X, Block B"),
            ("BLACKPINK X (여자)아이들 'Star' MV", "Label", "Star", "BLACKPINK X (여자)아이들"),
            ("태연 (소녀 시대) & Crush 'Star' MV", "Label", "Star", "태연 (소녀 시대) & Crush"),
            ("(밴드)Band 'Star' MV", "Label", "Star", "Band"),
            ("(A) × 밴드 (B) 'Star' MV", "Label", "Star", "(A) × B"),
            ("엑스 & Band 'Star' MV", "Label", "Star", "엑스 & Band"),
            ("Band × 엑스 'Star' MV", "Label", "Star", "Band × 엑스"),
            // The series it's of is no part of the name.
            ("[STATION] aespa 에스파 'Dreams Come True' MV", "Label", "Dreams Come True", "aespa"),
            ("[Karaoke] Band (밴드) 'Star' MV", "Label", "Star [Karaoke]", "Band"),
            ("[Sped Up] 아이유 'Palette' MV", "Label", "Palette [Sped Up]", "아이유"),
            ("(Live) 밴드 Band 'Star' MV", "Label", "Star (Live)", "Band"),
            ("[노래방] Band 'Star' MV", "Label", "Star [노래방]", "Band"),
            ("[STATION] [Live] Band - 'Star' MV [Nightcore]", "Label", "Star [Live] [Nightcore]", "Band"),
            ("[Karaoke] - 'Star' MV", "Label", "Star", "Karaoke"),
            ("[Live]Band 'Star' MV", "Label", "Star [Live]", "Band"),
            ("태연 [Live] 'Star' MV", "Label", "Star [Live]", "태연"),
            ("Band (밴드) (노래방) X Dean 'Star' MV", "Label", "Star (노래방)", "Band X Dean"),
            ("[STATION][Karaoke] Band 'Star' MV", "Label", "Star [Karaoke]", "Band"),
            ("[STATION] [Alexandros] X aespa 'Star' MV", "Label", "Star", "[Alexandros] X aespa"),
            ("[Alexandros] & aespa 'Star' MV", "Label", "Star", "[Alexandros] & aespa"),
            ("[Alexandros] × aespa 'Star' MV", "Label", "Star", "[Alexandros] × aespa"),
            ("[STATION] &TEAM 앤팀 'Star' MV", "Label", "Star", "&TEAM"),
            ("(밴드) 'Star' MV", "Label", "Star", "밴드"),
            ("어쿠스틱 콜라보(Acoustic Collabo) 'Star' MV", "Label", "Star", "Acoustic Collabo"),
            ("Acoustic Collabo (어쿠스틱 콜라보) 'Star' MV", "Label", "Star", "Acoustic Collabo"),
            ("(SPEED) 스피드 'Star' MV", "Label", "Star", "SPEED"),
            ("스피드 (SPEED) 'Star' MV", "Label", "Star", "SPEED"),
            ("Dean X 스피드 (SPEED) 'Star' MV", "Label", "Star", "Dean X SPEED"),
            ("(SPEED) 스피드 X 태연 'Star' MV", "Label", "Star", "SPEED X 태연"),
            ("aespa (인스트) 'Star' MV", "Label", "Star (인스트)", "aespa"),
            ("태연 (Live Clip) 'Star' MV", "Label", "Star (Live Clip)", "태연"),
            ("태연 (English ver.) 'Star' MV", "Label", "Star (English ver.)", "태연"),
            ("[STATION] [Live in Seoul] Band 'Star' MV", "Label", "Star [Live in Seoul]", "Band"),
            ("태연 (노래방) (Sped Up) 'Star' MV", "Label", "Star (노래방) (Sped Up)", "태연"),
            ("(Karaoke) [Band] 'Star' MV", "Label", "Star (Karaoke)", "Band"),
            ("[STATION] Band 'Star' MV", "Label", "Star", "Band"),
            ("[Short Ver.] Band 'Star' MV", "Label", "Star", "Band"),
            ("[STATION X 0] 태연 (TAEYEON) X 멜로망스 'Page 0' MV", "Label", "Page 0", "TAEYEON X 멜로망스"),
            ("[Band] 'Star' MV", "Label", "Star", "Band"),
            ("[A]lpha 'Star' MV", "Label", "Star", "[A]lpha"),
            ("(The) Band 'Star' MV", "Label", "Star", "(The) Band"),
            ("Band 'Song' Official MV Teaser", "Label", "Band 'Song' Official MV Teaser", "Label"),
            ("Band 'Song' Dance Practice", "Label", "Band 'Song' Dance Practice", "Label"),
            ("Band 'Song'", "Label", "Band 'Song'", "Label"),
            ("Band 'Song MV", "Label", "Band 'Song MV", "Label"),
            ("Band Song' MV", "Label", "Band Song' MV", "Label"),
            ("Band' Song' MV", "Label", "Band' Song' MV", "Label"),
            ("The 'In' Crowd MV", "Label", "The 'In' Crowd MV", "Label"),
            ("Band ' ' MV", "Label", "Band ' ' MV", "Label"),
            ("Band 'Song” MV", "Label", "Band 'Song” MV", "Label"),
            ("Band 'Song' (side A)", "Label", "Band 'Song' (side A)", "Label"),
            ("MV", "Label", "MV", "Label"),
            ("Official MV", "Label", "Official MV", "Label"),
            // A song can be named for how it sounds.
            ("Pavement - Stereo (Official Video)", "Pavement", "Stereo", "Pavement"),
            ("Courtney Love - Mono", "Courtney Love", "Mono", "Courtney Love"),
            ("Band & Guest - Stereo Love (Official Music Video)", "Label", "Stereo Love", "Band & Guest"),
            ("Band - Stereo Hearts (feat. Guest)", "Label", "Stereo Hearts (feat. Guest)", "Band"),
            ("Band - Stereo Hearts ft. Guest", "Label", "Stereo Hearts ft. Guest", "Band"),
            ("Band - Mono No Aware", "Label", "Mono No Aware", "Band"),
            ("Song - 2009 Stereo Mix", "Band", "Song - 2009 Stereo Mix", "Band"),
            ("Song - Mono", "Band", "Song - Mono", "Band"),
            ("Song - Mono (Film OST)", "Band", "Song - Mono (Film OST)", "Band"),
            ("Song - Mono ft. Guest", "Band", "Song - Mono ft. Guest", "Band"),
            ("Song - Digital Stereo Remaster Deluxe", "Band", "Song - Digital Stereo Remaster Deluxe", "Band"),
            ("Song - Remastered Tonight", "Band", "Song - Remastered Tonight", "Band"),
            ("Song - En Vivo Remasterizado 2020", "Band", "Song - En Vivo Remasterizado 2020", "Band"),
            ("Song - Live Remastered", "Band", "Song - Live Remastered", "Band"),
            ("Song - Long Version Remastered", "Band", "Song - Long Version Remastered", "Band"),
            ("Song ft. Guest - Live - Mono", "Band", "Song ft. Guest - Live - Mono", "Band"),
            ("Song - Remastered 2011 - Radio Edit", "Band", "Song - Remastered 2011 - Radio Edit", "Band"),
            ("Band - Remastered - Song", "Label", "Remastered - Song", "Band"),
            ("Band - Stereo Love - Radio Edit", "Label", "Stereo Love - Radio Edit", "Band"),
            ("Band - Live Forever Remastered", "Label", "Live Forever Remastered", "Band"),
            ("Band - Long Live Remastered", "Label", "Long Live Remastered", "Band"),
            ("Band - アイドル Stereo", "Label", "アイドル Stereo", "Band"),
            ("Luz - Ciro", "Ciro", "Luz", "Ciro"),
            ("07 - Song - Artist", "", "Artist", "Song"),
            ("Artist- Song", "", "Song", "Artist"),
            ("NOFX [Reggae & Ska - 2014 Mixtape]", "x", "NOFX [Reggae & Ska - 2014 Mixtape]", "x"),
            ("プラスティック・ラブ - Plastic Love", "竹内まりや", "プラスティック・ラブ - Plastic Love", "竹内まりや"),
            ("Mariya - Plastic Love 竹内まりや - プラスティック・ラブ 1984", "", "Plastic Love", "Mariya"),
            ("Mariya - 𝐋𝐨𝐯𝐞 𠮷田 - 曲", "", "𝐋𝐨𝐯𝐞", "Mariya"),
            ("Mariya - 1984 竹内まりや - プラスティック・ラブ", "", "1984 竹内まりや - プラスティック・ラブ", "Mariya"),
            ("Song - Film | Actor | Singer", "Label", "Song - Film | Actor | Singer", "Label"),
            ("Band - \"06 Song\" - Lyrics |HD|", "", "06 Song", "Band"),
            ("Band - 06 Song // Sub Español + Lyrics", "", "Song", "Band"),
            ("Band - Song Official Video HD\n", "", "Song", "Band"),
        ] {
            assert_eq!(video(title, channel), Some(Song::new(song, artist)), "{title}");
        }
        assert_eq!(video("(Official Video)", "Band"), None);
    }

    /// A link is to the recording its video has, whatever else a tag says of the video.
    #[test]
    fn a_linked_videos_song_keeps_its_take() {
        for (tags, take) in [
            ("(8D AUDIO)", " (8D)"),
            ("[Slowed + Reverb Lyrics]", " (Slowed + Reverb)"),
            ("(Official Live Video)", " (Live)"),
            ("(Official Live Music Video)", " (Live)"),
            ("(Official Video - Live in Paris, 2011)", " (Live in Paris 2011)"),
            ("(Live at Wembley [HD])", " (Live at Wembley)"),
            ("(Karaoke with Lyrics)", " (Karaoke)"),
            ("(Karaoke con Letra) [4K]", " (Karaoke)"),
            ("(Official Video) (Acoustic HD) (Lyrics)", " (Acoustic)"),
            ("(라이브 뮤직비디오)", " (라이브)"),
            ("(Live) (Official Video)", " (Live)"),
            // What says the video alone goes, and so does what its picture is.
            ("(Official Video)", ""),
            ("[Lyrics + English Audio]", ""),
            ("(Dance Practice Video)", ""),
            ("(Short Official Video)", ""),
            // Nothing in the tag is of the video, so it stays as written.
            ("(Live, Paris)", " (Live, Paris)"),
        ] {
            let said = format!("Band - Song {tags}");
            assert_eq!(linked(&said, "Label"), Some(Song::new(&format!("Song{take}"), "Band")), "{said}");
        }
        assert_eq!(linked("(Live Video) Band - Song", "Label"), Some(Song::new("Song", "(Live) Band")));
        // What a player names is kept under the song, as before.
        assert_eq!(video("Band - Song (8D AUDIO)", "Label"), Some(Song::new("Song", "Band")));
    }

    #[test]
    fn letters_are_counted_back_past_the_spaces_between() {
        let title = "愛 b　c || d";
        assert_eq!(
            ["b　c || d", "c || d", "|| d"].map(|rest| title.len() - rest.len()),
            [4, 3, 2].map(|count| before_letters(title, title.len() - "d".len(), count))
        );
        assert_eq!((before_letters(title, title.len(), 6), before_letters(title, title.len(), 7), before_letters(title, 0, 1)), (0, 0, 0));
    }

    #[test]
    fn a_bar_or_a_blank_in_brackets_is_no_song() {
        assert_eq!(bracketed_song("A「|」\n「B」"), Some(("A「|」".into(), "B".into())));
        assert_eq!(bracketed_song("「|」\nQ"), None);
        assert_eq!(bracketed_song("「|」"), None);
        // Each of these opens closes before the last line, which is looked up once for them all.
        assert_eq!(bracketed_song(&format!("A「|」{}」\nB", "「".repeat(300_000))), None);
        assert_eq!(bracketed_song("A「|」「B」\n「C」"), Some(("A「|」「B」".into(), "C".into())));
        assert_eq!(without_blank_song("A「」B「 」\nC「 」"), "A「」B\nC「 」");
        assert_eq!(without_blank_song("A「"), "A「");
    }

    #[test]
    fn a_files_name_loses_its_number_and_extension() {
        assert_eq!(comparison_title("Song || Sub Español.mp3"), "Song");
        for (file, name) in [
            ("01 Song", "Song"),
            ("1. Song", "Song"),
            ("01 - Song", "Song"),
            ("99 Luftballons", "99 Luftballons"),
            ("1999 Song", "1999 Song"),
            ("01", "01"),
            ("٠١ Song", "Song"),
            ("0１ Song", "Song"),
            ("Song", "Song"),
        ] {
            assert_eq!(without_file_number(file), name, "{file}");
        }
        assert!(names_no_artist(" Various Artists ") && names_no_artist("") && !names_no_artist("Band"));
        assert_eq!(dangling_dash("Song - \n", &DASHES), Some(4..8));
    }
}
