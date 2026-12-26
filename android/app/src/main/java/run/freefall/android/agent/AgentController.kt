package run.freefall.android.agent

import android.content.Context
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import run.freefall.android.accessibility.FreefallAccessibilityService
import run.freefall.android.capture.ScreenCaptureService
import run.freefall.android.model.AgentSettings
import run.freefall.android.model.AiProvider
import run.freefall.android.model.RunMode
import run.freefall.android.model.SttProvider
import run.freefall.android.net.ProviderClient
import run.freefall.android.storage.KeyVault
import run.freefall.android.voice.VoiceInputManager

enum class CompanionPhase {
    IDLE,
    LISTENING,
    THINKING,
    ACTING,
    CONFIRMING,
    DONE,
    ERROR,
}

data class PendingConfirmation(
    val reason: String,
    val commandText: String,
)

data class AgentUiState(
    val phase: CompanionPhase = CompanionPhase.IDLE,
    val statusText: String = "Ready",
    val lastReply: String = "",
    val logs: List<String> = emptyList(),
    val pendingConfirmation: PendingConfirmation? = null,
    val isRunning: Boolean = false,
)

class AgentController private constructor(private val appContext: Context) {
    val vault = KeyVault(appContext)
    val client = ProviderClient(vault)
    val voice = VoiceInputManager(appContext)

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var activeJob: Job? = null
    private var confirmDeferred: CompletableDeferred<Boolean>? = null

    private val _state = MutableStateFlow(AgentUiState())
    val state: StateFlow<AgentUiState> = _state.asStateFlow()

    fun appendLog(line: String) {
        _state.update { cur ->
            val updated = (cur.logs + line).takeLast(120)
            cur.copy(logs = updated)
        }
    }

    fun clearLogs() {
        _state.update { it.copy(logs = emptyList(), lastReply = "", statusText = "Ready", phase = CompanionPhase.IDLE) }
    }

    fun startVoiceTask() {
        if (_state.value.isRunning) return
        val settings = vault.loadSettings()
        if (!voice.hasMicPermission()) {
            setError("Grant Microphone permission in the Freefall app first.")
            return
        }
        _state.update { it.copy(phase = CompanionPhase.LISTENING, statusText = "Listening...", isRunning = true) }
        appendLog("[voice] listening (${settings.sttProvider.displayName})")

        if (settings.sttProvider == SttProvider.ANDROID_SPEECH) {
            voice.listenWithAndroidSpeech(
                languageCode = settings.languageCode,
                onResult = { spoken ->
                    appendLog("[voice] heard: \"$spoken\"")
                    _state.update { it.copy(isRunning = false) }
                    runTask(spoken)
                },
                onError = { err ->
                    _state.update { it.copy(isRunning = false) }
                    setError(err)
                },
            )
        } else {
            activeJob = scope.launch {
                try {
                    val wav = voice.recordWavClip(maxSeconds = 8)
                    _state.update { it.copy(phase = CompanionPhase.THINKING, statusText = "Transcribing audio...") }
                    val transcript = client.transcribeWav(settings, wav)
                    if (transcript.isBlank()) {
                        setError("Did not hear a command.")
                        return@launch
                    }
                    appendLog("[voice] heard: \"$transcript\"")
                    _state.update { it.copy(isRunning = false) }
                    runTask(transcript)
                } catch (_: CancellationException) {
                    setStopped()
                } catch (e: Exception) {
                    setError(vault.redact(e.message ?: "Voice transcription failed"))
                }
            }
        }
    }

    fun runTask(rawTask: String) {
        val task = rawTask.trim()
        if (task.isEmpty()) return
        stop()

        val settings = vault.loadSettings()
        val a11y = FreefallAccessibilityService.instance
        if (settings.runMode == RunMode.LIVE && a11y == null) {
            setError("Enable Freefall Accessibility Service for Live mode.")
            return
        }

        activeJob = scope.launch {
            _state.update {
                it.copy(
                    phase = CompanionPhase.THINKING,
                    statusText = "Running: ${task.take(40)}",
                    lastReply = "",
                    isRunning = true,
                )
            }
            appendLog("--- task (${settings.runMode.label}): $task ---")

            try {
                executeLoop(task, settings)
            } catch (_: CancellationException) {
                setStopped()
            } catch (e: Exception) {
                setError(vault.redact(e.message ?: "Unexpected error"))
            }
        }
    }

