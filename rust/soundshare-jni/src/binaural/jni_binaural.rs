//! JNI ABI for `com.example.soundshare.binaural.NativeBinauralEngine` (ABI v1).
//!
//! Every `extern "system"` entry point runs inside `std::panic::catch_unwind(AssertUnwindSafe(...))`:
//! a panic returns `ERR_PANIC` (-4), poisons the handle, and never unwinds across JNI.
//! Events and 30 Hz binary telemetry are delivered from a dedicated daemon thread (`binaural-cb`)
//! with `with_local_frame` discipline and exception clearing.

use std::collections::HashMap;
use std::fs::File;
use std::os::fd::{FromRawFd, OwnedFd};
use std::panic::{catch_unwind, AssertUnwindSafe};
use std::sync::atomic::{AtomicBool, AtomicU64, Ordering};
use std::sync::mpsc::{self, RecvTimeoutError, Sender};
use std::sync::{Arc, Mutex, OnceLock};
use std::thread::JoinHandle;
use std::time::{Duration, Instant};

use jni::objects::{
    GlobalRef, JByteArray, JClass, JFloatArray, JMethodID, JObject, JString, JValue,
};
use jni::signature::{Primitive, ReturnType};
use jni::sys::{jboolean, jfloat, jint, jlong, JNI_FALSE};
use jni::JNIEnv;
use soundshare_core::error::code::*;

use super::engine::{
    BinauralEvent, BinauralRuntime, BinauralSink, SharedTelemetry, TELEMETRY_SCALAR_COUNT,
};
use crate::jni_api::{guard, java_string};

/// `NativeBinauralEngine.BINAURAL_ABI_VERSION`.
pub const BINAURAL_ABI_VERSION: jint = 1;

const CB_EVENT_NAME: &str = "onBinauralEvent";
const CB_EVENT_SIG: &str = "(IJJLjava/lang/String;[B)V";
const CB_TELEMETRY_NAME: &str = "onTelemetry";
const CB_TELEMETRY_SIG: &str = "([F[B)V";
const TELEMETRY_INTERVAL: Duration = Duration::from_millis(33);

#[derive(Clone, Copy)]
struct CallbackMids {
    on_event: JMethodID,
    on_telemetry: JMethodID,
}

struct BinauralJniSink {
    tx: Mutex<Option<Sender<BinauralEvent>>>,
    stop: Arc<AtomicBool>,
    shared_tel: Arc<Mutex<Option<Arc<SharedTelemetry>>>>,
    thread: Mutex<Option<JoinHandle<()>>>,
}

impl BinauralSink for BinauralJniSink {
    fn emit_event(&self, event: BinauralEvent) {
        if let Some(tx) = self.tx.lock().unwrap_or_else(|p| p.into_inner()).as_ref() {
            let _ = tx.send(event);
        }
    }

    fn emit_telemetry(&self, _scalars: [f32; TELEMETRY_SCALAR_COUNT], _packed_objects: Vec<u8>) {
        // Telemetry is polled at 30 Hz from `SharedTelemetry` on `binaural-cb`.
    }
}

impl BinauralJniSink {
    fn attach_shared_telemetry(&self, st: Arc<SharedTelemetry>) {
        *self
            .shared_tel
            .lock()
            .unwrap_or_else(|p| p.into_inner()) = Some(st);
    }

    fn teardown(&self) {
        self.stop.store(true, Ordering::Release);
        drop(self.tx.lock().unwrap_or_else(|p| p.into_inner()).take());
        let t = self.thread.lock().unwrap_or_else(|p| p.into_inner()).take();
        if let Some(t) = t {
            let t0 = Instant::now();
            while !t.is_finished() && t0.elapsed() < Duration::from_millis(450) {
                std::thread::sleep(Duration::from_millis(5));
            }
            if t.is_finished() {
                let _ = t.join();
            }
        }
    }
}

