package com.xrkeyboard.ui

import android.content.Context
import android.content.Intent
import android.provider.Settings
import android.view.inputmethod.InputMethodManager
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.CornerSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Backspace
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DeleteSweep
import androidx.compose.material.icons.rounded.EditNote
import androidx.compose.material.icons.rounded.Keyboard
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.PanTool
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.SpaceBar
import androidx.compose.material.icons.rounded.TouchApp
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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.xr.compose.platform.LocalSpatialCapabilities
import androidx.xr.compose.spatial.Subspace
import androidx.xr.compose.subspace.SpatialBox
import androidx.xr.compose.subspace.SpatialColumn
import androidx.xr.compose.subspace.SpatialPanel
import androidx.xr.compose.subspace.SubspaceComposable
import androidx.xr.compose.subspace.layout.SpatialAlignment
import androidx.xr.compose.subspace.layout.SpatialArrangement
import androidx.xr.compose.subspace.layout.SpatialRoundedCornerShape
import androidx.xr.compose.subspace.layout.SubspaceModifier
import androidx.xr.compose.subspace.layout.height
import androidx.xr.compose.subspace.layout.offset
import androidx.xr.compose.subspace.layout.padding
import androidx.xr.compose.subspace.layout.width
import com.xrkeyboard.domain.model.Finger
import com.xrkeyboard.domain.model.FingerSlot
import com.xrkeyboard.domain.model.HandSide
import com.xrkeyboard.domain.model.KeyAction
import com.xrkeyboard.xr.HandTrackingStatus
import kotlin.math.roundToInt

// 8-Finger XR Spatial System — Material 3 Dark Frosted Glassmorphism Palette
private val SpatialPrimary = Color(0xFF8AEBFF)
private val SpatialOnPrimary = Color(0xFF00363E)
private val SpatialPrimaryContainer = Color(0xFF22D3EE)
private val SpatialOnPrimaryContainer = Color(0xFF005763)
private val SpatialSecondary = Color(0xFF7BD0FF)
private val SpatialTertiary = Color(0xFFFFD6A7)
private val SpatialTertiaryContainer = Color(0xFFFFB147)
private val SpatialOnTertiaryContainer = Color(0xFF704500)

private val SpatialSurface = Color(0xFF0F131C)
private val SpatialSurfaceLowest = Color(0xFF0A0E16)
private val SpatialSurfaceLow = Color(0xFF181C24)
private val SpatialSurfaceContainer = Color(0xFF1C2028)
private val SpatialSurfaceHigh = Color(0xFF262A33)
private val SpatialSurfaceHighest = Color(0xFF31353E)

private val SpatialOnSurface = Color(0xFFDFE2EE)
private val SpatialOnSurfaceVariant = Color(0xFFBBC9CD)
private val SpatialOutline = Color(0xFF859397)
private val SpatialOutlineVariant = Color(0xFF3C494C)

private val SpatialColorScheme = darkColorScheme(
    primary = SpatialPrimary,
    onPrimary = SpatialOnPrimary,
    primaryContainer = SpatialPrimaryContainer,
    onPrimaryContainer = SpatialOnPrimaryContainer,
    secondary = SpatialSecondary,
    tertiary = SpatialTertiary,
    tertiaryContainer = SpatialTertiaryContainer,
    onTertiaryContainer = SpatialOnTertiaryContainer,
    background = SpatialSurface,
    onBackground = SpatialOnSurface,
    surface = SpatialSurface,
    onSurface = SpatialOnSurface,
    surfaceVariant = SpatialOutlineVariant,
    onSurfaceVariant = SpatialOnSurfaceVariant,
    outline = SpatialOutline,
    outlineVariant = SpatialOutlineVariant,
)

private val QwertyRows = listOf(
    listOf('q', 'w', 'e', 'r', 't', 'y', 'u', 'i', 'o', 'p'),
    listOf('a', 's', 'd', 'f', 'g', 'h', 'j', 'k', 'l'),
    listOf('z', 'x', 'c', 'v', 'b', 'n', 'm'),
)

private val SymbolRows = listOf(
    listOf('1', '2', '3', '4', '5', '6', '7', '8', '9', '0'),
    listOf('.', ',', '?', '!', '\'', '-', '@', '/', ':', ';'),
    listOf('(', ')', '&', '%', '$', '#', '+', '='),
)

private val LeftHandOrder = listOf(Finger.PINKY, Finger.RING, Finger.MIDDLE, Finger.INDEX)
private val RightHandOrder = listOf(Finger.INDEX, Finger.MIDDLE, Finger.RING, Finger.PINKY)

/**
 * Top-level adaptive screen for **TapTypeXR** (8-Finger Dynamic Predictive Spatial Keyboard).
 *
 * Implements the Material 3 Spatial Dark Frosted Glassmorphism design system across both:
 * - True Android XR Full Space ([Subspace] + compact elevated HUD panels while live 3D fingertip
 *   badges float directly over the user's hands via `SpatialFingerBadgeOverlay`), and
 * - Standard 2D Android displays/emulators or Mock Simulator mode with full interactive touch.
 */
@Composable
fun SpatialKeyboardScreen(
    viewModel: KeyboardViewModel,
    onRequestHandPermission: () -> Unit = {},
    onRetryXrTracking: () -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val isSpatialUiEnabled = LocalSpatialCapabilities.current.isSpatialUiEnabled

    val onFingerClick: (FingerSlot) -> Unit = { slot ->
        if (uiState.useMockHands) {
            viewModel.mockController.simulateFingertipPinch(slot)
        } else if (!isSpatialUiEnabled) {
            uiState.predictionState.fingerLetters[slot]?.let { ch ->
                viewModel.dispatchAction(KeyAction.CharInput(ch))
            }
        }
    }

    val onThumbPillClick: () -> Unit = {
        if (uiState.useMockHands) {
            viewModel.mockController.simulateThumbTap()
        } else if (!isSpatialUiEnabled) {
            viewModel.dispatchAction(KeyAction.CompleteWord)
        }
    }

    MaterialTheme(colorScheme = SpatialColorScheme) {
        if (isSpatialUiEnabled) {
            SpatialSubspaceKeyboardLayout(
                uiState = uiState,
                onFingerClick = onFingerClick,
                onThumbPillClick = onThumbPillClick,
                onSelectSuggestion = viewModel::selectWordSuggestion,
                onFallbackQwertyChar = viewModel::onFallbackQwertyChar,
                onSymbolChar = viewModel::onSymbolChar,
                onSpace = {
                    if (uiState.useMockHands) {
                        viewModel.mockController.simulateIndexFlickDown(HandSide.RIGHT)
                    } else {
                        viewModel.dispatchAction(KeyAction.Space)
                    }
                },
                onBackspace = {
                    if (uiState.useMockHands) {
                        viewModel.mockController.simulateIndexFlickDown(HandSide.LEFT)
                    } else {
                        viewModel.dispatchAction(KeyAction.Backspace)
                    }
                },
                onToggleQwerty = viewModel::toggleFallbackQwerty,
                onToggleSymbols = viewModel::toggleSymbols,
                onClearDraft = viewModel::clearDraft,
                onSetUseMockHands = viewModel::setUseMockHands,
                onSetPinchSensitivity = viewModel::setPinchSensitivity,
                onSetDominantHand = viewModel::setDominantHand,
                onResetMockPose = { viewModel.mockController.resetPose() },
                onRequestHandPermission = onRequestHandPermission,
                onRetryXrTracking = onRetryXrTracking,
            )
        } else {
            FlatSpatialSandboxLayout(
                uiState = uiState,
                onFingerClick = onFingerClick,
                onThumbPillClick = onThumbPillClick,
                onSelectSuggestion = viewModel::selectWordSuggestion,
                onFallbackQwertyChar = viewModel::onFallbackQwertyChar,
                onSymbolChar = viewModel::onSymbolChar,
                onSpace = {
                    if (uiState.useMockHands) {
                        viewModel.mockController.simulateIndexFlickDown(HandSide.RIGHT)
                    } else {
                        viewModel.dispatchAction(KeyAction.Space)
                    }
                },
                onBackspace = {
                    if (uiState.useMockHands) {
                        viewModel.mockController.simulateIndexFlickDown(HandSide.LEFT)
                    } else {
                        viewModel.dispatchAction(KeyAction.Backspace)
                    }
                },
                onToggleQwerty = viewModel::toggleFallbackQwerty,
                onToggleSymbols = viewModel::toggleSymbols,
                onClearDraft = viewModel::clearDraft,
                onSetUseMockHands = viewModel::setUseMockHands,
                onSetPinchSensitivity = viewModel::setPinchSensitivity,
                onSetDominantHand = viewModel::setDominantHand,
                onResetMockPose = { viewModel.mockController.resetPose() },
                onRequestHandPermission = onRequestHandPermission,
                onRetryXrTracking = onRetryXrTracking,
                modifier = modifier,
            )
        }
    }
}

