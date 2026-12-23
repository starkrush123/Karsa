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

import android.app.AlertDialog
import android.content.Intent
import android.graphics.BitmapFactory
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.Button
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import com.google.android.accessibility.talkback.R
import com.google.android.accessibility.talkback.TalkBackService
import com.google.android.accessibility.talkback.recognition.LiveRecognition
import java.util.concurrent.Executors

/**
 * Quick viewer for recent photos and videos saved in DCIM/Karsa Camera.
 * Provides Describe with Karsa AI, Share, Delete, and Open in Gallery actions.
 */
class KarsaCameraViewerActivity : ComponentActivity() {
  private val handler = Handler(Looper.getMainLooper())
  private val worker = Executors.newSingleThreadExecutor()
  private var items: List<SavedMediaItem> = emptyList()
  private var currentIndex = 0

  private lateinit var titleText: TextView
  private lateinit var emptyView: TextView
  private lateinit var previewImage: ImageView
  private lateinit var videoBadge: TextView
  private lateinit var prevButton: Button
  private lateinit var nextButton: Button
  private lateinit var describeButton: Button
  private lateinit var shareButton: Button
  private lateinit var deleteButton: Button
  private lateinit var exportPdfButton: Button
  private lateinit var openGalleryButton: Button

  private val deleteLauncher =
    registerForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) {
      reloadItems()
    }

  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    title = getString(R.string.karsa_camera_viewer_title)

    val root =
      LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setBackgroundColor(Color.BLACK)
        fitsSystemWindows = true
        setPadding(dp(12), dp(8), dp(12), dp(12))
      }

    val topBar =
      LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
      }
    val backButton =
      actionButton(getString(R.string.karsa_camera_back)) { finish() }
    titleText =
      TextView(this).apply {
        setTextColor(Color.WHITE)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
        setTypeface(typeface, android.graphics.Typeface.BOLD)
        gravity = Gravity.CENTER
      }
    prevButton = actionButton(getString(R.string.karsa_camera_prev)) { move(-1) }
    nextButton = actionButton(getString(R.string.karsa_camera_next)) { move(1) }
    topBar.addView(backButton)
    topBar.addView(titleText, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
    topBar.addView(prevButton)
    topBar.addView(nextButton)
    root.addView(topBar)

    val mediaFrame =
      android.widget.FrameLayout(this).apply {
        layoutParams =
          LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f).apply {
            topMargin = dp(8)
            bottomMargin = dp(8)
          }
      }
    previewImage =
      ImageView(this).apply {
        scaleType = ImageView.ScaleType.FIT_CENTER
        contentDescription = getString(R.string.karsa_camera_viewer_media_desc)
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
        isFocusable = true
      }
    videoBadge =
      TextView(this).apply {
        setTextColor(Color.BLACK)
        setBackgroundColor(0xFFFFD60A.toInt())
        setPadding(dp(12), dp(6), dp(12), dp(6))
        text = getString(R.string.karsa_camera_viewer_video_label)
        visibility = View.GONE
      }
    emptyView =
      TextView(this).apply {
        setTextColor(Color.WHITE)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
        gravity = Gravity.CENTER
        text = getString(R.string.karsa_camera_viewer_empty)
        visibility = View.GONE
      }
    mediaFrame.addView(previewImage, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
    mediaFrame.addView(videoBadge, android.widget.FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.CENTER_HORIZONTAL))
    mediaFrame.addView(emptyView, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
    root.addView(mediaFrame)

    val row1 =
      LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
      }
    describeButton = actionButton(getString(R.string.karsa_camera_viewer_describe)) { describeCurrent() }
    shareButton = actionButton(getString(R.string.karsa_camera_viewer_share)) { shareCurrent() }
    row1.addView(describeButton, LinearLayout.LayoutParams(0, dp(50), 1f).apply { rightMargin = dp(4) })
    row1.addView(shareButton, LinearLayout.LayoutParams(0, dp(50), 1f).apply { leftMargin = dp(4) })
    root.addView(row1)

    val row2 =
      LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(8) }
      }
    deleteButton = actionButton(getString(R.string.karsa_camera_viewer_delete)) { confirmDelete() }
    exportPdfButton = actionButton(getString(R.string.karsa_camera_viewer_export_pdf)) { showPdfOptions() }
    openGalleryButton = actionButton(getString(R.string.karsa_camera_viewer_open_gallery)) { openInGallery() }
    row2.addView(deleteButton, LinearLayout.LayoutParams(0, dp(50), 1f).apply { rightMargin = dp(4) })
    row2.addView(exportPdfButton, LinearLayout.LayoutParams(0, dp(50), 1f).apply { leftMargin = dp(4); rightMargin = dp(4) })
    row2.addView(openGalleryButton, LinearLayout.LayoutParams(0, dp(50), 1f).apply { leftMargin = dp(4) })
    root.addView(row2)

    setContentView(root)
    reloadItems()
  }

  override fun onDestroy() {
    handler.removeCallbacksAndMessages(null)
    worker.shutdown()
    super.onDestroy()
  }

  private fun reloadItems() {
    worker.execute {
      val list = CameraMediaStore.listRecent(this)
      handler.post {
        items = list
        currentIndex = currentIndex.coerceIn(0, (list.size - 1).coerceAtLeast(0))
        renderCurrent()
      }
    }
  }

  private fun move(delta: Int) {
    if (items.isEmpty()) return
    val next = (currentIndex + delta).coerceIn(0, items.lastIndex)
    if (next == currentIndex) return
    currentIndex = next
    renderCurrent()
  }

  private fun renderCurrent() {
    val hasItems = items.isNotEmpty()
    emptyView.visibility = if (hasItems) View.GONE else View.VISIBLE
    previewImage.visibility = if (hasItems) View.VISIBLE else View.GONE
    describeButton.isEnabled = hasItems && !items[currentIndex].isVideo
    exportPdfButton.isEnabled = hasItems && !items[currentIndex].isVideo
    shareButton.isEnabled = hasItems
    deleteButton.isEnabled = hasItems
    openGalleryButton.isEnabled = hasItems
    prevButton.isEnabled = hasItems && currentIndex > 0
    nextButton.isEnabled = hasItems && currentIndex < items.lastIndex

    if (!hasItems) {
      titleText.text = getString(R.string.karsa_camera_viewer_title)
      videoBadge.visibility = View.GONE
      return
    }
    val item = items[currentIndex]
    titleText.text = getString(R.string.karsa_camera_viewer_position, currentIndex + 1, items.size)
    videoBadge.visibility = if (item.isVideo) View.VISIBLE else View.GONE
    previewImage.contentDescription =
      if (item.isVideo) getString(R.string.karsa_camera_viewer_video_desc, item.displayName)
      else getString(R.string.karsa_camera_viewer_photo_desc, item.displayName)

    worker.execute {
      val bitmap =
        try {
          if (item.isVideo && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            contentResolver.loadThumbnail(item.uri, android.util.Size(960, 960), null)
          } else {
            contentResolver.openInputStream(item.uri)?.use { stream ->
              val opts = BitmapFactory.Options().apply { inSampleSize = 2 }
              BitmapFactory.decodeStream(stream, null, opts)
            }
          }
        } catch (_: Exception) {
          null
        }
      handler.post {
        if (!isFinishing && currentIndex < items.size && items[currentIndex].uri == item.uri) {
          previewImage.setImageBitmap(bitmap)
        }
      }
    }
  }

  private fun describeCurrent() {
    val item = items.getOrNull(currentIndex) ?: return
    if (item.isVideo) return
    val service = TalkBackService.getInstance()
    if (service == null) {
      previewImage.announceForAccessibility(getString(R.string.karsa_camera_ai_requires_karsa))
      return
    }
    previewImage.performAccessibilityAction(AccessibilityNodeInfo.ACTION_ACCESSIBILITY_FOCUS, null)
    handler.postDelayed(
      {
        service.performCommand(getString(R.string.shortcut_value_describe_image))
      },
      300L,
    )
  }

  private fun shareCurrent() {
    val item = items.getOrNull(currentIndex) ?: return
    val intent =
      Intent(Intent.ACTION_SEND).apply {
        type = if (item.isVideo) "video/mp4" else "image/jpeg"
        putExtra(Intent.EXTRA_STREAM, item.uri)
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
      }
    startActivity(Intent.createChooser(intent, getString(R.string.karsa_camera_viewer_share)))
  }

  private fun confirmDelete() {
    val item = items.getOrNull(currentIndex) ?: return
    AlertDialog.Builder(this)
      .setTitle(R.string.karsa_camera_viewer_delete_title)
      .setMessage(R.string.karsa_camera_viewer_delete_message)
      .setPositiveButton(R.string.karsa_camera_viewer_delete) { _, _ -> performDelete(item) }
      .setNegativeButton(android.R.string.cancel, null)
      .show()
  }

  private fun performDelete(item: SavedMediaItem) {
    try {
      val deleted = contentResolver.delete(item.uri, null, null)
      if (deleted > 0) {
        LiveRecognition.speak(getString(R.string.karsa_camera_viewer_deleted), true)
        reloadItems()
      }
    } catch (_: SecurityException) {
      if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
        val request = MediaStore.createDeleteRequest(contentResolver, listOf(item.uri))
        deleteLauncher.launch(IntentSenderRequest.Builder(request.intentSender).build())
      }
    }
  }

  private fun showPdfOptions() {
    val item = items.getOrNull(currentIndex) ?: return
    if (item.isVideo) return
    val options =
      arrayOf(
        getString(R.string.karsa_camera_viewer_save_pdf),
        getString(R.string.karsa_camera_viewer_share_pdf),
      )
    AlertDialog.Builder(this)
      .setTitle(R.string.karsa_camera_viewer_export_pdf)
      .setItems(options) { _, which ->
        if (which == 0) saveCurrentAsPdf(item) else shareCurrentAsPdf(item)
      }
      .setNegativeButton(android.R.string.cancel, null)
      .show()
  }

  private fun saveCurrentAsPdf(item: SavedMediaItem) {
    worker.execute {
      val savedUri = CameraMediaStore.savePhotoAsPdf(this, item.uri, item.displayName)
      handler.post {
        val msg =
          getString(
            if (savedUri != null) R.string.karsa_camera_viewer_pdf_saved
            else R.string.karsa_camera_viewer_pdf_failed
          )
        LiveRecognition.speak(msg, true)
        previewImage.announceForAccessibility(msg)
      }
    }
  }

  private fun shareCurrentAsPdf(item: SavedMediaItem) {
    worker.execute {
      val pdfUri = CameraMediaStore.exportPhotoToPdfCache(this, item.uri, item.displayName)
      handler.post {
        if (pdfUri == null) {
          val msg = getString(R.string.karsa_camera_viewer_pdf_failed)
          LiveRecognition.speak(msg, true)
          previewImage.announceForAccessibility(msg)
          return@post
        }
        val intent =
          Intent(Intent.ACTION_SEND).apply {
            type = "application/pdf"
            putExtra(Intent.EXTRA_STREAM, pdfUri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
          }
        startActivity(Intent.createChooser(intent, getString(R.string.karsa_camera_viewer_share_pdf)))
      }
    }
  }

  private fun openInGallery() {
    val item = items.getOrNull(currentIndex) ?: return
    val intent =
      Intent(Intent.ACTION_VIEW).apply {
        setDataAndType(item.uri, if (item.isVideo) "video/mp4" else "image/jpeg")
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
      }
    runCatching { startActivity(intent) }
  }

  private fun actionButton(label: String, onClick: () -> Unit): Button =
    Button(this).apply {
      text = label
      isAllCaps = false
      setTextColor(Color.WHITE)
      setBackgroundColor(0xFF2C2C2E.toInt())
      minimumHeight = dp(48)
      setOnClickListener { onClick() }
    }

  private fun dp(value: Int): Int =
    TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value.toFloat(), resources.displayMetrics).toInt()
}
