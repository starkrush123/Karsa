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

package com.google.android.accessibility.talkback

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.AccessibilityServiceInfo
import com.google.android.accessibility.braille.interfaces.TalkBackForBrailleIme
import com.google.android.accessibility.utils.FormFactorUtils
import com.google.android.accessibility.utils.ServiceStateListener
import com.google.android.accessibility.utils.SharedPreferencesUtils
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowAccessibilityService
import org.robolectric.util.ReflectionHelpers

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class TalkBackServiceBeforeConnectTest {
  @Test
  fun noExitControllerBeforeTheServiceIsConnected() {
    val service = Robolectric.buildService(TalkBackService::class.java).create().get()

    assertNull(service.talkBackExitController)
  }

  @Implements(AccessibilityService::class)
  class TouchServiceShadow : ShadowAccessibilityService() {
    private var info = AccessibilityServiceInfo()
    var eventsAtTouchRequest: Int? = null

    @Implementation
    protected fun getServiceInfo() = info

    @Implementation
    protected fun setServiceInfo(value: AccessibilityServiceInfo) {
      info = value
      if ((value.flags and AccessibilityServiceInfo.FLAG_REQUEST_TOUCH_EXPLORATION_MODE) != 0 &&
        eventsAtTouchRequest == null) {
        eventsAtTouchRequest = value.eventTypes
      }
    }
  }

  @Test
  @Config(shadows = [TouchServiceShadow::class])
  fun resumeRestoresEventsBeforeRequestingTouchExploration() {
    val service = Robolectric.buildService(TalkBackService::class.java).create().get()
    FormFactorUtils.initialize(service)
    ReflectionHelpers.setField(service, "prefs", SharedPreferencesUtils.getSharedPreferences(service))
    ReflectionHelpers.setField(service, "serviceState", ServiceStateListener.SERVICE_STATE_ACTIVE)
    ReflectionHelpers.setField(service, "isTouchInteracting", true)
    ReflectionHelpers.setField(service, "useServiceGestureDetection", false)
    ReflectionHelpers.setField(
      service, "brailleImeForTalkBackProvider", TalkBackForBrailleIme.BrailleImeForTalkBackProvider { null }
    )
    ReflectionHelpers.callInstanceMethod<Void>(
      service, "onPauseChanged", ReflectionHelpers.ClassParameter.from(Boolean::class.javaPrimitiveType!!, false)
    )
    val shadow = Shadow.extract<TouchServiceShadow>(service)
    assertNotEquals(0, shadow.eventsAtTouchRequest ?: 0)
    assertFalse(ReflectionHelpers.getField(service, "isTouchInteracting"))
  }
}
