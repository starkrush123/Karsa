/*
 * Copyright 2026 Backtalk contributors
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

import android.os.SystemClock
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat
import com.google.android.accessibility.talkback.macros.MacroRunner
import com.google.android.accessibility.talkback.macros.Macros
import org.json.JSONArray
import org.json.JSONObject

typealias TextOf = (AccessibilityNodeInfoCompat) -> String?

data class NodeQuery(
  val id: String? = null,
  val text: String? = null,
  val textContains: String? = null,
  val contentDescription: String? = null,
  val hint: String? = null,
  val stateDescription: String? = null,
  /** Text that one of the item's texts, or its [field], contains, ignoring case. */
  val contains: String? = null,
  /** A regular expression found in one of the item's texts, or in its [field], ignoring case. */
  val regex: String? = null,
  /** The one text [contains] and [regex] look in, by its name in [FIELDS]. */
  val field: String? = null,
  /** Macro item types the item must all be, by their names in [KINDS]. */
  val kinds: List<String> = emptyList(),
  val className: String? = null,
  val role: String? = null,
  val clickable: Boolean? = null,
  val parentId: String? = null,
  /** Queries that each match one of the items around this one. */
  val inside: List<NodeQuery> = emptyList(),
  val has: NodeQuery? = null,
  /** How many levels down [has] looks: 1 for the items directly in it, up to [MAX_HAS_DEPTH]. */
  val hasDepth: Int = MAX_HAS_DEPTH,
  /** Wanted values of the item's states, such as checked = true. */
  val states: Map<String, Boolean> = emptyMap(),
) {
  private val pattern by lazy { regex?.let(Macros::compilePattern) }
  private val containsTrimmed = contains?.trim()
  private val resolvedField = field?.let(FIELDS::getValue)

  val hasSubtreeCheck: Boolean
    get() = has != null

  val usesTextOrDescription: Boolean by lazy {
    text != null ||
      textContains != null ||
      contentDescription != null ||
      hint != null ||
      stateDescription != null ||
      ((containsTrimmed != null || regex != null) && resolvedField != Macros.Field.RESOURCE_ID) ||
      has?.usesTextOrDescription == true ||
      inside.any { it.usesTextOrDescription }
  }

  fun matches(node: AccessibilityNodeInfoCompat, textOf: TextOf = PLAIN_TEXT): Boolean =
    (id == null || idMatches(id, node.viewIdResourceName)) &&
      (clickable == null || node.isClickable == clickable) &&
      (states.isEmpty() || states.all { (state, wanted) -> STATES.getValue(state)(node) == wanted }) &&
      (className == null || node.className?.toString()?.endsWith(className) == true) &&
      (contentDescription == null || node.contentDescription?.toString() == contentDescription) &&
      (text == null || textOf(node) == text) &&
      (textContains == null || contains(node, textOf, textContains)) &&
      (hint == null || node.hintText?.toString() == hint) &&
      (stateDescription == null || node.stateDescription?.toString() == stateDescription) &&
      (containsTrimmed == null || matchesContains(node, textOf, containsTrimmed)) &&
      (regex == null || matchesPattern(node, textOf)) &&
      (kinds.isEmpty() || kinds.all { MacroRunner.isKind(node.unwrap(), KINDS.getValue(it)) }) &&
      (role == null || ScriptRoles.appRole(node) == role) &&
      (parentId == null || idMatches(parentId, node.parent?.viewIdResourceName)) &&
      // Last, because every ancestor is a call to the app.
      (inside.isEmpty() || isInside(node, textOf)) &&
      // After that, because it can look at many more items.
      (has == null || hasInside(node, has, textOf))

  /**
   * Finds items under [root], stopping early at [limit] or [deadline]. Uses the shared row
   * [SubtreeIndex] and Android's single-IPC view ID lookup before falling back to prefetched DFS.
   */
  fun findIn(
    root: AccessibilityNodeInfoCompat,
    limit: Int = 1,
    textOf: TextOf = PLAIN_TEXT,
    deadline: Long = Long.MAX_VALUE,
  ): List<AccessibilityNodeInfoCompat> {
    if (limit <= 0) return emptyList()
    val results = ArrayList<AccessibilityNodeInfoCompat>(minOf(limit, 8))
    if (matches(root, textOf)) {
      results.add(root)
      if (results.size >= limit) return results
    }
    if (root.childCount <= 0) return results

    val cached = SubtreeIndex.getIfCached(root)
    if (cached != null && cached.complete) {
      collectFromIndex(cached, results, limit, textOf)
      return results
    }

    if (id != null && inside.isEmpty()) {
      val fastHits = root.findByViewIdFast(id)
      if (fastHits.isNotEmpty()) {
        for (candidate in fastHits) {
          if (candidate == root) continue
          if (matches(candidate, textOf)) {
            results.add(candidate)
            if (results.size >= limit) return results
          }
        }
        if (results.isNotEmpty()) return results
      }
    }

    val index = cached ?: SubtreeIndex.getOrBuild(root, deadline)
    if (index.complete) {
      collectFromIndex(index, results, limit, textOf)
      return results
    }

    val stack = ArrayDeque<AccessibilityNodeInfoCompat>(root.childCount)
    val rootChildren = root.childrenPrefetched(breadthFirst = false)
    for (i in rootChildren.lastIndex downTo 0) {
      stack.addLast(rootChildren[i])
    }
    var visited = 1
    while (stack.isNotEmpty() && visited++ < MAX_VISITED && results.size < limit) {
      if (SystemClock.uptimeMillis() > deadline) break
      val node = stack.removeLast()
      if (matches(node, textOf)) {
        results.add(node)
        if (results.size >= limit) break
      }
      if (node.childCount > 0) {
        val children = node.childrenPrefetched(breadthFirst = false)
        for (i in children.lastIndex downTo 0) {
          stack.addLast(children[i])
        }
      }
    }
    return results
  }

  private fun collectFromIndex(
    index: SubtreeIndex,
    results: MutableList<AccessibilityNodeInfoCompat>,
    limit: Int,
    textOf: TextOf,
  ) {
    val candidates = if (id != null) index.byId(id) else index.entries
    for (entry in candidates) {
      if (matches(entry.node, textOf)) {
        results.add(entry.node)
        if (results.size >= limit) return
      }
    }
  }

  fun firstIn(
    root: AccessibilityNodeInfoCompat,
    deadline: Long = Long.MAX_VALUE,
  ): AccessibilityNodeInfoCompat? = findIn(root, deadline = deadline).firstOrNull()

  /** Whether each query in [inside] matches one of the items around [node], walking them once. */
  private fun isInside(node: AccessibilityNodeInfoCompat, textOf: TextOf): Boolean {
    val left = inside.toMutableList()
    for (ancestor in node.ancestors()) {
      left.removeAll { it.matches(ancestor, textOf) }
      if (left.isEmpty()) return true
    }
    return false
  }

  /**
   * Whether an item inside [node], up to [MAX_HAS_DEPTH] levels down, matches [query]. Shares
   * [SubtreeIndex] for small subtrees so repeated `has` and `read` checks avoid extra Binder calls.
   */
  private fun hasInside(node: AccessibilityNodeInfoCompat, query: NodeQuery, textOf: TextOf): Boolean {
    if (node.childCount <= 0) return false
    val maxDepth = hasDepth.coerceIn(1, MAX_HAS_DEPTH)
    val index =
      if (query.id != null) SubtreeIndex.getOrBuild(node) else SubtreeIndex.getIfCached(node)
    if (index != null && index.complete) {
      val candidates = if (query.id != null) index.byId(query.id) else index.entries
      for (entry in candidates) {
        if (entry.depth <= maxDepth && query.matches(entry.node, textOf)) return true
      }
      return false
    }
    var level = node.childrenPrefetched(breadthFirst = true)
    var visited = 0
    repeat(maxDepth) {
      val next = ArrayList<AccessibilityNodeInfoCompat>()
      for (child in level) {
        if (++visited > MAX_HAS_VISITED) return false
        if (query.matches(child, textOf)) return true
        if (child.childCount > 0) {
          next.addAll(child.childrenPrefetched(breadthFirst = true))
        }
      }
      if (next.isEmpty()) return false
      level = next
    }
    return false
  }

  private fun matchesContains(
    node: AccessibilityNodeInfoCompat,
    textOf: TextOf,
    needle: String,
  ): Boolean {
    if (resolvedField == Macros.Field.RESOURCE_ID) {
      return node.viewIdResourceName?.contains(needle, ignoreCase = true) == true
    }
    return textsOf(node, textOf).any { it.contains(needle, ignoreCase = true) }
  }

  /**
   * The texts [contains] and [regex] look in: [field], or else the text, content description,
   * hint and state, as a macro test's Match in and Any text do. An id is also given without its
   * package.
   */
  private fun textsOf(node: AccessibilityNodeInfoCompat, textOf: TextOf): List<String> =
    when (resolvedField) {
      null ->
        listOfNotNull(
          textOf(node),
          node.contentDescription?.toString(),
          node.hintText?.toString(),
          node.stateDescription?.toString(),
          node.tooltipText?.toString(),
        )
      Macros.Field.TEXT -> listOfNotNull(textOf(node))
      Macros.Field.DESCRIPTION -> listOfNotNull(node.contentDescription?.toString())
      Macros.Field.HINT -> listOfNotNull(node.hintText?.toString())
      Macros.Field.STATE -> listOfNotNull(node.stateDescription?.toString())
      Macros.Field.TOOLTIP -> listOfNotNull(node.tooltipText?.toString())
      Macros.Field.RESOURCE_ID -> {
        val full = node.viewIdResourceName ?: return emptyList()
        val short = shortViewId(full)
        if (short != null && short != full) listOf(full, short) else listOf(full)
      }
    }.map { it.trim() }

  private fun matchesPattern(node: AccessibilityNodeInfoCompat, textOf: TextOf): Boolean {
    val pattern = pattern ?: return false
    if (resolvedField == Macros.Field.RESOURCE_ID) {
      val full = node.viewIdResourceName ?: return false
      if (pattern.matcher(full.take(Macros.MAX_PATTERN_INPUT)).find()) return true
      val short = shortViewId(full)
      return short != null && short != full && pattern.matcher(short.take(Macros.MAX_PATTERN_INPUT)).find()
    }
    return textsOf(node, textOf).any { pattern.matcher(it.take(Macros.MAX_PATTERN_INPUT)).find() }
  }

  private fun contains(node: AccessibilityNodeInfoCompat, textOf: TextOf, part: String): Boolean =
    listOf(textOf(node), node.contentDescription?.toString()).any {
      it?.contains(part, ignoreCase = true) == true
    }

  companion object {
    private const val MAX_VISITED = 3000
    const val MAX_HAS_DEPTH = 6
    private const val MAX_HAS_VISITED = 60
    private val PLAIN_TEXT: TextOf = { it.text?.toString() }

    private val STATES: Map<String, (AccessibilityNodeInfoCompat) -> Boolean> =
      mapOf(
        "checkable" to { it.isCheckable },
        "checked" to { it.isChecked },
        "longClickable" to { it.isLongClickable },
        "focusable" to { it.isFocusable },
        "focused" to { it.isFocused },
        "selected" to { it.isSelected },
        "enabled" to { it.isEnabled },
        "editable" to { it.isEditable },
        "scrollable" to { it.isScrollable },
        "visible" to { it.isVisibleToUser },
        "heading" to { it.isHeading },
        "password" to { it.isPassword },
      )

    /** The texts [field] can name: the names of item fields, and those of a macro's Match in list. */
    private val FIELDS: Map<String, Macros.Field> =
      mapOf(
        "text" to Macros.Field.TEXT,
        "contentDescription" to Macros.Field.DESCRIPTION,
        "description" to Macros.Field.DESCRIPTION,
        "hint" to Macros.Field.HINT,
        "stateDescription" to Macros.Field.STATE,
        "state" to Macros.Field.STATE,
        "tooltip" to Macros.Field.TOOLTIP,
        "id" to Macros.Field.RESOURCE_ID,
      )

    /** The macro item types [kinds] can name, by their names in scripts. */
    val KINDS: Map<String, Macros.Kind> = Macros.Kind.entries.associateBy { it.scriptName }

    val KEYS =
      STATES.keys +
      setOf(
        "id",
        "text",
        "textContains",
        "contentDescription",
        "hint",
        "stateDescription",
        "contains",
        "matches",
        "field",
        "kind",
        "className",
        "role",
        "clickable",
        "parentId",
        "inside",
        "has",
        "hasDepth",
      )

    /**
     * What is wrong with the fields of [json] that only a query uses, or null. Nested queries are
     * checked where they are read.
     */
    fun problem(json: JSONObject): String? {
      val field = json.optString("field").ifEmpty { null }
      val matches = json.optString("matches").ifEmpty { null }
      val unknownKind = kindsOf(json.opt("kind")).firstOrNull { it !in KINDS }
      return when {
        json.has("kind") && json.opt("kind") !is String && json.opt("kind") !is JSONArray ->
          "kind is a name or a list of names"
        unknownKind != null -> "Unknown kind $unknownKind. Kinds: ${KINDS.keys.joinToString()}"
        field != null && field !in FIELDS ->
          "Unknown field $field. Fields: ${FIELDS.keys.joinToString()}"
        field != null && !json.has("contains") && !json.has("matches") ->
          "field needs contains or matches"
        matches != null && Macros.compilePattern(matches.trim()) == null ->
          "matches isn't a usable regular expression: $matches. Repeated groups can't contain repetition or |."
        else -> null
      }
    }

    fun of(json: JSONObject, nested: Boolean = false): NodeQuery {
      problem(json)?.let { throw ScriptApiException(it) }
      fun text(key: String) = json.optString(key).ifEmpty { null }
      return NodeQuery(
        id = text("id"),
        text = text("text"),
        textContains = text("textContains"),
        contentDescription = text("contentDescription"),
        hint = text("hint"),
        stateDescription = text("stateDescription"),
        contains = text("contains")?.takeIf { it.isNotBlank() },
        regex = text("matches")?.trim(),
        field = text("field"),
        kinds = kindsOf(json.opt("kind")),
        className = text("className"),
        role = text("role"),
        clickable = if (json.has("clickable")) json.getBoolean("clickable") else null,
        parentId = text("parentId"),
        // One level: each further level would walk every ancestor again for every ancestor.
        inside = if (nested) emptyList() else insideOf(json.opt("inside")),
        // One level too: a nested one would search everything inside every item it looks at.
        has = if (nested) null else json.optJSONObject("has")?.let { of(it, nested = true) },
        hasDepth = json.optInt("hasDepth", MAX_HAS_DEPTH).coerceIn(1, MAX_HAS_DEPTH),
        states = STATES.keys.filter(json::has).associateWith(json::getBoolean),
      )
    }

    /** kind is one name, or a list of them. */
    private fun kindsOf(value: Any?): List<String> =
      when (value) {
        is String -> listOf(value)
        is JSONArray -> (0 until value.length()).map { value.optString(it) }
        else -> emptyList()
      }

    /** inside is one query, or a list of them. */
    private fun insideOf(value: Any?): List<NodeQuery> =
      when (value) {
        is JSONObject -> listOf(of(value, nested = true))
        is JSONArray ->
          (0 until value.length()).mapNotNull { value.optJSONObject(it)?.let { of(it, nested = true) } }
        else -> emptyList()
      }

    fun idMatches(wanted: String, actual: String?): Boolean =
      actual != null &&
        if (':' in wanted) wanted == actual else actual.substringAfter(":id/", actual) == wanted
  }
}
