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

import android.annotation.SuppressLint
import android.content.Context
import android.content.SharedPreferences
import android.os.Bundle
import android.util.TypedValue
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityEvent
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.annotation.StringRes
import androidx.appcompat.app.AlertDialog
import androidx.core.view.AccessibilityDelegateCompat
import androidx.core.view.ViewCompat
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat
import androidx.core.view.children
import androidx.preference.PreferenceScreen
import androidx.recyclerview.widget.ItemTouchHelper
import androidx.recyclerview.widget.RecyclerView
import com.google.android.accessibility.talkback.R
import com.google.android.accessibility.talkback.TalkBackService
import com.google.android.accessibility.talkback.notificationlist.NotificationReplyActivity.Companion.keepButtonCase
import com.google.android.accessibility.talkback.preference.base.TalkbackBaseFragment
import com.google.android.accessibility.talkback.preference.base.announce
import com.google.android.accessibility.talkback.preference.base.positionText
import com.google.android.accessibility.talkback.preference.base.setMoveActions
import com.google.android.accessibility.utils.SharedPreferencesUtils

/**
 * Customizes which screen reader settings appear in Karsa quick settings and in what order,
 * following iOS Settings > Accessibility > VoiceOver > Quick Settings.
 */
class KarsaQuickSettingsFragment : TalkbackBaseFragment() {
  private lateinit var prefs: SharedPreferences
  private val items = ArrayList<KarsaQuickSettingConfig>()
  // Kept out of the list while preserving saved state if those features become available later.
  private val unavailable = ArrayList<KarsaQuickSettingConfig>()
  private val adapter = SettingsAdapter()
  private lateinit var touchHelper: ItemTouchHelper

  public override fun getTitle(): CharSequence = getText(R.string.title_pref_karsa_quick_settings)

