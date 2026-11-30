//! 4:1 XOR parity FEC (SPEC §9): every 4 data packets the host emits one AUDIO_PARITY whose
//! payload is the XOR of the zero-padded FEC regions; a receiver rebuilds any single missing
//! packet of a group bit-for-bit. There is never a retransmission.

#![deny(
    clippy::indexing_slicing,
    clippy::unwrap_used,
    clippy::expect_used,
    clippy::panic
)]

use std::collections::BTreeMap;

use crate::audio::{AudioData, AudioParity};
use crate::error::{Error, Result};
use crate::limits::{FEC_GROUP, FEC_REGION_HEADER, FEC_XOR_MAX};

/// XOR of regions, each zero-padded to the longest one.
pub fn xor_regions<'a, I: IntoIterator<Item = &'a [u8]>>(regions: I) -> Vec<u8> {
    let mut out: Vec<u8> = Vec::new();
    for r in regions {
        if r.len() > out.len() {
            out.resize(r.len(), 0);
        }
        for (o, b) in out.iter_mut().zip(r) {
            *o ^= b;
        }
    }
    out
}

/// Host-side group builder for one epoch: assigns `(fec_group, fec_index)` and emits parity.
#[derive(Debug, Clone)]
pub struct FecEncoder {
    epoch: u32,
    next_k: u64,
    acc: Vec<u8>,
    in_group: u8,
}

impl FecEncoder {
    pub fn new(epoch: u32) -> Self {
        Self {
            epoch,
            next_k: 0,
            acc: Vec::new(),
            in_group: 0,
        }
    }

    /// `(fec_group, fec_index)` for the next data packet.
    pub fn next_slot(&self) -> Result<(u32, u8)> {
        let group = u32::try_from(self.next_k / FEC_GROUP as u64)
            .map_err(|_| Error::Internal("fec group overflow"))?;
        Ok((group, (self.next_k % FEC_GROUP as u64) as u8))
    }

    /// Data packet index `k` of the next packet.
    pub fn next_k(&self) -> u64 {
        self.next_k
    }

    /// Registers a data packet that was just sent (its slot must be [`Self::next_slot`]).
    /// Returns the parity to send immediately after it when the group is complete.
    pub fn on_data(&mut self, pkt: &AudioData) -> Result<Option<AudioParity>> {
        let (g, i) = self.next_slot()?;
        if pkt.epoch != self.epoch || pkt.fec_group != g || pkt.fec_index != i {
            return Err(Error::InvalidState("fec slot mismatch"));
        }
        let region = pkt.region();
        if region.len() > self.acc.len() {
            self.acc.resize(region.len(), 0);
        }
        for (o, b) in self.acc.iter_mut().zip(&region) {
            *o ^= b;
        }
        self.in_group += 1;
        self.next_k += 1;
        if usize::from(self.in_group) == FEC_GROUP {
            return Ok(Some(self.take_parity(g)));
        }
        Ok(None)
    }

    /// When stopping mid-group: the parity for the partial group (`group_size` = packets sent).
    pub fn flush(&mut self) -> Option<AudioParity> {
        if self.in_group == 0 {
            return None;
        }
        let g = u32::try_from((self.next_k - 1) / FEC_GROUP as u64).ok()?;
        let p = self.take_parity(g);
        // The next epoch starts a fresh encoder; groups never span epochs.
        self.next_k = (u64::from(g) + 1) * FEC_GROUP as u64;
        Some(p)
    }

    fn take_parity(&mut self, g: u32) -> AudioParity {
        let p = AudioParity {
            epoch: self.epoch,
            fec_group: g,
            group_size: self.in_group,
            parity: core::mem::take(&mut self.acc),
        };
        self.in_group = 0;
        p
    }
}

/// Recovers the single missing region of a group. `present` holds `(index, region)` pairs of the
/// received data packets; exactly `group_size - 1` must be present.
pub fn recover_region(parity: &AudioParity, present: &[(u8, &[u8])]) -> Result<(u8, Vec<u8>)> {
    let gs = usize::from(parity.group_size);
    if present.len() + 1 != gs {
        return Err(Error::InvalidState(
            "recovery needs exactly one missing packet",
        ));
    }
    let mut seen = [false; FEC_GROUP];
    for (i, r) in present {
        let slot = seen
            .get_mut(usize::from(*i))
            .ok_or(Error::BadField("fec_index"))?;
        if usize::from(*i) >= gs || *slot {
            return Err(Error::BadField("fec_index"));
        }
        if r.len() > parity.parity.len() {
            return Err(Error::BadField("xor_len"));
        }
        *slot = true;
    }
    let missing = (0..gs)
        .find(|&i| !seen.get(i).copied().unwrap_or(true))
        .ok_or(Error::Internal("no missing index"))?;
    let mut region = parity.parity.clone();
    for (_, r) in present {
        for (o, b) in region.iter_mut().zip(r.iter()) {
            *o ^= b;
        }
    }
    Ok((missing as u8, region))
}

