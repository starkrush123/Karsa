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

import com.google.android.accessibility.talkback.actor.gemini.LocalGemmaRunner
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/** Parses structured assistant responses with a plain-text fallback for small models. */
internal object SettingsAssistantParser {
  private const val MAX_CHANGES = 10
  private const val MAX_MENU_OPS = 25
  private const val MAX_TREE_ITEMS = 80
  private const val MAX_TREE_DEPTH = 6
  private const val MAX_LOOKUP_TERMS = 5
  private const val MAX_REPLY_CHARS = 2_000

  fun parse(raw: String): AssistantResponse {
    val trimmed = raw.trim()
    if (trimmed.isEmpty()) {
      return AssistantResponse(reply = "")
    }
    val jsonText = extractJsonObject(trimmed)
    if (jsonText != null) {
      val parsed =
        try {
          JSONObject(jsonText)
        } catch (_: JSONException) {
          null
        }
      if (parsed != null) {
        val reply = parsed.optString("reply").trim().take(MAX_REPLY_CHARS)
        val changes = parseChanges(parsed.optJSONArray("changes"))
        val menuOps = parseMenuOps(parsed.optJSONArray("menu_ops"))
        val openKey =
          parsed.optString("open")
            .takeUnless { it.isBlank() || it == "null" }
            ?.trim()
        val lookupTerms = parseLookup(parsed.optJSONArray("lookup"))
        if (
          reply.isNotEmpty() ||
            changes.isNotEmpty() ||
            menuOps.isNotEmpty() ||
            openKey != null ||
            lookupTerms.isNotEmpty()
        ) {
          return AssistantResponse(
            reply = reply,
            changes = changes,
            menuOps = menuOps,
            openKey = openKey,
            lookupTerms = lookupTerms,
          )
        }
      }
    }
    return AssistantResponse(reply = trimmed.take(MAX_REPLY_CHARS))
  }

  private fun parseChanges(array: JSONArray?): List<AssistantChange> {
    if (array == null) return emptyList()
    val result = ArrayList<AssistantChange>(minOf(array.length(), MAX_CHANGES))
    for (i in 0 until minOf(array.length(), MAX_CHANGES)) {
      val item = array.optJSONObject(i) ?: continue
      val key = item.optString("key").trim()
      if (key.isEmpty()) continue
      val value =
        if (!item.has("value") || item.isNull("value")) null
        else item.get("value")
      result += AssistantChange(key = key, value = value)
    }
    return result
  }

  private fun parseMenuOps(array: JSONArray?): List<MenuOperation> {
    if (array == null) return emptyList()
    val result = ArrayList<MenuOperation>(minOf(array.length(), MAX_MENU_OPS))
    for (i in 0 until minOf(array.length(), MAX_MENU_OPS)) {
      val obj = array.optJSONObject(i) ?: continue
      val menu = obj.optString("menu").trim()
      val op = obj.optString("op").trim().lowercase()
      if (menu.isEmpty() || op.isEmpty()) continue
      val item = obj.optString("item").trim().ifEmpty { null }
      val position = if (obj.has("position") && !obj.isNull("position")) obj.optInt("position", -1).takeIf { it > 0 } else null
      val submenu = obj.optString("submenu").trim().ifEmpty { null }
      val fromSubmenu = obj.optString("from_submenu").trim().ifEmpty { null }
      val name = obj.optString("name").trim().ifEmpty { null }
      val items = parseStringList(obj.optJSONArray("items"))
      val tree = parseTree(obj.optJSONArray("tree"), 0)
      result +=
        MenuOperation(
          menu = menu,
          op = op,
          item = item,
          position = position,
          submenu = submenu,
          fromSubmenu = fromSubmenu,
          name = name,
          items = items,
          tree = tree,
        )
    }
    return result
  }

  private fun parseStringList(array: JSONArray?): List<String> {
    if (array == null) return emptyList()
    val list = ArrayList<String>(minOf(array.length(), MAX_TREE_ITEMS))
    for (i in 0 until minOf(array.length(), MAX_TREE_ITEMS)) {
      val value = array.optString(i).trim()
      if (value.isNotEmpty()) list += value
    }
    return list
  }

  private fun parseTree(array: JSONArray?, depth: Int): List<MenuTreeSpec> {
    if (array == null || depth >= MAX_TREE_DEPTH) return emptyList()
    val result = ArrayList<MenuTreeSpec>(minOf(array.length(), MAX_TREE_ITEMS))
    for (i in 0 until minOf(array.length(), MAX_TREE_ITEMS)) {
      val raw = array.opt(i)
      when (raw) {
        is String -> {
          val trimmed = raw.trim()
          if (trimmed.isNotEmpty()) result += MenuTreeSpec.Item(trimmed)
        }
        is JSONObject -> {
          val submenuName = raw.optString("submenu").trim()
          if (submenuName.isNotEmpty()) {
            result += MenuTreeSpec.Submenu(submenuName, parseTree(raw.optJSONArray("items"), depth + 1))
          } else {
            val itemName = raw.optString("item").trim()
            if (itemName.isNotEmpty()) result += MenuTreeSpec.Item(itemName)
          }
        }
      }
    }
    return result
  }

  private fun parseLookup(array: JSONArray?): List<String> {
    if (array == null) return emptyList()
    val terms = ArrayList<String>(minOf(array.length(), MAX_LOOKUP_TERMS))
    for (i in 0 until minOf(array.length(), MAX_LOOKUP_TERMS)) {
      val term = array.optString(i).trim()
      if (term.isNotEmpty()) terms += term
    }
    return terms
  }

  private fun extractJsonObject(text: String): String? {
    val candidate = LocalGemmaRunner.extractJson(text)
    val start = candidate.indexOf('{')
    val end = candidate.lastIndexOf('}')
    if (start < 0 || end <= start) return null
    return candidate.substring(start, end + 1)
  }
}
