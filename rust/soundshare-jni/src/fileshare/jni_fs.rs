//! JNI ABI for File Share sync (FILESHARE_SYNC_SPEC §2.5):
//! `com.example.soundshare.fileshare.NativeFileShareEngine`, in the same library as surround
//! with its own `FS_ABI_VERSION` and handle registry (the surround ABI is untouched).
//!
//! Every entry point runs behind `catch_unwind`; a panic returns `ERR_PANIC` and poisons the
//! handle. Events reach Java on one daemon thread (`fs-cb`) through the single callback
//! `void onFsEvent(int kind, int a, long b, String s, byte[] data)`; exceptions it throws are
//! described and cleared.

use std::collections::HashMap;
use std::panic::{catch_unwind, AssertUnwindSafe};
use std::path::PathBuf;
use std::sync::atomic::{AtomicBool, AtomicU64, Ordering};
use std::sync::mpsc::{self, Sender};
use std::sync::{Arc, Mutex, OnceLock};
use std::thread::JoinHandle;
use std::time::{Duration, Instant};

use jni::objects::{GlobalRef, JClass, JLongArray, JMethodID, JObject, JString, JValue};
use jni::signature::{Primitive, ReturnType};
use jni::sys::{jboolean, jint, jlong, jstring};
use jni::JNIEnv;
use soundshare_core::error::code::*;
use soundshare_core::fileshare::msg::{truncate_str, QueueItem, FORMAT_MAX, MIME_MAX, TITLE_MAX};
use soundshare_core::fileshare::timeline::NO_TRACK;

use super::engine::{hex, parse_hex16, FsEngine, FsEvent, FsPorts, FsSink};
use crate::jni_api::{guard, java_string, net_handle};

/// `NativeFileShareEngine.FS_ABI_VERSION`.
pub const FS_ABI_VERSION: jint = 1;

const CB_NAME: &str = "onFsEvent";
const CB_SIG: &str = "(IIJLjava/lang/String;[B)V";

struct FsJniSink {
    tx: Mutex<Option<Sender<FsEvent>>>,
    thread: Mutex<Option<JoinHandle<()>>>,
}

impl FsSink for FsJniSink {
    fn emit(&self, e: FsEvent) {
        if let Some(tx) = self.tx.lock().unwrap_or_else(|p| p.into_inner()).as_ref() {
            let _ = tx.send(e);
        }
    }
}

impl FsJniSink {
    fn teardown(&self) {
        drop(self.tx.lock().unwrap_or_else(|p| p.into_inner()).take());
        let t = self.thread.lock().unwrap_or_else(|p| p.into_inner()).take();
        if let Some(t) = t {
            let t0 = Instant::now();
            while !t.is_finished() && t0.elapsed() < Duration::from_millis(400) {
                std::thread::sleep(Duration::from_millis(5));
            }
            if t.is_finished() {
                let _ = t.join();
            }
        }
    }
}

#[derive(Clone, Copy)]
struct Mid(JMethodID);

