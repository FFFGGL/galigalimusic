package com.galigalimusic.data.remote

import android.content.Context
import android.util.Base64

/**
 * AList（WebDAV）连接配置，存私有 prefs。
 *
 * E-07：密码经 [CredentialCipher]（Android Keystore AES-256-GCM 设备密钥）加密后落盘，不再明文存储；
 * 旧版明文在首次读取时自动迁移为密文。
 */
object ExternalSources {
    private const val PREFS = "external_sources"
    private const val KEY_URL = "alist_url"
    private const val KEY_USER = "alist_user"
    private const val KEY_PASS = "alist_pass"

    fun getUrl(context: Context): String =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY_URL, "").orEmpty().trimEnd('/')

    fun getUser(context: Context): String =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY_USER, "").orEmpty()

    fun getPass(context: Context): String {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val stored = prefs.getString(KEY_PASS, "").orEmpty()
        return when {
            stored.isEmpty() -> ""
            // 旧版明文：读时即迁移为密文
            !stored.startsWith(CredentialCipher.PREFIX) -> {
                runCatching { CredentialCipher.encrypt(stored) }
                    .getOrNull()?.let { prefs.edit().putString(KEY_PASS, it).apply() }
                stored
            }
            else -> CredentialCipher.decrypt(stored) ?: ""
        }
    }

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

    fun isConfigured(context: Context): Boolean = getUrl(context).startsWith("http")

    /** WebDAV 基地址 = 服务器地址 + /dav */
    fun davBase(context: Context): String = getUrl(context) + "/dav"

    /** Basic 认证头；未配置用户名时返回空 map（AList 匿名目录也能浏览） */
    fun authHeaders(context: Context): Map<String, String> {
        val user = getUser(context)
        val pass = getPass(context)
        if (user.isEmpty() && pass.isEmpty()) return emptyMap()
        val raw = "$user:$pass"
        val token = Base64.encodeToString(raw.toByteArray(Charsets.UTF_8), Base64.NO_WRAP)
        return mapOf("Authorization" to "Basic $token")
    }
}
