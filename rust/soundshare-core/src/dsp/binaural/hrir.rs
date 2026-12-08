//! HRIR WAV parser, HeSuVi 14/7/2-ch layout detection, `SincTable` 48 kHz resampling,
//! silence trimming, and loudness normalization.

use std::sync::Arc;

use crate::resampler::{Resampler, SincTable};

use super::layout71::{DIRECTIONAL_COUNT, HeSuViRightOrder, HrirChannelLayout, SAMPLE_RATE_48K};

const WAVE_FORMAT_PCM: u16 = 0x0001;
const WAVE_FORMAT_IEEE_FLOAT: u16 = 0x0003;
const WAVE_FORMAT_EXTENSIBLE: u16 = 0xFFFE;

const MAX_DURATION_SECONDS: f64 = 2.0;
const MAX_CHANNELS: usize = 32;
const MIN_IMPULSE_LENGTH: usize = 64;
const MAX_IMPULSE_LENGTH: usize = 8192;
const SILENCE_THRESHOLD: f32 = 3.162_277_7e-5; // -90 dBFS

/// Decoded, resampled (48 kHz), trimmed, and loudness-normalized HRIR filter set.
///
/// Filter arrays are indexed in directional order `0..7`: `[FL, FR, FC, BL, BR, SL, SR]`.
#[derive(Debug, Clone)]
pub struct HrirPack {
    pub id: String,
    pub name: String,
    pub sample_rate: u32,
    pub original_sample_rate: u32,
    pub layout: HrirChannelLayout,
    pub impulse_length: usize,
    pub left_filters: [Vec<f32>; DIRECTIONAL_COUNT],
    pub right_filters: [Vec<f32>; DIRECTIONAL_COUNT],
}

struct DecodedWav {
    channels: Vec<Vec<f32>>,
    sample_rate: u32,
}

/// Parses raw RIFF/WAVE bytes into a normalized 48 kHz [`HrirPack`].
pub fn parse_hrir_wav_bytes(
    bytes: &[u8],
    id: &str,
    name: &str,
    order: HeSuViRightOrder,
) -> Result<HrirPack, String> {
    let wav = read_wav(bytes)?;
    let ch_count = wav.channels.len();
    let layout = match ch_count {
        14 => HrirChannelLayout::HeSuVi14,
        7 => HrirChannelLayout::HeSuVi7Symmetric,
        2 => HrirChannelLayout::Stereo2,
        _ => {
            return Err(format!(
                "Unsupported HRIR channel count {ch_count}; expected 2, 7, or 14 channels"
            ));
        }
    };

    let (raw_left, raw_right) = match layout {
        HrirChannelLayout::HeSuVi14 => map_hesuvi_14(&wav.channels, order)?,
        HrirChannelLayout::HeSuVi7Symmetric => map_hesuvi_7_symmetric(&wav.channels)?,
        HrirChannelLayout::Stereo2 => map_stereo_2ch(&wav.channels)?,
    };

    let mut resampled_left: [Vec<f32>; DIRECTIONAL_COUNT] = Default::default();
    let mut resampled_right: [Vec<f32>; DIRECTIONAL_COUNT] = Default::default();
    for d in 0..DIRECTIONAL_COUNT {
        if wav.sample_rate == SAMPLE_RATE_48K {
            resampled_left[d] = raw_left[d].clone();
            resampled_right[d] = raw_right[d].clone();
        } else {
            resampled_left[d] = resample_hrir_channel(&raw_left[d], wav.sample_rate, SAMPLE_RATE_48K);
            resampled_right[d] =
                resample_hrir_channel(&raw_right[d], wav.sample_rate, SAMPLE_RATE_48K);
        }
    }

    let trimmed_length = compute_trimmed_length(&resampled_left, &resampled_right)?;
    let mut final_left: [Vec<f32>; DIRECTIONAL_COUNT] = Default::default();
    let mut final_right: [Vec<f32>; DIRECTIONAL_COUNT] = Default::default();
    for d in 0..DIRECTIONAL_COUNT {
        final_left[d] = resize_filter(&resampled_left[d], trimmed_length);
        final_right[d] = resize_filter(&resampled_right[d], trimmed_length);
    }

    normalize_loudness_in_place(&mut final_left, &mut final_right)?;

    Ok(HrirPack {
        id: id.to_owned(),
        name: name.to_owned(),
        sample_rate: SAMPLE_RATE_48K,
        original_sample_rate: wav.sample_rate,
        layout,
        impulse_length: trimmed_length,
        left_filters: final_left,
        right_filters: final_right,
    })
}

