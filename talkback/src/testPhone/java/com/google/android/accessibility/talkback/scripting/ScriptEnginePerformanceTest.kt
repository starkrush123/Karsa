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

package com.google.android.accessibility.talkback.scripting

import android.view.accessibility.AccessibilityNodeInfo
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat
import java.io.File
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import party.iroiro.luajava.Lua

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ScriptEnginePerformanceTest {
  private val prelude = File("src/phone/assets/scripting/prelude.lua").readText()
  private var engine: LuaEngine? = null

  @After
  fun tearDown() {
    engine?.close()
    SubtreeIndex.clear()
  }

  @Test
  fun hookNodeFilter_matchesFullShortAndSubstringIds() {
    val filter =
      HookNodeFilter.parse(
        JSONObject(
          """{"id":["conversation_row_audio","com.whatsapp:id/entry"],"idContains":["conversation_row_text"]}"""
        )
      )!!

    assertTrue(filter.matches("com.whatsapp:id/conversation_row_audio"))
    assertTrue(filter.matches("com.whatsapp:id/entry"))
    assertTrue(filter.matches("com.whatsapp:id/conversation_row_text_quoted"))
    assertFalse(filter.matches("com.other:id/entry"))
    assertFalse(filter.matches("com.whatsapp:id/contact_row_container"))
    assertFalse(filter.matches(null))
  }

  @Test
  fun scriptReadParts_singlePassComposesPresentPartsInOrder() {
    val row = node("ViewGroup", id = "com.whatsapp:id/contact_row_container")
    add(row, node("TextView", id = "com.whatsapp:id/conversations_row_contact_name", text = "Budi"))
    add(row, node("TextView", id = "com.whatsapp:id/conversations_row_date", text = "10:15"))
    val body = node("LinearLayout")
    add(body, node("TextView", id = "com.whatsapp:id/single_msg_tv", text = "Halo!"))
    add(row, body)
    add(row, node("TextView", id = "com.whatsapp:id/conversations_row_message_count", text = "2"))

    val parts =
      listOf(
        ReadPart(from = NodeQuery(id = "conversations_row_contact_name")),
        ReadPart(from = NodeQuery(id = "conversations_row_date")),
        ReadPart(from = NodeQuery(id = "msg_from_tv")),
        ReadPart(from = NodeQuery(id = "single_msg_tv")),
        ReadPart(from = NodeQuery(id = "pin_indicator")),
        ReadPart(from = NodeQuery(id = "conversations_row_message_count"), before = "Unread"),
      )

    val composed = ScriptReadParts.compose(AccessibilityNodeInfoCompat.wrap(row), parts)
    assertEquals("Budi, 10:15, Halo!, Unread 2", composed)
  }

  @Test
  fun lazyNodeBridge_dispatchesFocusAndActionsWithoutJsonAndReadsOnlyRequestedProperties() {
    val requestedProps = mutableListOf<String>()
    val findCalls = mutableListOf<Pair<Int, String>>()
    val host =
      object : LuaEngine.Host {
        val hooksPayloads = mutableListOf<JSONObject>()
        override val supportsFastNodes = true

        override fun call(method: String, json: String?): String? {
          if (method == "hooks" && json != null) hooksPayloads += JSONObject(json)
          return when (method) {
            "apiVersion" -> ScriptManifest.API_VERSION.toString()
            "manifest" -> """{"commands":[]}"""
            else -> null
          }
        }

        override fun loadModule(name: String): ByteArray? = null

        override fun isOvertime(): Boolean = false

        override fun pushNodeProperty(
          state: Lua,
          handle: Int,
          key: String,
          pushText: (String) -> Unit,
        ): Boolean {
          requestedProps += "$handle:$key"
          when (handle to key) {
            10 to "text" -> pushText("Halo 👋")
            20 to "contentDescription" -> pushText("1.5x speed")
            else -> state.pushNil()
          }
          return true
        }

        override fun findNodeById(handle: Int, id: String): Pair<Int, String?>? {
          findCalls += handle to id
          return if (handle == 10 && id == "status") 20 to "com.whatsapp:id/status" else null
        }

        override fun nodeSnapshotJson(handle: Int): String? =
          """{"handle":$handle,"id":"com.whatsapp:id/conversation_row_text","text":"Halo 👋"}"""
      }

    engine = LuaEngine(host, withJava = false).apply { start(prelude, 32L * 1024 * 1024) }
    engine!!.runMain(
      """
      sf.onFocus({ idContains = 'conversation_row' }, function(item, text)
        if item:find('status') then
          return 'You, ' .. text .. ' ' .. item.text
        end
      end)
      sf.onActions({ id = { 'conversation_row_audio' } }, function(row)
        return { { title = 'Change speed', first = true, run = function() end } }
      end)
      """,
      "main.lua",
    )

    val filters = host.hooksPayloads.last().getJSONObject("filters")
    assertEquals("conversation_row", filters.getJSONObject("focus").getJSONArray("idContains").getString(0))
    assertEquals("conversation_row_audio", filters.getJSONObject("actions").getJSONArray("id").getString(0))

    // Non-matching viewId is skipped without touching lazy properties or findNodeById.
    assertNull(engine!!.dispatchFocus(10, "com.whatsapp:id/other_view", "Hello"))
    assertTrue(requestedProps.isEmpty())
    assertTrue(findCalls.isEmpty())

    // Matching viewId uses direct stack dispatch + fast ID lookup + lazy property fetch (with emoji).
    val rewritten = engine!!.dispatchFocus(10, "com.whatsapp:id/conversation_row_text", "Hi")
    assertEquals("You, Hi Halo 👋", rewritten)
    assertEquals(listOf(10 to "status"), findCalls)
    assertEquals(listOf("10:text"), requestedProps)

    // Matching onActions returns offered actions directly without JSON.
    val offered = engine!!.dispatchActions(10, "com.whatsapp:id/conversation_row_audio")
    assertNotNull(offered)
    assertEquals(listOf("Change speed"), offered!!.titles)
    assertTrue("Change speed" in offered.first)
    assertNull(engine!!.dispatchActions(10, "com.whatsapp:id/conversation_row_text"))
  }

  private fun node(
    className: String,
    id: String? = null,
    text: String? = null,
  ): AccessibilityNodeInfo =
    AccessibilityNodeInfo.obtain().apply {
      this.className = className
      viewIdResourceName = id
      this.text = text
      packageName = "com.whatsapp"
      isVisibleToUser = true
    }

  private fun add(parent: AccessibilityNodeInfo, child: AccessibilityNodeInfo) {
    shadowOf(parent).addChild(child)
  }
}
