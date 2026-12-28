//! What an album, a video or a link says of the take it has: live, unplugged, a disco version.

use super::{
    DEEPEST, FIRST_WORDS, JOINS, Kinds, LIVE_PAIRS, MARKS, PAIRS, Take, in_tags, is_live, is_number, is_of_each, others_of, pair_of,
    parts_at_dashes, tags_of, take_of, words_of,
};
use crate::names::{artist_names, bare_title, same, says_another_version, without_edition_tag, without_featuring};
use crate::notes::{LIVE_WORDS, NORMALIZED_LIVE_MARKS, word_list, written_words};
use crate::text::delimiters::DASHES;
use crate::text::{is_blank, narrow, normalize, trim};
use std::collections::BTreeSet;
use std::sync::LazyLock;

const TAG_OPENS: [char; 6] = ['(', '[', '【', '〔', '（', '［'];
const TAG_CLOSES: [char; 6] = [')', ']', '】', '〕', '）', '］'];
/// The album or the song's known name can tell which arrangement it is. A translated label alone must not let the picker
/// take an unrelated title by an unknown artist for the song.
const TRANSLATED: Kinds = &[(Take::Acoustic, "acustico acustica")];
/// What only an album says, of every song on it: "(Instrumentals)". "(Remixes)" and "(Covers)" say nothing of each one, as such
/// a release often starts with the song itself.
const OF_EVERY_SONG: Kinds =
    &[(Take::Instrumental, "instrumentals"), (Take::Demo, "demos"), (Take::ACappella, "acapellas acappellas cappellas")];
/// What can join a new mix and its remaster, or end them, in an album's name: "Remix and Remaster Edition".
const NEW_MIX_JOINS: [&str; 3] = ["and", "edition", "version"];
/// What's written for an instrument in the first place, and is no arrangement of a song: "Piano Works", "Guitar Concertos".
const WORKS: [&str; 13] = [
    "works", "music", "pieces", "sonata", "sonatas", "concerto", "concertos", "trio", "trios", "quartet", "quartets", "quintet", "quintets",
];
/// What follows "bonus" where songs are added to an album, and not in a hall's name, as in "Live at Bonus Arena".
const ADDED: [&str; 12] = ["track", "tracks", "song", "songs", "edition", "version", "disc", "disk", "cd", "dvd", "ep", "album"];
/// What says that an album has something else too: "(Incl. Instrumental)".
const INCLUDING: [&str; 6] = ["incl", "including", "includes", "include", "inkl", "inklusive"];
/// The same, only right before what it has: "(2 Tracks mit Instrumental)", and not "(With You) [Karaoke]".
const BESIDES: [&str; 6] = ["with", "plus", "mit", "avec", "con", "w"];
/// What joins two kinds of songs: "(Vocal and Instrumental)". What's "with" another is one, "(Karaoke with Backing Vocals)".
const BOTH: [&str; 6] = ["and", "plus", "y", "e", "et", "und"];
/// The song as it is, beside any other take of it: "(Original & Remix)".
const PLAIN: [&str; 3] = ["main", "original", "originals"];
/// What only a take that's sung is, beside one without words: "(Radio Edit & Instrumental)".
const SUNG: [&str; 11] = ["vocal", "vocals", "single", "album", "radio", "club", "extended", "full", "clean", "dirty", "explicit"];
const KINDS_OF_SONGS: [&str; 10] = ["version", "versions", "ver", "edit", "edits", "edition", "mix", "mixes", "track", "tracks"];
/// How or where the live take was played is not another arrangement.
const PRESENTATION: [&str; 6] = ["unplugged", "mtv", "session", "sessions", "concert", "tour"];
const UNPLUGGED: &str = "unplugged";
/// The takes a tag after "Unplugged" may end in, in its words.
const TAKE_ENDINGS: [&str; 8] = ["remix", "cover", "karaoke", "instrumental", "remixes", "covers", "instrumentals", "inst"];
/// What says in a note, wherever in it, where or how a concert was played: "(BBC Session)", "(In Concert)", "(Acústico MTV)".
const CONCERT_NOTES: [&str; 12] = [
    "live", "vivo", "directo", "unplugged", "acustico", "acustica", "acoustique", "session", "sessions", "concert", "concierto",
    "inconcerto",
];
const SHOW_PLACES: [&str; 4] = ["in", "at", "from", "live"];
/// What a note says was done to a recording's sound: "(Sped Up)", "Slowed + Reverb", "(8D Audio)".
const SOUNDS: [&str; 7] = ["sped", "speed", "slowed", "reverb", "nightcore", "daycore", "8d"];
const DISCO_ENDINGS: [&str; 3] = ["version", "mix", "ver"];
const VIDEO_RECORDINGS: [&str; 11] = [
    "English Version",
    "Japanese Version",
    "Korean Version",
    "Spanish Version",
    "Versión Español",
    "Reprise",
    "THE FIRST TAKE",
    "Christmas Version",
    "クリスマスバージョン",
    "Ballad Version",
    "バラードバージョン",
];

