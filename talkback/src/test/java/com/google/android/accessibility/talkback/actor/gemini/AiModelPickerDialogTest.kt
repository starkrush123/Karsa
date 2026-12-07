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

package com.google.android.accessibility.talkback.actor.gemini

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AiModelPickerDialogTest {
  private val options =
    listOf(
      AiModelPickerDialog.Option(
        id = "__enter_model__",
        label = "Enter a model name…",
        pinnedWhenEmpty = true,
      ),
      AiModelPickerDialog.choiceOption(GeminiModel.Choice("google/gemini-2.5-flash", "Gemini 2.5 Flash")),
      AiModelPickerDialog.choiceOption(GeminiModel.Choice("anthropic/claude-sonnet-4", "Claude Sonnet 4")),
      AiModelPickerDialog.choiceOption(GeminiModel.Choice("openai/gpt-4o-mini", "GPT-4o mini")),
    )

  @Test
  fun emptyQueryShowsPinnedAndAllModelsWithSelection() {
    val controller =
      AiModelPickerDialog.Controller(
        RuntimeEnvironment.getApplication(),
        options,
        selectedId = "anthropic/claude-sonnet-4",
      )
    val rows = controller.rows()
    assertEquals(4, rows.size)
    assertFalse((rows[0] as AiModelPickerDialog.Row.OptionRow).selected)
    assertTrue((rows[2] as AiModelPickerDialog.Row.OptionRow).selected)
  }

  @Test
  fun searchFiltersByNameAndIdAndKeepsSelectedFlag() {
    val controller =
      AiModelPickerDialog.Controller(
        RuntimeEnvironment.getApplication(),
        options,
        selectedId = "anthropic/claude-sonnet-4",
      )
    controller.setQuery("claude")
    val rows = controller.rows()
    assertEquals(1, rows.size)
    val match = rows.single() as AiModelPickerDialog.Row.OptionRow
    assertEquals("anthropic/claude-sonnet-4", match.option.id)
    assertTrue(match.selected)

    controller.setQuery("4o")
    val idMatch = controller.rows().single() as AiModelPickerDialog.Row.OptionRow
    assertEquals("openai/gpt-4o-mini", idMatch.option.id)
    assertFalse(idMatch.selected)
  }

  @Test
  fun noMatchesShowsEmptyRow() {
    val controller =
      AiModelPickerDialog.Controller(
        RuntimeEnvironment.getApplication(),
        options,
        selectedId = null,
      )
    controller.setQuery("nonexistent-model-xyz")
    val rows = controller.rows()
    assertEquals(1, rows.size)
    assertTrue(rows.single() is AiModelPickerDialog.Row.Empty)
  }
}
