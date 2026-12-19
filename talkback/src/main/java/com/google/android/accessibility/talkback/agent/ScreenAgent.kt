package com.google.android.accessibility.talkback.agent

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.app.AlertDialog
import android.graphics.Path
import android.graphics.Rect
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.text.InputFilter
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import android.widget.EditText
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat
import com.google.android.accessibility.talkback.Feedback
import com.google.android.accessibility.talkback.R
import com.google.android.accessibility.talkback.TalkBackService
import com.google.android.accessibility.talkback.actor.gemini.AgentModel
import com.google.android.accessibility.talkback.actor.voicecommands.VoicePlanRunner
import com.google.android.accessibility.talkback.dictation.KarsaDictation
import com.google.android.accessibility.talkback.gesture.OpenAppActions
import com.google.android.accessibility.talkback.gesture.SyntheticTouches
import com.google.android.accessibility.utils.FormFactorUtils
import com.google.android.accessibility.utils.Performance.EVENT_ID_UNTRACKED
import com.google.android.accessibility.utils.monitor.ScreenMonitor
import com.google.android.accessibility.utils.ocr.LanguageTextRecognizer
import java.math.BigDecimal
import org.json.JSONObject
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

class ScreenAgent(private val service: TalkBackService) {
  private val main = Handler(Looper.getMainLooper())
  private val worker by lazy {
    ThreadPoolExecutor(1, 1, 30, TimeUnit.SECONDS, ArrayBlockingQueue(4)).apply {
      allowCoreThreadTimeOut(true)
    }
  }
  private val model by lazy { AgentModel(service, worker) { main.post(it) } }
  private var current: Session? = null

  fun toggle(voice: Boolean) {
    current?.let {
      it.finish(R.string.agent_stopped)
      return
    }
    if (FormFactorUtils.isAndroidWear() || ScreenMonitor.isDeviceLocked(service)) return
    VoicePlanRunner.stop()
    current = Session()
    current?.start(voice)
  }

  fun stop() {
    current?.close()
  }

  private var appWindow = -1
  private var appPackage: String? = null

  fun onEvent(event: AccessibilityEvent, isAppWindow: Boolean) {
    if (isAppWindow) {
      appWindow = event.windowId
      appPackage = event.packageName?.toString()
    }
    current?.let {
      when (event.eventType) {
        AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED, AccessibilityEvent.TYPE_WINDOWS_CHANGED,
        AccessibilityEvent.TYPE_VIEW_SCROLLED, AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED,
        AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED -> it.changed()
        else -> Unit
      }
    }
  }

