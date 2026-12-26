package run.freefall.android.agent

/**
 * Matches simple commands locally (<1 ms, zero API call) before invoking any AI model.
 */
object InstantCommands {
    private val POLITE = Regex("""^(?:please\s+|hey\s+freefall[,\s]+|freefall[,\s]+|can you\s+|could you\s+)+""", RegexOption.IGNORE_CASE)
    private val PLEASE_END = Regex("""\s+please[.!]*$""", RegexOption.IGNORE_CASE)
    private val TASKY = Regex("""\b(and|then|in|into|on|onto|to|with|for|from|at|about|after|before|until|if)\b|[,;:!?]""", RegexOption.IGNORE_CASE)
    private val SCROLL = Regex("""^scroll\s+(up|down)(?:\s+(a\s+(?:little\s+)?bit|a\s+lot|more|\d{1,2}))?$""", RegexOption.IGNORE_CASE)
    private val OPEN_CMD = Regex("""^open\s+(.+)$""", RegexOption.IGNORE_CASE)
    private val TYPE_CMD = Regex("""^type\s+(.+)$""", RegexOption.IGNORE_CASE)

    private var lastScrollDy: Float? = null
    private var lastScrollAtMs: Long = 0L

    fun match(rawInput: String, screenWidth: Int, screenHeight: Int): List<FreefallCommand>? {
        var text = rawInput.trim()
        if (text.isEmpty()) return null
        text = POLITE.replace(text, "").trim()
        text = PLEASE_END.replace(text, "").trim()
        val lower = text.lowercase()

        val cx = screenWidth / 2f
        val cy = screenHeight / 2f

        when (lower) {
            "back", "go back", "previous" -> return listOf(FreefallCommand.PressKey("back"), FreefallCommand.Done("Went back"))
            "home", "go home" -> return listOf(FreefallCommand.PressKey("home"), FreefallCommand.Done("Went home"))
            "recents", "recent apps", "switch apps" -> return listOf(FreefallCommand.PressKey("recents"), FreefallCommand.Done("Opened recents"))
            "notifications", "show notifications" -> return listOf(FreefallCommand.PressKey("notifications"), FreefallCommand.Done("Opened notifications"))
            "click", "tap" -> return listOf(FreefallCommand.Click(cx, cy, 1), FreefallCommand.Done("Tapped center"))
            "double click", "double tap" -> return listOf(FreefallCommand.Click(cx, cy, 2), FreefallCommand.Done("Double-tapped center"))
            "again", "more", "a little more" -> {
                val prev = lastScrollDy
                if (prev != null && System.currentTimeMillis() - lastScrollAtMs < 15_000L) {
                    val dy = if (lower == "a little more") prev * 0.5f else prev
                    lastScrollAtMs = System.currentTimeMillis()
                    return listOf(FreefallCommand.Scroll(cx, cy, 0f, dy), FreefallCommand.Done("Scrolled again"))
                }
            }
        }

        SCROLL.matchEntire(text)?.let { m ->
            val dir = m.groupValues[1].lowercase()
            val mod = m.groupValues[2].lowercase()
            val base = (screenHeight * 0.45f).coerceAtLeast(300f)
            val magnitude = when {
                mod.contains("little") -> base * 0.5f
                mod.contains("lot") || mod.contains("more") -> base * 1.4f
                mod.toIntOrNull() != null -> (mod.toInt().coerceIn(1, 10) * 180f)
                else -> base
            }
            val dy = if (dir == "down") magnitude else -magnitude
            lastScrollDy = dy
            lastScrollAtMs = System.currentTimeMillis()
            return listOf(FreefallCommand.Scroll(cx, cy, 0f, dy), FreefallCommand.Done("Scrolled $dir"))
        }

        OPEN_CMD.matchEntire(text)?.let { m ->
            val target = m.groupValues[1].trim().removeSurrounding("\"")
            if (target.isNotEmpty() && !TASKY.containsMatchIn(target) && target.length <= 60) {
                return listOf(FreefallCommand.Open(target), FreefallCommand.Done("Opened $target"))
            }
        }

        TYPE_CMD.matchEntire(text)?.let { m ->
            val raw = m.groupValues[1].trim()
            val quoted = raw.startsWith("\"") && raw.endsWith("\"") && raw.length >= 2
            val value = if (quoted) raw.substring(1, raw.length - 1) else raw
            if (value.isNotEmpty() && (quoted || !TASKY.containsMatchIn(value))) {
                return listOf(FreefallCommand.TypeText(value), FreefallCommand.Done("Typed text"))
            }
        }

        return null
    }
}
