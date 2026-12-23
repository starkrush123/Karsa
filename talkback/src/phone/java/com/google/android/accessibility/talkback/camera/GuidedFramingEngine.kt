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

import com.google.android.accessibility.talkback.recognition.FramingInstruction
import com.google.android.accessibility.talkback.recognition.PictureFraming
import com.google.android.accessibility.talkback.recognition.TextBox
import com.google.android.accessibility.utils.mlkit.DetectedFace
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/** Normalized/pixel bounding box for an object detected in an upright frame. */
internal data class DetectedObjectBox(
  val label: String,
  val score: Float,
  val left: Int,
  val top: Int,
  val right: Int,
  val bottom: Int,
) {
  val width: Int
    get() = max(0, right - left)

  val height: Int
    get() = max(0, bottom - top)

  val area: Long
    get() = width.toLong() * height.toLong()
}

/** Semantic guidance action emitted by [GuidedFramingEngine]. */
internal enum class GuidedAction {
  NO_SUBJECT,
  TARGET_NOT_FOUND,
  MOVE_LEFT,
  MOVE_RIGHT,
  MOVE_UP,
  MOVE_DOWN,
  MOVE_CLOSER,
  MOVE_FARTHER,
  SWITCH_ULTRAWIDE,
  LEVEL_PHONE,
  FACE_CAMERA,
  OPEN_EYES,
  HOLD_STILL,
  READY,
}

internal data class FramingFeedback(
  val action: GuidedAction,
  val alignmentScore: Float,
  val readyToCapture: Boolean,
  val subjectCount: Int,
  val subjectLabel: String? = null,
  val suggestUltraWide: Boolean = false,
  val unionBox: TextBox? = null,
)

/**
 * Pure framing state evaluator for Selfie/Group (1, 2, or more faces), Object & Scene,
 * and Document Scan modes. All coordinates are in the upright frame matching screen orientation.
 */
internal object GuidedFramingEngine {
  const val EDGE_MARGIN_FRACTION = 0.05f
  const val FACE_MIN_HEIGHT_SINGLE = 0.16f
  const val FACE_MIN_HEIGHT_GROUP = 0.12f
  const val FACE_MAX_HEIGHT_SINGLE = 0.62f
  const val GROUP_MAX_WIDTH = 0.88f
  const val OBJECT_MIN_AREA = 0.08f
  const val OBJECT_MAX_AREA = 0.88f
  const val CENTER_TOLERANCE = 0.16f
  const val MAX_TILT_DEG = 10f
  const val MAX_HEAD_YAW_DEG = 28f
  const val MIN_EYE_OPEN_PROB = 0.45f