  private inner class Session {
    private val budget = Budget()
    private val recent = ArrayDeque<String>()
    private var goal = ""
    private var local: Step? = null
    private var pkg = ""
    private var expectedApp: String? = null
    private var answerTokens: Long? = null
    private var cost: BigDecimal? = null
    private var listening = false
    private var dialog: AlertDialog? = null
    private var request: AgentModel.RequestJob? = null
    private var recognizer: LanguageTextRecognizer? = null
    private var imageHost: String? = null
    private var textHost: String? = null
    private var waiting: Runnable? = null
    private var deadline = 0L
    private var lastStep: Pair<Int, Step>? = null
    private var previousFrame: Frame? = null
    private var steps = 0
    private var entered: Pair<String, String>? = null
    private var lastCapture = 0L
    private val timeout = Runnable { if (active) finish(R.string.agent_failed) }
    private val active get() = current === this

    private fun string(id: Int, vararg args: Any) = service.getString(id, *args)

    private fun later(delay: Long, block: () -> Unit) {
      main.postAtTime({
        if (active) {
          if (ScreenMonitor.isDeviceLocked(service)) close()
          else runCatching(block).onFailure { finish(R.string.agent_failed) }
        }
      }, this, SystemClock.uptimeMillis() + delay)
    }

    private fun watch() {
      main.removeCallbacks(timeout)
      main.postDelayed(timeout, 60_000)
    }

    fun close() {
      if (!active) return
      current = null
      main.removeCallbacksAndMessages(this)
      main.removeCallbacks(timeout)
      waiting?.let { main.removeCallbacks(it) }
      request?.cancel()
      dialog?.dismiss()
      if (listening) KarsaDictation.cancelListen()
      recognizer?.close()
    }

    private fun sound(id: Int) {
      service.feedbackReturner?.returnFeedback(EVENT_ID_UNTRACKED, Feedback.sound(id))
    }

    fun finish(id: Int, result: String = "") {
      if (!active) return
      close()
      sound(when (id) {
        R.string.agent_complete -> R.raw.agentic_interaction_complete
        R.string.agent_private -> R.raw.agentic_interaction_sensitive_stop
        else -> R.raw.agentic_interaction_fail
      })
      val message = buildString {
        append(result.ifEmpty { string(id) })
        if (budget.calls > 0) append(" " + string(R.string.agent_usage, budget.calls, budget.images))
        answerTokens?.let { append(" " + string(R.string.agent_tokens, it)) }
        cost?.let { append(" " + string(R.string.agent_cost, it.toPlainString())) }
      }
      service.feedbackReturner?.returnFeedback(EVENT_ID_UNTRACKED, Feedback.requestedSpeech(message))
    }

    fun start(voice: Boolean) {
      watch()
      sound(R.raw.agentic_interaction_start)
      if (!voice || KarsaDictation.isListening) return input(string(R.string.agent_input))
      listening = true
      val started = KarsaDictation.listen(false) { text ->
        later(0) {
          if (!listening) return@later
          listening = false
          if (text.isNullOrBlank()) input(string(R.string.agent_listen_failed)) else begin(text)
        }
      }
      if (!started) {
        listening = false
        input(string(R.string.agent_listen_failed))
      }
    }

    private fun input(question: String) {
      val field = EditText(service).apply {
        hint = string(R.string.agent_input)
        filters = arrayOf(InputFilter.LengthFilter(1024))
        importantForAutofill = EditText.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
      }
      ask(question, field) {
        val text = field.text.toString().trim()
        if (text.isEmpty()) finish(R.string.agent_stopped)
        else if (goal.isEmpty()) begin(text)
        else begin(goal + "\n" + text)
      }
    }

    private fun ask(message: String, field: EditText? = null, yes: () -> Unit) {
      main.removeCallbacks(timeout)
      sound(R.raw.agentic_interaction_ask)
      val builder = AlertDialog.Builder(service)
        .setTitle(R.string.agent_text)
        .setMessage(message)
        .setPositiveButton(if (field == null) R.string.agent_continue else R.string.agent_run) { _, _ ->
          dialog = null
          watch()
          later(220, yes)
        }
        .setNegativeButton(android.R.string.cancel) { _, _ -> finish(R.string.agent_stopped) }
        .setOnCancelListener { finish(R.string.agent_stopped) }
      if (field != null) builder.setView(field)
      dialog = builder.create().apply {
        window?.setType(WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY)
        window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        show()
        field?.requestFocus()
      }
    }

    private fun begin(text: String) {
      if (text.length > 2048 || AgentPlan.privateText(text)) return finish(R.string.agent_private)
      goal = text.trim()
      local = AgentPlan.local(goal)
      later(100) { observe() }
    }

    private fun read(): AgentScreen? {
      if (!active) return null
      if (ScreenMonitor.isDeviceLocked(service)) {
        close()
        return null
      }
      val screen = runCatching { AgentScreen.read(service, appWindow, appPackage) }.getOrNull()
      if (screen == null) finish(R.string.agent_changed)
      else if (screen.blocked) finish(R.string.agent_private)
      else return screen
      return null
    }

    private fun checked(screen: AgentScreen): AgentScreen? {
      val now = read() ?: return null
      if (screen.pkg != now.pkg) {
        observe()
        return null
      }
      if (screen.fingerprint == now.fingerprint) return now
      finish(R.string.agent_changed)
      return null
    }

    private fun observe(previous: AgentScreen? = null) {
      watch()
      val screen = read() ?: return
      if (pkg.isNotEmpty() && screen.pkg != pkg && screen.pkg != expectedApp) {
        ask(string(R.string.agent_switch, screen.pkg)) {
          pkg = screen.pkg
          expectedApp = null
          if (checked(screen) != null) observe(previous)
        }
        return
      }
      if (expectedApp != null && screen.pkg != expectedApp) return finish(R.string.agent_failed)
      expectedApp = null
      pkg = screen.pkg
      if (previous != null && previous.fingerprint == screen.fingerprint) {
        if (previousFrame != null) {
          val old = previousFrame!!
          previousFrame = null
          capture(screen) { fresh ->
            worker.execute {
              val unchanged = fresh.bitmap.sameAs(old.bitmap)
              later(0) {
                if (unchanged) finish(R.string.agent_failed)
                else checked(screen)?.let(::advance)
              }
            }
          }
        } else finish(R.string.agent_failed)
        return
      }
      previousFrame = null
      advance(screen)
    }

    private fun advance(screen: AgentScreen) {
      if (local != null && steps > 0) return finish(R.string.agent_complete)
      val simple = local ?: if (steps == 0) AgentPlan.firstApp(goal) else null
      when (simple?.action) {
        null -> query(screen)
        "tap", "hold" -> {
          val matches = screen.unique(simple.text)
          when (matches.size) {
            0 -> visual(screen, simple)
            1 -> handle(screen, simple.copy(id = matches.first()))
            else -> input(string(R.string.agent_ambiguous))
          }
        }
        else -> handle(screen, simple)
      }
    }

    private fun query(screen: AgentScreen, target: Step? = null, frame: Frame? = null, jpeg: ByteArray? = null) {
      val image = jpeg != null
      val route = model.route(image) ?: return finish(R.string.agent_provider)
      if (route.provider != null && (if (image) imageHost else textHost) != route.host) {
        ask(string(if (image) R.string.agent_allow_image else R.string.agent_allow_text, route.host)) {
          if (image) imageHost = route.host else textHost = route.host
          if (checked(screen) != null) query(screen, target, frame, jpeg)
        }
        return
      }
      if (!budget.reserve(image)) {
        ask(string(R.string.agent_budget)) {
          budget.renew()
          if (checked(screen) != null) query(screen, target, frame, jpeg)
        }
        return
      }
      val prompt = AgentPlan.prompt(goal, if (image) JSONObject.quote(target!!.text) else pkg + "\n" + screen.rows,
        recent.joinToString(), image, Build.VERSION.SDK_INT >= 30)
      watch()
      val job = model.RequestJob()
      request = job
      job.ask(route, prompt, jpeg) { answer ->
        later(0) {
          if (request !== job) return@later
          request = null
          answer?.tokens?.let { answerTokens = (answerTokens ?: 0) + it }
          answer?.cost?.let { cost = (cost ?: BigDecimal.ZERO) + it }
          val step = answer?.text?.let { AgentPlan.parse(it, image) } ?: return@later finish(R.string.agent_network)
          val fresh = checked(screen) ?: return@later
          when (step.action) {
            "ask" -> input(step.text)
            "done" -> finish(R.string.agent_complete, step.text)
            "see" -> visual(fresh, step)
            "point" -> {
              val (x, y) = frame!!.point(step.x, step.y)
              point(fresh, target!!, step.text, x, y)
            }
            else -> handle(fresh, step)
          }
        }
      }
    }

    private fun capture(screen: AgentScreen, done: (Frame) -> Unit) {
      if (Build.VERSION.SDK_INT < 30) return finish(R.string.agent_capture)
      val delay = maxOf(0, lastCapture + 550 - SystemClock.uptimeMillis())
      later(delay) {
        if (checked(screen) == null) return@later
        lastCapture = SystemClock.uptimeMillis()
        if (Build.VERSION.SDK_INT >= 30) Frame.capture(service, screen) { frame ->
          later(0) {
            if (frame == null) finish(R.string.agent_capture)
            else if (checked(screen) != null) done(frame)
          }
        }
      }
    }

    private fun visual(screen: AgentScreen, target: Step) {
      capture(screen) { frame ->
        previousFrame = frame
        val ocr = recognizer ?: LanguageTextRecognizer(service.applicationContext).also { recognizer = it }
        ocr.process(frame.bitmap, 0).addOnCompleteListener { task ->
          later(0) {
            if (!task.isSuccessful) return@later finish(R.string.agent_capture)
            val result = task.result
            if (AgentPlan.privateText(result.text)) return@later finish(R.string.agent_private)
            val lines = result.textBlocks.asSequence().flatMap { it.lines.asSequence() }.take(256).toList()
            val found = lines.filter { it.text.trim().equals(target.text, true) }
            if (found.size > 1) return@later input(string(R.string.agent_ambiguous))
            val box = found.singleOrNull()?.boundingBox
            if (box != null) {
              point(screen, target, target.text, box.centerX() + frame.area.left, box.centerY() + frame.area.top)
            } else {
              val region = screen.nodes.getOrNull(target.id)?.rect()
              val part = region?.let(frame::crop) ?: frame
              worker.execute {
                val bytes = runCatching { part.jpeg() }.getOrNull()
                later(0) {
                  if (bytes == null) finish(R.string.agent_capture)
                  else if (checked(screen) != null) query(screen, target, part, bytes)
                }
              }
            }
          }
        }
      }
    }

    private fun point(screen: AgentScreen, target: Step, label: String, x: Int, y: Int) {
      val frame = previousFrame ?: return finish(R.string.agent_changed)
      val hold = target.action == "hold"
      if (!screen.bounds.contains(x, y)) return finish(R.string.agent_changed)
      if (checked(screen) == null) return
      val description = string(if (hold) R.string.agent_hold else R.string.agent_tap, label)
      ask(string(R.string.agent_confirm, pkg, description)) {
        capture(screen) { currentFrame ->
          worker.execute {
            val matches = frame.matches(currentFrame, x, y)
            later(0) {
              if (!matches) finish(R.string.agent_changed)
              else if (checked(screen) != null) execute(screen, target) { gesture(x, y, x, y, hold) }
            }
          }
        }
      }
    }

    private fun handle(screen: AgentScreen, step: Step) {
      when (step.action) {
        "open" -> {
          if (!AgentPlan.mentions(goal, step.text)) return finish(R.string.agent_failed)
          worker.execute {
            val app = runCatching {
              OpenAppActions.apps(service).singleOrNull { it.label.equals(step.text, true) }
            }.getOrNull()
            later(0) {
              if (app == null) return@later input(string(R.string.agent_ambiguous))
              if (checked(screen) == null) return@later
              expectedApp = OpenAppActions.packageName(app.value)
              if (expectedApp == pkg) {
                expectedApp = null
                if (local == null) query(screen) else finish(R.string.agent_complete)
              } else execute(screen, step) { OpenAppActions.open(service, app.value) }
            }
          }
        }
        "home", "back" -> execute(screen, step) {
          service.performGlobalAction(if (step.action == "home") AccessibilityService.GLOBAL_ACTION_HOME
            else AccessibilityService.GLOBAL_ACTION_BACK)
        }
        "up", "down", "left", "right" -> execute(screen, step) { scroll(screen, step.action) }
        "submit" -> {
          val field = screen.nodes.getOrNull(step.id)
          val text = field?.text?.toString()
          if (Build.VERSION.SDK_INT < 30 || text.isNullOrBlank() || entered != (pkg to text) ||
            !field.isFocused || !field.isEditable) return finish(R.string.agent_failed)
          ask(string(R.string.agent_confirm, pkg, string(R.string.agent_submit, text))) {
            val fresh = checked(screen)
            if (fresh != null && Build.VERSION.SDK_INT >= 30) {
              execute(fresh, step) {
                val currentField = fresh.nodes[step.id]
                currentField.isFocused && currentField.text?.toString() == text &&
                  currentField.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id)
              }
            }
          }
        }
        "type", "tap", "hold" -> {
          val node = screen.nodes.getOrNull(step.id) ?: return finish(R.string.agent_changed)
          if (!node.isEnabled || !Rect.intersects(screen.bounds, node.rect())) return finish(R.string.agent_failed)
          val label = screen.labels[step.id]
          val typing = step.action == "type"
          if (typing && (!node.isEditable || !goal.contains(step.text))) return finish(R.string.agent_private)
          if (!typing && label.isBlank()) return visual(screen, step.copy(text = goal))
          val clickable = if (typing) node else actionable(node, step.action == "hold")
          if (clickable == null) {
            val box = node.rect()
            return capture(screen) { frame ->
              previousFrame = frame
              point(screen, step, label, box.centerX(), box.centerY())
            }
          }
          val parentLabel = (clickable.contentDescription ?: clickable.text)?.toString().orEmpty()
          if (AgentPlan.privateText(parentLabel)) return finish(R.string.agent_private)
          val actionLabel = if (parentLabel.isNotBlank() && parentLabel != label) "$label ($parentLabel)" else label
          val run = {
            val fresh = checked(screen)
            if (fresh != null) execute(fresh, step) { activate(fresh.nodes[step.id], step) }
          }
          if (typing || step.action == "hold" || clickable.isCheckable || AgentPlan.confirm(actionLabel, goal, false)) {
            val description = when (step.action) {
              "type" -> string(R.string.agent_type, step.text)
              "hold" -> string(R.string.agent_hold, actionLabel)
              else -> string(R.string.agent_tap, actionLabel)
            }
            ask(string(R.string.agent_confirm, pkg, description), yes = run)
          } else execute(screen, step) { activate(node, step) }
        }
        else -> finish(R.string.agent_failed)
      }
    }

