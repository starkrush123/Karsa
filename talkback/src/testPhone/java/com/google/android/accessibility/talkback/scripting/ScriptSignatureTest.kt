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

package com.google.android.accessibility.talkback.scripting

import com.google.android.accessibility.talkback.scripting.ScriptSignature.Status
import java.io.ByteArrayOutputStream
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import java.util.Base64
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Verifies script signing and tamper detection against EC P-256 keys. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ScriptSignatureTest {
  private val keyPair: KeyPair =
    KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1")) }.generateKeyPair()

  private val unsignedBody =
    """
    local manifest = {
      id = 'signed-test',
      name = 'Signed test',
      version = '1.0',
      author = 'Karsa',
      minApiVersion = 1,
      testedApiVersion = 2,
    }

    sf.speak('Hello')
    """
      .trimIndent() + "\n"

  private fun sign(files: Map<String, ByteArray>): String {
    val signer = Signature.getInstance("SHA256withECDSA")
    signer.initSign(keyPair.private)
    signer.update(ScriptSignature.signedBytes(files))
    return Base64.getEncoder().encodeToString(signer.sign())
  }

  private val signed: String by lazy {
    val sig = sign(mapOf(ScriptPackage.MAIN to unsignedBody.toByteArray()))
    "$unsignedBody${ScriptSignature.PREFIX}$sig\n"
  }

  private fun statusOf(source: String): Status {
    val pkg = ScriptPackage.read(source.toByteArray())
    return ScriptSignature.check(pkg.files, keyPair.public)
  }

  @Test
  fun aSignedScriptIsSigned() {
    assertEquals(Status.SIGNED, statusOf(signed))
  }

  @Test
  fun aChangedScriptIsChanged() {
    assertEquals(Status.CHANGED, statusOf(signed.replace("Hello", "Hullo")))
  }

  @Test
  fun codeAfterTheSignatureCountsAsAChange() {
    assertEquals(Status.CHANGED, statusOf(signed + "os.exit()\n"))
  }

  @Test
  fun anotherSignatureIsChanged() {
    val sigLine = signed.substringAfter(ScriptSignature.PREFIX).trim()
    val tampered = (if (sigLine.startsWith("A")) "B" else "A") + sigLine.drop(1)
    assertEquals(Status.CHANGED, statusOf(signed.replace(sigLine, tampered)))
  }

  @Test
  fun aScriptWithNoSignatureIsUnsigned() {
    assertEquals(Status.UNSIGNED, statusOf(signed.substringBefore(ScriptSignature.PREFIX)))
  }

  @Test
  fun aSignatureCoversEveryFileOfAZip() {
    val dataBytes = "hello".toByteArray()
    val sig =
      sign(
        mapOf(
          ScriptPackage.MAIN to unsignedBody.toByteArray(),
          "data.txt" to dataBytes,
        )
      )
    val signedMain = "$unsignedBody${ScriptSignature.PREFIX}$sig\n".toByteArray()
    val zipBytes =
      ByteArrayOutputStream().use { out ->
        ZipOutputStream(out).use { zip ->
          zip.putNextEntry(ZipEntry("pkg/main.lua"))
          zip.write(signedMain)
          zip.closeEntry()
          zip.putNextEntry(ZipEntry("pkg/data.txt"))
          zip.write(dataBytes)
          zip.closeEntry()
        }
        out.toByteArray()
      }

    val pkg = ScriptPackage.read(zipBytes)
    assertEquals(Status.SIGNED, ScriptSignature.check(pkg.files, keyPair.public))
    val changed = pkg.files + ("data.txt" to "hullo".toByteArray())
    assertEquals(Status.CHANGED, ScriptSignature.check(changed, keyPair.public))
    val added = pkg.files + ("more.lua" to "x = 1".toByteArray())
    assertEquals(Status.CHANGED, ScriptSignature.check(added, keyPair.public))
  }
}
