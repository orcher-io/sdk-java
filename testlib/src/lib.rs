//! The part of the core library's JNI interface that the Java loader uses, with
//! a few calls that only its tests make. The core library itself is sdk-core's.

use std::collections::{HashMap, VecDeque};
use std::future::Future;
use std::panic::AssertUnwindSafe;
use std::sync::{Arc, Condvar, LazyLock, Mutex};
use std::time::Duration;

use jni::objects::{JByteArray, JClass, JLongArray, JObjectArray};
use jni::sys::{jint, jlong};
use jni::JNIEnv;
use tokio::sync::Notify;

const OK: i64 = 0;
const ENDED: i64 = 1;
const CANCELLED: i64 = 2;
const FAILED: i64 = -1;

type Answer = (i64, Vec<u8>);

struct Shared {
    done: Mutex<VecDeque<(u64, Answer)>>,
    arrived: Condvar,
    cancels: Mutex<HashMap<u64, Arc<Notify>>>,
}

pub struct Runtime {
    tokio: tokio::runtime::Runtime,
    shared: Arc<Shared>,
}

impl Runtime {
    /// Runs `call`, and puts its answer on the queue exactly once: also when
    /// it panics, and when it is cancelled.
    fn start(&self, id: u64, call: impl Future<Output = Answer> + Send + 'static) {
        let shared = Arc::clone(&self.shared);
        let cancel = Arc::new(Notify::new());
        shared
            .cancels
            .lock()
            .unwrap()
            .insert(id, Arc::clone(&cancel));
        let call = self.tokio.spawn(call);
        let abort = call.abort_handle();
        self.tokio.spawn(async move {
            tokio::pin!(call);
            let ended = tokio::select! {
                ended = &mut call => ended,
                () = cancel.notified() => { abort.abort(); call.await }
            };
            let answer = match ended {
                Ok(answer) => answer,
                Err(e) if e.is_cancelled() => (CANCELLED, Vec::new()),
                Err(e) => (FAILED, e.to_string().into_bytes()),
            };
            shared.cancels.lock().unwrap().remove(&id);
            shared.done.lock().unwrap().push_back((id, answer));
            shared.arrived.notify_one();
        });
    }
}

/// Starts a call: 0 once it is queued, -1 for no runtime.
fn start(rt: jlong, id: jlong, call: impl Future<Output = Answer> + Send + 'static) -> jint {
    let Some(rt) = (unsafe { (rt as *const Runtime).as_ref() }) else {
        return -1;
    };
    rt.start(id as u64, call);
    0
}

fn bytes(env: &JNIEnv, array: &JByteArray) -> Vec<u8> {
    if array.is_null() {
        return Vec::new();
    }
    env.convert_byte_array(array).unwrap_or_default()
}

#[no_mangle]
pub extern "system" fn Java_io_orcher_internal_NativeCore_abiVersion(
    _env: JNIEnv,
    _class: JClass,
) -> jint {
    1
}

#[no_mangle]
pub extern "system" fn Java_io_orcher_internal_NativeCore_runtimeNew(
    _env: JNIEnv,
    _class: JClass,
    _worker_threads: jint,
) -> jlong {
    std::panic::catch_unwind(AssertUnwindSafe(|| {
        let Ok(tokio) = tokio::runtime::Builder::new_multi_thread()
            .enable_all()
            .build()
        else {
            return 0;
        };
        let shared = Arc::new(Shared {
            done: Mutex::default(),
            arrived: Condvar::new(),
            cancels: Mutex::default(),
        });
        Box::into_raw(Box::new(Runtime { tokio, shared })) as jlong
    }))
    .unwrap_or(0)
}

