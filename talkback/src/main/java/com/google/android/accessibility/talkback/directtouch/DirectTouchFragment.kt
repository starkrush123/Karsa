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

package com.google.android.accessibility.talkback.directtouch

import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.InputMethodManager
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.view.ViewCompat
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat.AccessibilityActionCompat
import androidx.core.view.accessibility.AccessibilityViewCommand
import androidx.preference.CheckBoxPreference
import androidx.preference.Preference
import androidx.preference.PreferenceCategory
import androidx.preference.PreferenceViewHolder
import com.google.android.accessibility.talkback.R
import com.google.android.accessibility.talkback.preference.PreferencesActivityUtils
import com.google.android.accessibility.talkback.preference.base.TalkbackBaseFragment
import com.google.android.accessibility.talkback.preference.search.SettingsSearch
import com.google.android.accessibility.utils.SharedPreferencesUtils
import java.io.InputStream
import java.util.concurrent.Executors

/**
 * Settings for direct touch: the master switch, what Backtalk reports when it changes, the apps
 * that get raw touch, and backup and restore. Each app has an action that turns direct typing on
 * or off for it, which screen reader users reach from the actions menu.
 */
class DirectTouchFragment : TalkbackBaseFragment() {
  private lateinit var prefs: SharedPreferences
  private var appsCategory: PreferenceCategory? = null
  private var controlPreferences: List<Preference> = emptyList()
  private var allApps: List<AppEntry> = emptyList()
  private var appsLoaded = false
  private var query = ""
  private var shownQuery: String? = null
  private var searchBar: SettingsSearch.SearchBar? = null