fn read_wav(bytes: &[u8]) -> Result<DecodedWav, String> {
    if bytes.len() < 12 {
        return Err(format!(
            "Input too small ({} bytes) to be a valid RIFF/WAVE file",
            bytes.len()
        ));
    }
    if bytes.get(0..4) != Some(b"RIFF") || bytes.get(8..12) != Some(b"WAVE") {
        return Err("Invalid container header; expected 'RIFF'/'WAVE'".to_owned());
    }

    let mut fmt: Option<FmtHeader> = None;
    let mut data_slice: Option<&[u8]> = None;

    let mut offset: usize = 12;
    while offset + 8 <= bytes.len() {
        let chunk_id = bytes.get(offset..offset + 4).unwrap_or(&[]);
        let chunk_size = read_u32_le(bytes, offset + 4)? as usize;
        let payload_offset = offset + 8;
        let payload_end = payload_offset
            .checked_add(chunk_size)
            .ok_or_else(|| "WAV chunk size overflow".to_owned())?;
        if payload_end > bytes.len() {
            return Err(format!(
                "Truncated or invalid chunk (size={chunk_size} at offset={offset})"
            ));
        }

        if chunk_id == b"fmt " && fmt.is_none() {
            let chunk_bytes = bytes
                .get(payload_offset..payload_end)
                .ok_or_else(|| "Invalid fmt slice".to_owned())?;
            fmt = Some(parse_fmt_chunk(chunk_bytes)?);
        } else if chunk_id == b"data" && data_slice.is_none() {
            data_slice = bytes.get(payload_offset..payload_end);
        }

        let padded_size = chunk_size + (chunk_size & 1);
        offset = match payload_offset.checked_add(padded_size) {
            Some(next) if next <= bytes.len() => next,
            _ => bytes.len(),
        };
    }

    let header = fmt.ok_or_else(|| "WAV file is missing required 'fmt ' chunk".to_owned())?;
    let data = data_slice.ok_or_else(|| "WAV file is missing required 'data' chunk".to_owned())?;
    if data.is_empty() {
        return Err("WAV file has no audio data frames".to_owned());
    }
    let block_align = usize::from(header.block_align);
    if block_align == 0 || data.len() % block_align != 0 {
        return Err(format!(
            "WAV data size ({}) is not aligned to blockAlign ({})",
            data.len(),
            block_align
        ));
    }

    let frame_count = data.len() / block_align;
    if frame_count == 0 {
        return Err("WAV file contains zero frames".to_owned());
    }
    let duration_sec = frame_count as f64 / f64::from(header.sample_rate);
    if duration_sec > MAX_DURATION_SECONDS {
        return Err(format!(
            "WAV duration ({duration_sec:.3} s) exceeds limit ({MAX_DURATION_SECONDS:.3} s)"
        ));
    }

    let channels = decode_samples(data, frame_count, &header)?;
    Ok(DecodedWav {
        channels,
        sample_rate: header.sample_rate,
    })
}

struct FmtHeader {
    effective_format_tag: u16,
    channel_count: usize,
    sample_rate: u32,
    block_align: u16,
    bits_per_sample: u16,
}

