//! Asks Windows' media sessions, which are what its volume flyout shows. What they say is read in smtc.rs.

use crate::session::{Can, is_browser};
use crate::smtc::{self, Timeline};
use crate::wait::{BUTTON_PATIENCE, PATIENCE, apart, within};
use crate::{Action, Error, Session};
use futures_util::future::join_all;
use std::collections::HashMap;
use std::sync::{Arc, Mutex, Once, PoisonError};
use std::time::SystemTime;
use windows::Media::Control::{
    GlobalSystemMediaTransportControlsSession as Player,
    GlobalSystemMediaTransportControlsSessionManager as Manager,
    GlobalSystemMediaTransportControlsSessionPlaybackStatus as Status,
};
use windows::Win32::System::Com::{CoIncrementMTAUsage, CoTaskMemFree};
use windows::Win32::UI::Shell::{IShellItem, SHCreateItemFromParsingName, SIGDN_NORMALDISPLAY};
use windows::core::HSTRING;

/// The players on this computer.
#[derive(Clone, Default)]
pub struct Players {
    /// Windows' list of them, kept as getting it takes longer than reading it.
    manager: Arc<Mutex<Option<Manager>>>,
    /// The name of each app seen, by its id. Finding one out reads the disk.
    names: Arc<Mutex<HashMap<String, String>>>,
}

impl Players {
    /// What every player says it plays, none when there's none. Made to be asked once a second: it takes a few
    /// milliseconds, and never more than a third of a second for a player that hangs.
    pub async fn sessions(&self) -> Result<Vec<Session>, Error> {
        let players = self.clone();
        apart("players", move || async_io::block_on(players.read())).await?
    }

    /// Presses a button of the player [id].
    pub async fn control(&self, id: &str, action: Action) -> Result<(), Error> {
        let (players, id) = (self.clone(), id.to_string());
        apart("players", move || {
            async_io::block_on(players.press(&id, action))
        })
        .await?
    }

    async fn read(&self) -> Result<Vec<Session>, Error> {
        let players = self.players().await?;
        let sessions = join_all(
            players
                .iter()
                .map(|(id, app, player)| self.session(id, app, player)),
        )
        .await;
        // One that ended or failed since is left out, as is one with nothing on.
        Ok(sessions
            .into_iter()
            .flatten()
            .filter(|session| !session.title.is_empty())
            .collect())
    }

    async fn press(&self, id: &str, action: Action) -> Result<(), Error> {
        let players = self.players().await?;
        let Some((_, _, player)) = players.iter().find(|(player, ..)| player == id) else {
            return Err(Error::Failed(format!("{id} isn't a player")));
        };
        let pressed = match action {
            Action::Toggle => {
                let info = player.GetPlaybackInfo().map_err(failed)?;
                let playing = info.PlaybackStatus().map_err(failed)? == Status::Playing;
                if playing {
                    player.TryPauseAsync()
                } else {
                    player.TryPlayAsync()
                }
            }
            Action::Next => player.TrySkipNextAsync(),
            Action::Previous => player.TrySkipPreviousAsync(),
            Action::Seek(position_ms) => {
                let start = player
                    .GetTimelineProperties()
                    .and_then(|timeline| timeline.StartTime())
                    .map_err(failed)?
                    .Duration;
                player.TryChangePlaybackPositionAsync(smtc::place(start, position_ms))
            }
        };
        let done = within(BUTTON_PATIENCE, pressed.map_err(failed)?.into_future())
            .await?
            .map_err(failed)?;
        if done {
            Ok(())
        } else {
            Err(Error::Failed(format!("{id} didn't do it")))
        }
    }

    /// Every player there is, with its session's id and its app's.
    async fn players(&self) -> Result<Vec<(String, String, Player)>, Error> {
        let manager = self.manager().await?;
        let players = manager.GetSessions().and_then(|sessions| {
            let players: Vec<Player> = sessions.into_iter().collect();
            let apps: Vec<String> = players
                .iter()
                .map(|player| player.SourceAppUserModelId().map(|app| app.to_string()))
                .collect::<Result<_, _>>()?;
            Ok(smtc::ids(&apps)
                .into_iter()
                .zip(apps)
                .zip(players)
                .map(|((id, app), player)| (id, app, player))
                .collect())
        });
        if players.is_err() {
            // Its service restarted. The next look gets it again.
            *lock(&self.manager) = None;
        }
        players.map_err(failed)
    }

