//! `soundshare-linux host …` (SPEC §18). Wires the CLI, the network host, the engine thread,
//! the source (PipeWire sink, WAV or stdin), the terminal UI and clean shutdown on SIGINT /
//! SIGTERM (signal-hook) or panic (drop guards: the host sends BYE 1 and the PipeWire sink is
//! destroyed when its guard drops).

use std::io::{BufRead, IsTerminal, Write};
use std::process::ExitCode;
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::mpsc::{channel, Sender};
use std::sync::Arc;
use std::time::Duration;

use clap::Parser;
use soundshare_core::control::SessionConfig;
use soundshare_linux::cli::{self, default_name, Cli, Cmd, HostArgs, SourceSpec};
use soundshare_linux::engine::{
    run_engine, Engine, EngineCmd, EngineConfig, EngineInput, LocalOut, Reopen, SourceKind,
};
use soundshare_linux::host::{Host, HostConfig, HostHandle};
use soundshare_linux::source::{FrameSource, StdinSource, WavSource};
use soundshare_linux::ui::{self, EngineView, UiCmd};
use soundshare_linux::{lan, logging, sys};

fn main() -> ExitCode {
    logging::init();
    let cli = Cli::parse();
    match cli.cmd {
        Cmd::Host(args) => {
            // SPEC §15.3 / §18 (D19): before any socket is bound, status 2 and the exact message.
            if let Err(msg) = cli::require_pipewire(&args, cfg!(feature = "pipewire")) {
                eprintln!("{msg}");
                return ExitCode::from(cli::NO_PIPEWIRE_EXIT);
            }
            match host_main(args) {
                Ok(()) => ExitCode::SUCCESS,
                Err(e) => {
                    eprintln!("soundshare-linux: {e}");
                    ExitCode::FAILURE
                }
            }
        }
    }
}

fn spawn_commands(from_tty: bool, tx: Sender<UiCmd>) -> Option<std::thread::JoinHandle<()>> {
    let reader: Box<dyn BufRead + Send> = if from_tty {
        match std::fs::File::open("/dev/tty") {
            Ok(f) => Box::new(std::io::BufReader::new(f)),
            Err(_) => return None,
        }
    } else {
        Box::new(std::io::BufReader::new(std::io::stdin()))
    };
    std::thread::Builder::new()
        .name("ss51-keys".into())
        .spawn(move || {
            for line in reader.lines() {
                let Ok(line) = line else { break };
                if let Some(c) = ui::parse_command(&line) {
                    if tx.send(c).is_err() {
                        break;
                    }
                }
            }
        })
        .ok()
}

