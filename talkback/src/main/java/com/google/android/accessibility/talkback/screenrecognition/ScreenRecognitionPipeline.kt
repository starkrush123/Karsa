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

package com.google.android.accessibility.talkback.screenrecognition

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Rect
import com.google.android.accessibility.talkback.R
import com.google.android.accessibility.utils.ocr.LanguageTextRecognizer
import com.google.android.libraries.accessibility.utils.log.LogUtils
import java.io.Closeable
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Runs frame-diff gating, local OCR, optional ONNX UI detection, CV slider/EQ analysis,
 * optional offline icon classification, and Apple-style grouping off the main thread.
 */
class ScreenRecognitionPipeline(
  context: Context,
  private val modelStore: ScreenRecognitionModelStore,
  private val backend: OnnxInferenceBackend = OnnxInferenceBackendFactory.create(),
) : Closeable {
  private val appContext = context.applicationContext
  private var recognizer: LanguageTextRecognizer? = null
  private var detectorSession: OnnxModelSession? = null
  private var loadedDetectorId: String? = null
  private var iconClassifier: DekhoIconClassifier? = null
  private var lastFrameSignature: ByteArray? = null

  data class ScanResult(
    val skippedUnchanged: Boolean,
    val elements: List<VisualElement>,
    val usedDetectorModel: Boolean,
  )

  fun analyze(
    bitmap: Bitmap,
    windowOffsetX: Int,
    windowOffsetY: Int,
    preferredModelId: String,
    useIconClassifier: Boolean,
    hybridMode: Boolean,
    nativeNodes: List<NativeNodeSnapshot>,
    previousElements: List<VisualElement>,
    skipIfUnchanged: Boolean,
  ): ScanResult {
    val signature = computeFrameSignature(bitmap)
    if (skipIfUnchanged) {
      val prevSig = lastFrameSignature
      if (prevSig != null && isFrameUnchanged(prevSig, signature)) {
        return ScanResult(skippedUnchanged = true, elements = previousElements, usedDetectorModel = loadedDetectorId != null)
      }
    }
    lastFrameSignature = signature

    val ocrLines = runLocalOcr(bitmap)
    val detectorModel = if (backend.isSupported) modelStore.installedDetector(preferredModelId) else null
    val rawDetections =
      if (detectorModel != null) runDetector(bitmap, detectorModel) else emptyList()
    val sliders = VisualSliderDetector.detect(bitmap)
    val iconLabels =
      if (useIconClassifier && backend.isSupported && rawDetections.isNotEmpty()) {
        labelUnlabeledIcons(bitmap, rawDetections, ocrLines)
      } else {
        emptyMap()
      }

    // Offset native nodes into bitmap-local coordinates before merging, then shift results back.
    val localNative =
      if (hybridMode && nativeNodes.isNotEmpty()) {
        nativeNodes.map { node ->
          val r = Rect(node.bounds)
          r.offset(-windowOffsetX, -windowOffsetY)
          node.copy(bounds = r)
        }
      } else {
        emptyList()
      }
    val localPrev =
      previousElements.map { el ->
        val r = Rect(el.bounds)
        r.offset(-windowOffsetX, -windowOffsetY)
        el.copy(bounds = r)
      }

    val groupedLocal =
      VisualElementGrouper.buildElements(
        screenWidth = bitmap.width,
        screenHeight = bitmap.height,
        rawDetections = rawDetections,
        ocrLines = ocrLines,
        sliders = sliders,
        iconLabels = iconLabels,
        bitmap = bitmap,
        nativeNodes = localNative,
        hybridMode = hybridMode,
        previousElements = localPrev,
        fallbackSliderLabel = { idx -> appContext.getString(R.string.screen_recognition_slider_label, idx) },
        fallbackBackLabel = appContext.getString(R.string.screen_recognition_back_label),
        fallbackCloseLabel = appContext.getString(R.string.screen_recognition_close_label),
        fallbackControlLabel = appContext.getString(R.string.screen_recognition_button_label),
      )

    val screenElements =
      groupedLocal.map { el ->
        val shifted = Rect(el.bounds)
        shifted.offset(windowOffsetX, windowOffsetY)
        el.copy(
          bounds = shifted,
          thumbX = el.thumbX?.plus(windowOffsetX),
          thumbY = el.thumbY?.plus(windowOffsetY),
        )
      }
    return ScanResult(
      skippedUnchanged = false,
      elements = screenElements,
      usedDetectorModel = detectorModel != null,
    )
  }

  /** Fast single-slider re-measurement after a drag gesture. */
  fun remeasureSlider(
    bitmap: Bitmap,
    windowOffsetX: Int,
    windowOffsetY: Int,
    element: VisualElement,
  ): SliderDetection? {
    val localRect = Rect(element.bounds)
    localRect.offset(-windowOffsetX, -windowOffsetY)
    val measured = VisualSliderDetector.measureSliderRegion(bitmap, localRect, element.role) ?: return null
    val screenRect = Rect(measured.trackRect)
    screenRect.offset(windowOffsetX, windowOffsetY)
    return measured.copy(
      trackRect = screenRect,
      thumbX = measured.thumbX + windowOffsetX,
      thumbY = measured.thumbY + windowOffsetY,
    )
  }

  private fun runLocalOcr(bitmap: Bitmap): List<OcrLine> {
    return try {
      val ocr = recognizer ?: LanguageTextRecognizer(appContext).also { recognizer = it }
      val latch = CountDownLatch(1)
      val lines = ArrayList<OcrLine>()
      ocr
        .process(bitmap, 0)
        .addOnSuccessListener { result ->
          for (block in result.textBlocks) {
            for (line in block.lines) {
              val box = line.boundingBox ?: continue
              val text = line.text.trim()
              if (text.isNotEmpty() && box.width() > 2 && box.height() > 2) {
                lines.add(OcrLine(text, Rect(box)))
              }
            }
          }
          latch.countDown()
        }
        .addOnFailureListener {
          latch.countDown()
        }
      latch.await(OCR_TIMEOUT_MS, TimeUnit.MILLISECONDS)
      lines
    } catch (e: Throwable) {
      LogUtils.w(TAG, "OCR failed during screen recognition: %s", e)
      emptyList()
    }
  }

  private fun runDetector(bitmap: Bitmap, model: ScreenRecognitionModel): List<RawDetection> {
    val session = ensureDetectorSession(model) ?: return emptyList()
    return try {
      val input = AetherPostProcessor.prepareInput(bitmap, model)
      val outputs =
        session.runSingleInput(AetherPostProcessor.INPUT_NAME, input.tensor, input.shape)
      val logitsOut = outputs[AetherPostProcessor.OUTPUT_LOGITS] ?: return emptyList()
      val boxesOut = outputs[AetherPostProcessor.OUTPUT_BOXES] ?: return emptyList()
      AetherPostProcessor.decodeOutputs(
        logits = logitsOut.values,
        logitsShape = logitsOut.shape,
        boxes = boxesOut.values,
        boxesShape = boxesOut.shape,
        geometry = input.geometry,
        confidenceThreshold = model.defaultConfidence,
        numClasses = model.numClasses,
      )
    } catch (e: Throwable) {
      LogUtils.e(TAG, "UI detector inference failed: %s", e)
      emptyList()
    }
  }

  private fun labelUnlabeledIcons(
    bitmap: Bitmap,
    detections: List<RawDetection>,
    ocrLines: List<OcrLine>,
  ): Map<Rect, String> {
    val classifier = ensureIconClassifier() ?: return emptyMap()
    val labels = HashMap<Rect, String>()
    var count = 0
    for (det in detections) {
      if (count >= MAX_ICON_CROPS) break
      if (!det.role.isIconLabelCandidate) continue
      val hasText = ocrLines.any { ocr -> Rect.intersects(ocr.rect, det.rect) }
      if (hasText) continue
      val predicted = classifier.classifyCrop(bitmap, det.rect) ?: continue
      labels[det.rect] = predicted
      count++
    }
    return labels
  }

  private fun ensureDetectorSession(model: ScreenRecognitionModel): OnnxModelSession? {
    if (loadedDetectorId == model.id && detectorSession != null) return detectorSession
    detectorSession?.close()
    detectorSession = null
    loadedDetectorId = null
    val threads = min(4, max(1, Runtime.getRuntime().availableProcessors() / 2))
    val opened = backend.openSession(modelStore.file(model), threads) ?: return null
    detectorSession = opened
    loadedDetectorId = model.id
    return opened
  }

  private fun ensureIconClassifier(): DekhoIconClassifier? {
    iconClassifier?.let { return it }
    val model = ScreenRecognitionModel.DEKHO_SMALL
    if (!modelStore.isInstalled(model)) return null
    val labelsFile = modelStore.companionFile(model) ?: return null
    val labels = DekhoIconClassifier.loadLabels(labelsFile)
    if (labels.isEmpty()) return null
    val threads = min(2, max(1, Runtime.getRuntime().availableProcessors() / 2))
    val session = backend.openSession(modelStore.file(model), threads) ?: return null
    return DekhoIconClassifier(session, labels, model.defaultConfidence).also { iconClassifier = it }
  }

  fun clearFrameCache() {
    lastFrameSignature = null
  }

  override fun close() {
    lastFrameSignature = null
    detectorSession?.close()
    detectorSession = null
    loadedDetectorId = null
    iconClassifier?.close()
    iconClassifier = null
    recognizer?.close()
    recognizer = null
  }

  companion object {
    private const val TAG = "ScreenRecPipeline"
    private const val OCR_TIMEOUT_MS = 2_500L
    private const val MAX_ICON_CROPS = 16
    private const val SIG_W = 32
    private const val SIG_H = 64

    fun computeFrameSignature(bitmap: Bitmap): ByteArray {
      val thumb = Bitmap.createScaledBitmap(bitmap, SIG_W, SIG_H, false)
      return try {
        val pixels = IntArray(SIG_W * SIG_H)
        thumb.getPixels(pixels, 0, SIG_W, 0, 0, SIG_W, SIG_H)
        ByteArray(pixels.size) { i ->
          val c = pixels[i]
          val y = ((c ushr 16) and 0xFF) * 299 + ((c ushr 8) and 0xFF) * 587 + (c and 0xFF) * 114
          (y / 1000).toByte()
        }
      } finally {
        thumb.recycle()
      }
    }

    fun isFrameUnchanged(a: ByteArray, b: ByteArray): Boolean {
      if (a.size != b.size || a.isEmpty()) return false
      var diffSum = 0L
      var changed = 0
      for (i in a.indices) {
        val d = abs((a[i].toInt() and 0xFF) - (b[i].toInt() and 0xFF))
        diffSum += d
        if (d > 10) changed++
      }
      val meanDiff = diffSum.toFloat() / a.size.toFloat()
      val changedFraction = changed.toFloat() / a.size.toFloat()
      return meanDiff < 2.5f && changedFraction < 0.01f
    }
  }
}
