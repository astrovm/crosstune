//! What's done with the microphone's sound, all in memory.

use crate::Error;
use std::f64::consts::PI;
use std::sync::mpsc::{Receiver, RecvTimeoutError};
use std::time::{Duration, Instant};

/// Samples a second of what [resample] gives.
pub const SAMPLE_RATE: u32 = 16_000;

/// How much of what a rate can hold is kept, under where the low-pass takes everything away.
const KEPT: f64 = 0.91;
/// How far the low-pass reaches to each side, in turns of its wave: the further, the steeper it cuts.
const TURNS: f64 = 32.0;

/// What a listen is told.
pub enum Heard {
    /// One sample for each moment, whatever the microphone has of channels.
    Sound(Vec<f32>),
    Broke(Error),
    Stop,
}

/// The first [wanted] samples [heard], or what there is of them when told to stop or after [patience].
/// A microphone that gave none by then doesn't work. Until it has them all, [so_far] is told what there is
/// each time there are [every] more.
pub fn gather(
    heard: &Receiver<Heard>,
    wanted: usize,
    patience: Duration,
    every: usize,
    mut so_far: impl FnMut(&[f32]),
) -> Result<Vec<f32>, Error> {
    let until = Instant::now() + patience;
    let mut sound = Vec::new();
    let mut next = every;
    while sound.len() < wanted {
        match heard.recv_timeout(until.saturating_duration_since(Instant::now())) {
            Ok(Heard::Sound(more)) => {
                sound.extend(more);
                if (next..wanted).contains(&sound.len()) {
                    next = sound.len() + every;
                    so_far(&sound);
                }
            }
            Ok(Heard::Broke(error)) => return Err(error),
            Ok(Heard::Stop) => break,
            Err(RecvTimeoutError::Timeout | RecvTimeoutError::Disconnected) if sound.is_empty() => {
                return Err(Error::MicrophoneUnavailable);
            }
            Err(_) => break,
        }
    }
    sound.truncate(wanted);
    Ok(sound)
}

/// The middle of the [channels] of [sound], which has a sample of each in turn.
pub fn mono(sound: &[f32], channels: usize) -> Vec<f32> {
    sound
        .chunks_exact(channels.max(1))
        .map(|moment| moment.iter().sum::<f32>() / moment.len() as f32)
        .collect()
}

/// [sound], of [from] samples a second, at [SAMPLE_RATE].
///
/// Each new sample is a weighted sum of the ones around it, a sinc under a Blackman window. It lets through only what
/// the lower of the two rates can hold: taking every third sample instead would turn a hiss at 15 kHz into a tone at 1 kHz.
pub fn resample(sound: &[f32], from: u32) -> Vec<f32> {
    if from == SAMPLE_RATE || from == 0 {
        return sound.to_vec();
    }
    // Between two samples of the sound, a new one falls on one of [up] places.
    let divisor = common_divisor(from, SAMPLE_RATE);
    let (up, down) = ((SAMPLE_RATE / divisor) as usize, (from / divisor) as usize);
    let cut = KEPT * (f64::from(SAMPLE_RATE) / f64::from(from)).min(1.0);
    let reach = (TURNS / cut).ceil() as usize;
    let weights: Vec<Vec<f32>> = (0..up)
        .map(|place| weights(cut, reach, place as f64 / up as f64))
        .collect();
    (0..sound.len() * up / down)
        .map(|new| {
            let (at, place) = (new * down / up, new * down % up);
            // The first of the samples the weights are for is at - reach + 1, before the start for the first few.
            let missing = (reach - 1).saturating_sub(at);
            let first = (at + 1).saturating_sub(reach);
            weights[place][missing..]
                .iter()
                .zip(&sound[first..])
                .map(|(weight, sample)| weight * sample)
                .sum()
        })
        .collect()
}

/// The weights of the samples from reach - 1 before a new one to reach after it, which is [past] the last one before it.
fn weights(cut: f64, reach: usize, past: f64) -> Vec<f32> {
    let weights: Vec<f64> = (0..2 * reach)
        .map(|sample| {
            let away = sample as f64 - (reach as f64 - 1.0) - past;
            let turn = PI * away / reach as f64;
            sinc(cut * away) * (0.42 + 0.5 * turn.cos() + 0.08 * (2.0 * turn).cos())
        })
        .collect();
    // As loud after it as before.
    let sum: f64 = weights.iter().sum();
    weights.iter().map(|weight| (weight / sum) as f32).collect()
}

