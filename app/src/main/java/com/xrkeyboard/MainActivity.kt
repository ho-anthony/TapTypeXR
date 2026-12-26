package com.xrkeyboard

import android.content.pm.PackageManager
import android.os.Bundle
import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import androidx.xr.compose.platform.LocalSession
import com.xrkeyboard.ui.KeyboardViewModel
import com.xrkeyboard.ui.SpatialKeyboardScreen
import com.xrkeyboard.xr.HandTrackingRepository

/**
 * Main Android XR activity hosting the 8-Finger Dynamic Predictive Spatial Keyboard.
 *
 * Responsibilities:
 * - Requests `android.permission.HAND_TRACKING` via the Activity Result API.
 * - Acquires and configures an ARCore for Jetpack XR `Session` via Compose's `LocalSession.current`
 *   (falling back to `Session.create(this)` if absent) when permission is granted, degrading
 *   cleanly to the built-in Mock Hand Simulator on non-XR devices or emulators.
 * - Forwards hardware keyboard shortcuts (`1-8`, `Space`, `Backspace`, `Enter`, `Tab`, and `A-Z`
 *   when QWERTY fallback is open) for rapid emulator testing.
 */
class MainActivity : ComponentActivity() {

    private val viewModel: KeyboardViewModel by viewModels()
    private val sessionHelper = HandTrackingRepository()

    private var hasHandTrackingPermission by mutableStateOf(false)
    private var xrInitAttempted = false

    private val handTrackingPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        hasHandTrackingPermission = granted
        if (!granted) {
            viewModel.onXrUnavailable("HAND_TRACKING permission denied — using Mock Simulator")
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        hasHandTrackingPermission = ContextCompat.checkSelfPermission(
            this,
            HAND_TRACKING_PERMISSION,
        ) == PackageManager.PERMISSION_GRANTED

        if (!hasHandTrackingPermission) {
            handTrackingPermissionLauncher.launch(HAND_TRACKING_PERMISSION)
        }

        setContent {
            val localSession = LocalSession.current

            LaunchedEffect(localSession, hasHandTrackingPermission) {
                if (!hasHandTrackingPermission) return@LaunchedEffect

                val session = localSession ?: if (!xrInitAttempted) {
                    xrInitAttempted = true
                    sessionHelper.tryCreateSession(this@MainActivity)
                } else {
                    null
                }

                if (session != null) {
                    xrInitAttempted = true
                    viewModel.startXrTracking(session)
                } else {
                    viewModel.onXrUnavailable("XR runtime unavailable — using Mock Simulator")
                }
            }

            SpatialKeyboardScreen(viewModel = viewModel)
        }
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        val state = viewModel.uiState.value

        // When the fallback QWERTY panel is open, allow direct A-Z hardware typing too.
        if (state.isFallbackQwertyOpen && event != null) {
            val unicodeChar = event.unicodeChar
            if (unicodeChar in 'a'.code..'z'.code || unicodeChar in 'A'.code..'Z'.code) {
                viewModel.onFallbackQwertyChar(unicodeChar.toChar().lowercaseChar())
                return true
            }
        }

        // Route emulator testing shortcuts (1-8, Space, Backspace, Enter, Tab) through mock controller.
        if (viewModel.mockController.handleHardwareKeyDown(keyCode)) {
            return true
        }

        return super.onKeyDown(keyCode, event)
    }

    companion object {
        private const val HAND_TRACKING_PERMISSION = "android.permission.HAND_TRACKING"
    }
}
