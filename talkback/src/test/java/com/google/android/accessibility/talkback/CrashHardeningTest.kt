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

package com.google.android.accessibility.talkback

import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Rect
import android.os.UserManager
import android.view.WindowManager
import com.google.android.accessibility.talkback.Feedback.AdjustVolume.StreamType
import com.google.android.accessibility.talkback.actor.VolumeAdjustor
import com.google.android.accessibility.talkback.actor.gemini.AgentModel
import com.google.android.accessibility.talkback.actor.gemini.AgentPermissions
import com.google.android.accessibility.talkback.actor.gemini.AiProvider
import com.google.android.accessibility.talkback.agent.Frame
import com.google.android.accessibility.talkback.camera.CameraFeedbackController
import com.google.android.accessibility.talkback.notifications.NotificationVoice
import com.google.android.accessibility.talkback.remote.RemoteForegroundService
import com.google.android.accessibility.talkback.remote.RemotePrefs
import com.google.android.accessibility.utils.FormFactorUtils
import com.google.android.accessibility.utils.material.A11yAlertDialogWrapper
import com.google.android.accessibility.utils.material.AlertDialogUtils
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class CrashHardeningTest {

  @Test
  @Config(sdk = [26])
  fun volumeAdjustor_onApi26_doesNotCrash() {
    val context = RuntimeEnvironment.getApplication()
    FormFactorUtils.initialize(context)
    val adjustor =
      object : VolumeAdjustor(context) {
        fun callReset() = resetVolume()
      }
    adjustor.callReset()
    adjustor.adjustVolume(false, StreamType.STREAM_TYPE_ACCESSIBILITY)
  }

  @Test
  fun directBootLocked_remotePrefsAndAgentPermissionsDoNotThrow() {
    val context = RuntimeEnvironment.getApplication()
    val userManager = context.getSystemService(Context.USER_SERVICE) as UserManager
    shadowOf(userManager).setUserUnlocked(false)

    assertEquals("", RemotePrefs.getAutoConnectKey(context))
    assertEquals("", RemotePrefs.getAutoConnectConfig(context).channelKey)
    assertEquals("", RemotePrefs.getLastManualConfig(context).channelKey)
    assertTrue(RemotePrefs.getTrustedFingerprints(context).isEmpty())
    RemotePrefs.setAutoConnectKey(context, "abc")
    RemotePrefs.clearTrustedFingerprints(context)

    val route = AgentModel.Route(AiProvider.GEMINI, "example.com", "https://example.com", "model", "key")
    assertFalse(AgentPermissions.allowed(context, route, image = false))
    AgentPermissions.allow(context, route, image = false)
    AgentPermissions.revoke(context)
  }

  @Test
  fun safeShow_handlesBadTokenAndInvalidDisplayWithoutRethrowing() {
    val context = RuntimeEnvironment.getApplication()
    val ctor =
      A11yAlertDialogWrapper::class.java.getDeclaredConstructor(AlertDialog::class.java).apply {
        isAccessible = true
      }
    fun throwing(error: RuntimeException) =
      ctor.newInstance(
        object : AlertDialog(context) {
          override fun show() {
            throw error
          }
        }
      )

    assertFalse(AlertDialogUtils.safeShow(null))
    assertFalse(AlertDialogUtils.safeShow(throwing(WindowManager.BadTokenException("gone"))))
    assertFalse(AlertDialogUtils.safeShow(throwing(WindowManager.InvalidDisplayException("removed"))))
  }

  @Test
  fun frameCropAndMatches_handleMismatchedBoundsWithoutThrowing() {
    val small = Bitmap.createBitmap(50, 50, Bitmap.Config.ARGB_8888)
    val frame = Frame(small, Rect(0, 0, 200, 200))
    assertNull(frame.crop(Rect(100, 100, 180, 180)))
    assertFalse(frame.matches(frame, 150, 150))
  }

  @Test
  fun notificationVoiceClampPieceEnd_handlesOverlappingSpans() {
    assertEquals(6, NotificationVoice.clampPieceEnd(start = 6, end = 9, breakStart = 5, textLength = 12))
    assertEquals(10, NotificationVoice.clampPieceEnd(start = 2, end = 15, breakStart = null, textLength = 10))
  }

  @Test
  fun remoteForegroundService_whenInactive_stopsWithoutThrowing() {
    val service = Robolectric.buildService(RemoteForegroundService::class.java).create().get()
    val result = service.onStartCommand(Intent(), 0, 1)
    assertEquals(android.app.Service.START_NOT_STICKY, result)
  }

  @Test
  fun cameraFeedbackController_afterRelease_doesNotThrowRejectedExecution() {
    val context = RuntimeEnvironment.getApplication()
    val controller = CameraFeedbackController(context)
    controller.release()
    controller.playCountdownTick(1)
    controller.playLockChord()
    controller.playAlignmentBeep(0.8f, 5_000L)
  }
}
