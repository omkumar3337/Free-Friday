package run.freefall.android.agent

data class UiElement(
    val id: Int,
    val role: String,
    val label: String,
    val left: Int,
    val top: Int,
    val right: Int,
    val bottom: Int,
    val clickable: Boolean,
    val editable: Boolean,
    val scrollable: Boolean,
    val focused: Boolean,
    val isPassword: Boolean,
) {
    val centerX: Int get() = (left + right) / 2
    val centerY: Int get() = (top + bottom) / 2
    val width: Int get() = (right - left).coerceAtLeast(0)
    val height: Int get() = (bottom - top).coerceAtLeast(0)

    fun toPromptLine(): String {
        val displayLabel = if (isPassword) "[PASSWORD]" else label.replace('\n', ' ').take(80)
        val flags = buildList {
            if (clickable) add("clickable")
            if (editable) add("editable")
            if (scrollable) add("scrollable")
            if (focused) add("focused")
            if (isPassword) add("password")
        }.joinToString(",")
        return "#$id [$role] \"$displayLabel\" ($left,$top ${width}x$height) [$flags]"
    }
}

sealed class FreefallCommand {
    data class Click(val x: Float, val y: Float, val count: Int = 1) : FreefallCommand()
    data class LongPress(val x: Float, val y: Float) : FreefallCommand()
    data class Swipe(val x1: Float, val y1: Float, val x2: Float, val y2: Float, val durationMs: Long = 350L) : FreefallCommand()
    data class Scroll(val x: Float, val y: Float, val dx: Float, val dy: Float) : FreefallCommand()
    data class TypeText(val text: String, val elementId: Int? = null) : FreefallCommand()
    data class PressElement(val elementId: Int) : FreefallCommand()
    data class Open(val target: String) : FreefallCommand()
    data class PressKey(val key: String) : FreefallCommand()
    data class Wait(val ms: Long) : FreefallCommand()
    data class Say(val message: String) : FreefallCommand()
    data class Answer(val text: String) : FreefallCommand()
    data class Done(val summary: String) : FreefallCommand()

    fun describe(): String = when (this) {
        is Click -> if (count > 1) "double click (${x.toInt()}, ${y.toInt()})" else "click (${x.toInt()}, ${y.toInt()})"
        is LongPress -> "long press (${x.toInt()}, ${y.toInt()})"
        is Swipe -> "swipe (${x1.toInt()},${y1.toInt()}) -> (${x2.toInt()},${y2.toInt()})"
        is Scroll -> "scroll (${dx.toInt()}, ${dy.toInt()})"
        is TypeText -> if (elementId != null) "type into #$elementId: \"${text.take(40)}\"" else "type \"${text.take(40)}\""
        is PressElement -> "tap #$elementId"
        is Open -> "open \"$target\""
        is PressKey -> "press $key"
        is Wait -> "wait ${ms}ms"
        is Say -> "say \"$message\""
        is Answer -> "answer \"$text\""
        is Done -> "done \"$summary\""
    }
}
