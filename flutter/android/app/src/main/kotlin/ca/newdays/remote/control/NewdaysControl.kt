// NEWDAYS: wiring of the updater interface and the device password (spec PHASE5 s4.3-s4.5, wave 5.3), built once per
// process: the Keystore-sealed store (files/newdays_control.json), the controller, the JNI core, the status values, and
// two threads: `newdays-control` runs every state change and getStatus one after another, `newdays-control-start` runs
// ensureRunning (it waits for MainService). Called from two `// NEWDAYS` hooks in MainService (start after
// FFI.startServer, destroy; both flavors) and from ControlProvider.
// Logs (tag NewdaysControl): method, rotationId, outcome, error codes, exception class names; never a password.
// Licence: AGPL-3.0, as the rest of this repository (newdays/MODIFICATIONS.md).
package ca.newdays.remote.control

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.SystemClock
import android.provider.Settings
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import android.util.Log
import androidx.core.content.ContextCompat
import ca.newdays.remote.CapabilityPolicy
import ca.newdays.remote.NewdaysNative
import ca.newdays.remote.PosService
import ca.newdays.remote.capture.NewdaysCapture
import ca.newdays.remote.input.NewdaysInput
import ca.newdays.remote.overlay.NewdaysOverlay
import ca.newdays.remote.report.IssueContract
import com.carriez.flutter_hbb.ACT_INIT_MEDIA_PROJECTION_AND_SERVICE
import com.carriez.flutter_hbb.BuildConfig
import com.carriez.flutter_hbb.EXT_INIT_FROM_BOOT
import com.carriez.flutter_hbb.InputService
import com.carriez.flutter_hbb.MainService
import java.io.File
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import ca.newdays.remote.control.ControlContract as C

object NewdaysControl {
    private const val TAG = "NewdaysControl"
    private const val STORE_FILE = "newdays_control.json"

    /** ensureRunning waits this long for MainService.onCreate (inside the provider's 4.5 s). */
    private const val START_WAIT_MS = 4_000L

    private val log: (String) -> Unit = { Log.i(TAG, it) }

    private fun thread(name: String): ExecutorService =
        Executors.newSingleThreadExecutor { r -> Thread(r, name).apply { isDaemon = true } }

    private val worker = thread("newdays-control")
    private val starter = thread("newdays-control-start")

    /** MainService is created and FFI.startServer ran (set by the hooks; read by serverRunning). */
    @Volatile
    private var serviceAlive = false

    private class Parts(val controller: PasswordController, val dispatcher: ControlDispatcher)

    @Volatile
    private var parts: Parts? = null

    private fun parts(context: Context): Parts =
        parts ?: synchronized(this) { parts ?: build(context.applicationContext).also { parts = it } }

    private fun build(app: Context): Parts {
        val store = ControlStore(File(app.filesDir, STORE_FILE), KeystoreSecretBox(), log, syncDir = ::syncDir)
        val controller = PasswordController(store, JniCore, { PasswordGenerator.generate() }, { System.currentTimeMillis() }, log)
        val dispatcher = ControlDispatcher(controller, Status(app)) { ensureRunning(app) }
        return Parts(controller, dispatcher)
    }

    /** MainService.onCreate, after FFI.startServer (both flavors): first-run password, re-apply, rotation grace. */
    fun onServiceStart(context: Context) {
        serviceAlive = true
        try {
            val p = parts(context)
            worker.execute { guarded("service start") { p.controller.onCoreReady() } }
        } catch (e: Exception) {
            log("control: service start failed: ${e.javaClass.simpleName}")
        }
    }

    /** MainService.onDestroy. */
    fun onServiceStop() {
        serviceAlive = false
    }

    /**
     * One provider call (the caller is already checked): runs on the right thread and waits at most
     * [ControlContract.CALL_TIMEOUT_MS]; longer = `busy` ([ControlCalls.run]: a call still queued is dropped, one already
     * running finishes; every method is idempotent).
     */
    fun call(context: Context, method: String, arg: String?): Map<String, Any?> {
        val reply = try {
            val dispatcher = parts(context).dispatcher
            val executor = if (method == C.ENSURE_RUNNING) starter else worker
            ControlCalls.run(executor, C.CALL_TIMEOUT_MS) { dispatcher.dispatch(method, arg) }
        } catch (e: Exception) { // ExecutionException (a bug or a JNI failure), RejectedExecutionException, ...
            log("control: $method failed: ${(e.cause ?: e).javaClass.simpleName}")
            Reply.error(C.ERR_BUSY)
        }
        val id = if (method in C.ROTATION_METHODS && C.isRotationId(arg)) " $arg" else ""
        log("control: $method$id -> $reply")
        return reply.toMap()
    }

    /** A refused caller (ControlProvider throws SecurityException after this). */
    fun refused(uid: Int, reason: CallerRefusal) {
        log("control: caller uid $uid refused: $reason")
    }

