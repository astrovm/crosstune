//! The take of a song a name says it is: live, karaoke, a TV size.

mod albums;

pub use albums::*;

use crate::names::artist_names;
use crate::notes::{LIVE_WORDS, NORMALIZED_LIVE_MARKS, word_list};
use crate::text::delimiters::DASHES;
use crate::text::{is_blank, is_digit, letter_at, letter_before, narrow, normalize};
use std::collections::BTreeSet;
use std::sync::LazyLock;

/// What a song's tag can say its recording is, when it isn't the studio one.
#[derive(Clone, Copy, Debug, PartialEq, Eq, PartialOrd, Ord)]
pub enum Take {
    Live,
    Karaoke,
    Instrumental,
    Acoustic,
    Cover,
    Remix,
    Demo,
    Piano,
    Guitar,
    MusicBox,
    ACappella,
    Short,
    Medley,
    Practice,
}

type Kinds = &'static [(Take, &'static str)];

const FIRST_WORDS: Kinds = &[
    (Take::Karaoke, "karaoke ktv"),
    (Take::Instrumental, "instrumental inst"),
    (Take::Acoustic, "acoustic unplugged"),
    (Take::Demo, "demo"),
    (Take::Cover, "cover"),
    (Take::Piano, "piano"),
    (Take::Guitar, "guitar"),
    (Take::Remix, "remix"),
    (Take::MusicBox, "orgel musicbox"),
    (Take::ACappella, "acapella acappella cappella"),
    (Take::Short, "short"),
];

/// "Off Vocal", "TV Size": no word of its own says it, but both together do.
const PAIRS: Kinds = &[(Take::Instrumental, "offvocal offvoice"), (Take::Short, "tvsize tvedit tvver opsize edsize")];
const LAST_WORDS: Kinds =
    &[(Take::Remix, "remix"), (Take::Cover, "cover"), (Take::Karaoke, "karaoke"), (Take::Instrumental, "instrumental")];
const QUALIFIERS: [&str; 4] = ["version", "ver", "edit", "edition"];
/// What joins an album's songs and what else is on it: "Songs and Instrumentals".
const JOINS: [&str; 7] = ["and", "with", "plus", "y", "e", "et", "und"];
const LIVE_PAIRS: [&str; 3] = ["envivo", "aovivo", "endirecto"];
const LIVE_NOTE_WORDS: [&str; 27] = [
    "at", "from", "in", "on", "version", "ver", "performance", "recording", "session", "sessions", "concert", "tour", "acoustic",
    "unplugged", "remix", "cover", "karaoke", "demo", "demos", "instrumental", "instrumentals", "inst", "piano", "guitar", "acapella",
    "acappella", "cappella",
];

/// How a tag of another take starts. Singing, or playing, a song "てみた" is a fan's cover of it.
static MARKS: LazyLock<Vec<(Take, String)>> = LazyLock::new(|| {
    let marks: Kinds = &[
        (Take::Karaoke, "カラオケ 伴唱 卡拉ok 노래방"),
        (Take::Instrumental, "伴奏 オフボーカル オフヴォーカル オフボ インスト 纯音乐 純音樂 伴奏版 인스트"),
        (Take::Acoustic, "弾き語り アコースティック アンプラグド 어쿠스틱"),
        (Take::Cover, "歌ってみた 演奏してみた 弾いてみた 叩いてみた カバー カヴァー 翻唱 커버"),
        (Take::Remix, "リミックス 리믹스 混音"),
        (Take::Piano, "ピアノ"),
        (Take::Guitar, "ギター"),
        (Take::MusicBox, "オルゴール"),
        (Take::ACappella, "アカペラ"),
        (Take::Medley, "メドレー"),
        (Take::Practice, "練習"),
        (Take::Short, "ショートバージョン ショートver ショートサイズ tvサイズ tvバージョン tvヴァージョン"),
    ];
    marks.iter().flat_map(|(take, marks)| marks.split(' ').map(|mark| (*take, normalize(mark)))).collect()
});

fn take_of(kinds: &[(Take, &str)], word: &str) -> Option<Take> {
    kinds.iter().find(|(_, words)| words.split(' ').any(|one| one == word)).map(|(take, _)| *take)
}

