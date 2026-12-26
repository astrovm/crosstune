//! Asks the players on the session bus. What they say is read in mpris.rs.

use crate::mpris::{self, Answer, Jump, Memory, Properties};
use crate::wait::{BUTTON_PATIENCE, PATIENCE, within};
use crate::{Action, Error, Session};
use futures_util::future::{join, join_all};
use std::sync::{Mutex, PoisonError};
use std::time::{Duration, Instant};
use zbus::Connection;
use zbus::export::serde::Serialize;
use zbus::proxy::{Builder, CacheProperties, MethodFlags};
use zbus::zvariant::{DynamicDeserialize, DynamicType};

const PLAYER: (&str, &str) = ("/org/mpris/MediaPlayer2", "org.mpris.MediaPlayer2.Player");
const PROPERTIES: (&str, &str) = ("/org/mpris/MediaPlayer2", "org.freedesktop.DBus.Properties");
const BUS: &str = "org.freedesktop.DBus";
const BUS_ITSELF: (&str, &str) = ("/org/freedesktop/DBus", "org.freedesktop.DBus");

/// The players on this computer.
pub struct Players {
    /// The bus to look on, the session's own when None.
    address: Option<String>,
    bus: Mutex<Option<Connection>>,
    memory: Mutex<Memory>,
    started: Instant,
}

impl Default for Players {
    fn default() -> Self {
        Players {
            address: None,
            bus: Mutex::default(),
            memory: Mutex::default(),
            started: Instant::now(),
        }
    }
}

impl Players {
    /// What every player says it plays, none when there's none. Made to be asked once a second: it takes a few
    /// milliseconds, and never more than a third of a second for a player that hangs.
    pub async fn sessions(&self) -> Result<Vec<Session>, Error> {
        let bus = self.bus().await?;
        let names: Result<Vec<String>, Error> =
            call(&bus, BUS, BUS_ITSELF, "ListNames", &(), PATIENCE).await;
        if names.is_err() {
            // The bus went away, as it does when the session ends. The next look connects again.
            *lock(&self.bus) = None;
        }
        let asked = lock(&self.memory).worth_asking(names?);
        let answers = join_all(asked.into_iter().map(|name| async {
            let answer = ask(&bus, &name).await;
            (name, answer)
        }))
        .await;
        Ok(lock(&self.memory).sessions(answers, self.started.elapsed()))
    }

    /// Presses a button of the player [id].
    pub async fn control(&self, id: &str, action: Action) -> Result<(), Error> {
        if !mpris::is_player(id) {
            return Err(Error::Failed(format!("{id} isn't a player")));
        }
        let bus = self.bus().await?;
        match action {
            Action::Toggle => call(&bus, id, PLAYER, "PlayPause", &(), BUTTON_PATIENCE).await,
            Action::Next => call(&bus, id, PLAYER, "Next", &(), BUTTON_PATIENCE).await,
            Action::Previous => call(&bus, id, PLAYER, "Previous", &(), BUTTON_PATIENCE).await,
            Action::Seek(position_ms) => {
                let player: Properties =
                    call(&bus, id, PROPERTIES, "GetAll", &PLAYER.1, BUTTON_PATIENCE).await?;
                match mpris::jump(&player, position_ms) {
                    Some(Jump::To(track, to)) => {
                        call(
                            &bus,
                            id,
                            PLAYER,
                            "SetPosition",
                            &(track, to),
                            BUTTON_PATIENCE,
                        )
                        .await
                    }
                    Some(Jump::By(offset)) => {
                        call(&bus, id, PLAYER, "Seek", &offset, BUTTON_PATIENCE).await
                    }
                    None => Err(Error::Failed(format!("{id} doesn't say where it is"))),
                }
            }
        }
    }

    /// The bus, connected to on the first look and kept.
    async fn bus(&self) -> Result<Connection, Error> {
        let kept = lock(&self.bus).clone();
        if let Some(bus) = kept {
            return Ok(bus);
        }
        let builder = match &self.address {
            Some(address) => zbus::connection::Builder::address(address.as_str()),
            None => zbus::connection::Builder::session(),
        };
        let bus = within(PATIENCE, builder.map_err(failed)?.build())
            .await?
            .map_err(failed)?;
        *lock(&self.bus) = Some(bus.clone());
        Ok(bus)
    }
}

/// What the player [name] says, None when it takes too long or fails.
async fn ask(bus: &Connection, name: &str) -> Option<Answer> {
    let about = call(
        bus,
        name,
        PROPERTIES,
        "GetAll",
        &"org.mpris.MediaPlayer2",
        PATIENCE,
    );
    let player = call(bus, name, PROPERTIES, "GetAll", &PLAYER.1, PATIENCE);
    let pid = call(
        bus,
        BUS,
        BUS_ITSELF,
        "GetConnectionUnixProcessID",
        &name,
        PATIENCE,
    );
    let ((about, player), pid) = join(join(about, player), pid).await;
    // A player can do without its name or its process, not without what it plays.
    Some(Answer {
        about: about.unwrap_or_default(),
        player: player.ok()?,
        pid: pid.ok(),
    })
}

/// Calls [method] of [to]'s object. It never starts a program that isn't running, as a call on the bus otherwise can.
async fn call<R>(
    bus: &Connection,
    to: &str,
    (path, interface): (&str, &str),
    method: &str,
    body: &(impl Serialize + DynamicType),
    patience: Duration,
) -> Result<R, Error>
where
    R: for<'d> DynamicDeserialize<'d>,
{
    within(patience, async {
        let proxy: zbus::Proxy = Builder::new(bus)
            .destination(to)?
            .path(path)?
            .interface(interface)?
            .cache_properties(CacheProperties::No)
            .build()
            .await?;
        let answer = proxy
            .call_with_flags(method, MethodFlags::NoAutoStart.into(), body)
            .await?;
        answer.ok_or(zbus::Error::InvalidReply)
    })
    .await?
    .map_err(failed)
}

fn failed(error: zbus::Error) -> Error {
    Error::Failed(error.to_string())
}

/// What's in [kept], also after a panic elsewhere: both are whole between any two changes.
fn lock<T>(kept: &Mutex<T>) -> std::sync::MutexGuard<'_, T> {
    kept.lock().unwrap_or_else(PoisonError::into_inner)
}
