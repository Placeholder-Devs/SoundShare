//! Terminal UI (SPEC §18): pairing code, chosen LAN IP, roster (role, name, IP, RTT, loss, FEC
//! recovered, late), mode toggle keys, and the W-2 status line. Commands are line-based (type a
//! key, then Enter) so no raw-terminal (termios) FFI is needed.

use soundshare_core::audio::Mode;
use soundshare_core::dsp::Role;
use soundshare_core::limits::ROLE_NONE;

use crate::host::{role_name, HostSnapshot};

/// One operator command.
#[derive(Debug, Clone, PartialEq, Eq)]
pub enum UiCmd {
    /// `s`: start a new epoch (no-op while streaming).
    Start,
    /// `x`: stop the stream.
    Stop,
    /// `m`: next mode; `m pcm16|pcm24|flac16|flac24`: that mode.
    CycleMode,
    SetMode(Mode),
    /// `r`: rotate the pairing code.
    RotateCode,
    /// `p`: toggle accepting new peers.
    TogglePairing,
    /// `a <peer_id> <FL|FR|FC|LFE|SL|SR|RL|RR|standby>`.
    Assign(u8, u8),
    /// `k <peer_id>`.
    Kick(u8),
    /// `c`: calibrate with the first peer announcing MIC_CALIBRATOR; `c <peer>`: with that
    /// peer's mic (§13).
    Calibrate(Option<u8>),
    /// `c x`: abort the running calibration (CAL_ABORT reason 4).
    CalAbort,
    /// `q`.
    Quit,
    Help,
}

pub fn parse_mode(s: &str) -> Option<Mode> {
    match s.to_ascii_lowercase().as_str() {
        "pcm16" => Some(Mode::Pcm16),
        "pcm24" => Some(Mode::Pcm24),
        "flac16" => Some(Mode::Flac16),
        "flac24" => Some(Mode::Flac24),
        _ => None,
    }
}

pub fn mode_name(m: Mode) -> &'static str {
    match m {
        Mode::Pcm16 => "pcm16",
        Mode::Pcm24 => "pcm24",
        Mode::Flac16 => "flac16",
        Mode::Flac24 => "flac24",
    }
}

fn parse_role(s: &str) -> Option<u8> {
    if s.eq_ignore_ascii_case("standby") || s == "-" {
        return Some(ROLE_NONE);
    }
    Role::parse(&s.to_ascii_uppercase()).map(|r| r.index() as u8)
}

/// Parses one command line. `None` = not a command.
pub fn parse_command(line: &str) -> Option<UiCmd> {
    let mut it = line.split_whitespace();
    let head = it.next()?;
    let a1 = it.next();
    let a2 = it.next();
    if it.next().is_some() {
        return None;
    }
    match (head, a1, a2) {
        ("s", None, None) => Some(UiCmd::Start),
        ("x", None, None) => Some(UiCmd::Stop),
        ("m", None, None) => Some(UiCmd::CycleMode),
        ("m", Some(m), None) => parse_mode(m).map(UiCmd::SetMode),
        ("r", None, None) => Some(UiCmd::RotateCode),
        ("p", None, None) => Some(UiCmd::TogglePairing),
        ("a", Some(p), Some(r)) => Some(UiCmd::Assign(p.parse().ok()?, parse_role(r)?)),
        ("k", Some(p), None) => Some(UiCmd::Kick(p.parse().ok()?)),
        ("c", None, None) => Some(UiCmd::Calibrate(None)),
        ("c", Some("x"), None) => Some(UiCmd::CalAbort),
        ("c", Some(p), None) => Some(UiCmd::Calibrate(Some(p.parse().ok()?))),
        ("q", None, None) => Some(UiCmd::Quit),
        ("h" | "?", None, None) => Some(UiCmd::Help),
        _ => None,
    }
}

pub const HELP: &str =
    "keys (then Enter): s start | x stop | m next mode (pcm16/pcm24/flac16/flac24) | \
m <mode> | a <peer> <FL|FR|FC|LFE|SL|SR|standby> assign role | k <peer> kick | r new code | \
p pairing on/off | c [peer] calibrate with that mic | c x abort calibration | q quit";

/// Extra engine-side lines for the TUI.
#[derive(Debug, Clone, Default)]
pub struct EngineView {
    pub source: String,
    /// Capture clock (PipeWire only): `(ppm, locked, clock_fault)`.
    pub capture_clock: Option<(f64, bool, bool)>,
    pub local_output: bool,
}

