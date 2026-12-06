package codes.t3.watch

import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketTimeoutException
import java.net.URI
import java.security.KeyPair
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import java.util.Locale
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SNIHostName
import javax.net.ssl.SSLPeerUnverifiedException
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory

internal class ActionUnconfirmed : Exception("The machine did not confirm the requested action.")

internal data class RpcCall(val method: String, val payload: JSONObject)

internal fun interface RpcSocketOpener {
  fun open(host: String, port: Int, connectTimeoutMs: Int): Socket
}

internal object WatchRpcPool {
  private const val CONNECT_TIMEOUT_MS = 7_000
  private const val REQUEST_TIMEOUT_MS = 15_000L
  private const val IDLE_TIMEOUT_MS = 30_000
  private const val LIVENESS_PING_THRESHOLD_MS = 3_000L
  private const val LIVENESS_PING_TIMEOUT_MS = 2_500L
  private const val MAX_MESSAGE_BYTES = 4 * 1024 * 1024
  private const val WS_MAGIC_GUID = "258EAFA5-E914-47DA-95CA-C5AB0DC85B11"

  private val random = SecureRandom()
  private val connections = ConcurrentHashMap<String, RpcConnection>()
  private val threadCounter = AtomicInteger(1)

  @Volatile
  internal var socketOpener: RpcSocketOpener = RpcSocketOpener(::openTlsSocket)

  fun request(
    origin: String,
    key: KeyPair,
    ticketProvider: () -> String,
    method: String,
    payload: JSONObject,
    idempotent: Boolean = false,
  ): JSONObject = requestBatch(
    origin,
    key,
    ticketProvider,
    listOf(RpcCall(method, payload)),
    idempotent,
  )[0]

  fun requestBatch(
    origin: String,
    key: KeyPair,
    ticketProvider: () -> String,
    calls: List<RpcCall>,
    idempotent: Boolean = false,
  ): List<JSONObject> {
    if (calls.isEmpty()) return emptyList()
    var attempt = 0
    while (true) {
      val (conn, reused) = acquire(origin, key, ticketProvider, idempotent)
      try {
        return conn.executeBatch(calls)
      } catch (error: StaleConnectionException) {
        conn.close(error)
        connections.remove(origin, conn)
        if (reused && attempt == 0) {
          attempt++
          continue
        }
        throw WatchIssue("Couldn’t connect to send the action. Check this machine’s HTTPS route.")
      } catch (error: Exception) {
        if (reused && idempotent && attempt == 0 && (error is ActionUnconfirmed || error is IOException)) {
          conn.close(error)
          connections.remove(origin, conn)
          attempt++
          continue
        }
        throw error
      }
    }
  }

  fun invalidate(origin: String) {
    connections.remove(origin)?.close(IOException("Session changed"))
  }

  fun closeAll() {
    val active = connections.values.toList()
    connections.clear()
    active.forEach { it.close(IOException("App paused")) }
  }

  private fun acquire(
    origin: String,
    key: KeyPair,
    ticketProvider: () -> String,
    idempotent: Boolean,
  ): Pair<RpcConnection, Boolean> {
    val existing = connections[origin]
    if (existing != null && existing.isAlive()) {
      if (idempotent || existing.ensureLive()) {
        return existing to true
      }
      connections.remove(origin, existing)
      existing.close(IOException("Stale socket"))
    }
    val ticket = ticketProvider()
    val created = connect(origin, key, ticket)
    val previous = connections.put(origin, created)
    if (previous != null && previous !== created) {
      previous.close(IOException("Replaced"))
    }
    return created to false
  }