@Composable
private fun SpatialSubspaceKeyboardLayout(
    uiState: KeyboardUiState,
    onFingerClick: (FingerSlot) -> Unit,
    onThumbPillClick: () -> Unit,
    onSelectSuggestion: (String) -> Unit,
    onFallbackQwertyChar: (Char) -> Unit,
    onSymbolChar: (Char) -> Unit,
    onSpace: () -> Unit,
    onBackspace: () -> Unit,
    onToggleQwerty: () -> Unit,
    onToggleSymbols: () -> Unit,
    onClearDraft: () -> Unit,
    onSetUseMockHands: (Boolean) -> Unit,
    onSetPinchSensitivity: (Int) -> Unit,
    onSetDominantHand: (HandSide) -> Unit,
    onResetMockPose: () -> Unit,
    onRequestHandPermission: () -> Unit,
    onRetryXrTracking: () -> Unit,
) {
    var isSettingsOpen by rememberSaveable { mutableStateOf(false) }
    val showWarningBanner = !uiState.hasHandPermission || uiState.trackingStatus is HandTrackingStatus.Unavailable
    val isLiveSpatialMode = !uiState.useMockHands

    Subspace {
        SpatialBox(alignment = SpatialAlignment.Center) {
            // In live XR mode, elevate the compact Editor + Suggestions HUD comfortably above
            // the user's real hands so the 3D SpatialFingerBadgeOverlay floats cleanly below.
            val columnModifier = if (isLiveSpatialMode) {
                SubspaceModifier
                    .offset(x = 0.dp, y = 110.dp, z = 0.dp)
                    .padding(16.dp)
            } else {
                SubspaceModifier.padding(16.dp)
            }

            SpatialColumn(
                modifier = columnModifier,
                horizontalAlignment = SpatialAlignment.CenterHorizontally,
                verticalArrangement = SpatialArrangement.spacedBy(12.dp),
            ) {
                // 1. Compact Floating Spatial Text-Editor Window
                val baseEditorHeight = if (isSettingsOpen) 368.dp else 210.dp
                val editorHeight = if (showWarningBanner) baseEditorHeight + 60.dp else baseEditorHeight
                SpatialPanel(
                    modifier = SubspaceModifier.width(840.dp).height(editorHeight),
                    shape = SpatialRoundedCornerShape(CornerSize(28.dp)),
                ) {
                    SandboxEditorPanel(
                        uiState = uiState,
                        isSettingsOpen = isSettingsOpen,
                        onToggleSettings = { isSettingsOpen = !isSettingsOpen },
                        onClearDraft = onClearDraft,
                        onSetUseMockHands = onSetUseMockHands,
                        onSetPinchSensitivity = onSetPinchSensitivity,
                        onSetDominantHand = onSetDominantHand,
                        onResetMockPose = onResetMockPose,
                        onRequestHandPermission = onRequestHandPermission,
                        onRetryXrTracking = onRetryXrTracking,
                        modifier = Modifier.fillMaxSize(),
                    )
                }

                // 2. Floating Context & Secondary Word Suggestions Bar
                SpatialPanel(
                    modifier = SubspaceModifier.width(840.dp).height(62.dp),
                    shape = SpatialRoundedCornerShape(CornerSize(31.dp)),
                ) {
                    ContextSuggestionsBar(
                        uiState = uiState,
                        onSelectSuggestion = onSelectSuggestion,
                        modifier = Modifier.fillMaxSize(),
                    )
                }

                if (isLiveSpatialMode) {
                    // 3a. Live XR Full Space: NO giant flat 8-button window!
                    // The 8 letters + amber thumb pill float directly in 3D over the user's real
                    // fingertips via SpatialFingerBadgeOverlay. Float only a slim utility pill bar.
                    SpatialPanel(
                        modifier = SubspaceModifier.width(780.dp).height(62.dp),
                        shape = SpatialRoundedCornerShape(CornerSize(31.dp)),
                    ) {
                        SpatialLiveUtilityPillBar(
                            uiState = uiState,
                            isSettingsOpen = isSettingsOpen,
                            onToggleQwerty = onToggleQwerty,
                            onToggleSymbols = onToggleSymbols,
                            onToggleSettings = { isSettingsOpen = !isSettingsOpen },
                            onRequestHandPermission = onRequestHandPermission,
                            onRetryXrTracking = onRetryXrTracking,
                            modifier = Modifier.fillMaxSize(),
                        )
                    }
                } else {
                    // 3b. Mock Simulator Mode inside XR Subspace: keep interactive 2D arc stage
                    SpatialPanel(
                        modifier = SubspaceModifier.width(940.dp).height(340.dp),
                        shape = SpatialRoundedCornerShape(CornerSize(28.dp)),
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxSize()
                                .background(Color.Transparent)
                                .padding(horizontal = 16.dp, vertical = 10.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.SpaceBetween,
                        ) {
                            PredictiveArcStage(
                                uiState = uiState,
                                onFingerClick = onFingerClick,
                                onThumbPillClick = onThumbPillClick,
                                onSpace = onSpace,
                                onBackspace = onBackspace,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .weight(1f),
                            )
                            BottomModeControls(
                                isQwertyOpen = uiState.isFallbackQwertyOpen,
                                isSymbolsOpen = uiState.isSymbolsOpen,
                                onToggleQwerty = onToggleQwerty,
                                onToggleSymbols = onToggleSymbols,
                            )
                        }
                    }
                }
            }

            // Forward-Z SpatialPanel for compact ABC QWERTY or 123 Symbols overlay
            if (uiState.isFallbackQwertyOpen || uiState.isSymbolsOpen) {
                SpatialFallbackOverlayPanel(
                    isSymbols = uiState.isSymbolsOpen,
                    onCharSelected = if (uiState.isSymbolsOpen) onSymbolChar else onFallbackQwertyChar,
                    onSpace = onSpace,
                    onBackspace = onBackspace,
                    onClose = if (uiState.isSymbolsOpen) onToggleSymbols else onToggleQwerty,
                )
            }
        }
    }
}

/**
 * Slim floating utility pill bar used in Android XR Full Space when live 3D fingertip badges are
 * active (`ABC`, `123`, `Settings`, and real-time hand-tracking status / permission action).
 */
