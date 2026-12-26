//! A newer Crosstune on GitHub, looked for at most once a day.

use crosstune_core::kept::Shelf;
use crosstune_core::web_access::{Answer, Outside, Request};
use serde::{Deserialize, Serialize};
use serde_json::Value;

/// Each desktop release's tag. Asked of this list, as the latest release there is the phone's.
const TAGS: &str = "https://api.github.com/repos/astrovm/crosstune/git/matching-refs/tags/desktop-";
const DAY_MS: u64 = 24 * 60 * 60 * 1000;

#[derive(Serialize, Deserialize)]
struct Looked {
    at_ms: u64,
    newest: Option<String>,
}

/// The version that's out, when it's newer than this one, `installed`.
pub async fn newer(outside: &dyn Outside, shelf: &dyn Shelf, installed: &str) -> Option<String> {
    let now = outside.now_ms();
    let kept: Option<Looked> = shelf.read().and_then(|text| serde_json::from_str(&text).ok());
    let newest = match kept {
        Some(looked) if now.checked_sub(looked.at_ms).is_some_and(|gone| gone < DAY_MS) => looked.newest,
        kept => {
            let before = kept.and_then(|looked| looked.newest);
            // Kept before it's asked, so one closed meanwhile doesn't ask again the same day, nor one that got no answer. Where it
            // can't be kept, every start would ask, so none does.
            if is_kept(shelf, now, &before) {
                let answer = outside.send(Request::get(TAGS).with("Accept", "application/vnd.github+json")).await;
                let newest = answer.ok().and_then(|answer| newest_in(&answer)).unwrap_or(before);
                is_kept(shelf, now, &newest);
                newest
            } else {
                before
            }
        }
    };
    newest.filter(|newest| numbers(newest) > numbers(installed))
}

/// Keeps when it was asked, and the newest there was then, and says whether it could.
fn is_kept(shelf: &dyn Shelf, at_ms: u64, newest: &Option<String>) -> bool {
    serde_json::to_string(&Looked { at_ms, newest: newest.clone() }).is_ok_and(|text| {
        shelf.write(&text);
        shelf.read() == Some(text)
    })
}

/// The page to get it from.
pub fn page(version: &str) -> String {
    format!("https://github.com/astrovm/crosstune/releases/tag/desktop-{version}")
}

/// The newest there is, or none when there's none yet. Nothing at all when the answer doesn't say.
fn newest_in(answer: &Answer) -> Option<Option<String>> {
    let tags = serde_json::from_str::<Value>(&answer.body).ok().filter(|_| answer.is_success())?;
    let versions = tags.as_array()?.iter().filter_map(|tag| tag["ref"].as_str()?.strip_prefix("refs/tags/desktop-"));
    Some(versions.filter(|version| numbers(version).is_some()).max_by_key(|version| numbers(version)).map(str::to_string))
}

