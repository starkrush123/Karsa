/* Copyright 2026 SandFly contributors. Licensed under the Apache License, Version 2.0. */
package com.google.android.accessibility.talkback.math

import android.accessibilityservice.AccessibilityService
import android.view.accessibility.AccessibilityNodeInfo
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat
import com.google.android.accessibility.talkback.R
import com.google.android.accessibility.talkback.TalkBackService
import com.google.android.accessibility.utils.output.SpeechController
import com.google.android.accessibility.utils.Performance
import com.google.android.accessibility.utils.math.MathNavigator
import com.google.android.accessibility.utils.math.NemethWriter
import com.google.android.accessibility.utils.math.UebMathWriter
import com.google.android.accessibility.utils.output.FeedbackItem

/**
 * The math explorer: moves through the parts of the equation in the focused item, as MathCAT does
 * for NVDA. Swipe right and left move between the items on one level, and past the end of a part
 * out to the level above; swipe down moves into an item, such as a fraction's numerator, swipe up
 * moves back out, and double tap reads the whole equation. A braille display shows the equation
 * with the current part marked by dots 7 and 8. Any other gesture, or focus moving to another
 * item, ends it.
 */
object MathExplorer {
  private var navigator: MathNavigator? = null
  private var source: AccessibilityNodeInfoCompat? = null

  @JvmStatic val isActive: Boolean
    get() = navigator != null

  /** Starts exploring the math of [node]. Returns false, after saying so, when it has none. */
  @JvmStatic
  fun start(service: AccessibilityService, node: AccessibilityNodeInfoCompat?): Boolean {
    val math = node?.let { MathReading.mathOf(it) }
    if (node == null || math == null) {
      speak(service.getString(R.string.math_none))
      return false
    }
    val explorer = MathNavigator(service.applicationContext, math)
    navigator = explorer
    source = AccessibilityNodeInfoCompat.obtain(node)
    speak(service.getString(R.string.math_explorer_started, explorer.speakCurrent()))
    showBraille(explorer)
    return true
  }

  @JvmStatic
  fun stop() {
    if (navigator != null) TalkBackService.getInstance()?.showMathOnBrailleDisplay(null, null)
    navigator = null
    source = null
  }

  /** The whole equation on the braille display, with the current part marked. */
  private fun showBraille(explorer: MathNavigator) {
    val service = TalkBackService.getInstance() ?: return
    val part = explorer.current.node
    service.showMathOnBrailleDisplay(
      NemethWriter.write(explorer.root, part),
      UebMathWriter.write(explorer.root, part),
    )
  }

  /** Handles [gestureId] while exploring. Returns false for gestures it leaves to TalkBack. */
  @JvmStatic
  fun onGesture(service: AccessibilityService, gestureId: Int): Boolean {
    val explorer = navigator ?: return false
    if (!stillFocused(service)) {
      stop()
      return false
    }
    val words =
      when (gestureId) {
        AccessibilityService.GESTURE_SWIPE_RIGHT -> explorer.next()
        AccessibilityService.GESTURE_SWIPE_LEFT -> explorer.previous()
        AccessibilityService.GESTURE_SWIPE_DOWN -> explorer.zoomIn()
        AccessibilityService.GESTURE_SWIPE_UP -> explorer.zoomOut()
        AccessibilityService.GESTURE_DOUBLE_TAP -> explorer.speakAll()
        else -> {
          stop()
          speak(service.getString(R.string.math_explorer_stopped))
          return false
        }
      }
    speak(words)
    showBraille(explorer)
    return true
  }

  /** Whether accessibility focus is still on the item being explored. */
  private fun stillFocused(service: AccessibilityService): Boolean {
    val focused =
      try {
        service.findFocus(AccessibilityNodeInfo.FOCUS_ACCESSIBILITY)
      } catch (e: RuntimeException) {
        null
      } ?: return false
    return AccessibilityNodeInfoCompat.wrap(focused) == source
  }

  private fun speak(text: CharSequence) {
    TalkBackService.getInstance()
      ?.speechController
      ?.speak(
        text,
        Performance.EVENT_ID_UNTRACKED,
        SpeechController.SpeakOptions.create()
          .setFlags(FeedbackItem.FLAG_FORCE_FEEDBACK_ALL)
          .setQueueMode(SpeechController.QUEUE_MODE_INTERRUPT),
      )
  }
}
