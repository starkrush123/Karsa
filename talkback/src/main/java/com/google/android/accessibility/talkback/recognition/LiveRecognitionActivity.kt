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

package com.google.android.accessibility.talkback.recognition

import android.Manifest
import android.app.AlertDialog
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.text.InputFilter
import android.text.InputType
import android.view.View
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.view.PreviewView
import androidx.core.content.edit
import com.google.android.accessibility.talkback.BuildConfig
import com.google.android.accessibility.talkback.R
import com.google.android.accessibility.talkback.TalkBackService
import com.google.android.accessibility.talkback.actor.gemini.AiService
import com.google.android.accessibility.talkback.actor.gemini.AiUse
import com.google.android.accessibility.talkback.actor.gemini.GeminiApiKey
import com.google.android.accessibility.talkback.actor.gemini.GeminiConfiguration
import com.google.android.accessibility.talkback.dictation.KarsaDictation
import com.google.android.accessibility.utils.SharedPreferencesUtils
import com.google.android.accessibility.utils.output.SpeechController

/**
 * The Live recognition screen. Delegates recognition to [LiveRecognitionEngine]. When started with
 * [EXTRA_SETUP_ONLY], it only requests the one-time camera permission or AI consent required for
 * headless mode and finishes immediately afterward.
 */
class LiveRecognitionActivity : ComponentActivity() {
  private val switches = mutableMapOf<RecognitionMode, CheckBox>()
  private val prefs by lazy { SharedPreferencesUtils.getSharedPreferences(this) }
  private lateinit var engine: LiveRecognitionEngine
  private lateinit var previewView: PreviewView
  private lateinit var status: TextView
  private lateinit var askPanel: LinearLayout
  private lateinit var questionField: EditText
  private lateinit var dictateButton: Button
  private var torchBox: CheckBox? = null
  private var dictating = false
  private var resumed = false
  private var dialogOpen = false
  private var setupOnly = false
  private var pendingPermission: RecognitionMode? = null
  private var pendingMicrophone: Set<RecognitionMode>? = null
  private var restoreModes: Set<RecognitionMode>? = null
  private var dictateOnResume = false
  private var initialMode: RecognitionMode? = null

