package com.itszain.skydroid.core

import android.content.Context
import android.content.SharedPreferences
import android.provider.Settings
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import com.itszain.skydroid.api.sanitizeApiKey
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * App configuration backed by SharedPreferences.
 * The Gemini API key is encrypted at rest with an Android Keystore AES-GCM key.
 */
class Prefs(context: Context) {
    private val appContext = context.applicationContext
    val sp: SharedPreferences = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    var decisionModel: String
        get() = sp.getString(KEY_DECISION_MODEL, MODEL_DECISION_2) ?: MODEL_DECISION_2
        set(value) = sp.edit().putString(KEY_DECISION_MODEL, value).apply()

    var textModel: String
        get() = sp.getString(KEY_TEXT_MODEL, DEFAULT_TEXT_MODEL) ?: DEFAULT_TEXT_MODEL
        set(value) = sp.edit().putString(KEY_TEXT_MODEL, value.trim().ifEmpty { DEFAULT_TEXT_MODEL }).apply()

    var speedMode: String
        get() = sp.getString(KEY_SPEED_MODE, SPEED_DEFAULT) ?: SPEED_DEFAULT
        set(value) = sp.edit().putString(KEY_SPEED_MODE, value).apply()

    /** How long the on-screen cursor takes to glide to the target. Lower is faster. */
    var cursorDurationMs: Int
        get() = sp.getInt(KEY_CURSOR_MS, 170).coerceIn(40, 700)
        set(value) = sp.edit().putInt(KEY_CURSOR_MS, value.coerceIn(40, 700)).apply()

    var maxSteps: Int
        get() = sp.getInt(KEY_MAX_STEPS, 25).coerceIn(5, 60)
        set(value) = sp.edit().putInt(KEY_MAX_STEPS, value.coerceIn(5, 60)).apply()

    var confirmSensitive: Boolean
        get() = sp.getBoolean(KEY_CONFIRM_SENSITIVE, true)
        set(value) = sp.edit().putBoolean(KEY_CONFIRM_SENSITIVE, value).apply()

    var reviewEveryStep: Boolean
        get() = sp.getBoolean(KEY_REVIEW_EVERY_STEP, false)
        set(value) = sp.edit().putBoolean(KEY_REVIEW_EVERY_STEP, value).apply()

    var voiceReplies: Boolean
        get() = sp.getBoolean(KEY_VOICE_REPLIES, true)
        set(value) = sp.edit().putBoolean(KEY_VOICE_REPLIES, value).apply()

    var autoSendVoice: Boolean
        get() = sp.getBoolean(KEY_AUTO_SEND_VOICE, true)
        set(value) = sp.edit().putBoolean(KEY_AUTO_SEND_VOICE, value).apply()

    /** Keep the microphone service listening between tasks for a continuous conversation. */
    var handsFreeVoice: Boolean
        get() = sp.getBoolean(KEY_HANDS_FREE_VOICE, true)
        set(value) = sp.edit().putBoolean(KEY_HANDS_FREE_VOICE, value).apply()

    /** Start safe app-opening clauses while the user is still speaking the rest of the sentence. */
    var eagerVoice: Boolean
        get() = sp.getBoolean(KEY_EAGER_VOICE, true)
        set(value) = sp.edit().putBoolean(KEY_EAGER_VOICE, value).apply()

    /** Set once the user has started the voice conversation; lets the app re-arm it on open. */
    var voiceEnabled: Boolean
        get() = sp.getBoolean(KEY_VOICE_ENABLED, true)
        set(value) = sp.edit().putBoolean(KEY_VOICE_ENABLED, value).apply()

    /** Speech-to-text backend: auto (Live WS -> Flash VAD -> Android), gemini_flash, or android. */
    var sttEngine: String
        get() = sp.getString(KEY_STT_ENGINE, STT_AUTO) ?: STT_AUTO
        set(value) = sp.edit().putString(KEY_STT_ENGINE, value).apply()

    /** Gemini streaming STT model (default: gemini-transcribe-live-1). */
    var sttLiveModel: String
        get() = sp.getString(KEY_STT_LIVE_MODEL, DEFAULT_STT_LIVE_MODEL) ?: DEFAULT_STT_LIVE_MODEL
        set(value) = sp.edit().putString(KEY_STT_LIVE_MODEL, value.trim().ifEmpty { DEFAULT_STT_LIVE_MODEL }).apply()

    /** Gemini Flash VAD STT fallback model (default: gemini-3.5-flash-lite). */
    var sttFlashModel: String
        get() = sp.getString(KEY_STT_FLASH_MODEL, DEFAULT_STT_FLASH_MODEL) ?: DEFAULT_STT_FLASH_MODEL
        set(value) = sp.edit().putString(KEY_STT_FLASH_MODEL, value.trim().ifEmpty { DEFAULT_STT_FLASH_MODEL }).apply()

    /** Spoken language hint: "auto" (default), "ar-SA", or "en-US". */
    var sttLanguage: String
        get() = sp.getString(KEY_STT_LANGUAGE, STT_LANG_AUTO) ?: STT_LANG_AUTO
        set(value) = sp.edit().putString(KEY_STT_LANGUAGE, value).apply()

    /** Minimal non-clickable floating circle at the bottom displaying live speech text. */
    var showVoiceOrb: Boolean
        get() = sp.getBoolean(KEY_SHOW_VOICE_ORB, true)
        set(value) = sp.edit().putBoolean(KEY_SHOW_VOICE_ORB, value).apply()

