//! Local LFE scheduling for `--local-output` (SPEC §12.3, §18, D10): the engine pushes
//! `LFE_out` stamped with its wire timeline (pts on host CLOCK_MONOTONIC), and the playback
//! callback asks for samples at the presentation time of its buffer. Pure logic, so it is
//! tested without PipeWire; the PipeWire playback stream only supplies the presentation time.
//!
//! Playback is continuous (no jitter) while the device stays within 2 ms of the wire timeline;
//! beyond that it re-aligns once (a single step in sub-140 Hz content). This absorbs the default
//! sink's clock drift against CLOCK_MONOTONIC.

use std::collections::VecDeque;

/// Samples per µs at 48 kHz.
const PER_US: f64 = 0.048;
/// Re-align when the device time and the continuous cursor differ by more than this.
pub const REALIGN_US: f64 = 2_000.0;
/// At most 2 s of LFE is buffered.
pub const MAX_BUFFER: usize = 96_000;

#[derive(Debug, Default)]
pub struct LfeScheduler {
    buf: VecDeque<f32>,
    /// Host µs (pts) of `buf[0]`.
    t0_us: f64,
    /// Presentation time the next rendered sample would have if playback is continuous.
    cursor_us: Option<f64>,
    realigns: u64,
}

impl LfeScheduler {
    pub fn new() -> Self {
        Self::default()
    }

    /// Appends samples whose first one is presented at host time `t_us`. A discontinuity (new
    /// epoch, gap) restarts the buffer.
    pub fn push(&mut self, t_us: f64, samples: &[f32]) {
        let end = self.t0_us + self.buf.len() as f64 / PER_US;
        if self.buf.is_empty() || (t_us - end).abs() > 1.0 / PER_US {
            self.buf.clear();
            self.t0_us = t_us;
        }
        self.buf.extend(samples.iter().copied());
        while self.buf.len() > MAX_BUFFER {
            self.buf.pop_front();
            self.t0_us += 1.0 / PER_US;
        }
    }

    /// Fills `out` for a device buffer whose first sample is presented at `play_us`. Missing
    /// samples are silence.
    pub fn render(&mut self, out: &mut [f32], play_us: f64) {
        let t = match self.cursor_us {
            Some(c) if (c - play_us).abs() <= REALIGN_US => c,
            Some(_) => {
                self.realigns += 1;
                play_us
            }
            None => play_us,
        };
        let idx = ((t - self.t0_us) * PER_US).round() as i64;
        for (i, o) in out.iter_mut().enumerate() {
            let p = idx + i as i64;
            *o = if p >= 0 {
                self.buf.get(p as usize).copied().unwrap_or(0.0)
            } else {
                0.0
            };
        }
        let consumed = (idx + out.len() as i64).clamp(0, self.buf.len() as i64) as usize;
        self.buf.drain(..consumed);
        self.t0_us += consumed as f64 / PER_US;
        self.cursor_us = Some(t + out.len() as f64 / PER_US);
    }

    pub fn buffered(&self) -> usize {
        self.buf.len()
    }
    pub fn realigns(&self) -> u64 {
        self.realigns
    }
}

/// `pts(stream_pos)` as a fractional host µs (the exact sample time, §8.1).
pub fn sample_time_us(start_pts_us: u64, stream_pos: u64) -> f64 {
    start_pts_us as f64 + stream_pos as f64 / PER_US
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn plays_at_pts() {
        let mut s = LfeScheduler::new();
        let t0 = 1_000_000.0;
        let samples: Vec<f32> = (0..4800).map(|i| i as f32).collect();
        s.push(t0, &samples);
        // Device presents its first sample 10 ms after t0 → starts at sample 480.
        let mut out = vec![0.0; 480];
        s.render(&mut out, t0 + 10_000.0);
        assert_eq!(out[0], 480.0);
        assert_eq!(out[479], 959.0);
        // Continuous next buffer, slight device jitter (300 µs) is ignored.
        s.render(&mut out, t0 + 20_300.0);
        assert_eq!(out[0], 960.0);
        assert_eq!(s.realigns(), 0);
        // A 5 ms jump re-aligns once.
        s.render(&mut out, t0 + 35_000.0);
        assert_eq!(out[0], 1680.0);
        assert_eq!(s.realigns(), 1);
    }

    #[test]
    fn early_device_gets_silence_then_audio() {
        let mut s = LfeScheduler::new();
        s.push(1_000_000.0, &[1.0; 960]);
        let mut out = vec![9.0; 480];
        s.render(&mut out, 1_000_000.0 - 5_000.0);
        assert!(out[..240].iter().all(|v| *v == 0.0));
        assert!(out[240..].iter().all(|v| *v == 1.0));
    }

    #[test]
    fn discontinuity_restarts_and_buffer_is_bounded() {
        let mut s = LfeScheduler::new();
        s.push(0.0, &[1.0; 480]);
        s.push(1e9, &[2.0; 480]);
        assert_eq!(s.buffered(), 480);
        let mut t = 2e9;
        for _ in 0..300 {
            s.push(t, &[0.5; 480]);
            t += 10_000.0;
        }
        assert!(s.buffered() <= MAX_BUFFER);
        assert_eq!(sample_time_us(100, 48), 1100.0);
    }
}
