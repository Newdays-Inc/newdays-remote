// NEWDAYS: the names of the updater interface (spec PHASE5 s4.5, binding for PHASE4 s6.1/6.3; wave 5.3). Pure
// Kotlin: authority, permission, methods, reply fields, error codes, the rotationId format, the allowed callers.
// Licence: AGPL-3.0, as the rest of this repository (newdays/MODIFICATIONS.md).
package ca.newdays.remote.control

object ControlContract {
    const val AUTHORITY = "ca.newdays.fleet.remote.control"
    const val PERMISSION = "ca.newdays.fleet.permission.REMOTE_CONTROL"
    const val API_VERSION = 1

    // Methods (s4.5 table).
    const val GET_STATUS = "getStatus"
    const val ENSURE_RUNNING = "ensureRunning"
    const val GET_PASSWORD = "getPassword"
    const val PREPARE_ROTATION = "prepareRotation"
    const val COMMIT_ROTATION = "commitRotation"
    const val FINISH_ROTATION = "finishRotation"
    const val ABORT_ROTATION = "abortRotation"

    val METHODS: Set<String> = setOf(
        GET_STATUS, ENSURE_RUNNING, GET_PASSWORD, PREPARE_ROTATION, COMMIT_ROTATION, FINISH_ROTATION, ABORT_ROTATION,
    )

    /** The methods whose `arg` is a rotationId. */
    val ROTATION_METHODS: Set<String> = setOf(PREPARE_ROTATION, COMMIT_ROTATION, FINISH_ROTATION, ABORT_ROTATION)

    // Every reply.
    const val KEY_API_VERSION = "apiVersion"
    const val KEY_OK = "ok"
    const val KEY_ERROR = "error"

    // Reply fields.
    const val KEY_RUSTDESK_ID = "rustdeskId"
    const val KEY_PASSWORD_READY = "passwordReady"
    const val KEY_SERVER_RUNNING = "serverRunning"
    const val KEY_SESSIONS = "sessions"
    const val KEY_CAPTURE_MODE = "captureMode"
    const val KEY_INPUT_MODE = "inputMode"
    const val KEY_OVERLAY = "overlay"
    const val KEY_ROTATION_ID = "rotationId"
    const val KEY_ROTATION_PHASE = "rotationPhase"
    const val KEY_VERSION_CODE = "versionCode"
    const val KEY_PASSWORD = "password"
    const val KEY_COMMITTED_AT_MS = "committedAtMs"

    // rotationPhase values.
    const val PHASE_PREPARED = "prepared"
    const val PHASE_COMMITTED = "committed"

    // overlay values.
    const val OVERLAY_ACCESSIBILITY = "accessibility_overlay"
    const val OVERLAY_APP = "app_overlay"
    const val OVERLAY_NONE = "none"

    // Error codes (s4.5; PHASE4 s6.1 lists the same set).
    const val ERR_BUSY = "busy"
    const val ERR_START_NOT_ALLOWED = "start_not_allowed"
    const val ERR_NOT_READY = "not_ready"
    const val ERR_BAD_ARGUMENT = "bad_argument"
    const val ERR_ROTATION_IN_PROGRESS = "rotation_in_progress"
    const val ERR_NO_PENDING = "no_pending"
    const val ERR_ROTATION_MISMATCH = "rotation_mismatch"
    const val ERR_APPLY_FAILED = "apply_failed"
    const val ERR_ALREADY_COMMITTED = "already_committed"

    /** The provider answers within 5 s (s4.5); it waits this long for the work, then answers `busy`. */
    const val CALL_TIMEOUT_MS = 4_500L

    // Callers (s4.5 "Defence in depth"): the updater; the dev flavor also the test harness.
    const val UPDATER_PACKAGE = "ca.newdays.fleet.updater"
    const val HARNESS_PACKAGE = "ca.newdays.fleet.remote.harness"

    fun allowedCallers(allowHarness: Boolean): Set<String> =
        if (allowHarness) setOf(UPDATER_PACKAGE, HARNESS_PACKAGE) else setOf(UPDATER_PACKAGE)

    private val ROTATION_ID = Regex("[A-Za-z0-9-]{1,64}")

    /** `\A[A-Za-z0-9-]{1,64}\z` (s9.2, PHASE4 F1), full-string match. */
    fun isRotationId(s: String?): Boolean = s != null && ROTATION_ID.matches(s)
}
