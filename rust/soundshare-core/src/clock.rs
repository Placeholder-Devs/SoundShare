//! Clock sync (stream 0x03, UDP 5012): CLOCK_REQ / CLOCK_RESP codecs, the θ/δ sample math and
//! the peer-side Min-RTT Kalman filter (SPEC §10, §10.1).

#![deny(
    clippy::indexing_slicing,
    clippy::unwrap_used,
    clippy::expect_used,
    clippy::panic
)]

use std::collections::VecDeque;

use crate::error::Result;
use crate::limits::{CLOCK_FAST_HZ, CLOCK_FAST_PHASE_US, CLOCK_MAX_RTT_US, CLOCK_SLOW_HZ};
use crate::wire::{Reader, Writer};

pub const MSG_CLOCK_REQ: u8 = 0x01;
pub const MSG_CLOCK_RESP: u8 = 0x02;

/// CLOCK_REQ plaintext: `t1_us u64` (peer monotonic, just before send).
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct ClockReq {
    pub t1_us: u64,
}

impl ClockReq {
    pub const LEN: usize = 8;
    pub fn encode(&self) -> Vec<u8> {
        self.t1_us.to_be_bytes().to_vec()
    }
    pub fn parse(pt: &[u8]) -> Result<Self> {
        let mut r = Reader::new(pt);
        let t1_us = r.u64()?;
        r.finish()?;
        Ok(Self { t1_us })
    }
}

/// CLOCK_RESP plaintext: `t1_us` echo, `t2_us` host receive, `t3_us` host send.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct ClockResp {
    pub t1_us: u64,
    pub t2_us: u64,
    pub t3_us: u64,
}

impl ClockResp {
    pub const LEN: usize = 24;
    pub fn encode(&self) -> Vec<u8> {
        let mut w = Writer::with_capacity(Self::LEN);
        w.u64(self.t1_us).u64(self.t2_us).u64(self.t3_us);
        w.into_vec()
    }
    pub fn parse(pt: &[u8]) -> Result<Self> {
        let mut r = Reader::new(pt);
        let t1_us = r.u64()?;
        let t2_us = r.u64()?;
        let t3_us = r.u64()?;
        r.finish()?;
        Ok(Self {
            t1_us,
            t2_us,
            t3_us,
        })
    }
}

/// Host-side CLOCK_REQ responder for one peer: at most 50 requests/s (SPEC §10).
#[derive(Debug, Clone)]
pub struct ClockResponder {
    limiter: crate::net::WindowLimiter,
}

impl Default for ClockResponder {
    fn default() -> Self {
        Self {
            limiter: crate::net::WindowLimiter::per_second(crate::limits::CLOCK_REQ_PER_S_PER_PEER),
        }
    }
}

impl ClockResponder {
    /// `t2_us` = host time at socket read (before decryption). Returns `None` when rate
    /// limited. The caller stamps `t3_us` immediately before encryption via [`ClockResp`].
    pub fn accept(&mut self, req: &ClockReq, t2_us: u64) -> Option<(u64, u64)> {
        self.limiter.allow(t2_us).then_some((req.t1_us, t2_us))
    }

    /// Builds the response once `t3_us` is known.
    pub fn respond(t1_us: u64, t2_us: u64, t3_us: u64) -> ClockResp {
        ClockResp {
            t1_us,
            t2_us,
            t3_us,
        }
    }
}

/// One accepted offset/RTT sample.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct ClockSample {
    /// Host-minus-peer offset θ (µs).
    pub theta_us: i64,
    /// Round-trip time δ (µs).
    pub rtt_us: i64,
    /// Peer time of the sample (midpoint of t1 and t4), µs.
    pub peer_time_us: u64,
}

