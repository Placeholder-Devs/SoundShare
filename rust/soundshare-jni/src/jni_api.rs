//! JNI ABI (SPEC §16): `com.example.soundshare.surround.NativeSurroundEngine`.
//!
//! Every `extern "system"` body runs inside `std::panic::catch_unwind` (§16.7): a panic returns
//! `ERR_PANIC` (-4 / -4L / null / nothing), poisons the handle and is logged. All callbacks are
//! delivered from one daemon thread named `ss51-cb`; Java exceptions thrown by a callback are
//! described and cleared, so the JVM never sees a pending exception from native code.

use std::panic::{catch_unwind, AssertUnwindSafe};
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::mpsc::{self, Sender};
use std::sync::{Arc, Mutex};
use std::thread::JoinHandle;
use std::time::{Duration, Instant};

use jni::objects::{
    GlobalRef, JByteBuffer, JClass, JLongArray, JMethodID, JObject, JShortArray, JString, JValue,
};
use jni::signature::{Primitive, ReturnType};
use jni::sys::{jboolean, jint, jlong, jstring, JNI_FALSE, JNI_TRUE};
use jni::JNIEnv;
use soundshare_core::audio::Mode;
use soundshare_core::error::code::*;
use soundshare_core::limits::CAL_MAX_SAMPLES;

use crate::events::{Event, EventSink};
use crate::host::HostConfig;
use crate::host_io::HostEngine;
use crate::peer::PeerEngine;
use crate::registry::{self, Engine, Entry, Teardown};

/// `NativeSurroundEngine.SURROUND_ABI_VERSION`.
pub const SURROUND_ABI_VERSION: jint = 1;

const CB_DESCRIPTORS: [(&str, &str); 8] = [
    ("onStateChanged", "(II)V"),
    (
        "onDiscovered",
        "(Ljava/lang/String;Ljava/lang/String;IZLjava/lang/String;)V",
    ),
    ("onRoleChanged", "(II)V"),
    ("onRoster", "([I[I[Ljava/lang/String;)V"),
    ("onPairingCode", "(Ljava/lang/String;)V"),
    ("onPeerEvent", "(IIILjava/lang/String;)V"),
    ("onCalibrationArm", "(IJI[I[J)V"),
    ("onCalibrationResult", "(III)V"),
];

fn init_logging() {
    #[cfg(target_os = "android")]
    {
        static ONCE: std::sync::Once = std::sync::Once::new();
        ONCE.call_once(|| {
            android_logger::init_once(
                android_logger::Config::default()
                    .with_max_level(log::LevelFilter::Info)
                    .with_tag("SoundShare51"),
            );
        });
    }
}

/// Runs `f` behind `catch_unwind`; on panic poisons `h` (if any) and returns `on_panic`.
pub(crate) fn guard<R>(h: Option<jlong>, on_panic: R, f: impl FnOnce() -> R) -> R {
    init_logging();
    match catch_unwind(AssertUnwindSafe(f)) {
        Ok(r) => r,
        Err(_) => {
            if let Some(h) = h.and_then(|v| u64::try_from(v).ok()) {
                registry::poison(h);
            }
            log::error!("Rust panic caught at the JNI boundary");
            on_panic
        }
    }
}

fn entry(h: jlong) -> Result<Arc<Entry>, jint> {
    let id = u64::try_from(h).map_err(|_| ERR_INVALID_HANDLE)?;
    let e = registry::get(id).ok_or(ERR_INVALID_HANDLE)?;
    if e.poisoned.load(Ordering::Acquire) {
        return Err(ERR_PANIC);
    }
    Ok(e)
}

fn with_peer(h: jlong, f: impl FnOnce(&PeerEngine) -> jint) -> jint {
    match entry(h) {
        Ok(e) => match &e.engine {
            Engine::Peer(p) => f(p),
            Engine::Host(_) => ERR_INVALID_STATE,
        },
        Err(c) => c,
    }
}

fn with_host(h: jlong, f: impl FnOnce(&HostEngine) -> jint) -> jint {
    match entry(h) {
        Ok(e) => match &e.engine {
            Engine::Host(x) => f(x),
            Engine::Peer(_) => ERR_INVALID_STATE,
        },
        Err(c) => c,
    }
}