@Composable
private fun SpatialLiveUtilityPillBar(
    uiState: KeyboardUiState,
    isSettingsOpen: Boolean,
    onToggleQwerty: () -> Unit,
    onToggleSymbols: () -> Unit,
    onToggleSettings: () -> Unit,
    onRequestHandPermission: () -> Unit,
    onRetryXrTracking: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val isActive = uiState.trackingStatus is HandTrackingStatus.Active
    val anyHandTracked = uiState.leftHandTracked || uiState.rightHandTracked
    val statusText = resolveLiveStatusLabel(uiState)
    val needsAttention = !uiState.hasHandPermission || uiState.trackingStatus is HandTrackingStatus.Unavailable

    Surface(
        modifier = modifier,
        shape = CircleShape,
        color = SpatialSurfaceLow.copy(alpha = 0.86f),
        border = BorderStroke(1.dp, SpatialOutlineVariant.copy(alpha = 0.55f)),
        shadowElevation = 10.dp,
    ) {
        Row(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 14.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                // ABC QWERTY Toggle
                Surface(
                    shape = CircleShape,
                    color = if (uiState.isFallbackQwertyOpen) {
                        SpatialPrimaryContainer.copy(alpha = 0.24f)
                    } else {
                        SpatialSurfaceHigh.copy(alpha = 0.88f)
                    },
                    border = BorderStroke(
                        1.dp,
                        if (uiState.isFallbackQwertyOpen) SpatialPrimary.copy(alpha = 0.72f) else SpatialOutlineVariant.copy(alpha = 0.55f),
                    ),
                    modifier = Modifier.clickable(onClick = onToggleQwerty),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Keyboard,
                            contentDescription = null,
                            tint = SpatialPrimary,
                            modifier = Modifier.size(15.dp),
                        )
                        Text(
                            text = "ABC",
                            color = SpatialOnSurface,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                }

                // 123 Symbols Toggle
                Surface(
                    shape = CircleShape,
                    color = if (uiState.isSymbolsOpen) {
                        SpatialPrimaryContainer.copy(alpha = 0.24f)
                    } else {
                        SpatialSurfaceHigh.copy(alpha = 0.88f)
                    },
                    border = BorderStroke(
                        1.dp,
                        if (uiState.isSymbolsOpen) SpatialPrimary.copy(alpha = 0.72f) else SpatialOutlineVariant.copy(alpha = 0.55f),
                    ),
                    modifier = Modifier.clickable(onClick = onToggleSymbols),
                ) {
                    Text(
                        text = "123",
                        color = if (uiState.isSymbolsOpen) SpatialPrimary else SpatialOnSurface,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                    )
                }

                // Settings Toggle
                Surface(
                    shape = CircleShape,
                    color = if (isSettingsOpen) {
                        SpatialPrimaryContainer.copy(alpha = 0.24f)
                    } else {
                        SpatialSurfaceHigh.copy(alpha = 0.88f)
                    },
                    border = BorderStroke(
                        1.dp,
                        if (isSettingsOpen) SpatialPrimary.copy(alpha = 0.72f) else SpatialOutlineVariant.copy(alpha = 0.55f),
                    ),
                    modifier = Modifier.clickable(onClick = onToggleSettings),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Settings,
                            contentDescription = "Settings",
                            tint = if (isSettingsOpen) SpatialPrimary else SpatialOnSurfaceVariant,
                            modifier = Modifier.size(15.dp),
                        )
                        Text(
                            text = "Settings",
                            color = if (isSettingsOpen) SpatialPrimary else SpatialOnSurface,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Medium,
                        )
                    }
                }
            }

            // Right: Live Hand Status Pill or Grant Permission / Retry XR CTA
            Surface(
                shape = CircleShape,
                color = when {
                    !uiState.hasHandPermission -> SpatialTertiaryContainer
                    needsAttention -> SpatialTertiaryContainer.copy(alpha = 0.22f)
                    isActive && anyHandTracked -> SpatialPrimaryContainer.copy(alpha = 0.18f)
                    else -> SpatialSurfaceHigh.copy(alpha = 0.9f)
                },
                border = BorderStroke(
                    1.dp,
                    when {
                        !uiState.hasHandPermission -> SpatialTertiary
                        needsAttention -> SpatialTertiary.copy(alpha = 0.7f)
                        isActive && anyHandTracked -> SpatialPrimary.copy(alpha = 0.65f)
                        else -> SpatialSecondary.copy(alpha = 0.45f)
                    },
                ),
                modifier = Modifier.clickable(enabled = needsAttention) {
                    if (!uiState.hasHandPermission) {
                        onRequestHandPermission()
                    } else {
                        onRetryXrTracking()
                    }
                },
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(7.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .size(8.dp)
                            .clip(CircleShape)
                            .background(
                                when {
                                    !uiState.hasHandPermission -> SpatialOnTertiaryContainer
                                    needsAttention -> SpatialTertiary
                                    isActive && anyHandTracked -> SpatialPrimaryContainer
                                    else -> SpatialTertiary
                                },
                            ),
                    )
                    Text(
                        text = statusText,
                        color = when {
                            !uiState.hasHandPermission -> SpatialOnTertiaryContainer
                            needsAttention -> SpatialTertiary
                            isActive && anyHandTracked -> SpatialPrimary
                            else -> SpatialOnSurface
                        },
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

@Composable
@SubspaceComposable
private fun SpatialFallbackOverlayPanel(
    isSymbols: Boolean,
    onCharSelected: (Char) -> Unit,
    onSpace: () -> Unit,
    onBackspace: () -> Unit,
    onClose: () -> Unit,
) {
    SpatialPanel(
        modifier = SubspaceModifier
            .width(760.dp)
            .height(280.dp)
            .offset(x = 0.dp, y = (-20).dp, z = 56.dp),
        shape = SpatialRoundedCornerShape(CornerSize(28.dp)),
    ) {
        FallbackGridCard(
            isSymbols = isSymbols,
            onCharSelected = onCharSelected,
            onSpace = onSpace,
            onBackspace = onBackspace,
            onClose = onClose,
            modifier = Modifier.fillMaxSize(),
        )
    }
}

@Composable
private fun FlatSpatialSandboxLayout(
    uiState: KeyboardUiState,
    onFingerClick: (FingerSlot) -> Unit,
    onThumbPillClick: () -> Unit,
    onSelectSuggestion: (String) -> Unit,
    onFallbackQwertyChar: (Char) -> Unit,
    onSymbolChar: (Char) -> Unit,
    onSpace: () -> Unit,
    onBackspace: () -> Unit,
    onToggleQwerty: () -> Unit,
    onToggleSymbols: () -> Unit,
    onClearDraft: () -> Unit,
    onSetUseMockHands: (Boolean) -> Unit,
    onSetPinchSensitivity: (Int) -> Unit,
    onSetDominantHand: (HandSide) -> Unit,
    onResetMockPose: () -> Unit,
    onRequestHandPermission: () -> Unit,
    onRetryXrTracking: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var isSettingsOpen by rememberSaveable { mutableStateOf(false) }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(
                Brush.verticalGradient(
                    colors = listOf(
                        SpatialSurfaceLowest,
                        SpatialSurface,
                        Color(0xFF141926),
                    ),
                ),
            )
            .safeDrawingPadding(),
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 14.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            // 1. Floating Spatial Text-Editor Window
            SandboxEditorPanel(
                uiState = uiState,
                isSettingsOpen = isSettingsOpen,
                onToggleSettings = { isSettingsOpen = !isSettingsOpen },
                onClearDraft = onClearDraft,
                onSetUseMockHands = onSetUseMockHands,
                onSetPinchSensitivity = onSetPinchSensitivity,
                onSetDominantHand = onSetDominantHand,
                onResetMockPose = onResetMockPose,
                onRequestHandPermission = onRequestHandPermission,
                onRetryXrTracking = onRetryXrTracking,
                modifier = Modifier
                    .fillMaxWidth()
                    .widthIn(max = 880.dp),
            )

            // 2. Top Floating Context & Secondary Suggestions Bar
            ContextSuggestionsBar(
                uiState = uiState,
                onSelectSuggestion = onSelectSuggestion,
                modifier = Modifier
                    .fillMaxWidth()
                    .widthIn(max = 880.dp),
            )

            Spacer(modifier = Modifier.height(4.dp))

            // 3. Windowless 8-Finger Predictive Arc + Center Amber Word Completion Pill
            PredictiveArcStage(
                uiState = uiState,
                onFingerClick = onFingerClick,
                onThumbPillClick = onThumbPillClick,
                onSpace = onSpace,
                onBackspace = onBackspace,
                modifier = Modifier
                    .fillMaxWidth()
                    .widthIn(max = 980.dp),
            )

            // 4. Inline Fallback QWERTY or 123 Symbols Panel when opened
            AnimatedVisibility(
                visible = uiState.isFallbackQwertyOpen || uiState.isSymbolsOpen,
                enter = fadeIn(tween(240)) + scaleIn(tween(240), initialScale = 0.96f),
                exit = fadeOut(tween(160)) + scaleOut(tween(160), targetScale = 0.96f),
            ) {
                FallbackGridCard(
                    isSymbols = uiState.isSymbolsOpen,
                    onCharSelected = if (uiState.isSymbolsOpen) onSymbolChar else onFallbackQwertyChar,
                    onSpace = onSpace,
                    onBackspace = onBackspace,
                    onClose = if (uiState.isSymbolsOpen) onToggleSymbols else onToggleQwerty,
                    modifier = Modifier
                        .fillMaxWidth()
                        .widthIn(max = 760.dp),
                )
            }

            // 5. Bottom Center Gap Controls: System Keyboard (ABC) & 123 Symbol Toggle
            BottomModeControls(
                isQwertyOpen = uiState.isFallbackQwertyOpen,
                isSymbolsOpen = uiState.isSymbolsOpen,
                onToggleQwerty = onToggleQwerty,
                onToggleSymbols = onToggleSymbols,
                modifier = Modifier.padding(top = 4.dp, bottom = 12.dp),
            )
        }
    }
}