impl ClockSample {
    /// `θ = floor(((t2 - t1) + (t3 - t4)) / 2)`, `δ = (t4 - t1) - (t3 - t2)`. Returns `None` when
    /// `δ < 0` or `δ > 100 000` (SPEC §10).
    pub fn compute(t1: u64, t2: u64, t3: u64, t4: u64) -> Option<Self> {
        let (t1, t2, t3, t4) = (
            i128::from(t1),
            i128::from(t2),
            i128::from(t3),
            i128::from(t4),
        );
        let num = (t2 - t1) + (t3 - t4);
        let theta = num.div_euclid(2);
        let delta = (t4 - t1) - (t3 - t2);
        if delta < 0 || delta > i128::from(CLOCK_MAX_RTT_US) {
            return None;
        }
        Some(Self {
            theta_us: i64::try_from(theta).ok()?,
            rtt_us: i64::try_from(delta).ok()?,
            peer_time_us: u64::try_from((t1 + t4).div_euclid(2)).ok()?,
        })
    }
}

/// Kalman defaults (SPEC §10.1). They live only here because only peers consume them.
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct KalmanParams {
    /// Process noise of θ, µs²/s.
    pub q_theta: f64,
    /// Process noise of skew, ppm²/s.
    pub q_skew: f64,
    /// Measurement noise floor σ0, µs.
    pub sigma0_us: f64,
    /// Outlier gate in standard deviations.
    pub gate_sigmas: f64,
    /// Consecutive rejections before re-initialization.
    pub reinit_after: u32,
    /// Initial skew variance, ppm².
    pub p_skew_init: f64,
    /// Lock requires sqrt(P00) below this, µs.
    pub lock_sigma_us: f64,
    /// Lock requires at least this many accepted samples.
    pub lock_min_samples: u64,
    /// Min-RTT selection window.
    pub select_window: usize,
    /// δ_floor window.
    pub floor_window: usize,
}

impl Default for KalmanParams {
    fn default() -> Self {
        Self {
            q_theta: 100.0,
            q_skew: 0.01,
            sigma0_us: 150.0,
            gate_sigmas: 4.0,
            reinit_after: 5,
            p_skew_init: 100.0,
            lock_sigma_us: 500.0,
            lock_min_samples: 8,
            select_window: 8,
            floor_window: 64,
        }
    }
}

/// What happened to a sample fed to [`ClockFilter::add_sample`].
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum FilterEvent {
    /// The min-RTT sample was already fed; nothing changed.
    NotSelected,
    /// The filter (re)initialized from this sample.
    Initialized,
    /// Measurement update applied.
    Updated,
    /// Rejected by the outlier gate.
    Rejected,
}

#[derive(Debug, Clone, Copy)]
struct Entry {
    id: u64,
    s: ClockSample,
}

/// Min-RTT selection + 2-state Kalman filter `x = [θ_us, skew_ppm]` (SPEC §10.1).
#[derive(Debug, Clone)]
pub struct ClockFilter {
    params: KalmanParams,
    recent: VecDeque<Entry>,
    rtts: VecDeque<i64>,
    next_id: u64,
    last_fed: Option<u64>,
    init: bool,
    x: [f64; 2],
    p: [[f64; 2]; 2],
    t_last_s: f64,
    accepted: u64,
    rejects_in_row: u32,
    last_rtt_us: i64,
}

impl Default for ClockFilter {
    fn default() -> Self {
        Self::new(KalmanParams::default())
    }
}

impl ClockFilter {
    pub fn new(params: KalmanParams) -> Self {
        Self {
            params,
            recent: VecDeque::with_capacity(params.select_window),
            rtts: VecDeque::with_capacity(params.floor_window),
            next_id: 0,
            last_fed: None,
            init: false,
            x: [0.0; 2],
            p: [[0.0; 2]; 2],
            t_last_s: 0.0,
            accepted: 0,
            rejects_in_row: 0,
            last_rtt_us: 0,
        }
    }

    /// Adds one accepted sample (already passed the δ / t1 checks).
    pub fn add_sample(&mut self, s: ClockSample) -> FilterEvent {
        self.accepted += 1;
        self.last_rtt_us = s.rtt_us;
        let id = self.next_id;
        self.next_id += 1;
        if self.recent.len() >= self.params.select_window.max(1) {
            self.recent.pop_front();
        }
        self.recent.push_back(Entry { id, s });
        if self.rtts.len() >= self.params.floor_window.max(1) {
            self.rtts.pop_front();
        }
        self.rtts.push_back(s.rtt_us);

        // Smallest δ among the last 8; ties go to the newest.
        let Some(best) =
            self.recent
                .iter()
                .copied()
                .reduce(|a, b| if b.s.rtt_us <= a.s.rtt_us { b } else { a })
        else {
            return FilterEvent::NotSelected;
        };
        if self.last_fed == Some(best.id) {
            return FilterEvent::NotSelected;
        }
        self.last_fed = Some(best.id);
        self.feed(best.s)
    }

