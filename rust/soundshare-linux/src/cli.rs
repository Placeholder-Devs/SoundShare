//! Command line (SPEC §18): `soundshare-linux host [--mode pcm16|pcm24|flac16|flac24]
//! [--playout-ms 60..500] [--no-bass-mgmt] [--upmix] [--local-output] [--name <≤32>]
//! [--source pipewire|wav:<path>|stdin] [--stdin-format s16le|s24le]`. Default mode `pcm24`.

use std::path::PathBuf;

use clap::{Parser, Subcommand};
use soundshare_core::audio::Mode;
use soundshare_core::limits::NAME_MAX;

use crate::source::StdinFormat;
use crate::ui::parse_mode;

/// `--source`.
#[derive(Debug, Clone, PartialEq, Eq)]
pub enum SourceSpec {
    Pipewire,
    Wav(PathBuf),
    Stdin,
}

pub fn parse_source(s: &str) -> Result<SourceSpec, String> {
    match s {
        "pipewire" => Ok(SourceSpec::Pipewire),
        "stdin" => Ok(SourceSpec::Stdin),
        _ => match s.strip_prefix("wav:") {
            Some(p) if !p.is_empty() => Ok(SourceSpec::Wav(PathBuf::from(p))),
            _ => Err("expected pipewire, wav:<path> or stdin".into()),
        },
    }
}

fn parse_mode_arg(s: &str) -> Result<Mode, String> {
    parse_mode(s).ok_or_else(|| "expected pcm16, pcm24, flac16 or flac24".into())
}

fn parse_stdin_format(s: &str) -> Result<StdinFormat, String> {
    StdinFormat::parse(s).ok_or_else(|| "expected s16le or s24le".into())
}

fn parse_name(s: &str) -> Result<String, String> {
    if s.len() > NAME_MAX {
        return Err(format!("at most {NAME_MAX} bytes"));
    }
    if s.chars().any(char::is_control) {
        return Err("control characters are not allowed".into());
    }
    Ok(s.to_owned())
}

#[derive(Debug, Parser)]
#[command(
    name = "soundshare-linux",
    version,
    about = "SoundShare 5.1 Surround Linux host"
)]
pub struct Cli {
    #[command(subcommand)]
    pub cmd: Cmd,
}

#[derive(Debug, Subcommand)]
pub enum Cmd {
    /// Host a 5.1 surround session (TCP 5010, UDP 5011-5013).
    Host(HostArgs),
}

#[derive(Debug, Clone, clap::Args)]
pub struct HostArgs {
    /// Lossless wire mode.
    #[arg(long, default_value = "pcm24", value_parser = parse_mode_arg)]
    pub mode: Mode,
    /// Playout delay in ms.
    #[arg(long = "playout-ms", default_value_t = 150, value_parser = clap::value_parser!(u16).range(60..=500))]
    pub playout_ms: u16,
    /// Disable the 140 Hz LR4 bass management.
    #[arg(long = "no-bass-mgmt")]
    pub no_bass_mgmt: bool,
    /// Virtual 5.1 upmix for stereo sources.
    #[arg(long)]
    pub upmix: bool,
    /// Play the <140 Hz LFE on the default sink whenever no peer holds the LFE role.
    #[arg(long = "local-output")]
    pub local_output: bool,
    /// Host name shown to peers (≤ 32 bytes).
    #[arg(long, value_parser = parse_name)]
    pub name: Option<String>,
    /// Audio source.
    #[arg(long, default_value = "pipewire", value_parser = parse_source)]
    pub source: SourceSpec,
    /// Raw stdin sample format (6 channels interleaved, 48 kHz).
    #[arg(long = "stdin-format", default_value = "s16le", value_parser = parse_stdin_format)]
    pub stdin_format: StdinFormat,
}

/// Exact message of SPEC §15.3 / §18 (D19) for PipeWire options in a build without the feature.
pub const NO_PIPEWIRE_MSG: &str =
    "this build has no PipeWire support; rebuild with --features pipewire";
