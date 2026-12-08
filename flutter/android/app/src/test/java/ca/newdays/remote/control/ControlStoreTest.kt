// NEWDAYS: the sealed password store (spec PHASE5 s4.3): round trip, no plaintext on disk, the associated data binds
// each value to its role and rotationId, a lost key / corrupt file starts empty (moved aside), a transient failure
// changes nothing, a kill before the rename keeps the old file. Licence: AGPL-3.0.
package ca.newdays.remote.control

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.Base64

class ControlStoreTest {
    @get:Rule
    val dir = TemporaryFolder()

    private val logs = mutableListOf<String>()
    private val file: File get() = File(dir.root, "control.json")
    private val bad: File get() = File(dir.root, "control.json.bad")

    /** Reversible "encryption" that checks the associated data, like GCM does. */
    private class TestBox : SecretBox {
        var mode: Opened? = null // force Invalid / Unavailable
        override fun seal(plain: String, aad: String): String =
            Base64.getEncoder().encodeToString("$aad|$plain".reversed().toByteArray())

        override fun open(sealed: String, aad: String): Opened {
            mode?.let { return it }
            val text = try {
                String(Base64.getDecoder().decode(sealed)).reversed()
            } catch (e: IllegalArgumentException) {
                return Opened.Invalid
            }
            if (!text.startsWith("$aad|")) return Opened.Invalid
            return Opened.Value(text.removePrefix("$aad|"))
        }
    }

    private val box = TestBox()
    private fun store(rename: (File, File) -> Boolean = { a, b -> a.renameTo(b) }) = ControlStore(file, box, { logs += it }, rename)

    private val p1 = "AAAAAAAAAAAAAAAAAAA1"
    private val p2 = "BBBBBBBBBBBBBBBBBBB2"

    @Test
    fun `no file is the empty state`() {
        assertEquals(ControlState.EMPTY, store().load())
    }

    @Test
    fun `every state round-trips through a fresh store (process restart)`() {
        val states = listOf(
            ControlState(p1, false, null),
            ControlState(p1, true, null),
            ControlState(p1, true, Rotation.Prepared("r-1", p2)),
            ControlState(p2, true, Rotation.Committed("r-1", p1, 1_765_000_000_123L)),
            ControlState(p2, true, Rotation.Committed("r-1", null, 5L)),
            ControlState(null, false, Rotation.Prepared("x", p2)),
        )
        for (s in states) {
            assertTrue(store().save(s))
            assertEquals(s, store().load())
        }
    }

    @Test
    fun `no password is stored in clear`() {
        store().save(ControlState(p2, true, Rotation.Committed("r1", p1, 1L)))
        val text = file.readText()
        assertFalse(text.contains(p1))
        assertFalse(text.contains(p2))
        assertTrue(text.contains("r1")) // ids are not secret
    }

    @Test
    fun `a value moved to another role does not open (associated data)`() {
        store().save(ControlState(p1, true, Rotation.Prepared("r1", p2)))
        // swap the sealed active and pending values in the file
        val text = file.readText()
        val active = Regex("\"active\":\"([^\"]+)\"").find(text)!!.groupValues[1]
        val pending = Regex("\"pending\":\"([^\"]+)\"").find(text)!!.groupValues[1]
        file.writeText(text.replace(active, "#A#").replace(pending, active).replace("#A#", pending))
        assertEquals(ControlState.EMPTY, store().load())
        assertTrue(bad.exists())
    }

    @Test
    fun `a value from another rotationId does not open`() {
        store().save(ControlState(p1, true, Rotation.Prepared("r1", p2)))
        file.writeText(file.readText().replace("\"r1\"", "\"r2\""))
        assertEquals(ControlState.EMPTY, store().load())
    }

    @Test
    fun `lost Keystore key (Invalid) - moved aside, empty state (first-run path)`() {
        store().save(ControlState(p1, true, null))
        box.mode = Opened.Invalid
        assertEquals(ControlState.EMPTY, store().load())
        assertTrue(bad.exists())
        assertFalse(file.exists())
        assertTrue(logs.none { it.contains(p1) })
    }

    @Test
    fun `transient Keystore failure (Unavailable) - null, file untouched, next read works`() {
        store().save(ControlState(p1, true, null))
        val before = file.readText()
        box.mode = Opened.Unavailable
        assertNull(store().load())
        assertEquals(before, file.readText())
        assertFalse(bad.exists())
        box.mode = null
        assertEquals(p1, store().load()!!.active)
    }

    private val hour = UnavailableStreak.MIN_GAP_MS
    private val day = UnavailableStreak.MIN_SPAN_MS

    @Test
    fun `Unavailable for good - 5 occasions over at least 24 h, across restarts, then moved aside (new password)`() {
        var now = 1_765_000_000_000L
        fun s() = ControlStore(file, box, { logs += it }, { a, b -> a.renameTo(b) }, {}, { now })
        s().save(ControlState(p1, true, null))
        box.mode = Opened.Unavailable
        for (i in 1..4) { // 4 occasions, a fresh store (restart) each time, 12 h apart
            assertNull(s().load())
            now += day / 2
        }
        assertTrue(file.exists())
        assertEquals(ControlState.EMPTY, s().load()) // the 5th occasion, 48 h after the first
        assertTrue(bad.exists())
        assertFalse(File(file.path + ".unavailable").exists())
    }