fn normalized(names: &str) -> Vec<String> {
    names.split(' ').map(normalize).collect()
}

static LIVE_ALBUMS: LazyLock<Vec<String>> = LazyLock::new(|| {
    normalized("live livever liveversion envivo aovivo ライブ ライヴ ライブバージョン ライヴバージョン 现场版 現場版 라이브 라이브버전")
});
static UNPLUGGED_MARKS: LazyLock<Vec<String>> = LazyLock::new(|| normalized("unplugged アンプラグド 언플러그드"));
/// A bonus track, as in "ライブ・ボーナストラック", or the karaoke that comes with a song, "オリジナル・カラオケ付".
static ADDED_MARKS: LazyLock<Vec<String>> =
    LazyLock::new(|| normalized("ボーナストラック ボーナスディスク 보너스트랙 カラオケ付 カラオケ入 カラオケ収録"));
/// What a take's name may end in that says nothing of the take: "(Unplugged Remix Version)" is a remix.
static VERSION_ENDINGS: LazyLock<Vec<String>> = LazyLock::new(|| normalized("version versions ver edit バージョン 버전"));
/// The same takes in other scripts, as a word ends: "アンプラグド・リミックス" is a remix.
static TAKE_MARKS: LazyLock<Vec<String>> = LazyLock::new(|| {
    normalized(
        "リミックス 리믹스 混音 カバー カヴァー 翻唱 커버 歌ってみた 演奏してみた 弾いてみた 叩いてみた カラオケ 伴唱 卡拉ok 노래방 伴奏 伴奏版 オフボーカル \
         オフヴォーカル オフボ インスト 纯音乐 純音樂 인스트",
    )
});
static DISCO_JAPANESE: LazyLock<Vec<String>> = LazyLock::new(|| {
    normalized(
        "DISCOバージョン プロモーション用DISCOバージョン ディスコバージョン ディスコヴァージョン ディスコ版 プロモーション用ディスコバージョン \
         プロモーション用ディスコヴァージョン プロモーション用ディスコ版",
    )
});

fn is(word: &str, words: &[&str]) -> bool {
    words.contains(&word)
}

/// A tag's own text, before any tag inside it.
fn own(tag: &str) -> &str {
    tag.split(TAG_OPENS).next().unwrap_or(tag)
}

/// Live notes, not an ordinary title such as "Live Forever" or a release called "Live Best". A live word alone is a note
/// only after a colon, in a tag or in guillemets: a song or an album named just "Vivo" or "Directo" is a name.
#[must_use]
pub fn says_live(name: &str) -> bool {
    let title = trim(name);
    // A place can come first in a tag, "(BBC Radio 1 Live Version)".
    let is_note = |tag: &str| is_live(tag, false) || live_at_end(tag);
    live_at_end(title) || live_at_end(&bare_title(title)) || tags_of(title).into_iter().any(is_note)
}

/// Whether a note is a bare live label, rather than an arbitrary name that starts with a live word.
pub(crate) fn is_bare_live(note: &str) -> bool {
    let note = normalize(note);
    let is_label = is(&note, &LIVE_WORDS) || is(&note, &LIVE_PAIRS) || is(&note, &["livever", "liveversion"]);
    let suffixes = ["", "版", "バージョン", "버전"].map(normalize);
    is_label
        || NORMALIZED_LIVE_MARKS
            .iter()
            .any(|mark| note.strip_prefix(mark.as_str()).is_some_and(|rest| suffixes.iter().any(|one| one == rest)))
}

