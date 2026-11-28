# Jarvis — offline voice assistant for Android

A lightweight, fully offline voice assistant that runs a small LLM (Qwen3 0.6B) on the phone's CPU
with [llama.cpp](https://github.com/ggml-org/llama.cpp).

**Status:** work in progress (phase 1 — llama.cpp JNI, typed text → model → reply).

Everything is compiled in GitHub Actions; no local Android Studio, Gradle or NDK is needed.
