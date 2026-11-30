//! Big-endian PCM sample packing (SPEC §8.2, TV7): `PCM_S16BE` and packed `PCM_S24BE`.

#![deny(
    clippy::indexing_slicing,
    clippy::unwrap_used,
    clippy::expect_used,
    clippy::panic
)]

use crate::error::{Error, Result};

/// Inclusive range of a signed `bits`-bit sample.
pub const fn sample_range(bits: u32) -> (i32, i32) {
    let max = (1i32 << (bits - 1)) - 1;
    (-max - 1, max)
}

/// Packs samples as signed 16-bit big-endian. Fails if a sample is out of range.
pub fn pack_s16be(samples: &[i32], out: &mut Vec<u8>) -> Result<()> {
    out.reserve(samples.len() * 2);
    for &s in samples {
        let v = i16::try_from(s).map_err(|_| Error::InvalidArg("sample out of 16-bit range"))?;
        out.extend_from_slice(&v.to_be_bytes());
    }
    Ok(())
}

/// Packs samples as signed 24-bit packed big-endian. Fails if a sample is out of range.
pub fn pack_s24be(samples: &[i32], out: &mut Vec<u8>) -> Result<()> {
    let (lo, hi) = sample_range(24);
    out.reserve(samples.len() * 3);
    for &s in samples {
        if s < lo || s > hi {
            return Err(Error::InvalidArg("sample out of 24-bit range"));
        }
        let b = s.to_be_bytes();
        out.extend_from_slice(b.get(1..4).unwrap_or(&[0, 0, 0]));
    }
    Ok(())
}

/// Unpacks signed 16-bit big-endian. `bytes.len()` must be even.
pub fn unpack_s16be(bytes: &[u8], out: &mut Vec<i32>) -> Result<()> {
    if bytes.len() % 2 != 0 {
        return Err(Error::BadLength);
    }
    out.extend(bytes.chunks_exact(2).map(|c| {
        let mut a = [0u8; 2];
        a.copy_from_slice(c);
        i32::from(i16::from_be_bytes(a))
    }));
    Ok(())
}

/// Unpacks signed 24-bit packed big-endian with sign extension. `bytes.len() % 3 == 0`.
pub fn unpack_s24be(bytes: &[u8], out: &mut Vec<i32>) -> Result<()> {
    if bytes.len() % 3 != 0 {
        return Err(Error::BadLength);
    }
    out.extend(bytes.chunks_exact(3).map(|c| {
        let mut a = [0u8; 4];
        if let Some(dst) = a.get_mut(0..3) {
            dst.copy_from_slice(c);
        }
        i32::from_be_bytes(a) >> 8
    }));
    Ok(())
}

/// Packs for a bit depth (16 or 24).
pub fn pack(bits: u32, samples: &[i32], out: &mut Vec<u8>) -> Result<()> {
    match bits {
        16 => pack_s16be(samples, out),
        24 => pack_s24be(samples, out),
        _ => Err(Error::Unsupported("bit depth")),
    }
}

/// Unpacks for a bit depth (16 or 24).
pub fn unpack(bits: u32, bytes: &[u8], out: &mut Vec<i32>) -> Result<()> {
    match bits {
        16 => unpack_s16be(bytes, out),
        24 => unpack_s24be(bytes, out),
        _ => Err(Error::Unsupported("bit depth")),
    }
}

#[cfg(test)]
#[allow(clippy::unwrap_used)]
mod tests {
    use super::*;

    #[test]
    fn tv7_sample_packing() {
        let s24 = [-1, 0, 1, 8_388_607, -8_388_608, 0x123456];
        let mut out = Vec::new();
        pack_s24be(&s24, &mut out).unwrap();
        assert_eq!(hex::encode(&out), "ffffff0000000000017fffff800000123456");
        let mut back = Vec::new();
        unpack_s24be(&out, &mut back).unwrap();
        assert_eq!(back, s24);

        let s16 = [-1, 0, 1, 32767, -32768, 0x1234];
        let mut out = Vec::new();
        pack_s16be(&s16, &mut out).unwrap();
        assert_eq!(hex::encode(&out), "ffff000000017fff80001234");
        let mut back = Vec::new();
        unpack_s16be(&out, &mut back).unwrap();
        assert_eq!(back, s16);
    }

    #[test]
    fn range_and_length_checks() {
        let mut v = Vec::new();
        assert!(pack_s16be(&[32768], &mut v).is_err());
        assert!(pack_s16be(&[-32769], &mut v).is_err());
        assert!(pack_s24be(&[8_388_608], &mut v).is_err());
        assert!(pack_s24be(&[-8_388_609], &mut v).is_err());
        let mut o = Vec::new();
        assert!(unpack_s16be(&[0, 1, 2], &mut o).is_err());
        assert!(unpack_s24be(&[0, 1], &mut o).is_err());
        assert!(unpack(20, &[], &mut o).is_err());
        assert!(unpack_s24be(&[], &mut o).is_ok());
        assert_eq!(sample_range(16), (-32768, 32767));
    }
}
