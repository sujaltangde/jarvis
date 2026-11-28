## Jarvis 1.0.1 — crash fix

**Fixes the crash right after setup** ("Jarvis closed because this app has a bug").
The bundled wake-word model (sherpa-onnx "-mobile" export) aborted on the first chunk of
microphone audio. Jarvis now ships the regular model that sherpa-onnx's own Android app uses.

Also new:
- If Jarvis ever crashes, the next launch shows a **Copy report** dialog (stays on your phone).
  A crash caused by the wake word switches it off automatically so the app still opens.
- Every build is now tested on an Android 16 emulator: app launch, wake-word service,
  a tool command and a chat reply with the real Qwen3 model.

**Install:** download **Jarvis.apk** below and install it over the old version (no uninstall needed).

---

### What Jarvis is
- **Qwen3 0.6B (Q4_K_M)** on-device via llama.cpp (CPU, 4 threads, arm64, dotprod); downloaded once,
  or import any `.gguf` (Qwen3 1.7B selectable).
- **"Hey Jarvis"** wake word (sherpa-onnx keyword spotting) in a microphone foreground service,
  floating orb, **"stop"** barge-in.
- Offline speech recognition (Android SpeechRecognizer, English India) and Android text-to-speech.
- Tools: apps, alarms, timers, calls and SMS drafts (always confirmed, never auto-sent),
  flashlight / Wi-Fi / Bluetooth / Do Not Disturb, media, notifications, battery, time — plus chat.
- APK ~33 MB, arm64-v8a, 16 KB page aligned. No analytics, accounts or API keys.