  /**
   * Evaluates 1 or more faces in an upright frame.
   * For front cameras, [isFrontCamera] flips left/right guidance so directions match the user's real movement.
   */
  fun evaluateFaces(
    faces: List<DetectedFace>,
    width: Int,
    height: Int,
    isFrontCamera: Boolean,
    hasUltraWide: Boolean,
    checkEyesAndPose: Boolean,
    rollDegrees: Float = 0f,
  ): FramingFeedback {
    if (faces.isEmpty() || width <= 0 || height <= 0) {
      return FramingFeedback(GuidedAction.NO_SUBJECT, 0f, false, 0)
    }

    val boxes =
      faces.map { face ->
        val rawLeft = face.left.coerceIn(0, width)
        val rawRight = face.right.coerceIn(0, width)
        val left = if (isFrontCamera) width - rawRight else rawLeft
        val right = if (isFrontCamera) width - rawLeft else rawRight
        TextBox(left, face.top.coerceIn(0, height), right, face.bottom.coerceIn(0, height))
      }
    val union = PictureFraming.union(boxes, width, height)
      ?: return FramingFeedback(GuidedAction.NO_SUBJECT, 0f, false, 0)

    val count = faces.size
    val marginX = width * EDGE_MARGIN_FRACTION
    val marginY = height * EDGE_MARGIN_FRACTION
    val clippedLeft = union.left <= marginX
    val clippedRight = union.right >= width - marginX
    val clippedTop = union.top <= marginY
    val clippedBottom = union.bottom >= height - marginY

    val centerScore = computeCenterScore(union, width, height)
    val unionWidthFrac = union.width.toFloat() / width
    val maxFaceHeightFrac = boxes.maxOf { it.height.toFloat() / height }
    val minHeightTarget = if (count >= 2) FACE_MIN_HEIGHT_GROUP else FACE_MIN_HEIGHT_SINGLE

    // Opposite edges or crowded group: suggest Ultra-wide if available, else step back.
    if ((clippedLeft && clippedRight) || (clippedTop && clippedBottom) ||
      (count >= 2 && unionWidthFrac > GROUP_MAX_WIDTH) ||
      (count == 1 && maxFaceHeightFrac > FACE_MAX_HEIGHT_SINGLE)
    ) {
      val action = if (hasUltraWide && count >= 2) GuidedAction.SWITCH_ULTRAWIDE else GuidedAction.MOVE_FARTHER
      return FramingFeedback(
        action = action,
        alignmentScore = (centerScore * 0.45f).coerceIn(0f, 1f),
        readyToCapture = false,
        subjectCount = count,
        suggestUltraWide = hasUltraWide && count >= 2,
        unionBox = union,
      )
    }

    if (clippedLeft || clippedRight || clippedTop || clippedBottom) {
      val action =
        when {
          clippedLeft && !clippedRight -> GuidedAction.MOVE_LEFT
          clippedRight && !clippedLeft -> GuidedAction.MOVE_RIGHT
          clippedTop && !clippedBottom -> GuidedAction.MOVE_UP
          else -> GuidedAction.MOVE_DOWN
        }
      return FramingFeedback(action, (centerScore * 0.55f).coerceIn(0f, 1f), false, count, unionBox = union)
    }

    if (maxFaceHeightFrac < minHeightTarget) {
      return FramingFeedback(GuidedAction.MOVE_CLOSER, (0.4f + centerScore * 0.25f).coerceIn(0f, 1f), false, count, unionBox = union)
    }

    val dx = ((union.left + union.right) / 2f) / width - 0.5f
    val dy = ((union.top + union.bottom) / 2f) / height - 0.44f
    if (abs(dx) > CENTER_TOLERANCE) {
      val action = if (dx < 0) GuidedAction.MOVE_LEFT else GuidedAction.MOVE_RIGHT
      return FramingFeedback(action, (0.55f + centerScore * 0.25f).coerceIn(0f, 1f), false, count, unionBox = union)
    }
    if (abs(dy) > CENTER_TOLERANCE) {
      val action = if (dy < 0) GuidedAction.MOVE_UP else GuidedAction.MOVE_DOWN
      return FramingFeedback(action, (0.55f + centerScore * 0.25f).coerceIn(0f, 1f), false, count, unionBox = union)
    }

    if (abs(rollDegrees) > MAX_TILT_DEG) {
      return FramingFeedback(GuidedAction.LEVEL_PHONE, 0.8f, false, count, unionBox = union)
    }

    if (checkEyesAndPose) {
      val lookingAway = faces.any { abs(it.headEulerAngleY) > MAX_HEAD_YAW_DEG }
      if (lookingAway) {
        return FramingFeedback(GuidedAction.FACE_CAMERA, 0.85f, false, count, unionBox = union)
      }
      val eyesClosed =
        faces.any { face ->
          val leftKnown = face.leftEyeOpenProbability >= 0f
          val rightKnown = face.rightEyeOpenProbability >= 0f
          (leftKnown && face.leftEyeOpenProbability < MIN_EYE_OPEN_PROB) ||
            (rightKnown && face.rightEyeOpenProbability < MIN_EYE_OPEN_PROB)
        }
      if (eyesClosed) {
        return FramingFeedback(GuidedAction.OPEN_EYES, 0.9f, false, count, unionBox = union)
      }
    }

    return FramingFeedback(
      action = GuidedAction.READY,
      alignmentScore = 1f,
      readyToCapture = true,
      subjectCount = count,
      unionBox = union,
    )
  }

