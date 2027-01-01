//! What players said last, for a look one doesn't answer in time. mpris.rs has its own, which knows a player's clock too.

use crate::session::HUNG;
use crate::{Error, Session};
use std::collections::HashMap;
use std::time::Duration;

/// A player's last answer.
struct Last {
    session: Session,
    /// When it was, by any clock that never goes back.
    at: Duration,
    /// How many looks in a row it hasn't answered since.
    missed: u32,
}

/// What each player said last, by its id.
#[derive(Default)]
pub struct Missed {
    players: HashMap<String, Last>,
}

impl Missed {
    /// The [answers] of a look at [now], each by its player's id. One that only failed is taken to go on as it was, so its lyrics
    /// don't blink, until it's missed too many in a row. A player that isn't asked any more is forgotten.
    pub fn fill(
        &mut self,
        answers: Vec<(String, Result<Option<Session>, Error>)>,
        now: Duration,
    ) -> Vec<Result<Option<Session>, Error>> {
        let mut before = std::mem::take(&mut self.players);
        let mut filled = Vec::new();
        for (id, answer) in answers {
            let last = match &answer {
                Ok(Some(session)) => Some(Last {
                    session: session.clone(),
                    at: now,
                    missed: 0,
                }),
                Err(Error::Failed(_)) => before
                    .remove(&id)
                    .map(|last| Last {
                        missed: last.missed + 1,
                        ..last
                    })
                    .filter(|last| last.missed < HUNG),
                _ => None,
            };
            filled.push(match &last {
                Some(last) => Ok(Some(last.session.gone_on(now.saturating_sub(last.at)))),
                None => answer,
            });
            if let Some(last) = last {
                self.players.insert(id, last);
            }
        }
        filled
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn song(title: &str, playing: bool) -> Session {
        Session {
            title: title.into(),
            position_ms: Some(10_000),
            playing,
            ..Session::default()
        }
    }

    fn at(session: Session, position_ms: u64) -> Result<Option<Session>, Error> {
        Ok(Some(Session {
            position_ms: Some(position_ms),
            ..session
        }))
    }

    fn slow() -> Result<Option<Session>, Error> {
        Err(Error::Failed("it took too long".into()))
    }

    #[test]
    fn a_player_that_misses_a_look_goes_on() {
        let mut missed = Missed::default();
        let mut look = |seconds: u64, one, other| {
            let answers = vec![("one".to_string(), one), ("other".to_string(), other)];
            missed.fill(answers, Duration::from_secs(seconds))
        };
        let (playing, paused) = (song("Song", true), song("Paused", false));
        // One that never answered plays nothing known.
        assert_eq!(look(0, slow(), Ok(None)), [slow(), Ok(None)]);
        let said = [at(playing.clone(), 10_000), at(paused.clone(), 10_000)];
        assert_eq!(look(1, said[0].clone(), said[1].clone()), said);
        for (seconds, position_ms) in [(2, 11_000), (3, 12_000)] {
            assert_eq!(
                look(seconds, slow(), slow()),
                [at(playing.clone(), position_ms), at(paused.clone(), 10_000)]
            );
        }
        // It's hung, and once it answers it counts from there.
        assert_eq!(look(4, slow(), said[1].clone())[0], slow());
        assert_eq!(look(5, slow(), slow()), [slow(), said[1].clone()]);
        look(6, said[0].clone(), Ok(None));
        assert_eq!(
            look(7, slow(), slow()),
            [at(playing.clone(), 11_000), slow()]
        );
        // Closed, or not allowed any more, it isn't playing.
        assert_eq!(look(8, Ok(None), Ok(None)), [Ok(None), Ok(None)]);
        assert_eq!(look(9, slow(), said[1].clone())[0], slow());
        let denied = Err(Error::MusicDenied);
        assert_eq!(look(10, slow(), denied.clone())[1], denied);
        assert_eq!(look(11, slow(), slow()), [slow(), slow()]);
    }

    #[test]
    fn a_player_no_longer_asked_is_forgotten() {
        let mut missed = Missed::default();
        let playing = Ok(Some(song("Song", true)));
        missed.fill(vec![("one".into(), playing.clone())], Duration::ZERO);
        missed.fill(vec![("other".into(), playing)], Duration::ZERO);
        let answers = missed.fill(vec![("one".into(), slow())], Duration::ZERO);
        assert_eq!(answers, [slow()]);
    }
}
