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
        self.listen_along(long, long, |_| ()).await
    }

    /// The same as [listen](Self::listen), telling [so_far] all there is each time there's [every] more of it, from a
    /// thread that waits for it to be done.
    pub async fn listen_along(
        &self,
        long: Duration,
        every: Duration,
        so_far: impl FnMut(Vec<i16>) + Send + 'static,
    ) -> Result<Vec<i16>, Error> {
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
            record(tell, &heard, long, every, so_far)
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

fn record(
    tell: Sender<Heard>,
    heard: &Receiver<Heard>,
    long: Duration,
    every: Duration,
    mut so_far: impl FnMut(Vec<i16>),
) -> Result<Vec<i16>, Error> {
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
    let (wanted, patience) = limits(long, rate);
    let sound = gather(heard, wanted, patience, limits(every, rate).0, |sound| {
        so_far(to_i16(&resample(sound, rate)));
    });
    // Let go of before the work on the sound, which takes a moment.
    drop(stream);
    Ok(to_i16(&resample(&sound?, rate)))
}

/// How many samples a listen so [long] takes at [rate] a second, and how long it waits for them.
fn limits(long: Duration, rate: u32) -> (usize, Duration) {
    let long = long.min(LONGEST);
    (
        (long.as_secs_f64() * f64::from(rate)) as usize,
        long + PATIENCE,
    )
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
    let broke = fail(tell.clone());
    device
        .build_input_stream(
            config.config(),
            move |sound: &[T], _| {
                let sound: Vec<f32> = sound.iter().map(|sample| sample.to_sample()).collect();
                let _ = tell.send(Heard::Sound(mono(&sound, channels)));
            },
            broke,
            None,
        )
        .map_err(why)
}

/// Tells a listen of the errors its microphone doesn't go on after.
fn fail(listening: Sender<Heard>) -> impl FnMut(cpal::Error) + Send + 'static {
    move |error| {
        if ends(error.kind()) {
            let _ = listening.send(Heard::Broke(why(error)));
        }
    }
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

/// Against microphones made up by ALSA's own configuration: the computer's isn't opened.
#[cfg(test)]
#[cfg(target_os = "linux")]
mod tests {
    use super::*;
    use crate::again;
    use async_io::{Timer, block_on};
    use futures_util::future::{join, select};
    use std::f64::consts::PI;
    use std::path::PathBuf;
    use std::pin::pin;
    use std::time::Instant;
    use std::{env, fs, process, thread};

    const NONE: &str = "";
    /// Plays the file TONE, as fast as it's read.
    const TONE: &str = r#"pcm.!default { type file slave.pcm { type null } file "/dev/null" infile "TONE" format raw }"#;

    /// Runs [test], of the name [name], in a process of its own whose microphone is [microphone]: ALSA reads what
    /// there is once.
    fn with_microphone(name: &str, microphone: &str, test: impl FnOnce()) {
        if again::inside() {
            return test();
        }
        let folder = Folder(env::temp_dir().join(format!("crosstune-{}-{name}", process::id())));
        fs::create_dir(&folder.0).unwrap();
        let tone: Vec<u8> = (0..48_000 * 3)
            .map(|sample| (2.0 * PI * 440.0 * f64::from(sample) / 48_000.0).sin() as f32 / 2.0)
            .flat_map(|sample| [sample, sample])
            .flat_map(f32::to_le_bytes)
            .collect();
        fs::write(folder.0.join("tone"), tone).unwrap();
        fs::write(
            folder.0.join("alsa.conf"),
            microphone.replace("TONE", folder.0.join("tone").to_str().unwrap()),
        )
        .unwrap();
        again::run(
            &format!("microphone::tests::{name}"),
            "ALSA_CONFIG_PATH",
            folder.0.join("alsa.conf"),
        );
    }

    struct Folder(PathBuf);

    impl Drop for Folder {
        fn drop(&mut self) {
            let _ = fs::remove_dir_all(&self.0);
        }
    }

    /// Whether this process has the microphone, which reads its file for as long.
    fn held() -> bool {
        fs::read_dir("/proc/self/fd")
            .unwrap()
            .filter_map(|file| fs::read_link(file.unwrap().path()).ok())
            .any(|file| file.ends_with("tone"))
    }

    /// Waits until this process has the microphone.
    async fn opened() {
        let asked = Instant::now();
        while !held() {
            assert!(asked.elapsed() < Duration::from_secs(20));
            Timer::after(Duration::from_millis(5)).await;
        }
    }

    const LONG: Duration = Duration::from_secs(50);

    /// How many samples 50 seconds come to: one that ended early has fewer.
    const ALL: usize = 50 * SAMPLE_RATE as usize;

    #[test]
    fn hears_a_tone() {
        with_microphone("hears_a_tone", TONE, || {
            let sound = block_on(Microphone::default().listen(Duration::from_secs(1))).unwrap();
            assert!(!held());
            assert_eq!(sound.len(), SAMPLE_RATE as usize);
            // Up through nought 440 times a second.
            let rises = sound
                .windows(2)
                .filter(|two| two[0] < 0 && two[1] >= 0)
                .count();
            assert!((438..=441).contains(&rises), "{rises}");
            let loudest = sound
                .iter()
                .map(|sample| sample.unsigned_abs())
                .max()
                .unwrap();
            assert!((16_300..16_450).contains(&loudest), "{loudest}");
        });
    }

    #[test]
    fn tells_what_it_has_so_far() {
        with_microphone("tells_what_it_has_so_far", TONE, || {
            let (tell, told) = channel();
            let every = Duration::from_secs(1);
            let microphone = Microphone::default();
            let listen = microphone.listen_along(every * 3, every, move |sound| {
                let _ = tell.send(sound);
            });
            let sound = block_on(listen).unwrap();
            let told: Vec<Vec<i16>> = told.iter().collect();
            // The third second is the answer.
            assert_eq!(told.len(), 2);
            let second = SAMPLE_RATE as usize;
            for (so_far, seconds) in told.iter().zip(1..) {
                assert!(
                    so_far.len() >= second * seconds
                        && so_far.len() < second * seconds + second / 2
                );
                // The end of what there is so far has yet to hear what's after it.
                let same = so_far.len() - 100;
                assert_eq!(so_far[..same], sound[..same]);
            }
            assert_eq!(sound.len(), second * 3);
        });
    }

    #[test]
    fn no_microphone_is_an_error() {
        with_microphone("no_microphone_is_an_error", NONE, || {
            assert_eq!(
                block_on(Microphone::default().listen(LONG)),
                Err(Error::MicrophoneUnavailable)
            );
        });
    }

    #[test]
    fn stopped_it_answers_with_what_it_has() {
        with_microphone("stopped_it_answers_with_what_it_has", TONE, || {
            let microphone = Microphone::default();
            microphone.stop();
            let stop = async {
                opened().await;
                Timer::after(Duration::from_millis(300)).await;
                microphone.stop();
            };
            let (sound, ()) = block_on(join(microphone.listen(LONG), stop));
            assert!((1..ALL).contains(&sound.unwrap().len()));
            assert!(!held());
        });
    }

    #[test]
    fn a_new_listen_ends_the_one_before() {
        with_microphone("a_new_listen_ends_the_one_before", TONE, || {
            let microphone = Microphone::default();
            let next = async {
                opened().await;
                microphone.listen(Duration::from_millis(100)).await
            };
            let (first, next) = block_on(join(microphone.listen(LONG), next));
            assert!(first.unwrap().len() < ALL);
            assert_eq!(next.unwrap().len(), 1_600);
        });
    }

    #[test]
    fn one_nobody_waits_for_lets_go_of_the_microphone() {
        with_microphone(
            "one_nobody_waits_for_lets_go_of_the_microphone",
            TONE,
            || {
                let microphone = Microphone::default();
                block_on(select(pin!(microphone.listen(LONG)), pin!(opened())));
                let dropped = Instant::now();
                while held() {
                    assert!(dropped.elapsed() < Duration::from_secs(2));
                    thread::sleep(Duration::from_millis(5));
                }
            },
        );
    }

    #[test]
    fn stopped_before_it_opens_it_never_does() {
        with_microphone("stopped_before_it_opens_it_never_does", NONE, || {
            let (tell, heard) = channel();
            stop(&tell);
            // With no microphone, opening it would be an error.
            assert_eq!(record(tell, &heard, LONG, LONG, |_| ()), Ok(vec![]));
        });
    }

    #[test]
    fn opens_with_any_kind_of_sample_it_knows() {
        with_microphone("opens_with_any_kind_of_sample_it_knows", TONE, || {
            let device = cpal::default_host().default_input_device().unwrap();
            let opened = |format| {
                let config = SupportedStreamConfig::new(
                    2,
                    48_000,
                    cpal::SupportedBufferSize::Unknown,
                    format,
                );
                open(&device, &config, channel().0).err()
            };
            for format in [
                SampleFormat::F32,
                SampleFormat::I16,
                SampleFormat::I24,
                SampleFormat::I32,
                SampleFormat::U8,
            ] {
                assert_eq!(opened(format), None, "{format}");
            }
            assert_eq!(
                opened(SampleFormat::F64),
                Some(Error::MicrophoneUnavailable)
            );
        });
    }

    #[test]
    fn a_minute_is_the_longest() {
        assert_eq!(
            limits(Duration::from_millis(1_500), 48_000),
            (72_000, Duration::from_millis(3_500))
        );
        assert_eq!(
            limits(Duration::from_secs(3_600), 44_100),
            (2_646_000, Duration::from_secs(62))
        );
    }

    #[test]
    fn a_gap_or_another_device_does_not_end_it() {
        let told = |kind: ErrorKind| {
            let (tell, heard) = channel();
            fail(tell)(kind.into());
            heard.try_recv().ok()
        };
        for kind in [
            ErrorKind::DeviceChanged,
            ErrorKind::Xrun,
            ErrorKind::RealtimeDenied,
        ] {
            assert!(told(kind).is_none(), "{kind}");
        }
        assert!(matches!(
            told(ErrorKind::DeviceNotAvailable),
            Some(Heard::Broke(Error::MicrophoneUnavailable))
        ));
        assert!(matches!(
            told(ErrorKind::PermissionDenied),
            Some(Heard::Broke(Error::MicrophoneDenied))
        ));
    }

    #[test]
    fn windows_no_is_a_no_too() {
        let other = |message: &'static str| {
            why(cpal::Error::with_message(ErrorKind::BackendError, message))
        };
        assert_eq!(
            other("Access is denied. (os error -2147024891)"),
            Error::MicrophoneDenied
        );
        assert_eq!(
            other("Element not found. (os error -2147023728)"),
            Error::MicrophoneUnavailable
        );
        assert_eq!(
            why(ErrorKind::BackendError.into()),
            Error::MicrophoneUnavailable
        );
    }
}
