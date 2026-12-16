## Updates, Shizuku and root {#updates}

Karsa updates itself from the Karsa releases on GitHub. The settings for updates are in **Updates and installation**.

Some features need permissions that Android grants only through adb, the Android Debug Bridge. Karsa can get them through Shizuku, or through root on a rooted device. The setting for root is in **Shizuku and root**.

### Stable releases and development builds {#updates-channels}

Karsa is published in two kinds of builds:

- Stable releases, named by version, such as Karsa 0.6.0. They are on the [Karsa releases page](https://github.com/starkrush123/Karsa/releases).
- Development builds, built from each change to Karsa. They get changes sooner than stable releases, and are tested less.

Each build has a build number, which goes up with each change. **Updates and installation** > **Check for updates** shows the version and build number of the installed Karsa, such as "Version 0.6.1, build 1234".

Karsa offers whichever build is newer, a development build or a stable release.

### Check for updates {#updates-check}

1. Go to **Updates and installation**.
2. Choose **Check for updates**.

Karsa shows "Checking for updates", then one of these:

- "Karsa is up to date".
- A dialog **Karsa build** *number* **is available**, with the changes in the new build. For a stable release, the changes are the release notes. For a development build, they are the changes since the installed build. Choose **Install** to install it, or **Cancel**.
- "Could not check for updates", when GitHub can't be reached. Try again later.

While a new development build is being published, the check waits for it and tries again, for up to a minute.

### Automatic update checks {#updates-automatic}

On your phone, open **Updates and installation**. **Automatically check for updates** and **Install updates automatically** are on by default. Karsa checks for the latest build about once a day on an unmetered network, usually Wi-Fi. This includes development builds. Android may delay the check until the network is available.

Karsa downloads the update and waits until your phone is idle with the screen off to install it. Karsa stops briefly during installation.

If your phone needs your approval, Karsa shows a dialog over the app you are using when the screen is unlocked. This can happen on Xiaomi phones with MIUI or HyperOS. Choose **Install now** to open the installer, **View changes** to read the release notes or **Later** to wait at least a day before seeing the reminder again. If Android asks you to allow installations, grant permission and choose **Check for updates** to finish.

Turn off **Install updates automatically** to get a notification instead. Allow Karsa to show notifications. Turn off **Automatically check for updates** to check manually.

### Install an update {#updates-install}

1. Tap the **Karsa update available** notification, or choose **Install** in the dialog of **Check for updates**.
2. The first time, Android opens the setting that allows Karsa to install apps, and Karsa shows "Allow Karsa to install apps, then try the update again". Turn on the setting, go back, and repeat step 1.
3. Karsa tracks the download progress in a notification: the percentage, and after a few seconds the time left, such as "40%, 1 minute, 20 seconds left". When you start the download from **Check for updates**, Karsa also opens a download progress dialog with a progress bar and a **Hide** button to keep downloading in the background.
4. When the download is complete on Android 12 and later, Karsa installs the update without opening the install prompt when the system allows silent updates. On earlier Android versions, on Xiaomi devices running MIUI or HyperOS, or when the system rejects silent update sessions, Karsa shows the **Install Karsa update** dialog over the current screen. Choose **Install** to open the system installer, then confirm the update there.

Karsa restarts with the new build, with the same settings. If the system installer doesn't open, such as when the screen turned off during the download or the system blocks background pop-ups, tap the notification **Karsa update downloaded**. The notification goes away after 10 minutes.

Karsa installs only builds of Karsa signed with the Karsa key. If the download is something else, Karsa shows "The download is not a build of this app, so it was not installed". When the connection drops, Karsa retries up to five times, and continues the download where it stopped. If the download still fails, Karsa shows "Could not download the update". Installing the same build again, before Karsa restarts, continues the download.

A build of Karsa that you build yourself is signed with another key. Android doesn't install a Karsa release over it, or the other way around. Uninstall one before you install the other.

On a watch, see [](#devices-watch-updates).

### Appear installed from Google Play {#updates-play-installer}

Some apps, such as some banking apps, turn off accessibility services that Android records as installed from anywhere other than Google Play. **Updates and installation** > **Appear installed from Google Play** makes Android record Google Play as the installer of Karsa, so that those apps keep Karsa on. The setting is off by default and needs Shizuku or root.

When you turn on the setting, Karsa installs its own APK again through Shizuku, naming Google Play as the installer. Karsa restarts during the install, so speech stops for a moment. The app and its settings stay the same. Only what other apps are told about the installer changes. An app can still find out in other ways that Karsa wasn't installed from Google Play.

While the setting is on:

- Karsa installs updates through Shizuku, so that Google Play stays the recorded installer. If that fails, Karsa installs the update with the Android install prompt.
- If something records another installer, such as an update installed while Shizuku wasn't running, Karsa records Google Play again the next time Shizuku allows Karsa. Until then, the setting shows "On, but Google Play isn't recorded as the installer yet. Karsa sets it when Shizuku is available."

Turning the setting off records the installer that Karsa had before.

Without Shizuku, the setting can't change the installer. Its **Copy command** action copies an adb command that does the same from a computer, in the folder that has `karsa.apk`:

```
adb install -r -i com.android.vending karsa.apk
```

To record the installer as a normal install again, run `adb install -r karsa.apk`.

### Shizuku {#updates-shizuku}

[Shizuku](https://shizuku.rikka.app) is an app that runs commands for other apps with the permissions of adb. With Shizuku running and allowing Karsa, Karsa grants itself permissions that Android gives only through adb, and runs commands that only adb can run. Karsa needs Shizuku version 11 or later.

#### Set up Shizuku {#updates-shizuku-setup}

1. Install Shizuku and start it, as the Shizuku app describes. On Android 11 and later, Shizuku can start with wireless debugging, without a computer. On a rooted device, Shizuku can also start with root.
2. Turn on Karsa, or turn it off and on again if it is on.
3. When Karsa starts with Shizuku running, Shizuku shows a dialog to allow Karsa. Choose to allow it.

Karsa requests Shizuku access only once by itself. After that, the Shizuku dialog opens when you turn on a feature that needs Shizuku. If you chose to deny Karsa and not ask again, allow Karsa in the Shizuku app.

Shizuku started with wireless debugging or adb stops when the device restarts. Start it again in the Shizuku app.

#### Features that use Shizuku or root {#updates-shizuku-features}

Without Shizuku or root, these features are unavailable or work in a limited way, as described in their chapters:

- **Touch** > **Fix stuck touch exploration**, on by default, needs the DUMP permission to fix touch exploration when Android leaves a touch down. Without it, Karsa says only that touch exploration may be stuck. See [](#touch).
- **Audio output** > **Speaker when away from your ear** needs permission to manage calls. Requires Android 12 or later. See [](#sound).
- **Audio output** > **Reset accessibility audio after calls** works only through Shizuku or root. Requires Android 13 or later. See [](#sound).
- **Volume keys** > **Volume key shortcuts with the screen off** works only through Shizuku, not root. See [](#buttons).
- **Overview** > **Use Karsa's overview** reads and opens the recent apps through Shizuku or root. Without them, the overview of the system opens instead. Alt+Tab, opening apps in split screen, and the **Older app** and **Newer app** commands also need Shizuku or root. See [](#display).
- The switches of the Karsa quick settings panel, such as Wi-Fi, Bluetooth, mobile data and airplane mode, and its brightness, auto-rotate, night light, extra dim, color and display size controls. Without Shizuku or root, some switches open the settings of the system instead. See [](#display).
- The clipboard history adds text copied in other apps only through Shizuku or root, with **Add copies from other apps** in **Settings** of the history. See [](#typing).
- Gboard plays its own key feedback, such as **Vibrate on keypress**, while you explore its keys only through Shizuku or root. See [](#typing).
- Commands that run the accessibility shortcut of another accessibility service. See [](#commands).
- The **App tiles** and **System tiles** commands, and **Add system tile** in the quick settings panel settings. Without Shizuku or root, a tile works only if it is in the system quick settings, and **Add system tile** looks through the system quick settings to find the tiles. See [](#commands-categories) and [](#display-quick-settings).
- App shortcuts that an app adds while it runs, and shortcuts that only the home screen app may open, are listed only through Shizuku or root. See [](#gestures-app-shortcuts).
- Scripts and macros that press keys, or type text where there is no text field, and macro steps that change the quick settings controls listed above. See [](#scripts) and [](#macros).
- **Updates and installation** > **Appear installed from Google Play**. See [](#updates-play-installer).

When Karsa starts with Shizuku or root allowed, it grants itself the permissions that the features you have turned on need.

#### Grant permissions with adb {#updates-adb}

Without Shizuku, a setting that needs an adb permission shows the adb command in its description, and its **Copy command** action copies the command to the clipboard. Run the command from a computer with adb, with the device connected and USB debugging or wireless debugging on, then go back to the setting.

The commands are:

- For **Fix stuck touch exploration**:

  ```
  adb shell pm grant io.github.starkrush123.karsa android.permission.DUMP
  ```

- For **Speaker when away from your ear**:

  ```
  adb shell appops set io.github.starkrush123.karsa MANAGE_ONGOING_CALLS allow
  ```

- For moving accessibility shortcuts from Backtalk Aaron. See [](#getting-started-backtalk).

  ```
  adb shell pm grant io.github.starkrush123.karsa android.permission.WRITE_SECURE_SETTINGS
  ```

**Reset accessibility audio after calls** has no permission that adb can grant. Without Shizuku, the setting shows an adb command that resets the accessibility audio output once, for when speech plays on the earpiece after a call. The command names the installed APK, so copy it again after Karsa updates.

### Use root instead of Shizuku {#updates-root}

On a rooted device, Karsa can run its commands with root instead of Shizuku. Turn on **Shizuku and root** > **Use root instead of Shizuku**. The setting is off by default.

Karsa then runs the commands through `su`, as the shell user, the user that adb and Shizuku use. The root manager of the device, such as Magisk or KernelSU, shows a dialog to grant root to Karsa. Features that need Shizuku use root while the setting is on, except **Volume key shortcuts with the screen off**, which isn't shown in root mode. When `su` doesn't grant root, the overview and split screen say "No root access".

Note: If `su` on the device can't run commands as the shell user, Karsa runs them as root. Adding copies from other apps to the clipboard history and the hotspot switch don't work then.
