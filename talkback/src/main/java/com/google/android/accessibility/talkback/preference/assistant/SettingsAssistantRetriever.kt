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
import android.os.Bundle
import androidx.preference.EditTextPreference
import androidx.preference.ListPreference
import androidx.preference.MultiSelectListPreference
import androidx.preference.SeekBarPreference
import androidx.preference.TwoStatePreference
import com.google.android.accessibility.talkback.R
import com.google.android.accessibility.talkback.backup.SettingsBackup
import com.google.android.accessibility.talkback.backup.SettingsProfiles
import com.google.android.accessibility.talkback.backup.cloud.CloudBackupPrefs
import com.google.android.accessibility.talkback.preference.base.CommandSwitchPreference
import com.google.android.accessibility.talkback.preference.base.GestureListPreference
import com.google.android.accessibility.talkback.preference.base.NumberSpeechRatePreference
import com.google.android.accessibility.talkback.preference.search.SettingsIndex
import com.google.android.accessibility.talkback.preference.search.SettingsSearch
import com.google.android.accessibility.talkback.remote.RemotePrefs
import com.google.android.accessibility.talkback.shizuku.ShizukuShell
import com.google.android.accessibility.talkback.soundthemes.SoundThemes
import com.google.android.accessibility.talkback.soundthemes.SpatialAudio
import com.google.android.accessibility.utils.SharedPreferencesUtils
import com.google.android.accessibility.utils.output.FailoverTextToSpeech
import com.google.android.accessibility.utils.output.LongNumberFormatter
import com.google.android.accessibility.utils.output.VoiceProfiles
import java.io.FileNotFoundException
import java.util.Locale
import kotlin.math.abs
import kotlin.math.ln

/**
 * Retrieves only the top matching settings and user guide excerpts locally (0 tokens) so requests
 * stay small across all AI providers.
 */
internal object SettingsAssistantRetriever {
  const val KEY_SOUND_THEME = "karsa_virtual_sound_theme"
  const val KEY_SETTINGS_PROFILE = "karsa_virtual_settings_profile"

  private const val GUIDE_ROOT = "user-guide"
  private const val GUIDE_ENGLISH = "en"
  private const val TOP_SETTINGS = 12
  private const val TOP_GUIDE_SECTIONS = 3
  private const val MAX_GUIDE_SECTIONS = 400
  private const val MAX_GUIDE_CHARS = 600
  private const val MAX_GUIDE_TOTAL_CHARS = 1_600
  private const val MAX_HISTORY_TURNS = 8
  private const val MAX_HISTORY_CHARS = 2_000
  private const val MAX_LIST_OPTIONS_IN_PROMPT = 16
  private const val MAX_GESTURE_OPTIONS_IN_PROMPT = 8
  private const val MAX_CATEGORIES_CHARS = 320

  private val LEGACY_LANGS =
    mapOf("in" to listOf("id"), "id" to listOf("in"), "iw" to listOf("he"), "he" to listOf("iw"))

  private val BLOCKED_SUBSTRINGS =
    listOf("api_key", "secret", "credential", "token", "auth_key")

  private val BLOCKED_EXACT_KEYS =
    setOf(
      CloudBackupPrefs.PREFS_NAME,
      RemotePrefs.SECRETS_PREFS_NAME,
      "pref_cloud_backup_key",
      "pref_cloud_backup_include_secrets",
      "pref_cloud_account_reset_password",
      "pref_export_settings_key",
      "pref_import_settings_key",
      "pref_export_item_file_reference_key",
      "pref_agent_revoke",
      "has_training_exit",
      "has_onboarding_exit",
      "migration_done",
      "migration_attempts",
      "cache_cleanup_version",
      "battery_optimization_check_done",
      "talkback_enabled_count",
      "talkback_off_timestamp",
      SpatialAudio.PREF_3D_MIGRATED_OFF,
    )

  private val BLOCKED_PREFIXES =
    listOf("pref_gemini_api_", "pref_cloud_backup_", "pref_remote_secret")

  private val ALLOWED_AI_PREF_KEYS =
    setOf(
      "pref_ai_settings_assistant_choice",
      "pref_ai_descriptions_service_choice",
      "pref_ai_translation_service_choice",
      "pref_ai_provider_choice",
    )