fn make_sink(env: &mut JNIEnv, cb: &JObject) -> Result<Arc<FsJniSink>, jint> {
    if cb.is_null() {
        return Err(ERR_INVALID_ARG);
    }
    let lookup = |env: &mut JNIEnv| -> jni::errors::Result<(GlobalRef, Mid)> {
        let cls = env.get_object_class(cb)?;
        let m = env.get_method_id(&cls, CB_NAME, CB_SIG)?;
        Ok((env.new_global_ref(cb)?, Mid(m)))
    };
    let (gref, mid) = match lookup(env) {
        Ok(v) => v,
        Err(_) => {
            let _ = env.exception_clear();
            return Err(ERR_INVALID_ARG);
        }
    };
    let vm = env.get_java_vm().map_err(|_| ERR_INTERNAL)?;
    let (tx, rx) = mpsc::channel::<FsEvent>();
    let thread = std::thread::Builder::new()
        .name("fs-cb".into())
        .spawn(move || {
            let r = catch_unwind(AssertUnwindSafe(|| {
                let Ok(mut env) = vm.attach_current_thread_as_daemon() else {
                    return;
                };
                while let Ok(e) = rx.recv() {
                    let _ = env.with_local_frame(8, |env| -> jni::errors::Result<()> {
                        let s = env.new_string(&e.s)?;
                        let d = env.byte_array_from_slice(&e.data)?;
                        // SAFETY: `mid` was looked up on this object's class with CB_SIG, and
                        // the arguments match it (int, int, long, String, byte[]).
                        unsafe {
                            env.call_method_unchecked(
                                gref.as_obj(),
                                mid.0,
                                ReturnType::Primitive(Primitive::Void),
                                &[
                                    JValue::Int(e.kind).as_jni(),
                                    JValue::Int(e.a).as_jni(),
                                    JValue::Long(e.b).as_jni(),
                                    JValue::from(&s).as_jni(),
                                    JValue::from(&d).as_jni(),
                                ],
                            )?;
                        }
                        Ok(())
                    });
                    if env.exception_check().unwrap_or(false) {
                        let _ = env.exception_describe();
                        let _ = env.exception_clear();
                    }
                }
                drop(gref);
            }));
            if r.is_err() {
                log::error!("panic in the fs-cb thread");
            }
        })
        .map_err(|_| ERR_INTERNAL)?;
    Ok(Arc::new(FsJniSink {
        tx: Mutex::new(Some(tx)),
        thread: Mutex::new(Some(thread)),
    }))
}

// ------------------------------------------------------------------ handle registry

struct FsEntry {
    engine: FsEngine,
    sink: Arc<FsJniSink>,
    poisoned: AtomicBool,
}

fn registry() -> &'static Mutex<HashMap<u64, Arc<FsEntry>>> {
    static M: OnceLock<Mutex<HashMap<u64, Arc<FsEntry>>>> = OnceLock::new();
    M.get_or_init(|| Mutex::new(HashMap::new()))
}

/// Handles share no space with the surround registry: they start high.
static NEXT: AtomicU64 = AtomicU64::new(1 << 40);

fn get(h: jlong) -> Result<Arc<FsEntry>, jint> {
    let id = u64::try_from(h).map_err(|_| ERR_INVALID_HANDLE)?;
    let e = registry()
        .lock()
        .unwrap_or_else(|p| p.into_inner())
        .get(&id)
        .cloned()
        .ok_or(ERR_INVALID_HANDLE)?;
    if e.poisoned.load(Ordering::Acquire) {
        return Err(ERR_PANIC);
    }
    Ok(e)
}

/// Like [`guard`], but poisons the File Share handle on panic.
fn fs_guard<R>(h: jlong, on_panic: R, f: impl FnOnce() -> R) -> R {
    let poisoned = AtomicBool::new(true);
    let r = guard(None, None, || {
        let v = f();
        poisoned.store(false, Ordering::Release);
        Some(v)
    });
    match r {
        Some(v) => v,
        None => {
            if poisoned.load(Ordering::Acquire) {
                if let Some(e) = u64::try_from(h)
                    .ok()
                    .and_then(|id| registry().lock().ok()?.get(&id).cloned())
                {
                    e.poisoned.store(true, Ordering::Release);
                }
            }
            on_panic
        }
    }
}

fn with(h: jlong, f: impl FnOnce(&FsEngine) -> jint) -> jint {
    match get(h) {
        Ok(e) => f(&e.engine),
        Err(c) => c,
    }
}

fn track_arg(
    env: &mut JNIEnv,
    s: &JString,
) -> Option<soundshare_core::fileshare::timeline::TrackId> {
    match java_string(env, s) {
        None => Some(NO_TRACK),
        Some(x) if x.is_empty() => Some(NO_TRACK),
        Some(x) => parse_hex16(&x),
    }
}

// ------------------------------------------------------------------ natives

#[no_mangle]
pub extern "system" fn Java_com_example_soundshare_fileshare_NativeFileShareEngine_nativeFsAbiVersion(
    _env: JNIEnv,
    _cls: JClass,
) -> jint {
    FS_ABI_VERSION
}

