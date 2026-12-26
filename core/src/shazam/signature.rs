//! Shazam's fingerprint of a sound: the loudest points of its spectrum, by frequency band.

use super::spectrum::Spectrum;
use base64::Engine as _;
use base64::engine::general_purpose::STANDARD;
use std::collections::BTreeMap;
use std::f64::consts::TAU;
use std::ops::RangeInclusive;

pub const SAMPLE_RATE: usize = 16_000;
/// What's sent, 12 seconds: a shorter sound is padded with silence.
pub const SAMPLES: usize = SAMPLE_RATE * 12;
const BLOCK: usize = 128;
const FRAME: usize = 2048;
const PITCHES: usize = FRAME / 2 + 1;
const RING: usize = 256;
/// Peaks are picked this many blocks behind, once the spread spectra around them are known.
const DELAY: usize = 46;
/// The spread spectra a peak has to stand out from, by how many blocks after the newest they are around the ring.
const AROUND: [usize; 14] = [RING - 53, RING - 45, 165, 172, 179, 186, 193, 200, 214, 221, 228, 235, 242, 249];
const BELOW: [usize; 4] = [10, 7, 4, 3];
const ABOVE: [usize; 4] = [1, 2, 5, 8];
const BANDS: [RangeInclusive<u32>; 4] = [250..=519, 520..=1449, 1450..=3499, 3500..=5500];
const HEADER: usize = 48;

/// One point: when, in blocks after the first checked, how loud, and where, in 1/64 of a pitch.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub(super) struct Peak {
    pub(super) pass: u32,
    pub(super) magnitude: u16,
    pub(super) pitch: u16,
}

pub(super) type Bands = BTreeMap<u32, Vec<Peak>>;
type Ring = Vec<Vec<f64>>;

/// The fingerprint of a mono sound at [`SAMPLE_RATE`], to name with [`super::Shazam::name`]. None for only silence, as a muted
/// microphone hears: it matches nothing, so it isn't sent.
#[must_use]
pub fn signature(samples: &[i16]) -> Option<String> {
    let heard = &samples[..samples.len().min(SAMPLES)];
    heard.iter().any(|sample| *sample != 0).then(|| {
        let mut sound = heard.to_vec();
        sound.resize(SAMPLES, 0);
        format!("data:audio/vnd.shazam.sig;base64,{}", STANDARD.encode(written(&peaks(&sound), SAMPLES)))
    })
}

/// Each band's peaks, in time order; bands without any are left out.
pub(super) fn peaks(samples: &[i16]) -> Bands {
    let window: Vec<f64> = (1..=FRAME).map(|at| 0.5 - 0.5 * (TAU * at as f64 / (FRAME + 1) as f64).cos()).collect();
    let mut transform = Spectrum::new(FRAME);
    let mut recent = [0.0; FRAME];
    let mut spectra: Ring = vec![vec![0.0; PITCHES]; RING];
    let mut spread = spectra.clone();
    let mut bands = Bands::new();
    let (blocks, _) = samples.as_chunks::<BLOCK>();
    for (block, sound) in blocks.iter().enumerate() {
        recent.copy_within(BLOCK.., 0);
        recent[FRAME - BLOCK..].iter_mut().zip(sound).for_each(|(kept, sample)| *kept = f64::from(*sample));
        let parts = transform.of(recent.iter().zip(&window).map(|(sample, weight)| sample * weight));
        let newest = block % RING;
        for (power, (re, im)) in spectra[newest].iter_mut().zip(parts) {
            *power = ((re * re + im * im) / 131_072.0).max(1e-10);
        }
        let mut wide = spectra[newest].clone();
        for at in 0..PITCHES - 2 {
            wide[at] = wide[at].max(wide[at + 1]).max(wide[at + 2]);
        }
        for back in [1, 3, 6] {
            let older = &mut spread[(newest + RING - back) % RING];
            older.iter_mut().zip(&wide).for_each(|(older, wide)| *older = older.max(*wide));
        }
        spread[newest] = wide;
        if let Some(pass) = (block + 1).checked_sub(DELAY) {
            pick(&spectra, &spread, (newest + 1) % RING, pass, &mut bands);
        }
    }
    bands
}

