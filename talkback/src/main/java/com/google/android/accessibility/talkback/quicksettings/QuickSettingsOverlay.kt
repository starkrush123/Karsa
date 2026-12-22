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

package com.google.android.accessibility.talkback.quicksettings

import android.accessibilityservice.AccessibilityService
import android.app.KeyguardManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.os.SystemClock
import android.provider.Settings
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import android.text.TextUtils
import android.util.TypedValue
import android.view.ContextThemeWrapper
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityNodeInfo.AccessibilityAction
import android.view.accessibility.AccessibilityWindowInfo
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import androidx.annotation.StringRes
import androidx.core.os.HandlerCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.google.android.accessibility.talkback.R
import com.google.android.accessibility.talkback.TalkBackService
import com.google.android.accessibility.talkback.actor.SystemActionPerformer
import com.google.android.accessibility.talkback.notificationlist.NotificationListService
import com.google.android.accessibility.talkback.preference.TalkBackPreferencesActivity
import com.google.android.accessibility.talkback.preference.base.announce
import com.google.android.accessibility.talkback.shizuku.ShizukuGrants
import com.google.android.accessibility.talkback.shizuku.ShizukuShell
import com.google.android.accessibility.utils.SharedPreferencesUtils
import com.google.android.accessibility.utils.preference.PreferencesActivity
import com.google.android.libraries.accessibility.utils.log.LogUtils
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/**
 * Accessibility overlay for Karsa's quick settings panel.
 *
 * Uses a non-focusable accessibility overlay instead of an Activity so foreground media apps such
 * as video players stay active while the panel is open. Main thread only.
 */
class QuickSettingsOverlay(private val service: TalkBackService) {
  private val handler = Handler(Looper.getMainLooper())
  private val focusToken = Any()

  private var root: ScrollView? = null
  private var themedContext: Context? = null
  private var shownConfig: Configuration? = null
  private var focusBefore: AccessibilityNodeInfo? = null
  private var openedOver: CharSequence? = null
  private var openedAtMs: Long = 0L
  private var backKeyDown = false
  private var sessionId = 0

  private var column: LinearLayout? = null
  private var grid: LinearLayout? = null
  private val gridRows = ArrayList<LinearLayout>()
  private val gridDelegate = GridDelegate()
  private var columns = 2
  private var cellMarginPx = 0

  private var shown: List<View> = emptyList()
  private var controls: QuickControls? = null
  private var edit: Button? = null
  private var systemQuickSettings: Button? = null

  private var background: ExecutorService? = null

  private val rows = HashMap<String, View>()
  private var items: List<QuickItem> = emptyList()
  private var appTiles: Map<ComponentName, AppTile> = emptyMap()

  private var tileStates: Map<String, TileState> = emptyMap()
  private var readingTiles = false
  private var readTilesAgain = false

  private val pending = HashMap<String, Pair<Boolean, Long>>()
  private val clickedStates = HashMap<String, Pair<CharSequence?, Boolean?>>()

  private var focusedView: View? = null
  private var opening = false

  private val refreshRunnable = Runnable { refresh() }

  val isShowing: Boolean
    get() = root != null

  /** Opens the panel over the active app, or reopens it from the top when already open. */
  fun open(): Boolean {
    val before =
      if (isShowing) focusBefore else service.findFocus(AccessibilityNodeInfo.FOCUS_ACCESSIBILITY)
    val over =
      if (isShowing) {
        openedOver
      } else {
        before?.packageName ?: service.rootInActiveWindow?.packageName
      }
    close(restoreFocus = false)
    return show(before, over, focusItemId = null)
  }

  /** Closes the panel without restoring focus (used on screen off, calls, service stop). */
  fun close() {
    close(restoreFocus = false)
  }

  /** Closes the panel and restores accessibility focus to the item focused before opening. */
  fun back(): Boolean {
    if (!isShowing) return false
    close(restoreFocus = true)
    return true
  }

  /** Intercepts Back to close the panel, and closes it when leaving to another system screen. */
  fun onGlobalAction(action: Int): Boolean {
    if (!isShowing) return false
    if (action == AccessibilityService.GLOBAL_ACTION_BACK) return back()
    if (action in LEAVING_ACTIONS) close(restoreFocus = false)
    return false
  }

  /** Closes the panel when another app moves in front of the app it was opened over. */
  fun onAppWindowShown(packageName: CharSequence?) {
    if (!isShowing || SystemPanelClicker.shouldDrop(packageName)) return
    // When opened from NotificationListActivity, that activity finishes right after opening this
    // overlay and reveals the underlying app, which becomes the app this panel sits over.
    if (
      TextUtils.equals(openedOver, service.packageName) &&
        !packageName.isNullOrEmpty() &&
        !TextUtils.equals(packageName, service.packageName) &&
        !TextUtils.equals(packageName, SYSTEM_UI_PACKAGE) &&
        SystemClock.uptimeMillis() - openedAtMs < OWN_ACTIVITY_HANDOFF_MS
    ) {
      openedOver = packageName
      return
    }
    if (closesFor(packageName, openedOver, service.packageName)) {
      LogUtils.d(TAG, "Closing Quick Settings overlay for window of %s", packageName)
      close(restoreFocus = false)
    }
  }

