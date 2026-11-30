//! UDP 5013 discovery strings (SPEC §4). Pre-authentication, no secrets; replies are
//! untrusted hints.

#![deny(
    clippy::indexing_slicing,
    clippy::unwrap_used,
    clippy::expect_used,
    clippy::panic
)]

use std::net::Ipv4Addr;

use crate::error::{Error, Result};
use crate::limits::NAME_MAX;

/// Bare request (20 bytes).
pub const REQUEST_PREFIX: &[u8] = b"SS_SURROUND_DISCOVER";
/// Full request sent by v1 peers (22 bytes).
pub const REQUEST_V1: &[u8] = b"SS_SURROUND_DISCOVER:1";
/// Reply prefix.
pub const REPLY_PREFIX: &str = "SS_SURROUND_HOST:";
/// Maximum reply length.
pub const REPLY_MAX: usize = 96;

/// Parses a request. Returns the highest proto_ver the peer speaks, `None` to ignore silently.
pub fn parse_request(buf: &[u8]) -> Option<u8> {
    match buf.len() {
        20 if buf == REQUEST_PREFIX => Some(1),
        22 if buf.starts_with(REQUEST_PREFIX) && buf.get(20) == Some(&b':') => {
            let d = *buf.get(21)?;
            (b'1'..=b'9').contains(&d).then(|| d - b'0')
        }
        _ => None,
    }
}

/// Filters a host name to `[A-Za-z0-9 ._-]` and at most 32 characters.
pub fn filter_name(name: &str) -> String {
    name.chars()
        .filter(|c| c.is_ascii_alphanumeric() || matches!(c, ' ' | '.' | '_' | '-'))
        .take(NAME_MAX)
        .collect()
}

/// A discovery reply.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct Reply {
    pub proto_ver: u8,
    /// Informational only: the peer connects to the reply's UDP source address.
    pub advertised_ip: Ipv4Addr,
    pub session_id: u32,
    /// Accepting new peers (fewer than 6 authenticated).
    pub pairing: bool,
    pub name: String,
}

impl Reply {
    /// `SS_SURROUND_HOST:<proto_ver>:<ipv4>:<session_id 8 lowercase hex>:<pairing 0|1>:<name>`.
    pub fn encode(&self) -> String {
        format!(
            "{REPLY_PREFIX}{}:{}:{:08x}:{}:{}",
            self.proto_ver,
            self.advertised_ip,
            self.session_id,
            u8::from(self.pairing),
            filter_name(&self.name)
        )
    }

    /// Parses an untrusted reply (peer side).
    pub fn parse(buf: &[u8]) -> Result<Self> {
        if buf.len() > REPLY_MAX {
            return Err(Error::Oversized);
        }
        let s = core::str::from_utf8(buf).map_err(|_| Error::BadField("utf8"))?;
        let rest = s.strip_prefix(REPLY_PREFIX).ok_or(Error::BadMagic)?;
        let mut it = rest.splitn(5, ':');
        let ver = it.next().ok_or(Error::Truncated)?;
        let ip = it.next().ok_or(Error::Truncated)?;
        let sid = it.next().ok_or(Error::Truncated)?;
        let pairing = it.next().ok_or(Error::Truncated)?;
        let name = it.next().ok_or(Error::Truncated)?;
        if ver.is_empty() || ver.len() > 3 || !ver.bytes().all(|b| b.is_ascii_digit()) {
            return Err(Error::BadField("proto_ver"));
        }
        let proto_ver: u8 = ver.parse().map_err(|_| Error::BadField("proto_ver"))?;
        let advertised_ip: Ipv4Addr = ip.parse().map_err(|_| Error::BadField("ipv4"))?;
        if sid.len() != 8
            || !sid
                .bytes()
                .all(|b| b.is_ascii_digit() || (b'a'..=b'f').contains(&b))
        {
            return Err(Error::BadField("session_id"));
        }
        let session_id = u32::from_str_radix(sid, 16).map_err(|_| Error::BadField("session_id"))?;
        if session_id == 0 {
            return Err(Error::BadField("session_id"));
        }
        let pairing = match pairing {
            "0" => false,
            "1" => true,
            _ => return Err(Error::BadField("pairing")),
        };
        if name.chars().count() > NAME_MAX || filter_name(name) != name {
            return Err(Error::BadName);
        }
        Ok(Self {
            proto_ver,
            advertised_ip,
            session_id,
            pairing,
            name: name.to_owned(),
        })
    }
}

#[cfg(test)]
#[allow(clippy::unwrap_used, clippy::panic)]
mod tests {
    use super::*;

    /// TV10.
    #[test]
    fn tv10_discovery_strings() {
        assert_eq!(
            hex::encode(REQUEST_V1),
            "53535f535552524f554e445f444953434f5645523a31"
        );
        assert_eq!(parse_request(REQUEST_V1), Some(1));
        assert_eq!(parse_request(REQUEST_PREFIX), Some(1));
        let r = Reply {
            proto_ver: 1,
            advertised_ip: Ipv4Addr::new(192, 168, 1, 20),
            session_id: 0x1a2b3c4d,
            pairing: true,
            name: "Desk".into(),
        };
        assert_eq!(
            r.encode(),
            "SS_SURROUND_HOST:1:192.168.1.20:1a2b3c4d:1:Desk"
        );
        assert_eq!(Reply::parse(r.encode().as_bytes()).unwrap(), r);
    }

