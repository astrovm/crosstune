//! Lyrics, line by line, in another language, from Google Translate, or from MyMemory where it can't. Neither asks for an
//! account; MyMemory only translates so much a day. Each line is kept once translated, so a chorus, or a song read again,
//! costs nothing more. A song already in the reader's language is never sent.

use crate::entities;
use crate::json;
use crate::kept::{Answers, DAY_MS, Shelf};
use crate::languages::{Linguist, as_sung, has_words, song_language, to_send};
use crate::pattern::{Pattern, caseless, pattern};
use crate::text::{anycase, is_blank, is_letter, nfc, trim};
use crate::web::asking;
use crate::web_access::{Outside, Request, Trouble};
use serde_json::Value;
use std::collections::{HashMap, HashSet};
use std::sync::{Arc, LazyLock, Mutex, MutexGuard, PoisonError};

const GOOGLE_URL: &str = "https://clients5.google.com/translate_a/t";
const MYMEMORY_URL: &str = "https://api.mymemory.translated.net/get";
/// Lines asked of Google at once: a whole song, most of the time.
const GOOGLE_LINES: usize = 100;
/// MyMemory's limit on what's sent at once is 500 bytes; a little under, to be safe.
const MYMEMORY_BYTES: usize = 450;
/// What MyMemory says for words already in the language asked for.
const SAME_LANGUAGE: &str = "DISTINCT LANGUAGES";
/// Google working out what language each line is in.
const AUTO: &str = "auto";
const ENGLISH: &str = "en";
const YORUBA: &str = "yo";
/// Letters Yoruba writes and English doesn't: "ọmọ", "ṣé".
const YORUBAS_LETTERS: &str = "ẹọṣẸỌṢ";
/// The last of the letters English borrows, as in café and Pérignon.
const LATIN_1: char = '\u{ff}';
const MOST_KEPT: usize = 4_000;
/// The most a song's translation takes, each time a line is sung. A long one takes some thousands.
const MOST_BYTES: u64 = 4 * 1024 * 1024;

/// Spoken Korean, each a word of its own, and how it's written; the longer first, as one holds another.
static SPOKEN_KOREAN: LazyLock<[(Pattern, &str); 4]> = LazyLock::new(|| {
    [("암만해도", "아무래도"), ("암만", "아무리"), ("글구", "그리고"), ("멀", "뭘")]
        .map(|(spoken, written)| (pattern(&format!("(?<![가-힣]){spoken}(?![가-힣])")), written))
});

/// A line with the spoken Korean the services read as other words written out, as a lyric sings it: "암만 봐도" ("no matter how
/// I look") came back about cancer, 암.
fn written(line: &str) -> String {
    SPOKEN_KOREAN.iter().fold(line.to_string(), |line, (spoken, written)| spoken.replaced(&line, written))
}

static TAG: LazyLock<Pattern> = LazyLock::new(|| caseless("</?[a-z][^<>]*>"));
/// A tag that starts a new line on a page.
static BREAK: LazyLock<Pattern> = LazyLock::new(|| caseless(r"</?(?:br|p|div|ul|li|blockquote|h[1-6])(?:[\s/][^<>]*)?>"));

/// A row as MyMemory writes it, for a page: "I&#39;m &lt;3", at times with the tags of whoever translated it first.
fn text_of(row: &str) -> String {
    let text = entities::read_as_page(&TAG.replaced(&BREAK.replaced(row, " "), ""));
    let words: Vec<&str> = text.split([' ', '\t', '\r', '\n']).filter(|word| !word.is_empty()).collect();
    trim(&words.join(" ")).to_string()
}

/// Whether a translation is only the line again, which is no use under itself.
fn is_same(line: &str, translation: &str) -> bool {
    trim(line).chars().map(anycase).eq(translation.chars().map(anycase))
}

fn is_empty(text: &str) -> bool {
    text.chars().all(is_blank)
}

/// What came of translating a song.
#[derive(Clone, Debug, PartialEq, Eq)]
pub enum Translation {
    /// It's in a language the reader knows already.
    NotNeeded,
    /// Each line's translation where it reads differently, or none where there's nothing to translate.
    Lines(Vec<Option<String>>),
    /// It couldn't be done, maybe offline or out of the day's translations.
    Failed,
}

#[derive(Clone, Copy)]
enum Service {
    Google,
    MyMemory,
}

