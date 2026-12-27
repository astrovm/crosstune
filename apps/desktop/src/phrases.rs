//! The app's texts, read from the Android app's and written as code. The build uses it, and the tests.

use std::collections::BTreeMap;
use std::error::Error;
use std::fmt::Write as _;

/// The code of the texts called `names`, in each of `languages`: every one of them is there in English.
pub fn code(names: &[&str], languages: &BTreeMap<String, BTreeMap<String, String>>) -> Result<String, Box<dyn Error>> {
    let english = languages.get("en").ok_or("no English texts")?;
    let mut code = String::from(
        "/// Something the app says, by its text in the Android app.\n#[derive(Clone, Copy, Debug, PartialEq, Eq)]\npub enum Phrase {\n",
    );
    for name in names {
        let said = english.get(*name).ok_or_else(|| format!("{name} isn't a text of the Android app"))?;
        writeln!(code, "    /// {}\n    {},", said.replace('\n', " "), camel(name))?;
    }
    writeln!(code, "}}\n\n/// Each language's tag, and its texts in the order of [`Phrase`]; one that's blank is said as in English.")?;
    writeln!(code, "pub static LANGUAGES: [(&str, [&str; {}]); {}] = [", names.len(), languages.len())?;
    for (tag, texts) in languages {
        let said: Vec<&str> = names.iter().map(|name| texts.get(*name).map_or("", String::as_str)).collect();
        writeln!(code, "    ({tag:?}, {said:?}),")?;
    }
    code.push_str("];\n");
    Ok(code)
}

/// The language of a folder of Android's, "values-pt-rBR" as "pt-BR", or none for one of another kind, as "values-night".
pub fn tag(folder: &str) -> Option<String> {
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

/// The texts of one of Android's files of them, each by its name.
pub fn texts(file: &str) -> Result<BTreeMap<String, String>, Box<dyn Error>> {
    let read = roxmltree::Document::parse(file)?;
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

#[cfg(test)]
mod tests {
    use super::*;

    type Texts = Result<BTreeMap<String, String>, Box<dyn Error>>;

    fn languages(all: &[(&str, &str)]) -> Result<BTreeMap<String, BTreeMap<String, String>>, Box<dyn Error>> {
        all.iter().map(|(tag, file)| Ok((tag.to_string(), texts(file)?))).collect()
    }

    fn said(texts: Texts, name: &str) -> Option<String> {
        texts.ok()?.remove(name)
    }

    #[test]
    fn a_text_is_written_in_every_language_that_has_it() -> Result<(), Box<dyn Error>> {
        let english = r#"<resources><string name="app_name">Crosstune</string><string name="two_lines">One\nTwo</string></resources>"#;
        let spanish = r#"<resources><string name="two_lines">Una\nDos</string><string name="unused">Nada</string></resources>"#;
        let code = code(&["two_lines", "app_name"], &languages(&[("en", english), ("es", spanish)])?)?;
        assert!(code.contains("pub enum Phrase {\n    /// One Two\n    TwoLines,\n    /// Crosstune\n    AppName,\n}\n"), "{code}");
        let texts = "[(&str, [&str; 2]); 2] = [\n    (\"en\", [\"One\\nTwo\", \"Crosstune\"]),\n    (\"es\", [\"Una\\nDos\", \"\"]),\n];\n";
        assert!(code.ends_with(texts), "{code}");
        Ok(())
    }

    #[test]
    fn a_text_that_is_nowhere_stops_the_build() -> Result<(), Box<dyn Error>> {
        let file = r#"<resources><string name="app_name">Crosstune</string></resources>"#;
        let error = |names: &[&str], languages| code(names, &languages).err().map(|error| error.to_string());
        assert_eq!(error(&["app_name"], languages(&[("en", file)])?), None);
        assert_eq!(error(&["app_nam"], languages(&[("en", file)])?).as_deref(), Some("app_nam isn't a text of the Android app"));
        assert_eq!(error(&["app_name"], languages(&[("es", file)])?).as_deref(), Some("no English texts"));
        Ok(())
    }

    #[test]
    fn a_folder_is_a_languages_by_its_name() {
        for (folder, language) in [
            ("values", Some("en")),
            ("values-es", Some("es")),
            ("values-in", Some("id")),
            ("values-pt-rBR", Some("pt-BR")),
            ("values-night", None),
            ("values-pt-BR", None),
            ("values-v31", None),
            ("drawable", None),
        ] {
            assert_eq!(tag(folder).as_deref(), language, "{folder}");
        }
    }

    #[test]
    fn a_text_is_read_without_androids_escapes() {
        for (written, read) in [
            (r"It\'s", "It's"),
            (r"\u00bfQu\u00e9?", "¿Qué?"),
            (r"\ud83d\n", "\n"),
            (r#" "Two  words" "#, "Two  words"),
            (r"A <b>bold</b> word\\", r"A bold word\"),
            (r"Ends in \", "Ends in "),
        ] {
            let file = format!(r#"<resources><string name="it">{written}</string><string>No name</string></resources>"#);
            assert_eq!(said(texts(&file), "it").as_deref(), Some(read), "{written}");
        }
        assert!(texts("<resources>").is_err());
    }
}
