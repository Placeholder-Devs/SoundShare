//! Multi-format 7.1 / 5.1 / 2.0 media decoder for Spatial Binaural playback.
//!
//! Supports:
//! - Dolby Atmos (E-AC-3 JOC) via OpenJOC configured for `"7.1"` (`["FL","FR","FC","LFE","Lb","Rb","Ls","Rs"]`):
//!   - Primary path uses dual `JocSpatialBridge` instances sharing `JocAccessUnitPcmDecoder`,
//!     `PayloadDecoder`, `ReconstructionOutputTimeline`, and `BridgeControlAssembler` to render BOTH
//!     full 7.1 (`bed + dynamic objects`) and `dynamic_only` 7.1 (`mute_bed` isolation) while
//!     extracting sample-locked OAMD dynamic object coordinates and gains.
//!   - Automatic fallback to `OpenJocSession("7.1")` + `enable_object_positions()` if a stream
//!     requires `ObservedVendorCompat` or compatibility stereo.
//! - Lossless & standard multichannel (FLAC, WAV, MKV, MP3, Vorbis, ALAC, Ogg) via `symphonia`,
//!   preserving up to 8 canonical channels and resampling to 48 kHz via `SincTable`.
//! - Platform `AMediaExtractor` + `AMediaCodec` (`max-output-channel-count = 8`, Android only) for
//!   MP4/M4A/MKV Atmos extraction, AAC, Opus, AC-3, plain E-AC-3, and AC-4.

use std::collections::VecDeque;
use std::fs::File;
use std::io::{BufReader, Read, Seek, SeekFrom};
use std::panic::{catch_unwind, AssertUnwindSafe};
use std::sync::Arc;

use openjoc_api::{OpenJocConfig, OpenJocPacket, OpenJocSession, OpenJocStatus, RenderMode};
use openjoc_container::{RawEac3AccessUnit, RawEac3AccessUnitReader};
use openjoc_eac3::{
    extract_joc_access_unit, group_access_units, index_syncframes, parse_access_unit_bounds,
    parse_joc_access_unit, validate_complexity_index, AccessUnitIndex, AccessUnitParse,
    ChannelLocation, DecodedAccessUnitPcm, DialnormMode, DialnormState, DownmixMetadata,
    InternalBasePolicy, JocAccessUnitPcmDecoder, StreamType, SyncframeIndexEntry,
};
use openjoc_joc::{ParsedJocProof, ReconstructionOutputTimeline};
use openjoc_oamd::{
    OamdDecoderConfig, OamdParseProfile, ObjectAnchor, ParsedOamdProof, OAMD_PAYLOAD_ID,
};
use openjoc_scene::{
    metadata_updates_for_frame, BaseFullBandCoordinate, BindingCodecProfile,
    BridgeControlAssembler, DecodedPayloadFrame, JocFrameInput, JocSpatialBridge,
    JocSpatialFrameBridge, PayloadDecoder, PayloadDecoderConfig, Position, SpeakerLayout,
};
use soundshare_core::error::{Error, Result};
use soundshare_core::resampler::{Resampler, SincTable};
use symphonia::core::audio::{Channels, SampleBuffer, SignalSpec};
use symphonia::core::codecs::{Decoder, DecoderOptions, CODEC_TYPE_NULL};
use symphonia::core::errors::Error as SymError;
use symphonia::core::formats::{FormatOptions, FormatReader, SeekMode, SeekTo};
use symphonia::core::io::{MediaSource, MediaSourceStream};
use symphonia::core::meta::MetadataOptions;
use symphonia::core::probe::Hint;

const TARGET_SAMPLE_RATE: u32 = 48_000;
const MAX_SYNCFRAME_BYTES: usize = 4096;
const MINUS_3DB_F32: f32 = std::f32::consts::FRAC_1_SQRT_2;

/// Dolby decode status matching `BinauralUiState.DolbyDecodeStatus` ordinals.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
#[repr(i64)]
pub enum DolbyDecodeStatusCode {
    NotDolby = 0,
    DolbyOpenJoc71 = 1,
    DolbyMultichannelNative = 2,
    DolbyDownmixedToStereo = 3,
    DolbyCodecUnavailable = 4,
}

/// Metadata for one audio track discovered in a container.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct MediaTrackMeta {
    pub index: i32,
    pub mime: String,
    pub codec_label: String,
    pub channels: u32,
    pub sample_rate: u32,
    pub is_default: bool,
    pub is_atmos_joc: bool,
}

/// One sample-locked OAMD object update on the 48 kHz decoded timeline.
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct OamdObjectSample {
    pub object_id: i32,
    pub start_sample: u64,
    pub ramp_samples: u16,
    pub x: f32,
    pub y: f32,
    pub z: f32,
    pub gain_db: f32,
    /// Dolby category of this delivered element (see [`OamdElementKind`]).
    pub kind: OamdElementKind,
    pub active: bool,
}

/// Dolby category of one DD+JOC element.
///
/// Dolby spatial coding converts every bed channel except the LFE into an object "with a fixed
/// position in space" at a canonical speaker coordinate, and combines those static objects with
/// the dynamic (moving) objects into the 12-16 delivered elements (Dolby Atmos Renderer guide,
/// "Spatial coding"). The bitstream flags all of them as dynamic objects, so the category is
/// recovered from where each element sits over the track.
#[derive(Debug, Clone, Copy, Default, PartialEq, Eq)]
pub enum OamdElementKind {
    /// Bed channel converted to a static object at a speaker position on the room boundary.
    Bed,
    /// Object that holds one position for the whole track, away from the bed speaker positions.
    StaticObject,
    /// Object that moves (has panning automation), or one there is too little evidence about.
    #[default]
    DynamicObject,
}

impl OamdObjectSample {
    #[must_use]
    pub fn is_bed(&self) -> bool {
        self.kind == OamdElementKind::Bed
    }
}

/// One decoded 48 kHz 8-channel audio block + optional isolated dynamic-object buffer + OAMD updates.
#[derive(Debug, Clone)]
pub struct DecodedMediaBlock {
    pub start_sample: u64,
    pub frames_full: Vec<[f32; 8]>,
    pub frames_dyn_only: Option<Vec<[f32; 8]>>,
    pub oamd_updates: Vec<OamdObjectSample>,
}

/// Probe summary emitted as `EV_TRACK_INFO (4)`.
#[derive(Debug, Clone)]
pub struct MediaProbeInfo {
    pub selected_track_idx: i32,
    pub dolby_status: DolbyDecodeStatusCode,
    pub effective_channels: u32,
    pub native_channels: u32,
    pub native_sample_rate: u32,
    pub is_51_layout: bool,
    pub is_atmos_joc: bool,
    pub can_mute_bed: bool,
    pub atmos_total_object_count: u16,
    pub duration_ms: u64,
    pub codec_label: String,
    pub decoder_name: String,
    pub tracks: Vec<MediaTrackMeta>,
}

impl MediaProbeInfo {
    /// Formats tracks as UTF-8 lines:
    /// `"<idx>\t<mime>\t<codec>\t<ch>\t<sr>\t<default01>\t<atmos01>\n"`.
    pub fn format_tracks_payload(&self) -> Vec<u8> {
        let mut out = String::new();
        for t in &self.tracks {
            let def = if t.is_default { 1 } else { 0 };
            let atm = if t.is_atmos_joc { 1 } else { 0 };
            use std::fmt::Write as _;
            let _ = writeln!(
                out,
                "{}\t{}\t{}\t{}\t{}\t{}\t{}",
                t.index, t.mime, t.codec_label, t.channels, t.sample_rate, def, atm
            );
        }
        out.into_bytes()
    }
}

/// Active Dolby decode tier in strict 3-tier priority order.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum DolbyDecodeTier {
    /// Tier 1: Platform OEM Dolby NDK MediaCodec (7.1 or 5.1, `>= 6` channels) + parallel OAMD tap.
    Tier1OemDolby,
    /// Tier 2: OpenJOC `"7.1"` Atmos decoder (fallback #1 & dedicated `mute_bed` engine).
    Tier2OpenJoc71,
    /// Tier 3: Platform NDK MediaCodec 5.1 Core Fallback (`REQUESTED_CHANNELS = 6`).
    Tier3Core51Fallback,
}

/// Probe result returned by Tier 1 (OEM Dolby NDK MediaCodec) before tier admission.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct Tier1ProbeInfo {
    pub out_channels: u32,
    pub is_joc_stream: bool,
}

/// Strict 3-tier Dolby decode selector shared by Android runtime and host unit tests:
/// 1. Tier 1 — Original OEM Dolby NDK MediaCodec (when `mute_bed == false` and `!force_openjoc`),
///    accepted when `out_channels >= 6`. If it fails, errors, or downmixes to `<= 2` channels,
///    falls through to Tier 2.
/// 2. Tier 2 — OpenJOC `"7.1"` Decoder (fallback #1 on E-AC-3 JOC, and primary when `mute_bed == true`).
/// 3. Tier 3 — 5.1 Core Fallback (`REQUESTED_CHANNELS = 6` via NDK MediaCodec).
pub fn select_dolby_with_tiers<T>(
    track_mime: &str,
    mute_bed: bool,
    force_openjoc: bool,
    try_tier1: impl FnOnce() -> Result<(Tier1ProbeInfo, T)>,
    try_tier2: impl FnOnce() -> Result<T>,
    try_tier3: impl FnOnce() -> Result<T>,
) -> Result<(DolbyDecodeTier, T)> {
    let is_eac3_family = track_mime.eq_ignore_ascii_case("audio/eac3-joc")
        || track_mime.eq_ignore_ascii_case("audio/eac3");

    if mute_bed && is_eac3_family {
        if let Ok(dec) = try_tier2() {
            return Ok((DolbyDecodeTier::Tier2OpenJoc71, dec));
        }
        if !force_openjoc {
            if let Ok((probe, dec)) = try_tier1() {
                if probe.out_channels >= 6 {
                    return Ok((DolbyDecodeTier::Tier1OemDolby, dec));
                }
            }
        }
        return try_tier3().map(|dec| (DolbyDecodeTier::Tier3Core51Fallback, dec));
    }

    if !(force_openjoc && is_eac3_family) {
        if let Ok((probe, dec)) = try_tier1() {
            if probe.out_channels >= 6 {
                return Ok((DolbyDecodeTier::Tier1OemDolby, dec));
            }
            log::info!(
                "Tier 1 OEM Dolby downmixed {track_mime} to {} ch (joc={}); falling back to Tier 2",
                probe.out_channels,
                probe.is_joc_stream
            );
        }
    }

    if is_eac3_family {
        if let Ok(dec) = try_tier2() {
            return Ok((DolbyDecodeTier::Tier2OpenJoc71, dec));
        }
    }

    try_tier3().map(|dec| (DolbyDecodeTier::Tier3Core51Fallback, dec))
}

/// Preferred Atmos/Dolby decoder backend for E-AC-3 JOC / E-AC-3 streams.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Default)]
#[repr(i32)]
pub enum AtmosDecoderPreference {
    /// Tier 1 OEM Dolby NDK MediaCodec (with parallel OAMD tap), falling back to OpenJOC 7.1 -> 5.1.
    #[default]
    PhoneDolby = 0,
    /// Skip Tier 1 OEM Dolby and decode directly via Tier 2 OpenJOC 7.1 (+ fallback to 5.1 if OpenJOC fails).
    OpenJoc = 1,
}

impl AtmosDecoderPreference {
    pub fn from_i32(v: i32) -> Option<Self> {
        match v {
            0 => Some(Self::PhoneDolby),
            1 => Some(Self::OpenJoc),
            _ => None,
        }
    }
}

/// 3-tier Dolby decode selector parameterized by [`AtmosDecoderPreference`]:
/// - When `mute_bed == true` on E-AC-3/Atmos: always runs Tier 2 **OpenJOC Objects-Only** first.
/// - When `mute_bed == false && pref == AtmosDecoderPreference::PhoneDolby`:
///   Tier 1 OEM Dolby -> Tier 2 OpenJOC 7.1 -> Tier 3 Dolby 5.1 Fallback.
/// - When `mute_bed == false && pref == AtmosDecoderPreference::OpenJoc`:
///   skips Tier 1 completely and opens Tier 2 OpenJOC 7.1 directly -> Tier 3 Dolby 5.1 Fallback only if OpenJOC fails.
pub fn select_dolby_with_preference<T>(
    track_mime: &str,
    mute_bed: bool,
    pref: AtmosDecoderPreference,
    force_openjoc: bool,
    try_tier1: impl FnOnce() -> Result<(Tier1ProbeInfo, T)>,
    try_tier2: impl FnOnce() -> Result<T>,
    try_tier3: impl FnOnce() -> Result<T>,
) -> Result<(DolbyDecodeTier, T)> {
    let effective_force = force_openjoc || pref == AtmosDecoderPreference::OpenJoc;
    select_dolby_with_tiers(
        track_mime,
        mute_bed,
        effective_force,
        try_tier1,
        try_tier2,
        try_tier3,
    )
}

struct DolbyReopenContext {
    file: File,
    ext_hint: Option<String>,
    selected_track_idx: i32,
    #[cfg_attr(not(target_os = "android"), allow(dead_code))]
    duration_ms: u64,
    tracks_meta: Vec<MediaTrackMeta>,
    #[cfg_attr(not(target_os = "android"), allow(dead_code))]
    is_raw_eac3: bool,
}

/// Unified 48 kHz 8-channel media decoder.
pub struct BinauralMediaDecoder {
    info: MediaProbeInfo,
    backend: DecoderBackend,
    atmos_pref: AtmosDecoderPreference,
    reopen_ctx: Option<DolbyReopenContext>,
}

enum DecoderBackend {
    Empty,
    AtmosDual(Box<AtmosDualDecoder>),
    AtmosSession(Box<AtmosSessionFallbackDecoder>),
    Symphonia(Box<Symphonia8ChDecoder>),
    #[cfg(target_os = "android")]
    Ndk8Ch(Box<android_ndk::Ndk8ChDecoder>),
}

impl BinauralMediaDecoder {
    /// Opens `file` (cloned/owned), probes tracks, selects `requested_track_idx` (or auto-best if `< 0`),
    /// and prepares the decoder so the first block is ready.
    pub fn open_file(file: File, ext_hint: Option<&str>, requested_track_idx: i32) -> Result<Self> {
        Self::open_file_with_options(file, ext_hint, requested_track_idx, false)
    }

    /// Opens `file` with explicit initial `mute_bed` preference so Dolby Atmos tracks can start
    /// directly in Tier 2 OpenJOC Bed-Muted Mode when `mute_bed == true`, or Tier 1 OEM Dolby
    /// when `mute_bed == false`.
    pub fn open_file_with_options(
        file: File,
        ext_hint: Option<&str>,
        requested_track_idx: i32,
        mute_bed: bool,
    ) -> Result<Self> {
        Self::open_file_with_preferences(
            file,
            ext_hint,
            requested_track_idx,
            mute_bed,
            AtmosDecoderPreference::default(),
        )
    }

    /// Opens `file` with explicit initial `mute_bed` and `atmos_pref` preferences.
    pub fn open_file_with_preferences(
        file: File,
        ext_hint: Option<&str>,
        requested_track_idx: i32,
        mute_bed: bool,
        atmos_pref: AtmosDecoderPreference,
    ) -> Result<Self> {
        let ext = ext_hint
            .map(|s| s.trim().trim_start_matches('.').to_ascii_lowercase())
            .filter(|s| !s.is_empty());

        let is_raw_eac3_hint = matches!(ext.as_deref(), Some("ec3" | "eac3" | "ac3"));
        let is_raw_eac3 = is_raw_eac3_hint || looks_like_raw_eac3(&file);

        // On Android, run the strict 3-tier Dolby chain (Tier 1 OEM Dolby -> Tier 2 OpenJOC 7.1 -> Tier 3 5.1)
        // for containers AND raw E-AC-3/AC-3 streams; if AMediaExtractor cannot parse a raw .ec3 file,
        // fall through cleanly to Tier 2 raw OpenJOC 7.1.
        #[cfg(target_os = "android")]
        {
            let is_android_candidate = is_raw_eac3
                || matches!(
                    ext.as_deref(),
                    Some(
                        "mp4"
                            | "m4a"
                            | "m4v"
                            | "mkv"
                            | "mka"
                            | "webm"
                            | "mov"
                            | "ts"
                            | "m2ts"
                            | "aac"
                            | "opus"
                    )
                );
            if is_android_candidate {
                if let Ok(mut dec) = android_ndk::open_android_media_with_preferences(
                    file.try_clone().map_err(|e| Error::Io(e.to_string()))?,
                    ext.as_deref(),
                    requested_track_idx,
                    mute_bed,
                    atmos_pref,
                ) {
                    dec.atmos_pref = atmos_pref;
                    return Ok(dec);
                }
            }
        }

        if is_raw_eac3 {
            if let Ok(mut dec) = open_raw_eac3_atmos_with_ctx(
                file.try_clone().map_err(|e| Error::Io(e.to_string()))?,
                ext.as_deref(),
                Vec::new(),
            ) {
                dec.atmos_pref = atmos_pref;
                if mute_bed && dec.info.can_mute_bed {
                    dec.info.decoder_name = "OpenJOC Objects-Only".to_owned();
                }
                return Ok(dec);
            }
            if is_raw_eac3_hint {
                #[cfg(target_os = "android")]
                {
                    let mut dec = android_ndk::open_android_media_with_preferences(
                        file,
                        ext.as_deref(),
                        requested_track_idx,
                        mute_bed,
                        atmos_pref,
                    )?;
                    dec.atmos_pref = atmos_pref;
                    return Ok(dec);
                }
                #[cfg(not(target_os = "android"))]
                {
                    return Err(Error::Unsupported(
                        "OpenJOC only decodes Atmos (E-AC-3 JOC) streams on this platform",
                    ));
                }
            }
        }

        match Symphonia8ChDecoder::open(
            file.try_clone().map_err(|e| Error::Io(e.to_string()))?,
            ext.as_deref(),
            requested_track_idx,
        ) {
            Ok((info, dec)) => Ok(Self {
                info,
                backend: DecoderBackend::Symphonia(Box::new(dec)),
                atmos_pref,
                reopen_ctx: None,
            }),
            Err(sym_err) => {
                #[cfg(target_os = "android")]
                {
                    android_ndk::open_android_media_with_preferences(
                        file,
                        ext.as_deref(),
                        requested_track_idx,
                        mute_bed,
                        atmos_pref,
                    )
                    .map(|mut dec| {
                        dec.atmos_pref = atmos_pref;
                        dec
                    })
                    .map_err(|ndk_err| {
                        log::warn!("binaural decode failed: symphonia={sym_err}; ndk={ndk_err}");
                        ndk_err
                    })
                }
                #[cfg(not(target_os = "android"))]
                {
                    Err(sym_err)
                }
            }
        }
    }

    pub fn info(&self) -> &MediaProbeInfo {
        &self.info
    }

    /// Updates `mute_bed` state on the active decoder (defaulting to `PhoneDolby` preference).
    pub fn set_mute_bed(&mut self, mute_bed: bool, pos_ms: u64) -> Result<(bool, Option<u64>)> {
        self.reconfigure_dolby(mute_bed, AtmosDecoderPreference::PhoneDolby, pos_ms)
    }

