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

package com.google.android.accessibility.talkback.update

import android.Manifest
import android.content.pm.PackageManager
import com.google.android.accessibility.talkback.R
import com.google.android.accessibility.talkback.migration.AppIdMove
import com.google.android.accessibility.talkback.migration.AppIdMove.InstallKind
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
class UpdaterDefaultsTest {
  @Test
  fun devBuilds_areAlwaysCheckedWithoutAToggle() {
    val context = RuntimeEnvironment.getApplication()
    assertTrue(UpdateChecker.checkedReleaseUrls().contains(UpdateChecker.DEV_RELEASE_URL))
    assertTrue(UpdateChecker.checkedReleaseUrls().contains(UpdateChecker.STABLE_RELEASE_URL))
    val parser = context.resources.getXml(R.xml.updates_preferences)
    val keys = mutableListOf<String>()
    while (parser.next() != org.xmlpull.v1.XmlPullParser.END_DOCUMENT) {
      if (parser.eventType == org.xmlpull.v1.XmlPullParser.START_TAG) {
        val keyResId =
          parser.getAttributeResourceValue("http://schemas.android.com/apk/res/android", "key", 0)
        if (keyResId != 0) keys.add(context.getString(keyResId))
      }
    }
    assertFalse(keys.contains("pref_dev_builds"))
    assertEquals(listOf("pref_check_for_updates", "pref_auto_update_check", "pref_play_installer"), keys)
  }

  @Test
  fun appIdMove_certMatchesKarsaReleaseKey() {
    assertEquals(
      "095b391cae2da1c3ab5f05c14e7777fb090c47355c311e8062e7a64545e5406f",
      AppIdMove.NEW_CERT_SHA256,
    )
  }

  @Test
  fun manifest_declaresSilentUpdatePermission() {
    val context = RuntimeEnvironment.getApplication()
    val info =
      context.packageManager.getPackageInfo(
        context.packageName,
        PackageManager.GET_PERMISSIONS,
      )
    val permissions = info.requestedPermissions?.toSet().orEmpty()
    assertTrue(permissions.contains(Manifest.permission.REQUEST_INSTALL_PACKAGES))
    assertTrue(permissions.contains(Manifest.permission.UPDATE_PACKAGES_WITHOUT_USER_ACTION))
  }

  @Test
  fun abandonStaleSessions_clearsPendingSessionsBeforeCreatingNewSession() {
    val context = RuntimeEnvironment.getApplication()
    val installer = context.packageManager.packageInstaller
    val staleParams = Updater.createInstallSessionParams(context.packageName, InstallKind.UPDATE)
    val staleId = installer.createSession(staleParams)
    assertTrue(installer.mySessions.any { it.sessionId == staleId })

    Updater.abandonStaleSessions(installer)
    assertTrue(installer.mySessions.isEmpty())

    val freshId =
      installer.createSession(
        Updater.createInstallSessionParams(AppIdMove.NEW_PACKAGE, InstallKind.MOVE)
      )
    assertTrue(installer.mySessions.any { it.sessionId == freshId })
  }
}
