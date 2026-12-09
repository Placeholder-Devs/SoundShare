//! Pure-Rust HRIR 7.1 binaural spatializer & acoustic room tracker (`#![forbid(unsafe_code)]`).

pub mod bass;
pub mod convolver;
pub mod engine;
pub mod hrir;
pub mod layout71;
pub mod limiter;
pub mod room;
pub mod self_check;
pub mod test_sources;
pub mod tracker;
pub mod upmix71;

pub use convolver::{BAND_COUNT, DEFAULT_MAX_PARTITIONS, PartitionedConvolver, PreparedHrir, prepare_hrir_pack};
pub use engine::Binaural71Engine;
pub use hrir::{HrirPack, parse_hrir_wav_bytes};
pub use layout71::{
    AcousticBand, AcousticObjectEstimate, BLOCK_SIZE, BinauralParams, BinauralTelemetry,
    DIRECTIONAL_COUNT, HeSuViRightOrder, HrirChannelLayout, NUM_71_CHANNELS, ObjectTrajectory,
    SAMPLE_RATE_48K, SpatialMode, SpatialPoint, Speaker71, Surround51Mapping, TestSourcePattern,
    map_51_to_71,
};
pub use bass::{BassBoost, MAX_BASS_BOOST_DB};
pub use limiter::SoftLimiter;
pub use room::{RoomDistanceModel, ROOM_DEPTH_M, ROOM_WIDTH_M};
pub use self_check::{HrirSelfCheckReport, run_hrir_self_check};
pub use test_sources::{MovingObjectTestSource, Synthetic71TestSource};
pub use tracker::{MultiBandObjectTracker, SpatialCentroidTracker};
pub use upmix71::StereoUpmixer;
