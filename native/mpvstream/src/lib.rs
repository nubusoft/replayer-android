// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright the Replayer authors
//! A `replayer://` stream protocol for libmpv whose callbacks call `com.nubusoft.replayer.player.MpvStream`, so mpv reads the video
//! through the app's own Media3 DataSource (parallel ranges, size caps, expired-link recovery) instead of FFmpeg's HTTP.
//!
//! `mpv_stream_cb_add_ro` is looked up at runtime (dlopen/dlsym) in the libmpv.so the libmpv-android AAR already
//! loaded, so this crate builds without that library on the build machine and doesn't couple to its link layout.
//!
//! It also counts the dropouts of the sound (standard B678), which mpv only tells in its log.
//!
//! Threads: mpv calls open/read/seek/size/close on its own demuxer threads, and cancel from any thread. A native thread
//! is attached to the JVM on first use and detached when it exits (thread-local guard): ART aborts on a native thread
//! that exits while still attached.

use jni_sys::{
    JNI_OK, JNI_VERSION_1_6, JNIEnv, JavaVM, jclass, jint, jlong, jmethodID, jobject, jvalue,
};
use std::cell::Cell;
use std::ffi::{CStr, c_char, c_int, c_void};
use std::ptr;
use std::sync::OnceLock;
use std::sync::atomic::{AtomicI32, Ordering};
use std::time::{Duration, Instant};

// mpv/client.h and mpv/stream_cb.h (client API 2.x, mpv 0.42).
const MPV_ERROR_LOADING_FAILED: c_int = -13;
const MPV_ERROR_UNSUPPORTED: c_int = -18;
const MPV_ERROR_GENERIC: c_int = -20;

#[repr(C)]
struct StreamCbInfo {
    cookie: *mut c_void,
    read_fn: Option<unsafe extern "C" fn(*mut c_void, *mut c_char, u64) -> i64>,
    seek_fn: Option<unsafe extern "C" fn(*mut c_void, i64) -> i64>,
    size_fn: Option<unsafe extern "C" fn(*mut c_void) -> i64>,
    close_fn: Option<unsafe extern "C" fn(*mut c_void)>,
    cancel_fn: Option<unsafe extern "C" fn(*mut c_void)>,
}

type OpenFn = unsafe extern "C" fn(*mut c_void, *mut c_char, *mut StreamCbInfo) -> c_int;
type AddRoFn = unsafe extern "C" fn(*mut c_void, *const c_char, *mut c_void, OpenFn) -> c_int;

unsafe extern "C" {
    fn dlopen(filename: *const c_char, flag: c_int) -> *mut c_void;
    fn dlsym(handle: *mut c_void, symbol: *const c_char) -> *mut c_void;
}
const RTLD_NOW: c_int = 2;

struct Jvm {
    vm: *mut JavaVM,
    class: jclass,
    open: jmethodID,
    read: jmethodID,
    seek: jmethodID,
    size: jmethodID,
    close: jmethodID,
    cancel: jmethodID,
}
// SAFETY: a JavaVM pointer, a global class reference and method ids are valid on every thread.
unsafe impl Send for Jvm {}
unsafe impl Sync for Jvm {}

static JVM: OnceLock<Jvm> = OnceLock::new();

/// Detaches the thread from the JVM when it exits, if this crate attached it.
struct Attached(*mut JavaVM);
impl Drop for Attached {
    fn drop(&mut self) {
        // SAFETY: the VM outlives every thread of the process.
        unsafe { ((**self.0).v1_4.DetachCurrentThread)(self.0) };
    }
}
thread_local! {
    static ATTACHED: Cell<Option<Attached>> = const { Cell::new(None) };
}

/// This thread's JNIEnv, attaching it (as a daemon) the first time.
unsafe fn env(jvm: &Jvm) -> Option<*mut JNIEnv> {
    unsafe {
        let mut env: *mut c_void = ptr::null_mut();
        if ((**jvm.vm).v1_4.GetEnv)(jvm.vm, &mut env, JNI_VERSION_1_6) == JNI_OK {
            return Some(env as *mut JNIEnv);
        }
        if ((**jvm.vm).v1_4.AttachCurrentThreadAsDaemon)(jvm.vm, &mut env, ptr::null_mut()) != JNI_OK {
            return None;
        }
        ATTACHED.with(|a| a.set(Some(Attached(jvm.vm))));
        Some(env as *mut JNIEnv)
    }
}

