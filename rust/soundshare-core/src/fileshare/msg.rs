//! FS2 control messages (FILESHARE_SYNC_SPEC §4.2): big-endian, exact sizes, every string
//! length-prefixed (u16) and capped. Carried as the `msg_type` + plaintext of a SURROUND §6
//! CTRL envelope, so the pairing, AEAD and replay rules are the surround ones. File bytes travel
//! in FILE_DATA messages on the same stream (at most [`FS_CHUNK`] per frame), interleaved with
//! control. Parsing untrusted bytes never panics.

#![deny(
    clippy::indexing_slicing,
    clippy::unwrap_used,
    clippy::expect_used,
    clippy::panic
)]

use crate::error::{Error, Result};
use crate::fileshare::timeline::{PlayState, TrackId, TrackTimeline};
use crate::fileshare::{FS_CHUNK, FS_MAGIC, FS_MAX_FILE, FS_PROTO};
use crate::limits::{CTRL_PLAINTEXT_MAX, MAX_PEERS};
use crate::wire::{Reader, Writer};

pub const MSG_SESSION_INFO: u8 = 0x10;
pub const MSG_QUEUE_RESET: u8 = 0x20;
pub const MSG_QUEUE_ADD: u8 = 0x21;
pub const MSG_QUEUE_REMOVE: u8 = 0x22;
pub const MSG_QUEUE_MOVE: u8 = 0x23;
pub const MSG_TIMELINE: u8 = 0x30;
pub const MSG_REQUEST: u8 = 0x31;
pub const MSG_READY: u8 = 0x32;
pub const MSG_FILE_OFFER: u8 = 0x40;
pub const MSG_FILE_ACCEPT: u8 = 0x41;
pub const MSG_FILE_REJECT: u8 = 0x42;
pub const MSG_FILE_DATA: u8 = 0x43;
pub const MSG_FILE_DONE: u8 = 0x44;
pub const MSG_PEERS: u8 = 0x50;
pub const MSG_SYNC_REPORT: u8 = 0x51;
pub const MSG_KEEPALIVE: u8 = 0x60;
pub const MSG_BYE: u8 = 0x7E;

/// String caps.
pub const TITLE_MAX: usize = 256;
pub const MIME_MAX: usize = 64;
pub const FORMAT_MAX: usize = 64;

/// FS_REQUEST actions.
pub mod action {
    pub const PLAY: u8 = 1;
    pub const PAUSE: u8 = 2;
    pub const SEEK: u8 = 3;
    pub const TRACK: u8 = 4;
    pub const NEXT: u8 = 5;
    pub const PREV: u8 = 6;
    pub const TOGGLE: u8 = 7;
    pub const STOP: u8 = 8;
}

/// FS_FILE_REJECT reasons.
pub mod reject {
    pub const HAVE: u8 = 1;
    pub const NO_SPACE: u8 = 2;
    pub const TOO_BIG: u8 = 3;
    pub const BUSY: u8 = 4;
    pub const UNKNOWN_TRACK: u8 = 5;
}

/// One queue entry (QUEUE_ADD).
#[derive(Clone, Debug, PartialEq, Eq, Default)]
pub struct QueueItem {
    pub id: TrackId,
    pub name: String,
    pub artist: String,
    pub album: String,
    pub size: u64,
    pub mime: String,
    pub duration_ms: u32,
    pub format_desc: String,
    pub sha256: [u8; 32],
    /// 0 = the host; otherwise the peer id that added it.
    pub owner: u8,
}

/// Truncates `s` to at most `max` bytes on a char boundary (local strings before sending).
pub fn truncate_str(s: &str, max: usize) -> String {
    let mut end = s.len().min(max);
    while end > 0 && !s.is_char_boundary(end) {
        end -= 1;
    }
    s.get(..end).unwrap_or("").to_owned()
}

fn put_str(w: &mut Writer, s: &str, max: usize) -> Result<()> {
    let b = s.as_bytes();
    if b.len() > max {
        return Err(Error::Oversized);
    }
    w.u16(b.len() as u16).bytes(b);
    Ok(())
}

fn get_str(r: &mut Reader<'_>, max: usize) -> Result<String> {
    let n = usize::from(r.u16()?);
    if n > max {
        return Err(Error::Oversized);
    }
    let raw = r.bytes(n)?;
    let s = core::str::from_utf8(raw).map_err(|_| Error::BadField("utf-8"))?;
    Ok(s.to_owned())
}

