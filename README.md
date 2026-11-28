# Grifi — a fully offline voice assistant for Android

Grifi runs a small language model (**Qwen3 0.6B**, Q4_K_M) **on your phone's CPU** with
[llama.cpp](https://github.com/ggml-org/llama.cpp), listens for **“Hey Grifi”** with
[sherpa-onnx](https://github.com/k2-fsa/sherpa-onnx) keyword spotting, and uses Android's own
offline speech recognition and text-to-speech. No accounts, API keys, analytics or tracking.
The only network access is the one-time model download.

Built for (and tested against the specs of) a **Samsung Galaxy F15 5G** — Dimensity 6100+,
6 GB RAM, Android 16 / One UI — but it works on most arm64 phones with Android 10+.

> Formerly called *Jarvis*. Updating from a Jarvis build keeps your settings and models;
> a saved "hey jarvis" wake phrase is switched to **"hey grifi"** automatically.

**Download:** [latest APK](https://github.com/sujaltangde/jarvis/releases/latest/download/Grifi.apk)
· [all releases](https://github.com/sujaltangde/jarvis/releases)

---

## Install and first-time setup (Samsung Galaxy F15)

1. **Download the APK** on the phone: open
   `https://github.com/sujaltangde/jarvis/releases/latest/download/Grifi.apk` in Chrome or Samsung Internet.
2. **Open the downloaded file** (notification or *My Files → Downloads*). Android asks to allow
   installs from this source: tap **Settings → Allow from this source**, go back, tap **Install**.
   If *Auto Blocker* is on (Settings → Security and privacy → Auto Blocker), turn it off for the install.
   Play Protect may warn about an unknown app: tap **More details → Install anyway**.
3. **Open Grifi.** The **Set up Grifi** checklist appears. Tap each button and come back:
   - **Microphone** → Allow. **Notifications** → Allow. **Contacts and phone** → Allow both.
   - **Notification access** → switch Grifi on. If it says *Restricted setting*: open
     *Settings → Apps → Grifi → ⋮ (top right) → Allow restricted settings*, then try again.
   - **Display over other apps** → switch Grifi on (floating orb + opening apps from the background).
   - **Battery optimization** → *Allow* (Grifi stays running).
   - **Samsung: Sleeping apps** → *Settings → Battery → Background usage limits*: remove Grifi from
     **Sleeping apps** and **Deep sleeping apps**, add it to **Never sleeping apps**. Also
     *Settings → Apps → Grifi → Battery → Unrestricted*.
   - **Language model** → *Download* (397 MB over Wi-Fi; continues in the background).
   - **Offline speech recognition** → make sure the **English (India)** offline speech pack is
     downloaded (Google app → Settings → Voice → Offline speech recognition, or Samsung voice input settings).
4. Tap **Start Grifi**. A silent notification *“Grifi — Say ‘Hey grifi’”* appears with
   **Talk** and **Stop** buttons. When the model download finishes you're ready.
5. Say **“Hey Grifi”**, wait for the beep, then speak a command. The first request after a while
   takes a few seconds longer (“warming up…”) while the model loads.

## What you can say

| Say | What happens |
| --- | --- |
| “Open YouTube”, “launch WhatsApp”, “open the camera” | Opens the best-matching installed app |
| “Set an alarm for 6:30 am”, “wake me up at 7 tomorrow morning” | Sets an alarm in the Clock app |
| “Set a timer for 10 minutes”, “timer for 1 hour and 30 minutes” | Starts a timer |
| “Call Mom”, “call Rahul Sharma” | Finds the contact and asks **“Call Mom on mobile?”** — say *yes* or tap Confirm |
| “Message Rahul I am running late”, “text Priya I'll call you later” | Opens your SMS app pre-filled after you confirm. Grifi **never sends** it |
| “Turn on the torch”, “flashlight off” | Flashlight |
| “Turn on Wi-Fi”, “Bluetooth” | Opens the Wi-Fi panel / Bluetooth settings (Android doesn't let apps flip these directly) |
| “Turn on do not disturb”, “DND off” | Do Not Disturb (needs DND access) |
| “Play”, “pause the music”, “next song”, “previous track” | Media controls for whatever is playing |
| “Read my notifications”, “what did I miss” | Short spoken summary |
| “How much battery is left?” | Battery level and charging state |
| “What time is it?”, “what's the date today?” | Time and date |
| Anything else — “who wrote Hamlet?”, “tell me a joke” | Free conversation (1–2 short sentences) |
| **“Stop”** while Grifi is talking | Cuts it off immediately (barge-in). The wake phrase also interrupts |

You can also tap the **mic button**, tap the **floating orb** (tap = talk / confirm / stop,
long-press = open Grifi, drag = move), use the notification's **Talk** button, or **type** in the box.

## How it works

```
"Hey Grifi" ──▶ sherpa-onnx KWS (always on, 1 thread)
                 │ beep, mic handed over
                 ▼
Android SpeechRecognizer (en-IN, prefer offline) ──▶ text
                 ▼
llama.cpp + Qwen3 0.6B, GBNF grammar ──▶ {"tool":"set_timer","args":{"seconds":600}}
                 ▼
deterministic checks (intent guard, time/duration parsers) ──▶ tool  or  chat
                 ▼
Android TextToSpeech (streams sentence by sentence; "stop" barges in)
```

- **Always-valid JSON**: a GBNF grammar constrains the model's output to exactly one tool call.
  Invalid output → one retry → *“Sorry, say that again?”*. Unclear requests go to chat; a small
  keyword guard stops the model from guessing actions the user never asked for.
- **Speed**: the 1024-token router context keeps its system prompt in the KV cache, so a command only
  evaluates the new words. Chat uses a separate 2048-token context with the last 3 turns.
- **Memory**: the model loads when the wake word fires and unloads after 5 minutes idle.
  Qwen3 0.6B + both contexts stay around 0.8–1.0 GB.
- **Battery**: the wake word pauses below 15 % battery (unless charging) or when the phone is very hot.

## Models

Pick and download models in **Settings → Language model** (one-time download each; everything
runs offline afterwards). Or import any ChatML `.gguf` file.

| Model | Download | RAM while loaded | Notes | License |
| --- | --- | --- | --- | --- |
| **Qwen3 0.6B** Q4_K_M (default) | 397 MB | ~0.8 GB | Fastest | Apache-2.0 |
| **Qwen3.5 0.8B** Q4_K_M | 533 MB | ~0.7 GB | Newer hybrid model, a little smarter | Apache-2.0 |
| **LFM2.5 1.2B Thinking** Q4_K_M (Liquid AI) | 731 MB | ~0.9 GB | Reasoning model | LFM Open License v1.0 (free weights, not OSI open source) |
| Qwen3 1.7B Q4_K_M | 1.1 GB | ~1.6 GB | Smartest, ~3× slower, over the RAM budget | Apache-2.0 |

Grifi reads each model's architecture and chat template and adapts: thinking is switched off for
quick spoken answers (enable **"Let thinking models reason"** in Settings to allow it — slower, and the
reasoning is never spoken). Qwen3.5 and LFM2.5 are *hybrid* models whose state can't be trimmed like a
normal KV cache, so Grifi snapshots the state after the system prompt and restores it for each
request instead of re-reading the prompt.

## Settings

Model file, wake phrase, wake sensitivity, floating orb, TTS voice, speaking speed, CPU threads
(default 4), thinking on/off, and a debug panel with tokens/sec and RAM use.

## Known limitations / troubleshooting

- **“Hey Grifi” doesn't trigger**: check the notification says *Say “Hey grifi”* (not *Paused*).
  Try Settings → Sensitivity → High. Speak at normal volume within ~1 m. Re-check Samsung sleeping apps.
- **Speech recognition says it isn't ready / needs network**: download the offline **English (India)**
  pack (Google app → Settings → Voice → Offline speech recognition). If India English isn't offered,
  Grifi automatically retries with US English. Some Samsung builds default to Samsung's recognizer;
  switching default voice input to *Speech Recognition and Synthesis from Google* usually helps.
- **The 0.6B model is small**: it routes simple commands well but chat answers can be wrong.
  Qwen3 1.7B is smarter but ~3× slower and needs ~1.6 GB RAM (above the 1.2 GB budget).
- **Wi-Fi / Bluetooth** can't be toggled directly by apps on Android 10+; Grifi opens the panel.
- **Notification access “Restricted setting”**: Android 13+ blocks this for sideloaded apps until you
  allow restricted settings in App info (⋮ menu).
- **After a reboot** Android doesn't allow microphone services to start by themselves: open Grifi
  once to start the wake word again.
- **Apps don't open from the background**: grant *Display over other apps* in the setup checklist.
- **Updating**: install the new APK over the old one. If Android says the package conflicts, uninstall
  first (only happens if the signing key changed).

## Building

Everything is built by GitHub Actions (`.github/workflows/android.yml`): JDK 17, Android SDK 36,
NDK r29, llama.cpp `b12823` compiled from source (CMake, `armv8.2-a+dotprod+fp16`, static,
16 KB page aligned), sherpa-onnx `v2.0.3` prebuilt AAR, Gradle with caching and ccache.
Unit tests (JSON/tool parsing, parsers, tokenizer) run on every push. Tags `v*` publish a Release.

To build locally you'd run `scripts/fetch_deps.sh` then `gradle assembleRelease` — not needed.

## Licenses

Grifi code: MIT. llama.cpp: MIT. sherpa-onnx and its KWS model: Apache-2.0.
Models are downloaded at runtime from Hugging Face, never bundled: Qwen3 / Qwen3.5 are Apache-2.0;
LFM2.5 is under Liquid AI's LFM Open License v1.0.