  /** Closes the panel when a phone call starts. */
  fun onCallStarted() {
    close(restoreFocus = false)
  }

  /** Handles Back and Escape hardware keys while the non-focusable overlay is open. */
  fun onKeyEvent(event: KeyEvent): Boolean {
    if (event.keyCode != KeyEvent.KEYCODE_BACK && event.keyCode != KeyEvent.KEYCODE_ESCAPE) {
      return false
    }
    return when (event.action) {
      KeyEvent.ACTION_DOWN -> {
        backKeyDown = isShowing
        backKeyDown
      }
      KeyEvent.ACTION_UP -> {
        if (!backKeyDown) return false
        backKeyDown = false
        back()
        true
      }
      else -> false
    }
  }

  /** Rebuilds the panel when theme, language, font scale, or orientation changes. */
  fun onConfigurationChanged(newConfig: Configuration) {
    val shown = shownConfig ?: return
    if (!isShowing || (shown.diff(newConfig) and REBUILD_CHANGES) == 0) return
    val before = focusBefore
    val over = openedOver
    val focusedId = rows.entries.firstOrNull { it.value === focusedView }?.key
    close(restoreFocus = false)
    show(before, over, focusItemId = focusedId)
  }

  /** Returns whether [window] is this overlay's accessibility window. */
  fun isOwnWindow(context: Context, window: AccessibilityWindowInfo): Boolean =
    isShowing &&
      window.type == AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY &&
      TextUtils.equals(window.title, context.getString(R.string.quick_settings_title))

