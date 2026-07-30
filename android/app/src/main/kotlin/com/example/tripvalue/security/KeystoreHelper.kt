package com.example.tripvalue.security

import android.content.Context
import android.content.SharedPreferences
import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.nio.charset.StandardCharsets
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Android Keystore-backed secret storage scaffold.
 * No sensitive Android-side tokens exist today; use this for future native secrets.
 */
object KeystoreHelper {
    private const val PREFS_NAME = "TripValueSecurePrefs"
    private const val ANDROID_KEYSTORE = "AndroidKeyStore"
    private const val KEY_ALIAS = "tripvalue_secure_master"
    private const val TRANSFORMATION = "AES/GCM/NoPadding"
    private const val GCM_TAG_BITS = 128

    private fun prefs(context: Context): SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun putSecret(context: Context, key: String, value: String) {
        val encrypted = encrypt(value.toByteArray(StandardCharsets.UTF_8))
        prefs(context).edit()
            .putString(encodeKey(key), encrypted.payload)
            .putString(encodeKey("${key}_iv"), encrypted.iv)
            .apply()
    }

    fun getSecret(context: Context, key: String): String? {
        val store = prefs(context)
        val payload = store.getString(encodeKey(key), null) ?: return null
        val iv = store.getString(encodeKey("${key}_iv"), null) ?: return null
        return try {
            String(decrypt(payload, iv), StandardCharsets.UTF_8)
        } catch (_: Exception) {
            null
        }
    }

    fun removeSecret(context: Context, key: String) {
        prefs(context).edit()
            .remove(encodeKey(key))
            .remove(encodeKey("${key}_iv"))
            .apply()
    }

    fun hasSecret(context: Context, key: String): Boolean =
        prefs(context).contains(encodeKey(key))

    private fun encodeKey(key: String): String = "sec_${key.hashCode() and 0x7FFFFFFF}"

    private data class EncryptedPayload(val payload: String, val iv: String)

    private fun encrypt(plain: ByteArray): EncryptedPayload {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, masterKey())
        val encrypted = cipher.doFinal(plain)
        val iv = Base64.encodeToString(cipher.iv, Base64.NO_WRAP)
        val payload = Base64.encodeToString(encrypted, Base64.NO_WRAP)
        return EncryptedPayload(payload, iv)
    }

    private fun decrypt(payloadBase64: String, ivBase64: String): ByteArray {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        val iv = Base64.decode(ivBase64, Base64.NO_WRAP)
        cipher.init(Cipher.DECRYPT_MODE, masterKey(), GCMParameterSpec(GCM_TAG_BITS, iv))
        return cipher.doFinal(Base64.decode(payloadBase64, Base64.NO_WRAP))
    }

    private fun masterKey(): SecretKey {
        val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        val existing = keyStore.getKey(KEY_ALIAS, null) as? SecretKey
        if (existing != null) return existing

        val generator = KeyGenerator.getInstance("AES", ANDROID_KEYSTORE)
        val spec = KeyGenParameterSpec.Builder(
            KEY_ALIAS,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .apply {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                    setUnlockedDeviceRequired(false)
                }
            }
            .build()
        generator.init(spec)
        return generator.generateKey()
    }
}
