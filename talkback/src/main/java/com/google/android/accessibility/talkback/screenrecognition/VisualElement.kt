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

import android.graphics.Rect

/** Semantic role assigned to a recognized or merged on-screen element. */
enum class VisualRole {
  BUTTON,
  ICON_BUTTON,
  NAV_BACK_CLOSE,
  SEARCH_FIELD,
  TEXT_FIELD,
  SWITCH,
  CHECKBOX,
  TAB,
  LIST_ROW,
  KEYBOARD_KEY,
  MEDIA_CONTROL,
  CHIP_LINK,
  SLIDER_VERTICAL,
  SLIDER_HORIZONTAL,
  SLIDER_ROTARY,
  IMAGE,
  TEXT,
  NATIVE_NODE;

  val isSlider: Boolean
    get() = this == SLIDER_VERTICAL || this == SLIDER_HORIZONTAL || this == SLIDER_ROTARY

  val isClickableDefault: Boolean
    get() =
      when (this) {
        BUTTON,
        ICON_BUTTON,
        NAV_BACK_CLOSE,
        SEARCH_FIELD,
        TEXT_FIELD,
        SWITCH,
        CHECKBOX,
        TAB,
        LIST_ROW,
        KEYBOARD_KEY,
        MEDIA_CONTROL,
        CHIP_LINK -> true
        SLIDER_VERTICAL,
        SLIDER_HORIZONTAL,
        SLIDER_ROTARY,
        IMAGE,
        TEXT,
        NATIVE_NODE -> false
      }

  val isCheckable: Boolean
    get() = this == SWITCH || this == CHECKBOX

  val isIconLabelCandidate: Boolean
    get() = this == ICON_BUTTON || this == NAV_BACK_CLOSE || this == MEDIA_CONTROL || this == BUTTON
}

/** Detected visual UI box before fusion/grouping. */
data class RawDetection(
  val rect: Rect,
  val role: VisualRole,
  val score: Float,
)

/** OCR line in screenshot coordinates. */
data class OcrLine(
  val text: String,
  val rect: Rect,
)

/** Slider track measurement in screenshot coordinates. */
data class SliderDetection(
  val trackRect: Rect,
  val role: VisualRole,
  val thumbX: Int,
  val thumbY: Int,
  /** Current value normalized to 0..100 (bottom/left/CCW = 0, top/right/CW = 100). */
  val valuePercent: Float,
  val score: Float,
)

/** Snapshot of a labeled native accessibility node used in Hybrid mode. */
data class NativeNodeSnapshot(
  val bounds: Rect,
  val label: String,
  val className: String,
  val clickable: Boolean,
  val checkable: Boolean,
  val checked: Boolean,
  val selected: Boolean,
  val editable: Boolean,
  val scrollable: Boolean,
  val valuePercent: Float? = null,
  val stateDescription: String? = null,
)

/** Final interactive element exposed by Screen Recognition's virtual accessibility tree. */
data class VisualElement(
  val id: Int,
  val bounds: Rect,
  val role: VisualRole,
  val label: String,
  val valueText: String? = null,
  val valuePercent: Float? = null,
  val thumbX: Int? = null,
  val thumbY: Int? = null,
  val clickable: Boolean = role.isClickableDefault,
  val checkable: Boolean = role.isCheckable,
  val checked: Boolean = false,
  val selectable: Boolean = role == VisualRole.TAB,
  val selected: Boolean = false,
  val editable: Boolean = role == VisualRole.TEXT_FIELD || role == VisualRole.SEARCH_FIELD,
  val classNameOverride: String? = null,
  val isNativeHybrid: Boolean = false,
  val score: Float = 1f,
) {
  val isSlider: Boolean
    get() = role.isSlider
}