  private fun show(
    before: AccessibilityNodeInfo?,
    over: CharSequence?,
    focusItemId: String?,
  ): Boolean {
    val themed = ContextThemeWrapper(service, R.style.TalkBackSettings)
    val panelControls = QuickControls(themed)
    val panelColumn =
      LinearLayout(themed).apply {
        orientation = LinearLayout.VERTICAL
        accessibilityDelegate = FocusTracker()
      }
    val panelGrid =
      LinearLayout(themed).apply {
        orientation = LinearLayout.VERTICAL
        accessibilityDelegate = gridDelegate
      }
    val editButton =
      button(themed, R.string.quick_settings_edit) {
        close(restoreFocus = false)
        openActivity(
          Intent(service, TalkBackPreferencesActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
            .putExtra(PreferencesActivity.FRAGMENT_NAME, QuickSettingsItemsFragment::class.java.name)
        )
      }
    val systemButton =
      button(themed, R.string.quick_settings_system) {
        close(restoreFocus = false)
        service.performGlobalAction(AccessibilityService.GLOBAL_ACTION_QUICK_SETTINGS)
      }
    val scroll =
      ScrollView(themed).apply {
        setBackgroundColor(themeColor(themed, android.R.attr.colorBackground, defaultBackground(themed)))
        addView(panelColumn)
      }
    ViewCompat.setOnApplyWindowInsetsListener(scroll) { view, insets ->
      val bars =
        insets.getInsets(
          WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()
        )
      view.setPadding(bars.left, bars.top, bars.right, bars.bottom)
      insets
    }

    val params =
      WindowManager.LayoutParams().apply {
        type = WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY
        format = PixelFormat.TRANSLUCENT
        // Non-focusable keeps the underlying app active so video playback does not pause.
        flags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
        width = WindowManager.LayoutParams.MATCH_PARENT
        height = WindowManager.LayoutParams.MATCH_PARENT
        title = service.getString(R.string.quick_settings_title)
      }
    try {
      service.getSystemService(WindowManager::class.java).addView(scroll, params)
    } catch (e: RuntimeException) {
      LogUtils.e(TAG, e, "Couldn't open Quick Settings overlay")
      return false
    }

    sessionId++
    root = scroll
    themedContext = themed
    shownConfig = Configuration(service.resources.configuration)
    focusBefore = before
    openedOver = over
    openedAtMs = SystemClock.uptimeMillis()
    column = panelColumn
    grid = panelGrid
    controls = panelControls
    edit = editButton
    systemQuickSettings = systemButton
    cellMarginPx = dp(themed, 4)
    opening = true
    background = Executors.newSingleThreadExecutor { Thread(it, TAG) }

    panelControls.start { scheduleRefresh() }
    ShizukuShell.hold(service)
    appTiles = SystemTiles.appTiles(service).associateBy { it.component }
    items = QuickSettingsItems.shown(service, panelControls, appTiles.keys)
    columns = QuickSettingsItems.columns(SharedPreferencesUtils.getSharedPreferences(service))
    rows.clear()
    gridRows.clear()
    pending.clear()
    clickedStates.clear()
    focusedView = null
    shown = emptyList()

    if (!SystemTiles.canRead(service) && ShizukuShell.isAllowed()) {
      grantDumpAccess(SystemTiles.GRANTS, sessionId)
    }
    refresh(initialFocusId = focusItemId, initialWindowOpen = true)
    readTiles()
    return true
  }

  private fun close(restoreFocus: Boolean) {
    handler.removeCallbacksAndMessages(null)
    backKeyDown = false
    val view = root ?: return
    sessionId++
    root = null
    themedContext = null
    shownConfig = null
    column = null
    grid = null
    edit = null
    systemQuickSettings = null
    controls?.stop()
    controls = null
    ShizukuShell.release()
    background?.shutdownNow()
    background = null
    readingTiles = false
    readTilesAgain = false
    rows.clear()
    gridRows.clear()
    pending.clear()
    clickedStates.clear()
    shown = emptyList()
    focusedView = null
    opening = false
    val before = focusBefore
    focusBefore = null
    openedOver = null
    try {
      service.getSystemService(WindowManager::class.java).removeViewImmediate(view)
    } catch (e: RuntimeException) {
      LogUtils.w(TAG, "Couldn't remove Quick Settings overlay: %s", e.message)
    }
    if (restoreFocus && before != null) {
      HandlerCompat.postDelayed(
        handler,
        {
          if (!isShowing && before.refresh()) {
            before.performAction(AccessibilityNodeInfo.ACTION_ACCESSIBILITY_FOCUS)
          }
        },
        focusToken,
        PAGE_FOCUS_DELAY_MS,
      )
    }
  }

  private fun scheduleRefresh() {
    if (!isShowing) return
    handler.removeCallbacks(refreshRunnable)
    handler.postDelayed(refreshRunnable, REFRESH_DELAY_MS)
  }

  private fun refresh(initialFocusId: String? = null, initialWindowOpen: Boolean = false) {
    handler.removeCallbacks(refreshRunnable)
    val panelColumn = column ?: return
    val panelGrid = grid ?: return
    val editButton = edit ?: return
    val systemButton = systemQuickSettings ?: return
    val now = SystemClock.uptimeMillis()
    pending.values.removeAll { it.second <= now }
    val cells = ArrayList<View>()
    for (item in items) {
      val cell =
        when (item) {
          is QuickItem.Control -> bindControl(item)
          is QuickItem.Tile -> bindTile(item)
          is QuickItem.SystemTile -> bindSystemTile(item)
        }
      cell?.let { cells.add(it) }
    }
    val views = cells + listOf(editButton, systemButton)
    var focusAfter: View? = null
    if (opening) {
      opening = false
      focusAfter = initialFocusId?.let { rows[it] } ?: views.firstOrNull()
    }
    focusedView
      ?.takeIf { it !in views }
      ?.let { shown.indexOf(it) }
      ?.takeIf { it >= 0 }
      ?.let { index ->
        focusedView = null
        focusAfter = views[minOf(index, views.size - 1)]
      }
    layOutGrid(cells, panelGrid)
    setChildren(panelColumn, listOf(panelGrid, editButton, systemButton))
    shown = views
    focusAfter?.let { view ->
      focusLater(
        focusTarget(view),
        if (initialWindowOpen) WINDOW_FOCUS_DELAY_MS else PAGE_FOCUS_DELAY_MS,
      )
    }
    pending.values.minOfOrNull { it.second }?.let { handler.postAtTime(refreshRunnable, it + 1) }
  }

  private fun layOutGrid(cells: List<View>, panelGrid: LinearLayout) {
    val context = themedContext ?: return
    val rowCount = (cells.size + columns - 1) / columns
    while (gridRows.size < rowCount) {
      gridRows +=
        LinearLayout(context).apply {
          orientation = LinearLayout.HORIZONTAL
          importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
          accessibilityDelegate = FocusTracker()
          layoutParams =
            LinearLayout.LayoutParams(
              LinearLayout.LayoutParams.MATCH_PARENT,
              LinearLayout.LayoutParams.WRAP_CONTENT,
            )
        }
    }
    val rowsShown = gridRows.subList(0, rowCount)
    rowsShown.forEachIndexed { row, rowView ->
      val inRow = cells.subList(row * columns, minOf(cells.size, (row + 1) * columns))
      inRow.forEachIndexed { columnIndex, cell ->
        cell.layoutParams =
          LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f).apply {
            setMargins(cellMarginPx, cellMarginPx, cellMarginPx, cellMarginPx)
          }
        if (cell.background == null) cell.background = cellBackground(context)
        cell.setTag(R.id.quick_settings_cell, intArrayOf(row, columnIndex))
        focusTarget(cell).setTag(R.id.quick_settings_cell, intArrayOf(row, columnIndex))
      }
      setChildren(rowView, inRow + spacers(context, rowView, columns - inRow.size))
    }
    gridDelegate.size = rowCount to columns
    setChildren(panelGrid, rowsShown.toList())
  }

  private fun cellBackground(context: Context): GradientDrawable =
    GradientDrawable().apply {
      cornerRadius = dp(context, 12).toFloat()
      setStroke(dp(context, 1), CELL_OUTLINE)
    }

