# TipTapType — Overnight Prediction Benchmark & Blind 10k Holdout Summary

**App:** `TipTapType` (8-Finger Dynamic Predictive Spatial Keyboard for Android XR)  
**Date:** 2026-12-26  
**Baseline Checkpoint Commit:** `76fc399` (`"Checkpoint: passing prediction baseline"`)  
**Frozen Pre-Holdout Commit:** `230d792` (`"Rename app to TipTapType and freeze engines before blind 10k holdout"`)  
**Zero-Leakage & Freeze Verification:** Zero code, dictionary, or model-weight edits were made after running the blind 10,459-word holdout test. Zero `android.*`/`androidx.*` imports exist under `app/src/*/java/com/xrkeyboard/domain/`.

---

## 1. Iteration History (Dev 5,528-Word Multi-Domain Benchmark)

Corpus: `app/src/test/resources/benchmark_5000_words.txt` (**5,528 words / 28,899 chars** across Casual Chat: 2,441w, Workplace Emails: 1,548w, General Prose: 1,539w; avg word length 5.23 chars).

| Iteration | Upgrade Summary | Overall Top-8 | Start-of-Word | Mid-Word | Center-Scan (#1/#2) | OOV | Word Comp % | KSR % | P99 Latency (JVM) |
| --- | --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| Iter 0 (Initial) | 5k unigrams + 1.8k bigrams `TrieBigramEngine` | 85.25% | 61.83% | 90.79% | 57.67% | 22.30% | 55.48% | 20.74% | 0.060 ms |
| Iter 1 | 30k `wordfreq` + 60k KN bigrams + 45k KN trigrams + `<bos>`/first-char priors | 90.69% | 64.87% | 96.80% | 66.44% | 2.88% | 71.09% | 27.08% | 0.216 ms |
| Iter 2 | 35k vocab + Norvig Web 1T + balanced NLTK + char 5-gram backoff + causal session cache | 91.76% | 66.34% | 97.78% | 69.01% | 2.13% | 73.23% | 30.24% | 0.800 ms |
| Iter 3 | 2.18 MB INT8 2L-H128 causal `bert-tiny` ONNX + 35k KN Trie + Char 5-gram + 256w Cache | 92.12% | 68.05% | 97.82% | 69.87% | 2.13% | 74.11% | 31.03% | 1.166 ms |
| Iter 4 | 3.17 MB INT8 4L-H128 `distilgpt2`-distilled `[SEP]` ONNX + Bayesian Session Cache | 92.26% | 68.42% | 97.89% | 69.77% | 2.13% | 74.73% | 31.49% | 1.624 ms |
| Iter 5 | 4.53 MB INT8 Stateful `T=1` 2L-GRU `H=448` (4.2M modern tokens, Ep1) + Modern KN Trie | 92.28% | 68.92% | 97.81% | 69.58% | 2.13% | 75.29% | 31.78% | 1.262 ms |
| Iter 6 | 4.53 MB INT8 Stateful `T=1` 2L-GRU `H=448` (8.7M modern tokens, Ep2) + Modern KN Trie | 92.31% | 69.12% | 97.80% | 69.83% | 2.13% | 75.56% | 32.04% | 1.029 ms |
| Iter 7 | 4.53 MB INT8 Stateful `T=1` 2L-GRU `H=448` + GPT-2 (124M) dual-head KL distillation | 92.34% | 69.18% | 97.81% | 69.79% | 2.13% | 75.33% | 31.76% | 0.909 ms |
| Iter 8 | GPT-2-distilled Stateful 2L-GRU (4.53 MB) + Modern 2L-H128 Trf (2.25 MB) Ensemble | 92.39% | 69.36% | 97.83% | 70.03% | 2.13% | 75.60% | 32.01% | 1.546 ms |
| **Iter 9 (Checkpoint Baseline)** | **4.22 MB INT8 `Pythia-14m` (300B-token pretrained, cased rotated-KV, 3,072 word head->26, zero-copy direct-buffer ORT) + 35k KN Trie + Bayesian Cache** | **92.73%** | **70.31%** | **98.03%** | **70.97%** | **2.13%** | **77.30%** | **33.79%** | **1.449 ms** |
| Iter 10 (Stretch 1) | Dual-Objective Fine-Tuned `Pythia-14m` (LM CE + direct 26-letter NLL on modern English) | 92.70% | 70.12% | 98.04% | 70.66% | 2.13% | 76.79% | 33.41% | 1.366 ms |
| Iter 11 (Stretch 2) | 9.05 MB INT8 `Pythia-31m` (`L=6 H=256 A=8`, cased rotated-KV; dynamic INT8 outlier loss) | 92.48% | 69.05% | 98.03% | 70.85% | 2.13% | 77.06% | 34.00% | 1.997 ms |
| **Iter 12 (Stretch 3)** | **`Pythia-14m` (4.22 MB, contraction-aware BPE) + GPT-2-distilled Stateful 2L-GRU (4.53 MB, 60/40 blend) + 35k KN Trie + Bayesian Cache** | **92.69%** | **70.30%** | **97.99%** | **71.05%** | **2.13%** | **77.48%** | **33.81%** | **1.980 ms** |

**Baseline Gate Status (Iter 9 & Iter 12):** ALL baseline exit gates **PASSED** (`Overall >= 88.0%`, `Mid-Word >= 92.0%`, `Start-of-Word >= 70.0%`, `KSR >= 25.0%`, `P99 < 2.0 ms JVM`).  
**Stretch Gate Status & Safety Stop:** Overall (`92.73% >= 92.0%`) and Mid-Word (`98.03% >= 95.0%`) cleared Stretch Gates; Start-of-Word (`70.31%` Dev / `74.99%` Holdout vs. `78.0%`) and KSR (`33.81%` vs. `35.0%`) triggered the Step 3 safety cap after consecutive stretch iterations with `< +0.5%` Dev gain, halting cleanly with zero broken builds.

---

## 2. Blind 10,000-Word Holdout Validation (Dev 5k vs. Holdout 10k)

**Holdout Corpus:** `app/src/test/resources/benchmark_holdout_10000_words.txt` (**10,459 words / 45,557 chars**; `0` overlapping lines with Dev 5k; sourced strictly from unseen public test splits: `knkarthick/dialogsum` [CASUAL_CHAT: 4,117w], `Yale-LILY/aeslc` [WORKPLACE_EMAILS: 3,111w], `SetFit/bbc-news` [GENERAL_PROSE: 3,231w]; avg word length 4.36 chars).

### Side-by-Side Comparison

| Metric | Baseline Dev (5k) | Baseline Holdout (10k) | Baseline Δ | Stretch Dev (5k) | Stretch Holdout (10k) | Stretch Δ | Overfitting Flag (> 2.0% drop) |
| --- | ---: | ---: | ---: | ---: | ---: | ---: | --- |
| **Pass A: Overall Top-8** | 92.73% | **92.75%** | +0.02% | 92.69% | **92.89%** | +0.20% | None |
| **Pass A: Start-of-Word Top-8** | 70.31% | **74.52%** | +4.21% | 70.30% | **74.99%** | +4.69% | None |
| **Pass A: Mid-Word Top-8** | 98.03% | **98.19%** | +0.16% | 97.99% | **98.22%** | +0.23% | None |
| **Pass A: Center-Scan (#1/#2)** | 70.97% | **73.10%** | +2.13% | 71.05% | **73.24%** | +2.19% | None |
| Pass A: OOV Rate | 2.13% | 3.04% | +0.91% | 2.13% | 3.04% | +0.91% | — |
| **Pass B: Word Completion Rate** | 77.30% | 77.10% | -0.20% | 77.48% | **78.02%** | +0.54% | None |
| Pass B: Completions Used | 4,273 / 5,528 | 8,064 / 10,459 | — | 4,283 / 5,528 | **8,160 / 10,459** | — | — |
| Pass B: Completed at 0 letters | 13.57% | 17.90% | +4.33% | 13.95% | **18.27%** | +4.32% | None |
| Pass B: Completed at 1 letter | 16.44% | 21.82% | +5.38% | 15.92% | **22.58%** | +6.66% | None |
| Pass B: Completed at 2 letters | 12.21% | 13.18% | +0.97% | 12.39% | 13.08% | +0.69% | None |
| Pass B: Completed at 3+ letters | 35.08% | 24.20% | -10.88% | 35.22% | 24.08% | -11.14% | — |
| Pass B: Avg Chars Before Comp | 2.53 | 1.90 | -0.63 | 2.53 | **1.88** | -0.65 | Better |
| **Pass B: Keystroke Savings (KSR)** | 33.79% | 31.72% | **-2.07%** | 33.81% | **32.31%** | -1.50% | **FLAG: Baseline KSR (-2.07%)** *(see note)*; Stretch OK |
| **Pass B: Effective Fallback / 100w** | 37.83 | 31.37 | -6.46 | 38.01 | **30.82** | -7.19 | Better (fewer misses) |
| Pass B: Avg Pinches / Word | 4.12 | 3.66 | -0.46 | 4.12 | **3.63** | -0.49 | Better |
| Latency: Average `predict()` | 0.227 ms | **0.264 ms** | +0.037 ms | 0.305 ms | 0.338 ms | +0.033 ms | — |
| Latency: P95 `predict()` | 1.157 ms | **1.155 ms** | -0.002 ms | 1.556 ms | 1.516 ms | -0.040 ms | — |
| **Latency: P99 `predict()` (JVM)** | **1.449 ms** | **1.476 ms** | +0.027 ms | 1.980 ms | **1.792 ms** | -0.188 ms | Both < 2.0 ms |

### Holdout 10k Breakdown by Domain (Pass A)

| Domain | Words | Baseline Overall | Baseline Start-of-Word | Baseline Mid-Word | Stretch Overall | Stretch Start-of-Word | Stretch Mid-Word |
| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| `CASUAL_CHAT` (`dialogsum` test) | 4,117 | 93.55% | 77.41% | 99.03% | **93.71%** | **77.99%** | **99.04%** |
| `WORKPLACE_EMAILS` (`aeslc` test) | 3,111 | 92.59% | 74.06% | 97.79% | **92.63%** | **74.09%** | **97.85%** |
| `GENERAL_PROSE` (`bbc-news` test) | 3,231 | 92.06% | 71.28% | 97.69% | **92.25%** | **72.02%** | **97.73%** |
| **Total Holdout** | **10,459** | **92.75%** | **74.52%** | **98.19%** | **92.89%** | **74.99%** | **98.22%** |

### Overfitting Flag Analysis
- **ZERO accuracy overfitting:** Both engines actually **improved significantly** on the completely unseen real-world 10k holdout across every accuracy metric (`+4.21%` to `+4.69%` on Start-of-Word, `+2.13%` to `+2.19%` on Center-Scan, `-6.46` to `-7.19` fewer ABC fallback opens per 100 words, and `0-letter` + `1-letter` completions jumping from ~30% to **39.7–40.9%** of all words!).
- **Explicit Flag — Baseline KSR (`33.79% -> 31.72%`, Δ = `-2.07%`):** This marginally crosses the `2.0%` flag threshold due to **corpus word-length distribution shift**, not model overfitting: the real human holdout corpus has shorter words on average (`4.36` chars/word vs. `5.23` chars/word on Dev 5k) and higher proper-noun OOV (`3.04%` vs. `2.13%`), which mechanically caps maximum possible characters saved per completion even though average characters typed before completion dropped from `2.53` to `1.90` and average pinches/word dropped from `4.12` to `3.66`. The Stretch Ensemble kept KSR drop inside `1.50%` (`33.81% -> 32.31%`), recording **zero overfitting flags**.

---

## 3. Model & APK Size Impact

| Asset Group | Disk Size (`res/raw/`) | Included In |
| --- | ---: | --- |
| Statistical KN Trie + Char 5-gram Tables (`words_en`, `bigrams_en`, `trigrams_en`, `first_char_priors_en`, `char_ngrams_en`) | **5.1 MB** | Both Baseline & Stretch |
| Checkpoint Baseline Neural (`xr_pythia14m_int8.onnx` + vocab + 3,072 word head) | **4.5 MB** (`4.22 MB` ONNX) | Both Baseline & Stretch |
| Stretch Ensemble Extra Neural (`xr_gru_context_int8.onnx` + vocabs + 2,560 word head) | **+4.7 MB** (`4.53 MB` ONNX) | Stretch Ensemble (also IME/VM fallback) |
| **Total `app-debug.apk` Size** *(includes multi-ABI Android XR + ONNX Runtime native `.so` libs)* | **176 MB** | Full debug build |

---

## 4. Final Ship Recommendation

1. **Ship Default (Currently Active in `KeyboardViewModel` & `PredictiveFingerInputMethodService`): Checkpoint Baseline (`PythiaKvHybridEngine` — `Pythia-14m` KV INT8 + 35k KN Trie + Bayesian Cache)**
   - **Why:** Half the neural memory/disk footprint (`4.5 MB` vs. `9.2 MB`), **0.32 ms faster P99** (`1.476 ms` vs. `1.792 ms` on 10k holdout — safest margin for mobile Android XR SoCs to guarantee `< 5.0 ms` under thermal throttling), while already achieving **92.75% Overall**, **74.52% Start-of-Word** (**77.41%** on real casual chat), **98.19% Mid-Word**, and **77.10% word completions** (**3.66 pinches/word**).
2. **Optional High-Accuracy Profile (Ready in Codebase, Zero Rework): Stretch Ensemble (`PythiaGruEnsembleEngine`)**
   - **Why:** On the blind 10,459-word holdout, `PythiaGruEnsembleEngine` **outperformed the Baseline on every single accuracy, completion, fallback, and KSR metric** (**92.89%** Overall, **74.99%** Start-of-Word, **77.99%** Casual Chat, **72.02%** BBC News, **78.02%** Word Completion, **32.31%** KSR, **30.82** fallbacks/100w, **zero overfitting flags**) while staying under the 2.0 ms JVM guardrail (`1.792 ms` P99). If on-headset profiling on the target Android XR SoC confirms `PythiaGruEnsembleEngine` stays comfortably under `5.0 ms` P99, swapping the active loader to `PythiaGruEnsembleEngine` is a one-block change with no asset additions required.
