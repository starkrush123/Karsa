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

package com.google.android.accessibility.talkback.actor.gemini

import android.content.Context
import android.os.Build
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.preference.Preference
import androidx.preference.PreferenceFragmentCompat
import androidx.preference.PreferenceGroup
import com.google.android.accessibility.material.preference.AccessibilitySuitePreference
import com.google.android.accessibility.material.preference.AccessibilitySuiteSwitchPreference
import com.google.android.accessibility.talkback.R
import com.google.android.accessibility.utils.FormFactorUtils
import com.google.android.accessibility.utils.SharedPreferencesUtils

/**
 * The AI services in AI services settings: which one Karsa uses, and a settings screen for each,
 * such as Gemini settings and Claude settings.
 */
object AiProviderPreferences {
  const val KEY_CATEGORY = "pref_ai_services"
  const val KEY_CHOICE = "pref_ai_provider_choice"
  private const val KEY_REVOKE = "pref_agent_revoke"
  private const val KEY_PREFIX = "pref_ai_settings_"
  // The AI service row has order 0; the on-device model's rows come after the services' rows.
  private const val FIRST_ROW_ORDER = 1
  private val agentRows = listOf(
    Triple("agent_text", AiUse.AGENT_TEXT, R.string.agent_text_model),
    Triple("agent_image", AiUse.AGENT_IMAGE, R.string.agent_image_model),
  )
  private val assistantRow =
    Triple("pref_ai_settings_assistant_choice", AiUse.SETTINGS_ASSISTANT, R.string.title_pref_ai_settings_assistant)

  /** Adds a row for each service to the [fragment]'s screen or category of services, if it has one. */
  @JvmStatic
  fun setUp(fragment: PreferenceFragmentCompat) {
    val category = group(fragment.preferenceScreen) ?: return
    fragment.findPreference<Preference>(KEY_CHOICE)?.setOnPreferenceClickListener {
      choose(fragment)
      true
    }
    addRows(category, fragment.requireContext())
    category.findPreference<Preference>(KEY_REVOKE)?.setOnPreferenceClickListener {
      AgentPermissions.revoke(it.context)
      Toast.makeText(it.context, R.string.agent_revoked, Toast.LENGTH_SHORT).show()
      true
    }
    for ((key, use, title) in agentRows) {
      category.findPreference<Preference>(key)?.let { AiUsePreference.setUp(fragment, it, use, title) }
    }
    category.findPreference<Preference>(assistantRow.first)?.let {
      AiUsePreference.setUp(fragment, it, assistantRow.second, assistantRow.third)
    }
    refresh(fragment)
  }

  /** The screen or category that lists the services, [screen] itself or a group in it, or null. */
  @JvmStatic
  fun group(screen: PreferenceGroup?): PreferenceGroup? =
    screen?.takeIf { it.key == KEY_CATEGORY } ?: screen?.findPreference(KEY_CATEGORY)

