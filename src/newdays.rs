// NEWDAYS: Newdays additions to the Rust core (Android only; registered from src/lib.rs by one `// NEWDAYS` line,
// applied by newdays/apply-config.sh). Spec PHASE5 s3.3 (`src/newdays.rs`), s4.1 (forced options), s14.5 (chat).
// Licence: AGPL-3.0, as the rest of this repository (newdays/MODIFICATIONS.md).
//
// Chat: upstream delivers the supporter's in-session chat only to the Flutter UI ("chat_server_mode" event), which
// runs only while RustDesk's activity is open. The connection manager (src/flutter.rs FlutterHandler) also calls
// these two functions, so MainService gets every message and every session end and the pos build can show its own
// chat window over the POS app (ca.newdays.remote.chat). The dev flavor ignores both events.
// The message text is never logged.

use hbb_common::{config, log};
use jni::{
    objects::{JObject, JString},
    sys::{jboolean, jint, jlong, jstring, JNI_FALSE, JNI_TRUE},
    JNIEnv,
};
use std::sync::Mutex;

// Wave 5.3 (spec PHASE5 s4.3, s4.4): password and rotation grace. The grace logic is shared with `cargo test` of
// newdays/auth (std only), included here as a module instead of a crate: no change to the root Cargo.toml/Cargo.lock.
// Passwords are never logged.
#[path = "../newdays/auth/src/lib.rs"]
mod auth;

/// The previous password (as RustDesk's salted h1, never the plaintext) during a committed rotation (installed by
/// ca.newdays.remote.control through JNI).
static ROTATION_GRACE: Mutex<auth::RotationGrace> = Mutex::new(auth::RotationGrace::new());

fn now_ms() -> u64 {
    std::time::SystemTime::now()
        .duration_since(std::time::UNIX_EPOCH)
        .map(|d| d.as_millis() as u64)
        .unwrap_or(0)
}

fn grace() -> std::sync::MutexGuard<'static, auth::RotationGrace> {
    ROTATION_GRACE.lock().unwrap_or_else(|e| e.into_inner())
}

/// src/server/connection.rs `validate_password` (hook `rotation-grace`, applied by newdays/apply-config.sh): whether
/// the previous password of a committed rotation is accepted. `salt` is the connection's salt (`self.hash.salt`);
/// `verify` is the stock challenge check of an h1 (`Connection::verify_h1`, the client's hash over h1 and the
/// challenge), so the stored h1 is checked exactly like RustDesk checks its own stored password.
pub(crate) fn rotation_grace_accepts(salt: &str, verify: impl FnOnce(&[u8]) -> bool) -> bool {
    let now = now_ms();
    // The grace lock is released before logging (the temporary guard ends with this statement).
    let outcome = grace().check(now, salt, verify);
    match outcome {
        auth::GraceCheck::Accepted => {
            log::info!("newdays: login accepted with the previous password (rotation grace)");
            true
        }
        auth::GraceCheck::SaltDiffers => {
            // Fail closed, but say so (throttled: every login attempt would repeat it). Neither salt is logged.
            if SALT_WARN.lock().unwrap_or_else(|e| e.into_inner()).allow(now) {
                log::warn!(
                    "newdays: rotation grace skipped: the connection's salt differs from the one the previous password was hashed with (refused)"
                );
            }
            false
        }
        auth::GraceCheck::Inactive | auth::GraceCheck::NoMatch => false,
    }
}

/// Throttle of the "grace skipped: salt differs" warning (wave 5.4).
static SALT_WARN: Mutex<auth::LogThrottle> = Mutex::new(auth::LogThrottle::new(auth::SALT_WARN_INTERVAL_MS));

/// The core has its config directory (FFI.startServer ran). Only then may the permanent password be read or set:
/// CONFIG is loaded from APP_DIR on first access and cached for the process, so an earlier access would use the
/// wrong file.
fn core_ready() -> bool {
    // Poison-tolerant: a panic elsewhere while holding the lock must not abort the JNI caller.
    !config::APP_DIR.read().unwrap_or_else(|e| e.into_inner()).is_empty()
}

fn jbool(b: bool) -> jboolean {
    if b {
        JNI_TRUE
    } else {
        JNI_FALSE
    }
}

/// ca.newdays.remote.NewdaysNative.coreReady(): see [core_ready].
#[no_mangle]
pub unsafe extern "system" fn Java_ca_newdays_remote_NewdaysNative_coreReady(
    _env: JNIEnv,
    _this: JObject,
) -> jboolean {
    jbool(core_ready())
}

