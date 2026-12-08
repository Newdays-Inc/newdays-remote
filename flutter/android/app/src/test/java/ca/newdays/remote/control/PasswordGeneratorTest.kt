// NEWDAYS: the password generator (spec PHASE5 s4.3: 20 characters of [A-Za-z0-9] from SecureRandom) and the grace
// rule shared with Rust (newdays/auth). Licence: AGPL-3.0.
package ca.newdays.remote.control

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.Random

class PasswordGeneratorTest {
    @Test
    fun `alphabet is exactly A-Z a-z 0-9`() {
        val expected = ('A'..'Z') + ('a'..'z') + ('0'..'9')
        assertEquals(expected.joinToString(""), PasswordGenerator.ALPHABET)
        assertEquals(62, PasswordGenerator.ALPHABET.toSet().size)
    }

    @Test
    fun `20 characters, only from the alphabet, URL-safe`() {
        repeat(1000) {
            val p = PasswordGenerator.generate()
            assertEquals(20, p.length)
            assertTrue(p, p.all { it in PasswordGenerator.ALPHABET })
            assertTrue(PasswordGenerator.isValid(p))
            assertEquals(p, java.net.URLEncoder.encode(p, "UTF-8"))
        }
    }

    @Test
    fun `every character of the alphabet is used and no two passwords repeat`() {
        val seen = HashSet<Char>()
        val all = HashSet<String>()
        repeat(2000) {
            val p = PasswordGenerator.generate()
            seen.addAll(p.toList())
            all += p
        }
        assertEquals(PasswordGenerator.ALPHABET.toSet(), seen)
        assertEquals(2000, all.size)
    }

    @Test
    fun `uses the given random source (deterministic with a seed)`() {
        assertEquals(PasswordGenerator.generate(Random(42)), PasswordGenerator.generate(Random(42)))
        val first = Random(1)
        val a = PasswordGenerator.generate(first)
        val b = PasswordGenerator.generate(first)
        assertFalse(a == b)
    }

    @Test
    fun `roughly uniform over the alphabet (chi-square sanity, seeded)`() {
        val counts = IntArray(62)
        val rnd = Random(7)
        repeat(5000) { PasswordGenerator.generate(rnd).forEach { counts[PasswordGenerator.ALPHABET.indexOf(it)]++ } }
        val expected = 5000.0 * 20 / 62
        val chi = counts.sumOf { (it - expected) * (it - expected) / expected }
        assertTrue("chi-square $chi", chi < 120.0) // 61 degrees of freedom; p ~ 1e-5 at 120
    }

    @Test
    fun `isValid refuses other lengths and characters`() {
        assertFalse(PasswordGenerator.isValid(null))
        assertFalse(PasswordGenerator.isValid("a".repeat(19)))
        assertFalse(PasswordGenerator.isValid("a".repeat(21)))
        assertFalse(PasswordGenerator.isValid("a".repeat(19) + "-"))
    }

    // ---- RotationRules vs newdays/auth (Rust, the check done at login)

    @Test
    fun `grace constants are the same in Kotlin and in newdays-auth`() {
        // Gradle runs unit tests in the module directory (flutter/android/app).
        val rust = File("../../../newdays/auth/src/lib.rs").readText()
        fun rustConst(name: String): Long =
            Regex("pub const $name: u64 = ([0-9_]+);").find(rust)!!.groupValues[1].replace("_", "").toLong()
        assertEquals(RotationRules.GRACE_CAP_MS, rustConst("GRACE_CAP_MS"))
        assertEquals(RotationRules.CLOCK_BACK_TOLERANCE_MS, rustConst("CLOCK_BACK_TOLERANCE_MS"))
        assertEquals(24 * 3_600_000L, RotationRules.GRACE_CAP_MS)
    }

    @Test
    fun `graceExpired at exactly commit plus 24 h, like Rust grace_expired`() {
        val t = 1_765_000_000_000L
        assertFalse(RotationRules.graceExpired(t, t + RotationRules.GRACE_CAP_MS - 1))
        assertTrue(RotationRules.graceExpired(t, t + RotationRules.GRACE_CAP_MS))
        assertFalse(RotationRules.graceExpired(t, t - 1)) // a clock step back is not expiry
    }
}
