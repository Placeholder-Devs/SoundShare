//! Open-source Dolby Atmos fallback (SPEC §12.1a, D24b): OpenJOC (`github.com/chyinan/OpenJOC`,
//! Apache-2.0, pure Rust, pinned commit) decodes **E-AC-3 JOC** (Dolby Digital Plus with Atmos)
//! and renders it to 5.1 speakers. It is used only when the phone has no Dolby decoder for the
//! track (`media_ndk` tries the platform `MediaCodec` first). Plain E-AC-3 without JOC, AC-3 and
//! AC-4 are refused by OpenJOC and stay unsupported on such phones.
//!
//! Input is a raw E-AC-3 byte stream (any `Read`): on Android, `media_ndk` feeds it from
//! `AMediaExtractor` samples, so OpenJOC's own FFmpeg-based MP4 loader is never used. Only the
//! speaker path is built (`default-features = false`: no embedded HRTF assets).
//!
//! OpenJOC is third-party code: every call is behind `catch_unwind` (here and in core's
//! `FileSource`), so a panic on a hostile stream becomes `ERR_DECODE`.

use std::io::Read;
use std::panic::{catch_unwind, AssertUnwindSafe};

use openjoc_api::{OpenJocConfig, OpenJocError, OpenJocPacket, OpenJocSession, OpenJocStatus};
use openjoc_container::RawEac3AccessUnitReader;
use soundshare_core::dsp::channels::{ChannelMap, PlaneRoute, Role};
use soundshare_core::error::{Error, Result};
use soundshare_core::source::{ExternalDecoder, MAX_EXTERNAL_CHANNELS};

/// Syncframe size bound: an E-AC-3 syncframe is at most 4096 bytes (OpenJOC's
/// `MAX_SYNCFRAME_BYTES`).
const MAX_FRAME_BYTES: usize = 4096;

/// Access units decoded at most while looking for the first PCM frame (OpenJOC's speaker
/// path has a 609-sample delay, so the first frame normally appears after one or two).
const OPEN_MAX_UNITS: usize = 64;

/// Name reported to logs and the host.
pub const NAME: &str = "OpenJOC (open-source Atmos decoder)";

/// Maps OpenJOC output labels to wire roles. Unknown labels are dropped.
fn route_labels(labels: &[String]) -> Result<ChannelMap> {
    let routes = labels
        .iter()
        .map(|l| {
            let dest = match l.as_str() {
                "FL" | "L" => Some(Role::FL),
                "FR" | "R" => Some(Role::FR),
                "FC" | "C" => Some(Role::FC),
                "LFE" | "LFE1" => Some(Role::LFE),
                "Ls" | "SL" | "SiL" | "Lss" | "Lrs" | "BL" => Some(Role::SL),
                "Rs" | "SR" | "SiR" | "Rss" | "Rrs" | "BR" => Some(Role::SR),
                _ => None,
            };
            PlaneRoute {
                dest,
                gain: if dest.is_some() { 1.0 } else { 0.0 },
            }
        })
        .collect();
    ChannelMap::from_routes(routes, MAX_EXTERNAL_CHANNELS)
}

fn oj_err(e: &OpenJocError) -> Error {
    match e {
        OpenJocError::Unsupported(_) | OpenJocError::InvalidConfig(_) => {
            Error::Unsupported("OpenJOC: not an Atmos (E-AC-3 JOC) stream")
        }
        _ => Error::Decode("OpenJOC decode"),
    }
}

/// An OpenJOC session over a raw E-AC-3 JOC byte stream, rendering 5.1.
pub struct OpenJocDecoder<R: Read> {
    reader: RawEac3AccessUnitReader<R>,
    session: OpenJocSession,
    rate: u32,
    map: ChannelMap,
    first: Option<Vec<f32>>,
    input_done: bool,
    drained: bool,
}

