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

package com.google.android.accessibility.talkback.preference.base

import android.content.Context
import android.text.InputType
import android.text.format.DateFormat
import android.text.format.Formatter
import android.widget.EditText
import android.widget.LinearLayout
import androidx.appcompat.app.AlertDialog
import com.google.android.accessibility.talkback.R
import com.google.android.accessibility.talkback.backup.cloud.CloudBackupRepository
import java.util.Date

/** Shared dialog builders and formatting helpers for CloudBackupFragment and CloudAccountFragment. */
internal object CloudBackupDialogs {

  fun dialogContainer(context: Context): LinearLayout {
    val padding = (20 * context.resources.displayMetrics.density).toInt()
    return LinearLayout(context).apply {
      orientation = LinearLayout.VERTICAL
      setPadding(padding, padding / 2, padding, 0)
    }
  }

  fun formatTimestamp(context: Context, timeMs: Long): String {
    if (timeMs <= 0L) return ""
    val date = Date(timeMs)
    return "${DateFormat.getMediumDateFormat(context).format(date)} ${DateFormat.getTimeFormat(context).format(date)}"
  }

  fun showSlotPickerDialog(
    context: Context,
    slots: List<CloudBackupRepository.BackupSlot>,
    forDelete: Boolean,
    onSelect: (CloudBackupRepository.BackupSlot) -> Unit,
  ) {
    val labels =
      slots
        .map { slot ->
          val date = formatTimestamp(context, slot.updatedAtMs)
          val size = Formatter.formatShortFileSize(context, slot.sizeBytes)
          if (slot.hasEncryptedSecrets) {
            context.getString(R.string.cloud_backup_slot_label_with_secrets, slot.deviceName, date, size)
          } else {
            context.getString(R.string.cloud_backup_slot_label, slot.deviceName, date, size)
          }
        }
        .toTypedArray()

    val titleRes =
      if (forDelete) R.string.title_pref_cloud_backup_manage else R.string.title_pref_cloud_backup_restore
    AlertDialog.Builder(context)
      .setTitle(titleRes)
      .setItems(labels) { _, which -> onSelect(slots[which]) }
      .setNegativeButton(android.R.string.cancel, null)
      .show()
  }

  fun showRestoreConfirmation(
    context: Context,
    slot: CloudBackupRepository.BackupSlot,
    onConfirm: (passphrase: CharArray?) -> Unit,
  ) {
    if (slot.hasEncryptedSecrets) {
      val layout = dialogContainer(context)
      val passphraseInput =
        EditText(context).apply {
          hint = context.getString(R.string.cloud_backup_passphrase_optional_hint)
          inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        }
      layout.addView(passphraseInput)
      AlertDialog.Builder(context)
        .setTitle(R.string.cloud_backup_restore_confirm_title)
        .setMessage(
          context.getString(
            R.string.cloud_backup_restore_confirm_secrets_message,
            slot.deviceName,
            formatTimestamp(context, slot.updatedAtMs),
          )
        )
        .setView(layout)
        .setPositiveButton(R.string.cloud_backup_action_restore) { _, _ ->
          val text = passphraseInput.text?.toString().orEmpty()
          onConfirm(if (text.isNotEmpty()) text.toCharArray() else null)
        }
        .setNegativeButton(android.R.string.cancel, null)
        .show()
    } else {
      AlertDialog.Builder(context)
        .setTitle(R.string.cloud_backup_restore_confirm_title)
        .setMessage(
          context.getString(
            R.string.cloud_backup_restore_confirm_message,
            slot.deviceName,
            formatTimestamp(context, slot.updatedAtMs),
          )
        )
        .setPositiveButton(R.string.cloud_backup_action_restore) { _, _ -> onConfirm(null) }
        .setNegativeButton(android.R.string.cancel, null)
        .show()
    }
  }
}
