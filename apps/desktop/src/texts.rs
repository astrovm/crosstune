//! What the app says, in the person's language.

include!(concat!(env!("OUT_DIR"), "/texts.rs"));

/// A language the app can speak.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub struct Language(usize);

const ENGLISH: &str = "en";

impl Language {
    /// The closest there is to one of `wanted`, tags as a system says them, "es-AR" or "zh_Hant_HK", the most wanted first.
    pub fn closest<'t>(wanted: impl IntoIterator<Item = &'t str>) -> Self {
        wanted.into_iter().find_map(Self::of).or_else(|| Self::exactly(ENGLISH)).unwrap_or(Self(0))
    }

    /// Every one, by its tag.
    pub fn all() -> impl Iterator<Item = Self> {
        (0..LANGUAGES.len()).map(Self)
    }

    pub fn tag(self) -> &'static str {
        LANGUAGES[self.0].0
    }

    /// What it calls itself.
    pub fn own_name(self) -> &'static str {
        own_name(self.tag())
    }

    fn exactly(tag: &str) -> Option<Self> {
        LANGUAGES.iter().position(|(known, _)| known.eq_ignore_ascii_case(tag)).map(Self)
    }

    fn of(tag: &str) -> Option<Self> {
        // "es_AR.UTF-8@euro"
        let tag = tag.split(['.', '@']).next().unwrap_or_default().replace('_', "-");
        let mut parts = tag.split('-');
        let language = match parts.next()?.to_lowercase().as_str() {
            "in" => "id".to_string(),
            language => language.to_string(),
        };
        let rest: Vec<&str> = parts.collect();
        let region = rest.iter().find(|part| part.len() == 2).copied();
        if language == "zh" {
            let is_traditional = rest.iter().any(|part| part.eq_ignore_ascii_case("hant")) || matches!(region, Some("TW" | "HK" | "MO"));
            return Self::exactly(if is_traditional { "zh-TW" } else { "zh-CN" });
        }
        region.and_then(|region| Self::exactly(&format!("{language}-{region}"))).or_else(|| Self::exactly(&language))
    }

    /// A text in this language, or in English when it's said the same in all, as the app's name.
    pub fn say(self, text: Phrase) -> &'static str {
        let own = LANGUAGES[self.0].1[text as usize];
        if own.is_empty() { Self::exactly(ENGLISH).map_or("", |english| LANGUAGES[english.0].1[text as usize]) } else { own }
    }

    /// A text with these in their places, "%1$s" and on.
    pub fn say_with(self, text: Phrase, values: &[&str]) -> String {
        let said = self.say(text).to_string();
        (1..).zip(values).fold(said, |said, (place, value)| said.replace(&format!("%{place}$s"), value))
    }
}

/// What a language calls itself, with where it's spoken when the tag says so.
pub fn own_name(tag: &str) -> &'static str {
    match tag {
        "de" => "Deutsch",
        "en-GB" => "English (United Kingdom)",
        "en-US" => "English (United States)",
        "es" => "Español",
        "es-AR" => "Español (Argentina)",
        "es-ES" => "Español (España)",
        "es-MX" => "Español (México)",
        "fr" => "Français",
        "fr-CA" => "Français (Canada)",
        "fr-FR" => "Français (France)",
        "hi" => "हिन्दी",
        "id" => "Bahasa Indonesia",
        "it" => "Italiano",
        "ja" => "日本語",
        "ko" => "한국어",
        "nl" => "Nederlands",
        "pl" => "Polski",
        "pt" => "Português",
        "pt-BR" => "Português (Brasil)",
        "pt-PT" => "Português (Portugal)",
        "ru" => "Русский",
        "tr" => "Türkçe",
        "zh-CN" => "简体中文",
        "zh-TW" => "繁體中文",
        _ => "English",
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crosstune_core::languages::TRANSLATED_INTO;
    use std::collections::HashSet;

    fn tag(wanted: &str) -> &'static str {
        Language::closest([wanted]).tag()
    }

    #[test]
    fn a_language_is_the_closest_to_the_systems() {
        for (wanted, found) in [
            ("en-GB", "en"),
            ("es_AR.UTF-8", "es"),
            ("in-ID", "id"),
            ("pt_BR", "pt"),
            ("zh", "zh-CN"),
            ("zh-Hans-SG", "zh-CN"),
            ("zh-Hant", "zh-TW"),
            ("zh-Hant-SG", "zh-TW"),
            ("zh_MO", "zh-TW"),
            ("sv-SE", "en"),
            ("C", "en"),
        ] {
            assert_eq!(tag(wanted), found, "{wanted}");
        }
        assert_eq!(Language::closest(["sv-SE", "de-AT", "fr"]).tag(), "de");
        assert_eq!(Language::closest([]).tag(), "en");
    }

    #[test]
    fn every_language_says_everything() {
        assert_eq!(Language::all().count(), 16);
        let places = |said: &str| (1..=3).filter(|place| said.contains(&format!("%{place}$s"))).collect::<Vec<_>>();
        let english = LANGUAGES[Language::closest([]).0].1;
        for (tag, texts) in &LANGUAGES {
            for (own, english) in texts.iter().zip(english) {
                // The app's name is the same in all.
                assert!(!own.is_empty() || english == "Crosstune", "{tag}: {english}");
                assert!(own.is_empty() || places(own) == places(english), "{tag}: {own}");
                assert!(!own.contains('\\'), "{own}");
            }
        }
    }

    #[test]
    fn no_two_languages_share_a_name() {
        let own: HashSet<_> = Language::all().map(Language::own_name).collect();
        let targets: HashSet<_> = TRANSLATED_INTO.into_iter().map(own_name).collect();
        assert_eq!((own.len(), targets.len()), (Language::all().count(), TRANSLATED_INTO.len()));
        // What one with no name of its own is called: only English is called that.
        assert!(!targets.contains("English"));
        assert_eq!((Language::closest([]).own_name(), own_name("es-AR")), ("English", "Español (Argentina)"));
    }

    #[test]
    fn a_text_is_said_with_what_it_is_about() {
        let english = Language::closest([]);
        assert_eq!(english.say(Phrase::AppName), "Crosstune");
        assert_eq!(Language::closest(["es"]).say(Phrase::AppName), "Crosstune");
        assert_eq!(english.say_with(Phrase::OpenInCustom, &["Spotify"]), "Open in Spotify");
        assert_eq!(english.say(Phrase::ErrorInvalidUrl), "That's not a song, album, artist or playlist link.");
    }
}
