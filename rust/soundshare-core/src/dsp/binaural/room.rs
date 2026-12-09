//! Fixed 10 m x 10 m listening-room distance model for the 7.1 speaker bed.
//!
//! Dolby Atmos (and OpenJOC's 7.1 renderer) place the bed speakers on the walls of a normalized
//! room cube: `x` 0 (left wall) .. 1 (right wall), `y` 0 (front wall) .. 1 (back wall). This
//! module scales that cube to a 10 m x 10 m floor with the listener at the centre, and applies
//! each speaker's physical distance to its feed before HRIR convolution:
//!
//! - **arrival delay**: `(d - d_min) / c`, so the nearest speakers (FC, SL, SR at 5 m) arrive first
//!   and the corner speakers (FL, FR, BL, BR at 7.07 m) arrive ~6.0 ms later;
//! - **inverse-distance level**: `d_ref / d`, referenced to the front L/R pair so plain stereo
//!   content keeps its level (FC, SL, SR are therefore +3 dB relative to the corners).
//!
//! LFE is non-directional and passes through untouched.

use super::layout71::{Speaker71, NUM_71_CHANNELS};

pub const ROOM_WIDTH_M: f64 = 10.0;
pub const ROOM_DEPTH_M: f64 = 10.0;
pub const SPEED_OF_SOUND_M_S: f64 = 343.0;

/// Normalized floor position `(x, y)` of each [`Speaker71`] (by index) in the Dolby room cube.
/// Matches `openjoc_scene` 7.1 bed anchors (FL 0,0 / FC 0.5,0 / FR 1,0 / Ls,Rs y=0.5 / Lb,Rb y=1).
const SPEAKER_NORM_POS: [Option<(f64, f64)>; NUM_71_CHANNELS] = [
    Some((0.0, 0.0)), // FL
    Some((1.0, 0.0)), // FR
    Some((0.5, 0.0)), // FC
    None,             // LFE
    Some((0.0, 1.0)), // BL
    Some((1.0, 1.0)), // BR
    Some((0.0, 0.5)), // SL
    Some((1.0, 0.5)), // SR
];

/// Distance in metres from the listener (room centre) to `speaker`, or `None` for LFE.
#[must_use]
pub fn speaker_distance_m(speaker: Speaker71) -> Option<f64> {
    SPEAKER_NORM_POS[speaker.index()].map(|(nx, ny)| {
        let dx = (nx - 0.5) * ROOM_WIDTH_M;
        let dy = (ny - 0.5) * ROOM_DEPTH_M;
        (dx * dx + dy * dy).sqrt()
    })
}

/// Per-channel delay lines + gains implementing the 10 m x 10 m room. Allocates only in `new`.
pub struct RoomDistanceModel {
    gains: [f32; NUM_71_CHANNELS],
    delays: [usize; NUM_71_CHANNELS],
    lines: [Vec<f32>; NUM_71_CHANNELS],
    write: usize,
    cap: usize,
}

impl RoomDistanceModel {
    pub fn new(sample_rate: u32, max_block: usize) -> Self {
        let sr = f64::from(sample_rate.max(1));
        let d_min = Speaker71::ALL
            .iter()
            .filter_map(|&s| speaker_distance_m(s))
            .fold(f64::INFINITY, f64::min);
        let d_ref = speaker_distance_m(Speaker71::Fl).unwrap_or(1.0);
        let mut gains = [1.0f32; NUM_71_CHANNELS];
        let mut delays = [0usize; NUM_71_CHANNELS];
        for s in Speaker71::ALL {
            if let Some(d) = speaker_distance_m(s) {
                gains[s.index()] = (d_ref / d) as f32;
                delays[s.index()] = ((d - d_min) / SPEED_OF_SOUND_M_S * sr).round() as usize;
            }
        }
        let max_delay = delays.iter().copied().max().unwrap_or(0);
        let cap = max_delay + max_block.max(1);
        Self {
            gains,
            delays,
            lines: core::array::from_fn(|_| vec![0.0; cap]),
            write: 0,
            cap,
        }
    }