    fn reinit(&mut self, s: ClockSample) {
        let half = s.rtt_us as f64 / 2.0;
        self.x = [s.theta_us as f64, 0.0];
        self.p = [[half * half, 0.0], [0.0, self.params.p_skew_init]];
        self.t_last_s = s.peer_time_us as f64 * 1e-6;
        self.init = true;
        self.rejects_in_row = 0;
    }

    fn feed(&mut self, s: ClockSample) -> FilterEvent {
        if !self.init {
            self.reinit(s);
            return FilterEvent::Initialized;
        }
        let t = s.peer_time_us as f64 * 1e-6;
        let dt = (t - self.t_last_s).max(0.0);
        // Predict.
        let x0 = self.x[0] + self.x[1] * dt;
        let x1 = self.x[1];
        let [[p00, p01], [p10, p11]] = self.p;
        let pp00 = p00 + dt * (p01 + p10) + dt * dt * p11 + self.params.q_theta * dt;
        let pp01 = p01 + dt * p11;
        let pp10 = p10 + dt * p11;
        let pp11 = p11 + self.params.q_skew * dt;
        // Measurement noise.
        let floor = self.rtts.iter().copied().min().unwrap_or(s.rtt_us);
        let ex = (s.rtt_us - floor) as f64 / 2.0;
        let r = self.params.sigma0_us * self.params.sigma0_us + ex * ex;
        let innov = s.theta_us as f64 - x0;
        let sv = pp00 + r;
        if self.locked() && innov.abs() > self.params.gate_sigmas * sv.sqrt() {
            self.rejects_in_row += 1;
            if self.rejects_in_row >= self.params.reinit_after {
                self.reinit(s);
                return FilterEvent::Initialized;
            }
            return FilterEvent::Rejected;
        }
        self.rejects_in_row = 0;
        let k0 = pp00 / sv;
        let k1 = pp10 / sv;
        self.x = [x0 + k0 * innov, x1 + k1 * innov];
        self.p = [
            [(1.0 - k0) * pp00, (1.0 - k0) * pp01],
            [pp10 - k1 * pp00, pp11 - k1 * pp01],
        ];
        self.t_last_s = t;
        FilterEvent::Updated
    }

    /// θ (host − peer) at the last update, µs. `None` before the first sample.
    pub fn offset_us(&self) -> Option<f64> {
        self.init.then_some(self.x[0])
    }

    /// θ extrapolated to `peer_time_us` with the skew estimate.
    pub fn offset_at(&self, peer_time_us: u64) -> Option<f64> {
        self.init
            .then(|| self.x[0] + self.x[1] * (peer_time_us as f64 * 1e-6 - self.t_last_s))
    }

    /// `offset_sigma_us = sqrt(P00)`.
    pub fn sigma_us(&self) -> f64 {
        if self.init {
            self.p[0][0].max(0.0).sqrt()
        } else {
            f64::INFINITY
        }
    }

    /// Skew estimate, ppm (µs/s).
    pub fn skew_ppm(&self) -> f64 {
        self.x[1]
    }

    /// `clock_locked = sqrt(P00) < 500 && accepted ≥ 8`.
    pub fn locked(&self) -> bool {
        self.init
            && self.sigma_us() < self.params.lock_sigma_us
            && self.accepted >= self.params.lock_min_samples
    }

    /// Number of accepted samples so far.
    pub fn accepted(&self) -> u64 {
        self.accepted
    }

    /// RTT of the most recent accepted sample (TELEMETRY `rtt_us`).
    pub fn last_rtt_us(&self) -> i64 {
        self.last_rtt_us
    }