private fun resolveLiveStatusLabel(uiState: KeyboardUiState): String = when {
    !uiState.hasHandPermission -> "Grant Permission"
    !uiState.useMockHands && uiState.trackingStatus is HandTrackingStatus.Active -> when {
        uiState.leftHandTracked && uiState.rightHandTracked -> "Both Hands Live"
        uiState.leftHandTracked -> "Left Hand Live"
        uiState.rightHandTracked -> "Right Hand Live"
        else -> "Raise Hands in View"
    }
    uiState.trackingStatus is HandTrackingStatus.Unavailable -> "Mock Simulator"
    uiState.useMockHands -> "Mock Simulator"
    else -> "Initializing XR..."
}

/**
 * Floating Spatial Text-Editor Window modeled directly on the Stitch Standalone XR Sandbox screen.
 */
@Composable
private fun SandboxEditorPanel(
    uiState: KeyboardUiState,
    isSettingsOpen: Boolean,
    onToggleSettings: () -> Unit,
    onClearDraft: () -> Unit,
    onSetUseMockHands: (Boolean) -> Unit,
    onSetPinchSensitivity: (Int) -> Unit,
    onSetDominantHand: (HandSide) -> Unit,
    onResetMockPose: () -> Unit,
    onRequestHandPermission: () -> Unit,
    onRetryXrTracking: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val infiniteTransition = rememberInfiniteTransition(label = "cursorBlink")
    val cursorAlpha by infiniteTransition.animateFloat(
        initialValue = 1f,
        targetValue = 0.15f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 540, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "cursorAlpha",
    )

    val isLiveXr = !uiState.useMockHands && uiState.trackingStatus is HandTrackingStatus.Active
    val statusLabel = resolveLiveStatusLabel(uiState)
    val unavailableReason = (uiState.trackingStatus as? HandTrackingStatus.Unavailable)?.reason
    val showDiagnosticBanner = !uiState.hasHandPermission || unavailableReason != null

    val wordCount = if (uiState.draftText.isBlank()) {
        0
    } else {
        uiState.draftText.trim().split(Regex("\\s+")).size
    }
    val charCount = uiState.draftText.length

    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(28.dp),
        color = SpatialSurfaceLow.copy(alpha = 0.86f),
        border = BorderStroke(1.dp, SpatialOutlineVariant.copy(alpha = 0.55f)),
        shadowElevation = 12.dp,
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            // Top Toolbar
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.weight(1f, fill = false),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.EditNote,
                        contentDescription = null,
                        tint = SpatialPrimary,
                        modifier = Modifier.size(22.dp),
                    )
                    Text(
                        text = "TapTypeXR",
                        color = SpatialOnSurface,
                        fontSize = 19.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                ) {
                    // Hand-Tracking Status Pill (Grant Permission / Toggle XR vs Mock)
                    Surface(
                        shape = CircleShape,
                        color = if (!uiState.hasHandPermission) {
                            SpatialTertiaryContainer
                        } else {
                            SpatialSurfaceHigh.copy(alpha = 0.82f)
                        },
                        border = BorderStroke(
                            1.dp,
                            when {
                                !uiState.hasHandPermission -> SpatialTertiary
                                isLiveXr && (uiState.leftHandTracked || uiState.rightHandTracked) ->
                                    SpatialPrimary.copy(alpha = 0.65f)
                                isLiveXr -> SpatialTertiary.copy(alpha = 0.55f)
                                else -> SpatialSecondary.copy(alpha = 0.35f)
                            },
                        ),
                        modifier = Modifier.clickable {
                            when {
                                !uiState.hasHandPermission -> onRequestHandPermission()
                                isLiveXr -> onSetUseMockHands(true)
                                else -> onRetryXrTracking()
                            }
                        },
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.PanTool,
                                contentDescription = null,
                                tint = when {
                                    !uiState.hasHandPermission -> SpatialOnTertiaryContainer
                                    isLiveXr && !(uiState.leftHandTracked || uiState.rightHandTracked) -> SpatialTertiary
                                    else -> SpatialPrimary
                                },
                                modifier = Modifier.size(14.dp),
                            )
                            Text(
                                text = statusLabel,
                                color = when {
                                    !uiState.hasHandPermission -> SpatialOnTertiaryContainer
                                    isLiveXr && !(uiState.leftHandTracked || uiState.rightHandTracked) -> SpatialTertiary
                                    else -> SpatialPrimary
                                },
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Medium,
                                maxLines = 1,
                            )
                        }
                    }

                    // Clear-Text Pill Button
                    Surface(
                        shape = CircleShape,
                        color = SpatialSurfaceHigh.copy(alpha = 0.82f),
                        border = BorderStroke(1.dp, SpatialOutlineVariant.copy(alpha = 0.55f)),
                        modifier = Modifier.clickable(onClick = onClearDraft),
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.DeleteSweep,
                                contentDescription = "Clear text",
                                tint = SpatialOnSurfaceVariant,
                                modifier = Modifier.size(15.dp),
                            )
                            Text(
                                text = "Clear text",
                                color = SpatialOnSurface,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Medium,
                                maxLines = 1,
                            )
                        }
                    }

                    // Settings Gear Icon Button
                    Surface(
                        shape = CircleShape,
                        color = if (isSettingsOpen) {
                            SpatialPrimaryContainer.copy(alpha = 0.25f)
                        } else {
                            SpatialSurfaceHigh.copy(alpha = 0.82f)
                        },
                        border = BorderStroke(
                            1.dp,
                            if (isSettingsOpen) SpatialPrimary.copy(alpha = 0.7f) else SpatialOutlineVariant.copy(alpha = 0.55f),
                        ),
                        modifier = Modifier
                            .size(34.dp)
                            .clickable(onClick = onToggleSettings),
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = Icons.Rounded.Settings,
                                contentDescription = "Pinch sensitivity and hand-dominance settings",
                                tint = if (isSettingsOpen) SpatialPrimary else SpatialOnSurface,
                                modifier = Modifier.size(17.dp),
                            )
                        }
                    }
                }
            }

            HorizontalDivider(color = SpatialOutlineVariant.copy(alpha = 0.35f), thickness = 1.dp)

            // Surface HandTrackingStatus.Unavailable.reason or missing permission clearly with 1-tap action
            if (showDiagnosticBanner) {
                XrUnavailableBanner(
                    message = unavailableReason
                        ?: "HAND_TRACKING permission is required for live 3D finger typing.",
                    needsPermission = !uiState.hasHandPermission,
                    onAction = if (!uiState.hasHandPermission) onRequestHandPermission else onRetryXrTracking,
                )
                HorizontalDivider(color = SpatialOutlineVariant.copy(alpha = 0.35f), thickness = 1.dp)
            }

            // Collapsible Settings Strip (Pinch Sensitivity + Hand Dominance + Mock Reset)
            AnimatedVisibility(
                visible = isSettingsOpen,
                enter = expandVertically(tween(220)) + fadeIn(tween(180)),
                exit = shrinkVertically(tween(180)) + fadeOut(tween(140)),
            ) {
                SettingsDrawerStrip(
                    pinchSensitivity = uiState.pinchSensitivity,
                    dominantHand = uiState.dominantHand,
                    useMockHands = uiState.useMockHands,
                    onSetPinchSensitivity = onSetPinchSensitivity,
                    onSetDominantHand = onSetDominantHand,
                    onResetMockPose = onResetMockPose,
                )
            }

            // Spatial Editor Body
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(64.dp),
                    contentAlignment = Alignment.TopStart,
                ) {
                    if (uiState.draftText.isEmpty()) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                text = "Pinch any glowing finger letter to start typing",
                                color = SpatialOnSurfaceVariant.copy(alpha = 0.7f),
                                fontSize = 16.sp,
                            )
                            Spacer(modifier = Modifier.width(4.dp))
                            Box(
                                modifier = Modifier
                                    .width(2.dp)
                                    .height(20.dp)
                                    .alpha(cursorAlpha)
                                    .background(SpatialPrimaryContainer),
                            )
                        }
                    } else {
                        val prefix = uiState.activePrefix
                        val prefixSplit = if (prefix.isNotEmpty() && uiState.draftText.endsWith(prefix)) {
                            uiState.draftText.dropLast(prefix.length) to prefix
                        } else {
                            uiState.draftText to ""
                        }
                        Row(
                            verticalAlignment = Alignment.Bottom,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text(
                                text = buildAnnotatedString {
                                    withStyle(SpanStyle(color = SpatialOnSurface)) {
                                        append(prefixSplit.first)
                                    }
                                    if (prefixSplit.second.isNotEmpty()) {
                                        withStyle(
                                            SpanStyle(
                                                color = SpatialPrimary,
                                                fontWeight = FontWeight.SemiBold,
                                            ),
                                        ) {
                                            append(prefixSplit.second)
                                        }
                                    }
                                    withStyle(
                                        SpanStyle(
                                            color = SpatialPrimaryContainer.copy(alpha = cursorAlpha),
                                            fontWeight = FontWeight.Bold,
                                        ),
                                    ) {
                                        append("│")
                                    }
                                },
                                fontSize = 17.sp,
                                lineHeight = 24.sp,
                                maxLines = 3,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }

                HorizontalDivider(color = SpatialOutlineVariant.copy(alpha = 0.25f), thickness = 1.dp)

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "$wordCount ${if (wordCount == 1) "word" else "words"} · $charCount ${if (charCount == 1) "char" else "chars"}",
                        color = SpatialOnSurfaceVariant,
                        fontSize = 12.sp,
                        fontFamily = FontFamily.Monospace,
                    )
                    Text(
                        text = if (isLiveXr) {
                            "Pinch fingertips directly · Tap thumbs to complete"
                        } else {
                            "Tap both thumbs to accept prediction"
                        },
                        color = SpatialOnSurfaceVariant,
                        fontSize = 12.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

@Composable
private fun XrUnavailableBanner(
    message: String,
    needsPermission: Boolean,
    onAction: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(SpatialTertiaryContainer.copy(alpha = 0.12f))
            .padding(horizontal = 20.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Icon(
            imageVector = Icons.Rounded.WarningAmber,
            contentDescription = null,
            tint = SpatialTertiary,
            modifier = Modifier.size(16.dp),
        )
        Text(
            text = message,
            color = SpatialTertiary,
            fontSize = 12.sp,
            lineHeight = 16.sp,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        Surface(
            shape = CircleShape,
            color = if (needsPermission) SpatialTertiaryContainer else SpatialSurfaceHigh,
            border = BorderStroke(
                1.dp,
                if (needsPermission) SpatialTertiary else SpatialPrimary.copy(alpha = 0.55f),
            ),
            modifier = Modifier.clickable(onClick = onAction),
        ) {
            Text(
                text = if (needsPermission) "Grant Permission" else "Retry XR",
                color = if (needsPermission) SpatialOnTertiaryContainer else SpatialPrimary,
                fontSize = 11.sp,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
            )
        }
    }
}

@Composable
private fun SettingsDrawerStrip(
    pinchSensitivity: Int,
    dominantHand: HandSide,
    useMockHands: Boolean,
    onSetPinchSensitivity: (Int) -> Unit,
    onSetDominantHand: (HandSide) -> Unit,
    onResetMockPose: () -> Unit,
) {
    val context = LocalContext.current
    val imm = context.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
    val isImeEnabled = runCatching {
        imm?.enabledInputMethodList?.any { it.packageName == context.packageName } == true
    }.getOrDefault(false)

    val sensitivityLabel = when (pinchSensitivity) {
        1 -> "Light"
        2 -> "Sensitive"
        3 -> "Balanced"
        4 -> "Firm"
        else -> "Strict"
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(SpatialSurfaceContainer.copy(alpha = 0.92f))
            .padding(horizontal = 20.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        // Row 1: Pinch Sensitivity
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(
                text = "Pinch sensitivity",
                color = SpatialOnSurfaceVariant,
                fontSize = 12.sp,
                fontWeight = FontWeight.Medium,
            )
            Slider(
                value = pinchSensitivity.toFloat(),
                onValueChange = { onSetPinchSensitivity(it.roundToInt()) },
                valueRange = 1f..5f,
                steps = 3,
                colors = SliderDefaults.colors(
                    thumbColor = SpatialPrimaryContainer,
                    activeTrackColor = SpatialPrimaryContainer,
                    inactiveTrackColor = SpatialOutlineVariant,
                ),
                modifier = Modifier
                    .weight(1f)
                    .widthIn(max = 180.dp),
            )
            Text(
                text = sensitivityLabel,
                color = SpatialPrimary,
                fontSize = 12.sp,
                fontFamily = FontFamily.Monospace,
                fontWeight = FontWeight.Medium,
            )
        }

        // Row 2: Hand Dominance + Mock Reset
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = "Hand dominance",
                    color = SpatialOnSurfaceVariant,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Medium,
                )
                Surface(
                    shape = CircleShape,
                    color = SpatialSurfaceHigh,
                    border = BorderStroke(1.dp, SpatialOutlineVariant.copy(alpha = 0.45f)),
                ) {
                    Row(modifier = Modifier.padding(3.dp)) {
                        listOf(HandSide.RIGHT to "Right", HandSide.LEFT to "Left").forEach { (side, label) ->
                            val selected = dominantHand == side
                            Box(
                                modifier = Modifier
                                    .clip(CircleShape)
                                    .background(if (selected) SpatialPrimaryContainer else Color.Transparent)
                                    .clickable { onSetDominantHand(side) }
                                    .padding(horizontal = 12.dp, vertical = 4.dp),
                            ) {
                                Text(
                                    text = label,
                                    color = if (selected) SpatialOnPrimaryContainer else SpatialOnSurfaceVariant,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.SemiBold,
                                )
                            }
                        }
                    }
                }
            }

            if (useMockHands) {
                Surface(
                    shape = CircleShape,
                    color = SpatialSurfaceHigh,
                    border = BorderStroke(1.dp, SpatialOutlineVariant.copy(alpha = 0.5f)),
                    modifier = Modifier.clickable(onClick = onResetMockPose),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Refresh,
                            contentDescription = "Reset mock pose",
                            tint = SpatialPrimary,
                            modifier = Modifier.size(13.dp),
                        )
                        Text(
                            text = "Reset hands",
                            color = SpatialOnSurfaceVariant,
                            fontSize = 11.sp,
                        )
                    }
                }
            }
        }

        HorizontalDivider(color = SpatialOutlineVariant.copy(alpha = 0.28f), thickness = 1.dp)

        // Row 3: System Keyboard Setup (Enable + Native Input Method Picker)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = "System keyboard",
                color = SpatialOnSurfaceVariant,
                fontSize = 12.sp,
                fontWeight = FontWeight.Medium,
            )

            Surface(
                shape = CircleShape,
                color = SpatialSurfaceHigh,
                border = BorderStroke(
                    1.dp,
                    if (isImeEnabled) SpatialPrimary.copy(alpha = 0.4f) else SpatialOutlineVariant.copy(alpha = 0.55f),
                ),
                modifier = Modifier.clickable {
                    runCatching {
                        val intent = Intent(Settings.ACTION_INPUT_METHOD_SETTINGS).apply {
                            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        }
                        context.startActivity(intent)
                    }
                },
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Settings,
                        contentDescription = null,
                        tint = SpatialOnSurfaceVariant,
                        modifier = Modifier.size(13.dp),
                    )
                    Text(
                        text = if (isImeEnabled) "IME Settings (Enabled)" else "1. Enable in Settings",
                        color = SpatialOnSurface,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium,
                    )
                }
            }

            Surface(
                shape = CircleShape,
                color = SpatialPrimaryContainer,
                border = BorderStroke(1.dp, SpatialPrimary),
                modifier = Modifier.clickable {
                    runCatching {
                        imm?.showInputMethodPicker()
                    }
                },
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Keyboard,
                        contentDescription = null,
                        tint = SpatialOnPrimaryContainer,
                        modifier = Modifier.size(14.dp),
                    )
                    Text(
                        text = "Set as Active Keyboard",
                        color = SpatialOnPrimaryContainer,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            }
        }
    }
    HorizontalDivider(color = SpatialOutlineVariant.copy(alpha = 0.35f), thickness = 1.dp)
}

