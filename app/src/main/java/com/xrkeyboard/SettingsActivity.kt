package com.xrkeyboard

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.view.inputmethod.InputMethodManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.EditNote
import androidx.compose.material.icons.rounded.Keyboard
import androidx.compose.material.icons.rounded.PanTool
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.xrkeyboard.domain.model.HandSide
import com.xrkeyboard.ui.TapTypePreferences
import kotlin.math.roundToInt

private val SettingsPrimary = Color(0xFF8AEBFF)
private val SettingsPrimaryContainer = Color(0xFF22D3EE)
private val SettingsOnPrimaryContainer = Color(0xFF005763)
private val SettingsTertiary = Color(0xFFFFD6A7)
private val SettingsTertiaryContainer = Color(0xFFFFB147)
private val SettingsOnTertiaryContainer = Color(0xFF704500)
private val SettingsSurface = Color(0xFF0F131C)
private val SettingsSurfaceLowest = Color(0xFF0A0E16)
private val SettingsSurfaceLow = Color(0xFF181C24)
private val SettingsSurfaceHigh = Color(0xFF262A33)
private val SettingsOnSurface = Color(0xFFDFE2EE)
private val SettingsOnSurfaceVariant = Color(0xFFBBC9CD)
private val SettingsOutlineVariant = Color(0xFF3C494C)

private val SettingsColorScheme = darkColorScheme(
    primary = SettingsPrimary,
    primaryContainer = SettingsPrimaryContainer,
    onPrimaryContainer = SettingsOnPrimaryContainer,
    tertiary = SettingsTertiary,
    tertiaryContainer = SettingsTertiaryContainer,
    onTertiaryContainer = SettingsOnTertiaryContainer,
    background = SettingsSurface,
    onBackground = SettingsOnSurface,
    surface = SettingsSurface,
    onSurface = SettingsOnSurface,
    outlineVariant = SettingsOutlineVariant,
)

/**
 * Dedicated IME settings activity launched directly from Android's System Input Settings
 * (`res/xml/method.xml` `android:settingsActivity`).
 */
class SettingsActivity : ComponentActivity() {

    private var hasHandPermission by mutableStateOf(false)
    private var hasHeadPermission by mutableStateOf(false)
    private var hasPromptedPermissionsOnce = false