    /// `peer_time = host_time − θ` (SPEC §10.1).
    pub fn host_to_peer_us(&self, host_us: f64) -> Option<f64> {
        self.offset_us().map(|th| host_us - th)
    }

    /// `host_time = peer_time + θ`.
    pub fn peer_to_host_us(&self, peer_us: f64) -> Option<f64> {
        self.offset_us().map(|th| peer_us + th)
    }
}

/// Peer-side request scheduler and response matcher: 20 Hz for 3 s after authentication or a
/// network change, then 4 Hz. Responses must echo an outstanding `t1` (SPEC §10).
#[derive(Debug, Clone)]
pub struct ClockClient {
    filter: ClockFilter,
    outstanding: VecDeque<u64>,
    fast_until_us: u64,
    next_due_us: u64,
}

impl ClockClient {
    /// Outstanding requests remembered for matching.
    pub const MAX_OUTSTANDING: usize = 32;

    pub fn new(params: KalmanParams, now_us: u64) -> Self {
        Self {
            filter: ClockFilter::new(params),
            outstanding: VecDeque::with_capacity(Self::MAX_OUTSTANDING),
            fast_until_us: now_us.saturating_add(CLOCK_FAST_PHASE_US),
            next_due_us: now_us,
        }
    }

    /// Re-enter the 20 Hz phase (after a network change).
    pub fn on_network_change(&mut self, now_us: u64) {
        self.fast_until_us = now_us.saturating_add(CLOCK_FAST_PHASE_US);
        self.next_due_us = now_us;
    }

    /// Current request period.
    pub fn period_us(&self, now_us: u64) -> u64 {
        let hz = if now_us < self.fast_until_us {
            CLOCK_FAST_HZ
        } else {
            CLOCK_SLOW_HZ
        };
        1_000_000 / u64::from(hz)
    }

    /// Returns a request to send if one is due; `now_us` is taken just before sending.
    pub fn poll(&mut self, now_us: u64) -> Option<ClockReq> {
        if now_us < self.next_due_us {
            return None;
        }
        self.next_due_us = now_us.saturating_add(self.period_us(now_us));
        if self.outstanding.len() >= Self::MAX_OUTSTANDING {
            self.outstanding.pop_front();
        }
        self.outstanding.push_back(now_us);
        Some(ClockReq { t1_us: now_us })
    }

    /// Handles an authenticated CLOCK_RESP received at peer time `t4_us` (taken at socket read,
    /// before decryption). Returns the accepted sample, or `None` if it was dropped.
    pub fn on_response(
        &mut self,
        resp: &ClockResp,
        t4_us: u64,
    ) -> Option<(ClockSample, FilterEvent)> {
        let idx = self.outstanding.iter().position(|&t| t == resp.t1_us)?;
        self.outstanding.remove(idx);
        let s = ClockSample::compute(resp.t1_us, resp.t2_us, resp.t3_us, t4_us)?;
        let ev = self.filter.add_sample(s);
        Some((s, ev))
    }

    pub fn filter(&self) -> &ClockFilter {
        &self.filter
    }
}

#[cfg(test)]
#[allow(clippy::unwrap_used, clippy::expect_used, clippy::indexing_slicing)]
mod tests {
    use super::*;

    #[test]
    fn tv4_theta_delta() {
        let s = ClockSample::compute(5_000_000_123, 9_000_004_500, 9_000_004_620, 5_000_003_000)
            .unwrap();
        assert_eq!(s.theta_us, 4_000_002_998);
        assert_eq!(s.rtt_us, 2757);
    }

    #[test]
    fn sample_rejections_and_floor_division() {
        // δ < 0.
        assert!(ClockSample::compute(100, 200, 300, 150).is_none());
        // δ > 100 000.
        assert!(ClockSample::compute(0, 10, 20, 100_011).is_none());
        assert!(ClockSample::compute(0, 10, 20, 100_010).is_some());
        // Negative offset floors toward −∞.
        let s = ClockSample::compute(1000, 500, 500, 1001).unwrap();
        assert_eq!(s.theta_us, -501); // ((−500) + (−501)) / 2 = −500.5 → −501
                                      // Extreme values do not overflow.
        let _ = ClockSample::compute(u64::MAX, 0, 0, u64::MAX);
        let _ = ClockSample::compute(0, u64::MAX, u64::MAX, 0);
    }

