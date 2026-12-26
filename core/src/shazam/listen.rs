//! Names the song a microphone hears, asking Shazam about every 3 seconds with all there is so far.

use super::signature::{SAMPLE_RATE, SAMPLES, signature};
use super::{Heard, Shazam, Silence};
use std::future::poll_fn;
use std::task::Poll;

/// How much more sound is worth asking again with.
pub const STEP: usize = SAMPLE_RATE * 3;

/// What listening came to.
#[derive(Clone, Debug, PartialEq)]
pub enum Outcome {
    Named(Box<Heard>),
    /// Shazam knows none like it.
    Nothing,
    /// Shazam couldn't be reached. The fingerprint can be sent later with [`Shazam::name`], as the song may be over by then.
    Offline(String),
    Unavailable,
}

/// One listen, from the microphone's opening to a song's name.
#[derive(Default)]
pub struct Listen {
    tried: usize,
    unsent: Option<String>,
}

impl Listen {
    /// What there is to say with all the `sound` so far, or none when more of it may tell. `is_over` when no more will come.
    pub async fn hear(&mut self, shazam: &Shazam, sound: &[i16], is_over: bool) -> Option<Outcome> {
        let sound = &sound[..sound.len().min(SAMPLES)];
        let is_over = is_over || sound.len() == SAMPLES;
        // Asked again once there's another step's worth, or whatever's left at the end.
        if sound.len() == self.tried || !is_over && sound.len() < self.tried + STEP {
            return is_over.then(|| self.unsent.take().map_or(Outcome::Nothing, Outcome::Offline));
        }
        self.tried = sound.len();
        let was_offline = self.unsent.take().is_some();
        let Some(signature) = signature(sound) else { return is_over.then_some(Outcome::Nothing) };
        // It takes a while to make, and whoever told this to stop meanwhile drops it here, so it's never sent.
        let_go().await;
        match shazam.name(&signature).await {
            Ok(Some(heard)) => Some(Outcome::Named(Box::new(heard))),
            Ok(None) => is_over.then_some(Outcome::Nothing),
            // Saying it's busy is believed at once.
            Err(Silence::Unavailable) => Some(Outcome::Unavailable),
            // The network can fail for a moment, so it's asked once more.
            Err(Silence::Offline) if was_offline || is_over => Some(Outcome::Offline(signature)),
            Err(Silence::Offline) => {
                self.unsent = Some(signature);
                None
            }
        }
    }
}

