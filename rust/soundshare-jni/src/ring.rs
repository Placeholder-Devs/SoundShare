//! Lock-free single-producer / single-consumer `f32` ring (SPEC §16.7: the AAudio data callback
//! only reads from a lock-free SPSC ring; it never allocates, locks, logs or calls the JVM).
//! Samples are stored as `AtomicU32` bit patterns, so the ring needs no `unsafe`.

use std::sync::atomic::{AtomicU32, AtomicU64, Ordering};

/// SPSC ring of mono `f32` samples. Producer: the render thread. Consumer: the device callback.
pub struct SpscRing {
    buf: Box<[AtomicU32]>,
    mask: u64,
    /// Total samples written (producer-owned).
    head: AtomicU64,
    /// Total samples read (consumer-owned).
    tail: AtomicU64,
}

impl SpscRing {
    /// Capacity is rounded up to a power of two.
    pub fn new(capacity: usize) -> Self {
        let cap = capacity.max(2).next_power_of_two();
        Self {
            buf: (0..cap).map(|_| AtomicU32::new(0)).collect(),
            mask: cap as u64 - 1,
            head: AtomicU64::new(0),
            tail: AtomicU64::new(0),
        }
    }

    pub fn capacity(&self) -> usize {
        self.buf.len()
    }

    /// Samples currently buffered.
    pub fn len(&self) -> usize {
        let h = self.head.load(Ordering::Acquire);
        let t = self.tail.load(Ordering::Acquire);
        h.saturating_sub(t) as usize
    }

    pub fn is_empty(&self) -> bool {
        self.len() == 0
    }

    /// Total samples ever pushed.
    pub fn written(&self) -> u64 {
        self.head.load(Ordering::Acquire)
    }

    /// Producer: pushes as many samples as fit; returns the count pushed.
    pub fn push(&self, src: &[f32]) -> usize {
        let h = self.head.load(Ordering::Relaxed);
        let t = self.tail.load(Ordering::Acquire);
        let free = self.buf.len() as u64 - h.saturating_sub(t);
        let n = (src.len() as u64).min(free);
        for (i, &s) in src.iter().take(n as usize).enumerate() {
            if let Some(slot) = self.buf.get(((h + i as u64) & self.mask) as usize) {
                slot.store(s.to_bits(), Ordering::Relaxed);
            }
        }
        self.head.store(h + n, Ordering::Release);
        n as usize
    }

    /// Consumer: fills `dst` with up to `dst.len()` samples; returns the count read. Never
    /// allocates or blocks.
    pub fn pop(&self, dst: &mut [f32]) -> usize {
        let t = self.tail.load(Ordering::Relaxed);
        let h = self.head.load(Ordering::Acquire);
        let n = (dst.len() as u64).min(h.saturating_sub(t));
        for (i, d) in dst.iter_mut().take(n as usize).enumerate() {
            *d = self
                .buf
                .get(((t + i as u64) & self.mask) as usize)
                .map(|a| f32::from_bits(a.load(Ordering::Relaxed)))
                .unwrap_or(0.0);
        }
        self.tail.store(t + n, Ordering::Release);
        n as usize
    }
}

const UNDERRUN_LOG: usize = 64;

/// Device-side counters written by the audio callback and read by the render thread. They map a
/// device `framePosition` back to a ring sample index across underruns (silence the callback
/// inserted when the ring was empty).
pub struct OutCounters {
    /// Frames handed to the device so far (ring samples + inserted silence).
    pub device_frames: AtomicU64,
    /// Total silence frames inserted on underrun.
    pub silence_frames: AtomicU64,
    log_start: [AtomicU64; UNDERRUN_LOG],
    log_end: [AtomicU64; UNDERRUN_LOG],
    log_cum: [AtomicU64; UNDERRUN_LOG],
    log_count: AtomicU64,
}

impl Default for OutCounters {
    fn default() -> Self {
        Self {
            device_frames: AtomicU64::new(0),
            silence_frames: AtomicU64::new(0),
            log_start: std::array::from_fn(|_| AtomicU64::new(0)),
            log_end: std::array::from_fn(|_| AtomicU64::new(0)),
            log_cum: std::array::from_fn(|_| AtomicU64::new(0)),
            log_count: AtomicU64::new(0),
        }
    }
}

