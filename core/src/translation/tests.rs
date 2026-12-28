use super::*;
use crate::kept::tests::Paper;
use crate::languages::tests::Device;
use crate::replay::{Replay, answer, compare};
use crate::web::{address, query};
use serde_json::json;

fn lines(lines: &[&str]) -> Vec<String> {
    lines.iter().map(|line| (*line).to_string()).collect()
}

fn texts(value: &Value) -> Vec<String> {
    value.as_array().into_iter().flatten().filter_map(Value::as_str).map(str::to_string).collect()
}

/// The lines a request asks Google for.
fn asked(request: &Request) -> Vec<String> {
    let form = request.form.as_deref().unwrap_or_default();
    url::form_urlencoded::parse(form.as_bytes()).map(|(_, line)| line.into_owned()).collect()
}

fn asked_for(request: &Request, name: &str) -> Option<String> {
    query(&address(&request.url)?, name)
}

/// Google, translating each line into "<line>", and MyMemory nowhere to be found.
fn google() -> Arc<Replay> {
    Replay::answering(0, |request| {
        let rows: Value = asked(request).iter().map(|line| json!([format!("<{line}>"), "en"])).collect();
        answer(if request.url.starts_with(GOOGLE_URL) { 200 } else { 500 }, &rows.to_string(), &[])
    })
}

fn translated(web: &Arc<Replay>, song: &[&str], target: &str, known: &[&str], device: &Device) -> Translation {
    web.run(Translator::new(web.clone(), None).translate_song(&lines(song), target, &lines(known), device))
}

fn some(translated: &[&str]) -> Translation {
    Translation::Lines(translated.iter().map(|line| Some((*line).to_string())).collect())
}

#[test]
fn each_song_is_translated_as_the_app_does() -> std::io::Result<()> {
    compare("translator", |scene, web| {
        let given = &scene["given"];
        let shelf = Paper::saying(&given["kept"].to_string());
        let target = given["target"].as_str().unwrap_or_default();
        let found = web.run(Translator::new(web.clone(), Some(shelf.clone())).translate(&texts(&given["lines"]), target));
        // Nothing is asked that the app didn't ask.
        assert_eq!(web.unheard(), Vec::<String>::new(), "{}", scene["test"]);
        let kept = shelf.take().and_then(|kept| json::read(&kept));
        json!({"lines": found.map_or("failed".into(), |lines| json!(lines)), "kept": kept})
    })
}

#[test]
fn a_song_the_reader_knows_already_isnt_sent() {
    let web = google();
    let song = ["Cielo nocturno", "Estrellas"];
    // In the language it would go into, in whatever variety, or in another they know.
    assert_eq!(translated(&web, &song, "es-AR", &[], &Device::telling("es-MX", 0.9)), Translation::NotNeeded);
    assert_eq!(translated(&web, &song, "en-US", &["pt", "es"], &Device::telling("es", 0.9)), Translation::NotNeeded);
    assert!(web.asked().is_empty());
    assert_eq!(translated(&web, &song, "en-US", &["pt"], &Device::telling("es", 0.9)), some(&["<Cielo nocturno>", "<Estrellas>"]));
    // Nor when the device can't tell.
    assert_eq!(translated(&web, &song, "es-AR", &["es"], &Device::default()), some(&["<Cielo nocturno>", "<Estrellas>"]));
    assert_eq!(web.asked().len(), 2);
}

#[test]
fn a_line_the_reader_knows_in_a_song_they_dont_isnt_sent() {
    let web = google();
    let device = Device::knowing(&[("Cielo nocturno", ("es", 1.0))]);
    let song = ["Night sky", "Cielo nocturno", "♪", "Night sky"];
    let sky = Some("<Night sky>".to_string());
    assert_eq!(translated(&web, &song, "es-AR", &[], &device), Translation::Lines(vec![sky.clone(), None, None, sky]));
    let asked: Vec<_> = web.asked().iter().map(|(_, request)| (asked(request), asked_for(request, "tl"))).collect();
    assert_eq!(asked, [(lines(&["Night sky"]), Some("es-AR".to_string()))]);
}

#[test]
fn a_song_no_one_translates_is_a_failure_and_not_words_without_translation() {
    let web = Replay::answering(0, |_| answer(429, "<html>Too many requests</html>", &[]));
    assert_eq!(translated(&web, &["Night sky"], "es-AR", &[], &Device::default()), Translation::Failed);
    let asked: Vec<bool> = web.asked().iter().map(|(_, request)| request.url.starts_with(GOOGLE_URL)).collect();
    assert_eq!(asked, [true, false]);
    // Nothing to translate asks no one.
    assert_eq!(translated(&web, &["", "123", "♪"], "es-AR", &[], &Device::default()), Translation::Lines(vec![None; 3]));
    assert!(web.asked().is_empty());
}