/**
 * Top Floating Context & Secondary Word Suggestions Pill Bar.
 */
@Composable
private fun ContextSuggestionsBar(
    uiState: KeyboardUiState,
    onSelectSuggestion: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val secondarySuggestions = uiState.predictionState.wordSuggestions.drop(1).take(2)
    val recentContext = uiState.previousWord?.let { prev ->
        if (uiState.previousWord2 != null) "${uiState.previousWord2} $prev" else prev
    }

    Surface(
        modifier = modifier,
        shape = CircleShape,
        color = SpatialSurfaceLow.copy(alpha = 0.84f),
        border = BorderStroke(1.dp, SpatialOutlineVariant.copy(alpha = 0.50f)),
        shadowElevation = 10.dp,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            // Left: Active prefix pill + prior word context
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.weight(1f),
            ) {
                Text(
                    text = if (recentContext != null) recentContext else "Active:",
                    color = SpatialOnSurfaceVariant,
                    fontSize = 13.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (uiState.activePrefix.isNotEmpty()) {
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .background(SpatialPrimary.copy(alpha = 0.15f))
                            .border(1.dp, SpatialPrimary.copy(alpha = 0.42f), RoundedCornerShape(8.dp))
                            .padding(horizontal = 8.dp, vertical = 2.dp),
                    ) {
                        Text(
                            text = uiState.activePrefix,
                            color = SpatialOnSurface,
                            fontSize = 15.sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                        )
                    }
                    Box(
                        modifier = Modifier
                            .width(2.dp)
                            .height(18.dp)
                            .background(SpatialPrimaryContainer),
                    )
                } else {
                    Text(
                        text = "ready",
                        color = SpatialPrimary.copy(alpha = 0.8f),
                        fontSize = 13.sp,
                        fontFamily = FontFamily.Monospace,
                    )
                }
            }

            // Right: Secondary Word Suggestion Chips (e.g., today, tonight)
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                secondarySuggestions.forEach { word ->
                    Surface(
                        shape = CircleShape,
                        color = SpatialSurfaceHigh.copy(alpha = 0.72f),
                        border = BorderStroke(1.dp, SpatialOutlineVariant.copy(alpha = 0.45f)),
                        modifier = Modifier.clickable { onSelectSuggestion(word) },
                    ) {
                        Text(
                            text = word,
                            color = SpatialOnSurfaceVariant,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Medium,
                            maxLines = 1,
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 7.dp),
                        )
                    }
                }
            }
        }
    }
}