fn parse_fmt_chunk(chunk: &[u8]) -> Result<FmtHeader, String> {
    if chunk.len() < 16 {
        return Err(format!(
            "'fmt ' chunk too small ({} bytes, minimum 16)",
            chunk.len()
        ));
    }

    let format_tag = read_u16_le(chunk, 0)?;
    let channel_count = usize::from(read_u16_le(chunk, 2)?);
    let sample_rate = read_u32_le(chunk, 4)?;
    let block_align = read_u16_le(chunk, 12)?;
    let bits_per_sample = read_u16_le(chunk, 14)?;

    if channel_count == 0 {
        return Err("Invalid channel count: 0".to_owned());
    }
    if channel_count > MAX_CHANNELS {
        return Err(format!(
            "Channel count ({channel_count}) exceeds limit ({MAX_CHANNELS})"
        ));
    }
    if sample_rate == 0 || sample_rate > 384_000 {
        return Err(format!("Invalid sample rate: {sample_rate}"));
    }

    let effective_format_tag = if format_tag == WAVE_FORMAT_EXTENSIBLE {
        if chunk.len() < 40 {
            return Err(format!(
                "WAVE_FORMAT_EXTENSIBLE requires at least 40-byte 'fmt ' chunk (found {})",
                chunk.len()
            ));
        }
        let cb_size = read_u16_le(chunk, 16)?;
        if cb_size < 22 {
            return Err(format!(
                "WAVE_FORMAT_EXTENSIBLE requires cbSize >= 22 (found {cb_size})"
            ));
        }
        let raw_valid_bits = read_u16_le(chunk, 18)?;
        let valid_bits = if raw_valid_bits == 0 {
            bits_per_sample
        } else {
            raw_valid_bits
        };
        if valid_bits == 0 || valid_bits > bits_per_sample {
            return Err(format!(
                "Invalid wValidBitsPerSample={valid_bits} for bitsPerSample={bits_per_sample}"
            ));
        }
        let sub_format_code = read_u32_le(chunk, 24)?;
        if sub_format_code == u32::from(WAVE_FORMAT_PCM) {
            WAVE_FORMAT_PCM
        } else if sub_format_code == u32::from(WAVE_FORMAT_IEEE_FLOAT) {
            WAVE_FORMAT_IEEE_FLOAT
        } else {
            return Err(format!(
                "Unsupported WAVE_FORMAT_EXTENSIBLE SubFormat tag: 0x{sub_format_code:x}"
            ));
        }
    } else {
        format_tag
    };

    let supported = match effective_format_tag {
        WAVE_FORMAT_PCM => matches!(bits_per_sample, 16 | 24 | 32),
        WAVE_FORMAT_IEEE_FLOAT => bits_per_sample == 32,
        _ => false,
    };
    if !supported {
        return Err(format!(
            "Unsupported WAV format (tag=0x{format_tag:x}, effective=0x{effective_format_tag:x}, bits={bits_per_sample})"
        ));
    }

    let min_block_align = channel_count * usize::from(bits_per_sample / 8);
    if usize::from(block_align) < min_block_align {
        return Err(format!(
            "Invalid blockAlign={block_align} (expected >= {min_block_align})"
        ));
    }

    Ok(FmtHeader {
        effective_format_tag,
        channel_count,
        sample_rate,
        block_align,
        bits_per_sample,
    })
}

fn decode_samples(
    data: &[u8],
    frame_count: usize,
    header: &FmtHeader,
) -> Result<Vec<Vec<f32>>, String> {
    let mut channels = vec![vec![0.0_f32; frame_count]; header.channel_count];
    let bytes_per_sample = usize::from(header.bits_per_sample / 8);
    let extra_padding = usize::from(header.block_align) - header.channel_count * bytes_per_sample;
    let mut pos = 0usize;

    for frame in 0..frame_count {
        for (ch, ch_buf) in channels.iter_mut().enumerate() {
            let sample = match (header.effective_format_tag, header.bits_per_sample) {
                (WAVE_FORMAT_PCM, 16) => f32::from(read_i16_le(data, pos)?) / 32768.0,
                (WAVE_FORMAT_PCM, 24) => (read_i24_le(data, pos)? as f32) / 8_388_608.0,
                (WAVE_FORMAT_PCM, 32) => (f64::from(read_i32_le(data, pos)?) / 2_147_483_648.0) as f32,
                (WAVE_FORMAT_IEEE_FLOAT, 32) => f32::from_bits(read_u32_le(data, pos)?),
                _ => return Err("Unsupported sample format".to_owned()),
            };
            if !sample.is_finite() {
                return Err(format!(
                    "Non-finite audio sample at frame={frame}, channel={ch}"
                ));
            }
            if let Some(dst) = ch_buf.get_mut(frame) {
                *dst = sample;
            }
            pos += bytes_per_sample;
        }
        pos += extra_padding;
    }

    Ok(channels)
}

