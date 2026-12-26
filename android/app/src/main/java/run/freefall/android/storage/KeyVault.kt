package run.freefall.android.storage

import android.content.Context
import android.content.SharedPreferences
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import run.freefall.android.model.AgentSettings
import run.freefall.android.model.AiProvider
import run.freefall.android.model.RunMode
import run.freefall.android.model.SttProvider

/**
 * Stores each user's own API keys locally using Android Keystore-backed
 * EncryptedSharedPreferences. Keys never leave the device except in direct
 * HTTPS requests to the provider the user selected.
 */
class KeyVault(context: Context) {
    private val prefs: SharedPreferences = createEncryptedPrefs(context.applicationContext)

    private fun createEncryptedPrefs(appContext: Context): SharedPreferences {
        val masterKey = MasterKey.Builder(appContext)
            .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
            .build()
        return EncryptedSharedPreferences.create(
            appContext,
            "freefall_byok_vault",
            masterKey,
            EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
            EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM,
        )
    }

    fun getApiKey(provider: AiProvider): String =
        prefs.getString("key_${provider.id}", "").orEmpty().trim()

    fun setApiKey(provider: AiProvider, key: String) {
        prefs.edit().putString("key_${provider.id}", key.trim()).apply()
    }

    fun hasKey(provider: AiProvider): Boolean =
        !provider.requiresKey || getApiKey(provider).isNotEmpty()

    fun getModel(provider: AiProvider): String =
        prefs.getString("model_${provider.id}", null)?.takeIf { it.isNotBlank() }
            ?: provider.defaultModel

    fun setModel(provider: AiProvider, model: String) {
        val clean = model.trim().ifEmpty { provider.defaultModel }
        prefs.edit().putString("model_${provider.id}", clean).apply()
    }

    fun loadSettings(): AgentSettings {
        val provider = AiProvider.fromId(prefs.getString("active_provider", AiProvider.GEMINI.id))
        return AgentSettings(
            provider = provider,
            model = getModel(provider),
            customBaseUrl = prefs.getString("custom_base_url", "http://127.0.0.1:11434/v1")
                .orEmpty()
                .ifBlank { "http://127.0.0.1:11434/v1" },
            sttProvider = SttProvider.fromId(prefs.getString("stt_provider", SttProvider.ANDROID_SPEECH.id)),
            runMode = RunMode.fromId(prefs.getString("run_mode", RunMode.DRY_RUN.id)),
            confirmRiskyActions = prefs.getBoolean("confirm_risky", true),
            maxTurns = prefs.getInt("max_turns", 12).coerceIn(3, 30),
            languageCode = prefs.getString("language_code", "").orEmpty().trim(),
        )
    }

    fun saveSettings(settings: AgentSettings) {
        prefs.edit()
            .putString("active_provider", settings.provider.id)
            .putString("model_${settings.provider.id}", settings.model.trim().ifEmpty { settings.provider.defaultModel })
            .putString("custom_base_url", settings.customBaseUrl.trim())
            .putString("stt_provider", settings.sttProvider.id)
            .putString("run_mode", settings.runMode.id)
            .putBoolean("confirm_risky", settings.confirmRiskyActions)
            .putInt("max_turns", settings.maxTurns.coerceIn(3, 30))
            .putString("language_code", settings.languageCode.trim())
            .apply()
    }

    /** Scrubs all saved secrets from any error string before logging or display. */
    fun redact(text: String): String {
        var out = text
        for (p in AiProvider.entries) {
            val k = getApiKey(p)
            if (k.length >= 6) {
                out = out.replace(k, "[REDACTED_${p.id.uppercase()}_KEY]")
            }
        }
        return out
    }
}
