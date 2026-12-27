# TapTypeXR

> **Project Status — Development Paused (Android XR Platform Limitations)**
>
> **TapTypeXR** was built to be a system-wide, hands-free 8-finger predictive spatial keyboard where the top 8 predicted letters float in 3D directly above your fingertips everywhere you type.
>
> While the **3D finger-floating letters, calibrated pinch gestures, and sub-2 ms neural prediction engine work inside TapTypeXR's own Full Space activity** (`MainActivity`), **development is currently paused** because Android XR (as of SDK `1.0.x`) enforces two OS-level restrictions that prevent any third-party keyboard (`InputMethodService`) from running this experience system-wide across other apps:
>
> 1. **No Cross-App 3D Spatial UI:** Android XR restricts 3D spatialization (`SceneCore`, `PanelEntity`, `Subspace`, `ActivitySpace`) strictly to the single foreground **Full Space `Activity`**. In `androidx.xr.runtime`, `SceneRuntime` is only attached to `Activity` contexts—a third-party `InputMethodService` cannot render 3D floating letter badges over other apps in Home Space or Full Space.
> 2. **Compositor Pauses Background Hand Tracking:** Although an `InputMethodService` can initialize a perception-only `OpenXrRuntime` session (`HandTrackingMode.BOTH`), the Android XR compositor holds `Hand.left` / `Hand.right` in `TrackingState.PAUSED` whenever another app holds foreground XR focus, blocking live skeletal hand-joint tracking outside TapTypeXR's own activity.
>
> Development may resume if Google introduces a public **Spatial IME / Home Space hand-tracking API** in a future Android XR release, or if the project pivots to a drop-in Full Space XR SDK or Bluetooth HID keyboard mode.

---

## Overview

**TapTypeXR** is an Android XR **8-Finger Dynamic Predictive Spatial Keyboard** built in Kotlin with Jetpack Compose for XR (`androidx.xr.compose`), Jetpack SceneCore (`androidx.xr.scenecore`), ARCore for Jetpack XR hand tracking (`androidx.xr.arcore.Hand`), and an offline sub-2 ms hybrid neural + Kneser-Ney prediction engine (ONNX Runtime + pure-Kotlin `domain/`).

It includes:
- A **standalone Full Space Android XR app** (`MainActivity`) with passthrough, 9 supersampled transparent 3D `PanelEntity` overlays floating directly above your tracked fingertips and between your thumbs, and hands-free pinch typing without pointing.
- A **dedicated Settings screen** (`SettingsActivity`) for granting `HAND_TRACKING` / `HEAD_TRACKING` permissions, enabling and selecting the system IME, and tuning pinch sensitivity and dominant hand.
- A **system-wide Android `InputMethodService`** (`PredictiveFingerInputMethodService`) with perception-only hand-tracking support and graceful 2D fallback when the XR compositor pauses background hand tracking.

---

## Future Plans & Roadmap

If Android XR opens third-party spatial IME / cross-app hand-tracking APIs (or if development resumes for Full Space / SDK targets), the planned next milestones are:

