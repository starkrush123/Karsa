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

package com.google.android.accessibility.talkback.camera

import android.content.ContentValues
import android.content.Context
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

internal data class SavedMediaItem(
  val uri: Uri,
  val isVideo: Boolean,
  val displayName: String,
  val dateAddedSec: Long,
)

/** Handles MediaStore saving and querying inside DCIM/Karsa Camera across API 26..36+. */
internal object CameraMediaStore {
  const val ALBUM_NAME = "Karsa Camera"
  const val RELATIVE_PATH = "DCIM/$ALBUM_NAME"
  private const val MAX_RECENT_ITEMS = 60

  fun timestampName(prefix: String): String =
    "${prefix}_${SimpleDateFormat("yyyyMMdd_HHmmss_SSS", Locale.US).format(Date())}"

  /** Saves a JPEG file into DCIM/Karsa Camera and returns its content URI, or null on failure. */
  fun savePhoto(context: Context, sourceFile: File, displayName: String): Uri? {
    val resolver = context.contentResolver
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
      val values =
        ContentValues().apply {
          put(MediaStore.Images.Media.DISPLAY_NAME, "$displayName.jpg")
          put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
          put(MediaStore.Images.Media.RELATIVE_PATH, RELATIVE_PATH)
          put(MediaStore.Images.Media.IS_PENDING, 1)
        }
      val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values) ?: return null
      return try {
        resolver.openOutputStream(uri)?.use { out ->
          sourceFile.inputStream().use { input -> input.copyTo(out) }
        } ?: return null
        values.clear()
        values.put(MediaStore.Images.Media.IS_PENDING, 0)
        resolver.update(uri, values, null, null)
        uri
      } catch (_: Exception) {
        resolver.delete(uri, null, null)
        null
      }
    }
    val dir =
      File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DCIM), ALBUM_NAME)
        .apply { mkdirs() }
    val dst = File(dir, "$displayName.jpg")
    return try {
      sourceFile.copyTo(dst, overwrite = true)
      MediaScannerConnection.scanFile(context, arrayOf(dst.absolutePath), arrayOf("image/jpeg"), null)
      Uri.fromFile(dst)
    } catch (_: Exception) {
      null
    }
  }

  /** Saves a DNG raw file into DCIM/Karsa Camera alongside its JPEG. */
  fun saveRawDng(context: Context, sourceFile: File, displayName: String): Uri? {
    val resolver = context.contentResolver
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
      val values =
        ContentValues().apply {
          put(MediaStore.Images.Media.DISPLAY_NAME, "$displayName.dng")
          put(MediaStore.Images.Media.MIME_TYPE, "image/x-adobe-dng")
          put(MediaStore.Images.Media.RELATIVE_PATH, RELATIVE_PATH)
          put(MediaStore.Images.Media.IS_PENDING, 1)
        }
      val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values) ?: return null
      return try {
        resolver.openOutputStream(uri)?.use { out ->
          sourceFile.inputStream().use { input -> input.copyTo(out) }
        } ?: return null
        values.clear()
        values.put(MediaStore.Images.Media.IS_PENDING, 0)
        resolver.update(uri, values, null, null)
        uri
      } catch (_: Exception) {
        resolver.delete(uri, null, null)
        null
      }
    }
    val dir =
      File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DCIM), ALBUM_NAME)
        .apply { mkdirs() }
    val dst = File(dir, "$displayName.dng")
    return try {
      sourceFile.copyTo(dst, overwrite = true)
      MediaScannerConnection.scanFile(context, arrayOf(dst.absolutePath), arrayOf("image/x-adobe-dng"), null)
      Uri.fromFile(dst)
    } catch (_: Exception) {
      null
    }
  }

  /** ContentValues for CameraX VideoCapture MediaStoreOutputOptions. */
  fun videoContentValues(displayName: String): ContentValues =
    ContentValues().apply {
      put(MediaStore.Video.Media.DISPLAY_NAME, "$displayName.mp4")
      put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
      if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
        put(MediaStore.Video.Media.RELATIVE_PATH, RELATIVE_PATH)
      }
    }

  /** Lists up to [MAX_RECENT_ITEMS] photos and videos saved in DCIM/Karsa Camera, newest first. */
  fun listRecent(context: Context): List<SavedMediaItem> {
    val items = mutableListOf<SavedMediaItem>()
    queryCollection(
      context,
      MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
      isVideo = false,
      items = items,
    )
    queryCollection(
      context,
      MediaStore.Video.Media.EXTERNAL_CONTENT_URI,
      isVideo = true,
      items = items,
    )
    return items.sortedByDescending { it.dateAddedSec }.take(MAX_RECENT_ITEMS)
  }

  private fun queryCollection(
    context: Context,
    collection: Uri,
    isVideo: Boolean,
    items: MutableList<SavedMediaItem>,
  ) {
    val idCol = MediaStore.MediaColumns._ID
    val nameCol = MediaStore.MediaColumns.DISPLAY_NAME
    val dateCol = MediaStore.MediaColumns.DATE_ADDED
    val projection = arrayOf(idCol, nameCol, dateCol)
    val selection: String
    val args: Array<String>
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
      selection = "${MediaStore.MediaColumns.RELATIVE_PATH} LIKE ?"
      args = arrayOf("%$ALBUM_NAME%")
    } else {
      selection = "${MediaStore.MediaColumns.DATA} LIKE ?"
      args = arrayOf("%/$ALBUM_NAME/%")
    }
    try {
      context.contentResolver.query(collection, projection, selection, args, "$dateCol DESC")?.use { cursor ->
        val idIdx = cursor.getColumnIndexOrThrow(idCol)
        val nameIdx = cursor.getColumnIndexOrThrow(nameCol)
        val dateIdx = cursor.getColumnIndexOrThrow(dateCol)
        var added = 0
        while (cursor.moveToNext() && added < MAX_RECENT_ITEMS) {
          val id = cursor.getLong(idIdx)
          val uri = Uri.withAppendedPath(collection, id.toString())
          val name = cursor.getString(nameIdx).orEmpty()
          val date = cursor.getLong(dateIdx)
          items.add(SavedMediaItem(uri, isVideo, name, date))
          added++
        }
      }
    } catch (_: SecurityException) {
    }
  }
}