/// Whether a name is a live label and nothing else, as "Live", "En Vivo" or "ライブ" is: almost always a live album's.
#[must_use]
pub fn names_only_live(name: &str) -> bool {
    LIVE_ALBUMS.contains(&normalize(name))
}

/// Whether an album says "en vivo", "ao vivo" or "en directo" anywhere in its name, which only a concert's does: "Hits- Ao Vivo Em
/// Salvador".
#[must_use]
pub fn says_in_concert(album: &str) -> bool {
    word_list(album).windows(2).any(|pair| LIVE_PAIRS.contains(&pair.concat().as_str()))
}

/// Whether an album's tags say a live take, as "(Live)" does, or start with how one was played, as "(Unplugged)" does: an
/// album of either is the live take's. Not when the tag ends in another take, as "(Unplugged Remix)" does.
#[must_use]
pub fn says_live_on_album(album: &str) -> bool {
    let own = narrow(&without_added_songs(album));
    // A live remix belongs to the remix, whether the notes share brackets or have their own.
    (has_unplugged_tag(album) || tags_of(&own).into_iter().any(|tag| is_live(tag, true))) && album_versions(album).is_empty()
}

/// An album's name without the tags that name what it has besides its songs, "Live EP Bonus Edition", "Acoustic Bonus Tracks" or
/// "Main + Instrumental": they say nothing of the songs themselves.
#[must_use]
pub fn without_added_songs(album: &str) -> String {
    let mut own = String::with_capacity(album.len());
    let mut opened = Vec::new();
    for letter in album.chars() {
        if TAG_OPENS.contains(&letter) {
            opened.push(own.len());
        } else if TAG_CLOSES.contains(&letter)
            && let Some(start) = opened.pop()
            && opened.len() < DEEPEST
            && adds_songs(&own[start..])
        {
            own.truncate(start);
            continue;
        }
        own.push(letter);
    }
    let parts = parts_at_dashes(&own).into_iter().enumerate();
    parts.filter(|(at, part)| *at == 0 || !adds_songs(part)).map(|(_, part)| part).collect()
}

/// Whether a tag names what an album has besides its songs.
fn adds_songs(tag: &str) -> bool {
    let tag = narrow(tag);
    let words = word_list(&tag);
    let letters = normalize(&tag);
    let is_added = |(at, word): (usize, &String)| word == "bonus" && words.get(at + 1).is_none_or(|next| is(next, &ADDED));
    words.iter().enumerate().any(is_added)
        || ADDED_MARKS.iter().any(|mark| letters.contains(mark.as_str()))
        || starts_with_what_it_has_too(&tag, &words)
        || has_the_song_and_more(&tag, &words)
}

fn take_said_by(word: &str) -> Option<Take> {
    [FIRST_WORDS, TRANSLATED, OF_EVERY_SONG].into_iter().find_map(|kinds| take_of(kinds, word))
}

fn is_wordless(word: &str) -> bool {
    matches!(take_said_by(word), Some(Take::Karaoke | Take::Instrumental | Take::ACappella))
}

/// Whether a tag says there's more before it says any take: "(+ Karaoke)", "(Incl. Acoustic Version)", "(2 Tracks mit Instrumental)".
/// "(Live with Acoustic Guitar)" is live.
fn starts_with_what_it_has_too(tag: &str, words: &[String]) -> bool {
    let is_mark = |letter: char| TAG_OPENS.contains(&letter) || DASHES.contains(&letter) || is_blank(letter);
    if tag.trim_start_matches(is_mark).starts_with(['+', '&']) {
        return true;
    }
    let said = words.iter().position(|word| is(word, &LIVE_WORDS) || take_said_by(word).is_some()).unwrap_or(words.len());
    let (before, takes) = words.split_at(said);
    let is_beside = before.iter().rfind(|word| !is(word, &PLAIN)).is_some_and(|word| is(word, &BESIDES));
    before.iter().any(|word| is(word, &INCLUDING)) || is_beside && takes.first().is_some_and(|word| is_wordless(word))
}