    private suspend fun executeLoop(task: String, settings: AgentSettings) {
        val dm = appContext.resources.displayMetrics
        val screenW = dm.widthPixels.coerceAtLeast(1)
        val screenH = dm.heightPixels.coerceAtLeast(1)

        // 1. Instant local commands (<1 ms, zero API usage)
        val instant = InstantCommands.match(task, screenW, screenH)
        if (instant != null) {
            appendLog("[instant] matched ${instant.size - 1} command(s)")
            for (cmd in instant) {
                val res = dispatchCommand(cmd, emptyList(), settings, screenW, screenH, screenW, screenH)
                if (res.finished) {
                    finishDone(res.summary ?: "Done")
                    return
                }
            }
            finishDone("Done")
            return
        }

        // 2. AI vision + accessibility loop
        if (settings.provider.requiresKey && !vault.hasKey(settings.provider)) {
            setError("Add your ${settings.provider.displayName} API key in Freefall settings first.")
            return
        }

        val captureSvc = ScreenCaptureService.instance
        if (settings.provider != AiProvider.DEMO && captureSvc == null) {
            appendLog("[warn] screen capture off; planning from accessibility tree only")
        }

        val systemPrompt = PromptBuilder.buildSystemPrompt(
            screenWidth = captureSvc?.captureFrame()?.frameWidth ?: screenW,
            screenHeight = captureSvc?.captureFrame()?.frameHeight ?: screenH,
            guideOnly = settings.runMode == RunMode.GUIDE,
        )
        val history = mutableListOf<String>()

        for (turn in 1..settings.maxTurns) {
            _state.update { it.copy(phase = CompanionPhase.THINKING, statusText = "Turn $turn: thinking...") }
            val a11y = FreefallAccessibilityService.instance
            val elements = a11y?.dumpElements().orEmpty()
            val frame = captureSvc?.captureFrame()
            val frameW = frame?.frameWidth ?: screenW
            val frameH = frame?.frameHeight ?: screenH
            val realW = frame?.screenWidth ?: screenW
            val realH = frame?.screenHeight ?: screenH

            val userMsg = PromptBuilder.buildTurnMessage(
                task = task,
                turn = turn,
                foregroundPackage = a11y?.currentPackage,
                elements = elements,
                history = history,
            )

            val rawReply = client.planTurn(settings, systemPrompt, userMsg, frame?.jpegBytes)
            val cmds = CommandParser.parseLines(rawReply)
            appendLog("[turn $turn] ${cmds.size} cmd(s) from ${settings.provider.displayName}")
            if (cmds.isEmpty()) {
                history.add("turn $turn: (model returned no commands)")
                if (turn == settings.maxTurns) break
                continue
            }

            for (cmd in cmds) {
                val outcome = dispatchCommand(cmd, elements, settings, frameW, frameH, realW, realH)
                history.add(cmd.describe())
                if (outcome.finished) {
                    finishDone(outcome.summary ?: "Task finished")
                    return
                }
            }
            delay(450L)
        }
        finishDone("Reached max turns (${settings.maxTurns})")
    }

    private data class DispatchOutcome(val finished: Boolean = false, val summary: String? = null)