/// The takes the tags of `name` say it is: "(ライブ)", "(Live from Budokan)", "- Live", "(TV Size)". Only how a tag starts,
/// or ends in a remix or a cover, counts, so a show's name inside one, and a credit, "(with Live Crew)", say nothing. A
/// caller can look into an unclear credit, "(Live Crew)", itself.
pub(crate) fn in_tags(name: &str, include_unclear_live: bool) -> BTreeSet<Take> {
    in_tags_by(name, &[], include_unclear_live)
}

/// The same, but a tag that is one of the `artists`' own names, "(Live Crew)", says nothing.
#[must_use]
pub fn in_tags_by(name: &str, artists: &[&str], include_unclear_live: bool) -> BTreeSet<Take> {
    in_order(name, artists, include_unclear_live).into_iter().collect()
}

/// When a caller needs one label, a non-live take takes precedence over live.
#[must_use]
pub fn says_another(name: &str) -> Option<Take> {
    says_another_by(name, &[])
}

/// The same, but a tag that is one of the `artists`' own names says nothing.
#[must_use]
pub fn says_another_by(name: &str, artists: &[&str]) -> Option<Take> {
    in_order(name, artists, true).into_iter().next()
}

/// The takes in the order the tags say them, and then live.
fn in_order(name: &str, artists: &[&str], include_unclear_live: bool) -> Vec<Take> {
    let named: Vec<String> = artists.iter().flat_map(|credit| artist_names(credit)).map(|name| normalize(&narrow(&name))).collect();
    let name = narrow(name);
    let tags: Vec<&str> = tags_of(&name).into_iter().filter(|tag| !named.contains(&normalize(tag))).collect();
    let others = |tag: &&str| {
        let mut takes = others_of(tag, FIRST_WORDS, 0);
        takes.extend(is_wordless_too(tag, &takes).then_some(Take::Instrumental));
        takes
    };
    let mut takes: Vec<Take> = tags.iter().flat_map(others).collect();
    if tags.iter().any(|tag| is_live(tag, include_unclear_live)) {
        takes.push(Take::Live);
    }
    takes
}

/// The text of each tag in `name`: what's inside brackets, and what follows a dash set apart by spaces.
pub(crate) fn tags_of(name: &str) -> Vec<&str> {
    [in_brackets(name), after_dashes(name)].concat()
}

/// What's inside each of a name's brackets, but those within others.
pub(crate) fn in_brackets(name: &str) -> Vec<&str> {
    let mut tags = Vec::new();
    let mut depth = 0;
    let mut start = 0;
    for (at, letter) in name.char_indices() {
        if "([【〔（［".contains(letter) {
            if depth == 0 {
                start = at + letter.len_utf8();
            }
            depth += 1;
        } else if ")]】〕）］".contains(letter) && depth > 0 {
            depth -= 1;
            if depth == 0 {
                tags.push(&name[start..at]);
            }
        }
    }
    tags
}

/// What follows each of a name's dashes set apart by spaces, up to the next.
pub(crate) fn after_dashes(name: &str) -> Vec<&str> {
    parts_at_dashes(name).split_off(1)
}

/// A name cut at each dash set apart by spaces, which starts the part after it.
fn parts_at_dashes(name: &str) -> Vec<&str> {
    let is_spaced = |(at, letter): &(usize, char)| {
        DASHES.contains(letter)
            && letter_before(name, *at).is_some_and(is_blank)
            && letter_at(name, at + letter.len_utf8()).is_some_and(is_blank)
    };
    let dashes = name.char_indices().filter(is_spaced).map(|(at, _)| at);
    let cuts: Vec<usize> = std::iter::once(0).chain(dashes).chain([name.len()]).collect();
    cuts.windows(2).map(|cut| &name[cut[0]..cut[1]]).collect()
}

fn is_number(word: &str) -> bool {
    word.chars().all(is_digit)
}

/// A tag's words, but the numbers it starts with.
fn words_of(tag: &str) -> Vec<String> {
    word_list(tag).into_iter().skip_while(|word| is_number(word)).collect()
}

fn pair_of(words: &[String]) -> String {
    words.iter().take(2).map(String::as_str).collect()
}

fn letters_of(tag: &str) -> String {
    normalize(tag).trim_start_matches(is_digit).to_string()
}

/// Whether a tag is a live note.
pub(crate) fn is_live_tag(tag: &str) -> bool {
    is_live(tag, false)
}