  // Compact bilingual synonym groups so casual Indonesian or English terms match indexed titles.
  private val SYNONYM_GROUPS =
    listOf(
      listOf("speech", "rate", "speed", "fast", "slow", "slower", "faster", "kecepatan", "bicaran", "bicara", "cepat", "lambat", "pelan"),
      listOf("pitch", "tone", "nada", "tinggi", "rendah"),
      listOf("volume", "loud", "quiet", "keras", "pelan", "suara"),
      listOf("sound", "audio", "earcon", "bunyi", "suara", "tema", "theme"),
      listOf("vibration", "vibrate", "haptic", "getar", "getaran"),
      listOf("gesture", "gestures", "swipe", "tap", "gestur", "gerakan", "geser", "ketuk"),
      listOf("keyboard", "shortcut", "hotkey", "keymap", "tombol", "pintasan"),
      listOf("verbosity", "detail", "hint", "hints", "verbositas", "petunjuk", "ringkas"),
      listOf("braille", "display", "bril"),
      listOf("camera", "live", "recognition", "kamera", "pengenalan", "langsung", "preview", "pratinjau"),
      listOf("translate", "translation", "language", "terjemah", "terjemahan", "bahasa"),
      listOf("notification", "notifications", "notif", "notifikasi", "pemberitahuan"),
      listOf("dim", "dark", "screen", "redup", "gelap", "layar", "sembunyi"),
      listOf("profile", "profiles", "profil"),
      listOf("typing", "echo", "ketik", "mengetik", "gema"),
      listOf("pause", "jeda", "delay", "tunda"),
      listOf("torch", "flash", "flashlight", "senter", "lampu"),
      listOf("punctuation", "symbol", "simbol", "tanda", "baca"),
      listOf("capital", "capitals", "kapital", "huruf", "besar"),
      listOf("number", "numbers", "angka", "nomor"),
      listOf("voice", "tts", "pengucap", "ucapan"),
      listOf("focus", "fokus", "scroll", "gulir"),
      listOf("dictation", "dictate", "dikte", "mic", "mikrofon"),
      listOf("menu", "karsa", "reading", "kontrol", "baca", "submenu", "rapih", "rapikan", "urut", "susun", "pindah", "move", "quick", "cepat", "tile", "edge", "tepi"),
    )

  private val WORD_SPLIT = Regex("[^\\p{L}\\p{N}]+")
  // Android ICU requires literal '}' and ']' to be escaped outside character classes.
  private val HEADING_ID = Regex("\\s*\\{#[^}]+\\}\\s*$")
  private val MARKDOWN_LINKS = Regex("\\[([^\\]]*)\\]\\([^)]*\\)")
  private val MULTI_SPACE = Regex("\\s+")

  @Volatile private var cachedGuideKey: String? = null
  @Volatile private var cachedGuide: List<GuideSection> = emptyList()

  /** Returns true when [key] holds secrets, credentials, or internal state off-limits to AI. */
  fun isBlockedKey(key: String?): Boolean {
    if (key.isNullOrBlank()) return true
    val lower = key.lowercase(Locale.ROOT)
    if (key in ALLOWED_AI_PREF_KEYS) return false
    if (lower in BLOCKED_EXACT_KEYS) return true
    if (BLOCKED_SUBSTRINGS.any { lower.contains(it) }) return true
    if (BLOCKED_PREFIXES.any { lower.startsWith(it) }) return true
    return false
  }