  /**
   * Adds a row for each service to [category], which opens its settings screen, after the AI
   * service row. Settings search
   * adds them too, to find each service's settings.
   */
  @JvmStatic
  fun addRows(category: PreferenceGroup, context: Context) {
    if (!FormFactorUtils.isAndroidWear()) {
      fun options(id: String, title: Int, screen: Class<*>) {
        if (category.findPreference<Preference>(id) == null) {
          category.addPreference(AccessibilitySuitePreference(context).apply {
            key = id
            order = 79
            isPersistent = false
            setTitle(title)
            fragment = screen.name
          })
        }
      }
      options("av_agent", R.string.av_agent, com.google.android.accessibility.talkback.agent.AgentOptions::class.java)
      if (!FormFactorUtils.isAndroidTv()) {
        options("av_view", R.string.av_view, com.google.android.accessibility.talkback.agent.ViewOptions::class.java)
      }
      for ((name, use, label) in agentRows) {
        if (use == AiUse.AGENT_IMAGE && Build.VERSION.SDK_INT < Build.VERSION_CODES.R) continue
        if (category.findPreference<Preference>(name) != null) continue
        category.addPreference(AccessibilitySuitePreference(context).apply {
          key = name
          order = 80 + use.ordinal
          isPersistent = false
          setTitle(label)
        })
      }
      if (category.findPreference<Preference>(AgentPermissions.CONFIRM_SWITCH) == null) {
        category.addPreference(AccessibilitySuiteSwitchPreference(context).apply {
          key = AgentPermissions.CONFIRM_SWITCH
          order = 83
          setTitle(R.string.agent_confirm_switch)
          setSummary(R.string.agent_confirm_switch_summary)
          setDefaultValue(false)
        })
        category.addPreference(AccessibilitySuitePreference(context).apply {
          key = KEY_REVOKE
          order = 84
          isPersistent = false
          setTitle(R.string.agent_revoke)
          setSummary(R.string.agent_revoke_summary)
        })
      }
    }
    if (category.findPreference<Preference>(assistantRow.first) == null) {
      category.addPreference(
        AccessibilitySuitePreference(context).apply {
          key = assistantRow.first
          order = 85
          isPersistent = false
          setTitle(assistantRow.third)
        }
      )
    }
    for (provider in AiProvider.entries) {
      if (provider == AiProvider.NONE) continue
      if (category.findPreference<Preference>(KEY_PREFIX + provider.id) != null) continue
      category.addPreference(
        AccessibilitySuitePreference(context).apply {
          key = KEY_PREFIX + provider.id
          order = FIRST_ROW_ORDER + provider.ordinal
          isPersistent = false
          title = context.getString(R.string.title_ai_provider_settings, context.getString(provider.label))
          setFragment(
            when (provider) {
              AiProvider.GEMINI -> GeminiSettingsFragment::class.java.name
              else -> AiProviderFragment::class.java.name
            }
          )
          extras.putString(AiProviderFragment.ARG_PROVIDER, provider.id)
        }
      )
    }
  }

  /** Shows which service is in use and how each is set up, after a settings screen closes. */
  @JvmStatic
  fun refresh(fragment: PreferenceFragmentCompat) {
    val context = fragment.context ?: return
    val prefs = SharedPreferencesUtils.getSharedPreferences(context)
    for ((key, use) in agentRows) {
      fragment.findPreference<Preference>(key)?.let { AiUsePreference.refresh(it, use) }
    }
    fragment.findPreference<Preference>(assistantRow.first)?.let {
      AiUsePreference.refresh(it, assistantRow.second)
    }
    val active = AiProvider.active(prefs)
    fragment.findPreference<Preference>(KEY_CHOICE)?.summary =
      if (active.isReady(prefs)) context.getString(active.label)
      else context.getString(R.string.ai_provider_chosen_not_ready, context.getString(active.label))
    for (provider in AiProvider.entries) {
      val row = fragment.findPreference<Preference>(KEY_PREFIX + provider.id) ?: continue
      row.summary =
        when {
          provider == active && provider.isReady(prefs) -> context.getString(R.string.ai_provider_in_use)
          !provider.isReady(prefs) -> context.getString(R.string.ai_provider_not_set_up)
          else -> null
        }
    }
  }

  private fun choose(fragment: PreferenceFragmentCompat) {
    val context = fragment.requireContext()
    val prefs = SharedPreferencesUtils.getSharedPreferences(context)
    // Only services that are set up are listed; their settings rows below say what each needs.
    val providers = AiProvider.choices(prefs)
    if (providers.size == 1) {
      Toast.makeText(context, R.string.ai_provider_none_set_up, Toast.LENGTH_LONG).show()
      return
    }
    AlertDialog.Builder(context)
      .setTitle(R.string.title_pref_ai_provider)
      .setSingleChoiceItems(
        providers.map { context.getString(it.label) }.toTypedArray(),
        providers.indexOf(AiProvider.active(prefs)),
      ) { dialog, which ->
        dialog.dismiss()
        AiProvider.setActive(prefs, providers[which])
        refresh(fragment)
      }
      .setNegativeButton(android.R.string.cancel, null)
      .show()
  }
}
