//! What the app asks of the computer it runs on.

use crosstune_core::shazam::{SAMPLES, STEP};
use crosstune_core::web_access::Waiting;
use crosstune_device::{Action, Error, Microphone, Players, SAMPLE_RATE, Session};
use std::time::Duration;

/// Told all the microphone has heard, each time there's enough more of it to ask again.
pub type SoFar = Box<dyn FnMut(Vec<i16>) + Send>;

pub trait Computer: Send + Sync {
    fn sessions(&self) -> Waiting<'_, Result<Vec<Session>, Error>>;
    /// Presses a button of the player of `session`. One that's at another song by now isn't moved, as a place in one is no other's.
    fn control<'a>(&'a self, session: &'a Session, action: Action) -> Waiting<'a, Result<(), Error>>;
    /// As much of the microphone as a song is named by. Dropped, it lets go of the microphone.
    fn listen(&self, so_far: SoFar) -> Waiting<'_, Result<Vec<i16>, Error>>;
}

#[derive(Default)]
pub struct ThisComputer {
    players: Players,
    microphone: Microphone,
}

impl Computer for ThisComputer {
    fn sessions(&self) -> Waiting<'_, Result<Vec<Session>, Error>> {
        Box::pin(self.players.sessions())
    }

    fn control<'a>(&'a self, session: &'a Session, action: Action) -> Waiting<'a, Result<(), Error>> {
        Box::pin(self.players.control(session, action))
    }

    fn listen(&self, so_far: SoFar) -> Waiting<'_, Result<Vec<i16>, Error>> {
        Box::pin(self.microphone.listen_along(lasting(SAMPLES), lasting(STEP), so_far))
    }
}

fn lasting(samples: usize) -> Duration {
    Duration::from_millis(samples as u64 * 1000 / u64::from(SAMPLE_RATE))
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn a_song_is_named_by_twelve_seconds_asked_about_every_three() {
        assert_eq!((lasting(SAMPLES), lasting(STEP)), (Duration::from_secs(12), Duration::from_secs(3)));
    }
}
