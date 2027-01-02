//! What helps read a song's lines: how its kanji are said, over them, and each line in Latin letters. Worked out here, so nothing is sent.

use crate::japanese::Japanese;
use crate::kana::{is_kana, is_kanji};
use crate::latin::{Script, latin_line, pinyin_over, script_of};
use crate::phone;
use crate::text::is_space;

/// A piece of a line, and how it's read when that isn't plain from it: kanji and their kana.
#[derive(Clone, Debug, PartialEq, Eq)]
pub struct Ruby {
    pub text: String,
    pub reading: Option<String>,
}

impl Ruby {
    pub(crate) fn plain(text: impl Into<String>) -> Self {
        Self { text: text.into(), reading: None }
    }

    pub(crate) fn read(text: impl Into<String>, reading: impl Into<String>) -> Self {
        Self { text: text.into(), reading: Some(reading.into()) }
    }
}

/// `parts` with those read as written next to each other as one.
pub(crate) fn together(parts: impl IntoIterator<Item = Ruby>) -> Vec<Ruby> {
    parts.into_iter().fold(Vec::new(), |mut parts: Vec<Ruby>, part| {
        match parts.last_mut() {
            Some(last) if last.reading.is_none() && part.reading.is_none() => last.text.push_str(&part.text),
            _ => parts.push(part),
        }
        parts
    })
}

/// The most letters the words of a song are read with, about an hour of speech. More would keep an app waiting for what no one sings.
const MOST_LETTERS: usize = 20_000;

/// Of each line of a song, what helps read it. None of a kind is when no line has any.
#[derive(Clone, Debug, Default, PartialEq, Eq)]
pub struct Readings {
    /// The line in parts, with readings over some: kana over Japan's kanji, and pinyin over China's. None for one with nothing to read.
    pub over: Option<Vec<Option<Vec<Ruby>>>>,
    /// The line in Latin letters, or none for one that's in them already.
    pub latin: Option<Vec<Option<String>>>,
}

impl Readings {
    /// What a button for those over the line shows: あ for kana and 拼 for pinyin. None when there are none.
    #[must_use]
    pub fn sign(&self) -> Option<&'static str> {
        let first = self.over.iter().flatten().flatten().flatten().find_map(|part| part.reading.as_deref())?;
        Some(if first.contains(is_kana) { "あ" } else { "拼" })
    }

    /// Of `lines`. Japanese has none without its dictionary, which is opened for no other song. Nor have more letters than any song's.
    #[must_use]
    pub fn of<'j>(lines: &[String], japanese: impl FnOnce() -> Option<&'j Japanese>) -> Self {
        let letters: usize = lines.iter().map(|line| line.chars().count()).sum();
        let Some(script) = script_of(lines).filter(|_| letters <= MOST_LETTERS) else { return Self::default() };
        let japanese = if script == Script::Japanese { japanese() } else { None };
        let read = lines.iter().map(|line| {
            let (parts, latin) = read(line, script, japanese);
            (Some(parts).filter(|parts| parts.iter().any(|part| part.reading.is_some())), latin)
        });
        let (over, latin): (Vec<_>, Vec<_>) = read.unzip();
        Self { over: over.iter().any(Option::is_some).then_some(over), latin: latin.iter().any(Option::is_some).then_some(latin) }
    }
}

/// A line's parts where an app draws them one by one: those of a unit stay on one row, and each unit can start the next. Japanese and
/// Chinese break between any two characters, but no row starts with a mark that closes, 、 or 」, or ends with one that opens, 「.
#[must_use]
pub fn units(parts: &[Ruby]) -> Vec<Vec<Ruby>> {
    let pieces = parts.iter().flat_map(|part| match part.reading {
        Some(_) => vec![part.clone()],
        None => part.text.chars().map(Ruby::plain).collect(),
    });
    let mut units: Vec<Vec<Ruby>> = Vec::new();
    let mut before = None;
    for piece in pieces {
        // A mark goes on the letter before it, also one with a reading over it: a voicing mark of its own, か゛, or one that picks a kanji's form.
        let is_mark = piece.reading.is_none() && piece.text.contains(|letter| phone::MARK.contains(letter));
        if let Some(last) = units.last_mut().and_then(|unit| unit.last_mut()).filter(|_| is_mark) {
            last.text += &piece.text;
            continue;
        }
        let breaks = before.zip(piece.text.chars().next()).is_none_or(|(before, next)| is_break(before, next));
        before = piece.text.chars().next_back();
        match units.last_mut().filter(|_| !breaks) {
            Some(unit) => match unit.last_mut().filter(|last| last.reading.is_none() && piece.reading.is_none()) {
                Some(last) => last.text += &piece.text,
                None => unit.push(piece),
            },
            None => units.push(vec![piece]),
        }
    }
    units
}

/// Whether a row can end between two letters.
fn is_break(before: char, next: char) -> bool {
    const OPENS: &str = "「『（【〈《〔［｛“‘([{｢";
    const STAYS: &str =
        "」』）】〉》〕］｝”’)]}、。，．・：；！？,.:;!?…‥ーぁぃぅぇぉっゃゅょゎァィゥェォッャュョヮヵヶ々ゝゞヽヾ〜～゛゜｣､｡･ｰｧｨｩｪｫｯｬｭｮﾞﾟ";
    let is_own = |letter: char| is_kanji(letter) || is_kana(letter) || matches!(letter, '\u{3000}'..='〿' | '！'..='～');
    !is_space(next) && !OPENS.contains(before) && !STAYS.contains(next) && (is_space(before) || is_own(before) || is_own(next))
}

