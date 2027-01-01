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

import android.content.BroadcastReceiver
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.display.DisplayManager
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.view.Display
import androidx.annotation.MainThread
import androidx.annotation.VisibleForTesting
import androidx.core.content.ContextCompat
import com.google.android.accessibility.talkback.BuildConfig
import com.google.android.accessibility.talkback.R
import com.google.android.accessibility.utils.FeatureSupport
import com.google.android.accessibility.utils.FormFactorUtils
import com.google.android.libraries.accessibility.utils.log.LogUtils
import java.util.concurrent.CopyOnWriteArraySet
import java.util.concurrent.ThreadLocalRandom
import kotlin.math.roundToLong

/**
 * Coordinates Karsa Remote sessions, connection state, local/remote control switching, mute state,
 * auto-connect on startup, and peer message routing.
 */
object RemoteSessionManager {

  private const val TAG = "RemoteSessionManager"
  private const val MAX_RECONNECT_ATTEMPTS = 6
  private const val BASE_RECONNECT_DELAY_MS = 3_000L
  private const val MAX_RECONNECT_DELAY_MS = 60_000L
  private const val MAX_AUTOCONNECT_RECONNECT_DELAY_MS = 300_000L
  private const val MAX_BACKOFF_SHIFT = 10
  private const val RECONNECT_JITTER_RATIO = 0.15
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
    val waitingForNetwork: Boolean = false,
    val reconnecting: Boolean = false,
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

    fun playLocalSound(resId: Int) {}

    fun speakRemote(text: String, priority: Int, language: String?)

    fun cancelRemoteSpeech()

    fun playRemoteEarcon(soundName: String, rate: Float, volume: Float)

    fun playRemoteTone(hz: Int, lengthMs: Int, leftVolume: Int, rightVolume: Int)

    fun localBrailleDots(): Int = 0

    fun onRemoteBrailleState(dots: Int) {}

    fun onRemoteBrailleInput(input: RemoteProtocol.Message.BrailleInput) {}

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
  private var braillePeer: Int? = null
  internal var brailleSession = 0
    private set
  private var brailleSequence = 0
  private var brailleDots = 0
  @Volatile private var remoteKeyboardModeActive = false
  private var reconnectAttempt = 0
  private var manualDisconnect = false
  private var relayJoined = false
  private var autoConnectSession = false
  private var waitingForNetwork = false
  private var reconnectPending = false
  private var activeNetwork: Network? = null
  private var networkCallback: ConnectivityManager.NetworkCallback? = null
  private var wakeReceiver: BroadcastReceiver? = null

  @VisibleForTesting internal var connectHook: ((RemotePrefs.ConnectionConfig, String?) -> Unit)? = null
  @VisibleForTesting internal var networkCheckOverride: (() -> Boolean)? = null