    /// W7 / D14 (§4): a v1 host answers every version digit 1-9 with ITS OWN proto_ver, and
    /// silently ignores digit 0, non-digits, multi-digit, a wrong separator and any length
    /// other than 20 or 22.
    #[test]
    fn w7_version_digit_rule() {
        // The host's reply never depends on the peer's digit.
        let host = |_peer_ver: u8| {
            Reply {
                proto_ver: crate::limits::PROTO_VER,
                advertised_ip: Ipv4Addr::new(192, 168, 1, 20),
                session_id: 0x1a2b3c4d,
                pairing: true,
                name: "Desk".into(),
            }
            .encode()
        };
        for d in b'1'..=b'9' {
            let mut req = REQUEST_PREFIX.to_vec();
            req.extend_from_slice(&[b':', d]);
            assert_eq!(req.len(), 22);
            let peer_ver =
                parse_request(&req).unwrap_or_else(|| panic!("digit {} ignored", d as char));
            assert_eq!(peer_ver, d - b'0');
            // The reply carries the host's own version (1), never the peer's.
            let reply = host(peer_ver);
            assert!(reply.starts_with("SS_SURROUND_HOST:1:"), "{reply}");
            assert_eq!(Reply::parse(reply.as_bytes()).unwrap().proto_ver, 1);
        }
        assert_eq!(
            parse_request(REQUEST_PREFIX),
            Some(1),
            "bare 20-byte form = :1"
        );
        let mut ignored: Vec<Vec<u8>> = Vec::new();
        let with = |tail: &[u8]| [REQUEST_PREFIX, tail].concat();
        ignored.push(with(b":0"));
        for c in [b'a', b'x', b' ', b'/', b':', 0u8, 0xff, b'+', b'-'] {
            ignored.push(with(&[b':', c]));
        }
        ignored.push(with(b":10"));
        ignored.push(with(b":11"));
        ignored.push(with(b":99"));
        for sep in b";= ._1" {
            ignored.push(with(&[*sep, b'1']));
        }
        for len in [0usize, 1, 19, 21, 23, 24, 64, 100] {
            let mut v = with(b":1").repeat(5);
            v.truncate(len);
            ignored.push(v);
        }
        ignored.push(b"ss_surround_discover:1".to_vec());
        ignored.push(b"SS_SURROUND_DISCOVEX:1".to_vec());
        ignored.push(b"SS_DISCOVER_STREAM".to_vec());
        for req in &ignored {
            assert_eq!(
                parse_request(req),
                None,
                "{:?}",
                String::from_utf8_lossy(req)
            );
        }
    }

    #[test]
    fn requests_other_content_ignored() {
        for bad in [
            &b""[..],
            b"SS_SURROUND_DISCOVE",
            b"SS_SURROUND_DISCOVER:",
            b"SS_SURROUND_DISCOVER:0",
            b"SS_SURROUND_DISCOVER:x",
            b"SS_SURROUND_DISCOVER;1",
            b"SS_SURROUND_DISCOVER:12",
            b"SS_DISCOVER_STREAM",
            b"ss_surround_discover",
        ] {
            assert_eq!(parse_request(bad), None, "{:?}", core::str::from_utf8(bad));
        }
        assert_eq!(parse_request(b"SS_SURROUND_DISCOVER:2"), Some(2));
    }

    #[test]
    fn reply_filtering_and_hostile_input() {
        let long = Reply {
            proto_ver: 1,
            advertised_ip: Ipv4Addr::new(255, 255, 255, 255),
            session_id: u32::MAX,
            pairing: false,
            name: "Living Room \u{1F50A} <script>;:/x".repeat(4),
        };
        let s = long.encode();
        assert!(s.len() <= REPLY_MAX, "{}", s.len());
        let parsed = Reply::parse(s.as_bytes()).unwrap();
        assert_eq!(parsed.name.len(), 32);
        for bad in [
            "SS_SURROUND_HOST:1:192.168.1.20:1A2B3C4D:1:Desk",
            "SS_SURROUND_HOST:1:192.168.1.20:1a2b3c4:1:Desk",
            "SS_SURROUND_HOST:1:192.168.1.20:00000000:1:Desk",
            "SS_SURROUND_HOST:1:192.168.1.256:1a2b3c4d:1:Desk",
            "SS_SURROUND_HOST:1:192.168.1.20:1a2b3c4d:2:Desk",
            "SS_SURROUND_HOST:1:192.168.1.20:1a2b3c4d:1:De:sk",
            "SS_SURROUND_HOST:1:192.168.1.20:1a2b3c4d:1",
            "SS_SURROUND_HOST:x:192.168.1.20:1a2b3c4d:1:Desk",
            "SS_SURROUND_HOST::192.168.1.20:1a2b3c4d:1:Desk",
            "SS_HOST_STREAM:192.168.1.20",
            "",
        ] {
            assert!(Reply::parse(bad.as_bytes()).is_err(), "{bad}");
        }
        assert!(Reply::parse(&[0xff; 40]).is_err());
        assert!(Reply::parse(&[b'a'; 97]).is_err());
    }
}
