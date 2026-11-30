//! Every protocol constant and §14 limit, as checked constants (SPEC §1.2, §3, §5, §6, §8, §10,
//! §11, §13, §14). Nothing else in the crate hard-codes these numbers.

/// Wire magic "SS51" (SPEC §1.2).
pub const MAGIC: u32 = 0x5353_3531;
/// Wire protocol version (SPEC §19).
pub const PROTO_VER: u8 = 1;
/// Secure envelope header version byte (SPEC §6.1).
pub const ENVELOPE_VERSION: u8 = 0x01;

// ---- Ports (SPEC §1.2 / §3). Distinct from every legacy port 5000-5007. ----
/// TCP pairing / control.
pub const PORT_CTRL: u16 = 5010;
/// UDP lossless audio + 4:1 XOR FEC.
pub const PORT_AUDIO: u16 = 5011;
/// UDP clock sync.
pub const PORT_CLOCK: u16 = 5012;
/// UDP discovery.
pub const PORT_DISCOVERY: u16 = 5013;
/// Legacy ports the surround system must never bind (SPEC §1.1).
pub const LEGACY_PORTS: core::ops::RangeInclusive<u16> = 5000..=5007;

// ---- Audio format (SPEC §8.1). ----
/// The only sample rate in v1.
pub const SAMPLE_RATE: u32 = 48_000;
/// Number of wire channels / roles (SPEC §12.1).
pub const NUM_ROLES: usize = 6;
/// Role value meaning "standby" (ROLE_ASSIGN) or "any free" (ROLE_REQUEST).
pub const ROLE_NONE: u8 = 0xFF;
/// Extra lead added to `start_pts_us` (SPEC §8.1).
pub const STREAM_START_LEAD_US: u64 = 50_000;

// ---- Peers and handshakes (SPEC §5.5, §14). ----
/// Maximum authenticated peers.
pub const MAX_PEERS: usize = 6;
/// Maximum concurrent handshakes in total.
pub const MAX_HANDSHAKES_TOTAL: usize = 2;
/// Maximum concurrent handshakes per source IP.
pub const MAX_HANDSHAKES_PER_IP: usize = 1;
/// Handshake timeout from `accept()`.
pub const HANDSHAKE_TIMEOUT_US: u64 = 5_000_000;
/// Keepalive period after authentication.
pub const KEEPALIVE_INTERVAL_US: u64 = 2_000_000;
/// Post-auth read timeout.
pub const POST_AUTH_READ_TIMEOUT_US: u64 = 10_000_000;
/// Accept loops poll with this timeout and check a running flag (SPEC §14).
pub const ACCEPT_POLL_TIMEOUT_MS: u64 = 1_000;
/// Failed confirmations against one code before it rotates (SPEC §5.1).
pub const CODE_ROTATE_AFTER_FAILS: u32 = 5;
/// Failed confirmations from one IP before it is banned (SPEC §5.1).
pub const IP_BAN_AFTER_FAILS: u32 = 3;
/// IP ban duration.
pub const IP_BAN_US: u64 = 60_000_000;
/// Number of pairing codes (000000-999999).
pub const PAIRING_CODE_SPACE: u32 = 1_000_000;

// ---- Names (SPEC §5.3, §14). ----
/// Maximum name length in bytes (valid UTF-8 or rejected).
pub const NAME_MAX: usize = 32;

// ---- TCP framing (SPEC §5.2, §6.4). ----
/// Minimum TCP frame body length.
pub const TCP_FRAME_MIN: usize = 1;
/// Maximum TCP frame body length.
pub const TCP_FRAME_MAX: usize = 4096;
/// Secure header length (SPEC §6.1).
pub const SECURE_HEADER_LEN: usize = 20;
/// Poly1305 tag length.
pub const TAG_LEN: usize = 16;
/// Envelope overhead = header + tag.
pub const ENVELOPE_OVERHEAD: usize = SECURE_HEADER_LEN + TAG_LEN;
/// Maximum control plaintext (4096 - 36).
pub const CTRL_PLAINTEXT_MAX: usize = TCP_FRAME_MAX - ENVELOPE_OVERHEAD;

// ---- UDP (SPEC §3, §8.6). ----
/// Maximum UDP datagram any sender may emit (1500 MTU - 28).
pub const UDP_MAX_DATAGRAM: usize = 1472;
/// Fixed receive buffer size.
pub const UDP_RECV_BUF: usize = 1500;

