// NEWDAYS: client of the updater's issue provider (spec PHASE4 s6.5 "Check by the client", binding; PHASE5 s4.6).
// Pure Kotlin: the Android calls sit behind ProviderAccess (AndroidProviderAccess in the app, fakes in IssueBridgeTest).
// The message text is never logged.
// Licence: AGPL-3.0, as the rest of this repository (newdays/MODIFICATIONS.md).
package ca.newdays.remote.report

/** Acquires a client for an authority (ContentResolver.acquireUnstableContentProviderClient); null = none. */
fun interface ProviderAccess {
    fun acquire(authority: String): ProviderClient?
}

/** One acquired provider client. Every method may throw (e.g. DeadObjectException when the package is replaced). */
interface ProviderClient {
    /** The package that serves [authority] now (PackageManager.resolveContentProvider(authority, 0)), or null. */
    fun servingPackage(authority: String): String?

    /** PackageManager.hasSigningCertificate(pkg, sha256, CERT_INPUT_SHA256). */
    fun hasSigningCertificate(pkg: String, sha256: ByteArray): Boolean

    /** ContentProviderClient.call(method, arg, extras) on THIS client; the reply Bundle as a map, or null. */
    fun call(method: String, arg: String, extras: Map<String, Any?>?): Map<String, Any?>?

    fun close()
}

/**
 * Every call, in this order (s6.5): (1) acquire the client, null = unavailable; (2) THEN the authority must be served by
 * [expectedPackage] and that package must be signed with the pinned certificate [pinSha256] (hasSigningCertificate,
 * never checkSignatures); (3) call through that same client, then close it. Any failure = unavailable: nothing is sent.
 * An empty or malformed pin fails every check (fail closed: CI's unsigned release build has no pin).
 */
class IssueBridge(
    private val access: ProviderAccess,
    private val authority: String,
    private val expectedPackage: String,
    pinSha256: String,
    private val log: (String) -> Unit,
) {
    private val pin: ByteArray? = parsePin(pinSha256)

    fun submit(report: PendingReport): Handoff {
        val extras = mapOf<String, Any?>(
            IssueContract.EXTRA_MESSAGE to report.message,
            IssueContract.EXTRA_CREATED_AT_MS to report.createdAtMs,
            IssueContract.EXTRA_RUSTDESK_ID to report.rustdeskId,
        )
        return when (val r = call(IssueContract.METHOD_SUBMIT, report.reportId, extras)) {
            is CallResult.Failed -> Handoff.Unavailable(r.reason)
            is CallResult.Replied -> IssueReplies.submit(r.reply)
        }
    }

    /** The report's status, or null when the bridge is unavailable or the reply is not a valid status. */
    fun status(reportId: String): String? =
        when (val r = call(IssueContract.METHOD_STATUS, reportId, null)) {
            is CallResult.Failed -> null
            is CallResult.Replied -> IssueReplies.status(r.reply)
        }

    private sealed class CallResult {
        class Replied(val reply: Map<String, Any?>?) : CallResult()
        class Failed(val reason: String) : CallResult()
    }

    private fun call(method: String, arg: String, extras: Map<String, Any?>?): CallResult {
        val cert = pin ?: return CallResult.Failed("no_pin")
        val client = try {
            access.acquire(authority)
        } catch (e: Exception) {
            log("issue bridge: acquire failed: ${e.javaClass.simpleName}")
            return CallResult.Failed(e.javaClass.simpleName)
        } ?: return CallResult.Failed("not_installed")
        try {
            val serving = client.servingPackage(authority)
            if (serving != expectedPackage) return CallResult.Failed("wrong_package")
            if (!client.hasSigningCertificate(expectedPackage, cert)) return CallResult.Failed("wrong_signer")
            return CallResult.Replied(client.call(method, arg, extras))
        } catch (e: Exception) {
            // SecurityException, DeadObjectException (RemoteException), IllegalArgumentException, ...: class name only.
            log("issue bridge: $method failed: ${e.javaClass.simpleName}")
            return CallResult.Failed(e.javaClass.simpleName)
        } finally {
            try {
                client.close()
            } catch (e: Exception) {
                log("issue bridge: close failed: ${e.javaClass.simpleName}")
            }
        }
    }

    companion object {
        /** 64 hex digits (any case) -> 32 bytes; anything else (empty included) -> null. */
        fun parsePin(hex: String): ByteArray? {
            if (hex.length != 64 || !hex.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }) return null
            return ByteArray(32) { i -> hex.substring(2 * i, 2 * i + 2).toInt(16).toByte() }
        }
    }
}