  /** Evaluates detected objects, focusing on [targetLabel] when provided or the most salient object otherwise. */
  fun evaluateObjects(
    objects: List<DetectedObjectBox>,
    width: Int,
    height: Int,
    targetLabel: String? = null,
    rollDegrees: Float = 0f,
    isFrontCamera: Boolean = false,
  ): FramingFeedback {
    if (width <= 0 || height <= 0 || objects.isEmpty()) {
      return FramingFeedback(
        action = if (targetLabel != null) GuidedAction.TARGET_NOT_FOUND else GuidedAction.NO_SUBJECT,
        alignmentScore = 0f,
        readyToCapture = false,
        subjectCount = 0,
        subjectLabel = targetLabel,
      )
    }
    val filtered =
      if (targetLabel != null) {
        objects.filter { it.label.equals(targetLabel, ignoreCase = true) }
      } else {
        objects
      }
    if (filtered.isEmpty()) {
      return FramingFeedback(GuidedAction.TARGET_NOT_FOUND, 0f, false, 0, subjectLabel = targetLabel)
    }

    fun mappedBox(obj: DetectedObjectBox): TextBox {
      val rawLeft = obj.left.coerceIn(0, width)
      val rawRight = obj.right.coerceIn(0, width)
      val left = if (isFrontCamera) width - rawRight else rawLeft
      val right = if (isFrontCamera) width - rawLeft else rawRight
      return TextBox(left, obj.top.coerceIn(0, height), right, obj.bottom.coerceIn(0, height))
    }

    val frameArea = width.toFloat() * height
    val best =
      filtered.maxByOrNull { obj ->
        val box = mappedBox(obj)
        val center = computeCenterScore(box, width, height)
        val areaFrac = (obj.area / frameArea).coerceAtMost(0.5f)
        obj.score * 0.45f + center * 0.35f + areaFrac * 0.4f
      } ?: return FramingFeedback(GuidedAction.NO_SUBJECT, 0f, false, 0)

    val box = mappedBox(best)
    val areaFrac = (box.width.toFloat() * box.height) / frameArea
    val marginX = width * EDGE_MARGIN_FRACTION
    val marginY = height * EDGE_MARGIN_FRACTION
    val left = box.left <= marginX
    val right = box.right >= width - marginX
    val top = box.top <= marginY
    val bottom = box.bottom >= height - marginY
    val centerScore = computeCenterScore(box, width, height)

    val action =
      when {
        areaFrac > OBJECT_MAX_AREA || (left && right) || (top && bottom) -> GuidedAction.MOVE_FARTHER
        left && !right -> GuidedAction.MOVE_LEFT
        right && !left -> GuidedAction.MOVE_RIGHT
        top && !bottom -> GuidedAction.MOVE_UP
        bottom && !top -> GuidedAction.MOVE_DOWN
        areaFrac < OBJECT_MIN_AREA -> GuidedAction.MOVE_CLOSER
        else -> {
          val dx = ((box.left + box.right) / 2f) / width - 0.5f
          val dy = ((box.top + box.bottom) / 2f) / height - 0.5f
          when {
            abs(dx) > CENTER_TOLERANCE -> if (dx < 0) GuidedAction.MOVE_LEFT else GuidedAction.MOVE_RIGHT
            abs(dy) > CENTER_TOLERANCE -> if (dy < 0) GuidedAction.MOVE_UP else GuidedAction.MOVE_DOWN
            abs(rollDegrees) > MAX_TILT_DEG -> GuidedAction.LEVEL_PHONE
            else -> GuidedAction.READY
          }
        }
      }

    val ready = action == GuidedAction.READY
    val score = if (ready) 1f else (0.35f + centerScore * 0.5f).coerceIn(0f, 0.92f)
    return FramingFeedback(action, score, ready, filtered.size, subjectLabel = best.label, unionBox = box)
  }

  /** Reuses Karsa's [PictureFraming] text rules for Document Scan mode. */
  fun evaluateDocument(boxes: List<TextBox>, width: Int, height: Int): FramingFeedback {
    val union = PictureFraming.union(boxes, width, height)
      ?: return FramingFeedback(GuidedAction.NO_SUBJECT, 0f, false, 0)
    val instruction = PictureFraming.decide(union, width, height)
    val centerScore = computeCenterScore(union, width, height)
    val action =
      when (instruction) {
        FramingInstruction.MOVE_LEFT -> GuidedAction.MOVE_LEFT
        FramingInstruction.MOVE_RIGHT -> GuidedAction.MOVE_RIGHT
        FramingInstruction.MOVE_UP -> GuidedAction.MOVE_UP
        FramingInstruction.MOVE_DOWN -> GuidedAction.MOVE_DOWN
        FramingInstruction.MOVE_CLOSER -> GuidedAction.MOVE_CLOSER
        FramingInstruction.MOVE_FARTHER -> GuidedAction.MOVE_FARTHER
        FramingInstruction.HOLD_STILL -> GuidedAction.READY
      }
    return FramingFeedback(
      action = action,
      alignmentScore = if (action == GuidedAction.READY) 1f else (0.4f + centerScore * 0.45f).coerceIn(0f, 0.92f),
      readyToCapture = action == GuidedAction.READY,
      subjectCount = boxes.size,
      unionBox = union,
    )
  }

