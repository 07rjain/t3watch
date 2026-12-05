package codes.t3.watch

import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONObject
import java.net.URI
import java.security.KeyPair
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicBoolean

internal class ActionUnconfirmed : Exception("The machine did not confirm the requested action.")

internal fun requestWatchRpc(
  origin: String, key: KeyPair, ticket: String, method: String, payload: JSONObject,
): JSONObject {
  val path = "$origin/ws"
  val proof = dpopProof(key, "GET", URI(path), ticket)
  val base = Request.Builder().url(path).build().url
  val endpoint = base.newBuilder()
    .addQueryParameter("orchestrationProtocol", "2")
    .addQueryParameter("wsTicket", ticket)
    .addQueryParameter("dpop", proof)
    .build()

  val frame = JSONObject().put("_tag", "Request")
    .put("tag", method)
    .put("id", "0")
    .put("headers", org.json.JSONArray())
    .put("payload", payload)

  val reply = CompletableFuture<JSONObject>()
  val submitted = AtomicBoolean()
  val socket = ACTION_HTTP.newWebSocket(Request.Builder().url(endpoint).build(), object : WebSocketListener() {
    override fun onOpen(webSocket: WebSocket, response: Response) {
      submitted.set(true)
      if (!webSocket.send(frame.toString())) reply.completeExceptionally(ActionUnconfirmed())
    }

    override fun onMessage(webSocket: WebSocket, text: String) {
      if (text.length > 4 * 1024 * 1024) {
        reply.completeExceptionally(ActionUnconfirmed())
        return
      }
      val result = runCatching { JSONObject(text) }.getOrNull() ?: return
      if (result.optString("_tag") == "Ping") {
        webSocket.send("""{"_tag":"Pong"}""")
        return
      }
      if (result.optString("_tag") != "Exit" || result.optString("requestId") != "0") return
      val exit = result.optJSONObject("exit")
      if (exit?.optString("_tag") == "Success") {
        reply.complete(exit.optJSONObject("value") ?: JSONObject())
      } else {
        reply.completeExceptionally(WatchIssue("The machine refused this request. Check access and refresh."))
      }
    }

    override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
      reply.completeExceptionally(if (submitted.get()) ActionUnconfirmed()
        else WatchIssue("Couldn’t connect to send the action. Check this machine’s HTTPS route."))
    }

    override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
      reply.completeExceptionally(ActionUnconfirmed())
    }
  })
  try {
    return reply.get(15, TimeUnit.SECONDS)
  } catch (_: TimeoutException) {
    throw ActionUnconfirmed()
  } catch (failure: java.util.concurrent.ExecutionException) {
    throw (failure.cause as? Exception ?: ActionUnconfirmed())
  } finally {
    socket.cancel()
  }
}

private val ACTION_HTTP = OkHttpClient.Builder()
  .followRedirects(false)
  .followSslRedirects(false)
  .retryOnConnectionFailure(false)
  .connectTimeout(7, TimeUnit.SECONDS)
  .build()
