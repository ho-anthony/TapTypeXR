# 8-Finger Dynamic Predictive Spatial Keyboard — 5,000-Word Benchmark Report

- **Corpus:** `src/test/resources/benchmark_5000_words.txt` (**5528** words, **28899** characters)
- **Domain Breakdown:** CASUAL_CHAT: 2441 words, GENERAL_PROSE: 1539 words, WORKPLACE_EMAILS: 1548 words

## Iteration History

| Iteration | Upgrade Summary | Overall Top-8 | Start-of-Word | Mid-Word | Center-Scan (#1/#2) | OOV | Word Comp % | KSR % | P99 Latency |
| --- | --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| Iter 0 (Baseline) | 5k unigrams + 1.8k bigrams TrieBigramEngine | 85.25% | 61.83% | 90.79% | 57.67% | 22.30% | 55.48% | 20.74% | 0.060 ms |
| Iter 1 | 30k wordfreq + 60k KN bigrams + 45k KN trigrams + <bos>/first-char priors | 90.69% | 64.87% | 96.80% | 66.44% | 2.88% | 71.09% | 27.08% | 0.216 ms |
| Iter 2 | 35k vocab + Norvig Web 1T + balanced NLTK + char 5-gram backoff + causal session cache | 91.76% | 66.34% | 97.78% | 69.01% | 2.13% | 73.23% | 30.24% | 0.800 ms |
| Iter 3 (Hybrid ONNX) | 2.18 MB INT8 2L-H128 causal bert-tiny ONNX + 35k KN Trie + Char 5-gram + 256-word Session Cache | 92.12% | 68.05% | 97.82% | 69.87% | 2.13% | 74.11% | 31.03% | 1.166 ms |
| Iter 4 (Distilled 4L ONNX) | 3.17 MB INT8 4L-H128 distilgpt2-distilled multi-sentence [SEP] ONNX + Bayesian Session Cache + 35k KN Trie | 92.26% | 68.42% | 97.89% | 69.77% | 2.13% | 74.73% | 31.49% | 1.624 ms |
| Iter 5 (Stateful 2L-GRU Ep1) | 4.53 MB INT8 Stateful T=1 2L-GRU H=448 (4.2M modern tokens, Ep1) + Modern KN Trie + Bayesian Cache | 92.28% | 68.92% | 97.81% | 69.58% | 2.13% | 75.29% | 31.78% | 1.262 ms |
| Iter 6 (Stateful 2L-GRU Ep2) | 4.53 MB INT8 Stateful T=1 2L-GRU H=448 (8.7M modern tokens, Ep2, neuralW=0.78) + Modern KN Trie + Bayesian Cache | 92.31% | 69.12% | 97.80% | 69.83% | 2.13% | 75.56% | 32.04% | 1.029 ms |
| Iter 7 (GPT-2 Distilled 2L-GRU) | 4.53 MB INT8 Stateful T=1 2L-GRU H=448 + GPT-2 (124M) dual-head KL distillation + Modern KN Trie + Bayesian Cache | 92.34% | 69.18% | 97.81% | 69.79% | 2.13% | 75.33% | 31.76% | 0.909 ms |
| Iter 8 (GRU+Trf Ensemble) | GPT-2-distilled Stateful 2L-GRU (4.53MB) + Modern 2L-H128 bert-tiny Trf (2.25MB) + 35k KN Trie + Bayesian Cache | 92.39% | 69.36% | 97.83% | 70.03% | 2.13% | 75.60% | 32.01% | 1.546 ms |
| Iter 9 (Pythia-14m KV Baseline) | 4.22 MB INT8 Pythia-14m (300B-token pretrained, cased rotated-KV, 3072 word head->26, direct-buffer ORT) + 35k KN Trie + Bayesian Cache | 92.73% | 70.31% | 98.03% | 70.97% | 2.13% | 77.30% | 33.79% | 1.449 ms |

## Pass A — Pure Character-by-Character (Raw Predictor Stress Test)

| Metric | Value | Gate |
| --- | ---: | --- |
| Total Words Evaluated | 5528 | >= 5,000 |
| Total Characters Evaluated | 28899 | — |
| Out-of-Vocabulary (OOV) Words | 118 (2.13%) | — |
| **Overall Top-8 Success Rate** | **92.73%** (26797 / 28899) | >= 88.0% |
| Failure / Fallback Rate | 7.27% (2102 misses) | — |
| Center-Scan Hit Rate (R-Idx #1 + L-Idx #2) | 70.97% (20510 / 28899) | — |
| **Start-of-Word Top-8 Success Rate** | **70.31%** (3887 / 5528) | >= 70.0% |
| **Mid-Word Top-8 Success Rate** | **98.03%** (22910 / 23371) | >= 92.0% |
| Average `predict()` Latency | 0.227 ms | — |
| P95 `predict()` Latency | 1.157 ms | — |
| **P99 `predict()` Latency** | **1.449 ms** | < 2.0 ms (JVM) / < 5.0 ms (XR) |

### Pass A Breakdown by Domain

| Domain | Words | Chars | Overall Top-8 | Start-of-Word | Mid-Word |
| --- | ---: | ---: | ---: | ---: | ---: |
| CASUAL_CHAT | 2441 | 11035 | 93.06% | 74.40% | 98.36% |
| GENERAL_PROSE | 1539 | 9260 | 92.33% | 65.56% | 97.67% |
| WORKPLACE_EMAILS | 1548 | 8604 | 92.72% | 68.60% | 98.02% |

## Pass B — Realistic Typing (With Thumb-to-Thumb Word Completion)

| Metric | Value | Gate |
| --- | ---: | --- |
| Predictive Word Completions Used | 4273 / 5528 | Reported |
| **Word Completion Rate** | **77.30%** | Reported |
| Completed at 0 letters (Next-Word) | 750 (13.57%) | — |
| Completed at 1 letter | 909 (16.44%) | — |
| Completed at 2 letters | 675 (12.21%) | — |
| Completed at 3+ letters | 1939 (35.08%) | — |
| Average Characters Typed Before Completion | 2.53 chars | — |
| Baseline Gestures (Chars + Spaces) | 34427 | — |
| Actual Gestures Used | 22794 | — |
| Total Pinches Saved | 11633 | — |
| **Keystroke Savings Rate (KSR)** | **33.79%** | >= 25.0% |
| Effective `ABC` Fallback Opens | 2091 (37.83 per 100 words) | — |
| Average Pinches per Word | 4.12 | — |

## Top 15 Most Frequently Missed Cases (Pass A)

| Rank | Context + Prefix -> Expected Char | Miss Count |
| ---: | --- | ---: |
| 1 | `prev=<BOS> | prefix="" -> 'l'` | 17 |
| 2 | `prev=the | prefix="" -> 'd'` | 14 |
| 3 | `prev=<BOS> | prefix="" -> 'e'` | 13 |
| 4 | `prefix="a" -> 'u'` | 12 |
| 5 | `prev=<BOS> | prefix="" -> 'd'` | 12 |
| 6 | `prefix="s" -> 'c'` | 10 |
| 7 | `prev=<BOS> | prefix="" -> 'p'` | 10 |
| 8 | `prev=the | prefix="" -> 'a'` | 10 |
| 9 | `prev=the | prefix="" -> 'r'` | 10 |
| 10 | `prefix="s" -> 'l'` | 9 |
| 11 | `prev=the | prefix="" -> 'l'` | 9 |
| 12 | `prefix="a" -> 'g'` | 8 |
| 13 | `prefix="s" -> 'w'` | 8 |
| 14 | `prev=and | prefix="" -> 'r'` | 8 |
| 15 | `prev=the | prefix="" -> 'h'` | 8 |