fn sinc(x: f64) -> f64 {
    if x == 0.0 {
        1.0
    } else {
        (PI * x).sin() / (PI * x)
    }
}

fn common_divisor(a: u32, b: u32) -> u32 {
    if b == 0 { a } else { common_divisor(b, a % b) }
}

/// [sound] as 16-bit samples, its peaks cut where they don't fit.
pub fn to_i16(sound: &[f32]) -> Vec<i16> {
    sound
        .iter()
        .map(|sample| (sample * f32::from(i16::MAX)).round() as i16)
        .collect()
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::sync::mpsc::channel;

    /// Half a second of a tone of [pitch] Hz, at [rate] samples a second.
    fn tone(pitch: f64, rate: u32) -> Vec<f32> {
        (0..rate / 2)
            .map(|sample| (2.0 * PI * pitch * f64::from(sample) / f64::from(rate)).sin() as f32)
            .collect()
    }

    /// How loud [sound] is, in decibels against a full tone, away from its ends, where the low-pass has only half its samples.
    fn loudness(sound: &[f32]) -> f64 {
        let middle = &sound[sound.len() / 8..sound.len() * 7 / 8];
        let power = middle
            .iter()
            .map(|sample| f64::from(*sample).powi(2))
            .sum::<f64>()
            / middle.len() as f64;
        10.0 * (2.0 * power).log10()
    }

    #[test]
    fn keeps_what_the_new_rate_holds() {
        for rate in [8_000, 11_025, 22_050, 44_100, 48_000, 96_000] {
            let sound = resample(&tone(1_000.0, rate), rate);
            // 11,025 is odd, so half a second of it is a little less.
            assert_eq!(
                sound.len(),
                if rate == 11_025 { 7_999 } else { 8_000 },
                "{rate}"
            );
            assert!(
                loudness(&sound).abs() < 0.05,
                "{rate}: {}",
                loudness(&sound)
            );
            // The same tone, and not only as loud: the difference to one made at the new rate is next to nothing.
            let difference: Vec<f32> = sound
                .iter()
                .zip(tone(1_000.0, SAMPLE_RATE))
                .map(|(a, b)| a - b)
                .collect();
            assert!(
                loudness(&difference) < -60.0,
                "{rate}: {}",
                loudness(&difference)
            );
        }
        assert!(loudness(&resample(&tone(6_400.0, 48_000), 48_000)).abs() < 0.1);
    }

    #[test]
    fn takes_away_what_would_turn_into_other_tones() {
        for (pitch, rate) in [
            (8_100.0, 44_100),
            (8_100.0, 48_000),
            (9_000.0, 48_000),
            (15_000.0, 48_000),
            (20_000.0, 44_100),
            (40_000.0, 96_000),
        ] {
            let left = loudness(&resample(&tone(pitch, rate), rate));
            assert!(left < -65.0, "{pitch} Hz at {rate}: {left} dB");
        }
    }

    #[test]
    fn weighs_by_a_sinc_under_a_blackman_window() {
        // One sample away the sinc is 2 / pi, and the window, a third of the way out, is 0.63.
        let beside = 0.63 * 2.0 / PI;
        let sum = 1.0 + 2.0 * beside;
        let expected = [0.0, beside / sum, 1.0 / sum, beside / sum, 0.0, 0.0];
        let weights = weights(0.5, 3, 0.0);
        assert_eq!(weights.len(), 6);
        for (weight, expected) in weights.iter().zip(expected) {
            assert!((f64::from(*weight) - expected).abs() < 1e-6, "{weights:?}");
        }
    }

    #[test]
    fn stays_as_loud_and_as_long() {
        let sound = resample(&[0.5; 4_410], 44_100);
        assert_eq!(sound.len(), 1_600);
        assert!(
            sound[200..1_400]
                .iter()
                .all(|sample| (sample - 0.5).abs() < 1e-5)
        );
        // Before the first sample there's silence, so the first has only itself and what's after it.
        assert!((sound[0] - 0.3325).abs() < 0.001, "{}", sound[0]);
    }

    #[test]
    fn needs_no_more_places_than_the_rates_have_between_them() {
        assert_eq!(common_divisor(44_100, SAMPLE_RATE), 100);
        assert_eq!(common_divisor(48_000, SAMPLE_RATE), SAMPLE_RATE);
    }

    #[test]
    fn leaves_the_right_rate_alone() {
        assert_eq!(resample(&[0.1, 0.2], SAMPLE_RATE), [0.1, 0.2]);
        assert_eq!(resample(&[0.1, 0.2], 0), [0.1, 0.2]);
        assert_eq!(resample(&[], 48_000), [0.0; 0]);
    }

    #[test]
    fn mixes_the_channels() {
        assert_eq!(mono(&[0.2, 0.4, -1.0, 1.0, 0.5], 2), [0.3, 0.0]);
        assert_eq!(mono(&[0.2, 0.4], 1), [0.2, 0.4]);
        assert_eq!(mono(&[0.2, 0.4], 0), [0.2, 0.4]);
    }

    #[test]
    fn cuts_the_peaks() {
        assert_eq!(
            to_i16(&[0.0, 1.0, -1.0, 1.5, -1.5, 0.5]),
            [0, 32_767, -32_767, 32_767, -32_768, 16_384]
        );
    }

    const LONG: Duration = Duration::from_secs(20);

    fn all(heard: &Receiver<Heard>, wanted: usize, patience: Duration) -> Result<Vec<f32>, Error> {
        gather(heard, wanted, patience, wanted, |_| ())
    }

    #[test]
    fn tells_what_there_is_each_so_much_until_it_has_all() {
        let (tell, heard) = channel();
        for more in [1, 1, 3, 1, 1, 2] {
            tell.send(Heard::Sound(vec![0.0; more])).unwrap();
        }
        let mut told = Vec::new();
        let sound = gather(&heard, 9, LONG, 2, |so_far| told.push(so_far.len()));
        assert_eq!(sound.map(|sound| sound.len()), Ok(9));
        assert_eq!(told, [2, 5, 7]);
    }

    #[test]
    fn gathers_as_much_as_wanted_and_no_more() {
        let (tell, heard) = channel();
        tell.send(Heard::Sound(vec![0.1, 0.2])).unwrap();
        tell.send(Heard::Sound(vec![0.3, 0.4])).unwrap();
        tell.send(Heard::Broke(Error::MicrophoneUnavailable))
            .unwrap();
        assert_eq!(all(&heard, 3, LONG), Ok(vec![0.1, 0.2, 0.3]));
        // With just enough it doesn't look at what comes next, here that the microphone broke.
        let (tell, heard) = channel();
        tell.send(Heard::Sound(vec![0.1])).unwrap();
        tell.send(Heard::Broke(Error::MicrophoneUnavailable))
            .unwrap();
        assert_eq!(all(&heard, 1, LONG), Ok(vec![0.1]));
    }

    #[test]
    fn told_to_stop_it_has_what_it_heard() {
        let (tell, heard) = channel();
        tell.send(Heard::Sound(vec![0.1])).unwrap();
        tell.send(Heard::Stop).unwrap();
        assert_eq!(all(&heard, 3, LONG), Ok(vec![0.1]));
        tell.send(Heard::Stop).unwrap();
        assert_eq!(all(&heard, 3, LONG), Ok(vec![]));
    }

    #[test]
    fn a_microphone_that_breaks_is_an_error() {
        let (tell, heard) = channel();
        tell.send(Heard::Sound(vec![0.1])).unwrap();
        tell.send(Heard::Broke(Error::MicrophoneDenied)).unwrap();
        assert_eq!(all(&heard, 3, LONG), Err(Error::MicrophoneDenied));
    }

    #[test]
    fn a_microphone_that_gives_nothing_does_not_work() {
        let (tell, heard) = channel();
        let short = Duration::from_millis(20);
        assert_eq!(all(&heard, 3, short), Err(Error::MicrophoneUnavailable));
        tell.send(Heard::Sound(vec![0.1])).unwrap();
        assert_eq!(all(&heard, 3, short), Ok(vec![0.1]));
        drop(tell);
        assert_eq!(all(&heard, 3, LONG), Err(Error::MicrophoneUnavailable));
    }
}