    private fun serverRunning(): Boolean = serviceAlive && (!BuildConfig.NEWDAYS_POS || PosService.serverAllowed)

    /**
     * ensureRunning (s4.5): start MainService without UI and wait until it runs. pos: the same start as boot
     * (PosService, no prompt). dev: upstream's start-on-boot intent (dev may then ask for the MediaProjection consent,
     * as stock). A refused background start = `start_not_allowed`.
     */
    private fun ensureRunning(app: Context): Reply {
        if (serverRunning()) return Reply.ok(C.KEY_SERVER_RUNNING to true)
        val started = if (BuildConfig.NEWDAYS_POS) PosService.ensureRunning(app) else startDev(app)
        if (!started) return Reply.error(C.ERR_START_NOT_ALLOWED)
        val deadline = SystemClock.elapsedRealtime() + START_WAIT_MS
        while (!serviceAlive && SystemClock.elapsedRealtime() < deadline) Thread.sleep(50)
        return Reply.ok(C.KEY_SERVER_RUNNING to serverRunning())
    }

    private fun startDev(app: Context): Boolean {
        val intent = Intent(app, MainService::class.java).apply {
            action = ACT_INIT_MEDIA_PROJECTION_AND_SERVICE
            putExtra(EXT_INIT_FROM_BOOT, true)
        }
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) app.startForegroundService(intent) else app.startService(intent)
            true
        } catch (e: RuntimeException) { // IllegalStateException / ForegroundServiceStartNotAllowedException
            log("control: service start refused: ${e.javaClass.simpleName}")
            false
        }
    }

    /** The core through JNI; a missing symbol (LinkageError) counts as a failure, never a crash. */
    private object JniCore : CoreAccess {
        override fun ready(): Boolean = jni(false) { NewdaysNative.coreReady() }
        override fun matches(password: String): Boolean = jni(false) { NewdaysNative.permanentPasswordMatches(password) }
        override fun setPassword(password: String): Boolean = jni(false) { NewdaysNative.setPermanentPassword(password) }
        override fun setGrace(previous: String, committedAtMs: Long): Boolean =
            jni(false) { NewdaysNative.setRotationGrace(previous, committedAtMs) }
        override fun clearGrace() = jni(Unit) { NewdaysNative.clearRotationGrace() }
    }

    private fun <T> jni(fallback: T, block: () -> T): T = try {
        block()
    } catch (e: LinkageError) { // UnsatisfiedLinkError, ExceptionInInitializerError
        log("control: JNI call missing in librustdesk.so")
        fallback
    }

    private class Status(private val app: Context) : StatusSource {
        private val pos = BuildConfig.NEWDAYS_POS

        override fun rustdeskId(): String? = jni(null) { IssueContract.rustdeskIdOrNull(NewdaysNative.getMyId()) }

        override fun serverRunning(): Boolean = NewdaysControl.serverRunning()

        override fun sessions(): Int = if (!serviceAlive) 0 else jni(0) { NewdaysNative.sessionCount() }

        override fun captureMode(): String = StatusPolicy.mode(
            sessions(),
            NewdaysCapture.mode.wire,
            CapabilityPolicy.capture(pos, granted(CapabilityPolicy.PERMISSION_CAPTURE), mirrorFailed = false).wire,
        )

        override fun inputMode(): String = StatusPolicy.mode(
            sessions(),
            NewdaysInput.mode.wire,
            CapabilityPolicy.input(pos, granted(CapabilityPolicy.PERMISSION_INJECT), injectFailed = false,
                accessibilityConnected = InputService.isOpen).wire,
        )

        override fun overlay(): String = StatusPolicy.mode(
            sessions(),
            NewdaysOverlay.mode.wire,
            StatusPolicy.overlay(
                pos,
                Build.VERSION.SDK_INT < Build.VERSION_CODES.M || Settings.canDrawOverlays(app),
                InputService.isOpen,
            ),
        )

        override fun versionCode(): Long = BuildConfig.VERSION_CODE.toLong()

        private fun granted(permission: String): Boolean =
            ContextCompat.checkSelfPermission(app, permission) == PackageManager.PERMISSION_GRANTED
    }

    private fun guarded(what: String, block: () -> Unit) {
        try {
            block()
        } catch (e: Exception) {
            log("control: $what failed: ${e.javaClass.simpleName}")
        }
    }

    /** fsync the store's directory after a rename (best effort). */
    private fun syncDir(dir: File) {
        try {
            val fd = Os.open(dir.path, OsConstants.O_RDONLY, 0)
            try {
                Os.fsync(fd)
            } finally {
                Os.close(fd)
            }
        } catch (e: ErrnoException) {
            log("control store: directory fsync failed: ${e.javaClass.simpleName}")
        }
    }
}
