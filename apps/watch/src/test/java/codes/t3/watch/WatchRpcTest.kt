package codes.t3.watch

import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.EOFException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.spec.ECGenParameterSpec
import java.util.Base64
import java.util.concurrent.atomic.AtomicInteger

class WatchRpcTest {
  private val key = KeyPairGenerator.getInstance("EC").run {
    initialize(ECGenParameterSpec("secp256r1"))
    generateKeyPair()
  }

  @After
  fun tearDown() {
    WatchRpcPool.closeAll()
  }

  @Test
  fun multiplexesBatchCallsHandlesFragmentedFramesPingsAndReusesConnection() {
    val connectionsAccepted = AtomicInteger(0)
    val ticketFetches = AtomicInteger(0)
    val server = ServerSocket(0)
    val serverThread = Thread {
      try {
        while (!server.isClosed) {
          val client = server.accept()
          connectionsAccepted.incrementAndGet()
          handleMockWsClient(client)
        }
      } catch (_: Exception) {
        // Server closed at end of test.
      }
    }.apply { isDaemon = true; start() }

    try {
      WatchRpcPool.socketOpener = RpcSocketOpener { _, port, timeout ->
        Socket().apply { connect(InetSocketAddress("127.0.0.1", port), timeout) }
      }
      val origin = "https://127.0.0.1:${server.localPort}"

      // Batch two concurrent RPCs over ONE WebSocket connection.
      val batch = WatchRpcPool.requestBatch(
        origin = origin,
        key = key,
        ticketProvider = { "ticket-${ticketFetches.incrementAndGet()}" },
        calls = listOf(
          RpcCall("server.getConfig", JSONObject()),
          RpcCall("server.getUsageSummary", JSONObject().put("sinceDay", "2026-12-06")),
        ),
        idempotent = true,
      )
      assertEquals(2, batch.size)
      assertEquals("ok-config", batch[0].getString("kind"))
      assertEquals("ok-usage-fragmented", batch[1].getString("kind"))
      assertEquals(1, connectionsAccepted.get())
      assertEquals(1, ticketFetches.get())

      // Subsequent RPC reuses the already-open pooled WebSocket with zero new tickets/handshakes!
      val third = WatchRpcPool.request(
        origin = origin,
        key = key,
        ticketProvider = { "ticket-${ticketFetches.incrementAndGet()}" },
        method = "orchestration.dispatchCommand",
        payload = JSONObject().put("type", "thread.settle"),
        idempotent = false,
      )
      assertEquals("ok-dispatch", third.getString("kind"))
      assertEquals(1, connectionsAccepted.get())
      assertEquals(1, ticketFetches.get())

      // Invalidating the origin closes the pooled socket and forces a fresh ticket next time.
      WatchRpcPool.invalidate(origin)
      val fourth = WatchRpcPool.request(
        origin = origin,
        key = key,
        ticketProvider = { "ticket-${ticketFetches.incrementAndGet()}" },
        method = "server.getConfig",
        payload = JSONObject(),
        idempotent = true,
      )
      assertEquals("ok-config", fourth.getString("kind"))
      assertEquals(2, connectionsAccepted.get())
      assertEquals(2, ticketFetches.get())
    } finally {
      WatchRpcPool.closeAll()
      server.close()
      serverThread.join(1_000)
    }
  }

  @Test
  fun rejectsInvalidWebSocketAcceptHeader() {
    val server = ServerSocket(0)
    val serverThread = Thread {
      runCatching {
        server.accept().use { client ->
          val input = BufferedInputStream(client.getInputStream())
          readHttpHeaders(input)
          client.getOutputStream().write(
            (
              "HTTP/1.1 101 Switching Protocols\r\n" +
                "Upgrade: websocket\r\n" +
                "Connection: Upgrade\r\n" +
                "Sec-WebSocket-Accept: wrong-accept-value\r\n\r\n"
              ).toByteArray(Charsets.US_ASCII),
          )
          client.getOutputStream().flush()
        }
      }
    }.apply { isDaemon = true; start() }

    try {
      WatchRpcPool.socketOpener = RpcSocketOpener { _, port, timeout ->
        Socket().apply { connect(InetSocketAddress("127.0.0.1", port), timeout) }
      }
      val origin = "https://127.0.0.1:${server.localPort}"
      val err = assertThrows(WatchIssue::class.java) {
        WatchRpcPool.request(origin, key, { "ticket" }, "server.getConfig", JSONObject(), idempotent = true)
      }
      assertTrue(err.message.orEmpty().contains("Couldn’t connect"))
    } finally {
      WatchRpcPool.closeAll()
      server.close()
      serverThread.join(1_000)
    }
  }

