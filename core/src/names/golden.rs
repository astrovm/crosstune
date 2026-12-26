//! What the core takes for one song, against what the Android app took: `names-golden.tsv.gz`, the file that the app's own
//! `NamesGoldenTest` reads, with the pairs of its `NamePairs`, checked by the file's fingerprint of them.

use super::{names, word_set, words_match};
use crate::Song;
use crate::text::delimiters::ascii_brackets;
use crate::text::normalize;
use flate2::read::GzDecoder;
use std::collections::{HashMap, HashSet};
use std::fs::File;
use std::io::{BufRead, BufReader};

const GOLDEN: &str = concat!(env!("CARGO_MANIFEST_DIR"), "/../app/src/test/resources/names-golden.tsv.gz");
const ARTIST: &str = "Fake Band";
const WAYS: [&str; 6] = ["follow", "unknown", "follow-blank", "unknown-blank", "artist", "words"];

/// A title an app sends, against the title of the song asked for: each a base name with a tag after it, or before it.
#[derive(Clone, PartialEq, Eq, Hash)]
struct Pair {
    title_base: String,
    title_tag: String,
    numbered: bool,
    song_base: String,
    song_tag: String,
    before: bool,
}

impl Pair {
    fn new(title_base: &str, title_tag: &str, song_base: &str, song_tag: &str) -> Self {
        let [title_base, title_tag, song_base, song_tag] = [title_base, title_tag, song_base, song_tag].map(str::to_string);
        Self { title_base, title_tag, numbered: false, song_base, song_tag, before: false }
    }

    fn title(&self) -> String {
        let (first, last) = if self.before { (&self.title_tag, &self.title_base) } else { (&self.title_base, &self.title_tag) };
        let name = format!("{first} {last}");
        if self.numbered { format!("01 {}.mp3", name.trim()) } else { name.trim().to_string() }
    }

    fn song(&self) -> String {
        format!("{} {}", self.song_base, self.song_tag).trim().to_string()
    }

    /// Written with ASCII brackets and a hyphen for each em dash, or none where it has neither.
    fn in_ascii(&self) -> Option<Self> {
        let ascii = |text: &str| ascii_brackets(text).split('—').map(str::trim).collect::<Vec<_>>().join(" - ").trim().to_string();
        let written = Self {
            title_base: ascii(&self.title_base),
            title_tag: ascii(&self.title_tag),
            song_base: ascii(&self.song_base),
            song_tag: ascii(&self.song_tag),
            ..self.clone()
        };
        (written != *self).then_some(written)
    }
}

const SAME_RECORDING: [&str; 13] = [
    "[Explicit]", "(Clean)", "(Official Audio)", "(Official Video)", "(Lyric Video)", "(Lyrics)", "(From \"Fake Movie\")", "- Explicit",
    "- Official Audio", "(feat. Fake Guest)", "(2011 Remaster)", "(Radio Edit)", "(Mono)",
];

const OTHER_RECORDING: [&str; 45] = [
    "(Live)",
    "(Acoustic)",
    "(Remix)",
    "(Instrumental)",
    "(Karaoke)",
    "(Demo)",
    "(Cover)",
    "(Part 1)",
    "(Part 2)",
    "(Pt. 2)",
    "(Reprise)",
    "(Interlude)",
    "(Spanish Version)",
    "(English Version)",
    "(Versión Acústica)",
    "(En Vivo)",
    "(Ao Vivo)",
    "(Akustik Version)",
    "(Stripped)",
    "(Re-Recorded)",
    "(Taylor's Version)",
    "(Alternate Take)",
    "(Extended)",
    "(VIP)",
    "(Sped Up)",
    "(Slowed + Reverb)",
    "(Japanese Ver.)",
    "(Club Mix)",
    "(A Cappella)",
    "[Live]",
    "- Live",
    "- Remix",
    "(Live at Wembley)",
    "(From 'Fake Movie' / Live)",
    "(From \"Other Movie\")",
    "(ライブ)",
    "(カバー)",
    "(伴奏)",
    "(カラオケ)",
    "(라이브)",
    "(커버)",
    "(翻唱)",
    "(ライブ) [Explicit]",
    "(Live) [Explicit]",
    "[Explicit] (Live)",
];

const SOME_TAGS: [&str; 25] = [
    "",
    "[Explicit]",
    "- Explicit",
    "(Live)",
    "(Acoustic)",
    "(Cover)",
    "(Instrumental)",
    "- Live",
    "(Part 2)",
    "(ライブ)",
    "(カバー)",
    "(伴奏)",
    "(커버)",
    "– Live",
    "— Live",
    "- Live - Explicit",
    "(Live) (Acoustic)",
    "(Live at Wembley)",
    "- Live at Wembley",
    "(Remastered 2011)",
    "- 2011 Remaster",
    "(ピアノ弾いてみた)",
    "(Piano Cover)",
    "[MV]",
    "(Official Video)",
];

