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

package com.google.android.accessibility.talkback.audio

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build
import android.os.IBinder
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Method
import kotlin.system.exitProcess

/**
 * Controls Android's preferred output device for the accessibility audio strategy as the shell
 * user, either inside Shizuku's user service or through `app_process` (`main`).
 *
 * Setting or clearing a strategy preferred device requires `MODIFY_AUDIO_ROUTING`, which shell
 * holds. Using `AudioManager.getDevicesStatic` as shell also reads real Bluetooth addresses so
 * specific Bluetooth, wired, and USB sinks can be targeted directly.
 */
object AccessibilityAudioOutput {
  /** AudioDeviceAttributes.ROLE_OUTPUT. */
  private const val ROLE_OUTPUT = 2
  private const val SUCCESS = 0
  private const val BAD_VALUE = -2

  internal sealed class TargetSpec {
    object Clear : TargetSpec()
    object Speaker : TargetSpec()
    data class Device(val type: Int, val name: String) : TargetSpec()
  }

  /**
   * Resets a stuck system-chosen accessibility output (such as the earpiece after a call).
   * Leaves an explicit app-chosen preferred device untouched. Returns null on success.
   */
  fun reset(): String? =
    try {
      val audio = audioService()
      val strategy = accessibilityStrategy() ?: return "No audio strategy for accessibility"
      val chosen = method(audio, "getPreferredDevicesForStrategy", 1).invoke(audio, strategy)
      if (chosen is List<*> && chosen.isNotEmpty()) {
        // An app chose it on purpose. Clearing would undo that.
        return "An app chose the accessibility output: $chosen"
      }
      val speaker = deviceAttributes(AudioDeviceInfo.TYPE_BUILTIN_SPEAKER, "")
      val set = method(audio, "setPreferredDevicesForStrategy", 2).invoke(audio, strategy, listOf(speaker))
      val cleared = method(audio, "removePreferredDevicesForStrategy", 1).invoke(audio, strategy)
      when {
        set != SUCCESS -> "Choosing the speaker failed with $set"
        cleared != SUCCESS -> "Clearing the output failed with $cleared"
        else -> null
      }
    } catch (e: InvocationTargetException) {
      e.targetException.toString()
    } catch (e: Exception) {
      e.toString()
    }

