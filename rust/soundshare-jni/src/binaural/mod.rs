//! Native runtime & JNI bridge for SoundShare Spatial 7.1 / Atmos (`NativeBinauralEngine`).

pub mod decoder;
pub mod engine;
pub mod jni_binaural;

pub use decoder::{
    select_dolby_with_preference, select_dolby_with_tiers,
    test_dual_bridge_bed_vs_dynamic_isolation, AtmosDecoderPreference, BinauralMediaDecoder,
    DecodedMediaBlock, DolbyDecodeStatusCode, DolbyDecodeTier, MediaProbeInfo, MediaTrackMeta,
    OamdElementKind, OamdObjectSample, OamdTap, Tier1ProbeInfo,
};
pub use engine::{
    BinauralEvent, BinauralRuntime, BinauralSink, SharedTelemetry, TelemetrySnapshot, EV_ERROR,
    EV_PACK_LOADED, EV_SELF_CHECK, EV_STATE, EV_TRACK_INFO, TELEMETRY_SCALAR_COUNT,
};
pub use jni_binaural::BINAURAL_ABI_VERSION;