type SplitFilters = ([Vec<f32>; DIRECTIONAL_COUNT], [Vec<f32>; DIRECTIONAL_COUNT]);

fn map_hesuvi_14(ch: &[Vec<f32>], order: HeSuViRightOrder) -> Result<SplitFilters, String> {
    if ch.len() < 14 {
        return Err("Expected 14 channels for HeSuVi14".to_owned());
    }
    let resolved = match order {
        HeSuViRightOrder::Auto => detect_right_order(ch),
        other => other,
    };

    let mut left: [Vec<f32>; DIRECTIONAL_COUNT] = Default::default();
    let mut right: [Vec<f32>; DIRECTIONAL_COUNT] = Default::default();

    // Directional indices: 0=FL, 1=FR, 2=FC, 3=BL, 4=BR, 5=SL, 6=SR
    left[0] = ch[0].clone();
    right[0] = ch[1].clone();
    left[5] = ch[2].clone();
    right[5] = ch[3].clone();
    left[3] = ch[4].clone();
    right[3] = ch[5].clone();

    match resolved {
        HeSuViRightOrder::Split7_7 => {
            left[2] = ch[6].clone();
            right[1] = ch[7].clone();
            left[1] = ch[8].clone();
            right[6] = ch[9].clone();
            left[6] = ch[10].clone();
            right[4] = ch[11].clone();
            left[4] = ch[12].clone();
            right[2] = ch[13].clone();
        }
        HeSuViRightOrder::LeftFirst => {
            left[2] = ch[6].clone();
            right[2] = ch[7].clone();
            left[1] = ch[8].clone();
            right[1] = ch[9].clone();
            left[6] = ch[10].clone();
            right[6] = ch[11].clone();
            left[4] = ch[12].clone();
            right[4] = ch[13].clone();
        }
        HeSuViRightOrder::IpsilateralFirst | HeSuViRightOrder::Auto => {
            left[2] = ch[6].clone();
            right[2] = ch[7].clone();
            right[1] = ch[8].clone();
            left[1] = ch[9].clone();
            right[6] = ch[10].clone();
            left[6] = ch[11].clone();
            right[4] = ch[12].clone();
            left[4] = ch[13].clone();
        }
    }

    Ok((left, right))
}

fn detect_right_order(ch: &[Vec<f32>]) -> HeSuViRightOrder {
    let mut e = [0.0_f64; 14];
    for (slot, c) in e.iter_mut().zip(ch.iter()) {
        *slot = energy_of(c);
    }

    let left_pairs_strong = e[0] > e[1] * 2.0 && e[2] > e[3] * 2.0 && e[4] > e[5] * 2.0;
    let split_right_pairs_strong = e[7] > e[8] * 2.0 && e[9] > e[10] * 2.0 && e[11] > e[12] * 2.0;
    let center_matches_13 = e[13] > 0.0 && (0.5..=2.0).contains(&(e[6] / e[13]));

    if left_pairs_strong && split_right_pairs_strong && center_matches_13 && e[7] > e[6] * 1.5 {
        return HeSuViRightOrder::Split7_7;
    }

    let left_speakers_left_dominant = e[0] > e[1] && e[2] > e[3] && e[4] > e[5];
    let right_pairs_odd_dominant = e[9] > e[8] * 2.0 && e[11] > e[10] * 2.0 && e[13] > e[12] * 2.0;

    if left_speakers_left_dominant && right_pairs_odd_dominant {
        HeSuViRightOrder::LeftFirst
    } else {
        HeSuViRightOrder::IpsilateralFirst
    }
}

