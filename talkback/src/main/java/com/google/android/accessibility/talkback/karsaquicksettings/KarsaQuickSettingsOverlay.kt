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

package com.google.android.accessibility.talkback.karsaquicksettings

import android.accessibilityservice.AccessibilityService
import android.content.Context
import android.content.SharedPreferences
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.TextUtils
import android.text.TextWatcher
import android.util.TypedValue
import android.view.ContextThemeWrapper
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import android.widget.Button
import android.widget.CheckedTextView
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import androidx.core.os.HandlerCompat
import androidx.core.view.AccessibilityDelegateCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat.AccessibilityActionCompat
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat.RangeInfoCompat
import com.google.android.accessibility.talkback.R
import com.google.android.accessibility.talkback.TalkBackService
import com.google.android.accessibility.talkback.actor.SystemActionPerformer
import com.google.android.accessibility.utils.SharedPreferencesUtils
import com.google.android.libraries.accessibility.utils.log.LogUtils

/**
 * VoiceOver-style Quick Settings overlay for Karsa screen reader settings.
 *
 * Opens over the active app without leaving it: top bar with heading "Karsa settings" and a
 * "Done" button in the top-right corner, a live "Filter" search field, and the user's configured
 * settings. Every row is exposed as an adjustable control (swipe up/down adjusts toggles, sliders,
 * and multi-choice settings directly), while double-tap toggles switches or drills into a sub-page
 * for multi-choice options or an isolated slider. Main thread only.
 */
class KarsaQuickSettingsOverlay(private val service: TalkBackService) {

  private sealed class Page {
    data object Main : Page()
    data class Choices(val id: KarsaQuickSettingId) : Page()
    data class Slider(val id: KarsaQuickSettingId) : Page()
  }

  private val handler = Handler(Looper.getMainLooper())
  private val focusToken = Any()

  private var root: LinearLayout? = null
  private var shownConfig: Configuration? = null
  private var focusBefore: AccessibilityNodeInfo? = null
  private var openedOver: CharSequence? = null
  private var page: Page = Page.Main
  private var filterQuery: String = ""
  private var backKeyDown = false

  // Rebuilt when switching between main list and sub-pages.
  private var listContainer: LinearLayout? = null
  private var filterField: EditText? = null
  private var clearFilterButton: Button? = null
  private var rowViews: MutableMap<KarsaQuickSettingId, View> = LinkedHashMap()
  private var isolatedValueView: TextView? = null
  private var isolatedSeekBar: SeekBar? = null
  private var isolatedSliderRow: View? = null

  private val prefListener =
    SharedPreferences.OnSharedPreferenceChangeListener { _, _ ->
      if (isShowing) {
        handler.post {
          if (isShowing) refreshCurrentPageValues()
        }
      }
    }

  val isShowing: Boolean
    get() = root != null

  /** Toggles the overlay: closes and restores focus if already open, otherwise opens it. */
  fun toggle(): Boolean {
    if (isShowing) {
      close(restoreFocus = true)
      return true
    }
    return open()
  }

  /** Opens the overlay over the active app, caching current accessibility focus to restore later. */
  fun open(): Boolean {
    val before = service.findFocus(AccessibilityNodeInfo.FOCUS_ACCESSIBILITY)
    val over = before?.packageName ?: service.rootInActiveWindow?.packageName
    close(restoreFocus = false)
    return show(before, over, initialPage = Page.Main, initialQuery = "")
  }

  /** Closes the overlay without restoring focus (used on screen off, calls, service stop). */
  fun close() {
    close(restoreFocus = false)
  }

  /** Navigates back from a sub-page to the main list, or closes the overlay from the main page. */
  fun back(): Boolean {
    if (!isShowing) return false
    return when (val current = page) {
      is Page.Choices -> {
        showMainPage(focusSetting = current.id)
        true
      }
      is Page.Slider -> {
        showMainPage(focusSetting = current.id)
        true
      }
      Page.Main -> {
        close(restoreFocus = true)
        true
      }
    }
  }

  /** Intercepts Back to go back inside the overlay, and closes it on leaving system actions. */
  fun onGlobalAction(action: Int): Boolean {
    if (!isShowing) return false
    if (action == AccessibilityService.GLOBAL_ACTION_BACK) return back()
    if (action in LEAVING_ACTIONS) close(restoreFocus = false)
    return false
  }

  /** Closes the overlay when another app moves to the foreground. */
  fun onAppWindowShown(packageName: CharSequence?) {
    if (!isShowing) return
    if (closesFor(packageName, openedOver, service.packageName)) {
      LogUtils.d(TAG, "Closing Karsa Quick Settings for window of %s", packageName)
      close(restoreFocus = false)
    }
  }

