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

package com.google.android.accessibility.talkback.preference.assistant

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import com.google.android.accessibility.talkback.R
import com.google.android.accessibility.talkback.audio.AudioDeviceRouter
import com.google.android.accessibility.talkback.backup.SettingsBackup
import com.google.android.accessibility.talkback.commands.CommandMenus
import com.google.android.accessibility.talkback.commands.Commands
import com.google.android.accessibility.talkback.commands.MenuCommands
import com.google.android.accessibility.talkback.gesture.EdgeMenus
import com.google.android.accessibility.talkback.gesture.EdgeSwipeTracker.MenuEdge
import com.google.android.accessibility.talkback.karsaquicksettings.KarsaQuickSettingConfig
import com.google.android.accessibility.talkback.karsaquicksettings.KarsaQuickSettingId
import com.google.android.accessibility.talkback.karsaquicksettings.KarsaQuickSettingsItems
import com.google.android.accessibility.talkback.preference.ItemOrder
import com.google.android.accessibility.talkback.quicksettings.QuickControl
import com.google.android.accessibility.talkback.quicksettings.QuickControls
import com.google.android.accessibility.talkback.quicksettings.QuickItem
import com.google.android.accessibility.talkback.quicksettings.QuickSettingsItems
import com.google.android.accessibility.talkback.recognition.LiveRecognition
import com.google.android.accessibility.talkback.selector.AiActions
import com.google.android.accessibility.talkback.selector.ReadingControlCommands
import com.google.android.accessibility.talkback.selector.ReadingControlLists
import com.google.android.accessibility.talkback.selector.SelectorController
import com.google.android.accessibility.utils.FeatureSupport
import com.google.android.accessibility.utils.output.SpeechRateBoost

/**
 * Builds compact menu state context for Karsa Assistant and applies menu edits (add, remove, move,
 * reorder, organize with submenus, and custom menu/list management) with full Undo snapshots.
 */
internal object SettingsAssistantMenus {
  private const val MAX_CONTEXT_CHARS = 3_800
  private const val MAX_COMMANDS_IN_CONTEXT = 24
  private const val MENU_READING_CONTROLS = "reading_controls"
  private const val MENU_KARSA = "karsa_menu"
  private const val MENU_CUSTOM_PREFIX = "custom_menu"
  private const val MENU_CUSTOM_CONTROL_PREFIX = "custom_reading_control"
  private const val MENU_READING_LIST_PREFIX = "reading_control_list"
  private const val MENU_EDGE_LEFT = "edge_left"
  private const val MENU_EDGE_RIGHT = "edge_right"
  private const val MENU_KARSA_QS = "karsa_quick_settings"
  private const val MENU_SYSTEM_QS = "system_quick_settings"

  private val MENU_KEYWORDS =
    setOf(
      "menu",
      "karsa",
      "reading",
      "control",
      "controls",
      "kontrol",
      "baca",
      "membaca",
      "submenu",
      "edge",
      "tepi",
      "quick",
      "cepat",
      "setelan",
      "rapih",
      "rapikan",
      "rapi",
      "urut",
      "urutkan",
      "urutan",
      "susun",
      "atur",
      "organize",
      "reorder",
      "pindah",
      "pindahkan",
      "move",
      "add",
      "tambah",
      "tambahkan",
      "remove",
      "hapus",
      "daftar",
      "list",
      "tile",
      "ubin",
      "drag",
    )

  fun isMenuQuery(query: String): Boolean {
    val tokens = SettingsAssistantRetriever.tokenize(query)
    return tokens.any { it in MENU_KEYWORDS }
  }

  fun buildMenuContext(context: Context, prefs: SharedPreferences, query: String): String {
    val tokens = SettingsAssistantRetriever.expandTokens(SettingsAssistantRetriever.tokenize(query))
    val wantReading =
      tokens.any { it in setOf("reading", "control", "controls", "kontrol", "baca", "membaca", "daftar", "list") }
    val wantKarsa =
      tokens.any { it in setOf("menu", "karsa", "submenu", "custom", "khusus") }
    val wantEdge = tokens.any { it in setOf("edge", "tepi", "left", "right", "kiri", "kanan") }
    val wantQs = tokens.any { it in setOf("quick", "cepat", "tile", "ubin", "system", "sistem") }
    val showAll = !wantReading && !wantKarsa && !wantEdge && !wantQs

    val sb = StringBuilder()
    var remaining = MAX_CONTEXT_CHARS

    fun appendBlock(block: String) {
      if (block.isBlank() || remaining <= 120) return
      val chunk = block.take(remaining)
      sb.append(chunk).append('\n')
      remaining -= chunk.length + 1
    }

    if (wantReading || showAll) {
      appendBlock(formatReadingControls(context, prefs))
      appendBlock(formatReadingControlLists(context, prefs))
    }
    if (wantKarsa || showAll) {
      appendBlock(formatKarsaAndCustomMenus(context, prefs))
    }
    if (wantEdge) {
      appendBlock(formatEdgeMenu(context, prefs, MenuEdge.LEFT, MENU_EDGE_LEFT))
      appendBlock(formatEdgeMenu(context, prefs, MenuEdge.RIGHT, MENU_EDGE_RIGHT))
    }
    if (wantQs || showAll) {
      appendBlock(formatKarsaQuickSettings(context, prefs))
      appendBlock(formatSystemQuickSettings(context, prefs))
    }
    if (wantKarsa || wantEdge || wantReading || showAll) {
      appendBlock(formatMatchedCommands(context, query))
    }
    return sb.toString().trimEnd()
  }

