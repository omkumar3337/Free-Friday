package run.freefall.android.agent

sealed class GateDecision {
    data object Allow : GateDecision()
    data class Confirm(val reason: String) : GateDecision()
    data class Deny(val reason: String) : GateDecision()
}

/**
 * Protects password fields and asks the user before irreversible actions
 * (sending, deleting, paying, purchasing, submitting, or logging in).
 */
object SafetyGate {
    private val RISKY_WORDS = Regex(
        """\b(send|submit|reply|forward|post|publish|tweet|delete|remove|erase|trash|uninstall|buy|purchase|pay|checkout|order|transfer|wire|password|passcode|login|sign\s*in|unsubscribe|confirm\s+payment)\b""",
        RegexOption.IGNORE_CASE,
    )

    private val DANGEROUS_TYPING = Regex(
        """\b(rm\s+-rf|format\s+|del\s+/f|su\s+-c)\b""",
        RegexOption.IGNORE_CASE,
    )

    fun evaluate(
        command: FreefallCommand,
        elements: List<UiElement>,
        confirmationsEnabled: Boolean,
    ): GateDecision {
        return when (command) {
            is FreefallCommand.Say,
            is FreefallCommand.Answer,
            is FreefallCommand.Wait,
            is FreefallCommand.Done -> GateDecision.Allow

            is FreefallCommand.PressElement -> {
                val target = elements.firstOrNull { it.id == command.elementId }
                if (target?.isPassword == true) {
                    return GateDecision.Deny("Refused: element #${command.elementId} is a password field")
                }
                if (confirmationsEnabled && target != null && RISKY_WORDS.containsMatchIn(target.label)) {
                    return GateDecision.Confirm("Tap \"${target.label.take(40)}\"?")
                }
                GateDecision.Allow
            }

            is FreefallCommand.TypeText -> {
                if (DANGEROUS_TYPING.containsMatchIn(command.text)) {
                    return GateDecision.Deny("Refused: potentially destructive shell text")
                }
                val target = command.elementId?.let { id -> elements.firstOrNull { it.id == id } }
                    ?: elements.firstOrNull { it.focused }
                if (target?.isPassword == true) {
                    return GateDecision.Deny("Refused: will not type into a password field")
                }
                if (confirmationsEnabled && (command.text.contains('\n') || RISKY_WORDS.containsMatchIn(command.text))) {
                    return GateDecision.Confirm("Type \"${command.text.take(40)}\"?")
                }
                GateDecision.Allow
            }

            is FreefallCommand.Click -> {
                val hit = elements.lastOrNull {
                    command.x >= it.left && command.x <= it.right &&
                        command.y >= it.top && command.y <= it.bottom
                }
                if (hit?.isPassword == true) {
                    return GateDecision.Deny("Refused: cannot click a password field")
                }
                if (confirmationsEnabled && hit != null && RISKY_WORDS.containsMatchIn(hit.label)) {
                    return GateDecision.Confirm("Click \"${hit.label.take(40)}\"?")
                }
                GateDecision.Allow
            }

            is FreefallCommand.Open -> {
                val lower = command.target.lowercase()
                if (lower.startsWith("tel:") || lower.startsWith("sms:") || lower.startsWith("mailto:")) {
                    if (confirmationsEnabled) return GateDecision.Confirm("Open ${command.target.take(40)}?")
                }
                GateDecision.Allow
            }

            is FreefallCommand.LongPress,
            is FreefallCommand.Swipe,
            is FreefallCommand.Scroll,
            is FreefallCommand.PressKey -> GateDecision.Allow
        }
    }
}