/// ca.newdays.remote.NewdaysNative.setPermanentPassword(password): the same call as the Share screen's "set permanent
/// password" (ui_interface::set_permanent_password_with_result; RustDesk stores only a salted hash). False when the
/// core has no config directory yet, the password is empty, or the core refused it.
#[no_mangle]
pub unsafe extern "system" fn Java_ca_newdays_remote_NewdaysNative_setPermanentPassword(
    env: JNIEnv,
    _this: JObject,
    password: JString,
) -> jboolean {
    let mut env = env;
    let password: String = match env.get_string(&password) {
        Ok(p) => p.into(),
        Err(_) => return JNI_FALSE,
    };
    if password.is_empty() || !core_ready() {
        return JNI_FALSE;
    }
    let ok = crate::ui_interface::set_permanent_password_with_result(password);
    log::info!("newdays: permanent password set: {}", ok);
    jbool(ok)
}

/// ca.newdays.remote.NewdaysNative.permanentPasswordMatches(password): whether the core's stored permanent password is
/// `password` (salted hash compared in constant time). Lets the app re-apply its password only when needed (a change
/// also revokes trusted-device grants). False when the core is not ready or has no usable hashed password.
#[no_mangle]
pub unsafe extern "system" fn Java_ca_newdays_remote_NewdaysNative_permanentPasswordMatches(
    env: JNIEnv,
    _this: JObject,
    password: JString,
) -> jboolean {
    let mut env = env;
    let password: String = match env.get_string(&password) {
        Ok(p) => p.into(),
        Err(_) => return JNI_FALSE,
    };
    if password.is_empty() || !core_ready() {
        return JNI_FALSE;
    }
    let (storage, salt) = config::Config::get_local_permanent_password_storage_and_salt();
    if storage.is_empty() || salt.is_empty() {
        return JNI_FALSE;
    }
    let Some(stored) = config::decode_permanent_password_h1_from_storage(&storage) else {
        return JNI_FALSE;
    };
    let mut password = password;
    let mut h1 = config::compute_permanent_password_h1(&password, &salt);
    auth::wipe_string(&mut password);
    let same = auth::constant_time_eq(&stored[..], &h1[..]);
    auth::wipe_bytes(&mut h1);
    jbool(same)
}

/// ca.newdays.remote.NewdaysNative.setRotationGrace(previous, committedAtMs): accept `previous` as well until
/// clearRotationGrace or 24 h after `committedAtMs` (wall clock, ms). Only its h1 over the effective permanent-password
/// salt (the one connections use) is kept (s4.4); the plaintext copy made here is zeroed. False when refused (empty,
/// core not ready, no salt, or the cap passed).
#[no_mangle]
pub unsafe extern "system" fn Java_ca_newdays_remote_NewdaysNative_setRotationGrace(
    env: JNIEnv,
    _this: JObject,
    previous: JString,
    committed_at_ms: jlong,
) -> jboolean {
    let mut env = env;
    let mut previous: String = match env.get_string(&previous) {
        Ok(p) => p.into(),
        Err(_) => return JNI_FALSE,
    };
    if previous.is_empty() || committed_at_ms < 0 || !core_ready() {
        auth::wipe_string(&mut previous);
        grace().clear();
        return JNI_FALSE;
    }
    let salt = config::Config::get_effective_permanent_password_salt();
    let mut h1 = config::compute_permanent_password_h1(&previous, &salt);
    auth::wipe_string(&mut previous);
    // `set` keeps a copy (zeroed when dropped) and zeroes its argument; this local copy is zeroed here.
    let result = grace().set(h1, &salt, committed_at_ms as u64, now_ms());
    auth::wipe_bytes(&mut h1);
    log::info!("newdays: rotation grace installed: {}", result.is_ok());
    jbool(result.is_ok())
}

/// ca.newdays.remote.NewdaysNative.clearRotationGrace(): the previous password is refused from now on.
#[no_mangle]
pub unsafe extern "system" fn Java_ca_newdays_remote_NewdaysNative_clearRotationGrace(
    _env: JNIEnv,
    _this: JObject,
) {
    grace().clear();
    log::info!("newdays: rotation grace cleared");
}

/// ca.newdays.remote.NewdaysNative.sessionCount(): authorized incoming connections now (every type), for getStatus
/// `sessions` (the updater does not change the password while it is > 0, PHASE4 s6.3).
#[no_mangle]
pub unsafe extern "system" fn Java_ca_newdays_remote_NewdaysNative_sessionCount(
    _env: JNIEnv,
    _this: JObject,
) -> jint {
    crate::server::AUTHED_CONNS.lock().unwrap_or_else(|e| e.into_inner()).len() as jint
}

/// JSON payload of the `newdays_chat` event, parsed by ca.newdays.remote.PosEvents (shape tested in PosEventsTest;
/// no Rust test: this module is Android-only and CI has no cargo test target for the main crate).
fn chat_payload(id: i32, text: &str) -> String {
    serde_json::json!({ "id": id, "text": text }).to_string()
}