/// Renders the whole screen.
pub fn render(s: &HostSnapshot, ev: &EngineView) -> String {
    let mut o = String::new();
    o.push_str("SoundShare 5.1 Surround host\n");
    o.push_str(&format!(
        "  Pairing code: {}  {}\n",
        s.code,
        if s.pairing_open {
            "(accepting peers)"
        } else {
            "(pairing closed)"
        }
    ));
    o.push_str(&format!(
        "  LAN IP: {}  ports {}/tcp {}-{}/udp  session {:08x}\n",
        s.advertised_ip, s.ports.ctrl, s.ports.audio, s.ports.discovery, s.session_id
    ));
    let lossless = match s.session.mode {
        Mode::Pcm16 | Mode::Pcm24 => "PCM",
        Mode::Flac16 | Mode::Flac24 => "FLAC",
    };
    o.push_str(&format!(
        "  Mode: {} (lossless {lossless})  playout {} ms  bass mgmt {}  upmix {}\n",
        mode_name(s.session.mode),
        s.session.playout_delay_ms,
        if s.session.bass_mgmt {
            "on (140 Hz LR4)"
        } else {
            "off"
        },
        if s.session.upmix {
            "Virtual 5.1 (not bit-perfect)"
        } else {
            "off"
        },
    ));
    o.push_str(&format!("  Source: {}\n", ev.source));
    if let Some((ppm, locked, fault)) = ev.capture_clock {
        o.push_str(&format!(
            "  Capture clock: {ppm:+.1} ppm {}{}\n",
            if locked { "locked" } else { "settling" },
            if fault { " FAULT" } else { "" }
        ));
    }
    match s.stream {
        Some(st) => o.push_str(&format!(
            "  Stream: epoch {} streaming ({})\n",
            st.epoch,
            mode_name(st.mode)
        )),
        None => o.push_str("  Stream: stopped\n"),
    }
    if ev.local_output {
        let lfe_peer = s.peers.iter().any(|p| p.role == 3);
        o.push_str(&format!(
            "  Local LFE output: {}\n",
            if lfe_peer {
                "idle (an LFE peer is present)"
            } else {
                "playing <140 Hz on the default sink"
            }
        ));
    }
    if let Some(line) = &s.status {
        o.push_str(&format!("\n{line}\n"));
    }
    if let Some(c) = &s.calibration {
        let roles: Vec<&str> = c.roles.iter().map(|r| role_name(*r)).collect();
        let secs = |a: u64, b: u64| a.saturating_sub(b) as f64 / 1e6;
        let phase = if s.now_us < c.capture_start_us {
            format!(
                "capture starts in {:.1} s",
                secs(c.capture_start_us, s.now_us)
            )
        } else if s.now_us < c.capture_end_us {
            format!("chirping, {:.1} s left", secs(c.capture_end_us, s.now_us))
        } else {
            format!(
                "waiting for the report ({:.1} s left)",
                secs(c.deadline_us, s.now_us)
            )
        };
        o.push_str(&format!(
            "\n  Calibration #{}: mic = peer {}, slots {}: {phase}\n",
            c.cal_id,
            c.calibrator,
            roles.join(" ")
        ));
    }
    if let Some(l) = &s.cal_last {
        o.push_str(&format!("  Last calibration: {l}\n"));
    }
    o.push_str(&format!(
        "\n  Speakers ({}/6):\n  {:<3} {:<8} {:<16} {:<15} {:>8} {:>7} {:>6} {:>6} {:>9}\n",
        s.peers.len(),
        "id",
        "role",
        "name",
        "ip",
        "rtt",
        "loss",
        "fec",
        "late",
        "offset"
    ));
    for p in &s.peers {
        let (rtt, loss, fec, late) = match p.telemetry {
            Some(t) => {
                let total = u64::from(t.pkts_received) + u64::from(t.lost);
                let loss = if total == 0 {
                    0.0
                } else {
                    100.0 * f64::from(t.lost) / total as f64
                };
                (
                    format!("{:.1}ms", f64::from(t.rtt_us) / 1000.0),
                    format!("{loss:.2}%"),
                    t.fec_recovered.to_string(),
                    t.late.to_string(),
                )
            }
            None => ("-".into(), "-".into(), "-".into(), "-".into()),
        };
        let name: String = p.name.chars().take(16).collect();
        o.push_str(&format!(
            "  {:<3} {:<8} {:<16} {:<15} {:>8} {:>7} {:>6} {:>6} {:>6} µs{}\n",
            p.peer_id,
            if p.role == ROLE_NONE {
                "standby"
            } else {
                role_name(p.role)
            },
            name,
            p.ip.to_string(),
            rtt,
            loss,
            fec,
            late,
            p.role_offset_us,
            if p.subscribed {
                ""
            } else {
                "  (no audio subscription)"
            }
        ));
    }
    if !s.events.is_empty() {
        o.push_str("\n  Recent:\n");
        for e in s.events.iter().rev().take(5).rev() {
            o.push_str(&format!("   - {e}\n"));
        }
    }
    o.push_str(&format!("\n  {HELP}\n"));
    o
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn commands_parse() {
        assert_eq!(parse_command("s"), Some(UiCmd::Start));
        assert_eq!(parse_command(" m "), Some(UiCmd::CycleMode));
        assert_eq!(
            parse_command("m flac24"),
            Some(UiCmd::SetMode(Mode::Flac24))
        );
        assert_eq!(parse_command("a 3 LFE"), Some(UiCmd::Assign(3, 3)));
        assert_eq!(parse_command("a 2 rl"), Some(UiCmd::Assign(2, 4)));
        assert_eq!(parse_command("a 2 RR"), Some(UiCmd::Assign(2, 5)));
        assert_eq!(
            parse_command("a 2 standby"),
            Some(UiCmd::Assign(2, ROLE_NONE))
        );
        assert_eq!(parse_command("k 6"), Some(UiCmd::Kick(6)));
        assert_eq!(parse_command("a 2 XX"), None);
        assert_eq!(parse_command("m pcm32"), None);
        assert_eq!(parse_command(""), None);
        assert_eq!(parse_command("s s"), None);
        assert_eq!(parse_command("c"), Some(UiCmd::Calibrate(None)));
        assert_eq!(parse_command("c 4"), Some(UiCmd::Calibrate(Some(4))));
        assert_eq!(parse_command("c x"), Some(UiCmd::CalAbort));
        assert_eq!(parse_command("c y"), None);
    }
}
