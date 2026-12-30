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

package com.google.android.accessibility.talkback.commands

import android.content.Context
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.core.content.edit
import androidx.core.view.ViewCompat
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat.AccessibilityActionCompat
import androidx.preference.Preference
import androidx.preference.PreferenceGroup
import androidx.preference.PreferenceScreen
import androidx.preference.PreferenceViewHolder
import androidx.recyclerview.widget.RecyclerView
import com.google.android.accessibility.talkback.R
import com.google.android.accessibility.talkback.gesture.EdgeMenus
import com.google.android.accessibility.talkback.gesture.EdgeSwipeTracker.MenuEdge
import com.google.android.accessibility.talkback.notifications.NotificationCodeFragment
import com.google.android.accessibility.talkback.preference.base.GestureListPreference
import com.google.android.accessibility.talkback.preference.base.MoveModeController
import com.google.android.accessibility.talkback.preference.base.PreferenceDragController
import com.google.android.accessibility.talkback.preference.base.ReorderablePreferenceAccessibilityDelegate
import com.google.android.accessibility.talkback.preference.base.ReorderablePreferenceAdapter
import com.google.android.accessibility.talkback.preference.base.announce
import com.google.android.accessibility.talkback.preference.base.clearReorderActions
import com.google.android.accessibility.talkback.preference.base.focusAfterLayout
import com.google.android.accessibility.talkback.preference.base.positionText
import com.google.android.accessibility.talkback.preference.base.setMoveActions
import com.google.android.accessibility.talkback.preference.base.setMoveModeAction

/**
 * Gestures > Edges > Left edge menu or Right edge menu: the switch that makes the edge a menu, the
 * switch that makes the menu go across the screen, and the menu's commands in order, each with
 * Change command, Move up, Move down and Remove.
 */
class EdgeMenuFragment : NotificationCodeFragment(R.string.title_pref_edge_menu_left) {

  private val edge: MenuEdge by lazy {
    if (arguments?.getString(ARG_EDGE) == MenuEdge.RIGHT.name) MenuEdge.RIGHT else MenuEdge.LEFT
  }

  private val unassigned: String
    get() = getString(R.string.shortcut_value_unassigned)

  private var reorderableAdapter: ReorderablePreferenceAdapter? = null
  private var dragController: PreferenceDragController? = null
  private val moveMode = MoveModeController(this) { rebuild() }

  override fun onCreateRecyclerView(
    inflater: LayoutInflater,
    parent: ViewGroup,
    savedInstanceState: Bundle?,
  ): RecyclerView =
    super.onCreateRecyclerView(inflater, parent, savedInstanceState).apply {
      setAccessibilityDelegateCompat(ReorderablePreferenceAccessibilityDelegate(this))
    }

  override fun onCreateAdapter(preferenceScreen: PreferenceScreen): RecyclerView.Adapter<*> =
    ReorderablePreferenceAdapter(super.onCreateAdapter(preferenceScreen)).also {
      reorderableAdapter = it
    }

  override fun onCreateView(
    inflater: LayoutInflater,
    container: ViewGroup?,
    savedInstanceState: Bundle?,
  ): View = moveMode.attach(super.onCreateView(inflater, container, savedInstanceState)) { listView }

