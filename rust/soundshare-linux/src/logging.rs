//! Minimal stderr logger for the `log` facade, with IPv4 redaction (SPEC §14 "Secrets": IPs in
//! logs go through a `PipelineLog.redactIps` equivalent). Pairing codes, keys and transcripts are
//! never passed to the logger in the first place.

use std::io::Write;

/// Replaces the third octet of every dotted-quad IPv4 with `x` (`192.168.1.5` → `192.168.x.5`),
/// exactly like the legacy `PipelineLog.redactIps`. A quad embedded in a longer digit run is left
/// alone.
pub fn redact_ips(s: &str) -> String {
    let b = s.as_bytes();
    let mut out = String::with_capacity(s.len());
    let mut i = 0;
    let mut last = 0;
    while i < b.len() {
        let prev_digit = i > 0 && b[i - 1].is_ascii_digit();
        if !prev_digit && b[i].is_ascii_digit() {
            if let Some((end, third)) = match_quad(b, i) {
                out.push_str(&s[last..third.0]);
                out.push('x');
                out.push_str(&s[third.1..end]);
                last = end;
                i = end;
                continue;
            }
        }
        i += 1;
    }
    out.push_str(&s[last..]);
    out
}

/// Matches `d{1,3}.d{1,3}.d{1,3}.d{1,3}` at `i` not followed by a digit. Returns the end offset
/// and the byte range of the third octet.
fn match_quad(b: &[u8], i: usize) -> Option<(usize, (usize, usize))> {
    let mut p = i;
    let mut third = (0, 0);
    for octet in 0..4 {
        let start = p;
        while p < b.len() && b[p].is_ascii_digit() && p - start < 3 {
            p += 1;
        }
        if p == start {
            return None;
        }
        if octet == 2 {
            third = (start, p);
        }
        if octet < 3 {
            if p < b.len() && b[p] == b'.' {
                p += 1;
            } else {
                return None;
            }
        }
    }
    if p < b.len() && b[p].is_ascii_digit() {
        return None;
    }
    Some((p, third))
}

struct StderrLogger {
    level: log::LevelFilter,
}

impl log::Log for StderrLogger {
    fn enabled(&self, m: &log::Metadata<'_>) -> bool {
        m.level() <= self.level
    }
    fn log(&self, r: &log::Record<'_>) {
        if self.enabled(r.metadata()) {
            let msg = redact_ips(&r.args().to_string());
            let _ = writeln!(std::io::stderr(), "[{}] {}", r.level(), msg);
        }
    }
    fn flush(&self) {}
}

/// Installs the logger. Level from `SS51_LOG` (`error|warn|info|debug|trace`), default `warn`
/// so the terminal UI stays readable.
pub fn init() {
    let level = match std::env::var("SS51_LOG").as_deref() {
        Ok("error") => log::LevelFilter::Error,
        Ok("info") => log::LevelFilter::Info,
        Ok("debug") => log::LevelFilter::Debug,
        Ok("trace") => log::LevelFilter::Trace,
        Ok("off") => log::LevelFilter::Off,
        _ => log::LevelFilter::Warn,
    };
    let logger: &'static StderrLogger = Box::leak(Box::new(StderrLogger { level }));
    if log::set_logger(logger).is_ok() {
        log::set_max_level(level);
    }
}

#[cfg(test)]
mod tests {
    use super::redact_ips;

    #[test]
    fn redacts_like_pipelinelog() {
        assert_eq!(
            redact_ips("peer 192.168.1.5 joined"),
            "peer 192.168.x.5 joined"
        );
        assert_eq!(
            redact_ips("10.0.0.1:5010 and 172.16.33.200"),
            "10.0.x.1:5010 and 172.16.x.200"
        );
        assert_eq!(redact_ips("v1.2.3"), "v1.2.3");
        assert_eq!(redact_ips("1234.1.1.1"), "1234.1.1.1");
        assert_eq!(redact_ips("1.1.1.1234"), "1.1.1.1234");
        assert_eq!(redact_ips("no ip"), "no ip");
        assert_eq!(redact_ips(""), "");
    }
}
