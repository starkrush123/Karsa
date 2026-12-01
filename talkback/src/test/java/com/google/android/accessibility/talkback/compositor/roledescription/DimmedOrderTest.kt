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

package com.google.android.accessibility.talkback.compositor.roledescription

import com.google.android.accessibility.talkback.compositor.CompositorUtils
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class DimmedOrderTest {

  @After
  fun tearDown() {
    CompositorUtils.setRoleWithoutPause(false)
  }

  @Test
  fun dimmedButtonSpeaksNameDimmedRole() {
    assertEquals(
      "OK, dimmed, button",
      RoleDescriptionExtractor.joinInOrder(
          RoleDescriptionExtractor.DESC_ORDER_STATE_NAME_ROLE_POSITION,
          "OK",
          "button",
          "",
          "dimmed",
        )
        .toString(),
    )
    assertEquals(
      "OK, dimmed, button",
      RoleDescriptionExtractor.joinInOrder(
          RoleDescriptionExtractor.DESC_ORDER_NAME_ROLE_STATE_POSITION,
          "OK",
          "button",
          "",
          "dimmed",
        )
        .toString(),
    )
    assertEquals(
      "OK, dimmed, button",
      RoleDescriptionExtractor.joinInOrder(
          RoleDescriptionExtractor.DESC_ORDER_NAME_STATE_ROLE_POSITION,
          "OK",
          "button",
          "",
          "dimmed",
        )
        .toString(),
    )
  }

  @Test
  fun dimmedSwitchKeepsDimmedImmediatelyBeforeRole() {
    assertEquals(
      "Off, Wi-Fi, dimmed, switch",
      RoleDescriptionExtractor.joinInOrder(
          RoleDescriptionExtractor.DESC_ORDER_STATE_NAME_ROLE_POSITION,
          "Wi-Fi",
          "switch",
          "Off",
          "dimmed",
        )
        .toString(),
    )
    assertEquals(
      "Wi-Fi, dimmed, switch, Off",
      RoleDescriptionExtractor.joinInOrder(
          RoleDescriptionExtractor.DESC_ORDER_NAME_ROLE_STATE_POSITION,
          "Wi-Fi",
          "switch",
          "Off",
          "dimmed",
        )
        .toString(),
    )
    assertEquals(
      "Wi-Fi, Off, dimmed, switch",
      RoleDescriptionExtractor.joinInOrder(
          RoleDescriptionExtractor.DESC_ORDER_NAME_STATE_ROLE_POSITION,
          "Wi-Fi",
          "switch",
          "Off",
          "dimmed",
        )
        .toString(),
    )
  }

  @Test
  fun dimmedWithoutRoleFollowsName() {
    assertEquals(
      "Unavailable, dimmed",
      RoleDescriptionExtractor.joinInOrder(
          RoleDescriptionExtractor.DESC_ORDER_STATE_NAME_ROLE_POSITION,
          "Unavailable",
          "",
          "",
          "dimmed",
        )
        .toString(),
    )
  }

  @Test
  fun dimmedButtonKeepsClearSeparatorsWhenRoleWithoutPauseIsEnabled() {
    CompositorUtils.setRoleWithoutPause(true)
    assertEquals(
      "OK, dimmed, button",
      RoleDescriptionExtractor.joinInOrder(
          RoleDescriptionExtractor.DESC_ORDER_STATE_NAME_ROLE_POSITION,
          "OK",
          "button",
          "",
          "dimmed",
        )
        .toString(),
    )
  }
}
