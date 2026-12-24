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

package com.google.android.accessibility.talkback.actor

import android.content.Context
import android.content.res.Configuration
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.WindowManager
import com.google.android.accessibility.talkback.R
import com.google.android.accessibility.talkback.TalkBackService
import com.google.android.accessibility.talkback.actor.search.SearchScreenOverlay
import com.google.android.accessibility.talkback.labeling.StoragelessLabelManager
import com.google.android.accessibility.utils.AccessibilityWindowInfoUtils.WINDOW_ID_NONE
import com.google.android.accessibility.utils.FocusFinder
import com.google.android.accessibility.utils.FormFactorUtils
import com.google.android.accessibility.utils.SharedPreferencesUtils
import com.google.android.accessibility.utils.monitor.InputDeviceMonitor
import java.lang.reflect.Proxy
import java.time.Duration
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers
import org.robolectric.util.ReflectionHelpers.createNullProxy

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class DimAndSearchOverlayHardeningTest {

  private lateinit var service: TalkBackService
  private val events = mutableListOf<String>()
  private val attachedViews = mutableListOf<View>()
  private var failAddCount = 0
  private var alwaysFailAdd = false

  @Before
  fun setUp() {
    events.clear()
    attachedViews.clear()
    failAddCount = 0
    alwaysFailAdd = false
    val realService = Robolectric.buildService(TalkBackService::class.java).get()
    val wmProxy = fakeWindowManager(realService)
    service =
      object : TalkBackService() {
        override fun getSystemService(name: String): Any? {
          if (name == Context.WINDOW_SERVICE) return wmProxy
          return super.getSystemService(name)
        }
      }
    attachServiceBase(service, realService)
    FormFactorUtils.initialize(service)
  }

  @Test
  fun dimScreenActor_retriesOnTransientBadTokenAndDimsWhenValid() {
    SharedPreferencesUtils.putBooleanPref(
      SharedPreferencesUtils.getSharedPreferences(service),
      service.resources,
      R.string.pref_dim_when_talkback_enabled_key,
      true,
    )
    failAddCount = 2
    val actor =
      DimScreenActor(
        service,
        createNullProxy(DimScreenActor.DimScreenNotifier::class.java),
        Handler(Looper.getMainLooper()),
      )
    val spoken = mutableListOf<String>()
    actor.setPipeline { part ->
      part.failovers().firstOrNull()?.speech()?.text()?.toString()?.let(spoken::add)
      true
    }
    try {
      actor.resume()
      assertFalse(actor.isScreenHidden)

      shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(200))
      assertFalse(actor.isScreenHidden)

      shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(500))
      assertTrue(actor.isScreenHidden)
      assertTrue(spoken.contains(service.getString(R.string.screen_dimmed)))
    } finally {
      actor.shutdown()
    }
  }

  @Test
  fun dimScreenActor_announcesFailureAfterRetriesExhausted() {
    SharedPreferencesUtils.putBooleanPref(
      SharedPreferencesUtils.getSharedPreferences(service),
      service.resources,
      R.string.pref_dim_when_talkback_enabled_key,
      true,
    )
    alwaysFailAdd = true
    val actor =
      DimScreenActor(
        service,
        createNullProxy(DimScreenActor.DimScreenNotifier::class.java),
        Handler(Looper.getMainLooper()),
      )
    val spoken = mutableListOf<String>()
    actor.setPipeline { part ->
      part.failovers().firstOrNull()?.speech()?.text()?.toString()?.let(spoken::add)
      true
    }
    try {
      actor.resume()
      shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(5))
      assertFalse(actor.isScreenHidden)
      assertTrue(spoken.contains(service.getString(R.string.screen_dim_failed)))
    } finally {
      actor.shutdown()
    }
  }

  @Test
  fun dimScreenActor_raiseAndRotateAddReplacementBeforeRemovingPrevious() {
    val actor =
      DimScreenActor(
        service,
        createNullProxy(DimScreenActor.DimScreenNotifier::class.java),
        Handler(Looper.getMainLooper()),
      )
    actor.setPipeline { true }
    try {
      actor.enableDimming()
      assertTrue(actor.isScreenHidden)
      events.clear()

      actor.bringCurtainToFrontIfDimmed()
      assertEquals(listOf("add", "removeImmediate"), events)

      events.clear()
      actor.onConfigurationChanged(Configuration(service.resources.configuration))
      assertEquals(listOf("add", "removeImmediate"), events)
      assertTrue(actor.isScreenHidden)

      // Failed raise keeps the existing curtain attached.
      alwaysFailAdd = true
      events.clear()
      actor.bringCurtainToFrontIfDimmed()
      assertEquals(listOf("add_fail"), events)
      assertTrue(actor.isScreenHidden)
      assertEquals(1, attachedViews.size)
    } finally {
      actor.shutdown()
    }
  }

  @Test
  fun searchScreenOverlay_handlesBadTokenAndDetachesOnInvalidateAndShutdown() {
    alwaysFailAdd = true
    val overlay =
      SearchScreenOverlay(
        service,
        FocusFinder(service),
        StoragelessLabelManager(),
        InputDeviceMonitor(service),
      )
    var attachNotified = 0
    overlay.setOnOverlayAttachedListener { attachNotified++ }

    overlay.show()
    assertFalse(overlay.isVisible)
    assertEquals(WINDOW_ID_NONE, ReflectionHelpers.callInstanceMethod<Int>(overlay, "getOverlayId"))
    assertEquals(0, attachNotified)

    alwaysFailAdd = false
    overlay.show()
    assertTrue(overlay.isVisible)
    assertEquals(1, attachNotified)
    assertEquals(1, attachedViews.size)

    overlay.invalidateUIElements()
    assertFalse(overlay.isVisible)
    assertEquals(0, attachedViews.size)

    overlay.show()
    assertEquals(2, attachNotified)
    assertEquals(1, attachedViews.size)

    overlay.shutdown()
    assertFalse(overlay.isVisible)
    assertEquals(0, attachedViews.size)
  }

  private fun fakeWindowManager(realService: TalkBackService): WindowManager {
    val realWm = realService.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    return Proxy.newProxyInstance(
      WindowManager::class.java.classLoader,
      arrayOf(WindowManager::class.java),
    ) { _, method, args ->
      when (method.name) {
        "addView" -> {
          if (alwaysFailAdd || failAddCount > 0) {
            if (failAddCount > 0) failAddCount--
            events.add("add_fail")
            throw WindowManager.BadTokenException("token invalid")
          }
          events.add("add")
          attachedViews.add(args[0] as View)
          null
        }
        "removeViewImmediate" -> {
          events.add("removeImmediate")
          attachedViews.remove(args[0] as View)
          null
        }
        "removeView" -> {
          events.add("remove")
          attachedViews.remove(args[0] as View)
          null
        }
        "updateViewLayout" -> null
        "getCurrentWindowMetrics" -> realWm.currentWindowMetrics
        "getDefaultDisplay" -> realWm.defaultDisplay
        else -> null
      }
    } as WindowManager
  }

  private fun attachServiceBase(target: TalkBackService, source: TalkBackService) {
    val field = android.content.ContextWrapper::class.java.getDeclaredField("mBase")
    field.isAccessible = true
    field.set(target, source.baseContext)
  }
}