/// Lets go of the thread once, so what waits for this can drop it before it goes on.
async fn let_go() {
    let mut has_let_go = false;
    poll_fn(|context| {
        if has_let_go {
            return Poll::Ready(());
        }
        has_let_go = true;
        context.waker().wake_by_ref();
        Poll::Pending
    })
    .await;
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::replay::{Replay, answer};
    use crate::web_access::Trouble;
    use futures_util::FutureExt;
    use std::sync::Arc;
    use std::sync::atomic::{AtomicUsize, Ordering};

    const DEMO: &str = r#"{"track":{"title":"Demo"}}"#;

    /// What a listen comes to at each length of sound, the last of them its end, and how often Shazam was asked, which answers
    /// each time as `said`: "demo", "none", "busy" or else not at all.
    fn listen(lengths: &[usize], is_over: bool, said: &'static [&str]) -> (Vec<Option<Outcome>>, usize) {
        let at = AtomicUsize::new(0);
        let web = Replay::answering(0, move |_| match said.get(at.fetch_add(1, Ordering::Relaxed)) {
            Some(&"demo") => answer(200, DEMO, &[]),
            Some(&"none") => answer(200, "{}", &[]),
            Some(&"busy") => answer(429, "", &[]),
            _ => Err(Trouble::Network),
        });
        let shazam = Shazam::new(web.clone() as Arc<_>);
        let mut listen = Listen::default();
        let sound: Vec<i16> = (0..SAMPLES * 2).map(|at| (at % 50) as i16).collect();
        let outcomes = lengths.iter().enumerate().map(|(at, length)| {
            let is_over = is_over && at + 1 == lengths.len();
            web.run(listen.hear(&shazam, &sound[..*length], is_over))
        });
        (outcomes.collect(), web.asked().len())
    }

    fn is_named(outcome: &Option<Outcome>) -> bool {
        matches!(outcome, Some(Outcome::Named(heard)) if heard.song.title == "Demo")
    }

    #[test]
    fn it_asks_every_step_until_the_first_match() {
        let (outcomes, asked) = listen(&[1, STEP - 1, STEP, STEP + 9, STEP * 2], false, &["none", "demo"]);
        assert!(outcomes[..4].iter().all(Option::is_none) && is_named(&outcomes[4]));
        assert_eq!(asked, 2);
    }

    #[test]
    fn it_first_asks_with_three_seconds() {
        assert_eq!(listen(&[47_999], false, &["demo"]).1, 0);
        assert!(is_named(&listen(&[48_000], false, &["demo"]).0[0]));
    }

    #[test]
    fn with_no_match_it_is_nothing_at_the_end() {
        let steps = [STEP, STEP * 2, STEP * 3, SAMPLES];
        assert_eq!(listen(&steps, false, &["none"; 4]), (vec![None, None, None, Some(Outcome::Nothing)], 4));
        // Whatever's left when the microphone stops is tried too, once.
        assert_eq!(listen(&[STEP, STEP + 9], true, &["none"; 4]), (vec![None, Some(Outcome::Nothing)], 2));
        assert_eq!(listen(&[STEP, STEP], true, &["none"; 4]), (vec![None, Some(Outcome::Nothing)], 1));
        assert_eq!(listen(&[0], true, &[]), (vec![Some(Outcome::Nothing)], 0));
        assert!(is_named(&listen(&[SAMPLES * 2], false, &["demo"]).0[0]));
    }

    #[test]
    fn a_network_that_fails_for_a_moment_is_asked_again() {
        let (outcomes, asked) = listen(&[STEP, STEP * 2], false, &["gone", "demo"]);
        assert!(outcomes[0].is_none() && is_named(&outcomes[1]) && asked == 2);
        let is_offline = |outcome: &Option<Outcome>| matches!(outcome, Some(Outcome::Offline(uri)) if uri.starts_with("data:audio/"));
        let (outcomes, asked) = listen(&[STEP, STEP * 2], false, &[]);
        assert!(outcomes[0].is_none() && is_offline(&outcomes[1]) && asked == 2);
        assert!(is_offline(&listen(&[STEP, STEP], true, &[]).0[1]) && is_offline(&listen(&[9], true, &[]).0[0]));
        // An answer in between starts it over.
        assert_eq!(listen(&[STEP, STEP * 2, STEP * 3], false, &["gone", "none", "gone"]).0, [None, None, None]);
        assert_eq!(listen(&[STEP], false, &["busy"]), (vec![Some(Outcome::Unavailable)], 1));
    }

    #[test]
    fn a_fingerprint_is_not_sent_when_its_listen_is_dropped_meanwhile() {
        let web = Replay::answering(0, |_| answer(200, DEMO, &[]));
        let shazam = Shazam::new(web.clone());
        let sound: Vec<i16> = (0..STEP).map(|at| (at % 50) as i16).collect();
        for (is_over, is_dropped) in [(false, true), (true, true), (false, false), (true, false)] {
            let mut listen = Listen::default();
            let mut hearing = Box::pin(listen.hear(&shazam, &sound, is_over));
            assert_eq!(hearing.as_mut().now_or_never(), None);
            if is_dropped {
                drop(hearing);
            } else {
                assert!(is_named(&web.run(hearing)));
            }
            assert_eq!(web.asked().len(), usize::from(!is_dropped));
        }
    }

    #[test]
    fn silence_is_not_asked_about() {
        let web = Replay::answering(0, |_| Err(Trouble::Network));
        let shazam = Shazam::new(web.clone());
        let mut listen = Listen::default();
        assert_eq!(web.run(listen.hear(&shazam, &[0; STEP], false)), None);
        assert_eq!(web.run(listen.hear(&shazam, &[0; SAMPLES], false)), Some(Outcome::Nothing));
        assert!(web.asked().is_empty());
    }
}
