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

package com.google.android.accessibility.talkback.screengrid

import android.accessibilityservice.AccessibilityService
import android.annotation.SuppressLint
import android.content.Context
import android.content.DialogInterface
import android.content.SharedPreferences
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.InputFilter
import android.text.InputType
import android.text.TextUtils
import android.text.TextWatcher
import android.util.TypedValue
import android.view.Gravity
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.WindowManager
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import androidx.annotation.VisibleForTesting
import androidx.core.os.HandlerCompat
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat
import com.google.android.accessibility.talkback.Feedback
import com.google.android.accessibility.talkback.R
import com.google.android.accessibility.talkback.TalkBackService
import com.google.android.accessibility.talkback.clipboard.ClipboardHistoryOverlay
import com.google.android.accessibility.talkback.dialog.BaseDialog
import com.google.android.accessibility.talkback.gesture.AppGestures
import com.google.android.accessibility.talkback.macros.PassThroughTouch
import com.google.android.accessibility.talkback.macros.TouchSegment
import com.google.android.accessibility.talkback.scripting.Scripts
import com.google.android.accessibility.utils.AccessibilityServiceCompatUtils
import com.google.android.accessibility.utils.Performance.EVENT_ID_UNTRACKED
import com.google.android.accessibility.utils.Performance.EventId
import com.google.android.accessibility.utils.SharedPreferencesUtils
import com.google.android.accessibility.utils.output.FeedbackItem
import com.google.android.accessibility.utils.output.SpeechController
import com.google.android.libraries.accessibility.utils.device.ScreenUtils
import com.google.android.libraries.accessibility.utils.log.LogUtils

/**
 * Transparent accessibility overlay divided into cells so users can tap unlabeled areas of apps
 * that expose nothing to Karsa. Supports Android 11 and later. Main thread only.
 */
@SuppressLint("StaticFieldLeak")
object ScreenGrid {
  private const val TAG = "ScreenGrid"

  private const val MIN_COLUMNS = 2
  private const val MAX_COLUMNS = 10
  private const val MIN_ROWS = 2
  private const val MAX_ROWS = 20

  // Wait for the overlay window to appear in the window list before moving focus.
  private const val FOCUS_DELAY_MS = 300L
  private const val LOCK_RETRY_MS = 100L
  private const val LOCK_RETRIES = 10
  private const val KEYBOARD_TIMEOUT_MS = 1000L
  private const val KEYBOARD_SETTLE_MS = 200L

  // Ignore short IME toolbars shown with hardware keyboards since Back may not dismiss them.
  private const val KEYBOARD_MIN_HEIGHT_PART = 6

  private const val BORDER_DP = 1
  private val LINE_COLOR = Color.argb(128, 128, 128, 128)

  private val handler = Handler(Looper.getMainLooper())
  private val token = Any()
  private val keyboardToken = Any()

  private var hidingKeyboard = false
  private var keyboardGone = false
  private var afterKeyboard: (() -> Unit)? = null

  private var service: TalkBackService? = null
  private var root: GridLayoutView? = null
  private var windowParams: WindowManager.LayoutParams? = null
  private var app: String? = null
  private var screen: String? = null
  private var nameDialog: NameDialog? = null
  private var backKeyDown = false

  @JvmStatic
  val isShowing: Boolean
    get() = root != null

  @JvmStatic
  fun toggle(service: TalkBackService): Boolean {
    if (isShowing) {
      close()
      speak(service, service.getString(R.string.screen_grid_closed))
      return true
    }
    return open(service)
  }

  @JvmStatic fun isSupported(): Boolean = PassThroughTouch.isSupported()

  private fun open(service: TalkBackService): Boolean {
    if (!isSupported()) return false
    if (frontApp(service) == null) {
      speak(service, service.getString(R.string.screen_grid_no_app))
      return false
    }
    withKeyboardHidden(service) { show(service) }
    return true
  }