  override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
    val context = requireContext()
    preferenceManager.setStorageDeviceProtected()
    prefs = SharedPreferencesUtils.getSharedPreferences(context)
    loadVisibleItems(KarsaQuickSettingsItems.loadConfig(context, prefs))
    preferenceScreen = preferenceManager.createPreferenceScreen(context)
  }

  override fun onCreateAdapter(preferenceScreen: PreferenceScreen): RecyclerView.Adapter<*> =
    adapter

  override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
    super.onViewCreated(view, savedInstanceState)
    touchHelper = ItemTouchHelper(DragCallback())
    touchHelper.attachToRecyclerView(listView)
  }

  private fun loadVisibleItems(all: List<KarsaQuickSettingConfig>) {
    val context = requireContext()
    val service = TalkBackService.getInstance()
    items.clear()
    unavailable.clear()
    for (entry in all) {
      if (KarsaQuickSettingsItems.isCustomizable(context, prefs, service, entry.id)) {
        items.add(entry)
      } else {
        unavailable.add(entry)
      }
    }
  }

  private fun save() {
    KarsaQuickSettingsItems.saveConfig(prefs, items + unavailable)
  }

  private fun itemIndexFor(adapterPosition: Int): Int = adapterPosition - HEADER_COUNT

  private fun move(fromIndex: Int, toIndex: Int): Boolean {
    if (fromIndex !in items.indices || toIndex !in items.indices || fromIndex == toIndex) {
      return false
    }
    items.add(toIndex, items.removeAt(fromIndex))
    adapter.notifyItemMoved(fromIndex + HEADER_COUNT, toIndex + HEADER_COUNT)
    val list = listView
    list?.children?.forEach { (list.getChildViewHolder(it) as? ItemViewHolder)?.bindMoveActions() }
    return true
  }

  private fun announcePosition(holder: RecyclerView.ViewHolder, @StringRes event: Int? = null) {
    val index = itemIndexFor(holder.bindingAdapterPosition)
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

  private fun confirmReset() {
    AlertDialog.Builder(requireContext())
      .setTitle(R.string.karsa_quick_settings_reset_confirm_title)
      .setMessage(R.string.karsa_quick_settings_reset_confirm_message)
      .setPositiveButton(R.string.karsa_quick_settings_reset_confirm_button) { _, _ ->
        resetToDefaults()
      }
      .setNegativeButton(android.R.string.cancel, null)
      .show()
      .keepButtonCase()
  }

  private fun resetToDefaults() {
    val context = requireContext()
    KarsaQuickSettingsItems.resetConfig(prefs)
    loadVisibleItems(KarsaQuickSettingsItems.defaultConfig(context))
    adapter.notifyDataSetChanged()
    listView?.let { announce(it, getString(R.string.karsa_quick_settings_reset_done)) }
  }

  private inner class ItemViewHolder(
    root: LinearLayout,
    private val checkIcon: ImageView,
    private val titleView: TextView,
    dragHandle: View,
  ) : RecyclerView.ViewHolder(root) {

    init {
      @SuppressLint("ClickableViewAccessibility")
      dragHandle.setOnTouchListener { _, event ->
        if (event.actionMasked == MotionEvent.ACTION_DOWN) {
          touchHelper.startDrag(this)
          true
        } else {
          false
        }
      }
    }

    fun bind(entry: KarsaQuickSettingConfig) {
      val context = itemView.context
      val title = KarsaQuickSettingsItems.title(context, entry.id)
      titleView.text = title
      updateSelectionState(entry.enabled)

      itemView.setOnClickListener {
        val index = itemIndexFor(bindingAdapterPosition)
        if (index !in items.indices) return@setOnClickListener
        val updated = items[index].copy(enabled = !items[index].enabled)
        items[index] = updated
        save()
        updateSelectionState(updated.enabled)
        itemView.sendAccessibilityEvent(AccessibilityEvent.TYPE_VIEW_CLICKED)
      }

      ViewCompat.setAccessibilityDelegate(
        itemView,
        object : AccessibilityDelegateCompat() {
          override fun onInitializeAccessibilityNodeInfo(
            host: View,
            info: AccessibilityNodeInfoCompat,
          ) {
            super.onInitializeAccessibilityNodeInfo(host, info)
            val index = itemIndexFor(bindingAdapterPosition)
            val selected = if (index in items.indices) items[index].enabled else entry.enabled
            info.isSelected = selected
            info.contentDescription = title
            info.stateDescription =
              context.getString(
                if (selected) R.string.karsa_quick_settings_selected
                else R.string.karsa_quick_settings_not_selected
              )
          }
        },
      )
      bindMoveActions()
    }

    private fun updateSelectionState(selected: Boolean) {
      checkIcon.visibility = if (selected) View.VISIBLE else View.INVISIBLE
      ViewCompat.setStateDescription(
        itemView,
        itemView.context.getString(
          if (selected) R.string.karsa_quick_settings_selected
          else R.string.karsa_quick_settings_not_selected
        ),
      )
    }

    fun bindMoveActions() {
      val index = itemIndexFor(bindingAdapterPosition)
      if (index !in items.indices) return
      setMoveActions(itemView, index, items.size) { offset ->
        val from = itemIndexFor(bindingAdapterPosition)
        move(from, from + offset).also {
          if (it) {
            save()
            announcePosition(this)
          }
        }
      }
    }
  }

  private inner class HeaderViewHolder(root: View) : RecyclerView.ViewHolder(root)

  private inner class ResetViewHolder(root: View) : RecyclerView.ViewHolder(root) {
    init {
      root.setOnClickListener { confirmReset() }
    }
  }

  private inner class SettingsAdapter : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
    override fun getItemCount(): Int = HEADER_COUNT + items.size + FOOTER_COUNT

    override fun getItemViewType(position: Int): Int =
      when {
        position == 0 -> VIEW_TYPE_HEADER
        position <= items.size -> VIEW_TYPE_ITEM
        else -> VIEW_TYPE_RESET
      }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
      val context = parent.context
      val padH = dp(context, 16)
      val padV = dp(context, 12)
      if (viewType == VIEW_TYPE_HEADER) {
        val introView =
          TextView(context).apply {
            text = context.getString(R.string.karsa_quick_settings_intro)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            setTextColor(themeColor(context, android.R.attr.textColorSecondary))
            setPadding(padH, padV, padH, padV)
            isFocusable = true
            layoutParams =
              RecyclerView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
              )
          }
        return HeaderViewHolder(introView)
      }
      if (viewType == VIEW_TYPE_RESET) {
        val resetView =
          TextView(context).apply {
            text = context.getString(R.string.karsa_quick_settings_reset)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            setTextColor(themeColor(context, android.R.attr.textColorPrimary))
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
          setPadding(padH, 0, dp(context, 4), 0)
          isFocusable = true
          isClickable = true
          background = selectableBackground(context)
          layoutParams =
            RecyclerView.LayoutParams(
              ViewGroup.LayoutParams.MATCH_PARENT,
              ViewGroup.LayoutParams.WRAP_CONTENT,
            )
        }
      val checkIcon =
        ImageView(context).apply {
          setImageResource(R.drawable.ic_karsa_quick_settings_check)
          importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
          val size = dp(context, 24)
          layoutParams = LinearLayout.LayoutParams(size, size)
        }
      val titleView =
        TextView(context).apply {
          setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
          setTextColor(themeColor(context, android.R.attr.textColorPrimary))
          setPadding(dp(context, 16), padV, dp(context, 12), padV)
          importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
          layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
      val handleSize = dp(context, 48)
      val handlePad = dp(context, 12)
      val dragHandle =
        ImageView(context).apply {
          setImageResource(R.drawable.ic_drag_handle)
          setPadding(handlePad, handlePad, handlePad, handlePad)
          importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
          layoutParams = LinearLayout.LayoutParams(handleSize, handleSize)
        }
      row.addView(checkIcon)
      row.addView(titleView)
      row.addView(dragHandle)
      return ItemViewHolder(row, checkIcon, titleView, dragHandle)
    }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
      val index = itemIndexFor(position)
      if (holder is ItemViewHolder && index in items.indices) {
        holder.bind(items[index])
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
      return move(
          itemIndexFor(viewHolder.bindingAdapterPosition),
          itemIndexFor(target.bindingAdapterPosition),
        )
        .also { if (it) announcePosition(viewHolder) }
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

  private fun dp(context: Context, value: Int): Int =
    TypedValue.applyDimension(
        TypedValue.COMPLEX_UNIT_DIP,
        value.toFloat(),
        context.resources.displayMetrics,
      )
      .toInt()

  private fun themeColor(context: Context, attr: Int): Int {
    val typed = TypedValue()
    return if (context.theme.resolveAttribute(attr, typed, true)) {
      if (typed.resourceId != 0) context.getColor(typed.resourceId) else typed.data
    } else {
      0
    }
  }

  private fun selectableBackground(context: Context) =
    TypedValue().let { typed ->
      if (context.theme.resolveAttribute(android.R.attr.selectableItemBackground, typed, true)) {
        context.getDrawable(typed.resourceId)
      } else {
        null
      }
    }

  private companion object {
    const val HEADER_COUNT = 1
    const val FOOTER_COUNT = 1
    const val VIEW_TYPE_HEADER = 0
    const val VIEW_TYPE_ITEM = 1
    const val VIEW_TYPE_RESET = 2
  }
}