/// Picks the peaks of the spectrum [`DELAY`] blocks before `next`, where the next one goes.
pub(super) fn pick(spectra: &Ring, spread: &Ring, next: usize, pass: usize, bands: &mut Bands) {
    let spectrum = &spectra[(next + RING - DELAY) % RING];
    let before = &spread[(next + RING - DELAY - 3) % RING];
    for at in 10..=1014 {
        let power = spectrum[at];
        if power < 1.0 / 64.0 || power < before[at - 1] {
            continue;
        }
        let beside = BELOW.iter().map(|by| before[at - by]).chain(ABOVE.iter().map(|by| before[at + by]));
        let around = AROUND.iter().map(|by| spread[(next + by) % RING][at - 1]);
        if beside.chain(around).any(|other| power <= other) {
            continue;
        }
        let [below, magnitude, above] = [spectrum[at - 1], power, spectrum[at + 1]].map(magnitude);
        let curve = 2.0 * magnitude - below - above;
        let shift = if curve > 0.0 { (above - below) * 32.0 / curve } else { 0.0 };
        let pitch = (at as i32 * 64 + shift as i32) as u16;
        let hz = u32::from(pitch) * (SAMPLE_RATE / 2) as u32 / (PITCHES as u32 - 1) / 64;
        if let Some(band) = (0..).zip(&BANDS).find_map(|(band, range)| range.contains(&hz).then_some(band)) {
            bands.entry(band).or_default().push(Peak { pass: pass as u32, magnitude: magnitude as u16, pitch });
        }
    }
}

fn magnitude(power: f64) -> f64 {
    power.ln().max(1.0 / 64.0) * 1477.3 + 6144.0
}

/// The fingerprint as Shazam reads it: a header, then each band's peaks.
pub(super) fn written(bands: &Bands, samples: usize) -> Vec<u8> {
    let mut data: Vec<u8> = Vec::new();
    for (band, peaks) in bands {
        let peaks = encoded(peaks);
        put(&mut data, &[0x6003_0040 + band, peaks.len() as u32]);
        data.extend(&peaks);
        data.resize(data.len().next_multiple_of(4), 0);
    }
    let size = data.len() as u32 + 8;
    let mut checked = Vec::new();
    // The samples, and 0.24 seconds more.
    let counted = samples as u32 + 3840;
    put(&mut checked, &[size, 0x9411_9C00, 0, 0, 0, 3 << 27, 0, 0, counted, 0x007C_0000, 0x4000_0000, size]);
    checked.extend(data);
    let mut bytes = Vec::with_capacity(HEADER + checked.len());
    put(&mut bytes, &[0xCAFE_2580, checksum(&checked)]);
    bytes.extend(checked);
    bytes
}

fn put(bytes: &mut Vec<u8>, numbers: &[u32]) {
    numbers.iter().for_each(|number| bytes.extend(number.to_le_bytes()));
}

fn encoded(peaks: &[Peak]) -> Vec<u8> {
    let mut bytes = Vec::with_capacity(peaks.len() * 5);
    let mut last = 0;
    for peak in peaks {
        let since = u8::try_from(peak.pass - last).ok().filter(|since| *since < u8::MAX).unwrap_or_else(|| {
            // Too long for a byte: the time itself.
            bytes.push(u8::MAX);
            put(&mut bytes, &[peak.pass]);
            0
        });
        bytes.push(since);
        bytes.extend(peak.magnitude.to_le_bytes());
        bytes.extend(peak.pitch.to_le_bytes());
        last = peak.pass;
    }
    bytes
}

/// CRC-32, as in a zip.
pub(super) fn checksum(bytes: &[u8]) -> u32 {
    let one =
        |sum: u32, byte: &u8| (0..8).fold(sum ^ u32::from(*byte), |sum, _| if sum & 1 == 1 { sum >> 1 ^ 0xEDB8_8320 } else { sum >> 1 });
    !bytes.iter().fold(u32::MAX, one)
}
