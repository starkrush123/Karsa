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
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.content.pm.ResolveInfo
import android.net.Uri
import com.google.android.accessibility.talkback.R
import com.google.android.accessibility.talkback.migration.AppIdMove
import com.google.android.accessibility.talkback.migration.AppIdMove.InstallKind
import com.google.android.accessibility.utils.FormFactorUtils
import com.google.android.accessibility.utils.SharedPreferencesUtils
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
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
    assertEquals(listOf("pref_check_for_updates", "pref_auto_update_check", "pref_auto_install", "pref_play_installer"), keys)
  }

  @Test
  fun automaticInstall_defaultsOnAndRespectsBothSwitches() {
    val context = RuntimeEnvironment.getApplication()
    FormFactorUtils.initialize(context)
    val prefs = SharedPreferencesUtils.getSharedPreferences(context)
    assertTrue(Updater.autoInstall(context))
    prefs.edit().putBoolean("pref_auto_update_check", false).apply()
    assertFalse(Updater.autoInstall(context))
    prefs.edit().putBoolean("pref_auto_update_check", true).putBoolean("pref_auto_install", false).apply()
    assertFalse(Updater.autoInstall(context))
  }

  @Test
  fun automaticInstall_requiresExactNewerVersion() {
    assertTrue(Updater.matchesBuild(100000042L, 42, 41))
    assertFalse(Updater.matchesBuild(100000042L, 42, 42))
    assertFalse(Updater.matchesBuild(100000043L, 42, 41))
    assertFalse(Updater.matchesBuild(100000041L, 41, 42))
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

  @Test
  fun isStockMiuiOrHyperOs_requiresXiaomiHardwareAndMiuiSystemPackage() {
    val context = RuntimeEnvironment.getApplication()
    val shadowPm = shadowOf(context.packageManager)

    // Custom ROM on Xiaomi hardware has no MIUI packages and keeps silent updates.
    assertFalse(Updater.isStockMiuiOrHyperOs(context, manufacturer = "Xiaomi", brand = "POCO"))
    assertFalse(Updater.isStockMiuiOrHyperOs(context, manufacturer = "Google", brand = "google"))

    shadowPm.installPackage(PackageInfo().apply { packageName = "com.miui.securitycenter" })

    assertTrue(Updater.isStockMiuiOrHyperOs(context, manufacturer = "Xiaomi", brand = "Redmi"))
    assertTrue(Updater.isStockMiuiOrHyperOs(context, manufacturer = "Xiaomi", brand = "POCO"))
    assertFalse(Updater.isStockMiuiOrHyperOs(context, manufacturer = "Google", brand = "google"))
  }

  @Test
  fun shouldFallbackToSystemInstaller_distinguishesSystemRejectionFromUserCancel() {
    assertTrue(
      Updater.shouldFallbackToSystemInstaller(
        status = PackageInstaller.STATUS_FAILURE_ABORTED,
        statusMessage = "INSTALL_FAILED_ABORTED: Permission denied",
        userWasPrompted = false,
      )
    )
    assertTrue(
      Updater.shouldFallbackToSystemInstaller(
        status = PackageInstaller.STATUS_FAILURE,
        statusMessage = "INSTALL_FAILED_ABORTED: Permission denied",
        userWasPrompted = false,
      )
    )
    assertTrue(
      Updater.shouldFallbackToSystemInstaller(
        status = PackageInstaller.STATUS_FAILURE_ABORTED,
        statusMessage = null,
        userWasPrompted = false,
      )
    )
    assertFalse(
      Updater.shouldFallbackToSystemInstaller(
        status = PackageInstaller.STATUS_FAILURE_ABORTED,
        statusMessage = null,
        userWasPrompted = true,
      )
    )
    assertFalse(
      Updater.shouldFallbackToSystemInstaller(
        status = PackageInstaller.STATUS_FAILURE_CONFLICT,
        statusMessage = "INSTALL_FAILED_UPDATE_INCOMPATIBLE",
        userWasPrompted = false,
      )
    )
    assertFalse(
      Updater.shouldFallbackToSystemInstaller(
        status = PackageInstaller.STATUS_SUCCESS,
        statusMessage = null,
        userWasPrompted = false,
      )
    )
  }

  @Test
  fun buildSystemInstallerIntent_prefersExportedSystemInstallerAndGrantsReadUriPermission() {
    val context = RuntimeEnvironment.getApplication()
    val apkUri = Uri.parse("content://${context.packageName}.providers.FileProvider/updates/karsa.apk")

    val fallback = Updater.buildSystemInstallerIntent(context, apkUri)
    assertEquals(Intent.ACTION_VIEW, fallback.action)
    assertNull(fallback.component)
    assertTrue((fallback.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION) != 0)
    assertTrue((fallback.flags and Intent.FLAG_ACTIVITY_NEW_TASK) != 0)

    val systemResolve =
      ResolveInfo().apply {
        activityInfo =
          ActivityInfo().apply {
            packageName = "com.miui.global.packageinstaller"
            name = "com.android.packageinstaller.InstallStart"
            exported = true
            applicationInfo =
              ApplicationInfo().apply {
                packageName = "com.miui.global.packageinstaller"
                flags = ApplicationInfo.FLAG_SYSTEM
              }
          }
      }
    val matchIntent =
      Intent(Intent.ACTION_INSTALL_PACKAGE)
        .setDataAndType(apkUri, "application/vnd.android.package-archive")
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
    shadowOf(context.packageManager).addResolveInfoForIntent(matchIntent, systemResolve)

    val resolved = Updater.buildSystemInstallerIntent(context, apkUri)
    assertEquals("com.miui.global.packageinstaller", resolved.component?.packageName)
    assertEquals("com.android.packageinstaller.InstallStart", resolved.component?.className)
    assertTrue((resolved.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION) != 0)
  }
}
