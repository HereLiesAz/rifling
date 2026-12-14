package com.azzahid.jezail.features.managers

import java.io.File
import java.security.KeyStore
import java.security.PrivateKey
import java.security.cert.X509Certificate

/** Loads a developer-supplied PKCS#12 keystore into memory for one signing operation. Nothing is stored. */
internal object KeystoreSigner {
    const val MAX_KEYSTORE_BYTES = 1L * 1024 * 1024

    /**
     * [alias] may be omitted when the keystore holds exactly one key. The caller owns the passphrase arrays and
     * should clear them afterwards; this function keeps no copy.
     */
    fun load(keystore: File, storePassphrase: CharArray, alias: String? = null, keyPassphrase: CharArray = storePassphrase): SigningConfig {
        require(keystore.isFile && keystore.length() in 1..MAX_KEYSTORE_BYTES) { "Unsupported keystore file" }
        val store = KeyStore.getInstance("PKCS12")
        keystore.inputStream().use { store.load(it, storePassphrase) }
        val keyAliases = store.aliases().toList().filter { store.isKeyEntry(it) }
        val chosen = alias ?: keyAliases.singleOrNull() ?: throw IllegalArgumentException("Choose one of: ${keyAliases.joinToString()}")
        require(chosen in keyAliases) { "No such key alias" }
        val key = store.getKey(chosen, keyPassphrase) as? PrivateKey ?: throw IllegalArgumentException("Not a private key")
        val chain = store.getCertificateChain(chosen)?.filterIsInstance<X509Certificate>().orEmpty()
        require(chain.isNotEmpty()) { "The key has no certificate" }
        return SigningConfig(key, chain)
    }
}
