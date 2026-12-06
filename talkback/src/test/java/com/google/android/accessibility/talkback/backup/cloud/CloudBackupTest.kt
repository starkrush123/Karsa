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

package com.google.android.accessibility.talkback.backup.cloud

import com.google.android.accessibility.talkback.backup.SettingsBackup
import com.google.android.accessibility.utils.SharedPreferencesUtils
import com.google.android.libraries.identity.googleid.GetSignInWithGoogleOption
import java.security.GeneralSecurityException
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class CloudBackupTest {

  @Test
  fun encryptDecrypt_roundTripAndRejectsWrongPassphrase() {
    val plaintext = """{"pref_gemini_api_key":"secret-token-123"}""".toByteArray(Charsets.UTF_8)
    val blob1 = CloudBackupCrypto.encrypt(plaintext, "correct-horse".toCharArray(), iterations = 100_000)
    val blob2 = CloudBackupCrypto.encrypt(plaintext, "correct-horse".toCharArray(), iterations = 100_000)

    assertEquals(CloudBackupCrypto.SALT_BYTES, blob1.salt.size)
    assertEquals(CloudBackupCrypto.IV_BYTES, blob1.iv.size)
    assertFalse(blob1.ciphertext.contentEquals(blob2.ciphertext))

    val decrypted = CloudBackupCrypto.decrypt(blob1, "correct-horse".toCharArray())
    assertArrayEquals(plaintext, decrypted)

    try {
      CloudBackupCrypto.decrypt(blob1, "wrong-passphrase".toCharArray())
      fail("Expected GeneralSecurityException for wrong passphrase")
    } catch (_: GeneralSecurityException) {
      // Expected authentication tag failure.
    }

    val tampered = blob1.copy(ciphertext = blob1.ciphertext.copyOf().also { it[0] = (it[0].toInt() xor 0xFF).toByte() })
    try {
      CloudBackupCrypto.decrypt(tampered, "correct-horse".toCharArray())
      fail("Expected GeneralSecurityException for tampered ciphertext")
    } catch (_: GeneralSecurityException) {
      // Expected authentication tag failure.
    }
  }

  @Test
  fun sha256Hex_producesKnownDigest() {
    assertEquals(
      "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855",
      CloudBackupCrypto.sha256Hex(ByteArray(0)),
    )
  }

  @Test
  fun slotId_isStableAndMatchesFirestoreRulesPattern() {
    val context = RuntimeEnvironment.getApplication()
    val first = CloudBackupPrefs.slotId(context)
    val second = CloudBackupPrefs.slotId(context)
    assertEquals(first, second)
    assertTrue(Regex("^[a-zA-Z0-9_-]{4,64}$").matches(first))
  }

  @Test
  fun exportAndImportCloudArchive_preservesSettingsAndKeepsLocalStateAndSecretsSeparate() {
    val context = RuntimeEnvironment.getApplication()
    val prefs = SharedPreferencesUtils.getSharedPreferences(context)
    prefs.edit()
      .putString("pref_speech_rate_key", "1.5")
      .putString("pref_gemini_api_key", "my-secret-key")
      .commit()
    val localSlotBefore = CloudBackupPrefs.slotId(context)

    val archive = SettingsBackup.exportCloudArchive(context)
    assertTrue(archive.isNotEmpty())

    val secretsJson = SettingsBackup.exportSecrets(context)
    assertNotNull(secretsJson)
    assertTrue(secretsJson!!.contains("my-secret-key"))
    assertFalse(secretsJson.contains("pref_speech_rate_key"))

    // Simulate a fresh reinstall with different settings and no API key.
    prefs.edit().clear().putString("pref_speech_rate_key", "1.0").commit()

    assertTrue(SettingsBackup.importCloudArchive(context, archive))
    assertEquals("1.5", prefs.getString("pref_speech_rate_key", null))
    assertNull(prefs.getString("pref_gemini_api_key", null))
    assertEquals(localSlotBefore, CloudBackupPrefs.slotId(context))

    // Now restore secrets separately.
    assertTrue(SettingsBackup.importSecrets(context, secretsJson))
    assertEquals("my-secret-key", prefs.getString("pref_gemini_api_key", null))
    assertNotEquals("1.0", prefs.getString("pref_speech_rate_key", null))
  }

  @Test
  fun buildGoogleSignInRequest_usesExplicitSignInWithGoogleOption() {
    val request = CloudBackupRepository.buildGoogleSignInRequest("test-web-client-id")
    assertEquals(1, request.credentialOptions.size)
    val option = request.credentialOptions.first()
    assertTrue(option is GetSignInWithGoogleOption)
    assertEquals("test-web-client-id", (option as GetSignInWithGoogleOption).serverClientId)
  }
}
