# TipTapType

**TipTapType** is an Android XR **8-Finger Dynamic Predictive Spatial Keyboard** built in Kotlin with Jetpack Compose for XR (`androidx.xr.compose`), ARCore for Jetpack XR hand tracking (`androidx.xr.arcore.Hand`), and an offline sub-2ms hybrid neural + Kneser-Ney prediction engine (ONNX Runtime + pure-Kotlin `domain/`).

It ships both a **standalone Full Space Android XR sandbox** (`MainActivity`) and a **system-wide Android `InputMethodService`** (`PredictiveFingerInputMethodService`) with graceful 2D fallback when XR hand tracking is unavailable.

---

## Key Features

- **Dynamic Center-Out 8-Finger Mapping:** After every keystroke, the top 8 predicted next letters map outward from the strongest fingers (`RIGHT/INDEX` #1, `LEFT/INDEX` #2, `RIGHT/MIDDLE` #3, `LEFT/MIDDLE` #4, `RIGHT/RING` #5, `LEFT/RING` #6, `RIGHT/PINKY` #7, `LEFT/PINKY` #8).
- **Spatial Hand Gestures (`PinchGestureStateMachine`):**
  - **Fingertip Pinch & Release** (`2.0 cm` start / `3.0 cm` release hysteresis) → inserts the letter on that finger.
  - **Thumb-to-Thumb Tap** (`2.2 cm` start / `3.5 cm` release) → commits `#1` predicted word completion + space (suppressing accidental fingertip pinches).
  - **Index Pinch + Flick Down** (`> 2.5 cm` relative to `headUp`) → Right Index = `Space`, Left Index = `Backspace`.
  - **Compact `ABC` QWERTY Fallback:** One tap opens a floating 26-key fallback panel that auto-closes immediately after committing a rare character.
- **Offline Sub-2ms Hybrid Prediction Engine (`domain/prediction/`):**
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
| **Pythia-14m + GRU Ensemble** | **92.89%** | **74.99%** (Chat: **77.99%**) | **98.22%** | **78.02%** | **32.31%** | **30.82** | **1.792 ms** | 9.2 MB |

---

## Project Structure

```text
app/src/main/java/com/xrkeyboard/
├── MainActivity.kt                              # Full Space Android XR launcher & simulator
├── domain/                                      # 100% pure Kotlin/JVM (zero Android imports)
│   ├── model/KeyboardModels.kt                  # Shared contracts (HandPose, KeyAction, PredictionState)
│   ├── gesture/PinchGestureStateMachine.kt      # Hysteresis pinch, thumb-tap, index flick-down FSM
│   └── prediction/
│       ├── PredictionEngine.kt                  # Pure-Kotlin prediction engine interface
│       ├── TrieBigramEngine.kt                  # 35k KN Trie + Char 5-gram + Bayesian Session Cache
│       ├── PythiaKvHybridEngine.kt              # Active rotated-KV INT8 Pythia-14m hybrid engine
│       ├── StatefulGruHybridEngine.kt           # Stateful T=1 2L-GRU hybrid fallback engine
│       └── PythiaGruEnsembleEngine.kt           # Dual-architecture Pythia + GRU ensemble
├── xr/
│   ├── HandTrackingRepository.kt                # ARCore for Jetpack XR Session (HandTrackingMode.BOTH)
│   └── MockHandInputController.kt               # Emulator/debug hand gesture simulator
├── ui/
│   ├── KeyboardViewModel.kt                     # Async model loading, Dispatchers.Default inference, state
│   └── SpatialKeyboardScreen.kt                 # Jetpack Compose for XR SpatialPanel + 8 finger badges
└── ime/
    ├── ImeKeyActionHandler.kt                   # Pure InputConnection text & completion handler
    └── PredictiveFingerInputMethodService.kt    # System-wide Android IME with graceful 2D fallback
```

---

## Building & Testing

```bash
# Run all JVM unit tests & 5,000-word benchmark
./gradlew test --max-workers=1

# Run the blind 10,000-word A/B holdout comparison
./gradlew testDebugUnitTest --tests "*HoldoutValidationTest" --max-workers=1

# Build debug APK
./gradlew assembleDebug
```
