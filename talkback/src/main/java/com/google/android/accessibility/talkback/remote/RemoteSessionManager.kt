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
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Build
import android.os.Handler
import android.os.Looper
import androidx.annotation.MainThread
import com.google.android.accessibility.talkback.BuildConfig
import com.google.android.accessibility.talkback.R
import com.google.android.accessibility.utils.FeatureSupport
import com.google.android.accessibility.utils.FormFactorUtils
import com.google.android.libraries.accessibility.utils.log.LogUtils
import java.util.concurrent.CopyOnWriteArraySet

/**
 * Coordinates Karsa Remote sessions, connection state, local/remote control switching, mute state,
 * auto-connect on startup, and peer message routing.
 */
object RemoteSessionManager {

  private const val TAG = "RemoteSessionManager"
  private const val MAX_RECONNECT_ATTEMPTS = 6
  private const val BASE_RECONNECT_DELAY_MS = 3_000L
  private const val MAX_RECONNECT_DELAY_MS = 60_000L
  private const val NON_KARSA_PEER_DELAY_MS = 450L

  enum class ConnectionState {
    DISCONNECTED,
    CONNECTING,
    WAITING_FOR_PEER,
    CONNECTED,
    ERROR,
  }

  data class PendingCertificate(
    val config: RemotePrefs.ConnectionConfig,
    val hostPort: String,
    val sha256Hex: String,
    val subject: String,
  )

  data class Snapshot(
    val state: ConnectionState = ConnectionState.DISCONNECTED,
    val config: RemotePrefs.ConnectionConfig? = null,
    val controllingRemote: Boolean = false,
    val remoteMuted: Boolean = false,
    val peerCount: Int = 0,
    val lastError: String? = null,
    val pendingCert: PendingCertificate? = null,
  ) {
    val isActive: Boolean
      get() =
        state == ConnectionState.CONNECTING ||
          state == ConnectionState.WAITING_FOR_PEER ||
          state == ConnectionState.CONNECTED

    val isLeader: Boolean
      get() = config?.role == RemotePrefs.Role.LEADER

    val isFollower: Boolean
      get() = config?.role == RemotePrefs.Role.FOLLOWER
  }

  interface Host {
    fun context(): Context

    fun speakLocal(text: CharSequence, interrupt: Boolean = true)

    fun speakRemote(text: String, priority: Int, language: String?)

    fun cancelRemoteSpeech()

    fun playRemoteEarcon(soundName: String, rate: Float, volume: Float)

    fun playRemoteTone(hz: Int, lengthMs: Int, leftVolume: Int, rightVolume: Int)

    fun onRemoteGesture(gestureId: Int)

    fun onRemoteTouch(mode: String, points: List<RemoteProtocol.TouchPoint>, durationMs: Long)

    fun onRemoteText(text: String, replace: Boolean, submit: Boolean)

    fun onRemoteKey(message: RemoteProtocol.Message.Key)

    fun onRemoteKeyboardModeChanged(active: Boolean) {}

    fun onReleaseRemoteKeys() {}

    fun openConnectDialog()

    fun openSendTextDialog()

    fun openTrustCertificateDialog(pending: PendingCertificate)

    fun openConfirmDisconnectDialog()
  }

  interface StateListener {
    fun onStateChanged(snapshot: Snapshot)
  }

  private val mainHandler = Handler(Looper.getMainLooper())
  private val listeners = CopyOnWriteArraySet<StateListener>()

  @Volatile private var host: Host? = null
  @Volatile private var snapshot = Snapshot()
  @Volatile private var transport: RemoteTlsTransport? = null
  @Volatile private var localServer: LocalRelayServer? = null

  private val peers = LinkedHashMap<Int, RemoteProtocol.PeerInfo>()
  private val karsaPeers = HashSet<Int>()
  @Volatile private var remoteKeyboardModeActive = false
  private var reconnectAttempt = 0
  private var manualDisconnect = false
  private var waitingForNetwork = false
  private var networkCallback: ConnectivityManager.NetworkCallback? = null

  private val nonKarsaPeerCheckRunnable = Runnable {
    val serviceHost = host ?: return@Runnable
    val ctx = serviceHost.context()
    if (
      snapshot.state == ConnectionState.CONNECTED &&
        snapshot.isFollower &&
        hasNonKarsaPeer() &&
        RemotePrefs.isKeyboardModeEnabled(ctx)
    ) {
      enterRemoteKeyboardMode(ctx, announce = true)
    }
  }

