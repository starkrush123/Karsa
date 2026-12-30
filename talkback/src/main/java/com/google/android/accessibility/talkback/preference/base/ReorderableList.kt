/*
 * Copyright 2026 Backtalk contributors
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

import android.annotation.SuppressLint
import android.content.Context
import android.content.res.Configuration
import android.graphics.drawable.Drawable
import android.os.Bundle
import android.util.TypedValue
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.OnBackPressedCallback
import androidx.annotation.StringRes
import androidx.core.content.ContextCompat
import androidx.core.view.AccessibilityDelegateCompat
import androidx.core.view.ViewCompat
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat.AccessibilityActionCompat
import androidx.fragment.app.Fragment
import androidx.preference.Preference
import androidx.preference.PreferenceGroup
import androidx.preference.PreferenceGroupAdapter
import androidx.preference.PreferenceViewHolder
import androidx.recyclerview.widget.ItemTouchHelper
import androidx.recyclerview.widget.RecyclerView
import com.google.android.accessibility.talkback.R

fun setMoveActions(row: View, index: Int, count: Int, move: (offset: Int) -> Boolean) {
  setMoveAction(row, R.id.accessibility_custom_action_0, R.string.action_move_up, index > 0) {
    move(-1)
  }
  setMoveAction(
    row,
    R.id.accessibility_custom_action_1,
    R.string.action_move_down,
    index in 0 until count - 1,
  ) {
    move(1)
  }
}

fun setMoveModeAction(row: View, canMove: Boolean, startMove: () -> Unit) {
  setMoveAction(row, R.id.accessibility_custom_action_4, R.string.action_move_position, canMove) {
    startMove()
    true
  }
}

fun clearReorderActions(row: View) {
  ViewCompat.removeAccessibilityAction(row, R.id.accessibility_custom_action_0)
  ViewCompat.removeAccessibilityAction(row, R.id.accessibility_custom_action_1)
  ViewCompat.removeAccessibilityAction(row, R.id.accessibility_custom_action_2)
  ViewCompat.removeAccessibilityAction(row, R.id.accessibility_custom_action_3)
  ViewCompat.removeAccessibilityAction(row, R.id.accessibility_custom_action_4)
}

private fun setMoveAction(
  row: View,
  id: Int,
  @StringRes label: Int,
  canMove: Boolean,
  move: () -> Boolean,
) {
  if (!canMove) {
    ViewCompat.removeAccessibilityAction(row, id)
    return
  }
  val text = row.context.getString(label)
  ViewCompat.replaceAccessibilityAction(row, AccessibilityActionCompat(id, text), text) { _, _ ->
    move()
  }
}

fun announce(view: View, text: CharSequence) {
  @Suppress("DEPRECATION") // There is no replacement for a one-off message.
  view.announceForAccessibility(text)
}

fun positionText(view: View, index: Int, count: Int): String =
  view.context.getString(R.string.template_list_position, index + 1, count)

/**
 * Moves accessibility focus in [list] to [preference] once the list has laid out again, and says
 * [announcement].
 */
fun focusAfterLayout(list: RecyclerView, preference: Preference?, announcement: String?) {
  list.post {
    list.addOnLayoutChangeListener(
      object : View.OnLayoutChangeListener {
        override fun onLayoutChange(
          v: View,
          left: Int,
          top: Int,
          right: Int,
          bottom: Int,
          oldLeft: Int,
          oldTop: Int,
          oldRight: Int,
          oldBottom: Int,
        ) {
          list.removeOnLayoutChangeListener(this)
          val adapter = list.adapter as? PreferenceGroup.PreferencePositionCallback
          val position = preference?.let { adapter?.getPreferenceAdapterPosition(it) } ?: -1
          if (position >= 0) {
            list.scrollToPosition(position)
            list
              .findViewHolderForAdapterPosition(position)
              ?.itemView
              ?.performAccessibilityAction(AccessibilityNodeInfo.ACTION_ACCESSIBILITY_FOCUS, null)
          }
          announcement?.let { announce(list, it) }
        }
      }
    )
    list.requestLayout()
  }
}

