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

package com.google.android.accessibility.talkback.eventprocessor

import android.app.KeyguardManager
import android.content.Context
import android.os.Build
import android.os.SystemClock
import android.view.View
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import androidx.annotation.VisibleForTesting
import com.google.android.accessibility.talkback.Feedback
import com.google.android.accessibility.talkback.R
import com.google.android.accessibility.talkback.TalkBackService
import com.google.android.accessibility.utils.Performance.EventId
import java.util.Locale

/**
 * Detects failed lock screen and BiometricPrompt authentication from SystemUI accessibility events
 * across Android 8 through Android 17 (both legacy announcements and modern live-region updates).
 */
class AuthFailureDetector {
  private var lastPlayedUptimeMs: Long = 0L

  fun onAccessibilityEvent(service: TalkBackService, event: AccessibilityEvent, eventId: EventId?) {
    if (!TalkBackService.isServiceActive()) return
    val eventType = event.eventType
    if (!isSupportedEventType(eventType)) return
    val pkg = event.packageName?.toString() ?: return
    if (!isAuthPackage(pkg)) return

    val keyguardLocked = isKeyguardOrDeviceLocked(service)
    val eventClassName = event.className?.toString().orEmpty()
    val source =
      if (eventType == AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED || !keyguardLocked) {
        event.source
      } else {
        null
      }
    val viewId = source?.viewIdResourceName.orEmpty()
    val isBiometricUi = isBiometricContext(pkg, eventClassName, viewId)

    val text = extractMessageText(event, source)
    if (text.isEmpty()) return

    val now = SystemClock.uptimeMillis()
    if (!shouldTrigger(text, keyguardLocked || isBiometricUi, now)) return

    service.feedbackReturner?.returnFeedback(eventId, Feedback.sound(R.id.auth_failed))
  }

  @VisibleForTesting
  internal fun shouldTrigger(
    message: CharSequence,
    inAuthUiContext: Boolean,
    nowUptimeMs: Long,
  ): Boolean {
    val matched =
      if (inAuthUiContext) isFailureMessage(message) else isStrictBiometricFailureMessage(message)
    if (!matched) return false
    if (lastPlayedUptimeMs > 0L && nowUptimeMs - lastPlayedUptimeMs < COOLDOWN_MS) {
      return false
    }
    lastPlayedUptimeMs = nowUptimeMs
    return true
  }

  @VisibleForTesting
  internal fun reset() {
    lastPlayedUptimeMs = 0L
  }

  private fun isKeyguardOrDeviceLocked(context: Context): Boolean {
    val km = context.getSystemService(Context.KEYGUARD_SERVICE) as? KeyguardManager ?: return false
    return km.isKeyguardLocked || km.isDeviceLocked
  }

  private fun extractMessageText(
    event: AccessibilityEvent,
    source: AccessibilityNodeInfo?,
  ): String {
    val parts = ArrayList<String>(4)
    for (item in event.text) {
      val s = item?.toString()?.trim().orEmpty()
      if (s.isNotEmpty()) parts += s
    }
    val contentDesc = event.contentDescription?.toString()?.trim().orEmpty()
    if (contentDesc.isNotEmpty()) parts += contentDesc
    if (parts.isNotEmpty()) return parts.joinToString(" ")

    // Android 16/17 deprecate TYPE_ANNOUNCEMENT and use live-region TYPE_WINDOW_CONTENT_CHANGED.
    if (source == null) return ""
    if (!isCandidateContentEvent(event, source)) return ""
    collectNodeText(source, parts, maxChildren = MAX_INSPECTED_CHILDREN)
    return parts.joinToString(" ")
  }