const OTHER_BASES: [(&str, &str); 20] = [
    ("愛", "恋"),
    ("Hello", "Hello World"),
    ("Rings", "7 Rings"),
    ("東京ライブ", "大阪ライブ"),
    ("Hotel California", "Hotel California Radio"),
    ("Song", "Song 2"),
    ("Fake Song", "Fake Song Two"),
    ("사랑", "사랑해"),
    ("爱情", "爱情公寓"),
    ("Любовь", "Любовь моя"),
    ("Canción", "Canción Triste"),
    ("Canción", "Cancion"),
    ("Fake Band - Fake Song", "Fake Song"),
    ("Fake Song - Fake Band", "Fake Song"),
    ("1999", "99"),
    ("Fake Song 2", "Fake Song"),
    ("Live Forever", "Forever"),
    ("Live", "Live Forever"),
    ("Cover Me", "Cover Me Up"),
    ("Fake Song", "Fake-Song"),
];

const SCRIPT_BASES: [&str; 6] = ["사랑", "爱情", "Любовь", "Canción", "Fake Song", "Live Forever"];

const WRITTEN: [(&str, &str); 37] = [
    ("愛 カバー", "恋 カバー"),
    ("愛【カバー】", "恋【カバー】"),
    ("愛（カバー）", "恋（カバー）"),
    ("愛【歌ってみた】", "恋【歌ってみた】"),
    ("愛 (歌ってみた)", "恋 (歌ってみた)"),
    ("사랑 커버", "이별 커버"),
    ("사랑 (커버)", "이별 (커버)"),
    ("愛 ライブ", "恋 ライブ"),
    ("愛【Cover】", "恋【Cover】"),
    ("Hello【Live】", "Hello World【Live】"),
    ("Hello（Live）", "Hello World（Live）"),
    ("Hello (Live)", "Hello World (Live)"),
    ("愛 (カバー)", "恋 (カバー)"),
    ("ライブ", "Live"),
    ("アイドル", "アイドル (ライブ)"),
    ("Fake Song", "Fake Song (Live)"),
    ("Fake Song", "Fake Song【Live】"),
    ("愛「カバー」", "恋「カバー」"),
    ("愛〔カバー〕", "恋〔カバー〕"),
    ("愛［カバー］", "恋［カバー］"),
    ("愛 - カバー", "恋 - カバー"),
    ("Fake Song【ライブ】", "Fake Song (Live)"),
    ("Fake Song（feat. Fake Guest）", "Fake Song"),
    ("Fake Song【feat. Fake Guest】", "Fake Song (feat. Fake Guest)"),
    ("Fake Song［M/V］", "Fake Song"),
    ("Fake Song〔Live〕", "Fake Song (Live)"),
    ("Fake Song—Live", "Fake Song - Live"),
    ("Fake Song — Explicit", "Fake Song"),
    ("Fake Song—2011 Remaster", "Fake Song"),
    ("Fake—Song", "Fake Song"),
    ("Fake—Song", "Fake"),
    ("愛「恋」", "愛"),
    ("愛『恋』", "愛"),
    ("Hello「World」", "Hello"),
    ("Hello『World』", "Hello World"),
    ("Hello — World", "Hello"),
    ("愛『Live』", "恋『Live』"),
];

/// These whole titles predate the fixture's separate base and tag fields.
const CORRECTED: [(&str, &str); 6] = [
    ("愛【Cover】", "恋【Cover】"),
    ("Hello【Live】", "Hello World【Live】"),
    ("Hello（Live）", "Hello World（Live）"),
    ("Hello (Live)", "Hello World (Live)"),
    ("Hello – Live", "Hello World – Live"),
    ("Hello — Live", "Hello World — Live"),
];

fn some_tags() -> Vec<String> {
    let brackets = ["()", "[]", "【】", "「」", "〔〕", "（）", "［］"].into_iter().flat_map(|pair| {
        let mut sides = pair.chars().map(String::from);
        let (open, close) = (sides.next().unwrap_or_default(), sides.next().unwrap_or_default());
        ["Live", "Cover", "Part 2", "カバー"].map(|tag| format!("{open}{tag}{close}"))
    });
    let dashes = ["-", "–", "—"].into_iter().flat_map(|dash| ["Live", "Part 2", "カバー"].map(|tag| format!("{dash} {tag}")));
    let bare = ["Live", "カバー", "커버", "—Live", "— 2011 Remaster", "（Remastered 2011）"].map(str::to_string);
    SOME_TAGS.into_iter().map(str::to_string).chain(brackets).chain(dashes).chain(bare).collect()
}

fn both_ways<'t>(pairs: &'t [(&'t str, &'t str)]) -> impl Iterator<Item = (&'t str, &'t str)> {
    pairs.iter().flat_map(|&(one, other)| [(one, other), (other, one)])
}