  private val createBackup =
    registerForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
      if (uri != null) {
        writeBackup(uri)
      }
    }

  private val openBackup =
    registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
      if (uri != null) {
        readBackup(uri)
      }
    }

  public override fun getTitle(): CharSequence = getText(R.string.title_pref_direct_touch)

  override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
    prefs = SharedPreferencesUtils.getSharedPreferences(requireContext())
    query = savedInstanceState?.getString(STATE_QUERY).orEmpty()
    buildScreen()
  }

  override fun onCreateView(
    inflater: LayoutInflater,
    container: ViewGroup?,
    savedInstanceState: Bundle?,
  ): View {
    val list = super.onCreateView(inflater, container, savedInstanceState)
    val bar =
      SettingsSearch.wrapWithSearchBar(
        context = requireContext(),
        listView = list,
        hintRes = R.string.direct_touch_search_hint,
        initialQuery = query,
        listener = { newQuery, announce ->
          query = newQuery
          updateAppsList(announce)
        },
      )
    searchBar = bar
    return bar.container
  }

  override fun onSaveInstanceState(outState: Bundle) {
    super.onSaveInstanceState(outState)
    outState.putString(STATE_QUERY, query)
  }

  override fun onDestroyView() {
    searchBar?.destroy()
    searchBar = null
    super.onDestroyView()
  }

  private fun buildScreen() {
    val context = requireContext()
    val screen = preferenceManager.createPreferenceScreen(context)
    val controls =
      listOf(
        switchPreference(
          context,
          DirectTouchSettings.PREF_MASTER,
          R.string.pref_direct_touch_master,
          R.string.pref_direct_touch_master_summary,
          DirectTouchSettings.isMasterEnabled(prefs),
        ),
        switchPreference(
          context,
          DirectTouchSettings.PREF_SPEECH,
          R.string.pref_direct_touch_speech,
          null,
          DirectTouchSettings.isSpeechEnabled(prefs),
        ),
        switchPreference(
          context,
          DirectTouchSettings.PREF_HAPTICS,
          R.string.pref_direct_touch_haptics,
          null,
          DirectTouchSettings.isHapticsEnabled(prefs),
        ),
        actionPreference(context, R.string.pref_direct_touch_backup) {
          createBackup.launch(BACKUP_FILE_NAME)
        },
        actionPreference(context, R.string.pref_direct_touch_restore) {
          openBackup.launch(arrayOf("application/json", "text/plain"))
        },
      )
    controls.forEach { screen.addPreference(it) }
    controlPreferences = controls
    val category =
      PreferenceCategory(context).apply {
        setTitle(R.string.direct_touch_apps_category)
        isIconSpaceReserved = false
      }
    screen.addPreference(category)
    appsCategory = category
    appsLoaded = false
    shownQuery = null
    preferenceScreen = screen
    updateAppsList(announce = false)
    loadApps(context)
  }

  private fun switchPreference(
    context: Context,
    key: String,
    title: Int,
    summary: Int?,
    checked: Boolean,
  ) =
    CheckBoxPreference(context).apply {
      this.key = key
      isPersistent = false
      layoutResource = R.layout.listitem_2texts
      setTitle(title)
      summary?.let { setSummary(it) }
      isChecked = checked
      setOnPreferenceChangeListener { _, newValue ->
        prefs.edit().putBoolean(key, newValue as Boolean).apply()
        true
      }
    }

  private fun actionPreference(context: Context, title: Int, onClick: () -> Unit) =
    Preference(context).apply {
      isPersistent = false
      layoutResource = R.layout.listitem_2texts
      setTitle(title)
      setOnPreferenceClickListener {
        onClick()
        true
      }
    }

  /** Lists the apps on a background thread, because loading every label is slow. */
  private fun loadApps(context: Context) {
    val appContext = context.applicationContext
    executor.execute {
      val pm = appContext.packageManager
      val launcher = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
      // Keyboards too, which often have no launcher icon, for those that speak for themselves.
      val keyboards =
        appContext.getSystemService(InputMethodManager::class.java)?.enabledInputMethodList.orEmpty()
      val entries =
        (pm.queryIntentActivities(launcher, 0).map {
            it.activityInfo.packageName to it.loadLabel(pm).toString()
          } + keyboards.map { it.packageName to it.loadLabel(pm).toString() })
          .distinctBy { it.first }
          .filter { (pkg, _) -> pkg != appContext.packageName }
          .map { (pkg, label) -> AppEntry(pkg, label, DirectTouchSettings.isAppEnabled(prefs, pkg)) }
      val sorted = DirectTouchApps.sort(entries)
      main.post {
        if (!isAdded) {
          return@post
        }
        allApps = sorted
        appsLoaded = true
        shownQuery = null
        updateAppsList(announce = SettingsSearch.words(query).isNotEmpty())
      }
    }
  }

  private fun updateAppsList(announce: Boolean) {
    val context = context ?: return
    val category = appsCategory ?: return
    val trimmed = query.trim()
    val queryWords = SettingsSearch.words(trimmed)
    val filtering = queryWords.isNotEmpty()
    controlPreferences.forEach { it.isVisible = !filtering }
    if (!appsLoaded) {
      if (filtering) {
        shownQuery = null
        category.removeAll()
        category.addPreference(
          Preference(context).apply {
            key = "pref_direct_touch_apps_loading"
            isPersistent = false
            isSelectable = false
            layoutResource = R.layout.listitem_2texts
            title = context.getString(R.string.direct_touch_search_loading)
          }
        )
      }
      return
    }
    if (trimmed == shownQuery) {
      return
    }
    shownQuery = trimmed
    val visibleApps = if (filtering) DirectTouchApps.filter(allApps, trimmed) else allApps
    category.removeAll()
    if (filtering && visibleApps.isEmpty()) {
      category.addPreference(
        Preference(context).apply {
          key = "pref_direct_touch_apps_empty"
          isPersistent = false
          isSelectable = false
          layoutResource = R.layout.listitem_2texts
          title = context.getString(R.string.keyboard_shortcuts_no_results)
        }
      )
    } else {
      visibleApps.forEachIndexed { index, entry ->
        category.addPreference(AppPreference(context, entry).apply { order = index })
      }
    }
    listView?.scrollToPosition(0)
    if (announce && filtering) {
      PreferencesActivityUtils.announceText(
        if (visibleApps.isEmpty()) context.getString(R.string.keyboard_shortcuts_no_results)
        else
          resources.getQuantityString(
            R.plurals.direct_touch_search_results,
            visibleApps.size,
            visibleApps.size,
          ),
        context,
      )
    }
  }

  // The file can be on a cloud provider, and the settings screen shares its main thread with the
  // screen reader.
  private fun writeBackup(uri: Uri) {
    val context = requireContext().applicationContext
    val json = DirectTouchSettings.exportJson(prefs)
    executor.execute {
      val written =
        try {
          context.contentResolver.openOutputStream(uri)?.use { it.write(json.toByteArray()) } != null
        } catch (_: Exception) {
          false
        }
      main.post {
        if (isAdded) {
          toast(if (written) R.string.direct_touch_backup_done else R.string.direct_touch_backup_failed)
        }
      }
    }
  }

  private fun readBackup(uri: Uri) {
    val context = requireContext().applicationContext
    executor.execute {
      val json =
        try {
          context.contentResolver.openInputStream(uri)?.use(::readLimited)?.decodeToString()
        } catch (_: Exception) {
          null
        }
      main.post {
        if (!isAdded) return@post
        if (json != null && DirectTouchSettings.importJson(prefs, json)) {
          toast(R.string.direct_touch_restore_done)
          buildScreen()
        } else {
          toast(R.string.direct_touch_restore_failed)
        }
      }
    }
  }

  /** Up to [MAX_BACKUP_BYTES] of [input], or null for a file larger than any backup. */
  private fun readLimited(input: InputStream): ByteArray? {
    val buffer = ByteArray(MAX_BACKUP_BYTES + 1)
    var length = 0
    while (length < buffer.size) {
      val count = input.read(buffer, length, buffer.size - length)
      if (count < 0) break
      length += count
    }
    return if (length > MAX_BACKUP_BYTES) null else buffer.copyOf(length)
  }

  private fun toast(message: Int) {
    Toast.makeText(requireContext(), message, Toast.LENGTH_SHORT).show()
  }

  private inner class AppPreference(context: Context, private val entry: AppEntry) :
    CheckBoxPreference(context) {
    init {
      key = entry.packageName
      isPersistent = false
      layoutResource = R.layout.listitem_2texts
      title = entry.label
      isChecked = entry.enabled
      updateSummary()
      setOnPreferenceChangeListener { _, newValue ->
        val enabled = newValue as Boolean
        DirectTouchSettings.setAppEnabled(prefs, entry.packageName, enabled)
        allApps =
          DirectTouchApps.sort(
            allApps.map {
              if (it.packageName == entry.packageName) it.copy(enabled = enabled) else it
            }
          )
        true
      }
    }

    private fun updateSummary() {
      summary =
        if (DirectTouchSettings.isDirectTyping(prefs, entry.packageName)) {
          context.getString(R.string.direct_touch_typing_summary_on)
        } else {
          null
        }
    }

    override fun onBindViewHolder(holder: PreferenceViewHolder) {
      super.onBindViewHolder(holder)
      // Rows are reused for other apps, so every bind replaces the action.
      val typing = DirectTouchSettings.isDirectTyping(prefs, entry.packageName)
      val label =
        context.getString(
          if (typing) R.string.direct_touch_action_typing_off
          else R.string.direct_touch_action_typing_on
        )
      ViewCompat.replaceAccessibilityAction(
        holder.itemView,
        AccessibilityActionCompat(ACTION_TYPING, label),
        label,
        AccessibilityViewCommand { _, _ -> toggleTyping() },
      )
    }

    private fun toggleTyping(): Boolean {
      val typing = DirectTouchSettings.isDirectTyping(prefs, entry.packageName)
      DirectTouchSettings.setDirectTyping(prefs, entry.packageName, !typing)
      updateSummary()
      notifyChanged()
      return true
    }
  }

  private companion object {
    const val BACKUP_FILE_NAME = "backtalk-direct-touch.json"
    const val STATE_QUERY = "direct_touch_search_query"
    val ACTION_TYPING = R.id.accessibility_custom_action_0
    val executor = Executors.newSingleThreadExecutor()
    val main = Handler(Looper.getMainLooper())
    const val MAX_BACKUP_BYTES = 1024 * 1024
  }
}
