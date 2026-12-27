//! What the person chose.

use crosstune_core::destination::Missing;
use crosstune_core::kept::Shelf;
use crosstune_core::services::Service;
use serde::{Deserialize, Serialize};
use serde_json::Value;

/// What a link opened with Crosstune does.
#[derive(Clone, Copy, Debug, Default, PartialEq, Eq, Serialize, Deserialize)]
pub enum LinkOpens {
    #[default]
    InService,
    Here,
}

/// What a song the service doesn't have does.
#[derive(Clone, Copy, Debug, Default, PartialEq, Eq, Serialize, Deserialize)]
pub enum NotFound {
    #[default]
    Ask,
    Original,
    Search,
}

impl From<NotFound> for Missing {
    fn from(chosen: NotFound) -> Self {
        match chosen {
            NotFound::Ask => Self::Ask,
            NotFound::Original => Self::Original,
            NotFound::Search => Self::Search,
        }
    }
}

#[derive(Clone, Copy, Debug, Default, PartialEq, Eq, Serialize, Deserialize)]
pub enum Look {
    #[default]
    System,
    Light,
    Dark,
}

#[derive(Clone, Copy, Debug, Default, PartialEq, Eq, Serialize, Deserialize)]
pub enum Color {
    #[default]
    Violet,
    Ocean,
    Forest,
    Sunset,
    Rose,
}

#[derive(Clone, Debug, PartialEq, Serialize, Deserialize)]
#[serde(default)]
pub struct Settings {
    /// The key of the music service things open in, none until it's chosen.
    pub service: Option<String>,
    pub link_opens: LinkOpens,
    pub not_found: NotFound,
    pub look: Look,
    pub color: Color,
    /// The tag of the app's language, none for the system's.
    pub language: Option<String>,
    /// The tag of the language words are translated into, none for the app's.
    pub translate_into: Option<String>,
    pub shows_latin: bool,
    pub shows_translation: bool,
    /// How large the words are, 1 as they come.
    pub words_scale: f32,
}

impl Default for Settings {
    fn default() -> Self {
        Self {
            service: None,
            link_opens: LinkOpens::default(),
            not_found: NotFound::default(),
            look: Look::default(),
            color: Color::default(),
            language: None,
            translate_into: None,
            shows_latin: false,
            shows_translation: false,
            words_scale: 1.0,
        }
    }
}

pub const SMALLEST_WORDS: f32 = 0.6;
pub const LARGEST_WORDS: f32 = 2.0;

impl Settings {
    /// Those kept, or as they come when there are none or they can't be read. One this version doesn't know is as it comes too.
    pub fn read(shelf: &dyn Shelf) -> Self {
        let Some(Value::Object(kept)) = shelf.read().and_then(|text| serde_json::from_str(&text).ok()) else {
            return Self::default();
        };
        let mut read = serde_json::to_value(Self::default()).unwrap_or_default();
        let known: Vec<String> = read.as_object().into_iter().flat_map(|all| all.keys().cloned()).collect();
        for (name, value) in known.iter().filter_map(|name| Some((name, kept.get(name)?))) {
            let own = std::mem::replace(&mut read[name], value.clone());
            if Self::deserialize(&read).is_err() {
                read[name] = own;
            }
        }
        let mut settings = Self::deserialize(&read).unwrap_or_default();
        settings.words_scale = settings.words_scale.clamp(SMALLEST_WORDS, LARGEST_WORDS);
        settings
    }

    pub fn keep(&self, shelf: &dyn Shelf) {
        let _ = serde_json::to_string_pretty(self).map(|text| shelf.write(&text));
    }

    pub fn service(&self) -> Option<Service> {
        self.service.as_deref().and_then(Service::from_key)
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::sync::{Mutex, PoisonError};

    #[derive(Default)]
    struct Paper(Mutex<Option<String>>);

    impl Shelf for Paper {
        fn read(&self) -> Option<String> {
            self.0.lock().unwrap_or_else(PoisonError::into_inner).clone()
        }
        fn write(&self, text: &str) {
            *self.0.lock().unwrap_or_else(PoisonError::into_inner) = Some(text.to_string());
        }
    }

    #[test]
    fn choices_are_kept() {
        let paper = Paper::default();
        assert_eq!(Settings::read(&paper), Settings::default());
        let chosen = Settings {
            service: Some(Service::Tidal.key().to_string()),
            link_opens: LinkOpens::Here,
            look: Look::Dark,
            words_scale: 1.5,
            ..Settings::default()
        };
        chosen.keep(&paper);
        assert_eq!(Settings::read(&paper), chosen);
        assert_eq!(chosen.service(), Some(Service::Tidal));
        assert_eq!(Settings::default().service(), None);
    }

    #[test]
    fn one_choice_that_can_not_be_read_costs_only_itself() {
        let paper = Paper::default();
        paper.write(r#"{"look":"Sepia","color":"Rose","words_scale":99,"new_one":1,"shows_latin":true}"#);
        let wanted = Settings { color: Color::Rose, words_scale: LARGEST_WORDS, shows_latin: true, ..Settings::default() };
        assert_eq!(Settings::read(&paper), wanted);
        for text in ["", "[]", "nothing"] {
            paper.write(text);
            assert_eq!(Settings::read(&paper), Settings::default());
        }
    }

    #[test]
    fn choices_nobody_knows_cost_nothing() {
        let paper = Paper::default();
        let unknown: String = (0..50_000).map(|one| format!(r#""{one}":{one},"#)).collect();
        paper.write(&format!(r#"{{{unknown}"look":"Dark"}}"#));
        let started = std::time::Instant::now();
        assert_eq!(Settings::read(&paper), Settings { look: Look::Dark, ..Settings::default() });
        assert!(started.elapsed() < std::time::Duration::from_secs(5));
    }
}