  fun applyOps(
    context: Context,
    prefs: SharedPreferences,
    ops: List<MenuOperation>,
    undoEntries: MutableList<UndoEntry>,
    applied: MutableList<AppliedChange>,
  ) {
    for (op in ops) {
      val menuTarget = op.menu.trim()
      val action = op.op.trim().lowercase()
      when {
        menuTarget == MENU_READING_CONTROLS ->
          applyReadingControls(context, prefs, action, op, undoEntries, applied)
        menuTarget == MENU_KARSA ->
          applyCommandMenu(context, prefs, CommandMenus.KARSA_MENU, context.getString(R.string.title_pref_category_context_menu), action, op, undoEntries, applied)
        menuTarget == MENU_CUSTOM_PREFIX && action == "create_menu" ->
          createCommandMenu(context, prefs, isControl = false, op, undoEntries, applied)
        menuTarget.startsWith("$MENU_CUSTOM_PREFIX:") -> {
          val spec = menuTarget.substringAfter(':')
          val found = findCommandMenu(prefs, spec, isControl = false)
          if (found != null) {
            applyCommandMenu(context, prefs, found.id, found.name, action, op, undoEntries, applied)
          }
        }
        menuTarget == MENU_CUSTOM_CONTROL_PREFIX && action == "create_menu" ->
          createCommandMenu(context, prefs, isControl = true, op, undoEntries, applied)
        menuTarget.startsWith("$MENU_CUSTOM_CONTROL_PREFIX:") -> {
          val spec = menuTarget.substringAfter(':')
          val found = findCommandMenu(prefs, spec, isControl = true)
          if (found != null) {
            applyCommandMenu(context, prefs, found.id, found.name, action, op, undoEntries, applied)
          }
        }
        menuTarget == MENU_READING_LIST_PREFIX && action == "create_menu" ->
          createReadingControlList(context, prefs, op, undoEntries, applied)
        menuTarget.startsWith("$MENU_READING_LIST_PREFIX:") -> {
          val spec = menuTarget.substringAfter(':')
          applyReadingControlList(context, prefs, spec, action, op, undoEntries, applied)
        }
        menuTarget == MENU_EDGE_LEFT ->
          applyEdgeMenu(context, prefs, MenuEdge.LEFT, MENU_EDGE_LEFT, action, op, undoEntries, applied)
        menuTarget == MENU_EDGE_RIGHT ->
          applyEdgeMenu(context, prefs, MenuEdge.RIGHT, MENU_EDGE_RIGHT, action, op, undoEntries, applied)
        menuTarget == MENU_KARSA_QS ->
          applyKarsaQuickSettings(context, prefs, action, op, undoEntries, applied)
        menuTarget == MENU_SYSTEM_QS ->
          applySystemQuickSettings(context, prefs, action, op, undoEntries, applied)
      }
    }
  }

  private fun formatReadingControls(context: Context, prefs: SharedPreferences): String {
    val catalog = readingControlCatalog(context, prefs)
    val defaults = catalog.map { it.first }
    val titles = catalog.toMap()
    val ordered = ItemOrder.ordered(prefs, ItemOrder.READING_CONTROLS_KEY, defaults)
    val active = ordered.filter { isReadingControlEnabled(context, prefs, it) }
    val inactive = ordered.filter { it !in active }
    val customControls = CommandMenus.controls(prefs)
    val sb = StringBuilder()
    sb.append("MENU ").append(MENU_READING_CONTROLS).append(" (")
      .append(context.getString(R.string.title_pref_category_selector_menu)).append(")\n")
    sb.append("  active: ")
      .append(active.mapIndexed { idx, k -> "${idx + 1}.$k:${titles[k] ?: k}" }.joinToString(", "))
      .append('\n')
    sb.append("  available: ")
      .append(inactive.take(35).joinToString(", ") { k -> "$k:${titles[k] ?: k}" })
    if (customControls.isNotEmpty()) {
      sb.append("\n  custom_reading_controls: ")
        .append(customControls.joinToString(", ") { "${it.id}:${it.name}[${it.items.size}]" })
    }
    return sb.toString()
  }

  private fun formatReadingControlLists(context: Context, prefs: SharedPreferences): String {
    val lists = ReadingControlLists.read(prefs)
    if (lists.isEmpty()) return ""
    val titles = ReadingControlCommands.titles(context)
    return buildString {
      append("MENU ").append(MENU_READING_LIST_PREFIX).append(":<id>:\n")
      for (list in lists) {
        val controls = ReadingControlLists.controls(context, prefs, list.id).orEmpty()
        append("  ").append(list.id).append(" \"").append(list.name).append("\": ")
          .append(controls.mapIndexed { i, k -> "${i + 1}.$k:${titles[k] ?: k}" }.joinToString(", "))
          .append('\n')
      }
    }.trimEnd()
  }

  private fun formatKarsaAndCustomMenus(context: Context, prefs: SharedPreferences): String {
    val sb = StringBuilder()
    val karsa = CommandMenus.items(context, prefs, CommandMenus.KARSA_MENU)
    sb.append("MENU ").append(MENU_KARSA).append(" (")
      .append(context.getString(R.string.title_pref_category_context_menu)).append("):\n")
    sb.append("  items: ").append(formatNodes(context, karsa)).append('\n')
    val customs = CommandMenus.custom(prefs)
    if (customs.isNotEmpty()) {
      sb.append("CUSTOM MENUS (").append(MENU_CUSTOM_PREFIX).append(":<id>):\n")
      for (menu in customs) {
        sb.append("  ").append(menu.id).append(" \"").append(menu.name).append("\": ")
          .append(formatNodes(context, menu.items)).append('\n')
      }
    }
    return sb.toString().trimEnd()
  }

  private fun formatNodes(context: Context, nodes: List<CommandMenus.Node>): String {
    val cmdValues = CommandMenus.commandsIn(nodes).toList()
    val labelMap =
      if (cmdValues.isEmpty()) emptyMap()
      else cmdValues.zip(Commands.labels(context, cmdValues)).toMap()
    fun render(list: List<CommandMenus.Node>): String =
      list.mapIndexed { idx, node ->
        when (node) {
          is CommandMenus.Command -> "${idx + 1}.${node.value}:${labelMap[node.value] ?: node.value}"
          is CommandMenus.Submenu -> "${idx + 1}.[submenu ${node.id}:\"${node.name}\" {${render(node.children)}}]"
        }
      }.joinToString(", ")
    return render(nodes)
  }

  private fun formatEdgeMenu(
    context: Context,
    prefs: SharedPreferences,
    edge: MenuEdge,
    id: String,
  ): String {
    val unassigned = context.getString(R.string.shortcut_value_unassigned)
    val items = EdgeMenus.items(prefs, edge, unassigned)
    val labels = if (items.isEmpty()) emptyList() else Commands.labels(context, items)
    return "MENU $id: " +
      items.mapIndexed { i, v -> "${i + 1}.$v:${labels.getOrNull(i) ?: v}" }.joinToString(", ")
  }