/// JSON payload of the `newdays_remove_connection` event.
fn remove_payload(id: i32) -> String {
    serde_json::json!({ "id": id }).to_string()
}

/// A chat message from the supporter of session `id` (FlutterHandler::new_message).
pub(crate) fn on_chat_message(id: i32, text: &str) {
    let json = chat_payload(id, text);
    if let Err(e) = scrap::android::call_main_service_set_by_name("newdays_chat", Some(&json), None) {
        log::debug!("newdays_chat not delivered: {}", e);
    }
}

/// Session `id` ended (FlutterHandler::remove_connection).
pub(crate) fn on_remove_connection(id: i32) {
    let json = remove_payload(id);
    if let Err(e) =
        scrap::android::call_main_service_set_by_name("newdays_remove_connection", Some(&json), None)
    {
        log::debug!("newdays_remove_connection not delivered: {}", e);
    }
}

/// ca.newdays.remote.NewdaysNative.lockOption(key, value): put the option into OVERWRITE_SETTINGS for this process.
/// Config::get_option reads that map before any stored value, and Config::set_option refuses to store its keys.
#[no_mangle]
pub unsafe extern "system" fn Java_ca_newdays_remote_NewdaysNative_lockOption(
    env: JNIEnv,
    _this: JObject,
    key: JString,
    value: JString,
) {
    let mut env = env;
    let key: String = match env.get_string(&key) {
        Ok(k) => k.into(),
        Err(_) => return,
    };
    let value: String = match env.get_string(&value) {
        Ok(v) => v.into(),
        Err(_) => return,
    };
    if key.is_empty() {
        return;
    }
    log::info!("newdays: option locked: {}", key);
    config::OVERWRITE_SETTINGS
        .write()
        .unwrap()
        .insert(key, value);
}

/// ca.newdays.remote.NewdaysNative.sendChat(connId, text): the merchant's reply to session `connId`
/// (the same call as upstream's cm_send_chat).
#[no_mangle]
pub unsafe extern "system" fn Java_ca_newdays_remote_NewdaysNative_sendChat(
    env: JNIEnv,
    _this: JObject,
    conn_id: jint,
    text: JString,
) {
    let mut env = env;
    let text: String = match env.get_string(&text) {
        Ok(t) => t.into(),
        Err(_) => return,
    };
    if text.trim().is_empty() {
        return;
    }
    crate::ui_cm_interface::send_chat(conn_id, text);
}

/// ca.newdays.remote.NewdaysNative.getOption(key): the locked value of `key` in OVERWRITE_SETTINGS, or null when it is
/// not locked. Used to verify the locks before the server starts (fail closed). Reads only OVERWRITE_SETTINGS on
/// purpose: Config::get_option would load CONFIG2 before FFI.startServer has set the config directory. Since
/// Config::get_option reads OVERWRITE_SETTINGS first, a value found here is the value the core uses.
#[no_mangle]
pub unsafe extern "system" fn Java_ca_newdays_remote_NewdaysNative_getOption(
    env: JNIEnv,
    _this: JObject,
    key: JString,
) -> jstring {
    let mut env = env;
    let key: String = match env.get_string(&key) {
        Ok(k) => k.into(),
        Err(_) => return std::ptr::null_mut(),
    };
    let value = config::OVERWRITE_SETTINGS.read().unwrap().get(&key).cloned();
    match value {
        Some(v) => match env.new_string(v) {
            Ok(s) => s.into_raw(),
            Err(_) => std::ptr::null_mut(),
        },
        None => std::ptr::null_mut(),
    }
}

/// ca.newdays.remote.NewdaysNative.getMyId(): this device's RustDesk ID for an issue report (wave 5.9), or null.
/// Read only (`Config::get_id_or`, never `Config::get_id`, which generates and stores an ID): and only once
/// `FFI.startServer` has set APP_DIR, because the first access to CONFIG loads it from APP_DIR and caches it for the
/// process (an empty APP_DIR would load the wrong file).
#[no_mangle]
pub unsafe extern "system" fn Java_ca_newdays_remote_NewdaysNative_getMyId(
    env: JNIEnv,
    _this: JObject,
) -> jstring {
    if config::APP_DIR.read().unwrap().is_empty() {
        return std::ptr::null_mut();
    }
    let mut env = env;
    let id = config::Config::get_id_or(String::new());
    if id.is_empty() {
        return std::ptr::null_mut();
    }
    match env.new_string(id) {
        Ok(s) => s.into_raw(),
        Err(_) => std::ptr::null_mut(),
    }
}
