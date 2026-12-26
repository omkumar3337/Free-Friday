package run.freefall.android.agent

object CommandParser {
    private val ELEMENT_REF = Regex("""^#(\d+)$""")

    fun parseLines(rawText: String): List<FreefallCommand> {
        return rawText
            .lineSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() && !it.startsWith("```") }
            .mapNotNull { parseLine(it) }
            .toList()
    }

    fun parseLine(rawLine: String): FreefallCommand? {
        val line = rawLine.trim().removePrefix("- ").removePrefix("* ").trim()
        if (line.isEmpty()) return null
        val tokens = tokenize(line) ?: return null
        if (tokens.isEmpty()) return null
        val verb = tokens[0].lowercase()
        val args = tokens.drop(1)

        return when (verb) {
            "click", "tap" -> {
                if (args.size == 1) {
                    val elem = ELEMENT_REF.matchEntire(args[0])?.groupValues?.get(1)?.toIntOrNull()
                    if (elem != null) return FreefallCommand.PressElement(elem)
                }
                val x = args.getOrNull(0)?.toFloatOrNull() ?: return null
                val y = args.getOrNull(1)?.toFloatOrNull() ?: return null
                val count = if (args.any { it.equals("x2", ignoreCase = true) || it.equals("double", ignoreCase = true) }) 2 else 1
                FreefallCommand.Click(x, y, count)
            }
            "double" -> {
                val x = args.getOrNull(0)?.toFloatOrNull() ?: return null
                val y = args.getOrNull(1)?.toFloatOrNull() ?: return null
                FreefallCommand.Click(x, y, count = 2)
            }
            "longpress", "long_press", "hold" -> {
                val x = args.getOrNull(0)?.toFloatOrNull() ?: return null
                val y = args.getOrNull(1)?.toFloatOrNull() ?: return null
                FreefallCommand.LongPress(x, y)
            }
            "swipe", "drag" -> {
                val x1 = args.getOrNull(0)?.toFloatOrNull() ?: return null
                val y1 = args.getOrNull(1)?.toFloatOrNull() ?: return null
                val x2 = args.getOrNull(2)?.toFloatOrNull() ?: return null
                val y2 = args.getOrNull(3)?.toFloatOrNull() ?: return null
                val ms = args.getOrNull(4)?.toLongOrNull()?.coerceIn(100L, 3000L) ?: 350L
                FreefallCommand.Swipe(x1, y1, x2, y2, ms)
            }
            "scroll" -> {
                val x = args.getOrNull(0)?.toFloatOrNull() ?: return null
                val y = args.getOrNull(1)?.toFloatOrNull() ?: return null
                val dx = args.getOrNull(2)?.toFloatOrNull() ?: 0f
                val dy = args.getOrNull(3)?.toFloatOrNull() ?: 0f
                FreefallCommand.Scroll(x, y, dx, dy)
            }
            "press", "focus" -> {
                val first = args.getOrNull(0) ?: return null
                val elem = ELEMENT_REF.matchEntire(first)?.groupValues?.get(1)?.toIntOrNull()
                if (elem != null) FreefallCommand.PressElement(elem)
                else FreefallCommand.PressKey(first.lowercase())
            }
            "back", "home", "recents", "notifications" -> FreefallCommand.PressKey(verb)
            "type" -> {
                if (args.isEmpty()) return null
                val firstElem = ELEMENT_REF.matchEntire(args[0])?.groupValues?.get(1)?.toIntOrNull()
                if (firstElem != null && args.size >= 2) {
                    FreefallCommand.TypeText(args.drop(1).joinToString(" "), firstElem)
                } else {
                    FreefallCommand.TypeText(args.joinToString(" "), null)
                }
            }
            "open" -> {
                val target = args.joinToString(" ").trim()
                if (target.isEmpty()) null else FreefallCommand.Open(target)
            }
            "wait" -> {
                val ms = (args.getOrNull(0)?.toLongOrNull() ?: 500L).coerceIn(50L, 10000L)
                FreefallCommand.Wait(ms)
            }
            "say" -> FreefallCommand.Say(args.joinToString(" ").ifEmpty { "Done." })
            "answer" -> FreefallCommand.Answer(args.joinToString(" "))
            "done" -> FreefallCommand.Done(args.joinToString(" ").ifEmpty { "Task completed." })
            else -> null
        }
    }

    private fun tokenize(line: String): List<String>? {
        val out = mutableListOf<String>()
        val cur = StringBuilder()
        var inQuotes = false
        var escape = false
        var tokenStarted = false

        for (ch in line) {
            if (escape) {
                cur.append(
                    when (ch) {
                        'n' -> '\n'
                        't' -> '\t'
                        'r' -> '\r'
                        '\\', '"' -> ch
                        else -> ch
                    }
                )
                escape = false
                continue
            }
            if (inQuotes) {
                when (ch) {
                    '\\' -> escape = true
                    '"' -> {
                        inQuotes = false
                        out.add(cur.toString())
                        cur.setLength(0)
                        tokenStarted = false
                    }
                    else -> cur.append(ch)
                }
                continue
            }
            when {
                ch == '"' -> {
                    if (tokenStarted && cur.isNotEmpty()) {
                        out.add(cur.toString())
                        cur.setLength(0)
                    }
                    inQuotes = true
                    tokenStarted = true
                }
                ch.isWhitespace() -> {
                    if (tokenStarted) {
                        out.add(cur.toString())
                        cur.setLength(0)
                        tokenStarted = false
                    }
                }
                else -> {
                    cur.append(ch)
                    tokenStarted = true
                }
            }
        }
        if (inQuotes) return null
        if (tokenStarted) out.add(cur.toString())
        return out
    }
}
