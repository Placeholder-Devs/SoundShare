//! Hand-declared libc / libandroid FFI (SPEC §15.3: `android_setsocknetwork` is declared by hand
//! against libandroid; no `libc` crate dependency). Every `unsafe` block in the crate that talks
//! to the OS lives here, behind small safe wrappers.

use std::io;
use std::net::{Ipv4Addr, SocketAddrV4, TcpStream};
use std::os::raw::{c_char, c_int, c_long, c_uint, c_void};
use std::os::unix::io::{FromRawFd, RawFd};
use std::time::Duration;

const CLOCK_MONOTONIC: c_int = 1;
const AF_INET: c_int = 2;
const SOCK_STREAM: c_int = 1;
const SOCK_CLOEXEC: c_int = 0o2_000_000;
const SOL_SOCKET: c_int = 1;
const SO_KEEPALIVE: c_int = 9;
const SO_SNDTIMEO: c_int = 21;

#[repr(C)]
struct Timespec {
    tv_sec: c_long,
    tv_nsec: c_long,
}

#[repr(C)]
struct Timeval {
    tv_sec: c_long,
    tv_usec: c_long,
}

#[repr(C)]
struct SockaddrIn {
    sin_family: u16,
    sin_port: u16,
    sin_addr: [u8; 4],
    sin_zero: [u8; 8],
}

#[repr(C)]
struct Ifaddrs {
    ifa_next: *mut Ifaddrs,
    ifa_name: *mut c_char,
    ifa_flags: c_uint,
    ifa_addr: *mut SockaddrIn,
    ifa_netmask: *mut SockaddrIn,
    ifa_ifu: *mut SockaddrIn,
    ifa_data: *mut c_void,
}

extern "C" {
    fn clock_gettime(clk: c_int, ts: *mut Timespec) -> c_int;
    fn socket(domain: c_int, ty: c_int, proto: c_int) -> c_int;
    fn connect(fd: c_int, addr: *const SockaddrIn, len: u32) -> c_int;
    fn close(fd: c_int) -> c_int;
    fn setsockopt(fd: c_int, level: c_int, name: c_int, val: *const c_void, len: u32) -> c_int;
    fn getifaddrs(out: *mut *mut Ifaddrs) -> c_int;
    fn freeifaddrs(ifa: *mut Ifaddrs);
}

#[cfg(target_os = "android")]
#[link(name = "android")]
extern "C" {
    /// `net_handle_t` is `uint64_t` (API 23+).
    fn android_setsocknetwork(network: u64, fd: c_int) -> c_int;
}

/// CLOCK_MONOTONIC in nanoseconds (SPEC §0.2: the same clock as AAudio and
/// `AudioRecord.getTimestamp(TIMEBASE_MONOTONIC)`).
// `c_long` is i32 on armv7 and i64 elsewhere, so the conversions are only useless on 64-bit.
#[allow(clippy::useless_conversion)]
pub fn mono_ns() -> i64 {
    let mut ts = Timespec {
        tv_sec: 0,
        tv_nsec: 0,
    };
    // SAFETY: `ts` is a valid, writable timespec; CLOCK_MONOTONIC always exists on Linux.
    let rc = unsafe { clock_gettime(CLOCK_MONOTONIC, &mut ts) };
    if rc != 0 {
        return 0;
    }
    i64::from(ts.tv_sec)
        .saturating_mul(1_000_000_000)
        .saturating_add(i64::from(ts.tv_nsec))
}

/// Binds `fd` to the LAN `Network` (SPEC §3, §16.2). `net_handle == 0` means unbound (no-op).
/// On non-Android hosts this is always a no-op.
pub fn bind_fd_to_network(net_handle: u64, fd: RawFd) -> io::Result<()> {
    if net_handle == 0 {
        return Ok(());
    }
    #[cfg(target_os = "android")]
    {
        // SAFETY: plain syscall wrapper on a descriptor we own.
        let rc = unsafe { android_setsocknetwork(net_handle, fd) };
        if rc != 0 {
            return Err(io::Error::last_os_error());
        }
        Ok(())
    }
    #[cfg(not(target_os = "android"))]
    {
        let _ = fd;
        Ok(())
    }
}

