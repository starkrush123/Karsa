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

package com.google.android.accessibility.talkback.feedbackpolicy

import androidx.annotation.VisibleForTesting
import com.google.android.accessibility.talkback.R
import com.google.android.accessibility.utils.AccessibilityWindowInfoUtils.WINDOW_ID_NONE
import com.google.android.accessibility.utils.ClassLoadingCache
import com.google.android.accessibility.utils.Role
import com.google.android.accessibility.utils.input.WindowEventInterpreter

/** Chooses between window change, dialog appeared, and popup menu appeared sounds. */
object WindowSoundClassifier {

  private val POPUP_CLASS_MARKERS =
    listOf(
      "PopupWindow",
      "PopupBackgroundView",
      "PopupDecorView",
      "PopupLayout",
      "PopupMenu",
      "ListPopupWindow",
      "MenuPopupWindow",
      "MenuDropDownListView",
      "DropDownListView",
      "DropdownPopup",
      "CascadingMenuPopup",
      "StandardMenuPopup",
      "ContextMenu",
      "MenuBuilder",
      "SubMenuBuilder",
      "ListMenuPresenter",
    )

  private val DIALOG_CLASS_MARKERS =
    listOf(
      "AlertDialog",
      "BottomSheetDialog",
      "ModalBottomSheet",
      "DatePickerDialog",
      "TimePickerDialog",
      "DialogLayout",
      "GrantPermissionsActivity",
    )

  @JvmStatic
  fun soundFor(
    interpretation: WindowEventInterpreter.EventInterpretation,
    interpreter: WindowEventInterpreter,
  ): Int {
    val announcement = interpretation.announcement
    val isVolumeOrIme =
      announcement != null &&
        (announcement.isFromVolumeControlPanel || announcement.isFromInputMethodEditor)
    val windowId = targetWindowId(interpretation)
    val windowRole =
      if (windowId != WINDOW_ID_NONE) interpreter.getWindowEventSourceRole(windowId)
      else Role.ROLE_NONE
    val windowClassName =
      if (windowId != WINDOW_ID_NONE) interpreter.getWindowEventClassName(windowId) else null
    val anchored =
      interpretation.hasAnchorNode() ||
        (windowId != WINDOW_ID_NONE && interpreter.isWindowAnchored(windowId))
    val sourceNodeClassName = interpretation.sourceNode?.className
    return classify(
      isPaneDisappeared = interpretation.isPaneDisappearedEvent,
      isWebDialogOpened = interpretation.isWebDialogOpenedEvent,
      isVolumeOrImeAnnouncement = isVolumeOrIme,
      eventSourceRole = interpretation.eventSourceRole,
      eventClassName = interpretation.eventClassName,
      sourceNodeClassName = sourceNodeClassName,
      windowEventSourceRole = windowRole,
      windowEventClassName = windowClassName,
      hasAnchorNode = anchored,
    )
  }

  @VisibleForTesting
  @JvmStatic
  fun classify(
    isPaneDisappeared: Boolean,
    isWebDialogOpened: Boolean,
    isVolumeOrImeAnnouncement: Boolean,
    @Role.RoleName eventSourceRole: Int,
    eventClassName: CharSequence?,
    sourceNodeClassName: CharSequence?,
    @Role.RoleName windowEventSourceRole: Int,
    windowEventClassName: CharSequence?,
    hasAnchorNode: Boolean,
  ): Int {
    if (isPaneDisappeared || isVolumeOrImeAnnouncement) {
      return com.google.android.accessibility.utils.R.raw.window_state
    }
    if (isWebDialogOpened) {
      return R.raw.dialog_appeared
    }
    val isDialog =
      isDialogRole(eventSourceRole) ||
        isDialogRole(windowEventSourceRole) ||
        isDialogClassName(eventClassName) ||
        isDialogClassName(sourceNodeClassName) ||
        isDialogClassName(windowEventClassName)
    val isPopup =
      !isDialog &&
        (isPopupRole(eventSourceRole) ||
          isPopupRole(windowEventSourceRole) ||
          isPopupClassName(eventClassName) ||
          isPopupClassName(sourceNodeClassName) ||
          isPopupClassName(windowEventClassName) ||
          hasAnchorNode)
    return when {
      isPopup -> R.raw.popup_appeared
      isDialog -> R.raw.dialog_appeared
      else -> com.google.android.accessibility.utils.R.raw.window_state
    }
  }

  private fun targetWindowId(interpretation: WindowEventInterpreter.EventInterpretation): Int {
    if (interpretation.eventSourceWindow.id != WINDOW_ID_NONE) {
      return interpretation.eventSourceWindow.id
    }
    if (interpretation.otherActiveWindow.id != WINDOW_ID_NONE) {
      return interpretation.otherActiveWindow.id
    }
    if (interpretation.windowA.id != WINDOW_ID_NONE) {
      return interpretation.windowA.id
    }
    return interpretation.windowIdFromEvent
  }

  private fun isDialogRole(@Role.RoleName role: Int): Boolean =
    role == Role.ROLE_ALERT_DIALOG ||
      role == Role.ROLE_DIALOG ||
      role == Role.ROLE_DATE_PICKER_DIALOG ||
      role == Role.ROLE_TIME_PICKER_DIALOG

  private fun isPopupRole(@Role.RoleName role: Int): Boolean =
    role == Role.ROLE_DROP_DOWN_LIST || role == Role.ROLE_ICON_MENU

  private fun isPopupClassName(className: CharSequence?): Boolean {
    if (className.isNullOrEmpty()) return false
    val name = className.toString()
    return POPUP_CLASS_MARKERS.any { name.contains(it) }
  }

  private fun isDialogClassName(className: CharSequence?): Boolean {
    if (className.isNullOrEmpty()) return false
    if (
      ClassLoadingCache.checkInstanceOf(className, Role.ALERT_DIALOG_CLASSNAME) ||
        ClassLoadingCache.checkInstanceOf(className, Role.DIALOG_CLASSNAME)
    ) {
      return true
    }
    val name = className.toString()
    if (DIALOG_CLASS_MARKERS.any { name.contains(it) }) return true
    val simpleName = name.substringAfterLast('.').substringAfterLast('$')
    return simpleName == "Dialog" ||
      simpleName.endsWith("Dialog") ||
      simpleName.endsWith("DialogFragment")
  }
}
