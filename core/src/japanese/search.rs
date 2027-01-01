//! Cuts a text into words: of all the ways to, the one that costs the least, by what each word costs and what each costs after the one
//! before it.

use super::dictionary::{Cost, Dictionary, Entry};
use std::ops::Range;

/// A word of a text, as the dictionary has it.
#[derive(Clone, Debug, PartialEq, Eq)]
pub(super) struct Token {
    /// Where it is in the text, in letters.
    pub(super) place: Range<usize>,
    pub(super) entry: Entry,
    /// As the word offered has it.
    pub(super) stray: usize,
}

/// A word that may be at a place in a text.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub(super) struct Offer {
    pub(super) length: usize,
    pub(super) entry: Entry,
    /// How many of its last letters, all small っ, aren't the dictionary's.
    pub(super) stray: usize,
}

struct Node {
    place: Range<usize>,
    /// None for the text's own start and end.
    offer: Option<usize>,
    cost: Cost,
    /// What it costs to get here from the start, and through which node.
    path: i64,
    before: usize,
}

/// The cheapest way through a text of `length` letters, by the words `offers` gives for each place a word can start at, or none when there's
/// no way through.
pub(super) fn cheapest(dictionary: &Dictionary, length: usize, mut offers: impl FnMut(usize) -> Vec<Offer>) -> Option<Vec<Token>> {
    let edge = |place: Range<usize>| Node { place, offer: None, cost: Cost { left: 0, right: 0, word: 0 }, path: 0, before: 0 };
    let mut nodes = vec![edge(0..0)];
    let mut offered = Vec::new();
    // The nodes that end at each place.
    let mut ends: Vec<Vec<usize>> = vec![Vec::new(); length + 1];
    ends[0].push(0);
    for at in 0..=length {
        if ends[at].is_empty() {
            continue;
        }
        let starts = if at == length { vec![edge(at..at)] } else { Vec::new() };
        let words = if at == length { Vec::new() } else { offers(at) };
        let words = words.into_iter().map(|word| {
            offered.push(word);
            Node { place: at..at + word.length, offer: Some(offered.len() - 1), ..edge(0..0) }
        });
        for mut node in starts.into_iter().chain(words.collect::<Vec<_>>()) {
            node.cost = node.offer.map_or(node.cost, |offer| dictionary.cost(offered[offer].entry));
            // Of ways as cheap, the first found.
            let ways = ends[at].iter().map(|&before| {
                let left = &nodes[before];
                (left.path + i64::from(dictionary.connection(left.cost.right, node.cost.left) + node.cost.word), before)
            });
            (node.path, node.before) = ways.min_by_key(|(path, _)| *path).unwrap_or_default();
            if node.offer.is_some() {
                ends[node.place.end].push(nodes.len());
            }
            nodes.push(node);
        }
    }
    let mut at = nodes.len() - 1;
    if nodes[at].place != (length..length) {
        return None;
    }
    let mut words = Vec::new();
    while at != 0 {
        at = nodes[at].before;
        if let Some(offer) = nodes[at].offer {
            let Offer { entry, stray, .. } = offered[offer];
            words.push(Token { place: nodes[at].place.clone(), entry, stray });
        }
    }
    words.reverse();
    Some(words)
}

/// A text's words, as Kuromoji cuts it. Each 。 and 、 ends a text of its own.
pub(super) fn words(dictionary: &Dictionary, text: &[char]) -> Vec<Token> {
    let mut from = 0;
    text.split_inclusive(|letter| matches!(letter, '。' | '、'))
        .flat_map(|part| {
            let start = from;
            from += part.len();
            let mut made_up_to = 0;
            let found = cheapest(dictionary, part.len(), |at| {
                let rest = &part[at..];
                let mut words = dictionary.known(rest);
                // None is made up inside another.
                if made_up_to <= at {
                    let made_up = dictionary.made_up(rest, !words.is_empty());
                    made_up_to = made_up.last().map_or(made_up_to, |(length, _)| at + length);
                    words.extend(made_up);
                }
                words.into_iter().map(|(length, entry)| Offer { length, entry, stray: 0 }).collect()
            });
            let moved = move |token: Token| Token { place: token.place.start + start..token.place.end + start, ..token };
            found.unwrap_or_default().into_iter().map(moved)
        })
        .collect()
}