  private val reconnectRunnable = Runnable {
    val cfg = snapshot.config ?: return@Runnable
    if (!manualDisconnect && host != null) {
      startConnection(cfg, sessionApprovedFingerprint = null)
    }
  }

  @JvmStatic
  @MainThread
  fun start(serviceHost: Host) {
    if (FormFactorUtils.isAndroidWear()) return
    host = serviceHost
    val context = serviceHost.context()
    if (RemotePrefs.isEnabled(context) && RemotePrefs.isAutoConnectEnabled(context)) {
      val autoConfig = RemotePrefs.getAutoConnectConfig(context)
      if (autoConfig.isReady()) {
        connectOnStartup(context, autoConfig)
      }
    }
  }

  @JvmStatic
  @MainThread
  fun stop() {
    unregisterNetworkCallback()
    mainHandler.removeCallbacks(reconnectRunnable)
    mainHandler.removeCallbacks(nonKarsaPeerCheckRunnable)
    manualDisconnect = true
    val ctx = host?.context()
    host?.onReleaseRemoteKeys()
    exitRemoteKeyboardMode(ctx, announce = false)
    closeTransportAndServer()
    if (ctx != null) {
      RemoteForegroundService.stop(ctx)
    }
    peers.clear()
    karsaPeers.clear()
    updateSnapshot(Snapshot())
    host = null
  }

  @JvmStatic
  fun getSnapshot(): Snapshot = snapshot

  @JvmStatic
  fun isSessionActive(): Boolean = snapshot.isActive

  @JvmStatic
  fun isControllingRemote(): Boolean =
    snapshot.state == ConnectionState.CONNECTED && snapshot.isLeader && snapshot.controllingRemote

  @JvmStatic
  fun isFollowerConnected(): Boolean =
    snapshot.state == ConnectionState.CONNECTED && snapshot.isFollower && snapshot.peerCount > 0

  @JvmStatic
  fun isRemoteKeyboardModeActive(): Boolean = remoteKeyboardModeActive

  @JvmStatic
  fun onKeyboardModeSettingChanged(context: Context, enabled: Boolean) {
    mainHandler.post {
      if (!enabled) {
        mainHandler.removeCallbacks(nonKarsaPeerCheckRunnable)
        exitRemoteKeyboardMode(context, announce = true)
      } else if (
        snapshot.state == ConnectionState.CONNECTED &&
          snapshot.isFollower &&
          hasNonKarsaPeer()
      ) {
        enterRemoteKeyboardMode(context, announce = true)
      }
    }
  }

  @JvmStatic
  fun addListener(listener: StateListener) {
    listeners.add(listener)
    listener.onStateChanged(snapshot)
  }

  @JvmStatic
  fun removeListener(listener: StateListener) {
    listeners.remove(listener)
  }

  @JvmStatic
  fun connect(context: Context, config: RemotePrefs.ConnectionConfig, saveAsManual: Boolean = true) {
    if (FormFactorUtils.isAndroidWear()) return
    if (!config.isReady()) {
      host?.speakLocal(context.getString(R.string.remote_error_incomplete_config))
      return
    }
    if (saveAsManual) {
      RemotePrefs.saveLastManualConfig(context, config)
    }
    mainHandler.post {
      manualDisconnect = false
      reconnectAttempt = 0
      unregisterNetworkCallback()
      startConnection(config, sessionApprovedFingerprint = null)
    }
  }

  @JvmStatic
  fun approveCertificateAndReconnect(context: Context, permanent: Boolean) {
    val pending = snapshot.pendingCert ?: return
    if (permanent) {
      RemotePrefs.trustFingerprint(context, pending.hostPort, pending.sha256Hex)
    }
    mainHandler.post {
      manualDisconnect = false
      reconnectAttempt = 0
      startConnection(pending.config, sessionApprovedFingerprint = pending.sha256Hex)
    }
  }

  @JvmStatic
  fun rejectPendingCertificate() {
    mainHandler.post {
      manualDisconnect = true
      updateSnapshot(snapshot.copy(state = ConnectionState.DISCONNECTED, pendingCert = null))
    }
  }

  /** Requests disconnect, prompting for confirmation when controlled and confirmation is enabled. */
  @JvmStatic
  fun requestDisconnect(context: Context, forceImmediate: Boolean = false) {
    val current = snapshot
    if (!current.isActive) return
    if (!forceImmediate &&
      current.isFollower &&
      RemotePrefs.isConfirmDisconnectWhenControlled(context) &&
      host != null
    ) {
      host?.openConfirmDisconnectDialog()
      return
    }
    disconnect(context, announce = true)
  }

