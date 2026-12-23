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

import android.content.Context
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.os.Build
import android.util.Log
import androidx.camera.camera2.interop.Camera2Interop
import androidx.camera.core.CameraInfo
import androidx.camera.core.CameraSelector
import androidx.camera.lifecycle.ProcessCameraProvider
import java.util.Locale
import kotlin.math.abs

internal enum class LensKind {
  MACRO,
  ULTRA_WIDE,
  MAIN,
  TELEPHOTO,
  DIGITAL_ZOOM,
  FRONT_WIDE,
  FRONT,
}

/** Describes one selectable lens or zoom stop in the adjustable lens/zoom control. */
internal data class CameraLensOption(
  val id: String,
  val zoomRatio: Float,
  val kind: LensKind,
  val facing: Int,
  val cameraSelector: CameraSelector? = null,
  val physicalCameraId: String? = null,
  val isStandaloneCamera: Boolean = false,
  val minFocusDistanceDiopters: Float = 0f,
  val targetCameraId: String = "",
  val usesPhysicalBinding: Boolean = false,
) {
  fun shortRatioLabel(): String = formatZoomRatio(zoomRatio)

  companion object {
    fun formatZoomRatio(ratio: Float): String {
      val rounded = kotlin.math.round(ratio * 10f) / 10f
      return if (abs(rounded - rounded.toInt()) < 0.05f) {
        "${rounded.toInt()}x"
      } else {
        String.format(Locale.US, "%.1fx", rounded)
      }
    }
  }
}

/** Holds the discovered physical and logical cameras for front and rear facing. */
internal data class DiscoveredCameras(
  val rearLogicalInfo: CameraInfo?,
  val frontLogicalInfo: CameraInfo?,
  val rearStops: List<CameraLensOption>,
  val frontStops: List<CameraLensOption>,
)

/**
 * Enumerates logical multi-cameras, physical lenses, and standalone aux/macro lenses,
 * and builds deduplicated stops for the adjustable lens/zoom slider.
 */
internal object CameraLensCatalog {
  private const val TAG = "CameraLensCatalog"
  private const val RATIO_DEDUPE_EPSILON = 0.08f
  private const val MACRO_MIN_FOCUS_DIOPTERS = 10f
  private const val MAX_STOPS = 32

  /** Pure helper classifying a lens from its intrinsic zoom ratio and minimum focus distance. */
  fun classifyLens(
    facing: Int,
    intrinsicZoomRatio: Float,
    minFocusDistanceDiopters: Float,
  ): LensKind {
    if (facing == CameraSelector.LENS_FACING_FRONT) {
      return if (intrinsicZoomRatio < 0.9f) LensKind.FRONT_WIDE else LensKind.FRONT
    }
    if (minFocusDistanceDiopters >= MACRO_MIN_FOCUS_DIOPTERS && intrinsicZoomRatio in 0.85f..1.4f) {
      return LensKind.MACRO
    }
    return when {
      intrinsicZoomRatio < 0.85f -> LensKind.ULTRA_WIDE
      intrinsicZoomRatio > 1.35f -> LensKind.TELEPHOTO
      else -> LensKind.MAIN
    }
  }

  /** Returns true when a lens must bind directly instead of using logical zoom ratios. */
  fun shouldUsePhysicalBinding(
    ratio: Float,
    kind: LensKind,
    logicalMinZoom: Float,
    logicalMaxZoom: Float,
  ): Boolean {
    if (kind == LensKind.MACRO) return true
    return ratio < logicalMinZoom - 0.05f || ratio > logicalMaxZoom + 0.05f
  }

