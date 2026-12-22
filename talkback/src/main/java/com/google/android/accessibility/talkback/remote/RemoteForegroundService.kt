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

package com.google.android.accessibility.talkback.remote

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import com.google.android.accessibility.talkback.R
import com.google.android.accessibility.talkback.preference.TalkBackPreferencesActivity
import com.google.android.libraries.accessibility.utils.log.LogUtils

/**
 * Foreground service that keeps the TLS connection alive and displays a persistent status
 * notification with instant disconnect and local/remote switch actions.
 */
class RemoteForegroundService : Service() {

  override fun onBind(intent: Intent?): IBinder? = null

  override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
    when (intent?.action) {
      ACTION_DISCONNECT -> {
        RemoteSessionManager.disconnect(applicationContext, announce = true)
        stopSelfResult(startId)
        return START_NOT_STICKY
      }
      ACTION_TOGGLE_CONTROL -> {
        RemoteSessionManager.toggleControlTarget(applicationContext)
      }
    }
    val snap = RemoteSessionManager.getSnapshot()
    if (!snap.isActive) {
      stopSelfResult(startId)
      return START_NOT_STICKY
    }
    try {
      ensureChannel()
      val notification = buildNotification(snap)
      ServiceCompat.startForeground(
        this,
        NOTIFICATION_ID,
        notification,
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
          ServiceInfo.FOREGROUND_SERVICE_TYPE_REMOTE_MESSAGING
        } else {
          0
        },
      )
    } catch (e: Exception) {
      // Background FGS restrictions on Android 12+ and OEMs may refuse promotion.
      LogUtils.w("RemoteForegroundService", "Could not enter foreground: %s", e)
      stopSelfResult(startId)
    }
    return START_NOT_STICKY
  }

  override fun onTimeout(startId: Int, fgsType: Int) {
    ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
    stopSelfResult(startId)
  }

  private fun ensureChannel() {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
    val nm = getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
    if (nm.getNotificationChannel(CHANNEL_ID) != null) return
    val channel =
      NotificationChannel(
        CHANNEL_ID,
        getString(R.string.remote_notification_channel_name),
        NotificationManager.IMPORTANCE_LOW,
      )
    channel.description = getString(R.string.remote_notification_channel_desc)
    nm.createNotificationChannel(channel)
  }

  private fun buildNotification(snapshot: RemoteSessionManager.Snapshot): Notification {
    val contentText =
      when (snapshot.state) {
        RemoteSessionManager.ConnectionState.CONNECTING ->
          when {
            snapshot.waitingForNetwork -> getString(R.string.remote_notif_waiting_for_network)
            snapshot.reconnecting -> getString(R.string.remote_notif_reconnecting)
            else -> getString(R.string.remote_status_connecting)
          }
        RemoteSessionManager.ConnectionState.WAITING_FOR_PEER ->
          getString(R.string.remote_waiting_for_peer)
        RemoteSessionManager.ConnectionState.CONNECTED -> {
          if (snapshot.isLeader) {
            getString(
              if (snapshot.controllingRemote) R.string.remote_notif_controlling_remote
              else R.string.remote_notif_controlling_local
            )
          } else {
            getString(R.string.remote_notif_being_controlled)
          }
        }
        else -> getString(R.string.remote_status_disconnected)
      }

    val openIntent =
      Intent(this, TalkBackPreferencesActivity::class.java).apply {
        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
      }
    val pendingOpen =
      PendingIntent.getActivity(
        this,
        0,
        openIntent,
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
      )

    val disconnectIntent =
      Intent(this, RemoteForegroundService::class.java).setAction(ACTION_DISCONNECT)
    val pendingDisconnect =
      PendingIntent.getService(
        this,
        1,
        disconnectIntent,
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
      )

    val builder =
      NotificationCompat.Builder(this, CHANNEL_ID)
        .setSmallIcon(R.drawable.quantum_gm_ic_accessibility_new_vd_theme_24)
        .setContentTitle(getString(R.string.remote_title))
        .setContentText(contentText)
        .setOngoing(true)
        .setContentIntent(pendingOpen)
        .addAction(0, getString(R.string.remote_action_disconnect), pendingDisconnect)

    if (snapshot.isLeader && snapshot.state == RemoteSessionManager.ConnectionState.CONNECTED) {
      val switchIntent =
        Intent(this, RemoteForegroundService::class.java).setAction(ACTION_TOGGLE_CONTROL)
      val pendingSwitch =
        PendingIntent.getService(
          this,
          2,
          switchIntent,
          PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
      val switchLabel =
        getString(
          if (snapshot.controllingRemote) R.string.remote_action_switch_local
          else R.string.remote_action_switch_remote
        )
      builder.addAction(0, switchLabel, pendingSwitch)
    }

    return builder.build()
  }

  companion object {
    private const val CHANNEL_ID = "karsa_remote_session"
    private const val NOTIFICATION_ID = 41072
    private const val ACTION_DISCONNECT = "io.github.starkrush123.karsa.remote.ACTION_DISCONNECT"
    private const val ACTION_TOGGLE_CONTROL =
      "io.github.starkrush123.karsa.remote.ACTION_TOGGLE_CONTROL"

    fun start(context: Context, snapshot: RemoteSessionManager.Snapshot) {
      if (!snapshot.isActive) return
      val intent = Intent(context, RemoteForegroundService::class.java)
      // Use startService so stopping before promotion never triggers ForegroundServiceDidNotStartInTimeException.
      runCatching { context.startService(intent) }
    }

    fun update(context: Context, snapshot: RemoteSessionManager.Snapshot) {
      if (snapshot.isActive) {
        start(context, snapshot)
      } else {
        stop(context)
      }
    }

    fun stop(context: Context) {
      runCatching { context.stopService(Intent(context, RemoteForegroundService::class.java)) }
    }
  }
}
