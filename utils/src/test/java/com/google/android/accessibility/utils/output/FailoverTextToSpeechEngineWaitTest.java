/*
 * Copyright 2026 SandFly contributors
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
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import android.speech.tts.TextToSpeech;
import com.google.android.accessibility.utils.output.FailoverTextToSpeech.EngineHangTracker;
import com.google.android.accessibility.utils.output.FailoverTextToSpeech.UnansweredSpeech;
import org.junit.Test;

/** Checks engine hang waits, late worker posts, and failover escalation. */
public class FailoverTextToSpeechEngineWaitTest {
  @Test
  public void flushes_startTheirOwnWait_untilSeveralGoUnanswered() {
    UnansweredSpeech speech = new UnansweredSpeech();

    assertEquals(0, speech.onSpeech(1000, /* flush= */ true));
    assertEquals(0, speech.onSpeech(2000, /* flush= */ true));
    // The third flush with no report keeps the wait from the first.
    assertEquals(1000, speech.onSpeech(3000, /* flush= */ true));
    assertEquals(1000, speech.onSpeech(4000, /* flush= */ true));
  }

  @Test
  public void aReport_startsCountingAgain() {
    UnansweredSpeech speech = new UnansweredSpeech();
    speech.onSpeech(1000, /* flush= */ true);
    speech.onSpeech(2000, /* flush= */ true);

    speech.reset();

    assertEquals(0, speech.onSpeech(3000, /* flush= */ true));
    assertEquals(0, speech.onSpeech(4000, /* flush= */ true));
    assertEquals(3000, speech.onSpeech(5000, /* flush= */ true));
  }

  @Test
  public void queuedSpeech_isNotAFlush_butCanBeTheFirstUnanswered() {
    UnansweredSpeech speech = new UnansweredSpeech();

    assertEquals(0, speech.onSpeech(500, /* flush= */ false));
    assertEquals(0, speech.onSpeech(1000, /* flush= */ true));
    assertEquals(0, speech.onSpeech(2000, /* flush= */ true));
    assertEquals(500, speech.onSpeech(3000, /* flush= */ true));
  }

  @Test
  public void engineRespondedBeforeDelayedWatch_neverArmsHangTimer() {
    EngineHangTracker tracker = new EngineHangTracker();
    long gen = tracker.advanceGenerationAndClearPending();

    // Binder callback arrives while the main thread is lagging behind the worker post.
    assertTrue(tracker.onEngineResponded("u1", /* finished= */ true));

    long delay = tracker.onSpeechAccepted(TextToSpeech.QUEUE_FLUSH, "u1", gen, 10_000L);
    assertEquals(-1L, delay);
    assertEquals(0L, tracker.getQuietSince());
    assertNull(tracker.getActiveQuietUtteranceId());
    assertFalse(tracker.hasUnfinished("u1"));
  }

  @Test
  public void engineStartedBeforeDelayedWatch_tracksUnfinishedWithoutArmingHangTimer() {
    EngineHangTracker tracker = new EngineHangTracker();
    long gen = tracker.advanceGenerationAndClearPending();

    assertTrue(tracker.onEngineResponded("u1", /* finished= */ false));

    long delay = tracker.onSpeechAccepted(TextToSpeech.QUEUE_FLUSH, "u1", gen, 10_000L);
    assertEquals(-1L, delay);
    assertEquals(0L, tracker.getQuietSince());
    assertTrue(tracker.hasUnfinished("u1"));
  }

  @Test
  public void stopOrNewFlushBeforeDelayedWatch_ignoresStaleUtterance() {
    EngineHangTracker tracker = new EngineHangTracker();
    long staleGen = tracker.currentGeneration();

    // A stop or newer flush advances the generation before the old post runs.
    tracker.advanceGenerationAndClearPending();

    long delay = tracker.onSpeechAccepted(TextToSpeech.QUEUE_ADD, "old", staleGen, 10_000L);
    assertEquals(-1L, delay);
    assertEquals(0L, tracker.getQuietSince());
    assertFalse(tracker.hasUnfinished("old"));
  }

  @Test
  public void respondedUtteranceCache_staysBounded() {
    EngineHangTracker tracker = new EngineHangTracker();
    for (int i = 0; i < EngineHangTracker.MAX_RESPONDED_UTTERANCES + 50; i++) {
      tracker.onEngineResponded("u" + i, /* finished= */ true);
    }
    assertEquals(EngineHangTracker.MAX_RESPONDED_UTTERANCES, tracker.respondedCount());
  }

  @Test
  public void firstConfirmedHang_restartsPreferredEngineBeforeSwitching() {
    assertFalse(FailoverTextToSpeech.shouldSwitchEngineAfterHang(0, 2));
    assertFalse(FailoverTextToSpeech.shouldSwitchEngineAfterHang(1, 2));
    assertTrue(FailoverTextToSpeech.shouldSwitchEngineAfterHang(2, 2));
    assertFalse(FailoverTextToSpeech.shouldSwitchEngineAfterHang(5, 1));
  }
}
