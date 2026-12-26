//! Text as GBK, China's older encoding, writes it, which tells words a site read as GBK by mistake.

use std::collections::HashMap;
use std::sync::LazyLock;

/// The bytes a second letter can be, from the first.
fn trails(first: u8, last: u8) -> impl Iterator<Item = u8> + Clone {
    (first..=last).filter(|&trail| trail != 0x7f)
}

/// The places GBK leaves for anyone's own letters, which Unicode has in a row from U+E000. Bytes read as GBK by mistake fall
/// there too.
fn own_places() -> impl Iterator<Item = [u8; 2]> {
    let places = |leads: std::ops::RangeInclusive<u8>, first: u8, last: u8| {
        leads.flat_map(move |lead| trails(first, last).map(move |trail| [lead, trail]))
    };
    places(0xaa..=0xaf, 0xa1, 0xfe).chain(places(0xf8..=0xfe, 0xa1, 0xfe)).chain(places(0xa1..=0xa7, 0x40, 0xa0))
}

/// GBK's signs and GB 2312's kanji are listed, a line for each first byte, "?" for a place with none. Every other kanji of
/// Unicode's first block comes after, in Unicode's order.
static BYTES: LazyLock<HashMap<char, [u8; 2]>> = LazyLock::new(|| {
    let mut lines = include_str!("../data/gb2312.txt").lines();
    let mut bytes = HashMap::new();
    let mut listed = |leads: std::ops::RangeInclusive<u8>, first: u8| {
        for (lead, line) in leads.zip(&mut lines) {
            bytes.extend(
                line.chars().zip(trails(first, 0xfe)).filter(|(letter, _)| *letter != '?').map(|(letter, trail)| (letter, [lead, trail])),
            );
        }
    };
    listed(0xa1..=0xa9, 0x40);
    listed(0xb0..=0xf7, 0xa1);
    let places = (0x81..=0xa0).flat_map(|lead| trails(0x40, 0xfe).map(move |trail| [lead, trail]));
    let places = places.chain((0xaa..=0xfe).flat_map(|lead| trails(0x40, 0xa0).map(move |trail| [lead, trail])));
    let others: Vec<char> = ('\u{4e00}'..='\u{9fa5}').filter(|letter| !bytes.contains_key(letter)).collect();
    bytes.extend(others.into_iter().zip(places));
    bytes.extend(('\u{e000}'..).zip(own_places()));
    bytes
});

/// `text` in GBK, a letter it doesn't have as "?".
pub(crate) fn bytes(text: &str) -> Vec<u8> {
    let mut written = Vec::with_capacity(text.len());
    for letter in text.chars() {
        match BYTES.get(&letter) {
            _ if letter.is_ascii() => written.push(letter as u8),
            Some(pair) => written.extend(pair),
            None => written.push(b'?'),
        }
    }
    written
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn kanji_and_signs_are_written_as_gbk_has_them() {
        assert_eq!(bytes("a，啊齄"), [b'a', 0xa3, 0xac, 0xb0, 0xa1, 0xf7, 0xfe]);
        // The first and last not in GB 2312, either side of 0x7F, and the last of all.
        assert_eq!(bytes("丂亊亐狛狜龥"), [0x81, 0x40, 0x81, 0x7e, 0x81, 0x80, 0xa0, 0xfe, 0xaa, 0x40, 0xfd, 0x9b]);
        assert_eq!(bytes("한\u{7f}"), [b'?', 0x7f]);
        // The first and last of each stretch left for anyone's own letters, and what comes after them.
        assert_eq!(bytes("\u{e000}\u{e233}\u{e234}\u{e4c5}"), [0xaa, 0xa1, 0xaf, 0xfe, 0xf8, 0xa1, 0xfe, 0xfe]);
        assert_eq!(bytes("\u{e4c6}\u{e505}\u{e765}\u{e766}"), [0xa1, 0x40, 0xa1, 0x80, 0xa7, 0xa0, b'?']);
    }
}
