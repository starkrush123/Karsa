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

package com.google.android.accessibility.talkback.focusmanagement

import android.os.Build
import android.os.SystemClock
import android.text.TextUtils
import android.util.Log
import android.view.accessibility.AccessibilityNodeInfo
import androidx.annotation.RequiresApi
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat
import com.google.android.accessibility.talkback.PerformanceProfile
import com.google.android.accessibility.utils.WebInterfaceUtils
import com.google.android.libraries.accessibility.utils.log.LogUtils
import java.util.LinkedHashMap
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/**
 * Reads the nodes of a window from the app on several threads at once, before the reading order is
 * built from them on the main thread.
 *
 * Building the order asks the app for one node at a time. Each request waits until the app's main
 * thread has finished what it is doing, and an app that redraws on every frame, such as One UI's
 * notification shade with five or more silent notifications, answers each one only after its next
 * frame: about 8 ms at 120 Hz, or over half a second for the shade. Requests from several threads
 * arrive together and are answered after the same frame, and each answer carries up to 50 nodes.
 * Android drops the extra nodes of an ordinary request when the next request has already been sent,
 * which during a build it always has, so these requests ask for them to be sent with the answer.
 *
 * The nodes land in Android's node cache. Events clear that cache on the main thread, so they stay
 * there until the build on the main thread is done.
 */
object WindowNodePrefetcher {
  private const val TAG = "BacktalkPrefetch"

  private const val MAX_THREADS = 6
  private const val SLOW_BACKOFF_MS = 6_000L
  private const val MAX_SLOW_BACKOFF_MS = 18_000L
  private const val SLOW_NODE_THRESHOLD = 100
  private const val MAX_SLOW_WINDOWS = 16

  /**
   * How long after reading a window its order is built again without reading it first. Its nodes
   * are mostly still in Android's node cache, which a second walk would only copy again, and the
   * order reads the few that changed itself.
   */
  private const val WINDOW_AGAIN_MS = 2_000L

  private data class SlowWindowState(val backoffUntilMs: Long, val streak: Int)

