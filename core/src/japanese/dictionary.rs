//! A Japanese dictionary, read from the files Kuromoji keeps one in: its words with what's known of each, what it costs to have one
//! after another, and what letters it doesn't know may be.

use std::borrow::Cow;

/// What the files are called.
pub(super) const FILES: [&str; 8] = [
    "characterDefinitions.bin",
    "connectionCosts.bin",
    "doubleArrayTrie.bin",
    "tokenInfoDictionary.bin",
    "tokenInfoFeaturesMap.bin",
    "tokenInfoPartOfSpeechMap.bin",
    "tokenInfoTargetMap.bin",
    "unknownDictionary.bin",
];

/// A file's bytes, with the numbers in them, the largest byte first. What's past its end is none.
#[derive(Default)]
struct Bytes(Cow<'static, [u8]>);

impl Bytes {
    fn at<const SIZE: usize>(&self, at: usize) -> Option<[u8; SIZE]> {
        self.0.get(at..at.checked_add(SIZE)?)?.try_into().ok()
    }

    fn short(&self, at: usize) -> Option<i16> {
        self.at(at).map(i16::from_be_bytes)
    }

    fn unit(&self, at: usize) -> Option<u16> {
        self.at(at).map(u16::from_be_bytes)
    }

    fn int(&self, at: usize) -> Option<i32> {
        self.at(at).map(i32::from_be_bytes)
    }

    /// A number that counts something, or says where it is.
    fn size(&self, at: usize) -> Option<usize> {
        usize::try_from(self.int(at)?).ok()
    }

    /// The same, to add up to more than any file holds.
    fn count(&self, at: u64) -> Option<u64> {
        u64::try_from(self.int(usize::try_from(at).ok()?)?).ok()
    }

    /// The file, when it's as long as its own counts tell. One cut short isn't, nor is another kind of file.
    fn whole(self, told: impl Fn(&Self) -> Option<u64>) -> Option<Self> {
        let length = told(&self)?;
        (u64::try_from(self.0.len()) == Ok(length)).then_some(self)
    }

    /// A text after its length.
    fn text(&self, at: usize) -> Option<String> {
        let length = usize::from(self.unit(at)?);
        let from = at + 2;
        String::from_utf8(self.0.get(from..from + length)?.to_vec()).ok()
    }
}

/// Reads a file from its start on.
struct Reader {
    bytes: Bytes,
    at: usize,
}

impl Reader {
    fn int(&mut self) -> Option<i32> {
        let int = self.bytes.int(self.at)?;
        self.at += 4;
        Some(int)
    }

    fn size(&mut self) -> Option<usize> {
        usize::try_from(self.int()?).ok()
    }

    fn text(&mut self) -> Option<String> {
        let text = self.bytes.text(self.at)?;
        self.at += 2 + usize::from(self.bytes.unit(self.at)?);
        Some(text)
    }

    fn many<T>(&mut self, mut one: impl FnMut(&mut Self) -> Option<T>) -> Option<Vec<T>> {
        (0..self.size()?).map(|_| one(self)).collect()
    }

    fn sizes(&mut self) -> Option<Vec<usize>> {
        self.many(Self::size)
    }

    /// Lists by their number, for those that have one. No file has room to tell of more than its bytes.
    fn sparse(&mut self) -> Option<Vec<Vec<usize>>> {
        let count = self.size()?;
        let mut lists = vec![Vec::new(); Some(count).filter(|&count| count <= self.bytes.0.len())?];
        while let Ok(at) = usize::try_from(self.int()?) {
            *lists.get_mut(at)? = self.sizes()?;
        }
        Some(lists)
    }

    /// Whether all of the file is read.
    fn is_done(&self) -> bool {
        self.at == self.bytes.0.len()
    }
}

/// The words, found a letter at a time. Each place in `base` says where the places of the letters that go on from it are, and `check`
/// which place those go on from. Once only one word is left, the rest of it is in the tail.
struct Trie {
    bytes: Bytes,
    size: usize,
}

impl Trie {
    const BASE: usize = 9;
    const TAIL: i32 = 100_000_000;
    const END: u16 = 1;

    /// None for one that isn't compact, which counts the places that go on from the one they go on from: neither dictionary has it.
    fn new(bytes: Bytes) -> Option<Self> {
        let size = bytes.size(1)?;
        bytes.0.starts_with(&[1]).then_some(Self { bytes, size })
    }

    fn base(&self, at: usize) -> Option<i32> {
        self.bytes.int(Self::BASE + at * 4)
    }

    fn check(&self, at: usize) -> Option<usize> {
        let place = (self.size..self.size * 2).nth(at)?;
        self.bytes.size(Self::BASE + place * 4)
    }

    fn tail(&self, at: usize) -> Option<u16> {
        self.bytes.unit(Self::BASE + self.size * 8 + at * 2)
    }

    fn after(base: i32, letter: u16) -> Option<usize> {
        usize::try_from(base).ok()?.checked_add(usize::from(letter))
    }

    /// The words `text` starts with, the shortest first, each as its length and its number here.
    fn words(&self, text: &[char]) -> Vec<(usize, usize)> {
        let mut words = Vec::new();
        let (mut at, mut base) = (0, 1);
        let mut units = units(text);
        while let Some((unit, length)) = units.next() {
            let Some(next) = Self::after(base, unit).filter(|&next| self.check(next) == Some(at)) else { break };
            let Some(goes_on) = self.base(next).filter(|&base| base != 0) else { break };
            (at, base) = (next, goes_on);
            if let Some(tail) = base.checked_sub(Self::TAIL).and_then(|tail| usize::try_from(tail).ok()) {
                let mut rest = (tail..).map_while(|at| self.tail(at).filter(|&unit| unit != Self::END));
                let all = rest.try_fold(length, |_, unit| units.next().filter(|(ours, _)| *ours == unit).map(|(_, length)| length));
                words.extend(all.map(|length| (length, at)));
                break;
            }
            if Self::after(base, Self::END).and_then(|end| self.check(end)) == Some(at) {
                words.push((length, at));
            }
        }
        words
    }
}

/// A text in the units the files write one in, two for a letter past the first 65,536, each with how many letters there are up to it.
fn units(text: &[char]) -> impl Iterator<Item = (u16, usize)> {
    (1..).zip(text).flat_map(|(length, letter)| {
        let mut units = [0; 2];
        let count = letter.encode_utf16(&mut units).len();
        units.into_iter().take(count).map(move |unit| (unit, length))
    })
}

/// What the dictionary tells of each word, in entries of one size: its costs, the numbers of its parts of speech, and those of its other
/// features.
struct Entries {
    bytes: Bytes,
    costs: usize,
    kinds: usize,
    features: usize,
}

impl Entries {
    const HEADER: usize = 24;

    fn new(bytes: Bytes) -> Option<Self> {
        let (costs, kinds, features) = (bytes.size(12)?, bytes.size(16)?, bytes.size(20)?);
        Some(Self { bytes, costs, kinds, features })
    }

    fn at(&self, word: usize) -> usize {
        Self::HEADER + word * (self.costs * 2 + self.kinds + self.features * 4)
    }

    fn cost(&self, word: usize, which: usize) -> i32 {
        self.bytes.short(self.at(word) + which * 2).map_or(0, i32::from)
    }
}

/// Texts by their number.
struct Texts(Bytes);

impl Texts {
    fn get(&self, number: usize) -> Option<String> {
        self.0.text(4 + self.0.size(8 + number * 4)?)
    }
}

/// What a word costs, and what it's known as on each side.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub(super) struct Cost {
    pub(super) left: i32,
    pub(super) right: i32,
    pub(super) word: i32,
}