pub(crate) fn java_string(env: &mut JNIEnv, s: &JString) -> Option<String> {
    if s.is_null() {
        return None;
    }
    let r = env.get_string(s).ok().map(String::from);
    if r.is_none() {
        let _ = env.exception_clear();
    }
    r
}

pub(crate) fn net_handle(v: jlong) -> u64 {
    // android.net.Network.getNetworkHandle() is an opaque non-negative long; 0 = unbound.
    u64::try_from(v).unwrap_or(0)
}

// ------------------------------------------------------------------ callback thread (ss51-cb)

#[derive(Clone, Copy)]
struct Mids([JMethodID; 8]);

struct JniSink {
    tx: Mutex<Option<Sender<Event>>>,
    thread: Mutex<Option<JoinHandle<()>>>,
}

impl EventSink for JniSink {
    fn emit(&self, ev: Event) {
        if let Some(tx) = self.tx.lock().unwrap_or_else(|p| p.into_inner()).as_ref() {
            let _ = tx.send(ev);
        }
    }
}

impl Teardown for JniSink {
    fn teardown(&self) {
        // Dropping the sender ends the thread after it delivered what is queued.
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

fn make_sink(env: &mut JNIEnv, cb: &JObject) -> Result<Arc<JniSink>, jint> {
    if cb.is_null() {
        return Err(ERR_INVALID_ARG);
    }
    let lookup = |env: &mut JNIEnv| -> jni::errors::Result<(GlobalRef, Mids)> {
        let cls = env.get_object_class(cb)?;
        let mut ids = Vec::with_capacity(8);
        for (name, sig) in CB_DESCRIPTORS {
            ids.push(env.get_method_id(&cls, name, sig)?);
        }
        let arr: [JMethodID; 8] = ids
            .try_into()
            .map_err(|_| jni::errors::Error::JavaException)?;
        Ok((env.new_global_ref(cb)?, Mids(arr)))
    };
    let (gref, mids) = match lookup(env) {
        Ok(v) => v,
        Err(_) => {
            let _ = env.exception_clear();
            return Err(ERR_INVALID_ARG);
        }
    };
    let vm = env.get_java_vm().map_err(|_| ERR_INTERNAL)?;
    let (tx, rx) = mpsc::channel::<Event>();
    let thread = std::thread::Builder::new()
        .name("ss51-cb".into())
        .spawn(move || {
            let r = catch_unwind(AssertUnwindSafe(|| {
                let Ok(mut env) = vm.attach_current_thread_as_daemon() else {
                    return;
                };
                while let Ok(ev) = rx.recv() {
                    let _ = env.with_local_frame(16, |env| -> jni::errors::Result<()> {
                        dispatch(env, gref.as_obj(), mids, ev)
                    });
                    if env.exception_check().unwrap_or(false) {
                        let _ = env.exception_describe();
                        let _ = env.exception_clear();
                    }
                }
                drop(gref);
            }));
            if r.is_err() {
                log::error!("panic in the ss51-cb thread");
            }
        })
        .map_err(|_| ERR_INTERNAL)?;
    Ok(Arc::new(JniSink {
        tx: Mutex::new(Some(tx)),
        thread: Mutex::new(Some(thread)),
    }))
}

fn dispatch(env: &mut JNIEnv, obj: &JObject, m: Mids, ev: Event) -> jni::errors::Result<()> {
    let void = || ReturnType::Primitive(Primitive::Void);
    let [m_state, m_disc, m_role, m_roster, m_code, m_peer, m_arm, m_res] = m.0;
    let i = |v: i32| JValue::Int(v).as_jni();
    // SAFETY (all calls below): method IDs were looked up on this object's class with the exact
    // §16.3 descriptors, and the argument lists match those descriptors.
    unsafe {
        match ev {
            Event::StateChanged { state, error } => {
                env.call_method_unchecked(obj, m_state, void(), &[i(state), i(error)])?;
            }
            Event::Discovered {
                reply_ip,
                advertised_ip,
                session_id,
                pairing,
                name,
            } => {
                let a = env.new_string(reply_ip)?;
                let b = env.new_string(advertised_ip)?;
                let n = env.new_string(name)?;
                let z: jboolean = if pairing { JNI_TRUE } else { JNI_FALSE };
                env.call_method_unchecked(
                    obj,
                    m_disc,
                    void(),
                    &[
                        JValue::from(&a).as_jni(),
                        JValue::from(&b).as_jni(),
                        i(session_id),
                        JValue::Bool(z).as_jni(),
                        JValue::from(&n).as_jni(),
                    ],
                )?;
            }
            Event::RoleChanged {
                role,
                role_offset_us,
            } => {
                env.call_method_unchecked(obj, m_role, void(), &[i(role), i(role_offset_us)])?;
            }
            Event::Roster {
                peer_ids,
                roles,
                names,
            } => {
                let n = peer_ids.len().min(roles.len()).min(names.len()).min(6);
                let ids = env.new_int_array(n as i32)?;
                env.set_int_array_region(&ids, 0, peer_ids.get(..n).unwrap_or(&[]))?;
                let rs = env.new_int_array(n as i32)?;
                env.set_int_array_region(&rs, 0, roles.get(..n).unwrap_or(&[]))?;
                let ns = env.new_object_array(n as i32, "java/lang/String", JObject::null())?;
                for (k, s) in names.iter().take(n).enumerate() {
                    let js = env.new_string(s)?;
                    env.set_object_array_element(&ns, k as i32, &js)?;
                    env.delete_local_ref(js)?;
                }
                env.call_method_unchecked(
                    obj,
                    m_roster,
                    void(),
                    &[
                        JValue::from(&ids).as_jni(),
                        JValue::from(&rs).as_jni(),
                        JValue::from(&ns).as_jni(),
                    ],
                )?;
            }
            Event::PairingCode(code) => {
                let c = env.new_string(code)?;
                env.call_method_unchecked(obj, m_code, void(), &[JValue::from(&c).as_jni()])?;
            }
            Event::PeerEvent {
                peer_id,
                event,
                role,
                name,
            } => {
                let n = env.new_string(name)?;
                env.call_method_unchecked(
                    obj,
                    m_peer,
                    void(),
                    &[i(peer_id), i(event), i(role), JValue::from(&n).as_jni()],
                )?;
            }
            Event::CalibrationArm {
                cal_id,
                capture_start_mono_ns,
                duration_ms,
                roles,
                chirp_mono_ns,
            } => {
                let n = roles.len().min(chirp_mono_ns.len()).min(6);
                let rs = env.new_int_array(n as i32)?;
                env.set_int_array_region(&rs, 0, roles.get(..n).unwrap_or(&[]))?;
                let ts = env.new_long_array(n as i32)?;
                env.set_long_array_region(&ts, 0, chirp_mono_ns.get(..n).unwrap_or(&[]))?;
                env.call_method_unchecked(
                    obj,
                    m_arm,
                    void(),
                    &[
                        i(cal_id),
                        JValue::Long(capture_start_mono_ns).as_jni(),
                        i(duration_ms),
                        JValue::from(&rs).as_jni(),
                        JValue::from(&ts).as_jni(),
                    ],
                )?;
            }
            Event::CalibrationResult {
                cal_id,
                role_offset_us,
                status,
            } => {
                env.call_method_unchecked(
                    obj,
                    m_res,
                    void(),
                    &[i(cal_id), i(role_offset_us), i(status)],
                )?;
            }
        }
    }
    Ok(())
}

fn register(engine: Engine, sink: Arc<JniSink>) -> jlong {
    let id = registry::insert(Entry {
        engine,
        poisoned: AtomicBool::new(false),
        teardown: Some(sink),
    });
    i64::try_from(id).unwrap_or(i64::from(ERR_INTERNAL))
}

// ------------------------------------------------------------------ exports (§16.2)

#[no_mangle]
pub extern "system" fn Java_com_example_soundshare_surround_NativeSurroundEngine_nativeGetAbiVersion(
    _env: JNIEnv,
    _cls: JClass,
) -> jint {
    guard(None, ERR_PANIC, || SURROUND_ABI_VERSION)
}

#[no_mangle]
pub extern "system" fn Java_com_example_soundshare_surround_NativeSurroundEngine_nativeGetBuildInfo(
    env: JNIEnv,
    _cls: JClass,
) -> jstring {
    guard(None, std::ptr::null_mut(), || {
        let s = format!(
            "soundshare-jni {} proto {}",
            env!("CARGO_PKG_VERSION"),
            soundshare_core::limits::PROTO_VER
        );
        match env.new_string(s) {
            Ok(j) => j.into_raw(),
            Err(_) => {
                let _ = env.exception_clear();
                std::ptr::null_mut()
            }
        }
    })
}

#[no_mangle]
pub extern "system" fn Java_com_example_soundshare_surround_NativeSurroundEngine_nativeCreatePeer(
    mut env: JNIEnv,
    _cls: JClass,
    device_name: JString,
    caps: jint,
    cb: JObject,
) -> jlong {
    guard(None, i64::from(ERR_PANIC), || {
        let name = java_string(&mut env, &device_name).unwrap_or_default();
        let sink = match make_sink(&mut env, &cb) {
            Ok(s) => s,
            Err(c) => return i64::from(c),
        };
        match PeerEngine::new(&name, caps, sink.clone()) {
            Ok(p) => register(Engine::Peer(p), sink),
            Err(c) => {
                sink.teardown();
                i64::from(c)
            }
        }
    })
}

#[no_mangle]
pub extern "system" fn Java_com_example_soundshare_surround_NativeSurroundEngine_nativeCreateHost(
    mut env: JNIEnv,
    _cls: JClass,
    host_name: JString,
    mode: jint,
    flags: jint,
    cb: JObject,
) -> jlong {
    guard(None, i64::from(ERR_PANIC), || {
        let name = java_string(&mut env, &host_name).unwrap_or_default();
        let Some(mode) = u8::try_from(mode).ok().and_then(Mode::from_u8) else {
            return i64::from(ERR_INVALID_ARG);
        };
        if flags & !0b11 != 0 {
            return i64::from(ERR_INVALID_ARG);
        }
        let cfg = HostConfig {
            name,
            mode,
            bass_mgmt: flags & 1 != 0,
            upmix: flags & 2 != 0,
        };
        let sink = match make_sink(&mut env, &cb) {
            Ok(s) => s,
            Err(c) => return i64::from(c),
        };
        match HostEngine::new(cfg, sink.clone()) {
            Ok(h) => register(Engine::Host(h), sink),
            Err(c) => {
                sink.teardown();
                i64::from(c)
            }
        }
    })
}

#[no_mangle]
pub extern "system" fn Java_com_example_soundshare_surround_NativeSurroundEngine_nativeDestroy(
    _env: JNIEnv,
    _cls: JClass,
    h: jlong,
) {
    guard(Some(h), (), || {
        // Valid even on a poisoned handle; unknown handles are ignored (double destroy).
        if let Some(e) = u64::try_from(h).ok().and_then(registry::remove) {
            e.shutdown();
        }
    })
}

#[no_mangle]
pub extern "system" fn Java_com_example_soundshare_surround_NativeSurroundEngine_nativeStartDiscovery(
    _env: JNIEnv,
    _cls: JClass,
    h: jlong,
    net: jlong,
    timeout_ms: jint,
) -> jint {
    guard(Some(h), ERR_PANIC, || {
        with_peer(h, |p| p.start_discovery(net_handle(net), timeout_ms))
    })
}

#[no_mangle]
pub extern "system" fn Java_com_example_soundshare_surround_NativeSurroundEngine_nativeStopDiscovery(
    _env: JNIEnv,
    _cls: JClass,
    h: jlong,
) -> jint {
    guard(Some(h), ERR_PANIC, || {
        with_peer(h, PeerEngine::stop_discovery)
    })
}

#[no_mangle]
pub extern "system" fn Java_com_example_soundshare_surround_NativeSurroundEngine_nativeConnect(
    mut env: JNIEnv,
    _cls: JClass,
    h: jlong,
    host_ipv4: JString,
    code6: JString,
    net: jlong,
) -> jint {
    guard(Some(h), ERR_PANIC, || {
        let Some(ip) = java_string(&mut env, &host_ipv4) else {
            return ERR_INVALID_ARG;
        };
        // The code is only held in RAM by the engine and never logged (§5.1).
        let Some(code) = java_string(&mut env, &code6) else {
            return ERR_INVALID_ARG;
        };
        with_peer(h, |p| p.connect(ip.trim(), &code, net_handle(net)))
    })
}

#[no_mangle]
pub extern "system" fn Java_com_example_soundshare_surround_NativeSurroundEngine_nativeDisconnect(
    _env: JNIEnv,
    _cls: JClass,
    h: jlong,
) -> jint {
    guard(Some(h), ERR_PANIC, || with_peer(h, PeerEngine::disconnect))
}

#[no_mangle]
pub extern "system" fn Java_com_example_soundshare_surround_NativeSurroundEngine_nativeRequestRole(
    _env: JNIEnv,
    _cls: JClass,
    h: jlong,
    role: jint,
) -> jint {
    guard(Some(h), ERR_PANIC, || {
        with_peer(h, |p| p.request_role(role))
    })
}

#[no_mangle]
pub extern "system" fn Java_com_example_soundshare_surround_NativeSurroundEngine_nativeSetOffsets(
    _env: JNIEnv,
    _cls: JClass,
    h: jlong,
    nudge_us: jint,
    device_latency_us: jint,
) -> jint {
    guard(Some(h), ERR_PANIC, || {
        with_peer(h, |p| p.set_offsets(nudge_us, device_latency_us))
    })
}

#[no_mangle]
pub extern "system" fn Java_com_example_soundshare_surround_NativeSurroundEngine_nativeGetTelemetry(
    env: JNIEnv,
    _cls: JClass,
    h: jlong,
    out16: JLongArray,
) -> jint {
    guard(Some(h), ERR_PANIC, || {
        if out16.is_null() || env.get_array_length(&out16).ok() != Some(16) {
            let _ = env.exception_clear();
            return ERR_INVALID_ARG;
        }
        let e = match entry(h) {
            Ok(e) => e,
            Err(c) => return c,
        };
        let mut buf = [0i64; 16];
        match &e.engine {
            Engine::Peer(p) => p.telemetry(&mut buf),
            Engine::Host(x) => x.core().telemetry(&mut buf),
        }
        match env.set_long_array_region(&out16, 0, &buf) {
            Ok(()) => OK,
            Err(_) => {
                let _ = env.exception_clear();
                ERR_INTERNAL
            }
        }
    })
}

#[no_mangle]
pub extern "system" fn Java_com_example_soundshare_surround_NativeSurroundEngine_nativeRequestCalibration(
    _env: JNIEnv,
    _cls: JClass,
    h: jlong,
) -> jint {
    guard(Some(h), ERR_PANIC, || {
        with_peer(h, PeerEngine::request_calibration)
    })
}

#[no_mangle]
pub extern "system" fn Java_com_example_soundshare_surround_NativeSurroundEngine_nativeSubmitCalibrationCapture(
    env: JNIEnv,
    _cls: JClass,
    h: jlong,
    cal_id: jint,
    pcm: JShortArray,
    first_sample_mono_ns: jlong,
) -> jint {
    guard(Some(h), ERR_PANIC, || {
        // A null array is treated as empty, so the engine still aborts the armed calibration.
        let len = if pcm.is_null() {
            0
        } else {
            match env.get_array_length(&pcm) {
                Ok(n) => usize::try_from(n).unwrap_or(0),
                Err(_) => {
                    let _ = env.exception_clear();
                    return ERR_INVALID_ARG;
                }
            }
        };
        // Bounded copy: at most one sample over the 240 000 cap, so oversize is still detected
        // (and reported by the engine) without an unbounded allocation.
        let n = len.min(CAL_MAX_SAMPLES + 1);
        let mut buf = vec![0i16; n];
        if n > 0 && env.get_short_array_region(&pcm, 0, &mut buf).is_err() {
            let _ = env.exception_clear();
            return ERR_INVALID_ARG;
        }
        with_peer(h, move |p| {
            p.submit_calibration(cal_id, buf, first_sample_mono_ns)
        })
    })
}

#[no_mangle]
pub extern "system" fn Java_com_example_soundshare_surround_NativeSurroundEngine_nativeHostStart(
    _env: JNIEnv,
    _cls: JClass,
    h: jlong,
    net: jlong,
) -> jint {
    guard(Some(h), ERR_PANIC, || {
        with_host(h, |x| x.start(net_handle(net)))
    })
}

#[no_mangle]
pub extern "system" fn Java_com_example_soundshare_surround_NativeSurroundEngine_nativeHostStop(
    _env: JNIEnv,
    _cls: JClass,
    h: jlong,
) -> jint {
    guard(Some(h), ERR_PANIC, || with_host(h, HostEngine::stop))
}

#[no_mangle]
pub extern "system" fn Java_com_example_soundshare_surround_NativeSurroundEngine_nativeHostSetSourceFile(
    _env: JNIEnv,
    _cls: JClass,
    h: jlong,
    detached_fd: jint,
    atmos: jboolean,
) -> jint {
    guard(Some(h), ERR_PANIC, || {
        // Ownership of the fd is taken first, so it is closed on every error path.
        let Some(file) = crate::sys::file_from_detached_fd(detached_fd) else {
            return ERR_INVALID_ARG;
        };
        let atmos = atmos != 0;
        with_host(h, move |x| x.core().set_source_file(file, atmos))
    })
}

#[no_mangle]
pub extern "system" fn Java_com_example_soundshare_surround_NativeSurroundEngine_nativeHostSetPaused(
    _env: JNIEnv,
    _cls: JClass,
    h: jlong,
    paused: jboolean,
) -> jint {
    guard(Some(h), ERR_PANIC, || {
        with_host(h, |x| x.core().set_paused(paused != 0))
    })
}

/// Fills `out[0..3]` with `[paused 0/1, position_ms, duration_ms (0 = unknown)]`. No file
/// playing → `ERR_INVALID_STATE` and `out` untouched.
#[no_mangle]
pub extern "system" fn Java_com_example_soundshare_surround_NativeSurroundEngine_nativeHostGetPlayback(
    env: JNIEnv,
    _cls: JClass,
    h: jlong,
    out: JLongArray,
) -> jint {
    guard(Some(h), ERR_PANIC, || {
        if out.is_null() || !env.get_array_length(&out).is_ok_and(|n| n >= 3) {
            let _ = env.exception_clear();
            return ERR_INVALID_ARG;
        }
        let e = match entry(h) {
            Ok(e) => e,
            Err(c) => return c,
        };
        let Engine::Host(x) = &e.engine else {
            return ERR_INVALID_STATE;
        };
        let Some((paused, pos_ms, dur_ms)) = x.core().playback() else {
            return ERR_INVALID_STATE;
        };
        let clamp = |v: u64| i64::try_from(v).unwrap_or(i64::MAX);
        let vals = [i64::from(paused), clamp(pos_ms), clamp(dur_ms)];
        match env.set_long_array_region(&out, 0, &vals) {
            Ok(()) => OK,
            Err(_) => {
                let _ = env.exception_clear();
                ERR_INTERNAL
            }
        }
    })
}

#[no_mangle]
pub extern "system" fn Java_com_example_soundshare_surround_NativeSurroundEngine_nativeHostSubmitPcm(
    env: JNIEnv,
    _cls: JClass,
    h: jlong,
    direct: JByteBuffer,
    frames: jint,
    channels: jint,
    capture_mono_ns: jlong,
) -> jint {
    guard(Some(h), ERR_PANIC, || {
        let (Ok(frames), Ok(channels)) = (usize::try_from(frames), usize::try_from(channels))
        else {
            return ERR_INVALID_ARG;
        };
        if !(channels == 2 || channels == 6) || frames == 0 || frames > 4800 || direct.is_null() {
            return ERR_INVALID_ARG;
        }
        let (Ok(ptr), Ok(cap)) = (
            env.get_direct_buffer_address(&direct),
            env.get_direct_buffer_capacity(&direct),
        ) else {
            let _ = env.exception_clear();
            return ERR_INVALID_ARG;
        };
        let need = frames * channels * 2;
        if ptr.is_null() || cap < need {
            return ERR_INVALID_ARG;
        }
        // SAFETY: a direct ByteBuffer of at least `need` bytes; Java does not free it during
        // this call. Read-only, byte-wise (no alignment requirement).
        let bytes = unsafe { std::slice::from_raw_parts(ptr as *const u8, need) };
        let pcm: Vec<i16> = bytes
            .chunks_exact(2)
            .map(|b| i16::from_le_bytes([b[0], b[1]]))
            .collect();
        with_host(h, |x| {
            x.core().submit_pcm(&pcm, frames, channels, capture_mono_ns)
        })
    })
}

#[no_mangle]
pub extern "system" fn Java_com_example_soundshare_surround_NativeSurroundEngine_nativeHostRotateCode(
    _env: JNIEnv,
    _cls: JClass,
    h: jlong,
) -> jint {
    guard(Some(h), ERR_PANIC, || {
        with_host(h, |x| x.core().rotate_code())
    })
}

#[no_mangle]
pub extern "system" fn Java_com_example_soundshare_surround_NativeSurroundEngine_nativeHostStartCalibration(
    _env: JNIEnv,
    _cls: JClass,
    h: jlong,
    calibrator_peer_id: jint,
) -> jint {
    guard(Some(h), ERR_PANIC, || {
        if !(1..=6).contains(&calibrator_peer_id) {
            return ERR_INVALID_ARG;
        }
        with_host(h, |x| x.core().start_calibration(calibrator_peer_id as u8))
    })
}

#[no_mangle]
pub extern "system" fn Java_com_example_soundshare_surround_NativeSurroundEngine_nativeHostKick(
    _env: JNIEnv,
    _cls: JClass,
    h: jlong,
    peer_id: jint,
) -> jint {
    guard(Some(h), ERR_PANIC, || {
        let Ok(id) = u8::try_from(peer_id) else {
            return ERR_INVALID_ARG;
        };
        with_host(h, |x| x.core().kick(id))
    })
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn guard_catches_panics_and_poisons() {
        let id = registry::insert(Entry {
            engine: Engine::Peer(
                PeerEngine::new("x", 0, Arc::new(crate::events::NullSink))
                    .unwrap_or_else(|_| panic!("peer")),
            ),
            poisoned: AtomicBool::new(false),
            teardown: None,
        });
        let h = id as jlong;
        let r: jint = guard(Some(h), ERR_PANIC, || panic!("boom"));
        assert_eq!(r, ERR_PANIC);
        assert_eq!(entry(h).err(), Some(ERR_PANIC));
        let l: jlong = guard(None, i64::from(ERR_PANIC), || panic!("boom"));
        assert_eq!(l, -4);
        let p: jstring = guard(None, std::ptr::null_mut(), || panic!("boom"));
        assert!(p.is_null());
        guard(Some(h), (), || panic!("boom"));
        assert_eq!(entry(-1).err(), Some(ERR_INVALID_HANDLE));
        assert_eq!(entry(0).err(), Some(ERR_INVALID_HANDLE));
        assert_eq!(with_host(h, |_| OK), ERR_PANIC);
        if let Some(e) = registry::remove(id) {
            e.shutdown();
        }
    }

    /// FAIL-1 (rev 13a): the Rust path behind `nativeSetOffsets` with `i32::MIN` / `i32::MAX`
    /// for each argument returns ERR_INVALID_ARG through the JNI guard: no panic, the handle
    /// is not poisoned, nothing changes and the engine stays usable.
    #[test]
    fn set_offsets_extremes_never_panic_or_poison() {
        let id = registry::insert(Entry {
            engine: Engine::Peer(
                PeerEngine::new("x", 0x3f, Arc::new(crate::events::NullSink))
                    .unwrap_or_else(|_| panic!("peer")),
            ),
            poisoned: AtomicBool::new(false),
            teardown: None,
        });
        let h = id as jlong;
        let call =
            |n: i32, d: i32| guard(Some(h), ERR_PANIC, || with_peer(h, |p| p.set_offsets(n, d)));
        assert_eq!(call(1_500, 3_000), OK);
        let snapshot = || match &registry::get(id).unwrap_or_else(|| panic!("entry")).engine {
            Engine::Peer(p) => p.offsets(),
            Engine::Host(_) => panic!("peer expected"),
        };
        let before = snapshot();
        for v in [i32::MIN, i32::MAX] {
            assert_eq!(call(v, 0), ERR_INVALID_ARG, "nudge {v}");
            assert_eq!(call(0, v), ERR_INVALID_ARG, "device latency {v}");
            assert_eq!(call(v, v), ERR_INVALID_ARG, "both {v}");
            assert!(entry(h).is_ok(), "handle not poisoned");
            assert_eq!(snapshot(), before, "nothing changed");
        }
        assert_eq!(call(-50_000, 200_000), OK, "engine still usable");
        if let Some(e) = registry::remove(id) {
            e.shutdown();
        }
    }

    #[test]
    fn descriptors_match_spec_16_3() {
        assert_eq!(CB_DESCRIPTORS.len(), 8);
        assert_eq!(CB_DESCRIPTORS[6], ("onCalibrationArm", "(IJI[I[J)V"));
        assert_eq!(SURROUND_ABI_VERSION, 1);
    }
}