/// One of two languages is asked for again from the song's own, and one Google had nothing for has nothing to lose by it.
#[test]
fn a_blank_line_that_cannot_be_asked_again_takes_nothing_from_the_rest() {
    let song = ["밤하늘", "별빛", "Good 밤", "Good 별"];
    let told = |third: &'static str, fourth: &'static str| {
        let web = Replay::answering(0, move |request| {
            let rows = json!([["Cielo", "ko"], ["Estrellas", "ko"], [third, "en"], [fourth, "en"]]);
            let is_first = asked(request).len() == song.len() && request.url.starts_with(GOOGLE_URL);
            if is_first { answer(200, &rows.to_string(), &[]) } else { answer(429, "<html>Sorry...</html>", &[]) }
        });
        translated(&web, &song, "es-AR", &[], &Device::default())
    };
    let some = |line: &str| Some(line.to_string());
    assert_eq!(told("", " "), Translation::Lines(vec![some("Cielo"), some("Estrellas"), None, None]));
    // Those that came back as they were may be translated by the other service, which has no answer here either.
    assert_eq!(told("", "Good 별"), Translation::Failed);
    assert_eq!(told("Good 밤", "Good 별"), Translation::Failed);
}

#[test]
fn words_my_memory_says_are_in_the_language_already_are_no_failure() {
    let says = |status: u16, details: &'static str| {
        let web = Replay::answering(0, move |request| {
            let said = json!({"responseData": {"translatedText": details}, "responseDetails": details, "responseStatus": "403"});
            if request.url.starts_with(GOOGLE_URL) { answer(200, "[]", &[]) } else { answer(status, &said.to_string(), &[]) }
        });
        translated(&web, &["Hello there"], "en-US", &[], &Device::default())
    };
    for status in [200, 403] {
        assert_eq!(says(status, "Please select two distinct languages"), Translation::Lines(vec![None]));
        assert_eq!(says(status, "YOU USED ALL AVAILABLE FREE TRANSLATIONS FOR TODAY"), Translation::Failed);
    }
    // Translated, but by an answer that says it's no good.
    let web =
        Replay::answering(0, |_| answer(500, &json!({"responseData": {"translatedText": "Hola"}, "responseStatus": 200}).to_string(), &[]));
    assert_eq!(translated(&web, &["Hello there"], "es", &[], &Device::default()), Translation::Failed);
}

#[test]
fn a_line_that_tells_no_chinese_is_written_as_all_of_its_song_is() {
    let chinese = Device::telling("zh", 0.99);
    // Simplified, by its line sung three times.
    let song = ["我们", "我们", "我们", "龍馬", "你快乐吗"];
    let of = |song: &[&str]| song.iter().map(|line| (*line != "龍馬").then(|| format!("<{line}>"))).collect::<Vec<_>>();
    assert_eq!(translated(&google(), &song, "zh-TW", &[], &chinese), Translation::Lines(of(&song)));
}

#[test]
fn a_page_s_line_breaks_are_spaces() {
    for row in ["Hola<br>mundo", "Hola<br\tclass=\"gap\">mundo", "Hola<BR/>mundo", "<p\nid=1>Hola</p >mundo", "Hola\r\n\tmundo"] {
        assert_eq!(text_of(row), "Hola mundo", "{row}");
    }
    assert_eq!(text_of("Ho<b\tid=1>la</b><break>"), "Hola");
}

#[test]
fn a_translation_no_song_has_is_a_failure() {
    let web = Replay::answering(0, |_| answer(200, &json!([["a".repeat(1024), "en"]]).to_string(), &[]));
    let sung = |times: usize| translated(&web, &vec!["Night sky"; times], "es-AR", &[], &Device::default());
    // Each time it's sung counts.
    assert!(matches!(sung(4096), Translation::Lines(lines) if lines.len() == 4096));
    assert_eq!(sung(4097), Translation::Failed);
}

/// Each row can be short enough and all of them fill the memory, or a file that then can't be read.
#[test]
fn more_than_a_songs_translation_isnt_kept() {
    let long = "a".repeat(64 * 1024);
    let web = Replay::answering(0, move |request| {
        let rows: Value = asked(request).iter().map(|_| json!([long, "en"])).collect();
        answer(if request.url.starts_with(GOOGLE_URL) { 200 } else { 500 }, &rows.to_string(), &[])
    });
    let song: Vec<String> = (0..1_000).map(|line| format!("Night sky {line}")).collect();
    let shelf = Arc::new(Paper::default());
    let translator = Translator::new(web.clone(), Some(shelf.clone()));
    assert_eq!(web.run(translator.translate(&song, "es")), None);
    assert!(shelf.take().is_some_and(|kept| kept.len() < 5 * 1024 * 1024));
    // Four megabytes are still one's. What was kept for one song leaves as much room for the next, and is counted for its own.
    assert_eq!(web.run(translator.translate(&song[..65], "es")).map(|lines| lines.len()), None);
    assert_eq!(web.run(translator.translate(&song[..64], "es")).map(|lines| lines.len()), Some(64));
    assert_eq!(web.run(translator.translate(&song[100..164], "es")).map(|lines| lines.len()), Some(64));
}

#[test]
fn a_translation_kept_is_used_again_and_counts_the_day_it_is() {
    let day = DAY_MS;
    let shelf = Paper::saying(r#"[["google|es|Night sky","Cielo nocturno",1,0,[]]]"#);
    let web = Replay::answering(day, |_| Err(Trouble::Network));
    let translator = Translator::new(web.clone(), Some(shelf.clone()));
    assert_eq!(web.run(translator.translate(&lines(&["Night sky"]), "es")), Some(vec![Some("Cielo nocturno".to_string())]));
    assert!(web.asked().is_empty());
    assert_eq!(shelf.take().as_deref(), Some(r#"[["google|es|Night sky","Cielo nocturno",2,1,[]]]"#));
}