    #[test]
    fn responder_rate_limit() {
        let mut r = ClockResponder::default();
        let req = ClockReq { t1_us: 1 };
        let ok = (0..80)
            .filter(|i| r.accept(&req, 1_000 + i * 100).is_some())
            .count();
        assert_eq!(ok, 50);
        assert!(r.accept(&req, 2_000_000).is_some());
        assert_eq!(
            ClockResponder::respond(1, 2, 3),
            ClockResp {
                t1_us: 1,
                t2_us: 2,
                t3_us: 3
            }
        );
    }

    #[test]
    fn codecs_exact_sizes() {
        let r = ClockReq {
            t1_us: 5_000_000_123,
        };
        assert_eq!(ClockReq::parse(&r.encode()).unwrap(), r);
        assert!(ClockReq::parse(&[0u8; 7]).is_err());
        assert!(ClockReq::parse(&[0u8; 9]).is_err());
        assert!(ClockReq::parse(&[]).is_err());
        let p = ClockResp {
            t1_us: 1,
            t2_us: 2,
            t3_us: 3,
        };
        assert_eq!(ClockResp::parse(&p.encode()).unwrap(), p);
        for n in 0..24 {
            assert!(ClockResp::parse(&vec![0u8; n]).is_err());
        }
        assert!(ClockResp::parse(&[0u8; 25]).is_err());
    }

    /// Deterministic xorshift for simulations.
    struct Rng(u64);
    impl Rng {
        fn uniform(&mut self) -> f64 {
            self.0 ^= self.0 << 13;
            self.0 ^= self.0 >> 7;
            self.0 ^= self.0 << 17;
            ((self.0 >> 11) as f64 + 0.5) / (1u64 << 53) as f64
        }
        fn exp(&mut self, mean: f64) -> f64 {
            -mean * self.uniform().ln()
        }
    }

    /// Simulates the peer/host exchange. Peer clock p, host clock h = p + θ(p).
    struct Net {
        rng: Rng,
        theta0: f64,
        skew_ppm: f64,
    }
    impl Net {
        fn theta(&self, p_us: f64) -> f64 {
            self.theta0 + self.skew_ppm * p_us * 1e-6
        }
        /// Asymmetric Wi-Fi: forward heavy exponential jitter + 5 % spikes, return light jitter.
        fn exchange(&mut self, t1: u64) -> (ClockResp, u64) {
            let d1 = 1500.0
                + self.rng.exp(4000.0)
                + if self.rng.uniform() < 0.05 {
                    30_000.0
                } else {
                    0.0
                };
            let d2 = 1500.0 + self.rng.exp(600.0);
            let p_arrive = t1 as f64 + d1;
            let t2 = p_arrive + self.theta(p_arrive);
            let t3 = t2 + 80.0;
            let p_back = (t3 - self.theta(p_arrive)) + d2;
            (
                ClockResp {
                    t1_us: t1,
                    t2_us: t2.floor() as u64,
                    t3_us: t3.floor() as u64,
                },
                p_back.floor() as u64,
            )
        }
    }