    /// Reconfigures active Dolby/Atmos decoder tier & `mute_bed` state at playback timestamp `pos_ms`.
    ///
    /// - Non-Dolby tracks ignore this cleanly (`Ok((false, None))`).
    /// - When `mute_bed && can_mute_bed`, keeps `OpenJOC Objects-Only` active cleanly.
    /// - When toggling `mute_bed` OFF while `atmos_pref == OpenJoc`, stays on Tier 2 `AtmosDual`
    ///   and updates `decoder_name` to `"OpenJOC 7.1 (Atmos)"` without reopening.
    /// - When toggling `mute_bed` OFF while `atmos_pref == PhoneDolby` or when switching
    ///   `atmos_pref` (`PhoneDolby <-> OpenJoc`), reopens from `reopen_ctx` at `pos_ms`.
    pub fn reconfigure_dolby(
        &mut self,
        mute_bed: bool,
        atmos_pref: AtmosDecoderPreference,
        pos_ms: u64,
    ) -> Result<(bool, Option<u64>)> {
        if !self.info.is_atmos_joc && self.info.dolby_status == DolbyDecodeStatusCode::NotDolby {
            return Ok((false, None));
        }

        let pref_changed = self.atmos_pref != atmos_pref;
        self.atmos_pref = atmos_pref;

        if mute_bed && self.info.can_mute_bed {
            if matches!(self.backend, DecoderBackend::AtmosDual(_)) {
                if self.info.decoder_name != "OpenJOC Objects-Only" {
                    self.info.decoder_name = "OpenJOC Objects-Only".to_owned();
                    return Ok((true, None));
                }
                return Ok((false, None));
            }
            return self.reopen_from_context(true, atmos_pref, pos_ms);
        }

        match atmos_pref {
            AtmosDecoderPreference::OpenJoc => {
                if matches!(self.backend, DecoderBackend::AtmosDual(_)) && !pref_changed {
                    if self.info.decoder_name != "OpenJOC 7.1 (Atmos)" {
                        self.info.decoder_name = "OpenJOC 7.1 (Atmos)".to_owned();
                        return Ok((true, None));
                    }
                    return Ok((false, None));
                }
                if self.reopen_ctx.is_some() {
                    return self.reopen_from_context(mute_bed, atmos_pref, pos_ms);
                }
                Ok((false, None))
            }
            AtmosDecoderPreference::PhoneDolby => {
                if matches!(
                    self.backend,
                    DecoderBackend::AtmosDual(_) | DecoderBackend::AtmosSession(_)
                ) {
                    if self.reopen_ctx.is_some() {
                        return self.reopen_from_context(mute_bed, atmos_pref, pos_ms);
                    }
                    if matches!(self.backend, DecoderBackend::AtmosDual(_))
                        && self.info.decoder_name != "OpenJOC 7.1 (Atmos)"
                    {
                        self.info.decoder_name = "OpenJOC 7.1 (Atmos)".to_owned();
                        return Ok((true, None));
                    }
                    return Ok((false, None));
                }
                if pref_changed && self.reopen_ctx.is_some() {
                    return self.reopen_from_context(mute_bed, atmos_pref, pos_ms);
                }
                Ok((false, None))
            }
        }
    }

    fn reopen_from_context(
        &mut self,
        mute_bed: bool,
        atmos_pref: AtmosDecoderPreference,
        pos_ms: u64,
    ) -> Result<(bool, Option<u64>)> {
        let Some(mut ctx) = self.reopen_ctx.take() else {
            return Ok((false, None));
        };
        // Drop the active backend first so AMediaExtractor/AMediaCodec releases the shared FD offset
        // before resetting ctx.file to offset 0 and cloning for the replacement decoder.
        self.backend = DecoderBackend::Empty;
        let _ = ctx.file.seek(SeekFrom::Start(0));

        let reopened = (|| -> Result<BinauralMediaDecoder> {
            let file_clone = ctx.file.try_clone().map_err(|e| Error::Io(e.to_string()))?;
            #[cfg(target_os = "android")]
            if ctx.is_raw_eac3 && (mute_bed || atmos_pref == AtmosDecoderPreference::OpenJoc) {
                if let Ok(mut raw_dec) = open_raw_eac3_atmos_with_ctx(
                    file_clone
                        .try_clone()
                        .map_err(|e| Error::Io(e.to_string()))?,
                    ctx.ext_hint.as_deref(),
                    ctx.tracks_meta.clone(),
                ) {
                    raw_dec.atmos_pref = atmos_pref;
                    if mute_bed && raw_dec.info.can_mute_bed {
                        raw_dec.info.decoder_name = "OpenJOC Objects-Only".to_owned();
                    }
                    return Ok(raw_dec);
                }
            }
            Self::open_file_with_preferences(
                file_clone,
                ctx.ext_hint.as_deref(),
                ctx.selected_track_idx,
                mute_bed,
                atmos_pref,
            )
        })();

        let mut next = match reopened {
            Ok(d) => d,
            Err(e) => {
                self.reopen_ctx = Some(ctx);
                return Err(e);
            }
        };

        let landed_sample = if pos_ms > 0 {
            next.seek_ms(pos_ms).unwrap_or(0)
        } else {
            0
        };
        if mute_bed
            && next.info.can_mute_bed
            && matches!(next.backend, DecoderBackend::AtmosDual(_))
        {
            next.info.decoder_name = "OpenJOC Objects-Only".to_owned();
        }
        if !ctx.tracks_meta.is_empty() && next.info.tracks.is_empty() {
            next.info.tracks = ctx.tracks_meta.clone();
        }
        log::info!(
            "Dolby live switch: pref={:?} mute_bed={mute_bed} -> decoder={} at pos_ms={pos_ms} landed_sample={landed_sample} can_mute_bed={}",
            atmos_pref,
            next.info.decoder_name,
            next.info.can_mute_bed,
        );
        self.info = next.info;
        self.backend = next.backend;
        self.atmos_pref = atmos_pref;
        self.reopen_ctx = Some(ctx);
        Ok((true, Some(landed_sample)))
    }

    pub fn next_block(&mut self) -> Result<Option<DecodedMediaBlock>> {
        match &mut self.backend {
            DecoderBackend::Empty => Ok(None),
            DecoderBackend::AtmosDual(d) => d.next_block(),
            DecoderBackend::AtmosSession(d) => d.next_block(),
            DecoderBackend::Symphonia(d) => d.next_block(),
            #[cfg(target_os = "android")]
            DecoderBackend::Ndk8Ch(d) => d.next_block(),
        }
    }

    pub fn seek_ms(&mut self, pos_ms: u64) -> Result<u64> {
        let target_sample = pos_ms.saturating_mul(u64::from(TARGET_SAMPLE_RATE)) / 1000;
        match &mut self.backend {
            DecoderBackend::Empty => Ok(0),
            DecoderBackend::AtmosDual(d) => d.seek_sample(target_sample),
            DecoderBackend::AtmosSession(d) => d.seek_sample(target_sample),
            DecoderBackend::Symphonia(d) => d.seek_sample(target_sample),
            #[cfg(target_os = "android")]
            DecoderBackend::Ndk8Ch(d) => d.seek_sample(target_sample),
        }
    }
}

fn looks_like_raw_eac3(file: &File) -> bool {
    use std::os::unix::fs::FileExt;
    let mut head = [0u8; 2];
    file.read_exact_at(&mut head, 0).is_ok() && head == [0x0B, 0x77]
}

// ============================================================================
// OpenJOC 7.1 Atmos Decoder (Dual JocSpatialBridge + OpenJocSession fallback)
// ============================================================================

trait AuPacketSource: Send {
    fn next_au(&mut self) -> Result<Option<RawEac3AccessUnit>>;
    fn rewind_to_sample(&mut self, target_sample: u64) -> Result<u64>;
}

struct FileRawEac3Source {
    file: File,
    reader: RawEac3AccessUnitReader<BufReader<File>>,
}

impl FileRawEac3Source {
    fn new(mut file: File) -> Result<Self> {
        file.seek(SeekFrom::Start(0))
            .map_err(|e| Error::Io(e.to_string()))?;
        let clone = file.try_clone().map_err(|e| Error::Io(e.to_string()))?;
        Ok(Self {
            file,
            reader: RawEac3AccessUnitReader::new(BufReader::new(clone), MAX_SYNCFRAME_BYTES),
        })
    }
}

impl AuPacketSource for FileRawEac3Source {
    fn next_au(&mut self) -> Result<Option<RawEac3AccessUnit>> {
        self.reader
            .next_access_unit()
            .map_err(|_| Error::Decode("E-AC-3 access unit"))
    }

    fn rewind_to_sample(&mut self, target_sample: u64) -> Result<u64> {
        self.file
            .seek(SeekFrom::Start(0))
            .map_err(|e| Error::Io(e.to_string()))?;
        let clone = self
            .file
            .try_clone()
            .map_err(|e| Error::Io(e.to_string()))?;
        self.reader = RawEac3AccessUnitReader::new(BufReader::new(clone), MAX_SYNCFRAME_BYTES);
        if target_sample == 0 {
            return Ok(0);
        }
        // Fast-scan AUs without PCM decode until reaching the AU containing target_sample.
        let mut cursor = 0u64;
        let mut au_idx = 0usize;
        loop {
            let Some(au) = self
                .reader
                .next_access_unit()
                .map_err(|_| Error::Decode("E-AC-3 seek"))?
            else {
                return Ok(cursor);
            };
            let next_cursor = cursor.saturating_add(u64::from(au.unit.samples));
            if next_cursor > target_sample {
                self.file
                    .seek(SeekFrom::Start(0))
                    .map_err(|e| Error::Io(e.to_string()))?;
                let clone = self
                    .file
                    .try_clone()
                    .map_err(|e| Error::Io(e.to_string()))?;
                self.reader =
                    RawEac3AccessUnitReader::new(BufReader::new(clone), MAX_SYNCFRAME_BYTES);
                let mut landed = 0u64;
                for _ in 0..au_idx {
                    if let Some(skipped) = self
                        .reader
                        .next_access_unit()
                        .map_err(|_| Error::Decode("E-AC-3 seek"))?
                    {
                        landed = landed.saturating_add(u64::from(skipped.unit.samples));
                    } else {
                        break;
                    }
                }
                return Ok(landed);
            }
            cursor = next_cursor;
            au_idx += 1;
        }
    }
}

fn estimate_raw_eac3_duration_ms(file: &File) -> u64 {
    let Ok(mut clone) = file.try_clone() else {
        return 0;
    };
    if clone.seek(SeekFrom::Start(0)).is_err() {
        return 0;
    }
    let file_len = clone.metadata().map(|m| m.len()).unwrap_or(0);
    if file_len == 0 {
        return 0;
    }
    let mut reader = RawEac3AccessUnitReader::new(BufReader::new(clone), MAX_SYNCFRAME_BYTES);
    let mut total_samples = 0u64;
    let mut sample_rate = 48_000u32;
    // If small (< 4 MiB), scan exact duration; otherwise estimate from first 16 AUs.
    let exact = file_len <= 4 * 1024 * 1024;
    let max_aus = if exact { usize::MAX } else { 16 };
    let mut bytes_seen = 0u64;
    for _ in 0..max_aus {
        match reader.next_access_unit() {
            Ok(Some(au)) => {
                sample_rate = au.unit.sample_rate.max(1);
                total_samples = total_samples.saturating_add(u64::from(au.unit.samples));
                bytes_seen = bytes_seen.saturating_add(au.bytes.len() as u64);
            }
            _ => break,
        }
    }
    if !exact && bytes_seen > 0 {
        let est_samples =
            (u128::from(total_samples) * u128::from(file_len) / u128::from(bytes_seen)) as u64;
        return est_samples.saturating_mul(1000) / u64::from(sample_rate.max(1));
    }
    total_samples.saturating_mul(1000) / u64::from(sample_rate.max(1))
}

fn open_raw_eac3_atmos_with_ctx(
    mut file: File,
    ext_hint: Option<&str>,
    tracks_meta: Vec<MediaTrackMeta>,
) -> Result<BinauralMediaDecoder> {
    let _ = file.seek(SeekFrom::Start(0));
    let reopen_file = file.try_clone().map_err(|e| Error::Io(e.to_string()))?;
    let duration_ms = estimate_raw_eac3_duration_ms(&file);
    let bed_key = bed_cache_key(&file);
    let source = Box::new(FileRawEac3Source::new(file)?);
    let mut dec = open_atmos_from_source(source, duration_ms, 0, bed_key)?;
    if !tracks_meta.is_empty() {
        dec.info.tracks = tracks_meta.clone();
    }
    let resolved_tracks = if tracks_meta.is_empty() {
        dec.info.tracks.clone()
    } else {
        tracks_meta
    };
    dec.reopen_ctx = Some(DolbyReopenContext {
        file: reopen_file,
        ext_hint: ext_hint.map(str::to_owned),
        selected_track_idx: 0,
        duration_ms,
        tracks_meta: resolved_tracks,
        is_raw_eac3: true,
    });
    Ok(dec)
}

fn open_atmos_from_source(
    source: Box<dyn AuPacketSource>,
    duration_ms: u64,
    track_idx: i32,
    bed_key: Option<BedCacheKey>,
) -> Result<BinauralMediaDecoder> {
    match catch_unwind(AssertUnwindSafe(|| {
        open_atmos_inner(source, duration_ms, track_idx, bed_key)
    })) {
        Ok(r) => r,
        Err(_) => Err(Error::Decode("OpenJOC panicked")),
    }
}

fn open_atmos_inner(
    mut source: Box<dyn AuPacketSource>,
    duration_ms: u64,
    track_idx: i32,
    bed_key: Option<BedCacheKey>,
) -> Result<BinauralMediaDecoder> {
    // Buffer initial AUs while probing first decoded block so we can transparently fall back
    // to OpenJocSession("7.1") if EtsiStrict dual-bridge rejects an ObservedVendorCompat stream.
    let mut buffered_aus: Vec<RawEac3AccessUnit> = Vec::new();
    let mut dual = AtmosDualState::new()?;
    dual.bed_map = bed_map_for_source(source.as_mut(), bed_key)?;
    let mut first_block: Option<DecodedMediaBlock> = None;
    let mut dual_err: Option<Error> = None;

    for _ in 0..64 {
        let au = match source.next_au() {
            Ok(Some(au)) => au,
            Ok(None) => break,
            Err(e) => {
                dual_err = Some(e);
                break;
            }
        };
        let bytes_copy = au.clone();
        buffered_aus.push(bytes_copy);
        match dual.push_au(&au) {
            Ok(Some(blk)) => {
                first_block = Some(blk);
                break;
            }
            Ok(None) => continue,
            Err(e) => {
                dual_err = Some(e);
                break;
            }
        }
    }
    if first_block.is_none() && dual_err.is_none() && !buffered_aus.is_empty() {
        if let Ok(Some(blk)) = dual.drain_tail() {
            first_block = Some(blk);
        }
    }

    if let Some(blk) = first_block {
        let sr = dual.sample_rate;
        let can_mute_bed = dual.has_dynamic_objects;
        let obj_count = dual.atmos_total_object_count;
        let track = MediaTrackMeta {
            index: track_idx,
            mime: "audio/eac3-joc".to_owned(),
            codec_label: "Dolby Digital Plus JOC (Atmos 7.1)".to_owned(),
            channels: 8,
            sample_rate: sr,
            is_default: true,
            is_atmos_joc: true,
        };
        let info = MediaProbeInfo {
            selected_track_idx: track_idx,
            dolby_status: DolbyDecodeStatusCode::DolbyOpenJoc71,
            effective_channels: 8,
            native_channels: 8,
            native_sample_rate: sr,
            is_51_layout: false,
            is_atmos_joc: true,
            can_mute_bed,
            atmos_total_object_count: obj_count,
            duration_ms,
            codec_label: "Dolby Atmos (E-AC-3 JOC 7.1)".to_owned(),
            decoder_name: "OpenJOC 7.1 (Atmos)".to_owned(),
            tracks: vec![track],
        };
        let mut queue = VecDeque::new();
        queue.push_back(blk);
        return Ok(BinauralMediaDecoder {
            info,
            backend: DecoderBackend::AtmosDual(Box::new(AtmosDualDecoder {
                source,
                state: dual,
                queued_blocks: queue,
                eof_drained: false,
                resampler: (sr != TARGET_SAMPLE_RATE).then(|| MultiResampler::new(sr, 8)),
                sample_cursor: 0,
                seek_base_sample: 0,
            })),
            atmos_pref: AtmosDecoderPreference::default(),
            reopen_ctx: None,
        });
    }

    // Fallback: OpenJocSession("7.1") handles ObservedVendorCompat and compat stereo streams.
    // Note: OpenJocSession does not separate static bed from dynamic objects pre-mix, so
    // `can_mute_bed` MUST remain false here (no fake channel-index muting).
    if buffered_aus.is_empty() {
        return Err(dual_err.unwrap_or(Error::Unsupported("OpenJOC produced no audio")));
    }
    let mut sess_dec = AtmosSessionFallbackDecoder::from_buffered(source, buffered_aus)?;
    let first = sess_dec
        .next_block()?
        .ok_or(Error::Unsupported("OpenJOC produced no audio"))?;
    let sr = sess_dec.sample_rate;
    let obj_count = sess_dec.atmos_total_object_count;
    sess_dec.queued_first = Some(first);
    let track = MediaTrackMeta {
        index: track_idx,
        mime: "audio/eac3-joc".to_owned(),
        codec_label: "Dolby Digital Plus JOC (Atmos 7.1)".to_owned(),
        channels: 8,
        sample_rate: sr,
        is_default: true,
        is_atmos_joc: true,
    };
    let info = MediaProbeInfo {
        selected_track_idx: track_idx,
        dolby_status: DolbyDecodeStatusCode::DolbyOpenJoc71,
        effective_channels: 8,
        native_channels: 8,
        native_sample_rate: sr,
        is_51_layout: false,
        is_atmos_joc: true,
        can_mute_bed: false,
        atmos_total_object_count: obj_count,
        duration_ms,
        codec_label: "Dolby Atmos (E-AC-3 JOC 7.1)".to_owned(),
        decoder_name: "OpenJOC 7.1 (Session)".to_owned(),
        tracks: vec![track],
    };
    Ok(BinauralMediaDecoder {
        info,
        backend: DecoderBackend::AtmosSession(Box::new(sess_dec)),
        atmos_pref: AtmosDecoderPreference::default(),
        reopen_ctx: None,
    })
}

/// Lightweight compressed E-AC-3 JOC -> OAMD metadata tap (zero PCM synthesis).
/// Runs in parallel with Tier 1 OEM Dolby NDK MediaCodec so the 3D Room renders
/// timestamp-synced Atmos dynamic objects without full JOC PCM synthesis.
#[derive(Debug, Default)]
pub struct OamdTap {
    carry: Vec<u8>,
    carry_pts_us: Option<i64>,
    base_pts_us: Option<i64>,
    sample_cursor: u64,
    pub is_joc: bool,
    pub has_dynamic_objects: bool,
    pub total_object_count: u16,
    pending: VecDeque<OamdObjectSample>,
    failed_permanently: bool,
    bed_map: Option<BedObjectMap>,
}

impl OamdTap {
    pub fn new() -> Self {
        Self::default()
    }

    /// Tags subsequent updates with each element's Dolby category (bed / static / dynamic).
    pub fn set_bed_map(&mut self, bed_map: Option<BedObjectMap>) {
        self.bed_map = bed_map;
    }

    pub fn push_packet(&mut self, bytes: &[u8], pts_us: Option<i64>) {
        if self.failed_permanently || bytes.is_empty() {
            return;
        }
        if let Some(pts) = pts_us.filter(|&p| p >= 0) {
            let _ = self.base_pts_us.get_or_insert(pts);
        }
        // Fast path: MP4/MKV MediaExtractor delivers one complete AU per sample packet.
        if self.carry.is_empty() {
            if let Ok(frames) = index_syncframes(bytes) {
                if let Ok(units) = group_access_units(&frames) {
                    if !units.is_empty()
                        && units
                            .last()
                            .is_some_and(|u| u.first_frame + u.frame_count == frames.len())
                    {
                        let mut au_pts = pts_us;
                        for unit in units {
                            self.process_au(bytes, &frames, unit, au_pts);
                            au_pts = None;
                        }
                        return;
                    }
                }
            }
        }

        const MAX_CARRY_BYTES: usize = 256 * 1024;
        if self.carry.is_empty() {
            self.carry_pts_us = pts_us;
        }
        if self.carry.len().saturating_add(bytes.len()) > MAX_CARRY_BYTES {
            self.carry.clear();
            self.failed_permanently = true;
            return;
        }
        self.carry.extend_from_slice(bytes);
        while self.carry.len() >= 8 {
            match parse_access_unit_bounds(&self.carry, false) {
                Ok(AccessUnitParse::NeedMore) => break,
                Ok(AccessUnitParse::Complete(n)) => {
                    let au_bytes = self.carry[..n].to_vec();
                    self.carry.drain(..n);
                    let pkt_pts = self.carry_pts_us.take();
                    self.carry_pts_us = pts_us;
                    if let Ok(frames) = index_syncframes(&au_bytes) {
                        if let Ok(units) = group_access_units(&frames) {
                            let mut cur_pts = pkt_pts;
                            for unit in units {
                                self.process_au(&au_bytes, &frames, unit, cur_pts);
                                cur_pts = None;
                            }
                        }
                    }
                }
                Err(_) => {
                    self.carry.clear();
                    self.failed_permanently = true;
                    break;
                }
            }
        }
    }

    pub fn flush_eos(&mut self) {
        if self.failed_permanently || self.carry.len() < 8 {
            return;
        }
        if let Ok(AccessUnitParse::Complete(n)) = parse_access_unit_bounds(&self.carry, true) {
            let au_bytes = self.carry[..n].to_vec();
            self.carry.drain(..n);
            let pkt_pts = self.carry_pts_us.take();
            if let Ok(frames) = index_syncframes(&au_bytes) {
                if let Ok(units) = group_access_units(&frames) {
                    let mut cur_pts = pkt_pts;
                    for unit in units {
                        self.process_au(&au_bytes, &frames, unit, cur_pts);
                        cur_pts = None;
                    }
                }
            }
        }
    }

