//! What services answer in JSON, read without trusting its shape.

use crate::pattern::{Pattern, pattern};
use crate::text::is_blank;
use serde::de::IgnoredAny;
use serde_json::{Deserializer, Value};
use std::sync::LazyLock;

/// More values than any answer has. Read, each takes up to tens of times the room it's written in.
const MOST_VALUES: usize = 500_000;

/// A letter written as its two halves, or half of one, its only group. A service that cuts a name at so many letters can cut an
/// emoji in the middle.
static HALVES: LazyLock<Pattern> = LazyLock::new(|| pattern(r"\\[^u]|\\u[dD][89abAB]..\\u[dD][c-fC-F]..|(\\u[dD][89a-fA-F]..)"));

pub(crate) trait Json {
    /// The text at `key`, or anything else there as it's written, and nothing for none.
    fn text(&self, key: &str) -> String;

    /// The text at `key`, when it's text with something in it.
    fn filled(&self, key: &str) -> Option<&str>;

    /// Whether `key` is said to be so, as text too.
    fn is(&self, key: &str) -> bool;

    /// A whole number, or text that says one.
    fn whole(&self, key: &str) -> Option<i64>;

    /// Any number, or text that says one.
    fn number(&self, key: &str) -> Option<f64>;

    /// A number above zero, or text that says one.
    fn positive(&self, key: &str) -> Option<u64>;

    /// A length above zero given in seconds, in milliseconds. One too long to count is as good as none.
    fn seconds(&self, key: &str) -> Option<u64>;

    /// The objects in the list at `key`.
    fn objects(&self, key: &str) -> impl Iterator<Item = &Value>;

    /// A YouTube text at `key`, as it comes in pieces, "runs", put back together.
    fn runs(&self, key: &str) -> String;

    /// The first thing anywhere in this that `pick` picks.
    fn search<'v, T>(&'v self, pick: &mut dyn FnMut(&'v Value) -> Option<T>) -> Option<T>;
}

impl Json for Value {
    fn text(&self, key: &str) -> String {
        match &self[key] {
            Value::String(text) => text.clone(),
            Value::Null => String::new(),
            said => said.to_string(),
        }
    }

    fn filled(&self, key: &str) -> Option<&str> {
        self[key].as_str().filter(|text| !text.chars().all(is_blank))
    }

    fn is(&self, key: &str) -> bool {
        let said = &self[key];
        said.as_bool().unwrap_or_else(|| said.as_str().is_some_and(|said| said.eq_ignore_ascii_case("true")))
    }

    fn whole(&self, key: &str) -> Option<i64> {
        let said = &self[key];
        said.as_i64().or_else(|| said.as_str()?.trim().parse().ok()).or_else(|| self.number(key).map(|number| number as i64))
    }

    fn number(&self, key: &str) -> Option<f64> {
        let said = &self[key];
        said.as_f64().or_else(|| said.as_str()?.trim().parse().ok())
    }

    fn positive(&self, key: &str) -> Option<u64> {
        self.whole(key).and_then(|number| u64::try_from(number).ok()).filter(|number| *number > 0)
    }

    fn seconds(&self, key: &str) -> Option<u64> {
        self.positive(key)?.checked_mul(1000)
    }

    fn objects(&self, key: &str) -> impl Iterator<Item = &Value> {
        self[key].as_array().into_iter().flatten().filter(|value| value.is_object())
    }

    fn runs(&self, key: &str) -> String {
        self[key].objects("runs").map(|run| run.text("text")).collect()
    }

    fn search<'v, T>(&'v self, pick: &mut dyn FnMut(&'v Value) -> Option<T>) -> Option<T> {
        match self {
            Value::Object(object) => pick(self).or_else(|| object.values().find_map(|value| value.search(pick))),
            Value::Array(list) => list.iter().find_map(|value| value.search(pick)),
            _ => None,
        }
    }
}

/// How many values some JSON says at most, by what starts and parts them.
fn values_in(json: &str) -> usize {
    let (mut is_text, mut is_escaped) = (false, false);
    let is_one = |letter: &u8| {
        if is_text {
            is_text = is_escaped || *letter != b'"';
            is_escaped = !is_escaped && *letter == b'\\';
            return false;
        }
        is_text = *letter == b'"';
        matches!(letter, b'[' | b'{' | b',')
    };
    json.as_bytes().iter().copied().filter(is_one).count()
}

/// The JSON a page's data or an answer starts with, whatever comes after it, or none when it isn't any or says more than one could.
/// Half a letter in it is left out, so the rest of the answer isn't lost.
pub(crate) fn read(text: &str) -> Option<Value> {
    let mut all = Deserializer::from_str(text).into_iter::<IgnoredAny>();
    all.next()?.ok()?;
    let text = &text[..all.byte_offset()];
    if values_in(text) > MOST_VALUES {
        return None;
    }
    let read = |text: &str| Deserializer::from_str(text).into_iter().next()?.ok();
    read(text).or_else(|| {
        let mut whole = String::with_capacity(text.len());
        let mut from = 0;
        for (half, _) in HALVES.all_with_group(text) {
            whole.push_str(&text[from..half.start]);
            from = half.end;
        }
        whole.push_str(&text[from..]);
        read(&whole)
    })
}

#[cfg(test)]
mod tests {
    use super::*;
    use serde_json::json;