    #[test]
    fn kalman_converges_under_asymmetric_wifi_jitter() {
        let mut net = Net {
            rng: Rng(0x9E37_79B9_7F4A_7C15),
            theta0: 4_000_002_998.0,
            skew_ppm: 35.0,
        };
        let start = 10_000_000u64;
        let mut cc = ClockClient::new(KalmanParams::default(), start);
        let mut now = start;
        let mut locked_at = None;
        let mut max_err_after_lock: f64 = 0.0;
        while now < start + 120_000_000 {
            if let Some(req) = cc.poll(now) {
                let (resp, t4) = net.exchange(req.t1_us);
                cc.on_response(&resp, t4);
            }
            let f = cc.filter();
            if f.locked() && locked_at.is_none() {
                locked_at = Some(now);
            }
            if let Some(t0) = locked_at {
                if now > t0 + 10_000_000 {
                    let est = f.offset_at(now).unwrap();
                    max_err_after_lock =
                        max_err_after_lock.max((est - net.theta(now as f64)).abs());
                }
            }
            now += 5_000;
        }
        let f = cc.filter();
        eprintln!(
            "kalman: locked after {:.2} s, final |err| {:.1} us, max |err| after lock {:.1} us, skew {:.2} ppm, sigma {:.1} us",
            locked_at.map_or(f64::NAN, |t| (t - start) as f64 * 1e-6),
            (f.offset_at(now).unwrap_or(0.0) - net.theta(now as f64)).abs(),
            max_err_after_lock,
            f.skew_ppm(),
            f.sigma_us()
        );
        let locked_at = locked_at.expect("filter never locked");
        assert!(
            locked_at - start < 5_000_000,
            "locked after {} µs",
            locked_at - start
        );
        assert!(f.locked());
        let err = (f.offset_at(now).unwrap() - net.theta(now as f64)).abs();
        assert!(err < 300.0, "final offset error {err} µs");
        assert!(
            max_err_after_lock < 500.0,
            "max error after lock {max_err_after_lock} µs"
        );
        assert!((f.skew_ppm() - 35.0).abs() < 10.0, "skew {}", f.skew_ppm());
        assert!(f.sigma_us() < 500.0);
    }

    #[test]
    fn kalman_outlier_gate_and_reinit_on_step() {
        let mut net = Net {
            rng: Rng(42),
            theta0: -123_456.0,
            skew_ppm: 0.0,
        };
        let mut cc = ClockClient::new(KalmanParams::default(), 0);
        let mut now = 1_000u64;
        for _ in 0..4000 {
            if let Some(req) = cc.poll(now) {
                let (resp, t4) = net.exchange(req.t1_us);
                cc.on_response(&resp, t4);
            }
            now += 5_000;
        }
        assert!(cc.filter().locked());
        // Network change: offset jumps by 50 ms. The gate rejects, then re-initializes.
        net.theta0 += 50_000.0;
        let mut saw_reject = false;
        let mut saw_reinit = false;
        for _ in 0..8000 {
            if let Some(req) = cc.poll(now) {
                let (resp, t4) = net.exchange(req.t1_us);
                if let Some((_, ev)) = cc.on_response(&resp, t4) {
                    saw_reject |= ev == FilterEvent::Rejected;
                    saw_reinit |= saw_reject && ev == FilterEvent::Initialized;
                }
            }
            now += 5_000;
        }
        assert!(saw_reject && saw_reinit);
        let err = (cc.filter().offset_us().unwrap() - net.theta(now as f64)).abs();
        assert!(err < 400.0, "error after step {err}");
    }

    #[test]
    fn client_rate_schedule_and_matching() {
        let mut cc = ClockClient::new(KalmanParams::default(), 0);
        let mut sent = 0;
        let mut t = 0;
        while t < 3_000_000 {
            if cc.poll(t).is_some() {
                sent += 1;
            }
            t += 1_000;
        }
        assert_eq!(sent, 60); // 20 Hz for 3 s
        let mut sent = 0;
        while t < 5_000_000 {
            if cc.poll(t).is_some() {
                sent += 1;
            }
            t += 1_000;
        }
        assert_eq!(sent, 8); // 4 Hz
                             // Unknown t1 and duplicate responses are dropped.
        let bogus = ClockResp {
            t1_us: 1,
            t2_us: 2,
            t3_us: 3,
        };
        assert!(cc.on_response(&bogus, 4).is_none());
        let req = cc.poll(10_000_000).unwrap();
        let resp = ClockResp {
            t1_us: req.t1_us,
            t2_us: req.t1_us + 1000,
            t3_us: req.t1_us + 1010,
        };
        assert!(cc.on_response(&resp, req.t1_us + 2000).is_some());
        assert!(cc.on_response(&resp, req.t1_us + 2000).is_none());
        cc.on_network_change(20_000_000);
        assert_eq!(cc.period_us(20_000_001), 50_000);
    }
}