/**
 * Wraps [PreferenceGroupAdapter] so [ItemTouchHelper] can reorder rows visually without mutating
 * [Preference.setOrder] mid-drag (which triggers async DiffUtil syncs that cancel dragging).
 */
@SuppressLint("RestrictedApi")
class ReorderablePreferenceAdapter(
  private val inner: RecyclerView.Adapter<RecyclerView.ViewHolder>,
) : RecyclerView.Adapter<RecyclerView.ViewHolder>(), PreferenceGroup.PreferencePositionCallback {

  private var dragOrder: MutableList<Int>? = null

  private val observer =
    object : RecyclerView.AdapterDataObserver() {
      override fun onChanged() {
        dragOrder = null
        notifyDataSetChanged()
      }

      override fun onItemRangeChanged(positionStart: Int, itemCount: Int) {
        if (dragOrder == null) notifyItemRangeChanged(positionStart, itemCount)
      }

      override fun onItemRangeChanged(positionStart: Int, itemCount: Int, payload: Any?) {
        if (dragOrder == null) notifyItemRangeChanged(positionStart, itemCount, payload)
      }

      override fun onItemRangeInserted(positionStart: Int, itemCount: Int) {
        dragOrder = null
        notifyItemRangeInserted(positionStart, itemCount)
      }

      override fun onItemRangeRemoved(positionStart: Int, itemCount: Int) {
        dragOrder = null
        notifyItemRangeRemoved(positionStart, itemCount)
      }

      override fun onItemRangeMoved(fromPosition: Int, toPosition: Int, itemCount: Int) {
        if (dragOrder == null) notifyItemMoved(fromPosition, toPosition)
      }
    }

  init {
    setHasStableIds(inner.hasStableIds())
    inner.registerAdapterDataObserver(observer)
  }

  private fun mappedPosition(position: Int): Int = dragOrder?.getOrNull(position) ?: position

  fun getItem(position: Int): Preference? =
    (inner as? PreferenceGroupAdapter)?.getItem(mappedPosition(position))

  fun beginDrag(): Boolean {
    val count = inner.itemCount
    if (count <= 0) return false
    dragOrder = MutableList(count) { it }
    return true
  }

  fun onDragMove(from: Int, to: Int): Boolean {
    val order = dragOrder ?: return false
    if (from !in order.indices || to !in order.indices || from == to) return false
    order.add(to, order.removeAt(from))
    notifyItemMoved(from, to)
    return true
  }

  fun endDrag(): List<Int>? {
    val finalOrder = dragOrder?.toList()
    dragOrder = null
    return finalOrder
  }

  override fun getItemCount(): Int = dragOrder?.size ?: inner.itemCount

  override fun getItemViewType(position: Int): Int = inner.getItemViewType(mappedPosition(position))

  override fun getItemId(position: Int): Long = inner.getItemId(mappedPosition(position))

  override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder =
    inner.onCreateViewHolder(parent, viewType)

  override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
    inner.onBindViewHolder(holder, mappedPosition(position))
  }

  override fun onBindViewHolder(
    holder: RecyclerView.ViewHolder,
    position: Int,
    payloads: MutableList<Any>,
  ) {
    inner.onBindViewHolder(holder, mappedPosition(position), payloads)
  }

  override fun getPreferenceAdapterPosition(key: String): Int {
    val pos =
      (inner as? PreferenceGroup.PreferencePositionCallback)?.getPreferenceAdapterPosition(key)
        ?: RecyclerView.NO_POSITION
    if (pos == RecyclerView.NO_POSITION) return pos
    return dragOrder?.indexOf(pos)?.takeIf { it >= 0 } ?: pos
  }

  override fun getPreferenceAdapterPosition(preference: Preference): Int {
    val pos =
      (inner as? PreferenceGroup.PreferencePositionCallback)?.getPreferenceAdapterPosition(preference)
        ?: RecyclerView.NO_POSITION
    if (pos == RecyclerView.NO_POSITION) return pos
    return dragOrder?.indexOf(pos)?.takeIf { it >= 0 } ?: pos
  }
}

/**
 * Attaches drag-and-drop reordering to a [PreferenceFragmentCompat] RecyclerView backed by
 * [ReorderablePreferenceAdapter].
 */