  private fun formatKarsaQuickSettings(context: Context, prefs: SharedPreferences): String {
    val config = KarsaQuickSettingsItems.loadConfig(context, prefs)
    val active =
      config.filter { it.enabled }.mapIndexed { i, c ->
        "${i + 1}.${c.id.name}:${KarsaQuickSettingsItems.title(context, c.id)}"
      }
    val inactive =
      config.filterNot { it.enabled }.take(25).map { c ->
        "${c.id.name}:${KarsaQuickSettingsItems.title(context, c.id)}"
      }
    return "MENU $MENU_KARSA_QS:\n  active: ${active.joinToString(", ")}\n  available: ${inactive.joinToString(", ")}"
  }

  private fun formatSystemQuickSettings(context: Context, prefs: SharedPreferences): String {
    val controls = QuickControls(context)
    val saved = QuickSettingsItems.saved(prefs)
    val current =
      saved.mapIndexed { i, item ->
        val label =
          when (item) {
            is QuickItem.Control -> context.getString(item.control.title)
            is QuickItem.Tile -> item.component.shortClassName
            is QuickItem.SystemTile -> item.label
          }
        "${i + 1}.${item.id}:$label"
      }
    val available =
      QuickControl.entries
        .filter { c -> controls.isAvailable(c) && saved.none { it is QuickItem.Control && it.control == c } }
        .take(25)
        .map { "${it.name}:${context.getString(it.title)}" }
    return "MENU $MENU_SYSTEM_QS:\n  active: ${current.joinToString(", ")}\n  available: ${available.joinToString(", ")}"
  }

  private fun formatMatchedCommands(context: Context, query: String): String {
    val all = Commands.categories(context).flatMap { it.commands }.distinctBy { it.value }
    if (all.isEmpty()) return ""
    val qTokens = SettingsAssistantRetriever.expandTokens(SettingsAssistantRetriever.tokenize(query))
    val docs = all.map { SettingsAssistantRetriever.tokenize("${it.label} ${it.value.replace('_', ' ')}") }
    val ranked = SettingsAssistantRetriever.bm25Rank(docs, qTokens, MAX_COMMANDS_IN_CONTEXT)
    val picked =
      if (ranked.isNotEmpty()) ranked.map { all[it] }
      else all.take(MAX_COMMANDS_IN_CONTEXT)
    return "AVAILABLE COMMANDS (value:label): " + picked.joinToString(", ") { "${it.value}:${it.label}" }
  }

  private fun readingControlCatalog(context: Context, prefs: SharedPreferences): List<Pair<String, String>> {
    val titles = ReadingControlCommands.titles(context)
    val list = ArrayList<Pair<String, String>>()
    for (key in SelectorController.defaultOrderKeys(context)) {
      if (!isReadingControlSupported(context, key)) continue
      list += key to (titles[key] ?: key)
    }
    for (custom in CommandMenus.controls(prefs)) {
      list += custom.id to custom.name
    }
    return list
  }

  private fun isReadingControlSupported(context: Context, key: String): Boolean {
    if (key == context.getString(R.string.pref_selector_audio_output_key) && !AudioDeviceRouter.isSupported(context)) {
      return false
    }
    if (key == context.getString(R.string.pref_selector_rate_boost_key) && !SpeechRateBoost.isDeviceSupported(context)) {
      return false
    }
    if (
      key == context.getString(R.string.pref_selector_live_recognition_key) &&
        (!LiveRecognition.isSupported(context) || !FeatureSupport.doesServiceHandleDoubleTap())
    ) {
      return false
    }
    if (!FeatureSupport.doesServiceHandleDoubleTap()) {
      if (
        key == context.getString(R.string.pref_selector_text_entities_key) ||
          key == context.getString(R.string.pref_selector_clipboard_history_key) ||
          key == context.getString(R.string.pref_selector_word_suggestions_key) ||
          key == context.getString(R.string.pref_selector_ai_actions_key)
      ) {
        return false
      }
    }
    if (key == context.getString(R.string.pref_selector_ai_actions_key) && AiActions.all(context).isEmpty()) {
      return false
    }
    return true
  }

  private fun isReadingControlEnabled(context: Context, prefs: SharedPreferences, key: String): Boolean =
    ReadingControlCommands.isControlEnabled(context, prefs, key)

  private fun applyReadingControls(
    context: Context,
    prefs: SharedPreferences,
    action: String,
    op: MenuOperation,
    undoEntries: MutableList<UndoEntry>,
    applied: MutableList<AppliedChange>,
  ) {
    val catalog = readingControlCatalog(context, prefs)
    val defaults = catalog.map { it.first }
    val titles = catalog.toMap()
    val menuName = context.getString(R.string.title_pref_category_selector_menu)
    val fullOrder = ItemOrder.ordered(prefs, ItemOrder.READING_CONTROLS_KEY, defaults).toMutableList()
    val active = fullOrder.filter { isReadingControlEnabled(context, prefs, it) }.toMutableList()

    fun commitReadingOrder(changedKeys: List<String>) {
      SettingsAssistantApplier.recordUndo(undoEntries, SettingsBackup.DEFAULT_PREFS, prefs, ItemOrder.READING_CONTROLS_KEY)
      for (k in changedKeys) {
        SettingsAssistantApplier.recordUndo(undoEntries, SettingsBackup.DEFAULT_PREFS, prefs, k)
      }
      val updated = active + fullOrder.filter { it !in active }
      ItemOrder.save(prefs, ItemOrder.READING_CONTROLS_KEY, updated)
    }

    when (action) {
      "add" -> {
        val key = resolveItemKey(op.item, catalog) ?: return
        val wasActive = key in active
        active.remove(key)
        val pos = clampedInsertIndex(op.position, active.size)
        active.add(pos, key)
        commitReadingOrder(listOf(key))
        prefs.edit { putBoolean(key, true) }
        val label = titles[key] ?: key
        val msg =
          if (wasActive) context.getString(R.string.settings_assistant_menu_moved, label, menuName)
          else context.getString(R.string.settings_assistant_menu_added, label, menuName)
        applied += AppliedChange(MENU_READING_CONTROLS, menuName, msg)
      }
      "remove" -> {
        val key = resolveItemKey(op.item, catalog) ?: return
        if (!active.remove(key)) return
        commitReadingOrder(listOf(key))
        prefs.edit { putBoolean(key, false) }
        applied +=
          AppliedChange(
            MENU_READING_CONTROLS,
            menuName,
            context.getString(R.string.settings_assistant_menu_removed, titles[key] ?: key, menuName),
          )
      }
      "move" -> {
        val key = resolveItemKey(op.item, catalog) ?: return
        val removed = active.remove(key)
        val pos = clampedInsertIndex(op.position, active.size)
        active.add(pos, key)
        commitReadingOrder(if (removed) emptyList() else listOf(key))
        if (!removed) prefs.edit { putBoolean(key, true) }
        applied +=
          AppliedChange(
            MENU_READING_CONTROLS,
            menuName,
            context.getString(R.string.settings_assistant_menu_moved, titles[key] ?: key, menuName),
          )
      }
      "set_order" -> {
        val requested = op.items.mapNotNull { resolveItemKey(it, catalog) }.distinct()
        if (requested.isEmpty()) return
        val newlyEnabled = requested.filter { it !in active }
        val remaining = active.filter { it !in requested }
        active.clear()
        active.addAll(requested)
        active.addAll(remaining)
        commitReadingOrder(newlyEnabled)
        if (newlyEnabled.isNotEmpty()) {
          prefs.edit { newlyEnabled.forEach { putBoolean(it, true) } }
        }
        applied +=
          AppliedChange(
            MENU_READING_CONTROLS,
            menuName,
            context.getString(R.string.settings_assistant_menu_organized, menuName),
          )
      }
    }
  }

