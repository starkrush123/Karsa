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

import com.google.android.libraries.accessibility.utils.log.LogUtils
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.IOException
import java.net.InetSocketAddress
import java.security.cert.X509Certificate
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.atomic.AtomicBoolean
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLHandshakeException
import javax.net.ssl.SSLSocket

/**
 * TLS newline-delimited JSON transport for NVDA Remote v2 sessions.
 *
 * Uses a bounded outbound queue and bounded line reader so slow networks or malformed peers cannot
 * grow memory without limit.
 */
class RemoteTlsTransport(
  private val host: String,
  private val port: Int,
  private val sslContextFactory: (onSystemCaVerified: (Boolean) -> Unit) -> SSLContext,
  private val trustedFingerprint: String?,
  private val listener: Listener,
) : Closeable {

  interface Listener {
    fun onConnected()

    fun onMessage(message: RemoteProtocol.Message)

    fun onUntrustedCertificate(hostPort: String, sha256Hex: String, subject: String)

    fun onDisconnected(reason: String?, unexpected: Boolean)
  }

  private val running = AtomicBoolean(false)
  private val closedByUser = AtomicBoolean(false)
  private val outbound = ArrayBlockingQueue<String>(MAX_OUTBOUND_QUEUE)

  @Volatile private var socket: SSLSocket? = null
  private var ioThread: Thread? = null
  private var writerThread: Thread? = null

  fun start() {
    if (!running.compareAndSet(false, true)) return
    closedByUser.set(false)
    ioThread =
      Thread(::runReader, "karsa-remote-rx").apply {
        isDaemon = true
        start()
      }
  }

  /** Enqueues one JSON frame. When [droppable] is true, drops instead of blocking when congested. */
  fun send(jsonLine: String, droppable: Boolean = false): Boolean {
    if (!running.get()) return false
    if (outbound.offer(jsonLine)) return true
    if (droppable) return false
    outbound.poll()
    return outbound.offer(jsonLine)
  }

  override fun close() {
    closedByUser.set(true)
    running.set(false)
    outbound.clear()
    runCatching { socket?.close() }
    writerThread?.interrupt()
    ioThread?.interrupt()
  }

  private fun runReader() {
    var unexpected = false
    var reason: String? = null
    try {
      var verifiedBySystemCa = false
      val sslContext = sslContextFactory { verifiedBySystemCa = it }
      val sslSocket = sslContext.socketFactory.createSocket() as SSLSocket
      socket = sslSocket
      sslSocket.soTimeout = READ_TIMEOUT_MS
      sslSocket.keepAlive = true
      sslSocket.tcpNoDelay = true
      sslSocket.connect(InetSocketAddress(host, port), CONNECT_TIMEOUT_MS)
      sslSocket.startHandshake()

      // SSLSocket does not perform hostname verification on its own.
      if (verifiedBySystemCa && !HttpsURLConnection.getDefaultHostnameVerifier().verify(host, sslSocket.session)) {
        val peerCert = sslSocket.session.peerCertificates.firstOrNull() as? X509Certificate
        val fp = peerCert?.let { RemoteCertificateManager.sha256Hex(it) }.orEmpty()
        if (fp.isEmpty() || !fp.equals(trustedFingerprint, ignoreCase = true)) {
          throw RemoteCertificateManager.UntrustedCertificateException(
            hostPort = "$host:$port",
            sha256Hex = fp,
            subject = peerCert?.subjectX500Principal?.name ?: host,
          )
        }
      }

      startWriter(sslSocket)
      listener.onConnected()

      val input = BufferedInputStream(sslSocket.inputStream, 8192)
      while (running.get()) {
        val line = readBoundedLine(input) ?: break
        if (line.isEmpty()) continue
        val msg = RemoteProtocol.decode(line) ?: continue
        if (msg is RemoteProtocol.Message.Ping) {
          send(RemoteProtocol.encodePing(), droppable = true)
          continue
        }
        listener.onMessage(msg)
      }
      unexpected = !closedByUser.get()
    } catch (e: Throwable) {
      val untrusted = findUntrustedCause(e)
      if (untrusted != null) {
        listener.onUntrustedCertificate(untrusted.hostPort, untrusted.sha256Hex, untrusted.subject)
        return
      }
      unexpected = !closedByUser.get()
      reason = e.message ?: e.javaClass.simpleName
      if (unexpected) {
        LogUtils.w(TAG, "Transport disconnected: %s", reason)
      }
    } finally {
      running.set(false)
      runCatching { socket?.close() }
      writerThread?.interrupt()
      runCatching { listener.onDisconnected(reason, unexpected) }
    }
  }

  private fun startWriter(sslSocket: SSLSocket) {
    writerThread =
      Thread(
          {
            try {
              val out = BufferedOutputStream(sslSocket.outputStream, 8192)
              while (running.get()) {
                val frame = outbound.take()
                out.write(frame.toByteArray(Charsets.UTF_8))
                out.write('\n'.code)
                out.flush()
              }
            } catch (_: InterruptedException) {
              // Normal shutdown.
            } catch (e: Exception) {
              if (!closedByUser.get()) {
                LogUtils.w(TAG, "Writer failed: %s", e.message)
                runCatching { sslSocket.close() }
              }
            }
          },
          "karsa-remote-tx",
        )
        .apply {
          isDaemon = true
          start()
        }
  }

  private fun readBoundedLine(input: BufferedInputStream): String? {
    val buffer = ByteArrayOutputStream(256)
    while (true) {
      val b = input.read()
      if (b == -1) {
        return if (buffer.size() == 0) null else buffer.toString(Charsets.UTF_8.name())
      }
      if (b == '\n'.code) {
        return buffer.toString(Charsets.UTF_8.name()).trimEnd('\r')
      }
      if (buffer.size() >= RemoteProtocol.MAX_FRAME_BYTES) {
        throw IOException("Frame exceeded maximum size of ${RemoteProtocol.MAX_FRAME_BYTES} bytes")
      }
      buffer.write(b)
    }
  }

  private fun findUntrustedCause(error: Throwable?): RemoteCertificateManager.UntrustedCertificateException? {
    var current: Throwable? = error
    var depth = 0
    while (current != null && depth < 10) {
      if (current is RemoteCertificateManager.UntrustedCertificateException) return current
      if (current is SSLHandshakeException && current.cause is RemoteCertificateManager.UntrustedCertificateException) {
        return current.cause as RemoteCertificateManager.UntrustedCertificateException
      }
      current = current.cause
      depth++
    }
    return null
  }

  companion object {
    private const val TAG = "RemoteTlsTransport"
    private const val MAX_OUTBOUND_QUEUE = 256
    private const val CONNECT_TIMEOUT_MS = 10_000
    // NVDA relays ping every 300 seconds; allow 360 seconds before treating the socket as stale.
    private const val READ_TIMEOUT_MS = 360_000
  }
}
