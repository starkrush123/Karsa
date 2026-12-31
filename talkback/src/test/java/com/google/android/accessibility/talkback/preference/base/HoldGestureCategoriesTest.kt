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

import androidx.fragment.app.FragmentActivity
import com.google.android.accessibility.material.preference.AccessibilitySuitePreferenceCategory as Category
import com.google.android.accessibility.talkback.R
import com.google.android.accessibility.talkback.preference.search.SettingsSearch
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
class HoldGestureCategoriesTest {
  private fun areas(): List<Category> {
    val activity = Robolectric.buildActivity(FragmentActivity::class.java).setup().get()
    activity.setTheme(R.style.TalkBackSettings)
    val fragment = TalkBackGestureShortcutPreferenceFragment()
    activity.supportFragmentManager.beginTransaction().add(android.R.id.content, fragment).commitNow()
    val screen = fragment.preferenceScreen
    return (0 until screen.preferenceCount)
      .mapNotNull { screen.getPreference(it) as? Category }
      .filter { it.key?.startsWith("pref_category_hold_") == true }
  }

  @Test
  fun searchOpensBothLevelsAndOnlySelectedGroupStaysOpen() {
    val areas = areas()
    assertEquals(9, areas.size)
    for (area in areas) {
      assertTrue(area.isCollapsed)
      assertEquals(5, area.preferenceCount)
      for (i in 0 until area.preferenceCount) {
        val group = area.getPreference(i) as Category
        assertTrue(group.isCollapsed)
        assertTrue(area.isHiddenByCollapse(group))
        assertTrue(group.isHiddenByCollapse(group.getPreference(0)))
      }
    }
    val area = areas.first()
    val group = area.getPreference(0) as Category
    val row = group.getPreference(0)
    SettingsSearch.expandParents(row)
    assertTrue(row.isVisible && group.isVisible)
    area.isCollapsed = true
    area.isCollapsed = false
    assertFalse(group.isCollapsed)
    val restored = areas().first()
    assertFalse(restored.isCollapsed)
    assertFalse((restored.getPreference(0) as Category).isCollapsed)
    assertTrue((restored.getPreference(1) as Category).isCollapsed)
  }
}
