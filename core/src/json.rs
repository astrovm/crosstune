//! What services answer in JSON, read without trusting its shape.

use crate::text::is_blank;
use serde_json::Value;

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

/// The JSON a page's data or an answer starts with, whatever comes after it, or none when it isn't any.
pub(crate) fn read(text: &str) -> Option<Value> {
    serde_json::Deserializer::from_str(text).into_iter().next()?.ok()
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
}
