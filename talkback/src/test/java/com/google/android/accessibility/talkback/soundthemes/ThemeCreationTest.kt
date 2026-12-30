package com.google.android.accessibility.talkback.soundthemes

import android.content.Context
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.zip.ZipInputStream
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ThemeCreationTest {
  private val context: Context get() = RuntimeEnvironment.getApplication()

  @Test fun draftIsHiddenAndDoesNotChangeActiveThemeUntilSaved() {
    val prefs = context.getSharedPreferences("creation-test", Context.MODE_PRIVATE)
    val draft = SoundThemes.createDraft(context, SoundThemeManifest("My sounds", author = "Tester"))
    assertFalse(SoundThemes.installed(context).any { it.id == draft.id })
    assertEquals(SoundThemes.BACKTALK, SoundThemes.activeId(prefs))
    val saved = SoundThemes.saveDraft(context, draft.id)
    assertTrue(SoundThemes.installed(context).any { it.id == saved.id })
    SoundThemes.activate(context, prefs, saved.id)
    assertEquals(saved.id, SoundThemes.activeId(prefs))
    assertEquals("Tester", SoundThemes.active(context, prefs).manifest.author)
  }

  @Test fun duplicateNameDoesNotOverwriteAnExistingTheme() {
    val first = SoundThemes.saveDraft(context,
      SoundThemes.createDraft(context, SoundThemeManifest("Same", author = "First")).id)
    val second = SoundThemes.createDraft(context, SoundThemeManifest("Same", author = "Second"))
    assertThrows(IOException::class.java) { SoundThemes.saveDraft(context, second.id) }
    assertEquals("First", SoundThemes.theme(context, first.id)!!.manifest.author)
    assertNotNull(SoundThemes.theme(context, second.id))
  }

  @Test fun draftExportsMetadataAndChosenSoundsAsImportableZip() {
    val draft = SoundThemes.createDraft(context, SoundThemeManifest(
      "Exported", author = "Tester", description = "My theme", website = "https://example.com"))
    // Storage/export should preserve a selected sound byte-for-byte.
    val sound = byteArrayOf(1, 2, 3, 4)
    java.io.File(draft.directory, SoundThemes.fileName("focus", "wav", 1)).writeBytes(sound)
    val prefs = context.getSharedPreferences("export-test", Context.MODE_PRIVATE)
    val output = ByteArrayOutputStream()
    assertEquals(1, SoundThemes.export(context, prefs, draft.id, output))
    val entries = mutableMapOf<String, ByteArray>()
    ZipInputStream(output.toByteArray().inputStream()).use { zip ->
      while (true) {
        val entry = zip.nextEntry ?: break
        entries[entry.name] = zip.readBytes()
      }
    }
    val manifest = SoundThemeManifest.parse(String(entries.getValue("theme.json")), emptySet(), "")
    assertEquals("My theme", manifest.description)
    assertEquals("Tester", manifest.author)
    assertNull(manifest.license)
    assertArrayEquals(sound, entries.getValue("focus.wav"))
    assertFalse(SoundThemes.installed(context).any { it.id == draft.id })
  }

  @Test fun legacyControlFilesDoNotChangeSpatialAudio() {
    val draft = SoundThemes.createDraft(context, SoundThemeManifest("Controls"))
    java.io.File(draft.directory, SoundThemes.fileName("control_button", "wav", 1)).writeBytes(byteArrayOf(1))
    val storage = context.createDeviceProtectedStorageContext()
    val prefs = storage.getSharedPreferences(SoundThemes.draftPreferencesName(draft.id), Context.MODE_PRIVATE)
    prefs.edit().putString(SoundThemes.PREF_ACTIVE, draft.id).commit()
    SoundThemes.saveSettings(context, prefs)
    val manifest = SoundThemes.theme(context, draft.id)!!.manifest
    assertNull(manifest.audio3d)
    val saved = SoundThemes.saveDraft(context, draft.id)
    assertFalse(java.io.File(storage.dataDir, "shared_prefs/${SoundThemes.draftPreferencesName(draft.id)}.xml").exists())
    val activePrefs = context.getSharedPreferences("activate-controls", Context.MODE_PRIVATE)
    SoundThemes.activate(context, activePrefs, saved.id)
    assertEquals("headphones", activePrefs.getString(SpatialAudio.PREF_3D, null))
  }

  @Test fun explicitSpatialAudioChoiceIsSaved() {
    val draft = SoundThemes.createDraft(context, SoundThemeManifest("Explicit"))
    val prefs = context.getSharedPreferences("explicit-controls", Context.MODE_PRIVATE)
    prefs.edit().putString(SoundThemes.PREF_ACTIVE, draft.id)
      .putString(SpatialAudio.PREF_3D, "always").commit()
    SoundThemes.saveSettings(context, prefs)
    assertEquals("always", SoundThemes.theme(context, draft.id)!!.manifest.audio3d)
  }

  @Test fun discardRemovesDraftAndPreferences() {
    val draft = SoundThemes.createDraft(context, SoundThemeManifest("Discard"))
    val storage = context.createDeviceProtectedStorageContext()
    val name = SoundThemes.draftPreferencesName(draft.id)
    storage.getSharedPreferences(name, Context.MODE_PRIVATE).edit().putString(SoundThemes.PREF_ACTIVE, draft.id).commit()
    SoundThemes.discardDraft(context, draft.id)
    assertFalse(draft.directory.exists())
    assertFalse(java.io.File(storage.dataDir, "shared_prefs/$name.xml").exists())
  }

  @Test fun authoredVibrationSurvivesFeedbackExportAndSoundRemoval() {
    val draft = SoundThemes.createDraft(context, SoundThemeManifest("Authored", vibrations = mapOf("focus" to "none")))
    java.io.File(draft.directory, SoundThemes.fileName("focus", "wav", 1)).writeBytes(byteArrayOf(1))
    val prefs = context.getSharedPreferences("authored", Context.MODE_PRIVATE)
    prefs.edit().putString(SoundThemes.PREF_ACTIVE, draft.id).commit()
    SoundThemes.feedback(context, prefs)
    SoundThemes.export(context, prefs, draft.id, ByteArrayOutputStream())
    assertEquals("none", SoundThemes.theme(context, draft.id)!!.manifest.vibrations["focus"])
    SoundThemes.removeSound(context, prefs, SoundThemes.SOUNDS.first { it.key == "focus" })
    assertEquals("none", SoundThemes.theme(context, draft.id)!!.manifest.vibrations["focus"])
  }

  @Test fun missingDraftNeverFallsBackToBacktalk() {
    val draft = SoundThemes.createDraft(context, SoundThemeManifest("Missing"))
    val prefs = context.getSharedPreferences("missing-draft", Context.MODE_PRIVATE)
    prefs.edit().putString(SoundThemes.PREF_ACTIVE, draft.id).commit()
    draft.directory.deleteRecursively()
    assertEquals(SoundThemes.BACKTALK, SoundThemes.active(context, prefs).id)
    assertThrows(IOException::class.java) { SoundThemes.removeAllSounds(context, prefs) }
    assertThrows(IOException::class.java) { SoundThemes.saveSettings(context, prefs) }
  }

  @Test fun duplicateDraftCanBeRenamedWithoutLosingSounds() {
    SoundThemes.saveDraft(context, SoundThemes.createDraft(context, SoundThemeManifest("Taken")).id)
    val draft = SoundThemes.createDraft(context, SoundThemeManifest("Taken"))
    val file = java.io.File(draft.directory, SoundThemes.fileName("focus", "wav", 1))
    file.writeBytes(byteArrayOf(1, 2))
    assertThrows(SoundThemes.DuplicateThemeException::class.java) { SoundThemes.saveDraft(context, draft.id) }
    SoundThemes.renameDraft(context, draft.id, "Available")
    val saved = SoundThemes.saveDraft(context, draft.id)
    assertArrayEquals(byteArrayOf(1, 2), SoundThemes.soundFiles(saved).getValue("focus").readBytes())
  }

  @Test fun orphanPreferencesAreRemovedWhenListingThemes() {
    val draft = SoundThemes.createDraft(context, SoundThemeManifest("Orphan"))
    val storage = context.createDeviceProtectedStorageContext()
    val name = SoundThemes.draftPreferencesName(draft.id)
    storage.getSharedPreferences(name, Context.MODE_PRIVATE).edit().putString("test", "value").commit()
    draft.directory.deleteRecursively()
    SoundThemes.installed(context)
    assertFalse(java.io.File(storage.dataDir, "shared_prefs/$name.xml").exists())
  }

  @Test fun draftsBeingEditedOutliveInstallLeftovers() {
    val storage = context.createDeviceProtectedStorageContext()
    val twoHoursAgo = System.currentTimeMillis() - 2 * 60 * 60 * 1000
    val draft = SoundThemes.createDraft(context, SoundThemeManifest("Editing"))
    storage.getSharedPreferences(SoundThemes.draftPreferencesName(draft.id), Context.MODE_PRIVATE)
      .edit().putString(SoundThemes.PREF_ACTIVE, draft.id).commit()
    draft.directory.setLastModified(twoHoursAgo)
    val leftover = SoundThemes.createDraft(context, SoundThemeManifest("Leftover"))
    leftover.directory.setLastModified(twoHoursAgo)
    SoundThemes.installed(context)
    assertTrue(draft.directory.isDirectory)
    assertFalse(leftover.directory.exists())
    val leftoverPrefs = SoundThemes.draftPreferencesName(leftover.id)
    assertFalse(java.io.File(storage.dataDir, "shared_prefs/$leftoverPrefs.xml").exists())

    draft.directory.setLastModified(System.currentTimeMillis() - 8L * 24 * 60 * 60 * 1000)
    SoundThemes.installed(context)
    assertFalse(draft.directory.exists())
  }

  @Test fun touchingADraftKeepsIt() {
    val draft = SoundThemes.createDraft(context, SoundThemeManifest("Touched"))
    draft.directory.setLastModified(0)
    assertTrue(SoundThemes.touchDraft(context, draft.id))
    assertTrue(draft.directory.lastModified() > 0)
    draft.directory.deleteRecursively()
    assertFalse(SoundThemes.touchDraft(context, draft.id))
  }

  @Test fun brailleKeyboardOpenAndCloseFollowRegularKeyboardUnlessOverridden() {
    val draft = SoundThemes.createDraft(context, SoundThemeManifest("BrailleFallback"))
    val prefs = context.getSharedPreferences("braille-fallback", Context.MODE_PRIVATE)
    prefs.edit().putString(SoundThemes.PREF_ACTIVE, draft.id).commit()
    val keyboardOpened = SoundThemes.SOUNDS.single { it.key == "keyboard_opened" }
    val keyboardClosed = SoundThemes.SOUNDS.single { it.key == "keyboard_closed" }
    val brailleOpened = SoundThemes.SOUNDS.single { it.key == "braille_keyboard_opened" }
    val brailleClosed = SoundThemes.SOUNDS.single { it.key == "braille_keyboard_closed" }

    // Unset theme leaves both open/close keys to built-in sounds.
    assertNull(SoundThemes.feedback(context, prefs).soundPaths["braille_keyboard_opened"])
    assertFalse(SoundThemes.effectiveIsNone(SoundThemes.active(context, prefs), brailleOpened))
    assertNull(SoundThemes.effectiveSoundFile(SoundThemes.active(context, prefs), brailleOpened))

    // Custom regular keyboard sound is inherited by braille keyboard.
    val regularOpenFile = java.io.File(draft.directory, SoundThemes.fileName("keyboard_opened", "wav", 1))
    regularOpenFile.writeBytes(byteArrayOf(1, 2))
    val regularCloseFile = java.io.File(draft.directory, SoundThemes.fileName("keyboard_closed", "wav", 1))
    regularCloseFile.writeBytes(byteArrayOf(3, 4))
    val inherited = SoundThemes.feedback(context, prefs).soundPaths
    assertEquals(regularOpenFile.path, inherited["braille_keyboard_opened"])
    assertEquals(regularCloseFile.path, inherited["braille_keyboard_closed"])
    assertEquals(regularOpenFile, SoundThemes.effectiveSoundFile(SoundThemes.active(context, prefs), brailleOpened))

    // Setting braille close to none silences only braille close, keeping regular close intact.
    SoundThemes.setNone(context, prefs, brailleClosed)
    val brailleSilenced = SoundThemes.feedback(context, prefs).soundPaths
    assertEquals(SoundThemeManifest.NONE, brailleSilenced["braille_keyboard_closed"])
    assertEquals(regularCloseFile.path, brailleSilenced["keyboard_closed"])
    assertTrue(SoundThemes.effectiveIsNone(SoundThemes.active(context, prefs), brailleClosed))
    assertFalse(SoundThemes.effectiveIsNone(SoundThemes.active(context, prefs), keyboardClosed))

    // Silencing regular keyboard_opened also silences unset braille_keyboard_opened.
    SoundThemes.setNone(context, prefs, keyboardOpened)
    assertEquals(SoundThemeManifest.NONE, SoundThemes.feedback(context, prefs).soundPaths["braille_keyboard_opened"])
    assertTrue(SoundThemes.effectiveIsNone(SoundThemes.active(context, prefs), brailleOpened))

    // Explicit custom braille_keyboard_opened overrides silenced keyboard_opened.
    val brailleOpenFile = java.io.File(draft.directory, SoundThemes.fileName("braille_keyboard_opened", "wav", 2))
    brailleOpenFile.writeBytes(byteArrayOf(5, 6))
    val overridden = SoundThemes.feedback(context, prefs).soundPaths
    assertEquals(brailleOpenFile.path, overridden["braille_keyboard_opened"])
    assertEquals(SoundThemeManifest.NONE, overridden["keyboard_opened"])
    assertFalse(SoundThemes.effectiveIsNone(SoundThemes.active(context, prefs), brailleOpened))
    assertEquals(brailleOpenFile, SoundThemes.effectiveSoundFile(SoundThemes.active(context, prefs), brailleOpened))
  }

  @Test fun voiceOverPatternsFollowTheThemeAndRespectEditsAndMute() {
    val prefs = context.getSharedPreferences("voiceover-haptics", Context.MODE_PRIVATE)
    SoundThemes.activate(context, prefs, SoundThemes.VOICEOVER, saveCurrent = false)
    val theme = SoundThemes.active(context, prefs)
    val feedback = SoundThemes.feedback(context, prefs)
    for (key in SoundThemes.soundFiles(theme).keys) {
      val pattern = feedback.vibrations.getValue(key)
      assertTrue(key, pattern.indexOf(-9998) >= 2)
      assertTrue(key, pattern.indexOf(-9999) > pattern.indexOf(-9998) + 2)
      assertTrue(key, pattern.size >= pattern.indexOf(-9999) + 4)
    }
    assertArrayEquals(
      intArrayOf(0, 12, -9998, 5, 90, -9999, 7, 100, 0),
      feedback.vibrations.getValue("focus"),
    )
    val muted = feedback.vibrationsPlaying(setOf("view_hovered_pattern"))
    assertTrue(muted.getValue("focus").isEmpty())
    assertTrue(muted.getValue("view_hovered_pattern").isEmpty())
    assertFalse(SoundThemes.backedUp(context).any { it.id == theme.id })

    java.io.File(theme.directory, SoundThemeManifest.FILE_NAME).writeText(
      """{"name":"VoiceOver","vibrations":{"focus":"none","tick":{"pattern":[0,42]}}}"""
    )
    val edited = SoundThemes.feedback(context, prefs).vibrations
    assertTrue(edited.getValue("focus").isEmpty())
    assertArrayEquals(intArrayOf(0, 42), edited.getValue("tick"))
    assertArrayEquals(feedback.vibrations.getValue("complete"), edited.getValue("complete"))
    SoundThemes.activate(context, prefs, SoundThemes.BACKTALK, saveCurrent = false)
    assertFalse("focus" in SoundThemes.feedback(context, prefs).vibrations)
  }

  @Test fun builtInVoiceOverThemeIsInstalledCannotBeDeletedAndMigratesLegacyVo() {
    val prefs = context.getSharedPreferences("voiceover-migration", Context.MODE_PRIVATE)
    val installed = SoundThemes.installed(context)
    val voiceOver = installed.firstOrNull { it.id == SoundThemes.VOICEOVER }
    assertNotNull(voiceOver)
    assertTrue(voiceOver!!.isBuiltIn)
    assertEquals("VoiceOver", voiceOver.manifest.name)
    assertEquals("mrido1", voiceOver.manifest.author)
    assertEquals(48, SoundThemes.soundFiles(voiceOver).size)
    assertTrue(
      SoundThemes.soundFiles(voiceOver)
        .keys
        .containsAll(listOf("dialog_appeared", "popup_appeared", "device_unlocked", "auth_failed"))
    )

    // Built-in VoiceOver cannot be deleted and is omitted from backups while unmodified.
    SoundThemes.delete(context, prefs, SoundThemes.VOICEOVER)
    assertNotNull(SoundThemes.theme(context, SoundThemes.VOICEOVER))
    assertFalse(SoundThemes.backedUp(context).any { it.id == SoundThemes.VOICEOVER })

    // Legacy imported "vo" theme is migrated to built-in "voiceover" and removed.
    val legacyDir = java.io.File(voiceOver.directory.parentFile, "vo")
    legacyDir.mkdirs()
    java.io.File(legacyDir, SoundThemeManifest.FILE_NAME)
      .writeText("""{"format":1,"name":"VO","author":"Aa","description":"Suara VO"}""")
    prefs.edit().putString(SoundThemes.PREF_ACTIVE, "vo").commit()

    SoundThemes.migrateLegacyThemes(context, prefs)
    assertEquals(SoundThemes.VOICEOVER, SoundThemes.activeId(prefs))
    assertFalse(legacyDir.exists())
    assertNotNull(SoundThemes.theme(context, SoundThemes.VOICEOVER))
  }

  @Test fun defaultSilentSoundsAndDialogPopupFallbacksWorkAcrossThemes() {
    val prefs = context.getSharedPreferences("new-sounds-test", Context.MODE_PRIVATE)
    val karsa = SoundThemes.active(context, prefs)
    val unlocked = SoundThemes.SOUNDS.single { it.key == "device_unlocked" }
    val authFailed = SoundThemes.SOUNDS.single { it.key == "auth_failed" }
    val dialog = SoundThemes.SOUNDS.single { it.key == "dialog_appeared" }
    val popup = SoundThemes.SOUNDS.single { it.key == "popup_appeared" }

    assertFalse(SoundThemes.hasDefaultSound(unlocked))
    assertFalse(SoundThemes.hasDefaultSound(authFailed))
    assertTrue(SoundThemes.effectiveIsNone(karsa, unlocked))
    assertTrue(SoundThemes.effectiveIsNone(karsa, authFailed))
    assertEquals("window_state", SoundThemes.fallbackItem(dialog)?.key)
    assertEquals("window_state", SoundThemes.fallbackItem(popup)?.key)
    assertFalse(SoundThemes.effectiveIsNone(karsa, dialog))
    assertFalse(SoundThemes.effectiveIsNone(karsa, popup))

    // Built-in VoiceOver provides audio for all four new sounds.
    SoundThemes.activate(context, prefs, SoundThemes.VOICEOVER, saveCurrent = false)
    val voiceOver = SoundThemes.active(context, prefs)
    assertFalse(SoundThemes.effectiveIsNone(voiceOver, unlocked))
    assertFalse(SoundThemes.effectiveIsNone(voiceOver, authFailed))
    assertNotNull(SoundThemes.effectiveSoundFile(voiceOver, dialog))
    assertNotNull(SoundThemes.effectiveSoundFile(voiceOver, popup))
  }

  @Test fun liveRecognitionSoundsFallbackToRemoteAndOverrideIndependently() {
    val prefs = context.getSharedPreferences("live-recog-sounds", Context.MODE_PRIVATE)
    val started = SoundThemes.SOUNDS.single { it.key == "live_recognition_started" }
    val stopped = SoundThemes.SOUNDS.single { it.key == "live_recognition_stopped" }
    val theme = SoundThemes.active(context, prefs)
    theme.directory.mkdirs()

    assertEquals("remote_connected", SoundThemes.fallbackItem(started)?.key)
    assertEquals("remote_disconnected", SoundThemes.fallbackItem(stopped)?.key)
    assertTrue(SoundThemes.hasDefaultSound(started))
    assertTrue(SoundThemes.hasDefaultSound(stopped))

    val connectedFile = java.io.File(theme.directory, SoundThemes.fileName("remote_connected", "wav", 1L))
    val disconnectedFile = java.io.File(theme.directory, SoundThemes.fileName("remote_disconnected", "wav", 2L))
    connectedFile.writeBytes(byteArrayOf(1, 2, 3))
    disconnectedFile.writeBytes(byteArrayOf(4, 5, 6))
    val inherited = SoundThemes.feedback(context, prefs).soundPaths
    assertEquals(connectedFile.path, inherited["live_recognition_started"])
    assertEquals(disconnectedFile.path, inherited["live_recognition_stopped"])

    val customStarted = java.io.File(theme.directory, SoundThemes.fileName("live_recognition_started", "wav", 3L))
    customStarted.writeBytes(byteArrayOf(9, 9, 9))
    SoundThemes.setNone(context, prefs, stopped)
    val overridden = SoundThemes.feedback(context, prefs).soundPaths
    assertEquals(customStarted.path, overridden["live_recognition_started"])
    assertEquals(connectedFile.path, overridden["remote_connected"])
    assertEquals(SoundThemeManifest.NONE, overridden["live_recognition_stopped"])
    SoundThemes.removeAllSounds(context, prefs)
  }

  @Test fun builtInVoiceOverUpdateAddsNewSoundsWithoutOverwritingUserEdits() {
    val voiceOver = SoundThemes.theme(context, SoundThemes.VOICEOVER)!!
    // Simulate an older unpacked VoiceOver directory missing the new sounds, with one user edit.
    java.io.File(voiceOver.directory, ".builtin_version").delete()
    val customDialog = java.io.File(voiceOver.directory, SoundThemes.fileName("dialog_appeared", "wav", 999L))
    voiceOver.directory.listFiles().orEmpty()
      .filter { SoundThemes.keyOfFile(it.name) in setOf("dialog_appeared", "popup_appeared", "device_unlocked", "auth_failed") }
      .forEach { it.delete() }
    customDialog.writeBytes(byteArrayOf(7, 8, 9))
    val prefs = context.getSharedPreferences("vo-sync-test", Context.MODE_PRIVATE)
    prefs.edit().putString(SoundThemes.PREF_ACTIVE, SoundThemes.VOICEOVER).commit()
    SoundThemes.setNone(context, prefs, SoundThemes.SOUNDS.single { it.key == "auth_failed" })

    val updated = SoundThemes.theme(context, SoundThemes.VOICEOVER)!!
    val files = SoundThemes.soundFiles(updated)
    assertArrayEquals(byteArrayOf(7, 8, 9), files.getValue("dialog_appeared").readBytes())
    assertTrue(SoundThemes.isNone(updated, SoundThemes.SOUNDS.single { it.key == "auth_failed" }))
    assertTrue("popup_appeared" in files)
    assertTrue("device_unlocked" in files)
  }
}
