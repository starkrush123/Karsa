/*
 * Copyright (C) 2023 Google Inc.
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

package com.google.android.accessibility.braille.interfaces;

import com.google.android.accessibility.utils.output.FeedbackController;
import com.google.android.accessibility.utils.output.SpeechController.SpeakOptions;

/** Exposes some TalkBack behavior to BrailleCommon. */
public interface TalkBackForBrailleCommon {
  /** TalkBack provides the ability to speak an announcement. */
  void speak(CharSequence charSequence, int delayMs, SpeakOptions speakOptions);

  /** Speaks deleted text using TalkBack's deletion pitch and phrasing preferences. */
  default void speakDeleted(CharSequence deletedText, int delayMs, SpeakOptions speakOptions) {
    speak(deletedText, delayMs, speakOptions);
  }

  /** Speaks text typed by the braille keyboard and suppresses duplicate echo from the app event. */
  void speakTyped(CharSequence text);

  /** Plays the password typing sound when enabled; returns false to fall back to speech. */
  default boolean playPasswordTypingSound() {
    return playPasswordTypingSound(/* evenIfSoundsOff= */ false, /* withHaptic= */ true);
  }

  /**
   * Plays the password typing sound when allowed; optionally bypasses TalkBack's main sound switch
   * or skips extra haptics when the braille keyboard vibrates on its own.
   */
  default boolean playPasswordTypingSound(boolean evenIfSoundsOff, boolean withHaptic) {
    return false;
  }

  /** Plays the cursor-moved sound when the insertion point moves in a text field. */
  default void playInsertionPointMovedSound() {}

  /** Gets TalkBack's feedback controller. */
  FeedbackController getFeedBackController();
}
