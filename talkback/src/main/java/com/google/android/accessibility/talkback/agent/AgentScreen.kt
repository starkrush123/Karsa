package com.google.android.accessibility.talkback.agent

import android.accessibilityservice.AccessibilityService
import android.graphics.Bitmap
import android.graphics.Rect
import android.os.Build
import android.view.accessibility.AccessibilityWindowInfo
import androidx.annotation.RequiresApi
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat
import com.google.android.accessibility.talkback.actor.gemini.screenqa.ScreenTree
import com.google.android.accessibility.utils.screencapture.ScreenshotCapture
import java.io.ByteArrayOutputStream
import org.json.JSONObject

internal class AgentScreen(
  val pkg: String,
  val window: Int,
  val bounds: Rect,
  val nodes: List<AccessibilityNodeInfoCompat>,
) {
  val labels = nodes.map { (it.contentDescription ?: it.text)?.toString()?.trim().orEmpty() }
  val hasPasswordField = nodes.any { it.isPassword }
  val rows get() = describe()
  fun describe(offset: Int = 0, maxChars: Int = 2400) = buildString {
    for ((i, node) in nodes.withIndex()) {
      if (i < offset) continue
      if (length >= maxChars) {
        appendLine("More from id $i")
        break
      }
      val label = if (node.isEditable) node.hintText?.toString().orEmpty() else labels[i]
      val flags = buildString {
        if (node.isClickable) append(" button")
        if (node.isEditable) append(if (node.isFocused) " focused-field" else " field")
        if (node.isScrollable) append(" scroll")
        if (node.isCheckable) append(if (node.isChecked) " checked" else " unchecked")
        if (!node.isEnabled) append(" disabled")
        if (node.className?.endsWith("ImageView") == true) append(" image")
      }
      if (label.isNotBlank() || flags.isNotEmpty()) {
        append(i).append(flags).append(' ').appendLine(JSONObject.quote(AgentPlan.redact(label).take(64)))
      }
    }
  }
  private val fields = nodes.filter { it.isEditable }.map { it.text?.toString()?.hashCode() }
  val fingerprint = listOf(pkg, window, bounds, labels, rows, fields, nodes.map { it.rect() }).hashCode()

  fun matches(text: String, hold: Boolean): List<Int> =
    labels.indices.filter { nodes[it].isEnabled && labels[it].equals(text, true) }
      .distinctBy { nodes[it].actionable(hold) ?: nodes[it] }
      .sortedWith(compareBy({ nodes[it].rect().top }, { nodes[it].rect().left }))

  companion object {
    fun read(service: AccessibilityService, lastWindow: Int, lastPackage: String?, behind: Int? = null): AgentScreen? {
      val active = service.windows.firstOrNull { if (behind == null) it.isActive else it.id == behind } ?: return null
      if (active.type != AccessibilityWindowInfo.TYPE_APPLICATION) return null
      if (Build.VERSION.SDK_INT >= 30 && active.displayId != 0) return null
      val bounds = Rect().also(active::getBoundsInScreen)
      if (bounds.isEmpty) return null
      val root = active.root
      val pkg = root?.packageName?.toString() ?: lastPackage?.takeIf { lastWindow == active.id } ?: return null
      val nodes = if (root == null) emptyList() else ScreenTree.fromNode(AccessibilityNodeInfoCompat.wrap(root)).nodes
      return AgentScreen(pkg, active.id, bounds, nodes)
    }
  }
}

internal fun AccessibilityNodeInfoCompat.actionable(hold: Boolean): AccessibilityNodeInfoCompat? {
  var candidate = this
  repeat(5) {
    if (if (hold) candidate.isLongClickable else candidate.isClickable) return candidate
    candidate = candidate.parent ?: return null
  }
  return null
}

internal fun AccessibilityNodeInfoCompat.rect() = Rect().also(::getBoundsInScreen)

internal class Frame(val bitmap: Bitmap, val area: Rect) {
  fun point(x: Int, y: Int) = Pair(
    area.left + x * area.width() / 1000, area.top + y * area.height() / 1000
  )

  fun crop(region: Rect): Frame? {
    if (!area.contains(region) || region.isEmpty) return null
    val left = region.left - area.left
    val top = region.top - area.top
    if (left < 0 || top < 0 || left + region.width() > bitmap.width || top + region.height() > bitmap.height) {
      return null
    }
    return try {
      val part = Bitmap.createBitmap(bitmap, left, top, region.width(), region.height())
      Frame(part, region)
    } catch (_: Throwable) {
      null
    }
  }

  fun jpeg(quality: Int = 82): ByteArray {
    val scale = minOf(1f, 960f / maxOf(bitmap.width, bitmap.height))
    val small = Bitmap.createScaledBitmap(bitmap, maxOf(1, (bitmap.width * scale).toInt()),
      maxOf(1, (bitmap.height * scale).toInt()), true)
    return ByteArrayOutputStream().use {
      check(small.compress(Bitmap.CompressFormat.JPEG, quality, it))
      if (small !== bitmap) small.recycle()
      it.toByteArray()
    }
  }

  fun matches(other: Frame, x: Int, y: Int): Boolean {
    if (area != other.area || !area.contains(x, y)) return false
    val around = Rect(x - 48, y - 48, x + 48, y + 48)
    if (!around.intersect(area)) return false
    val a = crop(around) ?: return false
    val b = other.crop(around) ?: return false
    return a.bitmap.sameAs(b.bitmap)
  }

  companion object {
    @RequiresApi(30)
    fun capture(service: AccessibilityService, screen: AgentScreen, done: (Frame?) -> Unit) {
      ScreenshotCapture.takeScreenshotByNode(service, screen.nodes.firstOrNull(),
        object : ScreenshotCapture.WindowOrFullScreenScreenshotCallback() {
          override fun onFailure(errorCode: Int) = done(null)

          override fun onSuccess(screenshot: AccessibilityService.ScreenshotResult) {
            super.onSuccess(screenshot)
            val image = bitmap ?: return done(null)
            val area = screen.bounds
            if (isCaptureByWindow) {
              done(if (image.width == area.width() && image.height == area.height()) Frame(image, area) else null)
            } else {
              done(Frame(image, Rect(0, 0, image.width, image.height)).crop(area))
            }
          }
        })
    }
  }
}