    private val xrPermissionsLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) {
        refreshPermissions()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        refreshPermissions()

        setContent {
            MaterialTheme(colorScheme = SettingsColorScheme) {
                TapTypeSettingsScreen(
                    hasHandPermission = hasHandPermission,
                    hasHeadPermission = hasHeadPermission,
                    onRefreshPermissions = ::refreshPermissions,
                    onRequestHandTracking = ::requestHandTrackingPermissions,
                    onOpenAppSettings = ::openAppPermissionSettings,
                    onBack = { finish() },
                    onOpenSandbox = {
                        startActivity(Intent(this, MainActivity::class.java))
                    },
                )
            }
        }
    }

    private fun refreshPermissions() {
        hasHandPermission = ContextCompat.checkSelfPermission(
            this,
            HAND_TRACKING_PERMISSION,
        ) == PackageManager.PERMISSION_GRANTED
        hasHeadPermission = ContextCompat.checkSelfPermission(
            this,
            HEAD_TRACKING_PERMISSION,
        ) == PackageManager.PERMISSION_GRANTED
    }

    private fun requestHandTrackingPermissions() {
        refreshPermissions()
        val missing = buildList {
            if (!hasHandPermission) add(HAND_TRACKING_PERMISSION)
            if (!hasHeadPermission) add(HEAD_TRACKING_PERMISSION)
        }
        if (missing.isEmpty()) return

        val permanentlyDenied = hasPromptedPermissionsOnce &&
            !hasHandPermission &&
            !ActivityCompat.shouldShowRequestPermissionRationale(this, HAND_TRACKING_PERMISSION)

        if (permanentlyDenied) {
            openAppPermissionSettings()
        } else {
            hasPromptedPermissionsOnce = true
            xrPermissionsLauncher.launch(missing.toTypedArray())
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

    companion object {
        const val HAND_TRACKING_PERMISSION = "android.permission.HAND_TRACKING"
        const val HEAD_TRACKING_PERMISSION = "android.permission.HEAD_TRACKING"
    }
}

@Composable
private fun TapTypeSettingsScreen(
    hasHandPermission: Boolean,
    hasHeadPermission: Boolean,
    onRefreshPermissions: () -> Unit,
    onRequestHandTracking: () -> Unit,
    onOpenAppSettings: () -> Unit,
    onBack: () -> Unit,
    onOpenSandbox: () -> Unit,
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val imm = remember(context) {
        context.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
    }

    var isImeEnabled by remember { mutableStateOf(checkImeEnabled(context, imm)) }
    var pinchSensitivity by remember { mutableIntStateOf(TapTypePreferences.getPinchSensitivity(context)) }
    var dominantHand by remember { mutableStateOf(TapTypePreferences.getDominantHand(context)) }

    // Refresh permissions and IME status whenever returning from system settings or permission dialog.
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                onRefreshPermissions()
                isImeEnabled = checkImeEnabled(context, imm)
                pinchSensitivity = TapTypePreferences.getPinchSensitivity(context)
                dominantHand = TapTypePreferences.getDominantHand(context)
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(
                Brush.verticalGradient(
                    colors = listOf(SettingsSurfaceLowest, SettingsSurface, Color(0xFF141926)),
                ),
            )
            .safeDrawingPadding(),
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 16.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            // Header Bar
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .widthIn(max = 760.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Surface(
                    shape = CircleShape,
                    color = SettingsSurfaceHigh,
                    border = BorderStroke(1.dp, SettingsOutlineVariant.copy(alpha = 0.55f)),
                    modifier = Modifier
                        .size(40.dp)
                        .clickable(onClick = onBack),
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                            contentDescription = "Back",
                            tint = SettingsOnSurface,
                            modifier = Modifier.size(20.dp),
                        )
                    }
                }

                Column {
                    Text(
                        text = "TapTypeXR Settings",
                        color = SettingsOnSurface,
                        fontSize = 22.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        text = "8-Finger Predictive Spatial Keyboard",
                        color = SettingsOnSurfaceVariant,
                        fontSize = 13.sp,
                    )
                }
            }

            // Card 1: Hand Tracking Permission (Prominent Top Card)
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .widthIn(max = 760.dp),
                shape = RoundedCornerShape(28.dp),
                color = SettingsSurfaceLow.copy(alpha = 0.90f),
                border = BorderStroke(
                    width = if (hasHandPermission) 1.dp else 1.5.dp,
                    color = if (hasHandPermission) {
                        SettingsPrimary.copy(alpha = 0.45f)
                    } else {
                        SettingsTertiary.copy(alpha = 0.72f)
                    },
                ),
                shadowElevation = 12.dp,
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(20.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.PanTool,
                                contentDescription = null,
                                tint = if (hasHandPermission) SettingsPrimary else SettingsTertiary,
                                modifier = Modifier.size(20.dp),
                            )
                            Text(
                                text = stringResource(R.string.hand_tracking_permission_title),
                                color = SettingsOnSurface,
                                fontSize = 16.sp,
                                fontWeight = FontWeight.SemiBold,
                            )
                        }

                        Surface(
                            shape = CircleShape,
                            color = if (hasHandPermission) {
                                SettingsPrimaryContainer.copy(alpha = 0.18f)
                            } else {
                                SettingsTertiaryContainer.copy(alpha = 0.20f)
                            },
                            border = BorderStroke(
                                1.dp,
                                if (hasHandPermission) SettingsPrimary.copy(alpha = 0.55f) else SettingsTertiary.copy(alpha = 0.65f),
                            ),
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(5.dp),
                            ) {
                                Icon(
                                    imageVector = if (hasHandPermission) Icons.Rounded.CheckCircle else Icons.Rounded.WarningAmber,
                                    contentDescription = null,
                                    tint = if (hasHandPermission) SettingsPrimary else SettingsTertiary,
                                    modifier = Modifier.size(13.dp),
                                )
                                Text(
                                    text = if (hasHandPermission) "Granted" else "Required",
                                    color = if (hasHandPermission) SettingsPrimary else SettingsTertiary,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.Medium,
                                )
                            }
                        }
                    }

                    Text(
                        text = stringResource(R.string.hand_tracking_permission_note),
                        color = SettingsOnSurfaceVariant,
                        fontSize = 13.sp,
                        lineHeight = 19.sp,
                    )

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Surface(
                            shape = CircleShape,
                            color = SettingsSurfaceHigh,
                            border = BorderStroke(1.dp, SettingsOutlineVariant.copy(alpha = 0.45f)),
                        ) {
                            Text(
                                text = if (hasHandPermission) "HAND_TRACKING: Granted" else "HAND_TRACKING: Missing",
                                color = if (hasHandPermission) SettingsPrimary else SettingsTertiary,
                                fontSize = 11.sp,
                                fontFamily = FontFamily.Monospace,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                            )
                        }
                        Surface(
                            shape = CircleShape,
                            color = SettingsSurfaceHigh,
                            border = BorderStroke(1.dp, SettingsOutlineVariant.copy(alpha = 0.45f)),
                        ) {
                            Text(
                                text = if (hasHeadPermission) {
                                    "HEAD_TRACKING: Granted"
                                } else {
                                    "HEAD_TRACKING: Optional"
                                },
                                color = if (hasHeadPermission) SettingsPrimary else SettingsOnSurfaceVariant,
                                fontSize = 11.sp,
                                fontFamily = FontFamily.Monospace,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                            )
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        if (!hasHandPermission || !hasHeadPermission) {
                            Surface(
                                shape = CircleShape,
                                color = if (!hasHandPermission) SettingsPrimaryContainer else SettingsSurfaceHigh,
                                border = BorderStroke(
                                    1.dp,
                                    if (!hasHandPermission) SettingsPrimary else SettingsPrimary.copy(alpha = 0.5f),
                                ),
                                modifier = Modifier
                                    .weight(1f)
                                    .clickable(onClick = onRequestHandTracking),
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                                    horizontalArrangement = Arrangement.Center,
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.PanTool,
                                        contentDescription = null,
                                        tint = if (!hasHandPermission) SettingsOnPrimaryContainer else SettingsPrimary,
                                        modifier = Modifier.size(16.dp),
                                    )
                                    Spacer(modifier = Modifier.size(6.dp))
                                    Text(
                                        text = if (!hasHandPermission) {
                                            stringResource(R.string.grant_hand_tracking_action)
                                        } else {
                                            "Enable Head Billboarding"
                                        },
                                        color = if (!hasHandPermission) SettingsOnPrimaryContainer else SettingsOnSurface,
                                        fontSize = 13.sp,
                                        fontWeight = FontWeight.SemiBold,
                                    )
                                }
                            }
                        }

                        Surface(
                            shape = CircleShape,
                            color = SettingsSurfaceHigh,
                            border = BorderStroke(1.dp, SettingsOutlineVariant.copy(alpha = 0.6f)),
                            modifier = Modifier
                                .weight(if (!hasHandPermission || !hasHeadPermission) 0.75f else 1f)
                                .clickable(onClick = onOpenAppSettings),
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                                horizontalArrangement = Arrangement.Center,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Settings,
                                    contentDescription = null,
                                    tint = SettingsOnSurfaceVariant,
                                    modifier = Modifier.size(16.dp),
                                )
                                Spacer(modifier = Modifier.size(6.dp))
                                Text(
                                    text = stringResource(R.string.open_app_settings_action),
                                    color = SettingsOnSurface,
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.Medium,
                                )
                            }
                        }
                    }
                }
            }

            // Card 2: System Keyboard Setup
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .widthIn(max = 760.dp),
                shape = RoundedCornerShape(28.dp),
                color = SettingsSurfaceLow.copy(alpha = 0.88f),
                border = BorderStroke(1.dp, SettingsOutlineVariant.copy(alpha = 0.55f)),
                shadowElevation = 10.dp,
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(20.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Keyboard,
                                contentDescription = null,
                                tint = SettingsPrimary,
                                modifier = Modifier.size(20.dp),
                            )
                            Text(
                                text = "System Keyboard",
                                color = SettingsOnSurface,
                                fontSize = 16.sp,
                                fontWeight = FontWeight.SemiBold,
                            )
                        }

                        Surface(
                            shape = CircleShape,
                            color = if (isImeEnabled) {
                                SettingsPrimaryContainer.copy(alpha = 0.18f)
                            } else {
                                SettingsTertiaryContainer.copy(alpha = 0.18f)
                            },
                            border = BorderStroke(
                                1.dp,
                                if (isImeEnabled) SettingsPrimary.copy(alpha = 0.5f) else SettingsTertiary.copy(alpha = 0.5f),
                            ),
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(5.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.CheckCircle,
                                    contentDescription = null,
                                    tint = if (isImeEnabled) SettingsPrimary else SettingsTertiary,
                                    modifier = Modifier.size(13.dp),
                                )
                                Text(
                                    text = if (isImeEnabled) "Enabled" else "Not enabled",
                                    color = if (isImeEnabled) SettingsPrimary else SettingsTertiary,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.Medium,
                                )
                            }
                        }
                    }

                    Text(
                        text = "Enable TapTypeXR Keyboard in Android input settings, then select it as your active keyboard below.",
                        color = SettingsOnSurfaceVariant,
                        fontSize = 13.sp,
                        lineHeight = 19.sp,
                    )

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Surface(
                            shape = CircleShape,
                            color = SettingsSurfaceHigh,
                            border = BorderStroke(1.dp, SettingsOutlineVariant.copy(alpha = 0.6f)),
                            modifier = Modifier
                                .weight(1f)
                                .clickable {
                                    runCatching {
                                        context.startActivity(
                                            Intent(Settings.ACTION_INPUT_METHOD_SETTINGS).apply {
                                                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                            },
                                        )
                                    }
                                },
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                                horizontalArrangement = Arrangement.Center,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Settings,
                                    contentDescription = null,
                                    tint = SettingsOnSurfaceVariant,
                                    modifier = Modifier.size(16.dp),
                                )
                                Spacer(modifier = Modifier.size(6.dp))
                                Text(
                                    text = "1. Enable Keyboard",
                                    color = SettingsOnSurface,
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.Medium,
                                )
                            }
                        }

                        Surface(
                            shape = CircleShape,
                            color = SettingsPrimaryContainer,
                            border = BorderStroke(1.dp, SettingsPrimary),
                            modifier = Modifier
                                .weight(1f)
                                .clickable {
                                    runCatching {
                                        imm?.showInputMethodPicker()
                                    }
                                },
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                                horizontalArrangement = Arrangement.Center,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Keyboard,
                                    contentDescription = null,
                                    tint = SettingsOnPrimaryContainer,
                                    modifier = Modifier.size(16.dp),
                                )
                                Spacer(modifier = Modifier.size(6.dp))
                                Text(
                                    text = "2. Set as Active",
                                    color = SettingsOnPrimaryContainer,
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.SemiBold,
                                )
                            }
                        }
                    }
                }
            }

            // Card 2: Hand Tracking & Pinch Preferences
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .widthIn(max = 760.dp),
                shape = RoundedCornerShape(28.dp),
                color = SettingsSurfaceLow.copy(alpha = 0.88f),
                border = BorderStroke(1.dp, SettingsOutlineVariant.copy(alpha = 0.55f)),
                shadowElevation = 10.dp,
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(20.dp),
                    verticalArrangement = Arrangement.spacedBy(16.dp),
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Tune,
                            contentDescription = null,
                            tint = SettingsPrimary,
                            modifier = Modifier.size(20.dp),
                        )
                        Text(
                            text = "Hand & Gesture Controls",
                            color = SettingsOnSurface,
                            fontSize = 16.sp,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }

                    // Pinch Sensitivity
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = "Pinch sensitivity",
                                color = SettingsOnSurface,
                                fontSize = 14.sp,
                                fontWeight = FontWeight.Medium,
                            )
                            Text(
                                text = TapTypePreferences.sensitivityLabel(pinchSensitivity),
                                color = SettingsPrimary,
                                fontSize = 13.sp,
                                fontFamily = FontFamily.Monospace,
                                fontWeight = FontWeight.Medium,
                            )
                        }
                        Slider(
                            value = pinchSensitivity.toFloat(),
                            onValueChange = { value ->
                                val lvl = value.roundToInt()
                                pinchSensitivity = lvl
                                TapTypePreferences.setPinchSensitivity(context, lvl)
                            },
                            valueRange = 1f..5f,
                            steps = 3,
                            colors = SliderDefaults.colors(
                                thumbColor = SettingsPrimaryContainer,
                                activeTrackColor = SettingsPrimaryContainer,
                                inactiveTrackColor = SettingsOutlineVariant,
                            ),
                        )
                    }

                    HorizontalDivider(color = SettingsOutlineVariant.copy(alpha = 0.3f), thickness = 1.dp)

                    // Hand Dominance
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Hand dominance",
                                color = SettingsOnSurface,
                                fontSize = 14.sp,
                                fontWeight = FontWeight.Medium,
                            )
                            Text(
                                text = "Places the #1 predicted letter on your dominant index finger",
                                color = SettingsOnSurfaceVariant,
                                fontSize = 12.sp,
                            )
                        }

                        Surface(
                            shape = CircleShape,
                            color = SettingsSurfaceHigh,
                            border = BorderStroke(1.dp, SettingsOutlineVariant.copy(alpha = 0.5f)),
                        ) {
                            Row(modifier = Modifier.padding(3.dp)) {
                                listOf(HandSide.RIGHT to "Right", HandSide.LEFT to "Left").forEach { (side, label) ->
                                    val selected = dominantHand == side
                                    Box(
                                        modifier = Modifier
                                            .clip(CircleShape)
                                            .background(if (selected) SettingsPrimaryContainer else Color.Transparent)
                                            .clickable {
                                                dominantHand = side
                                                TapTypePreferences.setDominantHand(context, side)
                                            }
                                            .padding(horizontal = 14.dp, vertical = 6.dp),
                                    ) {
                                        Text(
                                            text = label,
                                            color = if (selected) SettingsOnPrimaryContainer else SettingsOnSurfaceVariant,
                                            fontSize = 13.sp,
                                            fontWeight = FontWeight.SemiBold,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }

            // Card 3: Launch XR Typing Sandbox
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .widthIn(max = 760.dp)
                    .clickable(onClick = onOpenSandbox),
                shape = RoundedCornerShape(28.dp),
                color = SettingsSurfaceLow.copy(alpha = 0.88f),
                border = BorderStroke(1.dp, SettingsTertiary.copy(alpha = 0.4f)),
                shadowElevation = 10.dp,
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 20.dp, vertical = 16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        modifier = Modifier.weight(1f),
                    ) {
                        Surface(
                            shape = CircleShape,
                            color = SettingsTertiaryContainer,
                            modifier = Modifier.size(38.dp),
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Icon(
                                    imageVector = Icons.Rounded.EditNote,
                                    contentDescription = null,
                                    tint = SettingsOnTertiaryContainer,
                                    modifier = Modifier.size(20.dp),
                                )
                            }
                        }
                        Column {
                            Text(
                                text = "Open XR Typing Sandbox",
                                color = SettingsOnSurface,
                                fontSize = 15.sp,
                                fontWeight = FontWeight.SemiBold,
                            )
                            Text(
                                text = "Practice 8-finger pinches, thumb word completion, and flick gestures",
                                color = SettingsOnSurfaceVariant,
                                fontSize = 12.sp,
                            )
                        }
                    }
                    Icon(
                        imageVector = Icons.AutoMirrored.Rounded.OpenInNew,
                        contentDescription = null,
                        tint = SettingsTertiary,
                        modifier = Modifier.size(18.dp),
                    )
                }
            }

            Spacer(modifier = Modifier.height(8.dp))
        }
    }
}

private fun checkImeEnabled(context: Context, imm: InputMethodManager?): Boolean =
    runCatching {
        imm?.enabledInputMethodList?.any { it.packageName == context.packageName } == true
    }.getOrDefault(false)