  @JvmStatic
  fun disconnect(context: Context, announce: Boolean = true) {
    mainHandler.post {
      manualDisconnect = true
      reconnectAttempt = 0
      unregisterNetworkCallback()
      mainHandler.removeCallbacks(reconnectRunnable)
      mainHandler.removeCallbacks(nonKarsaPeerCheckRunnable)
      val wasActive = snapshot.isActive
      host?.onReleaseRemoteKeys()
      closeTransportAndServer()
      RemoteForegroundService.stop(context)
      peers.clear()
      karsaPeers.clear()
      updateSnapshot(Snapshot(state = ConnectionState.DISCONNECTED))
      if (announce && wasActive) {
        host?.speakLocal(context.getString(R.string.remote_status_disconnected))
      }
      exitRemoteKeyboardMode(context, announce = announce)
    }
  }

  /** Announces a clear message and returns false when Karsa Remote is turned off. */
  @JvmStatic
  fun requireEnabled(context: Context): Boolean {
    if (FormFactorUtils.isAndroidWear()) return false
    if (RemotePrefs.isEnabled(context)) return true
    host?.speakLocal(context.getString(R.string.remote_error_disabled))
    return false
  }

  @JvmStatic
  fun openConnectDialog(context: Context): Boolean {
    if (!requireEnabled(context)) return true
    host?.openConnectDialog()
    return true
  }

  /**
   * Handles the global Connect/Disconnect command: disconnects when active, quick-connects with
   * saved settings when quick connect is enabled, or opens the Connect dialog when off.
   */
  @JvmStatic
  fun toggleQuickConnection(context: Context): Boolean {
    if (!requireEnabled(context)) return true
    if (snapshot.isActive) {
      requestDisconnect(context, forceImmediate = false)
      return true
    }
    val quick =
      if (RemotePrefs.isQuickConnectEnabled(context)) {
        RemotePrefs.getQuickConnectConfig(context)
      } else {
        null
      }
    if (quick != null) {
      connect(context, quick, saveAsManual = false)
    } else {
      host?.openConnectDialog()
    }
    return true
  }

  /** Toggles between controlling the remote device and the local device (F11 equivalent). */
  @JvmStatic
  fun toggleControlTarget(context: Context): Boolean {
    if (!requireEnabled(context)) return true
    val current = snapshot
    if (!current.isActive || !current.isLeader) {
      host?.speakLocal(context.getString(R.string.remote_not_controlling_session))
      return false
    }
    // Always allow returning to local control even if the peer disconnected (NVDA PR #17970).
    if (!current.controllingRemote &&
      (current.state != ConnectionState.CONNECTED || current.peerCount == 0)
    ) {
      host?.speakLocal(context.getString(R.string.remote_waiting_for_peer))
      return false
    }
    val nextRemote = !current.controllingRemote
    val nextMuted =
      if (!nextRemote && RemotePrefs.isMuteWhenLocal(context)) {
        true
      } else if (nextRemote && RemotePrefs.isMuteWhenLocal(context)) {
        false
      } else {
        current.remoteMuted
      }
    updateSnapshot(current.copy(controllingRemote = nextRemote, remoteMuted = nextMuted))
    RemoteForegroundService.update(context, snapshot)
    host?.speakLocal(
      context.getString(
        if (nextRemote) R.string.remote_control_remote_active else R.string.remote_control_local_active
      )
    )
    return true
  }

  @JvmStatic
  fun toggleMuteRemote(context: Context): Boolean {
    if (!requireEnabled(context)) return true
    val current = snapshot
    if (!current.isActive || !current.isLeader) {
      host?.speakLocal(context.getString(R.string.remote_not_controlling_session))
      return false
    }
    val nextMuted = !current.remoteMuted
    updateSnapshot(current.copy(remoteMuted = nextMuted))
    host?.speakLocal(
      context.getString(if (nextMuted) R.string.remote_muted else R.string.remote_unmuted)
    )
    return true
  }

