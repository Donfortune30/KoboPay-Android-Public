package com.kobopay.app.data.auth

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import com.google.gson.Gson
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Persists the auth session with an AES-256/GCM key generated inside the
 * Android Keystore. The key never leaves secure hardware/OS storage, and the
 * ciphertext (token + customer profile) is kept in private SharedPreferences.
 */
class SecureTokenStore(context: Context, private val gson: Gson) {

    private val prefs = context.applicationContext.getSharedPreferences(
        PREFS_NAME,
        Context.MODE_PRIVATE
    )

    private fun getOrCreateKey(): SecretKey {
        val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        (keyStore.getEntry(KEY_ALIAS, null) as? KeyStore.SecretKeyEntry)?.let {
            return it.secretKey
        }
        val generator = KeyGenerator.getInstance(
            KeyProperties.KEY_ALGORITHM_AES,
            ANDROID_KEYSTORE
        )
        generator.init(
            KeyGenParameterSpec.Builder(
                KEY_ALIAS,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build()
        )
        return generator.generateKey()
    }

    private fun encrypt(plainText: String): String {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateKey())
        val iv = cipher.iv
        val cipherText = cipher.doFinal(plainText.toByteArray(Charsets.UTF_8))
        return Base64.encodeToString(iv + cipherText, Base64.NO_WRAP)
    }

    private fun decrypt(payload: String): String? = try {
        val bytes = Base64.decode(payload, Base64.NO_WRAP)
        if (bytes.size <= GCM_IV_LENGTH) {
            null
        } else {
            val iv = bytes.copyOfRange(0, GCM_IV_LENGTH)
            val cipherText = bytes.copyOfRange(GCM_IV_LENGTH, bytes.size)
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(
                Cipher.DECRYPT_MODE,
                getOrCreateKey(),
                GCMParameterSpec(GCM_TAG_BITS, iv)
            )
            String(cipher.doFinal(cipherText), Charsets.UTF_8)
        }
    } catch (exception: Exception) {
        null
    }

    fun save(session: AuthSession) {
        runCatching {
            prefs.edit()
                .putString(KEY_TOKEN, encrypt(session.token))
                .putString(KEY_USER, encrypt(gson.toJson(session.user)))
                .putLong(KEY_EXPIRES_AT, session.expiresAtEpochMs)
                .apply()
        }
    }

    fun load(): AuthSession? {
        val token = prefs.getString(KEY_TOKEN, null)?.let(::decrypt) ?: return null
        val userJson = prefs.getString(KEY_USER, null)?.let(::decrypt) ?: return null
        val expiresAt = prefs.getLong(KEY_EXPIRES_AT, 0L)
        if (expiresAt == 0L) return null
        val user = runCatching {
            gson.fromJson(userJson, User::class.java)
        }.getOrNull() ?: return null
        return AuthSession(token = token, expiresAtEpochMs = expiresAt, user = user)
    }

    fun clear() {
        prefs.edit().clear().apply()
    }

    private companion object {
        const val PREFS_NAME = "kobopay_secure_session"
        const val ANDROID_KEYSTORE = "AndroidKeyStore"
        const val KEY_ALIAS = "kobopay_session_key_v1"
        const val TRANSFORMATION = "AES/GCM/NoPadding"
        const val GCM_IV_LENGTH = 12
        const val GCM_TAG_BITS = 128
        const val KEY_TOKEN = "token"
        const val KEY_USER = "user"
        const val KEY_EXPIRES_AT = "expires_at"
    }
}