//! Injectable time source: CLOCK_MONOTONIC in production, a simulated clock in tests (JCF1-3).

use std::sync::atomic::{AtomicU64, Ordering};

/// Monotonic microseconds (SPEC §0.2).
pub trait Clock: Send + Sync {
    fn now_us(&self) -> u64;
}

/// The real CLOCK_MONOTONIC.
#[derive(Debug, Default, Clone, Copy)]
pub struct MonoClock;

impl Clock for MonoClock {
    fn now_us(&self) -> u64 {
        u64::try_from(crate::sys::mono_ns() / 1000).unwrap_or(0)
    }
}

/// Manually advanced clock for deterministic tests.
#[derive(Debug, Default)]
pub struct SimClock {
    us: AtomicU64,
}

impl SimClock {
    pub fn new(start_us: u64) -> Self {
        Self {
            us: AtomicU64::new(start_us),
        }
    }
    pub fn set_us(&self, v: u64) {
        self.us.store(v, Ordering::SeqCst);
    }
    pub fn advance_us(&self, d: u64) {
        self.us.fetch_add(d, Ordering::SeqCst);
    }
}

impl Clock for SimClock {
    fn now_us(&self) -> u64 {
        self.us.load(Ordering::SeqCst)
    }
}
