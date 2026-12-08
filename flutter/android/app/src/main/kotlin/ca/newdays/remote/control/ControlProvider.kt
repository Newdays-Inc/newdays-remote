// NEWDAYS: the interface exposed to the updater (spec PHASE5 s4.5, binding for PHASE4 s6.1; wave 5.3). An exported
// ContentProvider used only through ContentResolver.call(), authority ca.newdays.fleet.remote.control, protected by the
// signature permission ca.newdays.fleet.permission.REMOTE_CONTROL (declared in both flavor manifests, like the
// updater). Android enforces that android:permission when a caller acquires the provider (ContentResolver.call goes
// through acquireProvider), so an app without the permission never reaches call(). Every call then checks its caller
// again (ControlCallers: the permission once more, as defence in depth, the package allowlist, checkSignatures and the
// pinned certificate); a refused caller gets a SecurityException. The work runs in NewdaysControl. query,
// insert, update and delete do nothing.
// Licence: AGPL-3.0, as the rest of this repository (newdays/MODIFICATIONS.md).
package ca.newdays.remote.control

import android.content.ContentProvider
import android.content.ContentValues
import android.content.pm.PackageManager
import android.database.Cursor
import android.net.Uri
import android.os.Binder
import android.os.Build
import android.os.Bundle
import android.os.Process
import ca.newdays.remote.report.IssueBridge
import com.carriez.flutter_hbb.BuildConfig

class ControlProvider : ContentProvider() {
    // Nothing is loaded here: the process may have been started only for this call.
    override fun onCreate(): Boolean = true

    override fun call(method: String, arg: String?, extras: Bundle?): Bundle {
        val context = context ?: throw SecurityException("not ready")
        val uid = Binder.getCallingUid()
        val pm = context.packageManager
        val refusal = ControlCallers.check(
            hasPermission = context.checkCallingPermission(ControlContract.PERMISSION) == PackageManager.PERMISSION_GRANTED,
            packages = pm.getPackagesForUid(uid),
            allowed = ControlContract.allowedCallers(BuildConfig.CONTROL_ALLOW_HARNESS),
            signaturesMatch = { pm.checkSignatures(Process.myUid(), uid) == PackageManager.SIGNATURE_MATCH },
            pin = IssueBridge.parsePin(BuildConfig.OWN_CERT_SHA256),
            // hasSigningCertificate exists since API 28 (the D3 Pro runs 33); older = refused (fail closed).
            pinnedSigner = { pin ->
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.P &&
                    pm.hasSigningCertificate(uid, pin, PackageManager.CERT_INPUT_SHA256)
            },
        )
        if (refusal != null) {
            NewdaysControl.refused(uid, refusal)
            throw SecurityException("caller not allowed")
        }
        // The work runs as this app, not as the caller (Binder identity cleared for our own system calls).
        val token = Binder.clearCallingIdentity()
        try {
            return toBundle(NewdaysControl.call(context, method, arg))
        } finally {
            Binder.restoreCallingIdentity(token)
        }
    }

    private fun toBundle(map: Map<String, Any?>): Bundle = Bundle().apply {
        for ((k, v) in map) {
            when (ReplyTypes.kindOf(v)) {
                ReplyTypes.Kind.NULL -> putString(k, null)
                ReplyTypes.Kind.STRING -> putString(k, v as String)
                ReplyTypes.Kind.BOOLEAN -> putBoolean(k, v as Boolean)
                ReplyTypes.Kind.INT -> putInt(k, v as Int)
                ReplyTypes.Kind.LONG -> putLong(k, v as Long)
                null -> throw IllegalStateException("reply type for $k")
            }
        }
    }

    override fun query(uri: Uri, projection: Array<out String>?, selection: String?, selectionArgs: Array<out String>?, sortOrder: String?): Cursor? = null
    override fun getType(uri: Uri): String? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int = 0
}