  private fun connect(origin: String, key: KeyPair, ticket: String): RpcConnection {
    val path = "$origin/ws"
    val uri = URI(path)
    val rawHost = uri.host ?: throw WatchIssue("Use the machine’s HTTPS address.")
    val connectHost = rawHost.removeSurrounding("[", "]")
    val port = if (uri.port == -1) 443 else uri.port
    val hostHeader = if (uri.port == -1 || uri.port == 443) rawHost else "$rawHost:$port"
    val proof = dpopProof(key, "GET", uri, ticket)
    val requestTarget = "/ws?orchestrationProtocol=2&wsTicket=${urlEncode(ticket)}&dpop=${urlEncode(proof)}"

    val socket = try {
      socketOpener.open(connectHost, port, CONNECT_TIMEOUT_MS)
    } catch (_: Exception) {
      throw WatchIssue("Couldn’t connect to send the action. Check this machine’s HTTPS route.")
    }

    try {
      socket.tcpNoDelay = true
      socket.soTimeout = CONNECT_TIMEOUT_MS
      val input = BufferedInputStream(socket.getInputStream(), 8_192)
      val output = BufferedOutputStream(socket.getOutputStream(), 4_096)

      val keyBytes = ByteArray(16).also(random::nextBytes)
      val wsKey = Base64.getEncoder().encodeToString(keyBytes)
      val expectedAccept = Base64.getEncoder().encodeToString(
        MessageDigest.getInstance("SHA-1").digest((wsKey + WS_MAGIC_GUID).toByteArray(Charsets.US_ASCII)),
      )

      val handshake = StringBuilder(512)
        .append("GET ").append(requestTarget).append(" HTTP/1.1\r\n")
        .append("Host: ").append(hostHeader).append("\r\n")
        .append("Upgrade: websocket\r\n")
        .append("Connection: Upgrade\r\n")
        .append("Sec-WebSocket-Key: ").append(wsKey).append("\r\n")
        .append("Sec-WebSocket-Version: 13\r\n\r\n")
        .toString()
      output.write(handshake.toByteArray(Charsets.US_ASCII))
      output.flush()

      val statusLine = readHttpLine(input)
        ?: throw WatchIssue("Couldn’t connect to send the action. Check this machine’s HTTPS route.")
      val statusParts = statusLine.split(' ', limit = 3)
      if (statusParts.size < 2 || statusParts[1] != "101") {
        throw WatchIssue("Couldn’t connect to send the action. Check this machine’s HTTPS route.")
      }
      var accept: String? = null
      var upgradeOk = false
      var connectionOk = false
      while (true) {
        val line = readHttpLine(input)
          ?: throw WatchIssue("Couldn’t connect to send the action. Check this machine’s HTTPS route.")
        if (line.isEmpty()) break
        val colon = line.indexOf(':')
        if (colon <= 0) continue
        val name = line.substring(0, colon).trim().lowercase(Locale.ROOT)
        val value = line.substring(colon + 1).trim()
        when (name) {
          "sec-websocket-accept" -> accept = value
          "upgrade" -> upgradeOk = value.equals("websocket", ignoreCase = true)
          "connection" -> connectionOk = value.lowercase(Locale.ROOT).contains("upgrade")
        }
      }
      if (!upgradeOk || !connectionOk || accept != expectedAccept) {
        throw WatchIssue("Couldn’t connect to send the action. Check this machine’s HTTPS route.")
      }

      socket.soTimeout = IDLE_TIMEOUT_MS
      return RpcConnection(origin, socket, input, output).also { it.startReader() }
    } catch (error: WatchIssue) {
      runCatching { socket.close() }
      throw error
    } catch (_: Exception) {
      runCatching { socket.close() }
      throw WatchIssue("Couldn’t connect to send the action. Check this machine’s HTTPS route.")
    }
  }

  private fun openTlsSocket(host: String, port: Int, connectTimeoutMs: Int): Socket {
    val factory = SSLSocketFactory.getDefault() as SSLSocketFactory
    val socket = factory.createSocket() as SSLSocket
    try {
      socket.connect(InetSocketAddress(host, port), connectTimeoutMs)
      socket.soTimeout = connectTimeoutMs
      val params = socket.sslParameters
      params.endpointIdentificationAlgorithm = "HTTPS"
      if (!isIpLiteral(host)) {
        params.serverNames = listOf(SNIHostName(host))
      }
      socket.sslParameters = params
      socket.startHandshake()
      if (!HttpsURLConnection.getDefaultHostnameVerifier().verify(host, socket.session)) {
        throw SSLPeerUnverifiedException("Hostname mismatch for $host")
      }
      return socket
    } catch (error: Exception) {
      runCatching { socket.close() }
      throw error
    }
  }

  private fun isIpLiteral(host: String): Boolean {
    if (host.indexOf(':') >= 0) return true
    var dots = 0
    for (i in 0 until host.length) {
      val c = host[i]
      if (c == '.') dots++ else if (c !in '0'..'9') return false
    }
    return dots == 3
  }