#[no_mangle]
pub extern "system" fn Java_com_example_soundshare_fileshare_NativeFileShareEngine_nativeFsCreate(
    mut env: JNIEnv,
    _cls: JClass,
    host: jboolean,
    name: JString,
    cache_dir: JString,
    cb: JObject,
) -> jlong {
    guard(None, i64::from(ERR_PANIC), || {
        let name = java_string(&mut env, &name).unwrap_or_default();
        let Some(dir) = java_string(&mut env, &cache_dir).filter(|d| !d.is_empty()) else {
            return i64::from(ERR_INVALID_ARG);
        };
        let sink = match make_sink(&mut env, &cb) {
            Ok(s) => s,
            Err(c) => return i64::from(c),
        };
        let engine = FsEngine::new(host != 0, &name, PathBuf::from(dir), sink.clone());
        let id = NEXT.fetch_add(1, Ordering::AcqRel);
        registry().lock().unwrap_or_else(|p| p.into_inner()).insert(
            id,
            Arc::new(FsEntry {
                engine,
                sink,
                poisoned: AtomicBool::new(false),
            }),
        );
        i64::try_from(id).unwrap_or(i64::from(ERR_INTERNAL))
    })
}

#[no_mangle]
pub extern "system" fn Java_com_example_soundshare_fileshare_NativeFileShareEngine_nativeFsDestroy(
    _env: JNIEnv,
    _cls: JClass,
    h: jlong,
) {
    guard(None, (), || {
        let Ok(id) = u64::try_from(h) else { return };
        let e = registry()
            .lock()
            .unwrap_or_else(|p| p.into_inner())
            .remove(&id);
        if let Some(e) = e {
            // Poisoned or not, the threads must stop.
            let _ = catch_unwind(AssertUnwindSafe(|| e.engine.stop()));
            e.sink.teardown();
        }
    });
}

#[no_mangle]
pub extern "system" fn Java_com_example_soundshare_fileshare_NativeFileShareEngine_nativeFsHostStart(
    _env: JNIEnv,
    _cls: JClass,
    h: jlong,
    net: jlong,
) -> jint {
    fs_guard(h, ERR_PANIC, || {
        with(h, |e| match e.start_host(net_handle(net), FsPorts::SPEC) {
            Ok(_) => OK,
            Err(c) => c,
        })
    })
}

#[no_mangle]
pub extern "system" fn Java_com_example_soundshare_fileshare_NativeFileShareEngine_nativeFsConnect(
    mut env: JNIEnv,
    _cls: JClass,
    h: jlong,
    ip: JString,
    code: JString,
    net: jlong,
) -> jint {
    fs_guard(h, ERR_PANIC, || {
        let Some(ip) = java_string(&mut env, &ip).and_then(|s| s.trim().parse().ok()) else {
            return ERR_INVALID_ARG;
        };
        let Some(code) = java_string(&mut env, &code) else {
            return ERR_INVALID_ARG;
        };
        with(h, |e| {
            e.connect(ip, code.trim(), net_handle(net), FsPorts::SPEC)
        })
    })
}

#[no_mangle]
#[allow(clippy::too_many_arguments)]
pub extern "system" fn Java_com_example_soundshare_fileshare_NativeFileShareEngine_nativeFsAddTrack(
    mut env: JNIEnv,
    _cls: JClass,
    h: jlong,
    detached_fd: jint,
    name: JString,
    artist: JString,
    album: JString,
    mime: JString,
    duration_ms: jint,
    format_desc: JString,
) -> jstring {
    fs_guard(h, std::ptr::null_mut(), || {
        // Ownership of the fd is taken first, so it is closed on every error path.
        let Some(file) = crate::sys::file_from_detached_fd(detached_fd) else {
            return std::ptr::null_mut();
        };
        let mut s = |j: &JString, max: usize| {
            truncate_str(&java_string(&mut env, j).unwrap_or_default(), max)
        };
        let item = QueueItem {
            name: s(&name, TITLE_MAX),
            artist: s(&artist, TITLE_MAX),
            album: s(&album, TITLE_MAX),
            mime: s(&mime, MIME_MAX),
            duration_ms: u32::try_from(duration_ms).unwrap_or(0),
            format_desc: s(&format_desc, FORMAT_MAX),
            ..Default::default()
        };
        let Ok(e) = get(h) else {
            return std::ptr::null_mut();
        };
        match e.engine.add_local_track(file, item) {
            Ok(id) => env
                .new_string(hex(&id))
                .map(|s| s.into_raw())
                .unwrap_or(std::ptr::null_mut()),
            Err(_) => std::ptr::null_mut(),
        }
    })
}

