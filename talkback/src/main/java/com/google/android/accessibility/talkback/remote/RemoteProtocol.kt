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

import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/**
 * NVDA Remote v2 newline-delimited JSON protocol codec with Karsa extensions.
 *
 * Standard NVDA relays forward any JSON object with a "type" field to other peers in the channel,
 * so Karsa extensions travel unmodified over both public relays and Karsa's local relay server.
 */
object RemoteProtocol {

  const val PROTOCOL_VERSION = 2
  const val MAX_FRAME_BYTES = 262_144
  const val MAX_SEQUENCE_ITEMS = 1_024
  const val MAX_CLIPBOARD_CHARS = 8_192
  const val MAX_TEXT_CHARS = 8_192
  const val MAX_PEERS = 16

  const val TYPE_PROTOCOL_VERSION = "protocol_version"
  const val TYPE_JOIN = "join"
  const val TYPE_CHANNEL_JOINED = "channel_joined"
  const val TYPE_CLIENT_JOINED = "client_joined"
  const val TYPE_CLIENT_LEFT = "client_left"
  const val TYPE_PING = "ping"
  const val TYPE_MOTD = "motd"
  const val TYPE_ERROR = "error"
  const val TYPE_VERSION_MISMATCH = "version_mismatch"
  const val TYPE_NVDA_NOT_CONNECTED = "nvda_not_connected"

  const val TYPE_SPEAK = "speak"
  const val TYPE_CANCEL = "cancel"
  const val TYPE_PAUSE_SPEECH = "pause_speech"
  const val TYPE_TONE = "tone"
  const val TYPE_KEY = "key"
  const val TYPE_SET_CLIPBOARD_TEXT = "set_clipboard_text"

  const val TYPE_KARSA_HELLO = "karsa_hello"
  const val TYPE_BRAILLE_STATE = "karsa_braille_state"
  const val TYPE_BRAILLE_INPUT = "karsa_braille_input"
  const val TYPE_KARSA_GESTURE = "karsa_gesture"
  const val TYPE_KARSA_TOUCH = "karsa_touch"
  const val TYPE_KARSA_EARCON = "karsa_earcon"
  const val TYPE_KARSA_TEXT = "karsa_text"

  data class PeerInfo(
    val id: Int,
    val role: RemotePrefs.Role?,
  )

  data class TouchPoint(
    val x: Float,
    val y: Float,
  )

  sealed class Message {
    data class ChannelJoined(
      val channel: String,
      val origin: Int?,
      val peers: List<PeerInfo>,
    ) : Message()

    data class ClientJoined(val peer: PeerInfo) : Message()

    data class ClientLeft(val peer: PeerInfo) : Message()

    data object Ping : Message()

    data class Motd(val text: String, val forceDisplay: Boolean) : Message()

    data class Error(val code: String) : Message()

    data object VersionMismatch : Message()

    data object PeerNotConnected : Message()

    data class Speak(
      val text: String,
      val priority: Int,
      val language: String?,
      val origin: Int?,
    ) : Message()

    data class Cancel(val origin: Int?) : Message()

    data class PauseSpeech(val paused: Boolean, val origin: Int?) : Message()

    data class Tone(
      val hz: Int,
      val lengthMs: Int,
      val leftVolume: Int,
      val rightVolume: Int,
      val origin: Int?,
    ) : Message()

    data class Key(
      val vkCode: Int,
      val scanCode: Int,
      val extended: Boolean,
      val pressed: Boolean,
      val androidKeyCode: Int?,
      val unicodeChar: Int?,
      val metaState: Int?,
      val origin: Int?,
    ) : Message()

    data class SetClipboardText(val text: String, val origin: Int?) : Message()

    data class KarsaHello(
      val version: String,
      val apiLevel: Int,
      val supportsExplore: Boolean,
      val supportsSyntheticTouch: Boolean,
      val origin: Int?,
      val supportsBraille: Boolean = false,
    ) : Message()

    data class BrailleState(val session: Int, val dots: Int, val origin: Int?) : Message()

    data class BrailleInput(
      val session: Int,
      val sequence: Int,
      val mask: Int,
      val direction: String,
      val fingers: Int,
      val origin: Int?,
    ) : Message()

    data class KarsaGesture(val gestureId: Int, val origin: Int?) : Message()

    data class KarsaTouch(
      val mode: String,
      val points: List<TouchPoint>,
      val durationMs: Long,
      val origin: Int?,
    ) : Message()

    data class KarsaEarcon(
      val soundName: String,
      val rate: Float,
      val volume: Float,
      val origin: Int?,
    ) : Message()

    data class KarsaText(
      val text: String,
      val replace: Boolean,
      val submit: Boolean,
      val origin: Int?,
    ) : Message()