impl OutCounters {
    /// Callback side: `n` device frames were produced, the last `silence` of them as underrun
    /// silence. Lock-free and allocation-free.
    pub fn on_callback(&self, n: u64, silence: u64) {
        let start_dev = self.device_frames.load(Ordering::Relaxed);
        if silence > 0 {
            let s0 = start_dev + (n - silence.min(n));
            let cum = self.silence_frames.load(Ordering::Relaxed) + silence;
            let c = self.log_count.load(Ordering::Relaxed);
            let i = (c % UNDERRUN_LOG as u64) as usize;
            if let (Some(a), Some(b), Some(d)) = (
                self.log_start.get(i),
                self.log_end.get(i),
                self.log_cum.get(i),
            ) {
                a.store(s0, Ordering::Relaxed);
                b.store(s0 + silence, Ordering::Relaxed);
                d.store(cum, Ordering::Relaxed);
            }
            self.silence_frames.store(cum, Ordering::Release);
            self.log_count.store(c + 1, Ordering::Release);
        }
        self.device_frames.store(start_dev + n, Ordering::Release);
    }

    /// Ring sample index presented at device frame `fp`, or `None` if `fp` fell on inserted
    /// silence or predates the underrun log.
    pub fn ring_index_at(&self, fp: u64) -> Option<u64> {
        let count = self.log_count.load(Ordering::Acquire);
        let n = count.min(UNDERRUN_LOG as u64);
        for k in 0..n {
            let i = ((count - 1 - k) % UNDERRUN_LOG as u64) as usize;
            let start = self.log_start.get(i)?.load(Ordering::Relaxed);
            let end = self.log_end.get(i)?.load(Ordering::Relaxed);
            let cum = self.log_cum.get(i)?.load(Ordering::Relaxed);
            if fp >= end {
                return fp.checked_sub(cum);
            }
            if fp >= start {
                return None;
            }
        }
        if count > UNDERRUN_LOG as u64 {
            None
        } else {
            Some(fp)
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn spsc_roundtrip_and_wrap() {
        let r = SpscRing::new(8);
        assert_eq!(r.capacity(), 8);
        assert_eq!(r.push(&[1.0, 2.0, 3.0, 4.0, 5.0, 6.0]), 6);
        let mut out = [0f32; 4];
        assert_eq!(r.pop(&mut out), 4);
        assert_eq!(out, [1.0, 2.0, 3.0, 4.0]);
        assert_eq!(r.push(&[7.0, 8.0, 9.0, 10.0, 11.0, 12.0, 13.0]), 6);
        let mut all = [0f32; 16];
        assert_eq!(r.pop(&mut all), 8);
        assert_eq!(&all[..8], &[5.0, 6.0, 7.0, 8.0, 9.0, 10.0, 11.0, 12.0]);
        assert!(r.is_empty());
        assert_eq!(r.written(), 12);
    }

    #[test]
    fn spsc_threads() {
        let r = std::sync::Arc::new(SpscRing::new(256));
        let p = r.clone();
        let h = std::thread::spawn(move || {
            let mut v = 0u32;
            while v < 100_000 {
                let chunk: Vec<f32> = (v..v + 64).map(|x| x as f32).collect();
                let n = p.push(&chunk);
                v += n as u32;
                if n == 0 {
                    std::thread::yield_now();
                }
            }
        });
        let mut expect = 0u32;
        let mut buf = [0f32; 50];
        while expect < 100_000 {
            let n = r.pop(&mut buf);
            for s in &buf[..n] {
                assert_eq!(*s, expect as f32);
                expect += 1;
            }
        }
        assert!(h.join().is_ok());
    }

    #[test]
    fn underrun_mapping() {
        let c = OutCounters::default();
        c.on_callback(100, 0); // dev 0..100 = ring 0..100
        assert_eq!(c.ring_index_at(50), Some(50));
        c.on_callback(100, 40); // dev 100..160 ring 100..160, dev 160..200 silence
        assert_eq!(c.ring_index_at(150), Some(150));
        assert_eq!(c.ring_index_at(170), None);
        c.on_callback(100, 0); // dev 200..300 = ring 160..260
        assert_eq!(c.ring_index_at(250), Some(210));
        assert_eq!(c.device_frames.load(Ordering::Relaxed), 300);
        assert_eq!(c.silence_frames.load(Ordering::Relaxed), 40);
    }
}
