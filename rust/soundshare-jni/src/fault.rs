//! Sustained capture clock-fault rule (W-2, SPEC §8.7 "Sustained clock fault", §16.8, D18).

/// Consecutive `clock_fault` corrector blocks (100 ms each) before the host stops the stream.
pub const FAULT_STOP_BLOCKS: u32 = 100;

/// Counts consecutive faulty corrector blocks and fires exactly once per epoch.
#[derive(Debug, Default, Clone)]
pub struct ClockFaultMonitor {
    consecutive: u32,
    fired: bool,
}

impl ClockFaultMonitor {
    pub fn new() -> Self {
        Self::default()
    }

    /// One completed corrector block. Returns `true` exactly once: at the block completing
    /// [`FAULT_STOP_BLOCKS`] consecutive faults. A non-fault block resets the count.
    pub fn on_block(&mut self, clock_fault: bool) -> bool {
        if self.fired {
            return false;
        }
        if !clock_fault {
            self.consecutive = 0;
            return false;
        }
        self.consecutive += 1;
        if self.consecutive >= FAULT_STOP_BLOCKS {
            self.fired = true;
            return true;
        }
        false
    }

    /// New epoch: the count restarts at 0.
    pub fn reset(&mut self) {
        *self = Self::default();
    }

    pub fn consecutive(&self) -> u32 {
        self.consecutive
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn fires_once_after_100_and_resets() {
        let mut m = ClockFaultMonitor::new();
        for _ in 0..20 {
            for _ in 0..99 {
                assert!(!m.on_block(true));
            }
            assert!(!m.on_block(false));
        }
        for i in 0..99 {
            assert!(!m.on_block(true), "i={i}");
        }
        assert!(m.on_block(true));
        assert!(!m.on_block(true));
        m.reset();
        assert_eq!(m.consecutive(), 0);
    }
}
