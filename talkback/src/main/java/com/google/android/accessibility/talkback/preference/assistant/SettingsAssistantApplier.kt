/*
 * Copyright 2026 Karsa contributors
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

package com.google.android.accessibility.talkback.preference.assistant

import android.content.Context
import android.content.SharedPreferences
import android.os.Handler
import android.os.Looper
import androidx.core.content.edit
import com.google.android.accessibility.talkback.R
import com.google.android.accessibility.talkback.TalkBackService
import com.google.android.accessibility.talkback.backup.SettingsBackup
import com.google.android.accessibility.talkback.backup.SettingsProfiles
import com.google.android.accessibility.talkback.commands.Commands
import com.google.android.accessibility.talkback.gesture.GestureLayout
import com.google.android.accessibility.talkback.gesture.GestureShortcutMapping
import com.google.android.accessibility.talkback.preference.base.NumberSpeechRatePreference
import com.google.android.accessibility.talkback.soundthemes.SoundThemes
import com.google.android.accessibility.talkback.soundthemes.SpatialAudio
import com.google.android.accessibility.utils.SharedPreferencesUtils
import com.google.android.accessibility.utils.output.FailoverTextToSpeech
import com.google.android.accessibility.utils.output.LongNumberFormatter
import com.google.android.accessibility.utils.output.VoiceProfiles
import org.json.JSONArray

/**
 * Validates and applies settings changes requested by Karsa Assistant, capturing a snapshot so
 * every turn can be undone in one tap.
 */
internal object SettingsAssistantApplier {

