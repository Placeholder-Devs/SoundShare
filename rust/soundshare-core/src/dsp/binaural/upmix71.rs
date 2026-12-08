//! Stereo-to-7.1 upmixer with unity directional energy preservation,
//! 140 Hz LR4 LFE extraction (`biquad::Lr4`), Schroeder all-pass decorrelation,
//! and 10-14 ms Haas precedence delays.

use crate::dsp::biquad::Lr4;

use super::layout71::Speaker71;

const LFE_CROSSOVER_HZ: f64 = 140.0;
const ALLPASS_COEFF: f32 = 0.55;

#[derive(Debug, Clone)]
struct AllPassFilter {
    buffer: Vec<f32>,
    pos: usize,
    g: f32,
}

impl AllPassFilter {
    fn new(delay_samples: usize, g: f32) -> Self {
        Self {
            buffer: vec![0.0; delay_samples.max(1)],
            pos: 0,
            g,
        }
    }

    #[inline]
    fn process(&mut self, input: f32) -> f32 {
        let len = self.buffer.len();
        let delayed = self.buffer.get(self.pos).copied().unwrap_or(0.0);
        let v = input + self.g * delayed;
        let y = delayed - self.g * v;
        if let Some(slot) = self.buffer.get_mut(self.pos) {
            *slot = v;
        }
        self.pos += 1;
        if self.pos >= len {
            self.pos = 0;
        }
        y
    }

    fn reset(&mut self) {
        self.buffer.fill(0.0);
        self.pos = 0;
    }
}

#[derive(Debug, Clone)]
struct DelayLine {
    buffer: Vec<f32>,
    pos: usize,
}

impl DelayLine {
    fn new(delay_samples: usize) -> Self {
        Self {
            buffer: vec![0.0; delay_samples.max(1)],
            pos: 0,
        }
    }

    #[inline]
    fn process(&mut self, input: f32) -> f32 {
        let len = self.buffer.len();
        let out = self.buffer.get(self.pos).copied().unwrap_or(0.0);
        if let Some(slot) = self.buffer.get_mut(self.pos) {
            *slot = input;
        }
        self.pos += 1;
        if self.pos >= len {
            self.pos = 0;
        }
        out
    }

    fn reset(&mut self) {
        self.buffer.fill(0.0);
        self.pos = 0;
    }
}

/// Converts stereo (L/R) into 7.1 planar buffers (`FL, FR, FC, LFE, BL, BR, SL, SR`)
/// preserving directional energy (`g_front^2 + 2 * g_surround^2 = 1`, `g_center = 2 * g_surround`).
#[derive(Debug, Clone)]
pub struct StereoUpmixer {
    g_front: f32,
    g_surround: f32,
    g_center: f32,
    lfe_filter: Lr4,
    side_ap1: AllPassFilter,
    side_ap2: AllPassFilter,
    back_ap1: AllPassFilter,
    back_ap2: AllPassFilter,
    delay_sl: DelayLine,
    delay_sr: DelayLine,
    delay_bl: DelayLine,
    delay_br: DelayLine,
}

impl StereoUpmixer {
    pub fn new(sample_rate: u32) -> Self {
        let sr = sample_rate.max(1) as usize;
        let sr_f = f64::from(sample_rate.max(1));
        let scale = |num: usize| -> usize { ((sr * num) / 48_000).max(1) };
        let ms_delay = |sec: f64| -> usize { (sr_f * sec).round().max(1.0) as usize };

        Self {
            g_front: 0.60_f64.sqrt() as f32,
            g_surround: 0.20_f64.sqrt() as f32,
            g_center: 0.80_f64.sqrt() as f32,
            lfe_filter: Lr4::lowpass(LFE_CROSSOVER_HZ, sr_f),
            side_ap1: AllPassFilter::new(scale(23), ALLPASS_COEFF),
            side_ap2: AllPassFilter::new(scale(37), ALLPASS_COEFF),
            back_ap1: AllPassFilter::new(scale(29), ALLPASS_COEFF),
            back_ap2: AllPassFilter::new(scale(43), ALLPASS_COEFF),
            delay_sl: DelayLine::new(ms_delay(0.010)),
            delay_sr: DelayLine::new(ms_delay(0.011)),
            delay_bl: DelayLine::new(ms_delay(0.013)),
            delay_br: DelayLine::new(ms_delay(0.014)),
        }
    }

    /// Upmixes `len` stereo samples into 8 planar 7.1 output slices (`Speaker71` order).
    /// Zero heap allocations.
    pub fn process_block(&mut self, in_left: &[f32], in_right: &[f32], out_8ch: &mut [Vec<f32>; 8], len: usize) {
        let n = len
            .min(in_left.len())
            .min(in_right.len())
            .min(out_8ch[0].len())
            .min(out_8ch[1].len())
            .min(out_8ch[2].len())
            .min(out_8ch[3].len())
            .min(out_8ch[4].len())
            .min(out_8ch[5].len())
            .min(out_8ch[6].len())
            .min(out_8ch[7].len());

        for i in 0..n {
            let l = in_left[i];
            let r = in_right[i];
            let mid = 0.5 * (l + r);
            let side = 0.5 * (l - r);

            let side_dec = self.side_ap2.process(self.side_ap1.process(side));
            let back_dec = self.back_ap2.process(self.back_ap1.process(side));

            out_8ch[Speaker71::Fl.index()][i] = self.g_front * l;
            out_8ch[Speaker71::Fr.index()][i] = self.g_front * r;
            out_8ch[Speaker71::Fc.index()][i] = self.g_center * mid;
            out_8ch[Speaker71::Lfe.index()][i] = self.lfe_filter.process(f64::from(mid)) as f32;
            out_8ch[Speaker71::Sl.index()][i] = self.g_surround * self.delay_sl.process(side_dec);
            out_8ch[Speaker71::Sr.index()][i] = -self.g_surround * self.delay_sr.process(side_dec);
            out_8ch[Speaker71::Bl.index()][i] = self.g_surround * self.delay_bl.process(back_dec);
            out_8ch[Speaker71::Br.index()][i] = -self.g_surround * self.delay_br.process(back_dec);
        }
    }

    pub fn reset(&mut self) {
        self.lfe_filter.reset();
        self.side_ap1.reset();
        self.side_ap2.reset();
        self.back_ap1.reset();
        self.back_ap2.reset();
        self.delay_sl.reset();
        self.delay_sr.reset();
        self.delay_bl.reset();
        self.delay_br.reset();
    }
}