  /** Builds the descriptor catalog from live settings screens plus virtual theme/profile controls. */
  fun buildCatalog(context: Context): List<SettingDescriptor> {
    val result = mutableListOf<SettingDescriptor>()
    val seenKeys = HashSet<String>()
    val rawList = SettingsIndex.buildRawDescriptors(context)
    val shizukuReady = ShizukuShell.isAvailable(context)

    for (raw in rawList) {
      val entry = raw.entry
      val pref = raw.preference
      val key = entry.key
      if (isBlockedKey(key)) continue
      if (key == null || !seenKeys.add(key)) continue

      val kind: SettingKind
      var min: Int? = null
      var max: Int? = null
      var step: Int? = null
      var isGesture = false
      val intentAction = pref.intent?.action
      val choices = entry.choices.orEmpty()

      when {
        pref is CommandSwitchPreference && pref.command != null && (pref.grant == null || !shizukuReady) -> {
          kind = SettingKind.OPEN_ONLY
        }
        pref is TwoStatePreference -> kind = SettingKind.BOOLEAN
        pref is GestureListPreference -> {
          kind = SettingKind.LIST
          isGesture = true
        }
        pref is ListPreference -> kind = SettingKind.LIST
        pref is MultiSelectListPreference -> kind = SettingKind.MULTI_SELECT
        pref is SeekBarPreference -> {
          kind = SettingKind.INT_RANGE
          min = pref.min
          max = pref.max
          step = pref.seekBarIncrement.coerceAtLeast(1)
        }
        pref is EditTextPreference -> kind = SettingKind.TEXT
        pref.fragment != null || pref.intent != null -> kind = SettingKind.OPEN_ONLY
        else -> kind = SettingKind.OPEN_ONLY
      }

      if (key == context.getString(R.string.pref_speech_rate_seekbar_key_int)) {
        min = min ?: 10
        max = max ?: 600
        step = step ?: 5
      } else if (key == FailoverTextToSpeech.PREF_ITEM_PAUSE_MS_KEY) {
        min = FailoverTextToSpeech.ITEM_PAUSE_MS_MIN
        max = FailoverTextToSpeech.ITEM_PAUSE_MS_MAX
        step = FailoverTextToSpeech.ITEM_PAUSE_MS_STEP
      } else if (pref is NumberSpeechRatePreference) {
        min = LongNumberFormatter.NUMBER_RATE_REDUCTION_MIN
        max = LongNumberFormatter.NUMBER_RATE_REDUCTION_MAX
        step = LongNumberFormatter.NUMBER_RATE_REDUCTION_STEP
      }

      result +=
        SettingDescriptor(
          key = key,
          title = entry.title,
          summary = entry.summary,
          path = entry.path,
          screen = entry.screen,
          args = Bundle(entry.args),
          kind = kind,
          choices = choices,
          min = min,
          max = max,
          step = step,
          intentAction = intentAction,
          isGesture = isGesture,
          prefClassName = pref.javaClass.name,
        )
    }

    // Virtual descriptor for installed sound themes.
    val themes = runCatching { SoundThemes.installed(context) }.getOrDefault(emptyList())
    if (themes.isNotEmpty()) {
      result +=
        SettingDescriptor(
          key = KEY_SOUND_THEME,
          title = context.getString(R.string.settings_assistant_sound_theme_title),
          summary = context.getString(R.string.settings_assistant_sound_theme_summary),
          path = listOf(context.getString(R.string.settings_assistant_category_sound)),
          screen = "com.google.android.accessibility.talkback.soundthemes.SoundThemesFragment",
          args = Bundle(),
          kind = SettingKind.LIST,
          choices = themes.map { it.id to it.manifest.name },
          isVirtual = true,
        )
    }

    // Virtual descriptor for user-created settings profiles.
    val profiles = runCatching { SettingsProfiles.ready(context).profiles() }.getOrDefault(emptyList())
    if (profiles.isNotEmpty()) {
      val choices =
        listOf("" to context.getString(R.string.settings_assistant_profile_none)) +
          profiles.map { it.id to it.name }
      result +=
        SettingDescriptor(
          key = KEY_SETTINGS_PROFILE,
          title = context.getString(R.string.settings_assistant_profile_title),
          summary = context.getString(R.string.settings_assistant_profile_summary),
          path = listOf(context.getString(R.string.settings_assistant_category_profiles)),
          screen = "com.google.android.accessibility.talkback.backup.SettingsProfilesFragment",
          args = Bundle(),
          kind = SettingKind.LIST,
          choices = choices,
          isVirtual = true,
        )
    }

    return result
  }