    @Test
    fun `a burst within an hour counts once`() {
        val st = UnavailableStreak(File(dir.root, "streak"))
        var now = 0L
        repeat(20) { assertFalse(st.record("a", now)); now += 2 * 60 * 1000 } // 20 failures over 40 min: 1 occasion
        now = day * 3
        repeat(3) { assertFalse(st.record("a", now)); now += hour } // occasions 2..4
        assertFalse(st.record("a", now - 1)) // 59 min 59.999 s after the 4th: the same occasion
        assertTrue(st.record("a", now)) // the 5th occasion, 3 days after the first
    }

    @Test
    fun `5 hourly occasions under 24 h do not escalate, 24 h do`() {
        val st = UnavailableStreak(File(dir.root, "streak"))
        repeat(20) { assertFalse(st.record("a", it * hour)) } // 20 occasions over 19 h
        assertFalse(st.record("a", day - 1))
        assertTrue(st.record("a", day + hour)) // a counted occasion 25 h after the first
    }

    @Test
    fun `success resets the streak`() {
        var now = 1_765_000_000_000L
        fun s() = ControlStore(file, box, { logs += it }, { a, b -> a.renameTo(b) }, {}, { now })
        s().save(ControlState(p1, true, null))
        box.mode = Opened.Unavailable
        repeat(4) { assertNull(s().load()); now += day / 2 }
        box.mode = null
        assertEquals(p1, s().load()!!.active)
        assertFalse(File(file.path + ".unavailable").exists())
        box.mode = Opened.Unavailable
        repeat(4) { assertNull(s().load()); now += day / 2 } // a new streak: 4 occasions
        assertTrue(file.exists())
        assertEquals(ControlState.EMPTY, s().load()) // its 5th, 48 h after its first
    }

    @Test
    fun `a changed store file or a clock step back restarts the streak`() {
        val st = UnavailableStreak(File(dir.root, "streak"))
        repeat(4) { assertFalse(st.record("a", day * it)) }
        assertFalse(st.record("b", day * 4)) // another file content: occasion 1
        repeat(3) { assertFalse(st.record("b", day * 4 + hour * (it + 1))) }
        assertTrue(st.record("b", day * 5)) // 5 occasions of "b" spanning exactly 24 h
        assertFalse(st.record("b", 10L)) // clock stepped back: occasion 1 again
        repeat(3) { assertFalse(st.record("b", 10L + hour * (it + 1))) }
        assertFalse(st.record("b", 10L + day - 1)) // 5 occasions but under 24 h
        st.reset()
        assertFalse(st.record("b", day * 9))
        assertEquals(64, UnavailableStreak.fingerprint("x").length)
        assertEquals(5, UnavailableStreak.MAX_RESULTS)
        assertEquals(86_400_000L, UnavailableStreak.MIN_SPAN_MS)
        assertEquals(3_600_000L, UnavailableStreak.MIN_GAP_MS)
    }

    @Test
    fun `corrupt or foreign JSON - moved aside, empty state`() {
        for (junk in listOf("{", "[]", "{\"schemaVersion\":2,\"active\":null,\"activeApplied\":false,\"rotation\":null}",
            "{\"schemaVersion\":1,\"active\":null,\"activeApplied\":false,\"rotation\":{\"id\":\"bad id\",\"phase\":\"prepared\",\"pending\":\"x\"}}",
            "{\"schemaVersion\":1,\"active\":null,\"activeApplied\":false,\"rotation\":{\"id\":\"r\",\"phase\":\"done\"}}")) {
            file.writeText(junk)
            assertEquals(junk, ControlState.EMPTY, store().load())
            assertTrue(bad.exists())
        }
    }

    @Test
    fun `a kill between write and rename keeps the old file`() {
        store().save(ControlState(p1, true, null))
        val killed = store { _, _ -> false } // the rename never happens
        assertFalse(killed.save(ControlState(p2, true, null)))
        assertEquals(p1, store().load()!!.active)
    }

    @Test
    fun `a failed save drops the cache so the store does not pretend`() {
        val s = store()
        s.save(ControlState(p1, true, null))
        val failing = ControlStore(file, object : SecretBox {
            override fun seal(plain: String, aad: String): String = throw IllegalStateException("keystore")
            override fun open(sealed: String, aad: String) = box.open(sealed, aad)
        }, { logs += it })
        assertFalse(failing.save(ControlState(p2, true, null)))
        assertEquals(p1, failing.load()!!.active)
        assertTrue(logs.any { it.contains("IllegalStateException") })
    }

    // ---- KeystoreSecretBox's classification (SealedValues)

