//! How the system is waited on: not for long, and never on the thread of who asks.

use crate::Error;
use async_io::Timer;
use futures_channel::oneshot;
use futures_util::future::{Either, select};
use std::pin::pin;
use std::thread;
use std::time::Duration;

/// A player that takes longer to say what it plays is left out, so it doesn't hold back the others.
pub const PATIENCE: Duration = Duration::from_millis(300);
/// How long a player gets to do what a button asks.
pub const BUTTON_PATIENCE: Duration = Duration::from_secs(2);

/// What [work] comes to, unless it takes longer than [patience].
pub async fn within<T>(patience: Duration, work: impl Future<Output = T>) -> Result<T, Error> {
    match select(pin!(work), Timer::after(patience)).await {
        Either::Left((done, _)) => Ok(done),
        Either::Right(_) => Err(Error::Failed("it took too long to answer".into())),
    }
}

/// What [work] comes to, on a thread of its own, for what the system holds a thread up for.
pub async fn apart<T: Send + 'static>(
    name: &str,
    work: impl FnOnce() -> T + Send + 'static,
) -> Result<T, Error> {
    let (done, answer) = oneshot::channel();
    let started = thread::Builder::new().name(name.into()).spawn(move || {
        // Whoever asked may have gone.
        let _ = done.send(work());
    });
    started.map_err(|error| Error::Failed(error.to_string()))?;
    answer
        .await
        .map_err(|_| Error::Failed(format!("the {name} thread ended early")))
}

#[cfg(test)]
mod tests {
    use super::*;
    use async_io::block_on;
    use std::future::pending;

    #[test]
    fn waits_no_longer_than_its_patience() {
        assert_eq!(
            block_on(within(Duration::from_secs(20), async { 1 })),
            Ok(1)
        );
        let slow = block_on(within(Duration::from_millis(10), pending::<()>()));
        assert_eq!(
            slow,
            Err(Error::Failed("it took too long to answer".into()))
        );
    }

    #[test]
    fn works_on_a_thread_of_its_own() {
        let name = block_on(apart("apart", || {
            thread::current().name().map(String::from)
        }));
        assert_eq!(name, Ok(Some("apart".into())));
    }

    #[test]
    fn a_thread_that_ends_early_is_an_error() {
        let ended = block_on(apart("doomed", || panic!("as the test asks")));
        assert_eq!(
            ended,
            Err::<(), _>(Error::Failed("the doomed thread ended early".into()))
        );
    }
}
