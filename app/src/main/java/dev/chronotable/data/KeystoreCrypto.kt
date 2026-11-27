package dev.chronotable.data

import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyInfo
import android.security.keystore.KeyProperties
import dev.chronotable.core.store.Crypto
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec

/**
 * 用 Android Keystore 里的对称密钥做 AES-GCM 加解密。
 * 密钥不出 TEE/StrongBox，应用数据被拷走也解不开。
 */
object KeystoreCrypto : Crypto {

    private const val KEY_ALIAS = "chronotable_session"
    /** 凭据（账号密码）用独立 alias：日后可单独吊销凭据而不影响会话 Cookie */
    private const val CREDENTIALS_ALIAS = "chronotable_credentials"
    private const val ANDROID_KEYSTORE = "AndroidKeyStore"
    private const val IV_LEN = 12
    private const val TAG_BITS = 128

    /** 迁移只做一次：确认密钥正常、或已经重建过，就不再反复读 Keystore */
    @Volatile
    private var rotationChecked = false

    private fun key(alias: String): SecretKey? = runCatching {
        val ks = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        (ks.getEntry(alias, null) as? KeyStore.SecretKeyEntry)?.secretKey ?: createKey(alias)
    }.getOrNull()

    private fun createKey(alias: String): SecretKey? = runCatching {
        val spec = KeyGenParameterSpec.Builder(
            alias,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)

        // 1.4.1 回退：这里曾经给凭据密钥加 setUnlockedDeviceRequired(true)
        // 和 setInvalidatedByBiometricEnrollment(true)（攻击报告 P0-3）。
        // 前者让**锁屏状态下的后台静默刷新**读不出已存密码，只能退回手工登录；
        // 后者会在用户录入新指纹后让凭据永久失效，是同一类"莫名要重新登录"。
        // 两者都撤掉：记住账号密码是用户明确要求保留的功能，不能为了加固把它废掉。
        // 会话 Cookie 密钥本来就没有任何限制，保持原样。
        KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE).apply {
            init(spec.build())
        }.generateKey()
    }.getOrNull()

    private fun encryptWith(alias: String, plain: ByteArray): ByteArray? = runCatching {
        val k = key(alias) ?: return null
        val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, k) }
        val iv = cipher.iv
        iv + cipher.doFinal(plain)
    }.getOrNull()

    private fun decryptWith(alias: String, cipher: ByteArray): ByteArray? = runCatching {
        if (cipher.size <= IV_LEN) return null
        val k = key(alias) ?: return null
        val c = Cipher.getInstance("AES/GCM/NoPadding").apply {
            init(Cipher.DECRYPT_MODE, k, GCMParameterSpec(TAG_BITS, cipher, 0, IV_LEN))
        }
        c.doFinal(cipher, IV_LEN, cipher.size - IV_LEN)
    }.getOrNull()

    // Crypto 接口：会话 Cookie（保持原 alias 不变，兼容已落盘数据）
    override fun encrypt(plain: ByteArray): ByteArray? = encryptWith(KEY_ALIAS, plain)
    override fun decrypt(cipher: ByteArray): ByteArray? = decryptWith(KEY_ALIAS, cipher)

    /** 凭据专用：独立 alias，与会话隔离 */
    override fun encryptCredentials(plain: ByteArray): ByteArray? = encryptWith(CREDENTIALS_ALIAS, plain)
    override fun decryptCredentials(cipher: ByteArray): ByteArray? = decryptWith(CREDENTIALS_ALIAS, cipher)

    /**
     * 覆盖安装 1.4.0 后的**无损**迁移。
     *
     * 光把 `setUnlockedDeviceRequired` 从 `createKey` 里删掉是不够的：1.4.0 已经
     * 生成并落盘的密钥仍然带这个标志，密钥参数在建好后无法修改。所以读到凭据时
     * 检查一次，若确实受限就删掉旧 alias、用不带限制的参数重建，并把调用方
     * 传回来的**同一份明文**重新加密 —— 用户不用重新登录一次，锁屏刷新也立刻恢复。
     *
     * 传明文而不是让本类去读文件，是为了不把存储路径泄漏进 data 层（[Crypto]
     * 的实现仍然只负责加解密）。
     *
     * @return 需要写回的新密文；密钥正常或检查失败时返回 null
     */
    override fun rotateCredentialsKey(plain: ByteArray): ByteArray? {
        if (rotationChecked) return null
        return runCatching {
            val ks = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
            val entry = ks.getEntry(CREDENTIALS_ALIAS, null) as? KeyStore.SecretKeyEntry
            if (entry == null) {
                rotationChecked = true
                null
            } else if (!isRestricted(entry.secretKey)) {
                rotationChecked = true
                null
            } else {
                ks.deleteEntry(CREDENTIALS_ALIAS)
                val newKey = createKey(CREDENTIALS_ALIAS)
                if (newKey == null) {
                    null
                } else {
                    val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply {
                        init(Cipher.ENCRYPT_MODE, newKey)
                    }
                    rotationChecked = true
                    cipher.iv + cipher.doFinal(plain)
                }
            }
        }.getOrNull()
    }

    /** 1.4.0 给凭据密钥加过的两项限制；读不到 KeyInfo 的机型保守地什么都不做 */
    private fun isRestricted(key: SecretKey): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) return false
        val info = runCatching {
            SecretKeyFactory.getInstance(key.algorithm, ANDROID_KEYSTORE)
                .getKeySpec(key, KeyInfo::class.java) as KeyInfo
        }.getOrNull() ?: return false
        // 用反射取这两个 getter：不同 SDK 平台对它们的 API level 标注不一致
        // （lint 把 isUnlockedDeviceRequired 判成 36.1，而它实际在 28 就有了），
        // 反射既避开 NewApi 检查，也能在取不到方法的老系统上安全降级 ——
        // 判不出来就当作不受限，绝不误删用户密钥。
        return runCatching {
            val unlocked = info.javaClass.getMethod("isUnlockedDeviceRequired")
                .invoke(info) as? Boolean ?: false
            val invalidated = info.javaClass.getMethod("isInvalidatedByBiometricEnrollment")
                .invoke(info) as? Boolean ?: false
            unlocked || invalidated
        }.getOrDefault(false)
    }
}