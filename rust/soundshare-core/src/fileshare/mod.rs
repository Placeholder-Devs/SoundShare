//! File Share sync v2 ("FS2", Phase 4, `docs/FILESHARE_SYNC_SPEC.md`): stereo party playback.
//! Every device plays the **whole stereo track** of the shared queue on one host-defined
//! timeline. There are no surround roles and no upmix here.
//!
//! - [`timeline`]: the host-authoritative track timeline and its scheduler (play, pause,
//!   seek, track change, gapless auto-advance).
//! - [`msg`]: the FS2 control messages carried in the SURROUND §6 secure envelope (CTRL stream).
//! - [`stereo`]: two lockstep mono [`crate::playout::Playout`]s that share every PLL decision,
//!   so the left and right channels stay sample-aligned. The mono D15 playout is unchanged.
//!
//! Timing reuses the surround engine as is: the Min-RTT Kalman clock (§10), the seeded drift PLL
//! (D15) and the §11.2.4 step gate, driven by AAudio timestamps.

pub mod msg;
pub mod stereo;
pub mod timeline;

/// TCP control port (SPAKE2 handshake, then encrypted control and file transfer).
pub const FS_PORT_CTRL: u16 = 5014;
/// UDP clock port (the SURROUND §10 messages in the §6 envelope).
pub const FS_PORT_CLOCK: u16 = 5015;
/// Every track is decoded and played at this rate; positions are in these samples.
pub const FS_RATE: u32 = 48_000;
/// Most queue entries a session holds.
pub const FS_MAX_QUEUE: usize = 1000;
/// Largest file that can be shared (1 GiB).
pub const FS_MAX_FILE: u64 = 1 << 30;
/// File bytes per FILE_DATA message: fits the 4096-byte TCP frame with headers and AEAD tag.
pub const FS_CHUNK: usize = 3584;
/// Protocol marker in FS_SESSION_INFO: tells an FS2 session from a surround one on the wire.
pub const FS_MAGIC: u32 = 0x5353_4632; // "SSF2"
/// FS2 protocol version.
pub const FS_PROTO: u8 = 1;
