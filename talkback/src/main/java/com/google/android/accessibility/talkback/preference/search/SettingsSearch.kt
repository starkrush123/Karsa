/*
 * Copyright 2026 SandFly contributors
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

package com.google.android.accessibility.talkback.preference.search

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.util.TypedValue
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.ImageButton
import android.widget.LinearLayout
import androidx.annotation.PluralsRes
import androidx.annotation.StringRes
import androidx.core.widget.ImageViewCompat
import androidx.core.widget.doAfterTextChanged
import androidx.preference.Preference
import androidx.preference.PreferenceCategory
import androidx.preference.PreferenceFragmentCompat
import androidx.preference.PreferenceGroup
import androidx.preference.PreferenceScreen
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.accessibility.material.preference.AccessibilitySuitePreference
import com.google.android.accessibility.material.preference.AccessibilitySuitePreferenceCategory
import com.google.android.accessibility.talkback.R
import com.google.android.accessibility.talkback.preference.PreferencesActivityUtils
import com.google.android.accessibility.talkback.preference.assistant.SettingsAssistantController
import com.google.android.accessibility.talkback.preference.TalkBackPreferencesActivity.TalkBackSubSettings
import com.google.android.accessibility.utils.preference.BasePreferencesActivity.FRAGMENT_ARGS
import com.google.android.accessibility.utils.preference.BasePreferencesActivity.FRAGMENT_NAME
import com.google.android.accessibility.utils.widget.KeyboardSafeEditText
import java.text.Normalizer
import java.util.Locale
import java.util.function.Consumer
import java.util.function.Predicate
import kotlin.math.abs
import kotlin.math.min

/**
 * Inline search for Karsa settings: searches across every settings screen and command from the
 * main settings screen, and filters long screens such as Gestures and Keyboard shortcuts in place.
 */
object SettingsSearch {

  /** Argument of a settings screen: the key of the preference to scroll to and focus. */
  const val ARG_FOUND_KEY = "settings_search_found_key"

  private const val PATH_SEPARATOR = " > "
  private const val DETAILS_LENGTH = 120
  private const val SHOW_TRIES = 3
  private const val UPDATE_DELAY_MS = 250L
  private const val MAX_INLINE_RESULTS = 100
  private const val MIN_TOUCH_TARGET_DP = 48

  private val MARKS = Regex("\\p{Mn}+")
  private val SPACES = Regex("\\s+")
  private val WORD_SPLIT = Regex("[^\\p{L}\\p{N}]+")

  /** Something search can find. */
  class Candidate
  @JvmOverloads
  constructor(
    /** Primary title; exact and prefix matches here rank highest. */
    val name: CharSequence,
    /** Secondary details such as preference summary or assigned command. */
    val details: List<CharSequence?> = emptyList(),
    /** Screen and category path shown under the title. */
    val path: CharSequence? = null,
    val alwaysShowDetails: Boolean = false,
    /** Additional searchable labels such as list preference choices. */
    val keywords: List<CharSequence?> = emptyList(),
  )

  /** A settings screen that shows the preferences of its XML as rows with other keys. */
  fun interface FoundKey {
    /** Returns the key of the row that shows the XML preference [key]. */
    fun foundKey(key: String): String
  }

  /** Receives query changes from an inline search bar. */
  fun interface QueryListener {
    fun onQueryChanged(query: String, announce: Boolean)
  }

  /** Controls an inline search bar attached above a preference list. */
  class SearchBar internal constructor(
    val container: View,
    private val field: KeyboardSafeEditText,
    private val clearButton: ImageButton,
    private val handler: Handler,
    private val pendingUpdate: Runnable,
    private val aiButton: ImageButton? = null,
  ) {
    fun setQuery(query: String) {
      if (field.text?.toString() != query) {
        field.setText(query)
        field.setSelection(query.length)
      }
      clearButton.visibility = if (query.isEmpty()) View.GONE else View.VISIBLE
    }

    fun setAiButtonVisible(visible: Boolean) {
      aiButton?.visibility = if (visible) View.VISIBLE else View.GONE
    }

    fun clear() {
      handler.removeCallbacks(pendingUpdate)
      setQuery("")
      field.requestFocus()
    }

    fun destroy() {
      handler.removeCallbacks(pendingUpdate)
    }
  }

  /** Returns [text] in lower case, without accents, with single spaces, for matching. */
  @JvmStatic
  fun normalize(text: CharSequence?): String {
    if (text.isNullOrEmpty()) {
      return ""
    }
    val decomposed = Normalizer.normalize(text.toString().lowercase(Locale.ROOT), Normalizer.Form.NFKD)
    return SPACES.replace(MARKS.replace(decomposed, ""), " ").trim()
  }

