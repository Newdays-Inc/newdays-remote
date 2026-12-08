// NEWDAYS: the updater interface's methods and their argument checks (spec PHASE5 s4.5), and the caller check done
// inside call() (s4.5 "Defence in depth"). Pure Kotlin, JVM-tested (ControlDispatcherTest, ControlCallersTest); the
// Android side (Binder, PackageManager, threads, Bundle) is ControlProvider / NewdaysControl.
// Licence: AGPL-3.0, as the rest of this repository (newdays/MODIFICATIONS.md).
package ca.newdays.remote.control

import ca.newdays.remote.CapabilityPolicy
import ca.newdays.remote.control.ControlContract as C
import java.util.concurrent.ExecutorService
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

/** The non-password parts of getStatus (the app: NewdaysControl; fakes in tests). */
interface StatusSource {
    fun rustdeskId(): String?
    fun serverRunning(): Boolean
    fun sessions(): Int
    fun captureMode(): String
    fun inputMode(): String
    fun overlay(): String
    fun versionCode(): Long
}

class ControlDispatcher(
    private val controller: PasswordController,
    private val status: StatusSource,
    /** ensureRunning (the app starts MainService and waits for it; see NewdaysControl). */
    private val ensureRunning: () -> Reply,
) {
    /**
     * One call. `arg` is ignored by getStatus, ensureRunning and getPassword (s4.5: "-"); the rotation methods need a
     * valid rotationId, else `bad_argument`. An unknown method is `bad_argument` too.
     */
    fun dispatch(method: String?, arg: String?): Reply {
        if (method in C.ROTATION_METHODS && !C.isRotationId(arg)) return Reply.error(C.ERR_BAD_ARGUMENT)
        val id = arg.orEmpty()
        return when (method) {
            C.GET_STATUS -> getStatus()
            C.ENSURE_RUNNING -> ensureRunning()
            C.GET_PASSWORD -> controller.getPassword()
            C.PREPARE_ROTATION -> controller.prepare(id)
            C.COMMIT_ROTATION -> controller.commit(id)
            C.FINISH_ROTATION -> controller.finish(id)
            C.ABORT_ROTATION -> controller.abort(id)
            else -> Reply.error(C.ERR_BAD_ARGUMENT)
        }
    }

    private fun getStatus(): Reply {
        val p = controller.status() ?: return Reply.error(C.ERR_BUSY)
        return Reply.ok(
            C.KEY_RUSTDESK_ID to status.rustdeskId(),
            C.KEY_PASSWORD_READY to p.passwordReady,
            C.KEY_SERVER_RUNNING to status.serverRunning(),
            C.KEY_SESSIONS to status.sessions(),
            C.KEY_CAPTURE_MODE to status.captureMode(),
            C.KEY_INPUT_MODE to status.inputMode(),
            C.KEY_OVERLAY to status.overlay(),
            C.KEY_ROTATION_ID to p.rotationId,
            C.KEY_ROTATION_PHASE to p.rotationPhase,
            C.KEY_VERSION_CODE to status.versionCode(),
        )
    }
}

/** Why a caller was refused (logged with the uid only; the caller just gets a SecurityException). */
enum class CallerRefusal { NO_PERMISSION, PACKAGE_NOT_ALLOWED, SIGNATURE_MISMATCH, NO_PIN, WRONG_SIGNER }

object ControlCallers {
    /**
     * The caller check inside call(), every call, in this order (first failure wins; null = allowed):
     *  1. it holds the signature permission REMOTE_CONTROL (ContentProvider.call() is not covered by the provider's
     *     android:permission, so it is checked here: Context.checkCallingPermission);
     *  2. its uid's packages (PackageManager.getPackagesForUid) include an allowed caller (the updater; dev also the
     *     harness);
     *  3. PackageManager.checkSignatures(myUid, callingUid) == SIGNATURE_MATCH (s4.5);
     *  4. and it is signed with the pinned certificate: hasSigningCertificate(callingUid, OWN_CERT_SHA256,
     *     CERT_INPUT_SHA256), the PHASE4 s6.5 rule (checkSignatures alone passes for two apps signed by the same wrong
     *     key). An empty or malformed pin refuses every caller (fail closed, s5).
     * [signaturesMatch] and [pinnedSigner] are only called when the steps before passed.
     */
    fun check(
        hasPermission: Boolean,
        packages: Array<String>?,
        allowed: Set<String>,
        signaturesMatch: () -> Boolean,
        pin: ByteArray?,
        pinnedSigner: (ByteArray) -> Boolean,
    ): CallerRefusal? = when {
        !hasPermission -> CallerRefusal.NO_PERMISSION
        packages == null || packages.none { it in allowed } -> CallerRefusal.PACKAGE_NOT_ALLOWED
        !signaturesMatch() -> CallerRefusal.SIGNATURE_MISMATCH
        pin == null -> CallerRefusal.NO_PIN
        !pinnedSigner(pin) -> CallerRefusal.WRONG_SIGNER
        else -> null
    }
}

/** getStatus' capture, input and overlay values (s4.5), from the wave 5.5 state and the grants. Pure. */
object StatusPolicy {
    /** While a session runs: the path in use ([current]); otherwise the path the next session would take. */
    fun mode(sessions: Int, current: String, predicted: String): String = if (sessions > 0) current else predicted

    /**
     * The overlay the next session would use: the wave 5.4 choice, CapabilityPolicy.overlay (spec s6.2): in dev the
     * accessibility service's overlay when it is connected, else a TYPE_APPLICATION_OVERLAY window when "display over
     * other apps" is granted (SUNMI Alert Window in pos), else none. During a session getStatus reports the one in use.
     */
    fun overlay(pos: Boolean, canDrawOverlays: Boolean, accessibilityConnected: Boolean): String =
        CapabilityPolicy.overlay(pos, accessibilityConnected, canDrawOverlays).wire
}

/** The 5 s answer budget of s4.5 (JVM-tested in ControlDispatcherTest). */
object ControlCalls {
    /**
     * Runs [task] on [executor] and waits at most [timeoutMs]. On timeout: `busy`, and the task is cancelled without
     * interrupting, so a call still queued behind a slow one never runs after its caller was told `busy` (it retries);
     * a call already running finishes (every method is idempotent). Other failures are thrown to the caller.
     */
    fun run(executor: ExecutorService, timeoutMs: Long, task: () -> Reply): Reply {
        val future = executor.submit<Reply> { task() }
        return try {
            future.get(timeoutMs, TimeUnit.MILLISECONDS)
        } catch (e: TimeoutException) {
            future.cancel(false)
            Reply.error(C.ERR_BUSY)
        }
    }
}

/** How a reply value goes into the Bundle (ControlProvider.toBundle; JVM-tested). null = not allowed in a reply. */
object ReplyTypes {
    enum class Kind { NULL, STRING, BOOLEAN, INT, LONG }

    fun kindOf(v: Any?): Kind? = when (v) {
        null -> Kind.NULL
        is String -> Kind.STRING
        is Boolean -> Kind.BOOLEAN
        is Int -> Kind.INT
        is Long -> Kind.LONG
        else -> null
    }
}
