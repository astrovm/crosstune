//! The letters a page writes by number or by name: "&#237;" and "&iacute;" for "í".

use crate::pattern::{Pattern, pattern};
use crate::text::digit_value;
use std::collections::HashMap;
use std::sync::LazyLock;

static ENTITY: LazyLock<Pattern> = LazyLock::new(|| pattern(r"&(#\d+|#x[0-9a-fA-F]+|[a-zA-Z]+);"));

/// The same with all that browsers take for one: "&frac12;", "&#X27;", and "&eacute" with nothing to end it.
static OF_PAGES: LazyLock<Pattern> = LazyLock::new(|| pattern(r"&(#\d+|#[xX][0-9a-fA-F]+|[a-zA-Z0-9]+);?"));

/// The letters of Windows at 0x80 to 0x9f, where pages write "&#146;" for the "’" it has there.
const WINDOWS: &str = "€\u{fffd}‚ƒ„…†‡ˆ‰Š‹Œ\u{fffd}Ž\u{fffd}\u{fffd}‘’“”•–—˜™š›œ\u{fffd}žŸ";

/// The names Android's own reader of pages knows: a line for each letter, its number and then all it goes by. "&shy;", a hyphen
/// that's hidden, is no letter of its word.
static NAMED: LazyLock<HashMap<&str, Option<char>>> = LazyLock::new(|| {
    let mut named = HashMap::new();
    for line in include_str!("../data/entities.txt").lines() {
        let mut names = line.split(' ');
        let letter = names.next().and_then(by_hex);
        named.extend(names.map(|name| (name, letter)));
    }
    named
});

fn by_hex(number: &str) -> Option<char> {
    char::from_u32(u32::from_str_radix(number, 16).ok()?)
}

/// What `number` says, written in tens or, after an "x", in sixteens.
fn code(number: &str) -> Option<u32> {
    match number.strip_prefix(['x', 'X']) {
        Some(hex) => u32::from_str_radix(hex, 16).ok(),
        None => number.chars().try_fold(0_u32, |read, digit| read.checked_mul(10)?.checked_add(digit_value(digit)?)),
    }
}

/// The letter a page means by a number, or none where that's one nobody sees.
fn of_page(code: u32) -> Option<Option<char>> {
    match code {
        0 => None,
        1..=8 | 11..=12 | 14..=31 => Some(None),
        0x80..=0x9f => Some(WINDOWS.chars().nth(code as usize - 0x80)),
        _ => char::from_u32(code).map(Some),
    }
}

fn read_by(entity: &Pattern, by_number: impl Fn(u32) -> Option<Option<char>>, text: &str) -> String {
    let mut read = String::with_capacity(text.len());
    let mut from = 0;
    for (whole, name) in entity.all_with_group(text) {
        let letter = match name.strip_prefix('#') {
            Some(number) => code(number).and_then(&by_number),
            None => NAMED.get(name).copied(),
        };
        read.push_str(&text[from..whole.start]);
        from = if letter.is_some() { whole.end } else { whole.start };
        read.extend(letter.flatten());
    }
    read + &text[from..]
}

/// `text` with the letters it writes so. What names none stays as written, and so does what's left open, as "&copy" in an address
/// is.
pub(crate) fn read(text: &str) -> String {
    read_by(&ENTITY, |code| char::from_u32(code).map(Some), text)
}

/// `text` with the letters it writes so, as a browser shows a page.
pub(crate) fn read_as_page(text: &str) -> String {
    read_by(&OF_PAGES, of_page, text)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn letters_are_read_by_number_and_by_name() {
        assert_eq!(read("r&iacute;ver &amp;amp; &lt;b&gt;&nbsp;&bdquo;we&szlig;&ldquo;"), "ríver &amp; <b>\u{a0}„weß“");
        assert_eq!(read("&#237;&#x1F3B5;&#xed;&#２３７;"), "í🎵íí");
        assert_eq!(read("so&shy;ft&Tab;x&NewLine;y&ensp;z"), "soft\tx\ny\u{2002}z");
        // Too far for a letter, or for a number, and none at all.
        for kept in ["&#1114112;", "&#99999999999;", "&#x110000;", "&#xFFFFFFFFF;", "&#xD800;", "&none;", "&Iacute", "&#X41;", "&;", "& ;"]
        {
            assert_eq!(read(kept), kept);
        }
        assert_eq!(read("a &none; &eacute; b"), "a &none; é b");
    }

    #[test]
    fn a_page_is_read_as_browsers_show_it() {
        assert_eq!(read_as_page("r&iacute;ver &amp;amp; &#237;&#x1F3B5;&#２３７; so&shy;ft"), "ríver &amp; í🎵í soft");
        assert_eq!(read_as_page("caf&eacute sin &amp y&#39s &#X41; &frac12;&there4;"), "café sin & y's A ½∴");
        assert_eq!(read_as_page("&#127;&#128;&#146;&#150;&#159;&#160;"), "\u{7f}€’–Ÿ\u{a0}");
        assert_eq!(read_as_page("a&#1;b&#8;c&#11;d&#12;e&#14;f&#31;g&#9;&#10;&#13;&#32;"), "abcdefg\t\n\r ");
        for kept in ["&#1114112;", "&#99999999999;", "&#xFFFFFFFFF;", "&#xD800;", "&#0;", "&none;", "&ampb", "&#;", "&;", "& ;", "AT&T"] {
            assert_eq!(read_as_page(kept), kept);
        }
    }
}