impl QueueItem {
    fn encode_into(&self, w: &mut Writer) -> Result<()> {
        if self.size == 0 || self.size > FS_MAX_FILE {
            return Err(Error::BadField("file size"));
        }
        w.bytes(&self.id);
        put_str(w, &self.name, TITLE_MAX)?;
        put_str(w, &self.artist, TITLE_MAX)?;
        put_str(w, &self.album, TITLE_MAX)?;
        w.u64(self.size);
        put_str(w, &self.mime, MIME_MAX)?;
        w.u32(self.duration_ms);
        put_str(w, &self.format_desc, FORMAT_MAX)?;
        w.bytes(&self.sha256).u8(self.owner);
        Ok(())
    }

    fn parse_from(r: &mut Reader<'_>) -> Result<Self> {
        let id = r.array::<16>()?;
        let name = get_str(r, TITLE_MAX)?;
        let artist = get_str(r, TITLE_MAX)?;
        let album = get_str(r, TITLE_MAX)?;
        let size = r.u64()?;
        if size == 0 || size > FS_MAX_FILE {
            return Err(Error::BadField("file size"));
        }
        let mime = get_str(r, MIME_MAX)?;
        let duration_ms = r.u32()?;
        let format_desc = get_str(r, FORMAT_MAX)?;
        let sha256 = r.array::<32>()?;
        let owner = r.u8()?;
        if usize::from(owner) > MAX_PEERS {
            return Err(Error::BadField("owner"));
        }
        Ok(Self {
            id,
            name,
            artist,
            album,
            size,
            mime,
            duration_ms,
            format_desc,
            sha256,
            owner,
        })
    }
}

/// A connected device as the host lists it (FS_PEERS).
#[derive(Clone, Debug, PartialEq, Eq)]
pub struct PeerEntry {
    pub peer_id: u8,
    pub name: String,
    /// The device has a locked clock (a SYNC_REPORT said so).
    pub synced: bool,
}

#[derive(Clone, Debug, PartialEq, Eq)]
pub enum FsMsg {
    /// h→p, first message after the handshake.
    SessionInfo {
        host_name: String,
    },
    /// h→p: the queue snapshot that follows replaces the receiver's queue.
    QueueReset,
    /// Either way; the host validates and rebroadcasts.
    QueueAdd(QueueItem),
    QueueRemove {
        id: TrackId,
    },
    QueueMove {
        id: TrackId,
        to: u16,
    },
    /// h→p: the only playback-state message.
    Timeline(TrackTimeline),
    /// p→h: `action` from [`action`]; `id`/`pos48` where the action needs them.
    Request {
        action: u8,
        id: TrackId,
        pos48: u64,
    },
    /// p→h: the file of `id` is complete and its hash verified.
    Ready {
        id: TrackId,
    },
    FileOffer {
        xfer: u32,
        id: TrackId,
        size: u64,
        sha256: [u8; 32],
    },
    FileAccept {
        xfer: u32,
    },
    FileReject {
        xfer: u32,
        reason: u8,
    },
    FileData {
        xfer: u32,
        offset: u64,
        data: Vec<u8>,
    },
    FileDone {
        xfer: u32,
        ok: bool,
    },
    /// h→p: the connected devices.
    Peers(Vec<PeerEntry>),
    /// p→h, 1 Hz.
    SyncReport {
        rtt_us: u32,
        sigma_us: u32,
        locked: bool,
    },
    Keepalive {
        mono_us: u64,
    },
    Bye {
        reason: u8,
    },
}

impl FsMsg {
    pub fn msg_type(&self) -> u8 {
        match self {
            Self::SessionInfo { .. } => MSG_SESSION_INFO,
            Self::QueueReset => MSG_QUEUE_RESET,
            Self::QueueAdd(_) => MSG_QUEUE_ADD,
            Self::QueueRemove { .. } => MSG_QUEUE_REMOVE,
            Self::QueueMove { .. } => MSG_QUEUE_MOVE,
            Self::Timeline(_) => MSG_TIMELINE,
            Self::Request { .. } => MSG_REQUEST,
            Self::Ready { .. } => MSG_READY,
            Self::FileOffer { .. } => MSG_FILE_OFFER,
            Self::FileAccept { .. } => MSG_FILE_ACCEPT,
            Self::FileReject { .. } => MSG_FILE_REJECT,
            Self::FileData { .. } => MSG_FILE_DATA,
            Self::FileDone { .. } => MSG_FILE_DONE,
            Self::Peers(_) => MSG_PEERS,
            Self::SyncReport { .. } => MSG_SYNC_REPORT,
            Self::Keepalive { .. } => MSG_KEEPALIVE,
            Self::Bye { .. } => MSG_BYE,
        }
    }

