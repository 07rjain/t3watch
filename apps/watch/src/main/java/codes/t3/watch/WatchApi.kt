package codes.t3.watch

import org.json.JSONException
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.URI
import java.net.URLEncoder
import java.security.KeyPair
import java.util.concurrent.ConcurrentHashMap
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLException

internal data class Machine(val origin: String, val label: String, val canRenew: Boolean = false)
internal class Access(
  val token: String,
  val expiresAt: Long,
  val canOperate: Boolean = false,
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
      descriptor.optString("environmentId").isBlank()
    ) {
      throw WatchIssue("This machine needs a T3 Code update.")
    }
    return Machine(
      origin,
      descriptor.getString("label").take(80),
      descriptor.optJSONObject("capabilities")?.optBoolean("accessTokenRenewal") == true,
    )
  }

  fun pair(machine: Machine, code: String, operate: Boolean, usage: Boolean): Session {
    WatchRpcPool.invalidate(machine.origin)
    return Session(machine, exchange(machine, code, pairing = true, operate = operate, usage = usage))
  }

  fun refresh(session: Session, save: (Session) -> Unit, includeSettled: Boolean = false): ThreadSnapshot =
    authorized(session, save) {
      val query = if (includeSettled) "omitIdleSubagents=1" else "omitIdleSubagents=1&omitOlderSettled=1"
      val url = URI("${it.machine.origin}/api/orchestration/shell?$query")
      parseThreads(request(url, accessToken = it.access.token))
    }

  fun detail(session: Session, threadId: String, save: (Session) -> Unit): ThreadDetail =
    authorized(session, save) {
      val snapshot = if (it.machine.origin in legacyDetailOrigins) {
        request(threadUrl(it, threadId, ""), accessToken = it.access.token)
      } else {
        try {
          request(threadUrl(it, threadId, "/bounded?deferWork=1"), accessToken = it.access.token)
        } catch (failure: HttpIssue) {
          if (failure.status != 404) throw failure
          legacyDetailOrigins.add(it.machine.origin)
          request(threadUrl(it, threadId, ""), accessToken = it.access.token)
        }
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
    rpc(session, save, "orchestration.dispatchCommand", action.payload, idempotent = false)
  }

  fun config(session: Session, save: (Session) -> Unit): JSONObject =
    rpc(session, save, "server.getConfig", JSONObject(), idempotent = true)

  fun refreshProviders(session: Session, save: (Session) -> Unit) {
    runCatching { rpc(session, save, "server.refreshProviders", JSONObject(), idempotent = true) }
  }

  fun peerLinks(session: Session, save: (Session) -> Unit): List<PeerLinkInfo> =
    runCatching { parsePeerLinks(rpc(session, save, "peerLinks.list", JSONObject(), idempotent = true)) }
      .getOrDefault(emptyList())

  fun usageBundle(
    session: Session,
    save: (Session) -> Unit,
    refreshProvidersFirst: Boolean = false,
  ): Pair<JSONObject, JSONObject?> {
    if (refreshProvidersFirst) refreshProviders(session, save)
    val calls = ArrayList<RpcCall>(2)
    calls.add(RpcCall("server.getConfig", JSONObject()))
    if (session.access.canReadUsage) {
      calls.add(RpcCall("server.getUsageSummary", todayUsageRequest()))
    }
    val results = WatchRpcPool.requestBatch(
      origin = session.machine.origin,
      key = key(),
      ticketProvider = { fetchWsTicket(session, save) },
      calls = calls,
      idempotent = true,
    )
    return results[0] to results.getOrNull(1)
  }

  fun launch(session: Session, save: (Session) -> Unit, payload: JSONObject): String {
    if (!session.access.canOperate) throw WatchIssue("Pair again with Operate tasks to start threads.")
    val result = rpc(session, save, "orchestration.launchThread", payload, idempotent = false)
    return result.textOrNull("threadId") ?: throw ActionUnconfirmed()
  }

  fun newProject(session: Session, save: (Session) -> Unit, name: String): JSONObject {
    if (!session.access.canOperate) throw WatchIssue("Pair again with Operate tasks to create project folders.")
    return rpc(session, save, "projects.createNew", JSONObject().put("name", name), idempotent = false)
  }

  private fun rpc(
    session: Session,
    save: (Session) -> Unit,
    method: String,
    payload: JSONObject,
    idempotent: Boolean,
  ): JSONObject = WatchRpcPool.request(
    origin = session.machine.origin,
    key = key(),
    ticketProvider = { fetchWsTicket(session, save) },
    method = method,
    payload = payload,
    idempotent = idempotent,
  )

  private fun fetchWsTicket(session: Session, save: (Session) -> Unit): String =
    authorized(session, save) {
      val root = "${it.machine.origin}/api/auth/websocket-ticket"
      val result = if (it.machine.origin in legacyTicketOrigins) {
        request(URI(root), accessToken = it.access.token, method = "POST")
      } else {
        try {
          request(URI("$root/rpc"), accessToken = it.access.token, method = "POST")
        } catch (failure: HttpIssue) {
          if (failure.status != 404) throw failure
          legacyTicketOrigins.add(it.machine.origin)
          request(URI(root), accessToken = it.access.token, method = "POST")
        }
      }
      result.getString("ticket")
    }

  private fun threadUrl(session: Session, id: String, suffix: String): URI =
    URI("${session.machine.origin}/api/orchestration/threads/${urlEncode(id)}$suffix")

  private fun <A> authorized(
    session: Session,
    save: (Session) -> Unit,
    operation: (Session) -> A,
  ): A {
    val renewFirst = session.machine.canRenew && session.access.expiresAt - now() <= 60_000
    val current = if (renewFirst) renew(session).also(save) else session
    return try {
      operation(current)
    } catch (failure: HttpIssue) {
      if (failure.status != 401 || !session.machine.canRenew || renewFirst ||
        failure.dpopProblem.isNotEmpty()
      ) {
        throw failure.display()
      }
      try {
        operation(renew(current).also(save))
      } catch (secondFailure: HttpIssue) {
        throw secondFailure.display()
      }
    }
  }

  private fun renew(session: Session): Session {
    WatchRpcPool.invalidate(session.machine.origin)
    return Session(
      session.machine,
      exchange(
        session.machine,
        session.access.token,
        pairing = false,
        operate = session.access.canOperate,
        usage = session.access.canReadUsage,
      ),
    )
  }

  private fun exchange(
    machine: Machine,
    credential: String,
    pairing: Boolean,
    operate: Boolean,
    usage: Boolean,
  ): Access {
    val bodyBuilder = StringBuilder(256)
      .append("grant_type=").append(urlEncode("urn:ietf:params:oauth:grant-type:token-exchange"))
      .append("&subject_token=").append(urlEncode(credential))
      .append("&subject_token_type=").append(urlEncode(if (pairing) BOOTSTRAP else ACCESS_TOKEN))
      .append("&requested_token_type=").append(urlEncode(ACCESS_TOKEN))
    if (pairing) {
      val scope = StringBuilder(READ_SCOPE)
      if (operate) scope.append(' ').append(OPERATE_SCOPE)
      if (usage) scope.append(' ').append(USAGE_SCOPE)
      bodyBuilder.append("&scope=").append(urlEncode(scope.toString()))
      bodyBuilder.append("&client_label=").append(urlEncode("Tick"))
    }
    val body = bodyBuilder.toString().toByteArray(Charsets.UTF_8)
    val result = try {
      request(URI("${machine.origin}/oauth/token"), body = body)
    } catch (failure: HttpIssue) {
      if (pairing && failure.dpopProblem.isEmpty() && (failure.status == 400 || failure.status == 401 || failure.status == 403)) {
        throw WatchIssue("Pairing was refused. Create a fresh link with thread read access.")
      }
      throw failure.display()
    }

    val token = result.optString("access_token")
    val expiresIn = result.optLong("expires_in")
    val scopes = splitWhitespaceSet(result.optString("scope"))
    val canOperate = OPERATE_SCOPE in scopes
    val canReadUsage = USAGE_SCOPE in scopes
    if (result.optString("token_type") != "DPoP" ||
      result.optString("issued_token_type") != ACCESS_TOKEN ||
      READ_SCOPE !in scopes || scopes.any { it !in ALLOWED_SCOPES } ||
      (canOperate && !operate) || (canReadUsage && !usage) ||
      (!pairing && (canOperate != operate || canReadUsage != usage)) ||
      token.isBlank() || expiresIn !in 1..2_592_000
    ) {
      throw WatchIssue("The machine didn’t issue a key-bound session with the requested permissions.")
    }
    return Access(token, now() + expiresIn * 1_000, canOperate, canReadUsage)
  }

  private fun request(
    url: URI,
    body: ByteArray? = null,
    accessToken: String? = null,
    method: String = if (body == null) "GET" else "POST",
  ): JSONObject {
    val connection = connect(url)
    var reusable = false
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
          runCatching { JSONObject(stream.use { boundedRead(it, 8 * 1024, 1024) }) }.getOrNull()
        }
        reusable = connection.errorStream != null
        throw HttpIssue(status, details?.optString("dpopFailureReason").orEmpty())
      }
      val hint = connection.contentLength
      val raw = connection.inputStream.use { boundedRead(it, 4 * 1024 * 1024, hint) }
      // Returning without disconnect() lets Android's HTTP/1.1 pool reuse the TLS socket.
      reusable = true
      return JSONObject(raw)
    } finally {
      if (!reusable) connection.disconnect()
    }
  }

  private companion object {
    const val READ_SCOPE = "orchestration:read"
    const val OPERATE_SCOPE = "orchestration:operate"
    const val USAGE_SCOPE = "diagnostics:read"
    const val BOOTSTRAP = "urn:t3:params:oauth:token-type:environment-bootstrap"
    const val ACCESS_TOKEN = "urn:ietf:params:oauth:token-type:access_token"
    val ALLOWED_SCOPES = setOf(READ_SCOPE, OPERATE_SCOPE, USAGE_SCOPE)
    val legacyDetailOrigins: MutableSet<String> = ConcurrentHashMap.newKeySet()
    val legacyTicketOrigins: MutableSet<String> = ConcurrentHashMap.newKeySet()
  }
}