  private fun applyCommandMenu(
    context: Context,
    prefs: SharedPreferences,
    menuId: String,
    menuTitle: String,
    action: String,
    op: MenuOperation,
    undoEntries: MutableList<UndoEntry>,
    applied: MutableList<AppliedChange>,
  ) {
    val isControl = CommandMenus.isControl(menuId)
    val isKarsa = menuId == CommandMenus.KARSA_MENU
    val commands = Commands.categories(context).flatMap { it.commands }.distinctBy { it.value }
    val commandCatalog = commands.map { it.value to it.label }

    fun snapshotMenu() {
      when {
        isKarsa -> {
          SettingsAssistantApplier.recordUndo(undoEntries, SettingsBackup.DEFAULT_PREFS, prefs, CommandMenus.TREE_KEY)
          SettingsAssistantApplier.recordUndo(undoEntries, SettingsBackup.DEFAULT_PREFS, prefs, ItemOrder.KARSA_MENU_KEY)
          for (row in MenuCommands.rows(context)) {
            if (row.showKey != 0) {
              SettingsAssistantApplier.recordUndo(
                undoEntries,
                SettingsBackup.DEFAULT_PREFS,
                prefs,
                context.getString(row.showKey),
              )
            }
          }
        }
        isControl -> {
          SettingsAssistantApplier.recordUndo(undoEntries, SettingsBackup.DEFAULT_PREFS, prefs, CommandMenus.CONTROLS_KEY)
          SettingsAssistantApplier.recordUndo(undoEntries, SettingsBackup.DEFAULT_PREFS, prefs, menuId)
        }
        else -> {
          SettingsAssistantApplier.recordUndo(undoEntries, SettingsBackup.DEFAULT_PREFS, prefs, CommandMenus.CUSTOM_KEY)
        }
      }
    }

    if (action == "reset" && isKarsa) {
      snapshotMenu()
      CommandMenus.resetKarsa(context, prefs)
      applied +=
        AppliedChange(
          MENU_KARSA,
          menuTitle,
          context.getString(R.string.settings_assistant_menu_reset, menuTitle),
        )
      return
    }
    if (action == "rename_menu" && !isKarsa) {
      val newName = op.name?.trim().orEmpty()
      if (newName.isEmpty()) return
      snapshotMenu()
      CommandMenus.rename(prefs, menuId, newName)
      applied +=
        AppliedChange(
          menuId,
          newName,
          context.getString(R.string.settings_assistant_menu_renamed, newName),
        )
      return
    }
    if (action == "delete_menu" && !isKarsa) {
      snapshotMenu()
      CommandMenus.delete(prefs, menuId)
      applied +=
        AppliedChange(
          menuId,
          menuTitle,
          context.getString(R.string.settings_assistant_menu_deleted, menuTitle),
        )
      return
    }

    val rootItems = CommandMenus.items(context, prefs, menuId)
    val targetSubId =
      if (isControl || op.submenu == null) null
      else findSubmenu(rootItems, op.submenu)?.id
    val place = CommandMenus.Place(menuId, targetSubId)

    when (action) {
      "add" -> {
        val cmdValue = resolveItemKey(op.item, commandCatalog) ?: return
        val cmdLabel = commandCatalog.firstOrNull { it.first == cmdValue }?.second ?: cmdValue
        val children = CommandMenus.children(context, prefs, place).toMutableList()
        val node = CommandMenus.Command(cmdValue)
        children.remove(node)
        children.add(clampedInsertIndex(op.position, children.size), node)
        snapshotMenu()
        CommandMenus.setChildren(context, prefs, place, children)
        applied +=
          AppliedChange(
            menuId,
            menuTitle,
            context.getString(R.string.settings_assistant_menu_added, cmdLabel, menuTitle),
          )
      }
      "remove" -> {
        val target = op.item ?: return
        val cmdValue = resolveItemKey(target, commandCatalog)
        snapshotMenu()
        val currentPlaceNodes = CommandMenus.children(context, prefs, place)
        val filtered =
          currentPlaceNodes.filterNot { node ->
            when (node) {
              is CommandMenus.Command -> node.value == cmdValue
              is CommandMenus.Submenu -> node.id == target || node.name.equals(target, ignoreCase = true)
            }
          }
        if (filtered.size != currentPlaceNodes.size) {
          CommandMenus.setChildren(context, prefs, place, filtered)
        } else if (cmdValue != null && op.submenu == null) {
          val updated = CommandMenus.withoutCommand(rootItems, cmdValue)
          CommandMenus.setChildren(context, prefs, CommandMenus.Place(menuId, null), updated)
        } else {
          return
        }
        val removedLabel = commandCatalog.firstOrNull { it.first == cmdValue }?.second ?: target
        applied +=
          AppliedChange(
            menuId,
            menuTitle,
            context.getString(R.string.settings_assistant_menu_removed, removedLabel, menuTitle),
          )
      }
      "move" -> {
        val target = op.item ?: return
        val cmdValue = resolveItemKey(target, commandCatalog)
        val fromSubId = if (isControl || op.fromSubmenu == null) targetSubId else findSubmenu(rootItems, op.fromSubmenu)?.id
        val fromPlace = CommandMenus.Place(menuId, fromSubId)
        val sourceList = CommandMenus.children(context, prefs, fromPlace).toMutableList()
        val idx =
          sourceList.indexOfFirst { node ->
            when (node) {
              is CommandMenus.Command -> node.value == cmdValue
              is CommandMenus.Submenu -> node.id == target || node.name.equals(target, ignoreCase = true)
            }
          }
        val movingNode =
          if (idx >= 0) sourceList.removeAt(idx)
          else if (cmdValue != null) CommandMenus.Command(cmdValue)
          else return
        snapshotMenu()
        if (fromPlace == place) {
          val pos = clampedInsertIndex(op.position, sourceList.size)
          sourceList.add(pos, movingNode)
          CommandMenus.setChildren(context, prefs, place, sourceList)
        } else {
          CommandMenus.setChildren(context, prefs, fromPlace, sourceList)
          val destList = CommandMenus.children(context, prefs, place).toMutableList()
          destList.remove(movingNode)
          val pos = clampedInsertIndex(op.position, destList.size)
          destList.add(pos, movingNode)
          CommandMenus.setChildren(context, prefs, place, destList)
        }
        val label =
          when (movingNode) {
            is CommandMenus.Command -> commandCatalog.firstOrNull { it.first == movingNode.value }?.second ?: movingNode.value
            is CommandMenus.Submenu -> movingNode.name
          }
        applied +=
          AppliedChange(
            menuId,
            menuTitle,
            context.getString(R.string.settings_assistant_menu_moved, label, menuTitle),
          )
      }
      "set_order" -> {
        val current = CommandMenus.children(context, prefs, place)
        if (current.isEmpty() && op.items.isEmpty()) return
        val ordered = ArrayList<CommandMenus.Node>()
        for (spec in op.items) {
          val cmdValue = resolveItemKey(spec, commandCatalog)
          val match =
            current.firstOrNull { node ->
              when (node) {
                is CommandMenus.Command -> node.value == cmdValue
                is CommandMenus.Submenu -> node.id == spec || node.name.equals(spec, ignoreCase = true)
              }
            }
              ?: cmdValue?.let { CommandMenus.Command(it) }
          if (match != null && match !in ordered) ordered += match
        }
        for (existing in current) {
          if (existing !in ordered) ordered += existing
        }
        snapshotMenu()
        CommandMenus.setChildren(context, prefs, place, ordered)
        applied +=
          AppliedChange(
            menuId,
            menuTitle,
            context.getString(R.string.settings_assistant_menu_organized, menuTitle),
          )
      }
      "add_submenu" -> {
        if (isControl) return
        val name = op.name?.trim().orEmpty()
        if (name.isEmpty()) return
        val children =
          op.items.mapNotNull { resolveItemKey(it, commandCatalog) }.distinct().map { CommandMenus.Command(it) }
        val existingList = CommandMenus.children(context, prefs, place).toMutableList()
        val submenu = CommandMenus.Submenu(CommandMenus.newId(), name, children)
        existingList.add(clampedInsertIndex(op.position, existingList.size), submenu)
        snapshotMenu()
        CommandMenus.setChildren(context, prefs, place, existingList)
        applied +=
          AppliedChange(
            menuId,
            menuTitle,
            context.getString(R.string.settings_assistant_menu_added, name, menuTitle),
          )
      }
      "rename_submenu" -> {
        if (isControl) return
        val sub = op.submenu?.let { findSubmenu(rootItems, it) } ?: return
        val newName = op.name?.trim().orEmpty()
        if (newName.isEmpty()) return
        snapshotMenu()
        CommandMenus.setChildren(
          context,
          prefs,
          CommandMenus.Place(menuId, null),
          renameSubmenu(rootItems, sub.id, newName),
        )
        applied +=
          AppliedChange(
            menuId,
            menuTitle,
            context.getString(R.string.settings_assistant_menu_renamed, newName),
          )
      }
      "remove_submenu" -> {
        if (isControl) return
        val target = op.submenu ?: op.item ?: return
        val sub = findSubmenu(rootItems, target) ?: return
        snapshotMenu()
        CommandMenus.setChildren(
          context,
          prefs,
          CommandMenus.Place(menuId, null),
          removeSubmenu(rootItems, sub.id),
        )
        applied +=
          AppliedChange(
            menuId,
            menuTitle,
            context.getString(R.string.settings_assistant_menu_removed, sub.name, menuTitle),
          )
      }
      "organize" -> {
        if (op.tree.isEmpty()) return
        val newTree = buildNodesFromTree(op.tree, commandCatalog, rootItems, allowSubmenus = !isControl)
        if (newTree.isEmpty()) return
        snapshotMenu()
        CommandMenus.setChildren(context, prefs, CommandMenus.Place(menuId, null), newTree)
        applied +=
          AppliedChange(
            menuId,
            menuTitle,
            context.getString(R.string.settings_assistant_menu_organized, menuTitle),
          )
      }
    }
  }