  private fun isCandidateContentEvent(
    event: AccessibilityEvent,
    source: AccessibilityNodeInfo,
  ): Boolean {
    if (source.liveRegion != View.ACCESSIBILITY_LIVE_REGION_NONE) return true
    val viewId = source.viewIdResourceName.orEmpty().lowercase(Locale.ROOT)
    if (AUTH_MESSAGE_VIEW_IDS.any { viewId.contains(it) }) return true
    val changeTypes = event.contentChangeTypes
    val relevantMask =
      AccessibilityEvent.CONTENT_CHANGE_TYPE_TEXT or
        AccessibilityEvent.CONTENT_CHANGE_TYPE_CONTENT_DESCRIPTION or
        AccessibilityEvent.CONTENT_CHANGE_TYPE_SUBTREE or
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
          AccessibilityEvent.CONTENT_CHANGE_TYPE_STATE_DESCRIPTION
        } else {
          0
        }
    return changeTypes == 0 || (changeTypes and relevantMask) != 0
  }

  private fun collectNodeText(
    node: AccessibilityNodeInfo,
    out: MutableList<String>,
    maxChildren: Int,
  ) {
    node.text?.toString()?.trim()?.takeIf { it.isNotEmpty() }?.let { out += it }
    node.contentDescription?.toString()?.trim()?.takeIf { it.isNotEmpty() }?.let { out += it }
    if (out.isNotEmpty()) return
    val count = minOf(node.childCount, maxChildren)
    for (i in 0 until count) {
      val child = node.getChild(i) ?: continue
      child.text?.toString()?.trim()?.takeIf { it.isNotEmpty() }?.let { out += it }
      child.contentDescription?.toString()?.trim()?.takeIf { it.isNotEmpty() }?.let { out += it }
    }
  }

  companion object {
    private const val SYSTEM_UI_PACKAGE = "com.android.systemui"
    private const val COOLDOWN_MS = 800L
    private const val MAX_INSPECTED_CHILDREN = 8

    private val AUTH_MESSAGE_VIEW_IDS =
      listOf(
        "bouncer_message",
        "keyguard_message",
        "keyguard_indication",
        "biometric_dialog",
        "auth_container",
        "error",
        "subtitle",
        "indicator",
      )

    private val BIOMETRIC_CONTEXT_MARKERS =
      listOf("biometric", "authcontainer", "auth_container", "fingerprint", "face_auth")

    private val EXCLUDED_PHRASES =
      listOf(
        "device unlocked",
        "authenticated",
        "fingerprint recognized",
        "face recognized",
        "charging",
        "perangkat tidak terkunci",
        "perangkat terbuka",
        "terautentikasi",
        "mengisi daya",
      )

    /** Specific enough to recognize BiometricPrompt failures even when the device is unlocked. */
    private val STRICT_BIOMETRIC_FAILURE_PHRASES =
      listOf(
        "not recognized",
        "not recognised",
        "didn't recognize",
        "didn't recognise",
        "couldn't recognize",
        "could not recognize",
        "couldn't verify",
        "could not verify",
        "verification failed",
        "authentication failed",
        "biometric failed",
        "face unlock unavailable",
        "fingerprint not recognized",
        "face not recognized",
        "no match",
        "too many failed attempts",
        "too many incorrect attempts",
        "too many fingerprint attempts",
        "too many face attempts",
        "try fingerprint again",
        "tidak dikenali",
        "sidik jari tidak dikenali",
        "wajah tidak dikenali",
        "tidak cocok",
        "autentikasi gagal",
        "otentikasi gagal",
        "verifikasi gagal",
        "gagal memverifikasi",
        "gagal mengautentikasi",
        "gagal membuka kunci",
        "terlalu banyak upaya",
        "terlalu banyak percobaan",
      )

    private val KEYGUARD_ONLY_FAILURE_PHRASES =
      listOf(
        "wrong pin",
        "wrong password",
        "wrong pattern",
        "incorrect pin",
        "incorrect password",
        "incorrect pattern",
        "incorrect passcode",
        "too many attempts",
        "try again in",
        "try again",
        "pin salah",
        "sandi salah",
        "kata sandi salah",
        "pola salah",
        "kode sandi salah",
        "coba lagi",
      )

    @Suppress("DEPRECATION")
    @VisibleForTesting
    internal fun isSupportedEventType(eventType: Int): Boolean =
      eventType == AccessibilityEvent.TYPE_ANNOUNCEMENT ||
        eventType == AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED ||
        eventType == AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED

    @VisibleForTesting
    internal fun isAuthPackage(packageName: String): Boolean {
      val lower = packageName.lowercase(Locale.ROOT)
      return lower == SYSTEM_UI_PACKAGE || lower.contains(".biometric")
    }

    @VisibleForTesting
    internal fun isBiometricContext(
      packageName: String,
      className: String,
      viewId: String,
    ): Boolean {
      val combined = "$packageName $className $viewId".lowercase(Locale.ROOT)
      return BIOMETRIC_CONTEXT_MARKERS.any { combined.contains(it) }
    }

    @VisibleForTesting
    internal fun isStrictBiometricFailureMessage(message: CharSequence?): Boolean {
      val normalized = normalizeMessage(message) ?: return false
      return STRICT_BIOMETRIC_FAILURE_PHRASES.any { normalized.contains(it) }
    }

    @VisibleForTesting
    internal fun isFailureMessage(message: CharSequence?): Boolean {
      val normalized = normalizeMessage(message) ?: return false
      return STRICT_BIOMETRIC_FAILURE_PHRASES.any { normalized.contains(it) } ||
        KEYGUARD_ONLY_FAILURE_PHRASES.any { normalized.contains(it) }
    }

    private fun normalizeMessage(message: CharSequence?): String? {
      if (message.isNullOrBlank()) return null
      val normalized = message.toString().trim().lowercase(Locale.ROOT).replace('\u2019', '\'')
      if (EXCLUDED_PHRASES.any { normalized.contains(it) }) return null
      return normalized
    }
  }
}
