package com.google.android.accessibility.talkback

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BootWarningTest {
  @Test
  fun onlyWarnWhenThePreviouslyActiveServiceIsOff() {
    assertTrue(BootWarning.shouldWarn(true, true, true))
    assertFalse(BootWarning.shouldWarn(true, true, false))
    assertFalse(BootWarning.shouldWarn(false, true, true))
    assertFalse(BootWarning.shouldWarn(true, false, true))
  }
}