    data class Unknown(val type: String) : Message()
  }

  fun encodeProtocolVersion(): String =
    JSONObject()
      .put("type", TYPE_PROTOCOL_VERSION)
      .put("version", PROTOCOL_VERSION)
      .toString()

  fun encodeJoin(channel: String, role: RemotePrefs.Role): String =
    JSONObject()
      .put("type", TYPE_JOIN)
      .put("channel", channel)
      .put("connection_type", role.wireValue)
      .toString()

  fun encodePing(): String = JSONObject().put("type", TYPE_PING).toString()

  fun encodeSpeak(text: String, priority: Int = 0, language: String? = null): String {
    val sequence = JSONArray()
    if (!language.isNullOrBlank()) {
      sequence.put(JSONArray().put("LangChangeCommand").put(JSONObject().put("lang", language)))
    }
    sequence.put(text.take(MAX_TEXT_CHARS))
    return JSONObject()
      .put("type", TYPE_SPEAK)
      .put("sequence", sequence)
      .put("priority", priority.coerceIn(0, 2))
      .toString()
  }

  fun encodeCancel(): String = JSONObject().put("type", TYPE_CANCEL).toString()

  fun encodeTone(hz: Int, lengthMs: Int, leftVolume: Int = 50, rightVolume: Int = 50): String =
    JSONObject()
      .put("type", TYPE_TONE)
      .put("hz", hz.coerceIn(20, 20_000))
      .put("length", lengthMs.coerceIn(1, 5_000))
      .put("left", leftVolume.coerceIn(0, 100))
      .put("right", rightVolume.coerceIn(0, 100))
      .toString()

  fun encodeKey(
    vkCode: Int,
    scanCode: Int,
    extended: Boolean,
    pressed: Boolean,
    androidKeyCode: Int? = null,
    unicodeChar: Int? = null,
    metaState: Int? = null,
  ): String {
    val obj =
      JSONObject()
        .put("type", TYPE_KEY)
        .put("vk_code", vkCode)
        .put("scan_code", scanCode)
        .put("extended", extended)
        .put("pressed", pressed)
    if (androidKeyCode != null) obj.put("android_keycode", androidKeyCode)
    if (unicodeChar != null && unicodeChar != 0) obj.put("unicode", unicodeChar)
    if (metaState != null && metaState != 0) obj.put("meta", metaState)
    return obj.toString()
  }

  fun encodeSetClipboardText(text: String): String =
    JSONObject()
      .put("type", TYPE_SET_CLIPBOARD_TEXT)
      .put("text", text.take(MAX_CLIPBOARD_CHARS))
      .toString()

  fun encodeKarsaHello(
    version: String,
    apiLevel: Int,
    supportsExplore: Boolean,
    supportsSyntheticTouch: Boolean,
    supportsBraille: Boolean = false,
  ): String =
    JSONObject()
      .put("type", TYPE_KARSA_HELLO)
      .put("version", version)
      .put("api_level", apiLevel)
      .put("supports_explore", supportsExplore)
      .put("supports_synthetic_touch", supportsSyntheticTouch)
      .put("supports_braille", supportsBraille)
      .toString()

  fun encodeBrailleState(session: Int, dots: Int): String =
    JSONObject().put("type", TYPE_BRAILLE_STATE).put("session", session).put("dots", dots).toString()

  fun encodeBrailleInput(input: Message.BrailleInput): String =
    JSONObject()
      .put("type", TYPE_BRAILLE_INPUT)
      .put("session", input.session)
      .put("sequence", input.sequence)
      .put("mask", input.mask)
      .put("direction", input.direction)
      .put("fingers", input.fingers)
      .toString()

  fun encodeKarsaGesture(gestureId: Int): String =
    JSONObject()
      .put("type", TYPE_KARSA_GESTURE)
      .put("gesture_id", gestureId)
      .toString()

  fun encodeKarsaTouch(
    mode: String,
    points: List<TouchPoint>,
    durationMs: Long = 0L,
  ): String {
    val arr = JSONArray()
    for (p in points.take(32)) {
      arr.put(
        JSONObject()
          .put("x", p.x.coerceIn(0f, 1f).toDouble())
          .put("y", p.y.coerceIn(0f, 1f).toDouble())
      )
    }
    return JSONObject()
      .put("type", TYPE_KARSA_TOUCH)
      .put("mode", mode)
      .put("points", arr)
      .put("duration_ms", durationMs.coerceIn(0L, 5_000L))
      .toString()
  }

  fun encodeKarsaEarcon(soundName: String, rate: Float = 1f, volume: Float = 1f): String =
    JSONObject()
      .put("type", TYPE_KARSA_EARCON)
      .put("sound", soundName)
      .put("rate", rate.coerceIn(0.25f, 4f).toDouble())
      .put("volume", volume.coerceIn(0f, 1f).toDouble())
      .toString()

