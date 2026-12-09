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

package io.github.starkrush123.karsa.addon

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import java.io.File
import java.io.FileNotFoundException

/** Serves only the verified downloaded add-on APK read-only to the system package installer. */
class UpdateApkProvider : ContentProvider() {
  override fun onCreate(): Boolean = true

  override fun getType(uri: Uri): String? =
    if (isUpdateUri(uri)) APK_MIME_TYPE else null

  override fun query(
    uri: Uri,
    projection: Array<out String>?,
    selection: String?,
    selectionArgs: Array<out String>?,
    sortOrder: String?,
  ): Cursor? {
    val file = resolveApkFile(uri) ?: return null
    val columns = projection ?: arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE)
    val row =
      Array<Any?>(columns.size) { index ->
        when (columns[index]) {
          OpenableColumns.DISPLAY_NAME -> APK_FILE_NAME
          OpenableColumns.SIZE -> file.length()
          else -> null
        }
      }
    return MatrixCursor(columns, 1).apply { addRow(row) }
  }

  override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
    if (mode != "r") {
      throw SecurityException("Read-only provider")
    }
    val file = resolveApkFile(uri) ?: throw FileNotFoundException("No verified update APK")
    return ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
  }

  override fun insert(uri: Uri, values: ContentValues?): Uri? =
    throw UnsupportedOperationException("Read-only provider")

  override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int =
    throw UnsupportedOperationException("Read-only provider")

  override fun update(
    uri: Uri,
    values: ContentValues?,
    selection: String?,
    selectionArgs: Array<out String>?,
  ): Int = throw UnsupportedOperationException("Read-only provider")

  private fun isUpdateUri(uri: Uri): Boolean {
    val pkg = context?.packageName ?: return false
    return uri.authority == authority(pkg) && uri.path == "/$APK_FILE_NAME"
  }

  private fun resolveApkFile(uri: Uri): File? {
    if (!isUpdateUri(uri)) return null
    val appContext = context ?: return null
    val file = apkFile(appContext)
    return if (file.isFile) file else null
  }

  companion object {
    const val APK_FILE_NAME = "addon-update.apk"
    const val APK_MIME_TYPE = "application/vnd.android.package-archive"

    fun authority(packageName: String): String = "$packageName.update_apk"

    fun apkFile(context: Context): File = File(context.cacheDir, APK_FILE_NAME)

    fun contentUri(context: Context): Uri =
      Uri.Builder()
        .scheme("content")
        .authority(authority(context.packageName))
        .appendPath(APK_FILE_NAME)
        .build()
  }
}