  /**
   * Pure builder for the ordered adjustable lens/zoom stops.
   * Deduplicates stops within [RATIO_DEDUPE_EPSILON] while preserving distinct macro/physical lenses.
   */
  fun buildZoomSteps(
    facing: Int,
    minZoom: Float,
    maxZoom: Float,
    physicalLenses: List<CameraLensOption>,
    standaloneMacro: List<CameraLensOption>,
    stepMode: ZoomStepMode,
  ): List<CameraLensOption> {
    val safeMin = minZoom.coerceAtLeast(0.4f)
    val safeMax = maxZoom.coerceAtLeast(safeMin)
    val result = mutableListOf<CameraLensOption>()

    fun addIfDistinct(candidate: CameraLensOption) {
      if (result.size >= MAX_STOPS) return
      val duplicate =
        result.any { existing ->
          existing.usesPhysicalBinding == candidate.usesPhysicalBinding &&
            existing.isStandaloneCamera == candidate.isStandaloneCamera &&
            existing.kind == candidate.kind &&
            abs(existing.zoomRatio - candidate.zoomRatio) < RATIO_DEDUPE_EPSILON
        }
      if (!duplicate) result.add(candidate)
    }

    val physicalSorted = physicalLenses.sortedBy { it.zoomRatio }
    if (physicalSorted.isNotEmpty()) {
      for (lens in physicalSorted) addIfDistinct(lens)
    } else {
      if (safeMin < 0.85f) {
        addIfDistinct(
          CameraLensOption(
            id = "logical-uw-$facing",
            zoomRatio = safeMin,
            kind = if (facing == CameraSelector.LENS_FACING_FRONT) LensKind.FRONT_WIDE else LensKind.ULTRA_WIDE,
            facing = facing,
          )
        )
      }
      addIfDistinct(
        CameraLensOption(
          id = "logical-main-$facing",
          zoomRatio = 1.0f.coerceIn(safeMin, safeMax),
          kind = if (facing == CameraSelector.LENS_FACING_FRONT) LensKind.FRONT else LensKind.MAIN,
          facing = facing,
        )
      )
    }

    if (facing == CameraSelector.LENS_FACING_BACK) {
      val digitalTargets =
        when (stepMode) {
          ZoomStepMode.PHYSICAL_ONLY -> emptyList()
          ZoomStepMode.SMART_LENSES -> listOf(2f, 3f, 5f, 10f)
          ZoomStepMode.FINE -> listOf(0.5f, 0.7f, 1.0f, 1.5f, 2f, 2.5f, 3f, 4f, 5f, 7f, 10f)
        }
      for (ratio in digitalTargets) {
        if (ratio < safeMin - 0.01f || ratio > safeMax + 0.01f) continue
        val clamped = ratio.coerceIn(safeMin, safeMax)
        val hasClosePhysical = result.any { abs(it.zoomRatio - clamped) < RATIO_DEDUPE_EPSILON }
        if (!hasClosePhysical) {
          addIfDistinct(
            CameraLensOption(
              id = "digital-${CameraLensOption.formatZoomRatio(clamped)}-$facing",
              zoomRatio = clamped,
              kind = LensKind.DIGITAL_ZOOM,
              facing = facing,
            )
          )
        }
      }
    } else if (stepMode == ZoomStepMode.FINE && safeMax >= 1.5f) {
      addIfDistinct(
        CameraLensOption(
          id = "digital-front-1.5x",
          zoomRatio = 1.5f.coerceAtMost(safeMax),
          kind = LensKind.DIGITAL_ZOOM,
          facing = facing,
        )
      )
    }

    val nonStandalone = result.sortedBy { it.zoomRatio }
    val macros = standaloneMacro.filter { it.facing == facing }.take(2)
    return (nonStandalone + macros).take(MAX_STOPS)
  }

  /** Finds the widest lens stop below the current ratio, for crowded group photo suggestions. */
  fun findUltraWideStep(stops: List<CameraLensOption>, currentRatio: Float): CameraLensOption? =
    stops
      .filter { !it.isStandaloneCamera && it.zoomRatio < currentRatio - 0.15f }
      .minByOrNull { it.zoomRatio }

  /** Discovers logical and physical cameras available via CameraX and CameraManager. */
  fun discover(
    context: Context,
    provider: ProcessCameraProvider,
    stepMode: ZoomStepMode,
  ): DiscoveredCameras {
    val allInfos = provider.availableCameraInfos
    val rearInfos = allInfos.filter { it.lensFacing == CameraSelector.LENS_FACING_BACK }
    val frontInfos = allInfos.filter { it.lensFacing == CameraSelector.LENS_FACING_FRONT }

    val rearPrimary =
      rearInfos.maxByOrNull { if (it.isLogicalMultiCameraSupported) 100 else it.physicalCameraInfos.size }
    val frontPrimary =
      frontInfos.maxByOrNull { if (it.isLogicalMultiCameraSupported) 100 else it.physicalCameraInfos.size }

    val rearStops = buildForFacing(context, CameraSelector.LENS_FACING_BACK, rearPrimary, rearInfos, stepMode)
    val frontStops = buildForFacing(context, CameraSelector.LENS_FACING_FRONT, frontPrimary, frontInfos, stepMode)
    return DiscoveredCameras(rearPrimary, frontPrimary, rearStops, frontStops)
  }

