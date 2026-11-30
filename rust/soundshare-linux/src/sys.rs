//! The only OS calls `std` does not expose: `clock_gettime(CLOCK_MONOTONIC)` (SPEC §0.2: every
//! µs on the wire is CLOCK_MONOTONIC) and `setsockopt(SO_KEEPALIVE)` (SPEC §3). Both symbols come
//! from the C library `std` already links, so no extra crate is needed. Nothing else in the crate
//! uses `unsafe` outside the PipeWire FFI module.

use std::ffi::{c_int, c_long, c_void};
use std::os::fd::AsRawFd;

#[repr(C)]
struct Timespec {
    tv_sec: c_long,
    tv_nsec: c_long,
}

extern "C" {
    fn clock_gettime(clk: c_int, tp: *mut Timespec) -> c_int;
    fn setsockopt(fd: c_int, level: c_int, name: c_int, val: *const c_void, len: u32) -> c_int;
}

/// `CLOCK_MONOTONIC` on Linux.
const CLOCK_MONOTONIC: c_int = 1;

/// CLOCK_MONOTONIC in nanoseconds (SPEC §0.2). Never CLOCK_BOOTTIME or wall-clock time.
// `c_long` is `i64` on 64-bit targets but `i32` on 32-bit ones, so the conversion is not
// useless everywhere.
#[allow(clippy::useless_conversion)]
pub fn mono_ns() -> i64 {
    let mut ts = Timespec {
        tv_sec: 0,
        tv_nsec: 0,
    };
    // SAFETY: `ts` is a valid, writable `struct timespec` (two C longs on Linux, the layout
    // `std`'s own libc bindings use for every non-time64 glibc/musl target), and
    // CLOCK_MONOTONIC is always supported, so the call cannot fail or write out of bounds.
    let rc = unsafe { clock_gettime(CLOCK_MONOTONIC, &mut ts) };
    if rc != 0 {
        return 0;
    }
    i64::from(ts.tv_sec)
        .saturating_mul(1_000_000_000)
        .saturating_add(i64::from(ts.tv_nsec))
}

/// CLOCK_MONOTONIC in microseconds (the unit of every wire timestamp).
pub fn mono_us() -> u64 {
    u64::try_from(mono_ns() / 1000).unwrap_or(0)
}

/// Enables `SO_KEEPALIVE` (SPEC §3: TCP sockets keep `TCP_NODELAY` and `SO_KEEPALIVE` on).
/// Returns false if the option could not be set (never fatal).
pub fn set_keepalive<S: AsRawFd>(sock: &S) -> bool {
    #[cfg(any(
        target_arch = "x86_64",
        target_arch = "x86",
        target_arch = "aarch64",
        target_arch = "arm",
        target_arch = "riscv64"
    ))]
    {
        const SOL_SOCKET: c_int = 1;
        const SO_KEEPALIVE: c_int = 9;
        let on: c_int = 1;
        // SAFETY: the fd is owned by `sock` and open for the duration of the call; `on` is a
        // valid c_int and its exact size is passed.
        let rc = unsafe {
            setsockopt(
                sock.as_raw_fd(),
                SOL_SOCKET,
                SO_KEEPALIVE,
                (&on as *const c_int).cast::<c_void>(),
                core::mem::size_of::<c_int>() as u32,
            )
        };
        rc == 0
    }
    #[cfg(not(any(
        target_arch = "x86_64",
        target_arch = "x86",
        target_arch = "aarch64",
        target_arch = "arm",
        target_arch = "riscv64"
    )))]
    {
        let _ = sock;
        false
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn monotonic_is_monotonic_and_matches_instant_rate() {
        let a = mono_ns();
        let i = std::time::Instant::now();
        std::thread::sleep(std::time::Duration::from_millis(20));
        let b = mono_ns();
        let el = i.elapsed().as_nanos() as i64;
        assert!(a > 0 && b > a);
        // Same clock as std::time::Instant on Linux: the elapsed values agree closely.
        assert!(((b - a) - el).abs() < 5_000_000, "{} vs {}", b - a, el);
    }

    #[test]
    fn keepalive_sets() {
        let l = std::net::TcpListener::bind("127.0.0.1:0").unwrap();
        assert!(set_keepalive(&l));
    }
}