fn set_opt<T>(fd: RawFd, level: c_int, name: c_int, val: &T) -> io::Result<()> {
    // SAFETY: `val` points to a live `T` of exactly `size_of::<T>()` bytes.
    let rc = unsafe {
        setsockopt(
            fd,
            level,
            name,
            (val as *const T).cast::<c_void>(),
            std::mem::size_of::<T>() as u32,
        )
    };
    if rc != 0 {
        return Err(io::Error::last_os_error());
    }
    Ok(())
}

/// `SO_KEEPALIVE` on (SPEC §3).
pub fn set_keepalive(fd: RawFd) -> io::Result<()> {
    let one: c_int = 1;
    set_opt(fd, SOL_SOCKET, SO_KEEPALIVE, &one)
}

/// TCP connect with the socket bound to `net_handle` *before* `connect()` (required for
/// `android_setsocknetwork` on TCP), bounded by `timeout`.
pub fn tcp_connect(
    addr: SocketAddrV4,
    net_handle: u64,
    timeout: Duration,
) -> io::Result<TcpStream> {
    tcp_connect_cancellable(addr, net_handle, timeout, None)
}

// Linux / Android errno values (identical on every Android ABI).
const EINTR: i32 = 4;
const EAGAIN: i32 = 11;
const EISCONN: i32 = 106;
const EALREADY: i32 = 114;
const EINPROGRESS: i32 = 115;

/// [`tcp_connect`] that also gives up (`ErrorKind::Interrupted`) within ~50 ms of `cancel`
/// being set, so a Stop during a connect never waits for the TCP timeout. The blocking
/// connect runs in ≤ 50 ms `SO_SNDTIMEO` slices; Linux then reports the attempt as in
/// progress, and repeated `connect()` calls poll it (`EALREADY`) until it completes
/// (`EISCONN`) or fails with the real error.
pub fn tcp_connect_cancellable(
    addr: SocketAddrV4,
    net_handle: u64,
    timeout: Duration,
    cancel: Option<&std::sync::atomic::AtomicBool>,
) -> io::Result<TcpStream> {
    // SAFETY: creating a socket has no memory-safety preconditions.
    let fd = unsafe { socket(AF_INET, SOCK_STREAM | SOCK_CLOEXEC, 0) };
    if fd < 0 {
        return Err(io::Error::last_os_error());
    }
    let deadline = std::time::Instant::now() + timeout;
    let res = (|| {
        bind_fd_to_network(net_handle, fd)?;
        let slice = Timeval {
            tv_sec: 0,
            tv_usec: 50_000,
        };
        set_opt(fd, SOL_SOCKET, SO_SNDTIMEO, &slice)?;
        let sa = SockaddrIn {
            sin_family: AF_INET as u16,
            sin_port: addr.port().to_be(),
            sin_addr: addr.ip().octets(),
            sin_zero: [0; 8],
        };
        loop {
            // SAFETY: `sa` is a valid sockaddr_in of the given length.
            let rc = unsafe { connect(fd, &sa, std::mem::size_of::<SockaddrIn>() as u32) };
            if rc == 0 {
                break;
            }
            let e = io::Error::last_os_error();
            match e.raw_os_error() {
                Some(EISCONN) => break,
                Some(EINPROGRESS | EALREADY | EAGAIN | EINTR) => {
                    if cancel.is_some_and(|c| c.load(std::sync::atomic::Ordering::Acquire)) {
                        return Err(io::Error::new(
                            io::ErrorKind::Interrupted,
                            "connect cancelled",
                        ));
                    }
                    if std::time::Instant::now() >= deadline {
                        return Err(io::Error::new(io::ErrorKind::TimedOut, "connect timed out"));
                    }
                    std::thread::sleep(Duration::from_millis(20));
                }
                _ => return Err(e),
            }
        }
        let off = Timeval {
            tv_sec: 0,
            tv_usec: 0,
        };
        set_opt(fd, SOL_SOCKET, SO_SNDTIMEO, &off)?;
        Ok(())
    })();
    match res {
        Ok(()) => {
            // SAFETY: `fd` is a connected stream socket we exclusively own.
            Ok(unsafe { TcpStream::from_raw_fd(fd) })
        }
        Err(e) => {
            // SAFETY: closing the descriptor we created and still own.
            unsafe { close(fd) };
            Err(e)
        }
    }
}

