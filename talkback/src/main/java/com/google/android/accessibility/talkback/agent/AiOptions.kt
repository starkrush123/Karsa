package com.google.android.accessibility.talkback.agent

import android.os.Build
import androidx.activity.result.contract.ActivityResultContracts
import androidx.preference.PreferenceGroup
import com.google.android.accessibility.talkback.R
import com.google.android.accessibility.talkback.actor.gemini.AgentPermissions
import com.google.android.accessibility.talkback.actor.gemini.AiUse
import com.google.android.accessibility.talkback.actor.gemini.AiUsePreference
import com.google.android.accessibility.talkback.notifications.NotificationCodeFragment
import kotlin.concurrent.thread

class AgentOptions : AiOptions(false)
class ViewOptions : AiOptions(true)

abstract class AiOptions(private val layout: Boolean) :
  NotificationCodeFragment(if (layout) R.string.av_view else R.string.av_agent) {
  private var exporting = ""
  private val store by lazy { LayoutStore(requireContext().applicationContext) }

  private val exportFile = registerForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
    if (uri == null) return@registerForActivityResult
    val context = requireContext().applicationContext
    val key = exporting
    thread {
      val ok = runCatching {
        val raw = checkNotNull(store.get(key)).encode(shared = true)
        checkNotNull(context.contentResolver.openOutputStream(uri, "wt")).use { it.write(raw.toByteArray()) }
      }.isSuccess
      activity?.runOnUiThread { if (isAdded && !ok) toast(R.string.av_invalid) }
    }
  }
  private val importFile = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
    if (uri == null) return@registerForActivityResult
    val context = requireContext().applicationContext
    thread {
      val item = runCatching {
        val bytes = ByteArray(AiLayout.MAX_BYTES + 1)
        val size = checkNotNull(context.contentResolver.openInputStream(uri)).use { input ->
          var count = 0
          while (count < bytes.size) {
            val read = input.read(bytes, count, bytes.size - count)
            if (read <= 0) break
            count += read
          }
          count
        }
        require(size <= AiLayout.MAX_BYTES)
        AiLayout.decode(String(bytes, 0, size, Charsets.UTF_8), context)
      }.getOrNull()
      activity?.runOnUiThread {
        if (!isAdded) return@runOnUiThread
        if (item == null) toast(R.string.av_invalid)
        else confirm(getString(R.string.av_preview, item.pkg, item.items.size), R.string.av_import) {
          if (!store.save(item)) toast(R.string.av_full)
          rebuild()
        }
      }
    }
  }

  override fun build(screen: PreferenceGroup) {
    val prefix = if (layout) "av_view_" else "av_agent_"
    fun flag(name: String, title: Int, default: Boolean = true) {
      val key = prefix + name
      screen.switch(getText(title), prefs.getBoolean(key, default)) { prefs.edit().putBoolean(key, it).apply() }
    }
    fun option(name: String, title: Int, values: List<Int>, default: Int, labels: List<String> = values.map { it.toString() }) {
      val key = prefix + name
      val current = values.indexOf(prefs.getString(key, null)?.toIntOrNull() ?: default).coerceAtLeast(0)
      screen.action(getText(title), labels[current]) {
        choose(getText(title), labels, current) {
          prefs.edit().putString(key, values[it].toString()).apply()
          rebuild()
        }
      }
    }
    fun model(use: AiUse, title: Int) {
      AiUsePreference.setUp(this, screen.action(getText(title)) {}, use, title)
    }
    model(if (layout) AiUse.VIEW_TEXT else AiUse.AGENT_TEXT, R.string.av_text)
    if (Build.VERSION.SDK_INT >= 30) {
      model(if (layout) AiUse.VIEW_IMAGE else AiUse.AGENT_IMAGE, R.string.av_image)
      flag("vision", R.string.av_vision)
      flag("ocr", R.string.av_ocr)
      option("quality", R.string.av_quality, listOf(50, 70, 82, 95), 82)
      option("images", R.string.av_images, listOf(0, 1, 2, 4, 8), if (layout) 1 else 4)
    }
    option("calls", R.string.av_calls, listOf(1, 3, 6, 12, 24, 48), if (layout) 3 else 12)
    option("retries", R.string.av_retries, listOf(0, 1, 2), 2)
    option("timeout", R.string.av_timeout_setting, listOf(15, 35, 60, 90), 35)
    flag("stats", R.string.av_stats, !layout)
    flag("progress", R.string.av_progress, layout)
    flag("sounds", R.string.av_sounds)
    if (layout) {
      flag("auto", R.string.av_auto_enabled)
      flag("reuse", R.string.av_reuse)
      flag("updates", R.string.av_updates)
      flag("changes", R.string.av_changes, false)
      flag("focus", R.string.av_focus)
      flag("vibrate", R.string.av_vibrate, false)
      option("order", R.string.av_order, listOf(0, 1, 2), 0,
        listOf(R.string.av_natural, R.string.av_actions, R.string.av_visual).map { getString(it) })
      flag("short", R.string.av_short)
      flag("merge", R.string.av_merge)
      flag("decor", R.string.av_decor)
      flag("groups", R.string.av_groups)
      flag("collapse", R.string.av_collapse, false)
      flag("all", R.string.av_all, false)
      val instruction = prefs.getString("av_view_instructions", "").orEmpty()
      screen.action(getText(R.string.av_instructions), instruction) {
        askText(getText(R.string.av_instructions), instruction) { value, _, _ ->
          prefs.edit().putString("av_view_instructions", value.take(512)).apply()
          rebuild()
          null
        }
      }
      val excluded = prefs.getStringSet("av_excluded", emptySet()).orEmpty()
      screen.action(getText(R.string.av_exclude), excluded.joinToString()) {
        chooseApp { pkg, _ ->
          val next = if (pkg in excluded) excluded - pkg else excluded + pkg
          if (next.size <= 100) prefs.edit().putStringSet("av_excluded", next).apply()
          else toast(R.string.av_full)
          rebuild()
        }
      }
      screen.action(getText(R.string.av_import)) { importFile.launch(arrayOf("application/json", "text/plain")) }
      val saved = screen.category(R.string.av_saved)
      for (item in store.all()) {
        val name = item.pkg + " " + item.signature.take(6)
        saved.action(name, if (item.auto) getText(R.string.av_auto) else null) {
          val actions = listOf(R.string.av_export, R.string.av_delete, R.string.av_restore,
            if (item.auto) R.string.av_manual else R.string.av_auto)
          choose(name, actions.map { getText(it) }) { index ->
            when (index) {
              0 -> {
                exporting = item.signature
                exportFile.launch("karsa-" + item.pkg + ".json")
              }
              1 -> confirm(name, R.string.av_delete) { store.remove(item.signature); rebuild() }
              2 -> {
                val previous = store.get("old_" + item.signature)
                if (previous == null) toast(R.string.av_none) else store.save(previous)
                rebuild()
              }
              else -> { store.save(item.copy(auto = !item.auto)); rebuild() }
            }
          }
        }
      }
    } else {
      option("steps", R.string.av_steps, listOf(6, 12, 24, 48), 48)
      flag("confirm", R.string.av_ambiguous, false)
      screen.switch(getText(R.string.agent_confirm_switch), AgentPermissions.confirmSwitch(requireContext())) {
        prefs.edit().putBoolean(AgentPermissions.CONFIRM_SWITCH, it).apply()
      }
    }
    screen.action(getText(R.string.agent_revoke)) {
      AgentPermissions.revoke(requireContext())
      toast(R.string.agent_revoked)
    }
  }
}