impl Service {
    /// What a line's translation is kept as: Google's apart from MyMemory's, so Google is asked again for those it couldn't do.
    fn key(self, target: &str, line: &str) -> String {
        let name = match self {
            Self::Google => "google",
            Self::MyMemory => "",
        };
        format!("{name}|{target}|{line}")
    }
}

pub struct Translator {
    outside: Arc<dyn Outside>,
    kept: Option<Mutex<Answers>>,
}

impl Translator {
    #[must_use]
    pub fn new(outside: Arc<dyn Outside>, shelf: Option<Arc<dyn Shelf>>) -> Self {
        let today = outside.now_ms() / DAY_MS;
        Self { kept: shelf.map(|shelf| Mutex::new(Answers::on(shelf, MOST_KEPT, today))), outside }
    }

    /// A song's lines in `target`, one of [`crate::languages::TRANSLATED_INTO`], for a reader who also knows the languages in
    /// `known`, as [`crate::languages::SUNG_IN`] has them. Neither a song nor a line the device is sure they can read is sent.
    pub async fn translate_song(&self, lines: &[String], target: &str, known: &[String], linguist: &dyn Linguist) -> Translation {
        if let Some(language) = song_language(lines, target, linguist).await
            && (language == as_sung(target) || known.contains(&language))
        {
            return Translation::NotNeeded;
        }
        let sent = to_send(words(lines), &lines.concat(), target, linguist).await;
        let found = self.found(&sent, target).await;
        found.and_then(|found| shown(lines, &found)).map_or(Translation::Failed, Translation::Lines)
    }

    /// `lines` in `target`, whatever language they're in: each one's translation where it reads differently, or none where
    /// there's nothing to translate; none for all of them when it couldn't be done.
    pub async fn translate(&self, lines: &[String], target: &str) -> Option<Vec<Option<String>>> {
        shown(lines, &self.found(&words(lines), target).await?)
    }

