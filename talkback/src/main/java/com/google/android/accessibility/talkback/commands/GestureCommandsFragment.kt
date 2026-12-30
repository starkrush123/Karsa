/*
 * Copyright 2026 SandFly contributors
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

package com.google.android.accessibility.talkback.commands

import android.os.Bundle
import androidx.annotation.StringRes
import androidx.preference.PreferenceGroup
import com.google.android.accessibility.talkback.R
import com.google.android.accessibility.talkback.notifications.NotificationCodeFragment

/**
 * A screen with gestures that run other commands than on the Gestures screen, each named by its
 * key on the Gestures screen without the gesture set: the screen of an app in Gestures in apps,
 * and a rule of Gestures on items.
 */
abstract class GestureCommandsFragment(@StringRes title: Int) : NotificationCodeFragment(title) {

  // The gestures that can be assigned, named and in order as on the Gestures screen.
  protected var slots: List<CommandBindings.GestureSlot> = emptyList()
    private set

  override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
    preferenceManager.setStorageDeviceProtected()
    // Read from the Gestures screen, which the screen built in code then replaces.
    slots = readGestures(this)
    super.onCreatePreferences(savedInstanceState, rootKey)
  }

  /**
   * Adds Add gesture and a row for each of [gestures] to [group]; [save] keeps the gestures after a
   * change.
   */
  protected fun addGestures(
    group: PreferenceGroup,
    gestures: Map<String, String>,
    save: (Map<String, String>) -> Unit,
  ) {
    group.action(getString(R.string.command_add_gesture)) {
      chooseGesture { slot, value -> save(gestures + (slot.baseKey to value)) }
    }
    for (slot in slots) {
      val value = gestures[slot.baseKey] ?: continue
      entry(
        group,
        slot.name,
        value,
        { chooseCommand { save(gestures + (slot.baseKey to it)) } },
      ) {
        save(gestures - slot.baseKey)
      }
    }
  }

  /** Adds a gesture or keyboard shortcut named [name] that runs [value], to change or remove. */
  protected fun entry(
    group: PreferenceGroup,
    name: CharSequence,
    value: String,
    change: () -> Unit,
    remove: () -> Unit,
  ) {
    val title = getString(R.string.command_gesture_assigned, name, label(value))
    group.action(title) {
      choose(
        title,
        listOf(getString(R.string.app_gestures_choose_command), getString(R.string.notification_remove)),
      ) {
        if (it == 0) change() else remove()
      }
    }
  }

  protected fun label(value: String): String =
    if (value == getString(R.string.shortcut_value_unassigned)) getString(R.string.keycombo_unassigned)
    else Commands.label(requireContext(), value) ?: value

  protected fun chooseGesture(assign: (CommandBindings.GestureSlot, String) -> Unit) {
    val context = requireContext()
    val names = slots.map { "${it.name}: ${label(it.value(context, prefs))}" }
    choose(getString(R.string.command_choose_gesture), names) { index ->
      chooseCommand { assign(slots[index], it) }
    }
  }

  protected fun chooseCommand(then: (String) -> Unit) {
    val context = requireContext()
    CommandPickerDialog.show(
      context = context,
      title = getString(R.string.app_gestures_choose_command),
      categories = Commands.categories(context),
      unassignedLabel = getString(R.string.keycombo_unassigned),
      onChoose = then,
    )
  }
}
