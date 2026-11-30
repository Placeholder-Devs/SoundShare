//! Unclocked host sources (SPEC §15.3, §18): `--source wav:<path>` (decoded by core's symphonia
//! `FileSource`, channel-mapped to wire order and converted to 48 kHz by core's `SourceSrc`) and
//! `--source stdin` (interleaved 6-channel S16LE or S24_3LE at 48 kHz). Both are paced by
//! CLOCK_MONOTONIC in the engine and are never drift-corrected (no corrector → the W-2 rule never
//! applies, LCF4).

use std::collections::VecDeque;
use std::io::Read;
use std::path::Path;
use std::sync::mpsc::{sync_channel, Receiver, TryRecvError};

use soundshare_core::dsp::Frame6;
use soundshare_core::limits::SAMPLE_RATE;
use soundshare_core::source::{FileSource, SourceBlock, SourceSrc};
use soundshare_core::{Error, Result};

/// Result of one source read.
#[derive(Debug)]
pub enum SourceRead {
    /// Up to the requested number of 48 kHz frames in wire order.
    Block(SourceBlock),
    /// No data available right now (live stdin): the engine plays silence to keep the timeline.
    Underrun,
    /// End of stream.
    Eof,
}

/// A 48 kHz source in wire order, pulled by the engine at the CLOCK_MONOTONIC pace.
pub trait FrameSource: Send {
    fn read(&mut self, max_frames: usize) -> Result<SourceRead>;
    /// True for a 2-channel FL/FR source (Virtual 5.1 eligible, §12.4).
    fn is_stereo(&self) -> bool;
    /// Short label for the TUI.
    fn describe(&self) -> String;
}

/// Splits the first `n` frames off `b` (wire order is unchanged).
pub fn take_front(b: &mut SourceBlock, n: usize) -> SourceBlock {
    match b {
        SourceBlock::Int { bits, frames } => {
            let n = n.min(frames.len());
            let head: Vec<[i32; 6]> = frames.drain(..n).collect();
            SourceBlock::Int {
                bits: *bits,
                frames: head,
            }
        }
        SourceBlock::Float(frames) => {
            let n = n.min(frames.len());
            SourceBlock::Float(frames.drain(..n).collect())
        }
    }
}

/// A lossless file (WAV/FLAC/MKV) decoded by core.
pub struct WavSource {
    file: FileSource,
    src: Option<SourceSrc>,
    pending: Option<SourceBlock>,
    eof: bool,
    label: String,
}

impl WavSource {
    pub fn open(path: &Path) -> Result<Self> {
        let f = std::fs::File::open(path).map_err(|e| Error::Io(e.to_string()))?;
        let ext = path.extension().and_then(|e| e.to_str()).map(str::to_owned);
        let file = FileSource::open(Box::new(f), ext.as_deref())?;
        let src = if file.sample_rate() == SAMPLE_RATE {
            None
        } else {
            Some(SourceSrc::new(file.sample_rate())?)
        };
        let label = format!(
            "file {} ({} Hz, {} ch{})",
            path.file_name().and_then(|n| n.to_str()).unwrap_or("?"),
            file.sample_rate(),
            file.channel_map().source_channels,
            file.source_bits()
                .map(|b| format!(", {b}-bit"))
                .unwrap_or_default()
        );
        Ok(Self {
            file,
            src,
            pending: None,
            eof: false,
            label,
        })
    }

    fn refill(&mut self) -> Result<()> {
        while self.pending.as_ref().map_or(true, SourceBlock::is_empty) && !self.eof {
            match self.file.next_block()? {
                None => self.eof = true,
                Some(b) => {
                    let b = match self.src.as_mut() {
                        None => b,
                        Some(src) => SourceBlock::Float(src.process(&b.to_float())),
                    };
                    self.pending = Some(b);
                }
            }
        }
        Ok(())
    }
}

impl FrameSource for WavSource {
    fn read(&mut self, max_frames: usize) -> Result<SourceRead> {
        self.refill()?;
        match self.pending.as_mut() {
            Some(b) if !b.is_empty() => Ok(SourceRead::Block(take_front(b, max_frames))),
            _ => Ok(SourceRead::Eof),
        }
    }
    fn is_stereo(&self) -> bool {
        self.file.channel_map().is_stereo()
    }
    fn describe(&self) -> String {
        self.label.clone()
    }
}

/// `--stdin-format`.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum StdinFormat {
    S16le,
    S24le,
}

impl StdinFormat {
    pub fn parse(s: &str) -> Option<Self> {
        match s {
            "s16le" => Some(Self::S16le),
            "s24le" => Some(Self::S24le),
            _ => None,
        }
    }
    pub fn bits(self) -> u32 {
        match self {
            Self::S16le => 16,
            Self::S24le => 24,
        }
    }
    pub fn bytes_per_frame(self) -> usize {
        6 * self.bits() as usize / 8
    }
}

/// Decodes whole interleaved 6-channel frames (S16LE or packed S24_3LE).
pub fn decode_raw_frames(fmt: StdinFormat, bytes: &[u8], out: &mut Vec<[i32; 6]>) {
    let bpf = fmt.bytes_per_frame();
    for fr in bytes.chunks_exact(bpf) {
        let mut f = [0i32; 6];
        match fmt {
            StdinFormat::S16le => {
                for (c, s) in fr.chunks_exact(2).enumerate() {
                    f[c] = i32::from(i16::from_le_bytes([s[0], s[1]]));
                }
            }
            StdinFormat::S24le => {
                for (c, s) in fr.chunks_exact(3).enumerate() {
                    let v = i32::from(s[0]) | (i32::from(s[1]) << 8) | (i32::from(s[2]) << 16);
                    f[c] = (v << 8) >> 8;
                }
            }
        }
        out.push(f);
    }
}

