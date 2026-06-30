package com.kai.esphome.data

import android.content.Context
import android.content.SharedPreferences
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKeys

/**
 * Encrypted storage for the HA long-lived access token.
 * Encrypted storage for the HA long-lived access token.
 *
 * Uses AES-256 GCM encryption backed by Android Keystore so the token
 * is never stored in plain text on disk.
 */
class TokenStore(context: Context) {

    private val prefs: SharedPreferences by lazy {
        val masterKeyAlias = MasterKeys.getOrCreate(MasterKeys.AES256_GCM_SPEC)
        EncryptedSharedPreferences.create(
            "esphome_secure_prefs",
            masterKeyAlias,
            context,
            EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
            EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM,
        )
    }

    var haToken: String
        get() = prefs.getString(KEY_HA_TOKEN, "") ?: ""
        set(value) = prefs.edit().putString(KEY_HA_TOKEN, value).apply()

    /** Immich API key — kept here (encrypted) rather than as an ESPHome
     * entity so it never lands in HA's recorder/logs. */
    var immichApiKey: String
        get() = prefs.getString(KEY_IMMICH_API_KEY, "") ?: ""
        set(value) = prefs.edit().putString(KEY_IMMICH_API_KEY, value).apply()

    private companion object {
        private const val KEY_HA_TOKEN = "ha_token"
        private const val KEY_IMMICH_API_KEY = "immich_api_key"
    }
}