/// Clears a pending Java exception; true if there was one (the Kotlin side catches its own, so this is a backstop).
unsafe fn failed(env: *mut JNIEnv) -> bool {
    unsafe {
        let f = &**env;
        if (f.v1_2.ExceptionCheck)(env) {
            (f.v1_2.ExceptionClear)(env);
            true
        } else {
            false
        }
    }
}

unsafe fn call_long(env: *mut JNIEnv, jvm: &Jvm, m: jmethodID, args: &[jvalue]) -> Option<jlong> {
    unsafe {
        let r = ((**env).v1_2.CallStaticLongMethodA)(env, jvm.class, m, args.as_ptr());
        if failed(env) { None } else { Some(r) }
    }
}

unsafe fn call_void(env: *mut JNIEnv, jvm: &Jvm, m: jmethodID, args: &[jvalue]) {
    unsafe {
        ((**env).v1_2.CallStaticVoidMethodA)(env, jvm.class, m, args.as_ptr());
        failed(env);
    }
}

/// The cookie mpv hands back to every callback is the Kotlin session id itself, not a pointer: nothing native is
/// allocated per stream, so a late cancel can never touch freed memory.
fn id(cookie: *mut c_void) -> jlong {
    cookie as usize as jlong
}

#[unsafe(no_mangle)]
pub unsafe extern "system" fn JNI_OnLoad(vm: *mut JavaVM, _reserved: *mut c_void) -> jint {
    // SAFETY: called once by the JVM on the loading thread, which has the app's class loader (FindClass from an mpv
    // thread would only see system classes, hence the lookups here).
    unsafe {
        let mut e: *mut c_void = ptr::null_mut();
        if ((**vm).v1_4.GetEnv)(vm, &mut e, JNI_VERSION_1_6) != JNI_OK {
            return -1;
        }
        let env = e as *mut JNIEnv;
        let f = &**env;
        let local = (f.v1_2.FindClass)(env, c"com/nubusoft/replayer/player/MpvStream".as_ptr());
        if local.is_null() || failed(env) {
            return -1;
        }
        let class = (f.v1_2.NewGlobalRef)(env, local) as jclass;
        (f.v1_2.DeleteLocalRef)(env, local);
        let method = |name: &CStr, sig: &CStr| (f.v1_2.GetStaticMethodID)(env, class, name.as_ptr(), sig.as_ptr());
        let jvm = Jvm {
            vm,
            class,
            open: method(c"cbOpen", c"(Ljava/lang/String;)J"),
            read: method(c"cbRead", c"(JLjava/nio/ByteBuffer;)J"),
            seek: method(c"cbSeek", c"(JJ)J"),
            size: method(c"cbSize", c"(J)J"),
            close: method(c"cbClose", c"(J)V"),
            cancel: method(c"cbCancel", c"(J)V"),
        };
        if failed(env) || [jvm.open, jvm.read, jvm.seek, jvm.size, jvm.close, jvm.cancel].iter().any(|m| m.is_null()) {
            return -1;
        }
        let _ = JVM.set(jvm);
        JNI_VERSION_1_6
    }
}

/// `MpvStream.nativeRegister(instance)`: registers `replayer://` on the mpv core behind an `MPVLib.nativeInstance`, whose
/// first word is the `mpv_handle*` (libmpv-android 1.1.0's `libplayer.so` passes exactly that to `mpv_initialize`;
/// checked by disassembly on every ABI, see MpvStream.kt). Returns mpv's result: >= 0 on success.
#[unsafe(no_mangle)]
pub unsafe extern "system" fn Java_com_nubusoft_replayer_player_MpvStream_nativeRegister(
    _env: *mut JNIEnv,
    _class: jclass,
    instance: jlong,
) -> jint {
    unsafe {
        if instance == 0 || JVM.get().is_none() {
            return MPV_ERROR_GENERIC;
        }
        let handle = *(instance as usize as *const *mut c_void);
        if handle.is_null() {
            return MPV_ERROR_GENERIC;
        }
        let lib = dlopen(c"libmpv.so".as_ptr(), RTLD_NOW);
        if lib.is_null() {
            return MPV_ERROR_GENERIC;
        }
        let sym = dlsym(lib, c"mpv_stream_cb_add_ro".as_ptr());
        if sym.is_null() {
            return MPV_ERROR_UNSUPPORTED;
        }
        let add_ro: AddRoFn = std::mem::transmute(sym);
        UNDERRUNS.store(0, Ordering::Relaxed);
        count_underruns(lib, handle);
        add_ro(handle, c"replayer".as_ptr(), ptr::null_mut(), open_fn)
    }
}