/// Whether a tag names the song as it is and another take of it: "(Main + Instrumental)", "(Original Vocals & Karaoke)". One that
/// names two others, "(Karaoke & Instrumental)", has no other song.
fn has_the_song_and_more(tag: &str, words: &[String]) -> bool {
    let is_beside_wordless = words.iter().any(|word| is_wordless(word));
    let is_song = |word: &String| is(word, &PLAIN) || is_beside_wordless && is(word, &SUNG);
    let is_the_song = |part: &[String]| part.iter().any(is_song) && part.iter().all(|word| is_song(word) || is(word, &KINDS_OF_SONGS));
    let has_both = tag.contains(['&', '+']) || words.iter().any(|word| is(word, &BOTH));
    has_both && word_list(&tag.replace(['&', '+', '/', ',', ';'], " and ")).split(|word| is(word, &BOTH)).any(is_the_song)
}

/// What each tag of a name's notes says, or all of them when they're no tags, as "—Studio".
pub(crate) fn notes_apart(notes: &str) -> BTreeSet<String> {
    let tags: BTreeSet<String> = tags_of(notes).into_iter().map(normalize).collect();
    let whole = || Some(normalize(notes)).filter(|note| !note.is_empty()).into_iter().collect();
    if tags.is_empty() { whole() } else { tags }
}

/// Whether an album's tag says how a live take was played, as "(Unplugged)" and "(アンプラグド)" do.
#[must_use]
pub fn has_unplugged_tag(album: &str) -> bool {
    tags_of(&narrow(&without_added_songs(album))).into_iter().any(is_unplugged)
}

/// The words a title's tags say in another script, "live" for "(ライブ)" and "unplugged" for "(アンプラグド)", when they say no
/// more than that. None for any other tag, as "(映画版)".
pub(crate) fn labels_in_english(notes: &str) -> Vec<Option<&'static str>> {
    let read = |tag: &str| {
        let label = normalize(tag);
        if !word_list(tag).is_empty() {
            return None;
        }
        UNPLUGGED_MARKS.contains(&label).then_some(UNPLUGGED).or_else(|| is_bare_live(tag).then_some("live"))
    };
    tags_of(&narrow(notes)).into_iter().map(read).collect()
}

/// Non-live notes on the release. An unplugged concert is a live recording, not a competing arrangement.
#[must_use]
pub fn album_versions(album: &str) -> BTreeSet<Take> {
    let untagged = without_edition_tag(&narrow(&without_added_songs(album)));
    let first_words: Vec<_> = FIRST_WORDS.iter().chain(TRANSLATED).chain(OF_EVERY_SONG).copied().collect();
    let is_no_take = |tag: &str| {
        is_unplugged(tag) || is_unplugged_show(tag) && !says_another_than_live(tag) || is_new_mix_and_master(tag) || names_works(tag)
    };
    let own = tags_of(&untagged).into_iter().filter(|tag| !is_no_take(tag));
    let said = own.flat_map(|tag| {
        let mut takes = others_of(tag, &first_words, 0);
        takes.extend(also_said(tag, &takes, &first_words));
        takes
    });
    said.chain(said_last(&bare_title(&untagged))).collect()
}

/// How an instrumental album is played, besides that it's one: "(Acoustic Instrumental)" is both. Karaoke, a cover or a remix is told
/// by that alone, and "(Acoustic & Instrumental)" has songs of each.
fn also_said(tag: &str, takes: &[Take], first_words: &[(Take, &str)]) -> Vec<Take> {
    let is_told_alone = takes.iter().any(|take| matches!(take, Take::Karaoke | Take::Cover | Take::Remix));
    let words = words_of(tag);
    let named = words.iter().take_while(|word| *word != "by").filter(|word| *word != UNPLUGGED);
    let is_how = |take: &Take| matches!(take, Take::Instrumental | Take::Acoustic | Take::Piano | Take::Guitar | Take::MusicBox);
    let said: Vec<Take> = named.filter_map(|word| take_of(first_words, word)).filter(is_how).collect();
    if is_told_alone || is_of_each(tag, &words) || !said.contains(&Take::Instrumental) { Vec::new() } else { said }
}

