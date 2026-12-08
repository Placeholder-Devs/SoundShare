//! Uniform Partitioned Overlap-Add (UPOLA) 7.1 binaural convolver powered by `rustfft`.
//!
//! Offloads FFT filter partitioning to [`prepare_hrir_pack`] (off the audio thread) so that
//! [`PartitionedConvolver::install_prepared`] and [`PartitionedConvolver::process_block`] perform
//! zero heap allocations.

use std::sync::Arc;

use rustfft::{num_complex::Complex, Fft, FftPlanner};

use super::hrir::HrirPack;
use super::layout71::{BLOCK_SIZE, DIRECTIONAL_COUNT, Speaker71};

/// Default pre-allocated partition capacity (64 * 256 = 16,384 taps @ 48 kHz ≈ 341 ms).
pub const DEFAULT_MAX_PARTITIONS: usize = 64;
/// Spectral bands accumulated per directional speaker (`LOW_MID, VOCAL_MID, PRESENCE, AIR_FX`).
pub const BAND_COUNT: usize = 4;

#[derive(Debug)]
struct PreparedHrirInner {
    pack: HrirPack,
    block_size: usize,
    fft_size: usize,
    partitions: usize,
    filter_left: [Vec<Complex<f32>>; DIRECTIONAL_COUNT],
    filter_right: [Vec<Complex<f32>>; DIRECTIONAL_COUNT],
}

/// Pre-transformed frequency-domain HRIR filter partitions built off the audio render thread.
#[derive(Debug, Clone)]
pub struct PreparedHrir {
    inner: Arc<PreparedHrirInner>,
}

impl PreparedHrir {
    /// Returns the source HRIR pack metadata & time-domain taps.
    pub fn pack_meta(&self) -> &HrirPack {
        &self.inner.pack
    }

    #[inline]
    pub fn block_size(&self) -> usize {
        self.inner.block_size
    }

    #[inline]
    pub fn partitions(&self) -> usize {
        self.inner.partitions
    }
}

/// Pre-partitions and FFT-transforms all 14 directional filters in `pack` off the render thread.
pub fn prepare_hrir_pack(pack: &HrirPack, block_size: usize) -> PreparedHrir {
    let block_size = block_size.max(1);
    let fft_size = (block_size * 2).next_power_of_two();
    let n_bins = fft_size / 2 + 1;

    let max_len = pack
        .left_filters
        .iter()
        .chain(pack.right_filters.iter())
        .map(Vec::len)
        .max()
        .unwrap_or(0);
    let partitions = if max_len == 0 {
        0
    } else {
        max_len.div_ceil(block_size)
    };

    let mut planner = FftPlanner::<f32>::new();
    let fft = planner.plan_fft_forward(fft_size);
    let mut scratch = vec![Complex::default(); fft.get_inplace_scratch_len()];
    let mut time_buf = vec![Complex::default(); fft_size];

    let mut filter_left: [Vec<Complex<f32>>; DIRECTIONAL_COUNT] = Default::default();
    let mut filter_right: [Vec<Complex<f32>>; DIRECTIONAL_COUNT] = Default::default();

    for c in 0..DIRECTIONAL_COUNT {
        let mut fl = vec![Complex::default(); partitions * n_bins];
        let mut fr = vec![Complex::default(); partitions * n_bins];
        let ir_l = &pack.left_filters[c];
        let ir_r = &pack.right_filters[c];

        for p in 0..partitions {
            partition_into(ir_l, p, block_size, n_bins, &*fft, &mut time_buf, &mut scratch, &mut fl);
            partition_into(ir_r, p, block_size, n_bins, &*fft, &mut time_buf, &mut scratch, &mut fr);
        }

        filter_left[c] = fl;
        filter_right[c] = fr;
    }

    PreparedHrir {
        inner: Arc::new(PreparedHrirInner {
            pack: pack.clone(),
            block_size,
            fft_size,
            partitions,
            filter_left,
            filter_right,
        }),
    }
}

#[allow(clippy::too_many_arguments)]
fn partition_into(
    ir: &[f32],
    partition_idx: usize,
    block_size: usize,
    n_bins: usize,
    fft: &dyn Fft<f32>,
    time_buf: &mut [Complex<f32>],
    scratch: &mut [Complex<f32>],
    dst: &mut [Complex<f32>],
) {
    let start = partition_idx * block_size;
    if start >= ir.len() {
        return;
    }
    let copy_len = block_size.min(ir.len() - start);
    time_buf.fill(Complex::default());
    for (dst_c, &tap) in time_buf.iter_mut().zip(&ir[start..start + copy_len]) {
        dst_c.re = tap;
    }
    fft.process_with_scratch(time_buf, scratch);

    let dst_start = partition_idx * n_bins;
    if let (Some(out_slice), Some(spec_slice)) = (
        dst.get_mut(dst_start..dst_start + n_bins),
        time_buf.get(..n_bins),
    ) {
        out_slice.copy_from_slice(spec_slice);
    }
}

