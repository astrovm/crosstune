use super::*;
use crate::recorded::compare;
use crate::replay::Replay;
use std::collections::HashMap;
use std::sync::Mutex;

/// A device that tells each text's language as it's given, and none for others.
#[derive(Default)]
pub(crate) struct Device {
    told: HashMap<&'static str, (&'static str, f32)>,
    /// What it tells of any other text.
    rest: Option<(&'static str, f32)>,
    asked: Mutex<Vec<String>>,
}

impl Device {
    pub(crate) fn telling(tag: &'static str, confidence: f32) -> Self {
        Self { rest: Some((tag, confidence)), ..Self::default() }
    }

    /// One that only knows these.
    pub(crate) fn knowing(told: &[(&'static str, (&'static str, f32))]) -> Self {
        Self { told: told.iter().copied().collect(), ..Self::default() }
    }

    fn asked(&self) -> Vec<String> {
        std::mem::take(&mut self.asked.lock().unwrap_or_else(std::sync::PoisonError::into_inner))
    }
}

impl Linguist for Device {
    fn language_of<'a>(&'a self, text: &'a str) -> Waiting<'a, Option<Told>> {
        self.asked.lock().unwrap_or_else(std::sync::PoisonError::into_inner).push(text.to_string());
        let told = self.told.get(text).copied().or(self.rest);
        Box::pin(std::future::ready(told.map(|(tag, confidence)| Told { tag: tag.to_string(), confidence })))
    }
}

fn language(device: &Device, lines: &[&str], target: &str) -> Option<String> {
    let lines: Vec<String> = lines.iter().map(|line| (*line).to_string()).collect();
    Replay::silent().run(song_language(&lines, target, device))
}

/// What a device that says `tag` of anything makes of a song, for a reader of Spanish.
fn told(tag: &'static str, confidence: f32, line: &str) -> Option<String> {
    language(&Device::telling(tag, confidence), &[line], "es-AR")
}

fn sent<'a>(device: &Device, lines: &[&'a str], target: &str) -> Vec<&'a str> {
    Replay::silent().run(to_send(lines.to_vec(), &lines.concat(), target, device))
}

/// A tag's row in `languages.tsv.gz`, as the app's `CoreAnswersTest` has it.
#[test]
fn a_readers_language_picks_what_the_words_go_into_as_the_apps_does() -> std::io::Result<()> {
    compare("languages", |tag, _| {
        let target = target_for(tag);
        vec![tag.to_string(), target.clone(), as_sung(&target).to_string()]
    })
}

#[test]
fn what_the_words_go_into_is_the_languages_first_where_its_own_isnt_there() {
    let picked = [
        ("es-419", "es-AR"),
        ("es-ES", "es-ES"),
        ("es", "es-AR"),
        ("en", "en-US"),
        ("en-GB", "en-GB"),
        ("pt_PT", "pt-PT"),
        ("pt", "pt-BR"),
        ("de-AT", "de"),
        ("in", "id"),
        // One the app doesn't translate into still has its own.
        ("sv-SE", "sv"),
        ("zh-CN", "zh-CN"),
        ("zh-HK", "zh-TW"),
        ("zh-Hant-TW", "zh-TW"),
        // Its script says more than where it's spoken.
        ("zh-Hans-HK", "zh-CN"),
        ("zh-Hant-CN", "zh-TW"),
    ];
    for (reader, target) in picked {
        assert_eq!(target_for(reader), target, "{reader}");
    }
}

#[test]
fn a_song_is_in_the_language_the_device_is_sure_of() {
    assert_eq!(told("es", 0.97, "Hola").as_deref(), Some("es"));
    assert_eq!(told("es", 0.8, "Hola").as_deref(), Some("es"));
    assert_eq!(told("pt-PT", 0.9, "Olá").as_deref(), Some("pt"));
    assert_eq!(told("es", 0.79, "Hola"), None);
    assert_eq!(told("und", 1.0, "Hola"), None);
    assert_eq!(told("", 1.0, "Hola"), None);
    assert_eq!(language(&Device::default(), &["Hola"], "es-AR"), None);
}

