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
    sys::{jint, jstring},
    JNIEnv,
};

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
