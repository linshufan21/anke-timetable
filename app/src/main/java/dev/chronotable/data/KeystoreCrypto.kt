package dev.chronotable.data

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import dev.chronotable.core.store.Crypto
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * 用 Android Keystore 里的对称密钥做 AES-GCM 加解密。
 * 密钥不出 TEE/StrongBox，应用数据被拷走也解不开。
 */
object KeystoreCrypto : Crypto {

    private const val KEY_ALIAS = "chronotable_session"
    private const val ANDROID_KEYSTORE = "AndroidKeyStore"
    private const val IV_LEN = 12
    private const val TAG_BITS = 128

    private fun key(): SecretKey? = runCatching {
        val ks = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        (ks.getEntry(KEY_ALIAS, null) as? KeyStore.SecretKeyEntry)?.secretKey ?: createKey()
    }.getOrNull()

    private fun createKey(): SecretKey? = runCatching {
        KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE).apply {
            init(
                KeyGenParameterSpec.Builder(
                    KEY_ALIAS,
                    KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
                )
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .setKeySize(256)
                    .build(),
            )
        }.generateKey()
    }.getOrNull()

    override fun encrypt(plain: ByteArray): ByteArray? = runCatching {
        val k = key() ?: return null
        val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, k) }
        val iv = cipher.iv
        iv + cipher.doFinal(plain)
    }.getOrNull()

    override fun decrypt(cipher: ByteArray): ByteArray? = runCatching {
        if (cipher.size <= IV_LEN) return null
        val k = key() ?: return null
        val c = Cipher.getInstance("AES/GCM/NoPadding").apply {
            init(Cipher.DECRYPT_MODE, k, GCMParameterSpec(TAG_BITS, cipher, 0, IV_LEN))
        }
        c.doFinal(cipher, IV_LEN, cipher.size - IV_LEN)
    }.getOrNull()
}