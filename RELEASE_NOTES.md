## Jarvis 1.0 — fully offline voice assistant

**Install on your phone:** download **Jarvis.apk** below, open it, allow "Install unknown apps" for your
browser, then follow the in-app setup checklist. Full guide: see the README.

### What's inside
- **Qwen3 0.6B (Q4_K_M)** running on-device with llama.cpp (CPU, 4 threads, arm64, dotprod).
  The model (397 MB) downloads once on first run, or import any `.gguf` (Qwen3 1.7B selectable).
- **"Hey Jarvis"** wake word (sherpa-onnx keyword spotting) in a microphone foreground service,
  with a floating orb and **"stop"** barge-in.
- Offline speech recognition (Android SpeechRecognizer, English India, prefer offline) and
  Android text-to-speech, streamed sentence by sentence.
- Tools: open apps, alarms, timers, calls and SMS drafts (always confirmed, never auto-sent),
  flashlight / Wi-Fi panel / Bluetooth / Do Not Disturb, media controls, notification summary,
  battery, time and date — plus free chat.
- GBNF grammar = always-valid tool JSON; retry once, then "Sorry, say that again?".
- Samsung-aware setup screen (permissions, notification access, overlay, battery optimization,
  Sleeping / Deep sleeping apps).

### Details
- APK ~33 MB, arm64-v8a only, native libraries 16 KB page aligned, minSdk 29, targetSdk 36.
- Signed with a debug-style key for personal sideloading.
- No analytics, accounts or API keys. Internet is used only for the one-time model download.
