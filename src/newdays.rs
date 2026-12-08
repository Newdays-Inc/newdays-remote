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
    sys::jint,
    JNIEnv,
};

/// A chat message from the supporter of session `id` (FlutterHandler::new_message).
pub(crate) fn on_chat_message(id: i32, text: &str) {
    let json = serde_json::json!({ "id": id, "text": text }).to_string();
    if let Err(e) = scrap::android::call_main_service_set_by_name("newdays_chat", Some(&json), None) {
        log::debug!("newdays_chat not delivered: {}", e);
    }
}

/// Session `id` ended (FlutterHandler::remove_connection).
pub(crate) fn on_remove_connection(id: i32) {
    let json = serde_json::json!({ "id": id }).to_string();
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
