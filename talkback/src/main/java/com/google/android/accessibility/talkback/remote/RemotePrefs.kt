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
import android.content.SharedPreferences
import android.net.Uri
import android.os.Build
import com.google.android.accessibility.talkback.R
import com.google.android.accessibility.utils.FeatureSupport
import com.google.android.accessibility.utils.SharedPreferencesUtils
import java.security.SecureRandom
import org.json.JSONObject

/** Persistent configuration and secret storage for Karsa Remote. */
object RemotePrefs {

  const val DEFAULT_PORT = 6837
  const val DEFAULT_HOST = "nvdaremote.com"
  const val SECRETS_PREFS_NAME = "karsa_remote_secrets"
  const val MAX_TRUSTED_FINGERPRINTS = 64
  private const val GENERATED_KEY_LENGTH = 8
  private const val KEY_ALPHABET = "abcdefghjkmnpqrstuvwxyz23456789"

  enum class Role(val wireValue: String, val prefValue: String) {
    LEADER("master", "leader"),
    FOLLOWER("slave", "follower");

    companion object {
      fun fromPref(value: String?): Role = entries.firstOrNull { it.prefValue == value } ?: LEADER

      fun fromWire(value: String?): Role? = entries.firstOrNull { it.wireValue == value }
    }
  }

  enum class ServerType(val prefValue: String) {
    EXTERNAL("external"),
    LOCAL("local");

    companion object {
      fun fromPref(value: String?): ServerType =
        entries.firstOrNull { it.prefValue == value } ?: EXTERNAL
    }
  }

  data class ConnectionConfig(
    val role: Role,
    val serverType: ServerType,
    val host: String,
    val port: Int,
    val channelKey: String,
  ) {
    fun isReady(): Boolean {
      if (channelKey.isBlank()) return false
      if (port !in 1..65535) return false
      return serverType == ServerType.LOCAL || host.isNotBlank()
    }

    fun hostDisplay(): String =
      if (serverType == ServerType.LOCAL) {
        "localhost:$port"
      } else if (port == DEFAULT_PORT) {
        host
      } else {
        "$host:$port"
      }
  }

  private val random = SecureRandom()

  private fun prefs(context: Context): SharedPreferences =
    SharedPreferencesUtils.getSharedPreferences(context)

  // Channel keys and trusted fingerprints live in a separate file excluded from unencrypted backup.
  private fun secretPrefs(context: Context): SharedPreferences =
    context.applicationContext.getSharedPreferences(SECRETS_PREFS_NAME, Context.MODE_PRIVATE)

  @JvmStatic
  fun isEnabled(context: Context): Boolean =
    prefs(context).getBoolean(context.getString(R.string.pref_remote_enabled_key), false)

  @JvmStatic
  fun setEnabled(context: Context, enabled: Boolean) {
    prefs(context).edit().putBoolean(context.getString(R.string.pref_remote_enabled_key), enabled).apply()
  }

  @JvmStatic
  fun isAutoConnectEnabled(context: Context): Boolean =
    prefs(context).getBoolean(context.getString(R.string.pref_remote_autoconnect_key), false)

  @JvmStatic
  fun setAutoConnectEnabled(context: Context, enabled: Boolean) {
    prefs(context)
      .edit()
      .putBoolean(context.getString(R.string.pref_remote_autoconnect_key), enabled)
      .apply()
  }

  @JvmStatic
  fun getAutoConnectRole(context: Context): Role =
    Role.fromPref(prefs(context).getString(context.getString(R.string.pref_remote_autoconnect_mode_key), null))

  @JvmStatic
  fun setAutoConnectRole(context: Context, role: Role) {
    prefs(context)
      .edit()
      .putString(context.getString(R.string.pref_remote_autoconnect_mode_key), role.prefValue)
      .apply()
  }

  @JvmStatic
  fun getAutoConnectServerType(context: Context): ServerType =
    ServerType.fromPref(
      prefs(context).getString(context.getString(R.string.pref_remote_autoconnect_server_key), null)
    )

  @JvmStatic
  fun setAutoConnectServerType(context: Context, serverType: ServerType) {
    prefs(context)
      .edit()
      .putString(context.getString(R.string.pref_remote_autoconnect_server_key), serverType.prefValue)
      .apply()
  }

  @JvmStatic
  fun getAutoConnectHostRaw(context: Context): String =
    prefs(context)
      .getString(context.getString(R.string.pref_remote_autoconnect_host_key), DEFAULT_HOST)
      .orEmpty()
      .trim()

  @JvmStatic
  fun setAutoConnectHostRaw(context: Context, host: String) {
    prefs(context)
      .edit()
      .putString(context.getString(R.string.pref_remote_autoconnect_host_key), host.trim())
      .apply()
  }

  @JvmStatic
  fun getAutoConnectPort(context: Context): Int {
    val raw = prefs(context).getString(context.getString(R.string.pref_remote_autoconnect_port_key), null)
    return raw?.toIntOrNull()?.takeIf { it in 1..65535 } ?: DEFAULT_PORT
  }

