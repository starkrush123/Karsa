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

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.text.InputType
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.preference.Preference
import androidx.preference.PreferenceCategory
import androidx.preference.SwitchPreferenceCompat
import com.google.android.accessibility.talkback.R
import com.google.android.accessibility.talkback.gesture.GestureShortcutMapping
import com.google.android.accessibility.talkback.preference.base.TalkbackBaseFragment

/**
 * Settings screen for Karsa Remote: session status and quick actions, NVDA-parity Auto-Connect
 * settings, global gesture overrides, audio/privacy switches, and trusted TLS fingerprints.
 */
class RemoteSettingsFragment :
  TalkbackBaseFragment(R.xml.remote_preferences), RemoteSessionManager.StateListener {

  override fun getTitle(): CharSequence = getText(R.string.remote_title)

  override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
    super.onCreatePreferences(savedInstanceState, rootKey)
    bindListeners()
    refreshUi(RemoteSessionManager.getSnapshot())
  }

  override fun onStart() {
    super.onStart()
    RemoteSessionManager.addListener(this)
  }

  override fun onResume() {
    super.onResume()
    refreshUi(RemoteSessionManager.getSnapshot())
  }

  override fun onStop() {
    RemoteSessionManager.removeListener(this)
    super.onStop()
  }

  override fun onStateChanged(snapshot: RemoteSessionManager.Snapshot) {
    if (!isAdded) return
    activity?.runOnUiThread {
      if (isAdded) refreshUi(snapshot)
    }
  }

  private fun bindListeners() {
    findSwitch(R.string.pref_remote_enabled_key)?.setOnPreferenceChangeListener { _, value ->
      val ctx = context ?: return@setOnPreferenceChangeListener false
      val enabled = value as? Boolean ?: return@setOnPreferenceChangeListener false
      RemotePrefs.setEnabled(ctx, enabled)
      if (!enabled && RemoteSessionManager.isSessionActive()) {
        RemoteSessionManager.disconnect(ctx, announce = true)
      }
      refreshUi(RemoteSessionManager.getSnapshot(), overrideEnabled = enabled)
      true
    }

    findPreference<Preference>("pref_remote_connect_toggle")?.setOnPreferenceClickListener {
      val ctx = context ?: return@setOnPreferenceClickListener true
      if (RemoteSessionManager.isSessionActive()) {
        RemoteSessionManager.requestDisconnect(ctx, forceImmediate = false)
      } else {
        RemoteDialogActivity.launchConnect(ctx)
      }
      true
    }

    findPreference<Preference>("pref_remote_switch_target")?.setOnPreferenceClickListener {
      context?.let { RemoteSessionManager.toggleControlTarget(it) }
      true
    }

    findPreference<Preference>("pref_remote_mute_toggle")?.setOnPreferenceClickListener {
      context?.let { RemoteSessionManager.toggleMuteRemote(it) }
      true
    }

    findPreference<Preference>("pref_remote_push_clipboard")?.setOnPreferenceClickListener {
      context?.let { RemoteSessionManager.pushClipboard(it) }
      true
    }

    findPreference<Preference>("pref_remote_send_text")?.setOnPreferenceClickListener {
      context?.let { RemoteSessionManager.openSendTextDialog(it) }
      true
    }

    findPreference<Preference>("pref_remote_copy_link")?.setOnPreferenceClickListener {
      context?.let { RemoteSessionManager.copyConnectionLink(it) }
      true
    }

    findSwitch(R.string.pref_remote_autoconnect_key)?.setOnPreferenceChangeListener { _, value ->
      val ctx = context ?: return@setOnPreferenceChangeListener false
      val enabled = value as? Boolean ?: return@setOnPreferenceChangeListener false
      RemotePrefs.setAutoConnectEnabled(ctx, enabled)
      RemoteSessionManager.onAutoConnectSettingChanged(ctx, enabled)
      refreshUi(RemoteSessionManager.getSnapshot(), overrideAutoConnect = enabled)
      true
    }

    findPref(R.string.pref_remote_autoconnect_mode_key)?.setOnPreferenceClickListener {
      showAutoConnectModePicker()
      true
    }

    findPref(R.string.pref_remote_autoconnect_server_key)?.setOnPreferenceClickListener {
      showAutoConnectServerPicker()
      true
    }

    findPref(R.string.pref_remote_autoconnect_host_key)?.setOnPreferenceClickListener {
      showAutoConnectHostDialog()
      true
    }

    findPref(R.string.pref_remote_autoconnect_port_key)?.setOnPreferenceClickListener {
      showAutoConnectPortDialog()
      true
    }

    findPreference<Preference>("pref_remote_autoconnect_key_row")?.setOnPreferenceClickListener {
      showAutoConnectKeyDialog()
      true
    }

    findPreference<Preference>("pref_remote_battery_optimization")?.setOnPreferenceClickListener {
      openBatteryOptimizationSettings()
      true
    }

    findSwitch(R.string.pref_remote_keyboard_mode_key)?.setOnPreferenceChangeListener { _, value ->
      val ctx = context ?: return@setOnPreferenceChangeListener false
      val enabled = value as? Boolean ?: return@setOnPreferenceChangeListener false
      RemotePrefs.setKeyboardModeEnabled(ctx, enabled)
      RemoteSessionManager.onKeyboardModeSettingChanged(ctx, enabled)
      true
    }

    findPreference<Preference>("pref_remote_trusted_fingerprints")?.setOnPreferenceClickListener {
      showTrustedFingerprintsDialog()
      true
    }

    findPreference<Preference>("pref_remote_delete_all_fingerprints")?.setOnPreferenceClickListener {
      showDeleteAllFingerprintsDialog()
      true
    }
  }

  private fun refreshUi(
    snapshot: RemoteSessionManager.Snapshot,
    overrideEnabled: Boolean? = null,
    overrideAutoConnect: Boolean? = null,
  ) {
    val ctx = context ?: return
    val enabled = overrideEnabled ?: RemotePrefs.isEnabled(ctx)
    val autoConnect = overrideAutoConnect ?: RemotePrefs.isAutoConnectEnabled(ctx)

    findPreference<PreferenceCategory>("pref_remote_category_session")?.isVisible = enabled
    findPreference<PreferenceCategory>("pref_remote_category_autoconnect")?.isVisible = enabled
    findPreference<PreferenceCategory>("pref_remote_category_gestures")?.isVisible = enabled
    findPreference<PreferenceCategory>("pref_remote_category_behavior")?.isVisible = enabled
    if (!enabled) return

    // Status row exposes explicit disconnected, connecting, waiting, connected, and error states.
    findPreference<Preference>("pref_remote_status")?.summary = buildStatusSummary(ctx, snapshot)

    findPreference<Preference>("pref_remote_connect_toggle")?.apply {
      setTitle(if (snapshot.isActive) R.string.remote_action_disconnect else R.string.remote_action_connect)
      summary =
        if (snapshot.isActive) {
          snapshot.config?.hostDisplay().orEmpty()
        } else {
          getString(R.string.summary_pref_remote_connect)
        }
    }

    val connectedLeader =
      snapshot.state == RemoteSessionManager.ConnectionState.CONNECTED && snapshot.isLeader
    findPreference<Preference>("pref_remote_switch_target")?.apply {
      isVisible = connectedLeader
      setTitle(
        if (snapshot.controllingRemote) R.string.remote_action_switch_local
        else R.string.remote_action_switch_remote
      )
    }
    findPreference<Preference>("pref_remote_mute_toggle")?.apply {
      isVisible = snapshot.isActive && snapshot.isLeader
      setTitle(if (snapshot.remoteMuted) R.string.remote_action_unmute else R.string.remote_action_mute)
    }
    findPreference<Preference>("pref_remote_push_clipboard")?.isVisible =
      snapshot.state == RemoteSessionManager.ConnectionState.CONNECTED
    findPreference<Preference>("pref_remote_send_text")?.isVisible = connectedLeader
    findPreference<Preference>("pref_remote_copy_link")?.isVisible =
      snapshot.config != null || RemotePrefs.getQuickConnectConfig(ctx) != null

    // NVDA Remote parity: auto-connect fields appear only when Auto-Connect is turned on.
    val autoServer = RemotePrefs.getAutoConnectServerType(ctx)
    val autoRole = RemotePrefs.getAutoConnectRole(ctx)
    findPref(R.string.pref_remote_autoconnect_mode_key)?.apply {
      isVisible = autoConnect
      summary =
        getString(
          if (autoRole == RemotePrefs.Role.FOLLOWER) R.string.remote_role_follower
          else R.string.remote_role_leader
        )
    }
    findPref(R.string.pref_remote_autoconnect_server_key)?.apply {
      isVisible = autoConnect
      summary =
        getString(
          if (autoServer == RemotePrefs.ServerType.LOCAL) R.string.remote_server_local
          else R.string.remote_server_external
        )
    }
    findPref(R.string.pref_remote_autoconnect_host_key)?.apply {
      isVisible = autoConnect && autoServer == RemotePrefs.ServerType.EXTERNAL
      val host = RemotePrefs.getAutoConnectHostRaw(ctx)
      summary = host.ifBlank { getString(R.string.remote_value_not_set) }
    }
    findPref(R.string.pref_remote_autoconnect_port_key)?.apply {
      isVisible = autoConnect && autoServer == RemotePrefs.ServerType.LOCAL
      val port = RemotePrefs.getAutoConnectPort(ctx)
      val ip = LocalRelayServer.findLocalIpv4Address()
      summary =
        if (ip != null) getString(R.string.remote_port_with_ip_summary, port, ip)
        else port.toString()
    }
    findPreference<Preference>("pref_remote_autoconnect_key_row")?.apply {
      isVisible = autoConnect
      val key = RemotePrefs.getAutoConnectKey(ctx)
      summary =
        if (key.isNotEmpty()) getString(R.string.remote_key_saved_summary)
        else getString(R.string.remote_value_not_set)
    }
    findPreference<Preference>("pref_remote_battery_optimization")?.apply {
      isVisible = autoConnect
      val pm = ctx.getSystemService(Context.POWER_SERVICE) as? PowerManager
      val unrestricted = pm?.isIgnoringBatteryOptimizations(ctx.packageName) == true
      summary =
        getString(
          if (unrestricted) R.string.summary_pref_remote_battery_unrestricted
          else R.string.summary_pref_remote_battery_optimized
        )
    }

    // Global gestures section: read-only summary reflecting the live gesture in Gestures/Commands.
    val mapping = GestureShortcutMapping(ctx)
    val switchGestureLabel =
      mapping.getGestureFromActionKey(ctx.getString(R.string.shortcut_value_remote_toggle_control))
        ?: ctx.getString(R.string.remote_gesture_unassigned)
    findPreference<Preference>("pref_remote_switch_gesture_info")?.summary =
      getString(R.string.summary_pref_remote_switch_gesture, switchGestureLabel)

    val connectGestureLabel =
      mapping.getGestureFromActionKey(ctx.getString(R.string.shortcut_value_remote_toggle_connection))
        ?: ctx.getString(R.string.remote_gesture_unassigned)
    findPreference<Preference>("pref_remote_connect_gesture_info")?.summary =
      getString(R.string.summary_pref_remote_quick_connect_gesture, connectGestureLabel)

    findSwitch(R.string.pref_remote_forward_explore_key)?.isVisible =
      Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU

    // Trusted TLS fingerprints rows appear only when at least one fingerprint is saved.
    val trusted = RemotePrefs.getTrustedFingerprints(ctx)
    findPreference<Preference>("pref_remote_trusted_fingerprints")?.apply {
      isVisible = trusted.isNotEmpty()
      summary =
        resources.getQuantityString(R.plurals.remote_trusted_fingerprints_count, trusted.size, trusted.size)
    }
    findPreference<Preference>("pref_remote_delete_all_fingerprints")?.isVisible = trusted.isNotEmpty()
  }

  private fun buildStatusSummary(ctx: Context, snap: RemoteSessionManager.Snapshot): String =
    when (snap.state) {
      RemoteSessionManager.ConnectionState.DISCONNECTED ->
        ctx.getString(R.string.remote_status_disconnected_detail)
      RemoteSessionManager.ConnectionState.CONNECTING ->
        when {
          snap.waitingForNetwork -> ctx.getString(R.string.remote_status_waiting_network_detail)
          snap.reconnecting ->
            ctx.getString(R.string.remote_status_reconnecting_detail, snap.config?.hostDisplay().orEmpty())
          else ->
            ctx.getString(R.string.remote_status_connecting_detail, snap.config?.hostDisplay().orEmpty())
        }
      RemoteSessionManager.ConnectionState.WAITING_FOR_PEER ->
        ctx.getString(R.string.remote_status_waiting_detail, snap.config?.hostDisplay().orEmpty())
      RemoteSessionManager.ConnectionState.CONNECTED -> {
        val pluralRes =
          if (snap.isLeader) {
            if (snap.controllingRemote) R.plurals.remote_status_connected_leader_remote
            else R.plurals.remote_status_connected_leader_local
          } else {
            R.plurals.remote_status_connected_follower
          }
        ctx.resources.getQuantityString(pluralRes, snap.peerCount, snap.peerCount)
      }
      RemoteSessionManager.ConnectionState.ERROR ->
        ctx.getString(
          R.string.remote_status_error_detail,
          snap.lastError ?: ctx.getString(R.string.remote_error_connection_lost),
        )
    }

  private fun showAutoConnectModePicker() {
    val ctx = context ?: return
    val items = arrayOf(getString(R.string.remote_role_follower), getString(R.string.remote_role_leader))
    val current = if (RemotePrefs.getAutoConnectRole(ctx) == RemotePrefs.Role.FOLLOWER) 0 else 1
    AlertDialog.Builder(ctx)
      .setTitle(R.string.title_pref_remote_autoconnect_mode)
      .setSingleChoiceItems(items, current) { dialog, which ->
        RemotePrefs.setAutoConnectRole(
          ctx,
          if (which == 0) RemotePrefs.Role.FOLLOWER else RemotePrefs.Role.LEADER,
        )
        refreshUi(RemoteSessionManager.getSnapshot())
        dialog.dismiss()
      }
      .setNegativeButton(android.R.string.cancel, null)
      .show()
  }

  private fun showAutoConnectServerPicker() {
    val ctx = context ?: return
    val items = arrayOf(getString(R.string.remote_server_external), getString(R.string.remote_server_local))
    val current =
      if (RemotePrefs.getAutoConnectServerType(ctx) == RemotePrefs.ServerType.EXTERNAL) 0 else 1
    AlertDialog.Builder(ctx)
      .setTitle(R.string.title_pref_remote_autoconnect_server)
      .setSingleChoiceItems(items, current) { dialog, which ->
        RemotePrefs.setAutoConnectServerType(
          ctx,
          if (which == 0) RemotePrefs.ServerType.EXTERNAL else RemotePrefs.ServerType.LOCAL,
        )
        refreshUi(RemoteSessionManager.getSnapshot())
        dialog.dismiss()
      }
      .setNegativeButton(android.R.string.cancel, null)
      .show()
  }

  private fun showAutoConnectHostDialog() {
    val ctx = context ?: return
    val input =
      EditText(ctx).apply {
        setText(RemotePrefs.getAutoConnectHostRaw(ctx))
        setHint(R.string.remote_hint_host)
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
      }
    AlertDialog.Builder(ctx)
      .setTitle(R.string.title_pref_remote_autoconnect_host)
      .setView(wrapDialogInput(ctx, R.string.summary_pref_remote_autoconnect_host, input))
      .setPositiveButton(android.R.string.ok) { _, _ ->
        RemotePrefs.setAutoConnectHostRaw(ctx, input.text.toString())
        refreshUi(RemoteSessionManager.getSnapshot())
      }
      .setNegativeButton(android.R.string.cancel, null)
      .show()
  }

  private fun showAutoConnectPortDialog() {
    val ctx = context ?: return
    val input =
      EditText(ctx).apply {
        setText(RemotePrefs.getAutoConnectPort(ctx).toString())
        setHint(R.string.remote_hint_port)
        inputType = InputType.TYPE_CLASS_NUMBER
      }
    AlertDialog.Builder(ctx)
      .setTitle(R.string.title_pref_remote_autoconnect_port)
      .setView(wrapDialogInput(ctx, R.string.summary_pref_remote_autoconnect_port, input))
      .setPositiveButton(android.R.string.ok) { _, _ ->
        val port = input.text.toString().trim().toIntOrNull()
        if (port != null && port in 1..65535) {
          RemotePrefs.setAutoConnectPort(ctx, port)
          refreshUi(RemoteSessionManager.getSnapshot())
        }
      }
      .setNegativeButton(android.R.string.cancel, null)
      .show()
  }

  private fun showAutoConnectKeyDialog() {
    val ctx = context ?: return
    val dp = { v: Int -> (v * resources.displayMetrics.density).toInt() }
    val container =
      LinearLayout(ctx).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(20), dp(12), dp(20), dp(4))
      }
    val label =
      TextView(ctx).apply {
        setText(R.string.summary_pref_remote_autoconnect_key)
        setPadding(0, 0, 0, dp(8))
      }
    val inputId = View.generateViewId()
    val input =
      EditText(ctx).apply {
        id = inputId
        setText(RemotePrefs.getAutoConnectKey(ctx))
        setHint(R.string.remote_hint_key)
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        minHeight = dp(48)
      }
    label.labelFor = inputId
    val genBtn =
      Button(ctx).apply {
        setText(R.string.remote_action_generate_key)
        minHeight = dp(48)
        setOnClickListener { input.setText(RemotePrefs.generateChannelKey()) }
      }
    container.addView(label)
    container.addView(input)
    container.addView(genBtn)

    AlertDialog.Builder(ctx)
      .setTitle(R.string.title_pref_remote_autoconnect_key)
      .setView(container)
      .setPositiveButton(android.R.string.ok) { _, _ ->
        RemotePrefs.setAutoConnectKey(ctx, input.text.toString())
        refreshUi(RemoteSessionManager.getSnapshot())
      }
      .setNegativeButton(android.R.string.cancel, null)
      .show()
  }

  private fun showTrustedFingerprintsDialog() {
    val ctx = context ?: return
    val entries = RemotePrefs.getTrustedFingerprints(ctx).entries.toList()
    if (entries.isEmpty()) return
    val labels =
      entries.map { (host, fp) -> "$host\n${RemoteCertificateManager.formatFingerprint(fp).take(23)}..." }
        .toTypedArray()
    AlertDialog.Builder(ctx)
      .setTitle(R.string.title_pref_remote_trusted_fingerprints)
      .setItems(labels) { _, which ->
        val hostPort = entries[which].key
        AlertDialog.Builder(ctx)
          .setTitle(hostPort)
          .setMessage(R.string.remote_dialog_remove_fingerprint_message)
          .setPositiveButton(R.string.remote_action_remove) { _, _ ->
            RemotePrefs.removeTrustedFingerprint(ctx, hostPort)
            refreshUi(RemoteSessionManager.getSnapshot())
          }
          .setNegativeButton(android.R.string.cancel, null)
          .show()
      }
      .setNegativeButton(android.R.string.cancel, null)
      .show()
  }

  private fun showDeleteAllFingerprintsDialog() {
    val ctx = context ?: return
    AlertDialog.Builder(ctx)
      .setTitle(R.string.title_pref_remote_delete_all_fingerprints)
      .setMessage(R.string.remote_dialog_delete_all_fingerprints_message)
      .setPositiveButton(R.string.remote_action_remove) { _, _ ->
        RemotePrefs.clearTrustedFingerprints(ctx)
        refreshUi(RemoteSessionManager.getSnapshot())
      }
      .setNegativeButton(android.R.string.cancel, null)
      .show()
  }

  private fun openBatteryOptimizationSettings() {
    val ctx = context ?: return
    val batteryIntent = Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)
    val launched = runCatching { startActivity(batteryIntent) }.isSuccess
    if (!launched) {
      val detailsIntent =
        Intent(
          Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
          Uri.fromParts("package", ctx.packageName, null),
        )
      runCatching { startActivity(detailsIntent) }
    }
  }

  private fun wrapDialogInput(ctx: Context, labelRes: Int, input: EditText): View {
    val dp = { v: Int -> (v * resources.displayMetrics.density).toInt() }
    val container =
      LinearLayout(ctx).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(20), dp(12), dp(20), dp(4))
      }
    val label =
      TextView(ctx).apply {
        setText(labelRes)
        setPadding(0, 0, 0, dp(8))
      }
    val inputId = View.generateViewId()
    input.id = inputId
    input.minHeight = dp(48)
    label.labelFor = inputId
    container.addView(label)
    container.addView(input)
    return container
  }

  private fun findPref(keyRes: Int): Preference? = findPreference(getString(keyRes))

  private fun findSwitch(keyRes: Int): SwitchPreferenceCompat? = findPreference(getString(keyRes))
}
