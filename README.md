# Karsa

An independent open-source Android screen reader for phones, tablets, Wear OS watches, and Android TV (Android 8 / API 26 and later).

> **Fork notice:** Karsa is an independent fork of [SandFly](https://github.com/aaron-gh/SandFly), which grew out of [Backtalk](https://github.com/trypsynth/backtalk) and [Google TalkBack](https://github.com/google/talkback). Karsa is licensed under the Apache License 2.0 and is not affiliated with SandFly, Backtalk, or Google.

Karsa ships under its own application ID (`io.github.starkrush123.karsa`), signing key, settings storage, and GitHub release feed. You can install and run it alongside SandFly, Google TalkBack, or other screen readers without conflicts.

## What makes Karsa different

Karsa removes the proprietary SandFly Pro service (`sandfly-ai`) and focuses on open, local-first, and user-owned tools, with primary localization and documentation in English and Indonesian.

### Remote control and screen reading

- **Karsa Remote** implements the NVDA Remote v2 protocol so you can control another device running Karsa or receive remote speech and gestures, with peer discovery, a quick-connect toggle, global gestures, and speech routing over active media, microphone, or calls.
- VoiceOver-style window and container cues, Actions parity, silent-mode screen sounds, and password typing audio for regular and braille keyboards.
- Overlay quick settings panel, reading controls, continuous reading, screen search, tables, clipboard history with continuous copy, and direct-touch typing.
- Multi-finger gestures, custom gesture layouts, physical keyboard keymaps with browse mode, an on-screen braille keyboard with buffered typing, and braille display support.

### Bring-your-own-key and on-device AI

Describe images, screens, and camera views with your own API key or a local model, with no paid subscription or account requirement.

- Online providers support streaming descriptions, model picker search, and per-use provider routing across Gemini, Claude, OpenAI, Mistral, Groq, OpenRouter, Ollama Cloud, and OpenAI-compatible endpoints.
- Live Recognition includes interactive Ask prompts, flashlight control, and framing guidance.
- On-device models and optional NPU runtimes download on demand and are checked by SHA-256.

### Performance and responsiveness

- Release builds enable R8 optimization, ART startup and baseline profiles, and Rust NEON audio DSP.
- Adaptive lightweight mode, instant scroll reading, and non-blocking background spell checks with a bounded LRU cache keep edit boxes and fast navigation responsive.

### Scripting, backup, and elevated permissions

- Write, sign, and share Lua 5.4 scripts and macros.
- Switch settings profiles, export or import a single-file local backup, or opt in to Firebase cloud backup with encrypted API keys.
- Use Shizuku, root, or `adb` grants for restricted Android capabilities such as stuck touch recovery (`DUMP`), clipboard copies from other apps, overview control, and screen-off volume shortcuts.

### In-app updates across OEM ROMs

Karsa checks [starkrush123/Karsa releases](https://github.com/starkrush123/Karsa/releases) for stable and `dev` builds and shows a live progress bar dialog when you start a download from settings. On Android 12 and later, Karsa installs updates silently where the OS permits it. On devices that reject silent `PackageInstaller` sessions (such as Xiaomi phones running MIUI or HyperOS), Karsa hands the verified APK to the system package installer through an overlay install dialog and backup notification.

## Download and install

| Artifact | Target | Package ID |
| --- | --- | --- |
| `karsa.apk` | Phones, tablets, Android TV (full build with in-app updater and Shizuku) | `io.github.starkrush123.karsa` |
| `karsa-wear.apk` | Wear OS watches | `io.github.starkrush123.karsa` |
| `karsa-play.apk` | Google Play distribution variant (pairs with `karsa-addon.apk`) | `io.github.starkrush123.karsa` |
| `karsa-addon.apk` | Companion Shizuku add-on for `karsa-play.apk` | `io.github.starkrush123.karsa.addon` |

1. Download the APK for your device from the [releases page](https://github.com/starkrush123/Karsa/releases).
2. Open the APK on your Android device and select **Install**. Allow your browser or file manager to install unknown apps if Android prompts you.
3. On Android 13 and later, if Android grays out the accessibility switch, open **App info** for Karsa, open the top-right menu, and select **Allow restricted settings**.
4. Open Android **Settings** > **Accessibility** > **Karsa** and turn it on.

For Wear OS watches or Android TV, install `karsa-wear.apk` or `karsa.apk` over `adb install`.

## Building from source

Build requirements:

- JDK 17 or later
- Android SDK platform 37 (compileSdk 37.2, minSdk 26)
- Android NDK `27.3.13750724` on an `x86_64` host (the native `braillebrltty` and `brailletranslate` NDK builds require an x86_64 host toolchain)

Build the full phone APK:

```bash
./gradlew :assemblePhoneFullDebug
```

Build the Wear OS APK or companion add-on:

```bash
./gradlew :assembleWearFullDebug
./gradlew :addon:assembleDebug
```

Run unit tests and lint:

```bash
./gradlew :utils:testPhoneDebugUnitTest :talkback:testPhoneFullDebugUnitTest :shizukuapi:testDebugUnitTest :addon:testDebugUnitTest
./gradlew :lintPhoneFullDebug
```

### Signing

CI builds from `starkrush123/Karsa` are signed with the Karsa release keystore so in-app updates install over existing builds without clearing settings. Local builds without `KARSA_KEYSTORE` (or `~/.android/karsa-release.jks`) and `KARSA_KEY_PASSWORD` sign with your local debug key, which Android will not install over a CI-signed release.

### Optional Firebase cloud backup

`google-services.json` and `firebase/.firebaserc` are excluded from git so forks do not share Firebase quota. Builds without `google-services.json` compile normally and hide **Cloud backup**. To enable cloud backup in your own build, create a Firebase project with Authentication (Google and Email/Password) and Cloud Firestore, deploy `firebase/firestore.rules`, and place `google-services.json` at the repository root.

## Documentation

The built-in user guide lives in `docs/user-guide/en/` (English) and `docs/user-guide/id/` (Indonesian), and opens from **Help & feedback** > **User guide** inside Karsa settings.

## Upstream lineage and licenses

Karsa preserves the Git history of its upstream projects: [SandFly](https://github.com/aaron-gh/SandFly) (Aaron Graham-Hewitt and contributors), [Backtalk](https://github.com/trypsynth/backtalk), and [Google TalkBack](https://github.com/google/talkback). Karsa is distributed under the **Apache License 2.0** (see [LICENSE](LICENSE)).

Bundled and on-demand third-party components keep their own licenses:

| Component | License | Path or source |
| --- | --- | --- |
| Unicode CLDR emoji names | Unicode License v3 | `utils/src/main/assets/emoji_names/LICENSE` |
| Keyboard word lists (TapType / Norvig & FrequencyWords) | CC BY-SA 4.0 | `talkback/src/phone/assets/word_lists` |
| Lua 5.4 and LuaJava | MIT License | `talkback/src/phone/assets/scripting/LICENSE-luajava` |
| Japanese braille (`libkuraji` / `libkuraji-jtalk-dic`) | BSD 3-Clause | `braille/translate/src/phone/assets/japanese-braille/LICENSE-libkuraji` |
| Dictation (`whisper.cpp` and Whisper models) | MIT License | `whisper/src/main/cpp/whisper.cpp/LICENSE` |
| Khronos OpenCL headers | Apache License 2.0 | `whisper-opencl/src/main/cpp/opencl` |
| Cyrillic OCR (Tesseract OCR / Tesseract4Android) | Apache License 2.0 (+ Leptonica, libjpeg, libpng) | Bundled OCR assets |
| On-device AI models and optional NPU runtimes | Model-specific licenses | Downloaded on demand from LiteRT / Hugging Face |
