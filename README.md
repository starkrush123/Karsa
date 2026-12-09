# Karsa

Karsa is an open-source screen reader for Android phones, tablets, Wear OS watches, and Android TV. It is an independent fork of [SandFly](https://github.com/aaron-gh/SandFly), continuing the lineage of [Backtalk](https://github.com/trypsynth/backtalk) and [Google TalkBack](https://github.com/google/talkback), released under the Apache License 2.0 and not affiliated with any of them.

Karsa uses its own app identity, settings, and update channel, so you can run it side by side with other screen readers on the same device.

## Highlights

- Responsive sound feedback powered by a native Rust audio DSP engine, with distinct window and container cues, silent-mode screen sounds, and password typing audio.
- Karsa Remote connects two devices running Karsa so you can control one from the other and hear its speech in real time.
- Describe images, screens, and camera views with your own AI key (Gemini, Claude, OpenAI, Mistral, Groq, OpenRouter, Ollama Cloud, or compatible services) or with offline models downloaded to your device.
- Multi-finger gestures, customizable gesture layouts, external keyboard navigation with browse mode, an on-screen braille keyboard, and braille display support.
- An overlay quick settings panel, clipboard history, custom Lua scripts, settings profiles, local backup files, and optional cloud backup.
- Built-in updates from GitHub releases, with a download progress dialog and automatic fallback to the system installer on phones that restrict silent updates.

## Download and install

Download the build for your device from the [Karsa releases page](https://github.com/starkrush123/Karsa/releases):

- `karsa.apk` for Android phones, tablets, and Android TV.
- `karsa-wear.apk` for Wear OS watches.
- `karsa-play.apk` and `karsa-addon.apk` for the Google Play build and its optional companion add-on.

To install on a phone or tablet:

1. Download `karsa.apk` and open it to install. Allow your browser or file manager to install apps if Android prompts you.
2. On Android 13 and later, if the accessibility switch is locked, open **App info** for Karsa, open the top-right menu, and select **Allow restricted settings**.
3. Open **Settings** > **Accessibility** > **Karsa** and turn it on.

For Wear OS or Android TV, install the APK using `adb install`.

## User guide

Karsa includes a built-in user guide in `docs/user-guide/`. Inside Karsa, open **Help & feedback** > **User guide**.

## Building from source

Requires JDK 17 or later, the Android SDK, and the Android NDK on an x86_64 machine.

```bash
./gradlew :assemblePhoneFullDebug
```

Local builds are signed with your debug key unless you provide the Karsa signing keystore, so they cannot update official GitHub releases in place. Optional cloud backup becomes available when you add your own `google-services.json`.

## License

Karsa is distributed under the **Apache License 2.0** (see [LICENSE](LICENSE)). Bundled third-party components, including Unicode CLDR emoji names, keyboard word lists, Lua 5.4, Japanese braille tables, Whisper dictation, and Tesseract OCR, retain their respective licenses in their source directories.
