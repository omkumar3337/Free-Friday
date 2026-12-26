package run.freefall.android.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import run.freefall.android.agent.AgentController
import run.freefall.android.model.AiProvider
import run.freefall.android.model.RunMode
import run.freefall.android.model.SttProvider

data class PermissionStatus(
    val accessibility: Boolean,
    val overlay: Boolean,
    val screenCapture: Boolean,
    val microphone: Boolean,
    val overlayRunning: Boolean,
)

@Composable
fun FreefallAppTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = darkColorScheme(
            primary = Color(0xFF38BDF8),
            secondary = Color(0xFF818CF8),
            background = Color(0xFF0B1120),
            surface = Color(0xFF131C31),
        ),
        content = content,
    )
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun MainScreen(
    controller: AgentController,
    checkPermissions: () -> PermissionStatus,
    onOpenAccessibility: () -> Unit,
    onRequestOverlay: () -> Unit,
    onRequestScreenCapture: () -> Unit,
    onRequestMic: () -> Unit,
    onToggleOverlay: (Boolean) -> Unit,
) {
    val scope = rememberCoroutineScope()
    val uiState by controller.state.collectAsState()

    var perms by remember { mutableStateOf(checkPermissions()) }
    LaunchedEffect(Unit) {
        while (true) {
            perms = checkPermissions()
            delay(800L)
        }
    }

    var settings by remember { mutableStateOf(controller.vault.loadSettings()) }
    var apiKeyInput by remember(settings.provider) {
        mutableStateOf(controller.vault.getApiKey(settings.provider))
    }
    var modelInput by remember(settings.provider) {
        mutableStateOf(controller.vault.getModel(settings.provider))
    }
    var baseUrlInput by remember { mutableStateOf(settings.customBaseUrl) }
    var showKey by remember { mutableStateOf(false) }
    var testStatus by remember { mutableStateOf("") }
    var taskInput by remember { mutableStateOf("open YouTube and search for doomsday trailer in tamil") }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text("Free-Friday", fontWeight = FontWeight.Bold)
                        Text(
                            "Bring Your Own API Key • v0.3.0",
                            style = MaterialTheme.typography.labelSmall,
                            color = Color(0xFF94A3B8),
                        )
                    }
                }
            )
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            // 1. Floating Companion & Mode Card
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                shape = RoundedCornerShape(16.dp),
            ) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("Floating Companion & Mode", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        RunMode.entries.forEach { mode ->
                            FilterChip(
                                selected = settings.runMode == mode,
                                onClick = {
                                    settings = settings.copy(runMode = mode)
                                    controller.vault.saveSettings(settings)
                                },
                                label = { Text(mode.label) },
                            )
                        }
                    }
                    Text(
                        settings.runMode.description,
                        style = MaterialTheme.typography.bodySmall,
                        color = Color(0xFF94A3B8),
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Button(
                            onClick = {
                                if (!perms.overlay) onRequestOverlay()
                                else onToggleOverlay(!perms.overlayRunning)
                            },
                            modifier = Modifier.weight(1f),
                        ) {
                            Text(
                                when {
                                    !perms.overlay -> "Grant Overlay Permission"
                                    perms.overlayRunning -> "Stop Floating Companion"
                                    else -> "Start Floating Companion"
                                }
                            )
                        }
                    }
                }
            }

            // 2. Permissions Readiness Card
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                shape = RoundedCornerShape(16.dp),
            ) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Android Permissions", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                    PermissionRow("Accessibility (tap, scroll, type)", perms.accessibility, onOpenAccessibility)
                    PermissionRow("Overlay (floating companion)", perms.overlay, onRequestOverlay)
                    PermissionRow("Screen Capture (AI vision)", perms.screenCapture, onRequestScreenCapture)
                    PermissionRow("Microphone (voice commands)", perms.microphone, onRequestMic)
                }
            }

            // 3. BYOK Provider & API Key Setup Card
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                shape = RoundedCornerShape(16.dp),
            ) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("Your API Keys (Stored Encrypted On-Device)", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                    Text(
                        "Every user supplies their own API key. Keys stay encrypted in Android Keystore and connect directly to your chosen provider.",
                        style = MaterialTheme.typography.bodySmall,
                        color = Color(0xFF94A3B8),
                    )

                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        AiProvider.entries.forEach { p ->
                            val hasSaved = controller.vault.hasKey(p)
                            FilterChip(
                                selected = settings.provider == p,
                                onClick = {
                                    settings = settings.copy(provider = p, model = controller.vault.getModel(p))
                                    apiKeyInput = controller.vault.getApiKey(p)
                                    modelInput = controller.vault.getModel(p)
                                    testStatus = ""
                                    controller.vault.saveSettings(settings)
                                },
                                label = {
                                    Text(if (p.requiresKey && hasSaved) "${p.displayName} ✓" else p.displayName)
                                },
                            )
                        }
                    }

                    if (settings.provider != AiProvider.DEMO) {
                        OutlinedTextField(
                            value = modelInput,
                            onValueChange = { modelInput = it },
                            label = { Text("Model ID") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }

                    if (settings.provider == AiProvider.OPENAI_COMPATIBLE) {
                        OutlinedTextField(
                            value = baseUrlInput,
                            onValueChange = { baseUrlInput = it },
                            label = { Text("Base URL (e.g. http://127.0.0.1:11434/v1)") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }

                    if (settings.provider != AiProvider.DEMO) {
                        OutlinedTextField(
                            value = apiKeyInput,
                            onValueChange = { apiKeyInput = it },
                            label = { Text("${settings.provider.displayName} API Key") },
                            placeholder = { Text(settings.provider.keyHint) },
                            singleLine = true,
                            visualTransformation = if (showKey) VisualTransformation.None else PasswordVisualTransformation(),
                            trailingIcon = {
                                IconButton(onClick = { showKey = !showKey }) {
                                    Icon(
                                        if (showKey) Icons.Default.VisibilityOff else Icons.Default.Visibility,
                                        contentDescription = "Toggle key visibility",
                                    )
                                }
                            },
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }

                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(
                            onClick = {
                                controller.vault.setApiKey(settings.provider, apiKeyInput)
                                controller.vault.setModel(settings.provider, modelInput)
                                settings = settings.copy(
                                    model = modelInput.trim().ifEmpty { settings.provider.defaultModel },
                                    customBaseUrl = baseUrlInput.trim(),
                                )
                                controller.vault.saveSettings(settings)
                                testStatus = "Saved locally."
                            },
                            modifier = Modifier.weight(1f),
                        ) {
                            Text("Save Key")
                        }
                        OutlinedButton(
                            onClick = {
                                controller.vault.setApiKey(settings.provider, apiKeyInput)
                                controller.vault.setModel(settings.provider, modelInput)
                                settings = settings.copy(
                                    model = modelInput.trim().ifEmpty { settings.provider.defaultModel },
                                    customBaseUrl = baseUrlInput.trim(),
                                )
                                controller.vault.saveSettings(settings)
                                testStatus = "Testing..."
                                scope.launch {
                                    testStatus = runCatching { controller.client.ping(settings) }
                                        .getOrElse { controller.vault.redact("Failed: ${it.message}") }
                                }
                            },
                            modifier = Modifier.weight(1f),
                        ) {
                            Text("Test Connection")
                        }
                    }

                    if (testStatus.isNotBlank()) {
                        Text(testStatus, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
                    }

                    Spacer(Modifier.height(4.dp))
                    Text("Voice Speech-to-Text", style = MaterialTheme.typography.labelLarge)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        SttProvider.entries.forEach { stt ->
                            FilterChip(
                                selected = settings.sttProvider == stt,
                                onClick = {
                                    settings = settings.copy(sttProvider = stt)
                                    controller.vault.saveSettings(settings)
                                },
                                label = { Text(stt.displayName) },
                            )
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Confirm risky actions", style = MaterialTheme.typography.bodyMedium)
                            Text(
                                "Ask before send, delete, pay, or login actions",
                                style = MaterialTheme.typography.bodySmall,
                                color = Color(0xFF94A3B8),
                            )
                        }
                        Switch(
                            checked = settings.confirmRiskyActions,
                            onCheckedChange = { checked ->
                                settings = settings.copy(confirmRiskyActions = checked)
                                controller.vault.saveSettings(settings)
                            },
                        )
                    }
                }
            }

            // 4. Test Command & Live Log Card
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                shape = RoundedCornerShape(16.dp),
            ) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("Run Task / Console", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                    OutlinedTextField(
                        value = taskInput,
                        onValueChange = { taskInput = it },
                        label = { Text("Command or task") },
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(
                            onClick = { controller.runTask(taskInput) },
                            enabled = !uiState.isRunning,
                            modifier = Modifier.weight(1f),
                        ) {
                            Icon(Icons.Default.PlayArrow, contentDescription = null)
                            Spacer(Modifier.width(4.dp))
                            Text("Run")
                        }
                        OutlinedButton(
                            onClick = { controller.startVoiceTask() },
                            enabled = !uiState.isRunning,
                        ) {
                            Icon(Icons.Default.Mic, contentDescription = null)
                            Spacer(Modifier.width(4.dp))
                            Text("Speak")
                        }
                        if (uiState.isRunning) {
                            Button(
                                onClick = { controller.stop() },
                                colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFDC2626)),
                            ) {
                                Icon(Icons.Default.Stop, contentDescription = null)
                            }
                        }
                    }

                    Text("Status: ${uiState.statusText}", style = MaterialTheme.typography.bodySmall, color = Color(0xFF38BDF8))

                    if (uiState.logs.isNotEmpty()) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .background(Color(0xFF060A14), RoundedCornerShape(10.dp))
                                .padding(10.dp),
                        ) {
                            uiState.logs.takeLast(14).forEach { line ->
                                Text(
                                    text = line,
                                    fontFamily = FontFamily.Monospace,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = Color(0xFFCBD5E1),
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun PermissionRow(label: String, granted: Boolean, onClick: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.weight(1f)) {
            Icon(
                imageVector = if (granted) Icons.Default.CheckCircle else Icons.Default.Warning,
                contentDescription = null,
                tint = if (granted) Color(0xFF10B981) else Color(0xFFF59E0B),
            )
            Spacer(Modifier.width(10.dp))
            Text(label, style = MaterialTheme.typography.bodyMedium)
        }
        Text(
            text = if (granted) "Ready" else "Enable",
            color = if (granted) Color(0xFF10B981) else Color(0xFF38BDF8),
            style = MaterialTheme.typography.labelLarge,
        )
    }
}
