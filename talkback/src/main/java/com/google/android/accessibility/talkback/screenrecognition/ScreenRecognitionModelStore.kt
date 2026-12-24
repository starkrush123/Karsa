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

import com.google.android.accessibility.talkback.actor.gemini.local.ModelFiles
import java.io.File

/** Disk layout and installation checks for Screen Recognition models. */
class ScreenRecognitionModelStore(private val dir: File) {

  fun file(model: ScreenRecognitionModel): File = File(dir, model.fileName)

  fun companionFile(model: ScreenRecognitionModel): File? =
    model.companionFileName?.let { File(dir, it) }

  fun isInstalled(model: ScreenRecognitionModel): Boolean {
    val modelFile = file(model)
    if (!modelFile.isFile) return false
    val length = modelFile.length()
    val sizeOk =
      if (model.exactSizeBytes != null) length == model.exactSizeBytes
      else length >= model.minSizeBytes
    if (!sizeOk) return false
    val companion = companionFile(model)
    return companion == null || (companion.isFile && companion.length() > 0L)
  }

  fun installedDetector(preferredId: String?): ScreenRecognitionModel? {
    val preferred = ScreenRecognitionModel.byId(preferredId)
    if (preferred != null && preferred.kind == ScreenRecognitionModelKind.UI_DETECTOR && isInstalled(preferred)) {
      return preferred
    }
    return ScreenRecognitionModel.detectors.firstOrNull { isInstalled(it) }
  }

  fun delete(model: ScreenRecognitionModel) {
    val target = file(model)
    target.delete()
    ModelFiles.partFile(target).delete()
    companionFile(model)?.let { companion ->
      companion.delete()
      ModelFiles.partFile(companion).delete()
    }
  }

  fun usedBytes(): Long = dir.listFiles()?.sumOf { it.length() } ?: 0L

  fun ensureDir(): Boolean = dir.isDirectory || dir.mkdirs()

  fun verifyAndInstallModel(part: File, model: ScreenRecognitionModel): ModelFiles.Failure? {
    val target = file(model)
    if (model.exactSizeBytes != null) {
      return ModelFiles.verifyAndInstall(part, target, model.exactSizeBytes, model.sha256)
    }
    if (part.length() < model.minSizeBytes) {
      part.delete()
      return ModelFiles.Failure.SIZE_MISMATCH
    }
    val actualHash = part.inputStream().use { ModelFiles.sha256(it) }
    if (!actualHash.equals(model.sha256, ignoreCase = true)) {
      part.delete()
      return ModelFiles.Failure.HASH_MISMATCH
    }
    return ModelFiles.moveIntoPlace(part, target)
  }
}
