package dev.airi.app

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import dev.airi.core.relay.DeviceSigner
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.PrivateKey
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import java.util.Base64

/** Device identity for the relay: a non-exportable EC P-256 key in the Android Keystore. */
object KeystoreSigner : DeviceSigner {
    private const val ALIAS = "airi_device_v1"

    private val ks: KeyStore get() = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }

    private fun ensureKey() {
        if (ks.containsAlias(ALIAS)) return
        KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_EC, "AndroidKeyStore").apply {
            initialize(
                KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_SIGN)
                    .setAlgorithmParameterSpec(ECGenParameterSpec("secp256r1"))
                    .setDigests(KeyProperties.DIGEST_SHA256)
                    .build(),
            )
        }.generateKeyPair()
    }

    override val publicKeySpkiB64: String
        get() {
            ensureKey()
            return Base64.getEncoder().encodeToString(ks.getCertificate(ALIAS).publicKey.encoded)
        }

    override fun sign(data: ByteArray): ByteArray {
        ensureKey()
        val key = ks.getKey(ALIAS, null) as PrivateKey
        return Signature.getInstance("SHA256withECDSA").run {
            initSign(key)
            update(data)
            sign()
        }
    }

    /** Forget the identity (after unpairing), so a new pairing gets a new key. */
    fun reset() {
        if (ks.containsAlias(ALIAS)) ks.deleteEntry(ALIAS)
    }
}