    /** Optional draggable side bubble to open the text panel manually (off by default: orb is click-free). */
    var showBubble: Boolean
        get() = sp.getBoolean(KEY_SHOW_BUBBLE, false)
        set(value) = sp.edit().putBoolean(KEY_SHOW_BUBBLE, value).apply()

    /**
     * Patient pacing for slow devices: longer quiet windows and timeouts after every action so
     * the engine never screenshots a screen that is still loading or animating.
     */
    var patientMode: Boolean
        get() = sp.getBoolean(KEY_PATIENT_MODE, true)
        set(value) = sp.edit().putBoolean(KEY_PATIENT_MODE, value).apply()

    var apiKey: String
        get() = sanitizeApiKey(SecretStore.decrypt(sp.getString(KEY_API_KEY_ENC, null)))
        set(value) {
            val clean = sanitizeApiKey(value)
            val encrypted = SecretStore.encrypt(clean)
            sp.edit().putString(KEY_API_KEY_ENC, encrypted).apply()
        }

    val isFastest: Boolean get() = speedMode == SPEED_FASTEST

    companion object {
        const val MODEL_DECISION_2 = "gemini-decision-2"
        const val MODEL_DECISION_1 = "gemini-decision-1"
        const val DEFAULT_TEXT_MODEL = "gemini-4-hydrogen"
        const val DEFAULT_STT_LIVE_MODEL = "gemini-transcribe-live-1"
        const val DEFAULT_STT_FLASH_MODEL = "gemini-3.5-flash-lite"
        const val STT_AUTO = "auto"
        const val STT_GEMINI_FLASH = "gemini_flash"
        const val STT_ANDROID = "android"
        const val STT_LANG_AUTO = "auto"
        const val STT_LANG_AR = "ar-SA"
        const val STT_LANG_EN = "en-US"
        const val SPEED_DEFAULT = "default"
        const val SPEED_FASTEST = "fastest"

        private const val KEY_DECISION_MODEL = "decision_model"
        private const val KEY_TEXT_MODEL = "text_model"
        private const val KEY_SPEED_MODE = "speed_mode"
        private const val KEY_CURSOR_MS = "cursor_ms"
        private const val KEY_MAX_STEPS = "max_steps"
        private const val KEY_CONFIRM_SENSITIVE = "confirm_sensitive"
        private const val KEY_REVIEW_EVERY_STEP = "review_every_step"
        private const val KEY_VOICE_REPLIES = "voice_replies"
        private const val KEY_AUTO_SEND_VOICE = "auto_send_voice"
        private const val KEY_HANDS_FREE_VOICE = "hands_free_voice"
        private const val KEY_EAGER_VOICE = "eager_voice"
        private const val KEY_VOICE_ENABLED = "voice_enabled"
        const val KEY_STT_ENGINE = "stt_engine"
        const val KEY_STT_LIVE_MODEL = "stt_live_model"
        const val KEY_STT_FLASH_MODEL = "stt_flash_model"
        const val KEY_STT_LANGUAGE = "stt_language"
        private const val KEY_PATIENT_MODE = "patient_mode"
        const val PREFS_NAME = "skydroid_prefs"
        const val KEY_SHOW_BUBBLE = "show_bubble"
        const val KEY_SHOW_VOICE_ORB = "show_voice_orb"
        const val KEY_API_KEY_ENC = "api_key_enc"
        private const val KEYSTORE = "AndroidKeyStore"
        private const val KEY_ALIAS = "skydroid_master_key"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
        private const val GCM_TAG_BITS = 128

        fun isAccessibilityServiceEnabled(context: Context): Boolean {
            val expected = "${context.packageName}/${com.itszain.skydroid.service.SkyAccessibilityService::class.java.name}"
            val short = "${context.packageName}/.service.SkyAccessibilityService"
            val enabled = Settings.Secure.getString(
                context.contentResolver,
                Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
            ) ?: return false
            return enabled.split(':').any { it.equals(expected, ignoreCase = true) || it.equals(short, ignoreCase = true) }
        }
    }
}

private object SecretStore {
    private fun getOrCreateKey(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getEntry("skydroid_master_key", null) as? KeyStore.SecretKeyEntry)?.let { return it.secretKey }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        val spec = KeyGenParameterSpec.Builder(
            "skydroid_master_key",
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .build()
        generator.init(spec)
        return generator.generateKey()
    }

    fun encrypt(plain: String): String? {
        if (plain.isEmpty()) return null
        return try {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, getOrCreateKey())
            val iv = cipher.iv
            val ct = cipher.doFinal(plain.toByteArray(Charsets.UTF_8))
            val out = ByteArray(1 + iv.size + ct.size)
            out[0] = iv.size.toByte()
            System.arraycopy(iv, 0, out, 1, iv.size)
            System.arraycopy(ct, 0, out, 1 + iv.size, ct.size)
            Base64.encodeToString(out, Base64.NO_WRAP)
        } catch (t: Throwable) {
            null
        }
    }

    fun decrypt(encoded: String?): String {
        if (encoded.isNullOrEmpty()) return ""
        return try {
            val data = Base64.decode(encoded, Base64.NO_WRAP)
            val ivSize = data[0].toInt() and 0xFF
            val iv = data.copyOfRange(1, 1 + ivSize)
            val ct = data.copyOfRange(1 + ivSize, data.size)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, getOrCreateKey(), GCMParameterSpec(128, iv))
            String(cipher.doFinal(ct), Charsets.UTF_8)
        } catch (t: Throwable) {
            ""
        }
    }
}