    private fun activate(node: AccessibilityNodeInfoCompat, step: Step): Boolean {
      if (!node.refresh() || !node.isVisibleToUser || !node.isEnabled || node.isPassword) return false
      if (step.action == "type") {
        val args = Bundle().apply {
          putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, step.text)
        }
        return node.isEditable && node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
      }
      val hold = step.action == "hold"
      val candidate = actionable(node, hold) ?: return false
      return candidate.isEnabled && candidate.performAction(
        if (hold) AccessibilityNodeInfo.ACTION_LONG_CLICK else AccessibilityNodeInfo.ACTION_CLICK)
    }

    private fun actionable(node: AccessibilityNodeInfoCompat, hold: Boolean): AccessibilityNodeInfoCompat? {
      var candidate = node
      repeat(5) {
        if (if (hold) candidate.isLongClickable else candidate.isClickable) return candidate
        candidate = candidate.parent ?: return null
      }
      return null
    }

    private fun scroll(screen: AgentScreen, direction: String): Boolean {
      val area = screen.bounds
      val vertical = direction == "up" || direction == "down"
      if (vertical) {
        val list = screen.nodes.firstOrNull { it.isScrollable && it.isEnabled }
        if (list != null) return list.performAction(if (direction == "up")
          AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD else AccessibilityNodeInfo.ACTION_SCROLL_FORWARD)
      }
      val dx = if (vertical) 0 else area.width() / 4 * (if (direction == "left") 1 else -1)
      val dy = if (!vertical) 0 else area.height() / 4 * (if (direction == "down") 1 else -1)
      return gesture(area.centerX() + dx, area.centerY() + dy, area.centerX() - dx, area.centerY() - dy, false)
    }

    private fun unobscured(x: Int, y: Int): Boolean {
      val windows = service.windows
      val app = windows.firstOrNull { it.isActive && it.type == AccessibilityWindowInfo.TYPE_APPLICATION }
        ?: return false
      return windows.none {
        it.layer > app.layer && Rect().also(it::getBoundsInScreen).contains(x, y)
      }
    }

    private fun gesture(x: Int, y: Int, endX: Int, endY: Int, hold: Boolean): Boolean {
      if (!unobscured(x, y) || !unobscured(endX, endY)) return false
      val swipe = x != endX || y != endY
      val duration = if (swipe) 300L else if (hold) 800L else 70L
      val path = Path().apply {
        moveTo(x.toFloat(), y.toFloat())
        if (swipe) lineTo(endX.toFloat(), endY.toFloat())
      }
      val gesture = GestureDescription.Builder()
        .addStroke(GestureDescription.StrokeDescription(path, 0, duration)).build()
      return if (SyntheticTouches.isAvailable()) SyntheticTouches.dispatch(service, gesture, duration)
      else service.dispatchGesture(gesture, null, null)
    }

    private fun execute(screen: AgentScreen, step: Step, action: () -> Boolean) {
      val key = screen.fingerprint to step
      if (key == lastStep || steps >= 48 || !action()) return finish(R.string.agent_failed)
      entered = if (step.action == "type") pkg to step.text else null
      steps++
      lastStep = key
      if (recent.size == 4) recent.removeFirst()
      val target = if (step.action == "type") step.text else screen.labels.getOrNull(step.id) ?: step.text
      recent.addLast(step.action + " " + JSONObject.quote(target.take(48)))
      val check = Runnable {
        waiting = null
        later(0) { observe(screen) }
      }
      waiting = check
      deadline = SystemClock.uptimeMillis() + 1800
      main.postAtTime(check, deadline)
    }

    fun changed() {
      val pending = waiting ?: return
      main.removeCallbacks(pending)
      main.postAtTime(pending, minOf(deadline, SystemClock.uptimeMillis() + 250))
    }
  }
}
