/*
 * Copyright 2026 Backtalk contributors
 *
 * Licensed under the Apache License, Version 2.0 (the "License"); you may not
 * use this file except in compliance with the License. You may obtain a copy of
 * the License at
 *
 * http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS, WITHOUT
 * WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied. See the
 * License for the specific language governing permissions and limitations under
 * the License.
 */

package com.google.android.accessibility.talkback.soundthemes

import android.content.Context
import android.content.SharedPreferences
import android.media.MediaExtractor
import android.media.MediaFormat
import androidx.core.content.ContextCompat
import com.google.android.accessibility.talkback.R
import com.google.android.accessibility.talkback.controlsounds.ControlSounds
import com.google.android.accessibility.talkback.controlsounds.ControlSoundsSettings
import com.google.android.accessibility.talkback.individualfeedback.FeedbackItem
import com.google.android.accessibility.talkback.individualfeedback.IndividualFeedbackSettings
import com.google.android.accessibility.talkback.individualfeedback.SoundVibrations
import com.google.android.libraries.accessibility.utils.log.LogUtils
import java.io.File
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.Locale
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import org.json.JSONException

/** An installed sound theme. */
data class SoundTheme(val id: String, val manifest: SoundThemeManifest, val directory: File) {
  val isBuiltIn: Boolean
    get() = id == SoundThemes.BACKTALK || id == SoundThemes.VOICEOVER
}

/** A theme unpacked from a theme file, waiting for the person to install it or not. */
data class StagedTheme(
  val id: String,
  val manifest: SoundThemeManifest,
  val directory: File,
  /** The sounds it replaces, in the order of Individual sounds and vibrations. */
  val sounds: List<FeedbackItem>,
  /** Files in the theme that are not used, with why. */
  val skipped: List<String>,
)

/** The sounds and vibrations of the theme in use, for the feedback controller. */
class ThemeFeedback(
  /** Sound files by the resource names of the sounds they replace. */
  val soundPaths: Map<String, String>,
  /**
   * Vibration patterns by the names they play under: the resource names of the sounds they play
   * with, of the patterns they replace, and of vibrations without a sound.
   */
  val vibrations: Map<String, IntArray>,
) {
  /**
   * The vibrations, with the ones whose switch is in [mutedVibrations] made empty, so that they
   * play nothing rather than the vibration they replace. The braille keyboard's vibrations that
   * are turned off are empty too, theme or not, as the keyboard plays its own vibrations only
   * when the theme leaves them alone.
   */
  fun vibrationsPlaying(mutedVibrations: Set<String>): Map<String, IntArray> {
    val playing =
      vibrations.mapValues { (name, pattern) ->
        if (SoundVibrations.switchOfPlayed(name) in mutedVibrations) IntArray(0) else pattern
      }
    val mutedKeyboard =
      SoundVibrations.BRAILLE_KEYBOARD.filter { it in mutedVibrations && it !in playing }
    return if (mutedKeyboard.isEmpty()) playing
    else playing + mutedKeyboard.associateWith { IntArray(0) }
  }

  /** The sounds the theme sets to no sound, by resource name. */
  fun silencedSoundNames(): Set<String> =
    soundPaths.filterValues { it == SoundThemeManifest.NONE }.keys

  /** The sounds the theme sets to no vibration, by resource name. */
  fun unfelt(): Set<String> = vibrations.filterValues { it.isEmpty() }.keys
}

/**
 * Sound themes: sets of sounds, vibrations and settings that replace Backtalk's own. Backtalk's
 * own sounds are the Backtalk theme, which is always there. Any theme can have sounds of the
 * person's own, so the Backtalk theme is where single sounds are replaced without installing
 * anything.
 *
 * Each theme is a folder in the app's device protected storage, so it plays before the first
 * unlock too. It holds theme.json, the sound files, named key.stamp.extension so that a new sound
 * always has a new path, and the license and readme files that came with it. See themes.md at the
 * top of the repository for the theme file format.
 *
 * Control sounds and 3D audio are settings of each theme. The settings screens change the usual
 * preferences, which hold the settings of the theme in use, and they are saved to the theme when
 * another theme is put in use or the theme is saved as a file.
 */
object SoundThemes {
  const val PREF_ACTIVE = "pref_sound_theme"

  /** Changed whenever the theme in use changes, so that the service reloads it. */
  const val PREF_CHANGED = "pref_sound_theme_changed"

  const val BACKTALK = "backtalk"
  const val VOICEOVER = "voiceover"
  const val VOICEOVER_ASSET = "voiceover_theme.zip"
  private const val LEGACY_VO_ID = "vo"
  private val LEGACY_VO_IDS = Regex("vo[0-9]*")
  private val LEGACY_VO_AUTHORS = setOf("aa", "mrido1")
  private const val BUILTIN_VOICEOVER_STAMP = 1L
  private const val BUILTIN_VOICEOVER_VERSION = 2
  private const val BUILTIN_VERSION_FILE = ".builtin_version"
  private val builtInLock = Any()

  /** Sounds that are silent in Karsa's default theme until a theme or user assigns audio. */
  @JvmField
  val DEFAULT_SILENT_SOUNDS: Set<String> = setOf("device_unlocked", "auth_failed")

  /** Sounds are short, so a larger file is a mistake, and a theme cannot fill the storage. */
  const val MAX_SOUND_BYTES = 5L * 1024 * 1024
  const val MAX_THEME_BYTES = 50L * 1024 * 1024
  private const val MAX_DOCUMENT_BYTES = 1L * 1024 * 1024
  private const val MAX_ENTRIES = 1000

