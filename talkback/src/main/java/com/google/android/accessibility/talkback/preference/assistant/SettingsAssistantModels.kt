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

package com.google.android.accessibility.talkback.preference.assistant

import android.os.Bundle

internal enum class SettingKind {
  BOOLEAN,
  LIST,
  MULTI_SELECT,
  INT_RANGE,
  TEXT,
  OPEN_ONLY,
}

internal data class SettingDescriptor(
  val key: String,
  val title: String,
  val summary: String?,
  val path: List<String>,
  val screen: String,
  val args: Bundle,
  val kind: SettingKind,
  val choices: List<Pair<String, String>> = emptyList(),
  val min: Int? = null,
  val max: Int? = null,
  val step: Int? = null,
  val defaultValue: Any? = null,
  val intentAction: String? = null,
  val isGesture: Boolean = false,
  val isVirtual: Boolean = false,
  val prefClassName: String = "",
)

internal data class GuideSection(
  val chapter: String,
  val title: String,
  val body: String,
)

internal data class AssistantChange(
  val key: String,
  val value: Any?,
)

internal sealed class MenuTreeSpec {
  data class Item(val item: String) : MenuTreeSpec()

  data class Submenu(val name: String, val items: List<MenuTreeSpec>) : MenuTreeSpec()
}

internal data class MenuOperation(
  val menu: String,
  val op: String,
  val item: String? = null,
  val position: Int? = null,
  val submenu: String? = null,
  val fromSubmenu: String? = null,
  val name: String? = null,
  val items: List<String> = emptyList(),
  val tree: List<MenuTreeSpec> = emptyList(),
)

internal data class AssistantResponse(
  val reply: String,
  val changes: List<AssistantChange> = emptyList(),
  val menuOps: List<MenuOperation> = emptyList(),
  val openKey: String? = null,
  val lookupTerms: List<String> = emptyList(),
)

internal data class UndoEntry(
  val prefFile: String,
  val key: String,
  val existed: Boolean,
  val previousValue: Any?,
)

internal data class UndoSnapshot(
  val entries: List<UndoEntry>,
  val previousSoundThemeId: String? = null,
  val previousProfileId: String? = null,
  val refreshKeyCombos: Boolean = false,
)

internal data class AppliedChange(
  val key: String,
  val title: String,
  val displayValue: String,
)

internal data class ApplyResult(
  val applied: List<AppliedChange>,
  val undoSnapshot: UndoSnapshot?,
  val openDescriptor: SettingDescriptor? = null,
)

internal data class AssistantMessage(
  val id: Long,
  val isUser: Boolean,
  val text: String,
  val changes: List<AppliedChange> = emptyList(),
  val undoSnapshot: UndoSnapshot? = null,
  val undone: Boolean = false,
  val openDescriptor: SettingDescriptor? = null,
  val isError: Boolean = false,
  val retryQuery: String? = null,
)
