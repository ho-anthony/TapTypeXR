package com.xrkeyboard.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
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
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Keyboard
import androidx.compose.material.icons.rounded.PanTool
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.SpaceBar
import androidx.compose.material.icons.rounded.TouchApp
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.IntOffset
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
import com.xrkeyboard.domain.model.BothHandsFrame
import com.xrkeyboard.domain.model.Finger
import com.xrkeyboard.domain.model.FingerSlot
import com.xrkeyboard.domain.model.HandSide
import com.xrkeyboard.domain.model.KeyAction
import com.xrkeyboard.domain.model.Vec3
import com.xrkeyboard.xr.HandTrackingStatus
import com.xrkeyboard.xr.MockHandInputController
import kotlin.math.roundToInt

private val SpatialBgDeep = Color(0xFF060B16)
private val SpatialBgMid = Color(0xFF0E172A)
private val GlassSurface = Color(0xD9111B30)
private val GlassSurfaceLight = Color(0xB81A2742)
private val GlassBorder = Color(0x4D7DD3FC)
private val ElectricCyan = Color(0xFF4CE8FF)
private val SoftViolet = Color(0xFF9C8CFF)
private val PinchGold = Color(0xFFFFCA45)
private val PinchGoldBright = Color(0xFFFFE58F)
private val TextPrimary = Color(0xFFF1F5F9)
private val TextSecondary = Color(0xFF94A3B8)
private val StatusGreen = Color(0xFF34D399)
private val StatusAmber = Color(0xFFFBBF24)

private val SpatialColorScheme = darkColorScheme(
    primary = ElectricCyan,
    secondary = SoftViolet,
    tertiary = PinchGold,
    background = SpatialBgDeep,
    surface = GlassSurface,
    onPrimary = SpatialBgDeep,
    onBackground = TextPrimary,
    onSurface = TextPrimary,
)

private val QwertyRows = listOf(
    listOf('q', 'w', 'e', 'r', 't', 'y', 'u', 'i', 'o', 'p'),
    listOf('a', 's', 'd', 'f', 'g', 'h', 'j', 'k', 'l'),
    listOf('z', 'x', 'c', 'v', 'b', 'n', 'm'),
)

/**
 * Top-level adaptive screen for the 8-Finger Dynamic Predictive Spatial Keyboard.
 *
 * Renders true Jetpack Compose for XR [Subspace] floating [SpatialPanel]s when running inside
 * Android XR Full Space (`LocalSpatialCapabilities.current.isSpatialUiEnabled`), and seamlessly
 * renders a rich 2D glassmorphic emulator/preview layout on standard 2D Android displays.
 */
