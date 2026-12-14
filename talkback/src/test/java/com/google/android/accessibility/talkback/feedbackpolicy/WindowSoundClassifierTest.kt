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

import com.google.android.accessibility.talkback.R
import com.google.android.accessibility.utils.Role
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class WindowSoundClassifierTest {

  private fun classify(
    isPaneDisappeared: Boolean = false,
    isWebDialogOpened: Boolean = false,
    isVolumeOrIme: Boolean = false,
    eventRole: Int = Role.ROLE_NONE,
    eventClass: CharSequence? = null,
    sourceClass: CharSequence? = null,
    windowRole: Int = Role.ROLE_NONE,
    windowClass: CharSequence? = null,
    hasAnchor: Boolean = false,
  ): Int =
    WindowSoundClassifier.classify(
      isPaneDisappeared = isPaneDisappeared,
      isWebDialogOpened = isWebDialogOpened,
      isVolumeOrImeAnnouncement = isVolumeOrIme,
      eventSourceRole = eventRole,
      eventClassName = eventClass,
      sourceNodeClassName = sourceClass,
      windowEventSourceRole = windowRole,
      windowEventClassName = windowClass,
      hasAnchorNode = hasAnchor,
    )

  @Test
  fun classifiesDialogsAcrossNativeMaterialComposeAndWeb() {
    assertEquals(R.raw.dialog_appeared, classify(eventRole = Role.ROLE_ALERT_DIALOG))
    assertEquals(R.raw.dialog_appeared, classify(eventRole = Role.ROLE_DIALOG))
    assertEquals(R.raw.dialog_appeared, classify(eventRole = Role.ROLE_DATE_PICKER_DIALOG))
    assertEquals(R.raw.dialog_appeared, classify(eventRole = Role.ROLE_TIME_PICKER_DIALOG))
    assertEquals(
      R.raw.dialog_appeared,
      classify(eventClass = "com.google.android.material.bottomsheet.BottomSheetDialog"),
    )
    assertEquals(
      R.raw.dialog_appeared,
      classify(eventClass = "androidx.compose.ui.window.DialogLayout"),
    )
    assertEquals(
      R.raw.dialog_appeared,
      classify(eventClass = "com.android.permissioncontroller.permission.ui.GrantPermissionsActivity"),
    )
    assertEquals(R.raw.dialog_appeared, classify(isWebDialogOpened = true))
  }

  @Test
  fun classifiesPopupMenusDropdownsAndAnchoredWindows() {
    assertEquals(
      R.raw.popup_appeared,
      classify(eventClass = "android.widget.PopupWindow\$PopupBackgroundView"),
    )
    assertEquals(
      R.raw.popup_appeared,
      classify(eventClass = "androidx.appcompat.widget.MenuPopupWindow\$MenuDropDownListView"),
    )
    assertEquals(
      R.raw.popup_appeared,
      classify(eventClass = "androidx.compose.ui.window.PopupLayout"),
    )
    assertEquals(R.raw.popup_appeared, classify(eventRole = Role.ROLE_DROP_DOWN_LIST))
    assertEquals(R.raw.popup_appeared, classify(eventRole = Role.ROLE_ICON_MENU))
    assertEquals(R.raw.popup_appeared, classify(hasAnchor = true))
  }

  @Test
  fun keepsWindowStateForRegularWindowsPaneDisappearAndSystemBars() {
    val windowState = com.google.android.accessibility.utils.R.raw.window_state
    assertEquals(windowState, classify(eventClass = "com.example.MainActivity"))
    assertEquals(
      windowState,
      classify(isPaneDisappeared = true, eventRole = Role.ROLE_ALERT_DIALOG),
    )
    assertEquals(
      windowState,
      classify(isVolumeOrIme = true, eventClass = "android.widget.PopupWindow"),
    )
  }
}
