# Karsa

Karsa is an open-source, VoiceOver-centric screen reader for Android phones, tablets, Wear OS watches, and Android TV. It is an independent fork of [SandFly](https://github.com/aaron-gh/SandFly), continuing the lineage of [Backtalk](https://github.com/trypsynth/backtalk) and [Google TalkBack](https://github.com/google/talkback), released under the Apache License 2.0 and not affiliated with any of them.

Karsa uses its own app identity, settings, and update channel, so you can run it side by side with other screen readers on the same device.

## Designed around the VoiceOver experience

Karsa brings the familiar rhythm, phrasing, sounds, and navigation habits of iOS VoiceOver to Android:

- Speech and reading follow VoiceOver conventions, calling inputs "Text field" and disabled controls "Dimmed", announcing insertion points and text deletions naturally, spacing item parts with brief pauses, offering a delayed "Actions available" cue by default, and stopping reading granularity cleanly at item edges.
- Sound feedback runs on a native Rust audio DSP engine, with distinct window and container cues, screen sounds in silent mode, password typing sounds on both regular and braille keyboards, custom braille keyboard open and close sounds, and repeating empty-area cues as your finger moves.
- Touch navigation includes a full VoiceOver gesture layout from first launch (two-finger tap to pause speech, two-finger double-tap to dictate or control media, three-finger swipes to scroll or close recent apps, three-finger tap to hear your position, and edge gestures), along with split-tap typing, Direct Touch per app, and inline gesture help.
- An overlay quick settings panel mirrors iOS VoiceOver Quick Settings and lets you customize which controls appear.
- The on-screen braille keyboard supports launcher mode, orientation locking, and automatic switching, while external keyboards include a VoiceOver keymap with arrow-key navigation, single-key Quick Nav in browse mode, and keyboard practice.

## Karsa Camera

Karsa Camera is a full camera built for screen reader users that taps into your phone's full camera hardware, from physical lenses and built-in photo processing to manual controls:

- Six shooting modes cover everyday and manual photography: Selfie and group, Portrait (where supported), Object and scene with offline object detection, Document scan, Pro manual, and Video.
- Real-time framing guidance uses speech, rising alignment tones, and vibration to help you center faces, objects, documents, and video shots. Before and during video recording, adaptive guidance switches to vibration on the phone speaker so cues do not leak into your audio, and plays speech and tones automatically when headphones are connected.
- Access every lens your phone exposes (ultra-wide, main, telephoto, and macro) alongside smooth zoom stops, automatic or custom aspect ratios (3:4, 9:16, 4:5 portrait, 1:1 square, and full screen) that follow phone orientation, and controls that adjust with swipe up/down or a quick double-tap picker.
- Document scan automatically flattens skewed pages without cutting off text, removes uneven shadows, sharpens lettering, and lets you save or share scans as PDFs, while Pro manual gives direct control over exposure, ISO, shutter speed, focus, white balance, and RAW+JPEG alongside HDR, night, and Ultra HDR capture.

## More highlights

- Assign gestures to individual controls, or hold one finger down while you tap or swipe with others on Android 13 and later.
- Read and explore equations, insert formulas into text fields, and use Nemeth or UEB technical on a braille display.
- Karsa Remote connects devices running Karsa or NVDA Remote on a computer so you can control a phone remotely with touch or keyboard shortcuts and hear its speech in real time.
- Describe images, screens, and camera views with your own AI key (Gemini, Claude, OpenAI, Mistral, Groq, OpenRouter, Ollama Cloud, or compatible services) or with offline models downloaded to your device.
- Clipboard history with continuous copy, custom Lua scripts, settings profiles, local backup files, and optional cloud backup.
- On phones, Karsa downloads the latest GitHub build over an unmetered network and installs it when the phone is idle. If Android needs approval, Karsa asks you on screen.

## Download and install

Download the build for your device from the [Karsa releases page](https://github.com/starkrush123/Karsa/releases):

- `karsa.apk` for Android phones, tablets, and Android TV.
- `karsa-wear.apk` for Wear OS watches.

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
