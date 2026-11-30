//! Wire channel order (SPEC §12.1) and the symphonia channel-flag mapping.

use symphonia::core::audio::Channels;

use crate::error::{Error, Result};
use crate::limits::MAX_SOURCE_CHANNELS;

/// Wire role index 0..5: `FL FR FC LFE SL(=RL) SR(=RR)`.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash, PartialOrd, Ord)]
#[repr(u8)]
pub enum Role {
    FL = 0,
    FR = 1,
    FC = 2,
    LFE = 3,
    SL = 4,
    SR = 5,
}

impl Role {
    pub const ALL: [Role; 6] = [Role::FL, Role::FR, Role::FC, Role::LFE, Role::SL, Role::SR];

    pub fn from_index(i: u8) -> Option<Self> {
        Self::ALL.get(usize::from(i)).copied()
    }
    pub fn index(self) -> usize {
        self as usize
    }
    /// Wire name; `RL`/`RR` are aliases of `SL`/`SR` (UIs may show "SL (RL)").
    pub fn name(self) -> &'static str {
        match self {
            Role::FL => "FL",
            Role::FR => "FR",
            Role::FC => "FC",
            Role::LFE => "LFE",
            Role::SL => "SL",
            Role::SR => "SR",
        }
    }
    /// Parses a wire name or alias (`RL`, `RR`).
    pub fn parse(s: &str) -> Option<Self> {
        Some(match s {
            "FL" => Role::FL,
            "FR" => Role::FR,
            "FC" => Role::FC,
            "LFE" => Role::LFE,
            "SL" | "RL" => Role::SL,
            "SR" | "RR" => Role::SR,
            _ => return None,
        })
    }
}

/// Where one source plane goes.
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct PlaneRoute {
    /// Destination role, or `None` to discard the plane.
    pub dest: Option<Role>,
    pub gain: f64,
}

/// Mapping from source planes (in symphonia's plane order = ascending flag bits) to roles.
#[derive(Debug, Clone, PartialEq)]
pub struct ChannelMap {
    pub routes: Vec<PlaneRoute>,
    /// True iff every routed plane has gain 1 and no two planes share a destination (the
    /// integer bit-exact path is possible).
    pub integer_exact: bool,
    pub source_channels: usize,
}

impl ChannelMap {
    /// Builds the map from symphonia flags. `SIDE_*` or `REAR_*` map to SL/SR; when both are
    /// present (7.1) the rear pair folds into the side pair at ×0.70710678. Mono maps to FC.
    /// More than 8 channels → `Unsupported`.
    pub fn from_channels(ch: Channels) -> Result<Self> {
        let n = ch.count();
        if n == 0 {
            return Err(Error::Unsupported("source has no channels"));
        }
        if n > MAX_SOURCE_CHANNELS {
            return Err(Error::Unsupported("more than 8 source channels"));
        }
        let has_side = ch.contains(Channels::SIDE_LEFT) || ch.contains(Channels::SIDE_RIGHT);
        let has_rear = ch.contains(Channels::REAR_LEFT) || ch.contains(Channels::REAR_RIGHT);
        let fold = has_side && has_rear;
        let mut routes = Vec::with_capacity(n);
        for flag in ch.iter() {
            let (dest, gain) = if n == 1 {
                (Some(Role::FC), 1.0)
            } else if flag == Channels::FRONT_LEFT {
                (Some(Role::FL), 1.0)
            } else if flag == Channels::FRONT_RIGHT {
                (Some(Role::FR), 1.0)
            } else if flag == Channels::FRONT_CENTRE {
                (Some(Role::FC), 1.0)
            } else if flag == Channels::LFE1 {
                (Some(Role::LFE), 1.0)
            } else if flag == Channels::SIDE_LEFT {
                (Some(Role::SL), 1.0)
            } else if flag == Channels::SIDE_RIGHT {
                (Some(Role::SR), 1.0)
            } else if flag == Channels::REAR_LEFT {
                (Some(Role::SL), if fold { super::MINUS_3DB } else { 1.0 })
            } else if flag == Channels::REAR_RIGHT {
                (Some(Role::SR), if fold { super::MINUS_3DB } else { 1.0 })
            } else {
                (None, 0.0)
            };
            routes.push(PlaneRoute { dest, gain });
        }
        Ok(Self::finish(routes, n))
    }

