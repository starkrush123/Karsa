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

package com.google.android.accessibility.talkback.scripting

import android.os.SystemClock
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat

/**
 * Short-lived bounded DFS index of a node's descendants so rule `has` checks, `read` parts,
 * `onFocus`, and `onActions` share one prefetched traversal of a row instead of walking it again
 * for every lookup.
 */
internal class SubtreeIndex private constructor(
  val root: AccessibilityNodeInfoCompat,
  val entries: List<Entry>,
  val byShortId: Map<String, List<Entry>>,
  val byFullId: Map<String, List<Entry>>,
  val complete: Boolean,
  val createdAtMs: Long,
) {
  class Entry(
    val node: AccessibilityNodeInfoCompat,
    val depth: Int,
    val fullId: String?,
    val shortId: String?,
  )

  fun byId(wantedId: String): List<Entry> =
    if (':' in wantedId) byFullId[wantedId].orEmpty() else byShortId[wantedId].orEmpty()

  companion object {
    private const val MAX_CACHED_ROOTS = 24
    private const val MAX_INDEX_NODES = 80
    private const val MAX_DEPTH = 12
    private const val TTL_MS = 1500L

    private val cache =
      object : LinkedHashMap<AccessibilityNodeInfoCompat, SubtreeIndex>(MAX_CACHED_ROOTS, 0.75f, true) {
        override fun removeEldestEntry(
          eldest: MutableMap.MutableEntry<AccessibilityNodeInfoCompat, SubtreeIndex>
        ) = size > MAX_CACHED_ROOTS
      }

    fun getIfCached(root: AccessibilityNodeInfoCompat): SubtreeIndex? {
      val now = SystemClock.uptimeMillis()
      synchronized(cache) {
        val cached = cache[root] ?: return null
        if (now - cached.createdAtMs <= TTL_MS) return cached
        cache.remove(root)
        return null
      }
    }

    fun getOrBuild(
      root: AccessibilityNodeInfoCompat,
      deadline: Long = Long.MAX_VALUE,
    ): SubtreeIndex {
      val now = SystemClock.uptimeMillis()
      synchronized(cache) {
        cache[root]?.let { cached ->
          if (now - cached.createdAtMs <= TTL_MS) {
            return cached
          }
          cache.remove(root)
        }
      }
      val built = build(root, now, deadline)
      synchronized(cache) { cache[root] = built }
      return built
    }

    fun invalidate(root: AccessibilityNodeInfoCompat) {
      synchronized(cache) { cache.remove(root) }
    }

    fun clear() {
      synchronized(cache) { cache.clear() }
    }

    private fun build(
      root: AccessibilityNodeInfoCompat,
      now: Long,
      deadline: Long,
    ): SubtreeIndex {
      val entries = ArrayList<Entry>(16)
      val byShortId = HashMap<String, MutableList<Entry>>(16)
      val byFullId = HashMap<String, MutableList<Entry>>(16)
      val rootChildren = root.childrenPrefetched(breadthFirst = false)
      val stack = ArrayDeque<Pair<AccessibilityNodeInfoCompat, Int>>(rootChildren.size)
      for (i in rootChildren.lastIndex downTo 0) {
        stack.addLast(rootChildren[i] to 1)
      }
      var complete = true
      while (stack.isNotEmpty()) {
        if (entries.size >= MAX_INDEX_NODES || SystemClock.uptimeMillis() > deadline) {
          complete = false
          break
        }
        val (node, depth) = stack.removeLast()
        val fullId = node.viewIdResourceName
        val shortId = shortViewId(fullId)
        val entry = Entry(node, depth, fullId, shortId)
        entries.add(entry)
        if (fullId != null) {
          byFullId.getOrPut(fullId) { ArrayList(2) }.add(entry)
        }
        if (shortId != null) {
          byShortId.getOrPut(shortId) { ArrayList(2) }.add(entry)
        }
        if (depth < MAX_DEPTH && node.childCount > 0) {
          val children = node.childrenPrefetched(breadthFirst = false)
          for (i in children.lastIndex downTo 0) {
            stack.addLast(children[i] to (depth + 1))
          }
        } else if (node.childCount > 0) {
          complete = false
        }
      }
      return SubtreeIndex(root, entries, byShortId, byFullId, complete, now)
    }
  }
}
