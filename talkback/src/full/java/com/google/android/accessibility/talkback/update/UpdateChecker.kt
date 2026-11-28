/*
 * Copyright 2026 Backtalk contributors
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

package com.google.android.accessibility.talkback.update

import android.content.Context
import android.net.Network
import androidx.annotation.VisibleForTesting
import androidx.annotation.WorkerThread
import com.google.android.accessibility.talkback.BuildConfig
import com.google.android.accessibility.talkback.migration.AppIdMove
import com.google.android.accessibility.talkback.network.NetworkForeground
import com.google.android.accessibility.utils.FormFactorUtils
import com.google.android.libraries.accessibility.utils.log.LogUtils
import java.io.IOException
import java.io.StringReader
import java.net.HttpURLConnection
import java.net.URL
import javax.xml.parsers.DocumentBuilderFactory
import javax.xml.parsers.ParserConfigurationException
import org.json.JSONException
import org.json.JSONObject
import org.w3c.dom.Element
import org.xml.sax.InputSource

/** A stable release or development build that is newer than the running one. */
data class UpdateInfo(
  /** The build number, which counts the commits since Karsa began numbering its builds. */
  val build: Int,
  /** Where to download the APK. */
  val downloadUrl: String,
  /**
   * What is new: a stable release's notes, line by line, or for a development build the subjects
   * of the commits that are newer than the running build, newest first.
   */
  val changes: List<String>,
  /** True if the build is Karsa, which installs as a new app. */
  val move: Boolean = false,
  /** The GitHub API address of the APK, tried when [downloadUrl] fails. */
  val apiDownloadUrl: String? = null,
  /** The APK's size in bytes, or -1 when the release doesn't give it. */
  val size: Long = -1L,
)

/**
 * Checks GitHub for a newer stable release or development build, offering whichever has the higher
 * build number.
 *
 * Uses the GitHub REST API first and falls back to the public Atom feed and expanded assets pages
 * when the API is rate-limited or fails, so checks keep working past the anonymous API limit.
 */
object UpdateChecker {
  private const val TAG = "UpdateChecker"
  private const val REPO_WEB_PATH = "/starkrush123/Karsa"
  private const val WEB_BASE_URL = "https://github.com"
  private const val RELEASES_URL = "https://api.github.com/repos/starkrush123/Karsa/releases/"

  /** The latest stable release. */
  @VisibleForTesting internal const val STABLE_RELEASE_URL = RELEASES_URL + "latest"

  /** The rolling pre-release of development builds. */
  @VisibleForTesting internal const val DEV_RELEASE_URL = RELEASES_URL + "tags/dev"

  /** Latest stable release for app-ID migration checks. */
  private const val MOVE_RELEASE_URL = STABLE_RELEASE_URL

  private const val WEB_RELEASES_ATOM_URL = "$WEB_BASE_URL$REPO_WEB_PATH/releases.atom"
  private const val WEB_EXPANDED_ASSETS_URL = "$WEB_BASE_URL$REPO_WEB_PATH/releases/expanded_assets/"
  private const val WEB_LATEST_RELEASE_URL = "$WEB_BASE_URL$REPO_WEB_PATH/releases/latest"
  private const val HTTP_TOO_MANY_REQUESTS = 429

  /** The phone build. */
  @VisibleForTesting const val PHONE_APK_NAME = "karsa.apk"
  /** The watch build, so that a watch never installs the phone app. */
  @VisibleForTesting const val WATCH_APK_NAME = "karsa-wear.apk"
  /** Karsa's phone and watch builds, for the move from Backtalk Aaron. */
  @VisibleForTesting const val MOVE_PHONE_APK_NAME = PHONE_APK_NAME
  @VisibleForTesting const val MOVE_WATCH_APK_NAME = WATCH_APK_NAME
  private const val SHORT_HASH_LENGTH = 7
  private const val MAX_CHANGES = 50
  private const val TIMEOUT_MS = 30_000