  /** Returns the words of [query], normalized. */
  @JvmStatic
  fun words(query: CharSequence?): List<String> =
    normalize(query).split(' ').filter { it.isNotEmpty() }

  /** Returns whether each of [words] is somewhere in [texts], also inside a word. */
  @JvmStatic
  fun matches(words: List<String>, texts: List<CharSequence?>): Boolean {
    if (words.isEmpty()) {
      return false
    }
    val haystack = texts.joinToString(" ") { normalize(it) }
    return words.all { haystack.contains(it) }
  }

  /**
   * Returns the indexes of the [candidates] that match every word in [words], ranked by match
   * accuracy: exact title, title prefix, title word match, title substring, cross-field match
   * (title, choices, path, summary), and typo-tolerant match last. Ties preserve input order.
   */
  @JvmStatic
  fun find(candidates: List<Candidate>, words: List<String>): List<Int> {
    if (words.isEmpty()) {
      return emptyList()
    }
    val phrase = words.joinToString(" ")
    val scored = ArrayList<ScoredCandidate>()
    candidates.forEachIndexed { index, candidate ->
      val score = scoreCandidate(candidate, words, phrase, index)
      if (score != null) {
        scored += score
      }
    }
    scored.sort()
    return scored.map { it.index }
  }

  private class ScoredCandidate(
    val index: Int,
    val tier: Int,
    val fieldScore: Int,
    val nameHits: Int,
  ) : Comparable<ScoredCandidate> {
    override fun compareTo(other: ScoredCandidate): Int {
      if (tier != other.tier) return other.tier.compareTo(tier)
      if (fieldScore != other.fieldScore) return other.fieldScore.compareTo(fieldScore)
      if (nameHits != other.nameHits) return other.nameHits.compareTo(nameHits)
      return index.compareTo(other.index)
    }
  }

  private class FieldText(val normalized: String, val tokens: List<String>)

  private fun fieldText(text: CharSequence?): FieldText {
    val norm = normalize(text)
    if (norm.isEmpty()) return FieldText("", emptyList())
    return FieldText(norm, WORD_SPLIT.split(norm).filter { it.isNotEmpty() })
  }

  private fun fieldText(texts: List<CharSequence?>): FieldText {
    if (texts.isEmpty()) return FieldText("", emptyList())
    val norm = texts.map { normalize(it) }.filter { it.isNotEmpty() }.joinToString(" ")
    if (norm.isEmpty()) return FieldText("", emptyList())
    return FieldText(norm, WORD_SPLIT.split(norm).filter { it.isNotEmpty() })
  }

  private const val MATCH_NONE = 0
  private const val MATCH_TYPO = 1
  private const val MATCH_SUBSTRING = 2
  private const val MATCH_PREFIX = 3
  private const val MATCH_EXACT = 4

  private fun matchWord(word: String, field: FieldText): Int {
    if (field.normalized.isEmpty()) return MATCH_NONE
    var best = MATCH_NONE
    for (token in field.tokens) {
      if (token == word) return MATCH_EXACT
      if (token.startsWith(word) && best < MATCH_PREFIX) {
        best = MATCH_PREFIX
      }
    }
    if (best >= MATCH_PREFIX) return best
    if (field.normalized.contains(word)) return MATCH_SUBSTRING
    if (word.length >= 4 && matchesWithTypo(word, field.tokens)) {
      return MATCH_TYPO
    }
    return MATCH_NONE
  }

  private fun matchesWithTypo(word: String, tokens: List<String>): Boolean {
    val maxEdits = if (word.length >= 7) 2 else 1
    for (token in tokens) {
      if (token.length < 3 || abs(token.length - word.length) > maxEdits) continue
      val distance = damerauLevenshtein(word, token, maxEdits)
      if (distance <= maxEdits) {
        // Require the first letter to match when allowing two edits so unrelated long words stay out.
        if (distance <= 1 || token[0] == word[0]) {
          return true
        }
      }
    }
    return false
  }

  /** Restricted Damerau-Levenshtein distance, returning a value above [limit] early when exceeded. */
  internal fun damerauLevenshtein(a: String, b: String, limit: Int): Int {
    val lenA = a.length
    val lenB = b.length
    if (abs(lenA - lenB) > limit) return limit + 1
    val d = Array(lenA + 1) { IntArray(lenB + 1) }
    for (i in 0..lenA) d[i][0] = i
    for (j in 0..lenB) d[0][j] = j
    for (i in 1..lenA) {
      var rowMin = limit + 1
      for (j in 1..lenB) {
        val cost = if (a[i - 1] == b[j - 1]) 0 else 1
        var value = min(min(d[i - 1][j] + 1, d[i][j - 1] + 1), d[i - 1][j - 1] + cost)
        if (i > 1 && j > 1 && a[i - 1] == b[j - 2] && a[i - 2] == b[j - 1]) {
          value = min(value, d[i - 2][j - 2] + 1)
        }
        d[i][j] = value
        if (value < rowMin) rowMin = value
      }
      if (rowMin > limit) return limit + 1
    }
    return d[lenA][lenB]
  }