  /** Loads and caches guide sections in the device locale with English fallback. */
  fun loadGuideSections(context: Context): List<GuideSection> {
    val locale = context.resources.configuration.locales[0] ?: Locale.getDefault()
    val cacheKey = "${locale.language}_${locale.country}"
    if (cacheKey == cachedGuideKey && cachedGuide.isNotEmpty()) {
      return cachedGuide
    }
    val sections = ArrayList<GuideSection>()
    val assets = context.assets
    val folders = languageFolders(context, locale)
    val files =
      assets.list("$GUIDE_ROOT/$GUIDE_ENGLISH")
        .orEmpty()
        .filter { it.endsWith(".md") && !it.startsWith("appendix-") }
        .sorted()
    for (file in files) {
      if (sections.size >= MAX_GUIDE_SECTIONS) break
      val content = readGuideFile(context, folders, file) ?: continue
      sections += parseMarkdownSections(file, content, MAX_GUIDE_SECTIONS - sections.size)
    }
    cachedGuide = sections
    cachedGuideKey = cacheKey
    return sections
  }

  /** Parses markdown headings into compact retrieval chunks. */
  internal fun parseMarkdownSections(
    fileName: String,
    markdown: String,
    limit: Int,
  ): List<GuideSection> {
    val sections = ArrayList<GuideSection>()
    var chapterTitle = fileName.removeSuffix(".md")
    var currentTitle = chapterTitle
    val bodyBuilder = StringBuilder()

    fun flush() {
      if (sections.size >= limit) return
      val cleaned = cleanMarkdown(bodyBuilder.toString())
      bodyBuilder.setLength(0)
      if (cleaned.length < 20) return
      sections +=
        GuideSection(
          chapter = chapterTitle,
          title = currentTitle,
          body = cleaned.take(MAX_GUIDE_CHARS),
        )
    }

    for (rawLine in markdown.lineSequence()) {
      val line = rawLine.trim()
      when {
        line.startsWith("## ") -> {
          flush()
          chapterTitle = HEADING_ID.replace(line.removePrefix("## ").trim(), "")
          currentTitle = chapterTitle
        }
        line.startsWith("### ") -> {
          flush()
          currentTitle = HEADING_ID.replace(line.removePrefix("### ").trim(), "")
        }
        line.startsWith("#### ") -> {
          flush()
          currentTitle = HEADING_ID.replace(line.removePrefix("#### ").trim(), "")
        }
        line.startsWith("<!--") -> continue
        line.startsWith("```") -> continue
        else -> {
          if (bodyBuilder.length < MAX_GUIDE_CHARS * 2) {
            bodyBuilder.append(line).append(' ')
          }
        }
      }
      if (sections.size >= limit) break
    }
    flush()
    return sections
  }

  /** Selects top matching settings using BM25 + fuzzy match + bilingual synonyms. */
  fun retrieveSettings(
    catalog: List<SettingDescriptor>,
    query: String,
    limit: Int = TOP_SETTINGS,
  ): List<SettingDescriptor> {
    if (catalog.isEmpty() || query.isBlank()) return emptyList()
    val expanded = expandTokens(tokenize(query))
    if (expanded.isEmpty()) return emptyList()
    val docs =
      catalog.map { d ->
        tokenize("${d.title} ${d.path.joinToString(" ")} ${d.summary.orEmpty()} ${d.key.replace('_', ' ')}") +
          d.choices.take(30).flatMap { tokenize(it.second) }
      }
    val ranked = bm25Rank(docs, expanded, limit)
    return ranked.map { catalog[it] }
  }

  /** Selects top matching guide excerpts using BM25 + bilingual synonyms. */
  fun retrieveGuide(
    sections: List<GuideSection>,
    query: String,
    limit: Int = TOP_GUIDE_SECTIONS,
  ): List<GuideSection> {
    if (sections.isEmpty() || query.isBlank()) return emptyList()
    val expanded = expandTokens(tokenize(query))
    if (expanded.isEmpty()) return emptyList()
    val docs = sections.map { s -> tokenize("${s.chapter} ${s.title} ${s.body}") }
    val ranked = bm25Rank(docs, expanded, limit)
    return ranked.map { sections[it] }
  }

