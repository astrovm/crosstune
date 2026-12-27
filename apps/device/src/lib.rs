//! What the Crosstune desktop app asks of the computer it runs on, and nothing else: what plays, the player's
//! buttons, the microphone and a text's language. The same on Linux, Windows and macOS.
//!
//! Its functions wait on the system without holding the thread they're called from, on any executor.

#[cfg(test)]
#[cfg(target_os = "linux")]
mod again;
mod error;
mod language;
mod microphone;
mod session;
mod sound;
mod wait;

#[cfg(target_os = "linux")]
mod clock;
#[cfg(target_os = "linux")]
mod linux;
#[cfg(target_os = "linux")]
mod mpris;
#[cfg(target_os = "linux")]
use linux as system;

#[cfg(target_os = "macos")]
mod macos;
#[cfg(target_os = "macos")]
use macos as system;

#[cfg(windows)]
mod windows;
#[cfg(windows)]
use windows as system;

// What the two make of a player's answers needs neither, so it's tested on every system.
#[cfg(any(not(target_os = "linux"), test))]
mod missed;
#[cfg(any(target_os = "macos", test))]
mod scripted;
#[cfg(any(windows, test))]
mod smtc;

pub use error::Error;
pub use language::{Detected, Share, detect_language};
pub use microphone::{Microphone, SAMPLE_RATE};
pub use session::{Action, Can, HUNG, Session};
pub use system::Players;