fn is_live(tag: &str, include_unclear: bool) -> bool {
    let words = words_of(tag);
    let named = words.first().is_some_and(|first| {
        LIVE_WORDS.contains(&first.as_str())
            && (first != "live"
                || include_unclear
                || words.get(1).is_none_or(|next| LIVE_NOTE_WORDS.contains(&next.as_str()) || is_number(next)))
    });
    let letters = letters_of(tag);
    named || LIVE_PAIRS.contains(&pair_of(&words).as_str()) || NORMALIZED_LIVE_MARKS.iter().any(|mark| letters.starts_with(mark))
}

/// How deep a tag inside others is still read. No name has more, and each deeper one would take more of the stack.
const DEEPEST: usize = 16;

/// The takes a tag says, and those in it, `depth` tags inside the name's own.
fn others_of(tag: &str, first_words: &[(Take, &str)], depth: usize) -> Vec<Take> {
    let words = words_of(tag);
    // A live note can also name a take, as "Live Karaoke" or "ライブカラオケ" does.
    let live = if words.first().is_some_and(|first| LIVE_WORDS.contains(&first.as_str())) {
        1
    } else if LIVE_PAIRS.contains(&pair_of(&words).as_str()) {
        2
    } else {
        0
    };
    // "Envivo" is a pair in one word.
    let others = words.get(live..).unwrap_or_default();
    let letters = letters_of(tag);
    let after_live = NORMALIZED_LIVE_MARKS.iter().find_map(|mark| letters.strip_prefix(mark.as_str())).unwrap_or(&letters);
    let start = MARKS
        .iter()
        .find(|(_, mark)| after_live.starts_with(mark))
        .map(|(take, _)| *take)
        .or_else(|| take_of(first_words, others.first()?))
        .or_else(|| take_of(PAIRS, &pair_of(others)));
    // The last take word names the take the words before it describe: "(Piano Karaoke Version)" is karaoke.
    let mut takes: Vec<Take> = last_of(others, start.is_some()).or(start).into_iter().collect();
    if depth < DEEPEST {
        takes.extend(tags_of(tag).into_iter().flat_map(|tag| others_of(tag, first_words, depth + 1)));
    }
    takes
}

/// Whether a tag that says a remix or a cover says it's an instrumental too: "(Instrumental Remix)", and not "(Instrumental & Remix)",
/// one of the two.
fn is_wordless_too(tag: &str, takes: &[Take]) -> bool {
    let words = words_of(tag);
    let mut named = words.iter().take_while(|word| *word != "by");
    takes.iter().any(|take| matches!(take, Take::Remix | Take::Cover))
        && !is_of_each(tag, &words)
        && named.any(|word| take_of(FIRST_WORDS, word) == Some(Take::Instrumental))
}

/// Whether a tag joins takes that songs are, one or the other, "Acoustic & Instrumental", and none is all of them.
fn is_of_each(tag: &str, words: &[String]) -> bool {
    tag.contains(['&', '+', '/', ',']) || words.iter().any(|word| JOINS.contains(&word.as_str()))
}

fn last_of(words: &[String], already_take: bool) -> Option<Take> {
    let by = words.iter().position(|word| word == "by").unwrap_or(words.len());
    if already_take {
        return words[..by].iter().rev().find_map(|word| take_of(LAST_WORDS, word));
    }
    trailing(words).or_else(|| trailing(&words[..by]))
}

