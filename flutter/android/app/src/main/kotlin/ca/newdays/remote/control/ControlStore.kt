// NEWDAYS: the password store (spec PHASE5 s4.3, wave 5.3). One app-private JSON file (filesDir; allowBackup=false),
// every password in it sealed with [SecretBox] (in the app: AES-256-GCM with a non-exportable Android Keystore key,
// KeystoreSecretBox), the associated data binding each value to its role and rotationId. Written atomically like
// report/PendingReports: temp file + fsync + rename, then the directory fsynced.
//  - A file that cannot be READ now (IOException) or a value the box cannot open NOW (Keystore busy, ...): the store is
//    unavailable for this call (nothing cached, nothing written over it); the caller answers `busy` / `not_ready`.
//    Escape hatch (wave 5.4): the same file Unavailable on 5 occasions (at least 1 h apart) over at least 24 h
//    (UnavailableStreak, counted across restarts) is treated as unusable, below.
//  - A file that does not PARSE, or a value that can never be opened again (the Keystore key is gone, e.g. app data
//    cleared, or the value was tampered with): moved aside (`.bad`) and an EMPTY state starts. The next service start
//    then generates a new password and the updater reports it (s4.3 first-run path); an open rotation is forgotten
//    (the updater resumes from getStatus, PHASE4 s6.3).
// Pure Kotlin + java.io + org.json (the platform's on the device; the org.json artifact in JVM tests). No password is
// ever logged.
// Licence: AGPL-3.0, as the rest of this repository (newdays/MODIFICATIONS.md).
package ca.newdays.remote.control

import org.json.JSONException
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.security.InvalidAlgorithmParameterException
import java.security.InvalidKeyException
import java.security.UnrecoverableKeyException
import javax.crypto.AEADBadTagException

/** Encrypts single values. [seal] may throw (the save then fails); [open] never throws. */
interface SecretBox {
    fun seal(plain: String, aad: String): String
    fun open(sealed: String, aad: String): Opened
}

sealed class Opened {
    class Value(val plain: String) : Opened() {
        override fun toString() = "Value(..)"
    }

    /** Can never be opened (key gone, wrong key, tampered): the store starts empty. */
    object Invalid : Opened()

    /** Not now (a transient Keystore failure): try again later, change nothing. */
    object Unavailable : Opened()
}

/**
 * How [KeystoreSecretBox] classifies an open (pure, JVM-tested in ControlStoreTest). Invalid = this value can never be
 * opened, so the store is moved aside and starts empty (a new password, s4.3) instead of answering `busy` forever: a
 * wrong-size IV or bad GCM parameters (malformed value), a bad tag (tampered, wrong key or wrong associated data), a key
 * the Keystore cannot recover (an UnrecoverableKeyException with no KeyStoreException among its causes), or a key it
 * refuses for good: an InvalidKeyException that is a KeyPermanentlyInvalidatedException, or that has no
 * KeyStoreException among its causes. Android's Keystore wraps a daemon failure (busy, system error, ...) into an
 * InvalidKeyException, or on the key lookup an UnrecoverableKeyException, CAUSED BY a KeyStoreException: that one is
 * treated as transient, so it is Unavailable like anything else (ProviderException, ...) and retried later (bounded by
 * UnavailableStreak); it must never make the store start over with a new password at once (wave 5.4,
 * newdays/DEVIATIONS.md).
 */
object SealedValues {
    const val IV_BYTES = 12

    /** android.security.keystore.KeyPermanentlyInvalidatedException (matched by name: the JVM tests have no Android). */
    const val PERMANENTLY_INVALIDATED = "android.security.keystore.KeyPermanentlyInvalidatedException"

    fun ivValid(iv: ByteArray): Boolean = iv.size == IV_BYTES

    /** [permanentlyInvalidated]: the class name of a key the Keystore invalidated for good (a parameter for the tests). */
    fun classify(e: Throwable, permanentlyInvalidated: String = PERMANENTLY_INVALIDATED): Opened = when (e) {
        is AEADBadTagException,
        is InvalidAlgorithmParameterException,
        -> Opened.Invalid
        // AndroidKeyStoreProvider wraps every Keystore error of the key lookup except KEY_NOT_FOUND and
        // KEY_PERMANENTLY_INVALIDATED into this, with the KeyStoreException as its cause: same rule as below.
        is UnrecoverableKeyException -> if (causedByKeyStore(e)) Opened.Unavailable else Opened.Invalid
        is InvalidKeyException -> {
            // KeyPermanentlyInvalidatedException, or not caused by the Keystore: Invalid. Caused by a KeyStoreException:
            // always Unavailable, whatever it says about itself (Keystore system errors report isTransientFailure()
            // false too, and one daemon hiccup must not cost the password); a failure that never heals is caught by
            // UnavailableStreak (review round).
            if (isA(e, permanentlyInvalidated) || !causedByKeyStore(e)) Opened.Invalid else Opened.Unavailable
        }
        else -> Opened.Unavailable
    }

