package run.freefall.android.overlay

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.IBinder
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.app.NotificationCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import run.freefall.android.agent.AgentController
import run.freefall.android.agent.AgentUiState
import run.freefall.android.agent.CompanionPhase
import run.freefall.android.ui.MainActivity
import kotlin.math.abs

class FloatingCompanionService : Service() {
    private lateinit var wm: WindowManager
    private lateinit var controller: AgentController
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private var rootView: LinearLayout? = null
    private var params: WindowManager.LayoutParams? = null
    private var expanded = false

    private lateinit var pillRow: LinearLayout
    private lateinit var expandedPanel: LinearLayout
    private lateinit var confirmCard: LinearLayout
    private lateinit var statusDot: View
    private lateinit var pillLabel: TextView
    private lateinit var modeBadge: TextView
    private lateinit var replyView: TextView
    private lateinit var inputField: EditText
    private lateinit var confirmText: TextView
    private lateinit var stopButton: Button

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        wm = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        controller = AgentController.get(this)
        ensureChannel()
        val notification = buildNotification()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE,
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
        createOverlay()
        serviceScope.launch {
            controller.state.collect { state -> renderState(state) }
        }
        isRunning = true
    }

    private fun dp(v: Int): Int =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), resources.displayMetrics).toInt()

    private fun roundedBg(fillColor: Int, radiusDp: Int, strokeColor: Int = Color.TRANSPARENT): GradientDrawable =
        GradientDrawable().apply {
            setColor(fillColor)
            cornerRadius = dp(radiusDp).toFloat()
            if (strokeColor != Color.TRANSPARENT) {
                setStroke(dp(1), strokeColor)
            }
        }

    private fun createOverlay() {
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = roundedBg(Color.parseColor("#EE0F172A"), 18, Color.parseColor("#4438BDF8"))
            setPadding(dp(10), dp(8), dp(10), dp(8))
        }

        // Top compact pill bar (always visible)
        pillRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        statusDot = View(this).apply {
            background = roundedBg(Color.parseColor("#38BDF8"), 12)
        }
        pillRow.addView(statusDot, LinearLayout.LayoutParams(dp(10), dp(10)).apply {
            marginEnd = dp(8)
        })

        pillLabel = TextView(this).apply {
            text = "Free-Friday"
            setTextColor(Color.WHITE)
            textSize = 13f
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        pillRow.addView(pillLabel, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
            marginEnd = dp(8)
        })

        val micBtn = Button(this).apply {
            text = "Mic"
            textSize = 11f
            setTextColor(Color.WHITE)
            background = roundedBg(Color.parseColor("#0284C7"), 10)
            setPadding(dp(8), dp(2), dp(8), dp(2))
            minHeight = 0
            minimumHeight = 0
            minWidth = 0
            minimumWidth = 0
            setOnClickListener { controller.startVoiceTask() }
        }
        pillRow.addView(micBtn, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, dp(30)).apply {
            marginEnd = dp(6)
        })

        stopButton = Button(this).apply {
            text = "STOP"
            textSize = 11f
            setTextColor(Color.WHITE)
            background = roundedBg(Color.parseColor("#DC2626"), 10)
            setPadding(dp(8), dp(2), dp(8), dp(2))
            minHeight = 0
            minimumHeight = 0
            minWidth = 0
            minimumWidth = 0
            visibility = View.GONE
            setOnClickListener { controller.stop() }
        }
        pillRow.addView(stopButton, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, dp(30)).apply {
            marginEnd = dp(6)
        })

        val toggleBtn = Button(this).apply {
            text = "+"
            textSize = 13f
            setTextColor(Color.parseColor("#94A3B8"))
            background = roundedBg(Color.parseColor("#1E293B"), 10)
            setPadding(dp(8), dp(2), dp(8), dp(2))
            minHeight = 0
            minimumHeight = 0
            minWidth = 0
            minimumWidth = 0
            setOnClickListener {
                expanded = !expanded
                text = if (expanded) "−" else "+"
                expandedPanel.visibility = if (expanded) View.VISIBLE else View.GONE
                updateFocusability()
            }
        }
        pillRow.addView(toggleBtn, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, dp(30)))
        container.addView(pillRow)

        // Expanded input & status panel
        expandedPanel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            setPadding(0, dp(8), 0, 0)
        }

        modeBadge = TextView(this).apply {
            text = "Mode: Dry-Run"
            setTextColor(Color.parseColor("#38BDF8"))
            textSize = 11f
        }
        expandedPanel.addView(modeBadge)

        replyView = TextView(this).apply {
            setTextColor(Color.parseColor("#E2E8F0"))
            textSize = 12f
            maxLines = 4
            visibility = View.GONE
            setPadding(0, dp(4), 0, dp(6))
        }
        expandedPanel.addView(replyView)

        val inputRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        inputField = EditText(this).apply {
            hint = "Ask Freefall..."
            setHintTextColor(Color.parseColor("#94A3B8"))
            setTextColor(Color.WHITE)
            textSize = 13f
            background = roundedBg(Color.parseColor("#1E293B"), 10)
            setPadding(dp(10), dp(6), dp(10), dp(6))
            imeOptions = EditorInfo.IME_ACTION_SEND
            isSingleLine = true
            setOnEditorActionListener { _, actionId, _ ->
                if (actionId == EditorInfo.IME_ACTION_SEND) {
                    submitTask()
                    true
                } else {
                    false
                }
            }
        }
        inputRow.addView(inputField, LinearLayout.LayoutParams(dp(185), LinearLayout.LayoutParams.WRAP_CONTENT).apply {
            marginEnd = dp(6)
        })

        val goBtn = Button(this).apply {
            text = "Go"
            textSize = 12f
            setTextColor(Color.WHITE)
            background = roundedBg(Color.parseColor("#2563EB"), 10)
            minHeight = 0
            minimumHeight = 0
            minWidth = 0
            minimumWidth = 0
            setPadding(dp(10), dp(4), dp(10), dp(4))
            setOnClickListener { submitTask() }
        }
        inputRow.addView(goBtn, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, dp(34)))
        expandedPanel.addView(inputRow)
        container.addView(expandedPanel)

        // Risky action confirmation card
        confirmCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            background = roundedBg(Color.parseColor("#1E293B"), 12, Color.parseColor("#F59E0B"))
            setPadding(dp(10), dp(8), dp(10), dp(8))
        }
        confirmText = TextView(this).apply {
            setTextColor(Color.WHITE)
            textSize = 12f
        }
        confirmCard.addView(confirmText)

        val btnRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(6), 0, 0)
        }
        val cancelBtn = Button(this).apply {
            text = "Cancel"
            textSize = 12f
            setTextColor(Color.WHITE)
            background = roundedBg(Color.parseColor("#475569"), 8)
            minHeight = 0
            minimumHeight = 0
            setOnClickListener { controller.resolveConfirmation(false) }
        }
        val allowBtn = Button(this).apply {
            text = "Allow"
            textSize = 12f
            setTextColor(Color.BLACK)
            background = roundedBg(Color.parseColor("#FBBF24"), 8)
            minHeight = 0
            minimumHeight = 0
            setOnClickListener { controller.resolveConfirmation(true) }
        }
        btnRow.addView(cancelBtn, LinearLayout.LayoutParams(0, dp(32), 1f).apply { marginEnd = dp(6) })
        btnRow.addView(allowBtn, LinearLayout.LayoutParams(0, dp(32), 1f))
        confirmCard.addView(btnRow)
        container.addView(confirmCard, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
            topMargin = dp(6)
        })

        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = dp(16)
            y = dp(90)
        }

        // Enable dragging the floating companion pill
        pillRow.setOnTouchListener(object : View.OnTouchListener {
            private var startX = 0
            private var startY = 0
            private var touchX = 0f
            private var touchY = 0f
            private var moved = false

            override fun onTouch(v: View?, event: MotionEvent): Boolean {
                when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        startX = lp.x
                        startY = lp.y
                        touchX = event.rawX
                        touchY = event.rawY
                        moved = false
                        return true
                    }
                    MotionEvent.ACTION_MOVE -> {
                        val dx = (event.rawX - touchX).toInt()
                        val dy = (event.rawY - touchY).toInt()
                        if (abs(dx) > 6 || abs(dy) > 6) moved = true
                        lp.x = startX + dx
                        lp.y = startY + dy
                        wm.updateViewLayout(container, lp)
                        return true
                    }
                    MotionEvent.ACTION_UP -> {
                        if (!moved) {
                            startActivity(Intent(this@FloatingCompanionService, MainActivity::class.java).apply {
                                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                            })
                        }
                        return true
                    }
                }
                return false
            }
        })

        rootView = container
        params = lp
        wm.addView(container, lp)
    }

    private fun submitTask() {
        val txt = inputField.text.toString().trim()
        if (txt.isEmpty()) return
        inputField.setText("")
        expanded = false
        expandedPanel.visibility = View.GONE
        updateFocusability()
        controller.runTask(txt)
    }

    private fun updateFocusability() {
        val view = rootView ?: return
        val lp = params ?: return
        lp.flags = if (expanded) {
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
        } else {
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
        }
        wm.updateViewLayout(view, lp)
    }

    private fun renderState(state: AgentUiState) {
        val dotColor = when (state.phase) {
            CompanionPhase.IDLE -> "#38BDF8"
            CompanionPhase.LISTENING -> "#22C55E"
            CompanionPhase.THINKING -> "#A855F7"
            CompanionPhase.ACTING -> "#3B82F6"
            CompanionPhase.CONFIRMING -> "#F59E0B"
            CompanionPhase.DONE -> "#10B981"
            CompanionPhase.ERROR -> "#EF4444"
        }
        statusDot.background = roundedBg(Color.parseColor(dotColor), 12)
        val shortStatus = when (state.phase) {
            CompanionPhase.IDLE -> "Free-Friday"
            else -> state.statusText.take(26)
        }
        pillLabel.text = shortStatus
        stopButton.visibility = if (state.isRunning) View.VISIBLE else View.GONE

        val settings = controller.vault.loadSettings()
        modeBadge.text = "Mode: ${settings.runMode.label}  •  ${settings.provider.displayName}"

        if (state.lastReply.isNotBlank()) {
            replyView.text = state.lastReply
            replyView.visibility = View.VISIBLE
        } else {
            replyView.visibility = View.GONE
        }

        val pending = state.pendingConfirmation
        if (pending != null) {
            confirmText.text = "${pending.reason}\n(${pending.commandText})"
            confirmCard.visibility = View.VISIBLE
        } else {
            confirmCard.visibility = View.GONE
        }
    }

    override fun onDestroy() {
        isRunning = false
        serviceScope.cancel()
        rootView?.let { runCatching { wm.removeView(it) } }
        rootView = null
        super.onDestroy()
    }

    private fun ensureChannel() {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL_ID, "Freefall Companion", NotificationManager.IMPORTANCE_LOW)
        )
    }

    private fun buildNotification(): Notification {
        val openIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE,
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("Free-Friday Companion active")
            .setContentText("Tap to open Free-Friday settings and API key setup")
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentIntent(openIntent)
            .setOngoing(true)
            .build()
    }

    companion object {
        private const val CHANNEL_ID = "freefall_companion"
        private const val NOTIFICATION_ID = 4103

        @Volatile
        var isRunning: Boolean = false
            private set
    }
}