  private const val DIRECTORY = "sound_themes"
  private const val STAGING_PREFIX = ".staging-"
  private const val STAGING_MAX_AGE_MS = 60L * 60 * 1000
  private const val DRAFT_MAX_AGE_MS = 7L * 24 * 60 * 60 * 1000
  private const val TAG = "SoundThemes"

  /** The formats Android can play, as file extensions. */
  val EXTENSIONS = setOf("wav", "ogg", "oga", "opus", "mp3", "flac", "m4a", "aac")

  /** License, readme and credits files, which stay with the theme when it is shared again. */
  private val DOCUMENT = Regex("(license|licence|copying|readme|notice|authors|credits)(\\.(txt|md))?")

  /** The IDs that [idFor] gives. */
  private val THEME_ID = Regex("[a-z0-9][a-z0-9-]{0,59}")

  enum class Result {
    OK,
    TOO_LARGE,
    NOT_AUDIO,
    FAILED,
  }

  /** Thrown when a file is not a sound theme, with a message for the person installing it. */
  class NotAThemeException(message: String) : Exception(message)

  /** The braille keyboard's open, close, and typing sounds. */
  private val BRAILLE_KEYBOARD_SOUNDS =
    listOf(
      FeedbackItem("braille_keyboard_opened", R.string.theme_sound_braille_opened),
      FeedbackItem("braille_keyboard_closed", R.string.theme_sound_braille_closed),
      FeedbackItem("braille_keyboard_character", R.string.theme_sound_braille_character),
      FeedbackItem("braille_keyboard_space", R.string.theme_sound_braille_space),
      FeedbackItem("braille_keyboard_delete", R.string.theme_sound_braille_delete),
      FeedbackItem("braille_keyboard_new_line", R.string.theme_sound_braille_new_line),
    )

  /**
   * The tone of a volume step, which plays only with Volume change feedback set to a tone. Karsa's
   * own tone is generated, and res/raw/volume_change.wav, the same tone, is only for previews.
   */
  const val VOLUME_CHANGE = "volume_change"

  private val VOLUME_CHANGE_SOUND = FeedbackItem(VOLUME_CHANGE, R.string.theme_sound_volume_change)

  /** Every sound a theme can replace, in the order the settings show them. */
  @JvmStatic
  val SOUNDS: List<FeedbackItem>
    get() = IndividualFeedbackSettings.SOUNDS + VOLUME_CHANGE_SOUND + BRAILLE_KEYBOARD_SOUNDS

  val SOUND_KEYS: Set<String>
    get() = SOUNDS.map { it.key }.toSet()

  /**
   * The items with several sounds, like the eight notes of the circle menu, by the names of those
   * sounds. A theme can replace one of them with a file of its own name, such as radial_menu_3.ogg,
   * which plays instead of the item's file for that sound.
   */
  val PARTS: Map<String, FeedbackItem>
    get() =
      SOUNDS.filter { it.resourceNames.size > 1 }
        .flatMap { item -> item.resourceNames.map { it to item } }
        .toMap()

  /** The names of the vibrations a theme can replace. */
  val VIBRATION_NAMES: Set<String>
    get() = SoundVibrations.themeNames(IndividualFeedbackSettings.SOUNDS.map { it.key })

  // ---------------------------------------------------------------------------------------------
  // Installed themes

  /** The installed themes, Karsa's and built-in themes first and then by name. */
  @JvmStatic
  fun installed(context: Context): List<SoundTheme> {
    removeOrphanDraftPreferences(context)
    val voiceOver = ensureBuiltInVoiceOver(context)
    val themes =
      themesDirectory(context)
        .listFiles()
        .orEmpty()
        .filter { it.isDirectory && it.name != BACKTALK && it.name != VOICEOVER }
        .mapNotNull { directory ->
          if (directory.name.startsWith(STAGING_PREFIX)) {
            // Left over from an install that never finished, or a draft no longer edited, unless one
            // is still going on. The editor updates a draft's time whenever it is used.
            val isDraft = draftPreferencesFile(context, directory.name).isFile
            val maxAge = if (isDraft) DRAFT_MAX_AGE_MS else STAGING_MAX_AGE_MS
            if (System.currentTimeMillis() - directory.lastModified() > maxAge) {
              if (isDraft) discardDraft(context, directory.name) else directory.deleteRecursively()
            }
            null
          } else {
            read(directory)
          }
        }
        .sortedBy { it.manifest.name.lowercase(Locale.getDefault()) }
    return listOfNotNull(backtalk(context), voiceOver) + themes
  }

  /**
   * Ensures built-in themes exist and redirects users of the legacy imported VO theme to the
   * built-in VoiceOver theme.
   */
  @JvmStatic
  fun migrateLegacyThemes(context: Context, prefs: SharedPreferences) {
    ensureBuiltInVoiceOver(context) ?: return
    val dir = themesDirectory(context)
    val legacyDirs =
      dir
        .listFiles()
        .orEmpty()
        .filter { it.isDirectory && isLegacyVoiceOverDir(it) }
    val active = activeId(prefs)
    val activeIsLegacy =
      active == LEGACY_VO_ID || legacyDirs.any { it.name == active }
    if (activeIsLegacy) {
      prefs
        .edit()
        .putString(PREF_ACTIVE, VOICEOVER)
        .putLong(PREF_CHANGED, System.currentTimeMillis())
        .apply()
    }
    for (legacy in legacyDirs) {
      legacy.deleteRecursively()
    }
  }

  private fun isLegacyVoiceOverDir(directory: File): Boolean {
    if (directory.name == LEGACY_VO_ID) return true
    if (!LEGACY_VO_IDS.matches(directory.name)) return false
    val manifest = read(directory)?.manifest ?: return false
    val author = manifest.author?.trim()?.lowercase(Locale.ROOT)
    return author == null || author in LEGACY_VO_AUTHORS
  }