  fun apply(
    context: Context,
    response: AssistantResponse,
    catalog: List<SettingDescriptor>,
  ): ApplyResult {
    val byKey = catalog.associateBy { it.key }
    val applied = mutableListOf<AppliedChange>()
    val undoEntries = mutableListOf<UndoEntry>()
    var previousSoundThemeId: String? = null
    var previousAudio3d: String? = null
    var previousProfileId: String? = null
    var refreshKeyCombos = false

    val defaultPrefs = SharedPreferencesUtils.getSharedPreferences(context)

    for (change in response.changes) {
      if (SettingsAssistantRetriever.isBlockedKey(change.key)) continue
      val descriptor = byKey[change.key] ?: continue
      if (descriptor.kind == SettingKind.OPEN_ONLY) continue

      if (descriptor.isVirtual) {
        when (descriptor.key) {
          SettingsAssistantRetriever.KEY_SOUND_THEME -> {
            val targetId = resolveChoiceValue(descriptor, change.value) ?: continue
            val currentId = SoundThemes.activeId(defaultPrefs)
            if (currentId != targetId && SoundThemes.theme(context, targetId) != null) {
              if (previousSoundThemeId == null) {
                previousSoundThemeId = currentId
                previousAudio3d = defaultPrefs.getString(SpatialAudio.PREF_3D, null)
              }
              SoundThemes.activate(context, defaultPrefs, targetId)
              val label = descriptor.choices.firstOrNull { it.first == targetId }?.second ?: targetId
              applied += AppliedChange(descriptor.key, descriptor.title, label)
            }
          }
          SettingsAssistantRetriever.KEY_SETTINGS_PROFILE -> {
            val targetId = resolveChoiceValue(descriptor, change.value) ?: continue
            val currentId = SettingsProfiles.ready(context).manual()?.id.orEmpty()
            if (currentId != targetId) {
              if (previousProfileId == null) previousProfileId = currentId
              SettingsProfiles.switchTo(context, targetId) {}
              val label = descriptor.choices.firstOrNull { it.first == targetId }?.second ?: targetId
              applied += AppliedChange(descriptor.key, descriptor.title, label)
            }
          }
        }
        continue
      }

      if (handleSpecialKey(context, defaultPrefs, descriptor, change.value, undoEntries, applied)) {
        continue
      }

      val (prefFile, prefs, targetKey) =
        if (descriptor.isGesture) {
          val activeSet =
            defaultPrefs
              .getString(context.getString(R.string.pref_gesture_set_key), "0")
              ?.toIntOrNull() ?: 0
          val mapped =
            GestureShortcutMapping.getPrefKeyWithGestureSet(
              GestureLayout.key(defaultPrefs, descriptor.key),
              activeSet,
            )
          Triple(SettingsBackup.DEFAULT_PREFS, defaultPrefs, mapped)
        } else {
          resolvePrefs(context, descriptor.key)
        }

      when (descriptor.kind) {
        SettingKind.BOOLEAN -> {
          val boolVal = parseBoolean(change.value) ?: continue
          recordUndo(undoEntries, prefFile, prefs, targetKey)
          prefs.edit { putBoolean(targetKey, boolVal) }
          val display =
            context.getString(
              if (boolVal) R.string.settings_assistant_value_on else R.string.settings_assistant_value_off
            )
          applied += AppliedChange(descriptor.key, descriptor.title, display)
        }
        SettingKind.LIST -> {
          val value =
            if (descriptor.isGesture) {
              resolveGestureCommand(context, descriptor, change.value)
            } else {
              resolveChoiceValue(descriptor, change.value)
            } ?: continue
          recordUndo(undoEntries, prefFile, prefs, targetKey)
          prefs.edit { putString(targetKey, value) }
          val label =
            descriptor.choices.firstOrNull { it.first == value }?.second
              ?: Commands.label(context, value)
              ?: value
          applied += AppliedChange(descriptor.key, descriptor.title, label)
        }
        SettingKind.MULTI_SELECT -> {
          val values = parseStringSet(descriptor, change.value) ?: continue
          recordUndo(undoEntries, prefFile, prefs, targetKey)
          prefs.edit { putStringSet(targetKey, values) }
          val labels =
            values.mapNotNull { v -> descriptor.choices.firstOrNull { it.first == v }?.second ?: v }
          applied += AppliedChange(descriptor.key, descriptor.title, labels.joinToString(", "))
        }
        SettingKind.INT_RANGE -> {
          val raw = parseInt(change.value) ?: continue
          val min = descriptor.min ?: Int.MIN_VALUE
          val max = descriptor.max ?: Int.MAX_VALUE
          val step = (descriptor.step ?: 1).coerceAtLeast(1)
          val clamped =
            when {
              descriptor.key == FailoverTextToSpeech.PREF_ITEM_PAUSE_MS_KEY ->
                ((raw + step / 2) / step * step).coerceIn(min, max)
              descriptor.prefClassName == NumberSpeechRatePreference::class.java.name ->
                LongNumberFormatter.snapRateReductionPercent(raw)
              else -> raw.coerceIn(min, max)
            }
          recordUndo(undoEntries, prefFile, prefs, targetKey)
          prefs.edit { putInt(targetKey, clamped) }
          applied += AppliedChange(descriptor.key, descriptor.title, clamped.toString())
        }
        SettingKind.TEXT -> {
          val text = change.value?.toString()?.trim().orEmpty()
          recordUndo(undoEntries, prefFile, prefs, targetKey)
          prefs.edit { putString(targetKey, text) }
          applied += AppliedChange(descriptor.key, descriptor.title, text)
        }
        SettingKind.OPEN_ONLY -> Unit
      }

      if (descriptor.key.contains("keymap") || descriptor.key.contains("key_combo")) {
        refreshKeyCombos = true
      }
    }

    if (refreshKeyCombos) {
      refreshKeyComboModel()
    }

    val openDescriptor =
      response.openKey
        ?.takeUnless { SettingsAssistantRetriever.isBlockedKey(it) }
        ?.let { byKey[it] }

    val snapshot =
      if (
        undoEntries.isNotEmpty() ||
          previousSoundThemeId != null ||
          previousProfileId != null
      ) {
        UndoSnapshot(
          entries = undoEntries,
          previousSoundThemeId = previousSoundThemeId,
          previousAudio3d = previousAudio3d,
          previousProfileId = previousProfileId,
          refreshKeyCombos = refreshKeyCombos,
        )
      } else {
        null
      }

    return ApplyResult(applied = applied, undoSnapshot = snapshot, openDescriptor = openDescriptor)
  }

  /** Restores all keys, theme, and profile state recorded in [snapshot]. */
  fun undo(context: Context, snapshot: UndoSnapshot) {
    val defaultPrefs = SharedPreferencesUtils.getSharedPreferences(context)
    val storage = context.createDeviceProtectedStorageContext()
    val editors = HashMap<SharedPreferences, SharedPreferences.Editor>()

    for (entry in snapshot.entries.asReversed()) {
      val prefs =
        if (entry.prefFile == SettingsBackup.DEFAULT_PREFS) defaultPrefs
        else storage.getSharedPreferences(entry.prefFile, Context.MODE_PRIVATE)
      val editor = editors.getOrPut(prefs) { prefs.edit() }
      if (!entry.existed) {
        editor.remove(entry.key)
      } else {
        @Suppress("UNCHECKED_CAST")
        when (val v = entry.previousValue) {
          is Boolean -> editor.putBoolean(entry.key, v)
          is Int -> editor.putInt(entry.key, v)
          is Long -> editor.putLong(entry.key, v)
          is Float -> editor.putFloat(entry.key, v)
          is String -> editor.putString(entry.key, v)
          is Set<*> -> editor.putStringSet(entry.key, HashSet(v as Set<String>))
          else -> editor.remove(entry.key)
        }
      }
    }
    editors.values.forEach { it.commit() }

    snapshot.previousSoundThemeId?.let { prevTheme ->
      SoundThemes.activate(context, defaultPrefs, prevTheme, saveCurrent = false)
      snapshot.previousAudio3d?.let { audio3d ->
        defaultPrefs.edit { putString(SpatialAudio.PREF_3D, audio3d) }
      }
    }

    snapshot.previousProfileId?.let { prevProfile ->
      SettingsProfiles.switchTo(context, prevProfile) {}
    }

    if (snapshot.refreshKeyCombos) {
      refreshKeyComboModel()
    }
  }

