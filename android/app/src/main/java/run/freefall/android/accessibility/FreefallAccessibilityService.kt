package run.freefall.android.accessibility

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Path
import android.graphics.Rect
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import kotlinx.coroutines.suspendCancellableCoroutine
import run.freefall.android.agent.UiElement
import kotlin.coroutines.resume

class FreefallAccessibilityService : AccessibilityService() {
    @Volatile
    var currentPackage: String? = null
        private set

    private var lastNodes: Map<Int, AccessibilityNodeInfo> = emptyMap()

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        val pkg = event?.packageName?.toString()
        if (!pkg.isNullOrBlank() && pkg != packageName) {
            currentPackage = pkg
        }
    }

    override fun onInterrupt() {}

    override fun onDestroy() {
        if (instance === this) instance = null
        lastNodes = emptyMap()
        super.onDestroy()
    }

    fun dumpElements(): List<UiElement> {
        val root = rootInActiveWindow ?: return emptyList()
        if (root.packageName?.toString() == packageName) {
            // Skip reading Freefall's own overlay/UI window when another window is targeted.
            val otherRoot = windows.firstOrNull {
                it.type == android.view.accessibility.AccessibilityWindowInfo.TYPE_APPLICATION &&
                    it.root?.packageName?.toString() != packageName
            }?.root
            if (otherRoot != null) {
                return collectElements(otherRoot)
            }
        }
        return collectElements(root)
    }

    private fun collectElements(root: AccessibilityNodeInfo): List<UiElement> {
        val out = mutableListOf<UiElement>()
        val nodeMap = mutableMapOf<Int, AccessibilityNodeInfo>()
        var nextId = 1

        fun walk(node: AccessibilityNodeInfo, underPassword: Boolean) {
            if (!node.isVisibleToUser) return
            val isPass = underPassword || node.isPassword
            val rect = Rect()
            node.getBoundsInScreen(rect)
            val label = if (isPass) {
                "[PASSWORD]"
            } else {
                listOfNotNull(
                    node.text?.toString()?.takeIf { it.isNotBlank() },
                    node.contentDescription?.toString()?.takeIf { it.isNotBlank() },
                    node.hintText?.toString()?.takeIf { it.isNotBlank() },
                ).firstOrNull().orEmpty()
            }

            val interesting = (node.isClickable || node.isEditable || node.isScrollable || node.isFocused || label.isNotBlank()) &&
                rect.width() > 2 && rect.height() > 2

            if (interesting && out.size < 80) {
                val id = nextId++
                val role = node.className?.toString()?.substringAfterLast('.') ?: "View"
                out.add(
                    UiElement(
                        id = id,
                        role = role,
                        label = label,
                        left = rect.left,
                        top = rect.top,
                        right = rect.right,
                        bottom = rect.bottom,
                        clickable = node.isClickable,
                        editable = node.isEditable,
                        scrollable = node.isScrollable,
                        focused = node.isFocused,
                        isPassword = isPass,
                    )
                )
                nodeMap[id] = node
            }

            for (i in 0 until node.childCount) {
                val child = node.getChild(i) ?: continue
                walk(child, isPass)
            }
        }

        walk(root, underPassword = false)
        lastNodes = nodeMap
        return out
    }

    suspend fun tap(x: Float, y: Float): Boolean = dispatchStroke(x, y, x, y, 60L)

    suspend fun doubleTap(x: Float, y: Float): Boolean {
        if (!tap(x, y)) return false
        kotlinx.coroutines.delay(90)
        return tap(x, y)
    }

    suspend fun longPress(x: Float, y: Float): Boolean = dispatchStroke(x, y, x, y, 650L)

    suspend fun swipe(x1: Float, y1: Float, x2: Float, y2: Float, durationMs: Long = 350L): Boolean =
        dispatchStroke(x1, y1, x2, y2, durationMs.coerceIn(100L, 3000L))

    suspend fun scroll(x: Float, y: Float, dx: Float, dy: Float): Boolean {
        // Scroll down (DY > 0) means dragging the finger upward on touchscreens.
        val endX = (x - dx).coerceAtLeast(10f)
        val endY = (y - dy).coerceAtLeast(10f)
        return dispatchStroke(x, y, endX, endY, 320L)
    }

    suspend fun pressElement(id: Int): Boolean {
        val node = lastNodes[id] ?: return false
        if (node.isPassword) return false
        if (node.isClickable && node.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
            return true
        }
        val rect = Rect()
        node.getBoundsInScreen(rect)
        if (rect.width() > 0 && rect.height() > 0) {
            return tap(rect.exactCenterX(), rect.exactCenterY())
        }
        return false
    }

    fun typeText(text: String, elementId: Int?): Boolean {
        val target = when {
            elementId != null -> lastNodes[elementId]
            else -> findFocusedEditable()
        } ?: return false

        if (target.isPassword) return false
        target.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
        val args = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
        }
        return target.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
    }

    fun pressKey(key: String): Boolean {
        return when (key.lowercase()) {
            "back" -> performGlobalAction(GLOBAL_ACTION_BACK)
            "home" -> performGlobalAction(GLOBAL_ACTION_HOME)
            "recents" -> performGlobalAction(GLOBAL_ACTION_RECENTS)
            "notifications" -> performGlobalAction(GLOBAL_ACTION_NOTIFICATIONS)
            "return", "enter" -> {
                val focused = findFocusedEditable()
                if (focused != null && !focused.isPassword && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    focused.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id)
                } else {
                    false
                }
            }
            else -> false
        }
    }

    fun openAppOrUrl(rawTarget: String): Boolean {
        val target = rawTarget.trim()
        if (target.isEmpty()) return false

        val isUrl = target.startsWith("http://", ignoreCase = true) ||
            target.startsWith("https://", ignoreCase = true) ||
            Regex("""^[a-zA-Z0-9-]+(\.[a-zA-Z0-9-]+)+(/.*)?$""").matches(target)

        if (isUrl) {
            val url = if (target.contains("://")) target else "https://$target"
            val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url)).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            return runCatching { startActivity(intent); true }.getOrDefault(false)
        }

        val pm = packageManager
        val mainIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val apps = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            pm.queryIntentActivities(mainIntent, PackageManager.ResolveInfoFlags.of(0))
        } else {
            @Suppress("DEPRECATION")
            pm.queryIntentActivities(mainIntent, 0)
        }
        val needle = target.lowercase()
        val match = apps.firstOrNull {
            it.loadLabel(pm).toString().equals(target, ignoreCase = true)
        } ?: apps.firstOrNull {
            it.loadLabel(pm).toString().lowercase().contains(needle)
        } ?: apps.firstOrNull {
            it.activityInfo.packageName.lowercase().contains(needle)
        } ?: return false

        val launch = pm.getLaunchIntentForPackage(match.activityInfo.packageName)?.apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
        } ?: return false
        return runCatching { startActivity(launch); true }.getOrDefault(false)
    }

    private fun findFocusedEditable(): AccessibilityNodeInfo? {
        val root = rootInActiveWindow ?: return null
        root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)?.let { if (it.isEditable) return it }
        return lastNodes.values.firstOrNull { it.isEditable && it.isFocused }
            ?: lastNodes.values.firstOrNull { it.isEditable }
    }

    private suspend fun dispatchStroke(
        x1: Float,
        y1: Float,
        x2: Float,
        y2: Float,
        durationMs: Long,
    ): Boolean = suspendCancellableCoroutine { cont ->
        val path = Path().apply {
            moveTo(x1.coerceAtLeast(0f), y1.coerceAtLeast(0f))
            lineTo(x2.coerceAtLeast(0f), y2.coerceAtLeast(0f))
        }
        val stroke = GestureDescription.StrokeDescription(path, 0L, durationMs.coerceAtLeast(20L))
        val gesture = GestureDescription.Builder().addStroke(stroke).build()
        val ok = dispatchGesture(
            gesture,
            object : GestureResultCallback() {
                override fun onCompleted(gestureDescription: GestureDescription?) {
                    if (cont.isActive) cont.resume(true)
                }

                override fun onCancelled(gestureDescription: GestureDescription?) {
                    if (cont.isActive) cont.resume(false)
                }
            },
            null,
        )
        if (!ok && cont.isActive) cont.resume(false)
    }

    companion object {
        @Volatile
        var instance: FreefallAccessibilityService? = null
            private set

        fun isEnabled(): Boolean = instance != null
    }
}