  private fun createCommandMenu(
    context: Context,
    prefs: SharedPreferences,
    isControl: Boolean,
    op: MenuOperation,
    undoEntries: MutableList<UndoEntry>,
    applied: MutableList<AppliedChange>,
  ) {
    val name = op.name?.trim().orEmpty()
    if (name.isEmpty()) return
    val commands = Commands.categories(context).flatMap { it.commands }.distinctBy { it.value }
    val catalog = commands.map { it.value to it.label }
    val nodes =
      if (!isControl && op.tree.isNotEmpty()) {
        buildNodesFromTree(op.tree, catalog, emptyList(), allowSubmenus = true)
      } else {
        op.items.mapNotNull { resolveItemKey(it, catalog) }.distinct().map { CommandMenus.Command(it) }
      }
    if (isControl) {
      SettingsAssistantApplier.recordUndo(undoEntries, SettingsBackup.DEFAULT_PREFS, prefs, CommandMenus.CONTROLS_KEY)
      val id = CommandMenus.newControlId()
      CommandMenus.writeControls(prefs, CommandMenus.controls(prefs) + CommandMenus.Menu(id, name, nodes))
      applied += AppliedChange(id, name, context.getString(R.string.settings_assistant_menu_created, name))
    } else {
      SettingsAssistantApplier.recordUndo(undoEntries, SettingsBackup.DEFAULT_PREFS, prefs, CommandMenus.CUSTOM_KEY)
      val id = CommandMenus.newId()
      CommandMenus.writeCustom(prefs, CommandMenus.custom(prefs) + CommandMenus.Menu(id, name, nodes))
      applied += AppliedChange(id, name, context.getString(R.string.settings_assistant_menu_created, name))
    }
  }