fn all_pairs() -> Vec<Pair> {
    let tags: Vec<&str> = std::iter::once("").chain(SAME_RECORDING).chain(OTHER_RECORDING).collect();
    let some = some_tags();
    let mut pairs = Vec::new();
    for base in ["Hello", "Fake Song", "愛", "東京ライブ"] {
        for theirs in &tags {
            let explicit = format!("{theirs} [Explicit]");
            for tag in [*theirs, explicit.trim()] {
                for ours in &tags {
                    let pair = Pair::new(base, tag, base, ours);
                    pairs.push(pair.clone());
                    if base == "Fake Song" {
                        pairs.push(Pair { numbered: true, ..pair });
                    }
                }
            }
        }
    }
    for (title, song) in both_ways(&OTHER_BASES) {
        pairs.extend(some.iter().flat_map(|theirs| some.iter().map(move |ours| Pair::new(title, theirs, song, ours))));
    }
    for base in SCRIPT_BASES {
        for theirs in &some {
            let bracketed = theirs.starts_with(['(', '[', '【', '「', '〔', '（', '［']) && !theirs.contains("Remaster");
            for ours in &some {
                let pair = Pair::new(base, theirs, base, ours);
                pairs.push(pair.clone());
                if bracketed {
                    pairs.push(Pair { before: true, ..pair });
                }
            }
        }
    }
    pairs.extend(both_ways(&WRITTEN).map(|(title, song)| Pair::new(title, "", song, "")));
    let mut seen = HashSet::new();
    pairs.retain(|pair| seen.insert(pair.clone()));
    pairs
}

/// What every pair is, as `NamePairs.fingerprint` says it.
fn fingerprint(pairs: &[Pair]) -> String {
    let said = pairs.iter().map(|pair| format!("{}\t{}", pair.title(), pair.song())).collect::<Vec<_>>().join("\n");
    let hash = said.encode_utf16().fold(0i32, |hash, unit| hash.wrapping_mul(31).wrapping_add(i32::from(unit)));
    format!("pairs\t{}\t{hash}", pairs.len())
}

fn tag_gave_title_words(pair: &Pair) -> bool {
    let (title, song) = (pair.title(), pair.song());
    if both_ways(&CORRECTED).any(|(one, other)| title == one && song == other) {
        return true;
    }
    if pair.title_tag.is_empty() && pair.song_tag.is_empty() || normalize(&pair.title_base) == normalize(&pair.song_base) {
        return false;
    }
    let (one, other) = (word_set(&pair.title_base), word_set(&pair.song_base));
    let shorter = if one.len() <= other.len() { &one } else { &other };
    shorter.is_empty() || shorter.len() == 1 && one != other
}

fn takes(way: &str, pair: &Pair) -> bool {
    let (title, song) = (pair.title(), pair.song());
    let asked = Song::new(&song, if way.ends_with("-blank") { "" } else { ARTIST });
    match way {
        "follow" | "follow-blank" => names(&title, "", &asked),
        "unknown" | "unknown-blank" => names(&title, "<unknown>", &asked),
        "artist" => names(&title, ARTIST, &asked),
        _ => words_match(&title, &song),
    }
}

type Taken = HashMap<String, HashSet<(String, String)>>;

fn golden() -> std::io::Result<(String, Taken)> {
    let mut lines = BufReader::new(GzDecoder::new(File::open(GOLDEN)?)).lines();
    let first = lines.next().transpose()?.unwrap_or_default();
    let mut taken = Taken::new();
    for line in lines {
        let line = line?;
        let mut parts = line.split('\t').map(str::to_string);
        if let (Some(way), Some(title), Some(song)) = (parts.next(), parts.next(), parts.next()) {
            taken.entry(way).or_default().insert((title, song));
        }
    }
    Ok((first, taken))
}

#[test]
fn every_pair_answers_as_the_android_app_does() -> std::io::Result<()> {
    let pairs = all_pairs();
    let known: HashSet<&Pair> = pairs.iter().collect();
    let (print, taken) = golden()?;
    assert_eq!(print, fingerprint(&pairs), "these aren't the pairs the golden file was made from");
    let took = |way: &str, pair: &Pair| taken.get(way).is_some_and(|taken| taken.contains(&(pair.title(), pair.song())));
    let expected = |way: &str, pair: &Pair| {
        let ascii = pair.in_ascii().filter(|ascii| known.contains(ascii));
        let read = ascii.as_ref().unwrap_or(pair);
        took(way, read) && !tag_gave_title_words(read)
    };
    let threads = std::thread::available_parallelism().map_or(1, |threads| threads.get().min(6));
    let wrong: Vec<String> = std::thread::scope(|scope| {
        let parts: Vec<_> = pairs
            .chunks(pairs.len().div_ceil(threads))
            .map(|part| {
                scope.spawn(|| {
                    let asked = part.iter().flat_map(|pair| WAYS.map(|way| (way, pair)));
                    let differ = asked.filter(|(way, pair)| takes(way, pair) != expected(way, pair));
                    differ
                        .map(|(way, pair)| {
                            format!("{}\t{way}\t{}\t{}", if takes(way, pair) { "TAKES" } else { "MISSES" }, pair.title(), pair.song())
                        })
                        .collect::<Vec<_>>()
                })
            })
            .collect();
        parts.into_iter().flat_map(|part| part.join().unwrap_or_else(|error| std::panic::resume_unwind(error))).collect()
    });
    let shown = wrong.iter().take(40).map(String::as_str).collect::<Vec<_>>().join("\n");
    assert!(wrong.is_empty(), "{} of {} answers differ:\n{shown}", wrong.len(), pairs.len() * WAYS.len());
    Ok(())
}