/// Which word one is: one the dictionary has, or one made up of letters it doesn't know.
#[derive(Clone, Copy, Debug, PartialEq, Eq, Hash)]
pub(super) enum Entry {
    Known(usize),
    Unknown(usize),
}

/// What a letter the dictionary doesn't know may be.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
struct Category {
    /// Whether it may be a word of its own even where the dictionary has one.
    is_always: bool,
    /// Whether the letters of this kind in a row are one word.
    is_grouped: bool,
}

pub struct Dictionary {
    trie: Trie,
    connections: Bytes,
    sides: usize,
    entries: Entries,
    features: Texts,
    kinds: Texts,
    targets: Bytes,
    /// By category: what it is, and the words of letters in it.
    categories: Vec<Category>,
    made_up: Vec<Vec<usize>>,
    /// Each letter's categories.
    letters: Vec<Vec<usize>>,
    default: Vec<usize>,
    unknown_costs: Vec<Vec<i32>>,
    unknown_features: Vec<Vec<String>>,
}

impl Dictionary {
    /// The dictionary in the files `read` gives by their name in [`FILES`]. None if one is missing or is no such file.
    pub fn open(mut read: impl FnMut(&str) -> Option<Cow<'static, [u8]>>) -> Option<Self> {
        let mut bytes = |name: &str| read(name).map(Bytes);
        let mut letters = Reader { bytes: bytes("characterDefinitions.bin")?, at: 0 };
        let categories = letters.sparse()?;
        let by_letter = letters.sparse()?;
        let names = letters.many(Reader::text)?;
        let mut unknown = Reader { bytes: bytes("unknownDictionary.bin")?, at: 0 };
        let unknown_costs = unknown.many(|read| read.many(Reader::int))?;
        let made_up = unknown.many(Reader::sizes)?;
        let unknown_features = unknown.many(|read| read.many(Reader::text))?;
        let connections = bytes("connectionCosts.bin")?.whole(|file| Some(8 + file.count(0)?.pow(2) * 2))?;
        let trie = bytes("doubleArrayTrie.bin")?.whole(|file| Some(9 + file.count(1)? * 8 + file.count(5)? * 2))?;
        let targets = bytes("tokenInfoTargetMap.bin")?.whole(|file| {
            let runs = file.count(0)?;
            Some((2 + runs + file.count(4 + runs * 4)?) * 4)
        })?;
        let mut counted = |name: &str| bytes(name)?.whole(|file| Some(4 + file.count(0)?));
        let is = |category: &Vec<usize>, which: usize| category.get(which) == Some(&1);
        let dictionary = Self {
            trie: Trie::new(trie)?,
            sides: connections.size(0)?,
            connections,
            entries: Entries::new(counted("tokenInfoDictionary.bin")?)?,
            features: Texts(counted("tokenInfoFeaturesMap.bin")?),
            kinds: Texts(counted("tokenInfoPartOfSpeechMap.bin")?),
            targets,
            categories: categories.iter().map(|one| Category { is_always: is(one, 0), is_grouped: is(one, 1) }).collect(),
            letters: by_letter,
            default: names.iter().position(|name| name == "DEFAULT").into_iter().collect(),
            unknown_costs,
            made_up,
            unknown_features,
        };
        (letters.is_done() && unknown.is_done()).then_some(dictionary)
    }

