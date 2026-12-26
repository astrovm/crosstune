//! The letters a page writes by number or by name: "&#237;" and "&iacute;" for "í".

use crate::pattern::{Pattern, pattern};
use crate::text::digit_value;
use std::collections::HashMap;
use std::sync::LazyLock;

static ENTITY: LazyLock<Pattern> = LazyLock::new(|| pattern(r"&(#\d+|#x[0-9a-fA-F]+|[a-zA-Z]+);"));

/// The names Android's own reader of pages knows, those written in letters alone: a line for each letter, its number and then all
/// it goes by. "&shy;", a hyphen that's hidden, is no letter of its word.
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

fn by_number(number: &str) -> Option<char> {
    char::from_u32(number.chars().try_fold(0_u32, |read, digit| read.checked_mul(10)?.checked_add(digit_value(digit)?))?)
}

/// `text` with the letters it writes so. What names none stays as written.
pub(crate) fn read(text: &str) -> String {
    let mut read = String::with_capacity(text.len());
    let mut from = 0;
    for (whole, name) in ENTITY.all_with_group(text) {
        let letter = match name.strip_prefix('#') {
            Some(number) => number.strip_prefix('x').map_or_else(|| by_number(number), by_hex).map(Some),
            None => NAMED.get(name).copied(),
        };
        read.push_str(&text[from..whole.start]);
        from = if letter.is_some() { whole.end } else { whole.start };
        read.extend(letter.flatten());
    }
    read + &text[from..]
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
}