    async fn manager(&self) -> Result<Manager, Error> {
        let kept = lock(&self.manager).clone();
        if let Some(manager) = kept {
            return Ok(manager);
        }
        // Kept for as long as the app runs, so what's got on one thread lives on after it.
        static KEPT: Once = Once::new();
        // SAFETY: it asks for nothing of the caller, and is never undone.
        KEPT.call_once(|| drop(unsafe { CoIncrementMTAUsage() }));
        let manager = within(
            BUTTON_PATIENCE,
            Manager::RequestAsync().map_err(failed)?.into_future(),
        )
        .await?
        .map_err(failed)?;
        *lock(&self.manager) = Some(manager.clone());
        Ok(manager)
    }

    async fn session(&self, id: &str, app: &str, player: &Player) -> Result<Session, Error> {
        let properties = within(
            PATIENCE,
            player
                .TryGetMediaPropertiesAsync()
                .map_err(failed)?
                .into_future(),
        )
        .await?;
        let read = || {
            let properties = properties?;
            let info = player.GetPlaybackInfo()?;
            let buttons = info.Controls()?;
            let timeline = player.GetTimelineProperties()?;
            let timeline = Timeline {
                start: timeline.StartTime()?.Duration,
                end: timeline.EndTime()?.Duration,
                position: timeline.Position()?.Duration,
                updated: timeline.LastUpdatedTime()?.UniversalTime,
            };
            let playing = info.PlaybackStatus()? == Status::Playing;
            // A player that says no rate plays at the usual one.
            let rate = info
                .PlaybackRate()
                .and_then(|rate| rate.Value())
                .ok()
                .filter(|rate| *rate > 0.0)
                .unwrap_or(1.0);
            let name = self.name(app);
            Ok(Session {
                id: id.into(),
                browser: is_browser(&[app, &name]),
                app: name,
                title: properties.Title()?.to_string(),
                artist: properties.Artist()?.to_string(),
                album: properties.AlbumTitle()?.to_string(),
                // Windows has no place for a link, and players don't mark their ads.
                url: None,
                ad: false,
                duration_ms: timeline.duration_ms(),
                position_ms: timeline.position_ms(playing, rate, smtc::ticks(SystemTime::now())),
                playing,
                can: Can {
                    play: if playing {
                        buttons.IsPauseEnabled()?
                    } else {
                        buttons.IsPlayEnabled()?
                    },
                    next: buttons.IsNextEnabled()?,
                    previous: buttons.IsPreviousEnabled()?,
                    seek: buttons.IsPlaybackPositionEnabled()?,
                },
            })
        };
        read().map_err(failed)
    }

    /// The name of [app] as the Start menu has it, as its id can be no name at all: Firefox's is 308046B0AF4A39CB.
    fn name(&self, app: &str) -> String {
        lock(&self.names)
            .entry(app.into())
            .or_insert_with(|| start_menu_name(app).unwrap_or_else(|| smtc::name_in(app).into()))
            .clone()
    }
}

fn start_menu_name(app: &str) -> Option<String> {
    let path = HSTRING::from(format!(r"shell:AppsFolder\{app}"));
    // SAFETY: the path lives through the call, and the name is copied before it's freed, once, as its maker asks.
    unsafe {
        let item: IShellItem = SHCreateItemFromParsingName(&path, None).ok()?;
        let name = item.GetDisplayName(SIGDN_NORMALDISPLAY).ok()?;
        let copy = name.to_string().ok();
        CoTaskMemFree(Some(name.as_ptr().cast()));
        copy.filter(|name| !name.is_empty())
    }
}

fn failed(error: windows::core::Error) -> Error {
    Error::Failed(error.to_string())
}

/// What's in [kept], also after a panic elsewhere: it's whole between any two changes.
fn lock<T>(kept: &Mutex<T>) -> std::sync::MutexGuard<'_, T> {
    kept.lock().unwrap_or_else(PoisonError::into_inner)
}