fn map_hesuvi_7_symmetric(ch: &[Vec<f32>]) -> Result<SplitFilters, String> {
    if ch.len() < 7 {
        return Err("Expected 7 channels for HeSuVi7Symmetric".to_owned());
    }
    let mut left: [Vec<f32>; DIRECTIONAL_COUNT] = Default::default();
    let mut right: [Vec<f32>; DIRECTIONAL_COUNT] = Default::default();

    // FL, SL, BL, FC, mirrored to FR, SR, BR
    left[0] = ch[0].clone();
    right[0] = ch[1].clone();
    left[5] = ch[2].clone();
    right[5] = ch[3].clone();
    left[3] = ch[4].clone();
    right[3] = ch[5].clone();
    left[2] = ch[6].clone();
    right[2] = ch[6].clone();

    right[1] = ch[0].clone();
    left[1] = ch[1].clone();
    right[6] = ch[2].clone();
    left[6] = ch[3].clone();
    right[4] = ch[4].clone();
    left[4] = ch[5].clone();

    Ok((left, right))
}

fn map_stereo_2ch(ch: &[Vec<f32>]) -> Result<SplitFilters, String> {
    if ch.len() < 2 {
        return Err("Expected 2 channels for Stereo2".to_owned());
    }
    let ipsi = &ch[0];
    let contra = &ch[1];
    let mut left: [Vec<f32>; DIRECTIONAL_COUNT] = Default::default();
    let mut right: [Vec<f32>; DIRECTIONAL_COUNT] = Default::default();

    left[0] = ipsi.clone();
    right[0] = contra.clone();
    right[1] = ipsi.clone();
    left[1] = contra.clone();

    let center: Vec<f32> = ipsi
        .iter()
        .zip(contra.iter())
        .map(|(&a, &b)| 0.5 * (a + b))
        .collect();
    left[2] = center.clone();
    right[2] = center;

    left[5] = ipsi.iter().map(|&v| v * 0.85).collect();
    right[5] = contra.iter().map(|&v| v * 0.85).collect();
    right[6] = ipsi.iter().map(|&v| v * 0.85).collect();
    left[6] = contra.iter().map(|&v| v * 0.85).collect();

    left[3] = ipsi.iter().map(|&v| v * 0.70).collect();
    right[3] = contra.iter().map(|&v| v * 0.70).collect();
    right[4] = ipsi.iter().map(|&v| v * 0.70).collect();
    left[4] = contra.iter().map(|&v| v * 0.70).collect();

    Ok((left, right))
}

fn resample_hrir_channel(input: &[f32], src_rate: u32, dst_rate: u32) -> Vec<f32> {
    if input.is_empty() {
        return Vec::new();
    }
    if src_rate == dst_rate {
        return input.to_vec();
    }
    let ratio = f64::from(src_rate) / f64::from(dst_rate);
    let out_len = ((input.len() as f64) * (f64::from(dst_rate) / f64::from(src_rate)))
        .round()
        .max(1.0) as usize;
    let table = Arc::new(SincTable::for_ratio(ratio));
    let half_taps = table.taps() / 2;
    let mut resampler = Resampler::new(table);

    let mut idx = 0usize;
    for _ in 0..=half_taps {
        let s = input.get(idx).copied().unwrap_or(0.0);
        resampler.push(f64::from(s));
        idx += 1;
    }

    let mut out = Vec::with_capacity(out_len);
    let mut pull = || {
        let s = input.get(idx).copied().unwrap_or(0.0);
        idx += 1;
        f64::from(s)
    };
    for _ in 0..out_len {
        out.push(resampler.next_sample(ratio, &mut pull) as f32);
    }
    out
}