    #[must_use]
    pub fn delay_samples(&self, speaker: Speaker71) -> usize {
        self.delays[speaker.index()]
    }

    #[must_use]
    pub fn gain(&self, speaker: Speaker71) -> f32 {
        self.gains[speaker.index()]
    }

    pub fn reset(&mut self) {
        for line in &mut self.lines {
            line.fill(0.0);
        }
        self.write = 0;
    }

    /// Delays and scales `channels[..][..frame_len]` in place. `frame_len` must not exceed the
    /// `max_block` given to [`Self::new`]; longer calls are truncated to it.
    pub fn process(&mut self, channels: &mut [Vec<f32>; NUM_71_CHANNELS], frame_len: usize) {
        let n = frame_len.min(self.cap - self.delays.iter().copied().max().unwrap_or(0));
        let cap = self.cap;
        for (ch, buf) in channels.iter_mut().enumerate() {
            let delay = self.delays[ch];
            let gain = self.gains[ch];
            let line = &mut self.lines[ch];
            let len = n.min(buf.len());
            for (i, s) in buf[..len].iter_mut().enumerate() {
                let w = (self.write + i) % cap;
                line[w] = *s;
                *s = line[(w + cap - delay) % cap] * gain;
            }
        }
        self.write = (self.write + n) % cap;
    }
}

#[cfg(test)]
mod tests {
    #![allow(clippy::unwrap_used, clippy::indexing_slicing)]
    use super::*;

    #[test]
    fn distances_match_a_10m_square_room_with_centred_listener() {
        let corner = 50.0_f64.sqrt();
        for s in [Speaker71::Fl, Speaker71::Fr, Speaker71::Bl, Speaker71::Br] {
            assert!((speaker_distance_m(s).unwrap() - corner).abs() < 1e-9);
        }
        for s in [Speaker71::Fc, Speaker71::Sl, Speaker71::Sr] {
            assert!((speaker_distance_m(s).unwrap() - 5.0).abs() < 1e-9);
        }
        assert!(speaker_distance_m(Speaker71::Lfe).is_none());
    }

    #[test]
    fn corner_speakers_arrive_later_and_nearer_ones_are_louder() {
        let m = RoomDistanceModel::new(48_000, 256);
        // (7.0711 - 5) m / 343 m/s * 48 kHz = 289.8 samples
        assert_eq!(m.delay_samples(Speaker71::Fl), 290);
        assert_eq!(m.delay_samples(Speaker71::Fc), 0);
        assert_eq!(m.delay_samples(Speaker71::Lfe), 0);
        assert!((m.gain(Speaker71::Fl) - 1.0).abs() < 1e-6);
        assert!((m.gain(Speaker71::Fc) - core::f32::consts::SQRT_2).abs() < 1e-5);
        assert!((m.gain(Speaker71::Lfe) - 1.0).abs() < 1e-6);
    }

    #[test]
    fn impulse_is_delayed_across_block_boundaries() {
        let mut m = RoomDistanceModel::new(48_000, 256);
        let mut bufs: [Vec<f32>; NUM_71_CHANNELS] = core::array::from_fn(|_| vec![0.0; 256]);
        for b in &mut bufs {
            b[0] = 1.0;
        }
        m.process(&mut bufs, 256);
        assert!((bufs[Speaker71::Fc.index()][0] - core::f32::consts::SQRT_2).abs() < 1e-5);
        assert!(bufs[Speaker71::Fl.index()].iter().all(|&v| v == 0.0));
        let mut bufs2: [Vec<f32>; NUM_71_CHANNELS] = core::array::from_fn(|_| vec![0.0; 256]);
        m.process(&mut bufs2, 256);
        assert!((bufs2[Speaker71::Fl.index()][290 - 256] - 1.0).abs() < 1e-6);
        assert!(bufs2[Speaker71::Lfe.index()].iter().all(|&v| v == 0.0));
    }
}