    /** [e]'s class or one of its superclasses is named [className]. */
    private fun isA(e: Throwable, className: String): Boolean {
        var c: Class<*>? = e.javaClass
        while (c != null) {
            if (c.name == className) return true
            c = c.superclass
        }
        return false
    }

    /**
     * A cause of [e] is a KeyStoreException: java.security.KeyStoreException or Android's android.security
     * .KeyStoreException (API 33+ public, thrown by Keystore 2.0), matched by simple name. Cycles are cut.
     */
    private fun causedByKeyStore(e: Throwable): Boolean {
        val seen = HashSet<Throwable>()
        var c = e.cause
        while (c != null && seen.add(c)) {
            var k: Class<*>? = c.javaClass
            while (k != null) {
                if (k.simpleName == "KeyStoreException") return true
                k = k.superclass
            }
            c = c.cause
        }
        return false
    }
}

/**
 * The escape hatch for an Unavailable that never heals (wave 5.4 review): Unavailable reads of the SAME store content,
 * counted per occasion (a failure counts only if at least [MIN_GAP_MS] passed since the last counted one, so a burst at
 * boot counts once) in a small plain-text file next to the store ("count firstMs lastCountedMs fingerprint"; no secret:
 * the fingerprint is a SHA-256 of the sealed file), so the count survives restarts. After [MAX_RESULTS] counted
 * occasions spanning at least [MIN_SPAN_MS] the store is treated as unusable (moved aside, new password), instead of
 * `busy`/`not_ready` forever. Any successful read, a changed file or a clock that stepped back starts over. Pure JVM.
 */
class UnavailableStreak(private val file: File) {
    /** One Unavailable read of the store content [fingerprint] at [nowMs] (wall clock). True: give up (Invalid). */
    fun record(fingerprint: String, nowMs: Long): Boolean {
        val old = read()?.takeIf { it.fingerprint == fingerprint && it.firstMs <= it.lastMs && it.lastMs <= nowMs }
        val next = when {
            old == null -> State(1, nowMs, nowMs, fingerprint)
            nowMs - old.lastMs < MIN_GAP_MS -> return old.escalates(nowMs) // the same occasion: not counted again
            else -> old.copy(count = old.count + 1, lastMs = nowMs)
        }
        try {
            file.writeText("${next.count} ${next.firstMs} ${next.lastMs} ${next.fingerprint}", Charsets.UTF_8)
        } catch (e: IOException) {
            // Not stored: the streak cannot grow past this process; the store stays Unavailable (as before).
        }
        return next.escalates(nowMs)
    }

    private data class State(val count: Int, val firstMs: Long, val lastMs: Long, val fingerprint: String) {
        fun escalates(nowMs: Long) = count >= MAX_RESULTS && nowMs - firstMs >= MIN_SPAN_MS
    }

    /** A successful read (or the store was moved aside): start over. */
    fun reset() {
        if (file.exists()) file.delete()
    }

    private fun read(): State? = try {
        if (!file.exists()) null else {
            val p = file.readText(Charsets.UTF_8).trim().split(' ')
            if (p.size != 4) null else State(p[0].toInt(), p[1].toLong(), p[2].toLong(), p[3])
        }
    } catch (e: IOException) {
        null
    } catch (e: NumberFormatException) {
        null
    }

    companion object {
        const val MAX_RESULTS = 5
        const val MIN_SPAN_MS = 24L * 60 * 60 * 1000
        const val MIN_GAP_MS = 60L * 60 * 1000

        /** Hex SHA-256 of the store text (identifies "the same sealed file"). */
        fun fingerprint(text: String): String =
            java.security.MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8))
                .joinToString("") { "%02x".format(it) }
    }
}