  private fun ensureBuiltInVoiceOver(context: Context): SoundTheme? {
    val target = File(themesDirectory(context), VOICEOVER)
    read(target)?.let { existing ->
      if (isBuiltInVoiceOverUpToDate(target)) return existing
      return syncBuiltInVoiceOver(context, target) ?: existing
    }
    synchronized(builtInLock) {
      read(target)?.let { existing ->
        if (isBuiltInVoiceOverUpToDate(target)) return existing
        return syncBuiltInVoiceOverLocked(context, target, existing) ?: existing
      }
      val staging = File(themesDirectory(context), "${STAGING_PREFIX}voiceover-${UUID.randomUUID()}")
      if (!staging.mkdirs()) return null
      try {
        val validKeys = SOUND_KEYS + PARTS.keys
        var hasManifest = false
        context.assets.open(VOICEOVER_ASSET).use { asset ->
          ZipInputStream(asset).use { zip ->
            while (true) {
              val entry = zip.nextEntry ?: break
              if (entry.isDirectory) continue
              val name = entry.name.substringAfterLast('/')
              when {
                name == SoundThemeManifest.FILE_NAME -> {
                  val bytes = readLimited(zip, MAX_DOCUMENT_BYTES)
                  File(staging, SoundThemeManifest.FILE_NAME).writeBytes(bytes)
                  hasManifest = true
                }
                parseSoundName(name) != null -> {
                  val (key, ext) = parseSoundName(name)!!
                  if (key in validKeys) {
                    val outFile = File(staging, fileName(key, ext, BUILTIN_VOICEOVER_STAMP))
                    outFile.outputStream().use { out -> zip.copyTo(out) }
                  }
                }
              }
            }
          }
        }
        if (!hasManifest) {
          staging.deleteRecursively()
          return null
        }
        File(staging, BUILTIN_VERSION_FILE).writeText(BUILTIN_VOICEOVER_VERSION.toString())
        target.deleteRecursively()
        if (!staging.renameTo(target)) {
          staging.deleteRecursively()
          return null
        }
        return read(target)
      } catch (e: Throwable) {
        LogUtils.w(TAG, "Cannot unpack built-in VoiceOver theme: %s", e)
        staging.deleteRecursively()
        return null
      }
    }
  }

  private fun isBuiltInVoiceOverUpToDate(target: File): Boolean {
    val marker = File(target, BUILTIN_VERSION_FILE)
    return marker.isFile && marker.readText().trim().toIntOrNull() == BUILTIN_VOICEOVER_VERSION
  }

  private fun syncBuiltInVoiceOver(context: Context, target: File): SoundTheme? =
    synchronized(builtInLock) {
      val existing = read(target) ?: return null
      if (isBuiltInVoiceOverUpToDate(target)) return existing
      syncBuiltInVoiceOverLocked(context, target, existing)
    }

  private fun syncBuiltInVoiceOverLocked(
    context: Context,
    target: File,
    existing: SoundTheme,
  ): SoundTheme? {
    // Only unpack newly shipped built-in sounds; preserve user overrides and explicit "none" entries.
    val validKeys = SOUND_KEYS + PARTS.keys
    val preservedKeys =
      soundFiles(existing).keys + partFiles(existing).keys + existing.manifest.sounds.keys
    return try {
      context.assets.open(VOICEOVER_ASSET).use { asset ->
        ZipInputStream(asset).use { zip ->
          while (true) {
            val entry = zip.nextEntry ?: break
            if (entry.isDirectory) continue
            val name = entry.name.substringAfterLast('/')
            val parsed = parseSoundName(name) ?: continue
            val (key, ext) = parsed
            if (key in validKeys && key !in preservedKeys) {
              val outFile = File(target, fileName(key, ext, BUILTIN_VOICEOVER_STAMP))
              outFile.outputStream().use { out -> zip.copyTo(out) }
            }
          }
        }
      }
      File(target, BUILTIN_VERSION_FILE).writeText(BUILTIN_VOICEOVER_VERSION.toString())
      read(target)
    } catch (e: Throwable) {
      LogUtils.w(TAG, "Cannot update built-in VoiceOver theme: %s", e)
      null
    }
  }

  @JvmStatic fun activeId(prefs: SharedPreferences): String = prefs.getString(PREF_ACTIVE, BACKTALK)!!

  /** The theme in use, or Backtalk's if the one in use is gone. */
  @JvmStatic
  fun active(context: Context, prefs: SharedPreferences): SoundTheme =
    theme(context, activeId(prefs)) ?: backtalk(context)

  /**
   * The theme whose sounds and settings [prefs] change: the theme in use, or a draft. A draft that
   * is gone is never replaced by Backtalk's theme, so that its changes cannot go there.
   */
  @Throws(IOException::class)
  private fun edited(context: Context, prefs: SharedPreferences): SoundTheme {
    val id = activeId(prefs)
    return theme(context, id)
      ?: if (isDraft(id)) throw IOException("Theme draft is missing") else backtalk(context)
  }

  @JvmStatic fun isDraft(id: String): Boolean = id.startsWith(STAGING_PREFIX)

  /** Whether the draft [id] still exists, and marks it as in use so that it is kept. */
  fun touchDraft(context: Context, id: String): Boolean {
    val directory = File(themesDirectory(context), id)
    if (!File(directory, SoundThemeManifest.FILE_NAME).isFile) return false
    directory.setLastModified(System.currentTimeMillis())
    return true
  }

  @JvmStatic
  fun theme(context: Context, id: String): SoundTheme? =
    when (id) {
      BACKTALK -> backtalk(context)
      VOICEOVER -> ensureBuiltInVoiceOver(context)
      else -> read(File(themesDirectory(context), id))
    }

