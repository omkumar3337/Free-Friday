package run.freefall.android.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import run.freefall.android.accessibility.FreefallAccessibilityService
import run.freefall.android.agent.AgentController
import run.freefall.android.capture.MediaProjectionRequestActivity
import run.freefall.android.capture.ScreenCaptureService
import run.freefall.android.overlay.FloatingCompanionService

class MainActivity : ComponentActivity() {
    private lateinit var controller: AgentController

    private val micPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) {}

    private val notifPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) {}

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        controller = AgentController.get(this)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            notifPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }

        setContent {
            FreefallAppTheme {
                MainScreen(
                    controller = controller,
                    checkPermissions = {
                        PermissionStatus(
                            accessibility = FreefallAccessibilityService.isEnabled(),
                            overlay = Settings.canDrawOverlays(this),
                            screenCapture = ScreenCaptureService.isReady(),
                            microphone = controller.voice.hasMicPermission(),
                            overlayRunning = FloatingCompanionService.isRunning,
                        )
                    },
                    onOpenAccessibility = {
                        startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
                    },
                    onRequestOverlay = {
                        startActivity(
                            Intent(
                                Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                                Uri.parse("package:$packageName"),
                            )
                        )
                    },
                    onRequestScreenCapture = {
                        startActivity(Intent(this, MediaProjectionRequestActivity::class.java))
                    },
                    onRequestMic = {
                        micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                    },
                    onToggleOverlay = { enable ->
                        val intent = Intent(this, FloatingCompanionService::class.java)
                        if (enable) {
                            if (Settings.canDrawOverlays(this)) {
                                startForegroundService(intent)
                            }
                        } else {
                            stopService(intent)
                        }
                    },
                )
            }
        }
    }
}