    async fn found<'a>(&'a self, words: &[&'a str], target: &'a str) -> Option<HashMap<&'a str, String>> {
        let mut song = InTranslation { translator: self, target, found: HashMap::new(), bytes: 0 };
        // Google's, kept or asked now; for the lines it can't do, e.g. offline or turned away, MyMemory's.
        let is_done = song.translated(words, Service::Google).await || song.translated(words, Service::MyMemory).await;
        let found = song.found;
        if let Some(mut kept) = self.kept() {
            kept.save();
        }
        is_done.then_some(found)
    }

    fn kept(&self) -> Option<MutexGuard<'_, Answers>> {
        self.kept.as_ref().map(|kept| kept.lock().unwrap_or_else(PoisonError::into_inner))
    }

    fn today(&self) -> u64 {
        self.outside.now_ms() / DAY_MS
    }

    async fn ask(&self, request: Request) -> Result<Value, Trouble> {
        let answer = self.outside.send(request).await?;
        if !answer.is_success() {
            return Err(Trouble::Refused(answer.status));
        }
        json::read(&answer.body).ok_or(Trouble::Unreadable)
    }

    /// Google Translate, as Chrome's dictionary asks it, with no account: each line its own row back, blank for one it has
    /// nothing for.
    async fn google(&self, batch: &[&str], target: &str) -> Result<Vec<String>, Trouble> {
        let rows = self.google_rows(batch, AUTO, target).await?;
        let mut found: Vec<String> = rows.iter().map(|row| row.text.clone()).collect();
        for (asked, from) in misread_as_english(batch, &rows, target) {
            match self.google_again(batch, &asked, &from, target).await {
                Ok(again) => asked.into_iter().zip(again).for_each(|(at, row)| found[at] = row.text),
                Err(trouble) if asked.iter().any(|&at| !is_empty(&found[at])) => return Err(trouble),
                // They came back blank, so the rest lose nothing without them.
                Err(_) => {}
            }
        }
        // Google at times answers a line with nothing, and asked again, translates it. Still nothing, it's left for the next
        // time it's asked.
        let blank: Vec<usize> = (0..found.len()).filter(|&at| is_empty(&found[at])).collect();
        let again = self.google_again(batch, &blank, AUTO, target).await.unwrap_or_default();
        blank.into_iter().zip(again).for_each(|(at, row)| found[at] = row.text);
        Ok(found)
    }

    /// Some of a batch's lines, asked again.
    async fn google_again(&self, batch: &[&str], asked: &[usize], from: &str, target: &str) -> Result<Vec<Row>, Trouble> {
        if asked.is_empty() {
            return Ok(Vec::new());
        }
        self.google_rows(&asked.iter().map(|&at| batch[at]).collect::<Vec<_>>(), from, target).await
    }

    async fn google_rows(&self, lines: &[&str], from: &str, target: &str) -> Result<Vec<Row>, Trouble> {
        let url = asking(GOOGLE_URL, &[("client", "dict-chrome-ex"), ("sl", from), ("tl", target)]);
        let rows = self.ask(Request::form(url, lines.iter().map(|line| ("q", written(line))))).await?;
        // Rows other than the lines asked, e.g. turned away with a page instead, leave the rest to MyMemory.
        let rows = rows.as_array().filter(|rows| rows.len() == lines.len()).ok_or(Trouble::Unreadable)?;
        let said = |value: &Value| value.as_str().map(trim).unwrap_or_default().to_string();
        // Asked from a language of its own, a row is the line alone.
        let row = |row: &Value| match row.as_array() {
            Some(_) => Row { text: said(&row[0]), language: said(&row[1]) },
            None => Row { text: said(row), language: from.to_string() },
        };
        Ok(rows.iter().map(row).collect())
    }

    /// MyMemory's rows for some lines, as they're written, one per line.
    async fn my_memory(&self, asked: &str, target: &str) -> Result<Vec<String>, Trouble> {
        let url = asking(MYMEMORY_URL, &[("q", asked), ("langpair", &format!("Autodetect|{target}"))]);
        let reply = self.outside.send(Request::get(url)).await?;
        let answer = json::read(&reply.body).unwrap_or_default();
        // Words already in the language are refused rather than given back, so they're given back here.
        if answer["responseDetails"].as_str().is_some_and(|details| details.to_uppercase().contains(SAME_LANGUAGE)) {
            return Ok(asked.split('\n').map(str::to_string).collect());
        }
        if !reply.is_success() {
            return Err(Trouble::Refused(reply.status));
        }
        // Out of the day's translations, it says so with a status other than 200, and "translates" into that notice.
        let status = json::Json::whole(&answer, "responseStatus").unwrap_or_default();
        if status != 200 || answer["quotaFinished"] == true {
            return Err(Trouble::Said(status));
        }
        let translated = answer["responseData"]["translatedText"].as_str().ok_or(Trouble::Unreadable)?;
        Ok(translated.split('\n').map(text_of).collect())
    }
}

/// A line as Google has it, and the language it was read as.
struct Row {
    text: String,
    language: String,
}

/// The lines worth translating, each once.
fn words(lines: &[String]) -> Vec<&str> {
    let mut had = HashSet::new();
    lines.iter().map(String::as_str).filter(|line| has_words(line) && had.insert(*line)).collect()
}

/// Each line's translation, or none of them when they're more than a song's: a line sung over and over is told each time.
fn shown(lines: &[String], found: &HashMap<&str, String>) -> Option<Vec<Option<String>>> {
    let bytes: u64 = lines.iter().filter_map(|line| found.get(line.as_str())).map(|translation| translation.len() as u64).sum();
    let each = |line: &String| found.get(line.as_str()).filter(|translation| !is_same(line, translation)).cloned();
    (bytes <= MOST_BYTES).then(|| lines.iter().map(each).collect())
}

/// The lines Google took for English that have words of another language in them, which come back as they were, and which
/// language to ask them from.
fn misread_as_english(batch: &[&str], rows: &[Row], target: &str) -> [(Vec<usize>, String); 2] {
    let letters: Vec<String> = batch.iter().map(|line| nfc(line)).collect();
    // English around a few words in the song's own language: "Nơi ấy em chờ (I'm in love)", "맞잖아, crime signs". Only lines with
    // letters English doesn't write, so "Buy you Dom Pérignon" stays English.
    let count = |language: &str| rows.iter().filter(|row| row.language == language).count();
    // The first of those most lines are read as.
    let language = rows.iter().rev().max_by_key(|row| count(&row.language)).map_or(ENGLISH, |row| &row.language);
    let is_mixed = |line: &str| line.chars().any(|letter| letter > LATIN_1 && is_letter(letter));
    let of_song = |at: &usize| language != ENGLISH && language != target && rows[*at].language == ENGLISH && is_mixed(&letters[*at]);
    // Pidgin and English around a Yoruba word in a song mostly in English are taken for English too: "Keep it moving, rọra
    // baddie" stays so.
    let has_yoruba = |line: &str| line.contains(|letter| YORUBAS_LETTERS.contains(letter));
    let of_yoruba = |at: &usize| !of_song(at) && target != YORUBA && rows[*at].language == ENGLISH && has_yoruba(&letters[*at]);
    let lines = 0..batch.len();
    [(lines.clone().filter(of_song).collect(), language.to_string()), (lines.filter(of_yoruba).collect(), YORUBA.to_string())]
}