/// The take an album's last word says every song on it is: "Hits Instrumentals", as "Hits (Instrumentals)". An album can be named
/// by that word alone, and "Songs & Instrumentals" has other songs too.
fn said_last(title: &str) -> Option<Take> {
    let last_word = |text: &str| text.rsplit(is_blank).next().unwrap_or_default().to_string();
    let title = trim(title);
    let last = last_word(title);
    let before = normalize(&last_word(title[..title.len() - last.len()].trim_end_matches(is_blank)));
    take_of(OF_EVERY_SONG, &normalize(&last)).filter(|_| !before.is_empty() && !is(&before, &JOINS))
}

/// Whether a tag names an edition of the whole album, "2019 Remix & Remaster", and not remixes of its songs.
fn is_new_mix_and_master(tag: &str) -> bool {
    let words: Vec<String> = word_list(tag).into_iter().filter(|word| !is_number(word) && !is(word, &NEW_MIX_JOINS)).collect();
    matches!(words.as_slice(), [mix, master] if mix == "remix" && is(master, &["remaster", "remastered"]))
}

/// Whether a tag names what's written for an instrument, as "Satie - Piano Works" does.
fn names_works(tag: &str) -> bool {
    matches!(words_of(tag).as_slice(), [first, second, ..] if is(first, &["piano", "guitar"]) && is(second, &WORKS))
}

/// Where a title leaves a take outside its brackets, read the same words and marks as in a tag.
#[must_use]
pub fn loose(title: &str) -> BTreeSet<Take> {
    let text = narrow(&without_featuring(title));
    let (words, letters) = (word_list(&text), normalize(&text));
    let by_word = words.iter().filter_map(|word| take_of(FIRST_WORDS, word).or_else(|| take_of(TRANSLATED, word)));
    let by_pair = words.windows(2).filter_map(|pair| take_of(PAIRS, &pair.concat()));
    let by_mark = MARKS.iter().filter(|(_, mark)| letters.contains(mark.as_str())).map(|(take, _)| *take);
    by_word.chain(by_pair).chain(by_mark).collect()
}

/// Whether a title's note says it's from a concert or unplugged, wherever in the note, as in "(MTV Unplugged)" or "(武道館ライブ)".
#[must_use]
pub fn notes_a_concert(title: &str) -> bool {
    tags_of(&narrow(&without_featuring(title))).into_iter().any(|tag| {
        let (words, letters) = (word_list(tag), normalize(tag));
        words.iter().any(|word| is(word, &CONCERT_NOTES))
            || words.windows(2).any(|pair| is(&pair.concat(), &CONCERT_NOTES))
            || NORMALIZED_LIVE_MARKS.iter().chain(UNPLUGGED_MARKS.iter()).any(|mark| letters.contains(mark.as_str()))
    })
}

fn is_unplugged(tag: &str) -> bool {
    // Words in any script, and apart where the script changes, so "アンプラグドRemix" is two words, as "Unplugged Remix" is.
    let words: Vec<String> = script_runs(&written_words(tag)).into_iter().skip_while(|word| is_number(word)).collect();
    let Some(first) = words.first() else { return false };
    let Some(mark) = UNPLUGGED_MARKS.iter().find(|mark| first.starts_with(mark.as_str())) else { return false };
    // The mark itself ends in no take, so the tag's end is read with it: "アンプラグドリミックス" ends in a remix.
    let ending = words.iter().rposition(|word| !VERSION_ENDINGS.contains(word) && !is_number(word)).unwrap_or(0);
    (mark != UNPLUGGED || first == UNPLUGGED) && !ends_in_take(&words[..=ending])
}

/// Each word split where Latin letters and digits meet another script.
fn script_runs(words: &[String]) -> Vec<String> {
    let mut runs = Vec::new();
    for word in words {
        let mut run = String::new();
        let mut latin = None;
        for letter in word.chars() {
            let now = Some(letter.is_ascii_lowercase() || letter.is_ascii_digit());
            if latin != now && !run.is_empty() {
                runs.push(std::mem::take(&mut run));
            }
            latin = now;
            run.push(letter);
        }
        runs.push(run);
    }
    runs
}

/// Whether the last word is another take: "Remix", "Covers", "Off Vocal", or one that ends in "リミックス" or "카라오케".
fn ends_in_take(words: &[String]) -> bool {
    let last = words.last().map_or("", String::as_str);
    let pair = pair_of(&words[words.len().saturating_sub(2)..]);
    is(last, &TAKE_ENDINGS) || is(&pair, &["offvocal", "offvoice"]) || TAKE_MARKS.iter().any(|mark| last.ends_with(mark.as_str()))
}

