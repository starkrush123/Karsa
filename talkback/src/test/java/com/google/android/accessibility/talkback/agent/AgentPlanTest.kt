package com.google.android.accessibility.talkback.agent

import android.graphics.Bitmap
import android.graphics.Rect
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat
import com.google.android.accessibility.talkback.actor.gemini.AgentModel
import com.google.android.accessibility.talkback.actor.gemini.AiProvider
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AgentPlanTest {
  @Test fun simpleTasksDoNotNeedAProvider() {
    assertEquals(Step("tap", text = "Simpan"), AgentPlan.local("Ketuk tombol Simpan."))
    assertEquals(Step("hold", text = "Photo"), AgentPlan.local("Touch and hold Photo"))
    assertEquals(Step("down"), AgentPlan.local("Gulir ke bawah"))
    assertNull(AgentPlan.local("Buka YouTube lalu cari musik"))
    assertEquals(Step("open", text = "YouTube"), AgentPlan.firstApp("Buka YouTube lalu cari musik"))
    assertNull(AgentPlan.local("Touch and hold Photo and open settings"))
  }

  @Test fun simulatedTaskUsesNumberedStepsAndRejectsUnknownCommands() {
    val answers = listOf(
      """{"a":"open","t":"YouTube"}""",
      """{"a":"tap","i":3}""",
      """{"a":"type","i":1,"t":"jazz"}""",
      """{"a":"done","t":"Results"}""",
    )
    assertEquals(listOf("open", "tap", "type", "done"), answers.map { AgentPlan.parse(it, false)?.action })
    assertNull(AgentPlan.parse("""{"a":"script","t":"send"}""", false))
    assertNull(AgentPlan.parse("""{"a":"tap","i":-1}""", false))
    assertNull(AgentPlan.parse("""{"a":"point","x":400,"y":200,"t":"Play"}""", false))
    assertNull(AgentPlan.parse("""{"a":"point","x":1001,"y":200,"t":"Play"}""", true))
    assertNull(AgentPlan.parse("""{"a":"tap","i":2}""", true))
    assertNull(AgentPlan.parse("bad json", false))
  }

  @Test fun openRouterUsageIsOptionalAndDoesNotChangeTheStep() {
    val response = JSONObject("""{"choices":[{"message":{"content":"{\"a\":\"down\"}"},"finish_reason":"stop"}]}""")
    val first = AgentModel.decode(AiProvider.OPENROUTER, response)
    assertNull(first.tokens)
    assertNull(first.cost)
    response.put("usage", JSONObject("""{"total_tokens":53,"cost":0.004}"""))
    val next = AgentModel.decode(AiProvider.OPENROUTER, response)
    assertEquals(53L, next.tokens)
    assertEquals("0.004", next.cost?.toPlainString())
    assertEquals(Step("down"), AgentPlan.parse(next.text!!, false))
  }

  @Test fun fieldsStayLocalAndPasswordScreensAreBlocked() {
    val field = AccessibilityNodeInfoCompat.obtain().apply {
      isEditable = true
      text = "never send this value"
    }
    fun screen() = AgentScreen("example", 1, Rect(0, 0, 200, 500), listOf(field))
    val original = screen()
    assertFalse(original.rows.contains("never send"))
    field.text = "new value"
    assertFalse(original.fingerprint == screen().fingerprint)
    field.text = "123456"
    assertTrue(screen().blocked)
    field.text = "hidden"
    field.isPassword = true
    assertTrue(screen().blocked)
  }

  @Test fun imageRequestsCountTowardsBothLimits() {
    val budget = Budget()
    repeat(4) { assertTrue(budget.reserve(true)) }
    assertFalse(budget.reserve(true))
    repeat(8) { assertTrue(budget.reserve(false)) }
    assertFalse(budget.reserve(false))
    assertEquals(12, budget.calls)
    budget.renew()
    assertTrue(budget.reserve(true))
    assertEquals(13, budget.calls)
    assertEquals(5, budget.images)
  }

  @Test fun privateInformationAndSensitiveActions() {
    assertTrue(AgentPlan.privateText("Kode verifikasi akun"))
    assertTrue(AgentPlan.privateText("Password"))
    assertNull(AgentPlan.parse("""{"a":"type","i":1,"t":"123456"}""", false))
    assertTrue(AgentPlan.confirm("Hapus", "Ketuk Hapus", false))
    assertTrue(AgentPlan.confirm("Pay", "Tap Pay", false))
    assertTrue(AgentPlan.confirm("Play", "Tap Play", true))
    assertFalse(AgentPlan.confirm("Cari", "Cari musik", false))
    assertFalse(AgentPlan.mentions("Open YouTube", "You"))
  }

  @Test fun cropAndWindowOffsetsAreAppliedExactlyOnce() {
    val frame = Frame(Bitmap.createBitmap(400, 600, Bitmap.Config.ARGB_8888), Rect(20, 60, 420, 660))
    val part = frame.crop(Rect(120, 160, 320, 560))!!
    val point = AgentPlan.parse("""{"a":"point","x":250,"y":750,"t":"Play"}""", true)!!
    assertEquals(170 to 460, part.point(point.x, point.y))
    assertNull(frame.crop(Rect(0, 0, 100, 100)))
    assertFalse(frame.matches(part, 170, 460))
  }
}