  /** The sound files of [theme], by item key. */
  @JvmStatic
  fun soundFiles(theme: SoundTheme): Map<String, File> = storedFiles(theme, SOUND_KEYS)

  /** The files of [theme] for single sounds of an item with several, by the names in [PARTS]. */
  fun partFiles(theme: SoundTheme): Map<String, File> = storedFiles(theme, PARTS.keys)

  private fun storedFiles(theme: SoundTheme, keys: Set<String>): Map<String, File> =
    theme.directory
      .listFiles()
      .orEmpty()
      .mapNotNull { file -> keyOfFile(file.name)?.takeIf { it in keys }?.let { it to file } }
      .toMap()

  /** The files of [theme] for [item]: its own and those of its single sounds. */
  private fun filesOf(theme: SoundTheme, item: FeedbackItem): List<File> {
    val parts = partFiles(theme)
    return listOfNotNull(soundFiles(theme)[item.key]) + item.resourceNames.mapNotNull { parts[it] }
  }

  /** The custom sound of [item] in the theme in use, or null if it plays Backtalk's sound. */
  @JvmStatic
  fun soundFile(context: Context, prefs: SharedPreferences, item: FeedbackItem): File? =
    filesOf(edited(context, prefs), item).firstOrNull()

  /** Whether [item] plays no sound in the theme in use. */
  @JvmStatic
  fun isNone(context: Context, prefs: SharedPreferences, item: FeedbackItem): Boolean =
    isNone(active(context, prefs), item)

  /** Whether [item] plays no sound in [theme], as it is set to "none". */
  @JvmStatic
  fun isNone(theme: SoundTheme, item: FeedbackItem): Boolean =
    theme.manifest.sounds[item.key] == SoundThemeManifest.NONE

  /** The item whose sound [item] inherits when unset in a theme, or null if it has its own. */
  @JvmStatic
  fun fallbackItem(item: FeedbackItem): FeedbackItem? {
    val fallbackKey = SoundVibrations.FALLBACK_SOUNDS[item.key] ?: return null
    return SOUNDS.firstOrNull { it.key == fallbackKey }
  }

  /** Whether [item] plays a built-in sound in Karsa's default theme when unset. */
  @JvmStatic
  fun hasDefaultSound(item: FeedbackItem): Boolean = item.key !in DEFAULT_SILENT_SOUNDS

  /** Whether [item] effectively plays no sound in [theme], including via its fallback or silent default. */
  @JvmStatic
  fun effectiveIsNone(theme: SoundTheme, item: FeedbackItem): Boolean =
    when {
      isNone(theme, item) -> true
      filesOf(theme, item).isNotEmpty() -> false
      !hasDefaultSound(item) -> true
      else -> fallbackItem(item)?.let { effectiveIsNone(theme, it) } ?: false
    }

  /** The custom sound file [item] plays in [theme], following its fallback when unset. */
  @JvmStatic
  fun effectiveSoundFile(theme: SoundTheme, item: FeedbackItem): File? =
    when {
      isNone(theme, item) -> null
      else ->
        filesOf(theme, item).firstOrNull()
          ?: fallbackItem(item)?.let { effectiveSoundFile(theme, it) }
    }

  // Keep shipped patterns out of the editable manifest and user backups.
  private var voiceOverPatterns: Map<String, IntArray>? = null

  @Synchronized
  private fun voiceOverPatterns(context: Context): Map<String, IntArray> {
    voiceOverPatterns?.let { return it }
    return try {
      val text = context.assets.open("voiceover_haptics.json").bufferedReader().use { it.readText() }
      SoundThemeManifest.parse(text, VIBRATION_NAMES + VOLUME_CHANGE, VOICEOVER)
        .vibrationPatterns()
        .also { voiceOverPatterns = it }
    } catch (e: IOException) {
      LogUtils.w(TAG, "Cannot read VoiceOver haptics: %s", e)
      emptyMap()
    } catch (e: JSONException) {
      LogUtils.w(TAG, "Invalid VoiceOver haptics: %s", e)
      emptyMap()
    }
  }

  /**
   * The sounds and vibrations of the theme in use. An item with several sounds, like the circle
   * menu, plays its theme sound and vibration for all of them.
   */
  @JvmStatic
  fun feedback(context: Context, prefs: SharedPreferences): ThemeFeedback {
    val theme = active(context, prefs)
    val items = SOUNDS.associateBy { it.key }
    val paths = HashMap<String, String>()
    for ((key, file) in soundFiles(theme)) {
      items[key]?.resourceNames?.forEach { paths[it] = file.path }
    }
    // A single sound's own file comes before its item's.
    for ((name, file) in partFiles(theme)) paths[name] = file.path
    for ((key, value) in theme.manifest.sounds) {
      if (value == SoundThemeManifest.NONE) {
        items[key]?.resourceNames?.forEach { paths[it] = SoundThemeManifest.NONE }
      }
    }
    for ((key, fallback) in SoundVibrations.FALLBACK_SOUNDS) {
      if (key !in paths) {
        paths[fallback]?.let { paths[key] = it }
      }
    }
    val overrides = theme.manifest.vibrationPatterns()
    val vibrations =
      SoundVibrations.playedAs(
        if (theme.id == VOICEOVER) voiceOverPatterns(context) + overrides else overrides,
        items.mapValues { it.value.resourceNames },
      )
    return ThemeFeedback(paths, vibrations)
  }

