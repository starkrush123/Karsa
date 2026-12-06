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

import java.security.GeneralSecurityException
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

/** End-to-end AES-256-GCM encryption for optional API key cloud backups and SHA-256 hashing. */
object CloudBackupCrypto {
  const val SALT_BYTES = 16
  const val IV_BYTES = 12
  const val DEFAULT_ITERATIONS = 200_000
  private const val KEY_BITS = 256
  private const val GCM_TAG_BITS = 128

  data class EncryptedBlob(
    val ciphertext: ByteArray,
    val salt: ByteArray,
    val iv: ByteArray,
    val iterations: Int,
  )

  @Throws(GeneralSecurityException::class)
  fun encrypt(
    plaintext: ByteArray,
    passphrase: CharArray,
    iterations: Int = DEFAULT_ITERATIONS,
  ): EncryptedBlob {
    require(passphrase.isNotEmpty()) { "Passphrase must not be empty" }
    val random = SecureRandom()
    val salt = ByteArray(SALT_BYTES).also { random.nextBytes(it) }
    val iv = ByteArray(IV_BYTES).also { random.nextBytes(it) }
    val key = deriveKey(passphrase, salt, iterations)
    val cipher = Cipher.getInstance("AES/GCM/NoPadding")
    cipher.init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(GCM_TAG_BITS, iv))
    return EncryptedBlob(
      ciphertext = cipher.doFinal(plaintext),
      salt = salt,
      iv = iv,
      iterations = iterations,
    )
  }

  @Throws(GeneralSecurityException::class)
  fun decrypt(blob: EncryptedBlob, passphrase: CharArray): ByteArray {
    require(passphrase.isNotEmpty()) { "Passphrase must not be empty" }
    require(blob.salt.size == SALT_BYTES) { "Invalid salt length" }
    require(blob.iv.size == IV_BYTES) { "Invalid IV length" }
    require(blob.iterations in 100_000..1_000_000) { "Unsupported KDF iterations" }
    val key = deriveKey(passphrase, blob.salt, blob.iterations)
    val cipher = Cipher.getInstance("AES/GCM/NoPadding")
    cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(GCM_TAG_BITS, blob.iv))
    return cipher.doFinal(blob.ciphertext)
  }

  fun sha256Hex(bytes: ByteArray): String {
    val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
    val hex = CharArray(digest.size * 2)
    val alphabet = "0123456789abcdef"
    for (i in digest.indices) {
      val v = digest[i].toInt() and 0xFF
      hex[i * 2] = alphabet[v ushr 4]
      hex[i * 2 + 1] = alphabet[v and 0x0F]
    }
    return String(hex)
  }

  private fun deriveKey(passphrase: CharArray, salt: ByteArray, iterations: Int): SecretKeySpec {
    val spec = PBEKeySpec(passphrase, salt, iterations, KEY_BITS)
    return try {
      val factory = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
      SecretKeySpec(factory.generateSecret(spec).encoded, "AES")
    } finally {
      spec.clearPassword()
    }
  }
}