  private fun handleSpecialKey(
    context: Context,
    prefs: SharedPreferences,
    descriptor: SettingDescriptor,
    rawValue: Any?,
    undoEntries: MutableList<UndoEntry>,
    applied: MutableList<AppliedChange>,
  ): Boolean {
    val rateKey = context.getString(R.string.pref_speech_rate_seekbar_key_int)
    val volumeKey = context.getString(R.string.pref_speech_volume_seekbar_key_int)
    val pitchKey = context.getString(R.string.pref_speech_pitch_seekbar_key_int)
    val soundVolumeKey = context.getString(R.string.pref_soundback_volume_seekbar_key_int)

    val value = parseInt(rawValue) ?: return false
    when (descriptor.key) {
      rateKey -> {
        val clamped = value.coerceIn(descriptor.min ?: 10, descriptor.max ?: 600)
        val rate = clamped / 100f
        val profileId = VoiceProfiles.activeId(prefs)
        if (profileId.isNotEmpty()) {
          val target = VoiceProfiles.key(profileId, VoiceProfiles.RATE)
          recordUndo(undoEntries, SettingsBackup.DEFAULT_PREFS, prefs, target)
          prefs.edit { putString(target, rate.toString()) }
        } else {
          val strKey = context.getString(R.string.pref_speech_rate_key)
          recordUndo(undoEntries, SettingsBackup.DEFAULT_PREFS, prefs, strKey)
          recordUndo(undoEntries, SettingsBackup.DEFAULT_PREFS, prefs, rateKey)
          prefs.edit {
            putString(strKey, rate.toString())
            putInt(rateKey, clamped)
          }
        }
        applied += AppliedChange(descriptor.key, descriptor.title, "$clamped%")
        return true
      }
      volumeKey -> {
        val clamped = value.coerceIn(descriptor.min ?: 0, descriptor.max ?: 100)
        val profileId = VoiceProfiles.activeId(prefs)
        if (profileId.isNotEmpty()) {
          val target = VoiceProfiles.key(profileId, VoiceProfiles.VOLUME)
          recordUndo(undoEntries, SettingsBackup.DEFAULT_PREFS, prefs, target)
          prefs.edit { putString(target, clamped.toString()) }
        } else {
          val strKey = context.getString(R.string.pref_speech_volume_key)
          recordUndo(undoEntries, SettingsBackup.DEFAULT_PREFS, prefs, strKey)
          recordUndo(undoEntries, SettingsBackup.DEFAULT_PREFS, prefs, volumeKey)
          prefs.edit {
            putString(strKey, clamped.toString())
            putInt(volumeKey, clamped)
          }
        }
        applied += AppliedChange(descriptor.key, descriptor.title, "$clamped%")
        return true
      }
      pitchKey -> {
        val clamped = value.coerceIn(descriptor.min ?: 25, descriptor.max ?: 400)
        val pitch = clamped / 100f
        val profileId = VoiceProfiles.activeId(prefs)
        if (profileId.isNotEmpty()) {
          val target = VoiceProfiles.key(profileId, VoiceProfiles.PITCH)
          recordUndo(undoEntries, SettingsBackup.DEFAULT_PREFS, prefs, target)
          prefs.edit { putString(target, pitch.toString()) }
        } else {
          val strKey = context.getString(R.string.pref_speech_pitch_key)
          recordUndo(undoEntries, SettingsBackup.DEFAULT_PREFS, prefs, strKey)
          recordUndo(undoEntries, SettingsBackup.DEFAULT_PREFS, prefs, pitchKey)
          prefs.edit {
            putString(strKey, pitch.toString())
            putInt(pitchKey, clamped)
          }
        }
        applied += AppliedChange(descriptor.key, descriptor.title, "$clamped%")
        return true
      }
      soundVolumeKey -> {
        val clamped = value.coerceIn(descriptor.min ?: 0, descriptor.max ?: 100)
        val strKey = context.getString(R.string.pref_soundback_volume_key)
        recordUndo(undoEntries, SettingsBackup.DEFAULT_PREFS, prefs, strKey)
        recordUndo(undoEntries, SettingsBackup.DEFAULT_PREFS, prefs, soundVolumeKey)
        prefs.edit {
          putString(strKey, clamped.toString())
          putInt(soundVolumeKey, clamped)
        }
        applied += AppliedChange(descriptor.key, descriptor.title, "$clamped%")
        return true
      }
      else -> return false
    }
  }