  /**
   * Puts the theme [id] in use, with its settings. Unless [saveCurrent] is false, the settings of
   * the theme in use until now are saved to it first.
   */
  @JvmStatic
  @JvmOverloads
  fun activate(
    context: Context,
    prefs: SharedPreferences,
    id: String,
    saveCurrent: Boolean = true,
  ) {
    if (saveCurrent) saveSettings(context, prefs)
    val theme = theme(context, id) ?: return
    val manifest = theme.manifest
    prefs
      .edit()
      .putString(PREF_ACTIVE, theme.id)
      .putBoolean(
        ControlSoundsSettings.PREF_ON,
        manifest.controlSounds
          ?: (soundFiles(theme).keys + manifest.vibrations.keys).any { it in ControlSounds.SOUNDS },
      )
      .putString(
        ControlSoundsSettings.PREF_3D,
        manifest.audio3d ?: ControlSoundsSettings.VALUE_3D_WITH_HEADPHONES,
      )
      .putBoolean(
        ControlSoundsSettings.PREF_SPEAK_ROLES,
        manifest.speakRoles ?: ControlSoundsSettings.speakRolesDefault(theme.id),
      )
      .putLong(PREF_CHANGED, System.currentTimeMillis())
      .apply()
  }

  /** Saves the control sounds, 3D audio and kind of control settings to the theme in use. */
  @JvmStatic
  fun saveSettings(context: Context, prefs: SharedPreferences) {
    val theme = edited(context, prefs)
    val manifest =
      theme.manifest.copy(
        controlSounds = if (isDraft(theme.id) && !prefs.contains(ControlSoundsSettings.PREF_ON))
          theme.manifest.controlSounds else ControlSoundsSettings.isOn(prefs),
        audio3d =
          if (isDraft(theme.id) && !prefs.contains(ControlSoundsSettings.PREF_3D))
            theme.manifest.audio3d else prefs.getString(ControlSoundsSettings.PREF_3D, ControlSoundsSettings.VALUE_3D_WITH_HEADPHONES),
        speakRoles =
          if (isDraft(theme.id) && !prefs.contains(ControlSoundsSettings.PREF_SPEAK_ROLES)) {
            theme.manifest.speakRoles
          } else {
            prefs.getBoolean(
              ControlSoundsSettings.PREF_SPEAK_ROLES,
              theme.manifest.speakRoles ?: ControlSoundsSettings.speakRolesDefault(theme.id),
            )
          },
      )
    if (manifest != theme.manifest) write(theme.copy(manifest = manifest))
  }

  /** An unpublished theme kept separate from the active theme. */
  fun createDraft(context: Context, manifest: SoundThemeManifest): SoundTheme {
    val id = STAGING_PREFIX + java.util.UUID.randomUUID()
    val theme = SoundTheme(id, manifest, File(themesDirectory(context), id))
    write(theme)
    return theme
  }

  fun draftPreferencesName(id: String): String = "theme_editor_$id"

  /** Publishes a draft without overwriting an installed theme. */
  @Throws(IOException::class)
  fun saveDraft(context: Context, id: String): SoundTheme {
    require(id.startsWith(STAGING_PREFIX))
    val draft = theme(context, id) ?: throw IOException("Theme draft is missing")
    val target = File(themesDirectory(context), idFor(draft.manifest.name))
    if (target.exists()) throw DuplicateThemeException()
    if (!draft.directory.renameTo(target)) throw IOException("Cannot save theme")
    clearDraftPreferences(context, id)
    return draft.copy(id = target.name, directory = target)
  }

  /** Discards both draft files and the editor's temporary preferences. */
  fun discardDraft(context: Context, id: String) {
    require(id.startsWith(STAGING_PREFIX))
    File(themesDirectory(context), id).deleteRecursively()
    clearDraftPreferences(context, id)
  }

  private fun removeOrphanDraftPreferences(context: Context) {
    val storage = context.createDeviceProtectedStorageContext()
    File(storage.dataDir, "shared_prefs").listFiles().orEmpty()
      .filter { it.name.startsWith("theme_editor_$STAGING_PREFIX") && it.extension == "xml" }
      .forEach { file ->
        val id = file.nameWithoutExtension.removePrefix("theme_editor_")
        if (!File(themesDirectory(context), id).isDirectory) clearDraftPreferences(context, id)
      }
  }

  private fun draftPreferencesFile(context: Context, id: String): File =
    File(
      context.createDeviceProtectedStorageContext().dataDir,
      "shared_prefs/${draftPreferencesName(id)}.xml",
    )

  fun renameDraft(context: Context, id: String, name: String) {
    require(id.startsWith(STAGING_PREFIX))
    val draft = theme(context, id) ?: throw IOException("Theme draft is missing")
    write(draft.copy(manifest = draft.manifest.copy(name = name)))
  }

  class DuplicateThemeException : IOException()

  private fun clearDraftPreferences(context: Context, id: String) {
    val storage = context.createDeviceProtectedStorageContext()
    val name = draftPreferencesName(id)
    // Finish any pending apply() writes before deleting the file, so they cannot recreate it.
    storage.getSharedPreferences(name, Context.MODE_PRIVATE).edit().clear().commit()
    storage.deleteSharedPreferences(name)
  }

  /** Removes the theme [id], and puts Backtalk's theme in use if it was in use. */
  @JvmStatic
  fun delete(context: Context, prefs: SharedPreferences, id: String) {
    if (id == BACKTALK || id == VOICEOVER) return
    if (activeId(prefs) == id) activate(context, prefs, BACKTALK, saveCurrent = false)
    File(themesDirectory(context), id).deleteRecursively()
  }

  // ---------------------------------------------------------------------------------------------
  // Sounds of the theme in use

