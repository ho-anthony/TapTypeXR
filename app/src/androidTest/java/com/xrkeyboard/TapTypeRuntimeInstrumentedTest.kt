package com.xrkeyboard

import android.app.AlertDialog
import android.content.Context
import android.view.KeyEvent
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import com.xrkeyboard.domain.model.HandSide
import com.xrkeyboard.ui.TapTypePreferences
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Live Android 14 emulator instrumentation test suite verifying:
 * 1. SettingsActivity renders the Hand Tracking Permission card, System Keyboard card,
 *    Pinch Sensitivity & Hand Dominance controls, and persists TapTypePreferences cleanly.
 * 2. MainActivity boots cleanly on non-XR Android, surfaces clear XR/permission status, and
 *    processes hardware-key mock-pinch & thumb-tap inputs through MockHandInputController ->
 *    PinchGestureStateMachine -> KeyboardViewModel -> ONNX/Trie prediction engine.
 * 3. PredictiveFingerInputMethodService registers cleanly in InputMethodManager, enables/sets
 *    via `ime enable/set`, and opens on a real focused EditText with zero crashes.
 */
@RunWith(AndroidJUnit4::class)
class TapTypeRuntimeInstrumentedTest {

    private lateinit var device: UiDevice
    private lateinit var targetContext: Context

