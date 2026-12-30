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

import android.content.Intent
import android.os.Bundle
import android.os.Looper
import android.view.View
import androidx.appcompat.app.AlertDialog
import androidx.core.view.ViewCompat
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat
import androidx.fragment.app.Fragment
import androidx.preference.Preference
import androidx.preference.PreferenceGroup
import androidx.recyclerview.widget.RecyclerView
import com.google.android.accessibility.talkback.R
import com.google.android.accessibility.talkback.commands.CommandMenuFragment
import com.google.android.accessibility.talkback.commands.CommandMenus
import com.google.android.accessibility.talkback.commands.Commands
import com.google.android.accessibility.talkback.commands.EdgeMenuFragment
import com.google.android.accessibility.talkback.gesture.EdgeMenus
import com.google.android.accessibility.talkback.gesture.EdgeSwipeTracker.MenuEdge
import com.google.android.accessibility.talkback.preference.ItemOrder
import com.google.android.accessibility.talkback.preference.TalkBackPreferencesActivity
import com.google.android.accessibility.talkback.quicksettings.QuickControl
import com.google.android.accessibility.talkback.quicksettings.QuickItem
import com.google.android.accessibility.talkback.quicksettings.QuickSettingsItems
import com.google.android.accessibility.talkback.quicksettings.QuickSettingsItemsFragment
import com.google.android.accessibility.talkback.selector.ReadingControlListFragment
import com.google.android.accessibility.talkback.selector.ReadingControlLists
import com.google.android.accessibility.talkback.selector.SelectorController
import com.google.android.accessibility.utils.FormFactorUtils
import com.google.android.accessibility.utils.SharedPreferencesUtils
import com.google.android.accessibility.utils.preference.BasePreferencesActivity
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ReorderableMenusTest {
  private val context = RuntimeEnvironment.getApplication()
  private var controller: ActivityController<TalkBackPreferencesActivity.TalkBackSubSettings>? = null

  @Before
  fun setUp() {
    FormFactorUtils.initialize(context)
    SharedPreferencesUtils.getSharedPreferences(context).edit().clear().commit()
  }

  @After
  fun tearDown() {
    controller?.pause()?.stop()?.destroy()
    SharedPreferencesUtils.getSharedPreferences(context).edit().clear().commit()
  }

  private fun <T : Fragment> launch(fragmentClass: Class<T>, args: Bundle? = null): T {
    val intent =
      Intent(context, TalkBackPreferencesActivity.TalkBackSubSettings::class.java)
        .putExtra(BasePreferencesActivity.FRAGMENT_NAME, fragmentClass.name)
        .apply { if (args != null) putExtra(BasePreferencesActivity.FRAGMENT_ARGS, args) }
    val actController =
      Robolectric.buildActivity(TalkBackPreferencesActivity.TalkBackSubSettings::class.java, intent)
        .setup()
    controller = actController
    shadowOf(Looper.getMainLooper()).idle()
    @Suppress("UNCHECKED_CAST")
    return actController.get().supportFragmentManager.findFragmentById(
      com.google.android.accessibility.utils.R.id.preference_root
    ) as T
  }

  private fun layoutList(list: RecyclerView) {
    list.measure(
      View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY),
      View.MeasureSpec.makeMeasureSpec(2400, View.MeasureSpec.EXACTLY),
    )
    list.layout(0, 0, 1080, 2400)
  }

  @Test
  fun selectorMenuSupportsMoveModeTapTargetAndDragAdapter() {
    val fragment = launch(SelectorMenuFragment::class.java)
    val prefs = SharedPreferencesUtils.getSharedPreferences(context)
    val currentCategory =
      fragment.findPreference<PreferenceGroup>("${ItemOrder.READING_CONTROLS_KEY}_current")!!
    val rows =
      (0 until currentCategory.preferenceCount)
        .map { currentCategory.getPreference(it) }
        .filter { it.key?.startsWith("${ItemOrder.READING_CONTROLS_KEY}_row_") == true }
        .sortedBy { it.order }
    assertTrue(rows.size >= 3)

    val first = rows[0]
    val third = rows[2]
    val thirdKey = third.key.removePrefix("${ItemOrder.READING_CONTROLS_KEY}_row_")

    // Start Move mode on third item via action dialog, then tap first item as target.
    third.performClick()
    val dialog = ShadowDialog.getLatestDialog() as AlertDialog
    val moveIdx =
      (0 until dialog.listView.adapter.count).first {
        dialog.listView.adapter.getItem(it) == context.getString(R.string.action_move_position)
      }
    shadowOf(dialog.listView).performItemClick(moveIdx)
    shadowOf(Looper.getMainLooper()).idle()

    // Tapping source cancels; re-enter and tap target moves it to position 0.
    third.performClick()
    shadowOf(Looper.getMainLooper()).idle()
    third.performClick()
    val dialog2 = ShadowDialog.getLatestDialog() as AlertDialog
    shadowOf(dialog2.listView).performItemClick(moveIdx)
    shadowOf(Looper.getMainLooper()).idle()

    first.performClick()
    shadowOf(Looper.getMainLooper()).idle()

    val savedOrder =
      ItemOrder.ordered(prefs, ItemOrder.READING_CONTROLS_KEY, SelectorController.defaultOrderKeys(context))
    assertEquals(thirdKey, savedOrder.first())

    // Drag adapter swaps visual positions cleanly and preserves PreferencePositionCallback.
    (currentCategory as com.google.android.accessibility.material.preference.AccessibilitySuitePreferenceCategory).setCollapsed(false)
    shadowOf(Looper.getMainLooper()).idle()
    val adapter = fragment.listView.adapter as ReorderablePreferenceAdapter
    layoutList(fragment.listView)
    val pos = adapter.getPreferenceAdapterPosition(first)
    assertTrue("Expected pos >= 1, got $pos", pos >= 1)
    assertNotNull(fragment.listView.findViewHolderForAdapterPosition(pos)?.itemView?.findViewById<View>(R.id.drag_handle))
    assertTrue(adapter.beginDrag())
    assertTrue(adapter.onDragMove(pos, pos - 1))
    val endOrder = adapter.endDrag()
    assertNotNull(endOrder)
  }

  @Test
  fun karsaMenuSeparatesMovePositionFromMoveToAnotherMenu() {
    val fragment = launch(CommandMenuFragment::class.java)
    val prefs = SharedPreferencesUtils.getSharedPreferences(context)
    val before = CommandMenus.items(context, prefs, CommandMenus.KARSA_MENU)
    assertTrue(before.size >= 3)

    val row0 = fragment.findPreference<Preference>("menu_row_${(before[0] as? CommandMenus.Command)?.value ?: (before[0] as CommandMenus.Submenu).id}")!!
    val row2 = fragment.findPreference<Preference>("menu_row_${(before[2] as? CommandMenus.Command)?.value ?: (before[2] as CommandMenus.Submenu).id}")!!

    row2.performClick()
    val dialog = ShadowDialog.getLatestDialog() as AlertDialog
    val items = (0 until dialog.listView.adapter.count).map { dialog.listView.adapter.getItem(it).toString() }
    assertTrue(context.getString(R.string.action_move_position) in items)
    assertTrue(context.getString(R.string.menu_move_to_other_menu) in items)

    shadowOf(dialog.listView).performItemClick(items.indexOf(context.getString(R.string.action_move_position)))
    shadowOf(Looper.getMainLooper()).idle()
    row0.performClick()
    shadowOf(Looper.getMainLooper()).idle()

    val after = CommandMenus.items(context, prefs, CommandMenus.KARSA_MENU)
    assertEquals(before[2], after[0])
  }

  @Test
  fun readingControlListEdgeMenuAndQuickSettingsSupportTapTargetMove() {
    val prefs = SharedPreferencesUtils.getSharedPreferences(context)
    val keys = SelectorController.defaultOrderKeys(context).take(3)
    val listId = "test_list"
    ReadingControlLists.write(prefs, listOf(ReadingControlLists.ControlList(listId, "Study", keys, ordered = true)))
    val listFrag =
      launch(
        ReadingControlListFragment::class.java,
        Bundle().apply { putString(ReadingControlListFragment.ARG_ID, listId) },
      )
    val listRow0 = listFrag.findPreference<Preference>("pref_reading_control_list_row_${keys[0]}")!!
    val listRow2 = listFrag.findPreference<Preference>("pref_reading_control_list_row_${keys[2]}")!!
    listRow2.performClick()
    val listDialog = ShadowDialog.getLatestDialog() as AlertDialog
    val listMoveIdx =
      (0 until listDialog.listView.adapter.count).first {
        listDialog.listView.adapter.getItem(it) == context.getString(R.string.action_move_position)
      }
    shadowOf(listDialog.listView).performItemClick(listMoveIdx)
    shadowOf(Looper.getMainLooper()).idle()
    listRow0.performClick()
    shadowOf(Looper.getMainLooper()).idle()
    assertEquals(listOf(keys[2], keys[0], keys[1]), ReadingControlLists.controls(context, prefs, listId))
    controller?.pause()?.stop()?.destroy()

    val commands = Commands.categories(context).flatMap { it.commands }.take(3).map { it.value }
    EdgeMenus.setItems(prefs, MenuEdge.LEFT, commands)
    val edgeFrag =
      launch(
        EdgeMenuFragment::class.java,
        Bundle().apply { putString(EdgeMenuFragment.ARG_EDGE, MenuEdge.LEFT.name) },
      )
    val edgeRow0 = edgeFrag.findPreference<Preference>("edge_row_0")!!
    val edgeRow2 = edgeFrag.findPreference<Preference>("edge_row_2")!!
    edgeRow2.performClick()
    val edgeDialog = ShadowDialog.getLatestDialog() as AlertDialog
    val edgeMoveIdx =
      (0 until edgeDialog.listView.adapter.count).first {
        edgeDialog.listView.adapter.getItem(it) == context.getString(R.string.action_move_position)
      }
    shadowOf(edgeDialog.listView).performItemClick(edgeMoveIdx)
    shadowOf(Looper.getMainLooper()).idle()
    edgeRow0.performClick()
    shadowOf(Looper.getMainLooper()).idle()
    assertEquals(
      listOf(commands[2], commands[0], commands[1]),
      EdgeMenus.items(prefs, MenuEdge.LEFT, context.getString(R.string.shortcut_value_unassigned)),
    )
    controller?.pause()?.stop()?.destroy()

    QuickSettingsItems.save(
      prefs,
      listOf(
        QuickItem.Control(QuickControl.AIRPLANE_MODE),
        QuickItem.Control(QuickControl.DO_NOT_DISTURB),
        QuickItem.Control(QuickControl.AUTO_ROTATE),
      ),
    )
    val qsFrag = launch(QuickSettingsItemsFragment::class.java)
    val beforeQs = QuickSettingsItems.saved(prefs)
    val qsRow0 = qsFrag.findPreference<Preference>(beforeQs[0].id)!!
    val qsRow2 = qsFrag.findPreference<Preference>(beforeQs[2].id)!!
    layoutList(qsFrag.listView)
    val info = AccessibilityNodeInfoCompat.obtain()
    ViewCompat.onInitializeAccessibilityNodeInfo(
      qsFrag.listView.findViewHolderForAdapterPosition(2)!!.itemView,
      info,
    )
    assertTrue(info.actionList.any { it.id == R.id.accessibility_custom_action_3 })
    qsRow2.performClick()
    val qsDialog = ShadowDialog.getLatestDialog() as AlertDialog
    val qsMoveIdx =
      (0 until qsDialog.listView.adapter.count).first {
        qsDialog.listView.adapter.getItem(it) == context.getString(R.string.quick_settings_move)
      }
    shadowOf(qsDialog.listView).performItemClick(qsMoveIdx)
    shadowOf(Looper.getMainLooper()).idle()
    qsRow0.performClick()
    shadowOf(Looper.getMainLooper()).idle()
    assertEquals(beforeQs[2], QuickSettingsItems.saved(prefs).first())
  }
}