#[test]
fn chinese_is_told_by_how_its_written() {
    assert_eq!(told("zh", 0.99, "我們這樣說").as_deref(), Some("zh-TW"));
    assert_eq!(told("zh", 0.99, "我们这样说").as_deref(), Some("zh-CN"));
    // Told how it's written, that's how.
    assert_eq!(told("zh-Hant", 0.99, "我们").as_deref(), Some("zh-TW"));
    assert_eq!(told("zh-Hans", 0.99, "我們").as_deref(), Some("zh-CN"));
    // As where it's spoken does, unless both are told. It's spoken elsewhere too.
    for tag in ["zh-CN", "zh-SG", "zh-Hans-TW"] {
        assert_eq!(told(tag, 0.99, "我們").as_deref(), Some("zh-CN"), "{tag}");
    }
    for tag in ["zh-TW", "zh-HK", "zh-MO", "zh-Hant-CN"] {
        assert_eq!(told(tag, 0.99, "我们").as_deref(), Some("zh-TW"), "{tag}");
    }
    assert_eq!(told("zh-MY", 0.99, "我們").as_deref(), Some("zh-TW"));
    let chinese = Device::telling("zh", 0.99);
    // By the whole song, not just the start of it that the device reads.
    let long = format!("们{}", "我想你".repeat(333));
    assert_eq!(language(&chinese, &[&long, "我們這樣說"], "es-AR").as_deref(), Some("zh-TW"));
    // "I miss you" is written the same in both: the reader's own, and simplified for anyone else.
    for (target, taken) in [("zh-TW", "zh-TW"), ("zh-CN", "zh-CN"), ("es-AR", "zh-CN")] {
        assert_eq!(language(&chinese, &["我想你"], target).as_deref(), Some(taken));
    }
    // As many of each is simplified, whatever the reader's; one more tells which.
    assert_eq!(language(&chinese, &["们們"], "zh-TW").as_deref(), Some("zh-CN"));
    assert_eq!(language(&chinese, &["们們们"], "zh-TW").as_deref(), Some("zh-CN"));
    assert_eq!(language(&chinese, &["我們"], "zh-CN").as_deref(), Some("zh-TW"));
}

#[test]
fn a_language_with_two_codes_is_told_as_a_readers_own_is() {
    for (sung, reader) in [("iw", "he"), ("he", "iw"), ("no", "nb-NO"), ("nb", "no"), ("in", "id"), ("yi", "ji"), ("fil", "fil")] {
        assert_eq!(told(sung, 1.0, "la la").as_deref(), Some(as_sung(&target_for(reader))), "{sung}");
    }
}

#[test]
fn only_lines_with_words_are_read_for_their_language_and_only_so_many() {
    let device = Device::telling("en", 0.95);
    assert_eq!(language(&device, &["Night sky", "♪", "", "1, 2, 3", "Stars"], "es-AR").as_deref(), Some("en"));
    assert_eq!(device.asked(), ["Night sky\nStars"]);
    // With none, it isn't asked.
    assert_eq!(language(&device, &["♪", "123", ""], "es-AR"), None);
    assert!(device.asked().is_empty());
    let read = |line: &str| {
        _ = language(&device, &["a", line], "es-AR");
        device.asked().concat().encode_utf16().count()
    };
    assert_eq!([read(&"a".repeat(997)), read(&"a".repeat(998)), read(&"a".repeat(3_000))], [999, 1_000, 1_000]);
    // A letter past U+FFFF is two, and never cut in half.
    assert_eq!([read(&"𞤔".repeat(499)), read(&"𞤔".repeat(500))], [1_000, 1_000]);
}

#[test]
fn a_chinese_line_that_reads_the_same_in_both_is_written_as_its_song_is() {
    let chinese = Device::telling("zh", 0.99);
    // A song in traditional characters: its line "I miss you" has none that tell, and isn't sent for a reader in Taiwan.
    let traditional = ["我們這樣說", "我想你"];
    assert!(sent(&chinese, &traditional, "zh-TW").is_empty());
    // A reader of simplified is sent both, as the song is in the other Chinese.
    assert_eq!(sent(&chinese, &traditional, "zh-CN"), traditional);
    // In a song in simplified, the same line goes with the rest for the reader in Taiwan. Which is why: "Are you happy" is written
    // apart in the two, 你快樂嗎, with characters too rare to be told by.
    for simplified in [["我们这样说", "我想你"], ["我们这样说", "你快乐吗"]] {
        assert_eq!(sent(&chinese, &simplified, "zh-TW"), simplified);
    }
    // A song with none that tell reads the same to either, and is sent for neither; anyone else has it translated.
    let same = ["我想你", "你好"];
    assert!(sent(&chinese, &same, "zh-TW").is_empty() && sent(&chinese, &same, "zh-CN").is_empty());
    assert_eq!(sent(&chinese, &same, "en-US"), same);
}

#[test]
fn a_line_the_device_is_sure_is_in_the_readers_language_isnt_sent_and_one_it_cant_tell_is() {
    // A Spanish song with an English chorus, for a reader in Latin America.
    let told = [
        ("Quiero que bailes conmigo esta noche bajo las estrellas", ("es", 1.0)),
        ("Bailando en la playa toda la noche", ("es", 0.6)),
        ("Te quiero tanto, mi amor", ("eo", 0.6)),
        ("Dance with me tonight under the stars, my love", ("en", 1.0)),
    ];
    let device = Device::knowing(&told);
    let lines = [told[0].0, told[1].0, told[2].0, told[3].0, "Bésame"];
    assert_eq!(sent(&device, &lines, "es-AR"), lines[1..]);
    assert_eq!(device.asked(), lines);
    // For an English reader, the Spanish lines go and the English one it's sure of stays.
    assert_eq!(sent(&device, &lines, "en-US"), [lines[0], lines[1], lines[2], lines[4]]);
}