    pub fn seek_to_sample(&mut self, target_48k: u64) {
        self.carry.clear();
        self.carry_pts_us = None;
        self.pending.clear();
        self.sample_cursor = target_48k;
    }

    pub fn take_updates_until(&mut self, end_sample: u64) -> Vec<OamdObjectSample> {
        let mut out = Vec::new();
        while let Some(front) = self.pending.front() {
            if front.start_sample < end_sample {
                if let Some(item) = self.pending.pop_front() {
                    out.push(item);
                }
            } else {
                break;
            }
        }
        out
    }

    fn process_au(
        &mut self,
        bytes: &[u8],
        frames: &[SyncframeIndexEntry],
        unit: AccessUnitIndex,
        pts_us: Option<i64>,
    ) {
        let oamd_bytes: Vec<u8> = match extract_joc_access_unit(bytes, frames, unit) {
            Ok(Some(metadata)) => metadata.oamd,
            _ => {
                let Ok(Some(parsed_joc)) = parse_joc_access_unit(bytes, frames, unit) else {
                    return;
                };
                let Some(payload) = parsed_joc
                    .emdf
                    .payloads
                    .into_iter()
                    .find(|p| p.id == OAMD_PAYLOAD_ID)
                else {
                    return;
                };
                payload.data
            }
        };
        let proof =
            match ParsedOamdProof::parse_with_config(&oamd_bytes, OamdDecoderConfig::default()) {
                Ok(p) => p,
                Err(_) => match ParsedOamdProof::parse_with_profile(
                    &oamd_bytes,
                    OamdDecoderConfig::default(),
                    OamdParseProfile::ObservedVendorCompat,
                    OAMD_PAYLOAD_ID,
                ) {
                    Ok(p) => p,
                    Err(_) => return,
                },
            };
        let parsed = proof.parsed();
        let Ok(anchors) = parsed.prefix.object_anchors() else {
            return;
        };
        self.is_joc = true;
        self.total_object_count = parsed.prefix.object_count;
        if anchors.iter().any(|a| *a == ObjectAnchor::Dynamic) {
            self.has_dynamic_objects = true;
        }
        let start_sample = if let Some(pts) = pts_us.filter(|&p| p >= 0) {
            let base = *self.base_pts_us.get_or_insert(pts);
            let rel_us = pts.saturating_sub(base).max(0) as u64;
            (u128::from(rel_us) * u128::from(TARGET_SAMPLE_RATE) / 1_000_000) as u64
        } else {
            self.sample_cursor
        };
        if let Ok(updates) = metadata_updates_for_frame(parsed, start_sample, None) {
            for u in updates {
                let is_dynamic = usize::try_from(u.object_id)
                    .ok()
                    .and_then(|idx| anchors.get(idx))
                    .is_some_and(|a| *a == ObjectAnchor::Dynamic);
                if !is_dynamic {
                    continue;
                }
                let pt = match u.position {
                    Position::Room(p) => p,
                    Position::RoomAtInfinity {
                        boundary_intersection,
                    } => boundary_intersection,
                    Position::Screen {
                        interpolated_room, ..
                    } => interpolated_room,
                    Position::Speaker(_) | Position::IntermediateSpatial(_) => continue,
                };
                self.pending.push_back(OamdObjectSample {
                    object_id: u.object_id as i32,
                    start_sample: u.start_sample,
                    ramp_samples: u.ramp_duration,
                    x: pt.x as f32,
                    y: pt.y as f32,
                    z: pt.z as f32,
                    gain_db: u.gain_db.unwrap_or(-96.0) as f32,
                    kind: self
                        .bed_map
                        .as_ref()
                        .map_or(OamdElementKind::DynamicObject, |m| {
                            m.kind(u.object_id as usize)
                        }),
                    active: u.active && u.gain_db.is_some(),
                });
            }
        }
        let samples_48k = if unit.sample_rate > 0 && unit.sample_rate != TARGET_SAMPLE_RATE {
            (u128::from(unit.samples) * u128::from(TARGET_SAMPLE_RATE)
                / u128::from(unit.sample_rate)) as u64
        } else {
            u64::from(unit.samples)
        };
        self.sample_cursor = start_sample.saturating_add(samples_48k);
    }
}

// ============================================================================
// Static-bed vs moving-object classification (OAMD dwell pre-scan)
// ============================================================================

/// An element is static when it holds its most-visited position for at least this fraction of
/// the track (time at the origin parking spot excluded, see [`BedObjectClassifier::finish`]).
/// Measured on Apple Music DD+JOC: static bed elements 0.97-1.00; moving elements 0.21-0.93.
const STATIC_DWELL_FRACTION: f32 = 0.95;
/// Position grid used for the dwell histogram (`1 / 10` of the normalized OAMD room cube).
const BED_CELL_STEPS: f32 = 10.0;
/// Grid index of the room boundary (`1.0` in the normalized cube).
const BED_CELL_MAX: i16 = BED_CELL_STEPS as i16;
/// Fewer sampled updates than this per object is too little evidence; the object stays dynamic.
const BED_MIN_UPDATES: u32 = 24;
/// OAMD extraction costs ~130 us per access unit and positions are absolute per AU, so the
/// pre-scan parses one AU in this many (~0.26 s spacing at 1536-sample AUs).
const BED_PRESCAN_AU_STRIDE: u32 = 8;
/// Upper bound on pre-scan wall time so a pathological file cannot stall playback start.
const BED_PRESCAN_BUDGET: std::time::Duration = std::time::Duration::from_secs(4);

/// Dolby category of every OAMD element of one track (see [`OamdElementKind`]).
#[derive(Debug, Clone, Default, PartialEq, Eq)]
pub struct BedObjectMap {
    kinds: Vec<OamdElementKind>,
}

impl BedObjectMap {
    #[must_use]
    pub fn kind(&self, object_id: usize) -> OamdElementKind {
        self.kinds
            .get(object_id)
            .copied()
            .unwrap_or(OamdElementKind::DynamicObject)
    }

    #[must_use]
    pub fn is_bed(&self, object_id: usize) -> bool {
        self.kind(object_id) == OamdElementKind::Bed
    }

    #[must_use]
    pub fn bed_count(&self) -> usize {
        self.count(OamdElementKind::Bed)
    }

    fn count(&self, kind: OamdElementKind) -> usize {
        self.kinds.iter().filter(|&&k| k == kind).count()
    }

    fn ids(&self, kind: OamdElementKind) -> Vec<usize> {
        self.kinds
            .iter()
            .enumerate()
            .filter_map(|(i, &k)| (k == kind).then_some(i))
            .collect()
    }
}

/// Accumulates per-object position histograms from OAMD updates.
#[derive(Debug, Default)]
pub struct BedObjectClassifier {
    cells: std::collections::HashMap<(usize, [i16; 3]), u32>,
    totals: Vec<u32>,
}

impl BedObjectClassifier {
    pub fn observe(&mut self, s: &OamdObjectSample) {
        let Ok(id) = usize::try_from(s.object_id) else {
            return;
        };
        if id >= 256 || !(s.x.is_finite() && s.y.is_finite() && s.z.is_finite()) {
            return;
        }
        let q = |v: f32| (v.clamp(0.0, 1.0) * BED_CELL_STEPS).round() as i16;
        *self
            .cells
            .entry((id, [q(s.x), q(s.y), q(s.z)]))
            .or_insert(0) += 1;
        if self.totals.len() <= id {
            self.totals.resize(id + 1, 0);
        }
        self.totals[id] = self.totals[id].saturating_add(1);
    }

    /// Classifies every element seen often enough.
    ///
    /// Elements report `(0, 0, 0)` at stream start and while a moving element is idle, so time
    /// at the origin does not count against an element parked elsewhere. An element whose
    /// most-visited cell is the origin itself is judged on its plain share of the track.
    #[must_use]
    pub fn finish(&self) -> Option<BedObjectMap> {
        if self.totals.iter().all(|&t| t < BED_MIN_UPDATES) {
            return None;
        }
        const ORIGIN: [i16; 3] = [0, 0, 0];
        // Per object: (mode cell, mode count, origin count).
        let mut stats = vec![([0i16; 3], 0u32, 0u32); self.totals.len()];
        for (&(id, cell), &n) in &self.cells {
            let Some(st) = stats.get_mut(id) else {
                continue;
            };
            if cell == ORIGIN {
                st.2 = n;
            }
            if n > st.1 || (n == st.1 && cell != ORIGIN) {
                st.0 = cell;
                st.1 = n;
            }
        }
        let kinds = self
            .totals
            .iter()
            .zip(&stats)
            .map(|(&total, &(mode, mode_n, origin_n))| {
                if total < BED_MIN_UPDATES {
                    return OamdElementKind::DynamicObject;
                }
                let denom = if mode == ORIGIN {
                    total
                } else {
                    total - origin_n
                };
                let is_static = mode_n as f32 >= STATIC_DWELL_FRACTION * denom.max(1) as f32;
                if !is_static {
                    OamdElementKind::DynamicObject
                } else if is_bed_speaker_cell(mode) {
                    OamdElementKind::Bed
                } else {
                    OamdElementKind::StaticObject
                }
            })
            .collect();
        Some(BedObjectMap { kinds })
    }
}

/// Bed channels converted by spatial coding sit at canonical speaker coordinates: on a wall
/// (`x` or `y` at the room boundary) at ear level (`z = 0`) or on the ceiling (`z = 1`).
fn is_bed_speaker_cell([x, y, z]: [i16; 3]) -> bool {
    let on_wall = x == 0 || x == BED_CELL_MAX || y == 0 || y == BED_CELL_MAX;
    let speaker_height = z == 0 || z == BED_CELL_MAX;
    on_wall && speaker_height
}

/// Metadata-only pass over the whole stream (no PCM synthesis) that classifies parked bed objects.
/// Leaves `source` at an arbitrary position: callers must rewind it.
fn prescan_bed_objects(source: &mut dyn AuPacketSource) -> Option<BedObjectMap> {
    let started = std::time::Instant::now();
    let mut tap = OamdTap::new();
    let mut classifier = BedObjectClassifier::default();
    let mut aus = 0u32;
    while let Ok(Some(au)) = source.next_au() {
        if aus % BED_PRESCAN_AU_STRIDE == 0 {
            tap.process_au(&au.bytes, &au.frames, au.unit, None);
            for s in tap.pending.drain(..) {
                classifier.observe(&s);
            }
        }
        aus += 1;
        if started.elapsed() > BED_PRESCAN_BUDGET {
            log::warn!(
                "Atmos bed pre-scan hit its time budget after {aus} AUs; using partial data"
            );
            break;
        }
    }
    let map = classifier.finish();
    log::info!(
        "Atmos bed pre-scan: aus={aus} objects={} bed={:?} static={:?} dynamic={:?} in {} ms",
        classifier.totals.len(),
        map.as_ref().map(|m| m.ids(OamdElementKind::Bed)),
        map.as_ref().map(|m| m.ids(OamdElementKind::StaticObject)),
        map.as_ref().map(|m| m.ids(OamdElementKind::DynamicObject)),
        started.elapsed().as_millis(),
    );
    map
}

type BedCacheKey = (u64, u64, u64, i64, i64);

/// Single-entry cache so live `mute_bed` / tier switches on the same file skip the pre-scan.
static BED_MAP_CACHE: std::sync::Mutex<Option<(BedCacheKey, Option<BedObjectMap>)>> =
    std::sync::Mutex::new(None);

fn bed_cache_key(file: &File) -> Option<BedCacheKey> {
    use std::os::unix::fs::MetadataExt;
    let m = file.metadata().ok()?;
    Some((m.dev(), m.ino(), m.len(), m.mtime(), m.mtime_nsec()))
}

/// Pre-scans `source` (cached per file identity) and rewinds it to the start.
fn bed_map_for_source(
    source: &mut dyn AuPacketSource,
    key: Option<BedCacheKey>,
) -> Result<Option<BedObjectMap>> {
    if let Some(k) = key {
        let cache = BED_MAP_CACHE.lock().unwrap_or_else(|p| p.into_inner());
        if let Some((ck, map)) = cache.as_ref() {
            if *ck == k {
                return Ok(map.clone());
            }
        }
    }
    let map = prescan_bed_objects(source);
    source.rewind_to_sample(0)?;
    if let Some(k) = key {
        *BED_MAP_CACHE.lock().unwrap_or_else(|p| p.into_inner()) = Some((k, map.clone()));
    }
    Ok(map)
}

fn dither_values() -> Vec<f64> {
    let mut state = 0x6d2b_79f5_u32;
    (0..32_768)
        .map(|_| {
            state ^= state << 13;
            state ^= state >> 17;
            state ^= state << 5;
            (f64::from(state) / f64::from(u32::MAX) - 0.5) * 0.5
        })
        .collect()
}

fn base_coordinate(location: ChannelLocation) -> Result<BaseFullBandCoordinate> {
    Ok(match location {
        ChannelLocation::Left => BaseFullBandCoordinate::Left,
        ChannelLocation::Right => BaseFullBandCoordinate::Right,
        ChannelLocation::Centre => BaseFullBandCoordinate::Centre,
        ChannelLocation::LeftSurround => BaseFullBandCoordinate::LeftSurround,
        ChannelLocation::RightSurround => BaseFullBandCoordinate::RightSurround,
        ChannelLocation::LeftBack => BaseFullBandCoordinate::LeftBack,
        ChannelLocation::RightBack => BaseFullBandCoordinate::RightBack,
        ChannelLocation::TopFrontLeft => BaseFullBandCoordinate::TopFrontLeft,
        ChannelLocation::TopFrontRight => BaseFullBandCoordinate::TopFrontRight,
        ChannelLocation::Other(value) => BaseFullBandCoordinate::Other(value),
        ChannelLocation::Lfe(_) => return Err(Error::Decode("LFE is not a base coordinate")),
    })
}

struct PendingDualFrame {
    frame: DecodedPayloadFrame,
    channel_locations: Vec<ChannelLocation>,
    lfe_location: Option<ChannelLocation>,
    downmix: DownmixMetadata,
    dialnorm: DialnormState,
    dialnorm_segments: Vec<openjoc_eac3::DialnormSegment>,
    dynamic_row_mask: Vec<bool>,
}

struct AtmosDualState {
    layout: SpeakerLayout,
    audio_decoder: JocAccessUnitPcmDecoder,
    payload_decoder: PayloadDecoder,
    oamd_profile: OamdParseProfile,
    timeline: ReconstructionOutputTimeline,
    assembler: BridgeControlAssembler,
    frame_bridge: JocSpatialFrameBridge,
    full_bridge: JocSpatialBridge,
    dyn_bridge: JocSpatialBridge,
    dither_values: Vec<f64>,
    pending_frames: VecDeque<PendingDualFrame>,
    base_coordinates: Option<Vec<BaseFullBandCoordinate>>,
    core_stream_type: Option<StreamType>,
    sample_rate: u32,
    next_input_frame: u64,
    next_input_sample: u64,
    expected_sample: u64,
    has_dynamic_objects: bool,
    atmos_total_object_count: u16,
    oamd_pending: VecDeque<OamdObjectSample>,
    /// Parked bed objects from the OAMD pre-scan; excluded from the objects-only render.
    bed_map: Option<BedObjectMap>,
}

type DualRenderPair = (Vec<[f32; 8]>, Option<Vec<[f32; 8]>>);

impl AtmosDualState {
    fn new() -> Result<Self> {
        let layout =
            SpeakerLayout::preset("7.1").map_err(|_| Error::Internal("7.1 preset missing"))?;
        let dims = layout.spatial().coordinate_dimension_count();
        let mut audio_decoder = JocAccessUnitPcmDecoder::new();
        audio_decoder.set_dialnorm_mode(DialnormMode::Default);
        let payload_decoder = PayloadDecoder::streaming_with_oamd_profile(
            PayloadDecoderConfig {
                reference_screen: None,
                oamd: OamdDecoderConfig::default(),
            },
            OamdParseProfile::EtsiStrict,
        );
        Ok(Self {
            layout,
            audio_decoder,
            payload_decoder,
            oamd_profile: OamdParseProfile::EtsiStrict,
            timeline: ReconstructionOutputTimeline::new(),
            assembler: BridgeControlAssembler::new_with_base_projection(64, dims, true),
            frame_bridge: JocSpatialFrameBridge,
            full_bridge: JocSpatialBridge::new(),
            dyn_bridge: JocSpatialBridge::new(),
            dither_values: dither_values(),
            pending_frames: VecDeque::new(),
            base_coordinates: None,
            core_stream_type: None,
            sample_rate: 0,
            next_input_frame: 0,
            next_input_sample: 0,
            expected_sample: 0,
            has_dynamic_objects: false,
            atmos_total_object_count: 0,
            oamd_pending: VecDeque::new(),
            bed_map: None,
        })
    }

    fn reset(&mut self) {
        let dims = self.layout.spatial().coordinate_dimension_count();
        self.audio_decoder.reset();
        self.audio_decoder.set_dialnorm_mode(DialnormMode::Default);
        self.oamd_profile = OamdParseProfile::EtsiStrict;
        self.payload_decoder = PayloadDecoder::streaming_with_oamd_profile(
            PayloadDecoderConfig {
                reference_screen: None,
                oamd: OamdDecoderConfig::default(),
            },
            OamdParseProfile::EtsiStrict,
        );
        self.timeline.reset();
        self.assembler = BridgeControlAssembler::new_with_base_projection(64, dims, true);
        self.full_bridge.reset();
        self.dyn_bridge.reset();
        self.pending_frames.clear();
        self.base_coordinates = None;
        self.core_stream_type = None;
        self.next_input_frame = 0;
        self.next_input_sample = 0;
        self.expected_sample = 0;
        self.oamd_pending.clear();
    }