  @JvmStatic
  fun pushClipboard(context: Context): Boolean {
    if (!requireEnabled(context)) return true
    val current = snapshot
    if (current.state != ConnectionState.CONNECTED) {
      host?.speakLocal(context.getString(R.string.remote_not_connected))
      return false
    }
    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
    val clip = cm?.primaryClip
    val text =
      if (clip != null && clip.itemCount > 0) {
        clip.getItemAt(0).coerceToText(context)?.toString().orEmpty()
      } else {
        ""
      }
    if (text.isEmpty()) {
      host?.speakLocal(context.getString(R.string.remote_clipboard_empty))
      return false
    }
    sendFrame(RemoteProtocol.encodeSetClipboardText(text))
    host?.speakLocal(context.getString(R.string.remote_clipboard_pushed))
    return true
  }

  @JvmStatic
  fun openSendTextDialog(context: Context): Boolean {
    if (!requireEnabled(context)) return true
    if (snapshot.state != ConnectionState.CONNECTED || !snapshot.isLeader) {
      host?.speakLocal(context.getString(R.string.remote_not_controlling_session))
      return false
    }
    host?.openSendTextDialog()
    return true
  }

  @JvmStatic
  fun sendTextToRemote(text: String, replace: Boolean, submit: Boolean): Boolean {
    if (snapshot.state != ConnectionState.CONNECTED || !snapshot.isLeader) return false
    return sendFrame(RemoteProtocol.encodeKarsaText(text, replace, submit))
  }

  @JvmStatic
  fun copyConnectionLink(context: Context): Boolean {
    val cfg = snapshot.config ?: RemotePrefs.getQuickConnectConfig(context)
    if (cfg == null) {
      host?.speakLocal(context.getString(R.string.remote_error_incomplete_config))
      return false
    }
    val localIp =
      if (cfg.serverType == RemotePrefs.ServerType.LOCAL) LocalRelayServer.findLocalIpv4Address()
      else null
    val link = RemotePrefs.buildConnectionLink(cfg, localIp)
    if (link == null) {
      host?.speakLocal(context.getString(R.string.remote_error_no_local_ip))
      return false
    }
    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return false
    cm.setPrimaryClip(ClipData.newPlainText(context.getString(R.string.remote_title), link))
    host?.speakLocal(context.getString(R.string.remote_link_copied))
    return true
  }

  @JvmStatic
  fun sendGesture(gestureId: Int): Boolean {
    if (!isControllingRemote()) return false
    return sendFrame(RemoteProtocol.encodeKarsaGesture(gestureId))
  }

  @JvmStatic
  fun sendTouch(mode: String, points: List<RemoteProtocol.TouchPoint>, durationMs: Long = 0L): Boolean {
    if (!isControllingRemote()) return false
    val droppable = mode == "explore"
    return sendFrame(RemoteProtocol.encodeKarsaTouch(mode, points, durationMs), droppable = droppable)
  }

  @JvmStatic
  fun sendKey(
    vkCode: Int,
    scanCode: Int,
    extended: Boolean,
    pressed: Boolean,
    androidKeyCode: Int,
    unicodeChar: Int,
    metaState: Int,
  ): Boolean {
    if (!isControllingRemote()) return false
    return sendFrame(
      RemoteProtocol.encodeKey(
        vkCode = vkCode,
        scanCode = scanCode,
        extended = extended,
        pressed = pressed,
        androidKeyCode = androidKeyCode,
        unicodeChar = unicodeChar,
        metaState = metaState,
      )
    )
  }

  @JvmStatic
  fun sendSpeechFromFollower(text: String, priority: Int = 0, language: String? = null) {
    if (!isFollowerConnected()) return
    sendFrame(RemoteProtocol.encodeSpeak(text, priority, language))
  }

  @JvmStatic
  fun sendCancelFromFollower() {
    if (!isFollowerConnected()) return
    sendFrame(RemoteProtocol.encodeCancel(), droppable = true)
  }

  @JvmStatic
  fun sendEarconFromFollower(soundName: String, rate: Float, volume: Float) {
    if (!isFollowerConnected()) return
    val ctx = host?.context() ?: return
    if (!RemotePrefs.isForwardEarconsEnabled(ctx)) return
    sendFrame(RemoteProtocol.encodeKarsaEarcon(soundName, rate, volume), droppable = true)
  }

  private fun sendFrame(jsonLine: String, droppable: Boolean = false): Boolean =
    transport?.send(jsonLine, droppable) == true