// ---- Audio packets (SPEC §8.2-§8.4, §9). ----
/// Inner AUDIO_DATA header length.
pub const AUDIO_HEADER_LEN: usize = 32;
/// AUDIO_PARITY header length.
pub const PARITY_HEADER_LEN: usize = 12;
/// Maximum AUDIO_DATA payload.
pub const AUDIO_PAYLOAD_MAX: usize = 1400;
/// Maximum encoded FLAC frame before the PCM fallback rule applies.
pub const FLAC_FRAME_MAX: usize = 1400;
/// FLAC block size.
pub const FLAC_BLOCK: usize = 512;
/// Offset of the FEC-protected region in an AUDIO_DATA plaintext.
pub const FEC_REGION_OFFSET: usize = 9;
/// Region bytes preceding the payload (`32 - 9`).
pub const FEC_REGION_HEADER: usize = AUDIO_HEADER_LEN - FEC_REGION_OFFSET;
/// Maximum XOR length (23 + 1400).
pub const FEC_XOR_MAX: usize = FEC_REGION_HEADER + AUDIO_PAYLOAD_MAX;
/// Data packets per FEC group.
pub const FEC_GROUP: usize = 4;
/// AUDIO_SUBSCRIBE period (peer).
pub const SUBSCRIBE_INTERVAL_US: u64 = 1_000_000;
/// Host stops sending this long after the last subscribe.
pub const SUBSCRIBE_EXPIRY_US: u64 = 5_000_000;
/// PTS tolerance for received packets (SPEC §8.1).
pub const PTS_TOLERANCE_US: u64 = 1;

// ---- Session config (SPEC §7). ----
/// Minimum playout delay.
pub const PLAYOUT_DELAY_MS_MIN: u16 = 60;
/// Maximum playout delay.
pub const PLAYOUT_DELAY_MS_MAX: u16 = 500;
/// Default playout delay.
pub const PLAYOUT_DELAY_MS_DEFAULT: u16 = 150;
/// The only crossover frequency in v1.
pub const CROSSOVER_HZ: u16 = 140;
/// Role offset bounds (ROLE_ASSIGN / CAL_RESULT).
pub const ROLE_OFFSET_US_MIN: i32 = -100_000;
/// Role offset bounds (ROLE_ASSIGN / CAL_RESULT).
pub const ROLE_OFFSET_US_MAX: i32 = 100_000;

// ---- Peer scheduling (SPEC §11). ----
/// UI nudge step.
pub const NUDGE_STEP_US: i32 = 1_000;
/// Nudge bound (±).
pub const NUDGE_US_MAX: i32 = 50_000;
/// Device latency bound (0..=).
pub const DEVICE_LATENCY_US_MAX: i32 = 200_000;
/// D23: `role_offset_us + nudge_us` (the total positive shift) must not exceed this.
pub const POSITIVE_SHIFT_US_MAX: i64 = 100_000;
/// Decode margin before the write cursor (SPEC §11.3).
pub const DECODE_MARGIN_US: u64 = 5_000;
/// Decode margin in samples.
pub const DECODE_MARGIN_SAMPLES: usize = 240;
/// Concealment / resync crossfade length (2 ms).
pub const FADE_SAMPLES: usize = 96;
/// Extra jitter-buffer headroom beyond the playout delay (SPEC §14).
pub const JITTER_EXTRA_MS: u32 = 100;

/// Jitter buffer capacity in samples: `(playout_delay_ms + 100 ms)` at 48 kHz (SPEC §14).
pub const fn jitter_capacity_samples(playout_delay_ms: u16) -> usize {
    ((playout_delay_ms as u32 + JITTER_EXTRA_MS) * (SAMPLE_RATE / 1000)) as usize
}

// ---- Clock sync (SPEC §10). ----
/// Fast request rate after auth or a network change.
pub const CLOCK_FAST_HZ: u32 = 20;
/// Steady request rate.
pub const CLOCK_SLOW_HZ: u32 = 4;
/// Duration of the fast phase.
pub const CLOCK_FAST_PHASE_US: u64 = 3_000_000;
/// Samples with an RTT above this are dropped.
pub const CLOCK_MAX_RTT_US: i64 = 100_000;