  fun encodeKarsaText(text: String, replace: Boolean, submit: Boolean): String =
    JSONObject()
      .put("type", TYPE_KARSA_TEXT)
      .put("text", text.take(MAX_TEXT_CHARS))
      .put("replace", replace)
      .put("submit", submit)
      .toString()

  /** Parses one newline-stripped JSON line, returning null on invalid framing or oversize payload. */
  fun decode(line: String): Message? {
    if (line.isEmpty() || line.toByteArray(Charsets.UTF_8).size > MAX_FRAME_BYTES) return null
    val obj =
      try {
        JSONObject(line)
      } catch (_: JSONException) {
        return null
      }
    val type = obj.optString("type", "")
    if (type.isEmpty() || type.length > 64) return null
    val origin =
      if (obj.has("origin") && !obj.isNull("origin")) {
        obj.optInt("origin", -1).takeIf { it >= 0 }
      } else {
        null
      }

    return when (type) {
      TYPE_CHANNEL_JOINED -> parseChannelJoined(obj, origin)
      TYPE_CLIENT_JOINED -> parsePeer(obj.optJSONObject("client"), obj.optInt("user_id", -1))?.let { Message.ClientJoined(it) }
      TYPE_CLIENT_LEFT -> parsePeer(obj.optJSONObject("client"), obj.optInt("user_id", -1))?.let { Message.ClientLeft(it) }
      TYPE_PING -> Message.Ping
      TYPE_MOTD -> Message.Motd(obj.optString("motd", "").take(MAX_TEXT_CHARS), obj.optBoolean("force_display", false))
      TYPE_ERROR -> Message.Error(obj.optString("error", "unknown"))
      TYPE_VERSION_MISMATCH -> Message.VersionMismatch
      TYPE_NVDA_NOT_CONNECTED -> Message.PeerNotConnected
      TYPE_SPEAK -> parseSpeak(obj, origin)
      TYPE_CANCEL -> Message.Cancel(origin)
      TYPE_PAUSE_SPEECH -> Message.PauseSpeech(obj.optBoolean("switch", false), origin)
      TYPE_TONE ->
        Message.Tone(
          hz = obj.optInt("hz", 440).coerceIn(20, 20_000),
          lengthMs = obj.optInt("length", 50).coerceIn(1, 5_000),
          leftVolume = obj.optInt("left", 50).coerceIn(0, 100),
          rightVolume = obj.optInt("right", 50).coerceIn(0, 100),
          origin = origin,
        )
      TYPE_KEY ->
        Message.Key(
          vkCode = obj.optInt("vk_code", 0),
          scanCode = obj.optInt("scan_code", 0),
          extended = obj.optBoolean("extended", false),
          pressed = obj.optBoolean("pressed", false),
          androidKeyCode = obj.optInt("android_keycode", 0).takeIf { it > 0 },
          unicodeChar = obj.optInt("unicode", 0).takeIf { it != 0 },
          metaState = obj.optInt("meta", 0).takeIf { it != 0 },
          origin = origin,
        )
      TYPE_SET_CLIPBOARD_TEXT -> {
        if (!obj.has("text") || obj.isNull("text")) return null
        Message.SetClipboardText(obj.optString("text", "").take(MAX_CLIPBOARD_CHARS), origin)
      }
      TYPE_KARSA_HELLO ->
        Message.KarsaHello(
          version = obj.optString("version", ""),
          apiLevel = obj.optInt("api_level", 0),
          supportsExplore = obj.optBoolean("supports_explore", false),
          supportsBraille = obj.optBoolean("supports_braille", false),
          supportsSyntheticTouch = obj.optBoolean("supports_synthetic_touch", false),
          origin = origin,
        )
      TYPE_BRAILLE_STATE -> {
        val session = obj.opt("session") as? Int ?: return null
        val dots = obj.opt("dots") as? Int ?: return null
        if (session <= 0 || (dots != 0 && dots != 6 && dots != 8)) return null
        Message.BrailleState(session, dots, origin)
      }
      TYPE_BRAILLE_INPUT -> {
        val session = obj.opt("session") as? Int ?: return null
        val sequence = obj.opt("sequence") as? Int ?: return null
        val mask = obj.opt("mask") as? Int ?: return null
        val direction = obj.opt("direction") as? String ?: return null
        val fingers = obj.opt("fingers") as? Int ?: return null
        if (session <= 0 || sequence <= 0 || mask !in 0..255) return null
        when (direction) {
          "" -> if (fingers != 0 || mask == 0) return null
          "UP", "DOWN", "LEFT", "RIGHT" ->
            if (fingers !in 1..4 || Integer.bitCount(mask) > 3) return null
          else -> return null
        }
        Message.BrailleInput(session, sequence, mask, direction, fingers, origin)
      }
      TYPE_KARSA_GESTURE -> {
        if (!obj.has("gesture_id")) return null
        Message.KarsaGesture(obj.optInt("gesture_id", -1), origin)
      }
      TYPE_KARSA_TOUCH -> parseKarsaTouch(obj, origin)
      TYPE_KARSA_EARCON -> {
        val sound = obj.optString("sound", "")
        if (sound.isEmpty()) return null
        Message.KarsaEarcon(
          soundName = sound,
          rate = obj.optDouble("rate", 1.0).toFloat().coerceIn(0.25f, 4f),
          volume = obj.optDouble("volume", 1.0).toFloat().coerceIn(0f, 1f),
          origin = origin,
        )
      }
      TYPE_KARSA_TEXT -> {
        val text = obj.optString("text", "")
        Message.KarsaText(
          text = text.take(MAX_TEXT_CHARS),
          replace = obj.optBoolean("replace", false),
          submit = obj.optBoolean("submit", false),
          origin = origin,
        )
      }
      else -> Message.Unknown(type)
    }
  }

