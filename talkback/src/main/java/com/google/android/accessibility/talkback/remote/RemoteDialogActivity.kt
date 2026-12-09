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

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.text.InputType
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import com.google.android.accessibility.talkback.R

/**
 * Hosts Karsa Remote dialogs (Connect, Send Text, Trust Certificate, Confirm Disconnect) so they
 * open reliably from gestures, Karsa Menu, and Settings without overlay permissions.
 */
class RemoteDialogActivity : AppCompatActivity() {

  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    when (intent?.getStringExtra(EXTRA_DIALOG_TYPE)) {
      DIALOG_CONNECT -> showConnectDialog()
      DIALOG_SEND_TEXT -> showSendTextDialog()
      DIALOG_TRUST_CERT -> showTrustCertDialog()
      DIALOG_CONFIRM_DISCONNECT -> showConfirmDisconnectDialog()
      else -> finish()
    }
  }

  private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

  private fun createLabeledField(
    container: LinearLayout,
    labelRes: Int,
    initialValue: String,
    hintRes: Int? = null,
    inputType: Int = InputType.TYPE_CLASS_TEXT,
  ): Pair<TextView, EditText> {
    val label =
      TextView(this).apply {
        setText(labelRes)
        setPadding(0, dp(12), 0, dp(4))
      }
    val editId = View.generateViewId()
    val input =
      EditText(this).apply {
        id = editId
        setText(initialValue)
        this.inputType = inputType
        minHeight = dp(48)
        if (hintRes != null) setHint(hintRes)
      }
    label.labelFor = editId
    container.addView(label)
    container.addView(input)
    return label to input
  }

  private fun showConnectDialog() {
    val last = RemotePrefs.getLastManualConfig(this)
    val scroll = ScrollView(this)
    val root =
      LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(20), dp(12), dp(20), dp(12))
      }
    scroll.addView(root)

    val roleHeading =
      TextView(this).apply {
        setText(R.string.remote_dialog_role_label)
        setPadding(0, dp(4), 0, dp(4))
      }
    root.addView(roleHeading)

    val roleGroup = RadioGroup(this)
    val leaderBtn =
      RadioButton(this).apply {
        id = View.generateViewId()
        setText(R.string.remote_role_leader)
        minHeight = dp(48)
      }
    val followerBtn =
      RadioButton(this).apply {
        id = View.generateViewId()
        setText(R.string.remote_role_follower)
        minHeight = dp(48)
      }
    roleGroup.addView(leaderBtn)
    roleGroup.addView(followerBtn)
    roleGroup.check(if (last.role == RemotePrefs.Role.FOLLOWER) followerBtn.id else leaderBtn.id)
    root.addView(roleGroup)

    val serverHeading =
      TextView(this).apply {
        setText(R.string.remote_dialog_server_type_label)
        setPadding(0, dp(12), 0, dp(4))
      }
    root.addView(serverHeading)

    val serverGroup = RadioGroup(this)
    val externalBtn =
      RadioButton(this).apply {
        id = View.generateViewId()
        setText(R.string.remote_server_external)
        minHeight = dp(48)
      }
    val localBtn =
      RadioButton(this).apply {
        id = View.generateViewId()
        setText(R.string.remote_server_local)
        minHeight = dp(48)
      }
    serverGroup.addView(externalBtn)
    serverGroup.addView(localBtn)
    serverGroup.check(
      if (last.serverType == RemotePrefs.ServerType.LOCAL) localBtn.id else externalBtn.id
    )
    root.addView(serverGroup)

    val initialHost =
      if (last.port == RemotePrefs.DEFAULT_PORT) last.host else "${last.host}:${last.port}"
    val (hostLabel, hostInput) =
      createLabeledField(
        root,
        R.string.title_pref_remote_autoconnect_host,
        initialHost.ifBlank { RemotePrefs.DEFAULT_HOST },
        R.string.remote_hint_host,
        InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI,
      )

    val (portLabel, portInput) =
      createLabeledField(
        root,
        R.string.title_pref_remote_autoconnect_port,
        last.port.toString(),
        R.string.remote_hint_port,
        InputType.TYPE_CLASS_NUMBER,
      )

    val localIp = LocalRelayServer.findLocalIpv4Address()
    val localIpView =
      TextView(this).apply {
        text =
          if (localIp != null) getString(R.string.remote_local_ip_label, localIp)
          else getString(R.string.remote_local_ip_unavailable)
        setPadding(0, dp(8), 0, dp(4))
      }
    val copyIpBtn =
      Button(this).apply {
        setText(R.string.remote_action_copy_local_ip)
        minHeight = dp(48)
        isEnabled = localIp != null
        setOnClickListener {
          if (localIp != null) {
            val cm = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
            cm?.setPrimaryClip(ClipData.newPlainText(getString(R.string.remote_title), localIp))
            Toast.makeText(this@RemoteDialogActivity, R.string.remote_local_ip_copied, Toast.LENGTH_SHORT).show()
          }
        }
      }
    root.addView(localIpView)
    root.addView(copyIpBtn)

    val (_, keyInput) =
      createLabeledField(
        root,
        R.string.title_pref_remote_autoconnect_key,
        last.channelKey,
        R.string.remote_hint_key,
        InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS,
      )
    val generateKeyBtn =
      Button(this).apply {
        setText(R.string.remote_action_generate_key)
        minHeight = dp(48)
        setOnClickListener { keyInput.setText(RemotePrefs.generateChannelKey()) }
      }
    root.addView(generateKeyBtn)

    val errorText =
      TextView(this).apply {
        visibility = View.GONE
        accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        setPadding(0, dp(8), 0, 0)
      }
    root.addView(errorText)

    fun updateServerVisibility() {
      val isLocal = serverGroup.checkedRadioButtonId == localBtn.id
      hostLabel.visibility = if (isLocal) View.GONE else View.VISIBLE
      hostInput.visibility = if (isLocal) View.GONE else View.VISIBLE
      portLabel.visibility = if (isLocal) View.VISIBLE else View.GONE
      portInput.visibility = if (isLocal) View.VISIBLE else View.GONE
      localIpView.visibility = if (isLocal) View.VISIBLE else View.GONE
      copyIpBtn.visibility = if (isLocal) View.VISIBLE else View.GONE
    }
    updateServerVisibility()
    serverGroup.setOnCheckedChangeListener { _, _ -> updateServerVisibility() }

    val dialog =
      AlertDialog.Builder(this)
        .setTitle(R.string.remote_action_connect)
        .setView(scroll)
        .setPositiveButton(R.string.remote_action_connect, null)
        .setNegativeButton(android.R.string.cancel) { _, _ -> finish() }
        .setOnCancelListener { finish() }
        .create()

    dialog.setOnShowListener {
      dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
        val role =
          if (roleGroup.checkedRadioButtonId == followerBtn.id) RemotePrefs.Role.FOLLOWER
          else RemotePrefs.Role.LEADER
        val serverType =
          if (serverGroup.checkedRadioButtonId == localBtn.id) RemotePrefs.ServerType.LOCAL
          else RemotePrefs.ServerType.EXTERNAL
        val key = keyInput.text.toString().trim()
        if (key.isEmpty()) {
          errorText.setText(R.string.remote_error_key_required)
          errorText.visibility = View.VISIBLE
          return@setOnClickListener
        }
        val (host, port) =
          if (serverType == RemotePrefs.ServerType.LOCAL) {
            val p = portInput.text.toString().trim().toIntOrNull()
            if (p == null || p !in 1..65535) {
              errorText.setText(R.string.remote_error_invalid_port)
              errorText.visibility = View.VISIBLE
              return@setOnClickListener
            }
            "" to p
          } else {
            val parsed = RemotePrefs.parseHostAndPort(hostInput.text.toString(), RemotePrefs.DEFAULT_PORT)
            if (parsed.first.isBlank()) {
              errorText.setText(R.string.remote_error_host_required)
              errorText.visibility = View.VISIBLE
              return@setOnClickListener
            }
            parsed
          }
        val config = RemotePrefs.ConnectionConfig(role, serverType, host, port, key)
        RemoteSessionManager.connect(applicationContext, config, saveAsManual = true)
        dialog.dismiss()
        finish()
      }
    }
    dialog.show()
  }

  private fun showSendTextDialog() {
    val scroll = ScrollView(this)
    val root =
      LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(20), dp(12), dp(20), dp(12))
      }
    scroll.addView(root)

    val (_, textInput) =
      createLabeledField(
        root,
        R.string.remote_dialog_send_text_label,
        "",
        R.string.remote_hint_send_text,
        InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE,
      )
    textInput.minLines = 2
    textInput.layoutParams =
      LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT,
        ViewGroup.LayoutParams.WRAP_CONTENT,
      )

    val replaceCheck =
      CheckBox(this).apply {
        setText(R.string.remote_dialog_send_text_replace)
        minHeight = dp(48)
      }
    val submitCheck =
      CheckBox(this).apply {
        setText(R.string.remote_dialog_send_text_submit)
        minHeight = dp(48)
      }
    root.addView(replaceCheck)
    root.addView(submitCheck)

    AlertDialog.Builder(this)
      .setTitle(R.string.remote_action_send_text)
      .setView(scroll)
      .setPositiveButton(R.string.remote_action_send) { _, _ ->
        val text = textInput.text.toString()
        if (text.isNotEmpty() || replaceCheck.isChecked) {
          RemoteSessionManager.sendTextToRemote(
            text = text,
            replace = replaceCheck.isChecked,
            submit = submitCheck.isChecked,
          )
        }
        finish()
      }
      .setNegativeButton(android.R.string.cancel) { _, _ -> finish() }
      .setOnCancelListener { finish() }
      .show()
  }

  private fun showTrustCertDialog() {
    val pending = RemoteSessionManager.getSnapshot().pendingCert
    if (pending == null) {
      finish()
      return
    }
    val formattedFp = RemoteCertificateManager.formatFingerprint(pending.sha256Hex)
    val msg = getString(R.string.remote_dialog_trust_cert_message, pending.hostPort, pending.subject, formattedFp)
    AlertDialog.Builder(this)
      .setTitle(R.string.remote_dialog_trust_cert_title)
      .setMessage(msg)
      .setPositiveButton(R.string.remote_action_trust_always) { _, _ ->
        RemoteSessionManager.approveCertificateAndReconnect(applicationContext, permanent = true)
        finish()
      }
      .setNeutralButton(R.string.remote_action_trust_once) { _, _ ->
        RemoteSessionManager.approveCertificateAndReconnect(applicationContext, permanent = false)
        finish()
      }
      .setNegativeButton(android.R.string.cancel) { _, _ ->
        RemoteSessionManager.rejectPendingCertificate()
        finish()
      }
      .setOnCancelListener {
        RemoteSessionManager.rejectPendingCertificate()
        finish()
      }
      .show()
  }

  private fun showConfirmDisconnectDialog() {
    AlertDialog.Builder(this)
      .setTitle(R.string.remote_action_disconnect)
      .setMessage(R.string.remote_dialog_confirm_disconnect_message)
      .setPositiveButton(R.string.remote_action_disconnect) { _, _ ->
        RemoteSessionManager.disconnect(applicationContext, announce = true)
        finish()
      }
      .setNegativeButton(android.R.string.cancel) { _, _ -> finish() }
      .setOnCancelListener { finish() }
      .show()
  }

  companion object {
    private const val EXTRA_DIALOG_TYPE = "dialog_type"
    private const val DIALOG_CONNECT = "connect"
    private const val DIALOG_SEND_TEXT = "send_text"
    private const val DIALOG_TRUST_CERT = "trust_cert"
    private const val DIALOG_CONFIRM_DISCONNECT = "confirm_disconnect"

    @JvmStatic
    fun launchConnect(context: Context) = launch(context, DIALOG_CONNECT)

    @JvmStatic
    fun launchSendText(context: Context) = launch(context, DIALOG_SEND_TEXT)

    @JvmStatic
    fun launchTrustCert(context: Context) = launch(context, DIALOG_TRUST_CERT)

    @JvmStatic
    fun launchConfirmDisconnect(context: Context) = launch(context, DIALOG_CONFIRM_DISCONNECT)

    private fun launch(context: Context, type: String) {
      val intent =
        Intent(context, RemoteDialogActivity::class.java).apply {
          putExtra(EXTRA_DIALOG_TYPE, type)
          addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
      context.startActivity(intent)
    }
  }
}
