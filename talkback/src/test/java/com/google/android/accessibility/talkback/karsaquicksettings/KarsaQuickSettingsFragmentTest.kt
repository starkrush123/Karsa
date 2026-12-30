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

import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.core.view.ViewCompat
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat
import androidx.fragment.app.FragmentActivity
import androidx.recyclerview.widget.RecyclerView
import com.google.android.accessibility.talkback.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class KarsaQuickSettingsFragmentTest {

  private fun launchFragment(): Pair<FragmentActivity, KarsaQuickSettingsFragment> {
    val activity = Robolectric.buildActivity(FragmentActivity::class.java).setup().get()
    activity.setTheme(R.style.TalkBackSettings)
    val fragment = KarsaQuickSettingsFragment()
    activity.supportFragmentManager
      .beginTransaction()
      .add(android.R.id.content, fragment)
      .commitNow()
    val list = fragment.listView
    list.measure(
      View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY),
      View.MeasureSpec.makeMeasureSpec(2400, View.MeasureSpec.EXACTLY),
    )
    list.layout(0, 0, 1080, 2400)
    return activity to fragment
  }

  private fun nodeInfoOf(view: View): AccessibilityNodeInfoCompat {
    val info = AccessibilityNodeInfoCompat.obtain()
    ViewCompat.onInitializeAccessibilityNodeInfo(view, info)
    return info
  }

  @Test
  fun boundSettingRows_exposeTitleStateCheckableAndActionWithoutDuplicateSelected() {
    val (activity, fragment) = launchFragment()
    val list: RecyclerView = fragment.listView
    // Position 0 is header; position 1 is the first setting (Speech rate, selected by default).
    val firstHolder = list.findViewHolderForAdapterPosition(1)!!
    val firstRow = firstHolder.itemView
    val firstInfo = nodeInfoOf(firstRow)

    val expectedTitle = KarsaQuickSettingsItems.title(activity, KarsaQuickSettingId.SPEECH_RATE)
    assertEquals(expectedTitle, firstInfo.contentDescription?.toString())
    assertEquals(
      activity.getString(R.string.karsa_quick_settings_selected),
      firstInfo.stateDescription?.toString(),
    )
    assertTrue(firstInfo.isCheckable)
    assertTrue(firstInfo.isChecked)
    assertFalse(firstInfo.isSelected)

    val clickAction =
      firstInfo.actionList.first { it.id == AccessibilityNodeInfoCompat.ACTION_CLICK }
    assertEquals(
      activity.getString(R.string.karsa_quick_settings_action_remove),
      clickAction.label?.toString(),
    )

    // Toggling updates checked state, stateDescription, click action label, and keeps title intact.
    firstRow.performClick()
    val afterInfo = nodeInfoOf(firstRow)
    assertEquals(expectedTitle, afterInfo.contentDescription?.toString())
    assertEquals(
      activity.getString(R.string.karsa_quick_settings_not_selected),
      afterInfo.stateDescription?.toString(),
    )
    assertTrue(afterInfo.isCheckable)
    assertFalse(afterInfo.isChecked)
    assertFalse(afterInfo.isSelected)

    val afterClickAction =
      afterInfo.actionList.first { it.id == AccessibilityNodeInfoCompat.ACTION_CLICK }
    assertEquals(
      activity.getString(R.string.karsa_quick_settings_action_include),
      afterClickAction.label?.toString(),
    )
  }

  @Test
  fun headerDisplaysLiveIncludedCountAsHeading() {
    val (activity, fragment) = launchFragment()
    val list: RecyclerView = fragment.listView
    val header = list.findViewHolderForAdapterPosition(0)!!.itemView as ViewGroup
    val countView = header.getChildAt(1) as TextView
    val itemCount = list.adapter!!.itemCount - 2
    val initialSelected =
      KarsaQuickSettingsItems.defaultConfig(activity).count {
        it.enabled && KarsaQuickSettingsItems.isCustomizable(activity,
          com.google.android.accessibility.utils.SharedPreferencesUtils.getSharedPreferences(activity),
          null,
          it.id)
      }

    assertTrue(ViewCompat.isAccessibilityHeading(countView))
    assertEquals(
      activity.getString(R.string.karsa_quick_settings_included_count, initialSelected, itemCount),
      countView.text.toString(),
    )

    list.findViewHolderForAdapterPosition(1)!!.itemView.performClick()
    list.measure(
      View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY),
      View.MeasureSpec.makeMeasureSpec(2400, View.MeasureSpec.EXACTLY),
    )
    list.layout(0, 0, 1080, 2400)
    val updatedHeader = list.findViewHolderForAdapterPosition(0)!!.itemView as ViewGroup
    val updatedCount = (updatedHeader.getChildAt(1) as TextView).text.toString()
    assertEquals(
      activity.getString(
        R.string.karsa_quick_settings_included_count,
        initialSelected - 1,
        itemCount,
      ),
      updatedCount,
    )
  }

  @Test
  fun rateBoostRow_disabledWithExplanationWhenLowLatencyAudioOff() {
    val app = org.robolectric.RuntimeEnvironment.getApplication()
    val prefs = com.google.android.accessibility.utils.SharedPreferencesUtils.getSharedPreferences(app)
    prefs
      .edit()
      .putBoolean(
        com.google.android.accessibility.utils.output.FailoverTextToSpeech.PREF_LOW_LATENCY_AUDIO_KEY,
        false,
      )
      .commit()
    try {
      val (activity, fragment) = launchFragment()
      val list: RecyclerView = fragment.listView
      // Position 0 is header, 1 is Speech rate, 2 is Rate boost.
      val rateBoostRow = list.findViewHolderForAdapterPosition(2)!!.itemView
      val info = nodeInfoOf(rateBoostRow)

      assertFalse(rateBoostRow.isEnabled)
      assertFalse(info.isEnabled)
      assertFalse(info.isClickable)
      assertTrue(info.isChecked)
      assertTrue(
        info.stateDescription
          ?.toString()
          ?.contains(activity.getString(R.string.summary_speech_rate_boost_needs_low_latency)) == true
      )

      rateBoostRow.performClick()
      assertTrue(nodeInfoOf(rateBoostRow).isChecked)
    } finally {
      prefs
        .edit()
        .remove(
          com.google.android.accessibility.utils.output.FailoverTextToSpeech.PREF_LOW_LATENCY_AUDIO_KEY
        )
        .commit()
    }
  }

  @Test
  fun moveModeActionReordersSettingOnTargetTap() {
    val (activity, fragment) = launchFragment()
    val list: RecyclerView = fragment.listView
    val thirdRow = list.findViewHolderForAdapterPosition(3)!!.itemView
    val thirdInfo = nodeInfoOf(thirdRow)
    val thirdTitle = thirdInfo.contentDescription?.toString()
    assertTrue(thirdInfo.actionList.any { it.id == R.id.accessibility_custom_action_4 })

    assertTrue(ViewCompat.performAccessibilityAction(thirdRow, R.id.accessibility_custom_action_4, null))
    list.measure(
      View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY),
      View.MeasureSpec.makeMeasureSpec(2400, View.MeasureSpec.EXACTLY),
    )
    list.layout(0, 0, 1080, 2400)

    // Tap position 1 (Speech rate) to move item 3 there.
    val firstRow = list.findViewHolderForAdapterPosition(1)!!.itemView
    val firstMoveInfo = nodeInfoOf(firstRow)
    assertFalse(firstMoveInfo.isCheckable)
    firstRow.performClick()
    org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
    val root = fragment.requireView()
    root.measure(
      View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY),
      View.MeasureSpec.makeMeasureSpec(2400, View.MeasureSpec.EXACTLY),
    )
    root.layout(0, 0, 1080, 2400)

    val movedInfo = nodeInfoOf(list.findViewHolderForAdapterPosition(1)!!.itemView)
    assertEquals(thirdTitle, movedInfo.contentDescription?.toString())
    assertTrue(movedInfo.isCheckable)
  }
}
