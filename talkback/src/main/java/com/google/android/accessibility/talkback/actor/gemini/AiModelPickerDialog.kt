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

package com.google.android.accessibility.talkback.actor.gemini

import android.content.Context
import android.util.TypedValue
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.BaseAdapter
import android.widget.CheckedTextView
import android.widget.ListView
import android.widget.TextView
import androidx.annotation.VisibleForTesting
import androidx.appcompat.app.AlertDialog
import com.google.android.accessibility.talkback.R
import com.google.android.accessibility.talkback.preference.PreferencesActivityUtils
import com.google.android.accessibility.talkback.preference.search.SettingsSearch
import com.google.android.material.dialog.MaterialAlertDialogBuilder

/**
 * Single-choice model picker dialog with an inline search bar pinned at the top, matching
 * [com.google.android.accessibility.talkback.commands.CommandPickerDialog].
 */
object AiModelPickerDialog {

  /** A selectable row in the model picker. */
  data class Option(
    val id: String,
    val label: CharSequence,
    val searchKeywords: List<CharSequence?> = emptyList(),
    val pinnedWhenEmpty: Boolean = false,
  )

  internal sealed class Row(val label: CharSequence) {
    class OptionRow(val option: Option, val selected: Boolean) : Row(option.label)

    class Empty(label: CharSequence) : Row(label)
  }

  /** Shows a searchable single-choice model picker dialog and invokes [onSelect] with the chosen option. */
  fun show(
    context: Context,
    title: CharSequence,
    options: List<Option>,
    selectedId: String?,
    onSelect: (Option) -> Unit,
  ): AlertDialog {
    val controller = Controller(context, options, selectedId)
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
      if (announceResults) {
        val count = rows.count { it is Row.OptionRow }
        PreferencesActivityUtils.announceText(
          if (count == 0) context.getString(R.string.keyboard_shortcuts_no_results)
          else context.resources.getQuantityString(R.plurals.ai_models_search_results, count, count),
          context,
        )
      }
    }

    val bar =
      SettingsSearch.wrapWithSearchBar(
        context = context,
        listView = listView,
        hintRes = R.string.ai_models_search_hint,
        initialQuery = "",
        listener = { newQuery, announce ->
          controller.setQuery(newQuery)
          render(announceResults = announce && SettingsSearch.words(newQuery).isNotEmpty())
        },
        wrapContentList = true,
      )

    listView.setOnItemClickListener { _, _, position, _ ->
      val row = adapter.getItem(position)
      if (row is Row.OptionRow) {
        dialog.dismiss()
        onSelect(row.option)
      }
    }

    dialog =
      MaterialAlertDialogBuilder(context)
        .setTitle(title)
        .setView(bar.container)
        .setNegativeButton(android.R.string.cancel, null)
        .create()

    dialog.setOnShowListener {
      // Keep the search bar visible at the top when the soft keyboard shrinks the dialog.
      @Suppress("DEPRECATION")
      dialog.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
      render(announceResults = false)
    }
    dialog.setOnDismissListener { bar.destroy() }
    dialog.show()
    return dialog
  }

  /** Builds a display option for a [GeminiModel.Choice]. */
  fun choiceOption(choice: GeminiModel.Choice): Option {
    val label = if (choice.name == choice.id) choice.id else "${choice.name}, ${choice.id}"
    return Option(
      id = choice.id,
      label = label,
      searchKeywords = listOf(choice.name, choice.id),
    )
  }

  /** Pure filtering and row builder for [AiModelPickerDialog], separated for unit testing. */
  @VisibleForTesting
  internal class Controller(
    private val context: Context,
    private val options: List<Option>,
    private val selectedId: String?,
  ) {
    private var query: String = ""

    private val searchableOptions = options.filterNot { it.pinnedWhenEmpty }
    private val candidates =
      searchableOptions.map { option ->
        SettingsSearch.Candidate(
          name = option.label,
          keywords = option.searchKeywords,
        )
      }

    fun setQuery(newQuery: String) {
      query = newQuery
    }

    fun rows(): List<Row> {
      val words = SettingsSearch.words(query)
      if (words.isEmpty()) {
        return options.map { Row.OptionRow(it, selected = selectedId != null && it.id == selectedId) }
      }
      val matchedIndices = SettingsSearch.find(candidates, words)
      if (matchedIndices.isEmpty()) {
        return listOf(Row.Empty(context.getString(R.string.keyboard_shortcuts_no_results)))
      }
      return matchedIndices.map { index ->
        val option = searchableOptions[index]
        Row.OptionRow(option, selected = selectedId != null && option.id == selectedId)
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

    override fun getViewTypeCount(): Int = 2

    override fun getItemViewType(position: Int): Int =
      if (items[position] is Row.OptionRow) TYPE_OPTION else TYPE_EMPTY

    override fun isEnabled(position: Int): Boolean = items[position] is Row.OptionRow

    override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
      val row = items[position]
      if (row is Row.Empty) {
        val view =
          convertView ?: inflater.inflate(android.R.layout.simple_list_item_1, parent, false).apply {
            setPaddingRelative(horizontalPadding, verticalPadding, horizontalPadding, verticalPadding)
          }
        val text = view.findViewById<TextView>(android.R.id.text1)
        text.text = row.label
        text.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
        return view
      }
      val optionRow = row as Row.OptionRow
      val view =
        (convertView as? CheckedTextView)
          ?: (inflater.inflate(android.R.layout.simple_list_item_single_choice, parent, false) as CheckedTextView)
            .apply {
              setPaddingRelative(horizontalPadding, verticalPadding, horizontalPadding, verticalPadding)
            }
      view.text = optionRow.label
      view.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
      view.isChecked = optionRow.selected
      return view
    }

    private companion object {
      const val TYPE_OPTION = 0
      const val TYPE_EMPTY = 1
    }
  }
}
