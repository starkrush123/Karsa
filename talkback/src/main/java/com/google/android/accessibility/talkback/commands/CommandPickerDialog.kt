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

import android.content.Context
import android.content.DialogInterface
import android.util.TypedValue
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.BaseAdapter
import android.widget.ListView
import android.widget.TextView
import androidx.annotation.VisibleForTesting
import androidx.appcompat.app.AlertDialog
import com.google.android.accessibility.talkback.R
import com.google.android.accessibility.talkback.preference.PreferencesActivityUtils
import com.google.android.accessibility.talkback.preference.search.SettingsSearch
import com.google.android.material.dialog.MaterialAlertDialogBuilder

/**
 * Dialog that picks a command from [Commands.Category] groups with a search bar pinned at the top.
 * Shows categories while the search bar is empty, drills into a category in place, and filters all
 * commands across categories while searching.
 */
object CommandPickerDialog {

  internal sealed class Row(val title: CharSequence, val subtitle: CharSequence? = null) {
    class Unassigned(label: CharSequence) : Row(label)

    class CategoryRow(val category: Commands.Category, label: CharSequence) : Row(label)

    class CommandRow(val command: Commands.Command, subtitle: CharSequence? = null) :
      Row(command.label, subtitle)

    class Empty(label: CharSequence) : Row(label)
  }

  /** Shows the command picker dialog and passes the chosen command value to [onChoose]. */
  fun show(
    context: Context,
    title: CharSequence,
    categories: List<Commands.Category>,
    unassignedLabel: CharSequence? = null,
    onChoose: (String) -> Unit,
  ): AlertDialog {
    val controller = Controller(context, title, categories, unassignedLabel)
    val listView =
      ListView(context).apply {
        divider = null
        isFastScrollEnabled = false
      }
    val adapter = RowAdapter(context)
    listView.adapter = adapter

    lateinit var dialog: AlertDialog

    fun render(announceResults: Boolean) {
      val rows = controller.rows()
      adapter.submit(rows)
      listView.setSelection(0)
      dialog.setTitle(controller.currentTitle())
      dialog.getButton(DialogInterface.BUTTON_NEUTRAL)?.visibility =
        if (controller.canGoBack()) View.VISIBLE else View.GONE
      if (announceResults) {
        val count = rows.count { it is Row.CommandRow }
        PreferencesActivityUtils.announceText(
          if (count == 0) context.getString(R.string.keyboard_shortcuts_no_results)
          else context.resources.getQuantityString(R.plurals.commands_search_results, count, count),
          context,
        )
      }
    }

    val bar =
      SettingsSearch.wrapWithSearchBar(
        context = context,
        listView = listView,
        hintRes = R.string.commands_search_hint,
        initialQuery = "",
        listener = { newQuery, announce ->
          controller.setQuery(newQuery)
          render(announceResults = announce && SettingsSearch.words(newQuery).isNotEmpty())
        },
        wrapContentList = true,
      )

    listView.setOnItemClickListener { _, _, position, _ ->
      when (val row = adapter.getItem(position)) {
        is Row.Unassigned -> {
          dialog.dismiss()
          onChoose(context.getString(R.string.shortcut_value_unassigned))
        }
        is Row.CategoryRow -> {
          controller.openCategory(row.category)
          render(announceResults = false)
        }
        is Row.CommandRow -> {
          dialog.dismiss()
          onChoose(row.command.value)
        }
        is Row.Empty -> {}
      }
    }

    dialog =
      MaterialAlertDialogBuilder(context)
        .setTitle(title)
        .setView(bar.container)
        .setNeutralButton(R.string.shortcut_back, null)
        .setNegativeButton(android.R.string.cancel, null)
        .create()

    dialog.setOnShowListener {
      // Keep the search bar visible at the top when the soft keyboard shrinks the dialog.
      @Suppress("DEPRECATION")
      dialog.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
      val backButton = dialog.getButton(DialogInterface.BUTTON_NEUTRAL)
      backButton?.visibility = View.GONE
      backButton?.setOnClickListener {
        if (controller.goBack()) {
          render(announceResults = false)
        }
      }
      render(announceResults = false)
    }
    dialog.setOnKeyListener { _, keyCode, event ->
      if (keyCode == KeyEvent.KEYCODE_BACK && event.action == KeyEvent.ACTION_UP && controller.goBack()) {
        render(announceResults = false)
        true
      } else {
        false
      }
    }
    dialog.setOnDismissListener { bar.destroy() }
    dialog.show()
    return dialog
  }

  /** Pure state and row builder for [CommandPickerDialog], separated for unit testing. */
  @VisibleForTesting
  internal class Controller(
    private val context: Context,
    private val rootTitle: CharSequence,
    private val categories: List<Commands.Category>,
    private val unassignedLabel: CharSequence? = null,
  ) {
    private var selectedCategory: Commands.Category? = null
    private var query: String = ""

    fun setQuery(newQuery: String) {
      query = newQuery
    }

    fun openCategory(category: Commands.Category) {
      selectedCategory = category
    }

    fun canGoBack(): Boolean = SettingsSearch.words(query).isEmpty() && selectedCategory != null

    fun goBack(): Boolean {
      if (!canGoBack()) return false
      selectedCategory = null
      return true
    }

    fun currentTitle(): CharSequence =
      if (SettingsSearch.words(query).isEmpty() && selectedCategory != null) {
        context.getString(selectedCategory!!.titleRes)
      } else {
        rootTitle
      }

    fun rows(): List<Row> {
      val trimmed = query.trim()
      if (SettingsSearch.words(trimmed).isNotEmpty()) {
        val found = CommandSearch.find(categories, trimmed)
        if (found.isEmpty()) {
          return listOf(Row.Empty(context.getString(R.string.keyboard_shortcuts_no_results)))
        }
        return found.map { Row.CommandRow(it.command, context.getString(it.category.titleRes)) }
      }
      val category = selectedCategory
      if (category != null) {
        return category.commands.map { Row.CommandRow(it) }
      }
      return buildList {
        if (unassignedLabel != null) {
          add(Row.Unassigned(unassignedLabel))
        }
        for (item in categories) {
          add(Row.CategoryRow(item, context.getString(item.titleRes)))
        }
      }
    }
  }

  private class RowAdapter(private val context: Context) : BaseAdapter() {
    private var items: List<Row> = emptyList()
    private val inflater = LayoutInflater.from(context)
    private val horizontalPadding = (24 * context.resources.displayMetrics.density).toInt()
    private val verticalPadding = (12 * context.resources.displayMetrics.density).toInt()

    fun submit(rows: List<Row>) {
      items = rows
      notifyDataSetChanged()
    }

    override fun getCount(): Int = items.size

    override fun getItem(position: Int): Row = items[position]

    override fun getItemId(position: Int): Long = position.toLong()

    override fun isEnabled(position: Int): Boolean = items[position] !is Row.Empty

    override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
      val view =
        convertView ?: inflater.inflate(android.R.layout.simple_list_item_2, parent, false).apply {
          setPaddingRelative(horizontalPadding, verticalPadding, horizontalPadding, verticalPadding)
        }
      val row = items[position]
      val titleView = view.findViewById<TextView>(android.R.id.text1)
      val subtitleView = view.findViewById<TextView>(android.R.id.text2)
      titleView.text = row.title
      titleView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
      if (row.subtitle.isNullOrEmpty()) {
        subtitleView.visibility = View.GONE
      } else {
        subtitleView.text = row.subtitle
        subtitleView.visibility = View.VISIBLE
      }
      return view
    }
  }
}
