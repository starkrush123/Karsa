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

package com.google.android.accessibility.talkback.remote

import android.content.Context
import android.view.KeyEvent
import com.google.android.accessibility.talkback.R
import com.google.android.accessibility.utils.FormFactorUtils
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class RemoteInputInterceptorTest {

  private lateinit var context: Context

  @Before
  fun setUp() {
    context = RuntimeEnvironment.getApplication()
    FormFactorUtils.initialize(context)
    RemoteInputInterceptor.reset()
    RemoteInputInterceptor.setExecutingRemoteGesture(false)
    RemotePrefs.setEnabled(context, false)
  }

  @Test
  fun disabledRemoteDoesNotInterceptGestures() {
    val quickKey = context.getString(R.string.pref_shortcut_1finger_4tap_key)
    RemotePrefs.setQuickConnectGestureKey(context, quickKey)
    assertFalse(RemoteInputInterceptor.onGesture(context, 42, quickKey))
  }

  @Test
  fun executingRemoteGestureGuardPreventsReinterception() {
    RemotePrefs.setEnabled(context, true)
    val quickKey = context.getString(R.string.pref_shortcut_1finger_4tap_key)
    RemotePrefs.setQuickConnectGestureKey(context, quickKey)
    RemoteInputInterceptor.setExecutingRemoteGesture(true)
    try {
      assertFalse(RemoteInputInterceptor.onGesture(context, 42, quickKey))
    } finally {
      RemoteInputInterceptor.setExecutingRemoteGesture(false)
    }
  }

  @Test
  fun androidKeyCodeToVkMapsStandardKeys() {
    assertEquals(0x0D, RemoteInputInterceptor.androidKeyCodeToVk(KeyEvent.KEYCODE_ENTER))
    assertEquals(0x08, RemoteInputInterceptor.androidKeyCodeToVk(KeyEvent.KEYCODE_DEL))
    assertEquals(0x26, RemoteInputInterceptor.androidKeyCodeToVk(KeyEvent.KEYCODE_DPAD_UP))
    assertEquals(0x41, RemoteInputInterceptor.androidKeyCodeToVk(KeyEvent.KEYCODE_A))
    assertEquals(0x7A, RemoteInputInterceptor.androidKeyCodeToVk(KeyEvent.KEYCODE_F11))
    assertTrue(RemoteInputInterceptor.androidKeyCodeToVk(KeyEvent.KEYCODE_9) == 0x39)
  }
}