  private fun show(service: TalkBackService) {
    if (isShowing) return
    val packageName = frontApp(service)
    if (packageName == null) {
      speak(service, service.getString(R.string.screen_grid_no_app))
      return
    }
    val prefs = SharedPreferencesUtils.getSharedPreferences(service)
    val columns = columns(service, prefs)
    val rows = rows(service, prefs)
    val grid = GridLayoutView(service, columns)
    for (row in 1..rows) {
      for (column in 1..columns) {
        grid.addView(cell(service, row, column))
      }
    }
    val size = ScreenUtils.getRealScreenSize(service)
    if (size.x <= 0 || size.y <= 0) return
    val windowManager = service.getSystemService(WindowManager::class.java) ?: return
    val params =
      WindowManager.LayoutParams().apply {
        type = WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY
        format = PixelFormat.TRANSLUCENT
        flags =
          WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
            WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS
        gravity = Gravity.TOP or Gravity.START
        x = 0
        y = 0
        width = size.x
        height = size.y
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
          layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
          fitInsetsTypes = 0
        }
        title = service.getString(R.string.screen_grid_title)
      }
    try {
      windowManager.addView(grid, params)
    } catch (e: RuntimeException) {
      LogUtils.e(TAG, "Could not show the screen grid: %s", e)
      return
    }
    this.service = service
    root = grid
    windowParams = params
    app = packageName
    screen = Scripts.activityOf(packageName)
    grid.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> if (root === grid) refreshCells() }
    LogUtils.i(TAG, "Screen grid of %d x %d shown", columns, rows)
    speak(service, service.getString(R.string.screen_grid_title), uninterruptible = true)
    HandlerCompat.postDelayed(
      handler,
      { if (root === grid) focus(grid.getChildAt(0)) },
      token,
      FOCUS_DELAY_MS,
    )
  }

  /** Removes the grid and any pending keyboard wait or name dialog without speaking. */
  @JvmStatic
  fun close() {
    afterKeyboard = null
    val view = root ?: return
    val currentService = service
    root = null
    windowParams = null
    app = null
    screen = null
    this.service = null
    backKeyDown = false
    nameDialog?.let {
      nameDialog = null
      it.dismissDialog()
    }
    // Remove callbacks after dialog dismissal, which can post a delayed focus move.
    handler.removeCallbacksAndMessages(token)
    try {
      currentService?.getSystemService(WindowManager::class.java)?.removeViewImmediate(view)
    } catch (e: RuntimeException) {
      LogUtils.w(TAG, "Screen grid window was not attached: %s", e)
    }
  }

  @JvmStatic
  fun onGlobalAction(action: Int): Boolean {
    val currentService = service ?: return false
    if (action == AccessibilityService.GLOBAL_ACTION_BACK) {
      back(currentService)
      return true
    }
    if (action in ClipboardHistoryOverlay.LEAVING_ACTIONS) close()
    return false
  }

  /** Handles Back and Escape because the grid window uses FLAG_NOT_FOCUSABLE. */
  @JvmStatic
  fun onKeyEvent(event: KeyEvent): Boolean {
    if (event.keyCode != KeyEvent.KEYCODE_BACK && event.keyCode != KeyEvent.KEYCODE_ESCAPE) {
      return false
    }
    return when (event.action) {
      KeyEvent.ACTION_DOWN -> {
        backKeyDown = isShowing && nameDialog == null
        backKeyDown
      }
      KeyEvent.ACTION_UP -> {
        if (!backKeyDown) return false
        backKeyDown = false
        service?.let(::back)
        true
      }
      else -> false
    }
  }

  @JvmStatic
  fun onAppWindowShown(packageName: CharSequence?) {
    val currentService = service ?: return
    if (ClipboardHistoryOverlay.closesFor(packageName, app, currentService.packageName)) {
      LogUtils.d(TAG, "Closing the screen grid for a window of %s", packageName)
      close()
    }
  }

  @JvmStatic
  fun onConfigurationChanged(@Suppress("UNUSED_PARAMETER") newConfig: Configuration) {
    val currentService = service ?: return
    val view = root ?: return
    val params = windowParams ?: return
    val size = ScreenUtils.getRealScreenSize(currentService)
    if (params.width == size.x && params.height == size.y) return
    params.width = size.x
    params.height = size.y
    update(currentService, view, params)
  }

  @JvmStatic
  fun isOwnWindow(context: Context, window: AccessibilityWindowInfo): Boolean =
    isShowing &&
      window.type == AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY &&
      TextUtils.equals(window.title, context.getString(R.string.screen_grid_title))

  @JvmStatic
  fun showSavedPoints(service: TalkBackService, eventId: EventId?): Boolean {
    if (!isSupported()) return false
    val gridApp = app
    val packageName = gridApp ?: frontApp(service)
    if (packageName == null) {
      speak(service, service.getString(R.string.screen_grid_no_app))
      return false
    }
    val appPoints = ScreenGridPoints.points(service, packageName)
    if (appPoints.isEmpty()) {
      speak(service, service.getString(R.string.saved_points_none))
      return false
    }
    val points =
      ScreenGridPoints.onScreen(
        appPoints,
        if (gridApp != null) screen else Scripts.activityOf(packageName),
      )
    if (points.isEmpty()) {
      speak(service, service.getString(R.string.saved_points_empty))
      return false
    }
    val menuManager = service.menuManager ?: return false
    return menuManager.showChoices(
      service.getString(R.string.saved_points_title),
      points.map { it.name },
      { index -> points.getOrNull(index)?.let { tapPoint(service, it) } },
      eventId ?: EVENT_ID_UNTRACKED,
    )
  }

  @VisibleForTesting
  fun columns(context: Context, prefs: SharedPreferences): Int =
    number(
        prefs,
        context.getString(R.string.pref_screen_grid_columns_key),
        context.getString(R.string.pref_screen_grid_columns_default),
      )
      .coerceIn(MIN_COLUMNS, MAX_COLUMNS)

  @VisibleForTesting
  fun rows(context: Context, prefs: SharedPreferences): Int =
    number(
        prefs,
        context.getString(R.string.pref_screen_grid_rows_key),
        context.getString(R.string.pref_screen_grid_rows_default),
      )
      .coerceIn(MIN_ROWS, MAX_ROWS)

  private fun number(prefs: SharedPreferences, key: String, default: String): Int =
    try {
      (prefs.getString(key, default) ?: default).toIntOrNull() ?: default.toInt()
    } catch (_: ClassCastException) {
      default.toInt()
    }

  private fun frontApp(service: TalkBackService): String? =
    AppGestures.appShown().takeIf { it.isNotEmpty() && it != service.packageName }

  private fun back(service: TalkBackService) {
    val dialog = nameDialog
    if (dialog != null) {
      dialog.dismissDialog()
      return
    }
    close()
    speak(service, service.getString(R.string.screen_grid_closed))
  }

  private fun cell(context: Context, row: Int, column: Int): CellView =
    CellView(context, row, column).apply {
      contentDescription = context.getString(R.string.quick_settings_cell, row, column)
      setOnClickListener { tapAndClose(this) }
    }

  private fun refreshCells() {
    val currentService = service ?: return
    val grid = root ?: return
    val packageName = app ?: return
    val points = ScreenGridPoints.onScreen(ScreenGridPoints.points(currentService, packageName), screen)
    val size = ScreenUtils.getRealScreenSize(currentService)
    for (i in 0 until grid.childCount) {
      val cell = grid.getChildAt(i) as? CellView ?: continue
      val place = currentService.getString(R.string.quick_settings_cell, cell.row, cell.column)
      val area = cell.screenArea()
      val names =
        if (area == null) emptyList()
        else ScreenGridPoints.inArea(points, size.x, size.y, area.left, area.top, area.right, area.bottom).map { it.name }
      val text =
        if (names.isEmpty()) place
        else currentService.getString(R.string.quick_settings_cell_with_item, place, names.joinToString(", "))
      if (!TextUtils.equals(cell.contentDescription, text)) cell.contentDescription = text
    }
  }

  private fun tapAndClose(cell: CellView) {
    val currentService = service ?: return
    val area = cell.screenArea() ?: return
    close()
    tap(currentService, area.exactCenterX(), area.exactCenterY(), attempt = 0, onTapped = null)
  }

  private fun tapPoint(service: TalkBackService, point: SavedPoint) {
    close()
    withKeyboardHidden(service) {
      val size = ScreenUtils.getRealScreenSize(service)
      tap(service, point.pixelX(size.x), point.pixelY(size.y), attempt = 0) {
        speak(service, service.getString(R.string.saved_point_tapped, point.name), uninterruptible = true)
      }
    }
  }

  /**
   * Hides an on-screen keyboard with Back before running [action] so controls match where points
   * were saved. Replaces any pending action without sending Back a second time.
   */
  private fun withKeyboardHidden(service: TalkBackService, action: () -> Unit) {
    if (hidingKeyboard) {
      afterKeyboard = action
      return
    }
    if (!keyboardShown(service) || !service.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK)) {
      action()
      return
    }
    LogUtils.d(TAG, "Hiding the keyboard first")
    hidingKeyboard = true
    keyboardGone = false
    afterKeyboard = action
    HandlerCompat.postDelayed(handler, ::endKeyboardWait, keyboardToken, KEYBOARD_TIMEOUT_MS)
  }

  @JvmStatic
  fun onWindowsChanged(service: TalkBackService) {
    if (!hidingKeyboard || keyboardGone || keyboardShown(service)) return
    keyboardGone = true
    handler.removeCallbacksAndMessages(keyboardToken)
    HandlerCompat.postDelayed(handler, ::endKeyboardWait, keyboardToken, KEYBOARD_SETTLE_MS)
  }

  private fun endKeyboardWait() {
    handler.removeCallbacksAndMessages(keyboardToken)
    hidingKeyboard = false
    val action = afterKeyboard ?: return
    afterKeyboard = null
    action()
  }

  private fun keyboardShown(service: TalkBackService): Boolean {
    val window = AccessibilityServiceCompatUtils.getOnscreenInputWindowInfo(service) ?: return false
    val bounds = Rect()
    window.getBoundsInScreen(bounds)
    val height = ScreenUtils.getRealScreenSize(service).y
    return height > 0 && bounds.height() * KEYBOARD_MIN_HEIGHT_PART >= height
  }

  private fun tap(service: TalkBackService, x: Float, y: Float, attempt: Int, onTapped: (() -> Unit)?) {
    if (PassThroughTouch.isLockedElsewhere(service)) {
      if (attempt < LOCK_RETRIES) {
        HandlerCompat.postDelayed(handler, { tap(service, x, y, attempt + 1, onTapped) }, token, LOCK_RETRY_MS)
      } else {
        speak(service, service.getString(R.string.screen_grid_tap_failed))
      }
      return
    }
    val segment = TouchSegment(x, y, x, y, ViewConfiguration.getTapTimeout().toLong(), false)
    val started =
      PassThroughTouch.perform(service, listOf(segment), stopped = { false }) { performed ->
        if (performed) onTapped?.invoke() else speak(service, service.getString(R.string.screen_grid_tap_failed))
      }
    if (!started) speak(service, service.getString(R.string.screen_grid_tap_failed))
  }

  private fun update(service: TalkBackService, view: View, params: WindowManager.LayoutParams) {
    try {
      service.getSystemService(WindowManager::class.java)?.updateViewLayout(view, params)
    } catch (e: RuntimeException) {
      LogUtils.w(TAG, "Screen grid window was not attached: %s", e)
    }
  }

  @JvmStatic
  fun isCell(context: Context, node: AccessibilityNodeInfoCompat): Boolean = cellOf(context, node) != null

  @JvmStatic
  fun nameCell(context: Context, node: AccessibilityNodeInfoCompat): Boolean {
    val cell = cellOf(context, node) ?: return false
    askName(cell)
    return true
  }

  private fun cellOf(context: Context, node: AccessibilityNodeInfoCompat): CellView? {
    val grid = root ?: return null
    if (!TextUtils.equals(node.packageName, context.packageName)) return null
    val bounds = Rect()
    node.getBoundsInScreen(bounds)
    for (i in 0 until grid.childCount) {
      val cell = grid.getChildAt(i) as? CellView ?: continue
      if (cell.screenArea() == bounds) return cell
    }
    return null
  }

  private fun askName(cell: CellView) {
    val currentService = service ?: return
    val packageName = app ?: return
    if (nameDialog != null) return
    val area = cell.screenArea() ?: return
    val size = ScreenUtils.getRealScreenSize(currentService)
    if (size.x <= 0 || size.y <= 0) return
    val place = SavedPoint("", area.exactCenterX() / size.x, area.exactCenterY() / size.y, screen)
    val existing =
      ScreenGridPoints.onScreen(ScreenGridPoints.points(currentService, packageName), screen).firstOrNull {
        ScreenGridPoints.isSamePlace(it, place)
      }
    val grid = root ?: return
    val dialog =
      NameDialog(currentService, existing?.name.orEmpty()) { name ->
        if (root !== grid) return@NameDialog
        val point = place.copy(name = name)
        if (ScreenGridPoints.save(currentService, packageName, point)) {
          refreshCells()
          speak(
            currentService,
            currentService.getString(R.string.screen_grid_point_saved, point.name.trim().take(ScreenGridPoints.MAX_NAME)),
          )
        } else {
          speak(currentService, currentService.getString(R.string.screen_grid_points_full, ScreenGridPoints.MAX_POINTS))
        }
      }
    dialog.onDismissed = {
      if (nameDialog === dialog) nameDialog = null
      HandlerCompat.postDelayed(handler, { if (root === grid) focus(cell) }, token, FOCUS_DELAY_MS)
    }
    nameDialog = dialog
    dialog.setSoftInputMode(true)
    dialog.showDialog()
    dialog.updateButton()
  }

  private fun focus(view: View?) {
    view?.performAccessibilityAction(AccessibilityNodeInfo.ACTION_ACCESSIBILITY_FOCUS, null)
  }

  private fun speak(service: TalkBackService, text: String, uninterruptible: Boolean = false) {
    val options =
      SpeechController.SpeakOptions.create()
        .setFlags(FeedbackItem.FLAG_NO_HISTORY or FeedbackItem.FLAG_FORCE_FEEDBACK_ALL)
    if (uninterruptible) options.setQueueMode(SpeechController.QUEUE_MODE_UNINTERRUPTIBLE_BY_NEW_SPEECH)
    service.feedbackReturner?.returnFeedback(EVENT_ID_UNTRACKED, Feedback.speech(text, options))
  }

  private class GridLayoutView(context: Context, private val columns: Int) : ViewGroup(context) {
    init {
      layoutDirection = View.LAYOUT_DIRECTION_LTR
    }

    private val rows: Int
      get() = (childCount + columns - 1) / columns

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
      val width = MeasureSpec.getSize(widthMeasureSpec)
      val height = MeasureSpec.getSize(heightMeasureSpec)
      setMeasuredDimension(width, height)
      val rows = rows
      if (rows == 0) return
      for (i in 0 until childCount) {
        val column = i % columns
        val row = i / columns
        val cellWidth = edge(width, columns, column + 1) - edge(width, columns, column)
        val cellHeight = edge(height, rows, row + 1) - edge(height, rows, row)
        getChildAt(i).measure(
          MeasureSpec.makeMeasureSpec(cellWidth, MeasureSpec.EXACTLY),
          MeasureSpec.makeMeasureSpec(cellHeight, MeasureSpec.EXACTLY),
        )
      }
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
      val width = r - l
      val height = b - t
      val rows = rows
      if (rows == 0) return
      for (i in 0 until childCount) {
        val column = i % columns
        val row = i / columns
        getChildAt(i).layout(
          edge(width, columns, column),
          edge(height, rows, row),
          edge(width, columns, column + 1),
          edge(height, rows, row + 1),
        )
      }
    }

    private fun edge(size: Int, count: Int, index: Int): Int = size * index / count
  }

  @SuppressLint("ViewConstructor")
  private class CellView(context: Context, val row: Int, val column: Int) : View(context) {
    init {
      val border = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, BORDER_DP.toFloat(), resources.displayMetrics)
      background =
        GradientDrawable().apply {
          setColor(Color.TRANSPARENT)
          setStroke(border.toInt().coerceAtLeast(1), LINE_COLOR)
        }
      importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
      isFocusable = true
      isClickable = true
    }

    fun screenArea(): Rect? {
      if (width <= 0 || height <= 0) return null
      val location = IntArray(2)
      getLocationOnScreen(location)
      return Rect(location[0], location[1], location[0] + width, location[1] + height)
    }
  }

  private class NameDialog(
    service: TalkBackService,
    private val initial: String,
    private val onName: (String) -> Unit,
  ) : BaseDialog(service, R.string.screen_grid_name_point, service.feedbackReturner) {
    var onDismissed: (() -> Unit)? = null
    private var field: EditText? = null

    override fun handleDialogClick(buttonClicked: Int) {
      if (buttonClicked == DialogInterface.BUTTON_POSITIVE) {
        val name = field?.text?.toString()?.trim().orEmpty()
        if (name.isNotEmpty()) onName(name)
      } else {
        dismissDialog()
      }
    }

    override fun handleDialogDismiss() {
      field = null
      onDismissed?.invoke()
      onDismissed = null
    }

    override fun getMessageString(): String? = null

    override fun getCustomizedView(inflater: LayoutInflater): View {
      val padding =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, 20f, inflater.context.resources.displayMetrics).toInt()
      val edit =
        EditText(inflater.context).apply {
          setText(initial)
          setSelection(initial.length)
          hint = context.getString(R.string.title_pref_voice_profile_name)
          inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
          imeOptions = EditorInfo.IME_ACTION_DONE
          isSingleLine = true
          filters = arrayOf(InputFilter.LengthFilter(ScreenGridPoints.MAX_NAME))
          setPadding(padding, paddingTop, padding, paddingBottom)
          setOnEditorActionListener { _, actionId, _ ->
            if (actionId != EditorInfo.IME_ACTION_DONE) return@setOnEditorActionListener false
            val name = text.toString().trim()
            if (name.isNotEmpty()) {
              onName(name)
              dismissDialog()
            }
            true
          }
          addTextChangedListener(
            object : TextWatcher {
              override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}

              override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}

              override fun afterTextChanged(s: Editable?) = updateButton()
            }
          )
          requestFocus()
        }
      field = edit
      return edit
    }

    fun updateButton() {
      setButtonEnabled(
        DialogInterface.BUTTON_POSITIVE,
        !field?.text?.toString().isNullOrBlank(),
      )
    }
  }
}
