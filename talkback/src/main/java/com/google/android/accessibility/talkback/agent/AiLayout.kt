package com.google.android.accessibility.talkback.agent

import android.content.Context
import android.content.SharedPreferences
import com.google.android.accessibility.talkback.R
import java.security.MessageDigest
import org.json.JSONArray
import org.json.JSONObject

internal fun SharedPreferences.limit(key: String, default: Int, range: IntRange): Int =
  (getString("av_$key", null)?.toIntOrNull() ?: default).coerceIn(range)

internal data class LayoutItem(
  val id: Int,
  val label: String = "",
  val section: String = "",
  val hidden: Boolean = false,
  val edited: Boolean = false,
)

internal data class AiLayout(
  val pkg: String,
  val signature: String,
  val items: List<LayoutItem>,
  val auto: Boolean = false,
) {
  fun encode(shared: Boolean = false): String {
    val sections = mutableMapOf<String, Int>()
    val rows = JSONArray()
    for (item in items) {
      val row = JSONObject().put("i", item.id).put("h", item.hidden)
      if (shared) {
        row.put("g", if (item.section.isBlank()) 0 else sections.getOrPut(item.section) { sections.size + 1 })
      } else {
        row.put("l", item.label).put("g", item.section).put("e", item.edited)
      }
      rows.put(row)
    }
    return JSONObject().put("v", 1).put("app", pkg).put("screen", signature)
      .put("auto", !shared && auto).put("items", rows).toString()
  }

  companion object {
    const val MAX_BYTES = 256 * 1024

    fun decode(raw: String, importing: Context? = null): AiLayout {
      require(raw.toByteArray().size <= MAX_BYTES)
      val json = JSONObject(raw)
      require(json.getInt("v") == 1)
      val pkg = json.getString("app")
      val signature = json.getString("screen")
      require(pkg.matches(Regex("[A-Za-z0-9_.]{1,255}")) && signature.matches(Regex("[a-f0-9]{64}")))
      val rows = json.getJSONArray("items")
      require(rows.length() in 1..400)
      val items = List(rows.length()) { i ->
        val row = rows.getJSONObject(i)
        val id = row.get("i") as Int
        require(id in 0..399)
        val hidden = row.get("h") as Boolean
        if (importing == null) {
          LayoutItem(id, row.getString("l"), row.getString("g"), hidden, row.getBoolean("e"))
        } else {
          val group = row.get("g") as Int
          require(group in 0..400)
          val title = if (group == 0) "" else importing.getString(R.string.av_default_group, group)
          LayoutItem(id, section = title, hidden = hidden, edited = true)
        }
      }
      require(items.distinctBy { it.id }.size == items.size)
      return AiLayout(pkg, signature, items, importing == null && json.optBoolean("auto"))
    }

    fun signature(screen: AgentScreen): String {
      val structure = buildString {
        appendLine(screen.pkg)
        for (node in screen.nodes) {
          append(node.className).append('|').append(node.viewIdResourceName)
          append(node.isClickable).append(node.isEditable).append(node.isCheckable).appendLine(node.childCount)
        }
      }
      return MessageDigest.getInstance("SHA-256").digest(structure.toByteArray())
        .joinToString("") { "%02x".format(it) }
    }

    fun generate(
      raw: String,
      ids: Set<Int>,
      previous: List<LayoutItem>,
      frame: Frame? = null,
      points: MutableMap<Int, Pair<Int, Int>> = mutableMapOf(),
      firstVisualId: Int = 400,
    ): List<LayoutItem> {
      require(raw.length <= 65536)
      val body = raw.substringAfterLast("</think>").trim().removePrefix("```json").removePrefix("```").removeSuffix("```")
      val rows = JSONObject(body).getJSONArray("items")
      require(rows.length() in 1..400)
      var nextId = firstVisualId
      val result = mutableListOf<LayoutItem>()
      val used = mutableSetOf<Int>()
      for (i in 0 until rows.length()) {
        val row = rows.getJSONObject(i)
        val id = if (row.has("i")) {
          (row.get("i") as Int).also { require(it in ids) }
        } else {
          require(frame != null && row.getString("l").isNotBlank())
          val x = row.get("x") as Int
          val y = row.get("y") as Int
          require(x in 1..999 && y in 1..999)
          while (nextId in points) nextId++
          require(nextId < 400)
          val visualId = nextId++
          points[visualId] = frame.point(x, y)
          visualId
        }
        require(used.add(id))
        fun label(key: String) = (row.opt(key) as? String).orEmpty().trim().take(100)
        result.add(LayoutItem(id, label("l"), label("g"), row.opt("h") == true))
      }
      for (id in ids - used) result.add(LayoutItem(id))
      previous.forEachIndexed { index, item ->
        if (item.edited && item.id in ids) {
          result.removeAll { it.id == item.id }
          result.add(minOf(index, result.size), item)
        }
      }
      return result
    }
  }
}

internal class LayoutStore(context: Context) {
  private val data = context.getSharedPreferences("ai_layouts", Context.MODE_PRIVATE)
  fun get(key: String): AiLayout? =
    data.getString(key, null)?.let { runCatching { AiLayout.decode(it) }.getOrNull() }

  fun all() = data.all.keys.filter { it.length == 64 }.mapNotNull(::get).sortedBy { it.pkg }
  fun hasAuto(pkg: String) = data.getStringSet("auto_apps", emptySet())?.contains(pkg) == true

  @Synchronized fun save(layout: AiLayout): Boolean {
    val key = layout.signature
    val raw = layout.encode()
    if (raw.toByteArray().size > AiLayout.MAX_BYTES ||
      (!data.contains(key) && data.all.keys.count { it.length == 64 } >= 100)) return false
    val edit = data.edit()
    data.getString(key, null)?.takeIf { it != raw }?.let { edit.putString("old_$key", it) }
    val old = get(key)
    edit.putString(key, raw).apply()
    if (layout.auto || old?.auto == true) updateAuto()
    return true
  }

  fun remove(key: String) {
    data.edit().remove(key).remove("old_$key").apply()
    updateAuto()
  }

  private fun updateAuto() {
    data.edit().putStringSet("auto_apps", all().filter { it.auto }.map { it.pkg }.toSet()).apply()
  }
}
