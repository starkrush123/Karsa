## Get started {#getting-started}

Karsa is a screen reader for Android. It reads what is on the screen with text-to-speech, plays sounds and vibrations, and changes how touch gestures work, so that you can use the device without seeing the screen. Karsa can also show the screen on a braille display and take input from a braille keyboard on the screen or a physical keyboard.

### Devices and Android versions {#getting-started-devices}

Karsa runs on:

- Phones and tablets with Android 8 or later.
- Wear OS watches. See [](#devices-watch).
- Android TV and Google TV. See [](#devices-tv).

Some features need a later version of Android, and some need Shizuku or root, which give Karsa permissions that Android grants only through adb. The sections that describe those features say so. See [](#updates-shizuku).

### Install Karsa {#getting-started-install}

Karsa is published as an APK file on the [Karsa releases page](https://github.com/starkrush123/Karsa/releases/latest). `karsa.apk` is for phones, tablets and TVs, and `karsa-wear.apk` is for watches.

To install Karsa on a phone or tablet:

1. On the phone, open the [latest release](https://github.com/starkrush123/Karsa/releases/latest) in a browser.
2. Download `karsa.apk`.
3. Open the downloaded file.
4. If Android asks, allow the browser or file manager to install apps, then go back and open the file again.
5. Choose **Install**.

Karsa installs as a separate app, with settings of its own, next to any other screen reader on the device. After that, Karsa installs its own updates. See [](#updates).

Note: On Android 13 and later, Android can block accessibility services that were installed from a browser or file manager. If Karsa can't be turned on in the accessibility settings, open the app info for Karsa in the Android settings, open the **More** menu, and choose **Allow restricted settings**. The names of these items can be different on some phones.

### Turn on Karsa {#getting-started-turn-on}

Turn off any other screen reader before you turn on Karsa. If another screen reader is still using explore by touch when Karsa starts or while Karsa is running, Karsa pauses and shows a dialog. Once you turn off or pause the other screen reader, Karsa waits briefly for touch exploration to clear and then starts on its own.

1. Open the Android **Settings** app.
2. Go to **Accessibility**. On some phones, Karsa is in a subsection such as **Installed apps** or **Downloaded apps**.
3. Choose **Karsa**.
4. Turn on the switch, then confirm.

Karsa says "Karsa on". The first time, Karsa opens the gesture layout dialog and then asks whether you want to open the tutorial. See [](#getting-started-first-start).

#### Turn Karsa on and off with the accessibility shortcut {#getting-started-shortcut}

Android can turn Karsa on and off with an accessibility shortcut, such as holding both volume keys for a few seconds, or the accessibility button. To set one up, go to **Settings** > **Accessibility** > **Karsa** in the Android settings and turn on the shortcut for Karsa. The shortcuts that are available depend on the version of Android and the phone.

### What happens the first time {#getting-started-first-start}

The first time Karsa is turned on, it opens these dialogs in order:

1. The **Choose gestures** dialog, on a device with a touch screen. See [](#getting-started-gesture-layout).
2. The **Welcome to Karsa** dialog, with **Start tutorial** and **Skip**. See [](#getting-started-tutorial).

If you used an earlier version of Karsa, Karsa opens the pages about the new features of the update instead of the tutorial. See [](#getting-started-new-features).

If Backtalk Aaron is installed, Karsa first copies its settings and custom labels. See [](#getting-started-backtalk).

#### Choose a gesture layout {#getting-started-gesture-layout}

The **Choose gestures** dialog has two buttons:

- **Karsa gestures**: the default Karsa gestures. Two-finger swipes go to the app, where they scroll.
- **VoiceOver gestures**: gestures that match VoiceOver on iPhone. Two-finger swipes run Karsa commands, such as reading from the top of the screen.

Closing the dialog without a choice selects Karsa gestures. If you leave the dialog with Home, it opens again the next time Karsa starts. After you choose a layout, Karsa asks whether you want to open the tutorial, which teaches the gestures of the layout you chose.

To change the layout later, go to **Gestures** > **Gesture layout**. See [](#gestures).

#### The Karsa tutorial {#getting-started-tutorial}

The Karsa tutorial teaches the basic gestures with lessons that you practice on the screen. The first time Karsa is turned on, choose **Start tutorial** to open it, or **Skip** to start using Karsa right away. Closing the dialog without choosing a button skips the tutorial. To open it later, go to **Help & feedback** > **Karsa tutorial**, or use the **Open tutorial** command.

The tutorial has 16 lessons in five chapters:

- **Basics**: Welcome, Exploring by touch, Moving between items, Activating items, Pausing speech.
- **Reading**: Reading controls, Headings, Reading continuously.
- **Controls and text**: Scrolling lists, Sliders, Actions, Typing.
- **Getting around**: Back, Home and notifications, Karsa menu, Useful commands.
- **Practice**: Gesture practice.

Each lesson gives an instruction, waits until you have done it with your own gestures, then gives the next one. The instruction is the first item after the name of the lesson. Karsa speaks each instruction, also while other audio plays, and repeats it after 25 seconds without a gesture or touch, up to three times. The instructions name the gestures that are assigned to each action in your gesture settings. If an action has no gesture, the step says so, and **Skip step** goes on without it.

When a lesson is complete, Karsa says which gesture starts the next lesson and moves focus to **Next lesson**, followed by the name of the lesson. The last lesson has **Finish tutorial**.

In a lesson, gestures that would leave the tutorial, such as Back, Home, recent apps and notifications, don't leave it. Karsa says what the gesture would have done. Turning speech off and pausing Karsa work the same way. Back still closes the keyboard and menus. To choose another lesson or leave the tutorial, use **Contents**, which lists the lessons, says which are done, and opens any of them. **Close tutorial** in **Contents** closes the tutorial.

The tutorial opens again at the lesson you were on, or at the next lesson if that one is done.

In **Gesture practice**, each gesture says its name and the command assigned to it, without running the command. Moving to the next and previous item and activating still work, so that you can reach **End practice**. To open this lesson directly, use **Help & feedback** > **Practice gestures**, or **Practice gestures** at the top of the **Gestures** screen.

Note: The tutorial only takes gestures that Karsa recognizes. If **Handle gestures in Karsa** is off in **Developer settings**, Android recognizes the gestures, and the navigation gestures of Android can leave the tutorial. The lessons on sliders and actions need **Reading controls** > **Change reading control automatically**, which is on by default.

#### Keyboard tutorial {#getting-started-keyboard-tutorial}

On a device with a physical keyboard and no touch screen, Karsa opens the **Karsa keyboard tutorial** the first time instead. It teaches the keyboard shortcuts of your keymap in 15 lessons, including **Keyboard shortcut list**, **Browse mode** for web pages, and **Keyboard practice**. When a device has both a touch screen and a physical keyboard, **Karsa tutorial** opens a dialog with **Touch tutorial** and **Keyboard tutorial**. See [](#keyboards).

Watches and TVs have tutorials of their own. See [](#devices).

#### New features pages {#getting-started-new-features}

After an update that adds features, Karsa opens pages that describe them the next time it starts.

### Basic gestures {#getting-started-basics}

These are the gestures of the Karsa layout. The VoiceOver layout assigns some of them differently. For every default gesture, see [](#appendix-gestures). To change a gesture, see [](#gestures).

- **Explore by touch**: Move one finger on the screen. Karsa reads the item under your finger.
- **Move to the next or previous item**: Swipe right or swipe left.
- **Activate the item**: Double-tap anywhere on the screen. Double-tap and hold to touch and hold the item.
- **Scroll**: Swipe up or down with two fingers. Karsa also scrolls a list when you swipe past the last item on the screen.
- **Stop speech**: Tap with two fingers. Tap with two fingers again to continue. Double-tap with three fingers turns speech off and on.
- **Reading controls**: Swipe down with three fingers, or turn two fingers clockwise on the screen, to choose the next reading control, such as **Words**, **Headings** or **Speech rate**. Swipe up with three fingers, or turn two fingers counterclockwise, for the previous one. Then swipe down or up to move by the chosen item or change the chosen setting. See [](#reading).
- **Karsa menu**: Tap with three fingers, swipe up then right, or swipe down then right. See [](#commands).
- **Back**: Swipe down then left, or scrub back and forth with two fingers.
- **Home**: Swipe up then left, or swipe up from the bottom edge.
- **Recent apps**: Swipe left then up.
- **Notifications**: Swipe right then down.
- **Search the screen**: Swipe left then down.

For how Karsa reads and how to move through text, lists and web pages, see [](#reading) and [](#web).

### Open Karsa settings {#getting-started-settings}

To open the Karsa settings, do one of the following:

- Open **Karsa** in the apps list of the device. The app icon opens the settings whether Karsa is on or off, so you can change settings before you turn Karsa on.
- Choose **Karsa settings** in the Karsa menu.
- In the Android settings, go to **Accessibility** > **Karsa** > **Settings**.

The main settings screen puts **Accessibility settings** right below the search bar so you can jump to Android's accessibility settings to turn Karsa on or off or set up shortcuts. Below it, the screen lists Speech, Verbosity, Audio, Commands, Menus and controls, Karsa quick settings, Settings profiles, Navigation and touch, Typing, Braille, Recognition and AI, Notifications, System and advanced, and Help & feedback. Some screens are not shown on watches and TVs, or on devices that lack the hardware a feature needs.

#### Search the settings {#getting-started-search}

**Search settings**, at the top of the main settings screen, stays in place while the list scrolls and finds settings and commands across every settings screen.

1. Activate **Search settings** and type one or more words.
2. Wait a moment or press Search on the keyboard. The list below updates with matching results and Karsa announces how many settings match.
3. Choose a result.

Search matches setting titles, descriptions, menu paths, list choices, and commands in the active language. It ignores case and accents, ranks exact and prefix matches first, and tolerates minor typos. Each result shows its title and the screens and categories that lead to it, such as **Speech** > **Stopping speech**. Choosing a setting opens its screen with the setting focused. Choosing a command opens it in **Commands**. Activate **Clear search** to return to the full settings list.

The **Gestures** and **Keyboard shortcuts** screens each have their own search bar at the top, which filters gestures or shortcuts in place by name, category, or assigned command.

When an AI service or on-device AI is set up, an **Ask Karsa AI** button appears at the right end of **Search settings**. Activate it, or press Search when no local setting matches, to open **Karsa Assistant**. You can type or speak questions about Karsa and ask it to change settings for you. Each change includes an **Undo** button. On watches, the assistant popup supports voice input only. You can pick a separate service and model under **AI services** > **AI service for settings assistant**.

### The user guide {#getting-started-user-guide}

This guide opens from **Help & feedback** > **User guide** in the Karsa settings. It starts with a table of contents, and links in the text go to the sections they name. The guide is shown in the language of Karsa. Chapters that aren't translated into that language are shown in English.

Most Karsa settings screens have **Help** in the app bar, after the screen title. **Help** opens the section of this guide about that screen. Links in the section to other sections open those sections, and **Back to contents** opens the whole guide.

### Move from Backtalk Aaron {#getting-started-backtalk}

Karsa replaces Backtalk Aaron, which gets no more updates. The last build of Backtalk Aaron offers Karsa as an update, with the notification or dialog **Backtalk Aaron is now Karsa**.

1. In Backtalk Aaron, tap the update notification, or choose **Check for updates**, then **Install**.
2. Karsa installs next to Backtalk Aaron, and the Android accessibility settings open.
3. Turn on Karsa. Karsa copies the settings and custom labels of Backtalk Aaron, and Backtalk Aaron turns itself off.
4. Tap the notification **Settings copied from Backtalk Aaron** to uninstall Backtalk Aaron.

Karsa gets both stable releases and development builds, whichever is newer. See [](#updates-channels).

On-device AI models aren't copied. Download them again in Karsa. See [](#descriptions). If you used the braille keyboard, turn it on again for Karsa. See [](#braille).

If you use an accessibility shortcut, grant Karsa permission to change secure settings before you turn it on. Karsa then moves the accessibility shortcuts, and the braille keyboard, from Backtalk Aaron to itself. From a computer, run:

```
adb shell pm grant io.github.starkrush123.karsa android.permission.WRITE_SECURE_SETTINGS
```

Without this permission, set the shortcut again for Karsa in the Android accessibility settings.

To use a settings file exported from Backtalk, see [](#profiles).