  private fun handleMockWsClient(client: Socket) {
    client.use { socket ->
      val input = BufferedInputStream(socket.getInputStream())
      val output = BufferedOutputStream(socket.getOutputStream())
      val headers = readHttpHeaders(input)
      val wsKey = checkNotNull(headers["sec-websocket-key"])
      val accept = Base64.getEncoder().encodeToString(
        MessageDigest.getInstance("SHA-1")
          .digest((wsKey + "258EAFA5-E914-47DA-95CA-C5AB0DC85B11").toByteArray(Charsets.US_ASCII)),
      )
      output.write(
        (
          "HTTP/1.1 101 Switching Protocols\r\n" +
            "Upgrade: websocket\r\n" +
            "Connection: Upgrade\r\n" +
            "Sec-WebSocket-Accept: $accept\r\n\r\n"
          ).toByteArray(Charsets.US_ASCII),
      )
      output.flush()

      while (true) {
        val (opcode, text) = readMaskedClientFrame(input) ?: break
        if (opcode == 0x9) {
          writeServerFrame(output, 0xA, text.toByteArray(Charsets.UTF_8), fin = true)
          continue
        }
        if (opcode == 0x8) break
        if (opcode != 0x1) continue
        val msg = JSONObject(text)
        if (msg.optString("_tag") == "Pong") continue
        val id = msg.getString("id")
        when (msg.getString("tag")) {
          "server.getConfig" -> {
            // Send a JSON Ping first to verify client replies Pong cleanly.
            writeServerFrame(output, 0x1, """{"_tag":"Ping"}""".toByteArray(Charsets.UTF_8), fin = true)
            val reply = """{"_tag":"Exit","requestId":"$id","exit":{"_tag":"Success","value":{"kind":"ok-config"}}}"""
            writeServerFrame(output, 0x1, reply.toByteArray(Charsets.UTF_8), fin = true)
          }
          "server.getUsageSummary" -> {
            // Send fragmented response across 2 frames with an interleaved RFC 6455 Ping!
            val reply = """{"_tag":"Exit","requestId":"$id","exit":{"_tag":"Success","value":{"kind":"ok-usage-fragmented"}}}"""
            val bytes = reply.toByteArray(Charsets.UTF_8)
            val mid = bytes.size / 2
            writeServerFrame(output, 0x1, bytes.copyOfRange(0, mid), fin = false)
            writeServerFrame(output, 0x9, "hb".toByteArray(Charsets.UTF_8), fin = true)
            writeServerFrame(output, 0x0, bytes.copyOfRange(mid, bytes.size), fin = true)
          }
          "orchestration.dispatchCommand" -> {
            val reply = """{"_tag":"Exit","requestId":"$id","exit":{"_tag":"Success","value":{"kind":"ok-dispatch"}}}"""
            writeServerFrame(output, 0x1, reply.toByteArray(Charsets.UTF_8), fin = true)
          }
        }
      }
    }
  }

  private fun readHttpHeaders(input: InputStream): Map<String, String> {
    val map = LinkedHashMap<String, String>()
    fun readLine(): String {
      val sb = StringBuilder()
      while (true) {
        val b = input.read()
        if (b == -1) throw EOFException()
        if (b == '\n'.code) {
          if (sb.isNotEmpty() && sb[sb.length - 1] == '\r') sb.setLength(sb.length - 1)
          return sb.toString()
        }
        sb.append(b.toChar())
      }
    }
    readLine() // request line
    while (true) {
      val line = readLine()
      if (line.isEmpty()) break
      val idx = line.indexOf(':')
      if (idx > 0) map[line.substring(0, idx).trim().lowercase()] = line.substring(idx + 1).trim()
    }
    return map
  }

  private fun readMaskedClientFrame(input: InputStream): Pair<Int, String>? {
    val b0 = input.read()
    if (b0 == -1) return null
    val b1 = input.read()
    if (b1 == -1) return null
    val opcode = b0 and 0x0F
    assertTrue("Client frames must be masked per RFC 6455", (b1 and 0x80) != 0)
    val len7 = b1 and 0x7F
    val len = when {
      len7 < 126 -> len7
      len7 == 126 -> (input.read() shl 8) or input.read()
      else -> throw UnsupportedOperationException()
    }
    val mask = ByteArray(4).also { readFully(input, it) }
    val payload = ByteArray(len).also { readFully(input, it) }
    for (i in 0 until len) payload[i] = (payload[i].toInt() xor mask[i and 3].toInt()).toByte()
    return opcode to String(payload, Charsets.UTF_8)
  }

  private fun readFully(input: InputStream, buf: ByteArray) {
    var off = 0
    while (off < buf.size) {
      val r = input.read(buf, off, buf.size - off)
      if (r == -1) throw EOFException()
      off += r
    }
  }

  private fun writeServerFrame(output: OutputStream, opcode: Int, payload: ByteArray, fin: Boolean) {
    output.write((if (fin) 0x80 else 0) or opcode)
    if (payload.size <= 125) {
      output.write(payload.size)
    } else {
      output.write(126)
      output.write((payload.size ushr 8) and 0xFF)
      output.write(payload.size and 0xFF)
    }
    output.write(payload)
    output.flush()
  }
}
