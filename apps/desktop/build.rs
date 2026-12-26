//! Makes the app's texts from the Android app's, in every language it has, so each is written and translated once. `texts.txt`
//! lists those this app uses.

use std::collections::BTreeMap;
use std::error::Error;
use std::fmt::Write as _;
use std::path::{Path, PathBuf};
use std::{env, fs};

const RESOURCES: &str = "../../app/src/main/res";
/// What the licences of all in the app are written to before it's packed, by cargo-about. Without it, the app has no link to them.
const LICENSES: &str = "licenses.html";

fn main() -> Result<(), Box<dyn Error>> {
    write_texts()?;
    println!("cargo::rerun-if-changed={LICENSES}");
    let licenses = if Path::new(LICENSES).exists() { fs::read_to_string(LICENSES)? } else { String::new() };
    fs::write(PathBuf::from(env::var("OUT_DIR")?).join(LICENSES), licenses)?;
    if env::var("CARGO_CFG_WINDOWS").is_ok() {
        embed_resource::compile("package/windows/crosstune.rc", embed_resource::NONE).manifest_required()?;
    }
    Ok(())
}

fn write_texts() -> Result<(), Box<dyn Error>> {
    println!("cargo::rerun-if-changed=texts.txt");
    println!("cargo::rerun-if-changed={RESOURCES}");
    let list = fs::read_to_string("texts.txt")?;
    let names: Vec<&str> = list.lines().filter(|name| !name.is_empty()).collect();
    let mut languages = BTreeMap::new();
    for folder in fs::read_dir(RESOURCES)? {
        let folder = folder?.path();
        let file = folder.join("strings.xml");
        let Some(tag) = folder.file_name().and_then(|name| name.to_str()).and_then(tag) else { continue };
        if file.exists() {
            languages.insert(tag, texts(&file)?);
        }
    }
    let english = languages.get("en").ok_or("no English texts")?;
    let mut code = String::from(
        "/// Something the app says, by its text in the Android app.\n#[derive(Clone, Copy, Debug, PartialEq, Eq)]\npub enum Phrase {\n",
    );
    for name in &names {
        let said = english.get(*name).ok_or_else(|| format!("{name} isn't a text of the Android app"))?;
        writeln!(code, "    /// {}\n    {},", said.replace('\n', " "), camel(name))?;
    }
    writeln!(code, "}}\n\n/// Each language's tag, and its texts in the order of [`Phrase`]; one that's blank is said as in English.")?;
    writeln!(code, "pub static LANGUAGES: [(&str, [&str; {}]); {}] = [", names.len(), languages.len())?;
    for (tag, texts) in &languages {
        let said: Vec<&str> = names.iter().map(|name| texts.get(*name).map_or("", String::as_str)).collect();
        writeln!(code, "    ({tag:?}, {said:?}),")?;
    }
    code.push_str("];\n");
    fs::write(PathBuf::from(env::var("OUT_DIR")?).join("texts.rs"), code)?;
    Ok(())
}

/// The language of a folder of Android's, "values-pt-rBR" as "pt-BR", or none for one of another kind, as "values-night".
fn tag(folder: &str) -> Option<String> {
    let Some(tag) = folder.strip_prefix("values-") else { return (folder == "values").then(|| "en".to_string()) };
    let mut parts = tag.split('-');
    let language = parts.next().filter(|language| language.len() == 2)?;
    // Android's old code for Indonesian.
    let language = if language == "in" { "id" } else { language };
    match parts.next() {
        None => Some(language.to_string()),
        Some(region) => region.strip_prefix('r').map(|region| format!("{language}-{region}")),
    }
}

fn texts(file: &Path) -> Result<BTreeMap<String, String>, Box<dyn Error>> {
    let source = fs::read_to_string(file)?;
    let read = roxmltree::Document::parse(&source)?;
    let texts = read.descendants().filter(|node| node.has_tag_name("string")).filter_map(|node| {
        let said: String = node.descendants().filter(|part| part.is_text()).filter_map(|part| part.text()).collect();
        Some((node.attribute("name")?.to_string(), plain(&said)))
    });
    Ok(texts.collect())
}

/// A text as it's read, without Android's escapes.
fn plain(said: &str) -> String {
    let mut text = String::new();
    let mut letters = said.trim().chars();
    while let Some(letter) = letters.next() {
        match letter {
            '\\' => match letters.next() {
                Some('n') => text.push('\n'),
                Some('u') => {
                    let code: String = letters.by_ref().take(4).collect();
                    text.extend(u32::from_str_radix(&code, 16).ok().and_then(char::from_u32));
                }
                other => text.extend(other),
            },
            '"' => {}
            _ => text.push(letter),
        }
    }
    text
}

fn camel(name: &str) -> String {
    let word = |word: &str| word.chars().take(1).flat_map(char::to_uppercase).chain(word.chars().skip(1)).collect::<String>();
    name.split('_').map(word).collect()
}