  private fun scoreCandidate(
    candidate: Candidate,
    words: List<String>,
    phrase: String,
    index: Int,
  ): ScoredCandidate? {
    val nameField = fieldText(candidate.name)
    val keywordField = fieldText(candidate.keywords)
    val pathField = fieldText(candidate.path)
    val detailField = fieldText(candidate.details)

    var allInName = true
    var allInNameWordBoundary = true
    var anyTypo = false
    var nameHits = 0
    var fieldScore = 0

    for (word in words) {
      val inName = matchWord(word, nameField)
      val inKeywords = matchWord(word, keywordField)
      val inPath = matchWord(word, pathField)
      val inDetails = matchWord(word, detailField)

      if (inName >= MATCH_SUBSTRING) {
        nameHits++
        if (inName < MATCH_PREFIX) {
          allInNameWordBoundary = false
        }
      } else {
        allInName = false
        allInNameWordBoundary = false
      }

      // Pick the strongest direct match across fields; only fall back to typo if no field matched directly.
      val directScore =
        maxOf(
          if (inName >= MATCH_SUBSTRING) inName * 16 else 0,
          if (inKeywords >= MATCH_SUBSTRING) inKeywords * 10 else 0,
          if (inPath >= MATCH_SUBSTRING) inPath * 8 else 0,
          if (inDetails >= MATCH_SUBSTRING) inDetails * 6 else 0,
        )
      if (directScore > 0) {
        fieldScore += directScore
      } else {
        val typoScore =
          maxOf(
            if (inName == MATCH_TYPO) 4 else 0,
            if (inKeywords == MATCH_TYPO) 3 else 0,
            if (inPath == MATCH_TYPO) 2 else 0,
            if (inDetails == MATCH_TYPO) 1 else 0,
          )
        if (typoScore == 0) {
          return null
        }
        anyTypo = true
        fieldScore += typoScore
      }
    }

    val tier =
      when {
        !anyTypo && nameField.normalized == phrase -> 6
        !anyTypo && nameField.normalized.startsWith(phrase) -> 5
        !anyTypo && allInName && allInNameWordBoundary -> 4
        !anyTypo && allInName -> 3
        !anyTypo -> 2
        else -> 1
      }
    return ScoredCandidate(index, tier, fieldScore, nameHits)
  }

  /** Returns the text that lists [candidate] among the results for [words]. */
  @JvmStatic
  fun label(candidate: Candidate, words: List<String>): CharSequence {
    val lines = mutableListOf(candidate.name.toString())
    val summary = resultSummary(candidate, words)
    if (!summary.isNullOrEmpty()) {
      lines += summary.toString()
    }
    return lines.joinToString("\n")
  }

  /** Returns the summary shown beneath [candidate]'s title in an inline search result row. */
  @JvmStatic
  fun resultSummary(candidate: Candidate, words: List<String>): CharSequence? {
    val lines = mutableListOf<String>()
    val nameMatchesDirectly = matches(words, listOf(candidate.name))
    if (candidate.alwaysShowDetails || !nameMatchesDirectly) {
      val matchedChoice =
        candidate.keywords.firstOrNull { keyword ->
          val field = fieldText(keyword)
          words.any { matchWord(it, field) >= MATCH_TYPO }
        }
      val details =
        (candidate.details + listOfNotNull(matchedChoice))
          .filterNot { it.isNullOrBlank() }
          .map { it.toString().trim() }
          .distinct()
          .joinToString(", ")
      if (details.isNotEmpty()) {
        lines +=
          if (details.length > DETAILS_LENGTH) details.take(DETAILS_LENGTH).trimEnd() + "…"
          else details
      }
    }
    candidate.path?.takeIf { it.isNotEmpty() }?.let { lines += it.toString() }
    return lines.takeIf { it.isNotEmpty() }?.joinToString("\n")
  }

  /** What the search field does with an editor action. */
  internal enum class EditorAction {
    SEARCH,
    CONSUME,
    IGNORE,
  }

