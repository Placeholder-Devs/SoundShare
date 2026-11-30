//! SPEC §11.2.3 PLL simulation gate (normative, D15): PG1-PG7, PR1, PR2, PS, each for
//! k = 0..7. Simulated time only; `DriftPll::default()` driven through `start_seeding()` and
//! `poll()` (PS: `update()` only). No tolerance here may be loosened (D15 escalation rule).

use soundshare_core::dsp::dither::XorShift64Star;
use soundshare_core::pll::{DriftPll, PllState, ResyncKind, SeedQuality};

const SEED_THETA: u64 = 0x5353_3531_504C_4C31;
const SEED_TS: u64 = 0x5353_3531_5453_4A31;
const STEPS: u32 = 3000;
const DT: f64 = 0.1;

/// `g = sqrt(−2·ln(1 − u₁))·cos(2π·u₂)` from two consecutive uniforms.
fn gauss(r: &mut XorShift64Star) -> f64 {
    let u1 = r.next_f64();
    let u2 = r.next_f64();
    (-2.0 * (1.0 - u1).ln()).sqrt() * (2.0 * core::f64::consts::PI * u2).cos()
}

#[derive(Debug, Clone)]
struct RunResult {
    p95: f64,
    max2: f64,
    resyncs: u32,
    max_abs_ppm: f64,
    tracking_from_10s: bool,
    quality_end: Option<SeedQuality>,
    seed_ppms: Vec<f64>,
}

fn run(dac_true: f64, skew_true: f64, lock_at: f64, j_us: f64, k: u64, seeding: bool) -> RunResult {
    let mut rt = XorShift64Star::new(SEED_THETA.wrapping_add(k));
    let mut rj = XorShift64Star::new(SEED_TS.wrapping_add(k));
    let d = skew_true - dac_true;
    let mut pll = DriftPll::default();
    if seeding {
        pll.start_seeding();
    }
    let (mut e_true, mut u) = (0.0f64, 0.0f64);
    let mut hist: Vec<(f64, f64)> = Vec::with_capacity(STEPS as usize);
    let mut resyncs = 0u32;
    let mut max_abs_ppm = 0.0f64;
    let mut tracking_from_10s = true;
    let mut seed_ppms = Vec::new();
    for j in 1..=STEPS {
        let t = f64::from(j) * DT;
        // 1. Plant.
        e_true += (d - u) * DT;
        // 2. Measurement.
        let e = e_true + 150.0 * gauss(&mut rt);
        // 3. AAudio timestamp (always supplied).
        let v = rj.next_f64();
        let frame = (48_000.0 * (1.0 + dac_true * 1e-6) * t).round_ties_even() as u64;
        let time_ns = (t * 1e9 + j_us * 1000.0 * (2.0 * v - 1.0)).round_ties_even() as i64;
        // 4. Skew (+2 ppm Kalman bias) once the clock has locked.
        let skew = (t >= lock_at).then_some(skew_true + 2.0);
        // 5. Poll and apply any resync to the plant.
        let upd = if seeding {
            pll.poll(e, DT, Some((frame, time_ns)), skew)
        } else {
            pll.update(e, DT)
        };
        if let Some(n) = upd.resync_samples {
            e_true -= n as f64 / 0.048;
            // The phase-zeroing resync is identified explicitly (§11.2.4 `resync_kind`).
            if upd.resync_kind != Some(ResyncKind::PhaseZero) {
                resyncs += 1;
            }
        }
        u = upd.ppm;
        max_abs_ppm = max_abs_ppm.max(upd.ppm.abs());
        if t >= 10.0 - 1e-9 && upd.state != PllState::Tracking {
            tracking_from_10s = false;
        }
        if let Some(s) = pll.seed_ppm() {
            seed_ppms.push(s);
        }
        hist.push((t, e_true));
    }
    let mut a10: Vec<f64> = hist
        .iter()
        .filter(|(t, _)| *t >= 10.0 - 1e-9)
        .map(|(_, e)| e.abs())
        .collect();
    a10.sort_by(f64::total_cmp);
    let idx = ((0.95 * a10.len() as f64).ceil() as usize).saturating_sub(1);
    RunResult {
        p95: a10.get(idx).copied().unwrap_or(f64::NAN),
        max2: hist
            .iter()
            .filter(|(t, _)| *t >= 2.0 - 1e-9)
            .map(|(_, e)| e.abs())
            .fold(0.0, f64::max),
        resyncs,
        max_abs_ppm,
        tracking_from_10s,
        quality_end: pll.seed_quality(),
        seed_ppms,
    }
}

struct GateCase {
    id: &'static str,
    dac: f64,
    skew: f64,
    lock_at: f64,
    j_us: f64,
    ref_p95: f64,
    ref_max2: f64,
}

