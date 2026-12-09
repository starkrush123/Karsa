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

package com.google.android.accessibility.talkback.remote

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.math.BigInteger
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import java.util.Calendar
import java.util.Date
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509TrustManager
import javax.security.auth.x500.X500Principal

/**
 * Manages TLS certificates for Karsa Remote: AndroidKeyStore self-signed certificates for the
 * local relay server, and system-CA plus TOFU SHA-256 verification for client connections.
 */
object RemoteCertificateManager {

  private const val ANDROID_KEYSTORE = "AndroidKeyStore"
  private const val LOCAL_SERVER_ALIAS = "karsa_remote_local_relay_v1"

  class UntrustedCertificateException(
    val hostPort: String,
    val sha256Hex: String,
    val subject: String,
    cause: Throwable? = null,
  ) : CertificateException("Untrusted certificate for $hostPort: $sha256Hex", cause)

  /** Ensures a self-signed RSA key pair exists in AndroidKeyStore and builds a server SSLContext. */
  fun createLocalServerSslContext(): SSLContext {
    val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
    if (!keyStore.containsAlias(LOCAL_SERVER_ALIAS)) {
      generateLocalServerKey(LOCAL_SERVER_ALIAS)
    }
    val kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm())
    kmf.init(keyStore, null)
    return SSLContext.getInstance("TLS").apply { init(kmf.keyManagers, null, SecureRandom()) }
  }

  /** Returns the SHA-256 fingerprint of the local relay server certificate, if generated. */
  fun getLocalServerFingerprint(): String? {
    return runCatching {
      val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
      val cert = keyStore.getCertificate(LOCAL_SERVER_ALIAS) as? X509Certificate ?: return null
      sha256Hex(cert)
    }.getOrNull()
  }

  private fun generateLocalServerKey(alias: String) {
    val start = Date()
    val end =
      Calendar.getInstance().apply {
        time = start
        add(Calendar.YEAR, 10)
      }.time
    val spec =
      KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_SIGN or KeyProperties.PURPOSE_DECRYPT)
        .setKeySize(2048)
        .setCertificateSubject(X500Principal("CN=Karsa Remote Local Relay"))
        .setCertificateSerialNumber(BigInteger(64, SecureRandom()).abs())
        .setCertificateNotBefore(start)
        .setCertificateNotAfter(end)
        .setDigests(KeyProperties.DIGEST_SHA256, KeyProperties.DIGEST_SHA512)
        .setSignaturePaddings(KeyProperties.SIGNATURE_PADDING_RSA_PKCS1)
        .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_RSA_PKCS1)
        .build()
    val generator = KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_RSA, ANDROID_KEYSTORE)
    generator.initialize(spec)
    generator.generateKeyPair()
  }

  /**
   * Builds a client SSLContext that trusts system CAs, saved TOFU fingerprints, or an optional
   * single-session fingerprint approved by the user.
   */
  fun createClientSslContext(
    context: Context,
    hostPort: String,
    sessionApprovedFingerprint: String? = null,
    onSystemCaVerified: ((Boolean) -> Unit)? = null,
  ): SSLContext {
    val systemTm = defaultTrustManager()
    val savedFingerprint = RemotePrefs.getTrustedFingerprint(context, hostPort)
    val trustManager =
      object : X509TrustManager {
        override fun checkClientTrusted(chain: Array<X509Certificate>, authType: String) {
          systemTm.checkClientTrusted(chain, authType)
        }

        override fun checkServerTrusted(chain: Array<X509Certificate>, authType: String) {
          if (chain.isEmpty()) throw CertificateException("Empty server certificate chain")
          val leaf = chain[0]
          val fingerprint = sha256Hex(leaf)
          try {
            systemTm.checkServerTrusted(chain, authType)
            onSystemCaVerified?.invoke(true)
            return
          } catch (caError: CertificateException) {
            onSystemCaVerified?.invoke(false)
            if (fingerprint.equals(savedFingerprint, ignoreCase = true) ||
              fingerprint.equals(sessionApprovedFingerprint, ignoreCase = true)
            ) {
              return
            }
            throw UntrustedCertificateException(
              hostPort = hostPort,
              sha256Hex = fingerprint,
              subject = leaf.subjectX500Principal.name,
              cause = caError,
            )
          }
        }

        override fun getAcceptedIssuers(): Array<X509Certificate> = systemTm.acceptedIssuers
      }
    return SSLContext.getInstance("TLS").apply {
      init(null, arrayOf(trustManager), SecureRandom())
    }
  }

  fun sha256Hex(cert: X509Certificate): String {
    val digest = MessageDigest.getInstance("SHA-256").digest(cert.encoded)
    return digest.joinToString("") { "%02x".format(it) }
  }

  fun formatFingerprint(sha256Hex: String): String =
    sha256Hex.uppercase().chunked(2).joinToString(":")

  private fun defaultTrustManager(): X509TrustManager {
    val tmf = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm())
    tmf.init(null as KeyStore?)
    return tmf.trustManagers.filterIsInstance<X509TrustManager>().first()
  }
}