class PreferenceDragController(
  private val isMovable: (Preference) -> Boolean,
  private val isDragDisabled: () -> Boolean = { false },
  private val onDropped: (orderedPreferences: List<Preference>, movedPreference: Preference) -> Unit,
) {
  private var touchHelper: ItemTouchHelper? = null
  private var adapter: ReorderablePreferenceAdapter? = null
  private var listView: RecyclerView? = null

  fun attach(recyclerView: RecyclerView, reorderableAdapter: ReorderablePreferenceAdapter) {
    listView = recyclerView
    adapter = reorderableAdapter
    touchHelper = ItemTouchHelper(DragCallback()).also { it.attachToRecyclerView(recyclerView) }
  }

  @SuppressLint("ClickableViewAccessibility")
  fun bindDragHandle(holder: PreferenceViewHolder, visible: Boolean) {
    val handle = holder.findViewById(R.id.drag_handle) ?: return
    handle.visibility = if (visible) View.VISIBLE else View.GONE
    if (!visible) {
      handle.setOnTouchListener(null)
      return
    }
    handle.setOnTouchListener { _, event ->
      if (event.actionMasked == MotionEvent.ACTION_DOWN) {
        touchHelper?.startDrag(holder)
        true
      } else {
        false
      }
    }
  }

  private fun movablePreferencesInAdapterOrder(order: List<Int>): List<Preference> {
    val currentAdapter = adapter ?: return emptyList()
    val result = ArrayList<Preference>()
    for (pos in order.indices) {
      // During clearView, dragOrder is already cleared, so read from inner via index list.
      val item = currentAdapter.getItem(order[pos])
      if (item != null && isMovable(item)) result += item
    }
    return result
  }

  private fun movablePosition(item: Preference, inOrder: List<Int>? = null): Pair<Int, Int>? {
    val currentAdapter = adapter ?: return null
    val list =
      if (inOrder != null) {
        movablePreferencesInAdapterOrder(inOrder)
      } else {
        (0 until currentAdapter.itemCount).mapNotNull { pos ->
          currentAdapter.getItem(pos)?.takeIf(isMovable)
        }
      }
    val idx = list.indexOf(item)
    return if (idx < 0) null else idx to list.size
  }

  private inner class DragCallback : ItemTouchHelper.Callback() {
    private var moved = false
    private var draggedPref: Preference? = null
    private var savedBackground: Drawable? = null

    private fun isRowMovable(viewHolder: RecyclerView.ViewHolder): Boolean {
      if (isDragDisabled()) return false
      val pos = viewHolder.bindingAdapterPosition
      val pref = adapter?.getItem(pos) ?: return false
      return isMovable(pref)
    }

    override fun isLongPressDragEnabled(): Boolean = !isDragDisabled()

    override fun isItemViewSwipeEnabled(): Boolean = false

    override fun getMovementFlags(
      recyclerView: RecyclerView,
      viewHolder: RecyclerView.ViewHolder,
    ): Int =
      makeMovementFlags(
        if (isRowMovable(viewHolder)) ItemTouchHelper.UP or ItemTouchHelper.DOWN else 0,
        0,
      )

    override fun canDropOver(
      recyclerView: RecyclerView,
      current: RecyclerView.ViewHolder,
      target: RecyclerView.ViewHolder,
    ): Boolean = isRowMovable(target)

    override fun onMove(
      recyclerView: RecyclerView,
      viewHolder: RecyclerView.ViewHolder,
      target: RecyclerView.ViewHolder,
    ): Boolean {
      val from = viewHolder.bindingAdapterPosition
      val to = target.bindingAdapterPosition
      if (!isRowMovable(target)) return false
      val currentAdapter = adapter ?: return false
      if (!currentAdapter.onDragMove(from, to)) return false
      moved = true
      val pref = draggedPref ?: return true
      val (idx, total) =
        (0 until currentAdapter.itemCount)
          .mapNotNull { currentAdapter.getItem(it)?.takeIf(isMovable) }
          .let { list -> list.indexOf(pref) to list.size }
      if (idx >= 0) {
        announce(viewHolder.itemView, positionText(viewHolder.itemView, idx, total))
      }
      return true
    }

    override fun onSwiped(viewHolder: RecyclerView.ViewHolder, direction: Int) {}

    override fun onSelectedChanged(viewHolder: RecyclerView.ViewHolder?, actionState: Int) {
      super.onSelectedChanged(viewHolder, actionState)
      if (actionState != ItemTouchHelper.ACTION_STATE_DRAG || viewHolder == null) return
      val currentAdapter = adapter ?: return
      val pref = currentAdapter.getItem(viewHolder.bindingAdapterPosition) ?: return
      if (!isMovable(pref)) return
      if (!currentAdapter.beginDrag()) return
      moved = false
      draggedPref = pref
      val view = viewHolder.itemView
      val dp = view.resources.displayMetrics.density
      view.elevation = 4 * dp
      savedBackground = view.background
      val tv = TypedValue()
      if (view.context.theme.resolveAttribute(android.R.attr.colorBackground, tv, true)) {
        view.setBackgroundColor(
          if (tv.resourceId != 0) ContextCompat.getColor(view.context, tv.resourceId) else tv.data
        )
      }
      view.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
      movablePosition(pref)?.let { (idx, total) ->
        announce(
          view,
          view.context.getString(
            R.string.template_item_details_order_picked_up,
            pref.title ?: "",
            positionText(view, idx, total),
          ),
        )
      }
    }

    override fun clearView(recyclerView: RecyclerView, viewHolder: RecyclerView.ViewHolder) {
      super.clearView(recyclerView, viewHolder)
      val view = viewHolder.itemView
      view.elevation = 0f
      view.background = savedBackground
      savedBackground = null
      val finalOrder = adapter?.endDrag()
      val pref = draggedPref
      draggedPref = null
      if (moved && finalOrder != null && pref != null) {
        moved = false
        val currentAdapter = adapter
        val ordered =
          if (currentAdapter != null) {
            finalOrder.mapNotNull { innerIdx ->
              // endDrag cleared dragOrder so getItem(innerIdx) reads straight from inner.
              currentAdapter.getItem(innerIdx)?.takeIf(isMovable)
            }
          } else {
            emptyList()
          }
        val idx = ordered.indexOf(pref)
        if (idx >= 0) {
          announce(
            view,
            view.context.getString(
              R.string.template_item_details_order_dropped,
              pref.title ?: "",
              positionText(view, idx, ordered.size),
            ),
          )
        }
        onDropped(ordered, pref)
      } else {
        moved = false
      }
    }
  }
}

