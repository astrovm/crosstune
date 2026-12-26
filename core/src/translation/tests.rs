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

#[test]
fn a_translation_no_song_has_is_a_failure() {
    let web = Replay::answering(0, |_| answer(200, &json!([["a".repeat(1024), "en"]]).to_string(), &[]));
    let sung = |times: usize| translated(&web, &vec!["Night sky"; times], "es-AR", &[], &Device::default());
    // Each time it's sung counts.
    assert!(matches!(sung(4096), Translation::Lines(lines) if lines.len() == 4096));
    assert_eq!(sung(4097), Translation::Failed);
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
