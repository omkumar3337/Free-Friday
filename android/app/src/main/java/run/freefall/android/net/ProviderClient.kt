package run.freefall.android.net

import android.util.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import run.freefall.android.model.AgentSettings
import run.freefall.android.model.AiProvider
import run.freefall.android.model.SttProvider
import run.freefall.android.storage.KeyVault
import java.io.IOException
import java.util.concurrent.TimeUnit

class ProviderException(message: String) : IOException(message)

class ProviderClient(private val vault: KeyVault) {
    private val http = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(45, TimeUnit.SECONDS)
        .writeTimeout(30, TimeUnit.SECONDS)
        .build()

    private val jsonMedia = "application/json; charset=utf-8".toMediaType()

    suspend fun ping(settings: AgentSettings): String = withContext(Dispatchers.IO) {
        if (settings.provider == AiProvider.DEMO) {
            return@withContext "Offline Demo ready (no API key required)"
        }
        val key = vault.getApiKey(settings.provider)
        if (settings.provider.requiresKey && key.isBlank()) {
            throw ProviderException("Missing API key for ${settings.provider.displayName}")
        }
        val reply = sendCompletion(
            settings = settings,
            apiKey = key,
            systemPrompt = "Reply with exactly: ok",
            userText = "Reply with ok",
            jpegBytes = null,
            maxTokens = 16,
        )
        "Connected (${settings.model}): ${reply.trim().take(40)}"
    }

    suspend fun planTurn(
        settings: AgentSettings,
        systemPrompt: String,
        userText: String,
        jpegBytes: ByteArray?,
    ): String = withContext(Dispatchers.IO) {
        if (settings.provider == AiProvider.DEMO) {
            return@withContext """
                say "Offline demo: showing how Freefall plans commands without an API key."
                wait 400
                done "Offline demo finished"
            """.trimIndent()
        }
        val key = vault.getApiKey(settings.provider)
        if (settings.provider.requiresKey && key.isBlank()) {
            throw ProviderException("Add your ${settings.provider.displayName} API key in Settings first.")
        }
        sendCompletion(settings, key, systemPrompt, userText, jpegBytes, maxTokens = 400)
    }

    suspend fun transcribeWav(settings: AgentSettings, wavBytes: ByteArray): String = withContext(Dispatchers.IO) {
        when (settings.sttProvider) {
            SttProvider.ANDROID_SPEECH -> throw ProviderException("Handled by Android SpeechRecognizer")
            SttProvider.GEMINI -> {
                val key = vault.getApiKey(AiProvider.GEMINI)
                if (key.isBlank()) throw ProviderException("Missing Gemini API key for voice transcription")
                val model = vault.getModel(AiProvider.GEMINI)
                val b64 = Base64.encodeToString(wavBytes, Base64.NO_WRAP)
                val langHint = if (settings.languageCode.isNotBlank()) " Language code: ${settings.languageCode}." else ""
                val bodyJson = JSONObject().apply {
                    put("contents", JSONArray().put(JSONObject().apply {
                        put("parts", JSONArray().apply {
                            put(JSONObject().put("text", "Transcribe this spoken user command verbatim as plain text.$langHint If silent or noise, return empty text."))
                            put(JSONObject().put("inlineData", JSONObject().apply {
                                put("mimeType", "audio/wav")
                                put("data", b64)
                            }))
                        })
                    }))
                    put("generationConfig", JSONObject().put("maxOutputTokens", 120))
                }
                val url = "https://generativelanguage.googleapis.com/v1beta/models/${model}:generateContent"
                val req = Request.Builder()
                    .url(url)
                    .header("x-goog-api-key", key)
                    .post(bodyJson.toString().toRequestBody(jsonMedia))
                    .build()
                executeJson(req) { json -> extractGeminiText(json) }.trim()
            }
            SttProvider.OPENAI -> {
                val key = vault.getApiKey(AiProvider.OPENAI)
                if (key.isBlank()) throw ProviderException("Missing OpenAI API key for Whisper transcription")
                val form = MultipartBody.Builder()
                    .setType(MultipartBody.FORM)
                    .addFormDataPart("model", "gpt-4o-mini-transcribe")
                    .apply {
                        if (settings.languageCode.isNotBlank()) addFormDataPart("language", settings.languageCode)
                    }
                    .addFormDataPart(
                        "file",
                        "voice.wav",
                        wavBytes.toRequestBody("audio/wav".toMediaType()),
                    )
                    .build()
                val req = Request.Builder()
                    .url("https://api.openai.com/v1/audio/transcriptions")
                    .header("Authorization", "Bearer $key")
                    .post(form)
                    .build()
                executeJson(req) { json -> json.optString("text", "") }.trim()
            }
        }
    }

    private fun sendCompletion(
        settings: AgentSettings,
        apiKey: String,
        systemPrompt: String,
        userText: String,
        jpegBytes: ByteArray?,
        maxTokens: Int,
    ): String {
        return when (settings.provider) {
            AiProvider.GEMINI -> callGemini(settings.model, apiKey, systemPrompt, userText, jpegBytes, maxTokens)
            AiProvider.ANTHROPIC -> callAnthropic(settings.model, apiKey, systemPrompt, userText, jpegBytes, maxTokens)
            AiProvider.OPENROUTER -> callOpenAiCompatible(
                baseUrl = "https://openrouter.ai/api/v1",
                model = settings.model,
                apiKey = apiKey,
                systemPrompt = systemPrompt,
                userText = userText,
                jpegBytes = jpegBytes,
                maxTokens = maxTokens,
                extraHeaders = mapOf("X-Title" to "Freefall Android"),
            )
            AiProvider.OPENAI -> callOpenAiCompatible(
                baseUrl = "https://api.openai.com/v1",
                model = settings.model,
                apiKey = apiKey,
                systemPrompt = systemPrompt,
                userText = userText,
                jpegBytes = jpegBytes,
                maxTokens = maxTokens,
            )
            AiProvider.OPENAI_COMPATIBLE -> callOpenAiCompatible(
                baseUrl = settings.customBaseUrl.trimEnd('/'),
                model = settings.model,
                apiKey = apiKey,
                systemPrompt = systemPrompt,
                userText = userText,
                jpegBytes = jpegBytes,
                maxTokens = maxTokens,
            )
            AiProvider.DEMO -> ""
        }
    }