fn make_jni_sink(env: &mut JNIEnv, cb: &JObject) -> Result<Arc<BinauralJniSink>, jint> {
    if cb.is_null() {
        return Err(ERR_INVALID_ARG);
    }
    let lookup = |env: &mut JNIEnv| -> jni::errors::Result<(GlobalRef, CallbackMids)> {
        let cls = env.get_object_class(cb)?;
        let on_event = env.get_method_id(&cls, CB_EVENT_NAME, CB_EVENT_SIG)?;
        let on_telemetry = env.get_method_id(&cls, CB_TELEMETRY_NAME, CB_TELEMETRY_SIG)?;
        Ok((
            env.new_global_ref(cb)?,
            CallbackMids {
                on_event,
                on_telemetry,
            },
        ))
    };
    let (gref, mids) = match lookup(env) {
        Ok(v) => v,
        Err(_) => {
            let _ = env.exception_clear();
            return Err(ERR_INVALID_ARG);
        }
    };
    let vm = env.get_java_vm().map_err(|_| ERR_INTERNAL)?;
    let (tx, rx) = mpsc::channel::<BinauralEvent>();
    let stop = Arc::new(AtomicBool::new(false));
    let stop_t = stop.clone();
    let shared_tel: Arc<Mutex<Option<Arc<SharedTelemetry>>>> = Arc::new(Mutex::new(None));
    let shared_tel_t = shared_tel.clone();

    let thread = std::thread::Builder::new()
        .name("binaural-cb".into())
        .spawn(move || {
            let r = catch_unwind(AssertUnwindSafe(|| {
                let Ok(mut env) = vm.attach_current_thread_as_daemon() else {
                    return;
                };
                let mut last_tel = Instant::now();
                let mut was_active = false;
                loop {
                    if stop_t.load(Ordering::Acquire) {
                        break;
                    }
                    let wait = TELEMETRY_INTERVAL
                        .saturating_sub(last_tel.elapsed())
                        .max(Duration::from_millis(1));
                    match rx.recv_timeout(wait) {
                        Ok(ev) => {
                            dispatch_event(&mut env, &gref, mids, ev);
                            // Drain any burst of events right away.
                            while let Ok(more) = rx.try_recv() {
                                dispatch_event(&mut env, &gref, mids, more);
                            }
                        }
                        Err(RecvTimeoutError::Timeout) => {}
                        Err(RecvTimeoutError::Disconnected) => break,
                    }

                    if last_tel.elapsed() >= TELEMETRY_INTERVAL {
                        last_tel = Instant::now();
                        let st_opt = shared_tel_t
                            .lock()
                            .unwrap_or_else(|p| p.into_inner())
                            .clone();
                        if let Some(st) = st_opt {
                            let active = st.active.load(Ordering::Acquire);
                            if active || was_active {
                                was_active = active;
                                let snap = st
                                    .latest
                                    .lock()
                                    .unwrap_or_else(|p| p.into_inner())
                                    .clone();
                                dispatch_telemetry(
                                    &mut env,
                                    &gref,
                                    mids,
                                    &snap.scalars,
                                    &snap.packed_objects,
                                );
                            }
                        }
                    }
                }
                drop(gref);
            }));
            if r.is_err() {
                log::error!("panic in binaural-cb thread");
            }
        })
        .map_err(|_| ERR_INTERNAL)?;

    Ok(Arc::new(BinauralJniSink {
        tx: Mutex::new(Some(tx)),
        stop,
        shared_tel,
        thread: Mutex::new(Some(thread)),
    }))
}