  /** Builds a compact, token-efficient prompt for one settings assistant turn. */
  fun buildPrompt(
    context: Context,
    query: String,
    catalog: List<SettingDescriptor>,
    matchedSettings: List<SettingDescriptor>,
    matchedGuide: List<GuideSection>,
    history: List<AssistantMessage>,
    allowLookup: Boolean,
    menuQuery: String = query,
  ): String {
    val prefs = SharedPreferencesUtils.getSharedPreferences(context)
    val locale = context.resources.configuration.locales[0] ?: Locale.getDefault()
    val languageName = locale.getDisplayLanguage(Locale.ENGLISH).ifBlank { locale.toLanguageTag() }
    val queryTokens = expandTokens(tokenize(query))

    val categories =
      catalog
        .mapNotNull { it.path.firstOrNull() }
        .distinct()
        .joinToString(", ")
        .take(MAX_CATEGORIES_CHARS)

    val settingsBlock =
      matchedSettings.joinToString("\n") { formatDescriptor(context, prefs, it, queryTokens) }

    var guideBudget = MAX_GUIDE_TOTAL_CHARS
    val guideBlock =
      buildString {
        for (section in matchedGuide) {
          if (guideBudget <= 80) break
          val snippet = section.body.take(minOf(MAX_GUIDE_CHARS, guideBudget))
          append('[').append(section.title).append("] ").append(snippet).append('\n')
          guideBudget -= snippet.length
        }
      }.trimEnd()

    val historyBlock = formatHistory(history)
    val menuContext =
      if (SettingsAssistantMenus.isMenuQuery(menuQuery)) {
        SettingsAssistantMenus.buildMenuContext(context, prefs, menuQuery)
      } else {
        ""
      }
    val lookupRule =
      if (allowLookup) {
        "- Only if none of SETTINGS or MENUS match the user's request, return \"lookup\":[\"term1\",\"term2\"] (max 4 words) to search locally once."
      } else {
        "- Do not return \"lookup\". Answer using the provided context."
      }

    return buildString {
      append("You are Karsa Assistant inside an Android screen reader's settings.\n")
      append("Reply in ").append(languageName).append(" (").append(locale.toLanguageTag()).append(").\n")
      append("Style rules:\n")
      append("- Be natural, direct, and informative: answer in 2 to 4 clear sentences that explain what changed or how it works, why it helps, or practical steps to use it.\n")
      append("- Use ONE term only. NEVER put alternative names or translations in parentheses ().\n")
      append("- No greetings, no filler, no closing offers.\n")
      append("Output JSON only:\n")
      append("{\"reply\":\"...\",\"changes\":[{\"key\":\"...\",\"value\":...}],\"menu_ops\":[{\"menu\":\"...\",\"op\":\"...\"}],\"open\":\"optional_key\",\"lookup\":[\"optional\"]}\n")
      append("Rules:\n")
      append("- Only change keys listed in SETTINGS (never open_only). Omit \"changes\" if none needed.\n")
      append("- For bool use true/false, for int use integer in range, for list use exact option value.\n")
      append("- For open_only or system settings, explain briefly and set \"open\" to its key.\n")
      if (menuContext.isNotEmpty()) {
        append("- For menu edits use \"menu_ops\" with exact menu IDs and item keys/values from MENUS/AVAILABLE COMMANDS. Omit \"menu_ops\" if none needed.\n")
        append("- menu_ops ops: add(item,position?,submenu?), remove(item,submenu?), move(item,position,from_submenu?,submenu?), set_order(items,submenu?), organize(tree:[{\"item\":\"...\"}|{\"submenu\":\"Name\",\"items\":[...]}]), add_submenu(name,items?,position?), rename_submenu(submenu,name), remove_submenu(submenu), create_menu(name,items?,tree?), rename_menu(name), delete_menu, reset.\n")
      }
      append(lookupRule).append('\n')
      if (categories.isNotEmpty()) {
        append("\nCATEGORIES: ").append(categories).append('\n')
      }
      if (settingsBlock.isNotEmpty()) {
        append("\nSETTINGS (key|title|path|kind|current|options):\n").append(settingsBlock).append('\n')
      } else {
        append("\nSETTINGS: none matched\n")
      }
      if (menuContext.isNotEmpty()) {
        append("\nMENUS:\n").append(menuContext).append('\n')
      }
      if (guideBlock.isNotEmpty()) {
        append("\nGUIDE:\n").append(guideBlock).append('\n')
      }
      if (historyBlock.isNotEmpty()) {
        append("\nHISTORY:\n").append(historyBlock).append('\n')
      }
      append("\nUSER: ").append(query.trim())
    }
  }

