//! Capture path for clocked sources (the PipeWire sink): core's `CaptureDriftCorrector`
//! (SPEC §8.7, D13) plus per-block `clock_fault` accounting for the W-2 rule (§8.7, D18).
//! All estimation and resampling is core's; this module only feeds `(frame_pos, mono_ns)`
//! points and PCM, and cuts the output at corrector block boundaries.

use soundshare_core::capture_clock::{
    CaptureClockParams, CaptureClockStatus, CaptureDriftCorrector, BLOCK_FRAMES,
};
use soundshare_core::dsp::Frame6;
use soundshare_core::Result;

use crate::fault::ClockFaultMonitor;

/// A sustained clock fault was detected at the end of a corrector block.
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct ClockFault {
    /// `CaptureClockStatus.ppm` at the firing block.
    pub ppm: f64,
    /// Output frames (= `stream_pos`) produced up to the firing block boundary.
    pub at_stream_pos: u64,
}

/// One epoch of corrected capture.
pub struct CaptureStage {
    corr: CaptureDriftCorrector,
    channels: usize,
    monitor: ClockFaultMonitor,
    scratch_in: Vec<f64>,
    scratch_out: Vec<f64>,
    observed: bool,
    observe_errors: u64,
}

impl CaptureStage {
    /// `channels` = capture channel count (6 for the PipeWire sink, wire order FL FR FC LFE
    /// RL RR = SPEC §12.1 indices 0..5); `anchor_ns` per §8.7.
    pub fn new(channels: usize, anchor_ns: i64) -> Result<Self> {
        Self::with_params(CaptureClockParams::default(), channels, anchor_ns)
    }

    pub fn with_params(
        params: CaptureClockParams,
        channels: usize,
        anchor_ns: i64,
    ) -> Result<Self> {
        Ok(Self {
            corr: CaptureDriftCorrector::new(params, channels, anchor_ns)?,
            channels,
            monitor: ClockFaultMonitor::new(),
            scratch_in: Vec::new(),
            scratch_out: vec![0.0; BLOCK_FRAMES as usize * channels],
            observed: false,
            observe_errors: 0,
        })
    }

    /// `observe(frames_received_before_this_buffer, pw_time.now)` (SPEC §8.7 / §18). An
    /// implausible point is rejected by core (counted, never fatal).
    pub fn observe(&mut self, frame_pos: u64, mono_ns: i64) {
        match self.corr.observe(frame_pos, mono_ns) {
            Ok(()) => self.observed = true,
            Err(_) => self.observe_errors += 1,
        }
    }

    /// At least one accepted `observe()` (STREAM_START may only be sent after it, §8.7).
    pub fn has_observed(&self) -> bool {
        self.observed
    }

    pub fn observe_errors(&self) -> u64 {
        self.observe_errors
    }

    /// Appends interleaved f32 capture frames.
    pub fn push_f32(&mut self, interleaved: &[f32]) -> Result<()> {
        self.scratch_in.clear();
        self.scratch_in
            .extend(interleaved.iter().map(|&v| f64::from(v).clamp(-1.0, 1.0)));
        self.corr.push(&self.scratch_in)
    }

    /// Appends interleaved f64 capture frames.
    pub fn push_f64(&mut self, interleaved: &[f64]) -> Result<()> {
        self.corr.push(interleaved)
    }

    /// Pulls every available corrected 48 kHz frame into `out` (wire order, missing channels
    /// zero). Reads `clock_fault` once per completed corrector block (4800 frames) and feeds the
    /// W-2 monitor; on the firing block, output stops exactly at that block boundary and the
    /// fault is returned.
    pub fn pull(&mut self, out: &mut Vec<Frame6>) -> Option<ClockFault> {
        let ch = self.channels;
        loop {
            let produced = self.corr.frames_out();
            let to_boundary = (BLOCK_FRAMES - produced % BLOCK_FRAMES) as usize;
            let buf = &mut self.scratch_out[..to_boundary * ch];
            let n = self.corr.pull(buf);
            for f in buf[..n * ch].chunks_exact(ch) {
                let mut fr = [0.0; 6];
                for (d, s) in fr.iter_mut().zip(f) {
                    *d = *s;
                }
                out.push(fr);
            }
            if n > 0 && self.corr.frames_out() % BLOCK_FRAMES == 0 {
                let st = self.corr.status();
                if self.monitor.on_block(st.clock_fault) {
                    return Some(ClockFault {
                        ppm: st.ppm,
                        at_stream_pos: self.corr.frames_out(),
                    });
                }
            }
            if n < to_boundary {
                return None;
            }
        }
    }