@Composable
fun SpatialKeyboardScreen(
    viewModel: KeyboardViewModel,
    modifier: Modifier = Modifier,
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val isSpatialUiEnabled = LocalSpatialCapabilities.current.isSpatialUiEnabled

    MaterialTheme(colorScheme = SpatialColorScheme) {
        if (isSpatialUiEnabled) {
            SpatialSubspaceKeyboardLayout(
                uiState = uiState,
                onFingerClick = { slot ->
                    if (uiState.useMockHands) {
                        viewModel.mockController.simulateFingertipPinch(slot)
                    } else {
                        uiState.predictionState.fingerLetters[slot]?.let { ch ->
                            viewModel.dispatchAction(KeyAction.CharInput(ch))
                        }
                    }
                },
                onThumbPillClick = {
                    if (uiState.useMockHands) {
                        viewModel.mockController.simulateThumbTap()
                    } else {
                        viewModel.dispatchAction(KeyAction.CompleteWord)
                    }
                },
                onSelectSuggestion = viewModel::selectWordSuggestion,
                onFallbackQwertyChar = viewModel::onFallbackQwertyChar,
                onFallbackSpace = { viewModel.dispatchAction(KeyAction.Space) },
                onFallbackBackspace = { viewModel.dispatchAction(KeyAction.Backspace) },
                onToggleQwerty = viewModel::toggleFallbackQwerty,
                onClearDraft = viewModel::clearDraft,
                onSetUseMockHands = viewModel::setUseMockHands,
                onSimulateThumbTap = { viewModel.mockController.simulateThumbTap() },
                onSimulateRightIndexFlick = {
                    viewModel.mockController.simulateIndexFlickDown(HandSide.RIGHT)
                },
                onSimulateLeftIndexFlick = {
                    viewModel.mockController.simulateIndexFlickDown(HandSide.LEFT)
                },
                onResetMockPose = { viewModel.mockController.resetPose() },
            )
        } else {
            FlatPreviewKeyboardLayout(
                uiState = uiState,
                onFingerClick = { slot ->
                    if (uiState.useMockHands) {
                        viewModel.mockController.simulateFingertipPinch(slot)
                    } else {
                        uiState.predictionState.fingerLetters[slot]?.let { ch ->
                            viewModel.dispatchAction(KeyAction.CharInput(ch))
                        }
                    }
                },
                onThumbPillClick = {
                    if (uiState.useMockHands) {
                        viewModel.mockController.simulateThumbTap()
                    } else {
                        viewModel.dispatchAction(KeyAction.CompleteWord)
                    }
                },
                onSelectSuggestion = viewModel::selectWordSuggestion,
                onFallbackQwertyChar = viewModel::onFallbackQwertyChar,
                onFallbackSpace = { viewModel.dispatchAction(KeyAction.Space) },
                onFallbackBackspace = { viewModel.dispatchAction(KeyAction.Backspace) },
                onToggleQwerty = viewModel::toggleFallbackQwerty,
                onClearDraft = viewModel::clearDraft,
                onSetUseMockHands = viewModel::setUseMockHands,
                onSimulateThumbTap = { viewModel.mockController.simulateThumbTap() },
                onSimulateRightIndexFlick = {
                    viewModel.mockController.simulateIndexFlickDown(HandSide.RIGHT)
                },
                onSimulateLeftIndexFlick = {
                    viewModel.mockController.simulateIndexFlickDown(HandSide.LEFT)
                },
                onResetMockPose = { viewModel.mockController.resetPose() },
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
    onFallbackSpace: () -> Unit,
    onFallbackBackspace: () -> Unit,
    onToggleQwerty: () -> Unit,
    onClearDraft: () -> Unit,
    onSetUseMockHands: (Boolean) -> Unit,
    onSimulateThumbTap: () -> Unit,
    onSimulateRightIndexFlick: () -> Unit,
    onSimulateLeftIndexFlick: () -> Unit,
    onResetMockPose: () -> Unit,
) {
    var isSimulatorExpanded by rememberSaveable { mutableStateOf(true) }

    Subspace {
        SpatialBox(alignment = SpatialAlignment.Center) {
            SpatialColumn(
                modifier = SubspaceModifier.padding(16.dp),
                horizontalAlignment = SpatialAlignment.CenterHorizontally,
                verticalArrangement = SpatialArrangement.spacedBy(16.dp),
            ) {
                // Top Floating SpatialPanel: Live draft text editor, status toggle, Clear button.
                SpatialPanel(
                    modifier = SubspaceModifier.width(820.dp).height(176.dp),
                    shape = SpatialRoundedCornerShape(CornerSize(24.dp)),
                ) {
                    DraftEditorPanel(
                        uiState = uiState,
                        onClearDraft = onClearDraft,
                        onSetUseMockHands = onSetUseMockHands,
                        modifier = Modifier.fillMaxSize(),
                    )
                }

                // Center Floating SpatialPanel: 8 fingertip badges + centered thumb completion pill.
                SpatialPanel(
                    modifier = SubspaceModifier.width(860.dp).height(340.dp),
                    shape = SpatialRoundedCornerShape(CornerSize(28.dp)),
                ) {
                    FingertipSpatialStage(
                        uiState = uiState,
                        onFingerClick = onFingerClick,
                        onThumbPillClick = onThumbPillClick,
                        onSelectSuggestion = onSelectSuggestion,
                        modifier = Modifier.fillMaxSize(),
                    )
                }

                // Bottom Floating SpatialPanel: Translucent "ABC" button + collapsible Mock Simulator.
                val bottomPanelHeight = when {
                    !uiState.useMockHands -> 84.dp
                    isSimulatorExpanded -> 220.dp
                    else -> 132.dp
                }
                SpatialPanel(
                    modifier = SubspaceModifier.width(820.dp).height(bottomPanelHeight),
                    shape = SpatialRoundedCornerShape(CornerSize(24.dp)),
                ) {
                    BottomControlDock(
                        uiState = uiState,
                        isSimulatorExpanded = isSimulatorExpanded,
                        onToggleSimulatorExpanded = { isSimulatorExpanded = !isSimulatorExpanded },
                        onToggleQwerty = onToggleQwerty,
                        onFingerClick = onFingerClick,
                        onSimulateThumbTap = onSimulateThumbTap,
                        onSimulateRightIndexFlick = onSimulateRightIndexFlick,
                        onSimulateLeftIndexFlick = onSimulateLeftIndexFlick,
                        onResetMockPose = onResetMockPose,
                        modifier = Modifier.fillMaxSize(),
                    )
                }
            }

            // Floating SpatialPanel for compact QWERTY fallback positioned forward in Z depth.
            if (uiState.isFallbackQwertyOpen) {
                SpatialQwertyOverlayPanel(
                    onCharSelected = onFallbackQwertyChar,
                    onSpace = onFallbackSpace,
                    onBackspace = onFallbackBackspace,
                    onClose = onToggleQwerty,
                )
            }
        }
    }
}

@Composable
@SubspaceComposable
private fun SpatialQwertyOverlayPanel(
    onCharSelected: (Char) -> Unit,
    onSpace: () -> Unit,
    onBackspace: () -> Unit,
    onClose: () -> Unit,
) {
    SpatialPanel(
        modifier = SubspaceModifier
            .width(740.dp)
            .height(276.dp)
            .offset(x = 0.dp, y = (-24).dp, z = 56.dp),
        shape = SpatialRoundedCornerShape(CornerSize(26.dp)),
    ) {
        FallbackQwertyCard(
            onCharSelected = onCharSelected,
            onSpace = onSpace,
            onBackspace = onBackspace,
            onClose = onClose,
            modifier = Modifier.fillMaxSize(),
        )
    }
}

@Composable
private fun FlatPreviewKeyboardLayout(
    uiState: KeyboardUiState,
    onFingerClick: (FingerSlot) -> Unit,
    onThumbPillClick: () -> Unit,
    onSelectSuggestion: (String) -> Unit,
    onFallbackQwertyChar: (Char) -> Unit,
    onFallbackSpace: () -> Unit,
    onFallbackBackspace: () -> Unit,
    onToggleQwerty: () -> Unit,
    onClearDraft: () -> Unit,
    onSetUseMockHands: (Boolean) -> Unit,
    onSimulateThumbTap: () -> Unit,
    onSimulateRightIndexFlick: () -> Unit,
    onSimulateLeftIndexFlick: () -> Unit,
    onResetMockPose: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var isSimulatorExpanded by rememberSaveable { mutableStateOf(true) }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(
                Brush.radialGradient(
                    colors = listOf(
                        Color(0xFF132242),
                        SpatialBgMid,
                        SpatialBgDeep,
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
            DraftEditorPanel(
                uiState = uiState,
                onClearDraft = onClearDraft,
                onSetUseMockHands = onSetUseMockHands,
                modifier = Modifier
                    .fillMaxWidth()
                    .widthIn(max = 880.dp),
            )

            FingertipSpatialStage(
                uiState = uiState,
                onFingerClick = onFingerClick,
                onThumbPillClick = onThumbPillClick,
                onSelectSuggestion = onSelectSuggestion,
                modifier = Modifier
                    .fillMaxWidth()
                    .widthIn(max = 920.dp)
                    .height(330.dp),
            )

            BottomControlDock(
                uiState = uiState,
                isSimulatorExpanded = isSimulatorExpanded,
                onToggleSimulatorExpanded = { isSimulatorExpanded = !isSimulatorExpanded },
                onToggleQwerty = onToggleQwerty,
                onFingerClick = onFingerClick,
                onSimulateThumbTap = onSimulateThumbTap,
                onSimulateRightIndexFlick = onSimulateRightIndexFlick,
                onSimulateLeftIndexFlick = onSimulateLeftIndexFlick,
                onResetMockPose = onResetMockPose,
                modifier = Modifier
                    .fillMaxWidth()
                    .widthIn(max = 880.dp),
            )
        }

        // Translucent floating QWERTY fallback overlay in 2D mode.
        AnimatedVisibility(
            visible = uiState.isFallbackQwertyOpen,
            enter = fadeIn(tween(180)) + scaleIn(initialScale = 0.94f, animationSpec = tween(180)),
            exit = fadeOut(tween(140)) + scaleOut(targetScale = 0.94f, animationSpec = tween(140)),
            modifier = Modifier.align(Alignment.Center),
        ) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color(0x8804070F))
                    .clickable(onClick = onToggleQwerty),
                contentAlignment = Alignment.Center,
            ) {
                FallbackQwertyCard(
                    onCharSelected = onFallbackQwertyChar,
                    onSpace = onFallbackSpace,
                    onBackspace = onFallbackBackspace,
                    onClose = onToggleQwerty,
                    modifier = Modifier
                        .padding(16.dp)
                        .fillMaxWidth()
                        .widthIn(max = 720.dp)
                        .clickable(enabled = false, onClick = {}),
                )
            }
        }
    }
}

@Composable
private fun DraftEditorPanel(
    uiState: KeyboardUiState,
    onClearDraft: () -> Unit,
    onSetUseMockHands: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    val cursorTransition = rememberInfiniteTransition(label = "cursorBlink")
    val cursorAlpha by cursorTransition.animateFloat(
        initialValue = 1f,
        targetValue = 0.1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 540, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "cursorAlpha",
    )

    val isLiveXr = !uiState.useMockHands && uiState.trackingStatus is HandTrackingStatus.Active
    val statusDotColor = if (isLiveXr) StatusGreen else StatusAmber
    val statusLabel = if (isLiveXr) "XR Hand Tracking" else "Mock Simulator"

    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(24.dp),
        color = GlassSurface,
        border = BorderStroke(1.dp, GlassBorder),
        shadowElevation = 8.dp,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .size(10.dp)
                            .clip(CircleShape)
                            .background(ElectricCyan),
                    )
                    Text(
                        text = "TIPTAPTYPE  ·  8-FINGER XR KEYBOARD",
                        style = MaterialTheme.typography.labelLarge,
                        color = ElectricCyan,
                        fontWeight = FontWeight.SemiBold,
                        letterSpacing = 1.4.sp,
                    )
                }

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    // Toggle pill between XR Tracking and Mock Simulator.
                    Surface(
                        shape = RoundedCornerShape(50),
                        color = GlassSurfaceLight,
                        border = BorderStroke(1.dp, statusDotColor.copy(alpha = 0.55f)),
                        modifier = Modifier.clickable {
                            onSetUseMockHands(!uiState.useMockHands)
                        },
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(8.dp)
                                    .clip(CircleShape)
                                    .background(statusDotColor),
                            )
                            Text(
                                text = statusLabel,
                                style = MaterialTheme.typography.labelMedium,
                                color = TextPrimary,
                                fontWeight = FontWeight.Medium,
                            )
                        }
                    }

                    OutlinedButton(
                        onClick = onClearDraft,
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                        border = BorderStroke(1.dp, Color(0x5594A3B8)),
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = TextPrimary),
                        modifier = Modifier.height(32.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.DeleteOutline,
                            contentDescription = "Clear draft",
                            modifier = Modifier.size(16.dp),
                        )
                        Spacer(modifier = Modifier.width(4.dp))
                        Text(text = "Clear", fontSize = 12.sp)
                    }
                }
            }

            // Live draft text box with smoothly blinking cursor and highlighted active prefix.
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(16.dp))
                    .background(Color(0x88070D1A))
                    .border(1.dp, Color(0x334CE8FF), RoundedCornerShape(16.dp))
                    .padding(horizontal = 16.dp, vertical = 14.dp),
            ) {
                val annotatedDraft = buildAnnotatedString {
                    if (uiState.draftText.isEmpty()) {
                        withStyle(SpanStyle(color = TextSecondary.copy(alpha = 0.65f))) {
                            append("Pinch any fingertip to start typing…")
                        }
                    } else {
                        val prefixLen = uiState.activePrefix.length
                        val hasSuffixPrefix =
                            prefixLen > 0 && uiState.draftText.endsWith(uiState.activePrefix)
                        if (hasSuffixPrefix) {
                            val committedPart = uiState.draftText.dropLast(prefixLen)
                            withStyle(SpanStyle(color = TextPrimary)) {
                                append(committedPart)
                            }
                            withStyle(
                                SpanStyle(
                                    color = ElectricCyan,
                                    fontWeight = FontWeight.SemiBold,
                                ),
                            ) {
                                append(uiState.activePrefix)
                            }
                        } else {
                            withStyle(SpanStyle(color = TextPrimary)) {
                                append(uiState.draftText)
                            }
                        }
                    }
                    withStyle(
                        SpanStyle(
                            color = ElectricCyan.copy(alpha = cursorAlpha),
                            fontWeight = FontWeight.Bold,
                        ),
                    ) {
                        append("▎")
                    }
                }

                Text(
                    text = annotatedDraft,
                    style = MaterialTheme.typography.headlineSmall.copy(
                        fontSize = 22.sp,
                        lineHeight = 28.sp,
                        fontFamily = FontFamily.SansSerif,
                    ),
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            // Subtle context metadata bar (bigram context + tracking status notice).
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                val contextText = buildString {
                    if (!uiState.previousWord.isNullOrBlank()) {
                        append("Context: \"${uiState.previousWord}\"")
                    } else {
                        append("Context: Start of sentence")
                    }
                    if (uiState.activePrefix.isNotEmpty()) {
                        append("  •  Prefix: \"${uiState.activePrefix}\"")
                    }
                }
                Text(
                    text = contextText,
                    style = MaterialTheme.typography.labelSmall,
                    color = TextSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )

                val trackingNote = when (val status = uiState.trackingStatus) {
                    is HandTrackingStatus.Unavailable -> status.reason
                    HandTrackingStatus.Active -> if (uiState.useMockHands) {
                        "XR ready (Mock override)"
                    } else {
                        "Live ARCore dual-hand stream"
                    }
                    HandTrackingStatus.Idle -> "Ready"
                }
                Text(
                    text = trackingNote,
                    style = MaterialTheme.typography.labelSmall,
                    color = TextSecondary.copy(alpha = 0.85f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
private fun FingertipSpatialStage(
    uiState: KeyboardUiState,
    onFingerClick: (FingerSlot) -> Unit,
    onThumbPillClick: () -> Unit,
    onSelectSuggestion: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val density = LocalDensity.current
    val frame = uiState.latestHandsFrame

    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(28.dp),
        color = GlassSurface,
        border = BorderStroke(1.dp, GlassBorder),
        shadowElevation = 10.dp,
    ) {
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxSize()
                .background(
                    Brush.verticalGradient(
                        colors = listOf(
                            Color(0x55132445),
                            Color(0x33091122),
                        ),
                    ),
                ),
        ) {
            val stageWidthPx = with(density) { maxWidth.toPx() }
            val stageHeightPx = with(density) { maxHeight.toPx() }

            // Compute normalized positions for all 8 fingertips + both thumb tips.
            val fingerTargets = MockHandInputController.VISUAL_FINGER_ORDER.associateWith { slot ->
                val rawPos = frame.fingertipPosition(slot)
                val fallback = fallbackNormalizedFingerPos(slot)
                val projected = rawPos?.let { projectTipToNormalized(it, liftAboveTip = true) } ?: fallback
                val depthScale = rawPos?.let { depthToScale(it.z) } ?: 1f
                projected to depthScale
            }

            val leftThumbNorm = frame?.left?.thumbTip
                ?.let { projectTipToNormalized(it, liftAboveTip = false) }
                ?: Offset(0.35f, 0.72f)
            val rightThumbNorm = frame?.right?.thumbTip
                ?.let { projectTipToNormalized(it, liftAboveTip = false) }
                ?: Offset(0.65f, 0.72f)

            val animatedLeftThumbX by animateFloatAsState(
                targetValue = leftThumbNorm.x,
                animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
                label = "leftThumbX",
            )
            val animatedLeftThumbY by animateFloatAsState(
                targetValue = leftThumbNorm.y,
                animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
                label = "leftThumbY",
            )
            val animatedRightThumbX by animateFloatAsState(
                targetValue = rightThumbNorm.x,
                animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
                label = "rightThumbX",
            )
            val animatedRightThumbY by animateFloatAsState(
                targetValue = rightThumbNorm.y,
                animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
                label = "rightThumbY",
            )

            // Animate each fingertip coordinate smoothly.
            val animatedFingerCoords = mutableMapOf<FingerSlot, Offset>()
            val animatedFingerScales = mutableMapOf<FingerSlot, Float>()
            for (slot in MockHandInputController.VISUAL_FINGER_ORDER) {
                val (targetOffset, targetScale) = fingerTargets.getValue(slot)
                val ax by animateFloatAsState(
                    targetValue = targetOffset.x,
                    animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
                    label = "fx_${slot.hand}_${slot.finger}",
                )
                val ay by animateFloatAsState(
                    targetValue = targetOffset.y,
                    animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
                    label = "fy_${slot.hand}_${slot.finger}",
                )
                val aScale by animateFloatAsState(
                    targetValue = targetScale,
                    animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
                    label = "fs_${slot.hand}_${slot.finger}",
                )
                animatedFingerCoords[slot] = Offset(ax, ay)
                animatedFingerScales[slot] = aScale
            }

            // Holographic hand arcs, thumb anchors, and active pinch/thumb-tap energy beams.
            Canvas(modifier = Modifier.fillMaxSize()) {
                val lThumbPx = Offset(animatedLeftThumbX * size.width, animatedLeftThumbY * size.height)
                val rThumbPx = Offset(animatedRightThumbX * size.width, animatedRightThumbY * size.height)

                // Draw subtle rays from each thumb anchor up to its 4 fingertip badges.
                for (slot in MockHandInputController.VISUAL_FINGER_ORDER) {
                    val tipNorm = animatedFingerCoords.getValue(slot)
                    val tipPx = Offset(tipNorm.x * size.width, tipNorm.y * size.height)
                    val anchorThumb = if (slot.hand == HandSide.LEFT) lThumbPx else rThumbPx
                    val isPinched = uiState.gestureUiState.activePinch == slot

                    drawLine(
                        color = if (isPinched) {
                            PinchGold.copy(alpha = 0.85f)
                        } else {
                            ElectricCyan.copy(alpha = 0.16f)
                        },
                        start = anchorThumb,
                        end = tipPx,
                        strokeWidth = if (isPinched) 5f else 2f,
                        cap = StrokeCap.Round,
                    )
                }

                // Connecting arc between the two thumb tips.
                drawLine(
                    color = if (uiState.gestureUiState.thumbsTouching) {
                        PinchGoldBright.copy(alpha = 0.95f)
                    } else {
                        SoftViolet.copy(alpha = 0.30f)
                    },
                    start = lThumbPx,
                    end = rThumbPx,
                    strokeWidth = if (uiState.gestureUiState.thumbsTouching) 6f else 2.5f,
                    cap = StrokeCap.Round,
                )

                // Thumb anchor glowing orbs.
                val thumbColor = if (uiState.gestureUiState.thumbsTouching) PinchGold else SoftViolet
                for (thumbCenter in listOf(lThumbPx, rThumbPx)) {
                    drawCircle(
                        color = thumbColor.copy(alpha = 0.22f),
                        radius = if (uiState.gestureUiState.thumbsTouching) 24f else 15f,
                        center = thumbCenter,
                    )
                    drawCircle(
                        color = thumbColor.copy(alpha = 0.9f),
                        radius = 7f,
                        center = thumbCenter,
                    )
                }
            }

            // Subtle Left / Right hand labels at top corners.
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 22.dp, vertical = 12.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = "LEFT HAND  •  L-Index ↓ Backspace",
                    style = MaterialTheme.typography.labelSmall,
                    color = TextSecondary.copy(alpha = 0.72f),
                )
                Text(
                    text = "R-Index ↓ Space  •  RIGHT HAND",
                    style = MaterialTheme.typography.labelSmall,
                    color = TextSecondary.copy(alpha = 0.72f),
                )
            }

            // 8 Glowing Single-Letter Fingertip Badges positioned above each tracked fingertip.
            val badgeSizeDp = 64.dp
            val badgeHalfPx = with(density) { (badgeSizeDp / 2).toPx() }
            MockHandInputController.VISUAL_FINGER_ORDER.forEachIndexed { idx, slot ->
                val norm = animatedFingerCoords.getValue(slot)
                val depthScale = animatedFingerScales.getValue(slot)
                val letter = uiState.predictionState.fingerLetters[slot]
                val isPinched = uiState.gestureUiState.activePinch == slot

                FingertipLetterBadge(
                    letter = letter,
                    shortLabel = slot.shortTag(),
                    shortcutDigit = if (uiState.useMockHands) idx + 1 else null,
                    isPinched = isPinched,
                    depthScale = depthScale,
                    onClick = { onFingerClick(slot) },
                    modifier = Modifier.offset {
                        IntOffset(
                            x = (norm.x * stageWidthPx - badgeHalfPx).roundToInt(),
                            y = (norm.y * stageHeightPx - badgeHalfPx).roundToInt(),
                        )
                    },
                )
            }

            // Centered Glowing Pill Between the Two Thumbs + Secondary Word Suggestion Chips.
            val thumbMidX = ((animatedLeftThumbX + animatedRightThumbX) * 0.5f).coerceIn(0.35f, 0.65f)
            val thumbMidY = ((animatedLeftThumbY + animatedRightThumbY) * 0.5f).coerceIn(0.56f, 0.76f)

            Column(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = 14.dp, start = 16.dp, end = 16.dp)
                    .offset {
                        // Subtle spatial tracking drift following the midpoint between the two thumbs.
                        val driftX = ((thumbMidX - 0.5f) * stageWidthPx * 0.35f).roundToInt()
                        val driftY = ((thumbMidY - 0.72f) * stageHeightPx * 0.30f).roundToInt()
                        IntOffset(driftX, driftY)
                    },
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                ThumbCompletionPill(
                    topWord = uiState.predictionState.topWord,
                    isThumbsTouching = uiState.gestureUiState.thumbsTouching,
                    onClick = onThumbPillClick,
                )

                val secondarySuggestions = uiState.predictionState.wordSuggestions
                    .filter { it.isNotBlank() && !it.equals(uiState.predictionState.topWord, ignoreCase = true) }
                    .take(4)

                if (secondarySuggestions.isNotEmpty()) {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        secondarySuggestions.forEach { word ->
                            Surface(
                                shape = RoundedCornerShape(50),
                                color = Color(0x99192642),
                                border = BorderStroke(1.dp, Color(0x4480D8FF)),
                                modifier = Modifier.clickable { onSelectSuggestion(word) },
                            ) {
                                Text(
                                    text = word,
                                    style = MaterialTheme.typography.labelMedium,
                                    color = TextPrimary.copy(alpha = 0.9f),
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 5.dp),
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
private fun FingertipLetterBadge(
    letter: Char?,
    shortLabel: String,
    shortcutDigit: Int?,
    isPinched: Boolean,
    depthScale: Float,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val pinchScale by animateFloatAsState(
        targetValue = if (isPinched) 1.22f else 1.0f,
        animationSpec = spring(
            dampingRatio = Spring.DampingRatioMediumBouncy,
            stiffness = Spring.StiffnessMedium,
        ),
        label = "pinchScale",
    )
    val borderColor by animateColorAsState(
        targetValue = if (isPinched) PinchGoldBright else ElectricCyan.copy(alpha = 0.65f),
        animationSpec = tween(140),
        label = "badgeBorder",
    )
    val bgColor by animateColorAsState(
        targetValue = if (isPinched) Color(0xEE5C3D05) else Color(0xD912203A),
        animationSpec = tween(140),
        label = "badgeBg",
    )
    val letterColor by animateColorAsState(
        targetValue = if (isPinched) PinchGoldBright else TextPrimary,
        animationSpec = tween(140),
        label = "badgeLetter",
    )

    Box(
        modifier = modifier
            .size(64.dp)
            .scale(pinchScale * depthScale),
        contentAlignment = Alignment.Center,
    ) {
        // Outer radiant halo when actively pinched.
        if (isPinched) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .clip(CircleShape)
                    .background(
                        Brush.radialGradient(
                            colors = listOf(
                                PinchGold.copy(alpha = 0.55f),
                                PinchGold.copy(alpha = 0.0f),
                            ),
                        ),
                    ),
            )
        }

        Surface(
            shape = CircleShape,
            color = bgColor,
            border = BorderStroke(if (isPinched) 2.5.dp else 1.5.dp, borderColor),
            shadowElevation = if (isPinched) 14.dp else 6.dp,
            modifier = Modifier
                .size(56.dp)
                .clip(CircleShape)
                .clickable(onClick = onClick),
        ) {
            Box(modifier = Modifier.fillMaxSize()) {
                Text(
                    text = letter?.uppercaseChar()?.toString() ?: "·",
                    color = letterColor,
                    fontSize = 24.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.align(Alignment.Center),
                )

                Text(
                    text = shortLabel,
                    color = if (isPinched) PinchGoldBright else TextSecondary,
                    fontSize = 8.sp,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .padding(bottom = 3.dp),
                )

                if (shortcutDigit != null) {
                    Text(
                        text = shortcutDigit.toString(),
                        color = ElectricCyan.copy(alpha = 0.75f),
                        fontSize = 9.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .padding(top = 4.dp, end = 8.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun ThumbCompletionPill(
    topWord: String?,
    isThumbsTouching: Boolean,
    onClick: () -> Unit,
) {
    val pillScale by animateFloatAsState(
        targetValue = if (isThumbsTouching) 1.12f else 1.0f,
        animationSpec = spring(
            dampingRatio = Spring.DampingRatioMediumBouncy,
            stiffness = Spring.StiffnessMedium,
        ),
        label = "thumbPillScale",
    )
    val borderColor by animateColorAsState(
        targetValue = if (isThumbsTouching) PinchGoldBright else ElectricCyan.copy(alpha = 0.7f),
        animationSpec = tween(150),
        label = "thumbPillBorder",
    )
    val fillBrush = if (isThumbsTouching) {
        Brush.horizontalGradient(listOf(Color(0xEE664308), Color(0xEE8A5B0B)))
    } else {
        Brush.horizontalGradient(listOf(Color(0xE614284D), Color(0xE6221F4B)))
    }

    Box(
        modifier = Modifier
            .scale(pillScale)
            .clip(RoundedCornerShape(50))
            .background(fillBrush)
            .border(
                width = if (isThumbsTouching) 2.5.dp else 1.5.dp,
                color = borderColor,
                shape = RoundedCornerShape(50),
            )
            .clickable(enabled = topWord != null, onClick = onClick)
            .padding(horizontal = 28.dp, vertical = 10.dp),
        contentAlignment = Alignment.Center,
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(
                text = topWord ?: "Ready",
                color = if (isThumbsTouching) PinchGoldBright else TextPrimary,
                fontSize = 20.sp,
                fontWeight = FontWeight.Bold,
                letterSpacing = 0.5.sp,
            )
            Text(
                text = "Tap Thumbs to Complete",
                color = if (isThumbsTouching) PinchGoldBright else ElectricCyan.copy(alpha = 0.85f),
                fontSize = 11.sp,
                fontWeight = FontWeight.Medium,
            )
        }
    }
}

@Composable
private fun BottomControlDock(
    uiState: KeyboardUiState,
    isSimulatorExpanded: Boolean,
    onToggleSimulatorExpanded: () -> Unit,
    onToggleQwerty: () -> Unit,
    onFingerClick: (FingerSlot) -> Unit,
    onSimulateThumbTap: () -> Unit,
    onSimulateRightIndexFlick: () -> Unit,
    onSimulateLeftIndexFlick: () -> Unit,
    onResetMockPose: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(24.dp),
        color = GlassSurface,
        border = BorderStroke(1.dp, GlassBorder),
        shadowElevation = 6.dp,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 18.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            // Primary action bar with translucent "ABC" QWERTY fallback toggle button.
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Surface(
                    shape = RoundedCornerShape(50),
                    color = if (uiState.isFallbackQwertyOpen) {
                        ElectricCyan.copy(alpha = 0.25f)
                    } else {
                        Color(0x771E2E4D)
                    },
                    border = BorderStroke(
                        1.dp,
                        if (uiState.isFallbackQwertyOpen) ElectricCyan else GlassBorder,
                    ),
                    modifier = Modifier.clickable(onClick = onToggleQwerty),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Keyboard,
                            contentDescription = "Toggle QWERTY fallback",
                            tint = ElectricCyan,
                            modifier = Modifier.size(18.dp),
                        )
                        Text(
                            text = if (uiState.isFallbackQwertyOpen) "8-Finger Mode" else "ABC",
                            color = TextPrimary,
                            fontWeight = FontWeight.SemiBold,
                            fontSize = 14.sp,
                        )
                    }
                }

                Text(
                    text = "Pinch finger = Letter  •  Thumbs = Complete  •  Index ↓ = Space / Bksp",
                    style = MaterialTheme.typography.labelSmall,
                    color = TextSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier
                        .weight(1f)
                        .padding(horizontal = 12.dp),
                )

                if (uiState.useMockHands) {
                    Surface(
                        shape = RoundedCornerShape(50),
                        color = GlassSurfaceLight,
                        modifier = Modifier.clickable(onClick = onToggleSimulatorExpanded),
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.PanTool,
                                contentDescription = "Toggle Mock Simulator",
                                tint = StatusAmber,
                                modifier = Modifier.size(15.dp),
                            )
                            Text(
                                text = "Simulator",
                                color = TextPrimary,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Medium,
                            )
                            Icon(
                                imageVector = if (isSimulatorExpanded) {
                                    Icons.Rounded.ExpandLess
                                } else {
                                    Icons.Rounded.ExpandMore
                                },
                                contentDescription = null,
                                tint = TextSecondary,
                                modifier = Modifier.size(16.dp),
                            )
                        }
                    }
                }
            }

            // Collapsible Mock Hand Simulator bar (shown in Mock mode).
            AnimatedVisibility(visible = uiState.useMockHands && isSimulatorExpanded) {
                Column(
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    // Row of 8 finger pinch triggers.
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        MockHandInputController.VISUAL_FINGER_ORDER.forEachIndexed { idx, slot ->
                            val ch = uiState.predictionState.fingerLetters[slot]?.uppercaseChar() ?: '·'
                            val active = uiState.gestureUiState.activePinch == slot
                            Surface(
                                shape = RoundedCornerShape(12.dp),
                                color = if (active) Color(0xCC664308) else Color(0x9916223A),
                                border = BorderStroke(
                                    1.dp,
                                    if (active) PinchGoldBright else Color(0x447DD3FC),
                                ),
                                modifier = Modifier.clickable { onFingerClick(slot) },
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                                ) {
                                    Text(
                                        text = "${idx + 1}:${slot.shortTag()}",
                                        fontSize = 10.sp,
                                        color = TextSecondary,
                                    )
                                    Text(
                                        text = ch.toString(),
                                        fontSize = 14.sp,
                                        fontWeight = FontWeight.Bold,
                                        color = if (active) PinchGoldBright else ElectricCyan,
                                    )
                                }
                            }
                        }
                    }

                    // Row of gesture triggers (Thumb Tap, R-Index Flick Space, L-Index Flick Backspace, Reset).
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        SimulatorActionChip(
                            label = "Thumb Tap (Complete)",
                            icon = Icons.Rounded.TouchApp,
                            accent = PinchGold,
                            onClick = onSimulateThumbTap,
                        )
                        SimulatorActionChip(
                            label = "R-Index Flick (Space)",
                            icon = Icons.Rounded.SpaceBar,
                            accent = ElectricCyan,
                            onClick = onSimulateRightIndexFlick,
                        )
                        SimulatorActionChip(
                            label = "L-Index Flick (Backspace)",
                            icon = Icons.Rounded.DeleteOutline,
                            accent = SoftViolet,
                            onClick = onSimulateLeftIndexFlick,
                        )
                        SimulatorActionChip(
                            label = "Reset Pose",
                            icon = Icons.Rounded.Refresh,
                            accent = TextSecondary,
                            onClick = onResetMockPose,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun SimulatorActionChip(
    label: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    accent: Color,
    onClick: () -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = Color(0xAA17243D),
        border = BorderStroke(1.dp, accent.copy(alpha = 0.5f)),
        modifier = Modifier.clickable(onClick = onClick),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 11.dp, vertical = 7.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Icon(
                imageVector = icon,
                contentDescription = label,
                tint = accent,
                modifier = Modifier.size(15.dp),
            )
            Text(
                text = label,
                color = TextPrimary,
                fontSize = 12.sp,
                fontWeight = FontWeight.Medium,
            )
        }
    }
}

@Composable
private fun FallbackQwertyCard(
    onCharSelected: (Char) -> Unit,
    onSpace: () -> Unit,
    onBackspace: () -> Unit,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(26.dp),
        color = Color(0xF0101A2F),
        border = BorderStroke(1.5.dp, ElectricCyan.copy(alpha = 0.6f)),
        shadowElevation = 18.dp,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column {
                    Text(
                        text = "QWERTY FALLBACK",
                        color = ElectricCyan,
                        fontWeight = FontWeight.Bold,
                        fontSize = 13.sp,
                        letterSpacing = 1.2.sp,
                    )
                    Text(
                        text = "Tap any letter to insert & return to 8-finger mode",
                        color = TextSecondary,
                        fontSize = 11.sp,
                    )
                }
                IconButton(onClick = onClose) {
                    Icon(
                        imageVector = Icons.Rounded.Close,
                        contentDescription = "Close QWERTY",
                        tint = TextPrimary,
                    )
                }
            }

            QwertyRows.forEach { row ->
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
                ) {
                    row.forEach { ch ->
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = Color(0xCC1B2B4B),
                            border = BorderStroke(1.dp, Color(0x4480D8FF)),
                            modifier = Modifier
                                .weight(1f, fill = false)
                                .widthIn(min = 32.dp, max = 56.dp)
                                .height(44.dp)
                                .clickable { onCharSelected(ch) },
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Text(
                                    text = ch.uppercaseChar().toString(),
                                    color = TextPrimary,
                                    fontWeight = FontWeight.SemiBold,
                                    fontSize = 16.sp,
                                )
                            }
                        }
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.CenterHorizontally),
            ) {
                OutlinedButton(
                    onClick = onSpace,
                    border = BorderStroke(1.dp, GlassBorder),
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = TextPrimary),
                    modifier = Modifier
                        .width(180.dp)
                        .height(38.dp),
                ) {
                    Text("Space", fontSize = 13.sp)
                }
                OutlinedButton(
                    onClick = onBackspace,
                    border = BorderStroke(1.dp, SoftViolet.copy(alpha = 0.6f)),
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = TextPrimary),
                    modifier = Modifier.height(38.dp),
                ) {
                    Text("Backspace", fontSize = 13.sp)
                }
            }
        }
    }
}

