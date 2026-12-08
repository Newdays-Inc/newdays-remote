// NEWDAYS: pos flavor behaviour of upstream's MainService, MainActivity and BootReceiver (spec PHASE5 s7.1 headless
// start, s14.2 zero prompts, s14.5 chat). Called only from one-line `// NEWDAYS` hooks that check
// BuildConfig.NEWDAYS_POS (applied by newdays/apply-config.sh); the dev flavor never reaches this code.
// Licence: AGPL-3.0, as the rest of this repository (newdays/MODIFICATIONS.md).
package ca.newdays.remote

import android.app.Service
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import ca.newdays.remote.chat.ChatOverlay
import ca.newdays.remote.chat.ChatState
import com.carriez.flutter_hbb.ACT_INIT_MEDIA_PROJECTION_AND_SERVICE
import com.carriez.flutter_hbb.KEY_APP_DIR_CONFIG_PATH
import com.carriez.flutter_hbb.KEY_SHARED_PREFERENCES
import com.carriez.flutter_hbb.MainActivity
import com.carriez.flutter_hbb.MainService
import com.carriez.flutter_hbb.RdClipboardManager
import ffi.FFI
import io.flutter.util.PathUtils

object PosService {
    private const val TAG = "NewdaysPos"

    /**
     * True once every forced option read back with its forced value (onServiceCreate). False: the server is not
     * started (MainService's FFI.startServer line is guarded by this) and the service stops (fail closed, s4.1).
     */
    @Volatile
    var serverAllowed = false
        private set

    private val main = Handler(Looper.getMainLooper())

    // Confined to the main thread.
    private val chat = ChatState()
    private var overlay: ChatOverlay? = null

    // False after MainService.onDestroy: late events posted to the main thread must not open a window.
    private var alive = false

    /**
     * Start MainService headless (no UI, no consent). Used when the app opens (MainActivity.onCreate) and on the start
     * broadcasts (BootReceiver). Starting a foreground service from these is allowed: the activity is in front, and
     * BOOT_COMPLETED / MY_PACKAGE_REPLACED are exempt from the background-start limits.
     * Also the updater's `ensureRunning` (wave 5.3, ca.newdays.remote.control.NewdaysControl): false = Android refused
     * the start (`start_not_allowed`).
     */
    fun ensureRunning(context: Context): Boolean {
        ensureConfigDir(context)
        val intent = Intent(context, MainService::class.java).apply { action = ACT_INIT_MEDIA_PROJECTION_AND_SERVICE }
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
            true
        } catch (e: RuntimeException) {
            // IllegalStateException / ForegroundServiceStartNotAllowedException: nothing to show, log only.
            Log.w(TAG, "service start refused: ${e.javaClass.simpleName}")
            false
        }
    }

    /** BootReceiver (pos): start on the actions of [PosPolicy.START_ACTIONS]; no toast, no permission checks. */
    fun onBroadcast(context: Context, action: String?) {
        if (PosPolicy.shouldStartOn(action)) ensureRunning(context)
    }

    /**
     * MainService.onCreate, right after FFI.init and before FFI.startServer reads the config dir: lock the pos options
     * (s4.1), make sure the config dir is set when the Flutter UI never ran (boot, update), and give the core a clipboard
     * manager without the UI (Q6 clipboard on).
     */
    fun onServiceCreate(service: Service) {
        alive = true // MainService.onCreate runs on the main thread.
        serverAllowed = try {
            for ((key, value) in PosPolicy.FORCED_OPTIONS) NewdaysNative.lockOption(key, value)
            PosPolicy.locksHold { key -> NewdaysNative.getOption(key) }
        } catch (e: LinkageError) { // UnsatisfiedLinkError, ExceptionInInitializerError
            Log.e(TAG, "lockOption/getOption missing in librustdesk.so")
            false
        }
        if (!serverAllowed) Log.e(TAG, "forced options did not hold: server not started (fail closed)")
        ensureConfigDir(service)
        ensureClipboard(service)
    }

    /**
     * MainService.onStartCommand (pos): start the rendezvous service and return. Never requests the MediaProjection
     * consent (P2); capture is the SUNMI mirror when granted, else `none` (wave 5.5, ca.newdays.remote.capture).
     * START_STICKY: Android restarts the service if it is killed
     * (newdays/DEVIATIONS.md). When the forced options did not hold, the service stops instead (no server).
     */
    fun onStartCommand(service: Service): Int {
        if (!serverAllowed) {
            service.stopSelf()
            return Service.START_NOT_STICKY
        }
        FFI.startService()
        return Service.START_STICKY
    }

    /** MainService.onDestroy (pos): remove the chat window (a window must not outlive its service) and forget sessions. */
    fun onServiceDestroy() {
        alive = false
        overlay?.hide()
        overlay = null
        chat.clear()
    }

    /**
     * MainService.rustSetByName (pos), called on a Rust thread. Returns true when the event is ours and fully handled;
     * stock events (add_connection, ...) are only observed and return false, so the stock handler still runs.
     */
    fun onRustSetByName(service: Service, name: String, arg1: String): Boolean {
        val event = PosEvents.parse(name, arg1)
        when (event) {
            is PosEvent.Authorized -> main.post { chat.onAuthorized(event.id, event.isFileTransfer) }
            is PosEvent.Chat -> main.post {
                if (alive && chat.onIncoming(event.id, event.text)) overlayFor(service).show(chat.messages)
            }
            is PosEvent.Removed -> main.post {
                if (chat.onRemoved(event.id)) overlay?.hide() else overlay?.update(chat.messages)
            }
            null -> {}
        }
        // Chat is consumed (bad payloads included); add_connection, the session end and the rest go on to MainService's
        // own handler (the session end: its wave 5.5 branch releases that session's injected input).
        return PosEvents.isOurs(name)
    }

    private fun overlayFor(context: Context): ChatOverlay =
        overlay ?: ChatOverlay(context) { text ->
            // Main thread (window callbacks).
            val target = chat.onReply(text) ?: return@ChatOverlay
            try {
                NewdaysNative.sendChat(target, text.trim())
            } catch (e: LinkageError) { // UnsatisfiedLinkError, ExceptionInInitializerError
                Log.e(TAG, "sendChat missing in librustdesk.so")
            }
            overlay?.update(chat.messages)
        }.also { overlay = it }

    /** The core needs a clipboard manager without the UI (Q6 clipboard on); the UI creates the same one if it opens. */
    private fun ensureClipboard(context: Context) {
        if (MainActivity.rdClipboardManager != null) return
        val manager = RdClipboardManager(context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager)
        MainActivity.newdaysSetClipboardManager(manager)
        FFI.setClipboardManager(manager)
    }

    /**
     * The Rust core keeps its config in the directory the Flutter UI reports (KEY_APP_DIR_CONFIG_PATH, written by
     * upstream's syncAndroidServiceAppDirConfigPath). The pos UI does not start the core in Dart, and after a boot or an
     * update the UI may never have run, so write the same directory path_provider reports
     * (getApplicationDocumentsDirectory = PathUtils.getDataDirectory) when it is missing.
     */
    private fun ensureConfigDir(context: Context) {
        val prefs = context.getSharedPreferences(KEY_SHARED_PREFERENCES, Context.MODE_PRIVATE)
        if (prefs.getString(KEY_APP_DIR_CONFIG_PATH, "").isNullOrEmpty()) {
            prefs.edit().putString(KEY_APP_DIR_CONFIG_PATH, PathUtils.getDataDirectory(context.applicationContext)).commit()
        }
    }
}
