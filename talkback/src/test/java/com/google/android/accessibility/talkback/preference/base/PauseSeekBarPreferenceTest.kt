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

package com.google.android.accessibility.talkback.preference.base

import android.content.Context
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import androidx.core.view.ViewCompat
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat
import androidx.preference.PreferenceRecyclerViewAccessibilityDelegate
import androidx.preference.PreferenceViewHolder
import androidx.preference.SeekBarPreference
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.accessibility.material.preference.AccessibilitySeekBarPreference
import com.google.android.accessibility.talkback.R
import com.google.android.accessibility.utils.preference.BasePreferencesFragment
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PauseSeekBarPreferenceTest {

  private fun createBoundHolder(
    context: Context,
    pref: PauseSeekBarPreference,
  ): BoundRow {
    val root = LinearLayout(context)
    val title = TextView(context).apply { id = android.R.id.title }
    val summary = TextView(context).apply { id = android.R.id.summary }
    val seekBar = SeekBar(context).apply { id = androidx.preference.R.id.seekbar }
    val valueText = TextView(context).apply { id = androidx.preference.R.id.seekbar_value }
    root.addView(title)
    root.addView(summary)
    root.addView(seekBar)
    root.addView(valueText)

    val ctor = PreferenceViewHolder::class.java.getDeclaredConstructor(View::class.java)
    ctor.isAccessible = true
    val holder = ctor.newInstance(root)
    pref.onBindViewHolder(holder)
    return BoundRow(root, title, summary, seekBar, valueText)
  }

  private data class BoundRow(
    val root: View,
    val title: TextView,
    val summary: TextView,
    val seekBar: SeekBar,
    val valueText: TextView,
  )

  @Test
  fun onBindViewHolder_mergesRowIntoSingleSliderNodeWithoutSummary() {
    val context = RuntimeEnvironment.getApplication()
    val pref =
      PauseSeekBarPreference(context).apply {
        key = "pref_item_pause_ms"
        title = context.getString(R.string.title_pref_item_pause_ms)
        value = 20
      }

    val row = createBoundHolder(context, pref)

    assertEquals(View.IMPORTANT_FOR_ACCESSIBILITY_NO, row.title.importantForAccessibility)
    assertEquals(View.IMPORTANT_FOR_ACCESSIBILITY_NO, row.summary.importantForAccessibility)
    assertEquals(View.IMPORTANT_FOR_ACCESSIBILITY_NO, row.valueText.importantForAccessibility)
    assertEquals(View.IMPORTANT_FOR_ACCESSIBILITY_NO, row.seekBar.importantForAccessibility)
    assertEquals(View.IMPORTANT_FOR_ACCESSIBILITY_YES, row.root.importantForAccessibility)
    assertTrue(ViewCompat.isScreenReaderFocusable(row.root))
    assertFalse(row.root.isClickable)

    val info = AccessibilityNodeInfoCompat.obtain()
    ViewCompat.onInitializeAccessibilityNodeInfo(row.root, info)

    assertEquals(SeekBar::class.java.name, info.className)
    assertEquals(pref.title, info.contentDescription)
    assertNull(info.supplementalDescription)
    assertEquals(context.getString(R.string.template_milliseconds, 20), info.stateDescription)
    assertNotNull(info.rangeInfo)
    assertEquals(20f, info.rangeInfo!!.current, 0.01f)
  }

  @Test
  fun performAccessibilityAction_onRow_adjustsSliderAndUpdatesState() {
    val context = RuntimeEnvironment.getApplication()
    val pref =
      PauseSeekBarPreference(context).apply {
        key = "pref_item_pause_ms"
        title = context.getString(R.string.title_pref_item_pause_ms)
        value = 10
      }

    val row = createBoundHolder(context, pref)

    assertTrue(
      ViewCompat.performAccessibilityAction(
        row.root,
        AccessibilityNodeInfoCompat.ACTION_SCROLL_FORWARD,
        null,
      )
    )
    assertEquals(20, pref.value)
    assertEquals(
      context.getString(R.string.template_milliseconds, 20),
      ViewCompat.getStateDescription(row.root),
    )

    assertTrue(
      ViewCompat.performAccessibilityAction(
        row.root,
        AccessibilityNodeInfoCompat.ACTION_SCROLL_BACKWARD,
        null,
      )
    )
    assertTrue(
      ViewCompat.performAccessibilityAction(
        row.root,
        AccessibilityNodeInfoCompat.ACTION_SCROLL_BACKWARD,
        null,
      )
    )
    assertEquals(0, pref.value)
    assertEquals(
      context.getString(R.string.value_item_pause_off),
      ViewCompat.getStateDescription(row.root),
    )
  }

  @Test
  fun recyclerViewWithBasePreferencesDelegate_preservesSliderNodeAndActions() {
    val context = RuntimeEnvironment.getApplication()
    val pref =
      AccessibilitySeekBarPreference(context).apply {
        key = "pref_speech_volume"
        title = "Speech volume"
        min = 25
        max = 100
        value = 75
      }
    val row = bindInsideRecyclerView(context, pref, useLegacyPreferenceDelegate = false)

    val info = AccessibilityNodeInfoCompat.obtain()
    ViewCompat.onInitializeAccessibilityNodeInfo(row, info)
    assertEquals(SeekBar::class.java.name, info.className)
    assertEquals("Speech volume", info.contentDescription)
    assertNotNull(info.rangeInfo)
    assertTrue(
      ViewCompat.performAccessibilityAction(
        row,
        AccessibilityNodeInfoCompat.ACTION_SCROLL_FORWARD,
        null,
      )
    )
    assertTrue(pref.value > 75)
  }

  @Suppress("DEPRECATION")
  @Test
  fun recyclerViewWithLegacyPreferenceDelegate_reattachesSliderDelegateAfterBind() {
    val context = RuntimeEnvironment.getApplication()
    val pref =
      PauseSeekBarPreference(context).apply {
        key = "pref_item_pause_ms"
        title = context.getString(R.string.title_pref_item_pause_ms)
        value = 20
      }
    val row = bindInsideRecyclerView(context, pref, useLegacyPreferenceDelegate = true)
    shadowOf(Looper.getMainLooper()).idle()

    val info = AccessibilityNodeInfoCompat.obtain()
    ViewCompat.onInitializeAccessibilityNodeInfo(row, info)
    assertEquals(SeekBar::class.java.name, info.className)
    assertEquals(pref.title, info.contentDescription)
    assertEquals(context.getString(R.string.template_milliseconds, 20), info.stateDescription)
    assertTrue(
      ViewCompat.performAccessibilityAction(
        row,
        AccessibilityNodeInfoCompat.ACTION_SCROLL_FORWARD,
        null,
      )
    )
    assertEquals(30, pref.value)
  }

  @Suppress("DEPRECATION")
  private fun bindInsideRecyclerView(
    context: Context,
    pref: SeekBarPreference,
    useLegacyPreferenceDelegate: Boolean,
  ): View {
    val recyclerView =
      RecyclerView(context).apply {
        layoutManager = LinearLayoutManager(context)
        setAccessibilityDelegateCompat(
          if (useLegacyPreferenceDelegate) {
            PreferenceRecyclerViewAccessibilityDelegate(this)
          } else {
            BasePreferencesFragment.PreferenceItemAccessibilityDelegate(this)
          }
        )
        adapter =
          object : RecyclerView.Adapter<PreferenceViewHolder>() {
            override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): PreferenceViewHolder {
              val root = LinearLayout(context)
              root.addView(TextView(context).apply { id = android.R.id.title })
              root.addView(TextView(context).apply { id = android.R.id.summary })
              root.addView(SeekBar(context).apply { id = androidx.preference.R.id.seekbar })
              root.addView(TextView(context).apply { id = androidx.preference.R.id.seekbar_value })
              val ctor = PreferenceViewHolder::class.java.getDeclaredConstructor(View::class.java)
              ctor.isAccessible = true
              return ctor.newInstance(root)
            }

            override fun onBindViewHolder(holder: PreferenceViewHolder, position: Int) {
              pref.onBindViewHolder(holder)
            }

            override fun getItemCount(): Int = 1
          }
      }
    recyclerView.measure(
      View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY),
      View.MeasureSpec.makeMeasureSpec(1920, View.MeasureSpec.EXACTLY),
    )
    recyclerView.layout(0, 0, 1080, 1920)
    return recyclerView.getChildAt(0)
  }
}
