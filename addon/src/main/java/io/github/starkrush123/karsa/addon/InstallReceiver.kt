/*
 * Copyright 2026 SandFly contributors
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

package io.github.starkrush123.karsa.addon

import android.content.ActivityNotFoundException
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.os.Build
import android.util.Log
import android.widget.Toast

/** Receives the status of an update's install session. */
class InstallReceiver : BroadcastReceiver() {
  override fun onReceive(context: Context, intent: Intent) {
    val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)
    val sessionId = intent.getIntExtra(PackageInstaller.EXTRA_SESSION_ID, 0)
    val statusMessage = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE)
    when (status) {
      PackageInstaller.STATUS_PENDING_USER_ACTION -> {
        AddonUpdater.recordUserPrompted(sessionId)
        val confirm =
          if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            intent.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)
          } else {
            @Suppress("DEPRECATION") intent.getParcelableExtra(Intent.EXTRA_INTENT)
          }
        if (confirm == null) {
          if (!AddonUpdater.tryFallbackInstall(context, sessionId)) {
            AddonUpdater.deleteStagedApk(context)
            failed(context, status)
          }
          return
        }
        try {
          // The add-on's screen is in front, which lets it open Android's confirmation.
          context.startActivity(confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (e: ActivityNotFoundException) {
          if (!AddonUpdater.tryFallbackInstall(context, sessionId)) {
            AddonUpdater.deleteStagedApk(context)
            failed(context, status)
          }
        }
      }
      // Android stops the add-on to replace it.
      PackageInstaller.STATUS_SUCCESS -> AddonUpdater.deleteStagedApk(context)
      PackageInstaller.STATUS_FAILURE_ABORTED -> {
        if (
          AddonUpdater.shouldFallbackToSystemInstaller(
            status,
            statusMessage,
            AddonUpdater.wasUserPrompted(sessionId),
          ) && AddonUpdater.tryFallbackInstall(context, sessionId)
        ) {
          return
        }
        AddonUpdater.deleteStagedApk(context)
      }
      else -> {
        if (
          AddonUpdater.shouldFallbackToSystemInstaller(
            status,
            statusMessage,
            AddonUpdater.wasUserPrompted(sessionId),
          ) && AddonUpdater.tryFallbackInstall(context, sessionId)
        ) {
          return
        }
        AddonUpdater.deleteStagedApk(context)
        Log.w("KarsaAddonUpdate", "Install status $status: $statusMessage")
        failed(context, status)
      }
    }
  }

  private fun failed(context: Context, @Suppress("UNUSED_PARAMETER") status: Int) {
    Toast.makeText(context, R.string.addon_update_failed, Toast.LENGTH_LONG).show()
  }
}
