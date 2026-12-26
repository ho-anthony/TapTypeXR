package com.xrkeyboard

import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.xr.compose.platform.LocalSession
import androidx.xr.runtime.Session
import androidx.xr.scenecore.scene
import com.xrkeyboard.ui.KeyboardViewModel
import com.xrkeyboard.ui.SpatialKeyboardScreen
import com.xrkeyboard.xr.HandTrackingRepository
import com.xrkeyboard.xr.HandTrackingStatus
import com.xrkeyboard.xr.SpatialFingerBadgeOverlay
import kotlinx.coroutines.launch

/**
 * Main Android XR activity hosting the 8-Finger Dynamic Predictive Spatial Keyboard.
 *
 * Responsibilities:
 * - Requests `android.permission.HAND_TRACKING` and optional `android.permission.HEAD_TRACKING`
 *   via `RequestMultiplePermissions` (never blocking hand tracking on `HEAD_TRACKING`).
 * - Re-checks permissions and syncs `TapTypePreferences` on `onResume()`.
 * - Acquires Compose's `LocalSession.current` (avoiding duplicate unmanaged sessions), requests
 *   Full Space when available, and wires [SpatialFingerBadgeOverlay] directly to live
 *   `viewModel.spatialFrames` at 60-90Hz without recomposing Compose.
 * - Forwards hardware keyboard shortcuts (`1-8`, `Space`, `Backspace`, `Enter`, `Tab`, and `A-Z`
 *   when QWERTY fallback is open) for rapid emulator testing.
 */
class MainActivity : ComponentActivity() {

    private val viewModel: KeyboardViewModel by viewModels()
    private val sessionHelper = HandTrackingRepository()

    private var hasHandTrackingPermission by mutableStateOf(false)
    private var hasHeadTrackingPermission by mutableStateOf(false)
    private var xrRetryNonce by mutableIntStateOf(0)
    private var fallbackSession by mutableStateOf<Session?>(null)
    private var hasRequestedPermissionsOnce = false

