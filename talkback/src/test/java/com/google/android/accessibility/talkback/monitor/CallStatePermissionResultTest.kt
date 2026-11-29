/*
 * Copyright 2026 Karsa contributors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 * http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS, WITHOUT
 * WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package com.google.android.accessibility.talkback.monitor

import android.Manifest.permission
import android.content.pm.PackageManager
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The answer to the phone permission request. A cancelled request answers with no results at all,
 * which used to crash the service when read as a result.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class CallStatePermissionResultTest {
  private val phone = arrayOf(permission.READ_PHONE_STATE)

  @Test
  fun anAnswerWithoutResultsIsNotGranted() {
    assertFalse(CallStateMonitor.isGranted(phone, intArrayOf(), permission.READ_PHONE_STATE))
    assertFalse(CallStateMonitor.isGranted(phone, null, permission.READ_PHONE_STATE))
  }

  @Test
  fun anAnswerWithoutPermissionsIsNotGranted() {
    assertFalse(CallStateMonitor.isGranted(null, intArrayOf(), permission.READ_PHONE_STATE))
    assertFalse(CallStateMonitor.isGranted(arrayOf(), intArrayOf(), permission.READ_PHONE_STATE))
  }

  @Test
  fun anAnswerForAnotherPermissionIsNotGranted() {
    assertFalse(
      CallStateMonitor.isGranted(
        arrayOf(permission.POST_NOTIFICATIONS),
        intArrayOf(PackageManager.PERMISSION_GRANTED),
        permission.READ_PHONE_STATE,
      )
    )
  }

  @Test
  fun grantedAndDeniedAreReadFromTheAnswer() {
    assertTrue(
      CallStateMonitor.isGranted(
        phone,
        intArrayOf(PackageManager.PERMISSION_GRANTED),
        permission.READ_PHONE_STATE,
      )
    )
    assertFalse(
      CallStateMonitor.isGranted(
        phone,
        intArrayOf(PackageManager.PERMISSION_DENIED),
        permission.READ_PHONE_STATE,
      )
    )
  }
}
