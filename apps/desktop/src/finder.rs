//! What this computer brings to finding songs.

use crosstune_core::finder::{Device, Finder};
use crosstune_core::japanese::shipped;
use crosstune_core::languages::{Linguist, Told};
use crosstune_core::matcher::Waits;
use crosstune_core::shelf::FileShelf;
use crosstune_core::web_access::{Outside, Waiting};
use crosstune_device::detect_language;
use std::path::Path;
use std::sync::Arc;

struct ThisLinguist;

impl Linguist for ThisLinguist {
    fn language_of<'a>(&'a self, text: &'a str) -> Waiting<'a, Option<Told>> {
        let told = detect_language(text);
        let most = told.languages.first().filter(|_| told.is_reliable);
        let told = most.map(|most| Told { tag: most.language.to_string(), confidence: f32::from(most.percentage) / 100. });
        Box::pin(std::future::ready(told))
    }
}

/// What it finds is kept in `folder`. `country` is the person's, two letters, or blank when unknown.
pub fn finder(outside: Arc<dyn Outside>, folder: &Path, country: &str) -> Finder {
    let (country, version) = (country.to_string(), env!("CARGO_PKG_VERSION").to_string());
    let (linguist, waits) = (Arc::new(ThisLinguist), Waits::default());
    let device = Device { outside, linguist, dictionary: shipped, country, version, waits };
    Finder::new(device, |name| Arc::new(FileShelf::new(folder, name)))
}

/// The country in the most wanted of `locales` that says one, as "es-AR" or "zh_Hant_HK", or blank.
pub fn country(locales: impl IntoIterator<Item = String>) -> String {
    let of = |locale: String| {
        let tag = locale.split(['.', '@']).next()?.to_string();
        let is_country = |part: &&str| part.len() == 2 && part.chars().all(|letter| letter.is_ascii_alphabetic());
        tag.split(['-', '_']).skip(1).find(is_country).map(str::to_uppercase)
    };
    locales.into_iter().find_map(of).unwrap_or_default()
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::pretend::wait;

    #[test]
    fn a_country_is_the_first_a_locale_says() {
        for (locales, wanted) in [
            (vec!["es-AR"], "AR"),
            (vec!["en", "zh_Hant_HK.UTF-8"], "HK"),
            (vec!["de_de@euro"], "DE"),
            (vec!["es-419", "C"], ""),
            (vec![], ""),
        ] {
            assert_eq!(country(locales.iter().map(ToString::to_string)), wanted, "{locales:?}");
        }
    }

    #[test]
    fn the_language_of_words_is_told_when_its_sure() {
        let told = |text| wait(ThisLinguist.language_of(text)).map(|told| told.tag);
        let spanish = "Quiero cantar esta canción contigo hasta que salga el sol, y mañana volver a empezar";
        assert_eq!(told(spanish).as_deref(), Some("es"));
        let sure = wait(ThisLinguist.language_of(spanish)).map(|told| told.confidence).unwrap_or_default();
        assert!(sure > 0.9 && sure <= 1., "{sure}");
        assert_eq!(told("la la la"), None);
        assert_eq!(told(""), None);
    }
}