/// Directed-broadcast addresses of every up IPv4 interface on a private range (SPEC §4).
pub fn directed_broadcasts() -> Vec<Ipv4Addr> {
    private_ifaces()
        .into_iter()
        .map(|(_, b)| b)
        .fold(Vec::new(), |mut v, b| {
            if !v.contains(&b) {
                v.push(b);
            }
            v
        })
}

/// Local IPv4 addresses on the private ranges of §3 (diagnostics and tests).
pub fn local_private_ipv4s() -> Vec<Ipv4Addr> {
    private_ifaces().into_iter().map(|(a, _)| a).collect()
}

/// `(address, directed broadcast)` of every IPv4 interface on a private range.
fn private_ifaces() -> Vec<(Ipv4Addr, Ipv4Addr)> {
    let mut out = Vec::new();
    let mut head: *mut Ifaddrs = std::ptr::null_mut();
    // SAFETY: getifaddrs writes a list head we free with freeifaddrs below.
    if unsafe { getifaddrs(&mut head) } != 0 {
        return out;
    }
    let mut cur = head;
    while !cur.is_null() {
        // SAFETY: `cur` is a node of the list returned by getifaddrs, valid until freeifaddrs.
        let ifa = unsafe { &*cur };
        if !ifa.ifa_addr.is_null() && !ifa.ifa_netmask.is_null() {
            // SAFETY: non-null pointers into the getifaddrs list; family checked before use.
            let (addr, mask) = unsafe { (&*ifa.ifa_addr, &*ifa.ifa_netmask) };
            if i32::from(addr.sin_family) == AF_INET {
                let a = u32::from_be_bytes(addr.sin_addr);
                let m = u32::from_be_bytes(mask.sin_addr);
                let ip = Ipv4Addr::from(a);
                if m != 0 && m != u32::MAX && soundshare_core::net::is_allowed_source(ip) {
                    out.push((ip, Ipv4Addr::from(a | !m)));
                }
            }
        }
        cur = ifa.ifa_next;
    }
    // SAFETY: `head` came from a successful getifaddrs.
    unsafe { freeifaddrs(head) };
    out
}

/// Takes ownership of a detached file descriptor (`ParcelFileDescriptor.detachFd()`, §16.2).
pub fn file_from_detached_fd(fd: i32) -> Option<std::fs::File> {
    if fd < 0 {
        return None;
    }
    // SAFETY: the Java side detached this fd and transferred its ownership to native code.
    Some(unsafe { std::fs::File::from_raw_fd(fd) })
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn mono_clock_advances() {
        let a = mono_ns();
        std::thread::sleep(Duration::from_millis(2));
        let b = mono_ns();
        assert!(a > 0 && b > a);
    }

    #[test]
    fn tcp_connect_can_be_cancelled_quickly() {
        use std::sync::atomic::{AtomicBool, Ordering};
        use std::sync::Arc;
        // TEST-NET-1 is never routed: the SYN goes nowhere (or the route fails at once).
        let cancel = Arc::new(AtomicBool::new(false));
        let c2 = cancel.clone();
        let t0 = std::time::Instant::now();
        let h = std::thread::spawn(move || {
            tcp_connect_cancellable(
                SocketAddrV4::new(Ipv4Addr::new(192, 0, 2, 1), 5010),
                0,
                Duration::from_secs(5),
                Some(&c2),
            )
        });
        std::thread::sleep(Duration::from_millis(150));
        cancel.store(true, Ordering::Release);
        let r = h.join().unwrap_or_else(|_| panic!("join"));
        assert!(r.is_err());
        assert!(
            t0.elapsed() < Duration::from_millis(600),
            "{:?}",
            t0.elapsed()
        );
    }

    #[test]
    fn tcp_connect_loopback_and_refused() {
        let l = std::net::TcpListener::bind("127.0.0.1:0").unwrap_or_else(|e| panic!("{e}"));
        let port = l.local_addr().map(|a| a.port()).unwrap_or(0);
        let s = tcp_connect(
            SocketAddrV4::new(Ipv4Addr::LOCALHOST, port),
            0,
            Duration::from_secs(1),
        );
        assert!(s.is_ok());
        drop(l);
        let r = tcp_connect(
            SocketAddrV4::new(Ipv4Addr::LOCALHOST, port),
            0,
            Duration::from_secs(1),
        );
        assert!(r.is_err());
    }
}