    fn push_au(&mut self, au: &RawEac3AccessUnit) -> Result<Option<DecodedMediaBlock>> {
        let first_frame = au
            .frames
            .get(au.unit.first_frame)
            .ok_or(Error::Decode("empty E-AC-3 AU"))?;
        let st = first_frame.header.stream_type;
        if self.core_stream_type.is_some_and(|e| e != st) {
            return Err(Error::Decode("E-AC-3 stream type changed"));
        }
        if self.sample_rate != 0 && self.sample_rate != au.unit.sample_rate {
            return Err(Error::Unsupported("OpenJOC sample rate changed"));
        }
        self.sample_rate = au.unit.sample_rate;

        let pcm_planes = self
            .audio_decoder
            .decode_pcm_planes_with_policy(
                &au.bytes,
                &au.frames,
                au.unit,
                &self.dither_values,
                InternalBasePolicy::DynamicRange(openjoc_eac3::DynamicRangeControl::Line),
            )
            .map_err(|_| Error::Decode("OpenJOC E-AC-3 decode"))?;
        let base = &pcm_planes.joc_input_pcm;
        base.validate_joc_topology()
            .map_err(|_| Error::Decode("OpenJOC topology"))?;

        const JOC_EMDF_PAYLOAD_ID: u64 = 14;
        let strict_meta = extract_joc_access_unit(&au.bytes, &au.frames, au.unit)
            .ok()
            .flatten();
        let (
            oamd_bytes,
            joc_bytes,
            complexity_index,
            detected_oamd_profile,
            binding_profile,
            oamd_proof,
        ) = if let Some(metadata) = strict_meta {
            match ParsedOamdProof::parse_with_config(&metadata.oamd, OamdDecoderConfig::default()) {
                Ok(oamd_proof) => {
                    let bp = openjoc_api::classify_binding_codec_profile_for_frame(
                        &metadata,
                        oamd_proof.parsed(),
                        metadata.validation_profile,
                        OamdParseProfile::EtsiStrict,
                    );
                    (
                        metadata.oamd,
                        metadata.joc,
                        metadata.complexity_index,
                        OamdParseProfile::EtsiStrict,
                        bp,
                        oamd_proof,
                    )
                }
                Err(_) => {
                    let oamd_proof = ParsedOamdProof::parse_with_profile(
                        &metadata.oamd,
                        OamdDecoderConfig::default(),
                        OamdParseProfile::ObservedVendorCompat,
                        OAMD_PAYLOAD_ID,
                    )
                    .map_err(|_| Error::Decode("OpenJOC OAMD parse"))?;
                    (
                        metadata.oamd,
                        metadata.joc,
                        metadata.complexity_index,
                        OamdParseProfile::ObservedVendorCompat,
                        BindingCodecProfile::EAc3JocObservedOrdinaryCompatWarp3,
                        oamd_proof,
                    )
                }
            }
        } else {
            let parsed_joc = parse_joc_access_unit(&au.bytes, &au.frames, au.unit)
                .map_err(|_| Error::Decode("OpenJOC JOC metadata"))?
                .ok_or(Error::Unsupported("not an Atmos JOC stream"))?;
            let oamd_data = parsed_joc
                .emdf
                .payloads
                .iter()
                .find(|p| p.id == OAMD_PAYLOAD_ID)
                .map(|p| p.data.clone())
                .ok_or(Error::Unsupported("missing OAMD payload"))?;
            let joc_data = parsed_joc
                .emdf
                .payloads
                .iter()
                .find(|p| p.id == JOC_EMDF_PAYLOAD_ID)
                .map(|p| p.data.clone())
                .ok_or(Error::Unsupported("missing JOC payload"))?;
            let oamd_proof = ParsedOamdProof::parse_with_profile(
                &oamd_data,
                OamdDecoderConfig::default(),
                OamdParseProfile::ObservedVendorCompat,
                OAMD_PAYLOAD_ID,
            )
            .map_err(|_| Error::Decode("OpenJOC OAMD parse"))?;
            (
                oamd_data,
                joc_data,
                parsed_joc.complexity_index,
                OamdParseProfile::ObservedVendorCompat,
                BindingCodecProfile::EAc3JocObservedOrdinaryCompatWarp3,
                oamd_proof,
            )
        };

        if self.next_input_frame == 0 && self.oamd_profile != detected_oamd_profile {
            self.oamd_profile = detected_oamd_profile;
            self.payload_decoder = PayloadDecoder::streaming_with_oamd_profile(
                PayloadDecoderConfig {
                    reference_screen: None,
                    oamd: OamdDecoderConfig::default(),
                },
                detected_oamd_profile,
            );
        }

        let parsed_oamd = oamd_proof.parsed();
        let joc_proof =
            ParsedJocProof::parse(&joc_bytes).map_err(|_| Error::Decode("OpenJOC JOC parse"))?;
        let parsed_joc = joc_proof.parsed();
        base.validate_joc_downmix_topology(parsed_joc.header.downmix_index)
            .map_err(|_| Error::Decode("OpenJOC downmix topology"))?;
        let obj_count = parsed_oamd.prefix.object_count;
        validate_complexity_index(complexity_index, obj_count)
            .map_err(|_| Error::Decode("OpenJOC complexity index"))?;
        self.atmos_total_object_count = obj_count;

        if binding_profile == BindingCodecProfile::Unsupported {
            return Err(Error::Unsupported("OpenJOC binding profile unsupported"));
        }

        let frame_index = self.next_input_frame;
        let input = JocFrameInput {
            sample_rate: au.unit.sample_rate,
            downmix_pcm: &base.channels,
            base_lfe_pcm: pcm_planes.compatibility_pcm.lfe.as_deref(),
            joc_payload: &joc_bytes,
            oamd_payload: &oamd_bytes,
            frame_index,
        };
        let frame = self
            .payload_decoder
            .decode_frame_with_parsed_payloads_to_frame(
                input,
                self.oamd_profile,
                binding_profile,
                Some(joc_proof),
                Some(oamd_proof),
            )
            .map_err(|_| Error::Decode("OpenJOC payload decode"))?;

        // Identify which reconstruction_basis rows belong to ObjectAnchor::Dynamic.
        let anchors = frame
            .oamd
            .prefix
            .object_anchors()
            .map_err(|_| Error::Decode("OpenJOC OAMD anchors"))?;
        // Rows exist only for non-speaker-anchored objects. A `Dynamic` object the pre-scan found
        // parked at one position for the whole track is bed content, not a moving object.
        let bed_map = self.bed_map.as_ref();
        let dynamic_row_mask: Vec<bool> = anchors
            .iter()
            .enumerate()
            .filter_map(|(object_id, anchor)| match anchor {
                ObjectAnchor::Dynamic => Some(!bed_map.is_some_and(|m| m.is_bed(object_id))),
                ObjectAnchor::IntermediateSpatial(_) => Some(false),
                ObjectAnchor::Speaker(_) => None,
            })
            .collect();
        if dynamic_row_mask.iter().any(|&d| d) {
            self.has_dynamic_objects = true;
        }
        self.record_oamd_updates(&frame, &anchors);

        let base_coords = base
            .channel_locations
            .iter()
            .copied()
            .map(base_coordinate)
            .collect::<Result<Vec<_>>>()?;
        if let Some(prev) = &self.base_coordinates {
            if prev != &base_coords {
                return Err(Error::Decode("Base channel topology changed"));
            }
        } else {
            self.base_coordinates = Some(base_coords);
        }

        if let Some(tail) = self.payload_decoder.take_splice_reconstruction_tail() {
            let _ = self.timeline.finish(&tail);
            self.timeline.reset();
            self.pending_frames.clear();
            self.assembler.reset();
            self.full_bridge.reset();
            self.dyn_bridge.reset();
            self.expected_sample = frame.sample_range.start_sample;
        }

        let aligned = self
            .timeline
            .push_frame(
                frame.frame_index,
                frame.sample_rate,
                frame.sample_range.start_sample,
                frame.sample_range.end_sample,
                &base.channels,
                &frame.decoded.reconstruction_basis,
                base.lfe.as_deref(),
                false,
            )
            .map_err(|_| Error::Decode("OpenJOC reconstruction timeline"))?;

        self.pending_frames.push_back(PendingDualFrame {
            frame,
            channel_locations: base.channel_locations.clone(),
            lfe_location: base.lfe_location,
            downmix: base.downmix,
            dialnorm: base.dialnorm,
            dialnorm_segments: base.dialnorm_segments.clone(),
            dynamic_row_mask,
        });
        self.core_stream_type = Some(st);
        self.next_input_frame = self.next_input_frame.saturating_add(1);
        self.next_input_sample = self
            .next_input_sample
            .saturating_add(u64::from(au.unit.samples));

        self.render_aligned(aligned)
    }

    fn drain_tail(&mut self) -> Result<Option<DecodedMediaBlock>> {
        if self.sample_rate == 0 || self.pending_frames.is_empty() {
            return Ok(None);
        }
        let payload = std::mem::replace(
            &mut self.payload_decoder,
            PayloadDecoder::streaming_with_oamd_profile(
                PayloadDecoderConfig {
                    reference_screen: None,
                    oamd: OamdDecoderConfig::default(),
                },
                self.oamd_profile,
            ),
        );
        let (_, tail) = payload
            .finish_streaming_with_reconstruction_tail()
            .map_err(|_| Error::Decode("OpenJOC tail finish"))?;
        let aligned = self
            .timeline
            .finish(&tail)
            .map_err(|_| Error::Decode("OpenJOC timeline finish"))?;
        self.render_aligned(aligned)
    }

    fn record_oamd_updates(&mut self, frame: &DecodedPayloadFrame, anchors: &[ObjectAnchor]) {
        let Ok(updates) =
            metadata_updates_for_frame(&frame.oamd, frame.sample_range.start_sample, None)
        else {
            return;
        };
        for u in updates {
            let is_dynamic = usize::try_from(u.object_id)
                .ok()
                .and_then(|idx| anchors.get(idx))
                .is_some_and(|a| *a == ObjectAnchor::Dynamic);
            if !is_dynamic {
                continue;
            }
            let pt = match u.position {
                Position::Room(p) => p,
                Position::RoomAtInfinity {
                    boundary_intersection,
                } => boundary_intersection,
                Position::Screen {
                    interpolated_room, ..
                } => interpolated_room,
                Position::Speaker(_) | Position::IntermediateSpatial(_) => continue,
            };
            self.oamd_pending.push_back(OamdObjectSample {
                object_id: u.object_id as i32,
                start_sample: u.start_sample,
                ramp_samples: u.ramp_duration,
                x: pt.x as f32,
                y: pt.y as f32,
                z: pt.z as f32,
                gain_db: u.gain_db.unwrap_or(-96.0) as f32,
                kind: self
                    .bed_map
                    .as_ref()
                    .map_or(OamdElementKind::DynamicObject, |m| {
                        m.kind(u.object_id as usize)
                    }),
                active: u.active && u.gain_db.is_some(),
            });
        }
    }

    fn render_aligned(
        &mut self,
        aligned: Vec<openjoc_joc::AlignedReconstructionOutput>,
    ) -> Result<Option<DecodedMediaBlock>> {
        if aligned.is_empty() {
            return Ok(None);
        }
        let mut combined_full = Vec::new();
        let mut combined_dyn = self.has_dynamic_objects.then(Vec::new);
        let mut block_start = None;

        for af in aligned {
            let pending = self
                .pending_frames
                .pop_front()
                .ok_or(Error::Decode("OpenJOC pending underflow"))?;
            let samples = u16::try_from(af.base_full_band_pcm.first().map_or(0, Vec::len))
                .unwrap_or(u16::MAX);
            let aligned_base = DecodedAccessUnitPcm {
                sample_rate: af.timeline.sample_rate,
                samples,
                channel_locations: pending.channel_locations,
                channels: af.base_full_band_pcm,
                lfe_location: pending.lfe_location,
                lfe: af.lfe_pcm,
                downmix: pending.downmix,
                dialnorm: pending.dialnorm,
                dialnorm_segments: pending.dialnorm_segments,
            };
            let mut aligned_payload = pending.frame;
            aligned_payload.decoded.reconstruction_basis = af.reconstruction_basis;
            let start_sample = af.timeline.logical_start_sample;
            if block_start.is_none() {
                block_start = Some(start_sample);
            }
            let (full, dyn_only) = self.render_one_aligned(
                &aligned_payload,
                &aligned_base,
                &pending.dynamic_row_mask,
            )?;
            combined_full.extend(full);
            if let (Some(dst), Some(src)) = (combined_dyn.as_mut(), dyn_only) {
                dst.extend(src);
            }
        }

        let start_sample = block_start.unwrap_or(self.expected_sample);
        let end_sample = start_sample.saturating_add(combined_full.len() as u64);
        let mut oamd_updates = Vec::new();
        while let Some(front) = self.oamd_pending.front() {
            if front.start_sample < end_sample {
                if let Some(item) = self.oamd_pending.pop_front() {
                    oamd_updates.push(item);
                }
            } else {
                break;
            }
        }
        Ok(Some(DecodedMediaBlock {
            start_sample,
            frames_full: combined_full,
            frames_dyn_only: combined_dyn,
            oamd_updates,
        }))
    }

    fn render_one_aligned(
        &mut self,
        frame: &DecodedPayloadFrame,
        base: &DecodedAccessUnitPcm,
        dynamic_row_mask: &[bool],
    ) -> Result<DualRenderPair> {
        if frame.sample_range.start_sample != self.expected_sample {
            return Err(Error::Decode("OpenJOC sample discontinuity"));
        }
        let base_coords = self
            .base_coordinates
            .as_ref()
            .ok_or(Error::Decode("OpenJOC missing base coordinates"))?;

        let calibrated_base = base.with_dialnorm_applied();
        let mut calibrated_frame = frame.clone();
        for row in &mut calibrated_frame.decoded.reconstruction_basis.rows {
            base.apply_dialnorm_to_samples(row);
        }

        let bridge_frame = self
            .frame_bridge
            .frame(
                &calibrated_frame,
                base_coords,
                &calibrated_base.channels,
                calibrated_base.lfe.as_deref(),
            )
            .map_err(|_| Error::Decode("OpenJOC frame bridge"))?;

        let sample_count = usize::try_from(bridge_frame.sample_range.len())
            .map_err(|_| Error::Decode("OpenJOC sample count"))?;
        let active_ch_count = self.layout.spatial().active_channel_count();
        let mut active_full = vec![vec![0.0_f64; sample_count]; active_ch_count];
        let mut active_dyn = self
            .has_dynamic_objects
            .then(|| vec![vec![0.0_f64; sample_count]; active_ch_count]);

        let control = self
            .assembler
            .assemble_frame(&calibrated_frame, base_coords, None)
            .map_err(|_| Error::Decode("OpenJOC bridge control assembly"))?;

        let mut boundaries = vec![0_usize, sample_count];
        for event in &control.events {
            let start = usize::try_from(event.quantum.saturating_mul(32)).unwrap_or(usize::MAX);
            if start < sample_count {
                boundaries.push(start);
            }
        }
        boundaries.sort_unstable();
        boundaries.dedup();

        let zero = vec![0.0_f64; sample_count];
        let coord_count = base_coords.len() + bridge_frame.basis.reconstruction_basis.rows.len();
        let mut coords_full = Vec::with_capacity(coord_count);
        for pcm in bridge_frame.basis.base_full_band_pcm {
            coords_full.push(pcm.as_slice());
        }
        for pcm in &bridge_frame.basis.reconstruction_basis.rows {
            coords_full.push(pcm.as_slice());
        }

        let coords_dyn = if self.has_dynamic_objects {
            let mut v = Vec::with_capacity(coord_count);
            for _ in bridge_frame.basis.base_full_band_pcm {
                v.push(zero.as_slice());
            }
            for (idx, pcm) in bridge_frame
                .basis
                .reconstruction_basis
                .rows
                .iter()
                .enumerate()
            {
                let is_dyn = dynamic_row_mask.get(idx).copied().unwrap_or(false);
                v.push(if is_dyn {
                    pcm.as_slice()
                } else {
                    zero.as_slice()
                });
            }
            Some(v)
        } else {
            None
        };

        for window in boundaries.windows(2) {
            let start = window[0];
            let end = window[1];
            if start == end {
                continue;
            }
            let event = control
                .events
                .iter()
                .find(|ev| usize::try_from(ev.quantum.saturating_mul(32)).ok() == Some(start));
            let updates = event.map(|ev| ev.updates.as_slice());
            let ramp_duration = event.map_or(0, |ev| u64::from(ev.ramp_duration));
            let topology = (start == 0)
                .then_some(control.initial_topology.as_ref())
                .flatten();

            let sliced_full: Vec<&[f64]> = coords_full.iter().map(|c| &c[start..end]).collect();
            let mut out_full: Vec<&mut [f64]> = active_full
                .iter_mut()
                .map(|ch| &mut ch[start..end])
                .collect();
            self.full_bridge
                .render_coordinates(
                    &sliced_full,
                    topology,
                    updates,
                    self.layout.spatial(),
                    ramp_duration,
                    frame.sample_rate,
                    &mut out_full,
                )
                .map_err(|_| Error::Decode("OpenJOC full bridge render"))?;

            if let (Some(c_dyn), Some(a_dyn)) = (coords_dyn.as_deref(), active_dyn.as_mut()) {
                let sliced_dyn: Vec<&[f64]> = c_dyn.iter().map(|c| &c[start..end]).collect();
                let mut out_dyn: Vec<&mut [f64]> =
                    a_dyn.iter_mut().map(|ch| &mut ch[start..end]).collect();
                self.dyn_bridge
                    .render_coordinates(
                        &sliced_dyn,
                        topology,
                        updates,
                        self.layout.spatial(),
                        ramp_duration,
                        frame.sample_rate,
                        &mut out_dyn,
                    )
                    .map_err(|_| Error::Decode("OpenJOC dynamic bridge render"))?;
            }
        }

        // Convert channel-major 7.1 (including LFE at index 3) into interleaved `[f32; 8]`.
        let full_frames = pack_71_active_and_lfe(
            self.layout.spatial().channels(),
            &active_full,
            calibrated_base.lfe.as_deref(),
            sample_count,
        );
        let dyn_frames = active_dyn.as_ref().map(|a_dyn| {
            // LFE is part of the static bed, so it is zeroed in dynamic-only output.
            pack_71_active_and_lfe(self.layout.spatial().channels(), a_dyn, None, sample_count)
        });

        self.expected_sample = self.expected_sample.saturating_add(sample_count as u64);
        Ok((full_frames, dyn_frames))
    }
}

fn pack_71_active_and_lfe(
    spatial_channels: &[openjoc_scene::SpatialLayoutChannel],
    active: &[Vec<f64>],
    lfe: Option<&[f64]>,
    sample_count: usize,
) -> Vec<[f32; 8]> {
    let mut out = vec![[0.0f32; 8]; sample_count];
    let mut active_idx = 0usize;
    for (out_ch, ch_info) in spatial_channels.iter().enumerate().take(8) {
        if ch_info.lfe {
            if let Some(lfe_pcm) = lfe {
                for (dst, &src) in out.iter_mut().zip(lfe_pcm.iter()) {
                    dst[out_ch] = if src.is_finite() { src as f32 } else { 0.0 };
                }
            }
        } else if let Some(plane) = active.get(active_idx) {
            for (dst, &src) in out.iter_mut().zip(plane.iter()) {
                dst[out_ch] = if src.is_finite() { src as f32 } else { 0.0 };
            }
            active_idx += 1;
        }
    }
    out
}

struct AtmosDualDecoder {
    source: Box<dyn AuPacketSource>,
    state: AtmosDualState,
    queued_blocks: VecDeque<DecodedMediaBlock>,
    eof_drained: bool,
    resampler: Option<MultiResampler>,
    sample_cursor: u64,
    seek_base_sample: u64,
}

impl AtmosDualDecoder {
    fn next_block(&mut self) -> Result<Option<DecodedMediaBlock>> {
        loop {
            if let Some(mut blk) = self.queued_blocks.pop_front() {
                if let Some(rs) = self.resampler.as_mut() {
                    let full = rs.process_8ch(&blk.frames_full);
                    let dyn_only = blk
                        .frames_dyn_only
                        .as_deref()
                        .map(|d| rs.process_8ch_aux(d));
                    let start = self.sample_cursor;
                    self.sample_cursor = self.sample_cursor.saturating_add(full.len() as u64);
                    blk.start_sample = start;
                    blk.frames_full = full;
                    blk.frames_dyn_only = dyn_only;
                    if blk.frames_full.is_empty() {
                        continue;
                    }
                } else {
                    blk.start_sample = self.seek_base_sample.saturating_add(blk.start_sample);
                    for u in &mut blk.oamd_updates {
                        u.start_sample = self.seek_base_sample.saturating_add(u.start_sample);
                    }
                    self.sample_cursor = blk
                        .start_sample
                        .saturating_add(blk.frames_full.len() as u64);
                }
                return Ok(Some(blk));
            }
            if self.eof_drained {
                return Ok(None);
            }
            match self.source.next_au()? {
                Some(au) => {
                    if let Some(blk) = self.state.push_au(&au)? {
                        self.queued_blocks.push_back(blk);
                    }
                }
                None => {
                    self.eof_drained = true;
                    if let Some(blk) = self.state.drain_tail()? {
                        self.queued_blocks.push_back(blk);
                    }
                }
            }
        }
    }

    fn seek_sample(&mut self, target_sample: u64) -> Result<u64> {
        let native_sr = self.state.sample_rate.max(1);
        let native_target = (u128::from(target_sample) * u128::from(native_sr)
            / u128::from(TARGET_SAMPLE_RATE)) as u64;
        let landed_native = self.source.rewind_to_sample(native_target)?;
        self.state.reset();
        self.queued_blocks.clear();
        self.eof_drained = false;
        if let Some(rs) = self.resampler.as_mut() {
            rs.reset();
        }
        let landed_48k = (u128::from(landed_native) * u128::from(TARGET_SAMPLE_RATE)
            / u128::from(native_sr)) as u64;
        self.seek_base_sample = landed_48k;
        self.sample_cursor = landed_48k;
        Ok(landed_48k)
    }
}

struct AtmosSessionFallbackDecoder {
    source: Box<dyn AuPacketSource>,
    session: OpenJocSession,
    sample_rate: u32,
    atmos_total_object_count: u16,
    queued_first: Option<DecodedMediaBlock>,
    drained: bool,
    resampler: Option<MultiResampler>,
    sample_cursor: u64,
    seek_base_sample: u64,
}

