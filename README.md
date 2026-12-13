<p align="center">
  <img src="assets/hero.webp" alt="Persona Android — Native Kotlin and Jetpack Compose client with OpenGL ES 2.0 Lumina OLED shaders" width="100%">
</p>

<p align="center">
  <img alt="Kotlin + Jetpack Compose" src="https://img.shields.io/badge/Kotlin-Jetpack%20Compose-0b0d14?style=for-the-badge&logo=kotlin&logoColor=a855f7">
  <img alt="OpenGL ES 2.0 Shaders" src="https://img.shields.io/badge/Shaders-OpenGL%20ES%202.0-0b0d14?style=for-the-badge&logoColor=38bdf8">
  <img alt="OLED True Black" src="https://img.shields.io/badge/Theme-OLED%20True%20Black-0b0d14?style=for-the-badge&logoColor=34d399">
</p>

# Persona Android

Native **Kotlin + Jetpack Compose** Android client for Persona, built with the Lumina OLED aesthetic and wired directly to Persona's live HTTP + WebSocket gateway.

## What's Included

- **Auth & Sessions**: Encrypted local storage (`EncryptedSharedPreferences`) for your server URL (for example `https://persona.example.com`) and session cookies (`/api/auth/login`, `/api/auth/check`, `/api/ws-token` → `wss://<host>/ws?token=...`).
- **Lumina Visual Engine**:
  - Real-time **Vitrium Opus fluted-glass prism** ported to **AGSL `RuntimeShader`** (Android 13+) with a smooth multi-band Canvas fallback on Android 8–12.
  - Animated **Chromatic Meniscus Orb** reacting to all 5 live states (`Idle`, `Thinking`, `Tool`, `Streaming`, `Learning`).
  - **OLED True Black** (`#000000`) toggle + standard Lumina Dark (`#15151b`).
- **Chat**:
  - Real-time token streaming (`chat:delta`), collapsible reasoning (`chat:thinking`), active tool badges (`chat:tool`), stop button (`chat:stop`), file/photo attachments, effort level & work/personal profile switcher, full-text chat search, and multi-thread drawer with bookmarks and remote CLI/Desktop session observation (`cli:sessions`) + live tool approval cards.
  - Live **Subagent Dock** showing parallel background tasks, phases, elapsed timers, and logs, plus **Pending Wakeups** banner.
  - Interactive `ask_user` prompt cards and message deletion with memory cleanup confirmation.
  - Native **inline `widget` renderer** for `stats` (with sparklines), `bar`, `donut`, `line`, `timeline`, `table`, interactive Home Assistant `entities` switches, and `confirm` cards, plus Markdown tables and inline images.
  - Android **Share Sheet** target (`ACTION_SEND` for text/links and images).
- **Voice**:
  - Dedicated **Voice tab** (tap the Chromatic Meniscus Orb to speak and receive streamed ElevenLabs TTS via ExoPlayer + authenticated `OkHttpDataSource`).
  - Inline mic dictation button in the chat composer + auto-speak toggle + per-message Speak button.
- **Memory Graph**:
  - Scope switcher (`/api/graphs`), pinch/pan interactive node-edge canvas, searchable list mode, and full node inspector with aspects & attributes (`/api/graph/node/<id>`).

## Build an Installable APK

### Option A: Android Studio (fastest on Windows/macOS)
1. Open this repository in Android Studio (Ladybug or newer, JDK 17).
2. Let Gradle sync, then run **Build → Build Bundle(s) / APK(s) → Build APK(s)** (or hit **Run** directly to a USB/wireless Android device).

### Option B: Command line
```bash
# Requires JDK 17 and Android SDK (platforms;android-35, build-tools;35.0.0)
gradle assembleDebug
# Output APK:
# app/build/outputs/apk/debug/app-debug.apk
```

### Option C: Build the APK right here in Persona
Reply **"install the Android SDK and build the APK"** in a fresh message and Persona will install Temurin JDK 17 + Android SDK 35 + Gradle 8.11.1 into your local Android toolchain directory, compile `app-debug.apk`, and give you a direct download link.
