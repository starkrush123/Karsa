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

package com.google.android.accessibility.talkback.commands

import android.view.View
import android.view.ViewGroup
import android.widget.ArrayAdapter
import android.widget.LinearLayout
import android.widget.ListView
import com.google.android.accessibility.talkback.R
import com.google.android.accessibility.talkback.preference.search.SettingsSearch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class CommandPickerDialogTest {

  private val context = RuntimeEnvironment.getApplication()

  private val categories =
    listOf(
      Commands.Category(
        R.string.shortcut_title_basic_navigation,
        listOf(
          Commands.Command("NEXT", "Next item", null),
          Commands.Command("PREVIOUS", "Previous item", null),
        ),
      ),
      Commands.Category(
        R.string.shortcut_title_system_actions,
        listOf(
          Commands.Command("HOME", "Home", null),
          Commands.Command("OVERVIEW", "Overview", null),
        ),
      ),
    )

  @Test
  fun controllerShowsCategoriesThenDrillsInAndGoesBack() {
    val controller =
      CommandPickerDialog.Controller(
        context = context,
        rootTitle = "Choose command",
        categories = categories,
        unassignedLabel = "Unassigned",
      )

    val initial = controller.rows()
    assertEquals(3, initial.size)
    assertTrue(initial[0] is CommandPickerDialog.Row.Unassigned)
    assertTrue(initial[1] is CommandPickerDialog.Row.CategoryRow)
    assertFalse(controller.canGoBack())

    controller.openCategory(categories[1])
    assertTrue(controller.canGoBack())
    assertEquals(context.getString(R.string.shortcut_title_system_actions), controller.currentTitle())
    val inside = controller.rows()
    assertEquals(2, inside.size)
    assertEquals("Home", inside[0].title)
    assertEquals(null, inside[0].subtitle)

    assertTrue(controller.goBack())
    assertFalse(controller.canGoBack())
    assertEquals("Choose command", controller.currentTitle())
  }

  @Test
  fun controllerSearchesAcrossAllCategoriesWithCategorySubtitles() {
    val controller =
      CommandPickerDialog.Controller(
        context = context,
        rootTitle = "Choose command",
        categories = categories,
      )
    controller.openCategory(categories[0])

    controller.setQuery("overview")
    val found = controller.rows()
    assertEquals(1, found.size)
    val row = found[0] as CommandPickerDialog.Row.CommandRow
    assertEquals("OVERVIEW", row.command.value)
    assertEquals(context.getString(R.string.shortcut_title_system_actions), row.subtitle)
    assertFalse(controller.canGoBack())

    controller.setQuery("zzzz-not-a-command")
    val empty = controller.rows()
    assertEquals(1, empty.size)
    assertTrue(empty[0] is CommandPickerDialog.Row.Empty)
  }

  @Test
  fun dialogSearchBarStaysPinnedAtTopUnderAtMostMeasureSpec() {
    val listView =
      ListView(context).apply {
        adapter =
          ArrayAdapter(
            context,
            android.R.layout.simple_list_item_1,
            (1..40).map { "Command $it" },
          )
      }
    val bar =
      SettingsSearch.wrapWithSearchBar(
        context = context,
        listView = listView,
        hintRes = R.string.commands_search_hint,
        initialQuery = "",
        listener = { _, _ -> },
        wrapContentList = true,
      )
    val container = bar.container as LinearLayout
    val widthSpec = View.MeasureSpec.makeMeasureSpec(900, View.MeasureSpec.EXACTLY)
    val heightSpec = View.MeasureSpec.makeMeasureSpec(400, View.MeasureSpec.AT_MOST)

    container.measure(widthSpec, heightSpec)
    container.layout(0, 0, container.measuredWidth, container.measuredHeight)

    val searchRow = container.getChildAt(0)
    val listChild = container.getChildAt(1)
    assertEquals(ViewGroup.LayoutParams.WRAP_CONTENT, container.layoutParams.height)
    assertEquals(0, searchRow.top)
    assertTrue("Search bar must keep its height", searchRow.measuredHeight > 0)
    assertTrue("List must receive remaining height inside dialog", listChild.measuredHeight > 0)
    assertEquals(searchRow.bottom, listChild.top)
    assertTrue("Container must not exceed dialog max height", container.measuredHeight <= 400)

    bar.destroy()
  }
}