  private val BUILD_LINE = Regex("""build:\s*(\d+)""")
  private val ATOM_COMMIT_ITEM =
    Regex("""<li[^>]*>\s*<a[^>]*>\s*<(?:tt|code)>([0-9a-f]{7,40})</(?:tt|code)>\s*</a>\s*""", RegexOption.IGNORE_CASE)
  private val HEADING_TAG = Regex("""<h[1-6][^>]*>(.*?)</h[1-6]>""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
  private val LIST_ITEM_TAG = Regex("""<li[^>]*>""", RegexOption.IGNORE_CASE)
  private val LINE_BREAK_TAG = Regex("""<br\s*/?>|</(?:p|div|li|ul|ol|blockquote|pre)>|<(?:p|ul|ol|div)[^>]*>""", RegexOption.IGNORE_CASE)
  private val HTML_TAG = Regex("""<[^>]+>""")
  private val NUMERIC_ENTITY = Regex("""&#(x?)([0-9a-fA-F]+);""")
  private val ASSET_HREF =
    Regex("""href=["'](?:https://github\.com)?($REPO_WEB_PATH/releases/download/([^/"']+)/([^"'/?#]+))["']""")

  internal data class ApiFetchResult(
    val releases: List<String>,
    val error: IOException? = null,
    val incomplete: Boolean = false,
  )

  internal data class AtomRelease(val tag: String, val lines: List<String>)

  private class HttpStatusException(val code: Int) : IOException("GitHub returned HTTP $code")

  @VisibleForTesting
  internal fun checkedReleaseUrls(): List<String> = listOf(STABLE_RELEASE_URL, DEV_RELEASE_URL)

  /**
   * Returns the newer build, or null if this build is current. This blocks on the network.
   *
   * @throws IOException if GitHub cannot be reached or returns an error.
   * @throws JSONException if the release is not in the expected format.
   */
  @WorkerThread
  fun check(context: Context): UpdateInfo? {
    if (context.packageName == AppIdMove.OLD_PACKAGE) {
      checkMove(context)?.let {
        return it
      }
    }
    var attempt = 0
    while (true) {
      try {
        return checkReleases(
          fetchApiReleases = { fetchApiReleases(context) },
          fetchAtomFeed = { fetchUrl(context, WEB_RELEASES_ATOM_URL, "application/atom+xml, application/xml") },
          fetchAssetsHtml = { tag ->
            fetchUrl(context, WEB_EXPANDED_ASSETS_URL + tag, "text/html")
          },
          fetchLatestWebTag = { fetchLatestWebTag(context) },
          currentBuild = BuildConfig.COMMIT_COUNT,
          currentHash = BuildConfig.COMMIT_HASH,
          apkName = apkName(),
        )
      } catch (e: ApkMissingException) {
        // CI replaces a development build's APK by deleting it and uploading the new one, which
        // takes a while; a check in between finds the release without it.
        if (attempt++ >= PUBLISHING_RETRIES) throw e
        Thread.sleep(PUBLISHING_WAIT_MS)
      }
    }
  }

  /** A release names a newer build without its APK: the build is being published. */
  class ApkMissingException(message: String) : JSONException(message)

  private const val PUBLISHING_RETRIES = 3
  private const val PUBLISHING_WAIT_MS = 20_000L

  @VisibleForTesting
  internal fun checkReleases(
    fetchApiReleases: () -> ApiFetchResult,
    fetchAtomFeed: () -> String?,
    fetchAssetsHtml: (tag: String) -> String?,
    fetchLatestWebTag: () -> String?,
    currentBuild: Int,
    currentHash: String,
    apkName: String = PHONE_APK_NAME,
  ): UpdateInfo? {
    val api = fetchApiReleases()
    if (!api.incomplete && api.error == null && api.releases.isNotEmpty()) {
      return newest(api.releases, currentBuild, currentHash, apkName)
    }
    val apiUpdates =
      api.releases.mapNotNull { parseRelease(it, currentBuild, currentHash, apkName) }
    val webUpdates =
      try {
        fetchWebUpdates(
          fetchAtomFeed,
          fetchAssetsHtml,
          fetchLatestWebTag,
          currentBuild,
          currentHash,
          apkName,
        )
      } catch (e: ApkMissingException) {
        if (apiUpdates.isNotEmpty()) return apiUpdates.maxByOrNull { it.build }
        throw e
      } catch (e: Exception) {
        if (api.releases.isNotEmpty()) return apiUpdates.maxByOrNull { it.build }
        throw (api.error ?: e)
      }
    return (apiUpdates + webUpdates).maxByOrNull { it.build }
  }

  private fun fetchApiReleases(context: Context): ApiFetchResult {
    val releases = mutableListOf<String>()
    var firstError: IOException? = null
    var incomplete = false
    for (url in checkedReleaseUrls()) {
      try {
        fetchRelease(context, url)?.let { releases.add(it) }
      } catch (e: HttpStatusException) {
        if (firstError == null) firstError = e
        incomplete = true
        // Rate-limited IPs are rejected by every API endpoint in the same quota window.
        if (e.code == HttpURLConnection.HTTP_FORBIDDEN || e.code == HTTP_TOO_MANY_REQUESTS) {
          break
        }
      } catch (e: IOException) {
        if (firstError == null) firstError = e
        incomplete = true
      }
    }
    return ApiFetchResult(releases, firstError, incomplete)
  }

  private fun fetchWebUpdates(
    fetchAtomFeed: () -> String?,
    fetchAssetsHtml: (tag: String) -> String?,
    fetchLatestWebTag: () -> String?,
    currentBuild: Int,
    currentHash: String,
    apkName: String,
  ): List<UpdateInfo> {
    val atom = fetchAtomFeed() ?: throw IOException("GitHub has no Karsa release")
    val entries = parseAtomEntries(atom)
    val buildEntries =
      entries.mapNotNull { entry ->
        val build = extractBuild(entry.lines) ?: return@mapNotNull null
        entry to build
      }
    if (buildEntries.isEmpty()) {
      throw IOException("GitHub has no Karsa release")
    }
    val newer = buildEntries.filter { (_, build) -> build > currentBuild }
    if (newer.isEmpty()) return emptyList()
    val hasNamedRelease = newer.any { (entry, _) -> entry.tag != "dev" }
    val latestTag = if (hasNamedRelease) fetchLatestWebTag() else null
    return newer.map { (entry, build) ->
      val assetsHtml = fetchAssetsHtml(entry.tag) ?: throw ApkMissingException("The release has no $apkName")
      val downloadUrl =
        parseExpandedAssetUrl(assetsHtml, entry.tag, apkName)
          ?: throw ApkMissingException("The release has no $apkName")
      val prerelease = entry.tag == "dev" || (latestTag != null && entry.tag != latestTag)
      buildUpdateInfo(
        build = build,
        lines = entry.lines,
        currentBuild = currentBuild,
        currentHash = currentHash,
        prerelease = prerelease,
        downloadUrl = downloadUrl,
      )
    }
  }

  /** Returns the newest of the [releases] that is newer than the running build, or null. */
  @VisibleForTesting
  fun newest(
    releases: List<String>,
    currentBuild: Int,
    currentHash: String,
    apkName: String = PHONE_APK_NAME,
  ): UpdateInfo? =
    releases.mapNotNull { parseRelease(it, currentBuild, currentHash, apkName) }.maxByOrNull {
      it.build
    }

  /**
   * Returns Karsa's latest release, whatever its build number, since Karsa is always the way
   * forward. Returns null if there is none yet or it cannot be read, so Backtalk Aaron still gets
   * updates of its own.
   */
  @WorkerThread
  private fun checkMove(context: Context): UpdateInfo? =
    try {
      fetchRelease(context, MOVE_RELEASE_URL)?.let {
        parseMove(it, BuildConfig.COMMIT_HASH, moveApkName())
      }
    } catch (e: Exception) {
      LogUtils.w(TAG, "Cannot check for Karsa: %s", e)
      null
    }

  /** Returns the release at [url] as JSON, or null if GitHub has no such release. */
  @WorkerThread
  private fun fetchRelease(context: Context, url: String): String? =
    fetchUrl(context, url, "application/vnd.github+json")

  @WorkerThread
  private fun fetchUrl(context: Context, url: String, accept: String): String? =
    NetworkForeground.run { fetchTextNow(context, url, accept) }

  @WorkerThread
  private fun fetchTextNow(context: Context, url: String, accept: String): String? {
    val connection = openConnection(context, url)
    try {
      connection.useCaches = false
      connection.setRequestProperty("Accept", accept)
      val code = connection.responseCode
      if (code == HttpURLConnection.HTTP_NOT_FOUND) {
        return null
      }
      if (code != HttpURLConnection.HTTP_OK) {
        throw HttpStatusException(code)
      }
      return connection.inputStream.bufferedReader().use { it.readText() }
    } finally {
      connection.disconnect()
    }
  }

  @WorkerThread
  private fun fetchLatestWebTag(context: Context): String? =
    NetworkForeground.run {
      val connection = openConnection(context, WEB_LATEST_RELEASE_URL)
      try {
        connection.useCaches = false
        connection.instanceFollowRedirects = false
        val code = connection.responseCode
        if (code in 300..399) {
          tagFromReleaseUrl(connection.getHeaderField("Location"))
        } else {
          null
        }
      } finally {
        connection.disconnect()
      }
    }

  /** Parses a Karsa release as a move, which is offered whatever its build. */
  @VisibleForTesting
  fun parseMove(
    json: String,
    currentHash: String,
    apkName: String = MOVE_PHONE_APK_NAME,
  ): UpdateInfo? = parseRelease(json, currentBuild = 0, currentHash, apkName)?.copy(move = true)

  /**
   * Opens a connection with the timeouts and user agent that GitHub requests should use, over
   * [network], or the default network if it is null.
   */
  fun openConnection(context: Context, url: String, network: Network? = null): HttpURLConnection {
    val connection =
      (network?.openConnection(URL(url)) ?: URL(url).openConnection()) as HttpURLConnection
    connection.connectTimeout = TIMEOUT_MS
    connection.readTimeout = TIMEOUT_MS
    connection.setRequestProperty("User-Agent", "Karsa/${versionName(context)}")
    return connection
  }

  private fun apkName(): String =
    if (FormFactorUtils.isAndroidWear()) WATCH_APK_NAME else PHONE_APK_NAME

  private fun moveApkName(): String =
    if (FormFactorUtils.isAndroidWear()) MOVE_WATCH_APK_NAME else MOVE_PHONE_APK_NAME

  @VisibleForTesting
  fun parseRelease(
    json: String,
    currentBuild: Int,
    currentHash: String,
    apkName: String = PHONE_APK_NAME,
  ): UpdateInfo? {
    val release = JSONObject(json)
    val lines = release.optString("body").lines().map { it.trim() }
    val build = extractBuild(lines) ?: throw JSONException("The release has no build number")
    if (build <= currentBuild) {
      return null
    }

    val assets = release.getJSONArray("assets")
    val asset =
      (0 until assets.length())
        .map { assets.getJSONObject(it) }
        .firstOrNull { it.optString("name") == apkName }
        ?: throw ApkMissingException("The release has no $apkName")
    val downloadUrl = asset.getString("browser_download_url")
    val apiDownloadUrl = asset.optString("url").takeIf { it.isNotEmpty() }
    val size = asset.optLong("size", -1L).takeIf { it > 0 } ?: -1L
    return buildUpdateInfo(
      build = build,
      lines = lines,
      currentBuild = currentBuild,
      currentHash = currentHash,
      prerelease = release.optBoolean("prerelease"),
      downloadUrl = downloadUrl,
      apiDownloadUrl = apiDownloadUrl,
      size = size,
    )
  }

  @VisibleForTesting
  internal fun parseAtomEntries(xml: String): List<AtomRelease> {
    val factory =
      DocumentBuilderFactory.newInstance().apply {
        isNamespaceAware = true
        try {
          setFeature("http://apache.org/xml/features/disallow-doctype-decl", true)
        } catch (_: ParserConfigurationException) {}
      }
    val document = factory.newDocumentBuilder().parse(InputSource(StringReader(xml)))
    val nodes = document.getElementsByTagName("entry")
    val entries = mutableListOf<AtomRelease>()
    for (i in 0 until nodes.length) {
      val entry = nodes.item(i) as? Element ?: continue
      val tag = firstTagFromLinks(entry) ?: continue
      val content = firstChildText(entry, "content").orEmpty()
      entries.add(AtomRelease(tag, atomContentLines(content)))
    }
    return entries
  }

  @VisibleForTesting
  internal fun parseExpandedAssetUrl(html: String, tag: String, apkName: String): String? =
    ASSET_HREF.findAll(html)
      .firstOrNull { match ->
        match.groupValues[2] == tag && match.groupValues[3] == apkName
      }
      ?.let { WEB_BASE_URL + it.groupValues[1] }

  private fun firstTagFromLinks(entry: Element): String? {
    val links = entry.getElementsByTagName("link")
    for (i in 0 until links.length) {
      val href = (links.item(i) as? Element)?.getAttribute("href")
      val tag = tagFromReleaseUrl(href)
      if (tag != null) return tag
    }
    return null
  }

  private fun firstChildText(entry: Element, tagName: String): String? =
    (entry.getElementsByTagName(tagName).item(0) as? Element)?.textContent

  private fun tagFromReleaseUrl(url: String?): String? {
    if (url.isNullOrEmpty() || !url.contains("/releases/tag/")) return null
    return url.substringAfter("/releases/tag/").substringBefore('?').substringBefore('#').ifEmpty {
      null
    }
  }

  private fun atomContentLines(html: String): List<String> {
    val structured =
      html
        .replace(HEADING_TAG) { "\n## ${it.groupValues[1]}\n" }
        .replace(ATOM_COMMIT_ITEM) { "\n- ${it.groupValues[1]} " }
        .replace(LIST_ITEM_TAG, "\n* ")
        .replace(LINE_BREAK_TAG, "\n")
        .replace(HTML_TAG, "")
    return unescapeHtml(structured).lines().map { it.trim() }.filter { it.isNotEmpty() }
  }

  private fun unescapeHtml(text: String): String =
    NUMERIC_ENTITY.replace(
        text
          .replace("&lt;", "<")
          .replace("&gt;", ">")
          .replace("&quot;", "\"")
          .replace("&#39;", "'")
          .replace("&apos;", "'")
          .replace("&nbsp;", " ")
      ) { match ->
        val radix = if (match.groupValues[1].isEmpty()) 10 else 16
        val code = match.groupValues[2].toIntOrNull(radix)
        if (code != null && Character.isValidCodePoint(code)) String(Character.toChars(code))
        else match.value
      }
      .replace("&amp;", "&")

  private fun extractBuild(lines: List<String>): Int? =
    lines.firstNotNullOfOrNull { BUILD_LINE.matchEntire(it)?.groupValues?.get(1)?.toIntOrNull() }

  private fun buildUpdateInfo(
    build: Int,
    lines: List<String>,
    currentBuild: Int,
    currentHash: String,
    prerelease: Boolean,
    downloadUrl: String,
    apiDownloadUrl: String? = null,
    size: Long = -1L,
  ): UpdateInfo {
    val commits = lines.filter { it.startsWith("- ") }.map { it.removePrefix("- ") }
    val shortHash = currentHash.take(SHORT_HASH_LENGTH)
    val currentIndex =
      if (shortHash.length == SHORT_HASH_LENGTH) {
        commits.indexOfFirst { it.substringBefore(' ') == shortHash }
      } else {
        -1
      }
    val newCommits =
      if (currentIndex >= 0) {
        commits.subList(0, currentIndex)
      } else {
        commits.take((build - currentBuild).coerceAtMost(MAX_CHANGES))
      }
    val notes = if (prerelease) emptyList() else writtenNotes(lines)
    return UpdateInfo(
      build,
      downloadUrl,
      notes.ifEmpty { newCommits.map { it.substringAfter(' ') } },
      apiDownloadUrl = apiDownloadUrl,
      size = size,
    )
  }

  /**
   * A stable release's written notes, without the build line, Markdown marks or any list of
   * commits, or nothing when it has none.
   */
  private fun writtenNotes(lines: List<String>): List<String> =
    lines
      .filterNot { it.isEmpty() || BUILD_LINE.matches(it) || it.startsWith("- ") }
      .takeWhile { !it.startsWith("Changes since") }
      .map { it.removePrefix("## ").removePrefix("* ") }

  private fun versionName(context: Context): String =
    try {
      context.packageManager.getPackageInfo(context.packageName, 0).versionName ?: ""
    } catch (e: Exception) {
      ""
    }
}