fn host_main(args: HostArgs) -> Result<(), String> {
    let running = Arc::new(AtomicBool::new(true));
    let term = Arc::new(AtomicBool::new(false));
    for sig in [signal_hook::consts::SIGINT, signal_hook::consts::SIGTERM] {
        signal_hook::flag::register(sig, term.clone()).map_err(|e| e.to_string())?;
    }

    let name = args.name.clone().unwrap_or_else(default_name);
    let session = SessionConfig::new(args.mode, args.playout_ms, !args.no_bass_mgmt, args.upmix);
    let lan_ip = lan::detect_lan_ip();
    let mut hcfg = HostConfig::new(&name, session);
    hcfg.advertised_ip = lan_ip;
    let mut host = Host::start(hcfg).map_err(|e| e.message)?;
    let handle = host.handle();

    // Source.
    let mut _pw_guard: Option<Box<dyn std::any::Any>> = None;
    let mut local: Option<Box<dyn LocalOut>> = None;
    let (kind, input, source_label) = match &args.source {
        SourceSpec::Wav(path) => {
            let src = WavSource::open(path).map_err(|e| format!("{}: {e}", path.display()))?;
            let label = src.describe();
            let stereo = src.is_stereo();
            let p = path.clone();
            let reopen: Reopen =
                Box::new(move || WavSource::open(&p).map(|s| Box::new(s) as Box<dyn FrameSource>));
            (
                SourceKind::Paced { stereo },
                EngineInput::Paced {
                    src: Box::new(src),
                    reopen: Some(reopen),
                },
                label,
            )
        }
        SourceSpec::Stdin => {
            let src = StdinSource::spawn(std::io::stdin(), args.stdin_format);
            let label = src.describe();
            (
                SourceKind::Paced { stereo: false },
                EngineInput::Paced {
                    src: Box::new(src),
                    reopen: None,
                },
                label,
            )
        }
        SourceSpec::Pipewire => {
            #[cfg(all(feature = "pipewire", target_os = "linux"))]
            {
                let lfe = args.local_output.then(|| {
                    Arc::new(std::sync::Mutex::new(
                        soundshare_linux::lfe_out::LfeScheduler::new(),
                    ))
                });
                let (tx, rx) = std::sync::mpsc::sync_channel(256);
                let pw = soundshare_linux::pw::start(
                    soundshare_linux::pw::PwOptions {
                        sink: true,
                        local_lfe: lfe.clone(),
                    },
                    tx,
                )?;
                _pw_guard = Some(Box::new(pw));
                if let Some(l) = lfe {
                    local = Some(Box::new(soundshare_linux::LfeSink(l)));
                }
                (
                    SourceKind::Capture { channels: 6 },
                    EngineInput::Capture(rx),
                    "PipeWire sink \"soundshare_surround\" (6 ch FL FR FC LFE RL RR, 48 kHz)"
                        .into(),
                )
            }
            #[cfg(not(all(feature = "pipewire", target_os = "linux")))]
            {
                // Unreachable: `require_pipewire` already exited with status 2.
                return Err(cli::NO_PIPEWIRE_MSG.into());
            }
        }
    };
    let _ = &mut local;

    let ecfg = EngineConfig {
        session_id: handle.session_id(),
        session,
        local_output: args.local_output,
    };
    let engine = Engine::new(ecfg, handle.clone(), kind, local);
    let (cmd_tx, cmd_rx) = channel::<EngineCmd>();
    let er = running.clone();
    let engine_thread = std::thread::Builder::new()
        .name("ss51-engine".into())
        .spawn(move || run_engine(engine, input, cmd_rx, er, sys::mono_us))
        .map_err(|e| e.to_string())?;

    let (ui_tx, ui_rx) = channel::<UiCmd>();
    let _keys = spawn_commands(matches!(args.source, SourceSpec::Stdin), ui_tx);

    let mut view = EngineView {
        source: source_label,
        capture_clock: None,
        local_output: args.local_output,
    };
    let tty = std::io::stdout().is_terminal();
    let mut last_draw = 0u64;
    while running.load(Ordering::SeqCst) {
        if term.load(Ordering::SeqCst) || engine_thread.is_finished() {
            break;
        }
        while let Ok(c) = ui_rx.try_recv() {
            dispatch(c, &handle, &cmd_tx, &running);
        }
        let now = sys::mono_us();
        if now.saturating_sub(last_draw) >= 1_000_000 {
            last_draw = now;
            let snap = handle.snapshot();
            view.capture_clock = snap.capture_clock;
            draw(&snap, &view, tty);
        }
        std::thread::sleep(Duration::from_millis(50));
    }
    running.store(false, Ordering::SeqCst);
    let _ = engine_thread.join();
    host.shutdown();
    drop(_pw_guard);
    println!("soundshare-linux: stopped");
    Ok(())
}

fn dispatch(c: UiCmd, h: &HostHandle, tx: &Sender<EngineCmd>, running: &AtomicBool) {
    match c {
        UiCmd::Start => {
            let _ = tx.send(EngineCmd::Start);
        }
        UiCmd::Stop => {
            let _ = tx.send(EngineCmd::Stop);
        }
        UiCmd::CycleMode => {
            let _ = tx.send(EngineCmd::CycleMode);
        }
        UiCmd::SetMode(m) => {
            let _ = tx.send(EngineCmd::SetMode(m));
        }
        UiCmd::RotateCode => h.rotate_code(),
        UiCmd::TogglePairing => {
            let open = h.snapshot().pairing_open;
            h.set_pairing_open(!open);
        }
        UiCmd::Assign(p, r) => {
            h.assign_role(p, r);
        }
        UiCmd::Kick(p) => {
            h.kick(p);
        }
        UiCmd::Calibrate(peer) => {
            let _ = h.start_calibration(peer);
        }
        UiCmd::CalAbort => h.abort_calibration(),
        UiCmd::Quit => running.store(false, Ordering::SeqCst),
        UiCmd::Help => {}
    }
}

fn draw(snap: &soundshare_linux::host::HostSnapshot, view: &EngineView, tty: bool) {
    let s = ui::render(snap, view);
    let mut out = std::io::stdout().lock();
    if tty {
        let _ = out.write_all(b"\x1b[2J\x1b[H");
    }
    let _ = out.write_all(s.as_bytes());
    let _ = out.flush();
}