  /** Strips setting schemas and guide chunks from chat history and bounds length. */
  internal fun formatHistory(history: List<AssistantMessage>): String {
    if (history.isEmpty()) return ""
    val recent = history.filter { !it.isError }.takeLast(MAX_HISTORY_TURNS * 2)
    val lines = ArrayList<String>(recent.size)
    for (msg in recent) {
      val prefix = if (msg.isUser) "U: " else "A: "
      val base = msg.text.replace('\n', ' ').trim().take(240)
      val changedTag =
        if (!msg.isUser && msg.changes.isNotEmpty()) {
          val tag = msg.changes.joinToString(",") { "${it.title}=${it.displayValue}" }
          if (msg.undone) " [undone: $tag]" else " [changed: $tag]"
        } else {
          ""
        }
      lines += prefix + base + changedTag
    }
    val out = ArrayList<String>()
    var total = 0
    for (i in lines.lastIndex downTo 0) {
      val line = lines[i]
      if (total + line.length + 1 > MAX_HISTORY_CHARS && out.isNotEmpty()) break
      out += line
      total += line.length + 1
    }
    out.reverse()
    return out.joinToString("\n")
  }

  private fun formatDescriptor(
    context: Context,
    prefs: SharedPreferences,
    d: SettingDescriptor,
    queryTokens: Set<String>,
  ): String {
    val current = readCurrentSummary(context, prefs, d)
    val pathText = d.path.takeLast(2).joinToString(">")
    val kindName =
      when (d.kind) {
        SettingKind.BOOLEAN -> "bool"
        SettingKind.LIST -> "list"
        SettingKind.MULTI_SELECT -> "multi"
        SettingKind.INT_RANGE -> "int"
        SettingKind.TEXT -> "text"
        SettingKind.OPEN_ONLY -> "open_only"
      }
    val extra =
      when (d.kind) {
        SettingKind.INT_RANGE -> "${d.min ?: 0}..${d.max ?: 100} step ${d.step ?: 1}"
        SettingKind.LIST, SettingKind.MULTI_SELECT -> formatChoices(d, queryTokens)
        else -> d.summary?.take(60).orEmpty()
      }
    return listOf(d.key, d.title, pathText, kindName, current, extra)
      .joinToString("|") { it.replace('|', '/').replace('\n', ' ').trim() }
  }

  private fun formatChoices(d: SettingDescriptor, queryTokens: Set<String>): String {
    if (d.choices.isEmpty()) return ""
    val maxOptions = if (d.isGesture) MAX_GESTURE_OPTIONS_IN_PROMPT else MAX_LIST_OPTIONS_IN_PROMPT
    val selected =
      if (d.choices.size <= maxOptions) {
        d.choices
      } else {
        d.choices
          .sortedByDescending { (_, label) ->
            val labelTokens = tokenize(label)
            labelTokens.count { it in queryTokens }
          }
          .take(maxOptions)
      }
    val suffix = if (d.choices.size > maxOptions) ",+more" else ""
    return selected.joinToString(",") { (value, label) -> "$value:$label" } + suffix
  }

  private fun readCurrentSummary(
    context: Context,
    prefs: SharedPreferences,
    d: SettingDescriptor,
  ): String {
    if (d.isVirtual) {
      return when (d.key) {
        KEY_SOUND_THEME -> SoundThemes.activeId(prefs)
        KEY_SETTINGS_PROFILE -> SettingsProfiles.ready(context).manual()?.id.orEmpty()
        else -> ""
      }
    }
    val target = resolvePrefs(context, d.key)
    val value = target.first.all[target.second]
    if (d.key == context.getString(R.string.pref_speech_rate_seekbar_key_int)) {
      val profileId = VoiceProfiles.activeId(prefs)
      if (profileId.isNotEmpty()) {
        val rate = prefs.getString(VoiceProfiles.key(profileId, VoiceProfiles.RATE), null)?.toFloatOrNull()
        if (rate != null) return (rate * 100f).toInt().toString()
      }
    }
    return when (value) {
      null -> ""
      is Set<*> -> value.joinToString(",")
      else -> value.toString().take(40)
    }
  }