impl AtmosSessionFallbackDecoder {
    fn from_buffered(
        source: Box<dyn AuPacketSource>,
        buffered_aus: Vec<RawEac3AccessUnit>,
    ) -> Result<Self> {
        let cfg = OpenJocConfig {
            render_mode: RenderMode::Speaker,
            speaker_layout: "7.1".to_owned(),
            ..Default::default()
        };
        let mut session =
            OpenJocSession::new(cfg).map_err(|_| Error::Unsupported("OpenJOC 7.1"))?;
        session.enable_object_positions();

        let mut sample_rate = 48_000u32;
        let mut first_frames = None;
        let mut oamd_updates = Vec::new();

        for au in &buffered_aus {
            let status = session
                .push_packet(OpenJocPacket {
                    data: &au.bytes,
                    pts_samples: None,
                    discontinuity: false,
                    preroll: false,
                })
                .map_err(|_| Error::Decode("OpenJOC session push"))?;
            for pos in session.take_object_positions() {
                oamd_updates.push(OamdObjectSample {
                    object_id: i32::from(pos.object_index),
                    start_sample: pos.start_sample,
                    ramp_samples: pos.ramp_samples,
                    x: pos.x as f32,
                    y: pos.y as f32,
                    z: pos.z as f32,
                    gain_db: if pos.active { 0.0 } else { -96.0 },
                    kind: OamdElementKind::DynamicObject,
                    active: pos.active,
                });
            }
            if matches!(
                status,
                OpenJocStatus::FrameAvailable | OpenJocStatus::OutputPending
            ) {
                if let Some(frame) = session.receive_frame() {
                    sample_rate = frame.sample_rate;
                    if frame.channel_count == 8 {
                        let frames_full = interleaved_to_8ch(&frame.interleaved_f32);
                        first_frames = Some(DecodedMediaBlock {
                            start_sample: 0,
                            frames_full,
                            frames_dyn_only: None,
                            oamd_updates: std::mem::take(&mut oamd_updates),
                        });
                    }
                }
            }
        }
        let obj_count = session.diagnostics().oamd_total_object_count().unwrap_or(0);
        let resampler =
            (sample_rate != TARGET_SAMPLE_RATE).then(|| MultiResampler::new(sample_rate, 8));
        Ok(Self {
            source,
            session,
            sample_rate,
            atmos_total_object_count: obj_count,
            queued_first: first_frames,
            drained: false,
            resampler,
            sample_cursor: 0,
            seek_base_sample: 0,
        })
    }

    fn next_block(&mut self) -> Result<Option<DecodedMediaBlock>> {
        if let Some(blk) = self.queued_first.take() {
            self.sample_cursor = blk
                .start_sample
                .saturating_add(blk.frames_full.len() as u64);
            return Ok(Some(blk));
        }
        loop {
            if let Some(frame) = self.session.receive_frame() {
                if frame.interleaved_f32.is_empty() || frame.channel_count != 8 {
                    continue;
                }
                let mut frames_full = interleaved_to_8ch(&frame.interleaved_f32);
                if let Some(rs) = self.resampler.as_mut() {
                    frames_full = rs.process_8ch(&frames_full);
                    if frames_full.is_empty() {
                        continue;
                    }
                }
                let seek_base = self.seek_base_sample;
                let oamd_updates: Vec<OamdObjectSample> = self
                    .session
                    .take_object_positions()
                    .into_iter()
                    .map(|pos| OamdObjectSample {
                        object_id: i32::from(pos.object_index),
                        start_sample: seek_base.saturating_add(pos.start_sample),
                        ramp_samples: pos.ramp_samples,
                        x: pos.x as f32,
                        y: pos.y as f32,
                        z: pos.z as f32,
                        gain_db: if pos.active { 0.0 } else { -96.0 },
                        kind: OamdElementKind::DynamicObject,
                        active: pos.active,
                    })
                    .collect();
                let start = self.sample_cursor;
                self.sample_cursor = self.sample_cursor.saturating_add(frames_full.len() as u64);
                return Ok(Some(DecodedMediaBlock {
                    start_sample: start,
                    frames_full,
                    frames_dyn_only: None,
                    oamd_updates,
                }));
            }
            if self.drained {
                return Ok(None);
            }
            match self.source.next_au()? {
                Some(au) => {
                    self.session
                        .push_packet(OpenJocPacket {
                            data: &au.bytes,
                            pts_samples: None,
                            discontinuity: false,
                            preroll: false,
                        })
                        .map_err(|_| Error::Decode("OpenJOC push"))?;
                }
                None => {
                    self.drained = true;
                    let _ = self.session.drain();
                }
            }
        }
    }

    fn seek_sample(&mut self, target_sample: u64) -> Result<u64> {
        let native_sr = self.sample_rate.max(1);
        let native_target = (u128::from(target_sample) * u128::from(native_sr)
            / u128::from(TARGET_SAMPLE_RATE)) as u64;
        let landed_native = self.source.rewind_to_sample(native_target)?;
        self.session.flush();
        self.queued_first = None;
        self.drained = false;
        if let Some(rs) = self.resampler.as_mut() {
            rs.reset();
        }
        let landed_48k = (u128::from(landed_native) * u128::from(TARGET_SAMPLE_RATE)
            / u128::from(native_sr)) as u64;
        self.seek_base_sample = landed_48k;
        self.sample_cursor = landed_48k;
        Ok(landed_48k)
    }
}

fn interleaved_to_8ch(interleaved: &[f32]) -> Vec<[f32; 8]> {
    interleaved
        .chunks_exact(8)
        .map(|c| [c[0], c[1], c[2], c[3], c[4], c[5], c[6], c[7]])
        .collect()
}

// ============================================================================
// Multi-channel Resampler (8-ch synchronized phase via core::resampler)
// ============================================================================

struct MultiResampler {
    ratio: f64,
    channels: usize,
    resamplers: Vec<Resampler>,
    pending: VecDeque<[f32; 8]>,
    aux_resamplers: Vec<Resampler>,
    aux_pending: VecDeque<[f32; 8]>,
}

impl MultiResampler {
    fn new(src_rate: u32, channels: usize) -> Self {
        let ratio = f64::from(src_rate) / f64::from(TARGET_SAMPLE_RATE);
        let table = Arc::new(SincTable::for_ratio(ratio));
        let ch = channels.clamp(1, 8);
        let resamplers = (0..ch).map(|_| Resampler::new(table.clone())).collect();
        let aux_resamplers = (0..ch).map(|_| Resampler::new(table.clone())).collect();
        Self {
            ratio,
            channels: ch,
            resamplers,
            pending: VecDeque::new(),
            aux_resamplers,
            aux_pending: VecDeque::new(),
        }
    }

    fn reset(&mut self) {
        let table = self
            .resamplers
            .first()
            .map(|r| r.table().clone())
            .unwrap_or_else(|| Arc::new(SincTable::for_ratio(self.ratio)));
        for r in &mut self.resamplers {
            *r = Resampler::new(table.clone());
        }
        for r in &mut self.aux_resamplers {
            *r = Resampler::new(table.clone());
        }
        self.pending.clear();
        self.aux_pending.clear();
    }

    fn process_8ch(&mut self, input: &[[f32; 8]]) -> Vec<[f32; 8]> {
        Self::process_queue(
            &mut self.pending,
            &mut self.resamplers,
            self.ratio,
            self.channels,
            input,
        )
    }

    fn process_8ch_aux(&mut self, input: &[[f32; 8]]) -> Vec<[f32; 8]> {
        Self::process_queue(
            &mut self.aux_pending,
            &mut self.aux_resamplers,
            self.ratio,
            self.channels,
            input,
        )
    }

    fn process_queue(
        pending: &mut VecDeque<[f32; 8]>,
        resamplers: &mut [Resampler],
        ratio: f64,
        _channels: usize,
        input: &[[f32; 8]],
    ) -> Vec<[f32; 8]> {
        pending.extend(input.iter().copied());
        let mut out = Vec::new();
        while pending.len() as f64 >= ratio.ceil() + 1.0 {
            let mut frame = [0.0f32; 8];
            let mut pulled = 0usize;
            for (ch, r) in resamplers.iter_mut().enumerate() {
                let mut k = 0usize;
                let pend = &*pending;
                let y = r.next_sample(ratio, &mut || {
                    let v = pend.get(k).map_or(0.0, |f| f64::from(f[ch]));
                    k += 1;
                    v
                });
                frame[ch] = y as f32;
                pulled = k;
            }
            for _ in 0..pulled.min(pending.len()) {
                pending.pop_front();
            }
            out.push(frame);
        }
        out
    }
}

// ============================================================================
// Canonical 8-channel router (for Symphonia & Android NDK PCM)
// ============================================================================

#[derive(Clone)]
struct CanonicalRoute {
    /// Target channel weights `(target_ch_0_7, gain)` for each source channel.
    routes: Vec<Vec<(usize, f32)>>,
    effective_channels: u32,
    is_51_layout: bool,
}

impl CanonicalRoute {
    fn from_symphonia(ch: Channels) -> Result<Self> {
        let count = ch.count();
        if count == 0 || count > 24 {
            return Err(Error::Unsupported("channel count"));
        }
        if count == 1 {
            return Ok(Self {
                routes: vec![vec![(0, MINUS_3DB_F32), (1, MINUS_3DB_F32)]],
                effective_channels: 2,
                is_51_layout: false,
            });
        }
        if count == 2 {
            return Ok(Self {
                routes: vec![vec![(0, 1.0)], vec![(1, 1.0)]],
                effective_channels: 2,
                is_51_layout: false,
            });
        }
        let has_side = ch.intersects(Channels::SIDE_LEFT | Channels::SIDE_RIGHT);
        let has_rear = ch.intersects(Channels::REAR_LEFT | Channels::REAR_RIGHT);
        let is_51 = (count == 5 || count == 6) && (has_side ^ has_rear);
        let mut routes = Vec::with_capacity(count);
        for c in ch.iter() {
            let r = if c == Channels::FRONT_LEFT {
                vec![(0, 1.0)]
            } else if c == Channels::FRONT_RIGHT {
                vec![(1, 1.0)]
            } else if c == Channels::FRONT_CENTRE {
                vec![(2, 1.0)]
            } else if c == Channels::LFE1 || c == Channels::LFE2 {
                vec![(
                    3,
                    if c == Channels::LFE2 {
                        MINUS_3DB_F32
                    } else {
                        1.0
                    },
                )]
            } else if c == Channels::REAR_LEFT {
                // If 5.1, route single surround pair into SL(6)/SR(7) so engine.rs applies Surround51Mapping.
                vec![(if is_51 { 6 } else { 4 }, 1.0)]
            } else if c == Channels::REAR_RIGHT {
                vec![(if is_51 { 7 } else { 5 }, 1.0)]
            } else if c == Channels::SIDE_LEFT {
                vec![(6, 1.0)]
            } else if c == Channels::SIDE_RIGHT {
                vec![(7, 1.0)]
            } else if c == Channels::TOP_FRONT_LEFT || c == Channels::FRONT_LEFT_WIDE {
                vec![(0, MINUS_3DB_F32)]
            } else if c == Channels::TOP_FRONT_RIGHT || c == Channels::FRONT_RIGHT_WIDE {
                vec![(1, MINUS_3DB_F32)]
            } else if c == Channels::TOP_REAR_LEFT {
                vec![(4, MINUS_3DB_F32)]
            } else if c == Channels::TOP_REAR_RIGHT {
                vec![(5, MINUS_3DB_F32)]
            } else if c == Channels::REAR_CENTRE {
                vec![(4, MINUS_3DB_F32), (5, MINUS_3DB_F32)]
            } else {
                vec![(0, 0.5), (1, 0.5)]
            };
            routes.push(r);
        }
        Ok(Self {
            routes,
            effective_channels: if is_51 { 6 } else { 8 },
            is_51_layout: is_51,
        })
    }

    #[allow(dead_code)]
    fn from_android_mask(mask: u32, channels: usize) -> Result<Self> {
        if channels == 0 || channels > 24 {
            return Err(Error::Unsupported("channel count"));
        }
        if channels == 1 {
            return Ok(Self {
                routes: vec![vec![(0, MINUS_3DB_F32), (1, MINUS_3DB_F32)]],
                effective_channels: 2,
                is_51_layout: false,
            });
        }
        if channels == 2 && (mask == 0 || mask == 0xC) {
            return Ok(Self {
                routes: vec![vec![(0, 1.0)], vec![(1, 1.0)]],
                effective_channels: 2,
                is_51_layout: false,
            });
        }
        const DEFAULT_6: u32 = 0x4 | 0x8 | 0x10 | 0x20 | 0x40 | 0x80;
        const DEFAULT_8: u32 = DEFAULT_6 | 0x800 | 0x1000;
        let resolved_mask = if mask != 0 && mask.count_ones() as usize == channels {
            mask
        } else if channels == 6 {
            DEFAULT_6
        } else if channels == 8 {
            DEFAULT_8
        } else if channels == 5 {
            0x4 | 0x8 | 0x10 | 0x40 | 0x80
        } else {
            // Generic fallback: map sequentially.
            let mut routes = Vec::with_capacity(channels);
            for ch in 0..channels {
                if ch < 8 {
                    routes.push(vec![(ch, 1.0)]);
                } else {
                    routes.push(vec![]);
                }
            }
            return Ok(Self {
                routes,
                effective_channels: if channels <= 2 { 2 } else { 8 },
                is_51_layout: false,
            });
        };
        let has_side = resolved_mask & (0x800 | 0x1000) != 0;
        let has_back = resolved_mask & (0x40 | 0x80) != 0;
        let is_51 = (channels == 5 || channels == 6) && (has_side ^ has_back);
        let mut routes = Vec::with_capacity(channels);
        for bit in 0..32 {
            let flag = 1u32 << bit;
            if resolved_mask & flag == 0 {
                continue;
            }
            let r = match flag {
                0x4 => vec![(0, 1.0)],                          // FRONT_LEFT
                0x8 => vec![(1, 1.0)],                          // FRONT_RIGHT
                0x10 => vec![(2, 1.0)],                         // FRONT_CENTER
                0x20 => vec![(3, 1.0)],                         // LOW_FREQUENCY
                0x40 => vec![(if is_51 { 6 } else { 4 }, 1.0)], // BACK_LEFT
                0x80 => vec![(if is_51 { 7 } else { 5 }, 1.0)], // BACK_RIGHT
                0x800 => vec![(6, 1.0)],                        // SIDE_LEFT
                0x1000 => vec![(7, 1.0)],                       // SIDE_RIGHT
                0x100 | 0x4000 | 0x400000 | 0x4000000 => vec![(0, MINUS_3DB_F32)],
                0x200 | 0x10000 | 0x1000000 | 0x8000000 => vec![(1, MINUS_3DB_F32)],
                0x2000 | 0x8000 | 0x800000 => vec![(2, MINUS_3DB_F32)],
                0x20000 | 0x100000 => vec![(6, MINUS_3DB_F32)],
                0x80000 | 0x200000 => vec![(7, MINUS_3DB_F32)],
                0x400 => vec![(4, MINUS_3DB_F32), (5, MINUS_3DB_F32)], // BACK_CENTER
                0x2000000 => vec![(3, MINUS_3DB_F32)],                 // LFE2
                _ => vec![],
            };
            routes.push(r);
        }
        Ok(Self {
            routes,
            effective_channels: if is_51 { 6 } else { 8 },
            is_51_layout: is_51,
        })
    }

    fn map_interleaved(&self, pcm: &[f32]) -> Vec<[f32; 8]> {
        let n = self.routes.len().max(1);
        let mut out = Vec::with_capacity(pcm.len() / n);
        for chunk in pcm.chunks_exact(n) {
            let mut frame = [0.0f32; 8];
            for (&s, targets) in chunk.iter().zip(&self.routes) {
                let s = if s.is_finite() { s } else { 0.0 };
                for &(dst, g) in targets {
                    frame[dst] += s * g;
                }
            }
            out.push(frame);
        }
        out
    }
}

// ============================================================================
// Symphonia 8-channel decoder
// ============================================================================

struct FileMediaSource {
    file: File,
    len: u64,
}

impl FileMediaSource {
    fn new(file: File) -> Self {
        let len = file.metadata().map(|m| m.len()).unwrap_or(0);
        Self { file, len }
    }
}

impl Read for FileMediaSource {
    fn read(&mut self, buf: &mut [u8]) -> std::io::Result<usize> {
        self.file.read(buf)
    }
}

impl Seek for FileMediaSource {
    fn seek(&mut self, pos: SeekFrom) -> std::io::Result<u64> {
        self.file.seek(pos)
    }
}

impl MediaSource for FileMediaSource {
    fn is_seekable(&self) -> bool {
        true
    }
    fn byte_len(&self) -> Option<u64> {
        Some(self.len)
    }
}

struct Symphonia8ChDecoder {
    reader: Box<dyn FormatReader>,
    decoder: Box<dyn Decoder>,
    track_id: u32,
    native_rate: u32,
    tb: Option<(u64, u64)>,
    route: CanonicalRoute,
    buf: Option<SampleBuffer<f32>>,
    discard_until: Option<u64>,
    resampler: Option<MultiResampler>,
    sample_cursor: u64,
    eof: bool,
    poisoned: bool,
}

fn sym_err(e: SymError) -> Error {
    match e {
        SymError::IoError(io) => Error::Io(io.to_string()),
        SymError::Unsupported(_) => Error::Unsupported("container or codec"),
        _ => Error::Decode("track decode"),
    }
}

impl Symphonia8ChDecoder {
    fn open(
        file: File,
        ext_hint: Option<&str>,
        requested_track_idx: i32,
    ) -> Result<(MediaProbeInfo, Self)> {
        catch_unwind(AssertUnwindSafe(|| {
            Self::open_inner(file, ext_hint, requested_track_idx)
        }))
        .unwrap_or(Err(Error::Decode("symphonia panicked")))
    }

    fn open_inner(
        file: File,
        ext_hint: Option<&str>,
        requested_track_idx: i32,
    ) -> Result<(MediaProbeInfo, Self)> {
        let mss = MediaSourceStream::new(Box::new(FileMediaSource::new(file)), Default::default());
        let mut hint = Hint::new();
        if let Some(e) = ext_hint {
            hint.with_extension(e);
        }
        let opts = FormatOptions {
            enable_gapless: true,
            ..Default::default()
        };
        let probed = symphonia::default::get_probe()
            .format(&hint, mss, &opts, &MetadataOptions::default())
            .map_err(sym_err)?;
        let reader = probed.format;

        let codec_reg = symphonia::default::get_codecs();
        let mut tracks_meta = Vec::new();
        let mut audio_indices = Vec::new();
        for (i, t) in reader.tracks().iter().enumerate() {
            if t.codec_params.codec == CODEC_TYPE_NULL {
                continue;
            }
            let ch = t
                .codec_params
                .channels
                .map(|c| c.count() as u32)
                .unwrap_or(2);
            let sr = t.codec_params.sample_rate.unwrap_or(48_000);
            let label = codec_reg
                .get_codec(t.codec_params.codec)
                .map(|d| d.short_name.to_owned())
                .unwrap_or_else(|| "audio".to_owned());
            tracks_meta.push(MediaTrackMeta {
                index: i as i32,
                mime: format!("audio/{label}"),
                codec_label: label,
                channels: ch,
                sample_rate: sr,
                is_default: audio_indices.is_empty(),
                is_atmos_joc: false,
            });
            audio_indices.push((i, ch));
        }
        if audio_indices.is_empty() {
            return Err(Error::Unsupported("no audio track"));
        }

        let selected_idx = if requested_track_idx >= 0 {
            let idx = requested_track_idx as usize;
            if audio_indices.iter().any(|&(i, _)| i == idx) {
                idx
            } else {
                audio_indices[0].0
            }
        } else {
            // Prefer highest channel count (multichannel over stereo).
            audio_indices
                .iter()
                .max_by_key(|&&(_, ch)| ch)
                .map(|&(i, _)| i)
                .unwrap_or(audio_indices[0].0)
        };

        let track = reader
            .tracks()
            .get(selected_idx)
            .ok_or(Error::Unsupported("selected track missing"))?;
        let params = track.codec_params.clone();
        let track_id = track.id;
        let decoder = codec_reg
            .make(&params, &DecoderOptions::default())
            .map_err(|_| Error::Unsupported("codec"))?;
        let native_rate = params
            .sample_rate
            .filter(|r| (8_000..=384_000).contains(r))
            .ok_or(Error::Unsupported("sample rate"))?;
        let channels = params
            .channels
            .unwrap_or(Channels::FRONT_LEFT | Channels::FRONT_RIGHT);
        let route = CanonicalRoute::from_symphonia(channels)?;
        let tb = params.time_base.and_then(|tb| {
            let (n, d) = (u64::from(tb.numer), u64::from(tb.denom));
            if d == 0 || (n == 1 && d == u64::from(native_rate)) {
                None
            } else {
                Some((n.saturating_mul(u64::from(native_rate)), d))
            }
        });
        let codec_name = codec_reg
            .get_codec(params.codec)
            .map(|d| d.short_name.to_owned())
            .unwrap_or_else(|| "symphonia".to_owned());
        let duration_ms = params
            .n_frames
            .map(|n| n.saturating_mul(1000) / u64::from(native_rate.max(1)))
            .unwrap_or(0);

        let info = MediaProbeInfo {
            selected_track_idx: selected_idx as i32,
            dolby_status: DolbyDecodeStatusCode::NotDolby,
            effective_channels: route.effective_channels,
            native_channels: channels.count() as u32,
            native_sample_rate: native_rate,
            is_51_layout: route.is_51_layout,
            is_atmos_joc: false,
            can_mute_bed: false,
            atmos_total_object_count: 0,
            duration_ms,
            codec_label: codec_name.to_uppercase(),
            decoder_name: format!("Symphonia ({codec_name})"),
            tracks: tracks_meta,
        };

        let resampler =
            (native_rate != TARGET_SAMPLE_RATE).then(|| MultiResampler::new(native_rate, 8));

        Ok((
            info,
            Self {
                reader,
                decoder,
                track_id,
                native_rate,
                tb,
                route,
                buf: None,
                discard_until: None,
                resampler,
                sample_cursor: 0,
                eof: false,
                poisoned: false,
            },
        ))
    }