    pub fn status(&self) -> CaptureClockStatus {
        self.corr.status()
    }
    pub fn frames_out(&self) -> u64 {
        self.corr.frames_out()
    }
    pub fn monitor(&self) -> &ClockFaultMonitor {
        &self.monitor
    }
    /// Scripted-status tests (LCF3) drive the same monitor the corrector path uses.
    #[doc(hidden)]
    pub fn monitor_mut(&mut self) -> &mut ClockFaultMonitor {
        &mut self.monitor
    }
}

#[cfg(test)]
pub(crate) mod sim {
    //! The §8.7 CT harness clock: true capture rate `R = 48000·(1 + d·1e-6)`, `observe` every
    //! 480 input frames with uniform ±300 µs jitter from xorshift64* seeded `0x5353_3531`, a
    //! 1 kHz sine at −1 dBFS of capture time.

    pub struct CtClock {
        pub d_ppm: f64,
        pub t0_ns: i64,
        pub frames: u64,
        rng: u64,
    }

    impl CtClock {
        pub fn new(d_ppm: f64, t0_ns: i64) -> Self {
            Self {
                d_ppm,
                t0_ns,
                frames: 0,
                rng: 0x5353_3531,
            }
        }
        fn uniform(&mut self) -> f64 {
            let mut x = self.rng;
            x ^= x >> 12;
            x ^= x << 25;
            x ^= x >> 27;
            self.rng = x;
            (x.wrapping_mul(0x2545_F491_4F6C_DD1D) >> 11) as f64 * (1.0 / (1u64 << 53) as f64)
        }
        pub fn rate(&self) -> f64 {
            48_000.0 * (1.0 + self.d_ppm * 1e-6)
        }
        /// True capture time of input frame `f`, ns.
        pub fn time_of(&self, f: u64) -> f64 {
            self.t0_ns as f64 + f as f64 / self.rate() * 1e9
        }
        /// Next 480-frame buffer: `(frame_pos, jittered mono_ns, interleaved samples)`.
        pub fn next(&mut self, channels: usize) -> (u64, i64, Vec<f64>) {
            let fp = self.frames;
            let jitter = (self.uniform() * 2.0 - 1.0) * 300_000.0;
            let ts = (self.time_of(fp) + jitter).round() as i64;
            let amp = 10f64.powf(-1.0 / 20.0);
            let mut v = Vec::with_capacity(480 * channels);
            for i in 0..480u64 {
                let t = (self.time_of(fp + i) - self.t0_ns as f64) * 1e-9;
                let s = amp * (2.0 * std::f64::consts::PI * 1000.0 * t).sin();
                for _ in 0..channels {
                    v.push(s);
                }
            }
            self.frames += 480;
            (fp, ts, v)
        }
    }
}

#[cfg(test)]
mod tests {
    use super::sim::CtClock;
    use super::*;

    fn run(d_ppm: f64, seconds: u64, channels: usize) -> (Option<ClockFault>, u64, u64) {
        let t0 = 1_000_000_000_000i64;
        let mut clk = CtClock::new(d_ppm, t0);
        let mut st = CaptureStage::new(channels, t0).unwrap();
        let mut out = Vec::new();
        let mut fault = None;
        let mut fires = 0;
        let buffers = seconds * 100;
        for _ in 0..buffers {
            let (fp, ts, v) = clk.next(channels);
            st.observe(fp, ts);
            st.push_f64(&v).unwrap();
            if let Some(f) = st.pull(&mut out) {
                fires += 1;
                fault = Some(f);
                break;
            }
            out.clear();
        }
        (fault, fires, st.monitor().blocks())
    }

    #[test]
    fn lcf2_d_plus_200_120s_never_fires() {
        // SPEC §18 LCF2 (corrector level, mono to keep the debug-build runtime short; the
        // engine-level path is covered by the LCF1 integration test).
        let (fault, fires, blocks) = run(200.0, 120, 1);
        assert!(fault.is_none());
        assert_eq!(fires, 0);
        assert!(blocks >= 1190, "blocks={blocks}");
    }

    #[test]
    fn d_plus_1500_fires_once_after_100_fault_blocks() {
        let (fault, fires, blocks) = run(1500.0, 30, 1);
        let f = fault.expect("must fire");
        assert_eq!(fires, 1);
        assert!(f.ppm >= 1000.0, "ppm {}", f.ppm);
        assert_eq!(f.at_stream_pos % BLOCK_FRAMES, 0);
        // The fit spans 1 s after ~1 s, then 100 faulted blocks: the stop is near 11 s.
        assert!((100..=140).contains(&blocks), "fired at block {blocks}");
    }
}