  private fun readHttpLine(input: InputStream): String? {
    val line = StringBuilder(64)
    var prev = -1
    while (true) {
      val b = input.read()
      if (b == -1) return if (line.isEmpty()) null else line.toString()
      if (b == '\n'.code) {
        if (prev == '\r'.code && line.isNotEmpty()) line.setLength(line.length - 1)
        return line.toString()
      }
      if (line.length >= 8_192) throw IOException("HTTP header too long")
      line.append(b.toChar())
      prev = b
    }
  }

  private class StaleConnectionException : IOException()

  private class RpcConnection(
    private val origin: String,
    private val socket: Socket,
    private val input: BufferedInputStream,
    private val output: BufferedOutputStream,
  ) {
    private val writeLock = Any()
    private val closed = AtomicBoolean(false)
    private val nextId = AtomicLong(1)
    private val pending = ConcurrentHashMap<String, CompletableFuture<JSONObject>>()

    @Volatile
    private var lastActivityMs = System.currentTimeMillis()

    @Volatile
    private var pongFuture: CompletableFuture<Unit>? = null

    fun isAlive(): Boolean = !closed.get() && !socket.isClosed

    fun ensureLive(): Boolean {
      if (!isAlive()) return false
      if (System.currentTimeMillis() - lastActivityMs <= LIVENESS_PING_THRESHOLD_MS) return true
      val waiter = CompletableFuture<Unit>()
      pongFuture = waiter
      return try {
        sendFrame(0x9, ByteArray(0))
        waiter.get(LIVENESS_PING_TIMEOUT_MS, TimeUnit.MILLISECONDS)
        true
      } catch (_: Exception) {
        false
      } finally {
        if (pongFuture === waiter) pongFuture = null
      }
    }

    fun startReader() {
      Thread(::readLoop, "t3-ws-${threadCounter.getAndIncrement()}").apply {
        isDaemon = true
        start()
      }
    }

    fun executeBatch(calls: List<RpcCall>): List<JSONObject> {
      if (!isAlive()) throw StaleConnectionException()
      val ids = ArrayList<String>(calls.size)
      val futures = ArrayList<CompletableFuture<JSONObject>>(calls.size)
      var submitted = false
      try {
        for (call in calls) {
          val id = nextId.getAndIncrement().toString()
          val future = CompletableFuture<JSONObject>()
          pending[id] = future
          ids.add(id)
          futures.add(future)
        }
        synchronized(writeLock) {
          if (!isAlive()) throw StaleConnectionException()
          for (i in calls.indices) {
            val call = calls[i]
            val frame = JSONObject()
              .put("_tag", "Request")
              .put("tag", call.method)
              .put("id", ids[i])
              .put("headers", JSONArray())
              .put("payload", call.payload)
            writeMaskedFrame(0x1, frame.toString().toByteArray(Charsets.UTF_8))
          }
          output.flush()
          submitted = true
        }
      } catch (error: StaleConnectionException) {
        ids.forEach(pending::remove)
        throw error
      } catch (error: Exception) {
        ids.forEach(pending::remove)
        close(error)
        if (!submitted) throw StaleConnectionException()
        throw ActionUnconfirmed()
      }

      val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(REQUEST_TIMEOUT_MS)
      val results = ArrayList<JSONObject>(futures.size)
      try {
        for (future in futures) {
          val remaining = (deadline - System.nanoTime()).coerceAtLeast(1L)
          results.add(future.get(remaining, TimeUnit.NANOSECONDS))
        }
        return results
      } catch (_: TimeoutException) {
        close(TimeoutException())
        throw ActionUnconfirmed()
      } catch (failure: ExecutionException) {
        throw (failure.cause as? Exception ?: ActionUnconfirmed())
      } finally {
        ids.forEach(pending::remove)
      }
    }

    private fun readLoop() {
      var fragmentBuf: ByteArrayOutputStream? = null
      try {
        while (!closed.get()) {
          val b0 = try {
            input.read()
          } catch (_: SocketTimeoutException) {
            if (pending.isEmpty() && pongFuture == null) break
            continue
          }
          if (b0 == -1) break
          val b1 = input.read()
          if (b1 == -1) break

          val fin = (b0 and 0x80) != 0
          if ((b0 and 0x70) != 0) throw IOException("Unsupported WebSocket RSV bits")
          val opcode = b0 and 0x0F
          val masked = (b1 and 0x80) != 0
          val len7 = b1 and 0x7F
          val length: Int = when {
            len7 < 126 -> len7
            len7 == 126 -> ((readByte() shl 8) or readByte())
            else -> {
              var len64 = 0L
              repeat(8) { len64 = (len64 shl 8) or readByte().toLong() }
              if (len64 < 0 || len64 > MAX_MESSAGE_BYTES) throw IOException("Frame too large")
              len64.toInt()
            }
          }
          if (length > MAX_MESSAGE_BYTES) throw IOException("Frame too large")
          val mask = if (masked) ByteArray(4).also(::readFully) else null
          val payload = ByteArray(length)
          if (length > 0) {
            readFully(payload)
            if (mask != null) {
              for (i in 0 until length) {
                payload[i] = (payload[i].toInt() xor mask[i and 3].toInt()).toByte()
              }
            }
          }
          lastActivityMs = System.currentTimeMillis()

          when (opcode) {
            0x8 -> break
            0x9 -> sendFrame(0xA, payload)
            0xA -> pongFuture?.complete(Unit)
            0x1 -> {
              if (fin) {
                fragmentBuf = null
                handleText(String(payload, Charsets.UTF_8))
              } else {
                val buf = ByteArrayOutputStream(length.coerceAtLeast(256))
                buf.write(payload)
                fragmentBuf = buf
              }
            }
            0x0 -> {
              val buf = fragmentBuf ?: throw IOException("Unexpected continuation frame")
              if (buf.size() + length > MAX_MESSAGE_BYTES) throw IOException("Message too large")
              buf.write(payload)
              if (fin) {
                fragmentBuf = null
                handleText(buf.toString("UTF-8"))
              }
            }
          }
        }
      } catch (_: Exception) {
        // Handled by finally cleanup below.
      } finally {
        close(ActionUnconfirmed())
      }
    }

    private fun handleText(text: String) {
      if (text.length > MAX_MESSAGE_BYTES) {
        close(ActionUnconfirmed())
        return
      }
      val result = runCatching { JSONObject(text) }.getOrNull() ?: return
      when (result.optString("_tag")) {
        "Ping" -> sendFrame(0x1, PONG_BYTES)
        "Exit" -> {
          val future = pending.remove(result.optString("requestId")) ?: return
          val exit = result.optJSONObject("exit")
          if (exit?.optString("_tag") == "Success") {
            future.complete(exit.optJSONObject("value") ?: JSONObject())
          } else {
            future.completeExceptionally(
              WatchIssue("The machine refused this request. Check access and refresh."),
            )
          }
        }
      }
    }

    private fun sendFrame(opcode: Int, payload: ByteArray) {
      synchronized(writeLock) {
        if (closed.get()) return
        writeMaskedFrame(opcode, payload)
        output.flush()
      }
    }

    private fun writeMaskedFrame(opcode: Int, payload: ByteArray) {
      output.write(0x80 or opcode)
      val len = payload.size
      when {
        len <= 125 -> output.write(0x80 or len)
        len <= 65_535 -> {
          output.write(0x80 or 126)
          output.write((len ushr 8) and 0xFF)
          output.write(len and 0xFF)
        }
        else -> {
          output.write(0x80 or 127)
          val len64 = len.toLong()
          for (shift in 56 downTo 0 step 8) {
            output.write(((len64 ushr shift) and 0xFF).toInt())
          }
        }
      }
      val mask = ByteArray(4).also(random::nextBytes)
      output.write(mask)
      if (len > 0) {
        val masked = ByteArray(len)
        for (i in 0 until len) {
          masked[i] = (payload[i].toInt() xor mask[i and 3].toInt()).toByte()
        }
        output.write(masked)
      }
    }

    private fun readByte(): Int {
      val b = input.read()
      if (b == -1) throw EOFException()
      return b
    }

    private fun readFully(target: ByteArray) {
      var offset = 0
      while (offset < target.size) {
        val read = input.read(target, offset, target.size - offset)
        if (read == -1) throw EOFException()
        offset += read
      }
    }

    fun close(reason: Throwable) {
      if (!closed.compareAndSet(false, true)) return
      connections.remove(origin, this)
      runCatching { socket.close() }
      pongFuture?.completeExceptionally(reason)
      val failure = if (reason is WatchIssue) reason else ActionUnconfirmed()
      pending.values.forEach { it.completeExceptionally(failure) }
      pending.clear()
    }
  }

  private val PONG_BYTES = """{"_tag":"Pong"}""".toByteArray(Charsets.UTF_8)
}
