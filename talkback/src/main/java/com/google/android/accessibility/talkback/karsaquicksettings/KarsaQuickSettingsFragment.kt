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
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.os.Build
import android.os.Bundle
import android.util.TypedValue
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.Button
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.annotation.StringRes
import androidx.appcompat.app.AlertDialog
import androidx.core.view.AccessibilityDelegateCompat
import androidx.core.view.ViewCompat
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat.AccessibilityActionCompat
import androidx.core.view.children
import androidx.preference.PreferenceScreen
import androidx.recyclerview.widget.ItemTouchHelper
import androidx.recyclerview.widget.RecyclerView
import androidx.recyclerview.widget.RecyclerViewAccessibilityDelegate
import com.google.android.accessibility.talkback.R
import com.google.android.accessibility.talkback.TalkBackService
import com.google.android.accessibility.talkback.notificationlist.NotificationReplyActivity.Companion.keepButtonCase
import com.google.android.accessibility.talkback.preference.base.MoveModeController
import com.google.android.accessibility.talkback.preference.base.TalkbackBaseFragment
import com.google.android.accessibility.talkback.preference.base.announce
import com.google.android.accessibility.talkback.preference.base.clearReorderActions
import com.google.android.accessibility.talkback.preference.base.positionText
import com.google.android.accessibility.talkback.preference.base.setMoveActions
import com.google.android.accessibility.talkback.preference.base.setMoveModeAction
import com.google.android.accessibility.utils.SharedPreferencesUtils

/**
 * Customizes which screen reader settings appear in Karsa quick settings and in what order.
 */
class KarsaQuickSettingsFragment : TalkbackBaseFragment() {
  private lateinit var prefs: SharedPreferences
  private val items = ArrayList<KarsaQuickSettingConfig>()
  // Kept out of the list while preserving saved state if those features become available later.
  private val unavailable = ArrayList<KarsaQuickSettingConfig>()
  private val adapter = SettingsAdapter()
  private lateinit var touchHelper: ItemTouchHelper
  private val moveMode = MoveModeController(this) { adapter.notifyDataSetChanged() }

  public override fun getTitle(): CharSequence = getText(R.string.title_pref_karsa_quick_settings)

