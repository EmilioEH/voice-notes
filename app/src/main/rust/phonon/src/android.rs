//! What Kotlin calls: `com.emilioeh.voicenotes.ai.PhononNative`.

use crate::Phonon;
use jni::JNIEnv;
use jni::objects::{JClass, JObject, JString, JValue};
use jni::sys::{jfloat, jint, jlong};
use std::cell::RefCell;
use std::panic::{AssertUnwindSafe, catch_unwind};
use std::path::Path;

thread_local! {
    static WHY: RefCell<String> = const { RefCell::new(String::new()) };
}

fn text(env: &mut JNIEnv, s: &JString) -> String {
    env.get_string(s).map(Into::into).unwrap_or_default()
}

/// Runs `f`; a failure (or a panic, which would close the app) is kept for `nativeWhy`.
fn careful<T>(f: impl FnOnce() -> Result<T, String>) -> Option<T> {
    let r = catch_unwind(AssertUnwindSafe(f)).unwrap_or_else(|p| {
        let said = p.downcast_ref::<&str>().map(|s| s.to_string()).or_else(|| p.downcast_ref::<String>().cloned());
        Err(format!("internal error: {}", said.unwrap_or_default()))
    });
    WHY.with(|w| *w.borrow_mut() = r.as_ref().err().cloned().unwrap_or_default());
    r.ok()
}

/// # Safety
/// `h` comes from `nativeOpen` and hasn't been given to `nativeFree`.
unsafe fn phonon<'a>(h: jlong) -> &'a Phonon {
    unsafe { &*(h as *const Phonon) }
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_com_emilioeh_voicenotes_ai_PhononNative_nativeOpen(mut env: JNIEnv, _: JClass, dir: JString) -> jlong {
    let dir = text(&mut env, &dir);
    careful(|| Phonon::open(Path::new(&dir))).map_or(0, |p| Box::into_raw(Box::new(p)) as jlong)
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_com_emilioeh_voicenotes_ai_PhononNative_nativeAddVoice(
    mut env: JNIEnv, _: JClass, h: jlong, name: JString, path: JString,
) -> bool {
    let (name, path) = (text(&mut env, &name), text(&mut env, &path));
    careful(|| unsafe { phonon(h) }.add_voice(&name, Path::new(&path))).is_some()
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_com_emilioeh_voicenotes_ai_PhononNative_nativeSampleRate(_: JNIEnv, _: JClass, h: jlong) -> jint {
    unsafe { phonon(h) }.sample_rate as jint
}

/// 1 when the sentence is whole, 0 when it was stopped, -1 when it failed (see `nativeWhy`).
#[unsafe(no_mangle)]
pub extern "system" fn Java_com_emilioeh_voicenotes_ai_PhononNative_nativeSpeak(
    mut env: JNIEnv, _: JClass, h: jlong, words: JString, voice: JString, pace: jfloat, temperature: jfloat, seed: jlong, listener: JObject,
) -> jint {
    let (words, voice) = (text(&mut env, &words), text(&mut env, &voice));
    let whole = careful(|| {
        unsafe { phonon(h) }.speak(&words, &voice, pace, temperature, seed as u64, &mut |piece| {
            let Ok(array) = env.new_float_array(piece.len() as i32) else { return false };
            if env.set_float_array_region(&array, 0, piece).is_err() {
                return false;
            }
            let go_on = env.call_method(&listener, "onAudio", "([F)Z", &[JValue::Object(&array)]).and_then(|v| v.z());
            // A long sentence hands over many pieces in one call: give each one's room back.
            let _ = env.delete_local_ref(array);
            go_on.unwrap_or(false)
        })
    });
    whole.map_or(-1, |w| w as jint)
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_com_emilioeh_voicenotes_ai_PhononNative_nativeStop(_: JNIEnv, _: JClass, h: jlong) {
    unsafe { phonon(h) }.stop();
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_com_emilioeh_voicenotes_ai_PhononNative_nativeWhy<'a>(env: JNIEnv<'a>, _: JClass<'a>) -> JString<'a> {
    let why = WHY.with(|w| w.borrow().clone());
    env.new_string(why).unwrap_or_default()
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_com_emilioeh_voicenotes_ai_PhononNative_nativeFree(_: JNIEnv, _: JClass, h: jlong) {
    if h != 0 {
        drop(unsafe { Box::from_raw(h as *mut Phonon) });
    }
}
