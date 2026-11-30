//! Crate error type and the §16.4 integer error codes.

/// §16.4 error codes (shared with the JNI ABI and `onStateChanged.error`).
pub mod code {
    pub const OK: i32 = 0;
    pub const ERR_INVALID_ARG: i32 = -1;
    pub const ERR_INVALID_HANDLE: i32 = -2;
    pub const ERR_INVALID_STATE: i32 = -3;
    pub const ERR_PANIC: i32 = -4;
    pub const ERR_IO: i32 = -5;
    pub const ERR_PORT_IN_USE: i32 = -6;
    pub const ERR_TIMEOUT: i32 = -7;
    pub const ERR_AUTH_FAILED: i32 = -8;
    pub const ERR_PEER_CAP: i32 = -9;
    pub const ERR_LOCKED_OUT: i32 = -10;
    pub const ERR_VERSION_MISMATCH: i32 = -11;
    pub const ERR_ROLE_TAKEN: i32 = -12;
    pub const ERR_AUDIO_DEVICE: i32 = -13;
    pub const ERR_UNSUPPORTED: i32 = -14;
    pub const ERR_NO_NETWORK: i32 = -15;
    pub const ERR_LEGACY_ACTIVE: i32 = -16;
    pub const ERR_NOT_AVAILABLE: i32 = -17;
    pub const ERR_DECODE: i32 = -18;
    pub const ERR_INTERNAL: i32 = -19;
}

/// AUTH_FAIL reason codes (SPEC §5.3).
#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash)]
#[repr(u8)]
pub enum AuthFailReason {
    BadVersion = 0x01,
    BadMac = 0x02,
    Busy = 0x03,
    LockedOut = 0x04,
    Malformed = 0x05,
    Timeout = 0x06,
    NotPairing = 0x07,
}

impl AuthFailReason {
    /// Parse a reason byte. Unknown values are `None`.
    pub fn from_u8(v: u8) -> Option<Self> {
        Some(match v {
            0x01 => Self::BadVersion,
            0x02 => Self::BadMac,
            0x03 => Self::Busy,
            0x04 => Self::LockedOut,
            0x05 => Self::Malformed,
            0x06 => Self::Timeout,
            0x07 => Self::NotPairing,
            _ => return None,
        })
    }

    /// §16.4 mapping of AUTH_FAIL reasons to error codes.
    pub fn error_code(self) -> i32 {
        match self {
            Self::BadVersion => code::ERR_VERSION_MISMATCH,
            Self::BadMac => code::ERR_AUTH_FAILED,
            Self::Busy => code::ERR_PEER_CAP,
            Self::LockedOut => code::ERR_LOCKED_OUT,
            Self::Malformed => code::ERR_IO,
            Self::Timeout => code::ERR_TIMEOUT,
            Self::NotPairing => code::ERR_PEER_CAP,
        }
    }
}

/// Every fallible operation in the crate returns this error. No variant carries secrets.
#[derive(Debug, Clone, PartialEq, Eq, thiserror::Error)]
pub enum Error {
    #[error("input truncated")]
    Truncated,
    #[error("input oversized")]
    Oversized,
    #[error("length mismatch")]
    BadLength,
    #[error("bad magic")]
    BadMagic,
    #[error("unsupported protocol version {0}")]
    BadVersion(u8),
    #[error("unknown or unexpected message type 0x{0:02x}")]
    BadType(u8),
    #[error("invalid field: {0}")]
    BadField(&'static str),
    #[error("invalid name")]
    BadName,
    #[error("authentication tag mismatch")]
    BadTag,
    #[error("replayed or out-of-window sequence number")]
    Replay,
    #[error("sequence space exhausted; session must close")]
    SeqExhausted,
    #[error("handshake rejected: {0:?}")]
    AuthFail(AuthFailReason),
    #[error("peer authentication failed")]
    AuthFailed,
    #[error("invalid state: {0}")]
    InvalidState(&'static str),
    #[error("invalid argument: {0}")]
    InvalidArg(&'static str),
    #[error("unsupported: {0}")]
    Unsupported(&'static str),
    #[error("decode error: {0}")]
    Decode(&'static str),
    #[error("i/o error: {0}")]
    Io(String),
    #[error("internal error: {0}")]
    Internal(&'static str),
}

impl Error {
    /// §16.4 error code for this error.
    pub fn code(&self) -> i32 {
        match self {
            Error::Truncated
            | Error::Oversized
            | Error::BadLength
            | Error::BadMagic
            | Error::BadType(_)
            | Error::BadField(_)
            | Error::BadName
            | Error::BadTag
            | Error::Replay => code::ERR_IO,
            Error::BadVersion(_) => code::ERR_VERSION_MISMATCH,
            Error::SeqExhausted => code::ERR_INVALID_STATE,
            Error::AuthFail(r) => r.error_code(),
            Error::AuthFailed => code::ERR_AUTH_FAILED,
            Error::InvalidState(_) => code::ERR_INVALID_STATE,
            Error::InvalidArg(_) => code::ERR_INVALID_ARG,
            Error::Unsupported(_) => code::ERR_UNSUPPORTED,
            Error::Decode(_) => code::ERR_DECODE,
            Error::Io(_) => code::ERR_IO,
            Error::Internal(_) => code::ERR_INTERNAL,
        }
    }
}

/// Crate result alias.
pub type Result<T> = core::result::Result<T, Error>;

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn auth_fail_mapping_matches_spec_16_4() {
        assert_eq!(AuthFailReason::BadVersion.error_code(), -11);
        assert_eq!(AuthFailReason::BadMac.error_code(), -8);
        assert_eq!(AuthFailReason::Busy.error_code(), -9);
        assert_eq!(AuthFailReason::LockedOut.error_code(), -10);
        assert_eq!(AuthFailReason::Malformed.error_code(), -5);
        assert_eq!(AuthFailReason::Timeout.error_code(), -7);
        assert_eq!(AuthFailReason::NotPairing.error_code(), -9);
        for v in 0u8..=255 {
            if let Some(r) = AuthFailReason::from_u8(v) {
                assert_eq!(r as u8, v);
            } else {
                assert!(v == 0 || v > 7);
            }
        }
    }
}
