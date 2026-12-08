// NEWDAYS: the Android side of IssueBridge (spec PHASE4 s6.5 "Check by the client"): an UNSTABLE provider client (a
// dying updater process cannot take ours down), the package that serves the authority, and its signing certificate
// against the pin. Thin on purpose: the order of the checks and every decision live in IssueBridge (JVM-tested).
// Licence: AGPL-3.0, as the rest of this repository (newdays/MODIFICATIONS.md).
package ca.newdays.remote.report

import android.content.ContentProviderClient
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle

class AndroidProviderAccess(private val context: Context) : ProviderAccess {
    override fun acquire(authority: String): ProviderClient? {
        val client = context.contentResolver.acquireUnstableContentProviderClient(authority) ?: return null
        return Client(context.packageManager, client)
    }

    private class Client(private val pm: PackageManager, private val client: ContentProviderClient) : ProviderClient {
        override fun servingPackage(authority: String): String? =
            @Suppress("DEPRECATION") pm.resolveContentProvider(authority, 0)?.packageName

        // hasSigningCertificate exists since API 28 (the D3 Pro runs 33); older = no trusted provider (fail closed).
        override fun hasSigningCertificate(pkg: String, sha256: ByteArray): Boolean =
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.P &&
                pm.hasSigningCertificate(pkg, sha256, PackageManager.CERT_INPUT_SHA256)

        override fun call(method: String, arg: String, extras: Map<String, Any?>?): Map<String, Any?>? {
            val bundle = extras?.let { map ->
                Bundle().apply {
                    for ((k, v) in map) {
                        when (v) {
                            null -> putString(k, null)
                            is String -> putString(k, v)
                            is Long -> putLong(k, v)
                            is Int -> putInt(k, v)
                            is Boolean -> putBoolean(k, v)
                            else -> throw IllegalArgumentException("extra type")
                        }
                    }
                }
            }
            val reply = client.call(method, arg, bundle) ?: return null
            return reply.keySet().associateWith { @Suppress("DEPRECATION") reply.get(it) }
        }

        override fun close() {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) client.close() else @Suppress("DEPRECATION") client.release()
        }
    }
}
