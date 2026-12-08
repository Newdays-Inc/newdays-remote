// NEWDAYS: test double of the updater's IssueProvider (PHASE4 s6.5) behind ProviderAccess: first write wins per
// reportId, configurable answers, package and signer. Licence: AGPL-3.0.
package ca.newdays.remote.report

const val TEST_PIN = "9ac6db0fdb3bcb783d55d2b46406373ea95ad6d16928ba7c5f1af669963fa2fc"
const val OTHER_PIN = "0000000000000000000000000000000000000000000000000000000000000001"

class FakeUpdater(
    var installed: Boolean = true,
    var servingPackage: String? = IssueContract.UPDATER_PACKAGE,
    var certSha256: String = TEST_PIN,
) : ProviderAccess {
    /** reportId -> stored entry (first write wins). */
    val outbox = linkedMapOf<String, Map<String, Any?>>()

    /** The status `submitIssue` gives a NEW entry. */
    var newStatus = IssueContract.STATUS_QUEUED

    /** Statuses `getIssueStatus` returns, one per call (the last one repeats); empty = the entry's own status. */
    val statusScript = ArrayDeque<String>()

    /** Replaces the whole reply of the next `submitIssue` calls (null = normal behaviour). */
    var submitReply: (() -> Map<String, Any?>?)? = null

    /** Thrown by `call` (e.g. a DeadObjectException). */
    var throwOnCall: Exception? = null

    /** Runs inside `submitIssue` (tests: block to prove single-flight). */
    var onSubmit: () -> Unit = {}

    val calls = mutableListOf<String>()
    var acquired = 0
    var closed = 0
    var certChecks = 0

    override fun acquire(authority: String): ProviderClient? {
        calls += "acquire:$authority"
        if (!installed) return null
        acquired++
        return Client()
    }

    fun reply(ok: Boolean, vararg fields: Pair<String, Any?>): Map<String, Any?> =
        mapOf(IssueContract.REPLY_API_VERSION to 1, IssueContract.REPLY_OK to ok) + fields

    private inner class Client : ProviderClient {
        override fun servingPackage(authority: String): String? {
            calls += "resolve:$authority"
            return servingPackage
        }

        override fun hasSigningCertificate(pkg: String, sha256: ByteArray): Boolean {
            certChecks++
            calls += "cert:$pkg"
            return sha256.contentEquals(IssueBridge.parsePin(certSha256))
        }

        override fun call(method: String, arg: String, extras: Map<String, Any?>?): Map<String, Any?>? {
            calls += "call:$method"
            throwOnCall?.let { throw it }
            return when (method) {
                IssueContract.METHOD_SUBMIT -> {
                    onSubmit()
                    submitReply?.let { return it() }
                    val existing = outbox[arg]
                    if (existing == null) {
                        outbox[arg] = extras!! + (IssueContract.REPLY_STATUS to newStatus)
                    }
                    reply(true, IssueContract.REPLY_STATUS to outbox.getValue(arg)[IssueContract.REPLY_STATUS])
                }
                IssueContract.METHOD_STATUS -> {
                    val scripted = if (statusScript.size > 1) statusScript.removeFirst() else statusScript.firstOrNull()
                    val status = scripted ?: outbox[arg]?.get(IssueContract.REPLY_STATUS) ?: IssueContract.STATUS_UNKNOWN
                    reply(true, IssueContract.REPLY_STATUS to status)
                }
                else -> reply(false, IssueContract.REPLY_ERROR to IssueContract.ERROR_BAD_ARGUMENT)
            }
        }

        override fun close() {
            closed++
            calls += "close"
        }
    }
}

/** A test-local stand-in for android.os.DeadObjectException (a RemoteException: the provider's process died or its
 * package was replaced between the check and the call). The bridge treats every throw alike. */
class DeadObjectException : Exception("dead object")

fun report(id: String, text: String = "Card reader offline", at: Long = 1_000L, rustdeskId: String? = "123456789") =
    PendingReport(id, text, at, rustdeskId)