    @Test
    fun `failures that can never heal are Invalid, the rest Unavailable`() {
        for (e in listOf(
            javax.crypto.AEADBadTagException(),
            java.security.InvalidKeyException(),
            java.security.InvalidAlgorithmParameterException(),
            java.security.UnrecoverableKeyException(),
            object : java.security.InvalidKeyException() {}, // KeyPermanentlyInvalidatedException is one
        )) assertTrue(e.javaClass.name, SealedValues.classify(e) === Opened.Invalid)
        for (e in listOf(
            java.security.ProviderException(),
            java.security.KeyStoreException(),
            java.security.GeneralSecurityException(),
            IllegalStateException(),
        )) assertTrue(e.javaClass.name, SealedValues.classify(e) === Opened.Unavailable)
    }

    /** Stands in for android.security.keystore.KeyPermanentlyInvalidatedException (an InvalidKeyException). */
    private class PermanentlyInvalidated(cause: Throwable?) : java.security.InvalidKeyException("gone", cause)

    /** Stands in for android.security.KeyStoreException (Keystore 2.0, API 33+; matched by simple name). */
    private class KeyStoreException : Exception("keystore daemon")

    /** Android's KeyStoreException (API 33+) of a Keystore system error: not transient by its own account. */
    class Api33 {
        class KeyStoreException(private val transient: Boolean, private val system: Boolean) : Exception("keystore") {
            fun isTransientFailure(): Boolean = transient
            fun isSystemError(): Boolean = system
        }
    }

    private fun unrecoverable(cause: Throwable?) =
        java.security.UnrecoverableKeyException("Failed to obtain information about key").apply { cause?.let { initCause(it) } }

    @Test
    fun `an UnrecoverableKeyException caused by a KeyStoreException (key lookup) is Unavailable, without one Invalid`() {
        val ks = Api33.KeyStoreException(transient = false, system = true)
        assertTrue(classify(unrecoverable(ks)) === Opened.Unavailable)
        assertTrue(classify(unrecoverable(java.security.KeyStoreException())) === Opened.Unavailable)
        assertTrue(classify(unrecoverable(RuntimeException(ks))) === Opened.Unavailable) // nested
        assertTrue(classify(unrecoverable(null)) === Opened.Invalid)
        assertTrue(classify(unrecoverable(RuntimeException("no keystore"))) === Opened.Invalid)
    }

    @Test
    fun `a KeyStoreException cause is Unavailable even when it says it is not transient (system error)`() {
        val ks = Api33.KeyStoreException(transient = false, system = true)
        assertTrue(classify(java.security.InvalidKeyException("x", ks)) === Opened.Unavailable)
        assertTrue(classify(java.security.InvalidKeyException("x", RuntimeException(ks))) === Opened.Unavailable)
        assertTrue(classify(PermanentlyInvalidated(ks)) === Opened.Invalid)
        assertTrue(classify(java.security.InvalidKeyException("x")) === Opened.Invalid)
    }

    private fun classify(e: Throwable) = SealedValues.classify(e, PermanentlyInvalidated::class.java.name)

    @Test
    fun `an InvalidKeyException caused by a KeyStoreException is transient - Unavailable, never a new password`() {
        // Keystore daemon errors arrive wrapped: InvalidKeyException(cause = KeyStoreException), directly or deeper.
        assertTrue(classify(java.security.InvalidKeyException("busy", java.security.KeyStoreException())) === Opened.Unavailable)
        assertTrue(classify(java.security.InvalidKeyException("busy", KeyStoreException())) === Opened.Unavailable)
        assertTrue(classify(java.security.InvalidKeyException("busy", RuntimeException(KeyStoreException()))) === Opened.Unavailable)
        // Without a KeyStoreException cause it is the key itself: Invalid (as before).
        assertTrue(classify(java.security.InvalidKeyException()) === Opened.Invalid)
        assertTrue(classify(java.security.InvalidKeyException("x", IllegalStateException())) === Opened.Invalid)
        // KeyPermanentlyInvalidatedException is Invalid even with a KeyStoreException cause.
        assertTrue(classify(PermanentlyInvalidated(null)) === Opened.Invalid)
        assertTrue(classify(PermanentlyInvalidated(java.security.KeyStoreException())) === Opened.Invalid)
        // The real class name is the default.
        assertEquals("android.security.keystore.KeyPermanentlyInvalidatedException", SealedValues.PERMANENTLY_INVALIDATED)
    }

    @Test
    fun `a cause cycle does not hang the classification`() {
        val a = java.security.InvalidKeyException("a")
        val b = RuntimeException("b", a)
        a.initCause(b)
        assertTrue(classify(a) === Opened.Invalid)
    }

    @Test
    fun `only a 12-byte IV is opened`() {
        assertTrue(SealedValues.ivValid(ByteArray(12)))
        assertFalse(SealedValues.ivValid(ByteArray(0)))
        assertFalse(SealedValues.ivValid(ByteArray(11)))
        assertFalse(SealedValues.ivValid(ByteArray(16)))
    }
}
