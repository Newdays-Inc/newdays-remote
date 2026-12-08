// NEWDAYS: [SecretBox] with an AES-256-GCM key in the Android Keystore (spec PHASE5 s4.3, wave 5.3): non-exportable,
// created on the first seal, random 12-byte IV per value, the associated data binds a value to its role. Format:
// "v1:<base64 iv>:<base64 ciphertext+tag>". Values that can never be opened (key gone after app data was cleared, bad
// tag, malformed) are Invalid: the store then starts empty and a new password is generated (s4.3); any other failure
// is Unavailable (retried later). Below API 23 there is no Keystore AES: sealing fails, every value is Unavailable.
// Nothing here logs.
// Licence: AGPL-3.0, as the rest of this repository (newdays/MODIFICATIONS.md).
package ca.newdays.remote.control

import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyPermanentlyInvalidatedException
import android.security.keystore.KeyProperties
import android.util.Base64
import androidx.annotation.RequiresApi
import java.security.GeneralSecurityException
import java.security.KeyStore
import java.security.UnrecoverableKeyException
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

class KeystoreSecretBox : SecretBox {
    companion object {
        private const val KEYSTORE = "AndroidKeyStore"
        private const val ALIAS = "ca.newdays.remote.control.password.v1"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
        private const val PREFIX = "v1"
        private const val TAG_BITS = 128
    }

    override fun seal(plain: String, aad: String): String {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) throw GeneralSecurityException("no Keystore AES below API 23")
        return sealM(plain, aad)
    }

    override fun open(sealed: String, aad: String): Opened {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) return Opened.Unavailable
        return openM(sealed, aad)
    }

    @RequiresApi(Build.VERSION_CODES.M)
    private fun sealM(plain: String, aad: String): String {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, key(create = true))
        cipher.updateAAD(aad.toByteArray(Charsets.UTF_8))
        val ct = cipher.doFinal(plain.toByteArray(Charsets.UTF_8))
        return PREFIX + ":" + b64(cipher.iv) + ":" + b64(ct)
    }

    @RequiresApi(Build.VERSION_CODES.M)
    private fun openM(sealed: String, aad: String): Opened {
        val parts = sealed.split(':')
        if (parts.size != 3 || parts[0] != PREFIX) return Opened.Invalid
        val iv: ByteArray
        val ct: ByteArray
        try {
            iv = Base64.decode(parts[1], Base64.NO_WRAP)
            ct = Base64.decode(parts[2], Base64.NO_WRAP)
        } catch (e: IllegalArgumentException) {
            return Opened.Invalid
        }
        return try {
            val key = key(create = false) ?: return Opened.Invalid // the key is gone: this value can never be opened
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(TAG_BITS, iv))
            cipher.updateAAD(aad.toByteArray(Charsets.UTF_8))
            Opened.Value(String(cipher.doFinal(ct), Charsets.UTF_8))
        } catch (e: AEADBadTagException) {
            Opened.Invalid
        } catch (e: KeyPermanentlyInvalidatedException) {
            Opened.Invalid
        } catch (e: UnrecoverableKeyException) {
            Opened.Invalid
        } catch (e: GeneralSecurityException) {
            Opened.Unavailable
        } catch (e: RuntimeException) { // ProviderException (Keystore daemon), ...
            Opened.Unavailable
        }
    }

    @RequiresApi(Build.VERSION_CODES.M)
    private fun key(create: Boolean): SecretKey? {
        val ks = KeyStore.getInstance(KEYSTORE).apply { load(null) }
        (ks.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        if (!create) return null
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE)
        generator.init(
            KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .setRandomizedEncryptionRequired(true)
                .build(),
        )
        return generator.generateKey()
    }

    private fun b64(bytes: ByteArray): String = Base64.encodeToString(bytes, Base64.NO_WRAP)
}