class ControlStore(
    private val file: File,
    private val box: SecretBox,
    private val log: (String) -> Unit,
    private val rename: (from: File, to: File) -> Boolean = { from, to -> from.renameTo(to) },
    private val syncDir: (dir: File) -> Unit = {},
    private val nowMs: () -> Long = { System.currentTimeMillis() },
) : StateStore {
    companion object {
        const val SCHEMA_VERSION = 1
        private const val KEY_SCHEMA = "schemaVersion"
        private const val KEY_ACTIVE = "active"
        private const val KEY_APPLIED = "activeApplied"
        private const val KEY_ROTATION = "rotation"
        private const val KEY_ID = "id"
        private const val KEY_PHASE = "phase"
        private const val KEY_PENDING = "pending"
        private const val KEY_PREVIOUS = "previous"
        private const val KEY_COMMITTED_AT = "committedAtMs"

        fun aadActive() = "ca.newdays.remote.control:active"
        fun aadPending(id: String) = "ca.newdays.remote.control:pending:$id"
        fun aadPrevious(id: String) = "ca.newdays.remote.control:previous:$id"
    }

    private val tmp = File(file.path + ".tmp")
    private val bad = File(file.path + ".bad")
    private val streak = UnavailableStreak(File(file.path + ".unavailable"))
    private val lock = Any()
    private var cached: ControlState? = null

    private class Unusable(what: String) : Exception(what)
    private class NotNow : Exception()

    override fun load(): ControlState? = synchronized(lock) {
        cached?.let { return it }
        val state = read() ?: return null
        cached = state
        return state
    }

    override fun save(state: ControlState): Boolean = synchronized(lock) {
        val ok = try {
            val text = serialize(state)
            file.parentFile?.mkdirs()
            FileOutputStream(tmp).use { out ->
                out.write(text.toByteArray(Charsets.UTF_8))
                out.flush()
                out.fd.sync()
            }
            if (!rename(tmp, file)) throw IOException("rename")
            file.parentFile?.let(syncDir)
            true
        } catch (e: Exception) { // IOException, a seal failure (Keystore), ...: class name only
            log("control store not written: ${e.javaClass.simpleName}")
            false
        }
        // A failed write leaves the old file; the cache is dropped so the next call reads what is really on disk.
        cached = if (ok) state else null
        return ok
    }

    private fun read(): ControlState? {
        // A temp file left by a kill before its rename is never read: the real file is the last complete write.
        if (tmp.exists() && !tmp.delete()) log("control store: stale temp file not deleted")
        if (!file.exists()) return ControlState.EMPTY
        val text = try {
            file.readText(Charsets.UTF_8)
        } catch (e: IOException) {
            log("control store not readable now (${e.javaClass.simpleName})")
            return null
        }
        return try {
            parse(text).also { streak.reset() }
        } catch (e: NotNow) {
            if (streak.record(UnavailableStreak.fingerprint(text), nowMs())) {
                log("control store: Keystore unavailable on ${UnavailableStreak.MAX_RESULTS} occasions over 24 h: treated as unusable")
                moveAside("unavailable for good")
            } else {
                log("control store: Keystore unavailable now")
                null
            }
        } catch (e: JSONException) {
            moveAside(e.javaClass.simpleName)
        } catch (e: IllegalArgumentException) {
            moveAside(e.javaClass.simpleName)
        } catch (e: Unusable) {
            moveAside("unusable ${e.message}")
        }
    }

    private fun moveAside(why: String): ControlState {
        if (bad.exists()) bad.delete()
        val moved = rename(file, bad)
        if (!moved) file.delete()
        streak.reset()
        log("control store unusable ($why): moved aside=$moved, starting empty (new password at the next start)")
        return ControlState.EMPTY
    }

    private fun open(sealed: String, aad: String, what: String): String =
        when (val o = box.open(sealed, aad)) {
            is Opened.Value -> o.plain
            Opened.Invalid -> throw Unusable(what)
            Opened.Unavailable -> throw NotNow()
        }

    private fun parse(text: String): ControlState {
        val root = JSONObject(text)
        require(root.getInt(KEY_SCHEMA) == SCHEMA_VERSION) { "schemaVersion" }
        val active = if (root.isNull(KEY_ACTIVE)) null else open(root.getString(KEY_ACTIVE), aadActive(), "active")
        val applied = root.getBoolean(KEY_APPLIED)
        val rotation = if (root.isNull(KEY_ROTATION)) null else {
            val r = root.getJSONObject(KEY_ROTATION)
            val id = r.getString(KEY_ID)
            require(ControlContract.isRotationId(id)) { "rotationId" }
            when (r.getString(KEY_PHASE)) {
                ControlContract.PHASE_PREPARED -> Rotation.Prepared(id, open(r.getString(KEY_PENDING), aadPending(id), "pending"))
                ControlContract.PHASE_COMMITTED -> Rotation.Committed(
                    id,
                    if (r.isNull(KEY_PREVIOUS)) null else open(r.getString(KEY_PREVIOUS), aadPrevious(id), "previous"),
                    r.getLong(KEY_COMMITTED_AT),
                )
                else -> throw IllegalArgumentException("phase")
            }
        }
        return ControlState(active, applied, rotation)
    }

    private fun serialize(state: ControlState): String {
        val root = JSONObject()
            .put(KEY_SCHEMA, SCHEMA_VERSION)
            .put(KEY_ACTIVE, state.active?.let { box.seal(it, aadActive()) } ?: JSONObject.NULL)
            .put(KEY_APPLIED, state.activeApplied)
        val rotation: Any = when (val r = state.rotation) {
            null -> JSONObject.NULL
            is Rotation.Prepared -> JSONObject()
                .put(KEY_ID, r.id)
                .put(KEY_PHASE, r.phase)
                .put(KEY_PENDING, box.seal(r.pending, aadPending(r.id)))
            is Rotation.Committed -> JSONObject()
                .put(KEY_ID, r.id)
                .put(KEY_PHASE, r.phase)
                .put(KEY_PREVIOUS, r.previous?.let { box.seal(it, aadPrevious(r.id)) } ?: JSONObject.NULL)
                .put(KEY_COMMITTED_AT, r.committedAtMs)
        }
        root.put(KEY_ROTATION, rotation)
        return root.toString()
    }
}