/// Lines that go to MyMemory together: it keeps lines apart, one per row.
fn batches<'a>(lines: &[&'a str]) -> Vec<Vec<&'a str>> {
    let mut batches: Vec<Vec<&str>> = Vec::new();
    let mut bytes = 0;
    for line in lines {
        // One more for the line break before it.
        let more = bytes + 1 + line.len();
        match batches.last_mut().filter(|_| more <= MYMEMORY_BYTES) {
            Some(batch) => {
                batch.push(line);
                bytes = more;
            }
            None => {
                batches.push(vec![line]);
                bytes = line.len();
            }
        }
    }
    batches
}

/// A song's lines on their way into another language.
struct InTranslation<'a> {
    translator: &'a Translator,
    target: &'a str,
    found: HashMap<&'a str, String>,
    /// How long what's found is, each line once.
    bytes: u64,
}

impl<'a> InTranslation<'a> {
    /// Finds each line not found yet, as kept or else from `service`. Whether they all were.
    async fn translated(&mut self, words: &[&'a str], service: Service) -> bool {
        let today = self.translator.today();
        let mut missing = Vec::new();
        for line in words.iter().filter(|line| !self.found.contains_key(**line)).copied().collect::<Vec<_>>() {
            let kept = self.translator.kept().and_then(|mut kept| kept.get(&service.key(self.target, line), today).map(str::to_string));
            // One kept blank, as Google's answer to it once was, is asked again.
            match kept.filter(|kept| !is_empty(kept)) {
                Some(kept) => _ = self.found.insert(line, kept),
                None => missing.push(line),
            }
        }
        self.bytes = self.found.values().map(|translation| translation.len() as u64).sum();
        let asked = match service {
            Service::Google => self.by_google(&missing).await,
            Service::MyMemory => self.by_my_memory(&missing).await,
        };
        asked.is_ok()
    }

    /// Each batch translated is kept as it comes, so one failing later doesn't lose those, and asking again only asks for the
    /// rest. More than a song's translation is none, and isn't kept.
    fn keep(&mut self, service: Service, line: &'a str, translation: String) -> Result<(), Trouble> {
        self.bytes += translation.len() as u64;
        if self.bytes > MOST_BYTES {
            return Err(Trouble::Unreadable);
        }
        if let Some(mut kept) = self.translator.kept() {
            kept.put(&service.key(self.target, line), translation.clone(), self.translator.today());
        }
        self.found.insert(line, translation);
        Ok(())
    }

    async fn by_google(&mut self, lines: &[&'a str]) -> Result<(), Trouble> {
        for batch in lines.chunks(GOOGLE_LINES) {
            let rows = self.translator.google(batch, self.target).await?;
            for (line, translation) in batch.iter().zip(rows).filter(|(_, translation)| !is_empty(translation)) {
                self.keep(Service::Google, line, translation)?;
            }
        }
        Ok(())
    }

    async fn by_my_memory(&mut self, lines: &[&'a str]) -> Result<(), Trouble> {
        for batch in batches(lines) {
            let asked: Vec<String> = batch.iter().map(|line| written(line)).collect();
            let rows = self.translator.my_memory(&asked.join("\n"), self.target).await?;
            let is_apart = rows.len() == batch.len();
            for (at, (line, asked)) in batch.into_iter().zip(&asked).enumerate() {
                // With other rows than it went with, a batch is asked line by line.
                let translation = if is_apart { rows[at].clone() } else { self.translator.my_memory(asked, self.target).await?.join(" ") };
                self.keep(Service::MyMemory, line, translation)?;
            }
        }
        Ok(())
    }
}

#[cfg(test)]
mod tests;
