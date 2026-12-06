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

package com.google.android.accessibility.talkback.shizuku

import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.Looper
import androidx.annotation.VisibleForTesting
import androidx.profileinstaller.ProfileInstaller
import com.google.android.accessibility.talkback.BuildConfig
import com.google.android.accessibility.utils.SharedPreferencesUtils
import com.google.android.libraries.accessibility.utils.log.LogUtils
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/** Writes the bundled baseline profile and compiles Karsa with ART speed-profile via Shizuku. */
object ArtProfileOptimizer {
  private const val TAG = "ArtProfileOptimizer"
  private const val PREF_COMPILED_BUILD = "art_profile_compiled_commit_count"
  private const val AUTO_DELAY_MS = 8_000L
  private const val IDLE_SECONDS = 5L

  private val mainHandler = Handler(Looper.getMainLooper())
  private val running = AtomicBoolean(false)
  private val profileExecutor =
    ThreadPoolExecutor(1, 1, IDLE_SECONDS, TimeUnit.SECONDS, LinkedBlockingQueue()) {
      Thread(it, TAG)
    }.apply { allowCoreThreadTimeOut(true) }

  @JvmStatic
  fun isSupported(context: Context): Boolean =
    Build.VERSION.SDK_INT >= Build.VERSION_CODES.P && ShizukuShell.isAvailable(context)

  @JvmStatic
  fun isCompiledForCurrentBuild(context: Context): Boolean {
    val prefs = SharedPreferencesUtils.getSharedPreferences(context.applicationContext)
    return prefs.getInt(PREF_COMPILED_BUILD, -1) == BuildConfig.COMMIT_COUNT
  }

  /** Triggers one background speed-profile compilation per build when Shizuku is already allowed. */
  @JvmStatic
  fun maybeCompileForCurrentBuild(context: Context) {
    val appContext = context.applicationContext
    if (!shouldAutoCompile(appContext)) return
    mainHandler.postDelayed(
      {
        if (!shouldAutoCompile(appContext)) return@postDelayed
        compileInternal(appContext) { ok ->
          LogUtils.i(TAG, "Background ART speed-profile compile finished: %b", ok)
        }
      },
      AUTO_DELAY_MS,
    )
  }

  /** Runs a user-requested baseline profile write and Shizuku speed-profile compilation. */
  @JvmStatic
  fun compileNow(context: Context, onDone: (Boolean) -> Unit) {
    val appContext = context.applicationContext
    if (!isSupported(appContext)) {
      mainHandler.post { onDone(false) }
      return
    }
    compileInternal(appContext, onDone)
  }

  @VisibleForTesting
  internal fun shouldAutoCompile(context: Context): Boolean =
    isSupported(context) &&
      ShizukuShell.isAllowed() &&
      !isCompiledForCurrentBuild(context) &&
      !running.get()

  private fun compileInternal(appContext: Context, onDone: (Boolean) -> Unit) {
    if (!running.compareAndSet(false, true)) {
      mainHandler.post { onDone(false) }
      return
    }
    // Wait for ProfileInstaller to write assets/dexopt/baseline.prof before invoking dexopt.
    val diagnostics =
      object : ProfileInstaller.DiagnosticsCallback {
        override fun onDiagnosticReceived(code: Int, data: Any?) {}

        override fun onResultReceived(code: Int, data: Any?) {
          mainHandler.post {
            ShizukuShell.run(
              appContext,
              ShizukuCommand.COMPILE_SPEED_PROFILE,
              appContext.packageName,
            ) { ok ->
              if (ok) {
                SharedPreferencesUtils.getSharedPreferences(appContext)
                  .edit()
                  .putInt(PREF_COMPILED_BUILD, BuildConfig.COMMIT_COUNT)
                  .apply()
              }
              running.set(false)
              onDone(ok)
            }
          }
        }
      }
    try {
      ProfileInstaller.writeProfile(appContext, profileExecutor, diagnostics)
    } catch (e: RuntimeException) {
      LogUtils.w(TAG, "Profile write failed: %s", e)
      running.set(false)
      mainHandler.post { onDone(false) }
    }
  }
}