/// How many times the sound has run dry since the last `nativeRegister`: one player plays at a time.
static UNDERRUNS: AtomicI32 = AtomicI32::new(0);

#[unsafe(no_mangle)]
pub extern "system" fn Java_com_nubusoft_replayer_player_MpvStream_nativeUnderruns(_env: *mut JNIEnv, _class: jclass) -> jint {
    UNDERRUNS.load(Ordering::Relaxed)
}

#[repr(C)]
struct Event {
    event_id: c_int,
    error: c_int,
    reply_userdata: u64,
    data: *mut c_void,
}
#[repr(C)]
struct LogMessage {
    prefix: *const c_char,
    level: *const c_char,
    text: *const c_char,
    log_level: c_int,
}
#[repr(C)]
struct Property {
    name: *const c_char,
    format: c_int,
    data: *const c_int,
}
const EVENT_SHUTDOWN: c_int = 1;
const EVENT_LOG_MESSAGE: c_int = 2;
const EVENT_AUDIO_RECONFIG: c_int = 18;
const EVENT_PLAYBACK_RESTART: c_int = 21;
const EVENT_PROPERTY_CHANGE: c_int = 22;
const FORMAT_FLAG: c_int = 3;

/// What player/audio.c writes, as a warning of `cplayer`.
fn is_underrun(text: &CStr) -> bool {
    text.to_bytes().starts_with(b"Audio device underrun detected")
}

/// Whether the sound that runs dry `after` it last started is a dropout. Each start, seek, change of track and resume runs its output
/// dry within milliseconds, unheard, and isn't one: they are given the second of standard B679.
/// A resume's comes before the news that it isn't `paused` any more.
fn is_dropout(after: Option<Duration>, paused: bool) -> bool {
    !paused && after.is_some_and(|after| after > Duration::from_secs(1))
}

/// Reads mpv's warnings through a client of its own, so none reaches Android's log: libplayer.so copies there whatever its own client
/// asks for. The client is a weak one, which doesn't keep the core alive, and goes when the core says that it is closing. Without it
/// there is only no count.
unsafe fn count_underruns(lib: *mut c_void, handle: *mut c_void) {
    unsafe {
        let find = |name: &CStr| Some(dlsym(lib, name.as_ptr())).filter(|p| !p.is_null());
        let (Some(create), Some(request), Some(observe), Some(wait), Some(destroy)) = (
            find(c"mpv_create_weak_client"), find(c"mpv_request_log_messages"), find(c"mpv_observe_property"), find(c"mpv_wait_event"),
            find(c"mpv_destroy"),
        ) else { return };
        let create: unsafe extern "C" fn(*mut c_void, *const c_char) -> *mut c_void = std::mem::transmute(create);
        let request: unsafe extern "C" fn(*mut c_void, *const c_char) -> c_int = std::mem::transmute(request);
        let observe: unsafe extern "C" fn(*mut c_void, u64, *const c_char, c_int) -> c_int = std::mem::transmute(observe);
        let wait: unsafe extern "C" fn(*mut c_void, f64) -> *const Event = std::mem::transmute(wait);
        let destroy: unsafe extern "C" fn(*mut c_void) = std::mem::transmute(destroy);
        let client = create(handle, c"replayer_underruns".as_ptr());
        if client.is_null() {
            return;
        }
        request(client, c"warn".as_ptr());
        observe(client, 0, c"pause".as_ptr(), FORMAT_FLAG);
        let address = client as usize;
        let thread = std::thread::Builder::new().name("mpv underruns".into()).spawn(move || {
            let client = address as *mut c_void;
            let mut started: Option<Instant> = None;
            let mut paused = false;
            loop {
                let event = &*wait(client, -1.0);
                match event.event_id {
                    EVENT_SHUTDOWN => break,
                    EVENT_AUDIO_RECONFIG | EVENT_PLAYBACK_RESTART => started = Some(Instant::now()),
                    EVENT_PROPERTY_CHANGE => {
                        let pause = &*(event.data as *const Property);
                        paused = pause.format == FORMAT_FLAG && *pause.data != 0;
                        started = Some(Instant::now());
                    }
                    EVENT_LOG_MESSAGE => {
                        let message = &*(event.data as *const LogMessage);
                        if is_underrun(CStr::from_ptr(message.text)) && is_dropout(started.map(|at| at.elapsed()), paused) {
                            UNDERRUNS.fetch_add(1, Ordering::Relaxed);
                        }
                    }
                    _ => {}
                }
            }
            destroy(client);
        });
        if thread.is_err() {
            destroy(client);
        }
    }
}

