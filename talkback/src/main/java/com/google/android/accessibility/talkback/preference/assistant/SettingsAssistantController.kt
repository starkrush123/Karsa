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

import android.app.Dialog
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.widget.Button
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.widget.ImageViewCompat
import androidx.preference.PreferenceFragmentCompat
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.accessibility.talkback.R
import com.google.android.accessibility.talkback.actor.DimScreenActor
import com.google.android.accessibility.talkback.actor.gemini.AiTextRequests
import com.google.android.accessibility.talkback.actor.gemini.AiUse
import com.google.android.accessibility.talkback.preference.PreferencesActivityUtils
import com.google.android.accessibility.talkback.preference.TalkBackPreferencesActivity.TalkBackSubSettings
import com.google.android.accessibility.talkback.preference.search.SettingsSearch
import com.google.android.accessibility.talkback.utils.ClipboardUtils
import com.google.android.accessibility.talkback.utils.SpeechRecognizerPerformer
import com.google.android.accessibility.utils.FormFactorUtils
import com.google.android.accessibility.utils.SharedPreferencesUtils
import com.google.android.accessibility.utils.preference.BasePreferencesActivity.FRAGMENT_ARGS
import com.google.android.accessibility.utils.preference.BasePreferencesActivity.FRAGMENT_NAME
import com.google.android.accessibility.utils.widget.KeyboardSafeEditText
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.libraries.accessibility.utils.log.LogUtils
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.atomic.AtomicLong

/**
 * Coordinates the Karsa Assistant bottom sheet (or voice-only dialog on Wear OS), local zero-token
 * retrieval, one-retry lookup, autonomous settings changes, undo, and session history.
 */