private fun BothHandsFrame?.fingertipPosition(slot: FingerSlot): Vec3? {
    if (this == null) return null
    val hand = when (slot.hand) {
        HandSide.LEFT -> left
        HandSide.RIGHT -> right
    }
    return hand?.fingerTips?.get(slot.finger)
}

/**
 * Projects a 3D OpenXR fingertip coordinate (meters relative to head) into normalized `[0, 1]`
 * coordinates inside the spatial fingertip HUD stage.
 */
private fun projectTipToNormalized(pos: Vec3, liftAboveTip: Boolean): Offset {
    val normX = ((pos.x + 0.28f) / 0.56f).coerceIn(0.07f, 0.93f)
    val baseNormY = ((-0.05f - pos.y) / 0.22f).coerceIn(0.14f, 0.80f)
    val liftedY = if (liftAboveTip) (baseNormY - 0.06f).coerceIn(0.13f, 0.68f) else baseNormY
    return Offset(normX, liftedY)
}

private fun depthToScale(zMeters: Float): Float {
    // Closer hands (less negative z) scale slightly larger for subtle 3D parallax feedback.
    val normalizedDepth = ((-0.42f - zMeters) * 0.6f)
    return (1.0f - normalizedDepth).coerceIn(0.88f, 1.12f)
}

private fun fallbackNormalizedFingerPos(slot: FingerSlot): Offset = when (slot.hand) {
    HandSide.LEFT -> when (slot.finger) {
        Finger.PINKY -> Offset(0.11f, 0.42f)
        Finger.RING -> Offset(0.20f, 0.30f)
        Finger.MIDDLE -> Offset(0.29f, 0.24f)
        Finger.INDEX -> Offset(0.38f, 0.33f)
    }
    HandSide.RIGHT -> when (slot.finger) {
        Finger.INDEX -> Offset(0.62f, 0.33f)
        Finger.MIDDLE -> Offset(0.71f, 0.24f)
        Finger.RING -> Offset(0.80f, 0.30f)
        Finger.PINKY -> Offset(0.89f, 0.42f)
    }
}

private fun FingerSlot.shortTag(): String {
    val side = if (hand == HandSide.LEFT) "L" else "R"
    val fingerName = when (finger) {
        Finger.INDEX -> "Idx"
        Finger.MIDDLE -> "Mid"
        Finger.RING -> "Rng"
        Finger.PINKY -> "Pnk"
    }
    return "$side-$fingerName"
}
