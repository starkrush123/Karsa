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

package com.google.android.accessibility.braille.common

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class BrailleUserPreferencesOrientationLockTest {

  @Test
  fun writePhoneOrientationLock_appliesToBothTabletopAndScreenAway() {
    val context = RuntimeEnvironment.getApplication()
    assertEquals(-1, BrailleUserPreferences.readPhoneOrientationLock(context))

    BrailleUserPreferences.writePhoneOrientationLock(context, 1)
    assertEquals(1, BrailleUserPreferences.readPhoneOrientationLock(context))
    assertEquals(1, BrailleUserPreferences.readOrientationLock(context, /* tablet= */ false, /* tabletop= */ false))
    assertEquals(1, BrailleUserPreferences.readOrientationLock(context, /* tablet= */ false, /* tabletop= */ true))

    BrailleUserPreferences.writePhoneOrientationLock(context, 0)
    assertEquals(0, BrailleUserPreferences.readPhoneOrientationLock(context))
    assertEquals(0, BrailleUserPreferences.readOrientationLock(context, /* tablet= */ false, /* tabletop= */ false))
    assertEquals(0, BrailleUserPreferences.readOrientationLock(context, /* tablet= */ false, /* tabletop= */ true))

    BrailleUserPreferences.writePhoneOrientationLock(context, -1)
    assertEquals(-1, BrailleUserPreferences.readPhoneOrientationLock(context))
    assertEquals(-1, BrailleUserPreferences.readOrientationLock(context, /* tablet= */ false, /* tabletop= */ true))
  }

  @Test
  fun readPhoneOrientationLock_fallsBackToLegacyTabletopLock() {
    val context = RuntimeEnvironment.getApplication()
    BrailleUserPreferences.writePhoneOrientationLock(context, -1)
    BrailleUserPreferences.writeOrientationLock(context, /* tablet= */ false, /* tabletop= */ true, 0)

    assertEquals(0, BrailleUserPreferences.readPhoneOrientationLock(context))
  }

  @Test
  fun isPhoneOrientationLockKey_matchesPhoneKeysOnly() {
    val context = RuntimeEnvironment.getApplication()
    val base = context.getString(R.string.pref_brailleime_orientation_lock)

    assertTrue(BrailleUserPreferences.isPhoneOrientationLockKey(context, base + "_phone_screen_away"))
    assertTrue(BrailleUserPreferences.isPhoneOrientationLockKey(context, base + "_phone_tabletop"))
    assertFalse(BrailleUserPreferences.isPhoneOrientationLockKey(context, base + "_tablet_tabletop"))
    assertFalse(BrailleUserPreferences.isPhoneOrientationLockKey(context, "unrelated_key"))
  }
}