private fun splitWhitespaceSet(value: String): Set<String> {
  val out = HashSet<String>(4)
  var i = 0
  val n = value.length
  while (i < n) {
    while (i < n && value[i].isWhitespace()) i++
    val start = i
    while (i < n && !value[i].isWhitespace()) i++
    if (i > start) out.add(value.substring(start, i))
  }
  return out
}

internal fun urlEncode(value: String): String =
  URLEncoder.encode(value, "UTF-8").replace("+", "%20")

private class DirectByteArrayOutputStream(initialCapacity: Int) : ByteArrayOutputStream(initialCapacity) {
  fun toUtf8String(): String = String(buf, 0, count, Charsets.UTF_8)
}

private fun boundedRead(stream: InputStream, limit: Int, lengthHint: Int): String {
  val capacity = if (lengthHint in 1..limit) lengthHint else 4_096.coerceAtMost(limit)
  val data = DirectByteArrayOutputStream(capacity)
  val buffer = ByteArray(8_192)
  while (true) {
    val size = stream.read(buffer)
    if (size == -1) break
    if (data.size() + size > limit) throw WatchIssue("This machine returned too much data.")
    data.write(buffer, 0, size)
  }
  return data.toUtf8String()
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
  else -> WatchIssue("Tick couldn’t complete the request.")
}