    fn ts_to_frames(&self, ts: u64) -> u64 {
        match self.tb {
            None => ts,
            Some((n, d)) => {
                u64::try_from(u128::from(ts) * u128::from(n) / u128::from(d)).unwrap_or(u64::MAX)
            }
        }
    }

    fn frames_to_ts(&self, f: u64) -> u64 {
        match self.tb {
            None => f,
            Some((n, d)) if n > 0 => {
                u64::try_from(u128::from(f) * u128::from(d) / u128::from(n)).unwrap_or(u64::MAX)
            }
            Some(_) => f,
        }
    }

    fn next_block(&mut self) -> Result<Option<DecodedMediaBlock>> {
        if self.poisoned {
            return Err(Error::Decode("symphonia poisoned"));
        }
        if self.eof {
            return Ok(None);
        }
        match catch_unwind(AssertUnwindSafe(|| self.next_block_inner())) {
            Ok(r) => r,
            Err(_) => {
                self.poisoned = true;
                Err(Error::Decode("symphonia panicked"))
            }
        }
    }

    fn next_block_inner(&mut self) -> Result<Option<DecodedMediaBlock>> {
        loop {
            let packet = match self.reader.next_packet() {
                Ok(p) => p,
                Err(SymError::IoError(e)) if e.kind() == std::io::ErrorKind::UnexpectedEof => {
                    self.eof = true;
                    return Ok(None);
                }
                Err(SymError::ResetRequired) => {
                    self.eof = true;
                    return Ok(None);
                }
                Err(e) => return Err(sym_err(e)),
            };
            if packet.track_id() != self.track_id {
                continue;
            }
            let start = self.ts_to_frames(packet.ts());
            let decoded = match self.decoder.decode(&packet) {
                Ok(d) => d,
                Err(SymError::DecodeError(_)) => continue,
                Err(e) => return Err(sym_err(e)),
            };
            let spec: SignalSpec = *decoded.spec();
            let frames = decoded.frames();
            if frames == 0 {
                continue;
            }
            let need = frames * spec.channels.count();
            if self.buf.as_ref().map_or(true, |b| b.capacity() < need) {
                self.buf = Some(SampleBuffer::new(frames as u64, spec));
            }
            let Some(buf) = self.buf.as_mut() else {
                continue;
            };
            buf.copy_interleaved_ref(decoded);
            if spec.channels.count() != self.route.routes.len() {
                self.route = CanonicalRoute::from_symphonia(spec.channels)?;
            }
            let mut mapped = self.route.map_interleaved(buf.samples());
            if let Some(target) = self.discard_until {
                let end = start.saturating_add(mapped.len() as u64);
                if end <= target {
                    continue;
                }
                let drop = usize::try_from(target.saturating_sub(start)).unwrap_or(0);
                mapped.drain(..drop.min(mapped.len()));
                self.discard_until = None;
            }
            if mapped.is_empty() {
                continue;
            }
            let out_frames = match self.resampler.as_mut() {
                Some(rs) => {
                    let r = rs.process_8ch(&mapped);
                    if r.is_empty() {
                        continue;
                    }
                    r
                }
                None => mapped,
            };
            let block_start = self.sample_cursor;
            self.sample_cursor = self.sample_cursor.saturating_add(out_frames.len() as u64);
            return Ok(Some(DecodedMediaBlock {
                start_sample: block_start,
                frames_full: out_frames,
                frames_dyn_only: None,
                oamd_updates: Vec::new(),
            }));
        }
    }

    fn seek_sample(&mut self, target_48k: u64) -> Result<u64> {
        if self.poisoned {
            return Err(Error::Decode("symphonia poisoned"));
        }
        let native_target = if self.native_rate == TARGET_SAMPLE_RATE {
            target_48k
        } else {
            ((u128::from(target_48k) * u128::from(self.native_rate) + 24_000)
                / u128::from(TARGET_SAMPLE_RATE)) as u64
        };
        let ts = self.frames_to_ts(native_target);
        let track_id = self.track_id;
        let r = catch_unwind(AssertUnwindSafe(|| {
            self.reader
                .seek(SeekMode::Accurate, SeekTo::TimeStamp { ts, track_id })
        }));
        match r {
            Ok(Ok(_)) => {
                self.decoder.reset();
                self.discard_until = Some(native_target);
                self.eof = false;
                if let Some(rs) = self.resampler.as_mut() {
                    rs.reset();
                }
                self.sample_cursor = target_48k;
                Ok(target_48k)
            }
            Ok(Err(e)) => Err(sym_err(e)),
            Err(_) => {
                self.poisoned = true;
                Err(Error::Decode("symphonia seek panicked"))
            }
        }
    }
}

// ============================================================================
// Android NDK MediaExtractor + MediaCodec 8-ch / OpenJOC Extractor Source
// ============================================================================

#[cfg(target_os = "android")]
mod android_ndk {
    use super::*;
    use crate::media_ndk::{encoding, pcm_to_f32};
    use std::ffi::{c_char, c_long, CStr, CString};
    use std::os::fd::AsRawFd;

    #[repr(C)]
    struct AMediaExtractor {
        _p: [u8; 0],
    }
    #[repr(C)]
    struct AMediaFormat {
        _p: [u8; 0],
    }
    #[repr(C)]
    struct AMediaCodec {
        _p: [u8; 0],
    }
    #[repr(C)]
    #[derive(Default)]
    struct AMediaCodecBufferInfo {
        offset: i32,
        size: i32,
        presentation_time_us: i64,
        flags: u32,
    }

    const AMEDIA_OK: i32 = 0;
    const SEEK_PREVIOUS_SYNC: i32 = 0;
    const SAMPLE_FLAG_ENCRYPTED: u32 = 2;
    const BUFFER_FLAG_END_OF_STREAM: u32 = 4;
    const INFO_TRY_AGAIN_LATER: isize = -1;
    const INFO_OUTPUT_FORMAT_CHANGED: isize = -2;
    const REQUESTED_8CH: i32 = 8;
    const MAX_SAMPLE_BYTES: usize = 64 * 1024;

    #[link(name = "mediandk")]
    extern "C" {
        fn AMediaExtractor_new() -> *mut AMediaExtractor;
        fn AMediaExtractor_delete(ex: *mut AMediaExtractor) -> i32;
        fn AMediaExtractor_setDataSourceFd(
            ex: *mut AMediaExtractor,
            fd: i32,
            offset: i64,
            length: i64,
        ) -> i32;
        fn AMediaExtractor_getTrackCount(ex: *mut AMediaExtractor) -> usize;
        fn AMediaExtractor_getTrackFormat(
            ex: *mut AMediaExtractor,
            idx: usize,
        ) -> *mut AMediaFormat;
        fn AMediaExtractor_selectTrack(ex: *mut AMediaExtractor, idx: usize) -> i32;
        fn AMediaExtractor_readSampleData(
            ex: *mut AMediaExtractor,
            buffer: *mut u8,
            capacity: usize,
        ) -> isize;
        fn AMediaExtractor_getSampleFlags(ex: *mut AMediaExtractor) -> u32;
        fn AMediaExtractor_getSampleTime(ex: *mut AMediaExtractor) -> i64;
        fn AMediaExtractor_advance(ex: *mut AMediaExtractor) -> bool;
        fn AMediaExtractor_seekTo(ex: *mut AMediaExtractor, time_us: i64, mode: i32) -> i32;

        fn AMediaFormat_delete(f: *mut AMediaFormat) -> i32;
        fn AMediaFormat_getInt32(f: *mut AMediaFormat, name: *const c_char, out: *mut i32) -> bool;
        fn AMediaFormat_getInt64(f: *mut AMediaFormat, name: *const c_char, out: *mut i64) -> bool;
        fn AMediaFormat_getString(
            f: *mut AMediaFormat,
            name: *const c_char,
            out: *mut *const c_char,
        ) -> bool;
        fn AMediaFormat_setInt32(f: *mut AMediaFormat, name: *const c_char, value: i32);
        fn AMediaFormat_setString(f: *mut AMediaFormat, name: *const c_char, value: *const c_char);

        fn AMediaCodec_createDecoderByType(mime: *const c_char) -> *mut AMediaCodec;
        fn AMediaCodec_configure(
            c: *mut AMediaCodec,
            format: *const AMediaFormat,
            surface: *mut std::ffi::c_void,
            crypto: *mut std::ffi::c_void,
            flags: u32,
        ) -> i32;
        fn AMediaCodec_start(c: *mut AMediaCodec) -> i32;
        fn AMediaCodec_stop(c: *mut AMediaCodec) -> i32;
        fn AMediaCodec_delete(c: *mut AMediaCodec) -> i32;
        fn AMediaCodec_flush(c: *mut AMediaCodec) -> i32;
        fn AMediaCodec_getName(c: *mut AMediaCodec, out: *mut *mut c_char) -> i32;
        fn AMediaCodec_releaseName(c: *mut AMediaCodec, name: *mut c_char);
        fn AMediaCodec_dequeueInputBuffer(c: *mut AMediaCodec, timeout_us: i64) -> isize;
        fn AMediaCodec_getInputBuffer(c: *mut AMediaCodec, idx: usize, size: *mut usize)
            -> *mut u8;
        fn AMediaCodec_queueInputBuffer(
            c: *mut AMediaCodec,
            idx: usize,
            offset: c_long,
            size: usize,
            time_us: u64,
            flags: u32,
        ) -> i32;
        fn AMediaCodec_dequeueOutputBuffer(
            c: *mut AMediaCodec,
            info: *mut AMediaCodecBufferInfo,
            timeout_us: i64,
        ) -> isize;
        fn AMediaCodec_getOutputBuffer(
            c: *mut AMediaCodec,
            idx: usize,
            size: *mut usize,
        ) -> *mut u8;
        fn AMediaCodec_releaseOutputBuffer(c: *mut AMediaCodec, idx: usize, render: bool) -> i32;
        fn AMediaCodec_getOutputFormat(c: *mut AMediaCodec) -> *mut AMediaFormat;
    }

    fn key(k: &'static [u8]) -> *const c_char {
        k.as_ptr().cast()
    }
    const KEY_MIME: &[u8] = b"mime\0";
    const KEY_DURATION: &[u8] = b"durationUs\0";
    const KEY_SAMPLE_RATE: &[u8] = b"sample-rate\0";
    const KEY_CHANNEL_COUNT: &[u8] = b"channel-count\0";
    const KEY_CHANNEL_MASK: &[u8] = b"channel-mask\0";
    const KEY_PCM_ENCODING: &[u8] = b"pcm-encoding\0";
    const KEY_MAX_OUTPUT_CHANNELS: &[u8] = b"max-output-channel-count\0";

    struct Extractor(*mut AMediaExtractor);
    impl Drop for Extractor {
        fn drop(&mut self) {
            // SAFETY: created by AMediaExtractor_new, deleted once.
            unsafe { AMediaExtractor_delete(self.0) };
        }
    }
    // SAFETY: Extractor is moved to and used exclusively on the decoder thread.
    unsafe impl Send for Extractor {}

    struct Format(*mut AMediaFormat);
    impl Drop for Format {
        fn drop(&mut self) {
            // SAFETY: owned format from mediandk, deleted once.
            unsafe { AMediaFormat_delete(self.0) };
        }
    }
    impl Format {
        fn int(&self, k: &'static [u8]) -> Option<i32> {
            let mut v = 0i32;
            // SAFETY: valid format, NUL-terminated key, live out-param.
            unsafe { AMediaFormat_getInt32(self.0, key(k), &mut v) }.then_some(v)
        }
        fn int64(&self, k: &'static [u8]) -> Option<i64> {
            let mut v = 0i64;
            // SAFETY: valid format, NUL-terminated key, live out-param.
            unsafe { AMediaFormat_getInt64(self.0, key(k), &mut v) }.then_some(v)
        }
        fn string(&self, k: &'static [u8]) -> Option<String> {
            let mut p: *const c_char = std::ptr::null();
            // SAFETY: valid format, NUL-terminated key; string copied immediately.
            if !unsafe { AMediaFormat_getString(self.0, key(k), &mut p) } || p.is_null() {
                return None;
            }
            // SAFETY: NUL-terminated C string valid while Format lives.
            Some(unsafe { CStr::from_ptr(p) }.to_string_lossy().into_owned())
        }
    }

    struct Codec(*mut AMediaCodec);
    impl Drop for Codec {
        fn drop(&mut self) {
            // SAFETY: created by AMediaCodec_createDecoderByType.
            unsafe {
                AMediaCodec_stop(self.0);
                AMediaCodec_delete(self.0);
            }
        }
    }
    // SAFETY: Codec is used exclusively on the decoder thread.
    unsafe impl Send for Codec {}

    impl Codec {
        fn name(&self) -> String {
            let mut p: *mut c_char = std::ptr::null_mut();
            // SAFETY: valid codec; name released immediately after copying.
            unsafe {
                if AMediaCodec_getName(self.0, &mut p) != AMEDIA_OK || p.is_null() {
                    return "MediaCodec".to_owned();
                }
                let n = CStr::from_ptr(p).to_string_lossy().into_owned();
                AMediaCodec_releaseName(self.0, p);
                n
            }
        }
    }

    struct ExtractorStreamRead {
        ex: Arc<std::sync::Mutex<ExtractorOwner>>,
        buf: Vec<u8>,
        pos: usize,
        len: usize,
        done: bool,
    }

    struct ExtractorOwner {
        ex: Extractor,
        _file: File,
    }

    impl Read for ExtractorStreamRead {
        fn read(&mut self, out: &mut [u8]) -> std::io::Result<usize> {
            while self.pos == self.len {
                if self.done {
                    return Ok(0);
                }
                let guard = self.ex.lock().unwrap_or_else(|p| p.into_inner());
                // SAFETY: `self.buf` is a live MAX_SAMPLE_BYTES buffer.
                let n = unsafe {
                    AMediaExtractor_readSampleData(
                        guard.ex.0,
                        self.buf.as_mut_ptr(),
                        self.buf.len(),
                    )
                };
                if n < 0 {
                    self.done = true;
                    return Ok(0);
                }
                // SAFETY: valid extractor at current sample.
                let flags = unsafe { AMediaExtractor_getSampleFlags(guard.ex.0) };
                if flags & SAMPLE_FLAG_ENCRYPTED != 0 {
                    return Err(std::io::Error::other("DRM-protected track"));
                }
                self.pos = 0;
                self.len = (n as usize).min(self.buf.len());
                // SAFETY: valid extractor.
                if !unsafe { AMediaExtractor_advance(guard.ex.0) } {
                    self.done = true;
                }
            }
            let k = out.len().min(self.len - self.pos);
            out[..k].copy_from_slice(&self.buf[self.pos..self.pos + k]);
            self.pos += k;
            Ok(k)
        }
    }

    struct AndroidExtractorAuSource {
        owner: Arc<std::sync::Mutex<ExtractorOwner>>,
        reader: RawEac3AccessUnitReader<ExtractorStreamRead>,
        track_idx: usize,
    }

    impl AndroidExtractorAuSource {
        fn new(owner: Arc<std::sync::Mutex<ExtractorOwner>>, track_idx: usize) -> Self {
            let sr = ExtractorStreamRead {
                ex: owner.clone(),
                buf: vec![0u8; MAX_SAMPLE_BYTES],
                pos: 0,
                len: 0,
                done: false,
            };
            Self {
                owner,
                reader: RawEac3AccessUnitReader::new(sr, MAX_SYNCFRAME_BYTES),
                track_idx,
            }
        }
    }

    impl AuPacketSource for AndroidExtractorAuSource {
        fn next_au(&mut self) -> Result<Option<RawEac3AccessUnit>> {
            self.reader
                .next_access_unit()
                .map_err(|_| Error::Decode("Android E-AC-3 extractor"))
        }

        fn rewind_to_sample(&mut self, target_sample: u64) -> Result<u64> {
            let target_us = i64::try_from(
                u128::from(target_sample) * 1_000_000 / u128::from(TARGET_SAMPLE_RATE),
            )
            .unwrap_or(i64::MAX);
            let landed_us = {
                let g = self.owner.lock().unwrap_or_else(|p| p.into_inner());
                // SAFETY: valid extractor and selected track.
                unsafe {
                    let _ = AMediaExtractor_selectTrack(g.ex.0, self.track_idx);
                    AMediaExtractor_seekTo(g.ex.0, target_us, SEEK_PREVIOUS_SYNC);
                    AMediaExtractor_getSampleTime(g.ex.0)
                }
            };
            let sr = ExtractorStreamRead {
                ex: self.owner.clone(),
                buf: vec![0u8; MAX_SAMPLE_BYTES],
                pos: 0,
                len: 0,
                done: false,
            };
            self.reader = RawEac3AccessUnitReader::new(sr, MAX_SYNCFRAME_BYTES);
            let landed_samples = if landed_us > 0 {
                (u128::from(landed_us as u64) * u128::from(TARGET_SAMPLE_RATE) / 1_000_000) as u64
            } else {
                0
            };
            Ok(landed_samples)
        }
    }

    /// Runs the OAMD bed pre-scan on a private extractor over `file` (Tier 1 3D-room flags).
    fn android_bed_map(file: &File, sel_idx: usize) -> Option<BedObjectMap> {
        let key = bed_cache_key(file);
        let owned = file.try_clone().ok()?;
        let len = i64::try_from(owned.metadata().ok()?.len()).ok()?;
        // SAFETY: plain constructor.
        let p = unsafe { AMediaExtractor_new() };
        if p.is_null() {
            return None;
        }
        let ex = Extractor(p);
        // SAFETY: `owned` outlives `ex` inside `ExtractorOwner`.
        if unsafe { AMediaExtractor_setDataSourceFd(ex.0, owned.as_raw_fd(), 0, len) } != AMEDIA_OK
        {
            return None;
        }
        // SAFETY: sel_idx was validated by the caller's track probe.
        if unsafe { AMediaExtractor_selectTrack(ex.0, sel_idx) } != AMEDIA_OK {
            return None;
        }
        let owner = Arc::new(std::sync::Mutex::new(ExtractorOwner { ex, _file: owned }));
        let mut src = AndroidExtractorAuSource::new(owner, sel_idx);
        bed_map_for_source(&mut src, key).ok().flatten()
    }

    fn mime_priority(mime: &str) -> i32 {
        match mime.to_ascii_lowercase().as_str() {
            "audio/eac3-joc" => 100,
            "audio/eac3" => 90,
            "audio/ac4" => 80,
            "audio/ac3" => 70,
            "audio/flac" | "audio/alac" | "audio/mp4a-latm" | "audio/opus" => 50,
            "audio/raw" | "audio/vorbis" => 30,
            "audio/mpeg" => 20,
            _ => 10,
        }
    }

    fn friendly_codec_label(mime: &str) -> String {
        match mime.to_ascii_lowercase().as_str() {
            "audio/eac3-joc" => "Dolby Digital Plus JOC (Atmos)".to_owned(),
            "audio/eac3" => "Dolby Digital Plus (E-AC-3)".to_owned(),
            "audio/ac4" => "Dolby AC-4".to_owned(),
            "audio/ac3" => "Dolby Digital (AC-3)".to_owned(),
            "audio/mp4a-latm" => "AAC".to_owned(),
            "audio/flac" => "FLAC".to_owned(),
            "audio/opus" => "Opus".to_owned(),
            "audio/alac" => "ALAC".to_owned(),
            "audio/vorbis" => "Vorbis".to_owned(),
            "audio/mpeg" => "MP3".to_owned(),
            other => other.strip_prefix("audio/").unwrap_or(other).to_uppercase(),
        }
    }

    fn force_openjoc() -> bool {
        let mut v = [0 as c_char; 92];
        // SAFETY: NUL-terminated property name; `v` is PROP_VALUE_MAX bytes.
        extern "C" {
            fn __system_property_get(name: *const c_char, value: *mut c_char) -> i32;
        }
        let n = unsafe {
            __system_property_get(
                b"debug.soundshare.force_openjoc\0".as_ptr().cast(),
                v.as_mut_ptr(),
            )
        };
        n > 0 && v[0] == b'1' as c_char
    }

