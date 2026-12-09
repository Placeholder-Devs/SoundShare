//! Canonical 7.1 surround channel layout, spatial modes, 5.1->7.1 mapping, and telemetry contracts.

use crate::dsp::MINUS_3DB;

/// Internal DSP sample rate (48 kHz).
pub const SAMPLE_RATE_48K: u32 = 48_000;
/// Processing block size in frames per channel.
pub const BLOCK_SIZE: usize = 256;
/// Total 7.1 channels (`FL, FR, FC, LFE, BL, BR, SL, SR`).
pub const NUM_71_CHANNELS: usize = 8;
/// Directional speaker count excluding LFE (`FL, FR, FC, BL, BR, SL, SR`).
pub const DIRECTIONAL_COUNT: usize = 7;

/// Standard 7.1 surround channel layout matching `BinauralUiState.Speaker71` and OpenJOC `"7.1"`.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash)]
#[repr(u8)]
pub enum Speaker71 {
    Fl = 0,
    Fr = 1,
    Fc = 2,
    Lfe = 3,
    Bl = 4,
    Br = 5,
    Sl = 6,
    Sr = 7,
}

impl Speaker71 {
    /// All 8 channels in canonical index order `0..8`.
    pub const ALL: [Self; NUM_71_CHANNELS] = [
        Self::Fl,
        Self::Fr,
        Self::Fc,
        Self::Lfe,
        Self::Bl,
        Self::Br,
        Self::Sl,
        Self::Sr,
    ];

    /// The 7 directional channels (`FL, FR, FC, BL, BR, SL, SR`) in HRIR filter index order `0..7`.
    pub const DIRECTIONAL: [Self; DIRECTIONAL_COUNT] = [
        Self::Fl,
        Self::Fr,
        Self::Fc,
        Self::Bl,
        Self::Br,
        Self::Sl,
        Self::Sr,
    ];

    /// Horizontal directional speakers ordered clockwise from front center (`0°`).
    pub const HORIZONTAL_CLOCKWISE: [Self; DIRECTIONAL_COUNT] = [
        Self::Fc,
        Self::Fr,
        Self::Sr,
        Self::Br,
        Self::Bl,
        Self::Sl,
        Self::Fl,
    ];

    /// Canonical 0..7 buffer index.
    #[inline]
    pub const fn index(self) -> usize {
        self as usize
    }

    /// Index in `0..7` for directional channels, or `None` for `Lfe`.
    #[inline]
    pub const fn directional_index(self) -> Option<usize> {
        match self {
            Self::Fl => Some(0),
            Self::Fr => Some(1),
            Self::Fc => Some(2),
            Self::Lfe => None,
            Self::Bl => Some(3),
            Self::Br => Some(4),
            Self::Sl => Some(5),
            Self::Sr => Some(6),
        }
    }

    /// Azimuth angle in degrees (`0°` = front, `+` = right, `-` = left).
    #[inline]
    pub const fn azimuth_deg(self) -> f32 {
        match self {
            Self::Fl => -30.0,
            Self::Fr => 30.0,
            Self::Fc => 0.0,
            Self::Lfe => 0.0,
            Self::Bl => -135.0,
            Self::Br => 135.0,
            Self::Sl => -90.0,
            Self::Sr => 90.0,
        }
    }

    /// Bitmask bit (`1 << channel_index`).
    #[inline]
    pub const fn mask_bit(self) -> u8 {
        1u8 << (self as u8)
    }

    /// Resolves a canonical channel index `0..=7`.
    #[inline]
    pub const fn from_index(index: u8) -> Option<Self> {
        match index {
            0 => Some(Self::Fl),
            1 => Some(Self::Fr),
            2 => Some(Self::Fc),
            3 => Some(Self::Lfe),
            4 => Some(Self::Bl),
            5 => Some(Self::Br),
            6 => Some(Self::Sl),
            7 => Some(Self::Sr),
            _ => None,
        }
    }
}