/// Live after a colon, in guillemets, or before "ver" or "version" in a link's own title.
#[must_use]
pub fn live_at_end(title: &str) -> bool {
    let quoted = title.rsplit_once('«').and_then(|(_, quoted)| quoted.split_once('»'));
    if title.rsplit_once(':').is_some_and(|(_, note)| is_bare_live(note)) || quoted.is_some_and(|(note, _)| is_bare_live(note)) {
        return true;
    }
    let last_word = |text: &str| text.rfind(is_blank).map_or(0, |at| at + text[at..].chars().next().map_or(0, char::len_utf8));
    let at = last_word(title);
    let before = title[..at].trim_end_matches(is_blank);
    let is_word = |word: &str, words: &[&str]| is(&word.to_lowercase(), words);
    is_word(&title[at..], &["ver", "ver.", "version"]) && is_word(&before[last_word(before)..], &LIVE_WORDS)
}

/// A video's recording notes are separate from subtitles, upload language and remaster notes.
#[must_use]
pub fn video_recording_notes(name: &str) -> BTreeSet<String> {
    let known: Vec<String> = VIDEO_RECORDINGS.iter().map(|note| normalize(note)).collect();
    let notes = tags_of(name).into_iter().map(|tag| normalize(own(tag)));
    notes
        .map(|note| if note == "fromthefirsttake" { "thefirsttake".to_string() } else { note })
        .filter(|note| known.contains(note))
        .collect()
}

/// What a title's notes say was done to its sound. Whatever was changed so is another recording, and neither its takes nor its
/// other notes say so: "Song (Acoustic) [Sped Up]" is acoustic too. A guest's name says nothing of it.
pub(crate) fn sounds(title: &str) -> BTreeSet<String> {
    sounds_but_in(title, "")
}

/// The same, but for the name of the `song` itself where a video has it after its artist's: "Coldplay - Speed Of Sound".
pub(crate) fn sounds_but_in(title: &str, song: &str) -> BTreeSet<String> {
    let own = without_featuring(&narrow(title));
    let notes = tags_of(&own).into_iter().filter(|tag| !same(&bare_title(tag.trim_start_matches(DASHES)), song));
    notes.flat_map(word_list).filter(|word| is(word, &SOUNDS)).collect()
}

/// Whether a title says it's another version, a cover, karaoke or a remix, by a word or a mark anywhere in it, but not for
/// the word "live", which a song's own name may hold. When it names a live take, how or where it was played is not another
/// take either: "Song (Live Session)" says nothing about karaoke.
#[must_use]
pub fn says_another_besides_live(title: &str) -> bool {
    if says_live(title) { says_another_than_live(title) } else { says_another_version(title, "", "", false) }
}

/// The same, with live written in Japanese or Korean as live too. Nor are the words that say how or where a live take was
/// played: "(Live ver.)", "[MTV Unplugged]", "(Acústico MTV)", "(Live) - 2023 Mix". Another cut like "(TV Size)", one with no
/// singer like "(Off Vocal)", or another arrangement like a remix, a cover or karaoke, still is.
#[must_use]
pub fn says_another_than_live(title: &str) -> bool {
    if in_tags(title, true).iter().any(|take| matches!(take, Take::Short | Take::Instrumental)) {
        return true;
    }
    let words = script_runs(&written_words(&narrow(title)));
    let every = |target: &str, is_excused: &dyn Fn(&str, &str) -> bool| {
        let word = |at: Option<usize>| at.and_then(|at| words.get(at)).map_or("", String::as_str);
        words.iter().enumerate().all(|(at, one)| one != target || is_excused(word(at.checked_sub(1)), word(Some(at + 1))))
    };
    let mut excused = PRESENTATION.to_vec();
    if every("ver", &|before, _| {
        is(before, &LIVE_WORDS) || is(before, &PRESENTATION) || NORMALIZED_LIVE_MARKS.iter().any(|mark| before.ends_with(mark.as_str()))
    }) {
        excused.push("ver");
    }
    if every("acustico", &|before, after| before == "mtv" || after == "mtv") {
        excused.push("acustico");
    }
    if every("mix", &|before, _| is(before, &["stereo", "mono"]) || is_mix_year(before)) {
        excused.push("mix");
    }
    says_another_version(title, &excused.join(" "), "", false)
}

