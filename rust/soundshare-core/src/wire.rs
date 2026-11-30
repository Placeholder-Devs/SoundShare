//! Bounds-checked big-endian reader/writer used by every wire parser (SPEC §0.2: all
//! multi-byte integers on the wire are big-endian). The reader never panics.

#![deny(
    clippy::indexing_slicing,
    clippy::unwrap_used,
    clippy::expect_used,
    clippy::panic
)]

use crate::error::{Error, Result};
use crate::limits::NAME_MAX;

/// Cursor over untrusted bytes. Every accessor returns `Error::Truncated` past the end.
#[derive(Debug, Clone)]
pub struct Reader<'a> {
    buf: &'a [u8],
    pos: usize,
}

impl<'a> Reader<'a> {
    pub fn new(buf: &'a [u8]) -> Self {
        Self { buf, pos: 0 }
    }

    /// Bytes not yet consumed.
    pub fn remaining(&self) -> usize {
        self.buf.len().saturating_sub(self.pos)
    }

    /// Current offset.
    pub fn position(&self) -> usize {
        self.pos
    }

    /// Take `n` bytes.
    pub fn bytes(&mut self, n: usize) -> Result<&'a [u8]> {
        let end = self.pos.checked_add(n).ok_or(Error::Truncated)?;
        let out = self.buf.get(self.pos..end).ok_or(Error::Truncated)?;
        self.pos = end;
        Ok(out)
    }

    /// Take a fixed-size array.
    pub fn array<const N: usize>(&mut self) -> Result<[u8; N]> {
        let s = self.bytes(N)?;
        let mut out = [0u8; N];
        out.copy_from_slice(s);
        Ok(out)
    }

    pub fn u8(&mut self) -> Result<u8> {
        Ok(u8::from_be_bytes(self.array::<1>()?))
    }
    pub fn u16(&mut self) -> Result<u16> {
        Ok(u16::from_be_bytes(self.array::<2>()?))
    }
    pub fn u32(&mut self) -> Result<u32> {
        Ok(u32::from_be_bytes(self.array::<4>()?))
    }
    pub fn u64(&mut self) -> Result<u64> {
        Ok(u64::from_be_bytes(self.array::<8>()?))
    }
    pub fn i32(&mut self) -> Result<i32> {
        Ok(i32::from_be_bytes(self.array::<4>()?))
    }
    pub fn i64(&mut self) -> Result<i64> {
        Ok(i64::from_be_bytes(self.array::<8>()?))
    }

    /// `name_len u8` followed by a UTF-8 name of at most 32 bytes (SPEC §14 "Names").
    pub fn name(&mut self) -> Result<String> {
        let len = self.u8()? as usize;
        if len > NAME_MAX {
            return Err(Error::BadName);
        }
        let raw = self.bytes(len)?;
        let s = core::str::from_utf8(raw).map_err(|_| Error::BadName)?;
        Ok(s.to_owned())
    }

    /// Fails unless every byte was consumed (exact sizes everywhere in the spec).
    pub fn finish(&self) -> Result<()> {
        if self.remaining() == 0 {
            Ok(())
        } else {
            Err(Error::BadLength)
        }
    }
}

/// Growable big-endian writer.
#[derive(Debug, Default, Clone)]
pub struct Writer {
    buf: Vec<u8>,
}

impl Writer {
    pub fn new() -> Self {
        Self { buf: Vec::new() }
    }
    pub fn with_capacity(n: usize) -> Self {
        Self {
            buf: Vec::with_capacity(n),
        }
    }
    pub fn u8(&mut self, v: u8) -> &mut Self {
        self.buf.push(v);
        self
    }
    pub fn u16(&mut self, v: u16) -> &mut Self {
        self.buf.extend_from_slice(&v.to_be_bytes());
        self
    }
    pub fn u32(&mut self, v: u32) -> &mut Self {
        self.buf.extend_from_slice(&v.to_be_bytes());
        self
    }
    pub fn u64(&mut self, v: u64) -> &mut Self {
        self.buf.extend_from_slice(&v.to_be_bytes());
        self
    }
    pub fn i32(&mut self, v: i32) -> &mut Self {
        self.buf.extend_from_slice(&v.to_be_bytes());
        self
    }
    pub fn i64(&mut self, v: i64) -> &mut Self {
        self.buf.extend_from_slice(&v.to_be_bytes());
        self
    }
    pub fn bytes(&mut self, v: &[u8]) -> &mut Self {
        self.buf.extend_from_slice(v);
        self
    }
    /// Writes `name_len u8 || name`. Fails for names over 32 bytes.
    pub fn name(&mut self, name: &str) -> Result<&mut Self> {
        let b = name.as_bytes();
        if b.len() > NAME_MAX {
            return Err(Error::BadName);
        }
        self.buf.push(b.len() as u8);
        self.buf.extend_from_slice(b);
        Ok(self)
    }
    pub fn len(&self) -> usize {
        self.buf.len()
    }
    pub fn is_empty(&self) -> bool {
        self.buf.is_empty()
    }
    pub fn into_vec(self) -> Vec<u8> {
        self.buf
    }
}

/// Validates a local name before it is sent: at most 32 bytes of UTF-8 (truncated on a char
/// boundary if longer).
pub fn truncate_name(name: &str) -> String {
    let mut end = name.len().min(NAME_MAX);
    while end > 0 && !name.is_char_boundary(end) {
        end -= 1;
    }
    name.get(..end).unwrap_or("").to_owned()
}

/// Replaces control characters for display (SPEC §5.3: "host replaces control characters
/// before display").
pub fn display_safe_name(name: &str) -> String {
    name.chars()
        .map(|c| if c.is_control() { '\u{FFFD}' } else { c })
        .collect()
}

#[cfg(test)]
#[allow(clippy::unwrap_used, clippy::indexing_slicing)]
mod tests {
    use super::*;

    #[test]
    fn reader_is_bounds_checked() {
        let data = [1u8, 2, 3];
        let mut r = Reader::new(&data);
        assert_eq!(r.u16().unwrap(), 0x0102);
        assert_eq!(r.u16(), Err(Error::Truncated));
        assert_eq!(r.u8().unwrap(), 3);
        assert_eq!(r.u8(), Err(Error::Truncated));
        assert_eq!(r.u64(), Err(Error::Truncated));
        assert!(r.finish().is_ok());
        let mut r = Reader::new(&[]);
        assert_eq!(r.bytes(usize::MAX), Err(Error::Truncated));
    }

    #[test]
    fn names() {
        let mut w = Writer::new();
        w.name("Pixel").unwrap();
        let v = w.into_vec();
        assert_eq!(v, b"\x05Pixel");
        assert_eq!(Reader::new(&v).name().unwrap(), "Pixel");
        // Over-long length byte.
        let mut long = vec![33u8];
        long.extend_from_slice(&[b'a'; 33]);
        assert_eq!(Reader::new(&long).name(), Err(Error::BadName));
        // Invalid UTF-8.
        assert_eq!(Reader::new(&[2, 0xff, 0xfe]).name(), Err(Error::BadName));
        // Truncated name.
        assert_eq!(Reader::new(&[5, b'a']).name(), Err(Error::Truncated));
        assert!(Writer::new().name(&"x".repeat(33)).is_err());
        assert_eq!(truncate_name(&"é".repeat(20)).len(), 32);
        assert_eq!(display_safe_name("a\u{7}b"), "a\u{FFFD}b");
    }
}