/// Exit status for that case (SPEC §15.3, D19).
pub const NO_PIPEWIRE_EXIT: u8 = 2;

/// Pre-flight check run before any socket is bound: `--source pipewire` and `--local-output`
/// need a build with the `pipewire` feature.
pub fn require_pipewire(args: &HostArgs, built_with_pipewire: bool) -> Result<(), &'static str> {
    let needs = args.source == SourceSpec::Pipewire || args.local_output;
    if needs && !built_with_pipewire {
        Err(NO_PIPEWIRE_MSG)
    } else {
        Ok(())
    }
}

/// Default host name: the system host name (filtered and cut to 32 bytes), else "Linux".
pub fn default_name() -> String {
    let raw = std::fs::read_to_string("/proc/sys/kernel/hostname")
        .or_else(|_| std::fs::read_to_string("/etc/hostname"))
        .unwrap_or_default();
    let f = soundshare_core::discovery::filter_name(raw.trim());
    if f.is_empty() {
        "Linux".into()
    } else {
        f
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn parse(args: &[&str]) -> Result<HostArgs, clap::Error> {
        let mut v = vec!["soundshare-linux", "host"];
        v.extend_from_slice(args);
        Cli::try_parse_from(v).map(|c| match c.cmd {
            Cmd::Host(h) => h,
        })
    }

    #[test]
    fn defaults_match_spec() {
        let h = parse(&[]).unwrap();
        assert_eq!(h.mode, Mode::Pcm24);
        assert_eq!(h.playout_ms, 150);
        assert!(!h.no_bass_mgmt && !h.upmix && !h.local_output);
        assert_eq!(h.source, SourceSpec::Pipewire);
        assert_eq!(h.stdin_format, StdinFormat::S16le);
    }

    #[test]
    fn all_flags() {
        let h = parse(&[
            "--mode",
            "flac16",
            "--playout-ms",
            "60",
            "--no-bass-mgmt",
            "--upmix",
            "--local-output",
            "--name",
            "Desk",
            "--source",
            "wav:/tmp/a.wav",
            "--stdin-format",
            "s24le",
        ])
        .unwrap();
        assert_eq!(h.mode, Mode::Flac16);
        assert_eq!(h.playout_ms, 60);
        assert_eq!(h.source, SourceSpec::Wav("/tmp/a.wav".into()));
        assert_eq!(h.stdin_format, StdinFormat::S24le);
        assert_eq!(h.name.as_deref(), Some("Desk"));
    }

    #[test]
    fn pipewire_options_need_the_feature() {
        let pw = parse(&[]).unwrap();
        let lfe = parse(&["--source", "stdin", "--local-output"]).unwrap();
        let wav = parse(&["--source", "wav:/x.wav"]).unwrap();
        assert_eq!(require_pipewire(&pw, false), Err(NO_PIPEWIRE_MSG));
        assert_eq!(require_pipewire(&lfe, false), Err(NO_PIPEWIRE_MSG));
        assert_eq!(require_pipewire(&wav, false), Ok(()));
        assert_eq!(require_pipewire(&pw, true), Ok(()));
        assert_eq!(require_pipewire(&lfe, true), Ok(()));
        assert_eq!(
            NO_PIPEWIRE_MSG,
            "this build has no PipeWire support; rebuild with --features pipewire"
        );
        assert_eq!(NO_PIPEWIRE_EXIT, 2);
    }

    #[test]
    fn rejects_out_of_range() {
        assert!(parse(&["--playout-ms", "59"]).is_err());
        assert!(parse(&["--playout-ms", "501"]).is_err());
        assert!(parse(&["--mode", "flac"]).is_err());
        assert!(parse(&["--name", &"x".repeat(33)]).is_err());
        assert!(parse(&["--source", "wav:"]).is_err());
        assert!(parse(&["--stdin-format", "s32le"]).is_err());
    }
}