    private val xrPermissionsLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) {
        refreshPermissionFlags()
        if (!hasHandTrackingPermission) {
            viewModel.onXrUnavailable(
                "HAND_TRACKING permission denied — grant permission to enable live XR hand tracking",
            )
        } else {
            xrRetryNonce++
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        refreshPermissionFlags()
        viewModel.syncPreferences()

        if (!hasHandTrackingPermission) {
            hasRequestedPermissionsOnce = true
            xrPermissionsLauncher.launch(
                arrayOf(HAND_TRACKING_PERMISSION, HEAD_TRACKING_PERMISSION),
            )
        }

        setContent {
            val localSession = LocalSession.current
            val resolvedSession = localSession ?: fallbackSession

            LaunchedEffect(localSession, hasHandTrackingPermission, xrRetryNonce) {
                if (!hasHandTrackingPermission) {
                    viewModel.onXrUnavailable(
                        "HAND_TRACKING permission required — tap Grant Permission to enable live XR hand tracking",
                    )
                    return@LaunchedEffect
                }

                val session = localSession ?: fallbackSession ?: sessionHelper
                    .tryCreateSession(this@MainActivity)
                    ?.also { fallbackSession = it }

                if (session != null) {
                    runCatching { session.scene.requestFullSpace() }
                    viewModel.startXrTracking(
                        session = session,
                        forceRestart = xrRetryNonce > 0,
                    )
                } else {
                    viewModel.onXrUnavailable(
                        "XR runtime unavailable on this device — using Mock Simulator",
                    )
                }
            }

            // Attach true 3D SceneCore finger-floating badges directly to the active XR Session.
            var fingerBadgeOverlay by remember { mutableStateOf<SpatialFingerBadgeOverlay?>(null) }

            DisposableEffect(resolvedSession) {
                val overlay = if (resolvedSession != null) {
                    runCatching {
                        SpatialFingerBadgeOverlay(resolvedSession, this@MainActivity).also {
                            it.attach()
                        }
                    }.getOrNull()
                } else {
                    null
                }
                fingerBadgeOverlay = overlay
                onDispose {
                    runCatching { overlay?.dispose() }
                    if (fingerBadgeOverlay === overlay) {
                        fingerBadgeOverlay = null
                    }
                }
            }

            // Drive 3D fingertip badges at 60-90Hz from StateFlows without triggering Compose recomposition.
            LaunchedEffect(fingerBadgeOverlay) {
                val overlay = fingerBadgeOverlay ?: return@LaunchedEffect

                launch {
                    viewModel.uiState.collect { state ->
                        val shouldShow = !state.useMockHands &&
                            state.trackingStatus is HandTrackingStatus.Active &&
                            !state.isFallbackQwertyOpen &&
                            !state.isSymbolsOpen
                        runCatching {
                            overlay.setVisible(shouldShow)
                            if (shouldShow) {
                                viewModel.spatialFrames.value?.let { latestFrame ->
                                    overlay.update(
                                        spatialFrame = latestFrame,
                                        prediction = state.predictionState,
                                        gesture = state.gestureUiState,
                                    )
                                }
                            }
                        }
                    }
                }

                launch {
                    viewModel.spatialFrames.collect { spatialFrame ->
                        val state = viewModel.uiState.value
                        val shouldShow = !state.useMockHands &&
                            state.trackingStatus is HandTrackingStatus.Active &&
                            !state.isFallbackQwertyOpen &&
                            !state.isSymbolsOpen
                        runCatching {
                            if (!shouldShow || spatialFrame == null) {
                                overlay.setVisible(false)
                            } else {
                                overlay.setVisible(true)
                                overlay.update(
                                    spatialFrame = spatialFrame,
                                    prediction = state.predictionState,
                                    gesture = state.gestureUiState,
                                )
                            }
                        }
                    }
                }
            }

            SpatialKeyboardScreen(
                viewModel = viewModel,
                onRequestHandPermission = ::requestHandTrackingPermission,
                onRetryXrTracking = ::retryXrTracking,
            )
        }
    }

    override fun onResume() {
        super.onResume()
        val hadHandPermission = hasHandTrackingPermission
        val hadHeadPermission = hasHeadTrackingPermission
        refreshPermissionFlags()
        viewModel.syncPreferences()

        val permissionUpgraded = (!hadHandPermission && hasHandTrackingPermission) ||
            (!hadHeadPermission && hasHeadTrackingPermission)
        if (hasHandTrackingPermission && permissionUpgraded) {
            xrRetryNonce++
        }
    }

    private fun refreshPermissionFlags() {
        hasHandTrackingPermission = ContextCompat.checkSelfPermission(
            this,
            HAND_TRACKING_PERMISSION,
        ) == PackageManager.PERMISSION_GRANTED
        hasHeadTrackingPermission = ContextCompat.checkSelfPermission(
            this,
            HEAD_TRACKING_PERMISSION,
        ) == PackageManager.PERMISSION_GRANTED
        viewModel.updatePermissionState(hasHandTrackingPermission)
    }

    private fun requestHandTrackingPermission() {
        refreshPermissionFlags()
        if (hasHandTrackingPermission) {
            xrRetryNonce++
            return
        }

        val permanentlyDenied = hasRequestedPermissionsOnce &&
            !ActivityCompat.shouldShowRequestPermissionRationale(this, HAND_TRACKING_PERMISSION)

        if (permanentlyDenied) {
            openAppPermissionSettings()
        } else {
            hasRequestedPermissionsOnce = true
            xrPermissionsLauncher.launch(
                arrayOf(HAND_TRACKING_PERMISSION, HEAD_TRACKING_PERMISSION),
            )
        }
    }

    private fun retryXrTracking() {
        refreshPermissionFlags()
        if (!hasHandTrackingPermission) {
            requestHandTrackingPermission()
        } else {
            xrRetryNonce++
        }
    }

    private fun openAppPermissionSettings() {
        runCatching {
            val intent = Intent(
                Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                Uri.fromParts("package", packageName, null),
            ).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            startActivity(intent)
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
        private const val HEAD_TRACKING_PERMISSION = "android.permission.HEAD_TRACKING"
    }
}