  private fun buildForFacing(
    context: Context,
    facing: Int,
    primary: CameraInfo?,
    allFacingInfos: List<CameraInfo>,
    stepMode: ZoomStepMode,
  ): List<CameraLensOption> {
    if (primary == null) return emptyList()
    val primarySelector = primary.cameraSelector
    val primaryId = safeCameraId(primary).orEmpty()
    val cameraManager = context.getSystemService(CameraManager::class.java)
    val (minZoom, maxZoom) = resolveLogicalZoomRange(primary)
    val primaryAngleFactor = if (primaryId.isNotEmpty()) estimateAngleFactor(cameraManager, primaryId) else null

    val physical = mutableListOf<CameraLensOption>()
    val seenPhysicalIds = mutableSetOf<String>()

    if (primary.isLogicalMultiCameraSupported) {
      for (info in primary.physicalCameraInfos) {
        val cameraId = safeCameraId(info)
        if (cameraId != null && !seenPhysicalIds.add(cameraId)) continue
        val intrinsic = info.intrinsicZoomRatio
        val ratio = resolveIntrinsicRatio(intrinsic, primaryAngleFactor, cameraId, cameraManager)
        val minFocus = cameraId?.let { readMinFocusDistance(cameraManager, it) } ?: 0f
        val kind = classifyLens(facing, ratio, minFocus)
        val physicalBind = shouldUsePhysicalBinding(ratio, kind, minZoom, maxZoom)
        physical.add(
          CameraLensOption(
            id = "phys-${cameraId ?: ratio}-$facing",
            zoomRatio = ratio,
            kind = kind,
            facing = facing,
            cameraSelector = if (physicalBind) info.cameraSelector else primarySelector,
            physicalCameraId = cameraId,
            isStandaloneCamera = physicalBind,
            minFocusDistanceDiopters = minFocus,
            targetCameraId = if (physicalBind) (cameraId ?: primaryId) else primaryId,
            usesPhysicalBinding = physicalBind,
          )
        )
      }
    }

    // Add standalone CameraX cameras that are not part of the logical primary camera.
    val standalone = mutableListOf<CameraLensOption>()
    for (info in allFacingInfos) {
      val infoId = safeCameraId(info)
      if (infoId == primaryId || (infoId != null && seenPhysicalIds.contains(infoId))) continue
      val minFocus = infoId?.let { readMinFocusDistance(cameraManager, it) } ?: 0f
      val ratio = resolveIntrinsicRatio(info.intrinsicZoomRatio, primaryAngleFactor, infoId, cameraManager)
      val kind = classifyLens(facing, ratio, minFocus)
      standalone.add(
        CameraLensOption(
          id = "cam-${infoId ?: standalone.size}-$facing",
          zoomRatio = ratio,
          kind = kind,
          facing = facing,
          cameraSelector = info.cameraSelector,
          physicalCameraId = infoId,
          isStandaloneCamera = true,
          minFocusDistanceDiopters = minFocus,
          targetCameraId = infoId.orEmpty(),
          usesPhysicalBinding = true,
        )
      )
    }

    val stops = buildZoomSteps(facing, minZoom, maxZoom, physical, standalone, stepMode)
    // Ensure synthetic logical/digital stops carry the logical primary selector and camera ID.
    return stops.map { stop ->
      if (stop.cameraSelector != null && stop.targetCameraId.isNotEmpty()) {
        stop
      } else {
        stop.copy(
          cameraSelector = stop.cameraSelector ?: primarySelector,
          targetCameraId = stop.targetCameraId.ifEmpty { primaryId },
        )
      }
    }
  }

  private fun resolveLogicalZoomRange(primary: CameraInfo): Pair<Float, Float> {
    val zoomState = primary.zoomState.value
    var minZoom = zoomState?.minZoomRatio ?: 1f
    var maxZoom = zoomState?.maxZoomRatio ?: 1f
    if (zoomState == null || (abs(minZoom - 1f) < 0.01f && abs(maxZoom - 1f) < 0.01f)) {
      val chars = runCatching { Camera2Interop.getCameraCharacteristics(primary) }.getOrNull()
      if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
        chars?.get(CameraCharacteristics.CONTROL_ZOOM_RATIO_RANGE)?.let { range ->
          minZoom = range.lower
          maxZoom = range.upper
        }
      } else {
        val maxDigital = chars?.get(CameraCharacteristics.SCALER_AVAILABLE_MAX_DIGITAL_ZOOM) ?: 1f
        minZoom = 1f
        maxZoom = maxDigital.coerceAtLeast(1f)
      }
    }
    return Pair(minZoom.coerceAtLeast(0.4f), maxZoom.coerceAtLeast(minZoom.coerceAtLeast(0.4f)))
  }

  private fun resolveIntrinsicRatio(
    intrinsic: Float,
    primaryAngleFactor: Float?,
    cameraId: String?,
    manager: CameraManager?,
  ): Float {
    if (abs(intrinsic - 1f) > RATIO_DEDUPE_EPSILON) return intrinsic.coerceAtLeast(0.4f)
    if (primaryAngleFactor != null && cameraId != null && manager != null) {
      val factor = estimateAngleFactor(manager, cameraId)
      if (factor != null && primaryAngleFactor > 0f) {
        return (factor / primaryAngleFactor).coerceAtLeast(0.4f)
      }
    }
    return intrinsic.coerceAtLeast(0.4f)
  }

  private fun estimateAngleFactor(manager: CameraManager?, cameraId: String): Float? {
    if (manager == null) return null
    return try {
      val chars = manager.getCameraCharacteristics(cameraId)
      val focal = chars.get(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)?.firstOrNull() ?: return null
      val sensor = chars.get(CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE) ?: return null
      if (focal <= 0f || sensor.width <= 0f) return null
      focal / sensor.width
    } catch (_: Exception) {
      null
    }
  }

  private fun safeCameraId(info: CameraInfo): String? =
    try {
      Camera2Interop.getCameraId(info)
    } catch (e: IllegalArgumentException) {
      Log.w(TAG, "Camera2 ID unavailable: ${e.message}")
      null
    }

  private fun readMinFocusDistance(manager: CameraManager?, cameraId: String): Float {
    if (manager == null) return 0f
    return try {
      manager
        .getCameraCharacteristics(cameraId)
        .get(CameraCharacteristics.LENS_INFO_MINIMUM_FOCUS_DISTANCE) ?: 0f
    } catch (_: Exception) {
      0f
    }
  }
}