    /// What it costs to have a word that's `left` on its left side after one that's `right` on its right side.
    pub(super) fn connection(&self, right: i32, left: i32) -> i32 {
        let at = |side: i32| usize::try_from(side).ok();
        let cost = at(right).zip(at(left)).and_then(|(right, left)| self.connections.short(8 + (left + right * self.sides) * 2));
        cost.map_or(0, i32::from)
    }

    pub(super) fn cost(&self, entry: Entry) -> Cost {
        match entry {
            Entry::Known(word) => {
                Cost { left: self.entries.cost(word, 0), right: self.entries.cost(word, 1), word: self.entries.cost(word, 2) }
            }
            Entry::Unknown(word) => {
                let cost = |which: usize| self.unknown_costs.get(word).and_then(|costs| costs.get(which)).copied().unwrap_or(0);
                Cost { left: cost(0), right: cost(1), word: cost(2) }
            }
        }
    }

    /// What's told of a word by the number of it, "*" where nothing is.
    pub(super) fn feature(&self, entry: Entry, which: usize) -> String {
        let told = match entry {
            Entry::Known(word) => {
                let entries = &self.entries;
                let kinds = entries.at(word) + entries.costs * 2;
                match which.checked_sub(entries.kinds) {
                    None => entries.bytes.0.get(kinds + which).and_then(|&kind| self.kinds.get(usize::from(kind))),
                    Some(which) => entries.bytes.size(kinds + entries.kinds + which * 4).and_then(|feature| self.features.get(feature)),
                }
            }
            Entry::Unknown(word) => self.unknown_features.get(word).and_then(|features| features.get(which)).cloned(),
        };
        told.unwrap_or_else(|| "*".to_string())
    }

    /// The words the dictionary has at the start of `text`, the shortest first, each with its length.
    pub(super) fn known(&self, text: &[char]) -> Vec<(usize, Entry)> {
        let words = self.trie.words(text).into_iter();
        words.flat_map(|(length, entry)| self.targets(entry).into_iter().map(move |word| (length, Entry::Known(word)))).collect()
    }

    /// Whether `text` is a word the dictionary has.
    pub(super) fn has(&self, text: &[char]) -> bool {
        self.trie.words(text).iter().any(|&(length, _)| length == text.len())
    }

    /// The words an entry of the trie stands for: a place in a list of runs, each its length and then its words.
    fn targets(&self, entry: usize) -> Vec<usize> {
        let word = |at: usize| self.targets.size(4 + at * 4);
        let words = || {
            let run = self.targets.size(0)? + 1 + word(entry)?;
            Some((1..=word(run)?).map_while(|at| word(run + at)).collect())
        };
        words().unwrap_or_default()
    }

    fn categories(&self, letter: char) -> &[usize] {
        self.letters.get(letter as usize).filter(|categories| !categories.is_empty()).unwrap_or(&self.default)
    }

    /// The words made up for letters the dictionary may not know at the start of `text`, each with its length. Those of a kind in a row
    /// are one, and some are only made up where it `has` no word.
    pub(super) fn made_up(&self, text: &[char], has: bool) -> Vec<(usize, Entry)> {
        let mut words = Vec::new();
        for (which, &category) in text.first().map_or(&[][..], |&first| self.categories(first)).iter().enumerate() {
            let Some(kind) = self.categories.get(category).filter(|kind| kind.is_always || !has) else { continue };
            let goes_on = |letter: &&char| self.categories(**letter).get(which) == Some(&category);
            let length = if kind.is_grouped { text.iter().take_while(goes_on).count() } else { 1 };
            words.extend(self.unknown(category).map(|entry| (length, entry)));
        }
        words
    }

    fn unknown(&self, category: usize) -> impl Iterator<Item = Entry> {
        self.made_up.get(category).into_iter().flatten().map(|&word| Entry::Unknown(word))
    }

    /// The words made up for letters like `letter`.
    pub(super) fn like(&self, letter: char) -> Vec<Entry> {
        self.categories(letter).first().map(|&category| self.unknown(category).collect()).unwrap_or_default()
    }
}
