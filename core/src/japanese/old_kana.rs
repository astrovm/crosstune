//! The words in kana that the search is helped with, and those that tell old spellings from today's, from `old-kana.txt`.

use std::collections::{HashMap, HashSet};

type Words = HashMap<String, Vec<String>>;

pub(super) struct OldKana {
    /// Common words in kana with い, う or お after their first kana, each with how it's looked up.
    pub(super) today: HashMap<String, String>,
    /// Words in kana with ひ, ふ or ほ after their first kana, which are no old spelling.
    pub(super) modern: HashSet<String>,
    pub(super) longest: usize,
    pub(super) longest_today: usize,
    /// Kana adjectives with their written forms.
    pub(super) adjectives: Words,
    /// Common words with small kana.
    small: HashMap<String, String>,
    pub(super) longest_search: usize,
    small_by_start: HashMap<[char; 2], Vec<Vec<char>>>,
    adjectives_by_start: HashMap<[char; 2], Vec<Vec<char>>>,
    modern_by_start: HashMap<[char; 2], Vec<Vec<char>>>,
}

pub(super) fn length(word: &str) -> usize {
    word.chars().count()
}

/// The words by their first two letters, the longest first.
fn by_start<'w>(words: impl Iterator<Item = &'w str>) -> HashMap<[char; 2], Vec<Vec<char>>> {
    let mut all: HashMap<[char; 2], Vec<Vec<char>>> = HashMap::new();
    for word in words {
        let word: Vec<char> = word.chars().collect();
        if let [first, second, ..] = word[..] {
            all.entry([first, second]).or_default().push(word);
        }
    }
    all.values_mut().for_each(|words| words.sort_by_key(|word| std::cmp::Reverse(word.len())));
    all
}

impl OldKana {
    pub(super) fn read(file: &str) -> Self {
        let lines = || file.lines().filter(|line| !line.is_empty() && !line.starts_with('#'));
        let marked = |mark: char| lines().filter_map(move |line| line.strip_prefix(mark)?.split_once('\t'));
        let plain = || lines().filter(|line| !line.starts_with(['~', '+']));
        let today: HashMap<String, String> =
            plain().filter_map(|line| line.split_once('\t')).map(|(word, written)| (word.to_string(), written.to_string())).collect();
        let modern: HashSet<String> = plain().filter(|line| !line.contains('\t')).map(str::to_string).collect();
        let adjectives: Words =
            marked('~').map(|(word, forms)| (word.to_string(), forms.split('\t').map(str::to_string).collect())).collect();
        let small: HashMap<String, String> = marked('+').map(|(word, written)| (word.to_string(), written.to_string())).collect();
        let longest = |words: &mut dyn Iterator<Item = &String>| words.map(|word| length(word)).max().unwrap_or(0);
        Self {
            longest: longest(&mut modern.iter()),
            longest_today: longest(&mut today.keys()),
            longest_search: longest(&mut today.keys().chain(small.keys()).chain(adjectives.keys())),
            small_by_start: by_start(marked('+').map(|(word, _)| word)),
            adjectives_by_start: by_start(marked('~').map(|(word, _)| word)),
            modern_by_start: by_start(modern.iter().map(String::as_str)),
            today,
            modern,
            adjectives,
            small,
        }
    }

    /// How a word in kana is written otherwise, for the search: as it's looked up, or with its small kana.
    pub(super) fn written(&self, kana: &str) -> Option<&String> {
        self.today.get(kana).or_else(|| self.small.get(kana))
    }

    fn starting<'w>(words: &'w HashMap<[char; 2], Vec<Vec<char>>>, text: &[char]) -> &'w [Vec<char>] {
        text.first_chunk().and_then(|start| words.get(start)).map_or(&[], Vec::as_slice)
    }

    /// The words with small kana that start as `text` does, the longest first.
    pub(super) fn small_starting(&self, text: &[char]) -> &[Vec<char>] {
        Self::starting(&self.small_by_start, text)
    }

    /// The same for kana adjectives.
    pub(super) fn adjectives_starting(&self, text: &[char]) -> &[Vec<char>] {
        Self::starting(&self.adjectives_by_start, text)
    }

    /// The same for the words that are no old spelling.
    pub(super) fn modern_starting(&self, text: &[char]) -> &[Vec<char>] {
        Self::starting(&self.modern_by_start, text)
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn a_word_of_one_letter_starts_as_no_other() {
        let words = OldKana::read("# Words\n\n+ち\t血\n+ちゃ\t茶\n+ちゃわん\t茶碗\n~いい\t良い\t好い\nあう\t会う\nふふ\n");
        let text = |text: &str| text.chars().collect::<Vec<_>>();
        assert_eq!(words.small_starting(&text("ちゃわんむし")), [text("ちゃわん"), text("ちゃ")]);
        assert!(words.small_starting(&text("ち")).is_empty());
        assert_eq!(words.adjectives_starting(&text("いいよ")), [text("いい")]);
        assert_eq!(words.adjectives.get("いい").map(Vec::as_slice), Some(&["良い".to_string(), "好い".to_string()][..]));
        assert_eq!(["ち", "あう", "ふふ"].map(|kana| words.written(kana).map(String::as_str)), [Some("血"), Some("会う"), None]);
        assert_eq!((words.modern.len(), words.modern_starting(&text("ふふふ"))), (1, &[text("ふふ")][..]));
        assert_eq!((words.longest, words.longest_today, words.longest_search), (2, 2, 4));
    }
}