  /** Closes the overlay when a call starts. */
  fun onCallStarted() {
    close(restoreFocus = false)
  }

  /** Handles Back and Escape hardware keys while the overlay is open. */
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

  /** Rebuilds the overlay when theme, language, font scale, or orientation changes. */
  fun onConfigurationChanged(newConfig: Configuration) {
    val shown = shownConfig ?: return
    if (!isShowing || (shown.diff(newConfig) and REBUILD_CHANGES) == 0) return
    val before = focusBefore
    val over = openedOver
    val savedPage = page
    val savedQuery = filterQuery
    close(restoreFocus = false)
    show(before, over, initialPage = savedPage, initialQuery = savedQuery)
  }

  /** Returns whether [window] is this overlay's accessibility window. */
  fun isOwnWindow(context: Context, window: AccessibilityWindowInfo): Boolean =
    isShowing &&
      window.type == AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY &&
      TextUtils.equals(window.title, context.getString(R.string.title_karsa_quick_settings_panel))

  private fun show(
    before: AccessibilityNodeInfo?,
    over: CharSequence?,
    initialPage: Page,
    initialQuery: String,
  ): Boolean {
    val themed = ContextThemeWrapper(service, R.style.TalkBackSettings)
    val padding = dp(themed, PADDING_DP)
    val content =
      LinearLayout(themed).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(padding, padding, padding, padding)
        setBackgroundColor(themeColor(themed, android.R.attr.colorBackground))
      }
    ViewCompat.setOnApplyWindowInsetsListener(content) { view, insets ->
      val bars =
        insets.getInsets(
          WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()
        )
      view.setPadding(
        padding + bars.left,
        padding + bars.top,
        padding + bars.right,
        padding + bars.bottom,
      )
      insets
    }
    val params =
      WindowManager.LayoutParams().apply {
        type = WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY
        format = PixelFormat.TRANSLUCENT
        // Soft input adjusts cleanly when the user types into the Filter field.
        softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
        width = WindowManager.LayoutParams.MATCH_PARENT
        height = WindowManager.LayoutParams.MATCH_PARENT
        title = service.getString(R.string.title_karsa_quick_settings_panel)
      }
    try {
      service.getSystemService(WindowManager::class.java).addView(content, params)
    } catch (e: RuntimeException) {
      LogUtils.e(TAG, e, "Couldn't open Karsa Quick Settings overlay")
      return false
    }

    root = content
    shownConfig = Configuration(service.resources.configuration)
    focusBefore = before
    openedOver = over
    filterQuery = initialQuery
    prefs().registerOnSharedPreferenceChangeListener(prefListener)

