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

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.robolectric.Shadows.shadowOf;

import android.os.Handler;
import android.os.Looper;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
public class TtsBinderDispatcherTest {

  @Test
  public void runsSequentiallyOffMainThreadAndFlushDropsStaleSpeech() throws Exception {
    Handler handler = new Handler(Looper.getMainLooper());
    TtsBinderDispatcher dispatcher = new TtsBinderDispatcher(handler, 5_000L);
    Thread mainThread = Thread.currentThread();
    CountDownLatch gate = new CountDownLatch(1);
    CountDownLatch firstStarted = new CountDownLatch(1);
    CountDownLatch allDone = new CountDownLatch(2);
    List<String> executed = Collections.synchronizedList(new ArrayList<>());
    List<String> dropped = Collections.synchronizedList(new ArrayList<>());

    try {
      dispatcher.enqueue(
          /* flushable= */ true,
          /* isFlush= */ false,
          "u1",
          "speak",
          () -> {
            assertFalse(Thread.currentThread() == mainThread);
            firstStarted.countDown();
            awaitQuietly(gate);
            executed.add("u1");
            allDone.countDown();
          },
          () -> dropped.add("u1"),
          null);
      assertTrue(firstStarted.await(2, TimeUnit.SECONDS));

      dispatcher.enqueue(
          true, false, "u2", "speak", () -> executed.add("u2"), () -> dropped.add("u2"), null);
      dispatcher.enqueue(
          true,
          true,
          "u3",
          "speak",
          () -> {
            executed.add("u3");
            allDone.countDown();
          },
          () -> dropped.add("u3"),
          null);

      gate.countDown();
      assertTrue(allDone.await(2, TimeUnit.SECONDS));
      shadowOf(Looper.getMainLooper()).idle();

      assertEquals(List.of("u1", "u3"), executed);
      assertEquals(List.of("u2"), dropped);
    } finally {
      gate.countDown();
      dispatcher.shutdown();
    }
  }

  @Test
  public void hungBinderCall_doesNotBlockCallerAndFiresTimeout() throws Exception {
    Handler handler = new Handler(Looper.getMainLooper());
    TtsBinderDispatcher dispatcher = new TtsBinderDispatcher(handler, 100L);
    CountDownLatch started = new CountDownLatch(1);
    CountDownLatch release = new CountDownLatch(1);
    CountDownLatch finished = new CountDownLatch(1);
    AtomicInteger timeouts = new AtomicInteger();

    try {
      long start = System.nanoTime();
      assertTrue(
          dispatcher.enqueue(
              true,
              false,
              "hung",
              "synthesizeToFile",
              () -> {
                started.countDown();
                awaitQuietly(release);
                finished.countDown();
              },
              null,
              timeouts::incrementAndGet));
      long enqueueMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);
      assertTrue("enqueue blocked main thread for " + enqueueMs + " ms", enqueueMs < 200);
      assertTrue(started.await(2, TimeUnit.SECONDS));

      shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(150));
      assertEquals(1, timeouts.get());

      release.countDown();
      assertTrue(finished.await(2, TimeUnit.SECONDS));
    } finally {
      release.countDown();
      dispatcher.shutdown();
    }
  }

  @Test
  public void queueOverflow_evictsOldestFlushableTask() throws Exception {
    Handler handler = new Handler(Looper.getMainLooper());
    TtsBinderDispatcher dispatcher = new TtsBinderDispatcher(handler, 5_000L);
    CountDownLatch started = new CountDownLatch(1);
    CountDownLatch gate = new CountDownLatch(1);
    AtomicInteger dropped = new AtomicInteger();

    try {
      dispatcher.enqueue(
          false,
          false,
          "blocker",
          "cmd",
          () -> {
            started.countDown();
            awaitQuietly(gate);
          },
          null,
          null);
      assertTrue(started.await(2, TimeUnit.SECONDS));

      for (int i = 0; i < TtsBinderDispatcher.MAX_QUEUED_TASKS + 5; i++) {
        dispatcher.enqueue(
            true, false, "u" + i, "speak", () -> {}, dropped::incrementAndGet, null);
      }
      shadowOf(Looper.getMainLooper()).idle();
      assertEquals(5, dropped.get());
    } finally {
      gate.countDown();
      dispatcher.shutdown();
    }
  }

  @Test
  public void lateCompletionAfterTimeout_runsNextTaskAndDoesNotRefireTimeout() throws Exception {
    Handler handler = new Handler(Looper.getMainLooper());
    TtsBinderDispatcher dispatcher = new TtsBinderDispatcher(handler, 100L);
    CountDownLatch started = new CountDownLatch(1);
    CountDownLatch release = new CountDownLatch(1);
    CountDownLatch nextDone = new CountDownLatch(1);
    AtomicInteger timeouts = new AtomicInteger();

    try {
      assertTrue(
          dispatcher.enqueue(
              true,
              false,
              "hung",
              "synthesizeToFile",
              () -> {
                started.countDown();
                awaitQuietly(release);
              },
              null,
              timeouts::incrementAndGet));
      assertTrue(started.await(2, TimeUnit.SECONDS));

      assertTrue(
          dispatcher.enqueue(
              true, false, "next", "speak", nextDone::countDown, null, timeouts::incrementAndGet));

      shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(150));
      assertEquals(1, timeouts.get());

      release.countDown();
      assertTrue(nextDone.await(2, TimeUnit.SECONDS));

      // Advance virtual time only after the worker has removed the second call's timeout.
      CountDownLatch cleanedUp = new CountDownLatch(1);
      assertTrue(dispatcher.enqueue(false, false, null, "barrier", cleanedUp::countDown, null, null));
      assertTrue(cleanedUp.await(2, TimeUnit.SECONDS));

      shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(200));
      assertEquals(1, timeouts.get());
    } finally {
      release.countDown();
      dispatcher.shutdown();
    }
  }

  private static void awaitQuietly(CountDownLatch latch) {
    try {
      latch.await(3, TimeUnit.SECONDS);
    } catch (InterruptedException ignored) {
      Thread.currentThread().interrupt();
    }
  }
}
