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

package com.google.android.accessibility.talkback.scripting

import android.os.Build
import android.view.accessibility.AccessibilityNodeInfo
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat
import com.google.android.accessibility.utils.traversal.ReorderedChildrenIterator

private const val MAX_DEPTH = 50

fun AccessibilityNodeInfoCompat.children(): List<AccessibilityNodeInfoCompat> =
  childrenPrefetched(breadthFirst = false)

/**
 * Fetches children while asking Android 13+ to prefetch up to 50 descendants in one Binder call on
 * the first child lookup so subsequent child reads hit the local AccessibilityCache.
 */
fun AccessibilityNodeInfoCompat.childrenPrefetched(
  breadthFirst: Boolean = false
): List<AccessibilityNodeInfoCompat> {
  val count = childCount
  if (count <= 0) return emptyList()
  val result = ArrayList<AccessibilityNodeInfoCompat>(count)
  val first =
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
      val strategy =
        (if (breadthFirst) AccessibilityNodeInfo.FLAG_PREFETCH_DESCENDANTS_BREADTH_FIRST
        else AccessibilityNodeInfo.FLAG_PREFETCH_DESCENDANTS_HYBRID) or
          AccessibilityNodeInfo.FLAG_PREFETCH_SIBLINGS
      childPrefetchedOrNull(0, strategy)
    } else {
      childOrNull(0)
    }
  if (first != null) result.add(first)
  for (i in 1 until count) {
    childOrNull(i)?.let(result::add)
  }
  return result
}

/**
 * Child [index], or null. Android 16+ throws for an index past the last child instead of returning
 * null when the app removes children concurrently.
 */
fun AccessibilityNodeInfoCompat.childOrNull(index: Int): AccessibilityNodeInfoCompat? =
  if (index !in 0..<childCount) null
  else try {
    getChild(index)
  } catch (e: IndexOutOfBoundsException) {
    null
  }

private fun AccessibilityNodeInfoCompat.childPrefetchedOrNull(
  index: Int,
  prefetchStrategy: Int,
): AccessibilityNodeInfoCompat? {
  if (index !in 0..<childCount) return null
  if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && windowId != -1) {
    return try {
      unwrap().getChild(index, prefetchStrategy)?.let(AccessibilityNodeInfoCompat::wrap)
    } catch (_: IndexOutOfBoundsException) {
      null
    } catch (_: IllegalStateException) {
      childOrNull(index)
    }
  }
  return childOrNull(index)
}

fun shortViewId(fullId: String?): String? {
  if (fullId == null) return null
  val marker = fullId.indexOf(":id/")
  return if (marker >= 0) fullId.substring(marker + 4) else fullId
}

/**
 * Uses Android's in-process view ID search for a single-IPC hit on standard View hierarchies.
 * Returns empty for Compose virtual trees, embedded surfaces, or unattached test nodes.
 */
fun AccessibilityNodeInfoCompat.findByViewIdFast(wantedId: String): List<AccessibilityNodeInfoCompat> {
  val fullId =
    if (':' in wantedId) {
      wantedId
    } else {
      val pkg = packageName?.toString()
      if (pkg.isNullOrEmpty()) return emptyList()
      "$pkg:id/$wantedId"
    }
  return try {
    findAccessibilityNodeInfosByViewId(fullId).orEmpty()
  } catch (_: RuntimeException) {
    emptyList()
  }
}

fun AccessibilityNodeInfoCompat.childrenInReadingOrder(): Sequence<AccessibilityNodeInfoCompat> =
  ReorderedChildrenIterator.createAscendingIterator(this).asSequence().filterNotNull()

fun AccessibilityNodeInfoCompat.descendantsInReadingOrder(
  depth: Int = 0
): Sequence<AccessibilityNodeInfoCompat> =
  childrenInReadingOrder().flatMap { child ->
    sequenceOf(child) +
      if (depth < MAX_DEPTH) child.descendantsInReadingOrder(depth + 1) else emptySequence()
  }

fun AccessibilityNodeInfoCompat.ancestors(): Sequence<AccessibilityNodeInfoCompat> =
  generateSequence(parent) { it.parent }.take(MAX_DEPTH)
