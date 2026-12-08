// NEWDAYS: the Rust -> MainService events the pos chat window needs (spec PHASE5 s14.5), parsed without Android types
// other than org.json, so the JVM tests cover them. Payloads are built in src/newdays.rs (chat, session end) and by
// upstream's connection manager (add_connection, the client JSON).
// Licence: AGPL-3.0, as the rest of this repository (newdays/MODIFICATIONS.md).
package ca.newdays.remote

import org.json.JSONException
import org.json.JSONObject

sealed class PosEvent {
    /** A session was authorized (upstream add_connection with "authorized": true). */
    data class Authorized(val id: Int, val isFileTransfer: Boolean) : PosEvent()

    /** A chat message from the supporter of session [id] (src/newdays.rs on_chat_message). */
    data class Chat(val id: Int, val text: String) : PosEvent()

    /** Session [id] ended (src/newdays.rs on_remove_connection). */
    data class Removed(val id: Int) : PosEvent()
}

object PosEvents {
    /** Rust -> Kotlin event names added by src/newdays.rs (MainService.rustSetByName). */
    const val EVT_CHAT = "newdays_chat"
    const val EVT_REMOVE_CONNECTION = "newdays_remove_connection"
    const val EVT_ADD_CONNECTION = "add_connection"

    /**
     * The events consumed by the pos hook (MainService.rustSetByName returns after it). add_connection is only
     * observed, and so is the session end: MainService's own `newdays_remove_connection` branch (wave 5.5, both
     * flavors) must still release the injected input of that session.
     */
    fun isOurs(name: String): Boolean = name == EVT_CHAT

    /**
     * Parse a rustSetByName call. Null for other names, bad JSON, a missing or negative id, an unauthorized
     * add_connection, or an empty chat text. The text is never logged.
     */
    fun parse(name: String, json: String?): PosEvent? {
        if (name != EVT_CHAT && name != EVT_REMOVE_CONNECTION && name != EVT_ADD_CONNECTION) return null
        val obj = try {
            JSONObject(json ?: return null)
        } catch (e: JSONException) {
            return null
        }
        val id = obj.optInt("id", -1)
        if (id < 0) return null
        return when (name) {
            EVT_ADD_CONNECTION ->
                if (obj.optBoolean("authorized", false)) {
                    PosEvent.Authorized(id, obj.optBoolean("is_file_transfer", false))
                } else {
                    null
                }
            EVT_CHAT -> {
                val text = obj.optString("text", "")
                if (text.isEmpty()) null else PosEvent.Chat(id, text)
            }
            else -> PosEvent.Removed(id)
        }
    }
}