  private fun connectOnStartup(context: Context, config: RemotePrefs.ConnectionConfig) {
    if (config.serverType == RemotePrefs.ServerType.LOCAL || hasNetwork(context)) {
      connect(context, config, saveAsManual = false)
      return
    }
    // Wait for connectivity without polling when the device boots offline.
    waitingForNetwork = true
    manualDisconnect = false
    val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return
    val cb =
      object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
          mainHandler.post {
            if (!waitingForNetwork || manualDisconnect || host == null) return@post
            waitingForNetwork = false
            unregisterNetworkCallback()
            if (RemotePrefs.isEnabled(context) && RemotePrefs.isAutoConnectEnabled(context)) {
              val fresh = RemotePrefs.getAutoConnectConfig(context)
              if (fresh.isReady() && !snapshot.isActive) {
                startConnection(fresh, sessionApprovedFingerprint = null)
              }
            }
          }
        }
      }
    networkCallback = cb
    runCatching { cm.registerDefaultNetworkCallback(cb) }
  }

  private fun unregisterNetworkCallback() {
    val cb = networkCallback ?: return
    networkCallback = null
    waitingForNetwork = false
    val ctx = host?.context() ?: return
    val cm = ctx.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return
    runCatching { cm.unregisterNetworkCallback(cb) }
  }

  private fun hasNetwork(context: Context): Boolean {
    val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return false
    val active = cm.activeNetwork ?: return false
    val caps = cm.getNetworkCapabilities(active) ?: return false
    return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
  }

  private fun startConnection(
    config: RemotePrefs.ConnectionConfig,
    sessionApprovedFingerprint: String?,
  ) {
    val serviceHost = host ?: return
    val context = serviceHost.context()
    closeTransportAndServer()
    mainHandler.removeCallbacks(nonKarsaPeerCheckRunnable)
    host?.onReleaseRemoteKeys()
    exitRemoteKeyboardMode(context, announce = false)
    peers.clear()
    karsaPeers.clear()

    val connectHost: String
    val connectPort: Int
    var localFp = sessionApprovedFingerprint

    if (config.serverType == RemotePrefs.ServerType.LOCAL) {
      try {
        val srv = LocalRelayServer(config.port)
        srv.start()
        localServer = srv
        connectHost = "127.0.0.1"
        connectPort = srv.boundPort
        localFp = RemoteCertificateManager.getLocalServerFingerprint()
      } catch (e: Throwable) {
        LogUtils.e(TAG, "Failed to start local relay server: %s", e.message)
        updateSnapshot(
          Snapshot(
            state = ConnectionState.ERROR,
            config = config,
            lastError = e.message ?: context.getString(R.string.remote_error_local_server_failed),
          )
        )
        serviceHost.speakLocal(context.getString(R.string.remote_error_local_server_failed))
        return
      }
    } else {
      connectHost = config.host
      connectPort = config.port
    }

    val initialMuted = config.role == RemotePrefs.Role.LEADER && RemotePrefs.isMuteWhenLocal(context)
    updateSnapshot(
      Snapshot(
        state = ConnectionState.CONNECTING,
        config = config,
        controllingRemote = false,
        remoteMuted = initialMuted,
        peerCount = 0,
        lastError = null,
        pendingCert = null,
      )
    )
    RemoteForegroundService.start(context, snapshot)
    if (reconnectAttempt == 0) {
      serviceHost.speakLocal(context.getString(R.string.remote_status_connecting))
    }

    val hostPort = "$connectHost:$connectPort"
    val approvedFp = localFp ?: RemotePrefs.getTrustedFingerprint(context, hostPort)
    val client =
      RemoteTlsTransport(
        host = connectHost,
        port = connectPort,
        sslContextFactory = { onCaVerified ->
          RemoteCertificateManager.createClientSslContext(
            context = context,
            hostPort = hostPort,
            sessionApprovedFingerprint = localFp,
            onSystemCaVerified = onCaVerified,
          )
        },
        trustedFingerprint = approvedFp,
        listener = createTransportListener(config),
      )
    transport = client
    client.start()
  }

  private fun createTransportListener(config: RemotePrefs.ConnectionConfig): RemoteTlsTransport.Listener =
    object : RemoteTlsTransport.Listener {
      override fun onConnected() {
        transport?.send(RemoteProtocol.encodeProtocolVersion())
        transport?.send(RemoteProtocol.encodeJoin(config.channelKey, config.role))
      }

      override fun onMessage(message: RemoteProtocol.Message) {
        mainHandler.post { handleInboundMessage(config, message) }
      }

      override fun onUntrustedCertificate(hostPort: String, sha256Hex: String, subject: String) {
        mainHandler.post {
          val pending = PendingCertificate(config, hostPort, sha256Hex, subject)
          val ctx = host?.context()
          if (ctx != null) RemoteForegroundService.stop(ctx)
          updateSnapshot(
            Snapshot(
              state = ConnectionState.DISCONNECTED,
              config = config,
              pendingCert = pending,
            )
          )
          host?.openTrustCertificateDialog(pending)
        }
      }

      override fun onDisconnected(reason: String?, unexpected: Boolean) {
        mainHandler.post {
          if (manualDisconnect || snapshot.pendingCert != null) return@post
          val serviceHost = host ?: return@post
          val ctx = serviceHost.context()
          mainHandler.removeCallbacks(nonKarsaPeerCheckRunnable)
          serviceHost.onReleaseRemoteKeys()
          peers.clear()
          karsaPeers.clear()
          if (unexpected && reconnectAttempt < MAX_RECONNECT_ATTEMPTS) {
            exitRemoteKeyboardMode(ctx, announce = false)
            reconnectAttempt++
            val delay = (BASE_RECONNECT_DELAY_MS shl (reconnectAttempt - 1)).coerceAtMost(MAX_RECONNECT_DELAY_MS)
            updateSnapshot(
              snapshot.copy(
                state = ConnectionState.CONNECTING,
                controllingRemote = false,
                peerCount = 0,
                lastError = reason,
              )
            )
            RemoteForegroundService.update(ctx, snapshot)
            mainHandler.removeCallbacks(reconnectRunnable)
            mainHandler.postDelayed(reconnectRunnable, delay)
          } else {
            RemoteForegroundService.stop(ctx)
            updateSnapshot(
              Snapshot(
                state = ConnectionState.ERROR,
                config = config,
                lastError = reason ?: ctx.getString(R.string.remote_error_connection_lost),
              )
            )
            serviceHost.speakLocal(ctx.getString(R.string.remote_error_connection_lost))
            exitRemoteKeyboardMode(ctx, announce = true)
          }
        }
      }
    }

  internal fun handleInboundMessage(config: RemotePrefs.ConnectionConfig, message: RemoteProtocol.Message) {
    val serviceHost = host ?: return
    val ctx = serviceHost.context()
    when (message) {
      is RemoteProtocol.Message.ChannelJoined -> {
        reconnectAttempt = 0
        peers.clear()
        karsaPeers.clear()
        for (peer in message.peers) {
          peers[peer.id] = peer
        }
        sendKarsaHello()
        val hasPeers = peers.isNotEmpty()
        val nextState = if (hasPeers) ConnectionState.CONNECTED else ConnectionState.WAITING_FOR_PEER
        val initialControl = hasPeers && config.role == RemotePrefs.Role.LEADER
        val muted =
          if (config.role == RemotePrefs.Role.LEADER && !initialControl && RemotePrefs.isMuteWhenLocal(ctx)) {
            true
          } else {
            false
          }
        updateSnapshot(
          snapshot.copy(
            state = nextState,
            config = config,
            controllingRemote = initialControl,
            remoteMuted = muted,
            peerCount = peers.size,
            lastError = null,
          )
        )
        RemoteForegroundService.update(ctx, snapshot)
        serviceHost.speakLocal(
          ctx.getString(
            if (hasPeers) {
              if (config.role == RemotePrefs.Role.LEADER) R.string.remote_connected_leader
              else R.string.remote_connected_follower
            } else {
              R.string.remote_waiting_for_peer
            }
          )
        )
        if (hasPeers && config.role == RemotePrefs.Role.FOLLOWER) {
          scheduleNonKarsaKeyboardCheck(ctx)
        }
      }
      is RemoteProtocol.Message.ClientJoined -> {
        peers[message.peer.id] = message.peer
        sendKarsaHello()
        val wasWaiting = snapshot.state == ConnectionState.WAITING_FOR_PEER
        val autoControl = wasWaiting && config.role == RemotePrefs.Role.LEADER
        updateSnapshot(
          snapshot.copy(
            state = ConnectionState.CONNECTED,
            config = config,
            peerCount = peers.size,
            controllingRemote = if (autoControl) true else snapshot.controllingRemote,
            remoteMuted = if (autoControl && RemotePrefs.isMuteWhenLocal(ctx)) false else snapshot.remoteMuted,
          )
        )
        RemoteForegroundService.update(ctx, snapshot)
        serviceHost.speakLocal(
          ctx.getString(
            if (config.role == RemotePrefs.Role.LEADER) R.string.remote_peer_connected_leader
            else R.string.remote_peer_connected_follower
          )
        )
        if (config.role == RemotePrefs.Role.FOLLOWER) {
          scheduleNonKarsaKeyboardCheck(ctx)
        }
      }
      is RemoteProtocol.Message.ClientLeft -> {
        val removed = peers.remove(message.peer.id)
        karsaPeers.remove(message.peer.id)
        if (removed == null) return
        val wasControllingRemote = snapshot.controllingRemote
        val hasPeers = peers.isNotEmpty()
        updateSnapshot(
          snapshot.copy(
            state = if (hasPeers) ConnectionState.CONNECTED else ConnectionState.WAITING_FOR_PEER,
            peerCount = peers.size,
            controllingRemote = if (hasPeers) snapshot.controllingRemote else false,
          )
        )
        RemoteForegroundService.update(ctx, snapshot)
        if (config.role == RemotePrefs.Role.FOLLOWER) {
          if (!hasPeers) {
            mainHandler.removeCallbacks(nonKarsaPeerCheckRunnable)
            serviceHost.onReleaseRemoteKeys()
          }
          serviceHost.speakLocal(ctx.getString(R.string.remote_peer_disconnected_follower))
          if (!hasPeers) {
            exitRemoteKeyboardMode(ctx, announce = true)
          }
        } else {
          val msgRes =
            if (wasControllingRemote && !hasPeers) {
              R.string.remote_peer_disconnected_returned_local
            } else {
              R.string.remote_peer_disconnected
            }
          serviceHost.speakLocal(ctx.getString(msgRes))
        }
      }
      is RemoteProtocol.Message.Error -> {
        manualDisconnect = true
        mainHandler.removeCallbacks(nonKarsaPeerCheckRunnable)
        serviceHost.onReleaseRemoteKeys()
        closeTransportAndServer()
        RemoteForegroundService.stop(ctx)
        peers.clear()
        karsaPeers.clear()
        updateSnapshot(Snapshot(state = ConnectionState.ERROR, config = config, lastError = message.code))
        serviceHost.speakLocal(ctx.getString(R.string.remote_error_server, message.code))
        exitRemoteKeyboardMode(ctx, announce = true)
      }
      is RemoteProtocol.Message.VersionMismatch -> {
        manualDisconnect = true
        mainHandler.removeCallbacks(nonKarsaPeerCheckRunnable)
        serviceHost.onReleaseRemoteKeys()
        closeTransportAndServer()
        RemoteForegroundService.stop(ctx)
        peers.clear()
        karsaPeers.clear()
        updateSnapshot(
          Snapshot(
            state = ConnectionState.ERROR,
            config = config,
            lastError = ctx.getString(R.string.remote_error_version_mismatch),
          )
        )
        serviceHost.speakLocal(ctx.getString(R.string.remote_error_version_mismatch))
        exitRemoteKeyboardMode(ctx, announce = true)
      }
      is RemoteProtocol.Message.Speak -> {
        if (config.role == RemotePrefs.Role.LEADER && !snapshot.remoteMuted) {
          serviceHost.speakRemote(message.text, message.priority, message.language)
        }
      }
      is RemoteProtocol.Message.Cancel -> {
        if (config.role == RemotePrefs.Role.LEADER && !snapshot.remoteMuted) {
          serviceHost.cancelRemoteSpeech()
        }
      }
      is RemoteProtocol.Message.KarsaEarcon -> {
        if (config.role == RemotePrefs.Role.LEADER && !snapshot.remoteMuted) {
          serviceHost.playRemoteEarcon(message.soundName, message.rate, message.volume)
        }
      }
      is RemoteProtocol.Message.Tone -> {
        if (config.role == RemotePrefs.Role.LEADER && !snapshot.remoteMuted) {
          serviceHost.playRemoteTone(message.hz, message.lengthMs, message.leftVolume, message.rightVolume)
        }
      }
      is RemoteProtocol.Message.SetClipboardText -> {
        val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        cm?.setPrimaryClip(ClipData.newPlainText(ctx.getString(R.string.remote_title), message.text))
        serviceHost.speakLocal(ctx.getString(R.string.remote_clipboard_received), interrupt = false)
      }
      is RemoteProtocol.Message.KarsaHello -> {
        val peerId = message.origin
        if (peerId != null) {
          karsaPeers.add(peerId)
          if (!hasNonKarsaPeer()) {
            mainHandler.removeCallbacks(nonKarsaPeerCheckRunnable)
          }
        }
        if (peerId != null && !peers.containsKey(peerId)) {
          peers[peerId] = RemoteProtocol.PeerInfo(peerId, null)
          val wasWaiting = snapshot.state == ConnectionState.WAITING_FOR_PEER
          val autoControl = wasWaiting && config.role == RemotePrefs.Role.LEADER
          updateSnapshot(
            snapshot.copy(
              state = ConnectionState.CONNECTED,
              config = config,
              peerCount = peers.size,
              controllingRemote = if (autoControl) true else snapshot.controllingRemote,
              remoteMuted = if (autoControl && RemotePrefs.isMuteWhenLocal(ctx)) false else snapshot.remoteMuted,
            )
          )
          RemoteForegroundService.update(ctx, snapshot)
        }
      }
      is RemoteProtocol.Message.KarsaGesture -> {
        if (config.role == RemotePrefs.Role.FOLLOWER) {
          serviceHost.onRemoteGesture(message.gestureId)
        }
      }
      is RemoteProtocol.Message.KarsaTouch -> {
        if (config.role == RemotePrefs.Role.FOLLOWER) {
          serviceHost.onRemoteTouch(message.mode, message.points, message.durationMs)
        }
      }
      is RemoteProtocol.Message.KarsaText -> {
        if (config.role == RemotePrefs.Role.FOLLOWER) {
          serviceHost.onRemoteText(message.text, message.replace, message.submit)
        }
      }
      is RemoteProtocol.Message.Key -> {
        if (config.role == RemotePrefs.Role.FOLLOWER) {
          mainHandler.removeCallbacks(nonKarsaPeerCheckRunnable)
          if (RemotePrefs.isKeyboardModeEnabled(ctx)) {
            if (!remoteKeyboardModeActive) {
              enterRemoteKeyboardMode(ctx, announce = true)
            } else {
              // Restore keyboard hints silently if the local user touched the screen mid-session.
              serviceHost.onRemoteKeyboardModeChanged(true)
            }
          }
          serviceHost.onRemoteKey(message)
        }
      }
      is RemoteProtocol.Message.Motd -> {
        if (message.forceDisplay && message.text.isNotBlank()) {
          serviceHost.speakLocal(message.text, interrupt = false)
        }
      }
      else -> Unit
    }
  }

  private fun hasNonKarsaPeer(): Boolean =
    peers.keys.any { it !in karsaPeers }

  private fun scheduleNonKarsaKeyboardCheck(context: Context) {
    if (!RemotePrefs.isKeyboardModeEnabled(context) || remoteKeyboardModeActive) return
    if (!hasNonKarsaPeer()) return
    mainHandler.removeCallbacks(nonKarsaPeerCheckRunnable)
    // Wait briefly so Karsa Android peers can send karsa_hello before switching to keyboard mode.
    mainHandler.postDelayed(nonKarsaPeerCheckRunnable, NON_KARSA_PEER_DELAY_MS)
  }

  private fun enterRemoteKeyboardMode(context: Context, announce: Boolean) {
    val alreadyActive = remoteKeyboardModeActive
    remoteKeyboardModeActive = true
    host?.onRemoteKeyboardModeChanged(true)
    if (announce && !alreadyActive) {
      host?.speakLocal(context.getString(R.string.remote_keyboard_mode_enabled), interrupt = false)
    }
  }

  private fun exitRemoteKeyboardMode(context: Context?, announce: Boolean) {
    if (!remoteKeyboardModeActive) return
    remoteKeyboardModeActive = false
    host?.onRemoteKeyboardModeChanged(false)
    if (announce && context != null) {
      host?.speakLocal(context.getString(R.string.remote_keyboard_mode_disabled), interrupt = false)
    }
  }

  private fun sendKarsaHello() {
    sendFrame(
      RemoteProtocol.encodeKarsaHello(
        version = BuildConfig.KARSA_VERSION,
        apiLevel = Build.VERSION.SDK_INT,
        supportsExplore = true,
        supportsSyntheticTouch = FeatureSupport.supportGestureDetection(),
      ),
      droppable = true,
    )
  }

  private fun closeTransportAndServer() {
    val t = transport
    transport = null
    t?.close()
    val s = localServer
    localServer = null
    s?.close()
  }

  private fun updateSnapshot(next: Snapshot) {
    snapshot = next
    for (listener in listeners) {
      listener.onStateChanged(next)
    }
  }
}