  /** Makes [input], a file whose name ends in [extension], the sound of [item]. */
  fun setSound(
    context: Context,
    prefs: SharedPreferences,
    item: FeedbackItem,
    input: InputStream,
    extension: String,
  ): Result {
    val theme = edited(context, prefs)
    theme.directory.mkdirs()
    val old = filesOf(theme, item)
    val file = File(theme.directory, fileName(item.key, extension, System.currentTimeMillis()))
    val result = copySound(input, file, MAX_SOUND_BYTES)
    if (result != Result.OK) return result
    old.forEach { it.delete() }
    if (item.key in theme.manifest.sounds) {
      write(theme.copy(manifest = theme.manifest.copy(sounds = theme.manifest.sounds - item.key)))
    }
    changed(prefs)
    return Result.OK
  }

  /** Sets [item] to play no sound in the theme in use. */
  fun setNone(context: Context, prefs: SharedPreferences, item: FeedbackItem) {
    val theme = edited(context, prefs)
    theme.directory.mkdirs()
    filesOf(theme, item).forEach { it.delete() }
    val updated = theme.manifest.copy(sounds = theme.manifest.sounds + (item.key to SoundThemeManifest.NONE))
    write(theme.copy(manifest = updated))
    changed(prefs)
  }

  /** Makes [item] play Backtalk's sound again in the theme in use. */
  fun removeSound(context: Context, prefs: SharedPreferences, item: FeedbackItem) {
    val theme = edited(context, prefs)
    filesOf(theme, item).forEach { it.delete() }
    if (item.key in theme.manifest.sounds) {
      write(theme.copy(manifest = theme.manifest.copy(sounds = theme.manifest.sounds - item.key)))
    }
    changed(prefs)
  }

  /** Makes every item play Backtalk's sound again in the theme in use. */
  fun removeAllSounds(context: Context, prefs: SharedPreferences) {
    val theme = edited(context, prefs)
    (soundFiles(theme).values + partFiles(theme).values).forEach { it.delete() }
    if (theme.manifest.sounds.isNotEmpty()) {
      write(theme.copy(manifest = theme.manifest.copy(sounds = emptyMap())))
    }
    changed(prefs)
  }

  private fun changed(prefs: SharedPreferences) {
    prefs.edit().putLong(PREF_CHANGED, System.currentTimeMillis()).apply()
  }

  // ---------------------------------------------------------------------------------------------
  // Theme files

  /** Saves the theme [id] as a theme file, and returns how many sounds it has. */
  @Throws(IOException::class)
  fun export(context: Context, prefs: SharedPreferences, id: String, output: OutputStream): Int {
    if (id == activeId(prefs)) saveSettings(context, prefs)
    val theme = theme(context, id) ?: throw IOException("No theme $id")
    var count = 0
    ZipOutputStream(output).use { zip ->
      zip.putNextEntry(ZipEntry(SoundThemeManifest.FILE_NAME))
      zip.write(theme.manifest.toJson().toByteArray())
      zip.closeEntry()
      val sounds = soundFiles(theme)
      for (item in SOUNDS) {
        val file = sounds[item.key] ?: continue
        zip.putNextEntry(ZipEntry("${item.key}.${file.extension}"))
        file.inputStream().use { it.copyTo(zip) }
        zip.closeEntry()
        count++
      }
      for ((name, file) in partFiles(theme)) {
        zip.putNextEntry(ZipEntry("$name.${file.extension}"))
        file.inputStream().use { it.copyTo(zip) }
        zip.closeEntry()
      }
      theme.directory.listFiles().orEmpty().filter { isDocument(it.name) }.forEach { file ->
        zip.putNextEntry(ZipEntry(file.name))
        file.inputStream().use { it.copyTo(zip) }
        zip.closeEntry()
      }
    }
    return count
  }

  /**
   * Unpacks the theme file [zip] so it can be installed. [fallbackName] names a theme without a
   * theme.json, such as a ZIP file of sounds alone.
   */
  @Throws(IOException::class, NotAThemeException::class)
  fun stage(context: Context, zip: File, fallbackName: String): StagedTheme {
    val items = SOUNDS.associateBy { it.key }
    val parts = PARTS
    val staging = File(themesDirectory(context), STAGING_PREFIX + UUID.randomUUID())
    staging.mkdirs()
    try {
      ZipFile(zip).use { file ->
        // Counted while listed: a 60 MB zip can name a million files.
        val entries = ArrayList<ZipEntry>()
        val listed = file.entries()
        while (listed.hasMoreElements()) {
          val entry = listed.nextElement()
          if (entry.isDirectory) continue
          if (entries.size >= MAX_ENTRIES) throw NotAThemeException("too many files")
          entries += entry
        }
        val layout = ThemeLayout.of(entries.map { it.name })
        val manifest =
          layout.manifest?.let { path ->
            val text =
              file.getInputStream(file.getEntry(path)).use {
                String(readLimited(it, MAX_DOCUMENT_BYTES), Charsets.UTF_8)
              }
            try {
              SoundThemeManifest.parse(text, VIBRATION_NAMES, fallbackName, SOUND_KEYS)
            } catch (e: JSONException) {
              throw NotAThemeException("theme.json: ${e.message}")
            }
          } ?: SoundThemeManifest(name = fallbackName)

        val sounds = LinkedHashSet<String>()
        // The names of the sound files staged, items' and single sounds' alike.
        val staged = HashSet<String>()
        val skipped = ArrayList<String>()
        var total = 0L
        for ((path, role) in layout.files) {
          val name = path.substringAfterLast('/')
          when (role) {
            ThemeLayout.Role.SOUND -> {
              val (key, extension) = parseSoundName(name)!!
              if (key !in items && key !in parts) {
                skipped += "$name: there is no sound called $key"
                continue
              }
              val target = File(staging, fileName(key, extension, System.currentTimeMillis()))
              // Every byte read counts toward the theme's total, even of sounds that are refused,
              // so that a small ZIP of many large, refused sounds cannot write and check gigabytes.
              val counted = CountingInputStream(file.getInputStream(file.getEntry(path)))
              val result = counted.use { copySound(it, target, MAX_SOUND_BYTES) }
              total += counted.count
              when (result) {
                Result.OK -> {
                  // A theme with two files for one sound keeps the last.
                  if (!staged.add(key)) {
                    staging.listFiles().orEmpty()
                      .filter { keyOfFile(it.name) == key && it != target }
                      .forEach { it.delete() }
                  }
                  sounds += parts[key]?.key ?: key
                }
                Result.TOO_LARGE -> skipped += "$name: larger than 5 MB"
                else -> skipped += "$name: Android can't play it"
              }
            }
            ThemeLayout.Role.DOCUMENT -> {
              val target = File(staging, name.lowercase(Locale.ROOT))
              file.getInputStream(file.getEntry(path)).use { input ->
                target.writeBytes(readLimited(input, MAX_DOCUMENT_BYTES))
              }
              total += target.length()
            }
          }
          if (total > MAX_THEME_BYTES) throw NotAThemeException("larger than 50 MB")
        }
        if (layout.manifest == null && sounds.isEmpty()) {
          throw NotAThemeException(
            "it has no theme.json and no sounds named after Karsa's, such as focus.wav"
          )
        }
        File(staging, SoundThemeManifest.FILE_NAME).writeText(manifest.toJson())
        return StagedTheme(
          id = idFor(manifest.name),
          manifest = manifest,
          directory = staging,
          sounds =
            SOUNDS.filter { it.key in sounds || manifest.sounds[it.key] == SoundThemeManifest.NONE },
          skipped =
            skipped +
              manifest.warnings +
              manifest.sounds.keys.filter { it in sounds }
                .map { "sounds.$it: set to none, so the sound file for it is not played" },
        )
      }
    } catch (e: Throwable) {
      staging.deleteRecursively()
      throw e
    }
  }

