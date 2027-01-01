//! How loud a sound is at each pitch.

use std::f64::consts::TAU;

/// A radix-2 transform of `SIZE` real samples, a power of two.
pub(super) struct Spectrum {
    reversed: Vec<usize>,
    /// The real and imaginary parts of each factor.
    factors: Vec<(f64, f64)>,
    parts: Vec<(f64, f64)>,
}

impl Spectrum {
    pub(super) fn new(size: usize) -> Self {
        let bits = size.trailing_zeros();
        let factor = |at: usize| {
            let phase = TAU * at as f64 / size as f64;
            (phase.cos(), -phase.sin())
        };
        Self {
            reversed: (0..size).map(|at| if bits == 0 { 0 } else { at.reverse_bits() >> (usize::BITS - bits) }).collect(),
            factors: (0..size / 2).map(factor).collect(),
            parts: vec![(0.0, 0.0); size],
        }
    }

    /// The real and imaginary part at each pitch.
    pub(super) fn of(&mut self, samples: impl Iterator<Item = f64>) -> &[(f64, f64)] {
        for (at, sample) in self.reversed.iter().zip(samples) {
            self.parts[*at] = (sample, 0.0);
        }
        let mut half = 1;
        while half < self.parts.len() {
            let step = self.factors.len() / half;
            for pair in self.parts.chunks_exact_mut(half * 2) {
                let (low, high) = pair.split_at_mut(half);
                for ((a, b), (wr, wi)) in low.iter_mut().zip(high).zip(self.factors.iter().step_by(step)) {
                    let (tr, ti) = (b.0 * wr - b.1 * wi, b.0 * wi + b.1 * wr);
                    *b = (a.0 - tr, a.1 - ti);
                    *a = (a.0 + tr, a.1 + ti);
                }
            }
            half *= 2;
        }
        &self.parts
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn is_near(one: f64, other: f64) -> bool {
        (one - other).abs() < 1e-8
    }

    #[test]
    fn each_transform_is_the_direct_sum_and_keeps_nothing_of_the_last() {
        for size in [1, 2, 4, 8, 16, 64, 2048] {
            let mut spectrum = Spectrum::new(size);
            let input: Vec<f64> = (0..size).map(|at| if at % 3 == 0 { -(at as f64 + 1.0) / 3.0 } else { at as f64 * 0.25 }).collect();
            let found = spectrum.of(input.iter().copied()).to_vec();
            for (pitch, (re, im)) in found.into_iter().enumerate().step_by(size / 64 + 1) {
                let phase = |at: usize| -TAU * ((pitch * at) % size) as f64 / size as f64;
                let sum = |part: fn(f64) -> f64| input.iter().enumerate().map(|(at, sample)| sample * part(phase(at))).sum::<f64>();
                assert!(is_near(re / size as f64, sum(f64::cos) / size as f64), "{size} samples, {pitch}: {re}");
                assert!(is_near(im / size as f64, sum(f64::sin) / size as f64), "{size} samples, {pitch}: {im}");
            }
            assert!(spectrum.of(std::iter::repeat(0.0)).iter().all(|part| *part == (0.0, 0.0)));
        }
    }
}
