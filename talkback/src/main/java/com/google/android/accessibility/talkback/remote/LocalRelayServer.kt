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
import java.net.Inet4Address
import java.net.NetworkInterface
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLServerSocket
import javax.net.ssl.SSLSocket
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/**
 * Lightweight NVDA Remote v2 compatible TLS relay server for local Wi-Fi/LAN sessions.
 *
 * Accepts bounded clients, validates protocol_version and join frames, and broadcasts every
 * post-join JSON object with a "type" field to all other peers in the same channel.
 */
class LocalRelayServer(
  private val port: Int,
  private val sslContextProvider: () -> SSLContext = RemoteCertificateManager::createLocalServerSslContext,
) : Closeable {

  private val running = AtomicBoolean(false)
  private val nextClientId = AtomicInteger(1)
  private val clients = ConcurrentHashMap<Int, ClientConnection>()
  private val pingExecutor: ScheduledExecutorService =
    Executors.newSingleThreadScheduledExecutor { r ->
      Thread(r, "karsa-local-relay-ping").apply { isDaemon = true }
    }

  @Volatile private var serverSocket: SSLServerSocket? = null
  @Volatile var boundPort: Int = port
    private set

  private var acceptThread: Thread? = null

  @Throws(IOException::class)
  fun start() {
    if (!running.compareAndSet(false, true)) return
    val sslContext = sslContextProvider()
    val srv = sslContext.serverSocketFactory.createServerSocket(port) as SSLServerSocket
    srv.reuseAddress = true
    serverSocket = srv
    boundPort = srv.localPort

    pingExecutor.scheduleWithFixedDelay(::sendPings, PING_INTERVAL_SEC, PING_INTERVAL_SEC, TimeUnit.SECONDS)
    acceptThread =
      Thread(::acceptLoop, "karsa-local-relay-accept").apply {
        isDaemon = true
        start()
      }
  }

  override fun close() {
    if (!running.compareAndSet(true, false)) return
    pingExecutor.shutdownNow()
    runCatching { serverSocket?.close() }
    serverSocket = null
    for (client in clients.values) {
      client.close()
    }
    clients.clear()
  }

  private fun acceptLoop() {
    val srv = serverSocket ?: return
    while (running.get()) {
      try {
        val sock = srv.accept() as SSLSocket
        if (clients.size >= MAX_CLIENTS) {
          runCatching { sock.close() }
          continue
        }
        val id = nextClientId.getAndIncrement()
        val conn = ClientConnection(id, sock)
        clients[id] = conn
        conn.start()
      } catch (e: Exception) {
        if (running.get()) {
          LogUtils.w(TAG, "Local relay accept error: %s", e.message)
        }
        break
      }
    }
  }

  private fun sendPings() {
    val pingLine = RemoteProtocol.encodePing()
    for (client in clients.values) {
      client.sendLine(pingLine)
    }
  }

  private fun broadcastToChannel(channel: String, senderId: Int, payload: JSONObject) {
    val braille = payload.optString("type") == RemoteProtocol.TYPE_BRAILLE_INPUT ||
      payload.optString("type") == RemoteProtocol.TYPE_BRAILLE_STATE
    if (braille) {
      val recipient = clients.values.singleOrNull { it.id != senderId && it.channel == channel } ?: return
      recipient.sendLine(payload.put("origin", senderId).toString())
      return
    }
    payload.put("origin", senderId)
    val serialized = payload.toString()
    for (peer in clients.values) {
      if (peer.id != senderId && peer.channel == channel) {
        peer.sendLine(serialized)
      }
    }
  }

  private fun notifyClientLeft(departing: ClientConnection) {
    val ch = departing.channel ?: return
    val msg =
      JSONObject()
        .put("type", RemoteProtocol.TYPE_CLIENT_LEFT)
        .put("user_id", departing.id)
        .put("client", departing.asJson())
        .toString()
    for (peer in clients.values) {
      if (peer.id != departing.id && peer.channel == ch) {
        peer.sendLine(msg)
      }
    }
  }

  private inner class ClientConnection(
    val id: Int,
    private val socket: SSLSocket,
  ) : Closeable {
    @Volatile var channel: String? = null
    @Volatile var connectionType: String? = null
    @Volatile var protocolVersion: Int = 1

    private val writeLock = Any()
    private var out: BufferedOutputStream? = null

    fun start() {
      Thread(
          {
            try {
              socket.soTimeout = CLIENT_TIMEOUT_MS
              socket.tcpNoDelay = true
              socket.startHandshake()
              out = BufferedOutputStream(socket.outputStream, 4096)
              val input = BufferedInputStream(socket.inputStream, 4096)
              while (running.get() && !socket.isClosed) {
                val line = readBoundedLine(input) ?: break
                if (line.isEmpty()) continue
                handleLine(line)
              }
            } catch (_: Exception) {
              // Peer disconnected, handshake aborted, or socket closed concurrently.
            } finally {
              clients.remove(id)
              runCatching { notifyClientLeft(this) }
              runCatching { close() }
            }
          },
          "karsa-local-relay-client-$id",
        )
        .apply {
          isDaemon = true
          start()
        }
    }

    fun asJson(): JSONObject =
      JSONObject().put("id", id).put("connection_type", connectionType ?: JSONObject.NULL)

    fun sendLine(line: String) {
      synchronized(writeLock) {
        val stream = out ?: return
        try {
          stream.write(line.toByteArray(Charsets.UTF_8))
          stream.write('\n'.code)
          stream.flush()
        } catch (_: IOException) {
          close()
        }
      }
    }

    override fun close() {
      runCatching { socket.close() }
    }

    private fun handleLine(line: String) {
      val obj =
        try {
          JSONObject(line)
        } catch (_: JSONException) {
          return
        }
      val type = obj.optString("type", "")
      if (type.isEmpty()) return
      if (type == RemoteProtocol.TYPE_PING) return

      val currentChannel = channel
      if (currentChannel != null) {
        broadcastToChannel(currentChannel, id, obj)
        return
      }

      when (type) {
        RemoteProtocol.TYPE_PROTOCOL_VERSION -> {
          protocolVersion = obj.optInt("version", 1)
        }
        RemoteProtocol.TYPE_JOIN -> {
          val ch = obj.optString("channel", "").trim()
          if (ch.isEmpty()) {
            sendLine(JSONObject().put("type", RemoteProtocol.TYPE_ERROR).put("error", "invalid_parameters").toString())
            close()
            return
          }
          channel = ch
          connectionType = obj.optString("connection_type", "master")
          val existingPeers = JSONArray()
          val userIds = JSONArray()
          val joinNotify =
            JSONObject()
              .put("type", RemoteProtocol.TYPE_CLIENT_JOINED)
              .put("user_id", id)
              .put("client", asJson())
              .toString()
          for (peer in clients.values) {
            if (peer.id != id && peer.channel == ch) {
              existingPeers.put(peer.asJson())
              userIds.put(peer.id)
              peer.sendLine(joinNotify)
            }
          }
          val joined =
            JSONObject()
              .put("type", RemoteProtocol.TYPE_CHANNEL_JOINED)
              .put("channel", ch)
              .put("origin", id)
              .put("clients", existingPeers)
              .put("user_ids", userIds)
              .toString()
          sendLine(joined)
        }
      }
    }

    private fun readBoundedLine(input: BufferedInputStream): String? {
      val buffer = ByteArrayOutputStream(256)
      while (true) {
        val b = input.read()
        if (b == -1) return if (buffer.size() == 0) null else buffer.toString(Charsets.UTF_8.name())
        if (b == '\n'.code) return buffer.toString(Charsets.UTF_8.name()).trimEnd('\r')
        if (buffer.size() >= RemoteProtocol.MAX_FRAME_BYTES) {
          throw IOException("Client frame exceeded limit")
        }
        buffer.write(b)
      }
    }
  }

  companion object {
    private const val TAG = "LocalRelayServer"
    private const val MAX_CLIENTS = 8
    private const val PING_INTERVAL_SEC = 180L
    private const val CLIENT_TIMEOUT_MS = 360_000

    /** Returns the first non-loopback IPv4 address on Wi-Fi/LAN, or null when offline. */
    @JvmStatic
    fun findLocalIpv4Address(): String? {
      return runCatching {
        val interfaces = NetworkInterface.getNetworkInterfaces() ?: return null
        while (interfaces.hasMoreElements()) {
          val iface = interfaces.nextElement()
          if (!iface.isUp || iface.isLoopback) continue
          val addrs = iface.inetAddresses
          while (addrs.hasMoreElements()) {
            val addr = addrs.nextElement()
            if (addr is Inet4Address && !addr.isLoopbackAddress) {
              return addr.hostAddress
            }
          }
        }
        null
      }.getOrNull()
    }
  }
}