/**
 * Coordinates tap-a-target "Move mode" (mirroring Android Quick Settings accessibility move) with
 * a cancelable top banner and Back-button support.
 */
class MoveModeController(
  private val fragment: Fragment,
  private val onStateChanged: () -> Unit,
) {
  var movingKey: String? = null
    private set
  var movingTitle: CharSequence = ""
    private set

  val isActive: Boolean
    get() = movingKey != null

  private var banner: LinearLayout? = null
  private var bannerText: TextView? = null
  private var listViewProvider: () -> RecyclerView? = { null }

  private val backCallback =
    object : OnBackPressedCallback(false) {
      override fun handleOnBackPressed() {
        cancel(announceCancel = true)
      }
    }

  fun attach(listRoot: View, listProvider: () -> RecyclerView?): View {
    listViewProvider = listProvider
    val context = listRoot.context
    val dp = context.resources.displayMetrics.density
    val night =
      (context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
        Configuration.UI_MODE_NIGHT_YES

    val bannerView =
      LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        visibility = View.GONE
        setPadding((16 * dp).toInt(), (8 * dp).toInt(), (8 * dp).toInt(), (8 * dp).toInt())
        minimumHeight = (56 * dp).toInt()
        val bgTyped = TypedValue()
        if (context.theme.resolveAttribute(android.R.attr.colorBackground, bgTyped, true)) {
          setBackgroundColor(
            if (bgTyped.resourceId != 0) ContextCompat.getColor(context, bgTyped.resourceId)
            else bgTyped.data
          )
        }
      }
    val textView =
      TextView(context).apply {
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
        val textTyped = TypedValue()
        if (context.theme.resolveAttribute(android.R.attr.textColorPrimary, textTyped, true)) {
          setTextColor(
            if (textTyped.resourceId != 0) ContextCompat.getColor(context, textTyped.resourceId)
            else textTyped.data
          )
        }
      }
    val cancelButton =
      Button(context, null, android.R.attr.borderlessButtonStyle).apply {
        setText(android.R.string.cancel)
        minimumHeight = (48 * dp).toInt()
        minimumWidth = (48 * dp).toInt()
        setTextColor(ContextCompat.getColor(context, R.color.colorAccent))
        setOnClickListener { cancel(announceCancel = true) }
      }
    bannerView.addView(
      textView,
      LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
        marginEnd = (8 * dp).toInt()
      },
    )
    bannerView.addView(
      cancelButton,
      LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.WRAP_CONTENT,
        ViewGroup.LayoutParams.WRAP_CONTENT,
      ),
    )

    val divider =
      View(context).apply {
        setBackgroundColor(
          ContextCompat.getColor(context, if (night) R.color.google_grey800 else R.color.google_grey300)
        )
        layoutParams =
          LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            (1 * dp).toInt().coerceAtLeast(1),
          )
      }

    val container =
      LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        layoutParams =
          ViewGroup.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT,
          )
      }
    val bannerGroup =
      LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        visibility = View.GONE
        addView(bannerView)
        addView(divider)
      }
    banner = bannerGroup
    bannerText = textView
    container.addView(
      bannerGroup,
      LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT,
        ViewGroup.LayoutParams.WRAP_CONTENT,
      ),
    )
    container.addView(
      listRoot,
      LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f),
    )

    fragment.requireActivity().onBackPressedDispatcher.addCallback(
      fragment.viewLifecycleOwner,
      backCallback,
    )
    updateBanner()
    return container
  }

  fun start(key: String, title: CharSequence) {
    movingKey = key
    movingTitle = title
    backCallback.isEnabled = true
    updateBanner()
    onStateChanged()
    val context = fragment.context ?: return
    listViewProvider()?.let {
      announce(it, context.getString(R.string.move_mode_started, title))
    }
  }

  fun cancel(announceCancel: Boolean = true) {
    if (!isActive) return
    movingKey = null
    movingTitle = ""
    backCallback.isEnabled = false
    updateBanner()
    onStateChanged()
    if (announceCancel) {
      val context = fragment.context ?: return
      listViewProvider()?.let {
        announce(it, context.getString(R.string.move_mode_cancelled))
      }
    }
  }

  fun finishMove() {
    movingKey = null
    movingTitle = ""
    backCallback.isEnabled = false
    updateBanner()
  }

  fun saveState(outState: Bundle) {
    outState.putString(STATE_KEY, movingKey)
    outState.putCharSequence(STATE_TITLE, movingTitle)
  }

  fun restoreState(savedInstanceState: Bundle?) {
    val restored = savedInstanceState?.getString(STATE_KEY) ?: return
    movingKey = restored
    movingTitle = savedInstanceState.getCharSequence(STATE_TITLE, "")
    backCallback.isEnabled = true
    updateBanner()
  }

  private fun updateBanner() {
    val group = banner ?: return
    val text = bannerText ?: return
    val context = group.context
    if (isActive) {
      text.text = context.getString(R.string.move_mode_banner, movingTitle)
      group.visibility = View.VISIBLE
    } else {
      group.visibility = View.GONE
    }
  }

  fun applyRowState(
    row: View,
    info: AccessibilityNodeInfoCompat,
    rowKey: String,
    targetLabel: String,
  ) {
    if (!isActive) return
    val actionLabel =
      if (rowKey == movingKey) {
        row.context.getString(R.string.move_mode_source_action)
      } else {
        targetLabel
      }
    info.addAction(AccessibilityActionCompat(AccessibilityNodeInfoCompat.ACTION_CLICK, actionLabel))
  }

  companion object {
    private const val STATE_KEY = "reorder_move_mode_key"
    private const val STATE_TITLE = "reorder_move_mode_title"
  }
}
