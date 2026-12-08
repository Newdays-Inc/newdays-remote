// NEWDAYS: Newdays Support app (pos flavor) rules. Pure Kotlin, no Android types, unit-tested on the JVM.
// Spec: PHASE5 s4.1 (forced options), s7.1 (notification), s14.2 (every prompt removed).
// Licence: AGPL-3.0, as the rest of this repository (newdays/MODIFICATIONS.md).
package ca.newdays.remote

object PosPolicy {
    /** App name, notification title and chat window title (spec s14.3, s7.1, s14.5). */
    const val APP_NAME = "Newdays Support"

    /** Foreground notification channel: minimum importance, silent, no badge (s7.1). */
    const val NOTIFICATION_CHANNEL_ID = "newdays_support"

    /** Same id as upstream's DEFAULT_NOTIFY_ID, so any stock update of the service notice replaces ours. */
    const val NOTIFICATION_ID = 1

    /**
     * Options locked at runtime in the pos build (Rust `OVERWRITE_SETTINGS`, read before any stored value; stored
     * values cannot replace them). Keys and values verified in the pinned 1.5.3 source:
     * libs/hbb_common/src/password_security.rs (approve-mode, verification-method) and libs/base/src/config/keys.rs.
     */
    val FORCED_OPTIONS: List<Pair<String, String>> = listOf(
        // P8: password only, never the accept-connection prompt.
        "approve-mode" to "password",
        // s4.1: permanent password only (the temporary one is never shown on a pos device).
        "verification-method" to "use-permanent-password",
        // P5, Q6: no file transfer, so the folder picker is unreachable.
        "enable-file-transfer" to "N",
        // Q6: clipboard on.
        "enable-clipboard" to "Y",
        // P11: no audio.
        "enable-audio" to "N",
        // s4.1: no direct IP access.
        "direct-server" to "N",
        // For wave 5.5 (input through INJECT_EVENTS, never the accessibility service in pos): pinned now so a stored
        // option cannot switch remote input off once 5.5 lands. No effect in 5.2 (no input path yet).
        "enable-keyboard" to "Y",
    )

    /** Broadcasts that start the service (s14.2: boot with SUNMI Default Startup, and after an update). */
    val START_ACTIONS: Set<String> = setOf(
        "android.intent.action.BOOT_COMPLETED",
        "android.intent.action.QUICKBOOT_POWERON",
        "android.intent.action.MY_PACKAGE_REPLACED",
    )

    fun shouldStartOn(action: String?): Boolean = action != null && action in START_ACTIONS

    /**
     * Fail closed (s4.1): the server may start only if every forced option reads back with its forced value from the
     * core ([read] = Config::get_option through JNI; null when the read itself failed). Any mismatch, e.g. approve-mode
     * not "password" or verification-method not "use-permanent-password", keeps the server off.
     */
    fun locksHold(read: (String) -> String?): Boolean = FORCED_OPTIONS.all { (key, value) -> read(key) == value }

    /**
     * Methods of upstream's Flutter channel ("mChannel") that the pos UI may call. Every other method is refused
     * without running, because the stock handlers open prompts: init_service (MediaProjection consent, P2),
     * request_permission / start_action (permission and settings screens, P4/P6/P7), stop_service (P9),
     * stop_input (accessibility, P3) and the document pickers (P5). The pos UI calls none of them today.
     */
    val CHANNEL_METHODS_ALLOWED: Set<String> = emptySet()

    fun isChannelMethodAllowed(method: String?): Boolean = method != null && method in CHANNEL_METHODS_ALLOWED
}