  /** Throws away a theme that was not installed. */
  fun discard(staged: StagedTheme) {
    staged.directory.deleteRecursively()
  }

  /** Whether installing [staged] replaces an installed theme of the same name. */
  fun replacesInstalled(context: Context, staged: StagedTheme): Boolean =
    File(themesDirectory(context), staged.id).isDirectory

  /** Installs [staged], replacing a theme of the same name, and puts it in use if [use]. */
  @Throws(IOException::class)
  fun install(context: Context, prefs: SharedPreferences, staged: StagedTheme, use: Boolean) {
    val target = File(themesDirectory(context), staged.id)
    val wasActive = activeId(prefs) == staged.id
    if (use && !wasActive) saveSettings(context, prefs)
    target.deleteRecursively()
    if (!staged.directory.renameTo(target)) {
      staged.directory.deleteRecursively()
      throw IOException("Cannot install theme ${staged.id}")
    }
    if (use || wasActive) {
      // The theme's settings replace those of the theme it replaces.
      activate(context, prefs, staged.id, saveCurrent = false)
    }
  }

  /** Whether [id] can name an installed theme in a settings file: Backtalk's or a name's [idFor]. */
  @JvmStatic fun isThemeId(id: String): Boolean = id == BACKTALK || THEME_ID.matches(id)

  /**
   * Installs [staged] as the theme [id], replacing a theme with that ID, without changing which
   * theme is in use or its settings, for Import settings.
   */
  @Throws(IOException::class)
  fun restore(context: Context, staged: StagedTheme, id: String) {
    if (!isThemeId(id)) {
      staged.directory.deleteRecursively()
      throw IOException("Bad theme ID $id")
    }
    val target = File(themesDirectory(context), id)
    target.deleteRecursively()
    if (!staged.directory.renameTo(target)) {
      staged.directory.deleteRecursively()
      throw IOException("Cannot install theme $id")
    }
  }

  /** The themes to save in a settings file: user themes, plus built-in themes if customized. */
  fun backedUp(context: Context): List<SoundTheme> =
    installed(context).filter { theme ->
      when (theme.id) {
        BACKTALK -> theme.directory.listFiles().orEmpty().isNotEmpty()
        VOICEOVER -> isVoiceOverCustomized(theme)
        else -> true
      }
    }

  private fun isVoiceOverCustomized(theme: SoundTheme): Boolean {
    if (theme.manifest.sounds.isNotEmpty() || theme.manifest.vibrations.isNotEmpty()) return true
    return theme.directory
      .listFiles()
      .orEmpty()
      .any { file ->
        val parts = file.name.split('.')
        parts.size == 3 && parts[2] in EXTENSIONS && parts[1] != BUILTIN_VOICEOVER_STAMP.toString()
      }
  }

  /** Has the service read the theme in use again, after Import settings replaced themes. */
  fun reload(prefs: SharedPreferences) = changed(prefs)

  // ---------------------------------------------------------------------------------------------
  // Names

  /** Returns the item key and extension of a sound file called [name], or null if it is not one. */
  @JvmStatic
  fun parseSoundName(name: String): Pair<String, String>? {
    if (name.startsWith(".") || !name.contains('.')) return null
    val extension = name.substringAfterLast('.').lowercase(Locale.ROOT)
    if (extension !in EXTENSIONS) return null
    return name.substringBeforeLast('.').lowercase(Locale.ROOT) to extension
  }

  @JvmStatic
  fun isDocument(name: String): Boolean = DOCUMENT.matches(name.lowercase(Locale.ROOT))

  /** Returns the extension of a sound file called [name], or null if it is not a known format. */
  @JvmStatic
  fun extensionOf(name: String?): String? =
    name?.substringAfterLast('.', "")?.lowercase(Locale.ROOT)?.takeIf { it in EXTENSIONS }

  @JvmStatic
  fun fileName(key: String, extension: String, stamp: Long): String = "$key.$stamp.$extension"