  @JvmStatic
  fun setAutoConnectPort(context: Context, port: Int) {
    val clamped = port.coerceIn(1, 65535)
    prefs(context)
      .edit()
      .putString(context.getString(R.string.pref_remote_autoconnect_port_key), clamped.toString())
      .apply()
  }

  @JvmStatic
  fun getAutoConnectKey(context: Context): String =
    secretPrefs(context).getString(KEY_AUTOCONNECT_CHANNEL, "").orEmpty()

  @JvmStatic
  fun setAutoConnectKey(context: Context, key: String) {
    secretPrefs(context).edit().putString(KEY_AUTOCONNECT_CHANNEL, key.trim()).apply()
  }

  @JvmStatic
  fun getAutoConnectConfig(context: Context): ConnectionConfig {
    val serverType = getAutoConnectServerType(context)
    val (host, port) =
      if (serverType == ServerType.LOCAL) {
        "" to getAutoConnectPort(context)
      } else {
        parseHostAndPort(getAutoConnectHostRaw(context), DEFAULT_PORT)
      }
    return ConnectionConfig(
      role = getAutoConnectRole(context),
      serverType = serverType,
      host = host,
      port = port,
      channelKey = getAutoConnectKey(context),
    )
  }

  @JvmStatic
  fun getLastManualConfig(context: Context): ConnectionConfig {
    val sp = prefs(context)
    val serverType = ServerType.fromPref(sp.getString(KEY_LAST_SERVER_TYPE, null))
    val role = Role.fromPref(sp.getString(KEY_LAST_ROLE, null))
    val host = sp.getString(KEY_LAST_HOST, DEFAULT_HOST).orEmpty().trim()
    val port = sp.getInt(KEY_LAST_PORT, DEFAULT_PORT).takeIf { it in 1..65535 } ?: DEFAULT_PORT
    val key = secretPrefs(context).getString(KEY_LAST_CHANNEL, "").orEmpty()
    return ConnectionConfig(role, serverType, host, port, key)
  }

  @JvmStatic
  fun saveLastManualConfig(context: Context, config: ConnectionConfig) {
    prefs(context)
      .edit()
      .putString(KEY_LAST_ROLE, config.role.prefValue)
      .putString(KEY_LAST_SERVER_TYPE, config.serverType.prefValue)
      .putString(KEY_LAST_HOST, config.host.trim())
      .putInt(KEY_LAST_PORT, config.port.coerceIn(1, 65535))
      .apply()
    secretPrefs(context).edit().putString(KEY_LAST_CHANNEL, config.channelKey.trim()).apply()
  }

  /** Returns the best config for Quick Connect: auto-connect config if ready, else last manual. */
  @JvmStatic
  fun getQuickConnectConfig(context: Context): ConnectionConfig? {
    val auto = getAutoConnectConfig(context)
    if (isAutoConnectEnabled(context) && auto.isReady()) return auto
    val manual = getLastManualConfig(context)
    if (manual.isReady()) return manual
    if (auto.isReady()) return auto
    return null
  }

  @JvmStatic
  fun isMuteWhenLocal(context: Context): Boolean =
    prefs(context).getBoolean(context.getString(R.string.pref_remote_mute_when_local_key), false)

  @JvmStatic
  fun isForwardEarconsEnabled(context: Context): Boolean =
    prefs(context).getBoolean(context.getString(R.string.pref_remote_forward_earcons_key), true)

  @JvmStatic
  fun isConfirmDisconnectWhenControlled(context: Context): Boolean =
    prefs(context)
      .getBoolean(context.getString(R.string.pref_remote_confirm_disconnect_key), true)

  @JvmStatic
  fun isForwardExploreEnabled(context: Context): Boolean =
    Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
      prefs(context).getBoolean(context.getString(R.string.pref_remote_forward_explore_key), true)

  @JvmStatic
  fun getSwitchGestureKey(context: Context): String {
    val defaultKey =
      if (FeatureSupport.isMultiFingerGestureSupported()) {
        context.getString(R.string.pref_shortcut_2finger_3tap_hold_key)
      } else {
        NONE_GESTURE_KEY
      }
    return prefs(context)
      .getString(context.getString(R.string.pref_remote_switch_gesture_key), defaultKey)
      .orEmpty()
  }

  @JvmStatic
  fun setSwitchGestureKey(context: Context, gesturePrefKey: String) {
    prefs(context)
      .edit()
      .putString(context.getString(R.string.pref_remote_switch_gesture_key), gesturePrefKey)
      .apply()
  }

  @JvmStatic
  fun getQuickConnectGestureKey(context: Context): String {
    val defaultKey =
      if (FeatureSupport.supportGestureDetection()) {
        context.getString(R.string.pref_shortcut_1finger_4tap_key)
      } else {
        NONE_GESTURE_KEY
      }
    return prefs(context)
      .getString(context.getString(R.string.pref_remote_quick_connect_gesture_key), defaultKey)
      .orEmpty()
  }

  @JvmStatic
  fun setQuickConnectGestureKey(context: Context, gesturePrefKey: String) {
    prefs(context)
      .edit()
      .putString(context.getString(R.string.pref_remote_quick_connect_gesture_key), gesturePrefKey)
      .apply()
  }

