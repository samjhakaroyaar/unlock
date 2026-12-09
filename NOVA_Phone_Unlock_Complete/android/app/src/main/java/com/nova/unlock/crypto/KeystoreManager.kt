package com.nova.unlock.crypto

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.PrivateKey
import java.security.Signature
import java.security.spec.ECGenParameterSpec

/**
 * Manages hardware-backed ECDSA P-256 (secp256r1) keys inside Android Keystore.
 *
 * Supports two signing aliases:
 * - KEY_ALIAS_STRONG: requires BiometricPrompt CryptoObject (Fingerprint / Class 3 Face)
 * - KEY_ALIAS_COMPAT: stays non-exportable inside Android Keystore TEE, gated in app by
 *   BiometricPrompt (BIOMETRIC_STRONG | BIOMETRIC_WEAK) so Class 2 Face Unlock devices work.
 */
object KeystoreManager {
    private const val PROVIDER = "AndroidKeyStore"
    private const val KEY_ALIAS_COMPAT = "nova_phone_unlock_p256_compat"

    fun ensureKeyPair(alias: String = KEY_ALIAS_COMPAT) {
        val ks = KeyStore.getInstance(PROVIDER).apply { load(null) }
        if (ks.containsAlias(alias)) return

        val spec = KeyGenParameterSpec.Builder(
            alias,
            KeyProperties.PURPOSE_SIGN
        )
            .setAlgorithmParameterSpec(ECGenParameterSpec("secp256r1"))
            .setDigests(KeyProperties.DIGEST_SHA256)
            .build()

        val kpg = KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_EC, PROVIDER)
        kpg.initialize(spec)
        kpg.generateKeyPair()
    }

    fun deleteKeyPair(alias: String = KEY_ALIAS_COMPAT) {
        val ks = KeyStore.getInstance(PROVIDER).apply { load(null) }
        if (ks.containsAlias(alias)) {
            ks.deleteEntry(alias)
        }
    }

    /** Returns X.509 SPKI DER public key encoded as URL-safe Base64 without padding (matches Python cryptography). */
    fun publicKeyBase64Url(alias: String = KEY_ALIAS_COMPAT): String {
        ensureKeyPair(alias)
        val ks = KeyStore.getInstance(PROVIDER).apply { load(null) }
        val cert = ks.getCertificate(alias)
            ?: throw IllegalStateException("Keystore certificate missing for $alias")
        return encodeBase64Url(cert.publicKey.encoded)
    }

    fun createInitializedSignature(alias: String = KEY_ALIAS_COMPAT): Signature {
        ensureKeyPair(alias)
        val ks = KeyStore.getInstance(PROVIDER).apply { load(null) }
        val privateKey = ks.getKey(alias, null) as PrivateKey
        return Signature.getInstance("SHA256withECDSA").apply {
            initSign(privateKey)
        }
    }

    fun signBytes(data: ByteArray, alias: String = KEY_ALIAS_COMPAT): String {
        val sig = createInitializedSignature(alias)
        sig.update(data)
        return encodeBase64Url(sig.sign())
    }

    fun signWithSignatureObject(sig: Signature, data: ByteArray): String {
        sig.update(data)
        return encodeBase64Url(sig.sign())
    }

    fun encodeBase64Url(bytes: ByteArray): String {
        return Base64.encodeToString(bytes, Base64.URL_SAFE or Base64.NO_PADDING or Base64.NO_WRAP)
    }
}