  /**
   * Sets or clears the preferred output for the accessibility audio strategy according to
   * [argument]: `""` / `"default"` clears, `"speaker"` picks the built-in speaker, and
   * `"device:<type>:<name>"` resolves a connected external output. Returns null on success.
   */
  fun setOutput(argument: String): String? {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
      return "Requires Android 13 or newer"
    }
    return try {
      val audio = audioService()
      val strategy = accessibilityStrategy() ?: return "No audio strategy for accessibility"
      when (val spec = parseSpec(argument)) {
        TargetSpec.Clear -> clearStrategy(audio, strategy)
        TargetSpec.Speaker ->
          setStrategyDevice(audio, strategy, AudioDeviceInfo.TYPE_BUILTIN_SPEAKER, "")
        is TargetSpec.Device -> {
          val matched = findConnectedDevice(spec.type, spec.name)
            ?: return clearStrategy(audio, strategy)
          setStrategyDevice(audio, strategy, matched.type, matched.address)
        }
      }
    } catch (e: InvocationTargetException) {
      e.targetException.toString()
    } catch (e: Exception) {
      e.toString()
    }
  }

  internal fun parseSpec(argument: String): TargetSpec {
    val trimmed = argument.trim()
    if (trimmed.isEmpty() || trimmed == "default") return TargetSpec.Clear
    if (trimmed == "speaker") return TargetSpec.Speaker
    if (trimmed.startsWith("device:")) {
      val parts = trimmed.split(":", limit = 3)
      if (parts.size >= 3) {
        val type = parts[1].toIntOrNull() ?: 0
        val name = parts[2].trim()
        if (name.isNotEmpty()) return TargetSpec.Device(type, name)
      } else if (parts.size == 2) {
        val name = parts[1].trim()
        if (name.isNotEmpty()) return TargetSpec.Device(0, name)
      }
    }
    return TargetSpec.Clear
  }

  private fun setStrategyDevice(audio: Any, strategy: Int, type: Int, address: String): String? {
    val attr = deviceAttributes(type, address)
    val result = method(audio, "setPreferredDevicesForStrategy", 2).invoke(audio, strategy, listOf(attr))
    return if (result == SUCCESS) null else "Setting accessibility output failed with $result"
  }

  private fun clearStrategy(audio: Any, strategy: Int): String? {
    val result = method(audio, "removePreferredDevicesForStrategy", 1).invoke(audio, strategy)
    // AudioService returns BAD_VALUE when no preferred device is currently set for the strategy.
    return if (result == SUCCESS || result == BAD_VALUE) null else "Clearing accessibility output failed with $result"
  }

  private fun findConnectedDevice(requestedType: Int, requestedName: String): AudioDeviceInfo? {
    val devices = connectedOutputs()
    val sorted = devices.filter { it.isSink && isExternalType(it.type) }.sortedBy { outputPriority(it.type) }
    return sorted.firstOrNull { dev ->
      requestedType != 0 &&
        requestedType != AudioDeviceInfo.TYPE_BLUETOOTH_SCO &&
        dev.type == requestedType &&
        dev.productName?.toString()?.trim().equals(requestedName, ignoreCase = true)
    }
      ?: sorted.firstOrNull { dev ->
        dev.productName?.toString()?.trim().equals(requestedName, ignoreCase = true)
      }
      ?: sorted.firstOrNull { dev ->
        requestedType != 0 && dev.type == requestedType
      }
  }

  @Suppress("UNCHECKED_CAST")
  private fun connectedOutputs(): Array<AudioDeviceInfo> {
    val result =
      AudioManager::class.java
        .getMethod("getDevicesStatic", Int::class.javaPrimitiveType)
        .invoke(null, AudioManager.GET_DEVICES_OUTPUTS)
    return (result as? Array<AudioDeviceInfo>) ?: emptyArray()
  }

  @SuppressLint("InlinedApi")
  private fun isExternalType(type: Int): Boolean =
    when (type) {
      AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
      AudioDeviceInfo.TYPE_BLUETOOTH_SCO,
      AudioDeviceInfo.TYPE_BLE_HEADSET,
      AudioDeviceInfo.TYPE_BLE_SPEAKER,
      AudioDeviceInfo.TYPE_BLE_BROADCAST,
      AudioDeviceInfo.TYPE_WIRED_HEADSET,
      AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
      AudioDeviceInfo.TYPE_USB_HEADSET,
      AudioDeviceInfo.TYPE_USB_DEVICE,
      AudioDeviceInfo.TYPE_HEARING_AID -> true
      else -> false
    }

  @SuppressLint("InlinedApi")
  private fun outputPriority(type: Int): Int =
    when (type) {
      AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
      AudioDeviceInfo.TYPE_WIRED_HEADSET,
      AudioDeviceInfo.TYPE_USB_HEADSET,
      AudioDeviceInfo.TYPE_USB_DEVICE,
      AudioDeviceInfo.TYPE_HEARING_AID -> 0
      AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
      AudioDeviceInfo.TYPE_BLE_HEADSET,
      AudioDeviceInfo.TYPE_BLE_SPEAKER,
      AudioDeviceInfo.TYPE_BLE_BROADCAST -> 1
      AudioDeviceInfo.TYPE_BLUETOOTH_SCO -> 3
      else -> 2
    }

  private fun deviceAttributes(type: Int, address: String): Any =
    Class.forName("android.media.AudioDeviceAttributes")
      .getConstructor(Int::class.javaPrimitiveType, Int::class.javaPrimitiveType, String::class.java)
      .newInstance(ROLE_OUTPUT, type, address)

  /** Runs from adb or Shizuku's process fallback, through app_process. */
  @JvmStatic
  fun main(args: Array<String>) {
    val error =
      if (args.isNotEmpty() && args[0] == "set") {
        setOutput(args.getOrElse(1) { "" })
      } else {
        reset()
      }
    println(error ?: "Accessibility audio output updated")
    exitProcess(if (error == null) 0 else 1)
  }

  private fun audioService(): Any {
    val binder =
      Class.forName("android.os.ServiceManager")
        .getMethod("getService", String::class.java)
        .invoke(null, Context.AUDIO_SERVICE) as IBinder
    return Class.forName("android.media.IAudioService\$Stub")
      .getMethod("asInterface", IBinder::class.java)
      .invoke(null, binder)!!
  }

  /** The ID of the audio policy's strategy for accessibility audio. */
  private fun accessibilityStrategy(): Int? {
    val strategyClass = Class.forName("android.media.audiopolicy.AudioProductStrategy")
    val strategies = strategyClass.getMethod("getAudioProductStrategies").invoke(null) as List<*>
    val supports = strategyClass.getMethod("supportsAudioAttributes", AudioAttributes::class.java)
    val getId = strategyClass.getMethod("getId")
    val accessibility =
      AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ASSISTANCE_ACCESSIBILITY).build()
    return strategies.firstOrNull { supports.invoke(it, accessibility) == true }?.let { getId.invoke(it) as Int }
  }

  private fun method(target: Any, name: String, parameters: Int): Method =
    target.javaClass.methods.first { it.name == name && it.parameterCount == parameters }
}
