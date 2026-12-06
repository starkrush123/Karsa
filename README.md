# Karsa

Karsa is an Android screen reader forked from [SandFly](https://github.com/aaron-gh/SandFly), which began as a fork of [Backtalk](https://github.com/trypsynth/backtalk) and [Google TalkBack](https://github.com/google/talkback). Karsa is an independent project under the Apache License 2.0 and is not affiliated with SandFly, Backtalk, or Google.

Karsa installs with its own app ID (`io.github.starkrush123.karsa`), signing key, settings, and update feed, so you can run it side by side with SandFly, TalkBack, or any other screen reader on Android 8 and later (phones, tablets, Wear OS watches, and Android TV).

## Focus and Core Features

Karsa trims out SandFly Pro and its private `sandfly-ai` module while keeping the core screen reader features:

- **Screen reading and navigation:** Spoken feedback, reading controls, continuous reading, screen search, tables, and responsive edit-box focus and reading-control switching (non-blocking background spell checks with a bounded LRU cache and short-circuited action checks).
- **Gestures, keyboards, and braille:** Multi-finger touch gestures, custom gesture layouts, physical keyboard keymaps with browse mode, an on-screen braille keyboard, and braille display support.
- **Image and screen descriptions (BYOK or on-device):** Describe images and screens using your own API key (Gemini, Claude, OpenAI, Mistral, Groq, OpenRouter, Ollama Cloud, and other OpenAI-compatible services) or an on-device AI model. No paid add-on or account is required.
- **Lua scripts, profiles, and backups:** Custom Lua scripts, settings profiles, single-file local export/import, and optional Firebase cloud backup with encrypted API keys.
- **Optional elevated permissions:** Support for Shizuku, root, or `adb` grants for features that Android restricts (such as `DUMP`, clipboard history, and screen-off volume key shortcuts).
- **Independent updates:** Automatic and manual update checks against [starkrush123/Karsa releases](https://github.com/starkrush123/Karsa/releases) (`karsa.apk` for phones/tablets and `karsa-wear.apk` for Wear OS).

## Install

1. Download `karsa.apk` from the [releases page](https://github.com/starkrush123/Karsa/releases) (stable or `dev` pre-release).
2. Open the APK on your Android device and choose **Install**. Allow your browser or file manager to install unknown apps if prompted.
3. On Android 13 and later, if Android restricts enabling the accessibility service, open **App info** for Karsa, open the top-right menu, and select **Allow restricted settings**.
4. Open Android **Settings** > **Accessibility** > **Karsa** and turn it on.

For Wear OS watches or Android TV, install `karsa-wear.apk` or `karsa.apk` with `adb install`.

## Build

Requirements: JDK 17 or later, Android SDK platform 37, and NDK `27.3.13750724`.

Build the phone APK:

```bash
./gradlew :assemblePhoneFullDebug
```

Run unit tests and lint:

```bash
./gradlew testPhoneFullDebugUnitTest testPhoneDebugUnitTest :shizukuapi:testDebugUnitTest :addon:testDebugUnitTest
./gradlew :lintPhoneFullDebug
```

### Signing

Published Karsa CI builds are signed with Karsa's release keystore so updates install in place without clearing settings. Local builds without `KARSA_KEYSTORE` (or `~/.android/karsa-release.jks`) and `KARSA_KEY_PASSWORD` fall back to your local debug key, which cannot update a CI-signed build in place.

### Cloud backup (optional)

`google-services.json` and `firebase/.firebaserc` are excluded from git so public forks do not share the official Firebase quota. Builds without `google-services.json` compile normally and hide the **Cloud backup** screen. To enable cloud backup in your own build, create a Firebase project with Authentication (Google and Email/Password) and Cloud Firestore, deploy `firebase/firestore.rules`, and place your `google-services.json` in the repository root.

## Origin, License, and Third-Party Components

Karsa is derived from [SandFly](https://github.com/aaron-gh/SandFly) (by Aaron Graham-Hewitt and contributors), [Backtalk](https://github.com/trypsynth/backtalk), and [Google TalkBack](https://github.com/google/talkback). The full Git history from upstream projects is preserved, and Karsa is distributed under the **Apache License 2.0** (see [LICENSE](LICENSE)).

Third-party components bundled or downloaded by Karsa retain their respective licenses:

- **Unicode CLDR emoji names:** Unicode License v3 (`utils/src/main/assets/emoji_names/LICENSE`).
- **Keyboard word lists:** TapType / Peter Norvig & FrequencyWords (Hermit Dave), Creative Commons Attribution-ShareAlike 4.0 (`talkback/src/phone/assets/word_lists`).
- **Lua 5.4 and LuaJava:** MIT License (`talkback/src/phone/assets/scripting/LICENSE-luajava`).
- **Japanese braille (libkuraji / libkuraji-jtalk-dic):** BSD 3-Clause License (`braille/translate/src/phone/assets/japanese-braille/LICENSE-libkuraji`).
- **Dictation (whisper.cpp and OpenAI Whisper models):** MIT License (`whisper/src/main/cpp/whisper.cpp/LICENSE`); Khronos OpenCL headers under Apache License 2.0 (`whisper-opencl/src/main/cpp/opencl`).
- **Cyrillic OCR (Tesseract OCR / Tesseract4Android / tessdata_fast):** Apache License 2.0 (Leptonica BSD-2-Clause-style, libjpeg IJG, libpng licenses).
- **On-device AI models and optional NPU runtimes:** Downloaded on demand by the user from LiteRT community / Hugging Face and checked by SHA-256 (not bundled in the APK).