  private fun createReadingControlList(
    context: Context,
    prefs: SharedPreferences,
    op: MenuOperation,
    undoEntries: MutableList<UndoEntry>,
    applied: MutableList<AppliedChange>,
  ) {
    val name = op.name?.trim().orEmpty()
    if (name.isEmpty()) return
    val all = ReadingControlLists.read(prefs)
    if (all.any { it.name.equals(name, ignoreCase = true) }) return
    val catalog = readingControlCatalog(context, prefs).filterNot { CommandMenus.isControl(it.first) }
    val controls = op.items.mapNotNull { resolveItemKey(it, catalog) }.distinct()
    SettingsAssistantApplier.recordUndo(undoEntries, SettingsBackup.DEFAULT_PREFS, prefs, ReadingControlLists.KEY)
    val id = ReadingControlLists.newId()
    ReadingControlLists.write(prefs, all + ReadingControlLists.ControlList(id, name, controls, ordered = true))
    applied += AppliedChange(id, name, context.getString(R.string.settings_assistant_menu_created, name))
  }

  private fun applyReadingControlList(
    context: Context,
    prefs: SharedPreferences,
    spec: String,
    action: String,
    op: MenuOperation,
    undoEntries: MutableList<UndoEntry>,
    applied: MutableList<AppliedChange>,
  ) {
    val all = ReadingControlLists.read(prefs)
    val existing =
      all.firstOrNull { it.id == spec } ?: all.firstOrNull { it.name.equals(spec, ignoreCase = true) } ?: return
    val catalog = readingControlCatalog(context, prefs).filterNot { CommandMenus.isControl(it.first) }
    val titles = catalog.toMap()

    SettingsAssistantApplier.recordUndo(undoEntries, SettingsBackup.DEFAULT_PREFS, prefs, ReadingControlLists.KEY)

    when (action) {
      "rename_menu" -> {
        val newName = op.name?.trim().orEmpty()
        if (newName.isEmpty() || all.any { it.id != existing.id && it.name.equals(newName, ignoreCase = true) }) {
          return
        }
        ReadingControlLists.write(prefs, all.map { if (it.id == existing.id) it.copy(name = newName) else it })
        applied += AppliedChange(existing.id, newName, context.getString(R.string.settings_assistant_menu_renamed, newName))
      }
      "delete_menu" -> {
        SettingsAssistantApplier.recordUndo(undoEntries, SettingsBackup.DEFAULT_PREFS, prefs, ReadingControlLists.IN_USE_KEY)
        ReadingControlLists.write(prefs, all.filterNot { it.id == existing.id })
        if (ReadingControlLists.inUse(prefs)?.id == existing.id) {
          ReadingControlLists.setInUse(prefs, "")
        }
        applied += AppliedChange(existing.id, existing.name, context.getString(R.string.settings_assistant_menu_deleted, existing.name))
      }
      "add" -> {
        val key = resolveItemKey(op.item, catalog) ?: return
        val controls = ReadingControlLists.controls(context, prefs, existing.id).orEmpty().toMutableList()
        controls.remove(key)
        controls.add(clampedInsertIndex(op.position, controls.size), key)
        ReadingControlLists.write(
          prefs,
          all.map { if (it.id == existing.id) it.copy(controls = controls, ordered = true) else it },
        )
        applied +=
          AppliedChange(
            existing.id,
            existing.name,
            context.getString(R.string.settings_assistant_menu_added, titles[key] ?: key, existing.name),
          )
      }
      "remove" -> {
        val key = resolveItemKey(op.item, catalog) ?: return
        val controls = ReadingControlLists.controls(context, prefs, existing.id).orEmpty().toMutableList()
        if (!controls.remove(key)) return
        ReadingControlLists.write(
          prefs,
          all.map { if (it.id == existing.id) it.copy(controls = controls, ordered = true) else it },
        )
        applied +=
          AppliedChange(
            existing.id,
            existing.name,
            context.getString(R.string.settings_assistant_menu_removed, titles[key] ?: key, existing.name),
          )
      }
      "move" -> {
        val key = resolveItemKey(op.item, catalog) ?: return
        val controls = ReadingControlLists.controls(context, prefs, existing.id).orEmpty().toMutableList()
        controls.remove(key)
        controls.add(clampedInsertIndex(op.position, controls.size), key)
        ReadingControlLists.write(
          prefs,
          all.map { if (it.id == existing.id) it.copy(controls = controls, ordered = true) else it },
        )
        applied +=
          AppliedChange(
            existing.id,
            existing.name,
            context.getString(R.string.settings_assistant_menu_moved, titles[key] ?: key, existing.name),
          )
      }
      "set_order" -> {
        val current = ReadingControlLists.controls(context, prefs, existing.id).orEmpty()
        val requested = op.items.mapNotNull { resolveItemKey(it, catalog) }.distinct()
        if (requested.isEmpty()) return
        val updated = requested + current.filter { it !in requested }
        ReadingControlLists.write(
          prefs,
          all.map { if (it.id == existing.id) it.copy(controls = updated, ordered = true) else it },
        )
        applied +=
          AppliedChange(
            existing.id,
            existing.name,
            context.getString(R.string.settings_assistant_menu_organized, existing.name),
          )
      }
    }
  }

