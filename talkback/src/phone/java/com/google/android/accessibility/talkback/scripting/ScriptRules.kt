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
import com.google.android.accessibility.utils.NodeOverrides

class ScriptRules
private constructor(
  entries: List<Entry>,
  actionEntries: List<Entry>,
  private val ownPackage: String?,
  private val front: () -> Pair<String?, String?>,
) {
  class Entry(
    val rule: ScriptRule,
    val packages: Set<String>?,
    val source: String,
    val runtime: ScriptRuntime,
  ) {
    val isLightweight: Boolean =
      rule.match == null || (!rule.match.hasSubtreeCheck && rule.match.inside.isEmpty())
  }

  private data class Key(
    val node: AccessibilityNodeInfoCompat,
    val text: String?,
    val description: String?,
  )

  private class Resolved(
    val rule: NodeRule?,
    val readParts: List<ReadPart>?,
  )

  private val changes = Index(entries)
  private val withActions = Index(actionEntries)
  private val activePackages: Set<String>? =
    if (entries.any { it.packages == null }) null
    else entries.flatMapTo(HashSet()) { it.packages.orEmpty() }
  val dependsOnText: Boolean =
    (entries + actionEntries).any { it.rule.match?.usesTextOrDescription == true }

  private val cache =
    object : LinkedHashMap<Key, Resolved>(CACHE_SIZE, 0.75f, true) {
      override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Key, Resolved>) =
        size > CACHE_SIZE
    }
  // Whether an ancestor hides the item. Finding out asks the app for each ancestor in turn, and
  // Backtalk asks about every item it considers for focus.
  private val hiddenInsideCache =
    object : LinkedHashMap<AccessibilityNodeInfoCompat, Boolean>(CACHE_SIZE, 0.75f, true) {
      override fun removeEldestEntry(
        eldest: MutableMap.MutableEntry<AccessibilityNodeInfoCompat, Boolean>
      ) = size > CACHE_SIZE
    }
  // Whether an ancestor silences the item. Content changes come often, and finding out asks the
  // app for each ancestor in turn.
  private val silencedInsideCache =
    object : LinkedHashMap<AccessibilityNodeInfoCompat, Boolean>(CACHE_SIZE, 0.75f, true) {
      override fun removeEldestEntry(
        eldest: MutableMap.MutableEntry<AccessibilityNodeInfoCompat, Boolean>
      ) = size > CACHE_SIZE
    }
  private val aspects: Set<RuleAspect> =
    entries.flatMapTo(mutableSetOf(RuleAspect.ANY)) { aspectsOf(it.rule) }

  val hidesAny = entries.any { it.rule.hide != Hide.NONE || it.rule.group }
  private val hidesInside = entries.any { it.rule.hide == Hide.ALL || it.rule.group }
  private val groupsAny = entries.any { it.rule.group }
  private val hasReadParts = entries.any { it.rule.read.isNotEmpty() }
  private val silencesAny = entries.any { it.rule.silence != Hide.NONE }
  private val silencesInside = entries.any { it.rule.silence == Hide.ALL }

  /** Whether an answer for an item can change when the items around it do. */
  val dependsOnAncestors =
    hidesInside ||
      silencesInside ||
      (entries + actionEntries).any { it.rule.match?.inside?.isNotEmpty() == true }

  private fun cacheKey(node: AccessibilityNodeInfoCompat): Key =
    if (dependsOnText) {
      Key(node, node.text?.toString(), node.contentDescription?.toString())
    } else {
      Key(node, null, null)
    }

  private fun mayMatchPackage(node: AccessibilityNodeInfoCompat): Boolean {
    val pkg = node.packageName?.toString()
    if (pkg == ownPackage) return false
    return activePackages == null || pkg in activePackages
  }

  private fun resolveCached(
    node: AccessibilityNodeInfoCompat,
    aspect: RuleAspect = RuleAspect.ANY,
  ): Resolved? {
    if (changes.isEmpty || aspect !in aspects || !mayMatchPackage(node)) {
      return null
    }
    val key = cacheKey(node)
    synchronized(cache) {
      cache[key]?.let { return it }
    }
    val matching = changes.matching(node)
    val resolved =
      if (matching.isEmpty()) {
        EMPTY_RESOLVED
      } else {
        Resolved(
          rule = mergeRules(matching.map { it.rule }, matching.map { it.source }),
          readParts = matching.firstNotNullOfOrNull { it.rule.read.takeIf(List<ReadPart>::isNotEmpty) },
        )
      }
    synchronized(cache) { cache[key] = resolved }
    return resolved
  }

  fun resolve(node: AccessibilityNodeInfoCompat, aspect: RuleAspect = RuleAspect.ANY): NodeRule? =
    resolveCached(node, aspect)?.rule

  /** The parts read for [node] instead of what it says, from the first rule for it that has them. */
  fun readParts(node: AccessibilityNodeInfoCompat): List<ReadPart>? =
    if (hasReadParts) resolveCached(node, RuleAspect.ANY)?.readParts else null

  /** The rules that make the buttons in [node] its actions, with their scripts. */
  fun buttonRules(node: AccessibilityNodeInfoCompat): List<Pair<ScriptRuntime, ScriptRule>> =
    withActions.matching(node).filter { it.rule.buttonActions }.map { it.runtime to it.rule }

  fun actions(node: AccessibilityNodeInfoCompat): List<Pair<ScriptRuntime, RuleItemAction>> =
    withActions.matching(node).flatMap { entry -> entry.rule.actions.map { entry.runtime to it } }

  fun isGrouped(node: AccessibilityNodeInfoCompat): Boolean {
    if (!groupsAny || !mayMatchPackage(node)) return false
    val key = cacheKey(node)
    synchronized(cache) {
      cache[key]?.let { return it.rule?.group == true }
    }
    // Check unconditional rules before triggering subtree `has` walks during traversal.
    return when (changes.quickBoolean(node) { it.group }) {
      QuickResult.TRUE -> true
      QuickResult.FALSE -> false
      QuickResult.UNKNOWN -> resolve(node, RuleAspect.GROUP)?.group == true
    }
  }

  fun isHidden(node: AccessibilityNodeInfoCompat): Boolean {
    if (!hidesAny || !mayMatchPackage(node)) return false
    if (hidesSelfFast(node)) return true
    return hidesInside && isHiddenInside(node)
  }

  private fun hidesSelfFast(node: AccessibilityNodeInfoCompat): Boolean {
    val key = cacheKey(node)
    synchronized(cache) {
      cache[key]?.let { return it.rule?.hide == true }
    }
    return when (changes.quickBoolean(node) { it.hide != Hide.NONE }) {
      QuickResult.TRUE -> true
      QuickResult.FALSE -> false
      QuickResult.UNKNOWN -> resolve(node, RuleAspect.SPEAK)?.hide == true
    }
  }

  private fun hidesDescendantsFast(node: AccessibilityNodeInfoCompat): Boolean {
    val key = cacheKey(node)
    synchronized(cache) {
      cache[key]?.let { return it.rule?.hidesDescendants == true }
    }
    // Any unconditional `group = true` rule guarantees descendants are hidden regardless of `has`.
    if (changes.quickBoolean(node) { it.group } == QuickResult.TRUE) return true
    if (changes.quickBoolean(node) { it.group || it.hide == Hide.ALL } == QuickResult.FALSE) {
      return false
    }
    return resolve(node)?.hidesDescendants == true
  }

  private fun isHiddenInside(node: AccessibilityNodeInfoCompat): Boolean {
    synchronized(hiddenInsideCache) { hiddenInsideCache[node]?.let { return it } }
    val path = ArrayList<AccessibilityNodeInfoCompat>(8)
    path.add(node)
    var current = node.parent
    var hidden = false
    var steps = 0
    while (current != null && steps++ < MAX_ANCESTOR_DEPTH) {
      val cached = synchronized(hiddenInsideCache) { hiddenInsideCache[current] }
      if (cached != null) {
        hidden = cached || hidesDescendantsFast(current)
        break
      }
      if (hidesDescendantsFast(current)) {
        hidden = true
        break
      }
      path.add(current)
      current = current.parent
    }
    synchronized(hiddenInsideCache) {
      for (item in path) {
        hiddenInsideCache[item] = hidden
      }
    }
    return hidden
  }

  fun isSilenced(node: AccessibilityNodeInfoCompat): Boolean {
    if (!silencesAny || !mayMatchPackage(node)) return false
    if (silencesSelfFast(node)) return true
    return silencesInside && isSilencedInside(node)
  }

  private fun silencesSelfFast(node: AccessibilityNodeInfoCompat): Boolean {
    val key = cacheKey(node)
    synchronized(cache) {
      cache[key]?.let { return it.rule?.silence == true }
    }
    return when (changes.quickBoolean(node) { it.silence != Hide.NONE }) {
      QuickResult.TRUE -> true
      QuickResult.FALSE -> false
      QuickResult.UNKNOWN -> resolve(node, RuleAspect.SILENCE)?.silence == true
    }
  }

  private fun silencesInsideFast(node: AccessibilityNodeInfoCompat): Boolean {
    val key = cacheKey(node)
    synchronized(cache) {
      cache[key]?.let { return it.rule?.silenceInside == true }
    }
    if (changes.quickBoolean(node) { it.silence == Hide.ALL } == QuickResult.FALSE) return false
    return resolve(node, RuleAspect.SILENCE)?.silenceInside == true
  }

  private fun isSilencedInside(node: AccessibilityNodeInfoCompat): Boolean {
    synchronized(silencedInsideCache) { silencedInsideCache[node]?.let { return it } }
    val path = ArrayList<AccessibilityNodeInfoCompat>(8)
    path.add(node)
    var current = node.parent
    var silenced = false
    var steps = 0
    while (current != null && steps++ < MAX_ANCESTOR_DEPTH) {
      val cached = synchronized(silencedInsideCache) { silencedInsideCache[current] }
      if (cached != null) {
        silenced = cached || silencesInsideFast(current)
        break
      }
      if (silencesInsideFast(current)) {
        silenced = true
        break
      }
      path.add(current)
      current = current.parent
    }
    synchronized(silencedInsideCache) {
      for (item in path) {
        silencedInsideCache[item] = silenced
      }
    }
    return silenced
  }

  fun clearCache() {
    synchronized(cache) { cache.clear() }
    synchronized(hiddenInsideCache) { hiddenInsideCache.clear() }
    synchronized(silencedInsideCache) { silencedInsideCache.clear() }
  }

  private enum class QuickResult {
    TRUE,
    FALSE,
    UNKNOWN,
  }

  private inner class Index(entries: List<Entry>) {
    private val byId = entries.filter { it.rule.id != null }.groupBy { it.rule.id }
    private val byMatch = entries.filter { it.rule.id == null }
    private val order = entries.withIndex().associate { (index, entry) -> entry to index }

    val isEmpty: Boolean
      get() = order.isEmpty()

    /**
     * Resolves a monotonic boolean flag (like `group`, `hide`, or `silence`) using lightweight
     * rules first so traversal skips subtree `has` walks whenever an unconditional rule decides.
     */
    fun quickBoolean(
      node: AccessibilityNodeInfoCompat,
      predicate: (ScriptRule) -> Boolean,
    ): QuickResult {
      if (isEmpty) return QuickResult.FALSE
      val packageName = node.packageName?.toString()
      if (packageName == ownPackage) return QuickResult.FALSE
      val id = node.viewIdResourceName
      val shortId = shortViewId(id)
      val (activity, window) = front()
      var hasHeavyCandidate = false

      fun inspect(list: List<Entry>?): Boolean {
        if (list == null) return false
        for (entry in list) {
          val rule = entry.rule
          if (!predicate(rule)) continue
          if (!matchesHeader(entry, packageName, activity, window)) continue
          if (entry.isLightweight) {
            if (rule.match == null || rule.match.matches(node)) return true
          } else {
            hasHeavyCandidate = true
          }
        }
        return false
      }

      if (id != null) {
        if (inspect(byId[id])) return QuickResult.TRUE
        if (shortId != null && shortId != id && inspect(byId[shortId])) return QuickResult.TRUE
      }
      if (inspect(byMatch)) return QuickResult.TRUE
      return if (hasHeavyCandidate) QuickResult.UNKNOWN else QuickResult.FALSE
    }

    fun matching(node: AccessibilityNodeInfoCompat): List<Entry> {
      if (isEmpty) return emptyList()
      val packageName = node.packageName?.toString()
      if (packageName == ownPackage) return emptyList()
      val id = node.viewIdResourceName
      val shortId = shortViewId(id)
      val (activity, window) = front()
      val matched = ArrayList<Entry>(4)

      fun collect(list: List<Entry>?) {
        if (list == null) return
        for (entry in list) {
          val rule = entry.rule
          if (!matchesHeader(entry, packageName, activity, window)) continue
          if (rule.match == null || rule.match.matches(node)) {
            if (entry !in matched) matched.add(entry)
          }
        }
      }

      if (id != null) {
        collect(byId[id])
        if (shortId != null && shortId != id) collect(byId[shortId])
      }
      collect(byMatch)
      if (matched.size > 1) {
        matched.sortBy { order[it] }
      }
      return matched
    }

    private fun matchesHeader(
      entry: Entry,
      packageName: String?,
      activity: String?,
      window: String?,
    ): Boolean {
      val rule = entry.rule
      return (entry.packages == null || packageName in entry.packages) &&
        // An activity not known yet is taken to match, as in AppMatcher.
        (rule.activity == null || activity?.endsWith(rule.activity) != false) &&
        (rule.window == null || window?.contains(rule.window, ignoreCase = true) == true)
    }
  }

  companion object {
    private const val ACTIVATE_LIMIT_MS = 150L
    private const val CACHE_SIZE = 512
    private const val MAX_ANCESTOR_DEPTH = 50
    private val EMPTY_RESOLVED = Resolved(null, null)

    val EMPTY = ScriptRules(emptyList(), emptyList(), null) { null to null }

    /**
     * Combines the rules that match one item, earliest first. For each thing a rule can change, the
     * first rule that sets it wins.
     */
    fun mergeRules(rules: List<ScriptRule>, sources: List<String> = emptyList()): NodeRule? {
      if (rules.isEmpty()) {
        return null
      }
      fun <T> first(pick: (ScriptRule) -> T?): T? = rules.firstNotNullOfOrNull(pick)
      val hide = first { it.hide.takeIf { hide -> hide != Hide.NONE } }
      val silence = first { it.silence.takeIf { silence -> silence != Hide.NONE } }
      return NodeRule(
        label = first { it.label },
        speak = first { it.speak },
        hide = hide != null,
        hideInside = hide == Hide.ALL,
        role = first { it.role }?.let(ScriptRoles::of),
        state = first { it.state },
        hint = first { it.hint },
        heading = first { it.heading },
        group = rules.any { it.group },
        order = first(::orderOf),
        sources = sources,
        // On the main thread at each double tap, so the search gives up rather than hold it.
        activate =
          first { it.activate }?.let { query ->
            { node -> query.firstIn(node, SystemClock.uptimeMillis() + ACTIVATE_LIMIT_MS) }
          },
        silence = silence != null,
        silenceInside = silence == Hide.ALL,
        liftToActivate = rules.any { it.liftToActivate },
        longPressAfter = first { it.longPressAfter },
        touchToActivate = rules.any { it.touchToActivate },
      )
    }

    fun of(
      runtimes: Collection<ScriptRuntime>,
      ownPackage: String?,
      front: () -> Pair<String?, String?>,
    ): ScriptRules {
      val all =
        runtimes
          .filter { it.rules.isNotEmpty() }
          .flatMap { runtime ->
            val manifest = runtime.script.manifest
            val packages =
              manifest.apps.map { it.packageName }.toSet().takeUnless { manifest.isGlobal }
            runtime.rules.map { Entry(it, packages, "${manifest.name}: ${it.target}", runtime) }
          }
      val entries =
        all.filter { it.rule.changesItem && it.runtime.allowed(ScriptPermission.SPEECH, "Rules") }
      val actionEntries =
        all.filter {
          (it.rule.actions.isNotEmpty() || it.rule.buttonActions) &&
            it.runtime.allowed(ScriptPermission.INPUT, "Actions in rules")
        }
      return if (all.isEmpty()) EMPTY else ScriptRules(entries, actionEntries, ownPackage, front)
    }

    private fun orderOf(rule: ScriptRule): NodeOverrides.Order? =
      rule.readBefore?.let { ReadOrder(true, it) } ?: rule.readAfter?.let { ReadOrder(false, it) }

    private fun aspectsOf(rule: ScriptRule): List<RuleAspect> =
      listOfNotNull(
        RuleAspect.LABEL.takeIf { rule.label != null },
        RuleAspect.SPEAK.takeIf { rule.speak != null || rule.hide != Hide.NONE || rule.read.isNotEmpty() },
        RuleAspect.ROLE.takeIf { rule.role != null },
        RuleAspect.STATE.takeIf { rule.state != null },
        RuleAspect.HINT.takeIf { rule.hint != null },
        RuleAspect.HEADING.takeIf { rule.heading != null },
        RuleAspect.GROUP.takeIf { rule.group },
        RuleAspect.ORDER.takeIf { rule.readBefore != null || rule.readAfter != null },
        RuleAspect.ACTIVATE.takeIf { rule.activate != null },
        RuleAspect.SILENCE.takeIf { rule.silence != Hide.NONE },
        RuleAspect.LIFT.takeIf { rule.liftToActivate || rule.longPressAfter != null },
        RuleAspect.TOUCH.takeIf { rule.touchToActivate },
      )
  }

  private class ReadOrder(private val before: Boolean, private val target: NodeQuery) :
    NodeOverrides.Order {
    override fun isBefore(): Boolean = before

    override fun isTarget(node: AccessibilityNodeInfoCompat): Boolean = target.matches(node)
  }
}