/// "1.2.3" as its numbers, to tell which comes after. Anything else, as a test version, is none.
fn numbers(version: &str) -> Option<[u32; 3]> {
    let numbers: Vec<u32> = version.split('.').map(|part| part.parse().ok()).collect::<Option<_>>()?;
    numbers.try_into().ok()
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::pretend::Paper;
    use crosstune_core::web_access::{Trouble, Waiting};
    use futures_util::FutureExt;
    use std::sync::Mutex;

    /// GitHub, with its clock, and how often it was asked.
    struct GitHub {
        says: Result<Answer, Trouble>,
        now: u64,
        asked: Mutex<u32>,
    }

    impl Outside for GitHub {
        fn send(&self, request: Request) -> Waiting<'_, Result<Answer, Trouble>> {
            assert_eq!(request.url, TAGS);
            *self.asked.lock().unwrap_or_else(std::sync::PoisonError::into_inner) += 1;
            Box::pin(std::future::ready(self.says.clone()))
        }

        fn sleep(&self, _: u64) -> Waiting<'_, ()> {
            Box::pin(std::future::pending())
        }

        fn now_ms(&self) -> u64 {
            self.now
        }

        fn nonce(&self) -> String {
            String::new()
        }
    }

    /// GitHub, before it answers.
    struct Silent(GitHub);

    impl Outside for Silent {
        fn send(&self, _: Request) -> Waiting<'_, Result<Answer, Trouble>> {
            Box::pin(std::future::pending())
        }

        fn sleep(&self, ms: u64) -> Waiting<'_, ()> {
            self.0.sleep(ms)
        }

        fn now_ms(&self) -> u64 {
            self.0.now_ms()
        }

        fn nonce(&self) -> String {
            self.0.nonce()
        }
    }

    fn github(status: u16, body: &str) -> GitHub {
        let says = Ok(Answer { status, url: TAGS.to_string(), headers: Vec::new(), body: body.to_string() });
        GitHub { says, now: 1_800_000_000_000, asked: Mutex::default() }
    }

    fn looked(github: &GitHub, paper: &Paper, installed: &str) -> (Option<String>, u32) {
        let found = smol::block_on(newer(github, paper, installed));
        (found, *github.asked.lock().unwrap_or_else(std::sync::PoisonError::into_inner))
    }

    const OUT: &str = r#"[{"ref":"refs/tags/desktop-0.9.0"},{"ref":"refs/tags/desktop-0.10.1"},{"ref":"refs/tags/desktop-0.11.0-rc.1"},{"ref":"refs/tags/desktop-1.2"},{}]"#;

    #[test]
    fn a_newer_one_is_told_once_a_day() {
        let (mut github, paper) = (github(200, OUT), Paper::default());
        assert_eq!(looked(&github, &paper, "0.9.9"), (Some("0.10.1".to_string()), 1));
        assert_eq!(looked(&github, &paper, "0.10.1"), (None, 1));
        github.now += 86_399_999;
        assert_eq!(looked(&github, &paper, "0.11.0"), (None, 1));
        github.now += 1;
        assert_eq!(looked(&github, &paper, "0.11.0"), (None, 2));
        // A clock set back doesn't stop it.
        github.now -= 2 * 86_400_000;
        assert_eq!(looked(&github, &paper, "0.9.9").1, 3);
        assert_eq!(page("0.10.1"), "https://github.com/astrovm/crosstune/releases/tag/desktop-0.10.1");
    }

    #[test]
    fn one_closed_before_the_answer_asks_no_more_that_day() {
        let (github, paper) = (github(200, OUT), Paper::default());
        let silent = Silent(github);
        assert!(newer(&silent, &paper, "0.1.0").now_or_never().is_none());
        assert_eq!(looked(&silent.0, &paper, "0.1.0"), (None, 0));
        // And where nothing can be kept, none is asked at all.
        struct Full;
        impl Shelf for Full {
            fn read(&self) -> Option<String> {
                None
            }
            fn write(&self, _: &str) {}
        }
        assert_eq!(newer(&silent.0, &Full, "0.1.0").now_or_never(), Some(None));
        assert_eq!(looked(&silent.0, &Paper::default(), "0.1.0"), (Some("0.10.1".to_string()), 1));
    }

    #[test]
    fn nothing_is_told_with_nothing_out_or_no_answer() {
        for (status, body) in [(200, "[]"), (404, OUT), (200, "nothing"), (200, "{}")] {
            let paper = Paper::default();
            assert_eq!(looked(&github(status, body), &paper, "0.1.0"), (None, 1), "{body}");
            // Asked again only the next day.
            assert_eq!(looked(&github(200, OUT), &paper, "0.1.0"), (None, 0), "{body}");
        }
        let unreached = |now: u64| GitHub { says: Err(Trouble::Network), now, ..github(200, "") };
        let (offline, paper) = (unreached(1_800_000_000_000), Paper::default());
        assert_eq!(looked(&offline, &paper, "0.1.0"), (None, 1));
        assert_eq!(looked(&offline, &paper, "0.1.0"), (None, 1));
        let next_day = GitHub { now: offline.now + 86_400_000, ..github(200, OUT) };
        assert_eq!(looked(&next_day, &paper, "0.1.0"), (Some("0.10.1".to_string()), 1));
        // What was out the day before still is.
        for (days, silent) in [(2, github(403, "busy")), (3, unreached(0))] {
            let silent = GitHub { now: offline.now + days * 86_400_000, ..silent };
            assert_eq!(looked(&silent, &paper, "0.1.0"), (Some("0.10.1".to_string()), 1), "{days}");
            assert_eq!(looked(&silent, &paper, "0.1.0"), (Some("0.10.1".to_string()), 1), "{days}");
        }
    }
}
