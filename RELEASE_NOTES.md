## Jarvis 1.0.2 — two new models

New in **Settings → Language model** (one-time download each, then fully offline):

| Model | Download | RAM | License |
| --- | --- | --- | --- |
| **Qwen3.5 0.8B** Q4_K_M | 533 MB | ~0.7 GB | Apache-2.0 |
| **LFM2.5 1.2B Thinking** Q4_K_M (Liquid AI) | 731 MB | ~0.9 GB | LFM Open License v1.0 (free weights, not OSI open source) |

- Jarvis now reads each model's architecture and chat template and adapts its prompts.
  Thinking is skipped for quick spoken answers; turn on **"Let thinking models reason"** in
  Settings to allow it (slower; the reasoning is never spoken).
- Both new models are *hybrid* (recurrent + attention). Jarvis snapshots their state after the
  system prompt, so every command after the first only processes your new words
  (on the test emulator: 20–41 s → about 1–1.6 s).
- Every build is tested on an Android 16 emulator with Qwen3 0.6B, Qwen3.5 0.8B and LFM2.5 1.2B
  Thinking: launch, wake-word service, a tool command and a chat reply for each.

**Install:** download **Jarvis.apk** below and install it over your current version (settings and
downloaded models are kept).

Includes the 1.0.1 crash fix (wake-word model) and on-device crash reports.
