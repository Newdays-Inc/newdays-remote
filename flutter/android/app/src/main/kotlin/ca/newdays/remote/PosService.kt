// NEWDAYS: pos flavor behaviour of upstream's MainService, MainActivity and BootReceiver (spec PHASE5 s7.1 headless
// start, s14.2 zero prompts, s14.5 chat). Called only from one-line `// NEWDAYS` hooks that check
// BuildConfig.NEWDAYS_POS (applied by newdays/apply-config.sh); the dev flavor never reaches this code.
// Licence: AGPL-3.0, as the rest of this repository (newdays/MODIFICATIONS.md).
package ca.newdays.remote

import android.app.Service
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
import ffi.FFI
import io.flutter.util.PathUtils
import org.json.JSONException
import org.json.JSONObject

object PosService {
    private const val TAG = "NewdaysPos"

    // Rust -> Kotlin event names added by src/newdays.rs (MainService.rustSetByName).
    const val EVT_CHAT = "newdays_chat"
    const val EVT_REMOVE_CONNECTION = "newdays_remove_connection"

    private val main = Handler(Looper.getMainLooper())

    // Confined to the main thread.
    private val chat = ChatState()
    private var overlay: ChatOverlay? = null

    /**
     * Start MainService headless (no UI, no consent). Used when the app opens (MainActivity.onCreate) and on the start
     * broadcasts (BootReceiver). Starting a foreground service from these is allowed: the activity is in front, and
     * BOOT_COMPLETED / MY_PACKAGE_REPLACED are exempt from the background-start limits.
     */
    fun ensureRunning(context: Context) {
        ensureConfigDir(context)
        val intent = Intent(context, MainService::class.java).apply { action = ACT_INIT_MEDIA_PROJECTION_AND_SERVICE }
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        } catch (e: RuntimeException) {
            // IllegalStateException / ForegroundServiceStartNotAllowedException: nothing to show, log only.
            Log.w(TAG, "service start refused: ${e.javaClass.simpleName}")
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
        for ((key, value) in PosPolicy.FORCED_OPTIONS) NewdaysNative.lockOption(key, value)
        ensureConfigDir(service)
        MainActivity.newdaysEnsureClipboard(service)
    }

    /**
     * MainService.onStartCommand (pos): start the rendezvous service and return. Never requests the MediaProjection
     * consent (P2); capture stays `none` until wave 5.5. START_STICKY: Android restarts the service if it is killed.
     */
    fun onStartCommand(): Int {
        FFI.startService()
        return Service.START_STICKY
    }

    /**
     * MainService.rustSetByName (pos), called on a Rust thread. Returns true when the event is ours and fully handled;
     * stock events (add_connection, ...) are only observed and return false, so the stock handler still runs.
     */
    fun onRustSetByName(service: Service, name: String, arg1: String): Boolean {
        when (name) {
            "add_connection" -> {
                val json = parse(arg1) ?: return false
                val id = json.optInt("id", -1)
                if (id >= 0 && json.optBoolean("authorized", false)) {
                    val fileTransfer = json.optBoolean("is_file_transfer", false)
                    main.post { chat.onAuthorized(id, fileTransfer) }
                }
                return false
            }
            EVT_CHAT -> {
                val json = parse(arg1) ?: return true
                val id = json.optInt("id", -1)
                val text = json.optString("text", "")
                main.post {
                    if (chat.onIncoming(id, text)) overlayFor(service).show(chat.messages)
                }
                return true
            }
            EVT_REMOVE_CONNECTION -> {
                val json = parse(arg1) ?: return true
                val id = json.optInt("id", -1)
                main.post {
                    if (chat.onRemoved(id)) {
                        overlay?.hide()
                    } else {
                        overlay?.update(chat.messages)
                    }
                }
                return true
            }
        }
        return false
    }

    private fun overlayFor(context: Context): ChatOverlay =
        overlay ?: ChatOverlay(context) { text ->
            // Main thread (window callbacks).
            val target = chat.onReply(text) ?: return@ChatOverlay
            try {
                NewdaysNative.sendChat(target, text.trim())
            } catch (e: UnsatisfiedLinkError) {
                Log.e(TAG, "sendChat missing in librustdesk.so")
            }
            overlay?.update(chat.messages)
        }.also { overlay = it }

    private fun parse(s: String): JSONObject? = try {
        JSONObject(s)
    } catch (e: JSONException) {
        Log.w(TAG, "bad event payload (not logged)")
        null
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
