package com.packagedock.app.data.settings

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import com.yunx.app.data.network.SharePlatform
import java.security.KeyStore
import java.util.concurrent.ConcurrentHashMap
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

class CloudCredentialStore(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun get(platform: SharePlatform): String? {
        val encoded = prefs.getString(prefKey(platform), null) ?: return null
        return runCatching { decrypt(platform, encoded) }
            .onFailure { clear(platform) }
            .getOrNull()
            ?.takeIf { it.isNotBlank() }
    }

    /** Runtime credential used for resolver calls; falls back to persisted encrypted storage. */
    fun getForRequest(platform: SharePlatform): String? =
        sessionCredentials[platform]?.takeIf { it.isNotBlank() } ?: get(platform)

    /** Keeps an unsaved credential only for this process lifetime. */
    fun rememberSession(platform: SharePlatform, raw: String?) {
        val value = raw?.trim().orEmpty()
        if (value.isEmpty()) sessionCredentials.remove(platform)
        else sessionCredentials[platform] = value
    }

    fun clearSession(platform: SharePlatform) {
        sessionCredentials.remove(platform)
    }

    fun save(platform: SharePlatform, raw: String) {
        val value = raw.trim()
        if (value.isEmpty()) {
            clear(platform)
            return
        }
        prefs.edit().putString(prefKey(platform), encrypt(platform, value)).apply()
    }

    fun clear(platform: SharePlatform) {
        sessionCredentials.remove(platform)
        prefs.edit().remove(prefKey(platform)).apply()
        runCatching {
            val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
            if (keyStore.containsAlias(alias(platform))) keyStore.deleteEntry(alias(platform))
        }
    }

    private fun secretKey(platform: SharePlatform): SecretKey {
        val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        (keyStore.getKey(alias(platform), null) as? SecretKey)?.let { return it }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
        val spec = KeyGenParameterSpec.Builder(
            alias(platform),
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .build()
        generator.init(spec)
        return generator.generateKey()
    }

    private fun encrypt(platform: SharePlatform, plain: String): String {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, secretKey(platform))
        val ciphertext = cipher.doFinal(plain.toByteArray(Charsets.UTF_8))
        return Base64.encodeToString(cipher.iv, Base64.NO_WRAP) + ":" +
            Base64.encodeToString(ciphertext, Base64.NO_WRAP)
    }

    private fun decrypt(platform: SharePlatform, encoded: String): String {
        val parts = encoded.split(':', limit = 2)
        require(parts.size == 2) { "Invalid encrypted credential" }
        val iv = Base64.decode(parts[0], Base64.NO_WRAP)
        val ciphertext = Base64.decode(parts[1], Base64.NO_WRAP)
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, secretKey(platform), GCMParameterSpec(128, iv))
        return String(cipher.doFinal(ciphertext), Charsets.UTF_8)
    }

    private fun prefKey(platform: SharePlatform): String = "credential_${platform.name}"
    private fun alias(platform: SharePlatform): String = "packagedock.cloud_${platform.name.lowercase()}"

    private companion object {
        val sessionCredentials = ConcurrentHashMap<SharePlatform, String>()
        const val ANDROID_KEYSTORE = "AndroidKeyStore"
        const val PREFS_NAME = "secure_cloud_credentials"
        const val TRANSFORMATION = "AES/GCM/NoPadding"
    }
}