    /// Default map by channel count when the container gives no layout: 1 → FC, 2 → FL FR,
    /// 6 → wire order (FL FR FC LFE SL SR).
    pub fn by_count(n: usize) -> Result<Self> {
        let order: &[Option<Role>] = match n {
            1 => &[Some(Role::FC)],
            2 => &[Some(Role::FL), Some(Role::FR)],
            6 => &[
                Some(Role::FL),
                Some(Role::FR),
                Some(Role::FC),
                Some(Role::LFE),
                Some(Role::SL),
                Some(Role::SR),
            ],
            _ => return Err(Error::Unsupported("unknown channel layout")),
        };
        let routes = order
            .iter()
            .map(|&dest| PlaneRoute { dest, gain: 1.0 })
            .collect();
        Ok(Self::finish(routes, n))
    }

    /// A map from explicit per-plane routes (one per source plane), for external decoders
    /// whose layouts symphonia does not describe (SPEC §12.1a). 1..=`max` planes.
    pub fn from_routes(routes: Vec<PlaneRoute>, max: usize) -> Result<Self> {
        let n = routes.len();
        if n == 0 || n > max {
            return Err(Error::Unsupported("unknown channel layout"));
        }
        Ok(Self::finish(routes, n))
    }

    fn finish(routes: Vec<PlaneRoute>, n: usize) -> Self {
        let mut used = [false; 6];
        let mut exact = true;
        for r in &routes {
            if let Some(d) = r.dest {
                if r.gain != 1.0 || used[d.index()] {
                    exact = false;
                }
                used[d.index()] = true;
            }
        }
        Self {
            routes,
            integer_exact: exact,
            source_channels: n,
        }
    }

    /// True for a 2-channel FL/FR source (eligible for the Virtual 5.1 upmix).
    pub fn is_stereo(&self) -> bool {
        self.source_channels == 2
            && self.routes.first().and_then(|r| r.dest) == Some(Role::FL)
            && self.routes.get(1).and_then(|r| r.dest) == Some(Role::FR)
    }
}

#[cfg(test)]
#[allow(clippy::unwrap_used)]
mod tests {
    use super::*;

    #[test]
    fn roles_and_aliases() {
        assert_eq!(Role::parse("RL"), Some(Role::SL));
        assert_eq!(Role::parse("RR"), Some(Role::SR));
        assert_eq!(Role::from_index(3), Some(Role::LFE));
        assert_eq!(Role::from_index(6), None);
        for r in Role::ALL {
            assert_eq!(Role::parse(r.name()), Some(r));
        }
    }

    #[test]
    fn flag_mapping() {
        let c51 = Channels::FRONT_LEFT
            | Channels::FRONT_RIGHT
            | Channels::FRONT_CENTRE
            | Channels::LFE1
            | Channels::REAR_LEFT
            | Channels::REAR_RIGHT;
        let m = ChannelMap::from_channels(c51).unwrap();
        let dests: Vec<_> = m.routes.iter().map(|r| r.dest.unwrap()).collect();
        assert_eq!(
            dests,
            vec![Role::FL, Role::FR, Role::FC, Role::LFE, Role::SL, Role::SR]
        );
        assert!(m.integer_exact);
        let c71 = c51 | Channels::SIDE_LEFT | Channels::SIDE_RIGHT;
        let m = ChannelMap::from_channels(c71).unwrap();
        assert!(!m.integer_exact);
        assert_eq!(m.routes[4].gain, crate::dsp::MINUS_3DB);
        assert_eq!(m.routes[6].dest, Some(Role::SL));
        let mono = ChannelMap::from_channels(Channels::FRONT_LEFT).unwrap();
        assert_eq!(mono.routes[0].dest, Some(Role::FC));
        let st = ChannelMap::from_channels(Channels::FRONT_LEFT | Channels::FRONT_RIGHT).unwrap();
        assert!(st.is_stereo());
        // 9 channels rejected.
        let nine = c71 | Channels::REAR_CENTRE;
        assert_eq!(nine.count(), 9);
        assert!(matches!(
            ChannelMap::from_channels(nine),
            Err(Error::Unsupported(_))
        ));
        assert!(ChannelMap::by_count(3).is_err());
    }
}