  private fun applyEdgeMenu(
    context: Context,
    prefs: SharedPreferences,
    edge: MenuEdge,
    menuId: String,
    action: String,
    op: MenuOperation,
    undoEntries: MutableList<UndoEntry>,
    applied: MutableList<AppliedChange>,
  ) {
    val menuTitle =
      context.getString(
        if (edge == MenuEdge.LEFT) R.string.title_pref_edge_menu_left
        else R.string.title_pref_edge_menu_right
      )
    val unassigned = context.getString(R.string.shortcut_value_unassigned)
    val items = EdgeMenus.items(prefs, edge, unassigned).toMutableList()
    val commands = Commands.categories(context).flatMap { it.commands }.distinctBy { it.value }
    val catalog = commands.map { it.value to it.label }

    fun snapshotEdge() {
      for (pos in 1..EdgeMenus.MAX_ITEMS) {
        SettingsAssistantApplier.recordUndo(
          undoEntries,
          SettingsBackup.DEFAULT_PREFS,
          prefs,
          EdgeMenus.itemKey(edge, pos),
        )
      }
    }

    when (action) {
      "add" -> {
        if (items.size >= EdgeMenus.MAX_ITEMS) return
        val cmd = resolveItemKey(op.item, catalog) ?: return
        items.add(clampedInsertIndex(op.position, items.size), cmd)
        snapshotEdge()
        EdgeMenus.setItems(prefs, edge, items.take(EdgeMenus.MAX_ITEMS))
        val label = catalog.firstOrNull { it.first == cmd }?.second ?: cmd
        applied += AppliedChange(menuId, menuTitle, context.getString(R.string.settings_assistant_menu_added, label, menuTitle))
      }
      "remove" -> {
        val cmd = resolveItemKey(op.item, catalog) ?: return
        val idx = items.indexOf(cmd)
        if (idx < 0) return
        items.removeAt(idx)
        snapshotEdge()
        EdgeMenus.setItems(prefs, edge, items)
        val label = catalog.firstOrNull { it.first == cmd }?.second ?: cmd
        applied += AppliedChange(menuId, menuTitle, context.getString(R.string.settings_assistant_menu_removed, label, menuTitle))
      }
      "move" -> {
        val cmd = resolveItemKey(op.item, catalog) ?: return
        val idx = items.indexOf(cmd)
        if (idx < 0) return
        items.removeAt(idx)
        items.add(clampedInsertIndex(op.position, items.size), cmd)
        snapshotEdge()
        EdgeMenus.setItems(prefs, edge, items)
        val label = catalog.firstOrNull { it.first == cmd }?.second ?: cmd
        applied += AppliedChange(menuId, menuTitle, context.getString(R.string.settings_assistant_menu_moved, label, menuTitle))
      }
      "set_order" -> {
        val requested = op.items.mapNotNull { resolveItemKey(it, catalog) }.distinct()
        if (requested.isEmpty()) return
        val updated = (requested + items.filter { it !in requested }).take(EdgeMenus.MAX_ITEMS)
        snapshotEdge()
        EdgeMenus.setItems(prefs, edge, updated)
        applied += AppliedChange(menuId, menuTitle, context.getString(R.string.settings_assistant_menu_organized, menuTitle))
      }
    }
  }

  private fun applyKarsaQuickSettings(
    context: Context,
    prefs: SharedPreferences,
    action: String,
    op: MenuOperation,
    undoEntries: MutableList<UndoEntry>,
    applied: MutableList<AppliedChange>,
  ) {
    val menuTitle = context.getString(R.string.title_pref_karsa_quick_settings)
    if (action == "reset") {
      SettingsAssistantApplier.recordUndo(
        undoEntries,
        SettingsBackup.DEFAULT_PREFS,
        prefs,
        KarsaQuickSettingsItems.PREF_CONFIG_KEY,
      )
      KarsaQuickSettingsItems.resetConfig(prefs)
      applied += AppliedChange(MENU_KARSA_QS, menuTitle, context.getString(R.string.settings_assistant_menu_reset, menuTitle))
      return
    }
    val config = KarsaQuickSettingsItems.loadConfig(context, prefs).toMutableList()
    val catalog = KarsaQuickSettingId.entries.map { it.name to KarsaQuickSettingsItems.title(context, it) }

    fun saveQs() {
      SettingsAssistantApplier.recordUndo(
        undoEntries,
        SettingsBackup.DEFAULT_PREFS,
        prefs,
        KarsaQuickSettingsItems.PREF_CONFIG_KEY,
      )
      KarsaQuickSettingsItems.saveConfig(prefs, config)
    }

    when (action) {
      "add" -> {
        val idName = resolveItemKey(op.item, catalog) ?: return
        val id = KarsaQuickSettingId.valueOf(idName)
        val idx = config.indexOfFirst { it.id == id }
        if (idx < 0) return
        val entry = config.removeAt(idx).copy(enabled = true)
        val pos = clampedInsertIndex(op.position, config.size)
        config.add(pos, entry)
        saveQs()
        applied +=
          AppliedChange(
            MENU_KARSA_QS,
            menuTitle,
            context.getString(
              R.string.settings_assistant_menu_added,
              KarsaQuickSettingsItems.title(context, id),
              menuTitle,
            ),
          )
      }
      "remove" -> {
        val idName = resolveItemKey(op.item, catalog) ?: return
        val id = KarsaQuickSettingId.valueOf(idName)
        val idx = config.indexOfFirst { it.id == id }
        if (idx < 0) return
        config[idx] = config[idx].copy(enabled = false)
        saveQs()
        applied +=
          AppliedChange(
            MENU_KARSA_QS,
            menuTitle,
            context.getString(
              R.string.settings_assistant_menu_removed,
              KarsaQuickSettingsItems.title(context, id),
              menuTitle,
            ),
          )
      }
      "move" -> {
        val idName = resolveItemKey(op.item, catalog) ?: return
        val id = KarsaQuickSettingId.valueOf(idName)
        val idx = config.indexOfFirst { it.id == id }
        if (idx < 0) return
        val entry = config.removeAt(idx).copy(enabled = true)
        val pos = clampedInsertIndex(op.position, config.size)
        config.add(pos, entry)
        saveQs()
        applied +=
          AppliedChange(
            MENU_KARSA_QS,
            menuTitle,
            context.getString(
              R.string.settings_assistant_menu_moved,
              KarsaQuickSettingsItems.title(context, id),
              menuTitle,
            ),
          )
      }
      "set_order" -> {
        val requestedIds =
          op.items.mapNotNull { resolveItemKey(it, catalog)?.let(KarsaQuickSettingId::valueOf) }.distinct()
        if (requestedIds.isEmpty()) return
        val byId = config.associateBy { it.id }
        val updated = ArrayList<KarsaQuickSettingConfig>(config.size)
        for (id in requestedIds) {
          byId[id]?.let { updated += it.copy(enabled = true) }
        }
        for (entry in config) {
          if (entry.id !in requestedIds) updated += entry
        }
        config.clear()
        config.addAll(updated)
        saveQs()
        applied += AppliedChange(MENU_KARSA_QS, menuTitle, context.getString(R.string.settings_assistant_menu_organized, menuTitle))
      }
    }
  }

