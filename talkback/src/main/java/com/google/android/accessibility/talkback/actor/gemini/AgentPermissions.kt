package com.google.android.accessibility.talkback.actor.gemini

import android.content.Context
import android.content.SharedPreferences
import androidx.core.os.UserManagerCompat
import com.google.android.accessibility.utils.SharedPreferencesUtils

internal object AgentPermissions {
  const val CONFIRM_SWITCH = "pref_agent_confirm_switch"

  fun confirmSwitch(context: Context) =
    SharedPreferencesUtils.getSharedPreferences(context).getBoolean(CONFIRM_SWITCH, false)

  // Keep grants in credential-encrypted storage, outside settings exports and gesture profiles.
  private fun grants(context: Context): SharedPreferences? {
    val appContext = context.applicationContext
    if (!UserManagerCompat.isUserUnlocked(appContext)) return null
    return runCatching {
      appContext.getSharedPreferences("agent_permissions", Context.MODE_PRIVATE)
    }.getOrNull()
  }

  private fun key(image: Boolean) = if (image) "image" else "text"

  private fun destination(route: AgentModel.Route) =
    if (route.provider == AiProvider.OTHER) route.url else route.provider?.id

  fun allowed(context: Context, route: AgentModel.Route, image: Boolean): Boolean {
    val target = destination(route) ?: return true
    val prefs = grants(context) ?: return false
    val saved = prefs.getString(key(image), null) ?: return false
    if (saved == target) return true
    prefs.edit().remove(key(image)).apply()
    return false
  }

  fun allow(context: Context, route: AgentModel.Route, image: Boolean) {
    grants(context)?.edit()?.putString(key(image), destination(route))?.apply()
  }

  fun revoke(context: Context) {
    grants(context)?.edit()?.clear()?.apply()
  }
}