/// Spatial rendering mode.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
#[repr(u8)]
pub enum SpatialMode {
    Bypass = 0,
    VirtualStereo = 1,
    Upmix71 = 2,
    Native71 = 3,
}

impl SpatialMode {
    #[inline]
    pub const fn from_u8(v: u8) -> Option<Self> {
        match v {
            0 => Some(Self::Bypass),
            1 => Some(Self::VirtualStereo),
            2 => Some(Self::Upmix71),
            3 => Some(Self::Native71),
            _ => None,
        }
    }
}

/// Strategy for mapping 5.1 surround pair `(Ls, Rs)` onto 7.1 `(SL/SR, BL/BR)`.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
#[repr(u8)]
pub enum Surround51Mapping {
    DualSpread = 0,
    SideOnly = 1,
    BackOnly = 2,
}

impl Surround51Mapping {
    #[inline]
    pub const fn from_u8(v: u8) -> Option<Self> {
        match v {
            0 => Some(Self::DualSpread),
            1 => Some(Self::SideOnly),
            2 => Some(Self::BackOnly),
            _ => None,
        }
    }
}

/// Maps one 5.1 frame `[FL, FR, FC, LFE, Ls, Rs]` into canonical 7.1 `[FL, FR, FC, LFE, BL, BR, SL, SR]`.
#[inline]
pub fn map_51_to_71(in6: &[f32; 6], mapping: Surround51Mapping) -> [f32; 8] {
    let split = MINUS_3DB as f32;
    let ls = in6[4];
    let rs = in6[5];
    let (bl, br, sl, sr) = match mapping {
        Surround51Mapping::DualSpread => (ls * split, rs * split, ls * split, rs * split),
        Surround51Mapping::SideOnly => (0.0, 0.0, ls, rs),
        Surround51Mapping::BackOnly => (ls, rs, 0.0, 0.0),
    };
    [in6[0], in6[1], in6[2], in6[3], bl, br, sl, sr]
}

/// HRIR WAV channel layout.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
#[repr(u8)]
pub enum HrirChannelLayout {
    HeSuVi14 = 0,
    HeSuVi7Symmetric = 1,
    Stereo2 = 2,
}

/// Right-side channel pairing order for 14-channel HeSuVi WAVs.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
#[repr(u8)]
pub enum HeSuViRightOrder {
    Auto = 0,
    IpsilateralFirst = 1,
    LeftFirst = 2,
    Split7_7 = 3,
}

impl HeSuViRightOrder {
    #[inline]
    pub const fn from_u8(v: u8) -> Option<Self> {
        match v {
            0 => Some(Self::Auto),
            1 => Some(Self::IpsilateralFirst),
            2 => Some(Self::LeftFirst),
            3 => Some(Self::Split7_7),
            _ => None,
        }
    }
}

/// Synthetic 7.1 test pattern selector.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
#[repr(u8)]
pub enum TestSourcePattern {
    Walk71 = 0,
    Orbit360 = 1,
    StereoChord = 2,
    PingOnly = 3,
    MovingObject = 4,
}

impl TestSourcePattern {
    #[inline]
    pub const fn from_u8(v: u8) -> Option<Self> {
        match v {
            0 => Some(Self::Walk71),
            1 => Some(Self::Orbit360),
            2 => Some(Self::StereoChord),
            3 => Some(Self::PingOnly),
            4 => Some(Self::MovingObject),
            _ => None,
        }
    }
}

/// Moving-object trajectory selector.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
#[repr(u8)]
pub enum ObjectTrajectory {
    ManualDrag = 0,
    Orbit360 = 1,
    Figure8 = 2,
    FrontToBack = 3,
    DiagonalSweep = 4,
}