impl<R: Read> OpenJocDecoder<R> {
    /// Opens the stream and decodes until the first PCM frame, which fixes the rate and layout.
    /// A stream OpenJOC does not admit (not JOC) → `Unsupported`.
    pub fn open(raw_eac3: R) -> Result<Self> {
        match catch_unwind(AssertUnwindSafe(|| Self::open_inner(raw_eac3))) {
            Ok(Ok(d)) => Ok(d),
            // A stream OpenJOC can't start on is reported as unsupported, not corrupt: it is
            // usually plain E-AC-3 / AC-3 on a phone without a Dolby decoder.
            Ok(Err(Error::Decode(_) | Error::Unsupported(_))) => Err(Error::Unsupported(
                "no Dolby decoder on this phone, and OpenJOC only decodes Atmos (E-AC-3 JOC)",
            )),
            Ok(Err(e)) => Err(e),
            Err(_) => Err(Error::Decode("OpenJOC panicked")),
        }
    }

    fn open_inner(raw_eac3: R) -> Result<Self> {
        // Default config: speaker render mode, "5.1" (FL FR FC LFE Ls Rs), line DRC.
        let session = OpenJocSession::new(OpenJocConfig::default()).map_err(|e| oj_err(&e))?;
        let mut d = Self {
            reader: RawEac3AccessUnitReader::new(raw_eac3, MAX_FRAME_BYTES),
            session,
            rate: 0,
            map: ChannelMap::by_count(6)?,
            first: None,
            input_done: false,
            drained: false,
        };
        for _ in 0..OPEN_MAX_UNITS {
            if let Some(frame) = d.session.receive_frame() {
                d.rate = frame.sample_rate;
                d.map = route_labels(&frame.channel_labels)?;
                if frame.channel_count != d.map.source_channels {
                    return Err(Error::Decode("OpenJOC channel count"));
                }
                d.first = Some(frame.interleaved_f32);
                return Ok(d);
            }
            if !d.feed_one()? {
                break;
            }
        }
        Err(Error::Unsupported("OpenJOC produced no audio"))
    }

    /// Pushes the next access unit (or drains at end of input). `Ok(false)` when nothing more
    /// can be produced.
    fn feed_one(&mut self) -> Result<bool> {
        if self.drained {
            return Ok(false);
        }
        if self.input_done {
            self.drained = true;
            return match self.session.drain() {
                Ok(_) | Err(OpenJocError::EmptyStream | OpenJocError::AlreadyDrained) => Ok(true),
                Err(e) => Err(oj_err(&e)),
            };
        }
        let unit = match self.reader.next_access_unit() {
            Ok(Some(u)) => u,
            Ok(None) => {
                self.input_done = true;
                return Ok(true);
            }
            Err(_) => return Err(Error::Decode("E-AC-3 stream")),
        };
        let status = self
            .session
            .push_packet(OpenJocPacket {
                data: &unit.bytes,
                pts_samples: None,
                discontinuity: false,
                preroll: false,
            })
            .map_err(|e| oj_err(&e))?;
        match status {
            OpenJocStatus::OutputPending => Err(Error::Internal("OpenJOC output not drained")),
            _ => Ok(true),
        }
    }

    /// The next rendered block (interleaved `f32`, `map.source_channels` planes), or `None`.
    pub fn next_block(&mut self) -> Result<Option<Vec<f32>>> {
        if let Some(f) = self.first.take() {
            return Ok(Some(f));
        }
        loop {
            if let Some(frame) = self.session.receive_frame() {
                if frame.sample_rate != self.rate || frame.channel_count != self.map.source_channels
                {
                    return Err(Error::Unsupported("OpenJOC output format changed"));
                }
                if frame.interleaved_f32.is_empty() {
                    continue;
                }
                return Ok(Some(frame.interleaved_f32));
            }
            if !self.feed_one()? {
                return Ok(None);
            }
        }
    }

    pub fn rate(&self) -> u32 {
        self.rate
    }

    pub fn map(&self) -> &ChannelMap {
        &self.map
    }
}

