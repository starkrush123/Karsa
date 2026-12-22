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

package com.google.android.accessibility.talkback.screengrid

import android.content.Context
import android.content.SharedPreferences
import androidx.annotation.VisibleForTesting
import com.google.android.accessibility.utils.SharedPreferencesUtils
import kotlin.math.abs
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/**
 * Named screen point stored as fractions of screen width and height so it survives rotation and
 * resizing. A null [screen] applies to every screen of the app.
 */
data class SavedPoint(val name: String, val x: Float, val y: Float, val screen: String? = null) {
  fun pixelX(width: Int): Float = (x * width).coerceIn(0f, (width - 1).coerceAtLeast(0).toFloat())

  fun pixelY(height: Int): Float = (y * height).coerceIn(0f, (height - 1).coerceAtLeast(0).toFloat())
}

/**
 * Stores screen grid points per app package in a dedicated preference file. Settings backups
 * include this file and settings profiles leave it alone. Main thread only.
 */
object ScreenGridPoints {
  const val FILE = "screen_grid_points"

  private const val KEY = "apps"

  @VisibleForTesting const val MAX_APPS = 200
  const val MAX_POINTS = 100
  const val MAX_NAME = 100
  private const val MAX_SCREEN = 500
  private const val SAME = 0.001f

  fun apps(context: Context): Map<String, List<SavedPoint>> =
    prefs(context).getString(KEY, null)?.let(::parse) ?: emptyMap()

  fun points(context: Context, packageName: String): List<SavedPoint> =
    apps(context)[packageName].orEmpty()

  /**
   * Returns points for [screen] and app-wide points not overridden at the same place on [screen].
   * When [screen] is null, returns all points for the app.
   */
  fun onScreen(points: List<SavedPoint>, screen: String?): List<SavedPoint> {
    if (screen == null) return points
    val own = points.filter { it.screen == screen }
    return points.filter { point ->
      point.screen == screen || (point.screen == null && own.none { isSamePlace(it, point) })
    }
  }

  /** Saves [point] for [packageName], replacing one at the same screen and place, or returns false if full. */
  fun save(context: Context, packageName: String, point: SavedPoint): Boolean {
    val updated = withPoint(apps(context), packageName, point) ?: return false
    write(context, updated)
    return true
  }

  fun rename(context: Context, packageName: String, index: Int, name: String) {
    val points = points(context, packageName).toMutableList()
    val point = points.getOrNull(index) ?: return
    val trimmed = name.trim().take(MAX_NAME)
    if (trimmed.isEmpty()) return
    points[index] = point.copy(name = trimmed)
    write(context, apps(context) + (packageName to points))
  }

  fun remove(context: Context, packageName: String, index: Int) {
    val points = points(context, packageName)
    if (index !in points.indices) return
    val left = points.filterIndexed { i, _ -> i != index }
    write(context, if (left.isEmpty()) apps(context) - packageName else apps(context) + (packageName to left))
  }

  fun removeApp(context: Context, packageName: String) {
    if (packageName !in apps(context)) return
    write(context, apps(context) - packageName)
  }

  @VisibleForTesting
  fun withPoint(
    apps: Map<String, List<SavedPoint>>,
    packageName: String,
    point: SavedPoint,
  ): Map<String, List<SavedPoint>>? {
    val name = point.name.trim().take(MAX_NAME)
    if (name.isEmpty()) return null
    val saved =
      SavedPoint(name, point.x.coerceIn(0f, 1f), point.y.coerceIn(0f, 1f), screenOrNull(point.screen))
    val existing = apps[packageName].orEmpty()
    val same = existing.indexOfFirst { it.screen == saved.screen && isSamePlace(it, saved) }
    val points =
      if (same >= 0) {
        existing.toMutableList().also { it[same] = saved }
      } else {
        if (existing.size >= MAX_POINTS) return null
        existing + saved
      }
    val result = LinkedHashMap<String, List<SavedPoint>>()
    result[packageName] = points
    for ((app, list) in apps) {
      if (app != packageName && result.size < MAX_APPS) result[app] = list
    }
    return result
  }

  fun isSamePlace(a: SavedPoint, b: SavedPoint): Boolean = abs(a.x - b.x) < SAME && abs(a.y - b.y) < SAME

  fun inArea(
    points: List<SavedPoint>,
    width: Int,
    height: Int,
    left: Int,
    top: Int,
    right: Int,
    bottom: Int,
  ): List<SavedPoint> =
    points.filter {
      val x = it.pixelX(width)
      val y = it.pixelY(height)
      x >= left && x < right && y >= top && y < bottom
    }

  @VisibleForTesting
  fun parse(json: String): Map<String, List<SavedPoint>> {
    val result = LinkedHashMap<String, List<SavedPoint>>()
    val apps =
      try {
        JSONArray(json)
      } catch (e: JSONException) {
        return result
      }
    for (i in 0 until minOf(apps.length(), MAX_APPS)) {
      val app = apps.optJSONObject(i) ?: continue
      val packageName = app.optString("app")
      if (packageName.isEmpty() || packageName in result) continue
      val list = app.optJSONArray("points") ?: continue
      val points = ArrayList<SavedPoint>()
      for (j in 0 until minOf(list.length(), MAX_POINTS)) {
        val item = list.optJSONObject(j) ?: continue
        val name = item.optString("name").trim().take(MAX_NAME)
        val x = item.optDouble("x", Double.NaN)
        val y = item.optDouble("y", Double.NaN)
        if (name.isEmpty() || x !in 0.0..1.0 || y !in 0.0..1.0) continue
        // Older entries without "screen" apply to every screen of the app.
        val screen = if (item.isNull("screen")) null else screenOrNull(item.optString("screen")) ?: continue
        points += SavedPoint(name, x.toFloat(), y.toFloat(), screen)
      }
      if (points.isNotEmpty()) result[packageName] = points
    }
    return result
  }

  @VisibleForTesting
  fun serialize(apps: Map<String, List<SavedPoint>>): String {
    val array = JSONArray()
    for ((packageName, points) in apps) {
      if (points.isEmpty()) continue
      val list = JSONArray()
      for (point in points) {
        list.put(
          JSONObject()
            .put("name", point.name)
            .put("x", point.x.toDouble())
            .put("y", point.y.toDouble())
            .putOpt("screen", point.screen)
        )
      }
      array.put(JSONObject().put("app", packageName).put("points", list))
    }
    return array.toString()
  }

  private fun screenOrNull(screen: String?): String? =
    screen?.trim()?.takeIf { it.isNotEmpty() && it.length <= MAX_SCREEN }

  private fun write(context: Context, apps: Map<String, List<SavedPoint>>) {
    prefs(context).edit().putString(KEY, serialize(apps)).apply()
  }

  private fun prefs(context: Context): SharedPreferences =
    SharedPreferencesUtils.getSharedPreferences(context, FILE)
}