  private val cameraPermission =
    registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
      val mode = pendingPermission
      pendingPermission = null
      if (granted && mode != null) {
        if (setupOnly) {
          if (resumed) runSetupOnly(mode) else initialMode = mode
        } else {
          if (resumed) toggle(mode) else initialMode = mode
        }
      } else {
        report(R.string.live_recognition_camera_permission)
        if (setupOnly) finish()
      }
    }

  private val microphonePermission =
    registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
      val modes = pendingMicrophone ?: return@registerForActivityResult
      pendingMicrophone = null
      if (resumed) {
        restore(modes, granted)
      } else {
        restoreModes = modes
        dictateOnResume = granted
      }
      if (!granted) report(R.string.live_recognition_microphone_permission)
    }

  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    title = getString(R.string.live_recognition_title)
    setupOnly = intent.getBooleanExtra(EXTRA_SETUP_ONLY, false)
    initialMode = if (savedInstanceState == null) parseMode(intent) else null
    if (setupOnly) {
      setContentView(View(this))
      return
    }
    engine =
      LiveRecognitionEngine(
        context = this,
        lifecycleOwner = this,
        surfaceProvider = { previewView.surfaceProvider },
        callbacks =
          object : LiveRecognitionEngine.Callbacks {
            override fun isRunningAllowed(): Boolean = resumed

            override fun isDictating(): Boolean = dictating

            override fun onStateChanged(enabled: Set<RecognitionMode>) {
              updateSwitches(enabled)
            }

            override fun onStatus(textRes: Int) {
              status.setText(textRes)
            }

            override fun onStatusText(text: String) {
              status.text = text
            }

            override fun onTorchChanged(available: Boolean, lit: Boolean) {
              torchBox?.let {
                it.isEnabled = available
                it.isChecked = lit
              }
            }

            override fun onActiveTransition(active: Boolean) {
              if (active) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
              else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            }
          },
      )

    val column =
      LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        val pad = (16 * resources.displayMetrics.density).toInt()
        setPadding(pad, pad, pad, pad)
      }
    column.addView(
      TextView(this).apply {
        text = getString(R.string.live_recognition_instructions)
        textSize = 18f
      }
    )
    previewView =
      PreviewView(this).apply {
        implementationMode = PreviewView.ImplementationMode.COMPATIBLE
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
      }
    column.addView(
      previewView,
      LinearLayout.LayoutParams(-1, (180 * resources.displayMetrics.density).toInt()),
    )
    status =
      TextView(this).apply {
        text = getString(R.string.live_recognition_camera_off)
        textSize = 20f
      }
    column.addView(status)
    RecognitionMode.entries.forEach { mode ->
      val button =
        CheckBox(this).apply {
          text = getString(mode.label)
          textSize = 20f
          setOnClickListener { toggle(mode) }
        }
      switches[mode] = button
      column.addView(button)
      if (mode == RecognitionMode.ASK) column.addView(createAskPanel())
    }
    val above =
      RadioButton(this).apply {
        id = View.generateViewId()
        setText(R.string.live_recognition_point_above)
      }
    val below =
      RadioButton(this).apply {
        id = View.generateViewId()
        setText(R.string.live_recognition_point_below)
      }
    val pointAbove = engine.isPointAbove()
    above.isChecked = pointAbove
    below.isChecked = !pointAbove
    column.addView(
      RadioGroup(this).apply {
        addView(above)
        addView(below)
        setOnCheckedChangeListener { _, checked -> engine.setPointAbove(checked == above.id) }
      }
    )
    if (packageManager.hasSystemFeature(PackageManager.FEATURE_CAMERA_FLASH)) {
      addTorchControls(column)
    }
    setContentView(
      ScrollView(this).apply {
        addView(column)
        fitsSystemWindows = true
      }
    )
  }

  private fun createAskPanel(): View {
    questionField =
      EditText(this).apply {
        setHint(R.string.ai_question_hint)
        setText(engine.currentQuestion())
        textSize = 20f
        importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
        imeOptions = EditorInfo.IME_ACTION_DONE
        filters =
          arrayOf(InputFilter.LengthFilter(GeminiConfiguration.imageQnaTypingSizeLimit(context)))
        setOnEditorActionListener { view, actionId, _ ->
          if (actionId != EditorInfo.IME_ACTION_DONE) return@setOnEditorActionListener false
          setQuestion(view.text.toString())
          true
        }
      }
    dictateButton =
      Button(this).apply {
        setText(R.string.live_recognition_ask_dictate)
        setOnClickListener { dictateQuestion() }
      }
    askPanel =
      LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        visibility = View.GONE
        addView(questionField)
        addView(
          Button(this@LiveRecognitionActivity).apply {
            setText(R.string.live_recognition_ask_set)
            setOnClickListener { setQuestion(questionField.text.toString()) }
          }
        )
        addView(dictateButton)
      }
    return askPanel
  }

  private fun addTorchControls(column: LinearLayout) {
    torchBox =
      CheckBox(this).apply {
        setText(R.string.live_recognition_torch)
        textSize = 20f
        isEnabled = false
        setOnClickListener { engine.toggleTorch() }
      }
    column.addView(torchBox)
    column.addView(
      CheckBox(this).apply {
        setText(R.string.title_pref_picture_framing_torch)
        textSize = 20f
        isChecked = prefs.getBoolean(LiveTorch.AUTO_PREF, false)
        setOnCheckedChangeListener { _, checked -> engine.onAutoTorchChanged(checked) }
      }
    )
  }

  override fun onNewIntent(intent: Intent) {
    super.onNewIntent(intent)
    setIntent(intent)
    if (setupOnly && !intent.getBooleanExtra(EXTRA_SETUP_ONLY, false)) {
      recreate()
      return
    }
    val mode = parseMode(intent) ?: return
    if (setupOnly) {
      if (resumed) runSetupOnly(mode) else initialMode = mode
      return
    }
    if (resumed) toggle(mode) else initialMode = mode
  }

  private fun parseMode(intent: Intent): RecognitionMode? =
    RecognitionMode.entries.find { it.name == intent.getStringExtra(EXTRA_MODE) }

  override fun onResume() {
    super.onResume()
    resumed = true
    LiveRecognition.attach(this)
    if (setupOnly) {
      val mode = initialMode
      initialMode = null
      if (mode != null) runSetupOnly(mode) else finish()
      return
    }
    initialMode?.let {
      initialMode = null
      toggle(it)
    }
    restoreModes?.let {
      restoreModes = null
      restore(it, dictateOnResume)
    }
  }

  private fun runSetupOnly(mode: RecognitionMode) {
    if (
      mode.usesCamera &&
        checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED
    ) {
      pendingPermission = mode
      cameraPermission.launch(Manifest.permission.CAMERA)
      return
    }
    if (mode.usesAi && !canUseAi(mode, setupFlow = true)) {
      return
    }
    LiveRecognition.detach(this)
    LiveRecognition.startHeadlessAfterSetup(applicationContext, mode)
    finish()
  }

  private fun restore(modes: Set<RecognitionMode>, dictate: Boolean) {
    engine.restore(modes)
    if (dictate && engine.isEnabled(RecognitionMode.ASK)) dictateQuestion()
  }

  override fun onPause() {
    resumed = false
    if (!setupOnly) {
      if (dictating) KarsaDictation.cancelListen()
      dictating = false
      updateDictateButton()
      engine.stopRecognition()
    }
    LiveRecognition.detach(this)
    super.onPause()
  }

  override fun onDestroy() {
    if (!setupOnly && ::engine.isInitialized) {
      engine.close()
    }
    super.onDestroy()
  }

  internal fun canUseRotor(): Boolean =
    !setupOnly && resumed && !dialogOpen && pendingPermission == null && pendingMicrophone == null

  internal fun isEnabled(mode: RecognitionMode): Boolean =
    ::engine.isInitialized && engine.isEnabled(mode)

  internal fun toggle(mode: RecognitionMode) {
    if (!canUseRotor()) {
      if (::engine.isInitialized) updateSwitches(engine.enabledModes())
      return
    }
    if (engine.isEnabled(mode)) {
      engine.toggle(mode)
      return
    }
    if (
      mode.usesCamera &&
        checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED
    ) {
      pendingPermission = mode
      updateSwitches(engine.enabledModes())
      cameraPermission.launch(Manifest.permission.CAMERA)
      return
    }
    if (mode.usesAi && !canUseAi(mode, setupFlow = false)) {
      updateSwitches(engine.enabledModes())
      return
    }
    engine.toggle(mode)
  }

  private fun canUseAi(mode: RecognitionMode, setupFlow: Boolean): Boolean {
    val backend = AiBackend.of(this, prefs)
    if (backend == AiBackend.NONE) {
      report(R.string.ai_service_not_set_up)
      if (setupFlow) finish()
      return false
    }
    if (
      backend == AiBackend.GEMINI &&
        GeminiApiKey.effectiveKey(prefs, BuildConfig.GEMINI_API_KEY).isBlank()
    ) {
      report(R.string.gemini_model_needs_key)
      if (setupFlow) finish()
      return false
    }
    if (backend == AiBackend.ON_DEVICE) return true
    val host = if (backend == AiBackend.SERVICE) AiService.host(prefs, AiUse.DESCRIPTIONS) else null
    val consent =
      if (host == null) LiveRecognition.CLOUD_CONSENT_PREF
      else LiveRecognition.SERVICE_CONSENT_PREF + host
    if (prefs.getBoolean(consent, false)) return true
    dialogOpen = true
    var accepted = false
    AlertDialog.Builder(this)
      .setTitle(
        if (host == null) getString(R.string.live_recognition_cloud_title)
        else getString(R.string.live_recognition_service_title, host)
      )
      .setMessage(
        if (host == null) getString(R.string.live_recognition_cloud_message)
        else getString(R.string.live_recognition_service_message, host)
      )
      .setNegativeButton(android.R.string.cancel, null)
      .setPositiveButton(R.string.live_recognition_send) { _, _ ->
        accepted = true
        prefs.edit { putBoolean(consent, true) }
        dialogOpen = false
        if (setupFlow) {
          if (resumed) runSetupOnly(mode) else initialMode = mode
        } else if (resumed) {
          toggle(mode)
        }
      }
      .setOnDismissListener {
        dialogOpen = false
        if (setupFlow && !accepted) finish()
      }
      .show()
    return false
  }

  private fun updateSwitches(enabled: Set<RecognitionMode>) {
    switches.forEach { (mode, view) -> view.isChecked = mode in enabled }
    if (::askPanel.isInitialized) {
      askPanel.visibility = if (RecognitionMode.ASK in enabled) View.VISIBLE else View.GONE
    }
  }

  private fun setQuestion(text: String) {
    val value = engine.setQuestion(text)
    if (questionField.text.toString() != value) questionField.setText(value)
    speak(engine.questionState(), true)
  }

  private fun dictateQuestion() {
    if (dictating && KarsaDictation.isListening) {
      KarsaDictation.stop()
      return
    }
    if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
      if (!canUseRotor()) return
      pendingMicrophone = engine.enabledModes()
      microphonePermission.launch(Manifest.permission.RECORD_AUDIO)
      return
    }
    TalkBackService.getInstance()
      ?.speechController
      ?.stopUtteranceGroup(SpeechController.UTTERANCE_GROUP_LIVE_RECOGNITION)
    dictating = true
    val started =
      KarsaDictation.listen { text ->
        dictating = false
        if (isDestroyed) return@listen
        updateDictateButton()
        val value = text?.trim().orEmpty()
        if (value.isNotEmpty()) setQuestion(value)
      }
    if (!started) dictating = false
    updateDictateButton()
  }

  private fun updateDictateButton() {
    if (!::dictateButton.isInitialized) return
    dictateButton.setText(
      if (dictating) R.string.live_recognition_ask_stop else R.string.live_recognition_ask_dictate
    )
  }

  internal fun stopAndFinish() {
    if (::engine.isInitialized) engine.stopRecognition()
    finish()
  }

  internal fun skipResult() {
    if (::engine.isInitialized) engine.skipResult()
  }

  private fun report(message: Int) = report(getString(message))

  private fun report(message: String) {
    if (::status.isInitialized) status.text = message
    speak(message, true)
  }

  private fun speak(text: String, interrupt: Boolean) = LiveRecognition.speak(text, interrupt)

  companion object {
    const val EXTRA_MODE = "recognition_mode"
    const val EXTRA_SETUP_ONLY = "setup_only"
  }
}