    pub fn encode(&self) -> Result<Vec<u8>> {
        let mut w = Writer::new();
        match self {
            Self::SessionInfo { host_name } => {
                w.u32(FS_MAGIC).u8(FS_PROTO);
                w.name(&crate::wire::truncate_name(host_name))?;
            }
            Self::QueueReset => {}
            Self::QueueAdd(it) => it.encode_into(&mut w)?,
            Self::QueueRemove { id } => {
                w.bytes(id);
            }
            Self::QueueMove { id, to } => {
                w.bytes(id).u16(*to);
            }
            Self::Timeline(t) => {
                w.u32(t.epoch)
                    .bytes(&t.track)
                    .u8(t.state as u8)
                    .u64(t.anchor_host_us)
                    .u64(t.anchor_pos)
                    .u64(t.cont_len);
            }
            Self::Request { action, id, pos48 } => {
                w.u8(*action).bytes(id).u64(*pos48);
            }
            Self::Ready { id } => {
                w.bytes(id);
            }
            Self::FileOffer {
                xfer,
                id,
                size,
                sha256,
            } => {
                if *size == 0 || *size > FS_MAX_FILE {
                    return Err(Error::BadField("file size"));
                }
                w.u32(*xfer).bytes(id).u64(*size).bytes(sha256);
            }
            Self::FileAccept { xfer } => {
                w.u32(*xfer);
            }
            Self::FileReject { xfer, reason } => {
                w.u32(*xfer).u8(*reason);
            }
            Self::FileData { xfer, offset, data } => {
                if data.is_empty() || data.len() > FS_CHUNK {
                    return Err(Error::BadField("chunk size"));
                }
                w.u32(*xfer).u64(*offset).bytes(data);
            }
            Self::FileDone { xfer, ok } => {
                w.u32(*xfer).u8(u8::from(*ok));
            }
            Self::Peers(list) => {
                if list.len() > MAX_PEERS {
                    return Err(Error::Oversized);
                }
                w.u8(list.len() as u8);
                for p in list {
                    w.u8(p.peer_id).u8(u8::from(p.synced));
                    w.name(&crate::wire::truncate_name(&p.name))?;
                }
            }
            Self::SyncReport {
                rtt_us,
                sigma_us,
                locked,
            } => {
                w.u32(*rtt_us).u32(*sigma_us).u8(u8::from(*locked));
            }
            Self::Keepalive { mono_us } => {
                w.u64(*mono_us);
            }
            Self::Bye { reason } => {
                w.u8(*reason);
            }
        }
        if w.len() > CTRL_PLAINTEXT_MAX {
            return Err(Error::Oversized);
        }
        Ok(w.into_vec())
    }

