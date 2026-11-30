//! TCP 5010 framing over a `TcpStream` (SPEC §5.2): bounded reads into core's `FrameDecoder`.

use std::io::{self, Read, Write};
use std::net::TcpStream;
use std::time::{Duration, Instant};

use soundshare_core::handshake::FrameDecoder;
use soundshare_core::limits::TCP_FRAME_MAX;

/// Longest single blocking read while waiting for a deadline.
const READ_SLICE: Duration = Duration::from_millis(50);

/// Why a connection ended.
#[derive(Debug)]
pub enum ConnError {
    /// Peer closed (EOF).
    Closed,
    /// Read deadline passed.
    Timeout,
    /// Frame length outside 1..=4096 or buffer overflow: protocol error, close now.
    Framing,
    Io(io::Error),
}

/// Reader half: socket + incremental frame decoder.
pub struct FrameReader {
    stream: TcpStream,
    dec: FrameDecoder,
    buf: Vec<u8>,
}

impl FrameReader {
    pub fn new(stream: TcpStream) -> Self {
        Self {
            stream,
            dec: FrameDecoder::new(),
            buf: vec![0u8; TCP_FRAME_MAX],
        }
    }

    pub fn stream(&self) -> &TcpStream {
        &self.stream
    }

    fn pop(&mut self) -> Result<Option<Vec<u8>>, ConnError> {
        self.dec.next_frame().map_err(|_| ConnError::Framing)
    }

    /// One read with the socket's current read timeout. Returns every complete frame (possibly
    /// none on a timeout).
    pub fn poll(&mut self, out: &mut Vec<Vec<u8>>) -> Result<(), ConnError> {
        while let Some(f) = self.pop()? {
            out.push(f);
        }
        match self.stream.read(&mut self.buf) {
            Ok(0) => Err(ConnError::Closed),
            Ok(n) => {
                let data = self.buf.get(..n).unwrap_or(&[]);
                self.dec.push(data).map_err(|_| ConnError::Framing)?;
                while let Some(f) = self.pop()? {
                    out.push(f);
                }
                Ok(())
            }
            Err(e)
                if matches!(
                    e.kind(),
                    io::ErrorKind::WouldBlock | io::ErrorKind::TimedOut
                ) =>
            {
                Ok(())
            }
            Err(e) if e.kind() == io::ErrorKind::Interrupted => Ok(()),
            Err(e) => Err(ConnError::Io(e)),
        }
    }

    /// Reads exactly one frame before `deadline` (handshake, §5.5). The deadline is checked
    /// between reads of at most 50 ms: a single long socket timeout can fire up to ~0.5 s late
    /// on Linux (kernel timer-wheel granularity).
    pub fn read_frame_until(&mut self, deadline: Instant) -> Result<Vec<u8>, ConnError> {
        loop {
            if let Some(f) = self.pop()? {
                return Ok(f);
            }
            let left = deadline.saturating_duration_since(Instant::now());
            if left.is_zero() {
                return Err(ConnError::Timeout);
            }
            self.stream
                .set_read_timeout(Some(left.clamp(Duration::from_millis(1), READ_SLICE)))
                .map_err(ConnError::Io)?;
            match self.stream.read(&mut self.buf) {
                Ok(0) => return Err(ConnError::Closed),
                Ok(n) => {
                    let data = self.buf.get(..n).unwrap_or(&[]);
                    self.dec.push(data).map_err(|_| ConnError::Framing)?;
                }
                Err(e)
                    if matches!(
                        e.kind(),
                        io::ErrorKind::WouldBlock | io::ErrorKind::TimedOut
                    ) => {}
                Err(e) if e.kind() == io::ErrorKind::Interrupted => {}
                Err(e) => return Err(ConnError::Io(e)),
            }
        }
    }
}

/// Writes a complete frame (bounded by the stream's write timeout).
pub fn write_frame(mut s: &TcpStream, frame: &[u8]) -> io::Result<()> {
    s.write_all(frame)?;
    s.flush()
}

/// TCP options of §3 (`TCP_NODELAY`, `SO_KEEPALIVE`) plus a bounded write timeout.
pub fn configure_stream(s: &TcpStream) {
    use std::os::unix::io::AsRawFd;
    let _ = s.set_nodelay(true);
    let _ = crate::sys::set_keepalive(s.as_raw_fd());
    let _ = s.set_write_timeout(Some(Duration::from_secs(2)));
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::net::TcpListener;

    #[test]
    fn frames_split_and_coalesced() {
        let l = TcpListener::bind("127.0.0.1:0").unwrap_or_else(|e| panic!("{e}"));
        let addr = l.local_addr().unwrap_or_else(|e| panic!("{e}"));
        let t = std::thread::spawn(move || {
            let mut c = TcpStream::connect(addr).unwrap_or_else(|e| panic!("{e}"));
            let _ = c.write_all(&[0, 2, 0xAA]);
            std::thread::sleep(Duration::from_millis(20));
            let _ = c.write_all(&[0xBB, 0, 1, 0xCC, 0, 0]);
            std::thread::sleep(Duration::from_millis(50));
        });
        let (s, _) = l.accept().unwrap_or_else(|e| panic!("{e}"));
        let mut r = FrameReader::new(s);
        let dl = Instant::now() + Duration::from_secs(2);
        assert_eq!(r.read_frame_until(dl).ok(), Some(vec![0xAA, 0xBB]));
        assert_eq!(r.read_frame_until(dl).ok(), Some(vec![0xCC]));
        // A zero length frame is a protocol error.
        assert!(matches!(r.read_frame_until(dl), Err(ConnError::Framing)));
        let _ = t.join();
    }
}
