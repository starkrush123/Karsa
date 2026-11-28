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

import android.content.SharedPreferences
import android.os.Bundle
import android.util.TypedValue
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.View
import android.view.ViewGroup
import android.widget.CheckBox
import android.widget.LinearLayout
import android.widget.TextView
import androidx.annotation.StringRes
import androidx.core.view.AccessibilityDelegateCompat
import androidx.core.view.ViewCompat
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat
import androidx.core.view.children
import androidx.preference.PreferenceScreen
import androidx.recyclerview.widget.ItemTouchHelper
import androidx.recyclerview.widget.RecyclerView
import com.google.android.accessibility.talkback.R
import com.google.android.accessibility.talkback.preference.base.TalkbackBaseFragment
import com.google.android.accessibility.talkback.preference.base.announce
import com.google.android.accessibility.talkback.preference.base.positionText
import com.google.android.accessibility.talkback.preference.base.setMoveActions
import com.google.android.accessibility.utils.SharedPreferencesUtils

/**
 * Customizes which screen reader settings appear in Karsa's Quick Settings overlay and in what
 * order, matching iOS Settings > Accessibility > VoiceOver > Quick Settings.
 *
 * Double-tapping a row toggles whether that setting is included. Users can reorder items by
 * dragging or using the Move up and Move down accessibility actions.
 */
class KarsaQuickSettingsFragment : TalkbackBaseFragment() {
  private lateinit var prefs: SharedPreferences
  private val items = ArrayList<KarsaQuickSettingConfig>()
  private val adapter = SettingsAdapter()

  public override fun getTitle(): CharSequence = getText(R.string.title_pref_karsa_quick_settings)

