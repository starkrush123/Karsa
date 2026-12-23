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
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.graphics.RectF
import android.graphics.pdf.PdfDocument
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.core.content.FileProvider
import androidx.exifinterface.media.ExifInterface
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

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

  /** Exports a photo URI to a bounded cache PDF and returns a FileProvider URI for sharing. */
  fun exportPhotoToPdfCache(context: Context, photoUri: Uri, displayName: String): Uri? {
    val pdfDir = File(context.cacheDir, "shared_pdfs").apply { mkdirs() }
    pruneOldPdfCache(pdfDir, maxKeep = 5)
    val base = displayName.substringBeforeLast('.').ifBlank { timestampName("DOC") }
    val outFile = File(pdfDir, "$base.pdf")
    return try {
      FileOutputStream(outFile).use { out ->
        if (!renderPhotoToPdf(context, photoUri, out)) {
          outFile.delete()
          return null
        }
      }
      FileProvider.getUriForFile(context, "${context.packageName}.providers.FileProvider", outFile)
    } catch (_: Exception) {
      outFile.delete()
      null
    }
  }

  /** Saves a photo URI permanently as a single-page PDF in Documents/Karsa Camera. */
  fun savePhotoAsPdf(context: Context, photoUri: Uri, displayName: String): Uri? {
    val base = displayName.substringBeforeLast('.').ifBlank { timestampName("DOC") }
    val resolver = context.contentResolver
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
      val values =
        ContentValues().apply {
          put(MediaStore.MediaColumns.DISPLAY_NAME, "$base.pdf")
          put(MediaStore.MediaColumns.MIME_TYPE, "application/pdf")
          put(MediaStore.MediaColumns.RELATIVE_PATH, "${Environment.DIRECTORY_DOCUMENTS}/$ALBUM_NAME")
          put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
      val uri = resolver.insert(MediaStore.Files.getContentUri("external"), values) ?: return null
      return try {
        val ok = resolver.openOutputStream(uri)?.use { out -> renderPhotoToPdf(context, photoUri, out) } == true
        if (!ok) {
          resolver.delete(uri, null, null)
          return null
        }
        values.clear()
        values.put(MediaStore.MediaColumns.IS_PENDING, 0)
        resolver.update(uri, values, null, null)
        uri
      } catch (_: Exception) {
        resolver.delete(uri, null, null)
        null
      }
    }
    val dir =
      File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOCUMENTS), ALBUM_NAME)
        .apply { mkdirs() }
    val dst = File(dir, "$base.pdf")
    return try {
      val ok = FileOutputStream(dst).use { out -> renderPhotoToPdf(context, photoUri, out) }
      if (!ok) {
        dst.delete()
        return null
      }
      MediaScannerConnection.scanFile(context, arrayOf(dst.absolutePath), arrayOf("application/pdf"), null)
      Uri.fromFile(dst)
    } catch (_: Exception) {
      dst.delete()
      null
    }
  }

  private fun renderPhotoToPdf(context: Context, photoUri: Uri, out: java.io.OutputStream): Boolean {
    val resolver = context.contentResolver
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    resolver.openInputStream(photoUri)?.use { BitmapFactory.decodeStream(it, null, bounds) } ?: return false
    if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return false
    var sample = 1
    var longest = max(bounds.outWidth, bounds.outHeight)
    while (longest / sample > 2200) sample *= 2
    val decoded =
      resolver.openInputStream(photoUri)?.use {
        BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = sample })
      } ?: return false
    val rotationDeg =
      runCatching {
        resolver.openInputStream(photoUri)?.use {
          when (ExifInterface(it).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)) {
            ExifInterface.ORIENTATION_ROTATE_90 -> 90
            ExifInterface.ORIENTATION_ROTATE_180 -> 180
            ExifInterface.ORIENTATION_ROTATE_270 -> 270
            else -> 0
          }
        } ?: 0
      }.getOrDefault(0)
    val bitmap =
      if (rotationDeg != 0) {
        val m = Matrix().apply { postRotate(rotationDeg.toFloat()) }
        Bitmap.createBitmap(decoded, 0, 0, decoded.width, decoded.height, m, true).also {
          if (it !== decoded) decoded.recycle()
        }
      } else {
        decoded
      }

    val pdf = PdfDocument()
    return try {
      val pageW = 595
      val pageH = ((bitmap.height.toFloat() / bitmap.width.toFloat()) * pageW).roundToInt().coerceAtLeast(100)
      val info = PdfDocument.PageInfo.Builder(pageW, pageH, 1).create()
      val page = pdf.startPage(info)
      val scale = min(pageW.toFloat() / bitmap.width.toFloat(), pageH.toFloat() / bitmap.height.toFloat())
      val drawW = bitmap.width * scale
      val drawH = bitmap.height * scale
      val left = (pageW - drawW) / 2f
      val top = (pageH - drawH) / 2f
      page.canvas.drawBitmap(bitmap, null, RectF(left, top, left + drawW, top + drawH), null)
      pdf.finishPage(page)
      pdf.writeTo(out)
      true
    } finally {
      pdf.close()
      bitmap.recycle()
    }
  }

  private fun pruneOldPdfCache(dir: File, maxKeep: Int) {
    val files = dir.listFiles()?.filter { it.extension.equals("pdf", ignoreCase = true) } ?: return
    if (files.size <= maxKeep) return
    files.sortedBy { it.lastModified() }.take(files.size - maxKeep).forEach { it.delete() }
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