    #[test]
    fn answers_are_read_as_they_come() {
        let said = json!({"a": "x", "n": 3, "f": true, "none": null, "blank": " ", "said": "12", "half": "12.5", "neg": -1, "part": 3.5, "list": [1, {"id": 2}], "o": {}});
        assert_eq!(["a", "n", "f", "none", "gone", "o"].map(|key| said.text(key)), ["x", "3", "true", "", "", "{}"]);
        assert_eq!(["a", "blank", "n", "none"].map(|key| said.filled(key)), [Some("x"), None, None, None]);
        let flags = json!({"yes": true, "said": "True", "no": false, "denied": "false", "one": 1, "spaced": " true"});
        assert_eq!(
            ["yes", "said", "no", "denied", "one", "spaced", "gone"].map(|key| flags.is(key)),
            [true, true, false, false, false, false, false]
        );
        assert_eq!(["n", "said", "neg", "a", "gone"].map(|key| said.positive(key)), [Some(3), Some(12), None, None, None]);
        let long = json!({"n": 3, "odd": i64::MAX});
        assert_eq!(["n", "odd", "gone"].map(|key| long.seconds(key)), [Some(3000), None, None]);
        assert_eq!(["part", "n", "said", "a", "gone"].map(|key| said.number(key)), [Some(3.5), Some(3.), Some(12.), None, None]);
        assert_eq!(["part", "half", "said", "a"].map(|key| said.whole(key)), [Some(3), Some(12), Some(12), None]);
        assert_eq!((said.objects("list").count(), said.objects("a").count()), (1, 0));
        assert_eq!(json!({"t": {"runs": [{"text": "a"}, {"text": " b"}]}}).runs("t"), "a b");
        assert_eq!(said.search(&mut |value| value["id"].as_i64()), Some(2));
        assert!(said.search(&mut |value| value["nothing"].as_i64()).is_none() && read("{").is_none() && read("").is_none());
        assert_eq!(read("[1] x"), Some(json!([1])));
    }

    #[test]
    fn an_answer_says_no_more_than_so_much() {
        // What's in a text is no value, whatever it's written with.
        assert_eq!(values_in(r#"{"a": [1, 2], "[,{": "\\", "b": "\",["}"#), 5);
        let list = |values: usize| format!("[{}0]", "0,".repeat(values - 1));
        assert_eq!(read(&list(MOST_VALUES)).and_then(|list| list.as_array().map(Vec::len)), Some(500_000));
        assert_eq!(read(&list(MOST_VALUES + 1)), None);
        // What comes after it isn't it.
        assert_eq!(read(&format!("[1] {}", list(MOST_VALUES + 1))), Some(json!([1])));
    }

    #[test]
    fn half_a_letter_loses_only_itself() {
        for (written, said) in [
            (r#"[{"title":"a \ud83d"},{"title":"b"}]"#, json!([{"title": "a "}, {"title": "b"}])),
            (r#"["\uDE00a\uD83D\ud83d\ude00","\uDBFF\u0041"]"#, json!(["a😀", "A"])),
            // A backslash written before them doesn't make them a letter.
            (r#"["\\ud83d\n\ud83d","\\\ud83d"]"#, json!(["\\ud83d\n", "\\"])),
            (r#"["\ud7ff\ue000\udfff"]"#, json!(["\u{d7ff}\u{e000}"])),
        ] {
            assert_eq!(read(written), Some(said), "{written}");
        }
        assert_eq!(read(r#"["\ud83d"#), None);
    }

    #[test]
    fn as_many_halves_as_an_answer_holds_are_left_out_at_once() {
        let answer = format!(r#"["{}{}"]"#, r"\ud83d".repeat(500_000), "a".repeat(5_000_000));
        assert_eq!(read(&answer).and_then(|said| said[0].as_str().map(str::len)), Some(5_000_000));
    }
}
