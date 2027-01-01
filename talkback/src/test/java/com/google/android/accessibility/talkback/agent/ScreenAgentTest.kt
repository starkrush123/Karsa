package com.google.android.accessibility.talkback.agent

import android.accessibilityservice.AccessibilityService
import android.app.AlertDialog
import android.content.ComponentName
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.ApplicationInfo
import android.content.pm.ResolveInfo
import android.graphics.Rect
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import android.widget.EditText
import com.google.android.accessibility.talkback.TalkBackService
import com.google.android.accessibility.talkback.actor.gemini.AgentModel
import com.google.android.accessibility.talkback.actor.gemini.AgentPermissions
import com.google.android.accessibility.talkback.actor.gemini.AiProvider
import com.google.android.accessibility.talkback.gesture.OpenAppActions
import com.google.android.accessibility.utils.FormFactorUtils
import com.google.android.accessibility.utils.SharedPreferencesUtils
import java.time.Duration
import java.util.concurrent.TimeUnit
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ScreenAgentTest {
  private val service = Robolectric.buildService(TalkBackService::class.java).get()
  private val requests = mutableListOf<String>()
  private val answers = ArrayDeque<String>()
  private val client = OkHttpClient.Builder().addInterceptor { chain ->
    val buffer = Buffer()
    chain.request().body!!.writeTo(buffer)
    requests.add(buffer.readUtf8())
    val text = JSONObject.quote(answers.removeFirst())
    Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("OK")
      .body("""{"choices":[{"message":{"content":$text},"finish_reason":"stop"}]}""".toResponseBody())
      .build()
  }.build()
  private val agent = ScreenAgent(service, client)
  private val shop = ComponentName("example.shop", "example.shop.Main")

  @Before fun prepare() {
    FormFactorUtils.initialize(service)
    val prefs = SharedPreferencesUtils.getSharedPreferences(service)
    AiProvider.OPENROUTER.setApiKey(prefs, "test")
    AiProvider.OPENROUTER.setModel(prefs, "test")
    AiProvider.setActive(prefs, AiProvider.OPENROUTER)
    screen(service.packageName, "Setelan Karsa")
  }

  @After fun stop() {
    agent.stop()
    agent.worker.shutdownNow()
  }

  private fun screen(pkg: String, title: String, setup: AccessibilityNodeInfo.() -> Unit = {}) {
    val window = AccessibilityWindowInfo()
    val shadow = shadowOf(window)
    val bounds = Rect(0, 0, 1080, 2000)
    shadow.setType(AccessibilityWindowInfo.TYPE_APPLICATION)
    shadow.setId(1)
    shadow.setDisplayId(0)
    shadow.setActive(true)
    shadow.setFocused(true)
    shadow.setBoundsInScreen(bounds)
    shadow.setRoot(AccessibilityNodeInfo.obtain(View(service)).apply {
      packageName = pkg
      text = title
      isVisibleToUser = true
      isEnabled = true
      shadowOf(this).setRefreshReturnValue(true)
      setup()
      setBoundsInScreen(bounds)
    })
    shadowOf(service).setWindows(listOf(window))
    assertEquals(pkg, AgentScreen.read(service, -1, null)?.pkg)
  }

  private fun install(app: ComponentName, label: String) {
    val activity = ActivityInfo().apply {
      packageName = app.packageName
      name = app.className
      nonLocalizedLabel = label
      applicationInfo = ApplicationInfo().apply {
        packageName = app.packageName
        nonLocalizedLabel = label
        sourceDir = "/data/app/" + app.packageName + "/" + label + ".apk"
      }
    }
    shadowOf(service.packageManager).apply {
      addOrUpdateActivity(activity)
      addResolveInfoForIntent(
        Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER),
        ResolveInfo().apply { activityInfo = activity },
      )
    }
  }

  private fun advance(ms: Long = 0) {
    agent.worker.submit {}.get(10, TimeUnit.SECONDS)
    shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))
  }

  private fun dialog() = ShadowDialog.getLatestDialog() as AlertDialog

  private fun confirm() {
    assertTrue("No dialog, requests: $requests", dialog().isShowing)
    dialog().getButton(AlertDialog.BUTTON_POSITIVE).performClick()
    advance(400)
    advance()
  }

  private fun type(text: String) {
    val custom = dialog().findViewById<ViewGroup>(android.R.id.custom)
    (custom.getChildAt(0) as EditText).setText(text)
    confirm()
  }

  @Test fun generatedLayoutReopensWithoutCallingTheProvider() {
    answers.add("""{"items":[{"i":0,"g":"Settings"}]}""")
    agent.toggleView()
    advance(250)
    confirm()
    assertTrue(dialog().isShowing)
    assertEquals(1, requests.size)
    agent.toggleView()
    agent.toggleView()
    advance(250)
    assertTrue(dialog().isShowing)
    assertEquals(1, requests.size)
  }

  @Test fun layoutOnlyActivatesTheOriginalControl() {
    var clicks = 0
    fun button(title: String) {
      screen(shop.packageName, title) {
        isClickable = true
        shadowOf(this).setOnPerformActionListener { action, _ ->
          if (action == AccessibilityNodeInfo.ACTION_CLICK) clicks++
          true
        }
      }
    }
    fun activate() {
      val custom = dialog().findViewById<ViewGroup>(android.R.id.custom)
      val scroll = custom.getChildAt(0) as android.widget.ScrollView
      (scroll.getChildAt(0) as ViewGroup).getChildAt(0).performClick()
      advance(400)
    }
    button("Search")
    answers.add("""{"items":[{"i":0}]}""")
    agent.toggleView()
    advance(250)
    confirm()
    activate()
    assertEquals(1, clicks)
    agent.toggleView()
    advance(250)
    button("Delete")
    activate()
    assertEquals(1, clicks)
    assertEquals(1, requests.size)
  }

  @Test fun emptyAgentReplyIsRepairedAndCanBeReadAgain() {
    answers.add("")
    answers.add("""{"a":"done","t":"Setelan Karsa"}""")
    agent.toggle(false)
    type("Apa nama layar ini?")
    confirm()
    advance()
    assertEquals(2, requests.size)
    agent.lastResult()
    assertTrue(dialog().isShowing)
    assertEquals("Setelan Karsa", shadowOf(dialog()).message.toString())
  }

  @Test fun typedHomeUsesTheSystemActionWithoutAskingAnAIService() {
    agent.toggle(false)
    type("buka beranda")
    assertEquals(listOf(AccessibilityService.GLOBAL_ACTION_HOME), shadowOf(service).globalActionsPerformed)
    assertFalse(dialog().isShowing)
    assertTrue(requests.isEmpty())
  }

  @Test fun typedOpenAcceptsLongerLabelsAndDuplicateLauncherEntries() {
    install(shop, "Shopee Indonesia")
    install(ComponentName(shop.packageName, "example.shop.Alias"), "Shopee Indonesia")
    agent.toggle(false)
    type("buka aplikasi shopee")
    assertEquals(shop.packageName, shadowOf(service).nextStartedActivity?.component?.packageName)
    screen(shop.packageName, "Shopee")
    advance(2000)
    assertFalse(dialog().isShowing)
    assertTrue(requests.isEmpty())
  }

  @Test fun distinctAppsOfferChoicesInsteadOfRestartingTextInput() {
    install(shop, "Shopee")
    install(ComponentName("example.second", "example.second.Main"), "Shopee")
    agent.toggle(false)
    type("buka aplikasi shopee")
    val list = dialog().listView
    assertEquals(2, list.count)
    assertNull(shadowOf(service).nextStartedActivity)
    shadowOf(list).performItemClick(1)
    advance(400)
    assertTrue(shadowOf(service).nextStartedActivity?.component != null)
  }

  @Test fun complexTaskContinuesOnTheNewScreenAfterClarification() {
    install(shop, "Shopee")
    answers.add("""{"a":"ask","t":"Halaman mana?"}""")
    answers.add("""{"a":"back"}""")
    answers.add("""{"a":"done","t":"Selesai"}""")
    agent.toggle(false)
    type("buka aplikasi shopee lalu kembali ke halaman sebelumnya")
    assertEquals(shop, shadowOf(service).nextStartedActivity.component)
    screen(shop.packageName, "Shopee")
    advance(2000)
    confirm()
    assertEquals(1, requests.size)
    type("halaman sebelumnya")
    assertEquals(2, requests.size)
    assertEquals(listOf(AccessibilityService.GLOBAL_ACTION_BACK), shadowOf(service).globalActionsPerformed)
    assertTrue(requests.last().contains("Halaman mana?"))
    assertNull(shadowOf(service).nextStartedActivity)
    screen(shop.packageName, "Beranda")
    advance(2000)
    advance()
    assertEquals(3, requests.size)
    assertFalse(dialog().isShowing)
  }

  @Test fun missingLauncherLabelFallsThroughToThePlannerOnlyOnce() {
    install(shop, "Shopee")
    answers.add("""{"a":"open","t":"Shopee"}""")
    agent.toggle(false)
    type("buka aplikasi shopee cari sepatu")
    confirm()
    assertEquals(1, requests.size)
    advance()
    assertEquals(shop, shadowOf(service).nextStartedActivity?.component)
    assertEquals(1, requests.size)
  }

  @Test fun consentPersistsAcrossTasksUntilRevoked() {
    repeat(3) {
      answers.add("""{"a":"done","t":"OK"}""")
      agent.toggle(false)
      type("Cek harga 2026")
      if (it != 1) confirm()
      assertEquals(it + 1, requests.size)
      assertFalse(dialog().isShowing)
      if (it == 1) AgentPermissions.revoke(service)
    }
  }

  @Test fun grantsAreSeparateForImagesAndCustomEndpoints() {
    val route = AgentModel.Route(AiProvider.OTHER, "example.org", "https://example.org/a", "model", "key")
    val other = AgentModel.Route(AiProvider.OTHER, "example.org", "https://example.org/b", "model", "key")
    AgentPermissions.allow(service, route, false)
    assertFalse(AgentPermissions.allowed(service, route, true))
    assertTrue(AgentPermissions.allowed(service, route, false))
    AgentPermissions.allow(service, route, true)
    assertFalse(AgentPermissions.allowed(service, other, false))
    assertTrue(AgentPermissions.allowed(service, route, true))
    AgentPermissions.revoke(service)
    assertFalse(AgentPermissions.allowed(service, route, true))
  }

  @Test fun switchPromptIsOptionalAndOffByDefault() {
    for (enabled in listOf(false, true)) {
      if (enabled) {
        SharedPreferencesUtils.getSharedPreferences(service).edit()
          .putBoolean(AgentPermissions.CONFIRM_SWITCH, true).apply()
      }
      screen(service.packageName, "Setelan")
      answers.add("""{"a":"back"}""")
      answers.add("""{"a":"done","t":"OK"}""")
      agent.toggle(false)
      type("Kembali lalu periksa layar")
      if (!enabled) confirm()
      screen(shop.packageName, "Shopee")
      advance(2000)
      advance()
      assertEquals(enabled, dialog().isShowing)
      if (enabled) confirm()
      assertTrue(answers.isEmpty())
    }
  }

  @Test fun tapsCheckableItemWithoutConfirmingItsLabel() {
    var tapped = false
    screen(shop.packageName, "Simpan") {
      isClickable = true
      isCheckable = true
      shadowOf(this).setOnPerformActionListener { action, _ ->
        tapped = action == AccessibilityNodeInfo.ACTION_CLICK
        tapped
      }
    }
    agent.toggle(false)
    type("Ketuk Simpan")
    assertTrue(tapped)
    assertFalse(dialog().isShowing)
  }

  @Test fun shoppingSearchTapsTypesAndSubmitsWithoutActionPrompts() {
    install(shop, "Shopee")
    answers.add("""{"a":"tap","i":0}""")
    answers.add("""{"a":"type","i":0,"t":"sepatu"}""")
    answers.add("""{"a":"submit","i":0}""")
    answers.add("""{"a":"done","t":"Hasil pencarian sepatu"}""")
    agent.toggle(false)
    type("buka aplikasi shopee lalu cari sepatu")
    assertEquals(shop, shadowOf(service).nextStartedActivity.component)
    var tapped = false
    screen(shop.packageName, "Cari") {
      isClickable = true
      shadowOf(this).setOnPerformActionListener { action, _ ->
        tapped = action == AccessibilityNodeInfo.ACTION_CLICK
        tapped
      }
    }
    advance(2000)
    confirm()
    assertTrue(tapped)
    var entered = ""
    screen(shop.packageName, "") {
      isEditable = true
      isFocused = true
      shadowOf(this).setOnPerformActionListener { action, args ->
        assertEquals(AccessibilityNodeInfo.ACTION_SET_TEXT, action)
        entered = args.getCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE).toString()
        true
      }
    }
    advance(2000)
    advance()
    assertFalse(dialog().isShowing)
    assertEquals("sepatu", entered)
    var submitted = false
    screen(shop.packageName, entered) {
      isEditable = true
      isFocused = true
      shadowOf(this).setOnPerformActionListener { action, _ ->
        submitted = action == AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id
        submitted
      }
    }
    advance(2000)
    advance()
    assertFalse(dialog().isShowing)
    assertTrue(submitted)
    screen(shop.packageName, "Hasil pencarian sepatu 2026")
    advance(2000)
    advance()
    assertEquals(4, requests.size)
    assertFalse(requests.last().contains("2026"))
    assertTrue(answers.isEmpty())
    assertFalse(dialog().isShowing)
  }

  @Test fun exactAppWinsOverAnotherBrandVariant() {
    install(shop, "Shopee")
    install(ComponentName("example.driver", "example.driver.Main"), "Shopee Driver")
    val matches = AgentPlan.apps(OpenAppActions.apps(service), "shopee")
    assertEquals(shop.packageName, OpenAppActions.packageName(matches.single().value))
  }
}