/**
 * Windowless 8-Finger Predictive Arc with progressive center-out scale/opacity,
 * 4-dot finger indicators, index flick-down cues, tether stems, fingertip anchor rings,
 * and the warm amber centered Thumb-to-Thumb word completion pill.
 */
@Composable
private fun PredictiveArcStage(
    uiState: KeyboardUiState,
    onFingerClick: (FingerSlot) -> Unit,
    onThumbPillClick: () -> Unit,
    onSpace: () -> Unit,
    onBackspace: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val activePinch = uiState.gestureUiState.activePinch
    val thumbsTouching = uiState.gestureUiState.thumbsTouching
    val letters = uiState.predictionState.fingerLetters
    val topWord = uiState.predictionState.topWord

    BoxWithConstraints(
        modifier = modifier.padding(vertical = 8.dp),
        contentAlignment = Alignment.Center,
    ) {
        val wideLayout = maxWidth >= 680.dp

        if (wideLayout) {
            // Exact Stitch horizontal panoramic arc: Left Hand | Center Amber Pill | Right Hand
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.Center,
                verticalAlignment = Alignment.Bottom,
            ) {
                // Left Hand Cluster (Pinky -> Ring -> Middle -> Index)
                Row(
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalAlignment = Alignment.Bottom,
                ) {
                    LeftHandOrder.forEachIndexed { dotIndex, finger ->
                        val slot = FingerSlot(HandSide.LEFT, finger)
                        FingerArcKeycap(
                            slot = slot,
                            letter = letters[slot] ?: '?',
                            dotIndex = dotIndex,
                            isActivePinch = activePinch == slot,
                            isCompact = false,
                            flickLabel = if (finger == Finger.INDEX) "Backspace" else null,
                            flickColor = SpatialSecondary,
                            onFlickClick = if (finger == Finger.INDEX) onBackspace else null,
                            onClick = { onFingerClick(slot) },
                        )
                    }
                }

                Spacer(modifier = Modifier.width(18.dp))

                // Center Between Hands: Warm Amber Word Completion Pill
                CenterAmberCompletionPill(
                    topWord = topWord,
                    thumbsTouching = thumbsTouching,
                    onClick = onThumbPillClick,
                    modifier = Modifier.padding(bottom = 42.dp),
                )

                Spacer(modifier = Modifier.width(18.dp))

                // Right Hand Cluster (Index -> Middle -> Ring -> Pinky)
                Row(
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalAlignment = Alignment.Bottom,
                ) {
                    RightHandOrder.forEachIndexed { dotIndex, finger ->
                        val slot = FingerSlot(HandSide.RIGHT, finger)
                        FingerArcKeycap(
                            slot = slot,
                            letter = letters[slot] ?: '?',
                            dotIndex = dotIndex,
                            isActivePinch = activePinch == slot,
                            isCompact = false,
                            flickLabel = if (finger == Finger.INDEX) "Space" else null,
                            flickColor = SpatialPrimary,
                            onFlickClick = if (finger == Finger.INDEX) onSpace else null,
                            onClick = { onFingerClick(slot) },
                        )
                    }
                }
            }
        } else {
            // Compact portrait-phone responsive layout: Center Amber Pill above symmetrical 8-finger arc
            Column(
                modifier = Modifier.fillMaxWidth(),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                CenterAmberCompletionPill(
                    topWord = topWord,
                    thumbsTouching = thumbsTouching,
                    onClick = onThumbPillClick,
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceEvenly,
                    verticalAlignment = Alignment.Bottom,
                ) {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                        verticalAlignment = Alignment.Bottom,
                    ) {
                        LeftHandOrder.forEachIndexed { dotIndex, finger ->
                            val slot = FingerSlot(HandSide.LEFT, finger)
                            FingerArcKeycap(
                                slot = slot,
                                letter = letters[slot] ?: '?',
                                dotIndex = dotIndex,
                                isActivePinch = activePinch == slot,
                                isCompact = true,
                                flickLabel = if (finger == Finger.INDEX) "Del" else null,
                                flickColor = SpatialSecondary,
                                onFlickClick = if (finger == Finger.INDEX) onBackspace else null,
                                onClick = { onFingerClick(slot) },
                            )
                        }
                    }

                    Row(
                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                        verticalAlignment = Alignment.Bottom,
                    ) {
                        RightHandOrder.forEachIndexed { dotIndex, finger ->
                            val slot = FingerSlot(HandSide.RIGHT, finger)
                            FingerArcKeycap(
                                slot = slot,
                                letter = letters[slot] ?: '?',
                                dotIndex = dotIndex,
                                isActivePinch = activePinch == slot,
                                isCompact = true,
                                flickLabel = if (finger == Finger.INDEX) "Spc" else null,
                                flickColor = SpatialPrimary,
                                onFlickClick = if (finger == Finger.INDEX) onSpace else null,
                                onClick = { onFingerClick(slot) },
                            )
                        }
                    }
                }
            }
        }
    }
}

/**
 * Individual progressive-depth floating keycap matching the Stitch spec:
 * - Index: largest, 100% opacity, cyan specular ring, 40sp display letter, flick-down pill.
 * - Middle -> Ring -> Pinky: progressive step-down in scale, opacity, and natural hand arc Y offset.
 * - Active pinch state: 80ms snap into solid Electric Cyan (`#22D3EE`) with soft radial halo.
 */