  private fun Host.connectionStatus(text: String, soundWhenOff: Int? = null, interrupt: Boolean = true) {
    val display = context().getSystemService(DisplayManager::class.java)?.getDisplay(Display.DEFAULT_DISPLAY)
    if (display?.state == Display.STATE_ON) speakLocal(text, interrupt)
    else if (soundWhenOff != null) playLocalSound(soundWhenOff)
  }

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
    reconnectPending = false
    unregisterWakeReceiver()
    val serviceHost = host ?: return@Runnable
    val ctx = serviceHost.context()
    if (manualDisconnect) return@Runnable
    val cfg =
      if (autoConnectSession) {
        if (!RemotePrefs.isEnabled(ctx) || !RemotePrefs.isAutoConnectEnabled(ctx)) {
          stopAutoConnectKeepAlive(ctx)
          return@Runnable
        }
        RemotePrefs.getAutoConnectConfig(ctx).takeIf { it.isReady() } ?: snapshot.config
      } else {
        snapshot.config
      } ?: return@Runnable
    if (autoConnectSession && cfg.serverType == RemotePrefs.ServerType.EXTERNAL && !hasNetwork(ctx)) {
      enterWaitingForNetwork(ctx, cfg, snapshot.lastError)
      return@Runnable
    }
    startConnection(cfg, sessionApprovedFingerprint = null)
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
    unregisterWakeReceiver()
    mainHandler.removeCallbacks(reconnectRunnable)
    mainHandler.removeCallbacks(nonKarsaPeerCheckRunnable)
    manualDisconnect = true
    relayJoined = false
    autoConnectSession = false
    reconnectPending = false
    waitingForNetwork = false
    activeNetwork = null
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
  fun onAutoConnectSettingChanged(context: Context, enabled: Boolean) {
    mainHandler.post {
      if (enabled) return@post
      if (!autoConnectSession) return@post
      autoConnectSession = false
      unregisterNetworkCallback()
      unregisterWakeReceiver()
      if (waitingForNetwork || reconnectPending) {
        stopAutoConnectKeepAlive(context)
      }
    }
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
      autoConnectSession = false
      reconnectAttempt = 0
      reconnectPending = false
      waitingForNetwork = false
      mainHandler.removeCallbacks(reconnectRunnable)
      unregisterNetworkCallback()
      unregisterWakeReceiver()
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
      autoConnectSession = false
      reconnectPending = false
      waitingForNetwork = false
      unregisterNetworkCallback()
      unregisterWakeReceiver()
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
      autoConnectSession = false
      reconnectAttempt = 0
      reconnectPending = false
      waitingForNetwork = false
      activeNetwork = null
      unregisterNetworkCallback()
      unregisterWakeReceiver()
      mainHandler.removeCallbacks(reconnectRunnable)
      mainHandler.removeCallbacks(nonKarsaPeerCheckRunnable)
      val wasActive = snapshot.isActive
      val wasRelayJoined = relayJoined
      relayJoined = false
      host?.onReleaseRemoteKeys()
      closeTransportAndServer()
      RemoteForegroundService.stop(context)
      peers.clear()
      karsaPeers.clear()
      updateSnapshot(Snapshot(state = ConnectionState.DISCONNECTED))
      if (announce && wasRelayJoined) {
        host?.playLocalSound(R.raw.remote_disconnected)
      }
      if (announce && wasActive) {
        host?.connectionStatus(context.getString(R.string.remote_status_disconnected))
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
      host?.connectionStatus(context.getString(R.string.remote_waiting_for_peer))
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
    autoConnectSession = true
    manualDisconnect = false
    reconnectAttempt = 0
    reconnectPending = false
    waitingForNetwork = false
    activeNetwork = null
    if (config.serverType == RemotePrefs.ServerType.EXTERNAL) {
      ensureNetworkCallback(context)
    }
    if (config.serverType == RemotePrefs.ServerType.LOCAL || hasNetwork(context)) {
      startConnection(config, sessionApprovedFingerprint = null)
    } else {
      // Wait for connectivity without polling when the device boots offline.
      enterWaitingForNetwork(context, config, lastError = null)
    }
  }

  private fun enterWaitingForNetwork(
    context: Context,
    config: RemotePrefs.ConnectionConfig,
    lastError: String?,
  ) {
    mainHandler.removeCallbacks(reconnectRunnable)
    reconnectPending = false
    reconnectAttempt = 0
    waitingForNetwork = true
    unregisterWakeReceiver()
    if (config.serverType == RemotePrefs.ServerType.EXTERNAL) {
      ensureNetworkCallback(context)
    }
    updateSnapshot(
      Snapshot(
        state = ConnectionState.CONNECTING,
        config = config,
        controllingRemote = false,
        remoteMuted = config.role == RemotePrefs.Role.LEADER && RemotePrefs.isMuteWhenLocal(context),
        peerCount = 0,
        lastError = lastError,
        waitingForNetwork = true,
        reconnecting = false,
      )
    )
    RemoteForegroundService.start(context, snapshot)
  }

  private fun stopAutoConnectKeepAlive(context: Context) {
    mainHandler.removeCallbacks(reconnectRunnable)
    reconnectPending = false
    waitingForNetwork = false
    reconnectAttempt = 0
    activeNetwork = null
    unregisterNetworkCallback()
    unregisterWakeReceiver()
    closeTransportAndServer()
    RemoteForegroundService.stop(context)
    peers.clear()
    karsaPeers.clear()
    updateSnapshot(Snapshot(state = ConnectionState.DISCONNECTED))
  }

  private fun ensureNetworkCallback(context: Context) {
    if (networkCallback != null) return
    val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return
    val cb =
      object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
          mainHandler.post { handleNetworkAvailable(network) }
        }

        override fun onLost(network: Network) {
          mainHandler.post { handleNetworkLost(network) }
        }
      }
    networkCallback = cb
    runCatching { cm.registerDefaultNetworkCallback(cb) }
  }

  internal fun handleNetworkAvailable(network: Network?) {
    if (!autoConnectSession || manualDisconnect || host == null) return
    val ctx = host?.context() ?: return
    if (!RemotePrefs.isEnabled(ctx) || !RemotePrefs.isAutoConnectEnabled(ctx)) {
      stopAutoConnectKeepAlive(ctx)
      return
    }
    val previous = activeNetwork
    if (network != null) {
      activeNetwork = network
    }
    val fresh = RemotePrefs.getAutoConnectConfig(ctx)
    if (!fresh.isReady()) return
    if (waitingForNetwork || reconnectPending) {
      mainHandler.removeCallbacks(reconnectRunnable)
      waitingForNetwork = false
      reconnectPending = false
      reconnectAttempt = 0
      unregisterWakeReceiver()
      startConnection(fresh, sessionApprovedFingerprint = null)
    } else if (previous != null && network != null && previous != network && transport != null) {
      // Default route switched (for example Wi-Fi to cellular); reconnect immediately instead of
      // waiting for the 6-minute socket read timeout on the stale interface.
      reconnectAttempt = 0
      startConnection(fresh, sessionApprovedFingerprint = null)
    }
  }

  internal fun handleNetworkLost(network: Network?) {
    if (network != null && network == activeNetwork) {
      activeNetwork = null
    }
    if (!autoConnectSession || manualDisconnect || host == null) return
    val ctx = host?.context() ?: return
    val cfg = snapshot.config ?: RemotePrefs.getAutoConnectConfig(ctx)
    if (cfg.serverType != RemotePrefs.ServerType.EXTERNAL) return
    if (reconnectPending && !hasNetwork(ctx)) {
      enterWaitingForNetwork(ctx, cfg, snapshot.lastError)
    }
  }

  private fun registerWakeReceiver(context: Context) {
    if (wakeReceiver != null) return
    val receiver =
      object : BroadcastReceiver() {
        override fun onReceive(ctx: Context, intent: Intent) {
          when (intent.action) {
            PowerManager.ACTION_DEVICE_IDLE_MODE_CHANGED -> {
              val pm = ctx.getSystemService(Context.POWER_SERVICE) as? PowerManager
              if (pm != null && !pm.isDeviceIdleMode) {
                mainHandler.post { handleWakeOpportunity() }
              }
            }
            Intent.ACTION_SCREEN_ON -> mainHandler.post { handleWakeOpportunity() }
          }
        }
      }
    val filter =
      IntentFilter().apply {
        addAction(PowerManager.ACTION_DEVICE_IDLE_MODE_CHANGED)
        addAction(Intent.ACTION_SCREEN_ON)
      }
    wakeReceiver = receiver
    runCatching {
      ContextCompat.registerReceiver(
        context.applicationContext,
        receiver,
        filter,
        ContextCompat.RECEIVER_NOT_EXPORTED,
      )
    }
  }

  private fun unregisterWakeReceiver() {
    val receiver = wakeReceiver ?: return
    wakeReceiver = null
    val ctx = host?.context() ?: return
    runCatching { ctx.applicationContext.unregisterReceiver(receiver) }
  }

  internal fun handleWakeOpportunity() {
    if (!autoConnectSession || manualDisconnect || !reconnectPending || host == null) return
    val ctx = host?.context() ?: return
    if (!RemotePrefs.isEnabled(ctx) || !RemotePrefs.isAutoConnectEnabled(ctx)) {
      stopAutoConnectKeepAlive(ctx)
      return
    }
    val fresh = RemotePrefs.getAutoConnectConfig(ctx)
    if (!fresh.isReady()) return
    if (fresh.serverType == RemotePrefs.ServerType.EXTERNAL && !hasNetwork(ctx)) {
      enterWaitingForNetwork(ctx, fresh, snapshot.lastError)
      return
    }
    mainHandler.removeCallbacks(reconnectRunnable)
    reconnectPending = false
    reconnectAttempt = 0
    unregisterWakeReceiver()
    startConnection(fresh, sessionApprovedFingerprint = null)
  }

  internal fun computeReconnectDelayMs(
    attempt: Int,
    persistent: Boolean,
    jitterUnit: Double = ThreadLocalRandom.current().nextDouble(-1.0, 1.0),
  ): Long {
    val shift = (attempt - 1).coerceIn(0, MAX_BACKOFF_SHIFT)
    val cap = if (persistent) MAX_AUTOCONNECT_RECONNECT_DELAY_MS else MAX_RECONNECT_DELAY_MS
    val base = (BASE_RECONNECT_DELAY_MS shl shift).coerceAtMost(cap)
    val clampedJitter = jitterUnit.coerceIn(-1.0, 1.0)
    val jittered = (base * (1.0 + clampedJitter * RECONNECT_JITTER_RATIO)).roundToLong()
    return jittered.coerceIn(BASE_RECONNECT_DELAY_MS, cap)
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
    networkCheckOverride?.let { return it() }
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

    val hook = connectHook
    if (hook != null) {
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
          waitingForNetwork = false,
          reconnecting = reconnectAttempt > 0,
        )
      )
      hook(config, sessionApprovedFingerprint)
      return
    }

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
        if (autoConnectSession && RemotePrefs.isEnabled(context) && RemotePrefs.isAutoConnectEnabled(context)) {
          handleTransportDisconnected(
            config,
            e.message ?: context.getString(R.string.remote_error_local_server_failed),
            unexpected = true,
          )
          return
        }
        updateSnapshot(
          Snapshot(
            state = ConnectionState.ERROR,
            config = config,
            lastError = e.message ?: context.getString(R.string.remote_error_local_server_failed),
          )
        )
        serviceHost.connectionStatus(context.getString(R.string.remote_error_local_server_failed))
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
        waitingForNetwork = false,
        reconnecting = reconnectAttempt > 0,
      )
    )
    RemoteForegroundService.start(context, snapshot)
    if (reconnectAttempt == 0) {
      serviceHost.connectionStatus(context.getString(R.string.remote_status_connecting))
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
        val source = transport
        mainHandler.post {
          if (source != null && transport === source) handleInboundMessage(config, message)
        }
      }

      override fun onUntrustedCertificate(hostPort: String, sha256Hex: String, subject: String) {
        mainHandler.post {
          reconnectPending = false
          waitingForNetwork = false
          unregisterWakeReceiver()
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
        mainHandler.post { handleTransportDisconnected(config, reason, unexpected) }
      }
    }

  internal fun handleTransportDisconnected(
    config: RemotePrefs.ConnectionConfig,
    reason: String?,
    unexpected: Boolean,
  ) {
    if (manualDisconnect || snapshot.pendingCert != null) return
    val serviceHost = host ?: return
    val ctx = serviceHost.context()
    val wasRelayJoined = relayJoined
    relayJoined = false
    mainHandler.removeCallbacks(nonKarsaPeerCheckRunnable)
    serviceHost.onReleaseRemoteKeys()
    peers.clear()
    karsaPeers.clear()
    if (wasRelayJoined) {
      serviceHost.playLocalSound(R.raw.remote_disconnected)
    }

    val persistentAutoConnect =
      autoConnectSession && RemotePrefs.isEnabled(ctx) && RemotePrefs.isAutoConnectEnabled(ctx)
    if (unexpected && persistentAutoConnect) {
      exitRemoteKeyboardMode(ctx, announce = false)
      val freshConfig = RemotePrefs.getAutoConnectConfig(ctx).takeIf { it.isReady() } ?: config
      if (freshConfig.serverType == RemotePrefs.ServerType.EXTERNAL && !hasNetwork(ctx)) {
        enterWaitingForNetwork(ctx, freshConfig, reason)
        return
      }
      reconnectAttempt++
      val delay = computeReconnectDelayMs(reconnectAttempt, persistent = true)
      waitingForNetwork = false
      reconnectPending = true
      if (freshConfig.serverType == RemotePrefs.ServerType.EXTERNAL) {
        ensureNetworkCallback(ctx)
      }
      registerWakeReceiver(ctx)
      updateSnapshot(
        snapshot.copy(
          state = ConnectionState.CONNECTING,
          config = freshConfig,
          controllingRemote = false,
          peerCount = 0,
          lastError = reason,
          waitingForNetwork = false,
          reconnecting = true,
        )
      )
      RemoteForegroundService.update(ctx, snapshot)
      mainHandler.removeCallbacks(reconnectRunnable)
      mainHandler.postDelayed(reconnectRunnable, delay)
      return
    }

    if (unexpected && reconnectAttempt < MAX_RECONNECT_ATTEMPTS) {
      exitRemoteKeyboardMode(ctx, announce = false)
      reconnectAttempt++
      val delay = computeReconnectDelayMs(reconnectAttempt, persistent = false)
      reconnectPending = true
      updateSnapshot(
        snapshot.copy(
          state = ConnectionState.CONNECTING,
          controllingRemote = false,
          peerCount = 0,
          lastError = reason,
          waitingForNetwork = false,
          reconnecting = true,
        )
      )
      RemoteForegroundService.update(ctx, snapshot)
      mainHandler.removeCallbacks(reconnectRunnable)
      mainHandler.postDelayed(reconnectRunnable, delay)
    } else {
      autoConnectSession = false
      reconnectPending = false
      waitingForNetwork = false
      unregisterNetworkCallback()
      unregisterWakeReceiver()
      RemoteForegroundService.stop(ctx)
      updateSnapshot(
        Snapshot(
          state = ConnectionState.ERROR,
          config = config,
          lastError = reason ?: ctx.getString(R.string.remote_error_connection_lost),
        )
      )
      serviceHost.connectionStatus(ctx.getString(R.string.remote_error_connection_lost))
      exitRemoteKeyboardMode(ctx, announce = true)
    }
  }

  internal fun handleInboundMessage(config: RemotePrefs.ConnectionConfig, message: RemoteProtocol.Message) {
    val serviceHost = host ?: return
    val ctx = serviceHost.context()
    when (message) {
      is RemoteProtocol.Message.ChannelJoined -> {
        val wasRelayJoined = relayJoined
        relayJoined = true
        reconnectAttempt = 0
        reconnectPending = false
        waitingForNetwork = false
        unregisterWakeReceiver()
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
            waitingForNetwork = false,
            reconnecting = false,
          )
        )
        RemoteForegroundService.update(ctx, snapshot)
        if (!wasRelayJoined) {
          serviceHost.playLocalSound(R.raw.remote_connected)
        }
        serviceHost.connectionStatus(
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
        serviceHost.connectionStatus(
          ctx.getString(
            if (config.role == RemotePrefs.Role.LEADER) R.string.remote_peer_connected_leader
            else R.string.remote_peer_connected_follower
          ),
          R.raw.remote_connected,
        )
        if (config.role == RemotePrefs.Role.FOLLOWER) {
          scheduleNonKarsaKeyboardCheck(ctx)
        }
      }
      is RemoteProtocol.Message.ClientLeft -> {
        val removed = peers.remove(message.peer.id)
        karsaPeers.remove(message.peer.id)
        if (removed == null) return
        if (peers.size == 1) sendKarsaHello()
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
          serviceHost.connectionStatus(ctx.getString(R.string.remote_peer_disconnected_follower), R.raw.remote_disconnected)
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
          serviceHost.connectionStatus(ctx.getString(msgRes), R.raw.remote_disconnected)
        }
      }
      is RemoteProtocol.Message.Error -> {
        val wasRelayJoined = relayJoined
        relayJoined = false
        manualDisconnect = true
        autoConnectSession = false
        reconnectPending = false
        waitingForNetwork = false
        unregisterNetworkCallback()
        unregisterWakeReceiver()
        mainHandler.removeCallbacks(reconnectRunnable)
        mainHandler.removeCallbacks(nonKarsaPeerCheckRunnable)
        serviceHost.onReleaseRemoteKeys()
        closeTransportAndServer()
        RemoteForegroundService.stop(ctx)
        peers.clear()
        karsaPeers.clear()
        updateSnapshot(Snapshot(state = ConnectionState.ERROR, config = config, lastError = message.code))
        if (wasRelayJoined) {
          serviceHost.playLocalSound(R.raw.remote_disconnected)
        }
        serviceHost.connectionStatus(ctx.getString(R.string.remote_error_server, message.code))
        exitRemoteKeyboardMode(ctx, announce = true)
      }
      is RemoteProtocol.Message.VersionMismatch -> {
        val wasRelayJoined = relayJoined
        relayJoined = false
        manualDisconnect = true
        autoConnectSession = false
        reconnectPending = false
        waitingForNetwork = false
        unregisterNetworkCallback()
        unregisterWakeReceiver()
        mainHandler.removeCallbacks(reconnectRunnable)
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
        if (wasRelayJoined) {
          serviceHost.playLocalSound(R.raw.remote_disconnected)
        }
        serviceHost.connectionStatus(ctx.getString(R.string.remote_error_version_mismatch))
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
        if (
          message.supportsBraille && peerId != null && peerId == peers.keys.singleOrNull() &&
            peers[peerId]?.role != config.role && snapshot.state == ConnectionState.CONNECTED
        ) {
          braillePeer = peerId
          if (snapshot.isFollower) refreshBrailleState()
        }
      }
      is RemoteProtocol.Message.BrailleState -> {
        if (!snapshot.isLeader || braillePeer == null || message.origin != braillePeer) return
        if (brailleDots != 0 && message.session == brailleSession) return
        brailleSession = message.session
        brailleSequence = 0
        brailleDots = message.dots
        if (isControllingRemote()) serviceHost.onRemoteBrailleState(brailleDots)
      }
      is RemoteProtocol.Message.BrailleInput -> {
        if (!isFollowerConnected() || braillePeer == null || message.origin != braillePeer ||
          message.session != brailleSession || brailleDots == 0 ||
          message.sequence <= brailleSequence) return
        if (message.sequence != brailleSequence + 1 || message.mask >= (1 shl brailleDots) ||
          serviceHost.localBrailleDots() != brailleDots) {
          refreshBrailleState()
          return
        }
        brailleSequence = message.sequence
        serviceHost.onRemoteBrailleInput(message)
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
      host?.connectionStatus(context.getString(R.string.remote_keyboard_mode_enabled), interrupt = false)
    }
  }

  private fun exitRemoteKeyboardMode(context: Context?, announce: Boolean) {
    if (!remoteKeyboardModeActive) return
    remoteKeyboardModeActive = false
    host?.onRemoteKeyboardModeChanged(false)
    if (announce && context != null) {
      host?.connectionStatus(context.getString(R.string.remote_keyboard_mode_disabled), interrupt = false)
    }
  }

  @JvmStatic
  fun onPauseChanged(paused: Boolean) {
    if (isControllingRemote() && brailleDots != 0) {
      host?.onRemoteBrailleState(if (paused) 0 else brailleDots)
    }
    refreshBrailleState()
  }

  @JvmStatic
  @MainThread
  fun refreshBrailleState() {
    if (!isFollowerConnected() || braillePeer == null) return
    brailleSession = if (brailleSession == Int.MAX_VALUE) 1 else brailleSession + 1
    brailleSequence = 0
    brailleDots = host?.localBrailleDots() ?: 0
    sendFrame(RemoteProtocol.encodeBrailleState(brailleSession, brailleDots))
  }

  @MainThread
  fun sendBraille(mask: Int, direction: String = "", fingers: Int = 0): Boolean {
    if (!isControllingRemote() || braillePeer == null || brailleDots == 0 ||
      mask !in 0 until (1 shl brailleDots)) return false
    val input = RemoteProtocol.Message.BrailleInput(
      brailleSession, brailleSequence + 1, mask, direction, fingers, null
    )
    if (!sendFrame(RemoteProtocol.encodeBrailleInput(input), droppable = true)) return false
    brailleSequence++
    return true
  }

  private fun sendKarsaHello() {
    sendFrame(
      RemoteProtocol.encodeKarsaHello(
        version = BuildConfig.KARSA_VERSION,
        apiLevel = Build.VERSION.SDK_INT,
        supportsExplore = true,
        supportsSyntheticTouch = FeatureSupport.supportGestureDetection(),
        supportsBraille = snapshot.isFollower || FeatureSupport.supportPassthrough(),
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
    val wasControlling = isControllingRemote()
    val previousDots = brailleDots
    snapshot = next
    if (next.state != ConnectionState.CONNECTED || peers.keys.singleOrNull() != braillePeer) {
      braillePeer = null
      brailleDots = 0
    }
    if (previousDots != 0 && (brailleDots == 0 || wasControlling != isControllingRemote())) {
      host?.onRemoteBrailleState(if (isControllingRemote()) brailleDots else 0)
    }
    for (listener in listeners) {
      listener.onStateChanged(next)
    }
  }
}
