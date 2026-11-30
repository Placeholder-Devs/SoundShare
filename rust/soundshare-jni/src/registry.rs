//! Opaque engine handles (SPEC §16.2, §16.7): u64 registry IDs ≥ 1, never reused, never
//! pointers, so a double destroy is harmless. `Mutex<HashMap<u64, Arc<Entry>>>`; the lock is
//! only held for lookups, never across blocking I/O.

use std::collections::HashMap;
use std::sync::atomic::{AtomicBool, AtomicU64, Ordering};
use std::sync::{Arc, Mutex, OnceLock};

use crate::host_io::HostEngine;
use crate::peer::PeerEngine;

pub enum Engine {
    Peer(PeerEngine),
    Host(HostEngine),
}

/// Anything that must outlive the engine and be torn down after it (the JNI callback thread).
pub trait Teardown: Send + Sync {
    fn teardown(&self);
}

pub struct Entry {
    pub engine: Engine,
    pub poisoned: AtomicBool,
    pub teardown: Option<Arc<dyn Teardown>>,
}

impl Entry {
    pub fn shutdown(&self) {
        match &self.engine {
            Engine::Peer(p) => p.shutdown(),
            Engine::Host(h) => {
                h.stop();
            }
        }
        if let Some(t) = &self.teardown {
            t.teardown();
        }
    }
}

fn map() -> &'static Mutex<HashMap<u64, Arc<Entry>>> {
    static M: OnceLock<Mutex<HashMap<u64, Arc<Entry>>>> = OnceLock::new();
    M.get_or_init(|| Mutex::new(HashMap::new()))
}

static NEXT: AtomicU64 = AtomicU64::new(1);

pub fn insert(e: Entry) -> u64 {
    let id = NEXT.fetch_add(1, Ordering::AcqRel);
    map()
        .lock()
        .unwrap_or_else(|p| p.into_inner())
        .insert(id, Arc::new(e));
    id
}

pub fn get(id: u64) -> Option<Arc<Entry>> {
    map()
        .lock()
        .unwrap_or_else(|p| p.into_inner())
        .get(&id)
        .cloned()
}

pub fn remove(id: u64) -> Option<Arc<Entry>> {
    map().lock().unwrap_or_else(|p| p.into_inner()).remove(&id)
}

pub fn poison(id: u64) {
    if let Some(e) = get(id) {
        e.poisoned.store(true, Ordering::Release);
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::events::NullSink;

    #[test]
    fn handles_are_unique_and_double_remove_is_harmless() {
        let mk = || Entry {
            engine: Engine::Peer(
                PeerEngine::new("p", 0x3f, Arc::new(NullSink)).unwrap_or_else(|_| panic!("peer")),
            ),
            poisoned: AtomicBool::new(false),
            teardown: None,
        };
        let a = insert(mk());
        let b = insert(mk());
        assert!(a >= 1 && b > a);
        assert!(get(a).is_some());
        let e = remove(a);
        assert!(e.is_some());
        if let Some(e) = e {
            e.shutdown();
        }
        assert!(remove(a).is_none());
        assert!(get(a).is_none());
        poison(b);
        assert!(get(b).is_some_and(|e| e.poisoned.load(Ordering::Acquire)));
        let _ = remove(b);
    }
}