/// Rebuilds a full packet from parity + the present packets of the same group (SPEC §9.1).
/// The caller still runs [`AudioData::validate`] on the result.
pub fn recover_packet(parity: &AudioParity, present: &[&AudioData]) -> Result<AudioData> {
    if present
        .iter()
        .any(|p| p.epoch != parity.epoch || p.fec_group != parity.fec_group)
    {
        return Err(Error::BadField("fec group"));
    }
    let regions: Vec<(u8, Vec<u8>)> = present.iter().map(|p| (p.fec_index, p.region())).collect();
    let refs: Vec<(u8, &[u8])> = regions.iter().map(|(i, r)| (*i, r.as_slice())).collect();
    let (j, region) = recover_region(parity, &refs)?;
    if region.len() < FEC_REGION_HEADER || region.len() > FEC_XOR_MAX {
        return Err(Error::BadField("xor_len"));
    }
    let pkt = AudioData::from_region(parity.epoch, parity.fec_group, j, &region)?;
    // `payload_len ≤ xor_len − 23` is implied by from_region's bounds check.
    Ok(pkt)
}

#[derive(Debug, Default, Clone)]
struct Group {
    data: [Option<AudioData>; FEC_GROUP],
    parity: Option<AudioParity>,
    recovered: bool,
}

/// Receiver-side group tracker: stores packets per group (bounded) and recovers single losses
/// as soon as the parity and `group_size − 1` data packets are present.
#[derive(Debug, Clone)]
pub struct FecDecoder {
    epoch: u32,
    groups: BTreeMap<u32, Group>,
    max_groups: usize,
}

impl FecDecoder {
    /// Groups retained (older ones are evicted; their deadlines have passed).
    pub const DEFAULT_MAX_GROUPS: usize = 64;

    pub fn new(epoch: u32) -> Self {
        Self {
            epoch,
            groups: BTreeMap::new(),
            max_groups: Self::DEFAULT_MAX_GROUPS,
        }
    }

    fn group(&mut self, g: u32) -> &mut Group {
        while self.groups.len() >= self.max_groups && !self.groups.contains_key(&g) {
            if self.groups.pop_first().is_none() {
                break;
            }
        }
        self.groups.entry(g).or_default()
    }

    /// Stores a validated data packet; returns a recovered packet if this completes recovery.
    pub fn on_data(&mut self, pkt: &AudioData) -> Option<AudioData> {
        if pkt.epoch != self.epoch {
            return None;
        }
        let g = self.group(pkt.fec_group);
        let slot = g.data.get_mut(usize::from(pkt.fec_index))?;
        if slot.is_some() {
            return None;
        }
        *slot = Some(pkt.clone());
        self.try_recover(pkt.fec_group)
    }

    /// Stores a parity packet; returns a recovered packet if possible.
    pub fn on_parity(&mut self, par: &AudioParity) -> Option<AudioData> {
        if par.epoch != self.epoch {
            return None;
        }
        let g = self.group(par.fec_group);
        if g.parity.is_some() {
            return None;
        }
        g.parity = Some(par.clone());
        self.try_recover(par.fec_group)
    }

    fn try_recover(&mut self, group: u32) -> Option<AudioData> {
        let g = self.groups.get_mut(&group)?;
        let par = g.parity.as_ref()?;
        if g.recovered {
            return None;
        }
        let gs = usize::from(par.group_size);
        let present: Vec<&AudioData> = g.data.iter().take(gs).flatten().collect();
        if present.len() + 1 != gs || g.data.iter().skip(gs).any(Option::is_some) {
            return None;
        }
        let pkt = recover_packet(par, &present).ok()?;
        g.recovered = true;
        if let Some(slot) = g.data.get_mut(usize::from(pkt.fec_index)) {
            *slot = Some(pkt.clone());
        }
        Some(pkt)
    }

    /// Looks up a stored data packet by `(group, index)` (for continuity checks).
    pub fn get(&self, group: u32, index: u8) -> Option<&AudioData> {
        self.groups
            .get(&group)?
            .data
            .get(usize::from(index))?
            .as_ref()
    }

    /// Drops groups strictly older than `group` (their playout deadline has passed).
    pub fn forget_before(&mut self, group: u32) {
        self.groups = self.groups.split_off(&group);
    }
}

#[cfg(test)]
#[allow(clippy::unwrap_used, clippy::indexing_slicing)]
mod tests {
    use super::*;
    use crate::audio::{flags, pts_for, Codec};