/// Real-time 7.1 UPOLA binaural convolver.
pub struct PartitionedConvolver {
    block_size: usize,
    fft_size: usize,
    half_bins: usize,
    n_bins: usize,
    capacity: usize,
    fft_forward: Arc<dyn Fft<f32>>,
    fft_inverse: Arc<dyn Fft<f32>>,
    fft_scratch: Vec<Complex<f32>>,
    prepared: Option<PreparedHrir>,
    fdl: [Vec<Complex<f32>>; DIRECTIONAL_COUNT],
    fdl_head: usize,
    overlap_left: Vec<f32>,
    overlap_right: Vec<f32>,
    time_scratch: Vec<Complex<f32>>,
    acc_left: Vec<Complex<f32>>,
    acc_right: Vec<Complex<f32>>,
    band_energy_matrix: [f32; DIRECTIONAL_COUNT * BAND_COUNT],
}

impl PartitionedConvolver {
    pub fn new(block_size: usize, initial_max_partitions: usize) -> Self {
        let block_size = block_size.max(1);
        let fft_size = (block_size * 2).next_power_of_two();
        let half_bins = fft_size / 2;
        let n_bins = half_bins + 1;
        let capacity = initial_max_partitions.max(1);

        let mut planner = FftPlanner::<f32>::new();
        let fft_forward = planner.plan_fft_forward(fft_size);
        let fft_inverse = planner.plan_fft_inverse(fft_size);
        let scratch_len = fft_forward
            .get_inplace_scratch_len()
            .max(fft_inverse.get_inplace_scratch_len());

        let fdl = core::array::from_fn(|_| vec![Complex::default(); capacity * n_bins]);

        Self {
            block_size,
            fft_size,
            half_bins,
            n_bins,
            capacity,
            fft_forward,
            fft_inverse,
            fft_scratch: vec![Complex::default(); scratch_len],
            prepared: None,
            fdl,
            fdl_head: 0,
            overlap_left: vec![0.0; block_size],
            overlap_right: vec![0.0; block_size],
            time_scratch: vec![Complex::default(); fft_size],
            acc_left: vec![Complex::default(); fft_size],
            acc_right: vec![Complex::default(); fft_size],
            band_energy_matrix: [0.0; DIRECTIONAL_COUNT * BAND_COUNT],
        }
    }

    pub fn with_default_capacity() -> Self {
        Self::new(BLOCK_SIZE, DEFAULT_MAX_PARTITIONS)
    }

    #[inline]
    pub fn block_size(&self) -> usize {
        self.block_size
    }

    #[inline]
    pub fn fft_size(&self) -> usize {
        self.fft_size
    }

    #[inline]
    pub fn active_partitions(&self) -> usize {
        self.prepared.as_ref().map_or(0, PreparedHrir::partitions)
    }

    #[inline]
    pub fn has_pack(&self) -> bool {
        self.prepared.is_some()
    }

    #[inline]
    pub fn prepared(&self) -> Option<&PreparedHrir> {
        self.prepared.as_ref()
    }

    #[inline]
    pub fn band_energy_matrix(&self) -> &[f32; DIRECTIONAL_COUNT * BAND_COUNT] {
        &self.band_energy_matrix
    }

    /// Installs a pre-transformed [`PreparedHrir`] without heap allocations when `partitions <= capacity`.
    pub fn install_prepared(&mut self, prepared: PreparedHrir) {
        let req_parts = prepared.partitions();
        if req_parts > self.capacity {
            let mut new_cap = self.capacity;
            while new_cap < req_parts {
                new_cap = new_cap.saturating_mul(2).max(1);
            }
            self.capacity = new_cap;
            for ch_fdl in &mut self.fdl {
                ch_fdl.resize(new_cap * self.n_bins, Complex::default());
            }
        }
        self.prepared = Some(prepared);
        self.reset_state();
    }

    /// Clears FDL history and overlap-add tail buffers without allocations.
    pub fn reset_state(&mut self) {
        for ch_fdl in &mut self.fdl {
            ch_fdl.fill(Complex::default());
        }
        self.fdl_head = 0;
        self.overlap_left.fill(0.0);
        self.overlap_right.fill(0.0);
        self.band_energy_matrix.fill(0.0);
    }

