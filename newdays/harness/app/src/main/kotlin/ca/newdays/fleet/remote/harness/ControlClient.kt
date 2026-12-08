// NEWDAYS: the harness's client of the Newdays Support app's ControlProvider (spec PHASE5 s4.5; wave 5.3), standing in
// for the updater's RemoteControlClient (PHASE4 wave 4.9) on the dev build: checklist rows 6 (rotation), 7 (refused
// callers, with a build that does not allow the harness or another key), 17 (ensureRunning) and 23 (session through
// commit and finish). A dev test tool: replies are shown on its screen (the password too, so a tester can connect
// with it); nothing is logged.
// Licence: AGPL-3.0, as the rest of this repository.
package ca.newdays.fleet.remote.harness

import android.content.Context
import android.net.Uri
import android.os.Bundle

class ControlClient(private val context: Context) {
    companion object {
        const val AUTHORITY = "ca.newdays.fleet.remote.control"
        val URI: Uri = Uri.parse("content://$AUTHORITY")
        val METHODS = listOf(
            "getStatus", "ensureRunning", "getPassword",
            "prepareRotation", "commitRotation", "finishRotation", "abortRotation",
        )
        val ROTATION_METHODS = setOf("prepareRotation", "commitRotation", "finishRotation", "abortRotation")
    }

    /** One call; the reply Bundle as text (every key, sorted), or the exception class and message. Blocking. */
    fun call(method: String, arg: String?): String = try {
        val reply: Bundle? = context.contentResolver.call(URI, method, arg, null)
        if (reply == null) "null reply" else format(reply)
    } catch (e: Exception) { // SecurityException (refused caller), IllegalArgumentException (provider missing), ...
        "${e.javaClass.simpleName}: ${e.message}"
    }

    private fun format(b: Bundle): String =
        b.keySet().sorted().joinToString("\n") { k -> "$k = ${@Suppress("DEPRECATION") b.get(k)}" }
}
