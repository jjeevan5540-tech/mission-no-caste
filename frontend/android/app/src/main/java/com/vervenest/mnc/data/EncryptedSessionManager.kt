package com.vervenest.mnc.data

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
 * Production-grade session manager that encrypts the Admin API Session Token
 * using an AES-256 key stored inside the hardware-backed Android KeyStore.
 * Passwords are NEVER stored anywhere on the phone.
 */
object EncryptedSessionManager {
    private const val TAG = "EncryptedSessionManager"
    private const val KEYSTORE_PROVIDER = "AndroidKeyStore"
    private const val KEY_ALIAS = "MNC_Admin_Session_AES_Key"
    private const val PREFS_NAME = "mnc_encrypted_session_prefs"
    private const val KEY_ENCRYPTED_TOKEN = "encrypted_admin_token"
    private const val KEY_ENCRYPTION_IV = "admin_token_iv"
    private const val AES_TRANSFORMATION = "AES/GCM/NoPadding"

    private fun getOrCreateSecretKey(): SecretKey {
        val keyStore = KeyStore.getInstance(KEYSTORE_PROVIDER).apply { load(null) }
        val existingKey = keyStore.getKey(KEY_ALIAS, null) as? SecretKey
        if (existingKey != null) return existingKey

        val keyGenerator = KeyGenerator.getInstance(
            KeyProperties.KEY_ALGORITHM_AES,
            KEYSTORE_PROVIDER
        )
        val keyGenSpec = KeyGenParameterSpec.Builder(
            KEY_ALIAS,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .build()

        keyGenerator.init(keyGenSpec)
        return keyGenerator.generateKey()
    }

    /**
     * Encrypts and saves the admin session token to SharedPreferences.
     */
    fun saveEncryptedAdminToken(context: Context, token: String) {
        val cleanToken = token.trim()
        if (cleanToken.isBlank()) {
            clearEncryptedAdminToken(context)
            return
        }

        try {
            val secretKey = getOrCreateSecretKey()
            val cipher = Cipher.getInstance(AES_TRANSFORMATION)
            cipher.init(Cipher.ENCRYPT_MODE, secretKey)

            val iv = cipher.iv
            val encryptedBytes = cipher.doFinal(cleanToken.toByteArray(Charsets.UTF_8))

            val ivBase64 = Base64.encodeToString(iv, Base64.NO_WRAP)
            val tokenBase64 = Base64.encodeToString(encryptedBytes, Base64.NO_WRAP)

            val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            prefs.edit()
                .putString(KEY_ENCRYPTION_IV, ivBase64)
                .putString(KEY_ENCRYPTED_TOKEN, tokenBase64)
                .apply()

            Log.d(TAG, "Admin session token encrypted and stored securely.")
        } catch (e: Exception) {
            Log.e(TAG, "Failed to encrypt admin token with KeyStore", e)
        }
    }

    /**
     * Retrieves and decrypts the active admin session token.
     * Returns null if no token is saved or if decryption fails.
     */
    fun getEncryptedAdminToken(context: Context): String? {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val ivBase64 = prefs.getString(KEY_ENCRYPTION_IV, null) ?: return null
        val tokenBase64 = prefs.getString(KEY_ENCRYPTED_TOKEN, null) ?: return null

        try {
            val iv = Base64.decode(ivBase64, Base64.NO_WRAP)
            val encryptedBytes = Base64.decode(tokenBase64, Base64.NO_WRAP)

            val secretKey = getOrCreateSecretKey()
            val cipher = Cipher.getInstance(AES_TRANSFORMATION)
            val spec = GCMParameterSpec(128, iv)
            cipher.init(Cipher.DECRYPT_MODE, secretKey, spec)

            val decryptedBytes = cipher.doFinal(encryptedBytes)
            val token = String(decryptedBytes, Charsets.UTF_8).trim()
            return token.ifBlank { null }
        } catch (e: Exception) {
            Log.e(TAG, "Failed to decrypt admin token from KeyStore", e)
            clearEncryptedAdminToken(context)
            return null
        }
    }

    /**
     * Wipes the encrypted session token from the device on logout or 401 token revocation.
     */
    fun clearEncryptedAdminToken(context: Context) {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        prefs.edit()
            .remove(KEY_ENCRYPTION_IV)
            .remove(KEY_ENCRYPTED_TOKEN)
            .apply()
        Log.d(TAG, "Admin encrypted session token cleared from SharedPreferences.")
    }
}