#[no_mangle]
pub extern "system" fn Java_com_example_soundshare_fileshare_NativeFileShareEngine_nativeFsRequest(
    mut env: JNIEnv,
    _cls: JClass,
    h: jlong,
    act: jint,
    track: JString,
    pos_ms: jlong,
) -> jint {
    fs_guard(h, ERR_PANIC, || {
        let Some(id) = track_arg(&mut env, &track) else {
            return ERR_INVALID_ARG;
        };
        let Ok(act) = u8::try_from(act) else {
            return ERR_INVALID_ARG;
        };
        let pos48 = u64::try_from(pos_ms.max(0)).unwrap_or(0).saturating_mul(48);
        with(h, |e| e.request(act, id, pos48))
    })
}

#[no_mangle]
pub extern "system" fn Java_com_example_soundshare_fileshare_NativeFileShareEngine_nativeFsRemove(
    mut env: JNIEnv,
    _cls: JClass,
    h: jlong,
    track: JString,
) -> jint {
    fs_guard(h, ERR_PANIC, || {
        let Some(id) = track_arg(&mut env, &track).filter(|t| *t != NO_TRACK) else {
            return ERR_INVALID_ARG;
        };
        with(h, |e| e.remove(id))
    })
}

#[no_mangle]
pub extern "system" fn Java_com_example_soundshare_fileshare_NativeFileShareEngine_nativeFsMove(
    mut env: JNIEnv,
    _cls: JClass,
    h: jlong,
    track: JString,
    to: jint,
) -> jint {
    fs_guard(h, ERR_PANIC, || {
        let Some(id) = track_arg(&mut env, &track).filter(|t| *t != NO_TRACK) else {
            return ERR_INVALID_ARG;
        };
        let Ok(to) = u16::try_from(to) else {
            return ERR_INVALID_ARG;
        };
        with(h, |e| e.move_to(id, to))
    })
}

#[no_mangle]
pub extern "system" fn Java_com_example_soundshare_fileshare_NativeFileShareEngine_nativeFsSetChannelMode(
    _env: JNIEnv,
    _cls: JClass,
    h: jlong,
    mode: jint,
) -> jint {
    fs_guard(h, ERR_PANIC, || with(h, |e| e.set_channel_mode(mode)))
}

#[no_mangle]
pub extern "system" fn Java_com_example_soundshare_fileshare_NativeFileShareEngine_nativeFsSetFreeBytes(
    _env: JNIEnv,
    _cls: JClass,
    h: jlong,
    free: jlong,
) -> jint {
    fs_guard(h, ERR_PANIC, || {
        with(h, |e| {
            e.set_free_bytes(u64::try_from(free).unwrap_or(u64::MAX));
            OK
        })
    })
}

#[no_mangle]
pub extern "system" fn Java_com_example_soundshare_fileshare_NativeFileShareEngine_nativeFsGetPositionMs(
    _env: JNIEnv,
    _cls: JClass,
    h: jlong,
) -> jlong {
    fs_guard(h, -1, || {
        get(h).map(|e| e.engine.position_ms()).unwrap_or(-1)
    })
}

#[no_mangle]
pub extern "system" fn Java_com_example_soundshare_fileshare_NativeFileShareEngine_nativeFsGetStatus(
    env: JNIEnv,
    _cls: JClass,
    h: jlong,
    out: JLongArray,
) -> jint {
    fs_guard(h, ERR_PANIC, || {
        if out.is_null() {
            return ERR_INVALID_ARG;
        }
        let Ok(e) = get(h) else {
            return ERR_INVALID_HANDLE;
        };
        let mut v = [0i64; 12];
        e.engine.status(&mut v);
        let n = env.get_array_length(&out).unwrap_or(0).clamp(0, 12) as usize;
        if env
            .set_long_array_region(&out, 0, v.get(..n).unwrap_or(&[]))
            .is_err()
        {
            let _ = env.exception_clear();
            return ERR_INVALID_ARG;
        }
        OK
    })
}
