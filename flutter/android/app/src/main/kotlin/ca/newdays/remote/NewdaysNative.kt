// NEWDAYS: JNI entry points into librustdesk.so for the pos flavor; implemented in src/newdays.rs.
// Licence: AGPL-3.0, as the rest of this repository (newdays/MODIFICATIONS.md).
package ca.newdays.remote

object NewdaysNative {
    init {
        // Same library as upstream's ffi.FFI; loading it twice in one class loader is a no-op.
        System.loadLibrary("rustdesk")
    }

    /** Lock an option for this process (Rust OVERWRITE_SETTINGS): read before any stored value, cannot be saved. */
    external fun lockOption(key: String, value: String)

    /** The locked value of [key] (Rust OVERWRITE_SETTINGS), null when not locked: read back before the server starts. */
    external fun getOption(key: String): String?

    /** Send a chat message to the session [connId] (upstream ui_cm_interface::send_chat). */
    external fun sendChat(connId: Int, text: String)

    /**
     * This device's RustDesk ID (upstream main_get_my_id, read only: never generates one), or null while the core has
     * no config dir yet (FFI.startServer not run) or no ID. Used for the issue report (wave 5.9, spec s14.4 step 1).
     */
    external fun getMyId(): String?
}
