//! The dictionary and the lists in the app itself, for one that can have files of theirs inside. `dictionaries.sh` fetches the dictionary.

use super::Japanese;
use std::borrow::Cow;
use std::sync::LazyLock;

macro_rules! files {
    ($folder:literal: $($name:literal)*) => { [$(($name, include_bytes!(concat!($folder, $name)).as_slice())),*] };
}

static DICTIONARY: [(&str, &[u8]); 8] = files!("../../dictionaries/ipadic/":
    "characterDefinitions.bin"
    "connectionCosts.bin"
    "doubleArrayTrie.bin"
    "tokenInfoDictionary.bin"
    "tokenInfoFeaturesMap.bin"
    "tokenInfoPartOfSpeechMap.bin"
    "tokenInfoTargetMap.bin"
    "unknownDictionary.bin"
);

static LISTS: [(&str, &[u8]); 4] = files!("../../../app/src/main/resources/com/astrovm/crosstune/":
    "old-kana.txt"
    "jmdict-readings.txt"
    "shifted-words.txt"
    "common-split-words.txt"
);

static JAPANESE: LazyLock<Option<Japanese>> = LazyLock::new(|| Japanese::open(file));

pub(super) fn file(name: &str) -> Option<Cow<'static, [u8]>> {
    DICTIONARY.iter().chain(&LISTS).find(|(file, _)| *file == name).map(|(_, bytes)| Cow::Borrowed(*bytes))
}

/// What reads Japanese in this app, read the first time it's asked for, which takes a moment.
pub fn shipped() -> Option<&'static Japanese> {
    JAPANESE.as_ref()
}