fn is_mix_year(word: &str) -> bool {
    word.chars().count() == 4 && (word.starts_with("19") || word.starts_with("20")) && is_number(word)
}

/// Whether an album is named for an unplugged concert, so it's the live take's. By a tag, whatever show's name comes before
/// the word, and a place after it: "(MTV Unplugged)", "(Unplugged in New York)". Or by its whole name, with the artist's
/// taken off either end: "Unplugged", "MTV Unplugged", "Unplugged in Tokyo". With more of a name after it, the word is a
/// name: "Unplugged Hearts". A tag of another take, "(Karaoke Unplugged)", makes the album that take's.
#[must_use]
pub fn names_unplugged_show(album: &str, artist: &str) -> bool {
    let written = narrow(&without_added_songs(album));
    let tags = tags_of(&written);
    if tags.iter().any(|tag| says_another_than_live(tag)) {
        return false;
    }
    tags.iter().any(|tag| is_unplugged_show(tag)) || is_named_for_show(&word_list(&bare_title(&written)), artist)
}

/// Whether a tag's own words end in "Unplugged", or go on with where the show was, or name "Acústico MTV".
fn is_unplugged_show(tag: &str) -> bool {
    let words = word_list(own(tag));
    if words.windows(2).any(|pair| matches!((pair[0].as_str(), pair[1].as_str()), ("acustico", "mtv") | ("mtv", "acustico"))) {
        return true;
    }
    let at = words.iter().position(|word| word == UNPLUGGED);
    at.is_some_and(|at| words.get(at + 1).is_none_or(|next| is(next, &SHOW_PLACES)))
}

/// Whether an album's name before its tags is the show's once the artist's own words are off either end.
fn is_named_for_show(words: &[String], artist: &str) -> bool {
    let mut name = words;
    for credit in std::iter::once(artist.to_string()).chain(artist_names(artist)).map(|credit| word_list(&credit)) {
        name = name.strip_prefix(credit.as_slice()).or_else(|| name.strip_suffix(credit.as_slice())).unwrap_or(name);
    }
    match name {
        [first] => first == UNPLUGGED,
        [first, second, rest @ ..] => first == "mtv" && second == UNPLUGGED || first == UNPLUGGED && second == "in" && !rest.is_empty(),
        [] => false,
    }
}

fn is_disco(note: &str) -> bool {
    note.strip_prefix("disco").is_some_and(|ending| is(ending, &DISCO_ENDINGS)) || DISCO_JAPANESE.iter().any(|label| label == note)
}

/// Whether a name's tag is a disco note. A dash note or an outer bracket can hold a second tag, such as a remaster note.
#[must_use]
pub fn names_disco(name: &str) -> bool {
    tags_of(&narrow(name)).into_iter().any(|tag| is_disco(&normalize(own(tag))))
}

/// A name's letters without the disco note they end in: "Album (ディスコ版)" and "Album - Ｄｉｓｃｏ　Ｖｅｒ．" are both "album".
#[must_use]
pub fn without_disco_note(name: &str) -> String {
    let mut letters = normalize(&narrow(name));
    let labels = DISCO_ENDINGS.iter().map(|ending| format!("disco{ending}")).chain(DISCO_JAPANESE.iter().cloned());
    let longest = labels.filter(|label| letters.ends_with(label.as_str())).map(|label| label.len()).max().unwrap_or(0);
    letters.truncate(letters.len() - longest);
    letters
}

/// Whether a link names a disco recording, which it can without the note delimiters of a search result.
#[must_use]
pub fn requests_disco(name: &str) -> bool {
    let written = narrow(name);
    let words = written_words(&written);
    let letters = normalize(&written);
    words.iter().any(|word| is(word, &["discoversion", "discomix"]))
        || words.windows(2).any(|pair| pair[0] == "disco" && is(&pair[1], &DISCO_ENDINGS))
        || DISCO_JAPANESE.iter().any(|label| letters.contains(label.as_str()))
}