  @JvmStatic
  fun getTrustedFingerprints(context: Context): Map<String, String> {
    val raw = secretPrefs(context).getString(KEY_TRUSTED_FINGERPRINTS, null) ?: return emptyMap()
    val obj = runCatching { JSONObject(raw) }.getOrNull() ?: return emptyMap()
    val result = LinkedHashMap<String, String>()
    val keys = obj.keys()
    while (keys.hasNext() && result.size < MAX_TRUSTED_FINGERPRINTS) {
      val hostPort = keys.next()
      val fp = obj.optString(hostPort, "")
      if (hostPort.isNotBlank() && fp.isNotBlank()) {
        result[hostPort] = fp
      }
    }
    return result
  }

  @JvmStatic
  fun getTrustedFingerprint(context: Context, hostPort: String): String? =
    getTrustedFingerprints(context)[hostPort]

  @JvmStatic
  fun trustFingerprint(context: Context, hostPort: String, sha256Hex: String) {
    val map = LinkedHashMap(getTrustedFingerprints(context))
    map.remove(hostPort)
    while (map.size >= MAX_TRUSTED_FINGERPRINTS) {
      val oldest = map.keys.firstOrNull() ?: break
      map.remove(oldest)
    }
    map[hostPort] = sha256Hex.lowercase()
    saveTrustedFingerprints(context, map)
  }

  @JvmStatic
  fun removeTrustedFingerprint(context: Context, hostPort: String) {
    val map = LinkedHashMap(getTrustedFingerprints(context))
    if (map.remove(hostPort) != null) {
      saveTrustedFingerprints(context, map)
    }
  }

  @JvmStatic
  fun clearTrustedFingerprints(context: Context) {
    secretPrefs(context).edit().remove(KEY_TRUSTED_FINGERPRINTS).apply()
  }

  private fun saveTrustedFingerprints(context: Context, map: Map<String, String>) {
    val obj = JSONObject()
    for ((k, v) in map) {
      obj.put(k, v)
    }
    secretPrefs(context).edit().putString(KEY_TRUSTED_FINGERPRINTS, obj.toString()).apply()
  }

  @JvmStatic
  fun generateChannelKey(): String {
    val sb = StringBuilder(GENERATED_KEY_LENGTH)
    repeat(GENERATED_KEY_LENGTH) {
      sb.append(KEY_ALPHABET[random.nextInt(KEY_ALPHABET.length)])
    }
    return sb.toString()
  }

  /** Parses "host", "host:port", or "[ipv6]:port" into a clean host and valid TCP port. */
  @JvmStatic
  fun parseHostAndPort(raw: String, fallbackPort: Int = DEFAULT_PORT): Pair<String, Int> {
    val trimmed = raw.trim()
    if (trimmed.isEmpty()) return "" to fallbackPort
    if (trimmed.startsWith("[")) {
      val close = trimmed.indexOf(']')
      if (close > 1) {
        val host = trimmed.substring(1, close)
        val rest = trimmed.substring(close + 1)
        val port =
          if (rest.startsWith(":")) {
            rest.substring(1).toIntOrNull()?.takeIf { it in 1..65535 } ?: fallbackPort
          } else {
            fallbackPort
          }
        return host to port
      }
    }
    val colon = trimmed.lastIndexOf(':')
    if (colon > 0 && trimmed.indexOf(':') == colon) {
      val port = trimmed.substring(colon + 1).toIntOrNull()
      if (port != null && port in 1..65535) {
        return trimmed.substring(0, colon).trim() to port
      }
    }
    return trimmed to fallbackPort
  }

  /** Builds a standard NVDA Remote connection URI for sharing the opposite peer role. */
  @JvmStatic
  fun buildConnectionLink(config: ConnectionConfig, externalHostForLocal: String? = null): String? {
    val targetHost =
      if (config.serverType == ServerType.LOCAL) {
        externalHostForLocal?.trim().orEmpty()
      } else {
        config.host.trim()
      }
    if (targetHost.isEmpty() || config.channelKey.isBlank()) return null
    val peerMode = if (config.role == Role.LEADER) "slave" else "master"
    val authority =
      if (config.port == DEFAULT_PORT) {
        targetHost
      } else {
        "$targetHost:${config.port}"
      }
    return Uri.Builder()
      .scheme("nvdaremote")
      .encodedAuthority(authority)
      .appendQueryParameter("key", config.channelKey)
      .appendQueryParameter("mode", peerMode)
      .build()
      .toString()
  }

  const val NONE_GESTURE_KEY = "none"
  private const val KEY_AUTOCONNECT_CHANNEL = "autoconnect_channel_key"
  private const val KEY_LAST_ROLE = "pref_remote_last_role"
  private const val KEY_LAST_SERVER_TYPE = "pref_remote_last_server_type"
  private const val KEY_LAST_HOST = "pref_remote_last_host"
  private const val KEY_LAST_PORT = "pref_remote_last_port"
  private const val KEY_LAST_CHANNEL = "last_channel_key"
  private const val KEY_TRUSTED_FINGERPRINTS = "trusted_fingerprints_json"
}
