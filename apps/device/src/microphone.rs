//! The microphone, open only while it's listened to. What it hears stays in memory: nothing here writes it down.

use crate::Error;
use crate::sound::{Heard, gather, mono, resample, to_i16};
use crate::wait::apart;
use cpal::traits::{DeviceTrait, HostTrait, StreamTrait};
use cpal::{ErrorKind, FromSample, SampleFormat, SizedSample, Stream, SupportedStreamConfig};
use std::sync::mpsc::{Receiver, Sender, channel};
use std::sync::{Mutex, PoisonError};
use std::time::Duration;

pub use crate::sound::SAMPLE_RATE;

/// How much longer than it's asked for a microphone gets, as some take a moment to start.
const PATIENCE: Duration = Duration::from_secs(2);
/// More than a song needs to be named by, and what a listen can hold of memory at most.
const LONGEST: Duration = Duration::from_secs(60);

/// This computer's microphone. One listens at a time: a new listen ends the one before.
#[derive(Default)]
pub struct Microphone {
    listening: Mutex<Option<Sender<Heard>>>,
}

/// Ends a listen that nobody waits for any more.
struct StopWhenDropped(Sender<Heard>);

impl Drop for StopWhenDropped {
    fn drop(&mut self) {
        stop(&self.0);
    }
}

impl Microphone {
    /// So [long] of the microphone, a minute at most: mono samples, [SAMPLE_RATE] a second. The first time on macOS, it
    /// waits for the person to allow it. The microphone is let go of before this answers, or when it's dropped.
    pub async fn listen(&self, long: Duration) -> Result<Vec<i16>, Error> {
        let (tell, heard) = channel();
        if let Some(before) = self
            .listening
            .lock()
            .unwrap_or_else(PoisonError::into_inner)
            .replace(tell.clone())
        {
            stop(&before);
        }
        let _stop = StopWhenDropped(tell.clone());
        // On some systems the microphone has to be let go of by the thread that opened it.
        apart("microphone", move || {
            record(tell, &heard, long.min(LONGEST))
        })
        .await?
    }

    /// Ends a listen early: it then answers with what it has.
    pub fn stop(&self) {
        if let Some(listening) = self
            .listening
            .lock()
            .unwrap_or_else(PoisonError::into_inner)
            .take()
        {
            stop(&listening);
        }
    }
}

/// Tells a listen to end. One that ended already can't hear it, and needn't.
fn stop(listening: &Sender<Heard>) {
    let _ = listening.send(Heard::Stop);
}

fn record(tell: Sender<Heard>, heard: &Receiver<Heard>, long: Duration) -> Result<Vec<i16>, Error> {
    #[cfg(target_os = "macos")]
    crate::macos::allow_microphone()?;
    // Nothing is heard before the microphone opens, so this is that nobody waits for it any more.
    if heard.try_recv().is_ok() {
        return Ok(Vec::new());
    }
    let device = cpal::default_host()
        .default_input_device()
        .ok_or(Error::MicrophoneUnavailable)?;
    let config = device.default_input_config().map_err(why)?;
    let rate = config.sample_rate();
    let stream = open(&device, &config, tell)?;
    stream.play().map_err(why)?;
    let sound = gather(
        heard,
        (long.as_secs_f64() * f64::from(rate)) as usize,
        long + PATIENCE,
    );
    // Let go of before the work on the sound, which takes a moment.
    drop(stream);
    Ok(to_i16(&resample(&sound?, rate)))
}

/// Opens [device], which says what it hears to [tell].
fn open(
    device: &cpal::Device,
    config: &SupportedStreamConfig,
    tell: Sender<Heard>,
) -> Result<Stream, Error> {
    match config.sample_format() {
        SampleFormat::F32 => open_as::<f32>(device, config, tell),
        SampleFormat::I16 => open_as::<i16>(device, config, tell),
        SampleFormat::I24 => open_as::<cpal::I24>(device, config, tell),
        SampleFormat::I32 => open_as::<i32>(device, config, tell),
        SampleFormat::U8 => open_as::<u8>(device, config, tell),
        _ => Err(Error::MicrophoneUnavailable),
    }
}

fn open_as<T: SizedSample>(
    device: &cpal::Device,
    config: &SupportedStreamConfig,
    tell: Sender<Heard>,
) -> Result<Stream, Error>
where
    f32: FromSample<T>,
{
    let channels = usize::from(config.channels());
    let broke = tell.clone();
    device
        .build_input_stream(
            config.config(),
            move |sound: &[T], _| {
                let sound: Vec<f32> = sound.iter().map(|sample| sample.to_sample()).collect();
                let _ = tell.send(Heard::Sound(mono(&sound, channels)));
            },
            move |error| {
                if ends(error.kind()) {
                    let _ = broke.send(Heard::Broke(why(error)));
                }
            },
            None,
        )
        .map_err(why)
}

/// Whether the microphone stops at an error of this [kind], and doesn't go on after a gap or on another device.
fn ends(kind: ErrorKind) -> bool {
    !matches!(
        kind,
        ErrorKind::DeviceChanged | ErrorKind::Xrun | ErrorKind::RealtimeDenied
    )
}

/// Whether [error] is that the microphone isn't allowed. Windows' "access is denied" (0x80070005) comes as any other error.
fn why(error: cpal::Error) -> Error {
    let refused = error.kind() == ErrorKind::PermissionDenied
        || error
            .message()
            .is_some_and(|message| message.contains("(os error -2147024891)"));
    if refused {
        Error::MicrophoneDenied
    } else {
        Error::MicrophoneUnavailable
    }
}