internal class SettingsAssistantController(
  private val fragment: PreferenceFragmentCompat,
  private val onSettingsChanged: () -> Unit = {},
) {
  private val mainHandler = Handler(Looper.getMainLooper())
  private val worker = Executors.newSingleThreadExecutor()
  private val messages = mutableListOf<AssistantMessage>()
  private val nextId = AtomicLong(1L)
  private var generation = 0L
  private var isLoading = false
  private var isListening = false
  private var aiRequests: AiTextRequests? = null
  private var speechPerformer: SpeechRecognizerPerformer? = null
  private var dialog: Dialog? = null
  @Volatile private var cachedCatalog: List<SettingDescriptor>? = null
  @Volatile private var cachedGuide: List<GuideSection>? = null

  // Phone UI references (valid while dialog is showing).
  private var recyclerView: RecyclerView? = null
  private var emptyView: TextView? = null
  private var statusRow: LinearLayout? = null
  private var statusText: TextView? = null
  private var inputField: KeyboardSafeEditText? = null
  private var micButton: ImageButton? = null
  private var sendButton: ImageButton? = null
  private var adapter: MessagesAdapter? = null

  // Wear voice-only UI references.
  private var wearAnswerView: TextView? = null
  private var wearChangedView: TextView? = null
  private var wearUndoButton: Button? = null
  private var wearOpenButton: Button? = null
  private var wearRetryButton: Button? = null
  private var wearProgress: ProgressBar? = null
  private var wearMicButton: ImageButton? = null

  fun isAiAvailable(): Boolean {
    val context = fragment.context ?: return false
    return AiTextRequests.isSetUp(context, AiUse.SETTINGS_ASSISTANT)
  }

  /** Opens the assistant UI and optionally submits [initialQuery] right away. */
  fun open(initialQuery: String = "") {
    if (!fragment.isAdded || !isAiAvailable()) return
    val activity = fragment.activity ?: return
    if (activity.isFinishing || activity.isDestroyed) return
    val context = fragment.requireContext()
    if (dialog?.isShowing != true) {
      val created =
        if (FormFactorUtils.isAndroidWear()) buildWearDialog(context) else buildPhoneSheet(context)
      try {
        created.show()
        dialog = created
      } catch (e: RuntimeException) {
        LogUtils.w(TAG, "Cannot show assistant dialog: %s", e)
        clearViewRefs()
        return
      }
    }
    refreshUi()
    val trimmed = initialQuery.trim()
    if (trimmed.isNotEmpty()) {
      submit(trimmed)
    }
  }

  fun dismiss() {
    stopListening()
    dialog?.dismiss()
    dialog = null
    clearViewRefs()
  }

  /** Clears temporary view references when the fragment view is destroyed, keeping chat history. */
  fun onDestroyView() {
    stopListening()
    dialog?.dismiss()
    dialog = null
    clearViewRefs()
  }

  /** Destroys requests, speech performer, and session history when leaving Settings. */
  fun destroy() {
    generation++
    isLoading = false
    stopListening()
    speechPerformer?.reset()
    speechPerformer = null
    aiRequests?.cancel()
    aiRequests = null
    dialog?.dismiss()
    dialog = null
    clearViewRefs()
    messages.clear()
    cachedCatalog = null
    cachedGuide = null
    worker.shutdownNow()
  }

  private fun clearViewRefs() {
    recyclerView = null
    emptyView = null
    statusRow = null
    statusText = null
    inputField = null
    micButton = null
    sendButton = null
    adapter = null
    wearAnswerView = null
    wearChangedView = null
    wearUndoButton = null
    wearOpenButton = null
    wearRetryButton = null
    wearProgress = null
    wearMicButton = null
  }

  private fun buildPhoneSheet(context: Context): BottomSheetDialog {
    val dim =
      DimScreenActor.isDimScreenEnabled(context, SharedPreferencesUtils.getSharedPreferences(context))
    val themeId = if (dim) R.style.BlackBottomSheetTheme else R.style.ModalBottomSheetTheme
    val sheet = BottomSheetDialog(context, themeId)
    sheet.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
    sheet.setOnDismissListener {
      stopListening()
      clearViewRefs()
    }

    val dp = context.resources.displayMetrics.density
    val pad = (16 * dp).toInt()
    val smallPad = (8 * dp).toInt()
    val minTarget = (48 * dp).toInt()

    val root =
      LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(pad, smallPad, pad, pad)
        layoutParams =
          ViewGroup.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT,
          )
      }

    // Header row: title, New chat, Close.
    val header =
      LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
      }
    header.addView(
      TextView(context).apply {
        text = context.getString(R.string.settings_assistant_title)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f)
        setTypeface(typeface, Typeface.BOLD)
        setTextColor(resolveColor(context, android.R.attr.textColorPrimary))
      },
      LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f),
    )
    val newChatBtn =
      Button(context, null, android.R.attr.borderlessButtonStyle).apply {
        text = context.getString(R.string.settings_assistant_new_chat)
        minHeight = minTarget
        setOnClickListener { startNewChat() }
      }
    header.addView(
      newChatBtn,
      LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.WRAP_CONTENT,
        ViewGroup.LayoutParams.WRAP_CONTENT,
      ),
    )
    val closeBtn =
      ImageButton(context).apply {
        setImageResource(android.R.drawable.ic_menu_close_clear_cancel)
        contentDescription = context.getString(R.string.settings_assistant_close)
        setSelectableBg(context)
        ImageViewCompat.setImageTintList(
          this,
          ColorStateList.valueOf(resolveColor(context, android.R.attr.textColorSecondary)),
        )
        minimumWidth = minTarget
        minimumHeight = minTarget
        setOnClickListener { sheet.dismiss() }
      }
    header.addView(closeBtn, LinearLayout.LayoutParams(minTarget, minTarget))
    root.addView(
      header,
      LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT,
        ViewGroup.LayoutParams.WRAP_CONTENT,
      ),
    )

    // Empty state shown before any turns exist.
    val empty =
      TextView(context).apply {
        text = context.getString(R.string.settings_assistant_empty)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
        setTextColor(resolveColor(context, android.R.attr.textColorSecondary))
        setPadding(0, pad, 0, pad)
      }
    emptyView = empty
    root.addView(empty)

    val list =
      RecyclerView(context).apply {
        layoutManager = LinearLayoutManager(context).apply { stackFromEnd = true }
        adapter = MessagesAdapter(context).also { this@SettingsAssistantController.adapter = it }
      }
    recyclerView = list
    val listMaxHeight = (context.resources.displayMetrics.heightPixels * 0.48f).toInt()
    root.addView(
      list,
      LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f).apply {
        topMargin = smallPad
        bottomMargin = smallPad
      },
    )
    list.minimumHeight = (160 * dp).toInt()
    root.layoutParams =
      ViewGroup.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT,
        minOf((context.resources.displayMetrics.heightPixels * 0.78f).toInt(), listMaxHeight + (220 * dp).toInt()),
      )

    // Status row shown while thinking or listening.
    val statusContainer =
      LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        visibility = View.GONE
        setPadding(0, smallPad / 2, 0, smallPad / 2)
      }
    statusContainer.addView(
      ProgressBar(context, null, android.R.attr.progressBarStyleSmall),
      LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.WRAP_CONTENT,
        ViewGroup.LayoutParams.WRAP_CONTENT,
      ).apply { marginEnd = smallPad },
    )
    val sText =
      TextView(context).apply {
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
        setTextColor(resolveColor(context, android.R.attr.textColorSecondary))
      }
    statusText = sText
    statusContainer.addView(sText)
    statusRow = statusContainer
    root.addView(statusContainer)

    // Input row: text field, mic button, send button.
    val inputRow =
      LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(0, smallPad / 2, 0, 0)
      }
    val field =
      KeyboardSafeEditText(context).apply {
        hint = context.getString(R.string.settings_assistant_input_hint)
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
        imeOptions = EditorInfo.IME_ACTION_SEND or EditorInfo.IME_FLAG_NO_EXTRACT_UI
        maxLines = 3
        minHeight = minTarget
        setOnEditorActionListener { _, actionId, _ ->
          if (actionId == EditorInfo.IME_ACTION_SEND || actionId == EditorInfo.IME_ACTION_DONE) {
            sendFromInput()
            true
          } else {
            false
          }
        }
      }
    inputField = field
    inputRow.addView(field, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))

    val mic =
      ImageButton(context).apply {
        setImageResource(R.drawable.ic_mic)
        contentDescription = context.getString(R.string.settings_assistant_mic)
        setSelectableBg(context)
        ImageViewCompat.setImageTintList(
          this,
          ColorStateList.valueOf(resolveColor(context, android.R.attr.textColorPrimary)),
        )
        minimumWidth = minTarget
        minimumHeight = minTarget
        setOnClickListener { toggleVoiceInput() }
      }
    micButton = mic
    inputRow.addView(mic, LinearLayout.LayoutParams(minTarget, minTarget))

    val send =
      ImageButton(context).apply {
        setImageResource(R.drawable.ic_send)
        contentDescription = context.getString(R.string.settings_assistant_send)
        setSelectableBg(context)
        ImageViewCompat.setImageTintList(
          this,
          ColorStateList.valueOf(resolveColor(context, android.R.attr.colorPrimary)),
        )
        minimumWidth = minTarget
        minimumHeight = minTarget
        setOnClickListener { sendFromInput() }
      }
    sendButton = send
    inputRow.addView(send, LinearLayout.LayoutParams(minTarget, minTarget))
    root.addView(
      inputRow,
      LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT,
        ViewGroup.LayoutParams.WRAP_CONTENT,
      ),
    )

    sheet.setContentView(root)
    val behavior = sheet.behavior
    behavior.skipCollapsed = true
    behavior.state = BottomSheetBehavior.STATE_EXPANDED
    return sheet
  }

  /** Builds a voice-only popup for Wear OS with no text input field. */
  private fun buildWearDialog(context: Context): Dialog {
    val popup = Dialog(context, android.R.style.Theme_DeviceDefault_Dialog_NoActionBar_MinWidth)
    popup.setOnDismissListener {
      stopListening()
      clearViewRefs()
    }
    val dp = context.resources.displayMetrics.density
    val pad = (14 * dp).toInt()
    val minTarget = (48 * dp).toInt()

    val column =
      LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER_HORIZONTAL
        setPadding(pad, pad, pad, pad)
      }

    column.addView(
      TextView(context).apply {
        text = context.getString(R.string.settings_assistant_title)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
        setTypeface(typeface, Typeface.BOLD)
        gravity = Gravity.CENTER
      }
    )

    val progress =
      ProgressBar(context, null, android.R.attr.progressBarStyleSmall).apply {
        visibility = View.GONE
      }
    wearProgress = progress
    column.addView(progress)

    val answer =
      TextView(context).apply {
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
        gravity = Gravity.CENTER
        setPadding(0, (8 * dp).toInt(), 0, (4 * dp).toInt())
      }
    wearAnswerView = answer
    column.addView(answer)

    val changed =
      TextView(context).apply {
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
        gravity = Gravity.CENTER
        visibility = View.GONE
        setPadding(0, (2 * dp).toInt(), 0, (4 * dp).toInt())
      }
    wearChangedView = changed
    column.addView(changed)

    val undoBtn =
      Button(context).apply {
        text = context.getString(R.string.settings_assistant_undo)
        minHeight = minTarget
        visibility = View.GONE
      }
    wearUndoButton = undoBtn
    column.addView(undoBtn)

    val openBtn =
      Button(context).apply {
        text = context.getString(R.string.settings_assistant_open_setting)
        minHeight = minTarget
        visibility = View.GONE
      }
    wearOpenButton = openBtn
    column.addView(openBtn)

    val retryBtn =
      Button(context).apply {
        text = context.getString(R.string.settings_assistant_retry)
        minHeight = minTarget
        visibility = View.GONE
      }
    wearRetryButton = retryBtn
    column.addView(retryBtn)

    val mic =
      ImageButton(context).apply {
        setImageResource(R.drawable.ic_mic)
        contentDescription = context.getString(R.string.settings_assistant_mic)
        setSelectableBg(context)
        minimumWidth = (56 * dp).toInt()
        minimumHeight = (56 * dp).toInt()
        setOnClickListener { toggleVoiceInput() }
      }
    wearMicButton = mic
    column.addView(
      mic,
      LinearLayout.LayoutParams((56 * dp).toInt(), (56 * dp).toInt()).apply {
        topMargin = (6 * dp).toInt()
        bottomMargin = (6 * dp).toInt()
      },
    )

    val actions =
      LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER
      }
    actions.addView(
      Button(context, null, android.R.attr.borderlessButtonStyle).apply {
        text = context.getString(R.string.settings_assistant_new_chat)
        minHeight = minTarget
        setOnClickListener { startNewChat() }
      }
    )
    actions.addView(
      Button(context, null, android.R.attr.borderlessButtonStyle).apply {
        text = context.getString(R.string.settings_assistant_close)
        minHeight = minTarget
        setOnClickListener { popup.dismiss() }
      }
    )
    column.addView(actions)

    popup.setContentView(ScrollView(context).apply { addView(column) })
    return popup
  }

  private fun sendFromInput() {
    val text = inputField?.text?.toString()?.trim().orEmpty()
    if (text.isEmpty() || isLoading) return
    inputField?.setText("")
    submit(text)
  }

  private fun startNewChat() {
    generation++
    isLoading = false
    stopListening()
    aiRequests?.cancel()
    messages.clear()
    refreshUi()
    announce(fragment.context?.getString(R.string.settings_assistant_cleared))
  }

  private fun submit(query: String) {
    val context = fragment.context ?: return
    val trimmed = query.trim()
    if (trimmed.isEmpty()) return
    if (!isAiAvailable()) {
      announce(context.getString(R.string.settings_assistant_not_ready))
      return
    }
    stopListening()
    aiRequests?.cancel()
    val requestGen = ++generation
    val historyBefore = messages.toList()
    messages += AssistantMessage(id = nextId.getAndIncrement(), isUser = true, text = trimmed)
    isLoading = true
    refreshUi()

    runInWorker(requestGen, trimmed) {
      val catalog = cachedCatalog ?: SettingsAssistantRetriever.buildCatalog(context).also { cachedCatalog = it }
      val guide = cachedGuide ?: SettingsAssistantRetriever.loadGuideSections(context).also { cachedGuide = it }
      val matchedSettings = SettingsAssistantRetriever.retrieveSettings(catalog, trimmed)
      val matchedGuide = SettingsAssistantRetriever.retrieveGuide(guide, trimmed)
      val prompt =
        SettingsAssistantRetriever.buildPrompt(
          context = context,
          query = trimmed,
          catalog = catalog,
          matchedSettings = matchedSettings,
          matchedGuide = matchedGuide,
          history = historyBefore,
          allowLookup = true,
        )
      mainHandler.post {
        if (requestGen != generation || !fragment.isAdded) return@post
        sendPrompt(requestGen, trimmed, catalog, guide, prompt, allowRetry = true)
      }
    }
  }

  private fun runInWorker(requestGen: Long, query: String, task: () -> Unit) {
    if (worker.isShutdown) {
      showWorkerFailure(query)
      return
    }
    try {
      worker.execute {
        try {
          task()
        } catch (_: InterruptedException) {
          Thread.currentThread().interrupt()
        } catch (t: Throwable) {
          LogUtils.e(TAG, t, "Assistant worker failed")
          mainHandler.post {
            if (requestGen == generation && fragment.isAdded) {
              showWorkerFailure(query)
            }
          }
        }
      }
    } catch (_: RejectedExecutionException) {
      showWorkerFailure(query)
    }
  }

  private fun showWorkerFailure(query: String) {
    val context = fragment.context ?: return
    isLoading = false
    val errText = context.getString(R.string.settings_assistant_no_match_error)
    messages +=
      AssistantMessage(
        id = nextId.getAndIncrement(),
        isUser = false,
        text = errText,
        isError = true,
        retryQuery = query,
      )
    refreshUi()
    announce(errText)
  }

  private fun sendPrompt(
    requestGen: Long,
    query: String,
    catalog: List<SettingDescriptor>,
    guide: List<GuideSection>,
    prompt: String,
    allowRetry: Boolean,
  ) {
    val context = fragment.context ?: return
    val requests =
      aiRequests
        ?: AiTextRequests(
          context = context,
          retryWhenBusy = true,
          use = AiUse.SETTINGS_ASSISTANT,
          announce = { message -> announce(message) },
        ).also { aiRequests = it }

    requests.ask(prompt, json = true) { raw, failure ->
      if (requestGen != generation || !fragment.isAdded) return@ask
      if (raw == null) {
        if (failure == null) return@ask
        isLoading = false
        val errText = failure.userMessage(context).ifBlank {
          context.getString(R.string.settings_assistant_no_match_error)
        }
        messages +=
          AssistantMessage(
            id = nextId.getAndIncrement(),
            isUser = false,
            text = errText,
            isError = true,
            retryQuery = query,
          )
        refreshUi()
        announce(errText)
        return@ask
      }

      val parsed = SettingsAssistantParser.parse(raw)
      if (allowRetry && parsed.lookupTerms.isNotEmpty() && parsed.changes.isEmpty() && parsed.menuOps.isEmpty()) {
        val combined = "$query ${parsed.lookupTerms.joinToString(" ")}"
        val historyBefore = messages.dropLast(1)
        runInWorker(requestGen, query) {
          val retrySettings = SettingsAssistantRetriever.retrieveSettings(catalog, combined)
          val retryGuide = SettingsAssistantRetriever.retrieveGuide(guide, combined)
          val retryPrompt =
            SettingsAssistantRetriever.buildPrompt(
              context = context,
              query = query,
              catalog = catalog,
              matchedSettings = retrySettings,
              matchedGuide = retryGuide,
              history = historyBefore,
              allowLookup = false,
              menuQuery = combined,
            )
          mainHandler.post {
            if (requestGen != generation || !fragment.isAdded) return@post
            sendPrompt(requestGen, query, catalog, guide, retryPrompt, allowRetry = false)
          }
        }
        return@ask
      }

      val applyResult = SettingsAssistantApplier.apply(context, parsed, catalog)
      if (applyResult.applied.isNotEmpty()) {
        // Refresh cached catalog next time so current values stay accurate.
        cachedCatalog = null
        onSettingsChanged()
      }
      val replyText =
        parsed.reply.ifBlank {
          if (applyResult.applied.isNotEmpty()) {
            val summary = applyResult.applied.joinToString(", ") { "${it.title}: ${it.displayValue}" }
            context.getString(R.string.settings_assistant_changed_label, summary)
          } else {
            context.getString(R.string.settings_assistant_no_match_error)
          }
        }

      isLoading = false
      messages +=
        AssistantMessage(
          id = nextId.getAndIncrement(),
          isUser = false,
          text = replyText,
          changes = applyResult.applied,
          undoSnapshot = applyResult.undoSnapshot,
          openDescriptor = applyResult.openDescriptor,
        )
      refreshUi()
      val announceText =
        if (applyResult.applied.isNotEmpty()) {
          val changedSummary =
            applyResult.applied.joinToString(", ") { "${it.title}: ${it.displayValue}" }
          "$replyText. ${context.getString(R.string.settings_assistant_changed_label, changedSummary)}"
        } else {
          replyText
        }
      announce(announceText)
    }
  }

  private fun undoMessage(messageId: Long) {
    val context = fragment.context ?: return
    val idx = messages.indexOfFirst { it.id == messageId }
    if (idx < 0) return
    val msg = messages[idx]
    val snapshot = msg.undoSnapshot ?: return
    if (msg.undone) return
    SettingsAssistantApplier.undo(context, snapshot)
    cachedCatalog = null
    onSettingsChanged()
    messages[idx] = msg.copy(undone = true)
    refreshUi()
    announce(context.getString(R.string.settings_assistant_undone_announcement))
  }

  private fun openDescriptor(descriptor: SettingDescriptor) {
    val context = fragment.context ?: return
    if (!fragment.isAdded) return
    if (descriptor.intentAction != null) {
      try {
        fragment.startActivity(Intent(descriptor.intentAction))
        dismiss()
      } catch (_: ActivityNotFoundException) {
        announce(context.getString(R.string.settings_assistant_open_failed))
      }
      return
    }
    val args = Bundle(descriptor.args)
    if (!descriptor.isVirtual) {
      args.putString(SettingsSearch.ARG_FOUND_KEY, descriptor.key)
    }
    try {
      fragment.startActivity(
        Intent(context, TalkBackSubSettings::class.java)
          .putExtra(FRAGMENT_NAME, descriptor.screen)
          .putExtra(FRAGMENT_ARGS, args)
      )
      dismiss()
    } catch (_: ActivityNotFoundException) {
      announce(context.getString(R.string.settings_assistant_open_failed))
    }
  }

  private fun toggleVoiceInput() {
    val context = fragment.context ?: return
    if (isListening) {
      stopListening()
      return
    }
    val performer =
      speechPerformer
        ?: SpeechRecognizerPerformer(context.applicationContext, VOICE_MAX_MS, false).also { p ->
          p.setListener(
            object : SpeechRecognizerPerformer.SpeechRecognizerRequester {
              override fun onResult(command: String, isPartialResult: Boolean): Boolean {
                if (isPartialResult) return false
                val text = command.trim()
                mainHandler.post {
                  isListening = false
                  refreshUi()
                  if (text.isNotEmpty() && fragment.isAdded) {
                    submit(text)
                  }
                }
                return true
              }

              override fun onFeedbackEvent(eventId: Int) {
                mainHandler.post {
                  val currentContext = fragment.context
                  when (eventId) {
                    SpeechRecognizerPerformer.SpeechRecognizerRequester.EVENT_START_LISTENING -> {
                      isListening = true
                      refreshUi()
                    }
                    SpeechRecognizerPerformer.SpeechRecognizerRequester.EVENT_STOP_LISTENING -> {
                      isListening = false
                      refreshUi()
                    }
                    SpeechRecognizerPerformer.SpeechRecognizerRequester.EVENT_MIC_PERMISSION_NOT_GRANTED -> {
                      isListening = false
                      refreshUi()
                      announce(currentContext?.getString(R.string.settings_assistant_mic_permission_needed))
                    }
                    SpeechRecognizerPerformer.SpeechRecognizerRequester.EVENT_PLATFORM_NOT_SUPPORT,
                    SpeechRecognizerPerformer.SpeechRecognizerRequester.EVENT_FEATURE_UNAVAILABLE -> {
                      isListening = false
                      refreshUi()
                      announce(currentContext?.getString(R.string.settings_assistant_voice_unavailable))
                    }
                  }
                }
              }

              override fun onError(error: Int) {
                mainHandler.post {
                  isListening = false
                  refreshUi()
                  announce(fragment.context?.getString(R.string.settings_assistant_voice_error))
                }
              }
            }
          )
          speechPerformer = p
        }
    try {
      performer.doListening()
    } catch (e: RuntimeException) {
      LogUtils.w(TAG, "Voice input failed to start: %s", e)
      isListening = false
      refreshUi()
    }
  }

  private fun stopListening() {
    if (isListening) {
      speechPerformer?.stopListening()
      isListening = false
    }
  }

  private fun refreshUi() {
    val context = fragment.context ?: return
    if (FormFactorUtils.isAndroidWear()) {
      refreshWearUi(context)
      return
    }
    emptyView?.visibility = if (messages.isEmpty()) View.VISIBLE else View.GONE
    recyclerView?.visibility = if (messages.isEmpty()) View.GONE else View.VISIBLE
    adapter?.submit(messages.toList())
    if (messages.isNotEmpty()) {
      recyclerView?.scrollToPosition(messages.size - 1)
    }
    val showStatus = isLoading || isListening
    statusRow?.visibility = if (showStatus) View.VISIBLE else View.GONE
    statusText?.text =
      when {
        isListening -> context.getString(R.string.settings_assistant_listening)
        isLoading -> context.getString(R.string.settings_assistant_loading)
        else -> ""
      }
    micButton?.contentDescription =
      context.getString(
        if (isListening) R.string.settings_assistant_mic_stop else R.string.settings_assistant_mic
      )
    sendButton?.isEnabled = !isLoading
    sendButton?.alpha = if (isLoading) 0.45f else 1f
  }

  private fun refreshWearUi(context: Context) {
    wearProgress?.visibility = if (isLoading || isListening) View.VISIBLE else View.GONE
    val latestAssistant = messages.lastOrNull { !it.isUser }
    wearAnswerView?.text =
      when {
        isListening -> context.getString(R.string.settings_assistant_listening)
        isLoading -> context.getString(R.string.settings_assistant_loading)
        latestAssistant != null -> latestAssistant.text
        else -> context.getString(R.string.settings_assistant_voice_empty)
      }
    if (latestAssistant != null && latestAssistant.changes.isNotEmpty()) {
      val summary = latestAssistant.changes.joinToString(", ") { "${it.title}: ${it.displayValue}" }
      wearChangedView?.text = context.getString(R.string.settings_assistant_changed_label, summary)
      wearChangedView?.visibility = View.VISIBLE
    } else {
      wearChangedView?.visibility = View.GONE
    }
    wearUndoButton?.apply {
      val hasUndo = latestAssistant?.undoSnapshot != null
      visibility = if (hasUndo) View.VISIBLE else View.GONE
      isEnabled = hasUndo && latestAssistant?.undone == false
      text =
        context.getString(
          if (latestAssistant?.undone == true) R.string.settings_assistant_undone
          else R.string.settings_assistant_undo
        )
      setOnClickListener { latestAssistant?.let { undoMessage(it.id) } }
    }
    wearOpenButton?.apply {
      val target = latestAssistant?.openDescriptor
      visibility = if (target != null) View.VISIBLE else View.GONE
      setOnClickListener { target?.let { openDescriptor(it) } }
    }
    wearRetryButton?.apply {
      val retry = latestAssistant?.takeIf { it.isError }?.retryQuery
      visibility = if (retry != null) View.VISIBLE else View.GONE
      setOnClickListener { retry?.let { submit(it) } }
    }
    wearMicButton?.contentDescription =
      context.getString(
        if (isListening) R.string.settings_assistant_mic_stop else R.string.settings_assistant_mic
      )
  }

  private fun announce(text: String?) {
    val context = fragment.context ?: return
    if (!text.isNullOrBlank()) {
      PreferencesActivityUtils.announceText(text, context)
    }
  }

  private inner class MessagesAdapter(private val context: Context) :
    RecyclerView.Adapter<MessagesAdapter.Holder>() {
    private var items: List<AssistantMessage> = emptyList()

    fun submit(updated: List<AssistantMessage>) {
      items = updated
      notifyDataSetChanged()
    }

    override fun getItemCount(): Int = items.size

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
      val dp = context.resources.displayMetrics.density
      val pad = (12 * dp).toInt()
      val minTarget = (48 * dp).toInt()
      val card =
        LinearLayout(context).apply {
          orientation = LinearLayout.VERTICAL
          setPadding(pad, (10 * dp).toInt(), pad, (10 * dp).toInt())
          layoutParams =
            RecyclerView.LayoutParams(
              ViewGroup.LayoutParams.MATCH_PARENT,
              ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply {
              bottomMargin = (8 * dp).toInt()
            }
        }
      val body =
        TextView(context).apply {
          setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
          setTextColor(resolveColor(context, android.R.attr.textColorPrimary))
        }
      val changed =
        TextView(context).apply {
          setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
          setTextColor(resolveColor(context, android.R.attr.textColorSecondary))
          setPadding(0, (6 * dp).toInt(), 0, 0)
        }
      val actions =
        LinearLayout(context).apply {
          orientation = LinearLayout.HORIZONTAL
          gravity = Gravity.START
        }
      val undoBtn =
        Button(context, null, android.R.attr.borderlessButtonStyle).apply {
          minHeight = minTarget
          minWidth = minTarget
        }
      val openBtn =
        Button(context, null, android.R.attr.borderlessButtonStyle).apply {
          text = context.getString(R.string.settings_assistant_open_setting)
          minHeight = minTarget
          minWidth = minTarget
        }
      val retryBtn =
        Button(context, null, android.R.attr.borderlessButtonStyle).apply {
          text = context.getString(R.string.settings_assistant_retry)
          minHeight = minTarget
          minWidth = minTarget
        }
      actions.addView(undoBtn)
      actions.addView(openBtn)
      actions.addView(retryBtn)
      card.addView(body)
      card.addView(changed)
      card.addView(actions)
      return Holder(card, body, changed, actions, undoBtn, openBtn, retryBtn)
    }

    override fun onBindViewHolder(holder: Holder, position: Int) {
      val msg = items[position]
      val dp = context.resources.displayMetrics.density
      val params = holder.card.layoutParams as RecyclerView.LayoutParams
      if (msg.isUser) {
        params.marginStart = (40 * dp).toInt()
        params.marginEnd = 0
        holder.card.background = roundedSurface(context, isUser = true, dp = dp)
      } else {
        params.marginStart = 0
        params.marginEnd = (16 * dp).toInt()
        holder.card.background = roundedSurface(context, isUser = false, dp = dp)
      }
      holder.card.layoutParams = params
      holder.body.text = msg.text

      holder.copyActionId?.let { ViewCompat.removeAccessibilityAction(holder.card, it) }
      holder.copyActionId = null
      if (!msg.isUser && msg.text.isNotBlank()) {
        holder.copyActionId =
          ViewCompat.addAccessibilityAction(
            holder.card,
            context.getString(R.string.title_action_copy),
          ) { _, _ ->
            ClipboardUtils.copyToClipboard(context, msg.text)
          }
      }

      if (msg.changes.isNotEmpty()) {
        val summary = msg.changes.joinToString(", ") { "${it.title}: ${it.displayValue}" }
        holder.changed.text = context.getString(R.string.settings_assistant_changed_label, summary)
        holder.changed.visibility = View.VISIBLE
      } else {
        holder.changed.visibility = View.GONE
      }

      val hasUndo = msg.undoSnapshot != null
      holder.undoBtn.visibility = if (hasUndo) View.VISIBLE else View.GONE
      holder.undoBtn.isEnabled = hasUndo && !msg.undone
      holder.undoBtn.text =
        context.getString(
          if (msg.undone) R.string.settings_assistant_undone else R.string.settings_assistant_undo
        )
      holder.undoBtn.setOnClickListener { undoMessage(msg.id) }

      val target = msg.openDescriptor
      holder.openBtn.visibility = if (target != null) View.VISIBLE else View.GONE
      holder.openBtn.setOnClickListener { target?.let { openDescriptor(it) } }

      val retry = msg.takeIf { it.isError }?.retryQuery
      holder.retryBtn.visibility = if (retry != null) View.VISIBLE else View.GONE
      holder.retryBtn.setOnClickListener { retry?.let { submit(it) } }

      holder.actions.visibility =
        if (hasUndo || target != null || retry != null) View.VISIBLE else View.GONE
    }

    inner class Holder(
      val card: LinearLayout,
      val body: TextView,
      val changed: TextView,
      val actions: LinearLayout,
      val undoBtn: Button,
      val openBtn: Button,
      val retryBtn: Button,
      var copyActionId: Int? = null,
    ) : RecyclerView.ViewHolder(card)
  }

  private fun roundedSurface(context: Context, isUser: Boolean, dp: Float): GradientDrawable {
    val bg = resolveColor(context, android.R.attr.colorBackground)
    val isDark =
      (bg and 0xFF) + ((bg shr 8) and 0xFF) + ((bg shr 16) and 0xFF) < 384
    val fill =
      when {
        isUser && isDark -> 0xFF2D333B.toInt()
        isUser -> 0xFFE6ECF5.toInt()
        isDark -> 0xFF1F2329.toInt()
        else -> 0xFFF3F4F6.toInt()
      }
    val stroke = if (isDark) 0xFF444C56.toInt() else 0xFFD0D7DE.toInt()
    return GradientDrawable().apply {
      shape = GradientDrawable.RECTANGLE
      cornerRadius = 12 * dp
      setColor(fill)
      setStroke((1 * dp).toInt().coerceAtLeast(1), stroke)
    }
  }

  private fun resolveColor(context: Context, attr: Int): Int {
    val tv = TypedValue()
    if (!context.theme.resolveAttribute(attr, tv, true)) return 0xFF000000.toInt()
    if (tv.resourceId == 0) return tv.data
    return try {
      ContextCompat.getColor(context, tv.resourceId)
    } catch (_: RuntimeException) {
      try {
        ContextCompat.getColorStateList(context, tv.resourceId)?.defaultColor ?: 0xFF000000.toInt()
      } catch (_: RuntimeException) {
        0xFF000000.toInt()
      }
    }
  }

  private fun View.setSelectableBg(context: Context) {
    val tv = TypedValue()
    if (context.theme.resolveAttribute(android.R.attr.selectableItemBackgroundBorderless, tv, true)) {
      setBackgroundResource(tv.resourceId)
    }
  }

  companion object {
    private const val TAG = "SettingsAssistant"
    private const val VOICE_MAX_MS = 15_000
  }
}
