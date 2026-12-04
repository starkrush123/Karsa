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

package com.google.android.accessibility.utils;

import android.os.SystemClock;

/**
 * Karsa's own keyboards, the braille keyboard and handwriting, which take the screen for
 * themselves when they open. While {@link #held} is set, as while the Karsa Pro agent acts, they
 * stay closed when a field gets focus; the keyboard in use doesn't change.
 */
public final class OwnKeyboards {
  private static final long DEFAULT_BRAILLE_FLUSH_SUPPRESS_MS = 450L;
  private static final long DEFAULT_BRAILLE_PASSWORD_SOUND_MS = 600L;

  private OwnKeyboards() {}

  public static volatile boolean held;
  private static volatile long suppressBrailleFlushUntilUptimeMs;
  private static volatile long lastBraillePasswordSoundUptimeMs;

  /** Suppresses redundant text-change echo briefly while buffered braille text flushes to a field. */
  public static void markBrailleBufferedFlush() {
    suppressBrailleFlushUntilUptimeMs =
        SystemClock.uptimeMillis() + DEFAULT_BRAILLE_FLUSH_SUPPRESS_MS;
  }

  /** Whether a text event at {@code eventTimeMs} comes from a buffered braille flush. */
  public static boolean isBrailleBufferedFlush(long eventTimeMs) {
    long until = suppressBrailleFlushUntilUptimeMs;
    return until > 0L && eventTimeMs <= until && SystemClock.uptimeMillis() <= until + 200L;
  }

  /** Records that braille input already played the password typing sound for this keystroke. */
  public static void markBraillePasswordSound() {
    lastBraillePasswordSoundUptimeMs = SystemClock.uptimeMillis();
  }

  /** Whether braille input already played the password typing sound around {@code eventTimeMs}. */
  public static boolean hadRecentBraillePasswordSound(long eventTimeMs) {
    long last = lastBraillePasswordSoundUptimeMs;
    if (last <= 0L) {
      return false;
    }
    long now = SystemClock.uptimeMillis();
    return now - last <= DEFAULT_BRAILLE_PASSWORD_SOUND_MS
        && Math.abs(eventTimeMs - last) <= DEFAULT_BRAILLE_PASSWORD_SOUND_MS;
  }

  /** Resets recent braille password sound state for tests. */
  public static void resetBraillePasswordSoundForTesting() {
    lastBraillePasswordSoundUptimeMs = 0L;
  }
}