/// Raw interleaved 6-channel PCM from a reader (stdin) on a background thread, with a bounded
/// queue (≈ 0.5 s) so a piped file is back-pressured and a live pipe can underrun.
pub struct StdinSource {
    fmt: StdinFormat,
    rx: Receiver<Vec<[i32; 6]>>,
    pending: VecDeque<[i32; 6]>,
    done: bool,
}

impl StdinSource {
    /// Frames per queued chunk (10 ms).
    const CHUNK: usize = 480;

    pub fn spawn<R: Read + Send + 'static>(mut reader: R, fmt: StdinFormat) -> Self {
        let (tx, rx) = sync_channel::<Vec<[i32; 6]>>(50);
        std::thread::Builder::new()
            .name("ss51-stdin".into())
            .spawn(move || {
                let bpf = fmt.bytes_per_frame();
                let mut buf = vec![0u8; bpf * Self::CHUNK];
                let mut filled = 0usize;
                loop {
                    match reader.read(&mut buf[filled..]) {
                        Ok(0) => break,
                        Ok(n) => {
                            filled += n;
                            let whole = filled / bpf * bpf;
                            if whole == buf.len() {
                                let mut frames = Vec::with_capacity(Self::CHUNK);
                                decode_raw_frames(fmt, &buf[..whole], &mut frames);
                                if tx.send(frames).is_err() {
                                    return;
                                }
                                filled = 0;
                            }
                        }
                        Err(e) if e.kind() == std::io::ErrorKind::Interrupted => {}
                        Err(_) => break,
                    }
                }
                let whole = filled / bpf * bpf;
                if whole > 0 {
                    let mut frames = Vec::new();
                    decode_raw_frames(fmt, &buf[..whole], &mut frames);
                    let _ = tx.send(frames);
                }
            })
            .ok();
        Self {
            fmt,
            rx,
            pending: VecDeque::new(),
            done: false,
        }
    }
}

impl FrameSource for StdinSource {
    fn read(&mut self, max_frames: usize) -> Result<SourceRead> {
        while self.pending.len() < max_frames && !self.done {
            match self.rx.try_recv() {
                Ok(v) => self.pending.extend(v),
                Err(TryRecvError::Empty) => break,
                Err(TryRecvError::Disconnected) => self.done = true,
            }
        }
        if self.pending.is_empty() {
            return Ok(if self.done {
                SourceRead::Eof
            } else {
                SourceRead::Underrun
            });
        }
        let n = max_frames.min(self.pending.len());
        Ok(SourceRead::Block(SourceBlock::Int {
            bits: self.fmt.bits(),
            frames: self.pending.drain(..n).collect(),
        }))
    }
    fn is_stereo(&self) -> bool {
        false
    }
    fn describe(&self) -> String {
        format!("stdin (6 ch, 48 kHz, {}-bit LE)", self.fmt.bits())
    }
}

/// Silence of `n` frames (underrun fill).
pub fn silence(n: usize) -> SourceBlock {
    SourceBlock::Float(vec![[0.0; 6]; n])
}

/// Frames of a float block (helper for tests and the PipeWire path).
pub fn float_block(frames: Vec<Frame6>) -> SourceBlock {
    SourceBlock::Float(frames)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn raw_decode_s16_s24() {
        let mut out = Vec::new();
        let mut b = Vec::new();
        for v in [-1i16, 0, 1, 32767, -32768, 0x1234] {
            b.extend_from_slice(&v.to_le_bytes());
        }
        decode_raw_frames(StdinFormat::S16le, &b, &mut out);
        assert_eq!(out, vec![[-1, 0, 1, 32767, -32768, 0x1234]]);
        out.clear();
        let mut b = Vec::new();
        for v in [-1i32, 0, 1, 8_388_607, -8_388_608, 0x123456] {
            b.extend_from_slice(&v.to_le_bytes()[..3]);
        }
        b.push(0xAA); // trailing partial frame is ignored
        decode_raw_frames(StdinFormat::S24le, &b, &mut out);
        assert_eq!(out, vec![[-1, 0, 1, 8_388_607, -8_388_608, 0x123456]]);
    }

    #[test]
    fn stdin_source_reads_then_eof() {
        let mut b = Vec::new();
        for i in 0..1000i16 {
            for c in 0..6i16 {
                b.extend_from_slice(&(i * 6 + c).to_le_bytes());
            }
        }
        let mut s = StdinSource::spawn(std::io::Cursor::new(b), StdinFormat::S16le);
        let mut got = Vec::new();
        let t = std::time::Instant::now();
        loop {
            match s.read(300).unwrap() {
                SourceRead::Block(SourceBlock::Int { bits, frames }) => {
                    assert_eq!(bits, 16);
                    got.extend(frames);
                }
                SourceRead::Block(_) => panic!("int expected"),
                SourceRead::Underrun => std::thread::sleep(std::time::Duration::from_millis(1)),
                SourceRead::Eof => break,
            }
            assert!(t.elapsed().as_secs() < 5);
        }
        assert_eq!(got.len(), 1000);
        assert_eq!(got[999], [5994, 5995, 5996, 5997, 5998, 5999]);
    }

    #[test]
    fn take_front_splits() {
        let mut b = SourceBlock::Int {
            bits: 16,
            frames: vec![[1; 6], [2; 6], [3; 6]],
        };
        let h = take_front(&mut b, 2);
        assert_eq!(h.len(), 2);
        assert_eq!(b.len(), 1);
    }
}