    private fun callGemini(
        model: String,
        apiKey: String,
        systemPrompt: String,
        userText: String,
        jpegBytes: ByteArray?,
        maxTokens: Int,
    ): String {
        val parts = JSONArray().apply {
            put(JSONObject().put("text", userText))
            if (jpegBytes != null) {
                put(JSONObject().put("inlineData", JSONObject().apply {
                    put("mimeType", "image/jpeg")
                    put("data", Base64.encodeToString(jpegBytes, Base64.NO_WRAP))
                }))
            }
        }
        val payload = JSONObject().apply {
            put("systemInstruction", JSONObject().put("parts", JSONArray().put(JSONObject().put("text", systemPrompt))))
            put("contents", JSONArray().put(JSONObject().put("role", "user").put("parts", parts)))
            put("generationConfig", JSONObject().apply {
                put("maxOutputTokens", maxTokens)
                put("temperature", 0.1)
            })
        }
        val req = Request.Builder()
            .url("https://generativelanguage.googleapis.com/v1beta/models/$model:generateContent")
            .header("x-goog-api-key", apiKey)
            .post(payload.toString().toRequestBody(jsonMedia))
            .build()
        return executeJson(req) { extractGeminiText(it) }
    }

    private fun callAnthropic(
        model: String,
        apiKey: String,
        systemPrompt: String,
        userText: String,
        jpegBytes: ByteArray?,
        maxTokens: Int,
    ): String {
        val content = JSONArray().apply {
            if (jpegBytes != null) {
                put(JSONObject().apply {
                    put("type", "image")
                    put("source", JSONObject().apply {
                        put("type", "base64")
                        put("media_type", "image/jpeg")
                        put("data", Base64.encodeToString(jpegBytes, Base64.NO_WRAP))
                    })
                })
            }
            put(JSONObject().put("type", "text").put("text", userText))
        }
        val payload = JSONObject().apply {
            put("model", model)
            put("max_tokens", maxTokens)
            put("system", systemPrompt)
            put("messages", JSONArray().put(JSONObject().put("role", "user").put("content", content)))
        }
        val req = Request.Builder()
            .url("https://api.anthropic.com/v1/messages")
            .header("x-api-key", apiKey)
            .header("anthropic-version", "2023-06-01")
            .post(payload.toString().toRequestBody(jsonMedia))
            .build()
        return executeJson(req) { json ->
            val arr = json.optJSONArray("content") ?: return@executeJson ""
            buildString {
                for (i in 0 until arr.length()) {
                    val item = arr.optJSONObject(i) ?: continue
                    if (item.optString("type") == "text") {
                        append(item.optString("text"))
                    }
                }
            }
        }
    }

    private fun callOpenAiCompatible(
        baseUrl: String,
        model: String,
        apiKey: String,
        systemPrompt: String,
        userText: String,
        jpegBytes: ByteArray?,
        maxTokens: Int,
        extraHeaders: Map<String, String> = emptyMap(),
    ): String {
        val userContent: Any = if (jpegBytes != null) {
            val b64 = Base64.encodeToString(jpegBytes, Base64.NO_WRAP)
            JSONArray().apply {
                put(JSONObject().put("type", "text").put("text", userText))
                put(JSONObject().apply {
                    put("type", "image_url")
                    put("image_url", JSONObject().put("url", "data:image/jpeg;base64,$b64"))
                })
            }
        } else {
            userText
        }

        val payload = JSONObject().apply {
            put("model", model)
            put("max_tokens", maxTokens)
            put("temperature", 0.1)
            put("messages", JSONArray().apply {
                put(JSONObject().put("role", "system").put("content", systemPrompt))
                put(JSONObject().put("role", "user").put("content", userContent))
            })
        }
        val builder = Request.Builder()
            .url("$baseUrl/chat/completions")
            .post(payload.toString().toRequestBody(jsonMedia))
        if (apiKey.isNotBlank()) {
            builder.header("Authorization", "Bearer $apiKey")
        }
        for ((k, v) in extraHeaders) {
            builder.header(k, v)
        }
        return executeJson(builder.build()) { json ->
            json.optJSONArray("choices")
                ?.optJSONObject(0)
                ?.optJSONObject("message")
                ?.optString("content", "")
                .orEmpty()
        }
    }

    private fun extractGeminiText(json: JSONObject): String {
        val parts = json.optJSONArray("candidates")
            ?.optJSONObject(0)
            ?.optJSONObject("content")
            ?.optJSONArray("parts")
            ?: return ""
        return buildString {
            for (i in 0 until parts.length()) {
                append(parts.optJSONObject(i)?.optString("text").orEmpty())
            }
        }
    }

    private fun executeJson(request: Request, parse: (JSONObject) -> String): String {
        http.newCall(request).execute().use { resp ->
            val raw = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) {
                val clean = vault.redact(raw).take(220)
                throw ProviderException("HTTP ${resp.code}: $clean")
            }
            val json = try {
                JSONObject(raw)
            } catch (e: Exception) {
                throw ProviderException("Invalid JSON response from provider")
            }
            return parse(json)
        }
    }
}
