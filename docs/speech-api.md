# Speaking through Karsa from another app

An app can ask Karsa to say text in the user's own Karsa voice, with their speech engine, rate, pitch and volume. This suits games, automation apps such as Tasker, and remote-access tools that want to talk to a blind user without a speech engine of their own.

## What the user controls

Nothing your app sends is said until the user allows it:

1.  The user turns on **Speech** > **Let other apps speak** in Karsa. It's off by default.
2.  The first time your app asks to speak, Karsa posts a notification that asks the user whether to allow it. Until they choose **Allow**, nothing your app sends is said, and requests aren't saved for later.
3.  Once your app has called the service or sent a broadcast, it is listed in **Speech** > **Let other apps speak**, with or without the notification. The user can allow or block it there at any time.

Even for an allowed app:

*   If the user turns on **Play a sound before other apps speak**, Karsa plays a short sound before each thing your app says, so they can tell it apart from Karsa's own speech.
*   Nothing is said while Karsa is off or paused.
*   Nothing is said while the device is locked, unless your app declares that it speaks while locked and the user allows that too. See [Speaking while the device is locked](#speaking-while-the-device-is-locked).
*   Each app can speak a few times at once, then about once a second. Requests beyond that are dropped.
*   Text is said as plain text, without styling.
*   Interrupting and stopping only affect speech from other apps. Your app can never cut off Karsa's own speech.

Karsa doesn't tell your app whether the user allowed it, or whether the text was said.

## Permission

Declare Karsa's permission in your manifest:

```xml
<uses-permission android:name="io.github.starkrush123.karsa.permission.SPEAK" />
```

On Android 11 and later, also make Karsa visible to your app:

```xml
<queries>
    <package android:name="io.github.starkrush123.karsa" />
</queries>
```

## Speaking while the device is locked

An app that needs to speak while the device is locked, such as one that reads new messages aloud with the screen off, declares a second permission:

```xml
<uses-permission android:name="io.github.starkrush123.karsa.permission.SPEAK_WHEN_LOCKED" />
```

Declaring it allows nothing by itself. It's a separate choice from **Allow**:

1.  Allowing your app to speak doesn't allow it while the device is locked.
2.  The first time your app asks to speak while the device is locked, Karsa posts a second notification that asks whether to allow that. **Allow** needs the device unlocked first, so that someone holding a locked phone can't choose it. Until the user allows it, nothing your app sends while the device is locked is said.
3.  The user can turn it on or off at any time with the app's **while the device is locked** switch in **Speech** > **Let other apps speak**. The switch is listed only for apps that declare the permission.

Apps that don't declare the permission never speak while the device is locked. The rate limit and sound apply as at any other time. A device whose Karsa is older than this feature has no such permission, and says nothing from other apps while it's locked.

## Binding to the service

The service works on every Android version, and is the most reliable way. Copy `talkback/src/main/aidl/io/github/starkrush123/karsa/speech/ISpeechControl.aidl` into your app, keeping the package `io.github.starkrush123.karsa.speech`, then bind to it:

```kotlin
val intent =
  Intent("io.github.starkrush123.karsa.action.SPEECH_CONTROL").setPackage("io.github.starkrush123.karsa")
context.bindService(intent, connection, Context.BIND_AUTO_CREATE)
```

Once connected:

```kotlin
val speech = ISpeechControl.Stub.asInterface(binder)
// Text, interrupt, rate, pitch, volume.
speech.speak("Level 3", false, 1f, 1f, 1f)
speech.stop()
```

| Method | What it does |
| --- | --- |
| `speak(text, interrupt, rate, pitch, volume)` | Says `text`. `rate` and `pitch` are multiples of the user's own, from 0.25 to 4. `volume` is from 0 to 1. With `interrupt`, it replaces anything other apps were saying instead of waiting for it. |
| `stop()` | Stops anything other apps are saying. |
| `setTypingSpoken(spoken)` | For keyboards, see below. |

Both calls are one-way, so they return at once.

## Keyboards

The app that is the current keyboard speaks as Karsa's own keyboard echo does. It needs no permission from the user and isn't listed in **Let other apps speak**. It has no rate limit or sound, still speaks while the device is locked, and with `interrupt` it stops all speech, Karsa's own included. Without `interrupt`, its speech waits for what is being said. Only the service gives this; broadcasts from a keyboard are handled as from any other app.

A keyboard that says what is typed with it calls `setTypingSpoken(true)` when it opens, so that Karsa doesn't speak that typing too, and `setTypingSpoken(false)` when it stops speaking typing. Karsa then leaves out what it would say about the on-screen keyboard's changes to the field: typed, deleted and replaced text, and cursor moves and selections. It still speaks its own text navigation and editing, and typing and cursor keys on a physical keyboard or braille display. When the user switches to another keyboard, Karsa echoes typing again; the keyboard calls `setTypingSpoken(true)` again the next time it is the current keyboard.

## Sending a broadcast

A broadcast is simpler to send, for example from an automation app, but Karsa has to know which app sent it. So broadcasts work only on Android 14 and later, and only when the sender shares its identity:

```kotlin
val intent =
  Intent("io.github.starkrush123.karsa.action.SPEAK")
    .setPackage("io.github.starkrush123.karsa")
    .putExtra("text", "Download finished")
    .putExtra("interrupt", false)
val options = BroadcastOptions.makeBasic().setShareIdentityEnabled(true)
context.sendBroadcast(intent, null, options.toBundle())
```

| Action | Extras |
| --- | --- |
| `io.github.starkrush123.karsa.action.SPEAK` | `text` (string, required), `interrupt` (boolean), `rate`, `pitch`, `volume` (numbers, as for `speak`) |
| `io.github.starkrush123.karsa.action.STOP_SPEECH` | None |

Karsa ignores broadcasts that don't share their identity.

## Scripts

Karsa scripts don't need any of this. They speak with `sf.speak`, as described in [Writing Karsa scripts](scripting.md).

## Deprecated names

These names, from Backtalk, are deprecated:

| Deprecated | Use |
| --- | --- |
| `fyi.quin.backtalk.action.SPEECH_CONTROL` | `io.github.starkrush123.karsa.action.SPEECH_CONTROL` |
| `fyi.quin.backtalk.speech.ISpeechControl` | `io.github.starkrush123.karsa.speech.ISpeechControl` |
| `fyi.quin.backtalk.action.SPEAK` | `io.github.starkrush123.karsa.action.SPEAK` |
| `fyi.quin.backtalk.action.STOP_SPEECH` | `io.github.starkrush123.karsa.action.STOP_SPEECH` |

The deprecated action binds the deprecated interface, so change both together.

Karsa 0.8.0 and later still take these names from apps built against them, and log a warning with the tag `KarsaApi` the first time each app uses one while Karsa runs. To see the warnings:

```sh
adb logcat -s KarsaApi
```

If your app is a debuggable build, Karsa also posts a notification that lists the deprecated names it used.

The deprecated names will be removed in a later release. Karsa 0.7.0 and earlier take only the deprecated names. To work with those too, bind with the new action first and with the deprecated one when `bindService` returns false.
