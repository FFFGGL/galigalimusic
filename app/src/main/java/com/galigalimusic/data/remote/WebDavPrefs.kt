package com.galigalimusic.data.remote

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import android.util.Log
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * WebDAV 备份配置（地址/账号/密码/自动备份开关）。
 *
 * E-07：密码经 [CredentialCipher]（Android Keystore AES-256-GCM 设备密钥）加密后落盘，不再明文存储；
 * 旧版明文在首次读取时自动迁移为密文。
 */
object WebDavPrefs {

    private const val PREFS = "webdav_prefs"
    private const val KEY_URL = "url"
    private const val KEY_USER = "user"
    private const val KEY_PASS = "pass"
    private const val KEY_AUTO = "auto_backup"

    fun url(context: Context) =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY_URL, "").orEmpty()

    fun user(context: Context) =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY_USER, "").orEmpty()

    fun pass(context: Context): String {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val stored = prefs.getString(KEY_PASS, "").orEmpty()
        return when {
            stored.isEmpty() -> ""
            // 旧版明文：读时即迁移为密文，不让明文继续留在磁盘上
            !stored.startsWith(CredentialCipher.PREFIX) -> {
                runCatching { CredentialCipher.encrypt(stored) }
                    .getOrNull()?.let { prefs.edit().putString(KEY_PASS, it).apply() }
                stored
            }
            else -> CredentialCipher.decrypt(stored) ?: ""
        }
    }

    fun autoBackup(context: Context) =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY_AUTO, false)

    fun isConfigured(context: Context): Boolean =
        url(context).isNotBlank() && user(context).isNotBlank() && pass(context).isNotBlank()

    /** @return 密码是否成功加密落盘；系统 Keystore 不可用时返回 false（不落明文） */
    fun save(context: Context, url: String, user: String, pass: String): Boolean {
        val encrypted = runCatching { CredentialCipher.encrypt(pass) }.getOrNull() ?: return false
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString(KEY_URL, url.trim().trimEnd('/'))
            .putString(KEY_USER, user.trim())
            .putString(KEY_PASS, encrypted)
            .apply()
        return true
    }

    fun setAutoBackup(context: Context, on: Boolean) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putBoolean(KEY_AUTO, on)
            .apply()
    }
}

/**
 * 凭据加解密：Android Keystore 内的 AES-256-GCM 设备密钥（不可导出，硬件支持时受 TEE/StrongBox 保护）。
 *
 * 密文格式：`enc:v1:` + Base64( ivLen(1B) | iv | ciphertext+tag )，每次写入使用随机 IV。
 * 工程未引入 androidx.security:security-crypto（EncryptedSharedPreferences），且不改动 build.gradle，
 * 因此用 Keystore + AES/GCM 做等价实现：拿到 shared_prefs 文件也读不到明文密码。
 */
internal object CredentialCipher {
    const val PREFIX = "enc:v1:"
    private const val KEY_ALIAS = "galigali_cred_aes_v1"
    private const val TAG_BITS = 128
    private const val TAG = "CredCipher"

    private fun secretKey(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        val entry = ks.getEntry(KEY_ALIAS, null) as? KeyStore.SecretKeyEntry
        if (entry != null) return entry.secretKey
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        generator.init(
            KeyGenParameterSpec.Builder(
                KEY_ALIAS,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build(),
        )
        return generator.generateKey()
    }

    /** 明文 -> 密文；空串原样返回（表示未配置）。Keystore 不可用时抛异常，由调用方处理。 */
    fun encrypt(plain: String): String {
        if (plain.isEmpty()) return ""
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, secretKey())
        val iv = cipher.iv
        val body = cipher.doFinal(plain.toByteArray(Charsets.UTF_8))
        val packed = ByteArray(1 + iv.size + body.size)
        packed[0] = iv.size.toByte()
        System.arraycopy(iv, 0, packed, 1, iv.size)
        System.arraycopy(body, 0, packed, 1 + iv.size, body.size)
        return PREFIX + Base64.encodeToString(packed, Base64.NO_WRAP)
    }

    /** 密文 -> 明文；格式非法 / 密钥失效时返回 null（调用方按未配置处理，绝不回退明文）。 */
    fun decrypt(stored: String): String? {
        if (!stored.startsWith(PREFIX)) return null
        return try {
            val packed = Base64.decode(stored.removePrefix(PREFIX), Base64.NO_WRAP)
            val ivLen = packed[0].toInt() and 0xFF
            if (ivLen !in 12..16 || packed.size <= 1 + ivLen) return null
            val iv = packed.copyOfRange(1, 1 + ivLen)
            val body = packed.copyOfRange(1 + ivLen, packed.size)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, secretKey(), GCMParameterSpec(TAG_BITS, iv))
            String(cipher.doFinal(body), Charsets.UTF_8)
        } catch (e: Exception) {
            Log.w(TAG, "credential decrypt failed", e)
            null
        }
    }
}
