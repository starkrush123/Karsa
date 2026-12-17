## Pause and turn off Karsa {#pause}

You can stop Karsa for a while in three ways:

- Stop speech only. Karsa still handles gestures. See [](#pause-speech).
- Pause Karsa. The device works as if no screen reader is on, and Karsa resumes at once. See [](#pause-pause).
- Turn off Karsa. See [](#pause-turn-off).

The settings for pausing and turning off are in **Pause and turn off**.

In **Pause and turn off**, turn on **Warn me if Karsa is off after a restart** to hear a warning if Karsa was on and Android turned it off. Tap the notification to open accessibility settings. Some phones delay the warning until you unlock the phone or open Karsa.

On Vivo phones, allow Karsa to start automatically under **Settings** > **Apps** > **Special app access** > **Autostart** and allow background use under **Battery**. Menu names vary. You can also try [](#display-wallpaper).

### Stop speech without pausing Karsa {#pause-speech}

- **Pause or resume speech**, a two-finger tap by default, stops speech and continues it from where it stopped.
- **Turn speech on or off**, a three-finger double-tap by default, turns speech off until you use the command again. Karsa still plays sounds and vibrations and handles gestures.

See [](#speech).

### Pause Karsa {#pause-pause}

While Karsa is paused, it doesn't speak, play sounds or vibrate, and doesn't handle gestures or explore by touch. Touches go to the apps as if no screen reader is on. Karsa stays on, so it resumes at once.

To pause Karsa, do one of the following:

- Choose **Pause Karsa** in the Karsa menu. It is in the menu by default.
- Assign a gesture to the **Pause Karsa** command, or a key combination to the **Pause or resume Karsa** keyboard shortcut, and use it. See [](#commands) and [](#keyboards).
- Press the power button three times quickly while the screen is on, if **Pause and turn off** > **Press power button 3 times to pause** is on. This pauses and resumes Karsa right away without showing the dialog and without locking the phone. It requires Shizuku or root. Single presses, double presses, long presses, power key combinations, phone calls, and five-press Emergency SOS continue to go to Android. You can adjust the wait time between presses in **Pause and turn off** > **Power button press window** (200 ms by default).

The **Pause Karsa?** dialog opens, with how to resume. Choose **Pause**. To pause without the dialog next time, clear **Always show this warning** before you choose **Pause**.

Karsa says "Karsa paused", removes the focus highlight from the screen, and shows the notification **Karsa is paused**. Live recognition stops.

While Karsa is paused:

- The volume keys change the volume.
- The keys of a physical keyboard go to the app.
- If Karsa restarts, such as after the device restarts, it starts unpaused.

Pause Karsa isn't available on watches and TVs.

### Resume Karsa {#pause-resume}

To resume Karsa, do one of the following:

- Open the notification panel. When the phone is unlocked, Karsa resumes as soon as the panel opens, so you don't have to find the notification.
- Tap the notification **Karsa is paused**. It is in the silent section of the notification shade, and it also works on the lock screen.
- Press volume down three times quickly.
- Press the **Pause or resume Karsa** keyboard shortcut, if one is assigned.
- Lock and wake the phone, or turn the screen off and on, depending on the **Resume Karsa** setting.

Karsa says "Karsa resumed".

**Pause and turn off** > **Resume Karsa** chooses when Karsa also resumes by itself:

- **When the lock screen shows**: Karsa resumes when the screen turns on and the lock screen shows. This is the default.
- **When the screen turns on**: Karsa resumes each time the screen turns on, also without the lock screen.
- **Only from the notification panel or a shortcut**: Karsa resumes only when you open the notification panel, press volume down three times, or use the keyboard shortcut.

The **Pause Karsa?** dialog names the ways to resume that this setting allows. **Resume Karsa** isn't shown on watches and TVs.

### Turn off Karsa {#pause-turn-off}

To turn off Karsa from Karsa:

1. Choose **Turn off Karsa** in the Karsa menu, or use the **Turn off Karsa** command with a gesture. The menu item is in the menu by default.
2. In the **Turn off Karsa?** dialog, choose **Turn off**. **Keep on** closes the dialog.

You can also turn off Karsa with the accessibility shortcut, a Quick Settings tile, or the switch in the Android accessibility settings. See [](#getting-started-shortcut).

When Karsa turns off in any of these ways, it gives touch handling back to Android, so that the next screen reader that you turn on gets touches and gestures. After Karsa is off, its process ends within a few seconds, unless a Karsa screen is open, the Karsa keyboard is in use, or an update download or feedback report is in progress.

On a watch, the Karsa menu item is named **Turn off**.

### Instructions for turning off Karsa {#pause-exit-banner}

In some cases after Karsa turns on, such as when the pages about new features are closed before the last page, Karsa shows a banner at the top of the screen: "Karsa on. Hold 2 fingers on screen for 5 seconds to turn off." While the banner is shown, touch and hold the screen with two fingers for 5 seconds to turn Karsa off.

The banner goes away when you open the Karsa settings or open the Karsa menu, and Karsa then stops showing it. To stop showing it yourself, turn off **Pause and turn off** > **Show instructions for turning off Karsa**. The setting is on by default. It isn't shown on watches and TVs, which don't show the banner.