  private fun spacers(context: Context, row: LinearLayout, count: Int): List<View> {
    @Suppress("UNCHECKED_CAST")
    val kept =
      (row.getTag(R.id.quick_settings_spacers) as? MutableList<View>)
        ?: ArrayList<View>().also { row.setTag(R.id.quick_settings_spacers, it) }
    while (kept.size < count) {
      kept +=
        View(context).apply {
          importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
          layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f)
        }
    }
    return kept.take(count)
  }

  private class GridDelegate : View.AccessibilityDelegate() {
    var size = 0 to 0

    @Suppress("DEPRECATION") // CollectionInfo's constructor needs Android 13.
    override fun onInitializeAccessibilityNodeInfo(host: View, info: AccessibilityNodeInfo) {
      super.onInitializeAccessibilityNodeInfo(host, info)
      info.collectionInfo =
        AccessibilityNodeInfo.CollectionInfo.obtain(size.first, size.second, false)
    }
  }

  private fun bindControl(item: QuickItem.Control): View? {
    val panelControls = controls ?: return null
    val control = item.control
    val title = service.getString(control.title)
    return when (control.kind) {
      QuickControl.Kind.SWITCH -> {
        val actual = panelControls.isOn(control)
        val on = pending[item.id]?.first?.takeIf { actual != null } ?: actual
        if (pending[item.id]?.first == actual) {
          pending.remove(item.id)
        }
        val row = textRow(item.id)
        bindText(row, title, panelControls.subtitle(control))
        setState(row, ROLE_SWITCH, on, on?.let { onOffText(it) }) {
          if (on == null) switchUnknown(item) else toggle(item, on)
        }
        setLongClick(row, panelControls.settingsIntent(control))
        row
      }
      QuickControl.Kind.CHOICE -> {
        val choice = panelControls.choice(control) ?: return null
        val row = textRow(item.id)
        bindText(row, title, null)
        val change = { value: Int ->
          val result = panelControls.setChoice(control, value) { refresh() }
          if (result == QuickControls.Change.OPENED) {
            close(restoreFocus = false)
          } else if (result == QuickControls.Change.DONE) {
            refresh()
          }
        }
        setState(row, ROLE_BUTTON, null, choice.current.label) {
          if (choice.options.isEmpty()) return@setState
          val index = choice.options.indexOfFirst { it.value == choice.current.value }
          change(choice.options[(index + 1) % choice.options.size].value)
        }
        delegate(row).actions =
          choice.options
            .filter { it.value != choice.current.value }
            .map { other -> RowAction(other.label) { change(other.value) } }
        setLongClick(row, panelControls.settingsIntent(control))
        row
      }
      QuickControl.Kind.SLIDER -> {
        val state = panelControls.slider(control) ?: return null
        bindSlider(item, control, title, state)
      }
      QuickControl.Kind.BUTTON -> {
        val row = textRow(item.id)
        bindText(row, title, panelControls.buttonText(control))
        setState(row, ROLE_BUTTON, null, null) {
          if (panelControls.press(control) == QuickControls.Change.OPENED) {
            close(restoreFocus = false)
          }
        }
        setLongClick(
          row,
          panelControls.settingsIntent(control).takeIf { control != QuickControl.BATTERY },
        )
        row
      }
      QuickControl.Kind.MEDIA -> bindMedia(item, title)
    }
  }

  private fun bindMedia(item: QuickItem.Control, title: String): View {
    val panelControls = controls ?: return textRow(item.id)
    val row = textRow(item.id)
    if (!panelControls.hasNotificationAccess()) {
      bindText(row, title, service.getString(R.string.notification_list_no_access))
      setState(row, ROLE_BUTTON, null, null) { openActivityAndClose(notificationAccessIntent()) }
      setLongClick(row, null)
      return row
    }
    val media = panelControls.media()
    if (media == null) {
      bindText(row, title, service.getString(R.string.quick_settings_no_media))
      setState(row, ROLE_BUTTON, null, null) {}
      setLongClick(row, panelControls.settingsIntent(item.control))
      return row
    }
    bindText(row, title, listOfNotNull(media.title, media.app).joinToString(", ").ifEmpty { null })
    val state =
      service.getString(
        if (media.playing) R.string.notification_list_playing else R.string.notification_list_paused
      )
    setState(row, ROLE_BUTTON, null, state) { media.playPause?.invoke() }
    delegate(row).actions = media.actions.map { (label, run) -> RowAction(label, run) }
    setLongClick(row, panelControls.settingsIntent(item.control))
    return row
  }

  private fun notificationAccessIntent(): Intent =
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
      Intent(Settings.ACTION_NOTIFICATION_LISTENER_DETAIL_SETTINGS)
        .putExtra(
          Settings.EXTRA_NOTIFICATION_LISTENER_COMPONENT_NAME,
          ComponentName(service, NotificationListService::class.java).flattenToString(),
        )
    } else {
      Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)
    }

  private fun switchUnknown(item: QuickItem.Control) {
    val panelControls = controls ?: return
    val control = item.control
    if (!panelControls.usesShizuku(control) || !ShizukuGrants.isReady() || ShizukuShell.isAllowed()) {
      if (panelControls.openSettings(control) == QuickControls.Change.OPENED) {
        close(restoreFocus = false)
      }
      return
    }
    val currentSession = sessionId
    ShizukuGrants.withShizukuPermission { allowed ->
      if (!isShowing || sessionId != currentSession) return@withShizukuPermission
      val activeControls = controls ?: return@withShizukuPermission
      if (!allowed) {
        if (activeControls.openSettings(control) == QuickControls.Change.OPENED) {
          close(restoreFocus = false)
        }
        return@withShizukuPermission
      }
      if (!SystemTiles.canRead(service)) {
        grantDumpAccess(SystemTiles.GRANTS, currentSession)
      }
      activeControls.readShellState {
        if (!isShowing || sessionId != currentSession) return@readShellState
        val on = activeControls.isOn(control)
        if (on != null) toggle(item, on) else refresh()
      }
    }
  }

  private fun toggle(item: QuickItem.Control, on: Boolean?) {
    val panelControls = controls ?: return
    val target = !(on ?: return)
    val currentSession = sessionId
    val change =
      panelControls.setSwitch(item.control, target) {
        if (!isShowing || sessionId != currentSession) return@setSwitch
        pending.remove(item.id)
        refresh()
      }
    when (change) {
      QuickControls.Change.DONE,
      QuickControls.Change.STARTED -> {
        pending[item.id] = target to SystemClock.uptimeMillis() + PENDING_MS
        refresh()
        readTilesLater()
      }
      QuickControls.Change.OPENED -> close(restoreFocus = false)
      QuickControls.Change.FAILED -> {}
    }
  }

  private fun bindTile(item: QuickItem.Tile): View {
    val tile = appTiles[item.component]
    val state = tileStates[SystemTiles.spec(item.component)]
    val label = state?.label ?: tile?.label?.toString() ?: item.component.packageName
    val row = textRow(item.id)
    bindTileState(row, item.id, label, state) { clickTile(item.component, label) }
    setLongClick(row, tilePreferences(item.component))
    return row
  }

  private fun bindSystemTile(item: QuickItem.SystemTile): View {
    val state = item.spec.takeIf { it.isNotEmpty() }?.let { tileStates[it] }
    val label = state?.label ?: item.label
    val row = textRow(item.id)
    bindTileState(row, item.id, label, state) { clickThroughSystem(item.id, label) }
    setLongClick(row, null)
    return row
  }

  private fun bindTileState(
    row: TextView,
    id: String,
    label: String,
    state: TileState?,
    onClick: () -> Unit,
  ) {
    val clicked = clickedStates[id]
    val stateText =
      clicked?.first?.toString()
        ?: when (state?.state) {
          Tile.STATE_UNAVAILABLE -> service.getString(R.string.quick_settings_unavailable)
          Tile.STATE_INACTIVE -> onOffText(false)
          Tile.STATE_ACTIVE -> onOffText(true)
          else -> clicked?.second?.let { onOffText(it) }
        }
    val subtitle = state?.secondaryLabel?.takeUnless { it.equals(stateText, ignoreCase = true) }
    bindText(row, label, subtitle)
    val checked =
      clicked?.second ?: if (state?.isSwitch == true) state.state == Tile.STATE_ACTIVE else null
    setState(row, if (checked != null) ROLE_SWITCH else ROLE_BUTTON, checked, stateText, onClick)
  }

  private fun clickThroughSystem(id: String, label: String) {
    val currentSession = sessionId
    SystemPanelClicker.click(label) { result ->
      if (!isShowing || sessionId != currentSession) return@click
      if (result is SystemPanelClicker.Result.Clicked) {
        onClicked(id, result.state, result.checked)
      } else {
        onNotFound(id, label)
      }
    }
  }

  private fun onClicked(id: String, state: CharSequence?, checked: Boolean?) {
    clickedStates[id] = state to checked
    refresh()
    readTiles()
    refocus(id)
  }

  private fun onNotFound(id: String, label: String) {
    column?.let { announce(it, service.getString(R.string.quick_settings_tile_not_found, label)) }
    refocus(id)
  }

  private fun refocus(id: String) {
    rows[id]?.let { row ->
      focusLater(row, REFOCUS_DELAY_MS)
    }
  }

  private fun clickTile(component: ComponentName, label: String) {
    val id = QuickItem.Tile(component).id
    val inSystem = if (SystemTiles.spec(component) in tileStates) true else null
    val currentSession = sessionId
    val isWanted = { isShowing && sessionId == currentSession }
    AppTileClicker.click(service, component, label, inSystem, isWanted) { result ->
      if (!isShowing || sessionId != currentSession) return@click
      when (result) {
        is AppTileClicker.Result.Clicked -> onClicked(id, result.state, result.checked)
        AppTileClicker.Result.ClickedByShell -> readTilesLater()
        AppTileClicker.Result.NotFound,
        AppTileClicker.Result.PanelFailed -> onNotFound(id, label)
        AppTileClicker.Result.AddFailed ->
          column?.let {
            announce(it, service.getString(R.string.quick_settings_tile_not_found, label))
          }
        AppTileClicker.Result.ClickFailed -> {}
      }
    }
  }

  private fun tilePreferences(component: ComponentName): Intent {
    val preferences =
      Intent(TileService.ACTION_QS_TILE_PREFERENCES)
        .setPackage(component.packageName)
        .putExtra(Intent.EXTRA_COMPONENT_NAME, component)
    if (service.packageManager.resolveActivity(preferences, 0) != null) {
      return preferences
    }
    return Intent(
      Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
      Uri.fromParts("package", component.packageName, null),
    )
  }

  private fun hasDump(): Boolean = ShizukuGrants.Grant.DUMP.isGranted(service)

  private fun grantDumpAccess(grants: List<ShizukuGrants.Grant>, currentSession: Int) {
    ShizukuGrants.requestAll(service, grants) {
      if (isShowing && sessionId == currentSession) readTiles()
    }
  }

  private fun readTilesLater() {
    TILE_READ_DELAYS_MS.forEach { handler.postDelayed({ readTiles() }, it) }
  }

  private fun readTiles() {
    val executor = background ?: return
    if (!SystemTiles.canRead(service) && !hasDump()) return
    val readSensors =
      hasDump() &&
        items.any {
          it is QuickItem.Control &&
            (it.control == QuickControl.MICROPHONE_ACCESS ||
              it.control == QuickControl.CAMERA_ACCESS)
        }
    val userId = Process.myUserHandle().hashCode()
    val readStates = SystemTiles.canRead(service)
    if (readingTiles) {
      readTilesAgain = true
      return
    }
    readingTiles = true
    executor.execute {
      val states =
        try {
          if (readStates) SystemTiles.read() else null
        } catch (e: Throwable) {
          LogUtils.w(TAG, "Cannot read the system's tiles: %s", e)
          null
        }
      val sensors =
        try {
          if (readSensors) SensorPrivacy.read(userId) else null
        } catch (e: Throwable) {
          LogUtils.w(TAG, "Cannot read the microphone and camera switches: %s", e)
          null
        }
      handler.post {
        if (background !== executor) return@post
        readingTiles = false
        if (states != null && states != tileStates) {
          tileStates = states
          clickedStates.clear()
          refresh()
        }
        val activeControls = controls
        if (sensors != null && activeControls != null && sensors != activeControls.sensorPrivacy) {
          activeControls.sensorPrivacy = sensors
          refresh()
        }
        if (readTilesAgain) {
          readTilesAgain = false
          readTiles()
        }
      }
    }
  }

  private fun bindSlider(
    item: QuickItem.Control,
    control: QuickControl,
    title: String,
    state: SliderState,
  ): View {
    val context = themedContext ?: service
    val panelControls = controls ?: return textRow(item.id)
    val container =
      rows.getOrPut(item.id) {
        LinearLayout(context).apply {
          orientation = LinearLayout.VERTICAL
          val padding = dp(context, 16)
          setPadding(padding, padding / 2, padding, padding / 2)
          addView(
            TextView(context).apply {
              setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
              setTextColor(themeColor(context, android.R.attr.textColorPrimary, defaultTextColor(context)))
              importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }
          )
          addView(
            SeekBar(context).apply {
              minimumHeight = dp(context, 48)
              setOnSeekBarChangeListener(
                object : SeekBar.OnSeekBarChangeListener {
                  override fun onProgressChanged(seekBar: SeekBar, progress: Int, fromUser: Boolean) {
                    if (fromUser) changeSlider(seekBar, progress)
                  }

                  override fun onStartTrackingTouch(seekBar: SeekBar) {}

                  override fun onStopTrackingTouch(seekBar: SeekBar) {}
                }
              )
              accessibilityDelegate = SliderDelegate()
            }
          )
        }
      } as LinearLayout
    (container.getChildAt(0) as TextView).text = title
    val seekBar = container.getChildAt(1) as SeekBar
    seekBar.setTag(R.id.quick_settings_slider, SliderBinding(control, state))
    seekBar.contentDescription = title
    if (!seekBar.isPressed) {
      seekBar.min = state.min
      seekBar.max = state.max
      seekBar.progress = state.value
    }
    ViewCompat.setStateDescription(seekBar, panelControls.sliderText(state.copy(value = seekBar.progress)))
    return container
  }

  private fun changeSlider(seekBar: SeekBar, value: Int) {
    val panelControls = controls ?: return
    val binding = seekBar.getTag(R.id.quick_settings_slider) as? SliderBinding ?: return
    val change = panelControls.setSlider(binding.control, value) { scheduleRefresh() }
    if (change == QuickControls.Change.OPENED) {
      close(restoreFocus = false)
      return
    }
    ViewCompat.setStateDescription(seekBar, panelControls.sliderText(binding.state.copy(value = value)))
  }

  private class SliderBinding(val control: QuickControl, val state: SliderState)

  private inner class SliderDelegate : View.AccessibilityDelegate() {
    override fun onInitializeAccessibilityNodeInfo(host: View, info: AccessibilityNodeInfo) {
      super.onInitializeAccessibilityNodeInfo(host, info)
      setCell(host, info)
    }

    override fun performAccessibilityAction(host: View, action: Int, args: Bundle?): Boolean {
      val seekBar = host as SeekBar
      val binding = seekBar.getTag(R.id.quick_settings_slider) as? SliderBinding
      val direction =
        when (action) {
          AccessibilityNodeInfo.ACTION_SCROLL_FORWARD -> 1
          AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD -> -1
          else -> 0
        }
      if (binding == null || direction == 0) {
        return super.performAccessibilityAction(host, action, args)
      }
      val value = (seekBar.progress + direction * binding.state.step).coerceIn(seekBar.min, seekBar.max)
      if (value == seekBar.progress) {
        return false
      }
      seekBar.progress = value
      changeSlider(seekBar, value)
      return true
    }
  }

  private fun textRow(id: String): TextView {
    val context = themedContext ?: service
    return rows.getOrPut(id) {
      TextView(context).apply {
        val padding = dp(context, 16)
        setPadding(padding, padding, padding, padding)
        minHeight = dp(context, 48)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
        setTextColor(themeColor(context, android.R.attr.textColorPrimary, defaultTextColor(context)))
        isFocusable = true
        val delegate = RowDelegate()
        accessibilityDelegate = delegate
        setTag(R.id.quick_settings_row_delegate, delegate)
      }
    } as TextView
  }

  private fun delegate(row: View): RowDelegate =
    row.getTag(R.id.quick_settings_row_delegate) as RowDelegate

  private fun bindText(row: TextView, title: String, subtitle: String?) {
    val parts = listOfNotNull(title, subtitle?.takeIf { it.isNotBlank() && it != title })
    row.text = parts.joinToString("\n")
    row.contentDescription = parts.joinToString(", ")
  }

  private fun setState(
    row: TextView,
    role: String,
    checked: Boolean?,
    state: String?,
    onClick: () -> Unit,
  ) {
    val context = themedContext ?: service
    val delegate = delegate(row)
    delegate.role = role
    delegate.checked = checked
    delegate.actions = emptyList()
    ViewCompat.setStateDescription(row, state)
    row.setOnClickListener { onClick() }
    (row.background as? GradientDrawable ?: cellBackground(context).also { row.background = it })
      .setColor(if (checked == true) CELL_ON else Color.TRANSPARENT)
  }

  private fun setLongClick(row: TextView, intent: Intent?) {
    delegate(row).hasLongClick = intent != null
    if (intent == null) {
      row.setOnLongClickListener(null)
      row.isLongClickable = false
    } else {
      row.setOnLongClickListener {
        openActivityAndClose(intent)
        true
      }
    }
  }

  private fun openActivityAndClose(intent: Intent) {
    close(restoreFocus = false)
    openActivity(intent)
  }

  private fun openActivity(intent: Intent) {
    try {
      service.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    } catch (e: RuntimeException) {
      LogUtils.w(TAG, "Cannot open %s: %s", intent, e)
    }
  }

  private fun onOffText(on: Boolean): String =
    service.getString(if (on) R.string.quick_settings_on else R.string.quick_settings_off)

  private fun focusTarget(view: View): View =
    if (view is LinearLayout && view.childCount == 2 && view.getChildAt(1) is SeekBar) {
      view.getChildAt(1)
    } else {
      view
    }

  private fun focusLater(view: View, delayMs: Long) {
    handler.removeCallbacksAndMessages(focusToken)
    HandlerCompat.postDelayed(
      handler,
      {
        if (isShowing && view.isAttachedToWindow) {
          view.performAccessibilityAction(AccessibilityNodeInfo.ACTION_ACCESSIBILITY_FOCUS, null)
        }
      },
      focusToken,
      delayMs,
    )
  }

  private class RowAction(val label: CharSequence, val run: () -> Unit)

  private class RowDelegate : View.AccessibilityDelegate() {
    var role: String = ROLE_BUTTON
    var checked: Boolean? = null
    var hasLongClick = false
    var actions: List<RowAction> = emptyList()

    override fun onInitializeAccessibilityNodeInfo(host: View, info: AccessibilityNodeInfo) {
      super.onInitializeAccessibilityNodeInfo(host, info)
      setCell(host, info)
      info.className = role
      checked?.let {
        info.isCheckable = true
        @Suppress("DEPRECATION") // setChecked(int) needs Android 16.
        info.isChecked = it
      }
      if (hasLongClick) {
        info.addAction(
          AccessibilityAction(
            AccessibilityNodeInfo.ACTION_LONG_CLICK,
            host.context.getString(R.string.quick_settings_open_settings),
          )
        )
      }
      actions.take(ACTION_IDS.size).forEachIndexed { index, action ->
        info.addAction(AccessibilityAction(ACTION_IDS[index], action.label))
      }
    }

    override fun performAccessibilityAction(host: View, action: Int, args: Bundle?): Boolean {
      val index = ACTION_IDS.indexOf(action)
      val rowAction = if (index >= 0) actions.getOrNull(index) else null
      if (rowAction != null) {
        rowAction.run()
        return true
      }
      return super.performAccessibilityAction(host, action, args)
    }
  }

  private inner class FocusTracker : View.AccessibilityDelegate() {
    override fun onRequestSendAccessibilityEvent(
      host: ViewGroup,
      child: View,
      event: AccessibilityEvent,
    ): Boolean {
      if (child === grid || child in gridRows) {
        return super.onRequestSendAccessibilityEvent(host, child, event)
      }
      when (event.eventType) {
        AccessibilityEvent.TYPE_VIEW_ACCESSIBILITY_FOCUSED -> focusedView = child
        AccessibilityEvent.TYPE_VIEW_ACCESSIBILITY_FOCUS_CLEARED ->
          if (focusedView === child) {
            focusedView = null
          }
      }
      return super.onRequestSendAccessibilityEvent(host, child, event)
    }
  }

  private fun setChildren(parent: ViewGroup, views: List<View>) {
    val wanted = views.toSet()
    for (i in parent.childCount - 1 downTo 0) {
      if (parent.getChildAt(i) !in wanted) {
        parent.removeViewAt(i)
      }
    }
    views.forEachIndexed { index, view ->
      if (parent.getChildAt(index) !== view) {
        (view.parent as? ViewGroup)?.removeView(view)
        parent.addView(view, index)
      }
    }
  }

  private fun button(context: Context, @StringRes text: Int, onClick: () -> Unit): Button =
    Button(context).apply {
      setText(text)
      isAllCaps = false
      setOnClickListener { onClick() }
    }

  private fun dp(context: Context, value: Int): Int =
    TypedValue.applyDimension(
        TypedValue.COMPLEX_UNIT_DIP,
        value.toFloat(),
        context.resources.displayMetrics,
      )
      .toInt()

  private fun themeColor(context: Context, attr: Int, fallback: Int): Int {
    val typed = TypedValue()
    return if (
      context.theme.resolveAttribute(attr, typed, true) &&
        typed.type in TypedValue.TYPE_FIRST_COLOR_INT..TypedValue.TYPE_LAST_COLOR_INT
    ) {
      typed.data
    } else {
      fallback
    }
  }

  private fun isNightMode(context: Context): Boolean =
    (context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
      Configuration.UI_MODE_NIGHT_YES

  private fun defaultBackground(context: Context): Int =
    if (isNightMode(context)) 0xFF121212.toInt() else Color.WHITE

  private fun defaultTextColor(context: Context): Int =
    if (isNightMode(context)) Color.WHITE else Color.BLACK

  companion object {
    private const val TAG = "QuickSettings"
    private const val CELL_OUTLINE = 0x80808080.toInt()
    private const val CELL_ON = 0x4D2196F3
    private const val ROLE_SWITCH = "android.widget.Switch"
    private const val ROLE_BUTTON = "android.widget.Button"
    private const val SYSTEM_UI_PACKAGE = "com.android.systemui"
    private const val REFRESH_DELAY_MS = 50L
    private const val WINDOW_FOCUS_DELAY_MS = 300L
    private const val PAGE_FOCUS_DELAY_MS = 100L
    private const val REFOCUS_DELAY_MS = 300L
    private const val PENDING_MS = 5_000L
    private const val OWN_ACTIVITY_HANDOFF_MS = 1_000L
    private val TILE_READ_DELAYS_MS = listOf(300L, 1_500L)

    private const val REBUILD_CHANGES =
      ActivityInfo.CONFIG_UI_MODE or
        ActivityInfo.CONFIG_LOCALE or
        ActivityInfo.CONFIG_LAYOUT_DIRECTION or
        ActivityInfo.CONFIG_FONT_SCALE or
        ActivityInfo.CONFIG_DENSITY or
        ActivityInfo.CONFIG_ORIENTATION or
        ActivityInfo.CONFIG_SCREEN_SIZE or
        ActivityInfo.CONFIG_SMALLEST_SCREEN_SIZE or
        ActivityInfo.CONFIG_SCREEN_LAYOUT

    // GLOBAL_ACTION_QUICK_SETTINGS is omitted so invoking it again reopens from the top.
    private val LEAVING_ACTIONS =
      setOf(
        AccessibilityService.GLOBAL_ACTION_HOME,
        AccessibilityService.GLOBAL_ACTION_RECENTS,
        AccessibilityService.GLOBAL_ACTION_NOTIFICATIONS,
        AccessibilityService.GLOBAL_ACTION_POWER_DIALOG,
        AccessibilityService.GLOBAL_ACTION_LOCK_SCREEN,
        AccessibilityService.GLOBAL_ACTION_ACCESSIBILITY_ALL_APPS,
        SystemActionPerformer.GLOBAL_ACTION_SYSTEM_NOTIFICATIONS,
        SystemActionPerformer.GLOBAL_ACTION_SYSTEM_QUICK_SETTINGS,
        SystemActionPerformer.GLOBAL_ACTION_SYSTEM_OVERVIEW,
      )

    private val ACTION_IDS =
      intArrayOf(
        R.id.quick_settings_action_1,
        R.id.quick_settings_action_2,
        R.id.quick_settings_action_3,
      )

    @Suppress("DEPRECATION") // CollectionItemInfo's constructor needs Android 13.
    private fun setCell(host: View, info: AccessibilityNodeInfo) {
      val cell = host.getTag(R.id.quick_settings_cell) as? IntArray ?: return
      info.collectionItemInfo =
        AccessibilityNodeInfo.CollectionItemInfo.obtain(cell[0], 1, cell[1], 1, false)
    }

    /** Returns whether a window of [windowPackage] moving in front should close the panel. */
    @JvmStatic
    fun closesFor(
      windowPackage: CharSequence?,
      openedOver: CharSequence?,
      ownPackage: CharSequence,
    ): Boolean =
      !windowPackage.isNullOrEmpty() &&
        !TextUtils.equals(windowPackage, ownPackage) &&
        !TextUtils.equals(windowPackage, SYSTEM_UI_PACKAGE) &&
        !TextUtils.equals(windowPackage, openedOver)

    /**
     * Opens the overlay in place of the system's quick settings when enabled. Keeps the system
     * quick settings on the lock screen so lock-screen privacy rules still apply.
     */
    @JvmStatic
    fun openInsteadOfSystem(context: Context): Boolean {
      if (!QuickSettingsItems.isEnabled(context)) {
        return false
      }
      if (context.getSystemService(KeyguardManager::class.java)?.isKeyguardLocked == true) {
        return false
      }
      val service = TalkBackService.getInstance() ?: return false
      return service.getQuickSettingsOverlay().open()
    }
  }
}
