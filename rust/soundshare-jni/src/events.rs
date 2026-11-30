//! Engine → Java events (SPEC §16.3). Engines emit `Event`s into an `EventSink`; the JNI sink
//! forwards them on the single `ss51-cb` thread. Tests use `RecordingSink`.

use std::sync::Mutex;

/// §16.6 states.
pub mod state {
    pub const IDLE: i32 = 0;
    pub const DISCOVERING: i32 = 1;
    pub const CONNECTING: i32 = 2;
    pub const AUTHENTICATING: i32 = 3;
    pub const CONNECTED: i32 = 4;
    pub const STREAMING: i32 = 5;
    pub const CALIBRATING: i32 = 6;
    pub const DISCONNECTED: i32 = 7;
    pub const ERROR: i32 = 8;
    pub const HOST_LISTENING: i32 = 20;
    pub const HOST_STREAMING: i32 = 21;
    pub const HOST_CALIBRATING: i32 = 22;
}

/// §16.3 host peer events.
pub mod peer_event {
    pub const JOINED: i32 = 1;
    pub const LEFT: i32 = 2;
    pub const AUTH_FAILED: i32 = 3;
    pub const ROLE_CHANGED: i32 = 4;
}

/// Discovery name prefixes for hosts this peer cannot talk to (SPEC §4/§19; the callback has
/// no version field, so incompatibility is signalled in the name with characters that
/// `discovery::filter_name` can never produce).
pub const DISCOVERED_TOO_NEW: &str = "!new:";
pub const DISCOVERED_TOO_OLD: &str = "!old:";

/// One callback invocation.
#[derive(Debug, Clone, PartialEq, Eq)]
pub enum Event {
    StateChanged {
        state: i32,
        error: i32,
    },
    Discovered {
        reply_ip: String,
        advertised_ip: String,
        session_id: i32,
        pairing: bool,
        name: String,
    },
    RoleChanged {
        role: i32,
        role_offset_us: i32,
    },
    Roster {
        peer_ids: Vec<i32>,
        roles: Vec<i32>,
        names: Vec<String>,
    },
    /// Host only. Never logged by this crate (SPEC §5.1, §14).
    PairingCode(String),
    PeerEvent {
        peer_id: i32,
        event: i32,
        role: i32,
        name: String,
    },
    CalibrationArm {
        cal_id: i32,
        capture_start_mono_ns: i64,
        duration_ms: i32,
        roles: Vec<i32>,
        chirp_mono_ns: Vec<i64>,
    },
    CalibrationResult {
        cal_id: i32,
        role_offset_us: i32,
        status: i32,
    },
}

/// Receives events; implementations MUST NOT block for long.
pub trait EventSink: Send + Sync {
    fn emit(&self, ev: Event);
}

/// Test sink: records every event in order.
#[derive(Debug, Default)]
pub struct RecordingSink {
    pub events: Mutex<Vec<Event>>,
}

impl RecordingSink {
    pub fn snapshot(&self) -> Vec<Event> {
        self.events.lock().map(|g| g.clone()).unwrap_or_default()
    }
}

impl EventSink for RecordingSink {
    fn emit(&self, ev: Event) {
        if let Ok(mut g) = self.events.lock() {
            g.push(ev);
        }
    }
}

/// Discards everything.
#[derive(Debug, Default)]
pub struct NullSink;

impl EventSink for NullSink {
    fn emit(&self, _ev: Event) {}
}