impl<R: Read + Send> ExternalDecoder for OpenJocDecoder<R> {
    fn sample_rate(&self) -> u32 {
        self.rate
    }
    fn channel_map(&self) -> &ChannelMap {
        &self.map
    }
    fn next_interleaved(&mut self) -> Result<Option<Vec<f32>>> {
        self.next_block()
    }
    fn name(&self) -> &str {
        NAME
    }
}

#[cfg(test)]
#[allow(clippy::unwrap_used, clippy::indexing_slicing, clippy::panic)]
mod tests {
    use super::*;
    use soundshare_core::source::{FileSource, SourceBlock};
    use std::io::Cursor;

    /// A 32 KiB E-AC-3 JOC (Atmos) stream from OpenJOC's test data (Apache-2.0; see
    /// `tests/fixtures/README.md`).
    const JOC: &[u8] = include_bytes!("../tests/fixtures/openjoc-joc.ec3");

    #[test]
    fn labels_map_to_wire_roles() {
        let l: Vec<String> = ["FL", "FR", "FC", "LFE", "Ls", "Rs"]
            .iter()
            .map(|s| (*s).to_owned())
            .collect();
        assert_eq!(route_labels(&l).unwrap(), ChannelMap::by_count(6).unwrap());
        let odd = vec!["FL".to_owned(), "Vhl".to_owned()];
        let m = route_labels(&odd).unwrap();
        assert_eq!(m.routes[1].dest, None);
    }

    #[test]
    fn decodes_real_atmos_stream_to_51() {
        let mut d = OpenJocDecoder::open(Cursor::new(JOC)).unwrap();
        assert_eq!(d.rate(), 48_000);
        assert_eq!(d.map(), &ChannelMap::by_count(6).unwrap());
        let mut frames = 0usize;
        let mut peak = 0f32;
        while let Some(b) = d.next_block().unwrap() {
            assert_eq!(b.len() % 6, 0);
            assert!(b.iter().all(|s| s.is_finite()));
            peak = b.iter().fold(peak, |m, s| m.max(s.abs()));
            frames += b.len() / 6;
        }
        assert!(frames >= 1536, "decoded {frames} frames");
        assert!(peak > 1e-4, "decoded audio is silent (peak {peak})");
    }

    #[test]
    fn plugs_into_core_file_source() {
        let d = OpenJocDecoder::open(Cursor::new(JOC.to_vec())).unwrap();
        let mut src = FileSource::from_external(Box::new(d)).unwrap();
        assert_eq!(src.external_decoder(), Some(NAME));
        assert!(matches!(
            src.next_block().unwrap(),
            Some(SourceBlock::Float(_))
        ));
    }

    #[test]
    fn hostile_and_non_atmos_input_is_refused_not_panicking() {
        // Empty, garbage, truncated and bit-flipped streams.
        assert!(OpenJocDecoder::open(Cursor::new(Vec::<u8>::new())).is_err());
        assert!(OpenJocDecoder::open(Cursor::new(vec![0xA5u8; 8192])).is_err());
        assert!(OpenJocDecoder::open(Cursor::new(JOC[..700].to_vec())).is_err());
        let mut seed = 0x9E37_79B9_7F4A_7C15u64;
        for _ in 0..24 {
            let mut bytes = JOC.to_vec();
            for _ in 0..64 {
                seed ^= seed << 13;
                seed ^= seed >> 7;
                seed ^= seed << 17;
                let i = (seed % bytes.len() as u64) as usize;
                bytes[i] ^= 1 << (seed % 8);
            }
            // Must return (Ok or Err), never panic or hang.
            if let Ok(mut d) = OpenJocDecoder::open(Cursor::new(bytes)) {
                for _ in 0..200 {
                    match d.next_block() {
                        Ok(Some(b)) => assert!(b.len() % d.map().source_channels == 0),
                        Ok(None) | Err(_) => break,
                    }
                }
            }
        }
    }
}