    private suspend fun dispatchCommand(
        cmd: FreefallCommand,
        elements: List<UiElement>,
        settings: AgentSettings,
        frameW: Int,
        frameH: Int,
        screenW: Int,
        screenH: Int,
    ): DispatchOutcome {
        when (cmd) {
            is FreefallCommand.Say -> {
                _state.update { it.copy(lastReply = cmd.message, statusText = cmd.message) }
                appendLog("say: ${cmd.message}")
                return DispatchOutcome()
            }
            is FreefallCommand.Answer -> {
                _state.update { it.copy(lastReply = cmd.text, statusText = cmd.text.take(80)) }
                appendLog("answer: ${cmd.text}")
                return DispatchOutcome()
            }
            is FreefallCommand.Done -> {
                appendLog("done: ${cmd.summary}")
                return DispatchOutcome(finished = true, summary = cmd.summary)
            }
            is FreefallCommand.Wait -> {
                appendLog("wait ${cmd.ms}ms")
                delay(cmd.ms)
                return DispatchOutcome()
            }
            else -> Unit
        }

        if (settings.runMode == RunMode.DRY_RUN) {
            appendLog("[dry-run] would run: ${cmd.describe()}")
            return DispatchOutcome()
        }
        if (settings.runMode == RunMode.GUIDE) {
            appendLog("[guide] skipped acting command: ${cmd.describe()}")
            return DispatchOutcome()
        }

        when (val decision = SafetyGate.evaluate(cmd, elements, settings.confirmRiskyActions)) {
            is GateDecision.Deny -> {
                appendLog("[safety] ${decision.reason}")
                return DispatchOutcome()
            }
            is GateDecision.Confirm -> {
                val allowed = requestUserConfirmation(decision.reason, cmd.describe())
                if (!allowed) {
                    appendLog("[safety] user cancelled: ${cmd.describe()}")
                    return DispatchOutcome(finished = true, summary = "Stopped by user")
                }
            }
            GateDecision.Allow -> Unit
        }

        val a11y = FreefallAccessibilityService.instance
        if (a11y == null) {
            throw IllegalStateException("Accessibility service disconnected")
        }

        _state.update { it.copy(phase = CompanionPhase.ACTING, statusText = cmd.describe()) }
        val sx = screenW.toFloat() / frameW.coerceAtLeast(1).toFloat()
        val sy = screenH.toFloat() / frameH.coerceAtLeast(1).toFloat()

        val ok = when (cmd) {
            is FreefallCommand.Click -> if (cmd.count > 1) a11y.doubleTap(cmd.x * sx, cmd.y * sy) else a11y.tap(cmd.x * sx, cmd.y * sy)
            is FreefallCommand.LongPress -> a11y.longPress(cmd.x * sx, cmd.y * sy)
            is FreefallCommand.Swipe -> a11y.swipe(cmd.x1 * sx, cmd.y1 * sy, cmd.x2 * sx, cmd.y2 * sy, cmd.durationMs)
            is FreefallCommand.Scroll -> a11y.scroll(cmd.x * sx, cmd.y * sy, cmd.dx * sx, cmd.dy * sy)
            is FreefallCommand.PressElement -> a11y.pressElement(cmd.elementId)
            is FreefallCommand.TypeText -> a11y.typeText(cmd.text, cmd.elementId)
            is FreefallCommand.Open -> a11y.openAppOrUrl(cmd.target)
            is FreefallCommand.PressKey -> a11y.pressKey(cmd.key)
            else -> true
        }
        appendLog("[live] ${cmd.describe()} -> ${if (ok) "ok" else "failed"}")
        delay(220L)
        return DispatchOutcome()
    }

    private suspend fun requestUserConfirmation(reason: String, commandText: String): Boolean {
        val deferred = CompletableDeferred<Boolean>()
        confirmDeferred?.cancel()
        confirmDeferred = deferred
        _state.update {
            it.copy(
                phase = CompanionPhase.CONFIRMING,
                statusText = reason,
                pendingConfirmation = PendingConfirmation(reason, commandText),
            )
        }
        return try {
            deferred.await()
        } finally {
            _state.update { it.copy(pendingConfirmation = null) }
            if (confirmDeferred === deferred) confirmDeferred = null
        }
    }

    fun resolveConfirmation(allowed: Boolean) {
        confirmDeferred?.complete(allowed)
    }

    fun stop() {
        voice.stop()
        confirmDeferred?.complete(false)
        confirmDeferred = null
        activeJob?.cancel()
        activeJob = null
        if (_state.value.isRunning) {
            setStopped()
        }
    }

    private fun finishDone(summary: String) {
        _state.update {
            it.copy(
                phase = CompanionPhase.DONE,
                statusText = summary,
                lastReply = it.lastReply.ifBlank { summary },
                pendingConfirmation = null,
                isRunning = false,
            )
        }
    }

    private fun setStopped() {
        _state.update {
            it.copy(
                phase = CompanionPhase.IDLE,
                statusText = "Stopped",
                pendingConfirmation = null,
                isRunning = false,
            )
        }
        appendLog("[stopped]")
    }

    private fun setError(message: String) {
        _state.update {
            it.copy(
                phase = CompanionPhase.ERROR,
                statusText = message,
                pendingConfirmation = null,
                isRunning = false,
            )
        }
        appendLog("[error] $message")
    }

    companion object {
        @Volatile
        private var instance: AgentController? = null

        fun get(context: Context): AgentController =
            instance ?: synchronized(this) {
                instance ?: AgentController(context.applicationContext).also { instance = it }
            }
    }
}
