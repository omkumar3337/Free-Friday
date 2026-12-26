package run.freefall.android.model

enum class AiProvider(
    val id: String,
    val displayName: String,
    val defaultModel: String,
    val keyHint: String,
    val keyPortalUrl: String,
    val requiresKey: Boolean = true,
) {
    GEMINI(
        id = "gemini",
        displayName = "Google Gemini",
        defaultModel = "gemini-2.5-flash",
        keyHint = "AIza... or Google AI Studio key",
        keyPortalUrl = "https://aistudio.google.com/apikey",
    ),
    OPENROUTER(
        id = "openrouter",
        displayName = "OpenRouter",
        defaultModel = "nvidia/nemotron-3.5-super-vl:free",
        keyHint = "sk-or-v1-...",
        keyPortalUrl = "https://openrouter.ai/keys",
    ),
    OPENAI(
        id = "openai",
        displayName = "OpenAI",
        defaultModel = "gpt-4o-mini",
        keyHint = "sk-...",
        keyPortalUrl = "https://platform.openai.com/api-keys",
    ),
    ANTHROPIC(
        id = "anthropic",
        displayName = "Anthropic Claude",
        defaultModel = "claude-sonnet-4-20250514",
        keyHint = "sk-ant-...",
        keyPortalUrl = "https://console.anthropic.com/settings/keys",
    ),
    OPENAI_COMPATIBLE(
        id = "custom",
        displayName = "Custom / Ollama",
        defaultModel = "qwen2.5vl:7b",
        keyHint = "Optional Bearer key",
        keyPortalUrl = "",
        requiresKey = false,
    ),
    DEMO(
        id = "demo",
        displayName = "Offline Demo (No Key)",
        defaultModel = "fake:demo",
        keyHint = "No API key needed",
        keyPortalUrl = "",
        requiresKey = false,
    );

    companion object {
        fun fromId(id: String?): AiProvider = entries.firstOrNull { it.id == id } ?: GEMINI
    }
}

enum class SttProvider(val id: String, val displayName: String) {
    ANDROID_SPEECH("android", "Android Speech (Built-in)"),
    GEMINI("gemini", "Gemini Audio (uses Gemini key)"),
    OPENAI("openai", "OpenAI Whisper (uses OpenAI key)");

    companion object {
        fun fromId(id: String?): SttProvider = entries.firstOrNull { it.id == id } ?: ANDROID_SPEECH
    }
}

enum class RunMode(val id: String, val label: String, val description: String) {
    DRY_RUN("dry_run", "Dry-Run", "Plans and shows actions without tapping or typing"),
    GUIDE("guide", "Guide", "Explains and highlights targets without acting"),
    LIVE("live", "Live", "Controls screen via Accessibility with safety confirmations");

    companion object {
        fun fromId(id: String?): RunMode = entries.firstOrNull { it.id == id } ?: DRY_RUN
    }
}

data class AgentSettings(
    val provider: AiProvider = AiProvider.GEMINI,
    val model: String = AiProvider.GEMINI.defaultModel,
    val customBaseUrl: String = "http://127.0.0.1:11434/v1",
    val sttProvider: SttProvider = SttProvider.ANDROID_SPEECH,
    val runMode: RunMode = RunMode.DRY_RUN,
    val confirmRiskyActions: Boolean = true,
    val maxTurns: Int = 12,
    val languageCode: String = "",
)