  private fun resolvePrefs(context: Context, key: String): Pair<SharedPreferences, String> {
    val profileKey = SettingsBackup.profileKeyOf(context, key)
    val (file, name) = SettingsBackup.splitProfileKey(profileKey) ?: (SettingsBackup.DEFAULT_PREFS to key)
    if (file == SettingsBackup.DEFAULT_PREFS) {
      return SharedPreferencesUtils.getSharedPreferences(context) to name
    }
    val storage = context.createDeviceProtectedStorageContext()
    return storage.getSharedPreferences(file, Context.MODE_PRIVATE) to name
  }

  /** Lightweight BM25 + fuzzy match ranker returning doc indices sorted by descending score. */
  internal fun bm25Rank(
    docs: List<List<String>>,
    queryTokens: Set<String>,
    limit: Int,
  ): List<Int> {
    if (docs.isEmpty() || queryTokens.isEmpty()) return emptyList()
    val avgDocLen = docs.map { it.size }.average().coerceAtLeast(1.0)
    val docFreq = HashMap<String, Int>()
    for (tokenSet in docs.map { it.toSet() }) {
      for (t in tokenSet) {
        if (t in queryTokens) docFreq[t] = (docFreq[t] ?: 0) + 1
      }
    }
    val n = docs.size.toDouble()
    val k1 = 1.5
    val b = 0.75
    val scored = ArrayList<Pair<Int, Double>>()
    for ((idx, tokens) in docs.withIndex()) {
      if (tokens.isEmpty()) continue
      val tfMap = HashMap<String, Int>()
      for (t in tokens) tfMap[t] = (tfMap[t] ?: 0) + 1
      var score = 0.0
      for (qt in queryTokens) {
        val tf = tfMap[qt] ?: 0
        if (tf > 0) {
          val df = docFreq[qt] ?: 1
          val idf = ln((n - df + 0.5) / (df + 0.5) + 1.0)
          score += idf * ((tf * (k1 + 1.0)) / (tf + k1 * (1.0 - b + b * tokens.size / avgDocLen)))
        } else if (qt.length >= 4) {
          val fuzzyHit =
            tfMap.keys.any { dt ->
              abs(dt.length - qt.length) <= 1 &&
                SettingsSearch.damerauLevenshtein(qt, dt, 1) <= 1
            }
          if (fuzzyHit) score += 0.35
        }
      }
      if (score > 0.0) {
        scored += idx to score
      }
    }
    scored.sortByDescending { it.second }
    return scored.take(limit).map { it.first }
  }

  internal fun tokenize(text: String): List<String> =
    WORD_SPLIT.split(SettingsSearch.normalize(text)).filter { it.length >= 2 }

  internal fun expandTokens(tokens: List<String>): Set<String> {
    val result = LinkedHashSet<String>()
    for (t in tokens) {
      result += t
      for (group in SYNONYM_GROUPS) {
        if (t in group) {
          result.addAll(group)
          break
        }
      }
    }
    return result
  }

  private fun cleanMarkdown(text: String): String =
    MULTI_SPACE.replace(
        MARKDOWN_LINKS.replace(text, "$1").replace("**", "").replace("`", ""),
        " ",
      )
      .trim()

  private fun languageFolders(context: Context, locale: Locale): List<String> {
    val available = context.assets.list(GUIDE_ROOT).orEmpty().map { it.substringBefore('/') }.toSet()
    val languages = listOf(locale.language) + LEGACY_LANGS[locale.language].orEmpty()
    val folders = mutableListOf<String>()
    for (language in languages) {
      if (locale.country.isNotEmpty()) folders += "$language-r${locale.country}"
      folders += language
    }
    return (folders.filter { it in available && it != GUIDE_ENGLISH } + GUIDE_ENGLISH).distinct()
  }

  private fun readGuideFile(context: Context, folders: List<String>, name: String): String? {
    for (folder in folders) {
      try {
        return context.assets.open("$GUIDE_ROOT/$folder/$name").use {
          it.readBytes().decodeToString()
        }
      } catch (_: FileNotFoundException) {
        // Try next locale fallback folder.
      }
    }
    return null
  }
}