    when (initialPage) {
      Page.Main -> showMainPage(focusSetting = null, initialWindowOpen = true)
      is Page.Choices -> showChoicesPage(initialPage.id, initialWindowOpen = true)
      is Page.Slider -> showSliderPage(initialPage.id, initialWindowOpen = true)
    }
    return true
  }

  private fun close(restoreFocus: Boolean) {
    handler.removeCallbacksAndMessages(focusToken)
    backKeyDown = false
    val view = root ?: return
    root = null
    shownConfig = null
    listContainer = null
    filterField = null
    clearFilterButton = null
    rowViews.clear()
    isolatedValueView = null
    isolatedSeekBar = null
    isolatedSliderRow = null
    val before = focusBefore
    focusBefore = null
    openedOver = null
    page = Page.Main
    filterQuery = ""
    prefs().unregisterOnSharedPreferenceChangeListener(prefListener)
    try {
      service.getSystemService(WindowManager::class.java).removeViewImmediate(view)
    } catch (e: RuntimeException) {
      LogUtils.w(TAG, "Couldn't remove Karsa Quick Settings overlay: %s", e.message)
    }
    if (restoreFocus && before != null) {
      handler.postDelayed(
        {
          if (!isShowing && before.refresh()) {
            before.performAction(AccessibilityNodeInfo.ACTION_ACCESSIBILITY_FOCUS)
          }
        },
        PAGE_FOCUS_DELAY_MS,
      )
    }
  }

  private fun showMainPage(
    focusSetting: KarsaQuickSettingId?,
    initialWindowOpen: Boolean = false,
  ) {
    val container = root ?: return
    val context = container.context
    page = Page.Main
    container.removeAllViews()
    rowViews.clear()
    isolatedValueView = null
    isolatedSeekBar = null
    isolatedSliderRow = null

    val header =
      buildHeaderBar(
        context,
        titleText = context.getString(R.string.title_karsa_quick_settings_panel),
        showBack = false,
      )
    container.addView(header.bar)

    // Filter bar directly below header, matching iOS VoiceOver Quick Settings.
    val filterRow =
      LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        layoutParams =
          LinearLayout.LayoutParams(
              ViewGroup.LayoutParams.MATCH_PARENT,
              ViewGroup.LayoutParams.WRAP_CONTENT,
            )
            .apply {
              topMargin = dp(context, 8)
              bottomMargin = dp(context, 8)
            }
      }
    val filterInput =
      EditText(context).apply {
        hint = context.getString(R.string.karsa_quick_settings_filter_hint)
        setText(filterQuery)
        setSingleLine(true)
        minHeight = dp(context, MIN_TAP_TARGET_DP)
        setPadding(dp(context, 12), dp(context, 8), dp(context, 12), dp(context, 8))
        background = roundedSurface(context, strokeAlpha = 70)
        layoutParams =
          LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
      }
    val clearButton =
      Button(context, null, android.R.attr.borderlessButtonStyle).apply {
        text = context.getString(R.string.karsa_quick_settings_clear_filter)
        isAllCaps = false
        minWidth = dp(context, MIN_TAP_TARGET_DP)
        minHeight = dp(context, MIN_TAP_TARGET_DP)
        visibility = if (filterQuery.isNotEmpty()) View.VISIBLE else View.GONE
        setOnClickListener {
          filterInput.setText("")
          focusLater(filterInput, PAGE_FOCUS_DELAY_MS)
        }
      }
    filterInput.addTextChangedListener(
      object : TextWatcher {
        override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}

        override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}

        override fun afterTextChanged(s: Editable?) {
          if (s !== filterInput.editableText) {
            return
          }
          val updated = filterInput.text?.toString().orEmpty()
          if (updated == filterQuery) {
            return
          }
          filterQuery = updated
          clearButton.visibility = if (filterQuery.isNotEmpty()) View.VISIBLE else View.GONE
          populateMainList()
        }
      }
    )
    filterRow.addView(filterInput)
    filterRow.addView(clearButton)
    container.addView(filterRow)
    filterField = filterInput
    clearFilterButton = clearButton

    val scroll =
      ScrollView(context).apply {
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
      }
    val list =
      LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        layoutParams =
          ViewGroup.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
          )
      }
    scroll.addView(list)
    container.addView(scroll)
    listContainer = list

    populateMainList()

    val focusTarget = focusSetting?.let { rowViews[it] } ?: header.titleView
    focusLater(focusTarget, if (initialWindowOpen) WINDOW_FOCUS_DELAY_MS else PAGE_FOCUS_DELAY_MS)
  }

  private fun populateMainList() {
    val list = listContainer ?: return
    val context = list.context
    val prefs = prefs()
    list.removeAllViews()
    rowViews.clear()

    val active = KarsaQuickSettingsItems.activeItems(context, prefs, service)
    val visible = KarsaQuickSettingsItems.filterItems(context, prefs, service, active, filterQuery)

    if (visible.isEmpty()) {
      val emptyText =
        TextView(context).apply {
          text =
            context.getString(
              if (active.isEmpty()) R.string.karsa_quick_settings_empty_list
              else R.string.karsa_quick_settings_no_matches
            )
          setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
          setPadding(dp(context, 12), dp(context, 24), dp(context, 12), dp(context, 24))
          gravity = Gravity.CENTER_HORIZONTAL
        }
      list.addView(emptyText)
      return
    }

    visible.forEachIndexed { index, id ->
      val row = buildAdjustableRow(context, id)
      list.addView(row)
      rowViews[id] = row
      if (index < visible.lastIndex) {
        list.addView(buildDivider(context))
      }
    }
  }

  /**
   * Builds one unified adjustable row matching VoiceOver Quick Settings:
   * - Exposed as a single SeekBar/adjustable accessibility node so swipe up/down immediately
   *   adjusts toggles, sliders, and multi-choice settings.
   * - Also clickable so double-tap toggles switches, opens the choice sub-page, or opens the
   *   isolated slider sub-page.
   */
  private fun buildAdjustableRow(context: Context, id: KarsaQuickSettingId): View {
    val row =
      LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        minimumHeight = dp(context, MIN_ROW_HEIGHT_DP)
        setPadding(dp(context, 12), dp(context, 12), dp(context, 12), dp(context, 12))
        gravity = Gravity.CENTER_VERTICAL
        isFocusable = true
        isClickable = true
        background = selectableBackground(context)
      }

    val topLine =
      LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
      }
    val titleView =
      TextView(context).apply {
        text = KarsaQuickSettingsItems.title(context, id)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
        setTextColor(themeColor(context, android.R.attr.textColorPrimary))
        layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
      }
    val valueView =
      TextView(context).apply {
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
        setTextColor(themeColor(context, android.R.attr.textColorSecondary))
        setPadding(dp(context, 12), 0, 0, 0)
      }
    topLine.addView(titleView)
    topLine.addView(valueView)
    row.addView(topLine)

    val disabledSummaryView =
      TextView(context).apply {
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
        setTextColor(themeColor(context, android.R.attr.textColorSecondary))
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        visibility = View.GONE
        layoutParams =
          LinearLayout.LayoutParams(
              ViewGroup.LayoutParams.MATCH_PARENT,
              ViewGroup.LayoutParams.WRAP_CONTENT,
            )
            .apply { topMargin = dp(context, 4) }
      }
    row.addView(disabledSummaryView)

    // For slider rows, show a non-interactive visual progress bar below the label/value.
    var visualSeekBar: SeekBar? = null
    if (id.kind == KarsaQuickSettingId.Kind.SLIDER) {
      visualSeekBar =
        SeekBar(context).apply {
          isEnabled = false
          isFocusable = false
          isClickable = false
          importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
          layoutParams =
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
              )
              .apply { topMargin = dp(context, 4) }
        }
      row.addView(visualSeekBar)
    }

    fun updateVisuals() {
      val prefs = prefs()
      val reason = KarsaQuickSettingsItems.disabledReason(context, prefs, service, id)
      val enabled = reason == null
      row.isEnabled = enabled
      row.isClickable = enabled
      row.alpha = if (enabled) 1f else 0.5f
      if (enabled) {
        val label = KarsaQuickSettingsItems.valueLabel(context, prefs, service, id)
        valueView.visibility = View.VISIBLE
        valueView.text = label
        disabledSummaryView.visibility = View.GONE
        ViewCompat.setStateDescription(row, label)
      } else {
        valueView.visibility = View.GONE
        disabledSummaryView.visibility = View.VISIBLE
        disabledSummaryView.text = reason
        ViewCompat.setStateDescription(row, reason)
      }
      if (visualSeekBar != null) {
        val range = KarsaQuickSettingsItems.sliderRange(context, prefs, id)
        visualSeekBar.min = range.min
        visualSeekBar.max = range.max
        visualSeekBar.progress = range.value
      }
    }

    updateVisuals()
    row.tag = { updateVisuals() }

    row.setOnClickListener {
      if (KarsaQuickSettingsItems.disabledReason(context, prefs(), service, id) != null) {
        return@setOnClickListener
      }
      when (id.kind) {
        KarsaQuickSettingId.Kind.TOGGLE -> {
          if (KarsaQuickSettingsItems.toggle(context, prefs(), service, id)) {
            updateVisuals()
            sendStateChanged(row)
          }
        }
        KarsaQuickSettingId.Kind.CHOICE -> showChoicesPage(id)
        KarsaQuickSettingId.Kind.SLIDER -> showSliderPage(id)
      }
    }

    ViewCompat.setScreenReaderFocusable(row, true)
    row.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
    ViewCompat.setAccessibilityDelegate(
      row,
      object : AccessibilityDelegateCompat() {
        override fun onInitializeAccessibilityNodeInfo(
          host: View,
          info: AccessibilityNodeInfoCompat,
        ) {
          super.onInitializeAccessibilityNodeInfo(host, info)
          val prefs = prefs()
          val reason = KarsaQuickSettingsItems.disabledReason(context, prefs, service, id)
          if (reason != null) {
            info.isEnabled = false
            info.isClickable = false
            info.contentDescription = KarsaQuickSettingsItems.title(context, id)
            info.stateDescription = reason
            return
          }
          info.className = SeekBar::class.java.name
          info.contentDescription = KarsaQuickSettingsItems.title(context, id)
          info.stateDescription = KarsaQuickSettingsItems.valueLabel(context, prefs, service, id)
          info.isClickable = true
          info.addAction(AccessibilityActionCompat.ACTION_CLICK)

          if (id.kind == KarsaQuickSettingId.Kind.SLIDER) {
            val range = KarsaQuickSettingsItems.sliderRange(context, prefs, id)
            info.rangeInfo =
              RangeInfoCompat.obtain(
                RangeInfoCompat.RANGE_TYPE_INT,
                range.min.toFloat(),
                range.max.toFloat(),
                range.value.toFloat(),
              )
            info.addAction(AccessibilityActionCompat.ACTION_SET_PROGRESS)
            if (range.value < range.max) {
              info.addAction(AccessibilityActionCompat.ACTION_SCROLL_FORWARD)
            }
            if (range.value > range.min) {
              info.addAction(AccessibilityActionCompat.ACTION_SCROLL_BACKWARD)
            }
          } else {
            // Keep current strictly between min and max so NumberAdjustor never blocks wrapping
            // choices or 2-state toggles when the user swipes either up or down.
            info.rangeInfo = RangeInfoCompat.obtain(RangeInfoCompat.RANGE_TYPE_INT, 0f, 2f, 1f)
            info.addAction(AccessibilityActionCompat.ACTION_SCROLL_FORWARD)
            info.addAction(AccessibilityActionCompat.ACTION_SCROLL_BACKWARD)
          }
        }

        override fun performAccessibilityAction(
          host: View,
          action: Int,
          args: Bundle?,
        ): Boolean {
          if (KarsaQuickSettingsItems.disabledReason(context, prefs(), service, id) != null) {
            return false
          }
          when (action) {
            AccessibilityNodeInfoCompat.ACTION_SCROLL_FORWARD -> {
              if (KarsaQuickSettingsItems.step(context, prefs(), service, id, forward = true)) {
                updateVisuals()
                sendStateChanged(host)
              }
              return true
            }
            AccessibilityNodeInfoCompat.ACTION_SCROLL_BACKWARD -> {
              if (KarsaQuickSettingsItems.step(context, prefs(), service, id, forward = false)) {
                updateVisuals()
                sendStateChanged(host)
              }
              return true
            }
            android.R.id.accessibilityActionSetProgress -> {
              if (id.kind != KarsaQuickSettingId.Kind.SLIDER || args == null) return false
              val target =
                args.getFloat(AccessibilityNodeInfoCompat.ACTION_ARGUMENT_PROGRESS_VALUE).toInt()
              if (KarsaQuickSettingsItems.setSliderValue(context, prefs(), id, target)) {
                updateVisuals()
                sendStateChanged(host)
              }
              return true
            }
          }
          return super.performAccessibilityAction(host, action, args)
        }
      },
    )

    return row
  }

  private fun showChoicesPage(
    id: KarsaQuickSettingId,
    initialWindowOpen: Boolean = false,
  ) {
    val container = root ?: return
    val context = container.context
    page = Page.Choices(id)
    container.removeAllViews()
    listContainer = null
    rowViews.clear()
    isolatedValueView = null
    isolatedSeekBar = null
    isolatedSliderRow = null

    val header =
      buildHeaderBar(
        context,
        titleText = KarsaQuickSettingsItems.title(context, id),
        showBack = true,
      )
    container.addView(header.bar)

    val scroll =
      ScrollView(context).apply {
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
      }
    val list =
      LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        layoutParams =
          ViewGroup.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
          )
      }
    scroll.addView(list)
    container.addView(scroll)
    listContainer = list

    val selectedView = populateChoicesList(id)
    val target = selectedView ?: header.titleView
    focusLater(target, if (initialWindowOpen) WINDOW_FOCUS_DELAY_MS else PAGE_FOCUS_DELAY_MS)
  }

  private fun populateChoicesList(id: KarsaQuickSettingId): View? {
    val list = listContainer ?: return null
    val context = list.context
    val options = KarsaQuickSettingsItems.choices(context, prefs(), service, id)
    list.removeAllViews()

    var selectedView: View? = null
    options.forEachIndexed { index, option ->
      val itemView =
        CheckedTextView(context).apply {
          text = option.label
          isChecked = option.selected
          setCheckMarkDrawable(android.R.drawable.checkbox_on_background.takeIf { option.selected }
            ?: android.R.drawable.checkbox_off_background)
          setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
          setTextColor(themeColor(context, android.R.attr.textColorPrimary))
          gravity = Gravity.CENTER_VERTICAL
          minimumHeight = dp(context, MIN_ROW_HEIGHT_DP)
          setPadding(dp(context, 12), dp(context, 12), dp(context, 12), dp(context, 12))
          background = selectableBackground(context)
          setOnClickListener {
            if (KarsaQuickSettingsItems.selectChoice(context, prefs(), service, id, index)) {
              populateChoicesList(id)
              val chosenRow = list.getChildAt(index * 2) ?: return@setOnClickListener
              chosenRow.sendAccessibilityEvent(AccessibilityEvent.TYPE_VIEW_CLICKED)
              focusLater(chosenRow, PAGE_FOCUS_DELAY_MS)
            }
          }
        }
      if (option.selected) selectedView = itemView
      list.addView(itemView)
      if (index < options.lastIndex) {
        list.addView(buildDivider(context))
      }
    }
    return selectedView
  }

  private fun showSliderPage(
    id: KarsaQuickSettingId,
    initialWindowOpen: Boolean = false,
  ) {
    val container = root ?: return
    val context = container.context
    page = Page.Slider(id)
    container.removeAllViews()
    listContainer = null
    rowViews.clear()

    val header =
      buildHeaderBar(
        context,
        titleText = KarsaQuickSettingsItems.title(context, id),
        showBack = true,
      )
    container.addView(header.bar)

    val body =
      LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER_HORIZONTAL
        setPadding(dp(context, 16), dp(context, 32), dp(context, 16), dp(context, 16))
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
      }

    val valueLabel =
      TextView(context).apply {
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 24f)
        setTypeface(typeface, Typeface.BOLD)
        setTextColor(themeColor(context, android.R.attr.textColorPrimary))
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        gravity = Gravity.CENTER
      }
    body.addView(valueLabel)

    val sliderContainer =
      LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        minimumHeight = dp(context, MIN_ROW_HEIGHT_DP)
        setPadding(dp(context, 8), dp(context, 24), dp(context, 8), dp(context, 24))
        isFocusable = true
        layoutParams =
          LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
          )
      }
    val seekBar =
      SeekBar(context).apply {
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        layoutParams =
          LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
          )
      }
    sliderContainer.addView(seekBar)
    body.addView(sliderContainer)

    fun refreshIsolatedSlider() {
      val range = KarsaQuickSettingsItems.sliderRange(context, prefs(), id)
      val text = KarsaQuickSettingsItems.formatSliderValue(context, id, range.value)
      valueLabel.text = text
      seekBar.min = range.min
      seekBar.max = range.max
      if (seekBar.progress != range.value) {
        seekBar.progress = range.value
      }
      ViewCompat.setStateDescription(sliderContainer, text)
    }

    seekBar.setOnSeekBarChangeListener(
      object : SeekBar.OnSeekBarChangeListener {
        override fun onProgressChanged(bar: SeekBar?, progress: Int, fromUser: Boolean) {
          if (fromUser && KarsaQuickSettingsItems.setSliderValue(context, prefs(), id, progress)) {
            refreshIsolatedSlider()
            sendStateChanged(sliderContainer)
          }
        }

        override fun onStartTrackingTouch(bar: SeekBar?) {}

        override fun onStopTrackingTouch(bar: SeekBar?) {}
      }
    )

    ViewCompat.setScreenReaderFocusable(sliderContainer, true)
    sliderContainer.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
    ViewCompat.setAccessibilityDelegate(
      sliderContainer,
      object : AccessibilityDelegateCompat() {
        override fun onInitializeAccessibilityNodeInfo(
          host: View,
          info: AccessibilityNodeInfoCompat,
        ) {
          super.onInitializeAccessibilityNodeInfo(host, info)
          val range = KarsaQuickSettingsItems.sliderRange(context, prefs(), id)
          info.className = SeekBar::class.java.name
          info.contentDescription = KarsaQuickSettingsItems.title(context, id)
          info.stateDescription =
            KarsaQuickSettingsItems.formatSliderValue(context, id, range.value)
          info.rangeInfo =
            RangeInfoCompat.obtain(
              RangeInfoCompat.RANGE_TYPE_INT,
              range.min.toFloat(),
              range.max.toFloat(),
              range.value.toFloat(),
            )
          info.addAction(AccessibilityActionCompat.ACTION_SET_PROGRESS)
          if (range.value < range.max) {
            info.addAction(AccessibilityActionCompat.ACTION_SCROLL_FORWARD)
          }
          if (range.value > range.min) {
            info.addAction(AccessibilityActionCompat.ACTION_SCROLL_BACKWARD)
          }
        }

        override fun performAccessibilityAction(
          host: View,
          action: Int,
          args: Bundle?,
        ): Boolean {
          if (KarsaQuickSettingsItems.disabledReason(context, prefs(), service, id) != null) {
            return false
          }
          when (action) {
            AccessibilityNodeInfoCompat.ACTION_SCROLL_FORWARD -> {
              if (KarsaQuickSettingsItems.step(context, prefs(), service, id, forward = true)) {
                refreshIsolatedSlider()
                sendStateChanged(host)
              }
              return true
            }
            AccessibilityNodeInfoCompat.ACTION_SCROLL_BACKWARD -> {
              if (KarsaQuickSettingsItems.step(context, prefs(), service, id, forward = false)) {
                refreshIsolatedSlider()
                sendStateChanged(host)
              }
              return true
            }
            android.R.id.accessibilityActionSetProgress -> {
              val target =
                args?.getFloat(AccessibilityNodeInfoCompat.ACTION_ARGUMENT_PROGRESS_VALUE)?.toInt()
                  ?: return false
              if (KarsaQuickSettingsItems.setSliderValue(context, prefs(), id, target)) {
                refreshIsolatedSlider()
                sendStateChanged(host)
              }
              return true
            }
          }
          return super.performAccessibilityAction(host, action, args)
        }
      },
    )

    val buttonsRow =
      LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER
        layoutParams =
          LinearLayout.LayoutParams(
              ViewGroup.LayoutParams.MATCH_PARENT,
              ViewGroup.LayoutParams.WRAP_CONTENT,
            )
            .apply { topMargin = dp(context, 16) }
      }
    val decreaseButton =
      Button(context).apply {
        text = context.getString(R.string.karsa_quick_settings_decrease)
        isAllCaps = false
        minWidth = dp(context, 112)
        minHeight = dp(context, MIN_TAP_TARGET_DP)
        setOnClickListener {
          if (KarsaQuickSettingsItems.step(context, prefs(), service, id, forward = false)) {
            refreshIsolatedSlider()
            sendStateChanged(sliderContainer)
          }
        }
      }
    val increaseButton =
      Button(context).apply {
        text = context.getString(R.string.karsa_quick_settings_increase)
        isAllCaps = false
        minWidth = dp(context, 112)
        minHeight = dp(context, MIN_TAP_TARGET_DP)
        layoutParams =
          LinearLayout.LayoutParams(
              ViewGroup.LayoutParams.WRAP_CONTENT,
              ViewGroup.LayoutParams.WRAP_CONTENT,
            )
            .apply { marginStart = dp(context, 16) }
        setOnClickListener {
          if (KarsaQuickSettingsItems.step(context, prefs(), service, id, forward = true)) {
            refreshIsolatedSlider()
            sendStateChanged(sliderContainer)
          }
        }
      }
    buttonsRow.addView(decreaseButton)
    buttonsRow.addView(increaseButton)
    body.addView(buttonsRow)

    container.addView(body)
    isolatedValueView = valueLabel
    isolatedSeekBar = seekBar
    isolatedSliderRow = sliderContainer

    refreshIsolatedSlider()
    focusLater(sliderContainer, if (initialWindowOpen) WINDOW_FOCUS_DELAY_MS else PAGE_FOCUS_DELAY_MS)
  }

  private fun refreshCurrentPageValues() {
    when (val current = page) {
      Page.Main -> {
        for (row in rowViews.values) {
          @Suppress("UNCHECKED_CAST")
          (row.tag as? (() -> Unit))?.invoke()
        }
      }
      is Page.Choices -> populateChoicesList(current.id)
      is Page.Slider -> {
        val context = root?.context ?: return
        val range = KarsaQuickSettingsItems.sliderRange(context, prefs(), current.id)
        val text = KarsaQuickSettingsItems.formatSliderValue(context, current.id, range.value)
        isolatedValueView?.text = text
        isolatedSeekBar?.let { bar ->
          bar.min = range.min
          bar.max = range.max
          if (bar.progress != range.value) bar.progress = range.value
        }
        isolatedSliderRow?.let { ViewCompat.setStateDescription(it, text) }
      }
    }
  }

  private data class HeaderBar(val bar: LinearLayout, val titleView: TextView)

  /** Top bar: optional Back on top-left, heading in middle, and Done button on top-right. */
  private fun buildHeaderBar(
    context: Context,
    titleText: String,
    showBack: Boolean,
  ): HeaderBar {
    val bar =
      LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        layoutParams =
          LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
          )
      }
    if (showBack) {
      val backButton =
        Button(context, null, android.R.attr.borderlessButtonStyle).apply {
          text = context.getString(R.string.karsa_quick_settings_back)
          isAllCaps = false
          minWidth = dp(context, MIN_TAP_TARGET_DP)
          minHeight = dp(context, MIN_TAP_TARGET_DP)
          setOnClickListener { back() }
        }
      bar.addView(backButton)
    }
    val titleView =
      TextView(context).apply {
        text = titleText
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f)
        setTypeface(typeface, Typeface.BOLD)
        setTextColor(themeColor(context, android.R.attr.textColorPrimary))
        gravity = if (showBack) Gravity.CENTER else Gravity.START or Gravity.CENTER_VERTICAL
        setPadding(dp(context, 4), dp(context, 8), dp(context, 8), dp(context, 8))
        layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
      }
    ViewCompat.setAccessibilityHeading(titleView, true)
    bar.addView(titleView)

    val doneButton =
      Button(context, null, android.R.attr.borderlessButtonStyle).apply {
        text = context.getString(R.string.karsa_quick_settings_done)
        isAllCaps = false
        setTypeface(typeface, Typeface.BOLD)
        minWidth = dp(context, MIN_TAP_TARGET_DP)
        minHeight = dp(context, MIN_TAP_TARGET_DP)
        setOnClickListener { close(restoreFocus = true) }
      }
    bar.addView(doneButton)

    return HeaderBar(bar, titleView)
  }

  private fun buildDivider(context: Context): View =
    View(context).apply {
      importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
      setBackgroundColor(themeColor(context, android.R.attr.listDivider, fallback = 0x22888888))
      layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(context, 1))
    }

  private fun focusLater(target: View, delayMs: Long) {
    handler.removeCallbacksAndMessages(focusToken)
    HandlerCompat.postDelayed(
      handler,
      {
        if (isShowing && target.isAttachedToWindow) {
          target.performAccessibilityAction(AccessibilityNodeInfo.ACTION_ACCESSIBILITY_FOCUS, null)
        }
      },
      focusToken,
      delayMs,
    )
  }

  private fun sendStateChanged(view: View) {
    val event = AccessibilityEvent.obtain(AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED)
    event.contentChangeTypes = AccessibilityEvent.CONTENT_CHANGE_TYPE_STATE_DESCRIPTION
    view.sendAccessibilityEventUnchecked(event)
  }

  private fun prefs(): SharedPreferences = SharedPreferencesUtils.getSharedPreferences(service)

  private fun dp(context: Context, value: Int): Int =
    TypedValue.applyDimension(
        TypedValue.COMPLEX_UNIT_DIP,
        value.toFloat(),
        context.resources.displayMetrics,
      )
      .toInt()

  private fun themeColor(context: Context, attr: Int, fallback: Int = 0): Int {
    val typed = TypedValue()
    return if (context.theme.resolveAttribute(attr, typed, true) && typed.type in TypedValue.TYPE_FIRST_COLOR_INT..TypedValue.TYPE_LAST_COLOR_INT) {
      typed.data
    } else {
      fallback
    }
  }

  private fun selectableBackground(context: Context) =
    TypedValue().let { typed ->
      if (context.theme.resolveAttribute(android.R.attr.selectableItemBackground, typed, true)
        && typed.resourceId != 0
      ) {
        runCatching { context.getDrawable(typed.resourceId) }.getOrNull()
      } else {
        null
      }
    }

  private fun roundedSurface(context: Context, strokeAlpha: Int): GradientDrawable {
    val textColor = themeColor(context, android.R.attr.textColorSecondary, fallback = 0xFF888888.toInt())
    val strokeColor = (strokeAlpha shl 24) or (textColor and 0x00FFFFFF)
    return GradientDrawable().apply {
      shape = GradientDrawable.RECTANGLE
      cornerRadius = dp(context, 10).toFloat()
      setStroke(dp(context, 1), strokeColor)
    }
  }

  companion object {
    private const val TAG = "KarsaQuickSettings"
    private const val PADDING_DP = 16
    private const val MIN_TAP_TARGET_DP = 48
    private const val MIN_ROW_HEIGHT_DP = 56
    private const val WINDOW_FOCUS_DELAY_MS = 300L
    private const val PAGE_FOCUS_DELAY_MS = 100L
    private const val SYSTEM_UI_PACKAGE = "com.android.systemui"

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

    private val LEAVING_ACTIONS =
      setOf(
        AccessibilityService.GLOBAL_ACTION_HOME,
        AccessibilityService.GLOBAL_ACTION_RECENTS,
        AccessibilityService.GLOBAL_ACTION_NOTIFICATIONS,
        AccessibilityService.GLOBAL_ACTION_QUICK_SETTINGS,
        AccessibilityService.GLOBAL_ACTION_POWER_DIALOG,
        AccessibilityService.GLOBAL_ACTION_LOCK_SCREEN,
        AccessibilityService.GLOBAL_ACTION_ACCESSIBILITY_ALL_APPS,
        SystemActionPerformer.GLOBAL_ACTION_SYSTEM_NOTIFICATIONS,
        SystemActionPerformer.GLOBAL_ACTION_SYSTEM_QUICK_SETTINGS,
        SystemActionPerformer.GLOBAL_ACTION_SYSTEM_OVERVIEW,
      )

    /** Returns whether a window of [windowPackage] moving in front should close the overlay. */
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
  }
}