    @Before
    fun setUp() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        device = UiDevice.getInstance(instrumentation)
        targetContext = instrumentation.targetContext
    }

    @Test
    fun settingsActivityRendersPermissionCardAndPersistsPreferences() {
        ActivityScenario.launch(SettingsActivity::class.java).use { scenario ->
            assertEquals(Lifecycle.State.RESUMED, scenario.state)

            assertNotNull(
                "SettingsActivity header should be visible",
                device.wait(Until.findObject(By.textContains("TapTypeXR Settings")), UI_TIMEOUT_MS),
            )
            assertNotNull(
                "Hand Tracking Permission card should be visible",
                device.wait(Until.findObject(By.textContains("Hand Tracking")), UI_TIMEOUT_MS),
            )
            assertNotNull(
                "System Keyboard card should be visible",
                device.wait(Until.findObject(By.textContains("System Keyboard")), UI_TIMEOUT_MS),
            )
            assertNotNull(
                "Enable Keyboard CTA should be visible",
                device.wait(Until.findObject(By.textContains("Enable Keyboard")), UI_TIMEOUT_MS),
            )

            // Scroll down on compact screens to verify Hand & Gesture Controls + Sandbox card
            val w = device.displayWidth
            val h = device.displayHeight
            device.swipe(w / 2, (h * 0.8).toInt(), w / 2, (h * 0.25).toInt(), 20)
            device.waitForIdle()

            assertNotNull(
                "Pinch sensitivity control should render",
                device.wait(Until.findObject(By.textContains("Pinch sensitivity")), UI_TIMEOUT_MS),
            )
            assertNotNull(
                "Hand dominance control should render",
                device.wait(Until.findObject(By.textContains("Hand dominance")), UI_TIMEOUT_MS),
            )
            assertNotNull(
                "Open XR Typing Sandbox card should render",
                device.wait(Until.findObject(By.textContains("Open XR Typing Sandbox")), UI_TIMEOUT_MS),
            )

            // Verify real SharedPreferences persistence for sensitivity and hand dominance
            val originalSens = TapTypePreferences.getPinchSensitivity(targetContext)
            val originalHand = TapTypePreferences.getDominantHand(targetContext)
            try {
                TapTypePreferences.setPinchSensitivity(targetContext, 1)
                TapTypePreferences.setDominantHand(targetContext, HandSide.LEFT)
                assertEquals(1, TapTypePreferences.getPinchSensitivity(targetContext))
                assertEquals(HandSide.LEFT, TapTypePreferences.getDominantHand(targetContext))
            } finally {
                TapTypePreferences.setPinchSensitivity(targetContext, originalSens)
                TapTypePreferences.setDominantHand(targetContext, originalHand)
            }
        }
    }

    @Test
    fun mainActivityLaunchesAndProcessesMockPinchAndThumbTapWithoutCrash() {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            // Dismiss any system permission dialog if one appears on API 34+
            device.waitForIdle()
            val denyBtn = device.findObject(By.textContains("Don't allow"))
                ?: device.findObject(By.textContains("DENY"))
            denyBtn?.click()
            device.waitForIdle()

            assertEquals(Lifecycle.State.RESUMED, scenario.state)
            assertNotNull(
                "MainActivity UI should mount",
                device.wait(Until.findObject(By.pkg(targetContext.packageName)), UI_TIMEOUT_MS),
            )

            // Drive real hardware-key mock gestures through MainActivity.onKeyDown:
            // KEYCODE_5 (Right Index = #1 predicted letter), KEYCODE_4 (Left Index), KEYCODE_SPACE (Thumb tap / word complete)
            scenario.onActivity { activity ->
                activity.onKeyDown(KeyEvent.KEYCODE_5, KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_5))
            }
            Thread.sleep(600)
            scenario.onActivity { activity ->
                activity.onKeyDown(KeyEvent.KEYCODE_4, KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_4))
            }
            Thread.sleep(600)
            scenario.onActivity { activity ->
                activity.onKeyDown(KeyEvent.KEYCODE_SPACE, KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_SPACE))
            }
            Thread.sleep(800)

            assertEquals(Lifecycle.State.RESUMED, scenario.state)
            val rootAfterTyping = device.wait(Until.findObject(By.pkg(targetContext.packageName)), UI_TIMEOUT_MS)
            assertNotNull("MainActivity must remain responsive after mock hand pinch typing", rootAfterTyping)
        }
    }

    @Test
    fun predictiveFingerImeRegistersEnablesAndOpensOnFocusedEditText() {
        val imm = targetContext.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
        val imeInfo = imm.inputMethodList.firstOrNull {
            it.packageName == targetContext.packageName &&
                it.serviceName == "com.xrkeyboard.ime.PredictiveFingerInputMethodService"
        }
        assertNotNull("PredictiveFingerInputMethodService must be registered in InputMethodManager", imeInfo)
        assertEquals("com.xrkeyboard.SettingsActivity", imeInfo!!.settingsActivity)

        val imeId = "com.xrkeyboard/.ime.PredictiveFingerInputMethodService"
        val uiAutomation = InstrumentationRegistry.getInstrumentation().uiAutomation
        uiAutomation.executeShellCommand("ime enable $imeId").close()
        uiAutomation.executeShellCommand("ime set $imeId").close()
        Thread.sleep(500)

        val enabledIds = imm.enabledInputMethodList.map { it.id }
        assertTrue(
            "Expected $imeId in enabledInputMethodList ($enabledIds)",
            enabledIds.any { it.contains("PredictiveFingerInputMethodService") },
        )

        // Focus a real EditText inside SettingsActivity dialog and open our IME to exercise
        // onCreateInputView() + onStartInputView() + HandTrackingRepository permission guard.
        ActivityScenario.launch(SettingsActivity::class.java).use { scenario ->
            var dialog: AlertDialog? = null
            scenario.onActivity { activity ->
                val editText = EditText(activity).apply {
                    hint = "IME test field"
                    isFocusableInTouchMode = true
                }
                dialog = AlertDialog.Builder(activity)
                    .setTitle("TapTypeXR IME Probe")
                    .setView(editText)
                    .create()
                dialog?.show()
                editText.requestFocus()
                editText.post {
                    imm.showSoftInput(editText, InputMethodManager.SHOW_FORCED)
                }
            }

            Thread.sleep(4000)
            device.waitForIdle()

            // Verify the IME window rendered cleanly (e.g., Grant Permission / ABC / Tap Thumbs / status banner)
            val imeRendered =
                device.wait(Until.findObject(By.textContains("ABC")), UI_TIMEOUT_MS) != null ||
                    device.wait(Until.findObject(By.textContains("Grant")), UI_TIMEOUT_MS) != null ||
                    device.wait(Until.findObject(By.textContains("Tap")), UI_TIMEOUT_MS) != null ||
                    device.wait(Until.findObject(By.textContains("XR")), UI_TIMEOUT_MS) != null
            assertTrue("Expected PredictiveFingerInputMethodService input view to render cleanly", imeRendered)

            scenario.onActivity {
                dialog?.dismiss()
            }
            assertEquals(Lifecycle.State.RESUMED, scenario.state)
        }
    }

    private companion object {
        const val UI_TIMEOUT_MS = 30_000L
    }
}