impl ObjectTrajectory {
    #[inline]
    pub const fn from_u8(v: u8) -> Option<Self> {
        match v {
            0 => Some(Self::ManualDrag),
            1 => Some(Self::Orbit360),
            2 => Some(Self::Figure8),
            3 => Some(Self::FrontToBack),
            4 => Some(Self::DiagonalSweep),
            _ => None,
        }
    }
}

/// Acoustic frequency/transient band tracked in the spatial room visualizer.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
#[repr(u8)]
pub enum AcousticBand {
    LowMid = 0,
    VocalMid = 1,
    Presence = 2,
    AirFx = 3,
    Transient = 4,
}

/// Real-time parameters for [`super::Binaural71Engine`].
#[derive(Debug, Clone)]
pub struct BinauralParams {
    pub mode: SpatialMode,
    pub bypass: bool,
    pub mute_bed: bool,
    pub surround51_mapping: Surround51Mapping,
    pub headroom_db: f32,
    pub lfe_gain_db: f32,
    pub channel_gains_db: [f32; 8],
    pub mute_mask: u8,
    pub solo_channel: Option<u8>,
    /// Low-shelf bass boost on the binaural output in dB (`0..=12`).
    pub bass_boost_db: f32,
    /// Apply the fixed 10 m x 10 m room distance model (per-speaker delay + level) in the 7.1
    /// spatial modes (`Native71`, `Upmix71`). See [`super::room`].
    pub room_distance_model: bool,
}

impl Default for BinauralParams {
    fn default() -> Self {
        Self {
            mode: SpatialMode::Native71,
            bypass: false,
            mute_bed: false,
            surround51_mapping: Surround51Mapping::DualSpread,
            headroom_db: -3.0,
            lfe_gain_db: 0.0,
            channel_gains_db: [0.0; 8],
            mute_mask: 0,
            solo_channel: None,
            bass_boost_db: 0.0,
            room_distance_model: true,
        }
    }
}

/// Normalized 2D listener-centered room coordinate (`x`: `-1` L .. `+1` R, `y`: `-1` Back .. `+1` Front).
#[derive(Debug, Clone, Copy, Default, PartialEq)]
pub struct SpatialPoint {
    pub x: f32,
    pub y: f32,
    pub active: bool,
}

/// Per-band spatial acoustic object estimate.
#[derive(Debug, Clone, Copy, Default, PartialEq)]
pub struct AcousticObjectEstimate {
    pub band: u8,
    pub x: f32,
    pub y: f32,
    pub energy_db: f32,
    pub confidence: f32,
    pub active: bool,
}

/// Real-time telemetry emitted by [`super::Binaural71Engine`] with zero heap allocations.
#[derive(Debug, Clone)]
pub struct BinauralTelemetry {
    pub left_rms_db: f32,
    pub right_rms_db: f32,
    pub left_peak_db: f32,
    pub right_peak_db: f32,
    pub ild_db: f32,
    pub channel_rms_db: [f32; 8],
    pub channel_gains_linear: [f32; 8],
    pub tracked_object: SpatialPoint,
    pub lfe_pulse_level: f32,
    pub objects: [AcousticObjectEstimate; 4],
    pub active_band_count: u8,
    pub active_speaker_mask: u8,
    pub moving_object_mask: u8,
    pub pinged_speaker: Option<u8>,
    pub mute_bed_active: bool,
}

impl Default for BinauralTelemetry {
    fn default() -> Self {
        Self {
            left_rms_db: -96.0,
            right_rms_db: -96.0,
            left_peak_db: -96.0,
            right_peak_db: -96.0,
            ild_db: 0.0,
            channel_rms_db: [-96.0; 8],
            channel_gains_linear: [1.0; 8],
            tracked_object: SpatialPoint::default(),
            lfe_pulse_level: 0.0,
            objects: [AcousticObjectEstimate::default(); 4],
            active_band_count: 0,
            active_speaker_mask: 0,
            moving_object_mask: 0,
            pinged_speaker: None,
            mute_bed_active: false,
        }
    }
}