    /// Parses one message. Unknown types are `Ok(None)` (ignored, like SURROUND §7).
    pub fn parse(msg_type: u8, pt: &[u8]) -> Result<Option<Self>> {
        if pt.len() > CTRL_PLAINTEXT_MAX {
            return Err(Error::Oversized);
        }
        let mut r = Reader::new(pt);
        let m = match msg_type {
            MSG_SESSION_INFO => {
                if r.u32()? != FS_MAGIC {
                    return Err(Error::BadMagic);
                }
                let v = r.u8()?;
                if v != FS_PROTO {
                    return Err(Error::BadVersion(v));
                }
                let host_name = r.name()?;
                Self::SessionInfo { host_name }
            }
            MSG_QUEUE_RESET => Self::QueueReset,
            MSG_QUEUE_ADD => Self::QueueAdd(QueueItem::parse_from(&mut r)?),
            MSG_QUEUE_REMOVE => Self::QueueRemove {
                id: r.array::<16>()?,
            },
            MSG_QUEUE_MOVE => Self::QueueMove {
                id: r.array::<16>()?,
                to: r.u16()?,
            },
            MSG_TIMELINE => {
                let epoch = r.u32()?;
                let track = r.array::<16>()?;
                let state = PlayState::from_u8(r.u8()?).ok_or(Error::BadField("state"))?;
                let t = TrackTimeline {
                    epoch,
                    track,
                    state,
                    anchor_host_us: r.u64()?,
                    anchor_pos: r.u64()?,
                    cont_len: r.u64()?,
                };
                crate::fileshare::timeline::validate(&t)?;
                Self::Timeline(t)
            }
            MSG_REQUEST => {
                let action = r.u8()?;
                if !(action::PLAY..=action::STOP).contains(&action) {
                    return Err(Error::BadField("action"));
                }
                Self::Request {
                    action,
                    id: r.array::<16>()?,
                    pos48: r.u64()?,
                }
            }
            MSG_READY => Self::Ready {
                id: r.array::<16>()?,
            },
            MSG_FILE_OFFER => {
                let xfer = r.u32()?;
                let id = r.array::<16>()?;
                let size = r.u64()?;
                if size == 0 || size > FS_MAX_FILE {
                    return Err(Error::BadField("file size"));
                }
                Self::FileOffer {
                    xfer,
                    id,
                    size,
                    sha256: r.array::<32>()?,
                }
            }
            MSG_FILE_ACCEPT => Self::FileAccept { xfer: r.u32()? },
            MSG_FILE_REJECT => Self::FileReject {
                xfer: r.u32()?,
                reason: r.u8()?,
            },
            MSG_FILE_DATA => {
                let xfer = r.u32()?;
                let offset = r.u64()?;
                let n = r.remaining();
                if n == 0 || n > FS_CHUNK {
                    return Err(Error::BadField("chunk size"));
                }
                let data = r.bytes(n)?.to_vec();
                if offset
                    .checked_add(n as u64)
                    .map_or(true, |e| e > FS_MAX_FILE)
                {
                    return Err(Error::BadField("chunk offset"));
                }
                Self::FileData { xfer, offset, data }
            }
            MSG_FILE_DONE => {
                let xfer = r.u32()?;
                let ok = match r.u8()? {
                    0 => false,
                    1 => true,
                    _ => return Err(Error::BadField("ok")),
                };
                Self::FileDone { xfer, ok }
            }
            MSG_PEERS => {
                let n = usize::from(r.u8()?);
                if n > MAX_PEERS {
                    return Err(Error::Oversized);
                }
                let mut list = Vec::with_capacity(n);
                for _ in 0..n {
                    let peer_id = r.u8()?;
                    let synced = r.u8()? != 0;
                    let name = r.name()?; // ≤ NAME_MAX bytes
                    list.push(PeerEntry {
                        peer_id,
                        name,
                        synced,
                    });
                }
                Self::Peers(list)
            }
            MSG_SYNC_REPORT => Self::SyncReport {
                rtt_us: r.u32()?,
                sigma_us: r.u32()?,
                locked: r.u8()? != 0,
            },
            MSG_KEEPALIVE => Self::Keepalive { mono_us: r.u64()? },
            MSG_BYE => Self::Bye { reason: r.u8()? },
            _ => return Ok(None),
        };
        r.finish()?;
        Ok(Some(m))
    }
}

#[cfg(test)]
#[allow(clippy::unwrap_used, clippy::indexing_slicing, clippy::panic)]
mod tests {
    use super::*;

    fn item() -> QueueItem {
        QueueItem {
            id: [7; 16],
            name: "Song ♪".into(),
            artist: "Artist".into(),
            album: "Album".into(),
            size: 12_345_678,
            mime: "audio/flac".into(),
            duration_ms: 201_000,
            format_desc: "FLAC 16-bit".into(),
            sha256: [9; 32],
            owner: 2,
        }
    }

    fn all() -> Vec<FsMsg> {
        vec![
            FsMsg::SessionInfo {
                host_name: "Host phone".into(),
            },
            FsMsg::QueueReset,
            FsMsg::QueueAdd(item()),
            FsMsg::QueueRemove { id: [3; 16] },
            FsMsg::QueueMove { id: [3; 16], to: 5 },
            FsMsg::Timeline(TrackTimeline {
                epoch: 9,
                track: [4; 16],
                state: PlayState::Playing,
                anchor_host_us: 123_456_789,
                anchor_pos: 48_000,
                cont_len: 0,
            }),
            FsMsg::Request {
                action: action::SEEK,
                id: [1; 16],
                pos48: 96_000,
            },
            FsMsg::Ready { id: [5; 16] },
            FsMsg::FileOffer {
                xfer: 1,
                id: [5; 16],
                size: 1000,
                sha256: [6; 32],
            },
            FsMsg::FileAccept { xfer: 1 },
            FsMsg::FileReject {
                xfer: 1,
                reason: reject::HAVE,
            },
            FsMsg::FileData {
                xfer: 1,
                offset: 3584,
                data: vec![0xAB; FS_CHUNK],
            },
            FsMsg::FileDone { xfer: 1, ok: true },
            FsMsg::Peers(vec![
                PeerEntry {
                    peer_id: 1,
                    name: "A".into(),
                    synced: true,
                },
                PeerEntry {
                    peer_id: 2,
                    name: "B".into(),
                    synced: false,
                },
            ]),
            FsMsg::SyncReport {
                rtt_us: 3000,
                sigma_us: 40,
                locked: true,
            },
            FsMsg::Keepalive { mono_us: 77 },
            FsMsg::Bye { reason: 0 },
        ]
    }

