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

    // Wave 5.3 (spec s4.3, s4.4; ca.newdays.remote.control). Passwords cross this boundary only as arguments; neither
    // side logs them.

    /** True once FFI.startServer set the core's config dir: only then may the permanent password be read or set. */
    external fun coreReady(): Boolean

    /** Set RustDesk's permanent password (stored as a salted hash). False: core not ready, empty, or refused. */
    external fun setPermanentPassword(password: String): Boolean

    /** Whether the core's stored permanent password is [password] (constant-time hash compare). */
    external fun permanentPasswordMatches(password: String): Boolean

    /** Accept [previous] too until [clearRotationGrace] or 24 h after [committedAtMs] (wall clock). False: refused. */
    external fun setRotationGrace(previous: String, committedAtMs: Long): Boolean

    /** The previous password is refused from now on. */
    external fun clearRotationGrace()

    /** Authorized incoming connections now (getStatus `sessions`). */
    external fun sessionCount(): Int
}
