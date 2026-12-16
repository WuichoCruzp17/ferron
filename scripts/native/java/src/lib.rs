#[path = "../../../../crates/engine/src/bin/worker/positional.rs"]
mod positional;
#[path = "../../session.rs"]
mod session;

use jni::JNIEnv;
use jni::objects::{JByteArray, JByteBuffer, JClass, JObject, JString, JValue};
use jni::sys::{jbyteArray, jlong};
use session::{Response, Session};
use std::panic::{AssertUnwindSafe, catch_unwind};

#[unsafe(no_mangle)]
pub extern "system" fn Java_ferron_NativeBatch_activeSessions(_: JNIEnv, _: JClass) -> jlong {
    session::active() as jlong
}

fn dispatch(
    env: &mut JNIEnv,
    bridge: &JObject,
    bytes: &[u8],
) -> Result<Vec<u8>, Box<dyn std::error::Error>> {
    let len = i32::try_from(bytes.len())?;
    // Release all local references after each batch, including on callback errors.
    env.with_local_frame(8, |env| {
        let buffer = JByteBuffer::from(
            env.call_method(
                bridge,
                "reserve",
                "(I)Ljava/nio/ByteBuffer;",
                &[JValue::Int(len)],
            )?
            .l()?,
        );
        if env.get_direct_buffer_capacity(&buffer)? < bytes.len() {
            return Err("Undersized direct buffer".into());
        }
        let destination = env.get_direct_buffer_address(&buffer)?;
        // SAFETY: reserve returns the private writable direct buffer of this invocation.
        // The local JNI reference keeps it live. No Java code can access it during this
        // copy, its capacity was checked, and the Rust source is a distinct allocation.
        unsafe { std::ptr::copy_nonoverlapping(bytes.as_ptr(), destination, bytes.len()) };
        let reply = env.call_method(bridge, "dispatch", "()[B", &[])?.l()?;
        Ok(env.convert_byte_array(JByteArray::from(reply))?)
    })
}

fn run(
    env: &mut JNIEnv,
    bridge: JObject,
    path: JString,
    config: JString,
) -> Result<jbyteArray, String> {
    let path: String = env.get_string(&path).map_err(|e| e.to_string())?.into();
    let config: String = env.get_string(&config).map_err(|e| e.to_string())?.into();
    let rows = env
        .get_field(&bridge, "rows", "Z")
        .and_then(|v| v.z())
        .map_err(|e| e.to_string())?;
    let mut session = Session::open(path.into(), &config)?;
    let columns = if rows {
        Some(
            serde_json::from_str::<ferron_engine::BatchConfig>(&config)
                .map_err(|e| e.to_string())?
                .schema
                .columns,
        )
    } else {
        None
    };
    loop {
        let next = match &columns {
            Some(cols) => {
                session.next_with(|work| serde_json::to_vec(&positional::positional(work, cols)))
            }
            None => session.next(),
        }?;
        match next {
            Response::Work(bytes) => {
                let reply = dispatch(env, &bridge, &bytes).map_err(|e| e.to_string())?;
                session.complete(&reply)?;
            }
            Response::Report(bytes) => {
                return env
                    .byte_array_from_slice(&bytes)
                    .map(|array| array.into_raw())
                    .map_err(|e| e.to_string());
            }
        }
    }
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_ferron_NativeBatch_execute(
    mut env: JNIEnv,
    bridge: JObject,
    path: JString,
    config: JString,
) -> jbyteArray {
    let result = catch_unwind(AssertUnwindSafe(|| run(&mut env, bridge, path, config)));
    let message = match result {
        Ok(Ok(report)) => return report,
        Ok(Err(message)) => message,
        Err(_) => "Native batch panic".to_string(),
    };
    // Preserve any Java exception already raised by the dispatcher.
    if matches!(env.exception_check(), Ok(false)) {
        let _ = env.throw_new("java/io/IOException", message);
    }
    std::ptr::null_mut()
}