    #[test]
    fn every_message_round_trips_and_fits_a_frame() {
        for m in all() {
            let pt = m.encode().unwrap();
            assert!(pt.len() <= CTRL_PLAINTEXT_MAX, "{m:?}");
            let back = FsMsg::parse(m.msg_type(), &pt).unwrap().unwrap();
            assert_eq!(back, m);
        }
        // The largest queue item still fits.
        let big = QueueItem {
            name: "x".repeat(TITLE_MAX),
            artist: "y".repeat(TITLE_MAX),
            album: "z".repeat(TITLE_MAX),
            mime: "m".repeat(MIME_MAX),
            format_desc: "f".repeat(FORMAT_MAX),
            ..item()
        };
        assert!(FsMsg::QueueAdd(big).encode().is_ok());
    }

    #[test]
    fn truncated_extended_and_garbage_input_never_panics() {
        for m in all() {
            let pt = m.encode().unwrap();
            let t = m.msg_type();
            for cut in 0..pt.len() {
                let r = FsMsg::parse(t, &pt[..cut]);
                // FILE_DATA with a shorter chunk is still a valid (smaller) chunk.
                if t != MSG_FILE_DATA {
                    assert!(r.is_err(), "type {t:#x} cut {cut}");
                }
            }
            let mut longer = pt.clone();
            longer.push(0);
            if t != MSG_FILE_DATA {
                assert!(FsMsg::parse(t, &longer).is_err(), "type {t:#x} extended");
            }
        }
        let mut x: u32 = 12345;
        for t in 0..=255u8 {
            for len in [0usize, 1, 7, 16, 40, 200, 4000] {
                let buf: Vec<u8> = (0..len)
                    .map(|_| {
                        x = x.wrapping_mul(1_103_515_245).wrapping_add(12345);
                        (x >> 16) as u8
                    })
                    .collect();
                let _ = FsMsg::parse(t, &buf);
            }
        }
        assert!(FsMsg::parse(MSG_QUEUE_ADD, &[0u8; CTRL_PLAINTEXT_MAX + 1]).is_err());
        assert_eq!(FsMsg::parse(0x99, &[]).unwrap(), None);
    }

    #[test]
    fn caps_are_enforced() {
        let mut it = item();
        it.size = FS_MAX_FILE + 1;
        assert!(FsMsg::QueueAdd(it.clone()).encode().is_err());
        it.size = 0;
        assert!(FsMsg::QueueAdd(it.clone()).encode().is_err());
        it.size = 1;
        it.name = "n".repeat(TITLE_MAX + 1);
        assert!(FsMsg::QueueAdd(it).encode().is_err());
        assert!(FsMsg::FileData {
            xfer: 1,
            offset: 0,
            data: vec![0; FS_CHUNK + 1]
        }
        .encode()
        .is_err());
        // A chunk past 1 GiB is rejected on parse.
        let mut w = Writer::new();
        w.u32(1).u64(FS_MAX_FILE).bytes(&[1]);
        assert!(FsMsg::parse(MSG_FILE_DATA, &w.into_vec()).is_err());
        // Wrong magic in SESSION_INFO.
        let mut w = Writer::new();
        w.u32(0x5353_3531).u8(1).u8(0);
        assert!(matches!(
            FsMsg::parse(MSG_SESSION_INFO, &w.into_vec()),
            Err(Error::BadMagic)
        ));
        // Bad request action and bad timeline state.
        assert!(FsMsg::parse(MSG_REQUEST, &[0u8; 25]).is_err());
        let mut w = Writer::new();
        w.u32(1).bytes(&[1; 16]).u8(9).u64(0).u64(0).u64(0);
        assert!(FsMsg::parse(MSG_TIMELINE, &w.into_vec()).is_err());
        assert_eq!(truncate_str("héllo", 2), "h");
    }
}
