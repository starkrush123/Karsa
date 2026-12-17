package com.google.android.accessibility.talkback.handwriting

import android.os.Bundle
import android.os.Vibrator
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.preference.Preference
import com.google.android.accessibility.talkback.R
import com.google.android.accessibility.talkback.preference.base.TalkbackBaseFragment
import com.google.android.accessibility.utils.SharedPreferencesUtils

class HandwritingFragment : TalkbackBaseFragment(R.xml.handwriting_preferences) {
  private var haptics: HandwritingHaptics? = null

  public override fun getTitle(): CharSequence = getText(R.string.title_pref_handwriting_keyboard)

  override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
    super.onCreatePreferences(savedInstanceState, rootKey)
    val context = requireContext()
    findPreference<Preference>("hw_start")?.setOnPreferenceClickListener {
      SharedPreferencesUtils.getSharedPreferences(context).edit().putBoolean("hw_pending", true).apply()
      Toast.makeText(context, R.string.hw_scheduled, Toast.LENGTH_SHORT).show()
      true
    }
    if (context.getSystemService(Vibrator::class.java)?.hasVibrator() != true) {
      findPreference<Preference>("hw_vibrations")?.isVisible = false
      return
    }
    findPreference<Preference>("hw_preview")?.setOnPreferenceClickListener {
      val player = haptics ?: HandwritingHaptics(context.applicationContext).also { haptics = it }
      AlertDialog.Builder(context)
        .setTitle(R.string.hw_preview)
        .setSingleChoiceItems(R.array.hw_patterns, -1) { _, index ->
          player.play(Cue.entries[index], preview = true)
        }
        .setPositiveButton(android.R.string.ok, null)
        .show()
      true
    }
  }

  override fun onDestroy() {
    haptics?.close()
    super.onDestroy()
  }
}