    /// Convolves one block of up to `block_size` samples from 8-channel `inputs_8ch`
    /// scaled by `channel_gains` (ordered as `Speaker71::DIRECTIONAL`) into `out_left` / `out_right`.
    /// Performs zero heap allocations.
    pub fn process_block(
        &mut self,
        inputs_8ch: [&[f32]; 8],
        channel_gains: &[f32; DIRECTIONAL_COUNT],
        out_left: &mut [f32],
        out_right: &mut [f32],
    ) {
        let frame_count = out_left.len().min(out_right.len()).min(self.block_size);
        if frame_count == 0 {
            return;
        }

        let Some(prepared) = self.prepared.as_ref() else {
            out_left[..frame_count].fill(0.0);
            out_right[..frame_count].fill(0.0);
            self.band_energy_matrix.fill(0.0);
            return;
        };

        let parts = prepared.partitions();
        if parts == 0 || prepared.inner.fft_size != self.fft_size {
            out_left[..frame_count].fill(0.0);
            out_right[..frame_count].fill(0.0);
            self.band_energy_matrix.fill(0.0);
            return;
        }

        self.acc_left.fill(Complex::default());
        self.acc_right.fill(Complex::default());

        let n_bins = self.n_bins;
        let head_offset = self.fdl_head * n_bins;
        let cap = self.capacity;
        let active_parts = parts.min(cap);

        for (c, speaker) in Speaker71::DIRECTIONAL.iter().enumerate() {
            let ch_idx = speaker.index();
            let gain = channel_gains[c];
            let src = inputs_8ch[ch_idx];

            self.time_scratch.fill(Complex::default());
            if gain != 0.0 {
                let limit = frame_count.min(src.len());
                for (dst, &s) in self.time_scratch[..limit].iter_mut().zip(&src[..limit]) {
                    dst.re = s * gain;
                }
            }

            self.fft_forward
                .process_with_scratch(&mut self.time_scratch, &mut self.fft_scratch);
            accumulate_band_energies(
                &self.time_scratch,
                self.half_bins,
                c,
                &mut self.band_energy_matrix,
            );

            if let (Some(fdl_slot), Some(spec)) = (
                self.fdl[c].get_mut(head_offset..head_offset + n_bins),
                self.time_scratch.get(..n_bins),
            ) {
                fdl_slot.copy_from_slice(spec);
            }

            let ch_fdl = &self.fdl[c];
            let filt_l = &prepared.inner.filter_left[c];
            let filt_r = &prepared.inner.filter_right[c];

            for p in 0..active_parts {
                let slot = (self.fdl_head + cap - p) % cap;
                let x_base = slot * n_bins;
                let h_base = p * n_bins;

                let x_slice = ch_fdl.get(x_base..x_base + n_bins).unwrap_or(&[]);
                let hl_slice = filt_l.get(h_base..h_base + n_bins).unwrap_or(&[]);
                let hr_slice = filt_r.get(h_base..h_base + n_bins).unwrap_or(&[]);

                for ((((&x, &hl), &hr), acc_l), acc_r) in x_slice
                    .iter()
                    .zip(hl_slice.iter())
                    .zip(hr_slice.iter())
                    .zip(self.acc_left[..n_bins].iter_mut())
                    .zip(self.acc_right[..n_bins].iter_mut())
                {
                    *acc_l += x * hl;
                    *acc_r += x * hr;
                }
            }
        }

        // Reconstruct conjugate-symmetric upper half before 2 inverse FFTs.
        self.acc_left[0].im = 0.0;
        self.acc_right[0].im = 0.0;
        if self.half_bins < self.fft_size {
            self.acc_left[self.half_bins].im = 0.0;
            self.acc_right[self.half_bins].im = 0.0;
        }
        for k in 1..self.half_bins {
            let mirror = self.fft_size - k;
            self.acc_left[mirror] = self.acc_left[k].conj();
            self.acc_right[mirror] = self.acc_right[k].conj();
        }

        self.fft_inverse
            .process_with_scratch(&mut self.acc_left, &mut self.fft_scratch);
        self.fft_inverse
            .process_with_scratch(&mut self.acc_right, &mut self.fft_scratch);

        let inv_n = 1.0 / (self.fft_size as f32);
        for i in 0..frame_count {
            out_left[i] = self.acc_left[i].re * inv_n + self.overlap_left[i];
            out_right[i] = self.acc_right[i].re * inv_n + self.overlap_right[i];
        }
        for i in 0..self.block_size {
            self.overlap_left[i] = self.acc_left[self.block_size + i].re * inv_n;
            self.overlap_right[i] = self.acc_right[self.block_size + i].re * inv_n;
        }

        self.fdl_head = (self.fdl_head + 1) % cap;
    }
}

fn accumulate_band_energies(
    time_scratch: &[Complex<f32>],
    half_bins: usize,
    speaker_idx: usize,
    band_energy_matrix: &mut [f32; DIRECTIONAL_COUNT * BAND_COUNT],
) {
    let sum_range = |lo: usize, hi: usize| -> f32 {
        let end = hi.min(half_bins);
        if lo > end {
            return 0.0;
        }
        time_scratch[lo..=end].iter().map(Complex::norm_sqr).sum()
    };

    let row = speaker_idx * BAND_COUNT;
    if let Some(slice) = band_energy_matrix.get_mut(row..row + BAND_COUNT) {
        slice[0] = sum_range(1, 3);
        slice[1] = sum_range(4, 26);
        slice[2] = sum_range(27, 69);
        slice[3] = sum_range(70, 171);
    }
}