// ---- Rate limits (SPEC §4, §6.2, §8.5, §10, §14). ----
/// Discovery replies per second, total.
pub const DISCOVERY_REPLIES_PER_S_TOTAL: u32 = 20;
/// Discovery replies per second, per source IP.
pub const DISCOVERY_REPLIES_PER_S_PER_IP: u32 = 2;
/// CLOCK_REQ accepted per second per peer.
pub const CLOCK_REQ_PER_S_PER_PEER: u32 = 50;
/// AUDIO_SUBSCRIBE accepted per second per peer.
pub const SUBSCRIBE_PER_S_PER_PEER: u32 = 5;
/// Tag failures per second from one IP above which it is ignored.
pub const TAG_FAIL_PER_S_THRESHOLD: u32 = 100;
/// Ignore period after the tag-failure threshold is exceeded.
pub const TAG_FAIL_IGNORE_US: u64 = 30_000_000;
/// Rate-limiter window.
pub const RATE_WINDOW_US: u64 = 1_000_000;

// ---- Replay / seq (SPEC §6.2, §6.3). ----
/// UDP replay window size.
pub const REPLAY_WINDOW: u64 = 256;
/// A sender reaching this seq MUST close the session.
pub const SEQ_LIMIT: u64 = 1 << 63;

// ---- Calibration (SPEC §13, §14). ----
/// Hard cap on calibration capture samples.
pub const CAL_MAX_SAMPLES: usize = 240_000;
/// Slot spacing.
pub const CAL_SLOT_US: u64 = 500_000;
/// Lead between CAL_ARM and capture start.
pub const CAL_ARM_LEAD_US: u64 = 1_500_000;
/// Silence window starts this long before capture start.
pub const CAL_SILENCE_PRE_US: u64 = 200_000;
/// Analysis window before the nominal chirp time.
pub const CAL_WINDOW_PRE_US: u64 = 50_000;
/// Analysis window after the nominal chirp time.
pub const CAL_WINDOW_POST_US: u64 = 350_000;
/// CAL_REPORT timeout after the capture ends.
pub const CAL_REPORT_TIMEOUT_US: u64 = 5_000_000;
/// Maximum calibration slots.
pub const CAL_MAX_SLOTS: usize = 6;
/// Maximum resulting role offset after calibration.
pub const CAL_OFFSET_MAX_US: i64 = 100_000;

// ---- Sources (SPEC §12.1). ----
/// More source channels than this are rejected (`ERR_UNSUPPORTED`).
pub const MAX_SOURCE_CHANNELS: usize = 8;

// Compile-time checks of the §8.6 / §14 size budget: the largest data and parity datagrams
// stay within the 1472-byte UDP limit, and the control plaintext fits a 4096-byte frame.
const _: () = assert!(ENVELOPE_OVERHEAD + AUDIO_HEADER_LEN + AUDIO_PAYLOAD_MAX <= UDP_MAX_DATAGRAM);
const _: () = assert!(ENVELOPE_OVERHEAD + PARITY_HEADER_LEN + FEC_XOR_MAX <= UDP_MAX_DATAGRAM);
const _: () = assert!(ENVELOPE_OVERHEAD + CTRL_PLAINTEXT_MAX == TCP_FRAME_MAX);
const _: () = assert!(UDP_MAX_DATAGRAM < UDP_RECV_BUF);
const _: () = assert!(FLAC_FRAME_MAX <= AUDIO_PAYLOAD_MAX);
const _: () = assert!(DECODE_MARGIN_SAMPLES >= FADE_SAMPLES);

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn surround_ports_are_distinct_from_legacy() {
        for p in [PORT_CTRL, PORT_AUDIO, PORT_CLOCK, PORT_DISCOVERY] {
            assert!(!LEGACY_PORTS.contains(&p));
        }
        assert_eq!(MAGIC.to_be_bytes(), *b"SS51");
        assert_ne!(MAGIC, 0x5353_4844); // legacy SSHD
        assert_ne!(MAGIC, 0x5353_4644); // legacy SSFD
    }

    #[test]
    fn derived_limits() {
        assert_eq!(CTRL_PLAINTEXT_MAX, 4060);
        assert_eq!(FEC_REGION_HEADER, 23);
        assert_eq!(FEC_XOR_MAX, 1423);
        assert_eq!(jitter_capacity_samples(150), 250 * 48);
        assert_eq!(jitter_capacity_samples(500), 600 * 48);
        assert_eq!(ENVELOPE_OVERHEAD + PARITY_HEADER_LEN + FEC_XOR_MAX, 1471);
        assert_eq!(DECODE_MARGIN_SAMPLES as u64, DECODE_MARGIN_US * 48 / 1000);
    }
}
