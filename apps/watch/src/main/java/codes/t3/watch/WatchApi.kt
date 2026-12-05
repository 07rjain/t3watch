package codes.t3.watch

import org.json.JSONException
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.URI
import java.net.URLEncoder
import java.security.KeyPair
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLException

internal data class Machine(val origin: String, val label: String, val canRenew: Boolean = false)
internal class Access(val token: String, val expiresAt: Long, val canOperate: Boolean = false,
  val canReadUsage: Boolean = false,
)
internal class Session(val machine: Machine, val access: Access)

internal class WatchIssue(
  message: String,
  val needsPairing: Boolean = false,
) : IOException(message)

internal class WatchApi(
  private val key: () -> KeyPair,
  private val now: () -> Long = System::currentTimeMillis,
  private val connect: (URI) -> HttpsURLConnection = {
    it.toURL().openConnection() as HttpsURLConnection
  },
) {
  fun describe(origin: String): Machine {
    val descriptor = request(URI("$origin/.well-known/t3/environment"))
    if (descriptor.optInt("orchestrationProtocolVersion") != 2 ||
      descriptor.optString("environmentId").isBlank()) {
      throw WatchIssue("This machine needs a T3 Code update.")
    }
    return Machine(
      origin,
      descriptor.getString("label").take(80),
      descriptor.optJSONObject("capabilities")?.optBoolean("accessTokenRenewal") == true,
    )
  }

  fun pair(machine: Machine, code: String, operate: Boolean, usage: Boolean): Session =
    Session(machine, exchange(machine, code, pairing = true, operate = operate, usage = usage))

  fun refresh(session: Session, save: (Session) -> Unit): ThreadSnapshot = authorized(session, save) {
    val url = URI("${it.machine.origin}/api/orchestration/shell" +
      "?omitIdleSubagents=1&omitOlderSettled=1")
    parseThreads(request(url, accessToken = it.access.token))
  }

  fun detail(session: Session, threadId: String, save: (Session) -> Unit): ThreadDetail =
    authorized(session, save) {
      val url = threadUrl(it, threadId, "/bounded?deferWork=1")
      val snapshot = try {
        request(url, accessToken = it.access.token)
      } catch (failure: HttpIssue) {
        if (failure.status != 404) throw failure
        request(threadUrl(it, threadId, ""), accessToken = it.access.token)
      }
      parseDetail(snapshot, threadId, it.access.canOperate)
    }

  fun older(session: Session, threadId: String, cursor: String, save: (Session) -> Unit): ConversationPage =
    authorized(session, save) {
      val query = "/history?view=conversation&cursor=" + urlEncode(cursor)
      parseHistory(request(threadUrl(it, threadId, query), accessToken = it.access.token))
    }

  fun dispatch(session: Session, action: ThreadAction, save: (Session) -> Unit) {
    if (!session.access.canOperate) throw WatchIssue("Pair again with Operate tasks to send actions.")
    rpc(session, save, "orchestration.dispatchCommand", action.payload)
  }

  fun config(session: Session, save: (Session) -> Unit): JSONObject =
    rpc(session, save, "server.getConfig", JSONObject())

  fun usage(session: Session, save: (Session) -> Unit): JSONObject {
    if (!session.access.canReadUsage) throw WatchIssue("This pairing has no usage history access.")
    return rpc(session, save, "server.getUsageSummary", todayUsageRequest())
  }

  fun launch(session: Session, save: (Session) -> Unit, payload: JSONObject): String {
    if (!session.access.canOperate) throw WatchIssue("Pair again with Operate tasks to start threads.")
    val result = rpc(session, save, "orchestration.launchThread", payload)
    return result.textOrNull("threadId") ?: throw ActionUnconfirmed()
  }

  fun newProject(session: Session, save: (Session) -> Unit, name: String): JSONObject {
    if (!session.access.canOperate) throw WatchIssue("Pair again with Operate tasks to create project folders.")
    return rpc(session, save, "projects.createNew", JSONObject().put("name", name))
  }

  private fun rpc(
    session: Session, save: (Session) -> Unit, method: String, payload: JSONObject,
  ): JSONObject {
    val ticket = authorized(session, save) {
      val root = "${it.machine.origin}/api/auth/websocket-ticket"
      val result = try {
        request(URI("$root/rpc"), accessToken = it.access.token, method = "POST")
      } catch (failure: HttpIssue) {
        if (failure.status != 404) throw failure
        request(URI(root), accessToken = it.access.token, method = "POST")
      }
      result.getString("ticket")
    }
    return requestWatchRpc(session.machine.origin, key(), ticket, method, payload)
  }

  private fun threadUrl(session: Session, id: String, suffix: String): URI =
    URI("${session.machine.origin}/api/orchestration/threads/${urlEncode(id)}$suffix")

  private fun <A> authorized(
    session: Session, save: (Session) -> Unit, operation: (Session) -> A,
  ): A {
    val renewFirst = session.machine.canRenew && session.access.expiresAt - now() <= 60_000
    val current = if (renewFirst) renew(session).also(save) else session
    return try {
      operation(current)
    } catch (failure: HttpIssue) {
      if (failure.status != 401 || !session.machine.canRenew || renewFirst ||
        failure.dpopProblem.isNotEmpty()) throw failure.display()
      try {
        operation(renew(current).also(save))
      } catch (secondFailure: HttpIssue) {
        throw secondFailure.display()
      }
    }
  }

  private fun renew(session: Session): Session =
    Session(session.machine, exchange(session.machine, session.access.token,
      pairing = false, operate = session.access.canOperate, usage = session.access.canReadUsage))

  private fun exchange(
    machine: Machine, credential: String, pairing: Boolean, operate: Boolean, usage: Boolean,
  ): Access {
    val fields = linkedMapOf(
      "grant_type" to "urn:ietf:params:oauth:grant-type:token-exchange",
      "subject_token" to credential,
      "subject_token_type" to if (pairing) BOOTSTRAP else ACCESS_TOKEN,
      "requested_token_type" to ACCESS_TOKEN,
    )
    if (pairing) {
      fields["scope"] = listOfNotNull(
        READ_SCOPE, OPERATE_SCOPE.takeIf { operate }, USAGE_SCOPE.takeIf { usage },
      ).joinToString(" ")
      fields["client_label"] = "T3 Watch"
    }
    val body = fields.entries.joinToString("&") { (name, value) ->
      "$name=${urlEncode(value)}"
    }.toByteArray(Charsets.UTF_8)
    val result = try {
      request(URI("${machine.origin}/oauth/token"), body = body)
    } catch (failure: HttpIssue) {
      if (pairing && failure.dpopProblem.isEmpty() && failure.status in listOf(400, 401, 403)) {
        throw WatchIssue("Pairing was refused. Create a fresh link with thread read access.")
      }
      throw failure.display()
    }

    val token = result.optString("access_token")
    val expiresIn = result.optLong("expires_in")
    val scopes = result.optString("scope").trim().split(Regex("\\s+")).toSet()
    val canOperate = OPERATE_SCOPE in scopes
    val canReadUsage = USAGE_SCOPE in scopes
    if (result.optString("token_type") != "DPoP" ||
      result.optString("issued_token_type") != ACCESS_TOKEN ||
      READ_SCOPE !in scopes || scopes.any { it !in setOf(READ_SCOPE, OPERATE_SCOPE, USAGE_SCOPE) } ||
      (canOperate && !operate) || (canReadUsage && !usage) ||
      (!pairing && (canOperate != operate || canReadUsage != usage)) ||
      token.isBlank() || expiresIn !in 1..2_592_000) {
      throw WatchIssue("The machine didn’t issue a key-bound session with the requested permissions.")
    }
    return Access(token, now() + expiresIn * 1_000, canOperate, canReadUsage)
  }

  private fun request(
    url: URI, body: ByteArray? = null, accessToken: String? = null,
    method: String = if (body == null) "GET" else "POST",
  ): JSONObject {
    val connection = connect(url)
    try {
      connection.instanceFollowRedirects = false
      connection.connectTimeout = 7_000
      connection.readTimeout = 7_000
      connection.useCaches = false
      connection.setRequestProperty("Accept", "application/json")
      if (accessToken != null) {
        connection.setRequestProperty("x-t3-orchestration-protocol", "2")
        connection.setRequestProperty("Authorization", "DPoP $accessToken")
      }

      connection.requestMethod = method
      if (body != null || accessToken != null) {
        connection.setRequestProperty("DPoP", dpopProof(key(), method, url, accessToken))
      }
      if (body != null) {
        connection.doOutput = true
        connection.setFixedLengthStreamingMode(body.size)
        connection.setRequestProperty("Content-Type", "application/x-www-form-urlencoded")
        connection.outputStream.use { it.write(body) }
      }

      val status = connection.responseCode
      if (status !in 200..299) {
        val details = connection.errorStream?.let { stream ->
          runCatching { JSONObject(stream.use { boundedRead(it, 8 * 1024) }) }.getOrNull()
        }
        throw HttpIssue(status, details?.optString("dpopFailureReason").orEmpty())
      }
      return JSONObject(connection.inputStream.use { boundedRead(it, 4 * 1024 * 1024) })
    } finally {
      connection.disconnect()
    }
  }

  private companion object {
    const val READ_SCOPE = "orchestration:read"
    const val OPERATE_SCOPE = "orchestration:operate"
    const val USAGE_SCOPE = "diagnostics:read"
    const val BOOTSTRAP = "urn:t3:params:oauth:token-type:environment-bootstrap"
    const val ACCESS_TOKEN = "urn:ietf:params:oauth:token-type:access_token"
  }
}

