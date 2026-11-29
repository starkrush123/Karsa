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

package com.google.android.accessibility.talkback.permission

import android.Manifest.permission
import android.content.Intent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** Asking for a permission from the service must never leave a screen that crashes or stays. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PermissionRequestActivityTest {

  private fun activity(vararg permissions: String): PermissionRequestActivity =
    Robolectric.buildActivity(
        PermissionRequestActivity::class.java,
        Intent()
          .putExtra(PermissionRequestActivity.PERMISSIONS, arrayOf(*permissions))
          .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
      )
      .create()
      .resume()
      .get()

  @Test
  fun aRequestWithoutPermissionsCloses() {
    val activity = activity()

    assertTrue(activity.isFinishing)
  }

  @Test
  fun anAnswerWithoutResultsIsSentAsACancellation() {
    val activity = activity(permission.READ_PHONE_STATE)

    activity.onRequestPermissionsResult(1, arrayOf(permission.READ_PHONE_STATE), intArrayOf())

    val answer = shadowOf(activity).broadcastIntents.last()
    assertEquals(PermissionRequestActivity.ACTION_DONE, answer.action)
    assertEquals(0, answer.getIntArrayExtra(PermissionRequestActivity.GRANT_RESULTS)?.size ?: -1)
    assertTrue(activity.isFinishing)
  }

  @Test
  fun anAnswerWithoutPermissionNamesIsSentAsACancellation() {
    val activity = activity(permission.READ_PHONE_STATE)

    activity.onRequestPermissionsResult(1, arrayOf(), intArrayOf())

    val answer = shadowOf(activity).broadcastIntents.last()
    assertEquals(0, answer.getStringArrayExtra(PermissionRequestActivity.PERMISSIONS)?.size ?: -1)
    assertEquals(0, answer.getIntArrayExtra(PermissionRequestActivity.GRANT_RESULTS)?.size ?: -1)
  }
}