  override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
    super.onViewCreated(view, savedInstanceState)
    moveMode.restoreState(savedInstanceState)
    val list = listView ?: return
    val adapter = reorderableAdapter ?: return
    dragController =
      PreferenceDragController(
          isMovable = { it is ItemRow },
          isDragDisabled = { moveMode.isActive },
          onDropped = { ordered, _ ->
            val current = EdgeMenus.items(prefs, edge, unassigned)
            val reordered =
              ordered.mapNotNull { (it as? ItemRow)?.index?.let { idx -> current.getOrNull(idx) } }
            if (reordered.size == current.size) {
              EdgeMenus.setItems(prefs, edge, reordered)
              rebuild()
            }
          },
        )
        .also { it.attach(list, adapter) }
  }

  override fun onSaveInstanceState(outState: Bundle) {
    super.onSaveInstanceState(outState)
    moveMode.saveState(outState)
  }

  override fun getTitle(): CharSequence =
    getText(
      if (edge == MenuEdge.LEFT) R.string.title_pref_edge_menu_left
      else R.string.title_pref_edge_menu_right
    )

  override fun build(screen: PreferenceGroup) {
    val context = requireContext()
    val items = EdgeMenus.items(prefs, edge, unassigned)
    // Closes the gap left by a command changed to none.
    EdgeMenus.setItems(prefs, edge, items)
    val switchKey = EdgeMenus.switchKey(edge)
    // Which way the menu goes can only be changed while the edge is a menu.
    lateinit var horizontalSwitch: Preference
    screen.switch(
      getString(
        if (edge == MenuEdge.LEFT) R.string.title_pref_edge_menu_left_switch
        else R.string.title_pref_edge_menu_right_switch
      ),
      prefs.getBoolean(switchKey, false),
    ) {
      prefs.edit { putBoolean(switchKey, it) }
      horizontalSwitch.isEnabled = it
    }
    val horizontalKey = EdgeMenus.horizontalKey(edge)
    horizontalSwitch =
      screen.switch(
        getString(R.string.title_pref_edge_menu_horizontal),
        prefs.getBoolean(horizontalKey, false),
      ) {
        prefs.edit { putBoolean(horizontalKey, it) }
      }
    horizontalSwitch.isEnabled = prefs.getBoolean(switchKey, false)
    val category = screen.category(R.string.item_list_current)
    val names = Commands.labels(context, items)
    items.forEachIndexed { index, command ->
      category.addPreference(ItemRow(context, items, index, names[index] ?: command))
    }
    if (items.size < EdgeMenus.MAX_ITEMS) {
      screen.action(getString(R.string.edge_menu_add_command)) {
        pickCommand(items.size + 1, getString(R.string.edge_menu_add_command))
      }
    }
  }

  /** Opens the list of commands for [position], from 1, which saves the one chosen there. */
  private fun pickCommand(position: Int, title: CharSequence) {
    val preference =
      GestureListPreference(requireContext(), EdgeMenus.itemKey(edge, position), title, unassigned)
    GestureListPreference.showCommandList(this, preference)
  }

  private fun showActions(items: List<String>, index: Int, name: CharSequence) {
    val actions = ArrayList<Pair<Int, () -> Unit>>()
    actions += R.string.edge_menu_change_command to { pickCommand(index + 1, name) }
    if (index > 0) actions += R.string.action_move_up to { move(items, index, -1) }
    if (index < items.size - 1) actions += R.string.action_move_down to { move(items, index, 1) }
    if (items.size > 1) actions += R.string.action_move_position to { moveMode.start(index.toString(), name) }
    actions += R.string.quick_settings_remove to { remove(items, index, name) }
    choose(name, actions.map { getString(it.first) }) { actions[it].second() }
  }

  private fun moveToPosition(items: List<String>, fromIndex: Int, toIndex: Int) {
    if (fromIndex !in items.indices || toIndex !in items.indices || fromIndex == toIndex) {
      moveMode.finishMove()
      rebuild()
      return
    }
    val moved = items.toMutableList()
    val command = moved.removeAt(fromIndex)
    moved.add(toIndex, command)
    val movedName = Commands.labels(requireContext(), listOf(command)).firstOrNull() ?: command
    moveMode.finishMove()
    EdgeMenus.setItems(prefs, edge, moved)
    rebuild()
    val list = listView ?: return
    focusAfterLayout(
      list,
      findPreference(rowKey(toIndex)),
      getString(R.string.move_mode_moved, movedName, positionText(list, toIndex, moved.size)),
    )
  }

  private fun rowKey(index: Int) = "edge_row_$index"

  private fun move(items: List<String>, index: Int, offset: Int): Boolean {
    val target = index + offset
    if (index !in items.indices || target !in items.indices) {
      return false
    }
    val moved = items.toMutableList()
    moved.add(target, moved.removeAt(index))
    EdgeMenus.setItems(prefs, edge, moved)
    rebuild()
    listView?.let { announce(it, positionText(it, target, moved.size)) }
    return true
  }

  private fun remove(items: List<String>, index: Int, name: CharSequence): Boolean {
    if (index !in items.indices) {
      return false
    }
    if (moveMode.isActive) {
      moveMode.cancel(announceCancel = false)
    }
    EdgeMenus.setItems(prefs, edge, items.filterIndexed { i, _ -> i != index })
    rebuild()
    listView?.let { announce(it, getString(R.string.quick_settings_removed, name)) }
    return true
  }

  /** A command of the menu, at [index] of [items]. */
  private inner class ItemRow(
    context: Context,
    private val items: List<String>,
    val index: Int,
    private val name: CharSequence,
  ) : Preference(context) {
    init {
      key = rowKey(index)
      isPersistent = false
      isIconSpaceReserved = false
      widgetLayoutResource = R.layout.preference_widget_drag_handle
      title = name
      summary =
        when {
          !moveMode.isActive -> null
          moveMode.movingKey == index.toString() -> getString(R.string.move_mode_source_summary)
          else -> getString(R.string.move_mode_target_summary, moveMode.movingTitle, index + 1)
        }
      setOnPreferenceClickListener {
        if (moveMode.isActive) {
          val fromIndex = moveMode.movingKey?.toIntOrNull()
          if (fromIndex == index) {
            moveMode.cancel(announceCancel = true)
          } else if (fromIndex != null) {
            moveToPosition(items, fromIndex, index)
          }
        } else {
          showActions(items, index, name)
        }
        true
      }
    }

    @Suppress("DEPRECATION")
    override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfoCompat) {
      super.onInitializeAccessibilityNodeInfo(info)
      if (moveMode.isActive) {
        moveMode.applyRowState(
          listView ?: return,
          info,
          index.toString(),
          getString(R.string.move_mode_target_action, moveMode.movingTitle),
        )
      }
    }

    override fun onBindViewHolder(holder: PreferenceViewHolder) {
      super.onBindViewHolder(holder)
      // Rows are reused for other preferences, so every bind replaces all the actions.
      val row = holder.itemView
      dragController?.bindDragHandle(holder, visible = !moveMode.isActive && items.size > 1)
      if (moveMode.isActive) {
        clearReorderActions(row)
        return
      }
      val changeText = getString(R.string.edge_menu_change_command)
      ViewCompat.replaceAccessibilityAction(
        row,
        AccessibilityActionCompat(R.id.accessibility_custom_action_3, changeText),
        changeText,
      ) { _, _ ->
        pickCommand(index + 1, name)
        true
      }
      setMoveActions(row, index, items.size) { move(items, index, it) }
      setMoveModeAction(row, items.size > 1) { moveMode.start(index.toString(), name) }
      val removeText = getString(R.string.quick_settings_remove)
      ViewCompat.replaceAccessibilityAction(
        row,
        AccessibilityActionCompat(R.id.accessibility_custom_action_2, removeText),
        removeText,
      ) { _, _ ->
        remove(items, index, name)
      }
    }
  }

  companion object {
    /** The argument naming the edge, LEFT or RIGHT. */
    const val ARG_EDGE = "edge"
  }
}