- **Gesture-Triggered Second Prediction Page (Next 8 Likely Letters):** Add a quick, ergonomic hand gesture to flip to a second 8-letter pane displaying the next 8 most probable characters (#9–#16) directly above your fingertips—so users rarely, if ever, need to open the full QWERTY fallback keyboard.
- **Native Numbers & Symbols Support:** Integrate dedicated numeric, punctuation, and symbol layers directly into the hands-free 8-finger gesture workflow instead of relying on a separate flat panel.
- **Improved Predictions:** Further strengthen context-aware prediction accuracy—particularly start-of-word predictions, casual/conversational phrasing, and personalized on-device adaptation—while keeping inference well within XR frame-budget latency (< 2 ms P99).

---

## Key Features

- **Dynamic Center-Out 8-Finger Mapping:** After every keystroke, the top 8 predicted next letters map outward from the strongest fingers (`RIGHT/INDEX` #1, `LEFT/INDEX` #2, `RIGHT/MIDDLE` #3, `LEFT/MIDDLE` #4, `RIGHT/RING` #5, `LEFT/RING` #6, `RIGHT/PINKY` #7, `LEFT/PINKY` #8), with automatic left-hand mirroring in Settings.
- **3D Fingertip-Anchored Floating Badges (`SpatialFingerBadgeOverlay`):**
  - Renders 8 non-interactive, gaze-invisible (`SpatialPointerIcon.NONE`) frosted-glass letter badges `+3.2 cm` above each tracked fingertip in `ActivitySpace` and 1 warm amber word-completion pill `+2.8 cm` above the thumb midpoint, billboarded toward the user's head pose over live passthrough.
- **Calibrated Skeletal Hand Gestures (`PinchGestureStateMachine`):**
  - **Fingertip Pinch & Release** (calibrated `2.6 cm` start / `3.8 cm` release default, adjustable `1.8–3.6 cm` in Settings, `25 ms` debounce, `140 ms` optical occlusion grace, locked character on pinch start, closed-fist rejection, and two-handed rollover) → inserts the letter floating above that finger.
  - **Thumb-to-Thumb Tap** (`3.0 cm` start / `4.5 cm` release) → commits `#1` predicted word completion + space (suppressing accidental fingertip pinches).
  - **Index Pinch + Flick Down** (`>= 4.5 cm` along world gravity-up) → Right Index = `Space`, Left Index = `Backspace`.
  - **Compact `ABC` / `123` Fallback:** Optional floating fallback panel that auto-closes immediately after committing a rare character.
- **Offline Sub-2 ms Hybrid Prediction Engine (`domain/prediction/`):**
  - **100% Pure Kotlin / JVM `domain/`** (zero `android.*` or `androidx.*` imports) so all gesture and prediction tests run directly on the JVM.
  - **Active Production Engine (`PythiaKvHybridEngine`):** 4.22 MB INT8 pretrained 300B-token `Pythia-14m` (`L=6, H=128, A=4`) with cased rotated-KV zero-copy direct-buffer caching, fused with a 35k-word Interpolated Kneser-Ney Trie (90k bigrams, 70k trigrams, 18k first-char priors, char 5-gram OOV backoff, and bounded 256-word Bayesian in-session adaptive cache).
  - **Optional Ensemble Engine (`PythiaGruEnsembleEngine`):** Combines `Pythia-14m` + a 4.53 MB INT8 GPT-2-distilled Stateful `T=1` 2-Layer Residual GRU (`H=448`) + apostrophe-less contraction BPE expansion.
  - Runs off the main thread (`Dispatchers.Default`) with background `warmUp()` on initialization.

---

## Benchmark Summary (Blind 10,459-Word Multi-Domain Holdout)

Evaluated across unseen public test splits (`dialogsum` Casual Chat, `aeslc` Workplace Emails, `bbc-news` General Prose) with zero training/tuning overlap (see [docs/overnight_summary.md](docs/overnight_summary.md)):

| Engine | Overall Top-8 | Start-of-Word | Mid-Word | Word Completion % | Keystroke Savings (KSR) | Effective Fallback / 100w | P99 Latency (JVM) | Neural Size |
| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| **Pythia-14m KV (Active Default)** | **92.75%** | **74.52%** (Chat: **77.41%**) | **98.19%** | **77.10%** | **31.72%** | 31.37 | **1.476 ms** | **4.5 MB** |
| **Pythia-14m + GRU Ensemble** | **92.89%** | **74.99%** (Chat: **77.99%**) | **98.22%** | **78.02%** | **32.31%** | **30.82%** | **1.792 ms** | 9.2 MB |

---

## Project Structure

```text
app/src/main/java/com/xrkeyboard/
├── MainActivity.kt                              # Full Space Android XR launcher & 3D overlay host
├── SettingsActivity.kt                          # Permissions, IME activation, sensitivity & hand dominance
├── domain/                                      # 100% pure Kotlin/JVM (zero Android imports)
│   ├── model/KeyboardModels.kt                  # Shared contracts (HandPose, KeyAction, PredictionState)
│   ├── gesture/PinchGestureStateMachine.kt      # Calibrated pinch, thumb-tap, index flick-down FSM
│   └── prediction/
│       ├── PredictionEngine.kt                  # Pure-Kotlin prediction engine interface
│       ├── TrieBigramEngine.kt                  # 35k KN Trie + Char 5-gram + Bayesian Session Cache
│       ├── PythiaKvHybridEngine.kt              # Active rotated-KV INT8 Pythia-14m hybrid engine
│       ├── StatefulGruHybridEngine.kt           # Stateful T=1 2L-GRU hybrid fallback engine
│       └── PythiaGruEnsembleEngine.kt           # Dual-architecture Pythia + GRU ensemble
├── xr/
│   ├── HandTrackingRepository.kt                # ARCore Session (HandTrackingMode.BOTH + HEAD_TRACKING fallback)
│   ├── SpatialFingerBadgeOverlay.kt             # SceneCore 3D PanelEntity fingertip badges & thumb pill
│   └── MockHandInputController.kt               # Emulator/debug hand gesture simulator
├── ui/
│   ├── TapTypePreferences.kt                    # SharedPreferences for pinch sensitivity & dominant hand
│   ├── KeyboardViewModel.kt                     # Async model loading, Dispatchers.Default inference, state
│   └── SpatialKeyboardScreen.kt                 # Jetpack Compose for XR HUD + 2D sandbox fallback
└── ime/
    ├── ImeKeyActionHandler.kt                   # Pure InputConnection text & completion handler
    └── PredictiveFingerInputMethodService.kt    # System-wide Android IME with graceful 2D fallback
```

---

## Building & Testing

```bash
# Run all JVM unit tests & Jetpack XR fake-runtime tests
./gradlew :app:testDebugUnitTest --tests "com.xrkeyboard.domain.gesture.*" --tests "com.xrkeyboard.domain.prediction.*" --tests "com.xrkeyboard.ime.*" --tests "com.xrkeyboard.xr.*"

# Run the blind 10,000-word A/B holdout comparison
./gradlew testDebugUnitTest --tests "*HoldoutValidationTest" --max-workers=1

# Build debug APK
./gradlew assembleDebug

# Build arm64-v8a release APK (debug-signed for sideloading)
./gradlew assembleRelease -PtargetAbi=arm64-v8a -x lintVitalAnalyzeRelease -x lintVitalRelease
```
