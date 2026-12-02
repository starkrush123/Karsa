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

package com.google.android.accessibility.talkback.gesture

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.View
import androidx.core.content.IntentCompat
import com.google.android.accessibility.talkback.R
import com.google.android.accessibility.talkback.TalkBackService
import com.google.android.accessibility.utils.SharedPreferencesUtils

/**
 * First-run dialog that chooses between Karsa and VoiceOver gestures. Closing it selects Karsa
 * gestures and then opens either the tutorial offer dialog or [EXTRA_NEXT].
 */
class GestureLayoutActivity : Activity() {

  private var chosen = false

  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    setContentView(R.layout.gesture_layout_chooser_dialog)
    setFinishOnTouchOutside(false)
    findViewById<View>(R.id.karsa_gestures_button).setOnClickListener {
      choose(GestureLayout.KARSA)
    }
    findViewById<View>(R.id.voiceover_gestures_button).setOnClickListener {
      choose(GestureLayout.VOICEOVER)
    }
  }

  override fun onDestroy() {
    // Closed with Back or by the system, without a choice.
    if (isFinishing && !chosen) {
      choose(GestureLayout.KARSA)
    }
    super.onDestroy()
  }

  private fun choose(layout: String) {
    if (chosen) {
      return
    }
    chosen = true
    GestureLayout.select(SharedPreferencesUtils.getSharedPreferences(this), layout)
    val offerTutorial = intent.getBooleanExtra(EXTRA_OFFER_TUTORIAL, false)
    val nextIntent = IntentCompat.getParcelableExtra(intent, EXTRA_NEXT, Intent::class.java)
    if (!isFinishing) {
      finish()
    }
    if (offerTutorial) {
      TalkBackService.getInstance()?.showTutorialOfferDialog()
    } else if (nextIntent != null) {
      startActivity(nextIntent)
    }
  }

  companion object {
    private const val EXTRA_NEXT = "next"
    private const val EXTRA_OFFER_TUTORIAL = "offer_tutorial"

    /** Returns the intent of the dialog, which opens [next] once a layout is chosen. */
    @JvmStatic
    fun intent(context: Context, next: Intent?): Intent =
      Intent(context, GestureLayoutActivity::class.java)
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        .apply { if (next != null) putExtra(EXTRA_NEXT, next) }

    /** Returns the intent of the dialog, which offers the tutorial once a layout is chosen. */
    @JvmStatic
    fun intentForTutorialOffer(context: Context): Intent =
      Intent(context, GestureLayoutActivity::class.java)
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        .putExtra(EXTRA_OFFER_TUTORIAL, true)
  }
}