fn trailing(words: &[String]) -> Option<Take> {
    let last = words.iter().rev().find(|word| !QUALIFIERS.contains(&word.as_str()) && !is_number(word))?;
    take_of(LAST_WORDS, last)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn a_title_notes_a_concert_wherever_in_its_tag_it_says_so() {
        for title in [
            "Song (MTV Unplugged)",
            "Song - MTV Unplugged",
            "Song (Acústico MTV)",
            "Song (BBC Sessions)",
            "Song (In Concert)",
            "Song (In Concerto)",
            "Song (Grabado En Vivo)",
            "ソング (武道館ライブ)",
            "ソング (MTVアンプラグド)",
        ] {
            assert!(notes_a_concert(title), "{title}");
        }
        for title in ["Song", "Live Forever", "Song (Violin Concerto)", "Song (feat. Live Crew)", "Song (Radio Edit)"] {
            assert!(!notes_a_concert(title), "{title}");
        }
    }

    #[test]
    fn a_place_can_come_first_in_a_live_tag() {
        for title in
            ["Song (BBC Radio 1 Live Version)", "Song - Acoustic Live Version", "Song [MTV Unplugged Live Ver.]", "Song (Radio 1: Live)"]
        {
            assert!(says_live(title), "{title}");
        }
        for title in ["Song (Long Live)", "Song (BBC Radio 1 Version)", "Song (Alive Version)", "Song (Live Forever Version)"] {
            assert!(!says_live(title), "{title}");
        }
    }

    /// Whichever songs a tag names, the song as it is can be one: then it says nothing of each.
    #[test]
    fn an_album_with_the_song_and_another_take_of_it_says_neither() {
        for tag in [
            "Main + Instrumental",
            "Main & Instrumental",
            "Vocal & Instrumental",
            "Original Vocals & Karaoke",
            "Original & Karaoke",
            "Karaoke + Vocal Version",
            "Radio Edit & Instrumental",
            "Extended & Instrumental",
            "Album and Instrumental",
            "Clean, Dirty and Instrumental",
            "Main, Instrumental & Acapella",
            "Karaoke / Remix / Single Mix + Instrumental",
            "Original und Karaoke",
            "Single plus Instrumental",
            "Remix + Original",
            "Original Mix & Remix",
            "Live & Original",
            "+ Original Karaoke",
            "+4 Karaoke",
            "& Instrumental",
            "Incl. Instrumental",
            "Including Karaoke Version",
            "Including Original Karaoke Tracks; 2022 Lacquer Master Sound",
            "inkl. Karaoke-Version",
            "Incl. Remix",
            "2 Track mit Instrumental Version",
            "Extended with Instrumental",
            "With Original Karaoke",
            "オリジナル・カラオケ付",
        ] {
            for album in [format!("Hits ({tag})"), format!("Hits - {tag}"), format!("Hits (Deluxe) [{tag}]")] {
                let own = without_added_songs(&album);
                assert_eq!(own, if album.contains('[') { "Hits (Deluxe) " } else { "Hits " }, "{album}");
                assert!(album_versions(&album).is_empty() && !says_live_on_album(&album), "{album}");
            }
        }
        for (tag, takes) in [
            ("Karaoke Version with Backing Vocals", vec![Take::Karaoke]),
            ("Instrumental + Backing Vocals", vec![Take::Instrumental]),
            ("Karaoke + Instrumental Version", vec![Take::Instrumental]),
            ("Karaoke Version by Main & Band", vec![Take::Karaoke]),
            ("Instrumental + Slowed", vec![Take::Instrumental]),
            ("Instrumental, Radio Edit", vec![Take::Instrumental]),
            ("Instrumental / Radio Edit", vec![Take::Instrumental]),
            ("Instrumental Version & Remix Version", vec![Take::Remix]),
            ("Piano & Strings Instrumental", vec![Take::Instrumental]),
            ("Piano & Vocal", vec![Take::Piano]),
            ("Remix & Radio Edit", vec![Take::Remix]),
            ("Original Karaoke", vec![Take::Karaoke]),
            ("Acoustic, Including Karaoke", vec![Take::Karaoke]),
            ("Cover with Piano", vec![Take::Cover]),
            ("With Original Demo", vec![]),
        ] {
            let album = format!("Hits ({tag})");
            assert_eq!(without_added_songs(&album), album);
            assert_eq!(album_versions(&album).into_iter().collect::<Vec<_>>(), takes, "{tag}");
        }
        for tag in ["Live with Acoustic Guitar", "Live, Including Acoustic Songs", "Live with Instrumental Songs"] {
            assert!(says_live_on_album(&format!("Hits ({tag})")), "{tag}");
        }
        assert_eq!(without_added_songs("Main & Karaoke"), "Main & Karaoke");
    }

    #[test]
    fn a_tag_says_the_take_it_starts_or_ends_with() {
        for (name, takes) in [
            ("Song (Live from Budokan)", vec![Take::Live]),
            ("Song (ライブ)", vec![Take::Live]),
            ("Song (Live Crew)", vec![]),
            ("Song (with Live Crew)", vec![]),
            ("Song - Piano Karaoke Version", vec![Take::Karaoke]),
            ("Song (Acoustic Cover by Artist)", vec![Take::Cover]),
            ("Song (Band Remix by Artist)", vec![Take::Remix]),
            ("Song (Instrumental Remix)", vec![Take::Instrumental, Take::Remix]),
            ("Song (Club Inst. Remix) [HD]", vec![Take::Instrumental, Take::Remix]),
            ("Song (Instrumental Cover by Artist)", vec![Take::Instrumental, Take::Cover]),
            ("Song (Instrumental & Remix)", vec![Take::Remix]),
            ("Song (Instrumental and Remix)", vec![Take::Remix]),
            ("Song (Remix by The Instrumental Band)", vec![Take::Remix]),
            ("Song (Remix by Artist) (Instrumental)", vec![Take::Instrumental, Take::Remix]),
            ("Song (Instrumental Karaoke)", vec![Take::Karaoke]),
            ("Song [TV Size]", vec![Take::Short]),
            ("Song (2024 En Vivo Karaoke)", vec![Take::Live, Take::Karaoke]),
            ("Song (Off Vocal (Demo))", vec![Take::Instrumental, Take::Demo]),
            ("Song (ライブカラオケ)", vec![Take::Live, Take::Karaoke]),
            ("Song (Live Karaoke)", vec![Take::Live, Take::Karaoke]),
            ("Hits (Live Instrumentals)", vec![Take::Live]),
            ("Song-Live", vec![]),
        ] {
            assert_eq!(in_tags(name, false).into_iter().collect::<Vec<_>>(), takes, "{name}");
        }
        assert!(in_tags("Song (Live Crew)", true).contains(&Take::Live));
    }

    #[test]
    fn an_album_says_the_take_of_every_song_on_it() {
        for (album, takes) in [
            ("Hits (Instrumentals)", vec![Take::Instrumental]),
            ("Hits [Demos]", vec![Take::Demo]),
            ("Hits (Acapellas)", vec![Take::ACappella]),
            ("Hits (Live) (Acústico)", vec![Take::Acoustic]),
            ("Hits (Live Instrumentals)", vec![Take::Instrumental]),
            // An instrumental can be played some way besides, where karaoke, a cover or a remix is told by that alone.
            ("Hits (Acoustic Instrumental)", vec![Take::Instrumental, Take::Acoustic]),
            ("Hits (Instrumental Acoustic)", vec![Take::Instrumental, Take::Acoustic]),
            ("Hits (Acoustic Instrumentals by Artist)", vec![Take::Instrumental, Take::Acoustic]),
            ("Hits (Piano Instrumental Version)", vec![Take::Instrumental, Take::Piano]),
            ("Hits (Instrumental Guitar)", vec![Take::Instrumental, Take::Guitar]),
            ("Hits (Orgel Instrumental)", vec![Take::Instrumental, Take::MusicBox]),
            ("Hits (Demo Instrumentals)", vec![Take::Instrumental, Take::Demo]),
            ("Hits (Unplugged Instrumental)", vec![Take::Instrumental]),
            ("Hits (Instrumental by The Piano Band)", vec![Take::Instrumental]),
            ("Hits (Piano Karaoke Version)", vec![Take::Karaoke]),
            ("Hits (Acoustic Instrumental Karaoke)", vec![Take::Karaoke]),
            ("Hits (Acoustic Instrumental Cover by Artist)", vec![Take::Cover]),
            ("Hits (Acoustic Instrumental Remix)", vec![Take::Remix]),
            ("Hits (Piano Acoustic)", vec![Take::Piano]),
            // With songs of each kind, only the last or the first is told, as ever.
            ("Hits (Acoustic & Instrumental)", vec![Take::Instrumental]),
            ("Hits (Acoustic / Instrumental)", vec![Take::Instrumental]),
            ("Hits (Acoustic + Instrumental)", vec![Take::Instrumental]),
            ("Hits (Acoustic, Instrumental)", vec![Take::Instrumental]),
            ("Hits (Acoustic and Instrumental)", vec![Take::Instrumental]),
            ("Hits (Instrumentals 2024 Remaster)", vec![Take::Instrumental]),
            ("Hits (Demos Remastered)", vec![Take::Demo]),
            ("Hits (Remix)", vec![Take::Remix]),
            ("Hits (Remastered Remix)", vec![Take::Remix]),
            ("Hits (Remix Remaster by Artist)", vec![Take::Remix]),
            // A new mix of the whole album is its edition.
            ("Hits (Deluxe) [2019 Remix & Remaster]", vec![]),
            ("Hits (Remix and Remastered Version)", vec![]),
            ("Hits (Remix & Remaster) [Demos]", vec![Take::Demo]),
            // What an edition adds says nothing of the songs the album had.
            ("Hits (Acoustic Bonus Tracks Edition)", vec![]),
            ("Hits (Acoustic Bonus)", vec![]),
            ("Hits (アコースティック・ボーナストラック)", vec![]),
            ("Hits (Acoustic) [Bonus Tracks]", vec![Take::Acoustic]),
            ("Hits (Acoustic at Bonus Arena)", vec![Take::Acoustic]),
            // What's written for an instrument is no arrangement of a song.
            ("Satie - Piano Works", vec![]),
            ("Satie - 3 Piano Pieces (Demos)", vec![Take::Demo]),
            ("Band - Guitar Concertos, Vol. 1", vec![]),
            ("Hits - Piano", vec![Take::Piano]),
            ("Hits - Guitar Covers", vec![Take::Guitar]),
            ("Hits - Karaoke Music", vec![Take::Karaoke]),
            // It may start with the song itself.
            ("Hits (Remixes)", vec![]),
            // As its last word says of all its songs.
            ("Hits Instrumentals", vec![Take::Instrumental]),
            ("The Demos (Deluxe Edition)", vec![Take::Demo]),
            ("Hits\u{a0}Acapellas ", vec![Take::ACappella]),
            ("Hits Instrumentals (Live)", vec![Take::Instrumental]),
            // It can be its name, or be told of some of its songs, or of songs that never had words.
            ("Instrumentals", vec![]),
            ("Songs and Instrumentals", vec![]),
            ("Songs & Instrumentals", vec![]),
            ("Best Instrumental Hits", vec![]),
            ("Hits Instrumental", vec![]),
        ] {
            assert_eq!(album_versions(album).into_iter().collect::<Vec<_>>(), takes, "{album}");
        }
        // Nor does a song's own title say so.
        assert!(loose("Hits Instrumentals Demos").is_empty());
        for (album, is_live) in [
            ("Hits (Live)", true),
            ("Hits (Live) [Bonus Track Version]", true),
            ("Hits (Live at Bonus Arena)", true),
            ("Hits (Unplugged) [Bonus Tracks]", true),
            ("Hits (Live EP Bonus Edition)", false),
            ("Hits [Live Bonus]", false),
            ("Hits (ライブ・ボーナストラック)", false),
            ("Hits (Unplugged Bonus Disc)", false),
            ("Hits - Live Bonus Tracks", false),
            // Only the tag that says so is the added songs'.
            ("Hits (Live (Bonus Tracks))", true),
            ("Hits - Live at Wembley (Bonus Tracks)", true),
            ("Hits (Deluxe (Live Bonus Tracks))", false),
        ] {
            assert_eq!(says_live_on_album(album), is_live, "{album}");
        }
        assert!(names_unplugged_show("Hits (MTV Unplugged) [Bonus Tracks]", ""));
        assert!(!names_unplugged_show("Hits (Bonus Disc: MTV Unplugged)", ""));
    }

    #[test]
    fn an_albums_name_loses_the_tags_of_the_songs_an_edition_adds() {
        for (album, own) in [
            ("Hits (Live Sessions Bonus Disc)", "Hits "),
            ("Hits [ライブ・ボーナストラック] (Live)", "Hits  (Live)"),
            ("Hits （Ｌｉｖｅ　Ｂｏｎｕｓ　Ｔｒａｃｋｓ）", "Hits "),
            ("Hits - Live Bonus Tracks - Remastered", "Hits - Remastered"),
            ("Hits (Bonus Disc (Live)) (Live)", "Hits  (Live)"),
            ("Bonus Tracks", "Bonus Tracks"),
            ("Hits) (Live", "Hits) (Live"),
            ("Hits (Live)", "Hits (Live)"),
        ] {
            assert_eq!(without_added_songs(album), own, "{album}");
        }
        // As deep as any tag is read.
        let nested = |tag: &str, depth: usize| format!("Hits {}{tag} Hall{}", "(".repeat(depth), ")".repeat(depth));
        assert_eq!(without_added_songs(&nested("(Bonus)", 15)), nested("", 15));
        assert_eq!(without_added_songs(&nested("(Bonus)", 16)), nested("(Bonus)", 16));
    }

    #[test]
    fn a_tag_too_deep_inside_others_says_nothing() {
        let demo = |depth: usize| in_tags(&format!("Song {}(Demo){}", "(a ".repeat(depth), " b)".repeat(depth)), false);
        assert!(demo(16).contains(&Take::Demo));
        assert!(demo(17).is_empty());
        assert!(demo(10_000).is_empty());
    }
}