fn dispatch_event(env: &mut JNIEnv, gref: &GlobalRef, mids: CallbackMids, ev: BinauralEvent) {
    let _ = env.with_local_frame(16, |env| -> jni::errors::Result<()> {
        let s = env.new_string(&ev.text)?;
        let p = env.byte_array_from_slice(&ev.payload)?;
        // SAFETY: `mids.on_event` was resolved for `(IJJLjava/lang/String;[B)V` on `gref`'s class.
        unsafe {
            env.call_method_unchecked(
                gref.as_obj(),
                mids.on_event,
                ReturnType::Primitive(Primitive::Void),
                &[
                    JValue::Int(ev.kind).as_jni(),
                    JValue::Long(ev.a).as_jni(),
                    JValue::Long(ev.b).as_jni(),
                    JValue::from(&s).as_jni(),
                    JValue::from(&p).as_jni(),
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

fn dispatch_telemetry(
    env: &mut JNIEnv,
    gref: &GlobalRef,
    mids: CallbackMids,
    scalars: &[f32; TELEMETRY_SCALAR_COUNT],
    packed: &[u8],
) {
    let _ = env.with_local_frame(16, |env| -> jni::errors::Result<()> {
        let arr = env.new_float_array(TELEMETRY_SCALAR_COUNT as i32)?;
        env.set_float_array_region(&arr, 0, scalars)?;
        let bytes = env.byte_array_from_slice(packed)?;
        // SAFETY: `mids.on_telemetry` was resolved for `([F[B)V` on `gref`'s class.
        unsafe {
            env.call_method_unchecked(
                gref.as_obj(),
                mids.on_telemetry,
                ReturnType::Primitive(Primitive::Void),
                &[JValue::from(&arr).as_jni(), JValue::from(&bytes).as_jni()],
            )?;
        }
        Ok(())
    });
    if env.exception_check().unwrap_or(false) {
        let _ = env.exception_describe();
        let _ = env.exception_clear();
    }
}

// ------------------------------------------------------------------ handle registry

struct BinauralEntry {
    runtime: Mutex<BinauralRuntime>,
    sink: Arc<BinauralJniSink>,
    poisoned: AtomicBool,
}

fn registry() -> &'static Mutex<HashMap<u64, Arc<BinauralEntry>>> {
    static M: OnceLock<Mutex<HashMap<u64, Arc<BinauralEntry>>>> = OnceLock::new();
    M.get_or_init(|| Mutex::new(HashMap::new()))
}

/// Handles start at `1 << 41` so they never collide with Surround or FileShare (`1 << 40`).
static NEXT_HANDLE: AtomicU64 = AtomicU64::new(1 << 41);

fn get_entry(h: jlong) -> Result<Arc<BinauralEntry>, jint> {
    let id = u64::try_from(h).map_err(|_| ERR_INVALID_HANDLE)?;
    let entry = registry()
        .lock()
        .unwrap_or_else(|p| p.into_inner())
        .get(&id)
        .cloned()
        .ok_or(ERR_INVALID_HANDLE)?;
    if entry.poisoned.load(Ordering::Acquire) {
        return Err(ERR_PANIC);
    }
    Ok(entry)
}

fn binaural_guard<R>(h: jlong, on_panic: R, f: impl FnOnce() -> R) -> R {
    let completed = AtomicBool::new(false);
    let res = guard(None, None, || {
        let out = f();
        completed.store(true, Ordering::Release);
        Some(out)
    });
    match res {
        Some(v) => v,
        None => {
            if !completed.load(Ordering::Acquire) {
                if let Some(entry) = u64::try_from(h)
                    .ok()
                    .and_then(|id| registry().lock().ok()?.get(&id).cloned())
                {
                    entry.poisoned.store(true, Ordering::Release);
                }
            }
            on_panic
        }
    }
}

fn with_runtime(h: jlong, f: impl FnOnce(&BinauralRuntime) -> jint) -> jint {
    match get_entry(h) {
        Ok(entry) => {
            let rt = entry.runtime.lock().unwrap_or_else(|p| p.into_inner());
            f(&rt)
        }
        Err(code) => code,
    }
}

// ------------------------------------------------------------------ JNI entry points

#[no_mangle]
pub extern "system" fn Java_com_example_soundshare_binaural_NativeBinauralEngine_nativeGetBinauralAbiVersion(
    _env: JNIEnv,
    _cls: JClass,
) -> jint {
    BINAURAL_ABI_VERSION
}

#[no_mangle]
pub extern "system" fn Java_com_example_soundshare_binaural_NativeBinauralEngine_nativeCreate(
    mut env: JNIEnv,
    _cls: JClass,
    cb: JObject,
) -> jlong {
    guard(None, i64::from(ERR_PANIC), || {
        let sink = match make_jni_sink(&mut env, &cb) {
            Ok(s) => s,
            Err(c) => return i64::from(c),
        };
        let rt = match BinauralRuntime::new(sink.clone()) {
            Ok(r) => r,
            Err(e) => {
                sink.teardown();
                return i64::from(e.code());
            }
        };
        sink.attach_shared_telemetry(rt.shared_telemetry());
        let id = NEXT_HANDLE.fetch_add(1, Ordering::AcqRel);
        registry().lock().unwrap_or_else(|p| p.into_inner()).insert(
            id,
            Arc::new(BinauralEntry {
                runtime: Mutex::new(rt),
                sink,
                poisoned: AtomicBool::new(false),
            }),
        );
        i64::try_from(id).unwrap_or(i64::from(ERR_INTERNAL))
    })
}

#[no_mangle]
pub extern "system" fn Java_com_example_soundshare_binaural_NativeBinauralEngine_nativeDestroy(
    _env: JNIEnv,
    _cls: JClass,
    h: jlong,
) {
    guard(None, (), || {
        let Ok(id) = u64::try_from(h) else {
            return;
        };
        let removed = registry()
            .lock()
            .unwrap_or_else(|p| p.into_inner())
            .remove(&id);
        if let Some(entry) = removed {
            let _ = catch_unwind(AssertUnwindSafe(|| {
                let mut rt = entry.runtime.lock().unwrap_or_else(|p| p.into_inner());
                rt.shutdown();
            }));
            entry.sink.teardown();
        }
    });
}

#[no_mangle]
pub extern "system" fn Java_com_example_soundshare_binaural_NativeBinauralEngine_nativeLoadHrirPack(
    mut env: JNIEnv,
    _cls: JClass,
    h: jlong,
    id: JString,
    name: JString,
    wav_bytes: JByteArray,
    order_hint: jint,
) -> jint {
    binaural_guard(h, ERR_PANIC, || {
        let Some(pack_id) = java_string(&mut env, &id) else {
            return ERR_INVALID_ARG;
        };
        let pack_name = java_string(&mut env, &name).unwrap_or_else(|| pack_id.clone());
        if wav_bytes.is_null() {
            return ERR_INVALID_ARG;
        }
        let Ok(bytes) = env.convert_byte_array(&wav_bytes) else {
            let _ = env.exception_clear();
            return ERR_INVALID_ARG;
        };
        with_runtime(h, |rt| rt.load_hrir_pack(&pack_id, &pack_name, &bytes, order_hint))
    })
}

#[no_mangle]
#[allow(clippy::too_many_arguments)]
pub extern "system" fn Java_com_example_soundshare_binaural_NativeBinauralEngine_nativeSetParams(
    env: JNIEnv,
    _cls: JClass,
    h: jlong,
    mode: jint,
    map51: jint,
    bypass: jboolean,
    mute_bed: jboolean,
    headroom_db: jfloat,
    lfe_gain_db: jfloat,
    ch_gains_8: JFloatArray,
    mute_mask: jint,
    solo_idx: jint,
) -> jint {
    binaural_guard(h, ERR_PANIC, || {
        let mut gains = [0.0f32; 8];
        if !ch_gains_8.is_null() {
            let len = env.get_array_length(&ch_gains_8).unwrap_or(0).clamp(0, 8) as usize;
            if len > 0
                && env
                    .get_float_array_region(&ch_gains_8, 0, &mut gains[..len])
                    .is_err()
            {
                let _ = env.exception_clear();
                return ERR_INVALID_ARG;
            }
        }
        with_runtime(h, |rt| {
            rt.set_params(
                mode,
                map51,
                bypass != JNI_FALSE,
                mute_bed != JNI_FALSE,
                headroom_db,
                lfe_gain_db,
                gains,
                mute_mask,
                solo_idx,
            )
        })
    })
}

#[no_mangle]
pub extern "system" fn Java_com_example_soundshare_binaural_NativeBinauralEngine_nativeSetMuteBed(
    _env: JNIEnv,
    _cls: JClass,
    h: jlong,
    mute_bed: jboolean,
) -> jint {
    binaural_guard(h, ERR_PANIC, || {
        with_runtime(h, |rt| rt.set_mute_bed(mute_bed != JNI_FALSE))
    })
}

#[no_mangle]
pub extern "system" fn Java_com_example_soundshare_binaural_NativeBinauralEngine_nativeOpenMediaFd(
    mut env: JNIEnv,
    _cls: JClass,
    h: jlong,
    detached_fd: jint,
    display_name: JString,
    ext_hint: JString,
    requested_track_idx: jint,
) -> jint {
    binaural_guard(h, ERR_PANIC, || {
        if detached_fd < 0 {
            return ERR_INVALID_ARG;
        }
        // Take ownership immediately via OwnedFd so even error paths close the descriptor cleanly.
        // SAFETY: Java detached this fd (`ParcelFileDescriptor.detachFd()`) and transferred ownership.
        let owned = unsafe { OwnedFd::from_raw_fd(detached_fd) };
        let file = File::from(owned);
        let disp = java_string(&mut env, &display_name);
        let ext = java_string(&mut env, &ext_hint);
        with_runtime(h, |rt| {
            rt.open_media_file(file, disp.as_deref(), ext.as_deref(), requested_track_idx)
        })
    })
}

#[no_mangle]
pub extern "system" fn Java_com_example_soundshare_binaural_NativeBinauralEngine_nativeClearMediaSource(
    _env: JNIEnv,
    _cls: JClass,
    h: jlong,
) -> jint {
    binaural_guard(h, ERR_PANIC, || with_runtime(h, |rt| rt.clear_media_source()))
}

#[no_mangle]
pub extern "system" fn Java_com_example_soundshare_binaural_NativeBinauralEngine_nativeSetTestSource(
    _env: JNIEnv,
    _cls: JClass,
    h: jlong,
    pattern_id: jint,
    trajectory_id: jint,
    speed: jfloat,
    tone_idx: jint,
    manual_x: jfloat,
    manual_y: jfloat,
) -> jint {
    binaural_guard(h, ERR_PANIC, || {
        with_runtime(h, |rt| {
            rt.set_test_source(
                pattern_id,
                trajectory_id,
                speed,
                tone_idx,
                manual_x,
                manual_y,
            )
        })
    })
}

#[no_mangle]
pub extern "system" fn Java_com_example_soundshare_binaural_NativeBinauralEngine_nativeTriggerPing(
    _env: JNIEnv,
    _cls: JClass,
    h: jlong,
    speaker_idx: jint,
) -> jint {
    binaural_guard(h, ERR_PANIC, || {
        with_runtime(h, |rt| rt.trigger_ping(speaker_idx))
    })
}

#[no_mangle]
pub extern "system" fn Java_com_example_soundshare_binaural_NativeBinauralEngine_nativePlay(
    _env: JNIEnv,
    _cls: JClass,
    h: jlong,
) -> jint {
    binaural_guard(h, ERR_PANIC, || with_runtime(h, |rt| rt.play()))
}

#[no_mangle]
pub extern "system" fn Java_com_example_soundshare_binaural_NativeBinauralEngine_nativePause(
    _env: JNIEnv,
    _cls: JClass,
    h: jlong,
) -> jint {
    binaural_guard(h, ERR_PANIC, || with_runtime(h, |rt| rt.pause()))
}

#[no_mangle]
pub extern "system" fn Java_com_example_soundshare_binaural_NativeBinauralEngine_nativeResume(
    _env: JNIEnv,
    _cls: JClass,
    h: jlong,
) -> jint {
    binaural_guard(h, ERR_PANIC, || with_runtime(h, |rt| rt.resume()))
}

#[no_mangle]
pub extern "system" fn Java_com_example_soundshare_binaural_NativeBinauralEngine_nativeStop(
    _env: JNIEnv,
    _cls: JClass,
    h: jlong,
) -> jint {
    binaural_guard(h, ERR_PANIC, || with_runtime(h, |rt| rt.stop()))
}

#[no_mangle]
pub extern "system" fn Java_com_example_soundshare_binaural_NativeBinauralEngine_nativeSeekMs(
    _env: JNIEnv,
    _cls: JClass,
    h: jlong,
    pos_ms: jlong,
) -> jint {
    binaural_guard(h, ERR_PANIC, || with_runtime(h, |rt| rt.seek_ms(pos_ms)))
}

#[no_mangle]
pub extern "system" fn Java_com_example_soundshare_binaural_NativeBinauralEngine_nativeSetLooping(
    _env: JNIEnv,
    _cls: JClass,
    h: jlong,
    looping: jboolean,
) -> jint {
    binaural_guard(h, ERR_PANIC, || {
        with_runtime(h, |rt| rt.set_looping(looping != JNI_FALSE))
    })
}

#[no_mangle]
pub extern "system" fn Java_com_example_soundshare_binaural_NativeBinauralEngine_nativeSetAtmosDecoderPreference(
    _env: JNIEnv,
    _cls: JClass,
    h: jlong,
    pref: jint,
) -> jint {
    binaural_guard(h, ERR_PANIC, || {
        with_runtime(h, |rt| rt.set_atmos_decoder_preference(pref))
    })
}
