package com.persona.android.network

import android.content.Context
import android.content.SharedPreferences
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import com.persona.android.model.WebChatIds

/**
 * Encrypted local store for server URL, session cookies, credentials hint, and UI preferences.
 */
class SecurePrefs(context: Context) {

    private val prefs: SharedPreferences = runCatching {
        val masterKey = MasterKey.Builder(context)
            .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
            .build()
        EncryptedSharedPreferences.create(
            context,
            "persona_secure_prefs",
            masterKey,
            EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
            EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
        )
    }.getOrElse {
        context.getSharedPreferences("persona_prefs_fallback", Context.MODE_PRIVATE)
    }

    var serverUrl: String
        get() = prefs.getString(KEY_SERVER_URL, DEFAULT_SERVER_URL) ?: DEFAULT_SERVER_URL
        set(value) = prefs.edit().putString(KEY_SERVER_URL, value.trim().trimEnd('/')).apply()

    var username: String
        get() = prefs.getString(KEY_USERNAME, "") ?: ""
        set(value) = prefs.edit().putString(KEY_USERNAME, value.trim()).apply()

    var sessionCookieHeader: String?
        get() = prefs.getString(KEY_COOKIE, null)
        set(value) {
            if (value == null) prefs.edit().remove(KEY_COOKIE).apply()
            else prefs.edit().putString(KEY_COOKIE, value).apply()
        }

    var oledBlackMode: Boolean
        get() = prefs.getBoolean(KEY_OLED_MODE, true)
        set(value) = prefs.edit().putBoolean(KEY_OLED_MODE, value).apply()

    var speakReplies: Boolean
        get() = prefs.getBoolean(KEY_SPEAK_REPLIES, false)
        set(value) = prefs.edit().putBoolean(KEY_SPEAK_REPLIES, value).apply()

    var lastSessionId: String?
        get() = WebChatIds.normalizeOrNull(prefs.getString(KEY_LAST_SESSION, null))
        set(value) {
            val valid = WebChatIds.normalizeOrNull(value)
            if (valid == null) prefs.edit().remove(KEY_LAST_SESSION).apply()
            else prefs.edit().putString(KEY_LAST_SESSION, valid).apply()
        }

    fun clearSession() {
        prefs.edit().remove(KEY_COOKIE).apply()
    }

    companion object {
        const val DEFAULT_SERVER_URL = ""
        private const val KEY_SERVER_URL = "server_url"
        private const val KEY_USERNAME = "username"
        private const val KEY_COOKIE = "session_cookie"
        private const val KEY_OLED_MODE = "oled_black_mode"
        private const val KEY_SPEAK_REPLIES = "speak_replies"
        private const val KEY_LAST_SESSION = "last_session_id"
    }
}