    fn pkt(k: u64, payload_len: usize) -> AudioData {
        AudioData {
            epoch: 1,
            fec_group: (k / 4) as u32,
            fec_index: (k % 4) as u8,
            codec: Codec::Flac,
            flags: if k == 0 { flags::EPOCH_START } else { 0 },
            reserved: 0,
            sample_count: 512,
            stream_pos: 512 * k,
            pts_us: pts_for(1000, 512 * k).unwrap(),
            payload: (0..payload_len)
                .map(|i| (i as u64 * 31 + k * 7) as u8)
                .collect(),
        }
    }

    #[test]
    fn variable_length_regions_recover_every_index() {
        let lens = [700usize, 1400, 3, 977];
        let pkts: Vec<AudioData> = (0..4).map(|k| pkt(k, lens[k as usize])).collect();
        let mut enc = FecEncoder::new(1);
        let mut parity = None;
        for p in &pkts {
            assert_eq!(enc.next_slot().unwrap(), (p.fec_group, p.fec_index));
            parity = enc.on_data(p).unwrap();
        }
        let parity = parity.unwrap();
        assert_eq!(parity.parity.len(), 23 + 1400);
        assert_eq!(parity.group_size, 4);
        for drop in 0..4 {
            let present: Vec<&AudioData> = pkts.iter().filter(|p| p.fec_index != drop).collect();
            let rec = recover_packet(&parity, &present).unwrap();
            assert_eq!(rec, pkts[drop as usize], "drop {drop}");
            assert_eq!(rec.region(), pkts[drop as usize].region());
        }
        // Two losses cannot be recovered.
        let present: Vec<&AudioData> = pkts.iter().skip(2).collect();
        assert!(recover_packet(&parity, &present).is_err());
        // Duplicate index / foreign group rejected.
        let dup = [&pkts[1], &pkts[1], &pkts[2]];
        assert!(recover_packet(&parity, &dup).is_err());
        let other = pkt(5, 10);
        assert!(recover_packet(&parity, &[&pkts[0], &pkts[1], &other]).is_err());
    }

    #[test]
    fn partial_group_flush() {
        let mut enc = FecEncoder::new(1);
        let p0 = pkt(0, 50);
        let p1 = pkt(1, 60);
        assert!(enc.on_data(&p0).unwrap().is_none());
        assert!(enc.on_data(&p1).unwrap().is_none());
        let par = enc.flush().unwrap();
        assert_eq!(par.group_size, 2);
        assert_eq!(par.fec_group, 0);
        assert_eq!(recover_packet(&par, &[&p1]).unwrap(), p0);
        assert!(enc.flush().is_none());
        // Wrong slot is refused.
        let mut enc = FecEncoder::new(1);
        assert!(enc.on_data(&p1).is_err());
    }

    #[test]
    fn decoder_recovers_in_any_arrival_order() {
        let pkts: Vec<AudioData> = (0..4).map(|k| pkt(k, 100 + k as usize)).collect();
        let mut enc = FecEncoder::new(1);
        let mut par = None;
        for p in &pkts {
            par = enc.on_data(p).unwrap();
        }
        let par = par.unwrap();
        // Parity first.
        let mut d = FecDecoder::new(1);
        assert!(d.on_parity(&par).is_none());
        assert!(d.on_data(&pkts[0]).is_none());
        assert!(d.on_data(&pkts[3]).is_none());
        assert_eq!(d.on_data(&pkts[1]).unwrap(), pkts[2]);
        assert!(
            d.on_data(&pkts[2]).is_none(),
            "late original is a duplicate"
        );
        // Parity last.
        let mut d = FecDecoder::new(1);
        for p in &pkts[1..] {
            assert!(d.on_data(p).is_none());
        }
        assert_eq!(d.on_parity(&par).unwrap(), pkts[0]);
        // Nothing missing: no recovery.
        let mut d = FecDecoder::new(1);
        for p in &pkts {
            d.on_data(p);
        }
        assert!(d.on_parity(&par).is_none());
        // Wrong epoch ignored.
        let mut d = FecDecoder::new(2);
        assert!(d.on_parity(&par).is_none());
        assert!(d.get(0, 0).is_none());
    }

    #[test]
    fn decoder_is_bounded() {
        let mut d = FecDecoder::new(1);
        for k in 0..(4 * 200) {
            d.on_data(&pkt(k, 10));
        }
        assert!(d.groups.len() <= FecDecoder::DEFAULT_MAX_GROUPS);
        d.forget_before(190);
        assert!(d.groups.len() <= 10);
    }

    #[test]
    fn hostile_parity_never_panics() {
        let pkts: Vec<AudioData> = (0..3).map(|k| pkt(k, 100)).collect();
        let present: Vec<&AudioData> = pkts.iter().collect();
        for (gs, len) in [(4u8, 23usize), (4, 50), (1, 1423), (4, 1423)] {
            let par = AudioParity {
                epoch: 1,
                fec_group: 0,
                group_size: gs,
                parity: vec![0xFF; len],
            };
            let _ = recover_packet(&par, &present);
            let _ = recover_packet(&par, &[]);
        }
    }
}