  override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
    val context = requireContext()
    preferenceManager.setStorageDeviceProtected()
    prefs = SharedPreferencesUtils.getSharedPreferences(context)
    items.clear()
    items.addAll(KarsaQuickSettingsItems.loadConfig(prefs))
    preferenceScreen = preferenceManager.createPreferenceScreen(context)
  }

  override fun onCreateAdapter(preferenceScreen: PreferenceScreen): RecyclerView.Adapter<*> =
    adapter

  override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
    super.onViewCreated(view, savedInstanceState)
    ItemTouchHelper(DragCallback()).attachToRecyclerView(listView)
  }

  private fun save() {
    KarsaQuickSettingsItems.saveConfig(prefs, items)
  }

  private fun move(from: Int, to: Int): Boolean {
    if (from !in items.indices || to !in items.indices || from == to) {
      return false
    }
    items.add(to, items.removeAt(from))
    adapter.notifyItemMoved(from, to)
    val list = listView
    list?.children?.forEach { (list.getChildViewHolder(it) as? ItemViewHolder)?.bindMoveActions() }
    return true
  }

  private fun announcePosition(holder: RecyclerView.ViewHolder, @StringRes event: Int? = null) {
    val index = holder.bindingAdapterPosition
    if (index !in items.indices) return
    val position = positionText(holder.itemView, index, items.size)
    announce(
      holder.itemView,
      if (event == null) {
        position
      } else {
        getString(event, KarsaQuickSettingsItems.title(requireContext(), items[index].id), position)
      },
    )
  }

  private fun resetToDefaults() {
    KarsaQuickSettingsItems.resetConfig(prefs)
    items.clear()
    items.addAll(KarsaQuickSettingsItems.defaultConfig())
    adapter.notifyDataSetChanged()
    listView?.let { announce(it, getString(R.string.karsa_quick_settings_reset_done)) }
  }

  private inner class ItemViewHolder(
    root: LinearLayout,
    private val checkBox: CheckBox,
    private val titleView: TextView,
  ) : RecyclerView.ViewHolder(root) {

    fun bind(entry: KarsaQuickSettingConfig) {
      val context = itemView.context
      val title = KarsaQuickSettingsItems.title(context, entry.id)
      titleView.text = title
      checkBox.isChecked = entry.enabled

      itemView.setOnClickListener {
        val pos = bindingAdapterPosition
        if (pos !in items.indices) return@setOnClickListener
        val current = items[pos]
        val updated = current.copy(enabled = !current.enabled)
        items[pos] = updated
        save()
        checkBox.isChecked = updated.enabled
        itemView.sendAccessibilityEvent(android.view.accessibility.AccessibilityEvent.TYPE_VIEW_CLICKED)
      }

      ViewCompat.setAccessibilityDelegate(
        itemView,
        object : AccessibilityDelegateCompat() {
          override fun onInitializeAccessibilityNodeInfo(
            host: View,
            info: AccessibilityNodeInfoCompat,
          ) {
            super.onInitializeAccessibilityNodeInfo(host, info)
            val pos = bindingAdapterPosition
            val checked = if (pos in items.indices) items[pos].enabled else entry.enabled
            info.className = CheckBox::class.java.name
            info.isCheckable = true
            info.isChecked = checked
            info.contentDescription = title
          }
        },
      )
      bindMoveActions()
    }

    fun bindMoveActions() {
      val pos = bindingAdapterPosition
      if (pos !in items.indices) return
      setMoveActions(itemView, pos, items.size) { offset ->
        val from = bindingAdapterPosition
        move(from, from + offset).also {
          if (it) {
            save()
            announcePosition(this)
          }
        }
      }
    }
  }

  private inner class ResetViewHolder(root: View) : RecyclerView.ViewHolder(root) {
    init {
      root.setOnClickListener { resetToDefaults() }
    }
  }

  private inner class SettingsAdapter : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
    override fun getItemCount(): Int = items.size + 1

    override fun getItemViewType(position: Int): Int =
      if (position < items.size) VIEW_TYPE_ITEM else VIEW_TYPE_RESET

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
      val context = parent.context
      val padH = dp(context, 16)
      val padV = dp(context, 12)
      if (viewType == VIEW_TYPE_RESET) {
        val resetView =
          TextView(context).apply {
            text = context.getString(R.string.karsa_quick_settings_reset)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(context, 56)
            setPadding(padH, padV, padH, padV)
            isFocusable = true
            isClickable = true
            background = selectableBackground(context)
            layoutParams =
              RecyclerView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
              )
          }
        return ResetViewHolder(resetView)
      }

      val row =
        LinearLayout(context).apply {
          orientation = LinearLayout.HORIZONTAL
          gravity = Gravity.CENTER_VERTICAL
          minimumHeight = dp(context, 56)
          setPadding(padH, padV, padH, padV)
          isFocusable = true
          isClickable = true
          background = selectableBackground(context)
          layoutParams =
            RecyclerView.LayoutParams(
              ViewGroup.LayoutParams.MATCH_PARENT,
              ViewGroup.LayoutParams.WRAP_CONTENT,
            )
        }
      val checkBox =
        CheckBox(context).apply {
          isClickable = false
          isFocusable = false
          importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
      val titleView =
        TextView(context).apply {
          setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
          setPadding(dp(context, 12), 0, dp(context, 12), 0)
          importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
          layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
      row.addView(checkBox)
      row.addView(titleView)
      return ItemViewHolder(row, checkBox, titleView)
    }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
      if (holder is ItemViewHolder && position in items.indices) {
        holder.bind(items[position])
      }
    }
  }

  private inner class DragCallback : ItemTouchHelper.Callback() {
    override fun getMovementFlags(
      recyclerView: RecyclerView,
      viewHolder: RecyclerView.ViewHolder,
    ): Int =
      makeMovementFlags(
        if (viewHolder is ItemViewHolder) ItemTouchHelper.UP or ItemTouchHelper.DOWN else 0,
        0,
      )

    override fun onMove(
      recyclerView: RecyclerView,
      viewHolder: RecyclerView.ViewHolder,
      target: RecyclerView.ViewHolder,
    ): Boolean {
      if (target !is ItemViewHolder) return false
      return move(viewHolder.bindingAdapterPosition, target.bindingAdapterPosition).also {
        if (it) announcePosition(viewHolder)
      }
    }

    override fun onSwiped(viewHolder: RecyclerView.ViewHolder, direction: Int) {}

    override fun onSelectedChanged(viewHolder: RecyclerView.ViewHolder?, actionState: Int) {
      super.onSelectedChanged(viewHolder, actionState)
      if (viewHolder != null && actionState == ItemTouchHelper.ACTION_STATE_DRAG) {
        viewHolder.itemView.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
        announcePosition(viewHolder, R.string.template_item_details_order_picked_up)
      }
    }

    override fun clearView(recyclerView: RecyclerView, viewHolder: RecyclerView.ViewHolder) {
      super.clearView(recyclerView, viewHolder)
      save()
      announcePosition(viewHolder, R.string.template_item_details_order_dropped)
    }
  }

  private fun dp(context: android.content.Context, value: Int): Int =
    TypedValue.applyDimension(
        TypedValue.COMPLEX_UNIT_DIP,
        value.toFloat(),
        context.resources.displayMetrics,
      )
      .toInt()

  private fun selectableBackground(context: android.content.Context) =
    TypedValue().let { typed ->
      if (context.theme.resolveAttribute(android.R.attr.selectableItemBackground, typed, true)) {
        context.getDrawable(typed.resourceId)
      } else {
        null
      }
    }

  private companion object {
    const val VIEW_TYPE_ITEM = 0
    const val VIEW_TYPE_RESET = 1
  }
}
