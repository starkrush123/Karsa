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

import org.json.JSONArray
import org.json.JSONObject

/**
 * Main-thread view-ID pre-filter for `sf.onFocus` and `sf.onActions` so non-matching nodes skip
 * script thread hops and Lua invocations completely.
 */
class HookNodeFilter(
  private val exactFullIds: Set<String>,
  private val exactShortIds: Set<String>,
  private val idContains: List<String>,
) {
  fun matches(viewId: String?): Boolean {
    if (viewId == null) return false
    if (exactFullIds.isNotEmpty() && viewId in exactFullIds) return true
    if (exactShortIds.isNotEmpty()) {
      val short = shortViewId(viewId)
      if (short != null && short in exactShortIds) return true
    }
    for (part in idContains) {
      if (viewId.contains(part)) return true
    }
    return false
  }

  companion object {
    fun parseAll(json: JSONObject?): Map<String, HookNodeFilter> {
      if (json == null || json.length() == 0) return emptyMap()
      val result = HashMap<String, HookNodeFilter>(json.length())
      val keys = json.keys()
      while (keys.hasNext()) {
        val hook = keys.next()
        val spec = json.optJSONObject(hook) ?: continue
        parse(spec)?.let { result[hook] = it }
      }
      return result
    }

    fun parse(spec: JSONObject): HookNodeFilter? {
      val full = HashSet<String>()
      val short = HashSet<String>()
      val contains = ArrayList<String>()
      collectStrings(spec.opt("id")) { id ->
        if (':' in id) full.add(id) else short.add(id)
      }
      collectStrings(spec.opt("idContains")) { part ->
        contains.add(part)
      }
      if (full.isEmpty() && short.isEmpty() && contains.isEmpty()) return null
      return HookNodeFilter(full, short, contains)
    }

    private fun collectStrings(raw: Any?, add: (String) -> Unit) {
      when (raw) {
        is String -> if (raw.isNotEmpty()) add(raw)
        is JSONArray -> {
          for (i in 0 until raw.length()) {
            val value = raw.optString(i)
            if (value.isNotEmpty()) add(value)
          }
        }
      }
    }
  }
}