#[no_mangle]
pub extern "system" fn Java_io_orcher_internal_NativeCore_poll<'a>(
    env: JNIEnv<'a>,
    _class: JClass<'a>,
    rt: jlong,
    ids: JLongArray<'a>,
    statuses: JLongArray<'a>,
    handles: JLongArray<'a>,
    data: JObjectArray<'a>,
    timeout_ms: jlong,
) -> jint {
    let shared = unsafe { &(*(rt as *const Runtime)).shared };
    let cap = env.get_array_length(&ids).unwrap_or(0) as usize;
    let taken: Vec<_> = {
        let done = shared.done.lock().unwrap();
        let timeout = Duration::from_millis(timeout_ms as u64);
        let (mut done, _) = shared
            .arrived
            .wait_timeout_while(done, timeout, |d| d.is_empty())
            .unwrap();
        let n = done.len().min(cap);
        done.drain(..n).collect()
    };
    // What fails here has thrown in Java, which sees it when this returns.
    let write = |i: usize, id: u64, status: i64, bytes: &[u8]| -> jni::errors::Result<()> {
        env.set_long_array_region(&ids, i as i32, &[id as i64])?;
        env.set_long_array_region(&statuses, i as i32, &[status])?;
        env.set_long_array_region(&handles, i as i32, &[0])?;
        if !bytes.is_empty() {
            let array = env.byte_array_from_slice(bytes)?;
            env.set_object_array_element(&data, i as i32, &array)?;
            env.delete_local_ref(array)?;
        }
        Ok(())
    };
    for (i, (id, (status, bytes))) in taken.iter().enumerate() {
        if write(i, *id, *status, bytes).is_err() {
            return 0;
        }
    }
    taken.len() as jint
}

#[no_mangle]
pub extern "system" fn Java_io_orcher_internal_NativeCore_cancel(
    _env: JNIEnv,
    _class: JClass,
    rt: jlong,
    id: jlong,
) {
    let shared = unsafe { &(*(rt as *const Runtime)).shared };
    if let Some(cancel) = shared.cancels.lock().unwrap().get(&(id as u64)) {
        cancel.notify_one();
    }
}

/// The log records a test sent, which are the process's as the real ones are.
type Records = (
    tokio::sync::mpsc::UnboundedSender<Vec<u8>>,
    tokio::sync::Mutex<tokio::sync::mpsc::UnboundedReceiver<Vec<u8>>>,
);
static LOG: LazyLock<Records> = LazyLock::new(|| {
    let (send, receive) = tokio::sync::mpsc::unbounded_channel();
    (send, tokio::sync::Mutex::new(receive))
});

#[no_mangle]
pub extern "system" fn Java_io_orcher_internal_NativeCore_logNext(
    _env: JNIEnv,
    _class: JClass,
    rt: jlong,
    id: jlong,
) -> jint {
    start(rt, id, async {
        let record = LOG.1.lock().await.recv().await;
        (OK, record.unwrap_or_default())
    })
}

#[no_mangle]
pub extern "system" fn Java_io_orcher_internal_NativeCore_logLevel(
    _env: JNIEnv,
    _class: JClass,
    _level: jint,
) -> jint {
    4
}

/// Logs an encoded record.
#[no_mangle]
pub extern "system" fn Java_io_orcher_internal_TestCore_log(
    env: JNIEnv,
    _class: JClass,
    record: JByteArray,
) {
    let _ = LOG.0.send(bytes(&env, &record));
}

/// Answers with the bytes given, after `delay_ms`.
#[no_mangle]
pub extern "system" fn Java_io_orcher_internal_TestCore_echo(
    env: JNIEnv,
    _class: JClass,
    rt: jlong,
    id: jlong,
    data: JByteArray,
    delay_ms: jlong,
) -> jint {
    let bytes = bytes(&env, &data);
    start(rt, id, async move {
        if delay_ms > 0 {
            tokio::time::sleep(Duration::from_millis(delay_ms as u64)).await;
        }
        (OK, bytes)
    })
}

/// Ends as a pull does when there is no more work.
#[no_mangle]
pub extern "system" fn Java_io_orcher_internal_TestCore_ended(
    _env: JNIEnv,
    _class: JClass,
    rt: jlong,
    id: jlong,
) -> jint {
    start(rt, id, async { (ENDED, Vec::new()) })
}

/// Panics while it runs.
#[no_mangle]
pub extern "system" fn Java_io_orcher_internal_TestCore_panic(
    _env: JNIEnv,
    _class: JClass,
    rt: jlong,
    id: jlong,
) -> jint {
    start(rt, id, async { panic!("a test panic") })
}

/// Connects the real core to `url`; answers with the error's text.
#[no_mangle]
pub extern "system" fn Java_io_orcher_internal_TestCore_connect(
    env: JNIEnv,
    _class: JClass,
    rt: jlong,
    id: jlong,
    url: JByteArray,
) -> jint {
    let url = String::from_utf8_lossy(&bytes(&env, &url)).into_owned();
    start(rt, id, async move {
        let options =
            orcher_sdk_core::ConnectOptions::new(url).with_connect_timeout(Duration::from_secs(5));
        match orcher_sdk_core::Connection::connect(options).await {
            Ok(_) => (OK, Vec::new()),
            Err(e) => (FAILED, e.to_string().into_bytes()),
        }
    })
}