private fun urlEncode(value: String): String =
  URLEncoder.encode(value, "UTF-8").replace("+", "%20")

private fun boundedRead(stream: java.io.InputStream, limit: Int): String {
  val data = ByteArrayOutputStream()
  val buffer = ByteArray(8_192)
  while (true) {
    val size = stream.read(buffer)
    if (size == -1) break
    if (data.size() + size > limit) throw WatchIssue("This machine returned too much data.")
    data.write(buffer, 0, size)
  }
  return data.toString("UTF-8")
}

internal class HttpIssue(val status: Int, val dpopProblem: String) : IOException() {
  fun display(): WatchIssue = when {
    dpopProblem == "time_window" -> WatchIssue("Check the date and time on the watch and machine.")
    dpopProblem == "request_mismatch" -> WatchIssue("The HTTPS route changed the machine address.")
    dpopProblem == "key_mismatch" -> WatchIssue("Pair this machine again.", needsPairing = true)
    dpopProblem.isNotEmpty() -> WatchIssue("The machine refused the watch’s device proof.")
    status in 300..399 -> WatchIssue("Use the machine’s final HTTPS address.")
    status == 401 || status == 403 -> WatchIssue("Access expired or was revoked. Pair again.", true)
    status == 404 || status == 400 -> WatchIssue("Check the HTTPS address and T3 Code version.")
    else -> WatchIssue("The machine returned HTTP $status. Try refreshing.")
  }
}

internal fun displayIssue(error: Throwable): WatchIssue = when (error) {
  is WatchIssue -> error
  is HttpIssue -> error.display()
  is ActionUnconfirmed -> WatchIssue(error.message.orEmpty())
  is SSLException -> WatchIssue("The watch couldn’t verify the machine’s HTTPS connection.")
  is JSONException -> WatchIssue("This address didn’t return a compatible T3 Code response.")
  is IOException -> WatchIssue("Can’t reach this machine. Check the watch’s network.")
  else -> WatchIssue("T3 Watch couldn’t complete the request.")
}