    pub fn open_android_media_with_preferences(
        file: File,
        ext_hint: Option<&str>,
        requested_track_idx: i32,
        mute_bed: bool,
        atmos_pref: AtmosDecoderPreference,
    ) -> Result<BinauralMediaDecoder> {
        let len = file
            .metadata()
            .map_err(|e| Error::Io(e.to_string()))
            .and_then(|m| i64::try_from(m.len()).map_err(|_| Error::Unsupported("file size")))?;
        // SAFETY: plain constructor.
        let p = unsafe { AMediaExtractor_new() };
        if p.is_null() {
            return Err(Error::Internal("AMediaExtractor_new"));
        }
        let ex = Extractor(p);
        // SAFETY: `file` outlives `ex` inside `ExtractorOwner` / `Ndk8ChDecoder`.
        if unsafe { AMediaExtractor_setDataSourceFd(ex.0, file.as_raw_fd(), 0, len) } != AMEDIA_OK {
            return Err(Error::Unsupported("container"));
        }
        // SAFETY: valid extractor.
        let count = unsafe { AMediaExtractor_getTrackCount(ex.0) };
        let mut candidates: Vec<(usize, String, u32, u32, u64)> = Vec::new();
        let mut tracks_meta = Vec::new();
        for i in 0..count {
            // SAFETY: i < track count.
            let fp = unsafe { AMediaExtractor_getTrackFormat(ex.0, i) };
            if fp.is_null() {
                continue;
            }
            let f = Format(fp);
            let Some(mime) = f.string(KEY_MIME) else {
                continue;
            };
            if !mime.starts_with("audio/") {
                continue;
            }
            let ch = f
                .int(KEY_CHANNEL_COUNT)
                .and_then(|c| u32::try_from(c).ok())
                .unwrap_or(2);
            let sr = f
                .int(KEY_SAMPLE_RATE)
                .and_then(|r| u32::try_from(r).ok())
                .unwrap_or(48_000);
            let dur_us = f
                .int64(KEY_DURATION)
                .and_then(|d| u64::try_from(d).ok())
                .unwrap_or(0);
            let is_atmos = mime.eq_ignore_ascii_case("audio/eac3-joc");
            tracks_meta.push(MediaTrackMeta {
                index: i as i32,
                mime: mime.clone(),
                codec_label: friendly_codec_label(&mime),
                channels: ch,
                sample_rate: sr,
                is_default: candidates.is_empty(),
                is_atmos_joc: is_atmos,
            });
            candidates.push((i, mime, ch, sr, dur_us));
        }
        if candidates.is_empty() {
            return Err(Error::Unsupported("no audio track"));
        }

        let selected = if requested_track_idx >= 0 {
            candidates
                .iter()
                .find(|c| c.0 == requested_track_idx as usize)
                .cloned()
                .unwrap_or_else(|| candidates[0].clone())
        } else {
            candidates
                .iter()
                .max_by_key(|c| {
                    let multi = if c.2 >= 6 { 1 } else { 0 };
                    (multi, mime_priority(&c.1), c.2)
                })
                .cloned()
                .unwrap_or_else(|| candidates[0].clone())
        };

        let (sel_idx, sel_mime, sel_ch, sel_sr, sel_dur_us) = selected;
        let duration_ms = sel_dur_us / 1000;
        drop(ex);

        let is_dolby = matches!(
            sel_mime.to_ascii_lowercase().as_str(),
            "audio/eac3-joc" | "audio/eac3" | "audio/ac4" | "audio/ac3"
        );
        if is_dolby {
            let force_oj = force_openjoc();
            let sel_mime_lower = sel_mime.to_ascii_lowercase();
            let (_tier, mut dec) = select_dolby_with_preference(
                &sel_mime_lower,
                mute_bed,
                atmos_pref,
                force_oj,
                || {
                    let f = file.try_clone().map_err(|e| Error::Io(e.to_string()))?;
                    open_android_dolby_tier1(
                        f,
                        ext_hint,
                        sel_idx,
                        sel_mime.clone(),
                        sel_ch,
                        sel_sr,
                        duration_ms,
                        tracks_meta.clone(),
                    )
                },
                || {
                    let f = file.try_clone().map_err(|e| Error::Io(e.to_string()))?;
                    open_android_openjoc_tier2(
                        f,
                        ext_hint,
                        sel_idx,
                        duration_ms,
                        tracks_meta.clone(),
                        mute_bed,
                    )
                },
                || {
                    let f = file.try_clone().map_err(|e| Error::Io(e.to_string()))?;
                    open_android_dolby_tier3_51(
                        f,
                        ext_hint,
                        sel_idx,
                        sel_mime.clone(),
                        sel_ch,
                        sel_sr,
                        duration_ms,
                        tracks_meta.clone(),
                        atmos_pref,
                    )
                },
            )?;
            dec.atmos_pref = atmos_pref;
            return Ok(dec);
        }

        // For lossless formats (FLAC, WAV, ALAC, Vorbis, MP3) prefer Symphonia when supported,
        // unless Symphonia fails (then MediaCodec handles AAC/Opus/etc.).
        let sym_friendly = matches!(
            sel_mime.to_ascii_lowercase().as_str(),
            "audio/flac" | "audio/raw" | "audio/mpeg" | "audio/vorbis" | "audio/alac"
        );
        if sym_friendly {
            if let Ok((mut info, sym_dec)) = Symphonia8ChDecoder::open(
                file.try_clone().map_err(|e| Error::Io(e.to_string()))?,
                ext_hint,
                sel_idx as i32,
            ) {
                info.tracks = tracks_meta.clone();
                return Ok(BinauralMediaDecoder {
                    info,
                    backend: DecoderBackend::Symphonia(Box::new(sym_dec)),
                    atmos_pref,
                    reopen_ctx: None,
                });
            }
        }

        open_android_codec_track(
            file,
            ext_hint,
            sel_idx,
            sel_mime,
            sel_ch,
            sel_sr,
            duration_ms,
            tracks_meta,
        )
    }

    #[allow(clippy::too_many_arguments)]
    fn open_android_openjoc_tier2(
        mut file: File,
        ext_hint: Option<&str>,
        sel_idx: usize,
        duration_ms: u64,
        tracks_meta: Vec<MediaTrackMeta>,
        mute_bed: bool,
    ) -> Result<BinauralMediaDecoder> {
        let _ = file.seek(SeekFrom::Start(0));
        let reopen_file = file.try_clone().map_err(|e| Error::Io(e.to_string()))?;
        let len = file
            .metadata()
            .map_err(|e| Error::Io(e.to_string()))
            .and_then(|m| i64::try_from(m.len()).map_err(|_| Error::Unsupported("file size")))?;
        // SAFETY: plain constructor.
        let p = unsafe { AMediaExtractor_new() };
        if p.is_null() {
            return Err(Error::Internal("AMediaExtractor_new"));
        }
        let ex = Extractor(p);
        // SAFETY: `file` outlives `ex` inside `ExtractorOwner`.
        if unsafe { AMediaExtractor_setDataSourceFd(ex.0, file.as_raw_fd(), 0, len) } != AMEDIA_OK {
            return Err(Error::Unsupported("container"));
        }
        // SAFETY: sel_idx is valid.
        if unsafe { AMediaExtractor_selectTrack(ex.0, sel_idx) } != AMEDIA_OK {
            return Err(Error::Unsupported("select track"));
        }
        let owner = Arc::new(std::sync::Mutex::new(ExtractorOwner { ex, _file: file }));
        let au_source = Box::new(AndroidExtractorAuSource::new(owner, sel_idx));
        let bed_key = bed_cache_key(&reopen_file);
        let mut dec = open_atmos_from_source(au_source, duration_ms, sel_idx as i32, bed_key)?;
        dec.info.tracks = tracks_meta.clone();
        dec.reopen_ctx = Some(DolbyReopenContext {
            file: reopen_file,
            ext_hint: ext_hint.map(str::to_owned),
            selected_track_idx: sel_idx as i32,
            duration_ms,
            tracks_meta,
            is_raw_eac3: false,
        });
        if mute_bed && dec.info.can_mute_bed {
            dec.info.decoder_name = "OpenJOC Objects-Only".to_owned();
        }
        log::info!(
            "Dolby Tier 2 OpenJOC open: decoder={} out_ch={} is_atmos={} can_mute_bed={} objs={}",
            dec.info.decoder_name,
            dec.info.effective_channels,
            dec.info.is_atmos_joc,
            dec.info.can_mute_bed,
            dec.info.atmos_total_object_count,
        );
        Ok(dec)
    }

    #[allow(clippy::too_many_arguments)]
    fn open_android_dolby_tier1(
        mut file: File,
        ext_hint: Option<&str>,
        sel_idx: usize,
        sel_mime: String,
        sel_ch: u32,
        sel_sr: u32,
        duration_ms: u64,
        tracks_meta: Vec<MediaTrackMeta>,
    ) -> Result<(Tier1ProbeInfo, BinauralMediaDecoder)> {
        let _ = file.seek(SeekFrom::Start(0));
        let reopen_file = file.try_clone().map_err(|e| Error::Io(e.to_string()))?;
        let sel_lower = sel_mime.to_ascii_lowercase();
        let is_eac3_family = sel_lower == "audio/eac3-joc" || sel_lower == "audio/eac3";
        let mimes_to_try: &[&str] = match sel_lower.as_str() {
            // Tier 1 requests OEM Atmos JOC decoder specifically; do not downgrade to 5.1 core
            // inside Tier 1 (5.1 core is Tier 3 after Tier 2 OpenJOC 7.1).
            "audio/eac3-joc" => &["audio/eac3-joc"],
            "audio/eac3" => &["audio/eac3"],
            "audio/ac4" => &["audio/ac4"],
            "audio/ac3" => &["audio/ac3"],
            _ => &[sel_lower.as_str()],
        };
        let (codec, _active_mime, ex, mut dec) = open_ndk_codec_instance(
            file,
            sel_idx,
            sel_ch,
            sel_sr,
            mimes_to_try,
            REQUESTED_8CH,
            is_eac3_family,
        )?;
        let _ = codec;
        let first = dec.read_decoded_block_raw()?;
        let out_ch = dec.route.effective_channels;
        let is_51 = dec.route.is_51_layout;
        let (tap_joc, tap_dyn, tap_objs) = dec.oamd_tap.as_ref().map_or((false, false, 0), |t| {
            (t.is_joc, t.has_dynamic_objects, t.total_object_count)
        });
        if tap_joc {
            let bed_map = android_bed_map(&reopen_file, sel_idx);
            if let Some(tap) = dec.oamd_tap.as_mut() {
                tap.set_bed_map(bed_map);
            }
        }
        let mut peaks = [0.0f32; 8];
        if let Some(ref frames) = first {
            for f in frames {
                for ch in 0..8 {
                    let a = f[ch].abs();
                    if a > peaks[ch] {
                        peaks[ch] = a;
                    }
                }
            }
        }
        log::info!(
            "Dolby Tier 1 OEM ({}) open: sel_mime={sel_mime} native_ch={} out_ch={out_ch} sr={} enc={} is_51={is_51} tap_joc={tap_joc} tap_dyn={tap_dyn} objs={tap_objs} first_peaks={peaks:.4?}",
            dec.codec.name(),
            dec.channels,
            dec.rate,
            dec.encoding,
        );
        dec.resampler = (dec.rate != TARGET_SAMPLE_RATE).then(|| MultiResampler::new(dec.rate, 8));
        dec.queued_first = first;

        let is_atmos_joc = sel_lower == "audio/eac3-joc" || tap_joc;
        let decoder_name = if out_ch >= 7 {
            "Dolby OEM 7.1".to_owned()
        } else {
            "Dolby OEM 5.1".to_owned()
        };
        let info = MediaProbeInfo {
            selected_track_idx: sel_idx as i32,
            dolby_status: if out_ch >= 6 {
                DolbyDecodeStatusCode::DolbyMultichannelNative
            } else {
                DolbyDecodeStatusCode::DolbyDownmixedToStereo
            },
            effective_channels: out_ch,
            native_channels: dec.channels as u32,
            native_sample_rate: dec.rate,
            is_51_layout: is_51,
            is_atmos_joc,
            can_mute_bed: tap_dyn && out_ch >= 6,
            atmos_total_object_count: tap_objs,
            duration_ms,
            codec_label: friendly_codec_label(&sel_mime),
            decoder_name,
            tracks: tracks_meta.clone(),
        };
        let reopen_ctx = Some(DolbyReopenContext {
            file: reopen_file,
            ext_hint: ext_hint.map(str::to_owned),
            selected_track_idx: sel_idx as i32,
            duration_ms,
            tracks_meta,
            is_raw_eac3: false,
        });
        let _ = ex;
        Ok((
            Tier1ProbeInfo {
                out_channels: out_ch,
                is_joc_stream: is_atmos_joc,
            },
            BinauralMediaDecoder {
                info,
                backend: DecoderBackend::Ndk8Ch(Box::new(dec)),
                atmos_pref: AtmosDecoderPreference::PhoneDolby,
                reopen_ctx,
            },
        ))
    }

    #[allow(clippy::too_many_arguments)]
    fn open_android_dolby_tier3_51(
        mut file: File,
        ext_hint: Option<&str>,
        sel_idx: usize,
        sel_mime: String,
        sel_ch: u32,
        sel_sr: u32,
        duration_ms: u64,
        tracks_meta: Vec<MediaTrackMeta>,
        atmos_pref: AtmosDecoderPreference,
    ) -> Result<BinauralMediaDecoder> {
        let _ = file.seek(SeekFrom::Start(0));
        let reopen_file = file.try_clone().map_err(|e| Error::Io(e.to_string()))?;
        let sel_lower = sel_mime.to_ascii_lowercase();
        let mimes = crate::media_ndk::decoder_mimes(&sel_lower, false);
        let mimes_slice: Vec<&str> = if mimes.is_empty() {
            vec![sel_lower.as_str()]
        } else {
            mimes
        };
        let (_codec, _active_mime, _ex, mut dec) = open_ndk_codec_instance(
            file,
            sel_idx,
            sel_ch,
            sel_sr,
            &mimes_slice,
            crate::media_ndk::REQUESTED_CHANNELS,
            false,
        )?;
        let first = dec.read_decoded_block_raw()?;
        let out_ch = dec.route.effective_channels;
        let is_51 = dec.route.is_51_layout || (out_ch >= 5 && out_ch <= 6);
        let (dolby_status, decoder_name) = if out_ch >= 5 {
            (
                DolbyDecodeStatusCode::DolbyMultichannelNative,
                "Dolby 5.1 Fallback".to_owned(),
            )
        } else {
            (
                DolbyDecodeStatusCode::DolbyDownmixedToStereo,
                "Dolby 2.0 Fallback".to_owned(),
            )
        };
        log::info!(
            "Dolby Tier 3 Fallback open: sel_mime={sel_mime} native_ch={} out_ch={out_ch} is_51={is_51} decoder={decoder_name}",
            dec.channels,
        );
        dec.resampler = (dec.rate != TARGET_SAMPLE_RATE).then(|| MultiResampler::new(dec.rate, 8));
        dec.queued_first = first;
        let info = MediaProbeInfo {
            selected_track_idx: sel_idx as i32,
            dolby_status,
            effective_channels: out_ch,
            native_channels: dec.channels as u32,
            native_sample_rate: dec.rate,
            is_51_layout: is_51,
            is_atmos_joc: false,
            can_mute_bed: false,
            atmos_total_object_count: 0,
            duration_ms,
            codec_label: friendly_codec_label(&sel_mime),
            decoder_name,
            tracks: tracks_meta.clone(),
        };
        let reopen_ctx = Some(DolbyReopenContext {
            file: reopen_file,
            ext_hint: ext_hint.map(str::to_owned),
            selected_track_idx: sel_idx as i32,
            duration_ms,
            tracks_meta,
            is_raw_eac3: false,
        });
        Ok(BinauralMediaDecoder {
            info,
            backend: DecoderBackend::Ndk8Ch(Box::new(dec)),
            atmos_pref,
            reopen_ctx,
        })
    }

    #[allow(clippy::too_many_arguments)]
    fn open_android_codec_track(
        file: File,
        _ext_hint: Option<&str>,
        sel_idx: usize,
        sel_mime: String,
        sel_ch: u32,
        sel_sr: u32,
        duration_ms: u64,
        tracks_meta: Vec<MediaTrackMeta>,
    ) -> Result<BinauralMediaDecoder> {
        let (_codec, _active_mime, _ex, mut dec) = open_ndk_codec_instance(
            file,
            sel_idx,
            sel_ch,
            sel_sr,
            &[sel_mime.as_str()],
            REQUESTED_8CH,
            false,
        )?;
        let codec_name = dec.codec.name();
        let first = dec.read_decoded_block_raw()?;
        let out_ch = dec.route.effective_channels;
        let is_51 = dec.route.is_51_layout;
        dec.resampler = (dec.rate != TARGET_SAMPLE_RATE).then(|| MultiResampler::new(dec.rate, 8));
        dec.queued_first = first;

        let info = MediaProbeInfo {
            selected_track_idx: sel_idx as i32,
            dolby_status: DolbyDecodeStatusCode::NotDolby,
            effective_channels: out_ch,
            native_channels: dec.channels as u32,
            native_sample_rate: dec.rate,
            is_51_layout: is_51,
            is_atmos_joc: false,
            can_mute_bed: false,
            atmos_total_object_count: 0,
            duration_ms,
            codec_label: friendly_codec_label(&sel_mime),
            decoder_name: codec_name,
            tracks: tracks_meta,
        };

        Ok(BinauralMediaDecoder {
            info,
            backend: DecoderBackend::Ndk8Ch(Box::new(dec)),
            atmos_pref: AtmosDecoderPreference::default(),
            reopen_ctx: None,
        })
    }

    #[allow(clippy::too_many_arguments)]
    fn open_ndk_codec_instance(
        file: File,
        sel_idx: usize,
        sel_ch: u32,
        sel_sr: u32,
        mimes_to_try: &[&str],
        requested_channels: i32,
        enable_oamd_tap: bool,
    ) -> Result<((), String, (), Ndk8ChDecoder)> {
        let len = file
            .metadata()
            .map_err(|e| Error::Io(e.to_string()))
            .and_then(|m| i64::try_from(m.len()).map_err(|_| Error::Unsupported("file size")))?;
        // SAFETY: plain constructor.
        let p = unsafe { AMediaExtractor_new() };
        if p.is_null() {
            return Err(Error::Internal("AMediaExtractor_new"));
        }
        let ex = Extractor(p);
        // SAFETY: `file` outlives `ex` inside `Ndk8ChDecoder`.
        if unsafe { AMediaExtractor_setDataSourceFd(ex.0, file.as_raw_fd(), 0, len) } != AMEDIA_OK {
            return Err(Error::Unsupported("container"));
        }
        // SAFETY: sel_idx is valid.
        if unsafe { AMediaExtractor_selectTrack(ex.0, sel_idx) } != AMEDIA_OK {
            return Err(Error::Unsupported("track"));
        }
        // SAFETY: sel_idx is valid.
        let fp = unsafe { AMediaExtractor_getTrackFormat(ex.0, sel_idx) };
        if fp.is_null() {
            return Err(Error::Unsupported("track format"));
        }
        let fmt = Format(fp);

        let mut started: Option<(Codec, String)> = None;
        for &m in mimes_to_try {
            let Ok(cm) = CString::new(m) else { continue };
            // SAFETY: NUL-terminated MIME.
            let cp = unsafe { AMediaCodec_createDecoderByType(cm.as_ptr()) };
            if cp.is_null() {
                continue;
            }
            let codec = Codec(cp);
            // SAFETY: valid format and codec.
            unsafe {
                AMediaFormat_setString(fmt.0, key(KEY_MIME), cm.as_ptr());
                AMediaFormat_setInt32(fmt.0, key(KEY_MAX_OUTPUT_CHANNELS), requested_channels);
                AMediaFormat_setInt32(fmt.0, key(KEY_PCM_ENCODING), encoding::PCM_FLOAT);
            }
            // SAFETY: valid codec and format.
            let ok = unsafe {
                AMediaCodec_configure(
                    codec.0,
                    fmt.0,
                    std::ptr::null_mut(),
                    std::ptr::null_mut(),
                    0,
                ) == AMEDIA_OK
                    && AMediaCodec_start(codec.0) == AMEDIA_OK
            };
            if ok {
                started = Some((codec, m.to_owned()));
                break;
            }
        }
        let (codec, active_mime) = started.ok_or(Error::Unsupported("no platform decoder"))?;
        let dec = Ndk8ChDecoder {
            codec,
            ex,
            _file: file,
            rate: sel_sr.clamp(8_000, 384_000),
            channels: sel_ch.clamp(1, 24) as usize,
            encoding: encoding::PCM_16BIT,
            route: CanonicalRoute::from_android_mask(0, sel_ch.clamp(1, 24) as usize)?,
            input_done: false,
            eof: false,
            discard_until: None,
            resampler: None,
            sample_cursor: 0,
            first_pts_us: None,
            queued_first: None,
            oamd_tap: enable_oamd_tap.then(OamdTap::new),
        };
        Ok(((), active_mime, (), dec))
    }