  override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
    val context = requireContext()
    preferenceManager.setStorageDeviceProtected()
    prefs = SharedPreferencesUtils.getSharedPreferences(context)
    loadVisibleItems(KarsaQuickSettingsItems.loadConfig(context, prefs))
    preferenceScreen = preferenceManager.createPreferenceScreen(context)
  }

  override fun onCreateRecyclerView(
    inflater: LayoutInflater,
    parent: ViewGroup,
    savedInstanceState: Bundle?,
  ): RecyclerView =
    super.onCreateRecyclerView(inflater, parent, savedInstanceState).apply {
      // PreferenceFragmentCompat attaches PreferenceRecyclerViewAccessibilityDelegate, whose
      // item delegate is not an ItemDelegate and discards per-item delegates on bind.
      setAccessibilityDelegateCompat(RecyclerViewAccessibilityDelegate(this))
      addItemDecoration(RowDividerDecoration(context))
    }

  override fun onCreateAdapter(preferenceScreen: PreferenceScreen): RecyclerView.Adapter<*> =
    adapter

  override fun onCreateView(
    inflater: LayoutInflater,
    container: ViewGroup?,
    savedInstanceState: Bundle?,
  ): View = moveMode.attach(super.onCreateView(inflater, container, savedInstanceState)) { listView }

  override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
    super.onViewCreated(view, savedInstanceState)
    moveMode.restoreState(savedInstanceState)
    touchHelper = ItemTouchHelper(DragCallback())
    touchHelper.attachToRecyclerView(listView)
  }

  override fun onSaveInstanceState(outState: Bundle) {
    super.onSaveInstanceState(outState)
    moveMode.saveState(outState)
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

  private fun selectedCount(): Int = items.count { it.enabled }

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
    moveMode.cancel(announceCancel = false)
    KarsaQuickSettingsItems.resetConfig(prefs)
    loadVisibleItems(KarsaQuickSettingsItems.defaultConfig(context))
    adapter.notifyDataSetChanged()
    listView?.let { announce(it, getString(R.string.karsa_quick_settings_reset_done)) }
  }

  private fun moveToPosition(movingId: String, toIndex: Int) {
    val from = items.indexOfFirst { it.id.name == movingId }
    if (from < 0 || toIndex !in items.indices || from == toIndex) {
      moveMode.finishMove()
      adapter.notifyDataSetChanged()
      return
    }
    val movedTitle = KarsaQuickSettingsItems.title(requireContext(), items[from].id)
    items.add(toIndex, items.removeAt(from))
    moveMode.finishMove()
    save()
    adapter.notifyDataSetChanged()
    val list = listView ?: return
    val targetAdapterPos = toIndex + HEADER_COUNT
    list.post {
      list.scrollToPosition(targetAdapterPos)
      list
        .findViewHolderForAdapterPosition(targetAdapterPos)
        ?.itemView
        ?.performAccessibilityAction(AccessibilityNodeInfo.ACTION_ACCESSIBILITY_FOCUS, null)
      announce(
        list,
        getString(R.string.move_mode_moved, movedTitle, positionText(list, toIndex, items.size)),
      )
    }
  }

  private fun stateLabel(context: Context, selected: Boolean): String =
    context.getString(
      if (selected) R.string.karsa_quick_settings_selected
      else R.string.karsa_quick_settings_not_selected
    )

  private inner class ItemViewHolder(
    root: LinearLayout,
    private val checkIndicator: ImageView,
    private val titleView: TextView,
    private val summaryView: TextView,
    private val dragHandle: View,
  ) : RecyclerView.ViewHolder(root) {

    private val itemDelegate =
      object : AccessibilityDelegateCompat() {
        override fun onInitializeAccessibilityNodeInfo(
          host: View,
          info: AccessibilityNodeInfoCompat,
        ) {
          super.onInitializeAccessibilityNodeInfo(host, info)
          onInitializeNodeInfo(host, info)
        }
      }

    init {
      ViewCompat.setAccessibilityDelegate(itemView, itemDelegate)
      @SuppressLint("ClickableViewAccessibility")
      dragHandle.setOnTouchListener { _, event ->
        if (event.actionMasked == MotionEvent.ACTION_DOWN) {
          touchHelper.startDrag(this)
          true
        } else {
          false
        }
      }

      itemView.setOnClickListener {
        val index = itemIndexFor(bindingAdapterPosition)
        if (index !in items.indices) return@setOnClickListener
        if (moveMode.isActive) {
          val moving = moveMode.movingKey
          if (moving == items[index].id.name) {
            moveMode.cancel(announceCancel = true)
          } else if (moving != null) {
            moveToPosition(moving, index)
          }
          return@setOnClickListener
        }
        if (disabledReason(items[index]) != null) return@setOnClickListener
        val updated = items[index].copy(enabled = !items[index].enabled)
        items[index] = updated
        save()
        updateSelectionState(updated.enabled)
        adapter.notifyItemChanged(0)
        // API 30+ dispatches CONTENT_CHANGE_TYPE_STATE_DESCRIPTION automatically when
        // ViewCompat.setStateDescription updates; older APIs need an explicit announcement.
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
          announce(itemView, stateLabel(itemView.context, updated.enabled))
        }
      }
    }

    fun onInitializeNodeInfo(host: View, info: AccessibilityNodeInfoCompat) {
      val index = itemIndexFor(bindingAdapterPosition)
      if (index !in items.indices) return
      val entry = items[index]
      val context = host.context
      val title = KarsaQuickSettingsItems.title(context, entry.id)
      info.contentDescription = title
      if (moveMode.isActive) {
        info.isEnabled = true
        info.isClickable = true
        info.isCheckable = false
        info.stateDescription = null
        moveMode.applyRowState(
          host,
          info,
          entry.id.name,
          context.getString(R.string.move_mode_target_action, moveMode.movingTitle),
        )
        return
      }
      val reason = disabledReason(entry)
      info.isCheckable = true
      info.isChecked = entry.enabled
      if (reason != null) {
        info.isEnabled = false
        info.isClickable = false
        info.stateDescription = "${stateLabel(context, entry.enabled)}, $reason"
        return
      }
      info.stateDescription = stateLabel(context, entry.enabled)
      val actionLabel =
        context.getString(
          if (entry.enabled) R.string.karsa_quick_settings_action_remove
          else R.string.karsa_quick_settings_action_include
        )
      info.addAction(
        AccessibilityActionCompat(AccessibilityNodeInfoCompat.ACTION_CLICK, actionLabel)
      )
    }

    private fun disabledReason(entry: KarsaQuickSettingConfig): String? =
      KarsaQuickSettingsItems.disabledReason(
        itemView.context,
        prefs,
        TalkBackService.getInstance(),
        entry.id,
      )

    fun bind(entry: KarsaQuickSettingConfig) {
      // Reattach delegate when recycled via notifyDataSetChanged so ItemDelegate saves it again.
      if (itemView.parent == null) {
        ViewCompat.setAccessibilityDelegate(itemView, itemDelegate)
      }
      val context = itemView.context
      val index = itemIndexFor(bindingAdapterPosition)
      val title = KarsaQuickSettingsItems.title(context, entry.id)
      val reason = disabledReason(entry)
      titleView.text = title
      // Native View.contentDescription ensures the setting name is always exposed to TalkBack.
      itemView.contentDescription = title
      dragHandle.visibility = if (!moveMode.isActive && items.size > 1) View.VISIBLE else View.GONE
      if (moveMode.isActive) {
        summaryView.text =
          if (moveMode.movingKey == entry.id.name) {
            context.getString(R.string.move_mode_source_summary)
          } else {
            context.getString(R.string.move_mode_target_summary, moveMode.movingTitle, index + 1)
          }
        summaryView.visibility = View.VISIBLE
        itemView.isEnabled = true
        itemView.alpha = 1f
      } else if (reason != null) {
        summaryView.text = reason
        summaryView.visibility = View.VISIBLE
        itemView.isEnabled = false
        itemView.alpha = 0.5f
      } else {
        summaryView.visibility = View.GONE
        itemView.isEnabled = true
        itemView.alpha = 1f
      }
      updateSelectionState(entry.enabled)
      bindMoveActions()
    }

    private fun updateSelectionState(selected: Boolean) {
      val context = itemView.context
      applyCheckIndicator(checkIndicator, selected)
      titleView.typeface = if (selected) MEDIUM_TYPEFACE else Typeface.DEFAULT
      ViewCompat.setStateDescription(itemView, stateLabel(context, selected))
    }

    fun bindMoveActions() {
      val index = itemIndexFor(bindingAdapterPosition)
      if (index !in items.indices) return
      if (moveMode.isActive) {
        clearReorderActions(itemView)
        return
      }
      setMoveActions(itemView, index, items.size) { offset ->
        val from = itemIndexFor(bindingAdapterPosition)
        move(from, from + offset).also {
          if (it) {
            save()
            announcePosition(this)
          }
        }
      }
      setMoveModeAction(itemView, items.size > 1) {
        val currentIdx = itemIndexFor(bindingAdapterPosition)
        if (currentIdx in items.indices) {
          val entry = items[currentIdx]
          moveMode.start(entry.id.name, KarsaQuickSettingsItems.title(itemView.context, entry.id))
        }
      }
    }
  }

  private inner class HeaderViewHolder(root: View, private val countView: TextView) :
    RecyclerView.ViewHolder(root) {
    fun bindCount() {
      countView.text =
        itemView.context.getString(
          R.string.karsa_quick_settings_included_count,
          selectedCount(),
          items.size,
        )
    }
  }

  private inner class ResetViewHolder(root: View, resetButton: View) :
    RecyclerView.ViewHolder(root) {
    init {
      resetButton.setOnClickListener { confirmReset() }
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
      if (viewType == VIEW_TYPE_HEADER) {
        val header =
          LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(padH, dp(context, 16), padH, dp(context, 8))
            layoutParams =
              RecyclerView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
              )
          }
        val introView =
          TextView(context).apply {
            text = context.getString(R.string.karsa_quick_settings_intro)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            setLineSpacing(0f, 1.3f)
            setTextColor(secondaryColor(context))
            isFocusable = true
            layoutParams =
              LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
              )
          }
        val countView =
          TextView(context).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            typeface = MEDIUM_TYPEFACE
            setTextColor(context.getColor(R.color.colorAccent))
            setPadding(0, dp(context, 16), 0, dp(context, 4))
            isFocusable = true
            ViewCompat.setAccessibilityHeading(this, true)
            layoutParams =
              LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
              )
          }
        header.addView(introView)
        header.addView(countView)
        return HeaderViewHolder(header, countView)
      }
      if (viewType == VIEW_TYPE_RESET) {
        val footer =
          FrameLayout(context).apply {
            setPadding(padH, dp(context, 20), padH, dp(context, 24))
            layoutParams =
              RecyclerView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
              )
          }
        val resetButton =
          TextView(context).apply {
            text = context.getString(R.string.karsa_quick_settings_reset)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            typeface = MEDIUM_TYPEFACE
            setTextColor(context.getColor(R.color.colorAccent))
            gravity = Gravity.CENTER
            minimumHeight = dp(context, 48)
            setPadding(dp(context, 20), dp(context, 12), dp(context, 20), dp(context, 12))
            isFocusable = true
            isClickable = true
            background = outlinedButtonBackground(context)
            layoutParams =
              FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
              )
          }
        ViewCompat.setAccessibilityDelegate(
          resetButton,
          object : AccessibilityDelegateCompat() {
            override fun onInitializeAccessibilityNodeInfo(
              host: View,
              info: AccessibilityNodeInfoCompat,
            ) {
              super.onInitializeAccessibilityNodeInfo(host, info)
              info.className = Button::class.java.name
            }
          },
        )
        footer.addView(resetButton)
        return ResetViewHolder(footer, resetButton)
      }

      val row =
        LinearLayout(context).apply {
          orientation = LinearLayout.HORIZONTAL
          gravity = Gravity.CENTER_VERTICAL
          minimumHeight = dp(context, 56)
          setPadding(padH, 0, dp(context, 4), 0)
          isFocusable = true
          isClickable = true
          ViewCompat.setScreenReaderFocusable(this, true)
          background = selectableBackground(context)
          layoutParams =
            RecyclerView.LayoutParams(
              ViewGroup.LayoutParams.MATCH_PARENT,
              ViewGroup.LayoutParams.WRAP_CONTENT,
            )
        }
      val checkSize = dp(context, 24)
      val checkPad = dp(context, 4)
      val checkIndicator =
        ImageView(context).apply {
          setPadding(checkPad, checkPad, checkPad, checkPad)
          scaleType = ImageView.ScaleType.FIT_CENTER
          importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
          layoutParams = LinearLayout.LayoutParams(checkSize, checkSize)
        }
      val textColumn =
        LinearLayout(context).apply {
          orientation = LinearLayout.VERTICAL
          importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
          setPadding(dp(context, 16), dp(context, 14), dp(context, 8), dp(context, 14))
          layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
      val titleView =
        TextView(context).apply {
          setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
          setTextColor(themeColor(context, android.R.attr.textColorPrimary))
          layoutParams =
            LinearLayout.LayoutParams(
              ViewGroup.LayoutParams.MATCH_PARENT,
              ViewGroup.LayoutParams.WRAP_CONTENT,
            )
        }
      val summaryView =
        TextView(context).apply {
          setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
          setTextColor(secondaryColor(context))
          visibility = View.GONE
          layoutParams =
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
              )
              .apply { topMargin = dp(context, 2) }
        }
      textColumn.addView(titleView)
      textColumn.addView(summaryView)
      val handleSize = dp(context, 48)
      val handlePad = dp(context, 12)
      val dragHandle =
        ImageView(context).apply {
          setImageResource(R.drawable.ic_drag_handle)
          imageTintList = ColorStateList.valueOf(secondaryColor(context))
          setPadding(handlePad, handlePad, handlePad, handlePad)
          importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
          layoutParams = LinearLayout.LayoutParams(handleSize, handleSize)
        }
      row.addView(checkIndicator)
      row.addView(textColumn)
      row.addView(dragHandle)
      return ItemViewHolder(row, checkIndicator, titleView, summaryView, dragHandle)
    }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
      when (holder) {
        is HeaderViewHolder -> holder.bindCount()
        is ItemViewHolder -> {
          val index = itemIndexFor(position)
          if (index in items.indices) {
            holder.bind(items[index])
          }
        }
      }
    }
  }

  private inner class DragCallback : ItemTouchHelper.Callback() {
    override fun isLongPressDragEnabled(): Boolean = !moveMode.isActive

    override fun getMovementFlags(
      recyclerView: RecyclerView,
      viewHolder: RecyclerView.ViewHolder,
    ): Int =
      makeMovementFlags(
        if (!moveMode.isActive && viewHolder is ItemViewHolder) {
          ItemTouchHelper.UP or ItemTouchHelper.DOWN
        } else {
          0
        },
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
        viewHolder.itemView.elevation = dp(viewHolder.itemView.context, 4).toFloat()
        viewHolder.itemView.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
        announcePosition(viewHolder, R.string.template_item_details_order_picked_up)
      }
    }

    override fun clearView(recyclerView: RecyclerView, viewHolder: RecyclerView.ViewHolder) {
      super.clearView(recyclerView, viewHolder)
      viewHolder.itemView.elevation = 0f
      save()
      announcePosition(viewHolder, R.string.template_item_details_order_dropped)
    }
  }

  private inner class RowDividerDecoration(context: Context) : RecyclerView.ItemDecoration() {
    private val insetStart = dp(context, 56).toFloat()
    private val insetEnd = dp(context, 16).toFloat()
    private val paint =
      Paint().apply {
        color = dividerColor(context)
        strokeWidth = dp(context, 1).coerceAtLeast(1).toFloat()
      }

    override fun onDrawOver(canvas: Canvas, parent: RecyclerView, state: RecyclerView.State) {
      val isRtl = parent.layoutDirection == View.LAYOUT_DIRECTION_RTL
      val left = if (isRtl) insetEnd else insetStart
      val right = parent.width - if (isRtl) insetStart else insetEnd
      for (i in 0 until parent.childCount) {
        val child = parent.getChildAt(i)
        val holder = parent.getChildViewHolder(child)
        if (holder !is ItemViewHolder) continue
        val index = itemIndexFor(holder.bindingAdapterPosition)
        if (index < 0 || index >= items.size - 1) continue
        val y = child.bottom + child.translationY
        canvas.drawLine(left, y, right, y, paint)
      }
    }
  }

  private fun applyCheckIndicator(view: ImageView, selected: Boolean) {
    val context = view.context
    val circle =
      GradientDrawable().apply {
        shape = GradientDrawable.OVAL
        if (selected) {
          setColor(context.getColor(R.color.colorAccent))
        } else {
          setColor(android.graphics.Color.TRANSPARENT)
          setStroke(dp(context, 2), secondaryColor(context))
        }
      }
    view.background = circle
    if (selected) {
      view.setImageResource(R.drawable.ic_karsa_quick_settings_check)
      val checkTint =
        context.getColor(
          if (isNightMode(context)) R.color.google_grey900 else R.color.google_white
        )
      view.imageTintList = ColorStateList.valueOf(checkTint)
    } else {
      view.setImageDrawable(null)
    }
  }

  private fun outlinedButtonBackground(context: Context): RippleDrawable {
    val outline =
      GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        cornerRadius = dp(context, 12).toFloat()
        setColor(android.graphics.Color.TRANSPARENT)
        setStroke(dp(context, 1).coerceAtLeast(1), secondaryColor(context))
      }
    val mask =
      GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        cornerRadius = dp(context, 12).toFloat()
        setColor(android.graphics.Color.WHITE)
      }
    val rippleColor = themeColor(context, android.R.attr.colorControlHighlight)
    return RippleDrawable(ColorStateList.valueOf(rippleColor), outline, mask)
  }

  private fun isNightMode(context: Context): Boolean =
    (context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
      Configuration.UI_MODE_NIGHT_YES

  private fun secondaryColor(context: Context): Int =
    context.getColor(if (isNightMode(context)) R.color.google_grey500 else R.color.google_grey700)

  private fun dividerColor(context: Context): Int =
    context.getColor(if (isNightMode(context)) R.color.google_grey800 else R.color.google_grey300)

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
    val MEDIUM_TYPEFACE: Typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    const val HEADER_COUNT = 1
    const val FOOTER_COUNT = 1
    const val VIEW_TYPE_HEADER = 0
    const val VIEW_TYPE_ITEM = 1
    const val VIEW_TYPE_RESET = 2
  }
}
