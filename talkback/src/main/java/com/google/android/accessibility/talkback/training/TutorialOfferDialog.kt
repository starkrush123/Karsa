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

package com.google.android.accessibility.talkback.training

import android.content.Context
import android.content.DialogInterface
import android.view.LayoutInflater
import android.view.View
import com.google.android.accessibility.talkback.R
import com.google.android.accessibility.talkback.dialog.BaseDialog

/**
 * Offers first-time users a choice between starting the Karsa tutorial or skipping it. Dismissing
 * the dialog without a choice is treated as skipping.
 */
class TutorialOfferDialog(
  context: Context,
  private val onStartTutorial: () -> Unit,
  private val onSkipTutorial: () -> Unit,
) : BaseDialog(context, R.string.tutorial_offer_dialog_title, /* pipeline= */ null) {

  private var resolved = false
  private var closingForShutdown = false

  init {
    setPositiveButtonStringRes(R.string.tutorial_offer_dialog_start)
    setNegativeButtonStringRes(R.string.tutorial_offer_dialog_skip)
  }

  override fun handleDialogClick(buttonClicked: Int) {
    if (resolved) {
      return
    }
    when (buttonClicked) {
      DialogInterface.BUTTON_POSITIVE -> {
        resolved = true
        onStartTutorial()
      }
      DialogInterface.BUTTON_NEGATIVE -> {
        resolved = true
        onSkipTutorial()
      }
    }
  }

  override fun handleDialogDismiss() {
    if (!resolved && !closingForShutdown) {
      resolved = true
      onSkipTutorial()
    }
  }

  override fun getMessageString(): String = context.getString(R.string.tutorial_offer_dialog_message)

  override fun getCustomizedView(inflater: LayoutInflater): View? = null

  /** Dismisses during service teardown without firing [onSkipTutorial]. */
  fun dismissForShutdown() {
    closingForShutdown = true
    dismissDialog()
  }
}