  private fun applySystemQuickSettings(
    context: Context,
    prefs: SharedPreferences,
    action: String,
    op: MenuOperation,
    undoEntries: MutableList<UndoEntry>,
    applied: MutableList<AppliedChange>,
  ) {
    val menuTitle = context.getString(R.string.title_pref_quick_settings_items)
    val controls = QuickControls(context)
    val saved = QuickSettingsItems.saved(prefs).toMutableList()
    val catalog =
      QuickControl.entries.filter { controls.isAvailable(it) }.map { it.name to context.getString(it.title) } +
        saved.filterNot { it is QuickItem.Control }.map {
          val label =
            when (it) {
              is QuickItem.Tile -> it.component.shortClassName
              is QuickItem.SystemTile -> it.label
              is QuickItem.Control -> context.getString(it.control.title)
            }
          it.id to label
        }

    fun resolveQuickItem(raw: String?): QuickItem? {
      val id = resolveItemKey(raw, catalog) ?: return null
      return saved.firstOrNull { it.id == id } ?: QuickItem.parse(id)
    }

    fun titleOf(item: QuickItem): String =
      when (item) {
        is QuickItem.Control -> context.getString(item.control.title)
        is QuickItem.Tile -> item.component.shortClassName
        is QuickItem.SystemTile -> item.label
      }

    fun saveSystemQs() {
      SettingsAssistantApplier.recordUndo(
        undoEntries,
        SettingsBackup.DEFAULT_PREFS,
        prefs,
        QuickSettingsItems.PREF_ITEMS,
      )
      QuickSettingsItems.save(prefs, saved)
    }

    when (action) {
      "add" -> {
        val item = resolveQuickItem(op.item) ?: return
        saved.remove(item)
        saved.add(clampedInsertIndex(op.position, saved.size), item)
        saveSystemQs()
        applied += AppliedChange(MENU_SYSTEM_QS, menuTitle, context.getString(R.string.settings_assistant_menu_added, titleOf(item), menuTitle))
      }
      "remove" -> {
        val item = resolveQuickItem(op.item) ?: return
        if (!saved.remove(item)) return
        saveSystemQs()
        applied += AppliedChange(MENU_SYSTEM_QS, menuTitle, context.getString(R.string.settings_assistant_menu_removed, titleOf(item), menuTitle))
      }
      "move" -> {
        val item = resolveQuickItem(op.item) ?: return
        saved.remove(item)
        saved.add(clampedInsertIndex(op.position, saved.size), item)
        saveSystemQs()
        applied += AppliedChange(MENU_SYSTEM_QS, menuTitle, context.getString(R.string.settings_assistant_menu_moved, titleOf(item), menuTitle))
      }
      "set_order" -> {
        val requested = op.items.mapNotNull { resolveQuickItem(it) }.distinct()
        if (requested.isEmpty()) return
        val updated = requested + saved.filter { it !in requested }
        saved.clear()
        saved.addAll(updated)
        saveSystemQs()
        applied += AppliedChange(MENU_SYSTEM_QS, menuTitle, context.getString(R.string.settings_assistant_menu_organized, menuTitle))
      }
    }
  }

  private fun findCommandMenu(prefs: SharedPreferences, spec: String, isControl: Boolean): CommandMenus.Menu? {
    val list = if (isControl) CommandMenus.controls(prefs) else CommandMenus.custom(prefs)
    return list.firstOrNull { it.id == spec } ?: list.firstOrNull { it.name.equals(spec, ignoreCase = true) }
  }

  private fun findSubmenu(nodes: List<CommandMenus.Node>, spec: String): CommandMenus.Submenu? {
    for (node in nodes) {
      if (node !is CommandMenus.Submenu) continue
      if (node.id == spec || node.name.equals(spec, ignoreCase = true)) return node
      findSubmenu(node.children, spec)?.let { return it }
    }
    return null
  }

  private fun renameSubmenu(nodes: List<CommandMenus.Node>, id: String, newName: String): List<CommandMenus.Node> =
    nodes.map { node ->
      when {
        node !is CommandMenus.Submenu -> node
        node.id == id -> node.copy(name = newName)
        else -> node.copy(children = renameSubmenu(node.children, id, newName))
      }
    }

  private fun removeSubmenu(nodes: List<CommandMenus.Node>, id: String): List<CommandMenus.Node> =
    nodes.mapNotNull { node ->
      when {
        node !is CommandMenus.Submenu -> node
        node.id == id -> null
        else -> node.copy(children = removeSubmenu(node.children, id))
      }
    }

  private fun buildNodesFromTree(
    specs: List<MenuTreeSpec>,
    catalog: List<Pair<String, String>>,
    existing: List<CommandMenus.Node>,
    allowSubmenus: Boolean,
  ): List<CommandMenus.Node> {
    val result = ArrayList<CommandMenus.Node>()
    for (spec in specs) {
      when (spec) {
        is MenuTreeSpec.Item -> {
          resolveItemKey(spec.item, catalog)?.let { result += CommandMenus.Command(it) }
        }
        is MenuTreeSpec.Submenu -> {
          if (!allowSubmenus) continue
          val existingId = findSubmenu(existing, spec.name)?.id ?: CommandMenus.newId()
          val children = buildNodesFromTree(spec.items, catalog, existing, allowSubmenus = true)
          result += CommandMenus.Submenu(existingId, spec.name, children)
        }
      }
    }
    return result
  }

  private fun resolveItemKey(raw: String?, catalog: List<Pair<String, String>>): String? {
    val query = raw?.trim().orEmpty()
    if (query.isEmpty()) return null
    catalog.firstOrNull { it.first == query }?.let { return it.first }
    val lower = query.lowercase()
    val byKeyCi = catalog.filter { it.first.lowercase() == lower }
    if (byKeyCi.size == 1) return byKeyCi.first().first
    val byLabel = catalog.filter { it.second.trim().lowercase() == lower }
    if (byLabel.size == 1) return byLabel.first().first
    val byContains = catalog.filter { it.second.trim().lowercase().contains(lower) }
    if (byContains.size == 1) return byContains.first().first
    return null
  }

  private fun clampedInsertIndex(position: Int?, size: Int): Int =
    if (position == null) size else (position - 1).coerceIn(0, size)
}
