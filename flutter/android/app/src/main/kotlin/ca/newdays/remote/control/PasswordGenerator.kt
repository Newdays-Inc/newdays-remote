// NEWDAYS: the device's RustDesk password (spec PHASE5 s4.3, wave 5.3): 20 characters from [A-Za-z0-9] drawn with
// SecureRandom (about 119 bits; URL-safe in rustdesk://<ID>?password=...; within the fleet's 1-128 limit). Pure
// Kotlin: the random source is injected (SecureRandom in the app, a seeded Random in tests). Never logged.
// Licence: AGPL-3.0, as the rest of this repository (newdays/MODIFICATIONS.md).
package ca.newdays.remote.control

import java.security.SecureRandom
import java.util.Random

object PasswordGenerator {
    const val LENGTH = 20
    const val ALPHABET = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789"

    private val secure: SecureRandom by lazy { SecureRandom() }

    /** [Random.nextInt] with a bound is uniform (no modulo bias). */
    fun generate(random: Random = secure): String {
        val out = CharArray(LENGTH)
        for (i in 0 until LENGTH) out[i] = ALPHABET[random.nextInt(ALPHABET.length)]
        return String(out)
    }

    fun isValid(password: String?): Boolean =
        password != null && password.length == LENGTH && password.all { it in ALPHABET }
}
