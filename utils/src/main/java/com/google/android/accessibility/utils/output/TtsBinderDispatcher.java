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

package com.google.android.accessibility.utils.output;

import android.os.Handler;
import android.os.Process;
import android.os.SystemClock;
import androidx.annotation.Nullable;
import com.google.android.libraries.accessibility.utils.log.LogUtils;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Runs blocking TextToSpeech Binder calls sequentially on one bounded daemon worker thread so a
 * stalled engine never blocks the main thread.
 */
final class TtsBinderDispatcher {

  private static final String TAG = "TtsBinderDispatcher";
  static final int MAX_QUEUED_TASKS = 64;

  static final class Task {
    final long epoch;
    final boolean flushable;
    final @Nullable String utteranceId;
    final String opName;
    final Runnable action;
    final @Nullable Runnable onDropped;
    final @Nullable Runnable onTimeout;

    Task(
        long epoch,
        boolean flushable,
        @Nullable String utteranceId,
        String opName,
        Runnable action,
        @Nullable Runnable onDropped,
        @Nullable Runnable onTimeout) {
      this.epoch = epoch;
      this.flushable = flushable;
      this.utteranceId = utteranceId;
      this.opName = opName;
      this.action = action;
      this.onDropped = onDropped;
      this.onTimeout = onTimeout;
    }
  }

  private final Handler callbackHandler;
  private final long hangTimeoutMs;
  private final Object lock = new Object();
  private final ArrayDeque<Task> queue = new ArrayDeque<>();
  private long flushEpoch = 0;
  private boolean closed = false;
  private @Nullable Thread worker;

  TtsBinderDispatcher(Handler callbackHandler, long hangTimeoutMs) {
    this.callbackHandler = callbackHandler;
    this.hangTimeoutMs = hangTimeoutMs;
  }

  boolean enqueue(
      boolean flushable,
      boolean isFlush,
      @Nullable String utteranceId,
      String opName,
      Runnable action,
      @Nullable Runnable onDropped,
      @Nullable Runnable onTimeout) {
    List<Task> dropped = new ArrayList<>();
    synchronized (lock) {
      if (closed) {
        if (onDropped != null) {
          callbackHandler.post(onDropped);
        }
        return false;
      }
      if (isFlush) {
        flushEpoch++;
        Iterator<Task> it = queue.iterator();
        while (it.hasNext()) {
          Task existing = it.next();
          if (existing.flushable) {
            it.remove();
            dropped.add(existing);
          }
        }
      }
      while (queue.size() >= MAX_QUEUED_TASKS) {
        Task evicted = evictOldestLocked();
        if (evicted != null) {
          dropped.add(evicted);
        }
      }
      queue.addLast(
          new Task(flushEpoch, flushable, utteranceId, opName, action, onDropped, onTimeout));
      if (worker == null) {
        worker = new Thread(this::runLoop, "TtsBinderWorker");
        worker.setDaemon(true);
        worker.start();
      }
      lock.notifyAll();
    }
    notifyDropped(dropped);
    return true;
  }

  /** Stops accepting new tasks and drops queued work without waiting on a hung Binder call. */
  void shutdown() {
    List<Task> dropped;
    Thread threadToInterrupt;
    synchronized (lock) {
      closed = true;
      dropped = new ArrayList<>(queue);
      queue.clear();
      threadToInterrupt = worker;
      lock.notifyAll();
    }
    if (threadToInterrupt != null) {
      threadToInterrupt.interrupt();
    }
    notifyDropped(dropped);
  }

  private @Nullable Task evictOldestLocked() {
    Iterator<Task> it = queue.iterator();
    while (it.hasNext()) {
      Task candidate = it.next();
      if (candidate.flushable) {
        it.remove();
        return candidate;
      }
    }
    return queue.pollFirst();
  }

  private void notifyDropped(List<Task> dropped) {
    for (Task task : dropped) {
      if (task.onDropped != null) {
        callbackHandler.post(task.onDropped);
      }
    }
  }

  private void runLoop() {
    try {
      Process.setThreadPriority(Process.THREAD_PRIORITY_AUDIO);
    } catch (RuntimeException ignored) {
      // Robolectric or restricted environments may reject priority changes.
    }
    while (true) {
      Task task;
      boolean stale;
      synchronized (lock) {
        while (queue.isEmpty() && !closed) {
          try {
            lock.wait();
          } catch (InterruptedException ignored) {
            if (closed) {
              return;
            }
          }
        }
        if (closed) {
          return;
        }
        task = queue.removeFirst();
        stale = task.flushable && task.epoch < flushEpoch;
      }
      if (stale) {
        if (task.onDropped != null) {
          callbackHandler.post(task.onDropped);
        }
        continue;
      }
      execute(task);
    }
  }

  private void execute(Task task) {
    AtomicBoolean completed = new AtomicBoolean(false);
    long startedAt = SystemClock.uptimeMillis();
    Runnable timeoutRunnable =
        () -> {
          if (completed.compareAndSet(false, true)) {
            LogUtils.e(
                TAG,
                "TTS binder call %s timed out after %d ms (utterance=%s)",
                task.opName,
                hangTimeoutMs,
                task.utteranceId);
            if (task.onTimeout != null) {
              task.onTimeout.run();
            }
          }
        };
    if (hangTimeoutMs > 0) {
      callbackHandler.postDelayed(timeoutRunnable, hangTimeoutMs);
    }
    try {
      task.action.run();
    } catch (Throwable t) {
      LogUtils.e(TAG, "TTS binder call %s failed: %s", task.opName, t);
    } finally {
      if (hangTimeoutMs > 0) {
        callbackHandler.removeCallbacks(timeoutRunnable);
      }
      if (!completed.compareAndSet(false, true)) {
        LogUtils.w(
            TAG,
            "TTS binder call %s eventually returned after %d ms (utterance=%s)",
            task.opName,
            SystemClock.uptimeMillis() - startedAt,
            task.utteranceId);
      }
    }
  }
}