  // The window read last for its order, and when, on the main thread.
  private var lastWindowId = -1
  private var lastWindowReadMs = 0L
  private val slowWindows =
    object : LinkedHashMap<Int, SlowWindowState>(MAX_SLOW_WINDOWS, 0.75f, true) {
      override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Int, SlowWindowState>?): Boolean =
        size > MAX_SLOW_WINDOWS
    }

  @JvmStatic
  fun setPowerSaveMode(enabled: Boolean) {
    PerformanceProfile.setPowerSaveMode(enabled)
  }

  private const val BASE_FLAGS =
    AccessibilityNodeInfo.FLAG_PREFETCH_SIBLINGS or
      AccessibilityNodeInfo.FLAG_PREFETCH_DESCENDANTS_HYBRID

  private const val UNINTERRUPTIBLE_FLAGS =
    BASE_FLAGS or AccessibilityNodeInfo.FLAG_PREFETCH_UNINTERRUPTIBLE

  /** Android keeps a request client for every thread that asks for nodes, so the threads stay. */
  private val executor by lazy {
    val number = AtomicInteger()
    val poolSize = Runtime.getRuntime().availableProcessors().coerceIn(2, MAX_THREADS)
    Executors.newFixedThreadPool(poolSize) { runnable ->
      Thread(runnable, "$TAG-${number.incrementAndGet()}").apply { isDaemon = true }
    }
  }

  /** Threads reading nodes now. All of them can still be waiting for an app that stopped answering. */
  private val running = AtomicInteger()

  /**
   * Reads the nodes of the window of [root] before its traversal order is built, as [prefetch]
   * does, unless that window was read within [WINDOW_AGAIN_MS]. Called on the main thread.
   */
  @JvmStatic
  fun prefetchWindow(root: AccessibilityNodeInfoCompat, ownPackage: String) {
    if (PerformanceProfile.prefetchDisabled()) {
      return
    }
    val now = SystemClock.uptimeMillis()
    val windowId = root.windowId
    val slowState = slowWindows[windowId]
    if (slowState != null && now < slowState.backoffUntilMs) {
      return
    }
    if (windowId == lastWindowId && now - lastWindowReadMs < WINDOW_AGAIN_MS) {
      return
    }
    lastWindowId = windowId
    lastWindowReadMs = now
    prefetch(root, ownPackage)
  }

  @JvmStatic
  fun prefetch(root: AccessibilityNodeInfoCompat, ownPackage: String) {
    if (PerformanceProfile.prefetchDisabled()) {
      return
    }
    val maxConcurrency = PerformanceProfile.prefetchConcurrency()
    if (
      Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
        TextUtils.equals(root.packageName, ownPackage) ||
        running.get() >= maxConcurrency
    ) {
      return
    }
    val waitMs = PerformanceProfile.prefetchWaitMs()
    if (waitMs <= 0L) {
      return
    }
    val maxNodes = PerformanceProfile.prefetchMaxNodes()
    val flags = if (PerformanceProfile.useUninterruptiblePrefetch()) UNINTERRUPTIBLE_FLAGS else BASE_FLAGS
    val start = SystemClock.uptimeMillis()
    val walk = Walk(start + waitMs, maxNodes, flags, maxConcurrency)
    walk.submit(root.unwrap())
    walk.await()
    val windowId = root.windowId
    if (walk.timedOut && walk.nodes.get() < SLOW_NODE_THRESHOLD) {
      val prevStreak = slowWindows[windowId]?.streak ?: 0
      val streak = (prevStreak + 1).coerceAtMost(3)
      val backoffUntil =
        SystemClock.uptimeMillis() + (SLOW_BACKOFF_MS * streak).coerceAtMost(MAX_SLOW_BACKOFF_MS)
      slowWindows[windowId] = SlowWindowState(backoffUntil, streak)
    } else {
      slowWindows.remove(windowId)
    }
    if (LogUtils.shouldLog(Log.DEBUG)) {
      Log.d(TAG, "Read ${walk.nodes.get()} nodes in ${SystemClock.uptimeMillis() - start} ms")
    }
  }

  @RequiresApi(Build.VERSION_CODES.TIRAMISU)
  private class Walk(
    private val deadline: Long,
    private val maxNodes: Int,
    private val flags: Int,
    private val maxConcurrency: Int,
  ) {
    private val lock = ReentrantLock()
    private val finished = lock.newCondition()
    private var pending = 0
    @Volatile private var stopped = false
    @Volatile var timedOut = false
      private set
    /** Nodes compare by window and node ID. */
    private val seen = ConcurrentHashMap.newKeySet<AccessibilityNodeInfo>()
    val nodes = AtomicInteger()

    fun submit(node: AccessibilityNodeInfo) {
      if (stopped || running.get() >= maxConcurrency) {
        return
      }
      lock.withLock { pending++ }
      try {
        executor.execute {
          running.incrementAndGet()
          try {
            readChildren(node)
          } catch (e: RuntimeException) {
            Log.w(TAG, "Could not read nodes", e)
          } finally {
            running.decrementAndGet()
            done()
          }
        }
      } catch (e: RejectedExecutionException) {
        done()
      }
    }

    private fun done() {
      lock.withLock {
        pending--
        if (pending == 0) {
          finished.signalAll()
        }
      }
    }

    private fun readChildren(node: AccessibilityNodeInfo) {
      for (i in 0 until node.childCount) {
        if (stopped || SystemClock.uptimeMillis() >= deadline) {
          return
        }
        val child = node.getChild(i, flags) ?: continue
        if (nodes.incrementAndGet() >= maxNodes) {
          stopped = true
          return
        }
        // The order is not built inside web content, which is read through its own actions.
        if (
          child.childCount > 0 &&
            seen.add(child) &&
            !WebInterfaceUtils.supportsWebActions(AccessibilityNodeInfoCompat.wrap(child))
        ) {
          submit(child)
        }
      }
    }

    fun await() {
      lock.withLock {
        while (pending > 0) {
          val left = deadline - SystemClock.uptimeMillis()
          if (left <= 0) {
            timedOut = true
            break
          }
          finished.await(left, TimeUnit.MILLISECONDS)
        }
      }
      stopped = true
    }
  }
}