fn compute_trimmed_length(
    left: &[Vec<f32>; DIRECTIONAL_COUNT],
    right: &[Vec<f32>; DIRECTIONAL_COUNT],
) -> Result<usize, String> {
    let mut max_abs = 0.0_f32;
    for (l, r) in left.iter().zip(right.iter()) {
        for &v in l.iter().chain(r.iter()) {
            max_abs = max_abs.max(v.abs());
        }
    }
    if max_abs == 0.0 || !max_abs.is_finite() {
        return Err("HRIR pack contains only silence or non-finite values".to_owned());
    }

    let threshold = SILENCE_THRESHOLD.min(max_abs * 1e-4);
    let mut last_active = 0usize;
    for (l, r) in left.iter().zip(right.iter()) {
        for (i, &v) in l.iter().enumerate().rev() {
            if i <= last_active {
                break;
            }
            if v.abs() > threshold {
                last_active = i;
                break;
            }
        }
        for (i, &v) in r.iter().enumerate().rev() {
            if i <= last_active {
                break;
            }
            if v.abs() > threshold {
                last_active = i;
                break;
            }
        }
    }

    Ok((last_active + 1).clamp(MIN_IMPULSE_LENGTH, MAX_IMPULSE_LENGTH))
}

fn resize_filter(src: &[f32], target_len: usize) -> Vec<f32> {
    let mut out = vec![0.0_f32; target_len];
    let copy_len = src.len().min(target_len);
    if let (Some(dst), Some(s)) = (out.get_mut(..copy_len), src.get(..copy_len)) {
        dst.copy_from_slice(s);
    }
    out
}

fn normalize_loudness_in_place(
    left: &mut [Vec<f32>; DIRECTIONAL_COUNT],
    right: &mut [Vec<f32>; DIRECTIONAL_COUNT],
) -> Result<(), String> {
    let mut total_energy = 0.0_f64;
    for (l, r) in left.iter().zip(right.iter()) {
        total_energy += energy_of(l) + energy_of(r);
    }
    if total_energy <= 0.0 || !total_energy.is_finite() {
        return Err("HRIR pack contains zero or non-finite audio energy".to_owned());
    }
    let mean_speaker_energy = total_energy / (DIRECTIONAL_COUNT as f64);
    let gain = (1.0 / mean_speaker_energy.sqrt()) as f32;
    for (l, r) in left.iter_mut().zip(right.iter_mut()) {
        for v in l.iter_mut() {
            *v *= gain;
        }
        for v in r.iter_mut() {
            *v *= gain;
        }
    }
    Ok(())
}

fn energy_of(data: &[f32]) -> f64 {
    data.iter().map(|&v| f64::from(v) * f64::from(v)).sum()
}

fn read_u16_le(bytes: &[u8], offset: usize) -> Result<u16, String> {
    let slice = bytes
        .get(offset..offset + 2)
        .ok_or_else(|| "Unexpected EOF reading u16".to_owned())?;
    Ok(u16::from_le_bytes([slice[0], slice[1]]))
}

fn read_u32_le(bytes: &[u8], offset: usize) -> Result<u32, String> {
    let slice = bytes
        .get(offset..offset + 4)
        .ok_or_else(|| "Unexpected EOF reading u32".to_owned())?;
    Ok(u32::from_le_bytes([slice[0], slice[1], slice[2], slice[3]]))
}

fn read_i16_le(bytes: &[u8], offset: usize) -> Result<i16, String> {
    let slice = bytes
        .get(offset..offset + 2)
        .ok_or_else(|| "Unexpected EOF reading i16".to_owned())?;
    Ok(i16::from_le_bytes([slice[0], slice[1]]))
}

fn read_i24_le(bytes: &[u8], offset: usize) -> Result<i32, String> {
    let slice = bytes
        .get(offset..offset + 3)
        .ok_or_else(|| "Unexpected EOF reading i24".to_owned())?;
    let raw = i32::from(slice[0]) | (i32::from(slice[1]) << 8) | (i32::from(slice[2]) << 16);
    Ok((raw << 8) >> 8)
}

fn read_i32_le(bytes: &[u8], offset: usize) -> Result<i32, String> {
    let slice = bytes
        .get(offset..offset + 4)
        .ok_or_else(|| "Unexpected EOF reading i32".to_owned())?;
    Ok(i32::from_le_bytes([slice[0], slice[1], slice[2], slice[3]]))
}