@Composable
private fun FingerArcKeycap(
    slot: FingerSlot,
    letter: Char,
    dotIndex: Int,
    isActivePinch: Boolean,
    isCompact: Boolean,
    flickLabel: String?,
    flickColor: Color,
    onFlickClick: (() -> Unit)?,
    onClick: () -> Unit,
) {
    val isIndex = slot.finger == Finger.INDEX

    val cardWidth: Dp
    val cardHeight: Dp
    val letterSp: Int
    val yOffset: Dp
    val baseAlpha: Float
    val cornerRadius: Dp
    val stemHeight: Dp
    val anchorSize: Dp

    if (!isCompact) {
        when (slot.finger) {
            Finger.INDEX -> {
                cardWidth = 84.dp; cardHeight = 100.dp; letterSp = 38; yOffset = 12.dp
                baseAlpha = 1f; cornerRadius = 26.dp; stemHeight = 14.dp; anchorSize = 13.dp
            }
            Finger.MIDDLE -> {
                cardWidth = 72.dp; cardHeight = 86.dp; letterSp = 32; yOffset = 0.dp
                baseAlpha = 0.95f; cornerRadius = 24.dp; stemHeight = 20.dp; anchorSize = 12.dp
            }
            Finger.RING -> {
                cardWidth = 60.dp; cardHeight = 74.dp; letterSp = 24; yOffset = 16.dp
                baseAlpha = 0.86f; cornerRadius = 20.dp; stemHeight = 20.dp; anchorSize = 11.dp
            }
            Finger.PINKY -> {
                cardWidth = 52.dp; cardHeight = 64.dp; letterSp = 22; yOffset = 38.dp
                baseAlpha = 0.80f; cornerRadius = 18.dp; stemHeight = 18.dp; anchorSize = 10.dp
            }
        }
    } else {
        when (slot.finger) {
            Finger.INDEX -> {
                cardWidth = 48.dp; cardHeight = 62.dp; letterSp = 24; yOffset = 6.dp
                baseAlpha = 1f; cornerRadius = 16.dp; stemHeight = 8.dp; anchorSize = 9.dp
            }
            Finger.MIDDLE -> {
                cardWidth = 42.dp; cardHeight = 56.dp; letterSp = 20; yOffset = 0.dp
                baseAlpha = 0.95f; cornerRadius = 14.dp; stemHeight = 10.dp; anchorSize = 8.dp
            }
            Finger.RING -> {
                cardWidth = 38.dp; cardHeight = 50.dp; letterSp = 18; yOffset = 8.dp
                baseAlpha = 0.86f; cornerRadius = 13.dp; stemHeight = 10.dp; anchorSize = 7.dp
            }
            Finger.PINKY -> {
                cardWidth = 34.dp; cardHeight = 46.dp; letterSp = 16; yOffset = 20.dp
                baseAlpha = 0.80f; cornerRadius = 12.dp; stemHeight = 8.dp; anchorSize = 7.dp
            }
        }
    }

    val pressScale by animateFloatAsState(
        targetValue = if (isActivePinch) 0.94f else 1f,
        animationSpec = tween(durationMillis = 80),
        label = "pinchSnapScale",
    )

    val containerColor by animateColorAsState(
        targetValue = when {
            isActivePinch -> SpatialPrimaryContainer
            isIndex -> SpatialSurfaceHighest.copy(alpha = 0.92f)
            else -> SpatialSurfaceHigh.copy(alpha = 0.84f)
        },
        animationSpec = tween(durationMillis = 80),
        label = "keycapFill",
    )

    val borderColor by animateColorAsState(
        targetValue = when {
            isActivePinch -> SpatialPrimary
            isIndex -> SpatialPrimary.copy(alpha = 0.72f)
            else -> SpatialOutlineVariant.copy(alpha = 0.58f)
        },
        animationSpec = tween(durationMillis = 80),
        label = "keycapBorder",
    )

    val contentColor = if (isActivePinch) SpatialOnPrimaryContainer else SpatialOnSurface

    Column(
        modifier = Modifier
            .offset(y = yOffset)
            .alpha(if (isActivePinch) 1f else baseAlpha),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(if (isCompact) 3.dp else 5.dp),
    ) {
        // Outer glow halo box for active pinch or index focus ring
        Box(contentAlignment = Alignment.Center) {
            if (isActivePinch) {
                Box(
                    modifier = Modifier
                        .size(width = cardWidth + 14.dp, height = cardHeight + 14.dp)
                        .clip(RoundedCornerShape(cornerRadius + 6.dp))
                        .background(
                            Brush.radialGradient(
                                colors = listOf(
                                    SpatialPrimaryContainer.copy(alpha = 0.45f),
                                    SpatialPrimary.copy(alpha = 0.12f),
                                    Color.Transparent,
                                ),
                            ),
                        ),
                )
            } else if (isIndex) {
                Box(
                    modifier = Modifier
                        .size(width = cardWidth + 8.dp, height = cardHeight + 8.dp)
                        .clip(RoundedCornerShape(cornerRadius + 3.dp))
                        .border(2.dp, SpatialPrimary.copy(alpha = 0.22f), RoundedCornerShape(cornerRadius + 3.dp)),
                )
            }

            Surface(
                shape = RoundedCornerShape(cornerRadius),
                color = containerColor,
                border = BorderStroke(if (isIndex || isActivePinch) 2.dp else 1.dp, borderColor),
                shadowElevation = if (isIndex || isActivePinch) 14.dp else 8.dp,
                modifier = Modifier
                    .scale(pressScale)
                    .size(width = cardWidth, height = cardHeight)
                    .clickable(onClick = onClick),
            ) {
                Column(
                    modifier = Modifier.fillMaxSize(),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center,
                ) {
                    Text(
                        text = letter.uppercaseChar().toString(),
                        color = contentColor,
                        fontSize = letterSp.sp,
                        fontWeight = FontWeight.Bold,
                        lineHeight = (letterSp + 2).sp,
                    )
                    Spacer(modifier = Modifier.height(if (isCompact) 3.dp else 6.dp))
                    // 4-dot finger position indicator (exact Stitch detail)
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(if (isCompact) 2.dp else 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        for (i in 0 until 4) {
                            val activeDot = i == dotIndex
                            val dotSize = when {
                                activeDot && isIndex && !isCompact -> 7.dp
                                activeDot && !isCompact -> 6.dp
                                activeDot -> 5.dp
                                else -> if (isCompact) 3.dp else 4.dp
                            }
                            val dotColor = when {
                                isActivePinch && activeDot -> SpatialOnPrimaryContainer
                                isActivePinch -> SpatialOnPrimaryContainer.copy(alpha = 0.35f)
                                activeDot -> SpatialPrimary
                                else -> SpatialOutline.copy(alpha = 0.45f)
                            }
                            Box(
                                modifier = Modifier
                                    .size(dotSize)
                                    .clip(CircleShape)
                                    .background(dotColor),
                            )
                        }
                    }
                }
            }
        }

        // Index Flick-Down Gesture Cue Pill ("⌄ Backspace" / "⌄ Space")
        if (flickLabel != null && onFlickClick != null) {
            Surface(
                shape = CircleShape,
                color = SpatialSurfaceLow.copy(alpha = 0.85f),
                border = BorderStroke(1.dp, SpatialOutlineVariant.copy(alpha = 0.45f)),
                modifier = Modifier.clickable(onClick = onFlickClick),
            ) {
                Row(
                    modifier = Modifier.padding(
                        horizontal = if (isCompact) 5.dp else 9.dp,
                        vertical = 2.dp,
                    ),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.KeyboardArrowDown,
                        contentDescription = flickLabel,
                        tint = flickColor,
                        modifier = Modifier.size(if (isCompact) 11.dp else 13.dp),
                    )
                    Text(
                        text = flickLabel,
                        color = SpatialOnSurfaceVariant,
                        fontSize = if (isCompact) 9.sp else 11.sp,
                        fontFamily = FontFamily.Monospace,
                        maxLines = 1,
                    )
                }
            }
        }

        // Vertical Cyan Tether Stem
        Box(
            modifier = Modifier
                .width(1.dp)
                .height(stemHeight)
                .background(
                    SpatialPrimary.copy(
                        alpha = when {
                            isActivePinch -> 1f
                            isIndex -> 0.78f
                            else -> 0.55f
                        },
                    ),
                ),
        )

        // Fingertip Anchor Ring
        Box(
            modifier = Modifier
                .size(if (isActivePinch) anchorSize + 2.dp else anchorSize)
                .clip(CircleShape)
                .background(
                    if (isActivePinch) SpatialPrimaryContainer else SpatialPrimary.copy(alpha = 0.25f),
                )
                .border(
                    width = 2.dp,
                    color = if (isActivePinch || isIndex) SpatialPrimary else SpatialPrimary.copy(alpha = 0.72f),
                    shape = CircleShape,
                ),
        )
    }
}

/**
 * Center Warm Amber Word Completion Pill flanked by amber anchor nodes + sub-pill cue.
 */
