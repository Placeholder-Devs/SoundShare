//! File Share sync v2 (Phase 4, `docs/FILESHARE_SYNC_SPEC.md`): stereo "party mode" on the
//! surround sync engine. Every connected phone plays the whole stereo track on one
//! host-defined timeline (Kalman clock, seeded drift PLL, AAudio timestamps). No surround roles.

pub mod decode;
pub mod engine;
pub mod jni_fs;
pub mod ndk_dec;
pub mod player;