unsafe extern "C" fn open_fn(_user: *mut c_void, uri: *mut c_char, info: *mut StreamCbInfo) -> c_int {
    unsafe {
        let Some(jvm) = JVM.get() else { return MPV_ERROR_LOADING_FAILED };
        let Some(env) = env(jvm) else { return MPV_ERROR_LOADING_FAILED };
        let f = &**env;
        let juri = (f.v1_2.NewStringUTF)(env, uri);
        if juri.is_null() || failed(env) {
            return MPV_ERROR_LOADING_FAILED;
        }
        let id = call_long(env, jvm, jvm.open, &[jvalue { l: juri as jobject }]);
        (f.v1_2.DeleteLocalRef)(env, juri);
        let Some(id) = id.filter(|&id| id >= 0) else { return MPV_ERROR_LOADING_FAILED };
        *info = StreamCbInfo {
            cookie: id as usize as *mut c_void,
            read_fn: Some(read_fn),
            seek_fn: Some(seek_fn),
            size_fn: Some(size_fn),
            close_fn: Some(close_fn),
            cancel_fn: Some(cancel_fn),
        };
        0
    }
}

/// Bytes read, 0 at the end, -1 on error.
unsafe extern "C" fn read_fn(cookie: *mut c_void, buf: *mut c_char, nbytes: u64) -> i64 {
    unsafe {
        let Some(jvm) = JVM.get() else { return -1 };
        let Some(env) = env(jvm) else { return -1 };
        let f = &**env;
        // mpv's own buffer as a direct ByteBuffer: Kotlin writes into it, no second copy here.
        let out = (f.v1_4.NewDirectByteBuffer)(env, buf as *mut c_void, nbytes.min(i32::MAX as u64) as jlong);
        if out.is_null() || failed(env) {
            return -1;
        }
        let n = call_long(env, jvm, jvm.read, &[jvalue { j: id(cookie) }, jvalue { l: out }]);
        (f.v1_2.DeleteLocalRef)(env, out);
        match n {
            Some(n) if n >= 0 && n as u64 <= nbytes => n,
            _ => -1,
        }
    }
}

unsafe extern "C" fn seek_fn(cookie: *mut c_void, offset: i64) -> i64 {
    unsafe {
        let Some(jvm) = JVM.get() else { return MPV_ERROR_GENERIC as i64 };
        let Some(env) = env(jvm) else { return MPV_ERROR_GENERIC as i64 };
        match call_long(env, jvm, jvm.seek, &[jvalue { j: id(cookie) }, jvalue { j: offset }]) {
            Some(p) if p >= 0 => p,
            _ => MPV_ERROR_GENERIC as i64,
        }
    }
}

unsafe extern "C" fn size_fn(cookie: *mut c_void) -> i64 {
    unsafe {
        let Some(jvm) = JVM.get() else { return MPV_ERROR_UNSUPPORTED as i64 };
        let Some(env) = env(jvm) else { return MPV_ERROR_UNSUPPORTED as i64 };
        match call_long(env, jvm, jvm.size, &[jvalue { j: id(cookie) }]) {
            Some(s) if s >= 0 => s,
            _ => MPV_ERROR_UNSUPPORTED as i64,
        }
    }
}

/// Called once per stream.
unsafe extern "C" fn close_fn(cookie: *mut c_void) {
    unsafe {
        let Some(jvm) = JVM.get() else { return };
        let Some(env) = env(jvm) else { return };
        call_void(env, jvm, jvm.close, &[jvalue { j: id(cookie) }]);
    }
}

/// From any thread: unblocks a read in progress (mpv is stopping or replacing the file).
unsafe extern "C" fn cancel_fn(cookie: *mut c_void) {
    unsafe {
        let Some(jvm) = JVM.get() else { return };
        let Some(env) = env(jvm) else { return };
        call_void(env, jvm, jvm.cancel, &[jvalue { j: id(cookie) }]);
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn only_the_warning_of_a_dry_output_is_counted() {
        assert!(is_underrun(c"Audio device underrun detected.\n"));
        assert!(!is_underrun(c"restarting audio after underrun\n"));
        assert!(!is_underrun(c""));
    }

    #[test]
    fn a_new_output_that_starts_dry_is_no_dropout() {
        assert!(!is_dropout(None, false));
        assert!(!is_dropout(Some(Duration::from_millis(500)), false));
        assert!(!is_dropout(Some(Duration::from_secs(30)), true));
        assert!(is_dropout(Some(Duration::from_secs(30)), false));
    }
}