@Composable
private fun CenterAmberCompletionPill(
    topWord: String?,
    thumbsTouching: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val displayWord = topWord ?: "ready"
    val pillScale by animateFloatAsState(
        targetValue = if (thumbsTouching) 0.95f else 1f,
        animationSpec = tween(durationMillis = 80),
        label = "thumbPillScale",
    )

    Column(
        modifier = modifier,
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            // Left amber tether dot + connector
            Box(
                modifier = Modifier
                    .size(7.dp)
                    .clip(CircleShape)
                    .background(SpatialTertiary.copy(alpha = 0.75f)),
            )
            Box(
                modifier = Modifier
                    .width(14.dp)
                    .height(1.dp)
                    .background(SpatialTertiary.copy(alpha = 0.55f)),
            )

            // Glowing Amber Completion Pill
            Box(contentAlignment = Alignment.Center) {
                Box(
                    modifier = Modifier
                        .clip(CircleShape)
                        .background(
                            SpatialTertiaryContainer.copy(alpha = if (thumbsTouching) 0.42f else 0.24f),
                        )
                        .padding(4.dp),
                ) {
                    Surface(
                        shape = CircleShape,
                        color = if (thumbsTouching) SpatialTertiary else SpatialTertiaryContainer,
                        border = BorderStroke(1.dp, SpatialTertiary.copy(alpha = 0.78f)),
                        shadowElevation = 14.dp,
                        modifier = Modifier
                            .scale(pillScale)
                            .clickable(enabled = topWord != null, onClick = onClick),
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 18.dp, vertical = 9.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.TouchApp,
                                contentDescription = "Complete word",
                                tint = SpatialOnTertiaryContainer,
                                modifier = Modifier.size(16.dp),
                            )
                            Text(
                                text = displayWord,
                                color = SpatialOnTertiaryContainer,
                                fontSize = 15.sp,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                            )
                        }
                    }
                }
            }

            // Right amber connector + tether dot
            Box(
                modifier = Modifier
                    .width(14.dp)
                    .height(1.dp)
                    .background(SpatialTertiary.copy(alpha = 0.55f)),
            )
            Box(
                modifier = Modifier
                    .size(7.dp)
                    .clip(CircleShape)
                    .background(SpatialTertiary.copy(alpha = 0.75f)),
            )
        }

        // Sub-pill gesture cue
        Surface(
            shape = CircleShape,
            color = SpatialSurfaceLow.copy(alpha = 0.84f),
            border = BorderStroke(1.dp, SpatialTertiary.copy(alpha = 0.42f)),
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 10.dp, vertical = 3.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp),
            ) {
                Icon(
                    imageVector = Icons.Rounded.PanTool,
                    contentDescription = null,
                    tint = SpatialTertiary,
                    modifier = Modifier.size(12.dp),
                )
                Text(
                    text = "Tap Thumbs",
                    color = SpatialTertiary,
                    fontSize = 11.sp,
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.Medium,
                )
            }
        }
    }
}

/**
 * Bottom Center Gap Controls: System Keyboard (ABC QWERTY) & 123 Symbol Toggle.
 */
@Composable
private fun BottomModeControls(
    isQwertyOpen: Boolean,
    isSymbolsOpen: Boolean,
    onToggleQwerty: () -> Unit,
    onToggleSymbols: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Surface(
            shape = CircleShape,
            color = if (isQwertyOpen) {
                SpatialPrimaryContainer.copy(alpha = 0.22f)
            } else {
                SpatialSurfaceHigh.copy(alpha = 0.86f)
            },
            border = BorderStroke(
                1.dp,
                if (isQwertyOpen) SpatialPrimary.copy(alpha = 0.7f) else SpatialOutlineVariant.copy(alpha = 0.60f),
            ),
            shadowElevation = 10.dp,
            modifier = Modifier.clickable(onClick = onToggleQwerty),
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(7.dp),
            ) {
                Icon(
                    imageVector = Icons.Rounded.Keyboard,
                    contentDescription = null,
                    tint = SpatialPrimary,
                    modifier = Modifier.size(16.dp),
                )
                Text(
                    text = if (isQwertyOpen) "8-Finger Mode" else "ABC Keyboard",
                    color = SpatialOnSurface,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Medium,
                )
                Icon(
                    imageVector = Icons.AutoMirrored.Rounded.OpenInNew,
                    contentDescription = null,
                    tint = SpatialOnSurfaceVariant,
                    modifier = Modifier.size(14.dp),
                )
            }
        }

        Surface(
            shape = CircleShape,
            color = if (isSymbolsOpen) {
                SpatialPrimaryContainer.copy(alpha = 0.22f)
            } else {
                SpatialSurfaceHigh.copy(alpha = 0.86f)
            },
            border = BorderStroke(
                1.dp,
                if (isSymbolsOpen) SpatialPrimary.copy(alpha = 0.7f) else SpatialOutlineVariant.copy(alpha = 0.55f),
            ),
            shadowElevation = 10.dp,
            modifier = Modifier.clickable(onClick = onToggleSymbols),
        ) {
            Text(
                text = if (isSymbolsOpen) "8-Finger" else "123",
                color = if (isSymbolsOpen) SpatialPrimary else SpatialOnSurfaceVariant,
                fontSize = 13.sp,
                fontWeight = FontWeight.Medium,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
            )
        }
    }
}

/**
 * Compact dark frosted-glass QWERTY (`ABC`) or Numbers/Symbols (`123`) fallback panel.
 */
@Composable
private fun FallbackGridCard(
    isSymbols: Boolean,
    onCharSelected: (Char) -> Unit,
    onSpace: () -> Unit,
    onBackspace: () -> Unit,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val rows = if (isSymbols) SymbolRows else QwertyRows
    val title = if (isSymbols) "123 Numbers & Symbols" else "ABC Fallback · Auto-closes on tap"

    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(28.dp),
        color = SpatialSurfaceLow.copy(alpha = 0.94f),
        border = BorderStroke(1.dp, SpatialPrimary.copy(alpha = 0.42f)),
        shadowElevation = 16.dp,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = title,
                    color = SpatialPrimary,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                )
                Surface(
                    shape = CircleShape,
                    color = SpatialSurfaceHigh,
                    modifier = Modifier
                        .size(28.dp)
                        .clickable(onClick = onClose),
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = Icons.Rounded.Close,
                            contentDescription = "Close fallback panel",
                            tint = SpatialOnSurfaceVariant,
                            modifier = Modifier.size(16.dp),
                        )
                    }
                }
            }

            rows.forEach { rowChars ->
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(5.dp, Alignment.CenterHorizontally),
                ) {
                    rowChars.forEach { ch ->
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = SpatialSurfaceHigh.copy(alpha = 0.9f),
                            border = BorderStroke(1.dp, SpatialOutlineVariant.copy(alpha = 0.5f)),
                            modifier = Modifier
                                .weight(1f)
                                .height(44.dp)
                                .clickable { onCharSelected(ch) },
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Text(
                                    text = if (isSymbols) ch.toString() else ch.uppercaseChar().toString(),
                                    color = SpatialOnSurface,
                                    fontSize = 16.sp,
                                    fontWeight = FontWeight.SemiBold,
                                )
                            }
                        }
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Surface(
                    shape = CircleShape,
                    color = SpatialSurfaceHigh,
                    border = BorderStroke(1.dp, SpatialOutlineVariant.copy(alpha = 0.5f)),
                    modifier = Modifier
                        .weight(2f)
                        .height(40.dp)
                        .clickable(onClick = onSpace),
                ) {
                    Row(
                        modifier = Modifier.fillMaxSize(),
                        horizontalArrangement = Arrangement.Center,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.SpaceBar,
                            contentDescription = "Space",
                            tint = SpatialPrimary,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = "Space",
                            color = SpatialOnSurface,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Medium,
                        )
                    }
                }

                Surface(
                    shape = CircleShape,
                    color = SpatialSurfaceHigh,
                    border = BorderStroke(1.dp, SpatialOutlineVariant.copy(alpha = 0.5f)),
                    modifier = Modifier
                        .weight(1f)
                        .height(40.dp)
                        .clickable(onClick = onBackspace),
                ) {
                    Row(
                        modifier = Modifier.fillMaxSize(),
                        horizontalArrangement = Arrangement.Center,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.Backspace,
                            contentDescription = "Backspace",
                            tint = SpatialSecondary,
                            modifier = Modifier.size(16.dp),
                        )
                        Spacer(modifier = Modifier.width(4.dp))
                        Text(
                            text = "Del",
                            color = SpatialOnSurface,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Medium,
                        )
                    }
                }
            }
        }
    }
}