const GATE: [GateCase; 7] = [
    GateCase {
        id: "PG1",
        dac: -20.0,
        skew: 30.0,
        lock_at: 0.0,
        j_us: 20.0,
        ref_p95: 82.7,
        ref_max2: 164.2,
    },
    GateCase {
        id: "PG2",
        dac: 35.0,
        skew: -15.0,
        lock_at: 0.0,
        j_us: 20.0,
        ref_p95: 88.4,
        ref_max2: 160.8,
    },
    GateCase {
        id: "PG3",
        dac: 0.0,
        skew: 0.0,
        lock_at: 0.0,
        j_us: 20.0,
        ref_p95: 79.2,
        ref_max2: 143.6,
    },
    GateCase {
        id: "PG4",
        dac: -300.0,
        skew: 150.0,
        lock_at: 0.0,
        j_us: 20.0,
        ref_p95: 182.0,
        ref_max2: 343.3,
    },
    GateCase {
        id: "PG5",
        dac: 300.0,
        skew: -150.0,
        lock_at: 0.0,
        j_us: 20.0,
        ref_p95: 197.5,
        ref_max2: 361.5,
    },
    GateCase {
        id: "PG6",
        dac: -20.0,
        skew: 30.0,
        lock_at: 2.2,
        j_us: 20.0,
        ref_p95: 65.7,
        ref_max2: 115.0,
    },
    GateCase {
        id: "PG7",
        dac: -20.0,
        skew: 30.0,
        lock_at: 0.0,
        j_us: 100.0,
        ref_p95: 88.5,
        ref_max2: 172.1,
    },
];

/// PG1-PG7: p95 ≤ 250, max2 ≤ 500, resyncs = 0, quality Full, Tracking at t ≥ 10 s, every k.
#[test]
fn pll_gate_pg1_to_pg7() {
    let mut failures = Vec::new();
    for c in &GATE {
        let rs: Vec<RunResult> = (0..8)
            .map(|k| run(c.dac, c.skew, c.lock_at, c.j_us, k, true))
            .collect();
        let wp = rs.iter().map(|r| r.p95).fold(0.0, f64::max);
        let wm = rs.iter().map(|r| r.max2).fold(0.0, f64::max);
        let wr = rs.iter().map(|r| r.resyncs).max().unwrap_or(0);
        eprintln!(
            "{} worst p95 = {wp:6.1} us (ref {:6.1}), worst max2 = {wm:6.1} us (ref {:6.1}), max resyncs = {wr}",
            c.id, c.ref_p95, c.ref_max2
        );
        for (k, r) in rs.iter().enumerate() {
            let mut why = Vec::new();
            if r.p95.is_nan() || r.p95 > 250.0 {
                why.push(format!("p95 {:.1}", r.p95));
            }
            if r.max2.is_nan() || r.max2 > 500.0 {
                why.push(format!("max2 {:.1}", r.max2));
            }
            if r.resyncs != 0 {
                why.push(format!("resyncs {}", r.resyncs));
            }
            if r.quality_end != Some(SeedQuality::Full) {
                why.push(format!("quality {:?}", r.quality_end));
            }
            if !r.tracking_from_10s {
                why.push("not Tracking at t >= 10 s".into());
            }
            if !why.is_empty() {
                failures.push(format!("{} k={k}: {}", c.id, why.join(", ")));
            }
        }
    }
    assert!(
        failures.is_empty(),
        "D15 gate failures (escalate, do not retune): {failures:#?}"
    );
}

/// PR1/PR2: no panic, |ppm| ≤ 1000 always, seed_ppm = ±500 (clamped), 1 ≤ resyncs ≤ 6.
#[test]
fn pll_gate_pr1_pr2_robustness() {
    let mut failures = Vec::new();
    for (id, dac, skew, want) in [
        ("PR1", -600.0, 400.0, 500.0),
        ("PR2", 600.0, -400.0, -500.0),
    ] {
        let rs: Vec<RunResult> = (0..8).map(|k| run(dac, skew, 0.0, 20.0, k, true)).collect();
        eprintln!(
            "{id} resyncs {:?} (ref 3), max |ppm| {:.1}",
            rs.iter().map(|r| r.resyncs).collect::<Vec<_>>(),
            rs.iter().map(|r| r.max_abs_ppm).fold(0.0, f64::max)
        );
        for (k, r) in rs.iter().enumerate() {
            if r.max_abs_ppm > 1000.0 {
                failures.push(format!("{id} k={k}: |ppm| {}", r.max_abs_ppm));
            }
            if r.seed_ppms.is_empty() || r.seed_ppms.iter().any(|s| (s - want).abs() > 1e-9) {
                failures.push(format!("{id} k={k}: seed_ppm not {want}"));
            }
            if !(1..=6).contains(&r.resyncs) {
                failures.push(format!("{id} k={k}: resyncs {}", r.resyncs));
            }
        }
    }
    assert!(failures.is_empty(), "{failures:#?}");
}

/// PS: same plant, seeding disabled (`update()` only): 700 ≤ max2 ≤ 950 µs.
#[test]
fn pll_gate_ps_harness_sanity() {
    let mut failures = Vec::new();
    let rs: Vec<RunResult> = (0..8)
        .map(|k| run(-20.0, 30.0, 0.0, 20.0, k, false))
        .collect();
    eprintln!(
        "PS max2 per k {:?} (ref 830.5)",
        rs.iter()
            .map(|r| (r.max2 * 10.0).round() / 10.0)
            .collect::<Vec<_>>()
    );
    for (k, r) in rs.iter().enumerate() {
        if !(700.0..=950.0).contains(&r.max2) {
            failures.push(format!("PS k={k}: max2 {:.1}", r.max2));
        }
    }
    assert!(failures.is_empty(), "{failures:#?}");
}
