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

package com.google.android.accessibility.talkback.eventprocessor

import org.junit.Assert.assertEquals
import org.junit.Test

class PowerKeyTriplePressTest {

  private class Recorder(var interceptAllowed: Boolean = true) : PowerKeyTriplePress.Callbacks {
    val events = mutableListOf<String>()

    override fun onTriplePress() {
      events += "triple"
    }

    override fun emitPower(pressed: Boolean) {
      events += if (pressed) "down" else "up"
    }

    override fun replayTaps(count: Int) {
      events += "replay:$count"
    }

    override fun canIntercept(): Boolean = interceptAllowed
  }

  @Test
  fun singlePress_replayedAfterTimeout() {
    val recorder = Recorder()
    val state = PowerKeyTriplePress(200L, recorder)

    state.onPowerDown(1000L)
    state.onPowerUp(1070L)
    assertEquals(1270L, state.nextDeadlineMs())

    state.advance(1269L)
    assertEquals(emptyList<String>(), recorder.events)

    state.advance(1270L)
    assertEquals(listOf("replay:1"), recorder.events)
    assertEquals(PowerKeyTriplePress.NO_DEADLINE, state.nextDeadlineMs())
  }

  @Test
  fun doublePress_replayedAfterTimeout() {
    val recorder = Recorder()
    val state = PowerKeyTriplePress(200L, recorder)

    state.onPowerDown(1000L)
    state.onPowerUp(1060L)
    state.onPowerDown(1180L)
    state.onPowerUp(1240L)

    state.advance(1440L)
    assertEquals(listOf("replay:2"), recorder.events)
  }

  @Test
  fun triplePress_triggersWithoutReplaying() {
    val recorder = Recorder()
    val state = PowerKeyTriplePress(200L, recorder)

    state.onPowerDown(1000L)
    state.onPowerUp(1060L)
    state.onPowerDown(1150L)
    state.onPowerUp(1210L)
    state.onPowerDown(1300L)
    state.onPowerUp(1360L)

    state.advance(1559L)
    assertEquals(emptyList<String>(), recorder.events)

    state.advance(1560L)
    assertEquals(listOf("triple"), recorder.events)
  }

  @Test
  fun fourthAndFifthPress_forwardAllForEmergencySos() {
    val recorder = Recorder()
    val state = PowerKeyTriplePress(200L, recorder)

    state.onPowerDown(1000L)
    state.onPowerUp(1050L)
    state.onPowerDown(1120L)
    state.onPowerUp(1170L)
    state.onPowerDown(1240L)
    state.onPowerUp(1290L)
    // Fourth press within timeout cancels triple-press and forwards the whole sequence.
    state.onPowerDown(1380L)
    state.onPowerUp(1430L)
    state.onPowerDown(1520L)
    state.onPowerUp(1570L)
    state.advance(3000L)

    assertEquals(listOf("replay:3", "down", "up", "down", "up"), recorder.events)
  }

  @Test
  fun longPress_escalatesToLiveForwarding() {
    val recorder = Recorder()
    val state = PowerKeyTriplePress(200L, recorder)

    state.onPowerDown(1000L)
    state.advance(1199L)
    assertEquals(emptyList<String>(), recorder.events)

    state.advance(1200L)
    assertEquals(listOf("down"), recorder.events)

    state.onPowerUp(1900L)
    assertEquals(listOf("down", "up"), recorder.events)
  }

  @Test
  fun otherKeyDownWhilePowerHeld_escalatesImmediatelyForCombo() {
    val recorder = Recorder()
    val state = PowerKeyTriplePress(200L, recorder)

    state.onPowerDown(1000L)
    state.onOtherKeyDown(1040L)
    assertEquals(listOf("down"), recorder.events)

    state.onPowerUp(1300L)
    assertEquals(listOf("down", "up"), recorder.events)
  }

  @Test
  fun callActive_passesThroughImmediately() {
    val recorder = Recorder(interceptAllowed = false)
    val state = PowerKeyTriplePress(200L, recorder)

    state.onPowerDown(1000L)
    state.onPowerUp(1050L)
    state.onPowerDown(1100L)
    state.onPowerUp(1150L)
    state.onPowerDown(1200L)
    state.onPowerUp(1250L)
    state.advance(2000L)

    assertEquals(listOf("down", "up", "down", "up", "down", "up"), recorder.events)
  }

  @Test
  fun releaseOnStop_releasesForwardedKey() {
    val recorder = Recorder()
    val state = PowerKeyTriplePress(200L, recorder)

    state.onPowerDown(1000L)
    state.advance(1200L)
    state.releaseOnStop()

    assertEquals(listOf("down", "up"), recorder.events)
  }

  @Test
  fun customTimeout_150ms_isRespected() {
    val recorder = Recorder()
    val state = PowerKeyTriplePress(150L, recorder)

    state.onPowerDown(1000L)
    state.onPowerUp(1050L)
    state.onPowerDown(1150L)
    state.onPowerUp(1200L)
    state.onPowerDown(1300L)
    state.onPowerUp(1350L)

    state.advance(1499L)
    assertEquals(emptyList<String>(), recorder.events)
    state.advance(1500L)
    assertEquals(listOf("triple"), recorder.events)
  }
}
