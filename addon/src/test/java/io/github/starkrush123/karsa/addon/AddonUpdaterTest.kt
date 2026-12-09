package io.github.starkrush123.karsa.addon

import android.content.pm.PackageInstaller
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AddonUpdaterTest {
  private fun release(build: Int, vararg assets: String) =
    """{"tag_name": "v0.4.0", "body": "build: $build\n\n* Notes", "assets": [${
      assets.joinToString(",") { """{"name": "$it", "browser_download_url": "https://github.com/x/$it", "size": 700000}""" }
    }]}"""

  @Test
  fun aNewerBuildWithTheAddOnIsAnUpdate() {
    val result = AddonUpdater.parse(release(1300, "karsa.apk", "karsa-addon.apk"), 1250)
    assertEquals(
      AddonUpdater.Result.Available(AddonUpdater.Update("0.4.0", 1300, "https://github.com/x/karsa-addon.apk", 700000)),
      result,
    )
  }

  @Test
  fun theSameOrOlderBuildIsCurrent() {
    assertEquals(AddonUpdater.Result.Current, AddonUpdater.parse(release(1250, "karsa-addon.apk"), 1250))
    assertEquals(AddonUpdater.Result.Current, AddonUpdater.parse(release(1200, "karsa-addon.apk"), 1250))
  }

  @Test
  fun aReleaseWithoutTheAddOnIsCurrent() {
    assertEquals(AddonUpdater.Result.Current, AddonUpdater.parse(release(1300, "karsa.apk"), 1250))
  }

  @Test
  fun aReleaseWithoutABuildNumberFails() {
    assertEquals(AddonUpdater.Result.Failed, AddonUpdater.parse("""{"body": "Notes"}""", 1250))
    assertEquals(AddonUpdater.Result.Failed, AddonUpdater.parse("not json", 1250))
  }

  @Test
  fun isXiaomiHardware_matchesXiaomiSubBrandsOnly() {
    assertTrue(AddonUpdater.isXiaomiHardware(manufacturer = "Xiaomi", brand = "Xiaomi"))
    assertTrue(AddonUpdater.isXiaomiHardware(manufacturer = "Xiaomi", brand = "Redmi"))
    assertTrue(AddonUpdater.isXiaomiHardware(manufacturer = "Xiaomi", brand = "POCO"))
    assertFalse(AddonUpdater.isXiaomiHardware(manufacturer = "Google", brand = "google"))
  }

  @Test
  fun shouldFallbackToSystemInstaller_matchesSystemRejectionsOnly() {
    assertTrue(
      AddonUpdater.shouldFallbackToSystemInstaller(
        status = PackageInstaller.STATUS_FAILURE_ABORTED,
        statusMessage = "INSTALL_FAILED_ABORTED: Permission denied",
        userWasPrompted = false,
      )
    )
    assertTrue(
      AddonUpdater.shouldFallbackToSystemInstaller(
        status = PackageInstaller.STATUS_FAILURE_ABORTED,
        statusMessage = null,
        userWasPrompted = false,
      )
    )
    assertFalse(
      AddonUpdater.shouldFallbackToSystemInstaller(
        status = PackageInstaller.STATUS_FAILURE_ABORTED,
        statusMessage = null,
        userWasPrompted = true,
      )
    )
    assertFalse(
      AddonUpdater.shouldFallbackToSystemInstaller(
        status = PackageInstaller.STATUS_FAILURE_CONFLICT,
        statusMessage = "INSTALL_FAILED_UPDATE_INCOMPATIBLE",
        userWasPrompted = false,
      )
    )
  }
}
