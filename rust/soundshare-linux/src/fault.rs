//! Sustained capture-clock fault rule (W-2, SPEC §8.7 "Sustained clock fault: host action",
//! §18 "Clock-fault stop", §22 D18). Pure logic; the engine calls it at the single marked hook
//! (`engine.rs`, search for `W-2 HOOK`).

/// Consecutive `clock_fault` corrector blocks (100 ms each) before the stream stops: 10 s.
pub const CLOCK_FAULT_BLOCKS: u32 = 100;

/// Counts consecutive faulted corrector blocks and fires exactly once per epoch.
#[derive(Debug, Clone, Default)]
pub struct ClockFaultMonitor {
    consecutive: u32,
    fired: bool,
    blocks: u64,
}

impl ClockFaultMonitor {
    pub fn new() -> Self {
        Self::default()
    }

    /// Feeds the `clock_fault` flag of one completed corrector block. Returns `true` exactly
    /// once: at the block that completes 100 consecutive faulted blocks. The counter resets on
    /// any non-fault block.
    pub fn on_block(&mut self, clock_fault: bool) -> bool {
        self.blocks += 1;
        if self.fired {
            return false;
        }
        if clock_fault {
            self.consecutive += 1;
            if self.consecutive >= CLOCK_FAULT_BLOCKS {
                self.fired = true;
                return true;
            }
        } else {
            self.consecutive = 0;
        }
        false
    }

    /// New epoch: the counter resets (and the monitor may fire again for that epoch).
    pub fn reset(&mut self) {
        self.consecutive = 0;
        self.fired = false;
    }

    pub fn consecutive(&self) -> u32 {
        self.consecutive
    }
    pub fn fired(&self) -> bool {
        self.fired
    }
    /// Blocks seen since construction (diagnostics/tests).
    pub fn blocks(&self) -> u64 {
        self.blocks
    }
}

/// The exact TUI status line of SPEC §18, `<ppm>` = `CaptureClockStatus.ppm` formatted `{:+.0}`.
pub fn clock_fault_message(ppm: f64) -> String {
    format!(
        "Capture clock fault: measured {ppm:+.0} ppm (limit ±1000). Stream stopped. Check the \
         PipeWire clock source, then press s to start again."
    )
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn lcf3_scripted_99_plus_1_then_100() {
        // SPEC §18 LCF3: 99 true + 1 false repeated 20 times, then 100 true.
        let mut m = ClockFaultMonitor::new();
        let mut fires = 0;
        for _ in 0..20 {
            for _ in 0..99 {
                fires += u32::from(m.on_block(true));
            }
            fires += u32::from(m.on_block(false));
        }
        assert_eq!(fires, 0, "no stop during the repetitions");
        for i in 0..100 {
            let f = m.on_block(true);
            assert_eq!(f, i == 99, "fires exactly at the 100th consecutive block");
            fires += u32::from(f);
        }
        // Further faulted blocks never fire again within the epoch.
        for _ in 0..500 {
            fires += u32::from(m.on_block(true));
        }
        assert_eq!(fires, 1);
        m.reset();
        assert_eq!(m.consecutive(), 0);
        assert!(!m.fired());
    }

    #[test]
    fn message_is_exact() {
        assert_eq!(
            clock_fault_message(1500.4),
            "Capture clock fault: measured +1500 ppm (limit ±1000). Stream stopped. Check the \
             PipeWire clock source, then press s to start again."
        );
        assert!(clock_fault_message(-1203.7).contains("measured -1204 ppm"));
    }
}