  private fun recordUndo(
    undoEntries: MutableList<UndoEntry>,
    prefFile: String,
    prefs: SharedPreferences,
    key: String,
  ) {
    if (undoEntries.any { it.prefFile == prefFile && it.key == key }) return
    val existed = prefs.contains(key)
    val previous =
      when (val raw = prefs.all[key]) {
        is Set<*> -> HashSet(raw.map { it.toString() })
        else -> raw
      }
    undoEntries += UndoEntry(prefFile = prefFile, key = key, existed = existed, previousValue = previous)
  }

  private fun resolvePrefs(
    context: Context,
    key: String,
  ): Triple<String, SharedPreferences, String> {
    val profileKey = SettingsBackup.profileKeyOf(context, key)
    val (file, name) =
      SettingsBackup.splitProfileKey(profileKey) ?: (SettingsBackup.DEFAULT_PREFS to key)
    val prefs =
      if (file == SettingsBackup.DEFAULT_PREFS) SharedPreferencesUtils.getSharedPreferences(context)
      else context.createDeviceProtectedStorageContext().getSharedPreferences(file, Context.MODE_PRIVATE)
    return Triple(file, prefs, name)
  }

  private fun resolveChoiceValue(descriptor: SettingDescriptor, raw: Any?): String? {
    val text = raw?.toString()?.trim() ?: return null
    val exact = descriptor.choices.firstOrNull { it.first == text }
    if (exact != null) return exact.first
    val lower = text.lowercase()
    val byValueCi = descriptor.choices.filter { it.first.lowercase() == lower }
    if (byValueCi.size == 1) return byValueCi.first().first
    val byLabel = descriptor.choices.filter { it.second.trim().lowercase() == lower }
    if (byLabel.size == 1) return byLabel.first().first
    return null
  }

  private fun resolveGestureCommand(
    context: Context,
    descriptor: SettingDescriptor,
    raw: Any?,
  ): String? {
    resolveChoiceValue(descriptor, raw)?.let { return it }
    val text = raw?.toString()?.trim() ?: return null
    val unassigned = context.getString(R.string.shortcut_value_unassigned)
    if (text == unassigned) return unassigned
    val commands = Commands.categories(context).flatMap { it.commands }
    commands.firstOrNull { it.value == text }?.let { return it.value }
    val byLabel = commands.filter { it.label.equals(text, ignoreCase = true) }
    return if (byLabel.size == 1) byLabel.first().value else null
  }

  private fun parseBoolean(raw: Any?): Boolean? =
    when (raw) {
      is Boolean -> raw
      is Number -> raw.toInt() != 0
      is String ->
        when (raw.trim().lowercase()) {
          "true", "1", "on", "yes", "aktif", "nyala" -> true
          "false", "0", "off", "no", "nonaktif", "mati" -> false
          else -> null
        }
      else -> null
    }

  private fun parseInt(raw: Any?): Int? =
    when (raw) {
      is Int -> raw
      is Long -> raw.coerceIn(Int.MIN_VALUE.toLong(), Int.MAX_VALUE.toLong()).toInt()
      is Number -> raw.toDouble().let { if (it.isFinite()) it.toInt() else null }
      is String -> raw.trim().removeSuffix("%").trim().toFloatOrNull()?.toInt()
      else -> null
    }

  private fun parseStringSet(descriptor: SettingDescriptor, raw: Any?): Set<String>? {
    val items =
      when (raw) {
        is JSONArray -> (0 until raw.length()).map { raw.get(it).toString() }
        is Collection<*> -> raw.mapNotNull { it?.toString() }
        is String -> raw.split(',').map { it.trim() }.filter { it.isNotEmpty() }
        else -> return null
      }
    val valid = items.mapNotNull { resolveChoiceValue(descriptor, it) }.toSet()
    return valid.takeIf { it.isNotEmpty() || items.isEmpty() }
  }

  private fun refreshKeyComboModel() {
    Handler(Looper.getMainLooper()).post {
      TalkBackService.getInstance()?.keyComboManager?.refreshKeyComboModel()
    }
  }
}
