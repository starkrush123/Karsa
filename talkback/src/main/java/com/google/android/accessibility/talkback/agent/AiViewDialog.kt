package com.google.android.accessibility.talkback.agent

import android.app.AlertDialog
import android.content.Context
import android.content.SharedPreferences
import android.text.InputFilter
import android.view.View
import android.view.WindowManager
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.view.ViewCompat
import com.google.android.accessibility.talkback.R

internal class AiViewDialog(
  private val context: Context,
  private val prefs: SharedPreferences,
  private val store: LayoutStore,
  private val exit: () -> Unit,
  private val remember: (Int) -> Unit,
  private val generate: (String, AiLayout) -> Unit,
  private val activate: (Int, Boolean) -> Unit,
) {
  private var dialog: AlertDialog? = null
  private var child: AlertDialog? = null
  private lateinit var layout: AiLayout
  private lateinit var screen: AgentScreen
  private lateinit var content: LinearLayout
  private var lastId = -1
  private val expanded = mutableSetOf<String>()
  private var showAll = prefs.getBoolean("av_view_all", false)
  private var filter = ""
  private var editing = false
  private var visible = emptyList<LayoutItem>()
  private val views = mutableMapOf<Int, TextView>()

  fun close() {
    child?.dismiss()
    dialog?.dismiss()
    dialog = null
  }

  private fun AlertDialog.Builder.overlay(): AlertDialog = create().apply {
    window?.setType(WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY)
    window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
    show()
  }

  fun open(source: AgentScreen, initial: AiLayout, focusId: Int) {
    lastId = focusId
    screen = source
    layout = initial
    content = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
    val scroll = ScrollView(context).apply { addView(content) }
    dialog = AlertDialog.Builder(context)
      .setTitle(R.string.av_view)
      .setView(scroll)
      .setNegativeButton(R.string.av_original) { _, _ -> exit() }
      .setNeutralButton(R.string.av_options, null)
      .setOnCancelListener { exit() }
      .overlay()
    dialog?.getButton(AlertDialog.BUTTON_NEUTRAL)?.setOnClickListener { options() }
    render()
    if (prefs.getBoolean("av_view_vibrate", false)) {
      content.performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS)
    }
  }

  private fun text(id: Int, vararg args: Any) = context.getString(id, *args)

  private fun choose(title: String, options: List<Pair<Int, () -> Unit>>) {
    child = AlertDialog.Builder(context).setTitle(title)
      .setItems(options.map { text(it.first) }.toTypedArray()) { _, which -> options[which].second() }
      .setNegativeButton(android.R.string.cancel, null).overlay()
  }

  private fun input(title: Int, initial: String, done: (String) -> Unit) {
    val field = EditText(context).apply {
      filters = arrayOf(InputFilter.LengthFilter(512))
      setText(initial)
      selectAll()
    }
    child = AlertDialog.Builder(context).setTitle(title).setView(field)
      .setPositiveButton(android.R.string.ok) { _, _ -> done(field.text.toString().trim()) }
      .setNegativeButton(android.R.string.cancel, null).overlay()
  }

  private fun save() {
    if (!store.save(layout)) {
      child = AlertDialog.Builder(context).setMessage(R.string.av_full)
        .setPositiveButton(android.R.string.ok, null).overlay()
    }
  }

  private fun options() {
    val actions = mutableListOf<Pair<Int, () -> Unit>>()
    actions.add(R.string.av_search to { input(R.string.av_search, filter) { filter = it; render() } })
    actions.add((if (editing) android.R.string.ok else R.string.av_edit) to {
      editing = !editing
      render()
    })
    actions.add(R.string.av_all to { showAll = !showAll; render() })
    actions.add(R.string.av_refresh to { generate("", layout) })
    actions.add(R.string.av_custom to { input(R.string.av_custom, "") { generate(it, layout) } })
    if (layout.items.all { it.id in screen.nodes.indices }) {
      actions.add(R.string.av_save to { save() })
      actions.add((if (layout.auto) R.string.av_manual else R.string.av_auto) to {
        layout = layout.copy(auto = !layout.auto)
        save()
      })
      store.get("old_" + layout.signature)?.let { previous ->
        actions.add(R.string.av_restore to { layout = previous; save(); render() })
      }
    }
    actions.add(R.string.av_exclude_here to {
      val excluded = prefs.getStringSet("av_excluded", emptySet()).orEmpty()
      if (excluded.size < 100) prefs.edit().putStringSet("av_excluded", excluded + screen.pkg).apply()
      exit()
    })
    choose(text(R.string.av_options), actions)
  }

  private fun edit(item: LayoutItem) {
    val index = layout.items.indexOf(item)
    fun update(value: LayoutItem, to: Int = index) {
      val rows = layout.items.toMutableList()
      rows.removeAt(index)
      rows.add(to.coerceIn(0, rows.size), value)
      layout = layout.copy(items = rows)
      if (rows.all { it.id in screen.nodes.indices }) save()
      render()
    }
    val changed = item.copy(edited = true)
    choose(label(item), listOf(
      R.string.av_rename to { input(R.string.av_rename, item.label) { update(changed.copy(label = it.take(100))) } },
      R.string.av_group to { input(R.string.av_group, item.section) { update(changed.copy(section = it.take(100))) } },
      R.string.av_up to { update(changed, index - 1) },
      R.string.av_down to { update(changed, index + 1) },
      (if (item.hidden) R.string.av_show else R.string.av_hide) to { update(changed.copy(hidden = !item.hidden)) },
      R.string.av_reset to { update(LayoutItem(item.id)) },
    ))
  }

  private fun label(item: LayoutItem): String {
    val node = screen.nodes.getOrNull(item.id)
    val original = if (node?.isEditable == true) node.hintText?.toString().orEmpty()
      else screen.labels.getOrNull(item.id).orEmpty()
    val title = item.label.ifBlank { original.ifBlank { text(R.string.av_unknown, item.id + 1) } }
    val value = if (original.isNotBlank() && original != title && (node?.isClickable == true || !item.edited)) {
      "$title, $original"
    } else title
    return if (item.hidden && editing) text(R.string.av_hidden) + ", " + value else value
  }

  fun update(fresh: AgentScreen) {
    screen = fresh
    for (item in visible) {
      val view = views[item.id] ?: continue
      bind(view, item)
    }
    if (prefs.getBoolean("av_view_changes", false)) content.announceForAccessibility(text(R.string.av_changed))
  }

  private fun bind(view: TextView, item: LayoutItem) {
    val node = screen.nodes.getOrNull(item.id)
    val name = label(item)
    if (view.text != name) view.text = name
    view.isEnabled = editing || node?.isEnabled != false
    ViewCompat.setStateDescription(view, if (node?.isCheckable == true)
      text(if (node.isChecked) R.string.value_checked else R.string.value_not_checked) else null)
  }

  private fun render() {
    content.removeAllViews()
    views.clear()
    val groups = prefs.getBoolean("av_view_groups", true)
    val collapsed = prefs.getBoolean("av_view_collapse", false)
    visible = layout.items.filter { (editing || showAll || !it.hidden) && label(it).contains(filter, true) }
    var section = ""
    for (item in visible) {
      if (groups && !editing && filter.isEmpty() && item.section.isNotBlank()) {
        val open = (item.section in expanded) == collapsed
        if (section != item.section) {
          content.addView(Button(context).apply {
            text = item.section
            isAllCaps = false
            ViewCompat.setAccessibilityHeading(this, true)
            setOnClickListener {
              if (!expanded.add(item.section)) expanded.remove(item.section)
              render()
            }
          })
        }
        section = item.section
        if (!open) continue
      } else section = ""
      val node = screen.nodes.getOrNull(item.id)
      val clickable = node == null || node.isEditable || node.actionable(false) != null
      val view = if (clickable || editing) Button(context).apply { isAllCaps = false }
        else TextView(context).apply { setPadding(24, 24, 24, 24); textSize = 18f; isFocusable = true }
      bind(view, item)
      view.accessibilityDelegate = object : View.AccessibilityDelegate() {
        override fun sendAccessibilityEvent(host: View, eventType: Int) {
          if (eventType == android.view.accessibility.AccessibilityEvent.TYPE_VIEW_ACCESSIBILITY_FOCUSED) {
            lastId = item.id
            remember(item.id)
          }
          super.sendAccessibilityEvent(host, eventType)
        }
      }
      ViewCompat.setAccessibilityHeading(view, node?.isHeading == true)
      if (clickable || editing) view.setOnClickListener {
        lastId = item.id
        if (editing) edit(item) else activate(item.id, false)
      }
      if (!editing && node?.actionable(true) != null) view.setOnLongClickListener {
        activate(item.id, true)
        true
      }
      views[item.id] = view
      content.addView(view)
    }
    if (content.childCount == 0) content.addView(TextView(context).apply { setText(R.string.keyboard_shortcuts_no_results) })
    val focus = if (prefs.getBoolean("av_view_focus", true)) views[lastId] else null
    val first = focus ?: content.getChildAt(0)
    first.post { if (first.isAttachedToWindow) first.performAccessibilityAction(AccessibilityNodeInfo.ACTION_ACCESSIBILITY_FOCUS, null) }
  }
}