  private fun computeCenterScore(box: TextBox, width: Int, height: Int): Float {
    val cx = (box.left + box.right) / 2f / width
    val cy = (box.top + box.bottom) / 2f / height
    val dist = kotlin.math.sqrt((cx - 0.5f) * (cx - 0.5f) + (cy - 0.5f) * (cy - 0.5f))
    return (1f - min(1f, dist / 0.55f)).coerceIn(0f, 1f)
  }
}

/** Coordinates readiness hold/countdown timing and throttled guidance announcements. */
internal class FramingSessionController(
  private val minSpeakIntervalMs: Long = 1_600L,
  private val holdSteadyMs: Long = 900L,
) {
  data class Decision(
    val shouldSpeak: Boolean,
    val countdownValue: Int? = null,
    val triggerCapture: Boolean = false,
  )

  private var lastAction: GuidedAction? = null
  private var lastCount: Int = -1
  private var lastLabel: String? = null
  private var lastSpokenAtMs: Long = -minSpeakIntervalMs
  private var readySinceMs: Long = -1L
  private var lastCountdownTick: Int = -1

  fun reset() {
    lastAction = null
    lastCount = -1
    lastLabel = null
    lastSpokenAtMs = -minSpeakIntervalMs
    readySinceMs = -1L
    lastCountdownTick = -1
  }

  fun update(
    feedback: FramingFeedback,
    phoneMoving: Boolean,
    autoCaptureMode: AutoCaptureMode,
    nowMs: Long,
  ): Decision {
    if (!feedback.readyToCapture || phoneMoving) {
      readySinceMs = -1L
      lastCountdownTick = -1
    } else if (readySinceMs < 0L) {
      readySinceMs = nowMs
    }

    if (feedback.readyToCapture && !phoneMoving && autoCaptureMode != AutoCaptureMode.OFF) {
      val elapsed = nowMs - readySinceMs
      when (autoCaptureMode) {
        AutoCaptureMode.INSTANT_HOLD -> {
          if (elapsed >= holdSteadyMs) {
            readySinceMs = -1L
            return Decision(shouldSpeak = false, triggerCapture = true)
          }
        }
        AutoCaptureMode.COUNTDOWN -> {
          // Give the user 3 concise seconds once framing holds steady.
          val step = 3 - (elapsed / 1_000L).toInt()
          if (elapsed >= 3_000L) {
            readySinceMs = -1L
            lastCountdownTick = -1
            return Decision(shouldSpeak = false, triggerCapture = true)
          }
          if (step in 1..3 && step != lastCountdownTick) {
            lastCountdownTick = step
            lastAction = GuidedAction.READY
            lastSpokenAtMs = nowMs
            return Decision(shouldSpeak = false, countdownValue = step)
          }
          return Decision(shouldSpeak = false)
        }
        AutoCaptureMode.OFF -> {}
      }
    }

    val countChanged = feedback.subjectCount != lastCount && feedback.subjectCount > 0
    val labelChanged = feedback.subjectLabel != null && feedback.subjectLabel != lastLabel
    val actionChanged = feedback.action != lastAction
    val cooldownPassed = nowMs - lastSpokenAtMs >= minSpeakIntervalMs
    val speak =
      (countChanged && cooldownPassed) ||
        (labelChanged && cooldownPassed) ||
        (actionChanged && (cooldownPassed || feedback.readyToCapture))

    if (speak) {
      lastAction = feedback.action
      lastCount = feedback.subjectCount
      lastLabel = feedback.subjectLabel
      lastSpokenAtMs = nowMs
    }
    return Decision(shouldSpeak = speak)
  }
}