fn read(line: &str, script: Script, japanese: Option<&Japanese>) -> (Vec<Ruby>, Option<String>) {
    match (script, japanese) {
        (Script::Japanese, Some(japanese)) => {
            let read = japanese.read(line);
            (read.parts, Some(read.said).filter(|said| !said.is_empty()))
        }
        (Script::Chinese, _) => (pinyin_over(line), latin_line(line, script)),
        _ => (vec![Ruby::plain(line)], latin_line(line, script)),
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::japanese::shipped;

    fn of(lines: &[&str], japanese: Option<&Japanese>) -> Readings {
        Readings::of(&lines.iter().map(ToString::to_string).collect::<Vec<_>>(), || japanese)
    }

    /// Each part as its text and, after a colon, its reading.
    fn over(readings: &Readings) -> Option<Vec<String>> {
        let part = |part: &Ruby| part.reading.as_ref().map_or_else(|| part.text.clone(), |reading| format!("{}:{reading}", part.text));
        let line = |line: &Option<Vec<Ruby>>| line.iter().flatten().map(part).collect::<Vec<_>>().join("|");
        Some(readings.over.as_ref()?.iter().map(line).collect())
    }

    fn latin(readings: &Readings) -> Option<Vec<&str>> {
        Some(readings.latin.as_ref()?.iter().map(|line| line.as_deref().unwrap_or("-")).collect())
    }

    #[test]
    fn japanese_has_kana_over_its_kanji() {
        let read = of(&["君が明ける", "Hello", "きみと", ""], shipped());
        assert_eq!(over(&read), Some(["君:きみ|が|明:あ|ける", "", "", ""].map(str::to_string).to_vec()));
        assert_eq!((latin(&read), read.sign()), (Some(vec!["kimi ga akeru", "-", "kimi to", "-"]), Some("あ")));
        // As many letters as any song has are read, and no more.
        let (half, more) = ("君".repeat(MOST_LETTERS / 2), "君".repeat(MOST_LETTERS / 2 + 1));
        assert!(of(&[&half, &half], shipped()).over.is_some_and(|lines| lines.iter().all(Option::is_some)));
        assert_eq!(of(&[&half, &more], shipped()), Readings::default());
        // A song in kana alone has nothing over it.
        let read = of(&["きみと"], shipped());
        assert_eq!((over(&read), latin(&read), read.sign()), (None, Some(vec!["kimi to"]), None));
        assert_eq!(of(&["君が明ける"], None), Readings::default());
        // No other song opens the dictionary.
        let opened = std::cell::Cell::new(0);
        let open = || {
            opened.set(opened.get() + 1);
            shipped()
        };
        let asks = ["Hello", "Привет", "사랑해", "你好", "きみと"].map(|line| {
            let read = Readings::of(&[line.to_string()], open);
            (read.latin.is_some(), opened.get())
        });
        assert_eq!(asks, [(false, 0), (true, 0), (true, 0), (true, 0), (true, 1)]);
    }

    #[test]
    fn chinese_has_pinyin_over_each_character() {
        let read = of(&["我爱你, baby", "ㄒ一", "Oh"], None);
        assert_eq!(over(&read), Some(["我:wǒ|爱:ài|你:nǐ|, baby", "", ""].map(str::to_string).to_vec()));
        assert_eq!((latin(&read), read.sign()), (Some(vec!["wǒ ài nǐ, baby", "ㄒㄧ", "-"]), Some("拼")));
    }

    #[test]
    fn a_row_ends_where_the_line_can_be_cut() {
        let units = |line: &str| {
            let unit = |unit: &Vec<Ruby>| unit.iter().map(|part| part.text.as_str()).collect::<Vec<_>>().join("+");
            let read = of(&[line, "あ"], shipped()).over.unwrap_or_default();
            super::units(read[0].as_deref().unwrap_or_default()).iter().map(unit).collect::<Vec<_>>().join("|")
        };
        assert_eq!(units("「君と、ちょっと 歩こう」"), "「+君|と、|ちょっ|と |歩|こ|う」");
        assert_eq!(units("君は my love (oh) だ!"), "君|は |my |love |(oh) |だ!");
        assert_eq!(units("君の・歌ー"), "君|の・|歌+ー");
        assert_eq!(units("Oh君love"), "Oh|君|love");
        // A mark stays on its letter, and what's after it breaks as it would after that letter.
        let texts = |text: &str| super::units(&[Ruby::plain(text)]).concat().into_iter().map(|part| part.text).collect::<Vec<_>>();
        assert_eq!(texts("か\u{3099}君"), ["か\u{3099}", "君"]);
        assert_eq!(texts("ｶﾞｯﾂだ゛｢ﾖｰ｣"), ["ｶﾞｯ", "ﾂ", "だ゛", "｢ﾖｰ｣"]);
        assert_eq!(texts("cafe\u{301} 𠮟\u{fe00}る"), ["cafe\u{301} ", "𠮟\u{fe00}", "る"]);
        assert_eq!(texts("\u{3099}"), ["\u{3099}"]);
        let read = [Ruby::read("葛", "かつら"), Ruby::plain("\u{e0100}の")];
        assert_eq!(super::units(&read), [[Ruby::read("葛\u{e0100}", "かつら")], [Ruby::plain("の")]]);
        assert_eq!(super::units(&[]), Vec::<Vec<Ruby>>::new());
    }

    #[test]
    fn others_are_only_written_in_latin_letters() {
        let read = of(&["사랑해", "Oh"], None);
        assert_eq!((over(&read), latin(&read)), (None, Some(vec!["saranghae", "-"])));
        // A laugh's loose letters have none, and neither does a song in Latin letters.
        for lines in [["So funny ㅋㅋ"], ["Hello"]] {
            assert_eq!(of(&lines, shipped()), Readings::default());
        }
    }
}
