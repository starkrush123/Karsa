# Sound themes

A sound theme is a set of sounds and vibrations that replace Karsa's own, with its own settings
for 3D audio. Install as many as you like and switch between them. Karsa's
own sounds are the **Karsa** theme, which is always there.

Sound themes are in Karsa settings, under **Sound and vibration** > **Sound themes**.

## Installing a theme

A theme comes as a theme file, which is a ZIP file. There are several ways to install one:

*   **Open it with Karsa.** Open a theme file from your file manager or your browser's
    downloads, and choose **Install sound theme**.
*   **Share it with Karsa.** Share a theme file, or a link to one, from another app, and choose
    **Install sound theme**. Sharing a page from your browser works too, as long as it is a link
    to a theme file or to a GitHub repository with a theme in it.
*   **From a file.** In **Sound themes**, under **Install a theme**, choose **From a file**.
*   **From a link.** In **Sound themes**, under **Install a theme**, choose **From a link**, and
    enter or paste a link. It can be a link to a theme file, or to a GitHub repository, such as
    `https://github.com/someone/my-theme`. Links must start with https.
*   **From a source.** In **Sound themes**, under **Install a theme**, choose **From a source**,
    and add the address of a repository, or of a branch or folder in one, on GitHub, GitLab,
    Codeberg, Gitea or Bitbucket. Its theme files are listed, and choosing one installs it.
    The list starts with Karsa's own themes,
    [aaron-gh/karsa-themes](https://github.com/starkrush123/karsa-themes), until it is removed.
    **Remove source** removes a source from the list; themes installed from it stay installed.

Before installing, Karsa says who made the theme, what it has, and anything in it that it could
not use. Choose **Install and use** to switch to it at once, or **Install** to keep using the theme
you have. Installing a theme with the same name as one you have replaces it.

## Using themes

Each installed theme is listed in **Sound themes**, and the one in use says so. Select a theme to
use it, to read about it, to save it as a theme file, or to remove it.

Under **Settings of** the theme in use:

*   **3D audio** positions focus and list sounds with headphones, always, never, or with headphones and centred otherwise.
*   **Sounds** lists every sound, where you can replace any of them with a sound file of your own,
    preview it, or go back to Karsa's sound.

Each theme stores its own **3D audio** setting in `theme.json`.

To replace a few sounds without installing anything, use **Sounds** with the Karsa theme in use.
To share your sounds, select the theme and choose **Save as a theme file**.

## Creating a theme in Karsa

Choose **Create new theme** above the installed themes. Enter a **Name**, and optionally a
**Description**, **Author**, and **Website**, then choose **OK**. **Cancel** leaves your themes
unchanged. Names must be different from an installed theme.

The new theme opens in the sound editor. Choose your sounds and the 3D audio
settings. **Save**, at the top, saves the theme and puts it in use. **Save as a theme file** opens the system
file picker so you can choose a filename and location; exporting alone does not put the theme in
use. Back or Navigate up asks before discarding the draft.

## Making a theme

A theme file is a ZIP file with a `theme.json` and the sound files, all in the same folder. Name
each sound after the sound it replaces, such as `focus.wav`. A theme only needs the sounds it
changes. Every other sound stays Karsa's own.

    my-theme.zip
        theme.json
        focus.wav
        tick.ogg
        LICENSE.txt

The folder can also be inside one folder of the ZIP file, as when GitHub makes a ZIP file of a
repository. So a GitHub repository with `theme.json` and the sounds at the top is a theme too, and
its link installs it.

Files called `LICENSE`, `LICENCE`, `COPYING`, `README`, `NOTICE`, `AUTHORS` or `CREDITS`, with
`.txt`, `.md` or no extension, are kept with the theme, and saved with it when someone shares it
again. Put the license of your sounds there. Karsa leaves out any other files.

The circle menu has eight sounds, `radial_menu_1` to `radial_menu_8`. A file called `radial_menu` replaces all eight. A file called after one of
them, such as `radial_menu_3.ogg`, replaces that one, and comes before `radial_menu`.

A ZIP file of sounds alone, without a `theme.json`, also installs, named after the file.

### theme.json

```json
{
  "format": 1,
  "name": "Soft",
  "author": "Your name",
  "description": "Quiet, rounded sounds for every action.",
  "license": "CC-BY-4.0",
  "website": "https://github.com/someone/soft",
  "settings": {
    "3d_audio": "headphones"
  },
  "sounds": {
    "scroll_tone": "none",
    "window_state": "none"
  },
  "vibrations": {
    "focus": { "pattern": [0, 12], "strength": [[12, 90]], "effects": [["tick", 100, 0]] },
    "scroll_tone": "none"
  }
}
```

Every field is optional.

| Field | What it is |
| --- | --- |
| `format` | The version of this format, 1. A theme for a newer Karsa still installs, with a warning. |
| `name` | The theme's name. Without one, the theme is named after its file. A theme with the same name as an installed one replaces it. |
| `author` | Who made it. |
| `description` | A sentence or two about it. |
| `license` | The license of the sounds, such as `GPL-2.0` or `CC0-1.0`. Include its text in the theme too. |
| `website` | Where to find out more, or get updates. |
| `settings.3d_audio` | `"headphones"`, `"always"`, `"never"` or `"headphones_centred"`: when focus and list sounds play in 3D. `"headphones_centred"` plays them in 3D with headphones and from the centre otherwise. Without it, `"headphones"`. |
| `sounds` | Settings for sounds by event name, such as `"scroll_tone": "none"` to play no sound for an event. |
| `vibrations` | The theme's own vibrations, by the name of the sound they play with. See below. |

### Sounds

Name each sound file after one of these, with the extension of its format. WAV, OGG, MP3, FLAC,
M4A, AAC and Opus all work, up to 5 MB each and 50 MB for the whole theme. A file Android can't
play is left out when the theme is installed, and Karsa says so.

| Name | Plays for |
| --- | --- |
| `focus` | Focus on an item |
| `focus_actionable` | Focus on an actionable item |
| `actions_available` | Focus on an item with actions of its app, such as Reply on a chat message |
| `view_entered` | Touching an empty area |
| `tick` | Click |
| `long_clicked` | Long press |
| `scroll_tone` | Scroll |
| `chime_up` | Entering a list |
| `chime_down` | Leaving a list |
| `complete` | Action done or end reached |
| `window_state` | Window change |
| `dialog_appeared` | Dialog appeared (falls back to `window_state` when unset) |
| `popup_appeared` | Popup menu appeared (falls back to `window_state` when unset) |
| `container_change` | Moving focus into another window or container |
| `next_reading_control` | Next reading control |
| `previous_reading_control` | Previous reading control |
| `edge_gesture_bottom` | A finger touching an edge where an edge gesture starts, or sliding back to it |
| `edge_gesture_middle` | An edge gesture reaching its first stage, or sliding back to it |
| `edge_gesture_top` | An edge gesture reaching its second stage |
| `insertion_point_moved` | Moving by character, word, line or paragraph moves the cursor in a text field being edited |
| `column_wrap` | Swiping forward to an item on a row below |
| `column_wrap_back` | Swiping back to an item on a row above |
| `agentic_interaction_start` | The AI agent starts a task |
| `agentic_interaction_complete` | The agent finishes a task |
| `agentic_interaction_ask` | The agent asks a question or requests permission |
| `agentic_interaction_sensitive_stop` | The agent stops at a password field |
| `agentic_interaction_fail` | The agent can't finish a task |
| `typo` | Spelling error |
| `hyperlink` | Link |
| `formatting` | Formatted text |
| `emoji` | Emoji, after an emoji name, with **Verbosity** > **After emoji names** set to **Play a sound** |
| `screen_off` | Screen off |
| `screen_on` | Screen on |
| `device_unlocked` | Device unlocked (no sound by default in Karsa's theme) |
| `auth_failed` | Lock screen or biometric authentication failed (no sound by default in Karsa's theme) |
| `screen_hidden` | The screen is hidden |
| `screen_shown` | The hidden screen is shown again |
| `karsa_paused` | Karsa is paused |
| `karsa_resumed` | Karsa resumes from pause |
| `loading` | Loading |
| `model_loading` | The on-device AI model loading |
| `browse_mode_on_v4_2` | Browse mode on |
| `browse_mode_off_v4_2` | Browse mode off |
| `keyboard_opened` | An on-screen keyboard opens |
| `keyboard_closed` | An on-screen keyboard closes |
| `password_typing` | Typing a character in a password field (falls back to speaking "bullet" when turned off or set to `"none"`) |
| `karsa_notification` | Karsa posts a notification on a notification channel without a sound |
| `full_charge` | The battery is fully charged, with Announce full charge on |
| `radial_menu` | Circle menu (all eight notes play this one sound) |
| `display_connected` | Braille display connected |
| `display_disconnected` | Braille display disconnected |
| `remote_connected` | Karsa Remote connected to a relay session |
| `remote_disconnected` | Karsa Remote disconnected from a relay session |
| `double_beep` | Braille command failed |
| `turn_on` | Braille auto scroll on |
| `turn_off` | Braille auto scroll off |
| `calibration_done` | Braille keyboard calibrated |
| `volume_change` | A volume step, with **Volume change feedback** set to **Tone** or **Tone and speech** |
| `braille_keyboard_opened` | The braille keyboard or braille launcher mode opens (falls back to `keyboard_opened` when unset) |
| `braille_keyboard_closed` | The braille keyboard or braille launcher mode closes (falls back to `keyboard_closed` when unset) |
| `braille_keyboard_character` | Braille keyboard: typing a character |
| `braille_keyboard_space` | Braille keyboard: space |
| `braille_keyboard_delete` | Braille keyboard: deleting a character or a word |
| `braille_keyboard_new_line` | Braille keyboard: new line |

A theme can also set any sound to `"none"` in `theme.json` to silence it:

```json
"sounds": {
  "scroll_tone": "none",
  "window_state": "none"
}
```

This is useful for themes modeled after other screen readers, such as iOS VoiceOver, which play fewer sounds. In Karsa under **Sounds**, you can also select **No sound** (or use the accessibility action **Set to no sound**) for any sound event.

The braille keyboard typing sounds (`braille_keyboard_character`, `braille_keyboard_space`, `braille_keyboard_delete`, and `braille_keyboard_new_line`) play only with **Typing sounds** on in the braille keyboard settings. `braille_keyboard_opened` and `braille_keyboard_closed` inherit the sound, vibration, and individual mute switches of `keyboard_opened` and `keyboard_closed` unless the theme sets them directly.

`volume_change` plays at the volume of the stream that changed, such as media or ring, and not at
the **Sound feedback volume**. A step while it plays starts it again. Without it, Karsa plays a
generated tone. The built-in VoiceOver theme adds a light tap to each tone.

The names are also shown in Karsa: in **Sounds**, selecting a sound shows its name after its
title, such as "Click (tick)".

Tips:

*   Keep sounds short. Focus and list sounds come from where the
    item is on the screen. They are mixed down to mono for that, so make them mono to hear them as
    you made them.
*   Leave some headroom. Karsa plays sounds at the volume of its **Sound feedback volume**
    setting, which can't make a quiet sound louder than it is.

### Vibrations

A theme can replace every vibration Karsa plays, and define each pattern itself. A vibration
the theme leaves out keeps Karsa's.

Each sound has a vibration, which plays with it even when sound feedback is off. A theme gives a
sound its own vibration by the name of the sound, as in the table above. It then replaces that
vibration everywhere it plays: with the sound, and wherever Karsa plays the same vibration
without the sound, such as the click vibration of the circle menu and the focus vibration of
selection. `radial_menu` replaces the vibrations of all eight circle menu notes. `column_wrap` and
`column_wrap_back` play with the focus sound, and their vibrations play in place of the focus
vibration.

`actions_available` has no vibration of Karsa's own; a theme can give it one. It plays for an
item with custom actions of its app, which have a label and an ID
that isn't one of Android's, such as Reply and Forward on a chat message. Android's actions, such as
click, long click, scroll, expand and dismiss, don't count, and neither do keys of on-screen
keyboards. **Sound and vibration** > **Actions available sound** turns it **Off** or sets when it plays: **When the
item gets focus**, after the focus sound, with its vibration in place of the focus vibration, or
**After the item is spoken**.

`emoji` has no vibration of Karsa's own either; a theme can give it one. It plays after each
emoji, or after emoji next to each other, while **Verbosity** > **After emoji names** is **Play a
sound**.

These vibrations have no sound, and a theme replaces them by these names:

| Name | Plays for |
| --- | --- |
| `announcement` | An app's announcement |
| `braille_keyboard_character` | Typing a character on the braille keyboard |
| `braille_keyboard_space` | Space, delete, moving the cursor or changing the reading unit on the braille keyboard |
| `braille_keyboard_new_line` | A new line or deleting a word on the braille keyboard |
| `braille_keyboard_hold` | Holding the fingers down on the braille keyboard |
| `braille_keyboard_gesture` | Other gestures on the braille keyboard |
| `braille_keyboard_nothing_to_delete` | Deleting with nothing left to delete on the braille keyboard |
| `direct_touch_on` | Direct touch turning on |
| `direct_touch_off` | Direct touch turning off |

The braille keyboard vibrations play only with **Vibration feedback** on, and each has its own
switch in **Individual sounds and vibrations**. The direct touch vibrations play only with direct
touch's vibration setting on.

A vibration is `"none"`, for no vibration, or an object with up to three forms of the same
vibration. Phones play the best form they can.

| Form | What it is |
| --- | --- |
| `pattern` | Off and on times in milliseconds, starting with off: `[0, 20, 40, 20]` waits 0 ms, vibrates 20 ms, waits 40 ms and vibrates 20 ms. Every vibrator can play this. |
| `strength` | Steps of `[milliseconds, strength]`, with strength from 0 (off) to 255 (strongest): `[[20, 255], [40, 0], [20, 100]]`. For vibrators that can vary their strength. |
| `effects` | Steps of `["effect", strength, delay in ms]`, with strength from 0 to 255: `[["click", 255, 0], ["tick", 150, 40]]`. Crisp effects for phones with a good vibration motor. |

A vibration needs `pattern` or `strength`, because every phone can play those. Without `pattern`,
the steps of `strength` with any strength make the pattern.

The effects are `click`, `tick`, `low_tick`, `thud`, `spin`, `quick_rise`, `slow_rise` and
`quick_fall`. A phone that lacks one effect of a vibration plays the `strength` or `pattern` form
instead, and many phones lack `thud` and `spin`, so `click`, `tick`, `quick_rise`, `slow_rise` and
`quick_fall` are the safest.

Times can be up to 5000 ms, and each form up to 64 steps. A vibration that is not well formed is
left out when the theme is installed, and Karsa says why.

The **Vibrations** switches in **Individual sounds and vibrations** turn off a theme's vibrations
too: the switch of the vibration a theme's vibration replaces turns it off, and plays the theme's
vibration when you preview it.

### Sharing a theme

*   Put the theme in a GitHub repository, with `theme.json` and the sounds at the top, and share
    the repository's link. Anyone can paste it into **From a link**, or share it to Karsa from
    their browser.
*   Or share the theme file itself, for anyone to open with Karsa.
*   To make a theme file from sounds on your phone, choose them in **Sounds** and use **Save as a
    theme file**. Its `theme.json` has the theme's settings.

## Limitations

*   Watches have no file picker, so themes can only be installed from a link there, and single
    sounds can't be chosen.
*   The circle menu's eight notes share one theme sound.
*   Links on web pages and links in text share one vibration switch.