  private fun parseChannelJoined(obj: JSONObject, origin: Int?): Message.ChannelJoined {
    val channel = obj.optString("channel", "")
    val peers = mutableListOf<PeerInfo>()
    val clients = obj.optJSONArray("clients")
    if (clients != null) {
      val count = minOf(clients.length(), MAX_PEERS)
      for (i in 0 until count) {
        val peer = parsePeer(clients.optJSONObject(i), -1)
        if (peer != null && peer.id != origin) peers += peer
      }
    }
    if (peers.isEmpty()) {
      val userIds = obj.optJSONArray("user_ids")
      if (userIds != null) {
        val count = minOf(userIds.length(), MAX_PEERS)
        for (i in 0 until count) {
          val id = userIds.optInt(i, -1)
          if (id >= 0 && id != origin) {
            peers += PeerInfo(id, null)
          }
        }
      }
    }
    return Message.ChannelJoined(channel, origin, peers)
  }

  private fun parsePeer(clientObj: JSONObject?, fallbackId: Int): PeerInfo? {
    if (clientObj != null) {
      val id = clientObj.optInt("id", fallbackId)
      if (id < 0) return null
      val role = RemotePrefs.Role.fromWire(clientObj.optString("connection_type", ""))
      return PeerInfo(id, role)
    }
    return if (fallbackId >= 0) PeerInfo(fallbackId, null) else null
  }

  private fun parseSpeak(obj: JSONObject, origin: Int?): Message.Speak? {
    val sequence = obj.optJSONArray("sequence") ?: return null
    val count = minOf(sequence.length(), MAX_SEQUENCE_ITEMS)
    val sb = StringBuilder()
    var language: String? = null
    for (i in 0 until count) {
      val item = sequence.opt(i) ?: continue
      when (item) {
        is String -> {
          if (sb.length < MAX_TEXT_CHARS) {
            if (sb.isNotEmpty() && !sb.endsWith(" ") && !item.startsWith(" ")) {
              sb.append(' ')
            }
            sb.append(item)
          }
        }
        is JSONArray -> {
          val cmdName = item.optString(0, "")
          if (cmdName == "LangChangeCommand" && item.length() >= 2) {
            val fields = item.optJSONObject(1)
            val lang = fields?.optString("lang", "").orEmpty()
            if (lang.isNotBlank()) language = lang
          }
        }
      }
    }
    val text = sb.toString().take(MAX_TEXT_CHARS).trim()
    if (text.isEmpty()) return null
    val priority = obj.optInt("priority", 0).coerceIn(0, 2)
    return Message.Speak(text, priority, language, origin)
  }

  private fun parseKarsaTouch(obj: JSONObject, origin: Int?): Message.KarsaTouch? {
    val mode = obj.optString("mode", "")
    if (mode.isEmpty()) return null
    val arr = obj.optJSONArray("points") ?: return null
    val count = minOf(arr.length(), 32)
    val points = ArrayList<TouchPoint>(count)
    for (i in 0 until count) {
      val pt = arr.optJSONObject(i) ?: continue
      val x = pt.optDouble("x", Double.NaN)
      val y = pt.optDouble("y", Double.NaN)
      if (!x.isNaN() && !y.isNaN()) {
        points += TouchPoint(x.toFloat().coerceIn(0f, 1f), y.toFloat().coerceIn(0f, 1f))
      }
    }
    if (points.isEmpty()) return null
    val duration = obj.optLong("duration_ms", 0L).coerceIn(0L, 5_000L)
    return Message.KarsaTouch(mode, points, duration, origin)
  }
}