  /** Returns the item key of a stored sound file, or null if the name is not one. */
  @JvmStatic
  fun keyOfFile(name: String): String? {
    val parts = name.split('.')
    return if (parts.size == 3 && parts[0].isNotEmpty() && parts[2] in EXTENSIONS) parts[0]
    else null
  }

  /**
   * The folder name of a theme, from its name, so that a theme of the same name replaces it. It is
   * never Backtalk's own.
   */
  @JvmStatic
  fun idFor(name: String): String {
    val slug =
      name.lowercase(Locale.ROOT).replace(Regex("[^a-z0-9]+"), "-").trim('-').take(60).ifEmpty {
        "theme"
      }
    return if (slug == BACKTALK || slug == VOICEOVER) "$slug-theme" else slug
  }

  // ---------------------------------------------------------------------------------------------
  // Storage

  private fun backtalk(context: Context): SoundTheme {
    val directory = File(themesDirectory(context), BACKTALK)
    val stored = read(directory)
    val manifest = stored?.manifest ?: SoundThemeManifest(name = BACKTALK_NAME)
    return SoundTheme(
      BACKTALK,
      manifest,
      directory,
    )
  }

  private fun read(directory: File): SoundTheme? {
    val file = File(directory, SoundThemeManifest.FILE_NAME)
    if (!file.isFile) return null
    return try {
      SoundTheme(
        directory.name,
        SoundThemeManifest.parse(file.readText(), VIBRATION_NAMES, directory.name, SOUND_KEYS),
        directory,
      )
    } catch (e: JSONException) {
      LogUtils.w(TAG, "Cannot read theme %s: %s", directory.name, e)
      null
    } catch (e: IOException) {
      LogUtils.w(TAG, "Cannot read theme %s: %s", directory.name, e)
      null
    }
  }

  private fun write(theme: SoundTheme) {
    theme.directory.mkdirs()
    File(theme.directory, SoundThemeManifest.FILE_NAME).writeText(theme.manifest.toJson())
  }

  /** An input stream that counts the bytes read from it. */
  private class CountingInputStream(input: InputStream) : FilterInputStream(input) {
    var count = 0L
      private set

    override fun read(): Int = super.read().also { if (it >= 0) count++ }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int =
      super.read(buffer, offset, length).also { if (it > 0) count += it }
  }

  /** Copies a sound into [file], keeping it only if it is small enough and Android can play it. */
  private fun copySound(input: InputStream, file: File, maxBytes: Long): Result {
    try {
      file.outputStream().use { output ->
        val buffer = ByteArray(64 * 1024)
        var total = 0L
        while (true) {
          val count = input.read(buffer)
          if (count < 0) break
          total += count
          if (total > maxBytes) {
            output.close()
            file.delete()
            return Result.TOO_LARGE
          }
          output.write(buffer, 0, count)
        }
      }
    } catch (e: IOException) {
      LogUtils.w(TAG, "Cannot copy sound: %s", e)
      file.delete()
      return Result.FAILED
    }
    if (!isAudio(file)) {
      file.delete()
      return Result.NOT_AUDIO
    }
    return Result.OK
  }

  private fun readLimited(input: InputStream, maxBytes: Long): ByteArray {
    val bytes = input.readNBytesCompat(maxBytes + 1)
    if (bytes.size > maxBytes) throw NotAThemeException("a text file is larger than 1 MB")
    return bytes
  }

  private fun InputStream.readNBytesCompat(limit: Long): ByteArray {
    val out = java.io.ByteArrayOutputStream()
    val buffer = ByteArray(16 * 1024)
    while (out.size() < limit) {
      val count = read(buffer, 0, minOf(buffer.size.toLong(), limit - out.size()).toInt())
      if (count < 0) break
      out.write(buffer, 0, count)
    }
    return out.toByteArray()
  }

  private fun isAudio(file: File): Boolean {
    val extractor = MediaExtractor()
    return try {
      extractor.setDataSource(file.path)
      (0 until extractor.trackCount).any {
        extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true
      }
    } catch (e: Exception) {
      false
    } finally {
      extractor.release()
    }
  }

  private fun themesDirectory(context: Context): File {
    val storage = ContextCompat.createDeviceProtectedStorageContext(context) ?: context
    return File(storage.filesDir, DIRECTORY).apply { mkdirs() }
  }

  /** The name of Backtalk's theme in theme files, which the settings show translated. */
  private const val BACKTALK_NAME = "Backtalk"
}

/**
 * Which files of a theme file are used. The theme is the folder that holds theme.json, so that a
 * ZIP file of a whole repository, which puts everything in one folder, works too. Without a
 * theme.json, sounds from any folder are used.
 */
data class ThemeLayout(val manifest: String?, val files: Map<String, Role>) {
  enum class Role {
    SOUND,
    DOCUMENT,
  }

  companion object {
    @JvmStatic
    fun of(paths: List<String>): ThemeLayout {
      val usable = paths.filter { path -> path.split('/').none { it == "__MACOSX" } }
      val manifest =
        usable
          .filter { it.substringAfterLast('/') == SoundThemeManifest.FILE_NAME }
          .minByOrNull { it.count { c -> c == '/' } }
      val base = manifest?.substringBeforeLast('/', "")
      val files = LinkedHashMap<String, Role>()
      for (path in usable) {
        val folder = path.substringBeforeLast('/', "")
        if (base != null && folder != base) continue
        val name = path.substringAfterLast('/')
        when {
          SoundThemes.parseSoundName(name) != null -> files[path] = Role.SOUND
          (base != null || !folder.contains('/')) && SoundThemes.isDocument(name) ->
            files[path] = Role.DOCUMENT
        }
      }
      return ThemeLayout(manifest, files)
    }
  }
}