    pub struct Ndk8ChDecoder {
        codec: Codec,
        ex: Extractor,
        _file: File,
        rate: u32,
        channels: usize,
        encoding: i32,
        route: CanonicalRoute,
        input_done: bool,
        eof: bool,
        discard_until: Option<u64>,
        resampler: Option<MultiResampler>,
        sample_cursor: u64,
        first_pts_us: Option<i64>,
        queued_first: Option<Vec<[f32; 8]>>,
        oamd_tap: Option<OamdTap>,
    }

    impl Ndk8ChDecoder {
        fn feed_input(&mut self) -> Result<()> {
            while !self.input_done {
                // SAFETY: valid started codec.
                let i = unsafe { AMediaCodec_dequeueInputBuffer(self.codec.0, 0) };
                if i < 0 {
                    return Ok(());
                }
                let iidx = i as usize;
                let mut cap = 0usize;
                // SAFETY: iidx was just dequeued.
                let buf = unsafe { AMediaCodec_getInputBuffer(self.codec.0, iidx, &mut cap) };
                if buf.is_null() {
                    return Err(Error::Decode("decoder input buffer"));
                }
                // SAFETY: `buf` is valid for `cap` bytes.
                let n = unsafe { AMediaExtractor_readSampleData(self.ex.0, buf, cap) };
                if n < 0 {
                    if let Some(tap) = self.oamd_tap.as_mut() {
                        tap.flush_eos();
                    }
                    // SAFETY: queue EOS buffer.
                    unsafe {
                        AMediaCodec_queueInputBuffer(
                            self.codec.0,
                            iidx,
                            0,
                            0,
                            0,
                            BUFFER_FLAG_END_OF_STREAM,
                        )
                    };
                    self.input_done = true;
                    return Ok(());
                }
                // SAFETY: valid extractor.
                let flags = unsafe { AMediaExtractor_getSampleFlags(self.ex.0) };
                if flags & SAMPLE_FLAG_ENCRYPTED != 0 {
                    // SAFETY: return buffer before error.
                    unsafe { AMediaCodec_queueInputBuffer(self.codec.0, iidx, 0, 0, 0, 0) };
                    return Err(Error::Unsupported("DRM-protected track"));
                }
                // SAFETY: valid extractor.
                let raw_t = unsafe { AMediaExtractor_getSampleTime(self.ex.0) };
                let t_i64 = raw_t.max(0);
                if self.first_pts_us.is_none() {
                    self.first_pts_us = Some(t_i64);
                }
                if let Some(tap) = self.oamd_tap.as_mut() {
                    // SAFETY: `buf` holds `n` valid compressed bytes from AMediaExtractor_readSampleData.
                    let packet = unsafe { std::slice::from_raw_parts(buf, n as usize) };
                    tap.push_packet(packet, Some(t_i64));
                }
                let t = t_i64 as u64;
                // SAFETY: queue n bytes.
                unsafe { AMediaCodec_queueInputBuffer(self.codec.0, iidx, 0, n as usize, t, 0) };
                // SAFETY: valid extractor.
                unsafe { AMediaExtractor_advance(self.ex.0) };
            }
            Ok(())
        }

        fn read_decoded_block_raw(&mut self) -> Result<Option<Vec<[f32; 8]>>> {
            let mut info = AMediaCodecBufferInfo::default();
            let mut idle = 0u32;
            while !self.eof {
                self.feed_input()?;
                // SAFETY: valid codec and live info struct.
                let r = unsafe { AMediaCodec_dequeueOutputBuffer(self.codec.0, &mut info, 10_000) };
                if r == INFO_TRY_AGAIN_LATER {
                    idle += 1;
                    if idle > 300 {
                        return Err(Error::Decode("platform decoder stalled"));
                    }
                    continue;
                }
                if r == INFO_OUTPUT_FORMAT_CHANGED {
                    // SAFETY: valid codec.
                    let p = unsafe { AMediaCodec_getOutputFormat(self.codec.0) };
                    if !p.is_null() {
                        let f = Format(p);
                        if let Some(rate) =
                            f.int(KEY_SAMPLE_RATE).and_then(|r| u32::try_from(r).ok())
                        {
                            self.rate = rate.clamp(8_000, 384_000);
                        }
                        if let Some(c) = f
                            .int(KEY_CHANNEL_COUNT)
                            .and_then(|c| usize::try_from(c).ok())
                            .filter(|c| (1..=24).contains(c))
                        {
                            self.channels = c;
                        }
                        let mask = f.int(KEY_CHANNEL_MASK).map_or(0, |m| m as u32);
                        self.route = CanonicalRoute::from_android_mask(mask, self.channels)?;
                        self.encoding = f.int(KEY_PCM_ENCODING).unwrap_or(encoding::PCM_16BIT);
                    }
                    continue;
                }
                if r < 0 {
                    continue;
                }
                let oidx = r as usize;
                let mut cap = 0usize;
                // SAFETY: oidx was dequeued above.
                let base = unsafe { AMediaCodec_getOutputBuffer(self.codec.0, oidx, &mut cap) };
                let off = usize::try_from(info.offset).unwrap_or(0);
                let size = usize::try_from(info.size).unwrap_or(0);
                let pcm = if base.is_null() || off.saturating_add(size) > cap || size == 0 {
                    Vec::new()
                } else {
                    // SAFETY: [off, off + size) lies inside `cap`-byte buffer.
                    let bytes = unsafe { std::slice::from_raw_parts(base.add(off), size) };
                    pcm_to_f32(bytes, self.encoding)?
                };
                // SAFETY: releases buffer dequeued above.
                unsafe { AMediaCodec_releaseOutputBuffer(self.codec.0, oidx, false) };
                if info.flags & BUFFER_FLAG_END_OF_STREAM != 0 {
                    self.eof = true;
                }
                let mut out = self.route.map_interleaved(&pcm);
                if out.is_empty() {
                    continue;
                }
                if let Some(target) = self.discard_until {
                    let rel_us = info
                        .presentation_time_us
                        .saturating_sub(self.first_pts_us.unwrap_or(0))
                        .max(0);
                    let start = (i128::from(rel_us) * i128::from(self.rate) + 500_000) / 1_000_000;
                    let start = u64::try_from(start).unwrap_or(0);
                    let end = start.saturating_add(out.len() as u64);
                    if end <= target {
                        continue;
                    }
                    let drop = usize::try_from(target.saturating_sub(start)).unwrap_or(0);
                    out.drain(..drop.min(out.len()));
                    self.discard_until = None;
                    if out.is_empty() {
                        continue;
                    }
                }
                return Ok(Some(out));
            }
            Ok(None)
        }

        pub fn next_block(&mut self) -> Result<Option<DecodedMediaBlock>> {
            loop {
                let raw = if let Some(first) = self.queued_first.take() {
                    first
                } else {
                    match self.read_decoded_block_raw()? {
                        Some(r) => r,
                        None => return Ok(None),
                    }
                };
                let out_frames = match self.resampler.as_mut() {
                    Some(rs) => {
                        let r = rs.process_8ch(&raw);
                        if r.is_empty() {
                            continue;
                        }
                        r
                    }
                    None => raw,
                };
                let start = self.sample_cursor;
                let end = start.saturating_add(out_frames.len() as u64);
                self.sample_cursor = end;
                let oamd_updates = self
                    .oamd_tap
                    .as_mut()
                    .map(|t| t.take_updates_until(end))
                    .unwrap_or_default();
                return Ok(Some(DecodedMediaBlock {
                    start_sample: start,
                    frames_full: out_frames,
                    frames_dyn_only: None,
                    oamd_updates,
                }));
            }
        }

        pub fn seek_sample(&mut self, target_48k: u64) -> Result<u64> {
            let native_target = ((u128::from(target_48k) * u128::from(self.rate) + 24_000)
                / u128::from(TARGET_SAMPLE_RATE)) as u64;
            let rel_us =
                i64::try_from(u128::from(native_target) * 1_000_000 / u128::from(self.rate.max(1)))
                    .unwrap_or(i64::MAX);
            let us = self.first_pts_us.unwrap_or(0).saturating_add(rel_us);
            // SAFETY: valid extractor and codec.
            unsafe {
                AMediaExtractor_seekTo(self.ex.0, us, SEEK_PREVIOUS_SYNC);
                AMediaCodec_flush(self.codec.0);
            }
            self.input_done = false;
            self.eof = false;
            self.queued_first = None;
            self.discard_until = Some(native_target);
            if let Some(rs) = self.resampler.as_mut() {
                rs.reset();
            }
            if let Some(tap) = self.oamd_tap.as_mut() {
                tap.seek_to_sample(target_48k);
            }
            self.sample_cursor = target_48k;
            Ok(target_48k)
        }
    }
}

/// Deterministic integration-test helper exercising [`AtmosDualState::render_one_aligned`]
/// with a real 5.1 loudspeaker bed (`ObjectAnchor::Speaker` FL/FR/FC/Ls/Rs + LFE) AND an
/// active moving `ObjectAnchor::Dynamic` object at OAMD room coordinate `(obj_x, obj_y, obj_z)`.
#[doc(hidden)]
pub fn test_dual_bridge_bed_vs_dynamic_isolation(
    obj_x: f64,
    obj_y: f64,
    obj_z: f64,
) -> Result<DecodedMediaBlock> {
    use openjoc_joc::{DecodedJocFrame, JocFrame, JocHeader, ReconstructionBasis};
    use openjoc_oamd::{
        BedAssignment, ContentDescription, Distance, Gain, MetadataBlockTiming, MetadataTiming,
        OamdContentPrefix, OamdElement, OamdElementMetadata, OamdPayload, ObjectBasicInfo,
        ObjectClass, ObjectElement, ObjectRenderInfo, ObjectUpdate, Position3, PositionCoding,
        StandardPositionBits,
    };
    use openjoc_scene::{ProgrammeLayout, SampleRange};

    let sample_count = 1536usize;
    let mut state = AtmosDualState::new()?;
    state.sample_rate = TARGET_SAMPLE_RATE;
    state.has_dynamic_objects = true;
    state.atmos_total_object_count = 7;
    state.base_coordinates = Some(vec![
        BaseFullBandCoordinate::Left,
        BaseFullBandCoordinate::Right,
        BaseFullBandCoordinate::Centre,
        BaseFullBandCoordinate::LeftSurround,
        BaseFullBandCoordinate::RightSurround,
    ]);

    // Bed channels (FL, FR, FC, Ls, Rs) carry a 220 Hz tone; LFE carries a 60 Hz tone.
    // Dynamic object carries a distinct 1000 Hz tone panned to (obj_x, obj_y, obj_z).
    let mut base_ch = vec![vec![0.0f64; sample_count]; 5];
    let mut lfe = vec![0.0f64; sample_count];
    let mut dyn_row = vec![0.0f64; sample_count];
    for i in 0..sample_count {
        let t = i as f64 / f64::from(TARGET_SAMPLE_RATE);
        let bed_sig = (2.0 * std::f64::consts::PI * 220.0 * t).sin() * 0.35;
        base_ch[0][i] = bed_sig; // FL
        base_ch[1][i] = bed_sig * 0.5; // FR
        base_ch[2][i] = bed_sig * 0.8; // FC
        base_ch[3][i] = bed_sig * 0.4; // Ls
        base_ch[4][i] = bed_sig * 0.4; // Rs
        lfe[i] = (2.0 * std::f64::consts::PI * 60.0 * t).sin() * 0.5;
        dyn_row[i] = (2.0 * std::f64::consts::PI * 1000.0 * t).sin() * 0.4;
    }

    let base = DecodedAccessUnitPcm {
        sample_rate: TARGET_SAMPLE_RATE,
        samples: sample_count as u16,
        channel_locations: vec![
            ChannelLocation::Left,
            ChannelLocation::Right,
            ChannelLocation::Centre,
            ChannelLocation::LeftSurround,
            ChannelLocation::RightSurround,
        ],
        channels: base_ch,
        lfe_location: Some(ChannelLocation::Lfe(0)),
        lfe: Some(lfe),
        downmix: DownmixMetadata::default(),
        dialnorm: DialnormState::default(),
        dialnorm_segments: Vec::new(),
    };

    // 5.1 standard bed (FL, FR, FC, LFE, Ls, Rs) + 1 dynamic object = 7 objects.
    let prefix = OamdContentPrefix {
        syntax_version: 0,
        object_count: 7,
        content: ContentDescription::Mixed {
            bed_channel_distribute: Some(false),
            beds: vec![BedAssignment::Standard(0x03C0)],
            intermediate_spatial_format: None,
            dynamic_objects: Some(1),
        },
        alternate_object_data_present: false,
        element_count: 1,
        consumed_bits: 0,
    };

    let bed_update = ObjectUpdate {
        active: true,
        basic: ObjectBasicInfo {
            gain: Gain::Decibels(0),
            priority: 0.0,
        },
        render: ObjectRenderInfo::DEFAULT,
        additional_table_data: None,
    };
    let mut dyn_render = ObjectRenderInfo::DEFAULT;
    dyn_render.position = Position3 {
        x: obj_x,
        y: obj_y,
        z: obj_z,
    };
    dyn_render.position_coding = PositionCoding::Absolute(StandardPositionBits {
        x: (obj_x.clamp(0.0, 1.0) * 62.0).round() as u8,
        y: (obj_y.clamp(0.0, 1.0) * 62.0).round() as u8,
        z: (obj_z.clamp(-1.0, 1.0) * 15.0).round() as i8,
    });
    dyn_render.distance = Distance::InsideRoom;
    let dyn_update = ObjectUpdate {
        active: true,
        basic: ObjectBasicInfo {
            gain: Gain::Decibels(0),
            priority: 0.0,
        },
        render: dyn_render,
        additional_table_data: None,
    };

    let mut object_classes = vec![ObjectClass::BedOrIsf; 6];
    object_classes.push(ObjectClass::Dynamic);
    let mut updates = vec![vec![bed_update]; 6];
    updates.push(vec![dyn_update]);

    let frame = DecodedPayloadFrame {
        frame_index: 0,
        sample_rate: TARGET_SAMPLE_RATE,
        sample_range: SampleRange::new(0, sample_count as u64)
            .map_err(|_| Error::Internal("sample range"))?,
        joc: JocFrame {
            header: JocHeader {
                downmix_index: 0,
                channel_count: 5,
                object_count_bits: 0,
                object_count: 1,
                extension_index: 0,
            },
            clip_gain_x_bits: 0,
            clip_gain_y_bits: 0,
            sequence_count: 0,
            objects: Vec::new(),
        },
        oamd: OamdPayload {
            prefix: prefix.clone(),
            object_classes,
            elements: vec![OamdElementMetadata {
                id: 1,
                alternate_data_id: None,
                discard_unknown: false,
                element: OamdElement::Objects(ObjectElement {
                    timing: MetadataTiming {
                        sample_offset: 0,
                        blocks: vec![MetadataBlockTiming {
                            start_sample: 0,
                            ramp_duration: 0,
                        }],
                    },
                    objects: updates,
                    consumed_bits: 0,
                }),
            }],
            consumed_bits: 0,
        },
        decoded: DecodedJocFrame {
            reconstruction_qmf: Vec::new(),
            reconstruction_basis: ReconstructionBasis {
                rows: vec![dyn_row],
            },
            stages: Vec::new(),
            state_reset: true,
        },
        programme_layout: ProgrammeLayout::from_prefix(&prefix)
            .map_err(|_| Error::Internal("programme layout"))?,
        decoded_joc_binding: None,
    };

    let anchors = frame
        .oamd
        .prefix
        .object_anchors()
        .map_err(|_| Error::Decode("anchors"))?;
    let dynamic_row_mask: Vec<bool> = anchors
        .iter()
        .filter_map(|anchor| match anchor {
            ObjectAnchor::Dynamic => Some(true),
            ObjectAnchor::IntermediateSpatial(_) => Some(false),
            ObjectAnchor::Speaker(_) => None,
        })
        .collect();
    state.record_oamd_updates(&frame, &anchors);
    let (frames_full, frames_dyn_only) =
        state.render_one_aligned(&frame, &base, &dynamic_row_mask)?;
    let oamd_updates = state.oamd_pending.into_iter().collect();
    Ok(DecodedMediaBlock {
        start_sample: 0,
        frames_full,
        frames_dyn_only,
        oamd_updates,
    })
}

#[cfg(test)]
mod bed_classifier_tests {
    #![allow(clippy::unwrap_used, clippy::indexing_slicing)]
    use super::*;

    fn sample(object_id: i32, x: f32, y: f32, z: f32) -> OamdObjectSample {
        OamdObjectSample {
            object_id,
            start_sample: 0,
            ramp_samples: 0,
            x,
            y,
            z,
            gain_db: 0.0,
            kind: OamdElementKind::DynamicObject,
            active: true,
        }
    }

    #[test]
    fn elements_are_split_into_bed_static_and_dynamic() {
        use OamdElementKind::{Bed, DynamicObject, StaticObject};
        let mut c = BedObjectClassifier::default();
        for i in 0..200 {
            // Object 1: front-left speaker for the whole track.
            c.observe(&sample(1, 0.0, 0.0, 0.0));
            // Object 5: reports the origin for 5% of the track, then parks at Ls.
            let p5 = if i < 10 { (0.0, 0.0) } else { (0.0, 0.5) };
            c.observe(&sample(5, p5.0, p5.1, 0.0));
            // Object 7: top-middle-left, idle at the origin 6% of the time, 2% elsewhere.
            let p7 = match i {
                0..=11 => (0.0, 0.0, 0.0),
                12..=15 => (0.0, 0.7, 0.5),
                _ => (0.0, 0.5, 1.0),
            };
            c.observe(&sample(7, p7.0, p7.1, p7.2));
            // Object 8: holds a point inside the room (not a speaker position).
            c.observe(&sample(8, 0.3, 0.4, 0.5));
            // Object 9: hops between back-left floor and back-left top, ~50/50.
            let z9 = if (i / 25) % 2 == 0 { 0.0 } else { 1.0 };
            c.observe(&sample(9, 0.0, 1.0, z9));
            // Object 12: idle at the origin, active away from it 10% of the time.
            let p12 = if i % 10 == 0 { (1.0, 0.5) } else { (0.0, 0.0) };
            c.observe(&sample(12, p12.0, p12.1, 0.0));
            // Object 13: continuous sweep across the room.
            c.observe(&sample(13, i as f32 / 200.0, 0.5, 0.5));
        }
        let m = c.finish().unwrap();
        assert_eq!(m.kind(1), Bed);
        assert_eq!(m.kind(5), Bed);
        assert_eq!(m.kind(7), Bed);
        assert_eq!(m.kind(8), StaticObject);
        assert_eq!(m.kind(9), DynamicObject);
        assert_eq!(m.kind(12), DynamicObject);
        assert_eq!(m.kind(13), DynamicObject);
        assert_eq!(m.kind(0), DynamicObject, "never-seen objects are dynamic");
        assert_eq!(m.bed_count(), 3);
        assert!(!m.is_bed(8), "static objects are objects, not bed");
    }

    #[test]
    fn bed_speaker_cells_are_on_a_wall_at_ear_or_ceiling_height() {
        assert!(is_bed_speaker_cell([0, 0, 0]));
        assert!(is_bed_speaker_cell([3, 10, 0]));
        assert!(is_bed_speaker_cell([10, 5, 10]));
        assert!(!is_bed_speaker_cell([5, 5, 0]), "room centre is no speaker");
        assert!(
            !is_bed_speaker_cell([0, 5, 5]),
            "mid-height wall point is no speaker"
        );
    }

    #[test]
    fn too_little_evidence_classifies_nothing() {
        let mut c = BedObjectClassifier::default();
        for _ in 0..(BED_MIN_UPDATES - 1) {
            c.observe(&sample(3, 0.5, 0.0, 0.0));
        }
        assert!(c.finish().is_none());
    }

    #[test]
    fn non_finite_and_negative_ids_are_ignored() {
        let mut c = BedObjectClassifier::default();
        c.observe(&sample(-1, 0.0, 0.0, 0.0));
        c.observe(&sample(2, f32::NAN, 0.0, 0.0));
        assert!(c.totals.iter().all(|&t| t == 0));
    }
}
