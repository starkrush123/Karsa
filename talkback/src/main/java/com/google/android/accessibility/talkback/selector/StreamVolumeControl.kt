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

package com.google.android.accessibility.talkback.selector

import android.content.Context
import android.media.AudioManager
import android.os.Build
import com.google.android.accessibility.talkback.R
import com.google.android.accessibility.talkback.TalkBackService
import com.google.android.libraries.accessibility.utils.log.LogUtils
import kotlin.math.roundToInt

/** Changes a volume stream one step for the stream volume reading controls. */
internal object StreamVolumeControl {
  private const val TAG = "StreamVolumeControl"

  /** Outcome of a one-step volume change. */
  data class Change(val text: String, val atLimit: Boolean, val needsAccess: Boolean)

  /** The volume of [stream] as a percentage of its range. */
  @JvmStatic
  fun percent(context: Context, stream: Int): Int {
    val audio = context.getSystemService(AudioManager::class.java) ?: return 0
    return percent(audio, stream)
  }

  /** The text that says the volume of [stream], such as "40 percent". */
  @JvmStatic
  fun percentText(context: Context, stream: Int): String =
    context.getString(R.string.tb_template_percent, percent(context, stream).toString())

  /**
   * Raises or lowers [stream] one step and returns the new percentage, whether it was already at
   * its lowest or highest level, or a notice when Do Not Disturb access is needed.
   */
  @JvmStatic
  fun change(context: Context, stream: Int, lower: Boolean): Change {
    val audio = context.getSystemService(AudioManager::class.java) ?: return Change("", false, false)
    val min = minVolume(audio, stream)
    val max = audio.getStreamMaxVolume(stream)
    val volume = audio.getStreamVolume(stream)
    if (max <= min || (lower && volume <= min) || (!lower && volume >= max)) {
      return Change(percentText(context, stream), atLimit = true, needsAccess = false)
    }
    try {
      // The reading control says the new volume, so the volume change isn't announced again.
      TalkBackService.getInstance()?.ignoreSelfVolumeChange(stream)
      audio.adjustStreamVolume(
        stream,
        if (lower) AudioManager.ADJUST_LOWER else AudioManager.ADJUST_RAISE,
        0,
      )
    } catch (e: SecurityException) {
      // Changing the ring or notification volume to or from silent changes Do Not Disturb.
      LogUtils.w(TAG, "Cannot change the volume of stream %d: %s", stream, e)
      return Change(
        context.getString(R.string.stream_volume_needs_access),
        atLimit = false,
        needsAccess = true,
      )
    }
    return Change(percentText(context, stream), atLimit = false, needsAccess = false)
  }

  private fun percent(audio: AudioManager, stream: Int): Int {
    val min = minVolume(audio, stream)
    val max = audio.getStreamMaxVolume(stream)
    val volume = audio.getStreamVolume(stream)
    return if (max > min) (100f * (volume - min) / (max - min)).roundToInt() else 100
  }

  private fun minVolume(audio: AudioManager, stream: Int): Int =
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) audio.getStreamMinVolume(stream) else 0
}