  /**
   * Returns what the search field does with [actionId], which comes with [keyAction] and
   * [repeatCount] for Enter on a physical keyboard.
   */
  internal fun editorAction(actionId: Int, keyAction: Int?, repeatCount: Int): EditorAction =
    when (actionId) {
      EditorInfo.IME_ACTION_SEARCH,
      EditorInfo.IME_ACTION_DONE,
      EditorInfo.IME_ACTION_GO -> EditorAction.SEARCH
      EditorInfo.IME_NULL ->
        when {
          keyAction == KeyEvent.ACTION_DOWN && repeatCount == 0 -> EditorAction.SEARCH
          keyAction == KeyEvent.ACTION_DOWN || keyAction == KeyEvent.ACTION_UP ->
            EditorAction.CONSUME
          else -> EditorAction.IGNORE
        }
      else -> EditorAction.IGNORE
    }

  /** Returns [titles] as a path of screens and categories. */
  @JvmStatic fun path(titles: List<CharSequence>): String = titles.joinToString(PATH_SEPARATOR)

  /**
   * Wraps [listView] with an inline search bar pinned at the top, including a Clear button that
   * appears while the field has text.
   */
  @JvmStatic
  @JvmOverloads
  fun wrapWithSearchBar(
    context: Context,
    listView: View,
    @StringRes hintRes: Int,
    initialQuery: String,
    listener: QueryListener,
    onFocusSearch: Runnable? = null,
    wrapContentList: Boolean = false,
    onAskAi: Consumer<String>? = null,
    initialAiVisible: Boolean = false,
    onEmptySubmit: Predicate<String>? = null,
  ): SearchBar {
    val density = context.resources.displayMetrics.density
    val padding = (16 * density).toInt()
    val minTarget = (MIN_TOUCH_TARGET_DP * density).toInt()
    val handler = Handler(Looper.getMainLooper())
    var currentQuery = initialQuery
    val pendingUpdate = Runnable { listener.onQueryChanged(currentQuery, true) }

    val clearButton =
      ImageButton(context).apply {
        setImageResource(android.R.drawable.ic_menu_close_clear_cancel)
        contentDescription = context.getString(R.string.settings_search_clear)
        val selectableBg = TypedValue()
        if (
          context.theme.resolveAttribute(
            android.R.attr.selectableItemBackgroundBorderless,
            selectableBg,
            true,
          )
        ) {
          setBackgroundResource(selectableBg.resourceId)
        } else {
          background = null
        }
        val tint = TypedValue()
        if (context.theme.resolveAttribute(android.R.attr.textColorSecondary, tint, true)) {
          val color =
            if (tint.resourceId != 0) context.getColor(tint.resourceId) else tint.data
          ImageViewCompat.setImageTintList(this, ColorStateList.valueOf(color))
        }
        minimumWidth = minTarget
        minimumHeight = minTarget
        visibility = if (initialQuery.isEmpty()) View.GONE else View.VISIBLE
      }

    val field =
      KeyboardSafeEditText(context).apply {
        hint = context.getString(hintRes)
        // Disable IME suggestions so closing the keyboard or refocusing does not rewrite the query.
        inputType =
          InputType.TYPE_CLASS_TEXT or
            InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS or
            InputType.TYPE_TEXT_VARIATION_FILTER
        imeOptions = EditorInfo.IME_ACTION_SEARCH or EditorInfo.IME_FLAG_NO_EXTRACT_UI
        isSingleLine = true
        isSaveEnabled = false
        minHeight = minTarget
        setText(initialQuery)
        setSelection(initialQuery.length)
        setOnFocusChangeListener { _, hasFocus ->
          if (hasFocus) {
            onFocusSearch?.run()
          }
        }
        doAfterTextChanged { text ->
          // Ignore callbacks fired from external Editable copies (such as in-process speech builders).
          if (text !== this.editableText) {
            return@doAfterTextChanged
          }
          val updated = this.text?.toString().orEmpty()
          // Ignore span-only changes triggered when the IME detaches or focus returns to the field.
          if (updated == currentQuery) {
            return@doAfterTextChanged
          }
          currentQuery = updated
          clearButton.visibility = if (currentQuery.isEmpty()) View.GONE else View.VISIBLE
          handler.removeCallbacks(pendingUpdate)
          if (currentQuery.trim().isEmpty()) {
            listener.onQueryChanged(currentQuery, false)
          } else {
            handler.postDelayed(pendingUpdate, UPDATE_DELAY_MS)
          }
        }
        setOnEditorActionListener { view, actionId, event ->
          when (editorAction(actionId, event?.action, event?.repeatCount ?: 0)) {
            EditorAction.SEARCH -> {
              handler.removeCallbacks(pendingUpdate)
              currentQuery = this.text?.toString().orEmpty()
              listener.onQueryChanged(currentQuery, true)
              (context.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager)
                ?.hideSoftInputFromWindow(view.windowToken, 0)
              onEmptySubmit?.test(currentQuery)
              true
            }
            EditorAction.CONSUME -> true
            EditorAction.IGNORE -> false
          }
        }
      }

    val aiButton =
      if (onAskAi != null) {
        ImageButton(context).apply {
          setImageResource(R.drawable.ic_settings_assistant)
          contentDescription = context.getString(R.string.settings_assistant_ask_button)
          val selectableBg = TypedValue()
          if (
            context.theme.resolveAttribute(
              android.R.attr.selectableItemBackgroundBorderless,
              selectableBg,
              true,
            )
          ) {
            setBackgroundResource(selectableBg.resourceId)
          } else {
            background = null
          }
          val tint = TypedValue()
          if (context.theme.resolveAttribute(android.R.attr.textColorSecondary, tint, true)) {
            val color =
              if (tint.resourceId != 0) context.getColor(tint.resourceId) else tint.data
            ImageViewCompat.setImageTintList(this, ColorStateList.valueOf(color))
          }
          minimumWidth = minTarget
          minimumHeight = minTarget
          visibility = if (initialAiVisible) View.VISIBLE else View.GONE
          setOnClickListener {
            (context.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager)
              ?.hideSoftInputFromWindow(field.windowToken, 0)
            onAskAi.accept(field.text?.toString().orEmpty().trim())
          }
        }
      } else {
        null
      }

    val bar = SearchBar(LinearLayout(context), field, clearButton, handler, pendingUpdate, aiButton)
    clearButton.setOnClickListener { bar.clear() }

    val row =
      LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(padding, padding / 2, padding / 2, 0)
        addView(field, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        addView(clearButton, LinearLayout.LayoutParams(minTarget, minTarget))
        if (aiButton != null) {
          addView(aiButton, LinearLayout.LayoutParams(minTarget, minTarget))
        }
      }

    val container = bar.container as LinearLayout
    container.orientation = LinearLayout.VERTICAL
    container.layoutParams =
      ViewGroup.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT,
        if (wrapContentList) ViewGroup.LayoutParams.WRAP_CONTENT
        else ViewGroup.LayoutParams.MATCH_PARENT,
      )
    container.addView(
      row,
      LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT,
        ViewGroup.LayoutParams.WRAP_CONTENT,
      ),
    )
    // Dialogs measure with AT_MOST height, so WRAP_CONTENT with weight shrinks only the list.
    val listHeight = if (wrapContentList) ViewGroup.LayoutParams.WRAP_CONTENT else 0
    container.addView(listView, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, listHeight, 1f))
    return bar
  }

  /**
   * Inline global search controller for the main settings screen: indexes every settings screen and
   * command in the background and replaces the preference list with ranked matches while a query is
   * typed.
   */
  class GlobalSearchController(
    private val fragment: PreferenceFragmentCompat,
    private val rootScreen: PreferenceScreen,
    private val onSettingsChanged: Runnable? = null,
  ) {
    private var query = ""
    private var shownQuery: String? = null
    private var entries: List<SettingsIndex.Entry>? = null
    private var candidates: List<Candidate> = emptyList()
    private var stopLoading: Runnable? = null
    private var searchBar: SearchBar? = null
    private var resultsScreen: PreferenceScreen? = null
    private val assistant =
      SettingsAssistantController(fragment) {
        onSettingsChanged?.run()
      }

    fun restoreQuery(savedInstanceState: Bundle?) {
      query = savedInstanceState?.getString(STATE_QUERY).orEmpty()
    }

    fun saveQuery(outState: Bundle) {
      outState.putString(STATE_QUERY, query)
    }

    fun refreshAiAvailability() {
      searchBar?.setAiButtonVisible(assistant.isAiAvailable())
    }

    fun wrapView(listView: View): View {
      val context = fragment.requireContext()
      val bar =
        wrapWithSearchBar(
          context = context,
          listView = listView,
          hintRes = R.string.settings_search_hint,
          initialQuery = query,
          listener = { newQuery, announce ->
            query = newQuery
            update(announce)
          },
          onFocusSearch = { ensureIndexStarted() },
          onAskAi = { asked -> assistant.open(asked) },
          initialAiVisible = assistant.isAiAvailable(),
          onEmptySubmit = { submitted ->
            val qWords = words(submitted)
            if (
              qWords.isNotEmpty() &&
                entries != null &&
                find(candidates, qWords).isEmpty() &&
                assistant.isAiAvailable()
            ) {
              assistant.open(submitted.trim())
              true
            } else {
              false
            }
          },
        )
      searchBar = bar
      if (words(query).isNotEmpty()) {
        ensureIndexStarted()
        update(announce = false)
      }
      return bar.container
    }

    fun destroyView() {
      stopLoading?.run()
      stopLoading = null
      assistant.onDestroyView()
      searchBar?.destroy()
      searchBar = null
      resultsScreen = null
      shownQuery = null
    }

    fun destroy() {
      destroyView()
      assistant.destroy()
    }

    private fun ensureIndexStarted() {
      if (entries != null || stopLoading != null || !fragment.isAdded) {
        return
      }
      val context = fragment.context ?: return
      stopLoading =
        SettingsIndex.buildInBackground(context) { built ->
          stopLoading = null
          if (!fragment.isAdded) return@buildInBackground
          // Leave entries null if a transient failure returned nothing so search can retry.
          if (built.isEmpty()) return@buildInBackground
          entries = built
          candidates =
            built.map { entry ->
              Candidate(
                name = entry.title,
                details = listOfNotNull(entry.summary),
                path = path(entry.path),
                keywords = entry.choices?.map { it.second }.orEmpty(),
              )
            }
          if (words(query).isNotEmpty()) {
            shownQuery = null
            update(announce = true)
          }
        }
    }

    private fun getOrCreateResultsScreen(context: Context): PreferenceScreen {
      val existing = resultsScreen
      if (existing != null) {
        return existing
      }
      return fragment.preferenceManager.createPreferenceScreen(context).also { resultsScreen = it }
    }

    private fun update(announce: Boolean) {
      val context = fragment.context ?: return
      val trimmed = query.trim()
      val queryWords = words(trimmed)
      if (queryWords.isEmpty()) {
        shownQuery = null
        if (fragment.preferenceScreen !== rootScreen) {
          fragment.preferenceScreen = rootScreen
        }
        return
      }
      ensureIndexStarted()
      val loaded = entries
      val screen = getOrCreateResultsScreen(context)
      if (loaded == null) {
        shownQuery = null
        screen.removeAll()
        screen.addPreference(
          AccessibilitySuitePreference(context).apply {
            key = "pref_settings_search_loading"
            isPersistent = false
            isSelectable = false
            isIconSpaceReserved = false
            title = context.getString(R.string.settings_search_loading)
          }
        )
        if (fragment.preferenceScreen !== screen) {
          fragment.preferenceScreen = screen
        }
        return
      }
      if (trimmed == shownQuery && fragment.preferenceScreen === screen) {
        return
      }
      shownQuery = trimmed
      val found = find(candidates, queryWords)
      screen.removeAll()
      if (found.isEmpty()) {
        screen.addPreference(
          AccessibilitySuitePreference(context).apply {
            key = "pref_settings_search_empty"
            isPersistent = false
            isSelectable = false
            isIconSpaceReserved = false
            title = context.getString(R.string.keyboard_shortcuts_no_results)
          }
        )
      } else {
        for (idx in found.take(MAX_INLINE_RESULTS)) {
          val entry = loaded[idx]
          val candidate = candidates[idx]
          screen.addPreference(
            AccessibilitySuitePreference(context).apply {
              key = "pref_settings_search_result_$idx"
              isPersistent = false
              isIconSpaceReserved = false
              title = entry.title
              summary = resultSummary(candidate, queryWords)
              setOnPreferenceClickListener {
                openFromMain(entry)
                true
              }
            }
          )
        }
      }
      if (fragment.preferenceScreen !== screen) {
        fragment.preferenceScreen = screen
      }
      fragment.listView?.scrollToPosition(0)
      if (announce) {
        announceCount(context, R.plurals.settings_search_results, found.size)
      }
    }

    private fun openFromMain(entry: SettingsIndex.Entry) {
      if (!fragment.isAdded) return
      if (entry.screen == fragment.javaClass.name && entry.args.isEmpty && entry.key != null) {
        val target = rootScreen.findPreference<Preference>(entry.key)
        val destination = target?.fragment
        if (!destination.isNullOrEmpty()) {
          fragment.startActivity(
            Intent(fragment.requireContext(), TalkBackSubSettings::class.java)
              .putExtra(FRAGMENT_NAME, destination)
              .putExtra(FRAGMENT_ARGS, Bundle(target.extras))
          )
          return
        }
        val intent = target?.intent
        if (intent != null) {
          try {
            fragment.startActivity(intent)
          } catch (_: ActivityNotFoundException) {
            // Ignore when the target system settings activity is missing.
          }
          return
        }
        query = ""
        shownQuery = null
        searchBar?.setQuery("")
        fragment.preferenceScreen = rootScreen
        show(fragment, entry.key)
        return
      }
      open(fragment, entry)
    }
  }

  /**
   * Inline row filter controller for long preference screens such as Gestures and Keyboard
   * shortcuts.
   */
  class RowsSearchController(
    private val fragment: PreferenceFragmentCompat,
    private var rootScreen: PreferenceScreen,
    @StringRes private val hintRes: Int,
    @PluralsRes private val resultsPluralRes: Int,
    private val include: Predicate<Preference>,
    private val openRow: Consumer<Preference>,
  ) {
    private var query = ""
    private var shownQuery: String? = null
    private var searchBar: SearchBar? = null
    private var resultsScreen: PreferenceScreen? = null

    fun setRootScreen(screen: PreferenceScreen) {
      rootScreen = screen
    }

    fun restoreQuery(savedInstanceState: Bundle?) {
      query = savedInstanceState?.getString(STATE_QUERY).orEmpty()
    }

    fun saveQuery(outState: Bundle) {
      outState.putString(STATE_QUERY, query)
    }

    fun wrapView(listView: View): View {
      val context = fragment.requireContext()
      val bar =
        wrapWithSearchBar(
          context = context,
          listView = listView,
          hintRes = hintRes,
          initialQuery = query,
          listener = { newQuery, announce ->
            query = newQuery
            update(announce, force = false)
          },
        )
      searchBar = bar
      if (words(query).isNotEmpty()) {
        update(announce = false, force = true)
      }
      return bar.container
    }

    /** Refreshes displayed summaries after a preference value changes while filtering. */
    fun refreshIfActive() {
      if (words(query).isNotEmpty()) {
        update(announce = false, force = true)
      }
    }

    fun destroyView() {
      searchBar?.destroy()
      searchBar = null
      resultsScreen = null
      shownQuery = null
    }

    private fun getOrCreateResultsScreen(context: Context): PreferenceScreen {
      val existing = resultsScreen
      if (existing != null) {
        return existing
      }
      return fragment.preferenceManager.createPreferenceScreen(context).also { resultsScreen = it }
    }

    private fun update(announce: Boolean, force: Boolean) {
      val context = fragment.context ?: return
      val trimmed = query.trim()
      val queryWords = words(trimmed)
      if (queryWords.isEmpty()) {
        shownQuery = null
        if (fragment.preferenceScreen !== rootScreen) {
          fragment.preferenceScreen = rootScreen
        }
        return
      }
      val screen = getOrCreateResultsScreen(context)
      if (!force && trimmed == shownQuery && fragment.preferenceScreen === screen) {
        return
      }
      shownQuery = trimmed
      val rows = mutableListOf<IndexedRow>()
      collectRows(rootScreen, emptyList(), include, rows)
      val candidates =
        rows.map { row ->
          Candidate(
            name = row.preference.title ?: "",
            details = listOf(row.preference.summary),
            path = row.path.takeIf { it.isNotEmpty() }?.let { path(it) },
            alwaysShowDetails = true,
          )
        }
      val found = find(candidates, queryWords)
      screen.removeAll()
      if (found.isEmpty()) {
        screen.addPreference(
          AccessibilitySuitePreference(context).apply {
            key = "pref_rows_search_empty"
            isPersistent = false
            isSelectable = false
            isIconSpaceReserved = false
            title = context.getString(R.string.keyboard_shortcuts_no_results)
          }
        )
      } else {
        for (idx in found.take(MAX_INLINE_RESULTS)) {
          val row = rows[idx]
          val candidate = candidates[idx]
          screen.addPreference(
            AccessibilitySuitePreference(context).apply {
              key = "pref_rows_search_result_$idx"
              isPersistent = false
              isIconSpaceReserved = false
              title = row.preference.title
              summary = resultSummary(candidate, queryWords)
              setOnPreferenceClickListener {
                if (this@RowsSearchController.fragment.isAdded) {
                  openRow.accept(row.preference)
                }
                true
              }
            }
          )
        }
      }
      if (fragment.preferenceScreen !== screen) {
        fragment.preferenceScreen = screen
      }
      fragment.listView?.scrollToPosition(0)
      if (announce) {
        announceCount(context, resultsPluralRes, found.size)
      }
    }
  }

  private class IndexedRow(val preference: Preference, val path: List<CharSequence>)

  private fun collectRows(
    group: PreferenceGroup,
    path: List<CharSequence>,
    include: Predicate<Preference>,
    rows: MutableList<IndexedRow>,
  ) {
    val category = group as? AccessibilitySuitePreferenceCategory
    for (i in 0 until group.preferenceCount) {
      val preference = group.getPreference(i)
      val hiddenByCollapse = category != null && category.isHiddenByCollapse(preference)
      if (!preference.isVisible && !hiddenByCollapse) {
        continue
      }
      if (preference is PreferenceCategory) {
        val nextPath = preference.title?.takeIf { it.isNotEmpty() }?.let { path + it } ?: path
        collectRows(preference, nextPath, include, rows)
      } else if (preference is PreferenceGroup) {
        val nextPath = preference.title?.takeIf { it.isNotEmpty() }?.let { path + it } ?: path
        collectRows(preference, nextPath, include, rows)
      } else if (
        preference.isEnabled && !preference.title.isNullOrEmpty() && include.test(preference)
      ) {
        rows += IndexedRow(preference, path)
      }
    }
  }

  private fun announceCount(context: Context, @PluralsRes pluralRes: Int, count: Int) {
    PreferencesActivityUtils.announceText(
      if (count == 0) context.getString(R.string.keyboard_shortcuts_no_results)
      else context.resources.getQuantityString(pluralRes, count, count),
      context,
    )
  }

  /** Opens the screen of [entry], with its preference focused. */
  private fun open(fragment: PreferenceFragmentCompat, entry: SettingsIndex.Entry) {
    if (entry.screen == fragment.javaClass.name && entry.args.isEmpty && entry.key != null) {
      show(fragment, entry.key)
      return
    }
    val args = Bundle(entry.args)
    entry.key?.let { args.putString(ARG_FOUND_KEY, it) }
    fragment.startActivity(
      Intent(fragment.requireContext(), TalkBackSubSettings::class.java)
        .putExtra(FRAGMENT_NAME, entry.screen)
        .putExtra(FRAGMENT_ARGS, args)
    )
  }

  /**
   * Scrolls to and focuses the preference that search opened [fragment]'s screen for, if it did.
   * Call once the fragment's view is created.
   */
  @JvmStatic
  fun showFound(fragment: PreferenceFragmentCompat) {
    val args = fragment.arguments ?: return
    val key = args.getString(ARG_FOUND_KEY) ?: return
    // Only when the screen first opens, not when it is created again.
    args.remove(ARG_FOUND_KEY)
    show(fragment, key)
  }

  private fun show(fragment: PreferenceFragmentCompat, key: String) {
    val preference =
      fragment.findPreference<Preference>((fragment as? FoundKey)?.foundKey(key) ?: key) ?: return
    expandParents(preference)
    val list = fragment.listView ?: return
    // Wait until expanding categories updates adapter positions.
    list.post { scrollToAndFocus(list, preference, SHOW_TRIES) }
  }

  @JvmStatic
  fun expandParents(preference: Preference) {
    var parent = preference.parent
    while (parent != null) {
      if (parent is AccessibilitySuitePreferenceCategory) {
        parent.setCollapsed(false)
      }
      parent = parent.parent
    }
  }

  /**
   * Scrolls [list] to the row of [preference] and focuses it once layout places it. Retries at most
   * [triesLeft] times while dynamic rows settle.
   */
  private fun scrollToAndFocus(list: RecyclerView, preference: Preference, triesLeft: Int) {
    val adapter = list.adapter as? PreferenceGroup.PreferencePositionCallback ?: return
    val position = adapter.getPreferenceAdapterPosition(preference)
    if (position < 0) {
      if (triesLeft > 1) list.post { scrollToAndFocus(list, preference, triesLeft - 1) }
      return
    }
    list.addOnLayoutChangeListener(
      object : View.OnLayoutChangeListener {
        override fun onLayoutChange(
          v: View,
          left: Int,
          top: Int,
          right: Int,
          bottom: Int,
          oldLeft: Int,
          oldTop: Int,
          oldRight: Int,
          oldBottom: Int,
        ) {
          list.removeOnLayoutChangeListener(this)
          val row =
            list
              .findViewHolderForAdapterPosition(adapter.getPreferenceAdapterPosition(preference))
              ?.itemView
          if (row != null) {
            row.performAccessibilityAction(AccessibilityNodeInfo.ACTION_ACCESSIBILITY_FOCUS, null)
          } else if (triesLeft > 1) {
            list.post { scrollToAndFocus(list, preference, triesLeft - 1) }
          }
        }
      }
    )
    val layoutManager = list.layoutManager
    if (layoutManager is LinearLayoutManager) {
      layoutManager.scrollToPositionWithOffset(position, 0)
    } else {
      list.scrollToPosition(position)
    }
    list.requestLayout()
  }

  private const val STATE_QUERY = "settings_search_query"
}
