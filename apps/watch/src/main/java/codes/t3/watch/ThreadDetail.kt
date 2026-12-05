package codes.t3.watch

import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

internal enum class MessageRole { User, QueuedUser, Agent, Assistant, Plan }

internal data class ConversationRow(
  val id: String,
  val speaker: String,
  val text: String,
  val role: MessageRole = MessageRole.Assistant,
)
internal data class ConversationPage(val rows: List<ConversationRow>, val olderCursor: String?)
internal data class Approval(
  val id: String,
  val description: String,
  val canAccept: Boolean,
  val canDecline: Boolean,
)
internal data class ThreadDetail(
  val title: String,
  val page: ConversationPage,
  val activeRunId: String?,
  val latestRunId: String?,
  val settled: Boolean,
  val archived: Boolean,
  val hasPendingRequests: Boolean,
  val approval: Approval?,
  val canOperate: Boolean,
)

internal fun parseDetail(snapshot: JSONObject, threadId: String, canOperate: Boolean): ThreadDetail {
  val projection = snapshot.getJSONObject("projection")
  val thread = projection.getJSONObject("thread")
  check(thread.getString("id") == threadId)
  val visible = projection.optJSONArray("visibleTurnItems")?.objects()?.mapNotNull { it.optJSONObject("item") }
    ?: projection.optJSONArray("turnItems")?.objects().orEmpty()
  val local = projection.optJSONArray("turnItems")?.objects().orEmpty()
  val runs = projection.optJSONArray("runs")?.objects().orEmpty()
    .sortedBy { it.optLong("ordinal") }
  val pending = projection.optJSONArray("runtimeRequests")?.objects().orEmpty()
    .filter { it.optString("status") == "pending" }
  val stop = runs.lastOrNull {
    it.optString("status") in setOf("preparing", "starting", "running", "waiting")
  }
  val requests = (visible + local).filter {
    it.optString("type") == "approval_request" && it.optString("threadId") == threadId
  }.associateBy { it.optString("requestId") }
  val approval = pending.asReversed().firstNotNullOfOrNull { request ->
    val id = request.optString("id")
    requests[id]?.let { parseApproval(id, request, it) }
  }
  val shownMessageIds = visible.mapNotNull { it.textOrNull("messageId") }.toSet()
  val currentDrafts = projection.optJSONArray("messages")?.objects().orEmpty().associateBy {
    it.optString("id")
  }
  val queued = runs.mapNotNull { run ->
    val status = run.optString("status")
    val id = run.optString("userMessageId")
    if (status !in setOf("queued", "preparing", "starting", "running", "waiting") ||
      id.isBlank() || id in shownMessageIds) return@mapNotNull null
    val message = currentDrafts[id] ?: return@mapNotNull null
    if (message.optString("role") != "user" || message.optBoolean("workflowScript")) return@mapNotNull null
    val (speaker, role) = when {
      message.optString("createdBy") == "agent" -> "Agent message" to MessageRole.Agent
      status == "queued" -> "You · Queued" to MessageRole.QueuedUser
      else -> "You" to MessageRole.User
    }
    messageBody(message, speaker, message.optString("text"), role)
  }
  return ThreadDetail(
    title = thread.getString("title"),
    page = ConversationPage(visible.mapNotNull(::conversationRow) + queued, snapshot.textOrNull("historyCursor")
      ?.takeIf { snapshot.optBoolean("hasMoreHistory") }),
    activeRunId = stop?.textOrNull("id"),
    latestRunId = runs.lastOrNull()?.textOrNull("id"),
    settled = thread.optString("settledOverride") == "settled",
    archived = !thread.isNull("archivedAt") || !thread.isNull("deletedAt"),
    hasPendingRequests = pending.isNotEmpty(),
    approval = approval,
    canOperate = canOperate,
  )
}

internal fun parseHistory(snapshot: JSONObject) = ConversationPage(
  snapshot.getJSONArray("items").objects().mapNotNull { row ->
    row.optJSONObject("item")?.let(::conversationRow)
  },
  snapshot.textOrNull("nextCursor")?.takeIf { snapshot.optBoolean("hasMoreHistory") },
)

private fun conversationRow(item: JSONObject): ConversationRow? {
  val (speaker, role) = when (item.optString("type")) {
    "user_message" -> if (item.optString("createdBy") == "agent") {
      "Agent message" to MessageRole.Agent
    } else {
      "You" to MessageRole.User
    }
    "assistant_message" -> "Assistant" to MessageRole.Assistant
    "proposed_plan" -> "Proposed plan" to MessageRole.Plan
    else -> return null
  }
  val body = item.optString(if (role == MessageRole.Plan) "markdown" else "text")
  return messageBody(item, speaker, body, role)
}

private fun messageBody(
  item: JSONObject,
  speaker: String,
  body: String,
  role: MessageRole,
): ConversationRow? {
  val id = item.textOrNull("id") ?: return null
  val attachments = item.optJSONArray("attachments")?.objects().orEmpty()
    .mapNotNull { it.textOrNull("name") }
  val text = (listOf(body.trim()) + attachments.map { "Attachment: $it" })
    .filter(String::isNotBlank).joinToString("\n")
  return text.takeIf(String::isNotEmpty)?.let { ConversationRow(id, speaker, it, role) }
}

private fun parseApproval(id: String, request: JSONObject, item: JSONObject): Approval? {
  val kind = item.optString("requestKind")
  val prompt = item.textOrNull("prompt") ?: return null
  if (id.isBlank() || request.optString("kind") != kind ||
    kind !in setOf("command", "file-read", "file-change", "permission") ||
    request.optJSONObject("responseCapability")?.optString("type") != "live" ||
    !item.isNull("fullAccessOverride") || !item.isNull("pushHooks")) return null
  val description = listOfNotNull(prompt, item.textOrNull("reason")).distinct().joinToString("\n\n")
  if (description.length > 1600) return null
  val options = item.optJSONArray("options")?.objects()
  fun permits(decision: String) = options == null || options.any {
    it.optString("decision") == decision && it.isNull("warning")
  }
  return Approval(id, description, permits("accept"), permits("decline"))
}

internal fun JSONArray.objects(): List<JSONObject> =
  (0 until length()).mapNotNull(::optJSONObject)

internal fun JSONObject.textOrNull(key: String): String? =
  if (isNull(key)) null else optString(key).takeIf(String::isNotBlank)

internal class ThreadAction private constructor(val label: String, val payload: JSONObject) {
  companion object {
    fun reply(threadId: String, text: String): ThreadAction {
      require(text.isNotBlank() && text.length <= 4000)
      return create("Send reply", "message.dispatch", threadId) { id ->
        put("messageId", id)
        put("text", text)
        put("attachments", JSONArray())
        put("createdBy", "user")
        put("creationSource", "mobile")
        put("dispatchMode", JSONObject().put("type", "queue_after_active"))
      }
    }

    fun stop(threadId: String, runId: String) = create("Stop run", "run.interrupt", threadId) {
      put("runId", runId)
      put("holdQueue", true)
    }

    fun settle(threadId: String, runId: String?) = create("Mark as done", "thread.settle", threadId) {
      if (runId != null) put("expectedLatestRunId", runId)
    }

    fun reopen(threadId: String) = create("Reopen thread", "thread.unsettle", threadId) {
      put("reason", "user")
    }

    fun approve(threadId: String, approval: Approval, accept: Boolean): ThreadAction {
      require(if (accept) approval.canAccept else approval.canDecline)
      return create(if (accept) "Approve once" else "Decline", "runtime-request.respond", threadId) {
        put("requestId", approval.id)
        put("decision", if (accept) "accept" else "decline")
      }
    }

    private fun create(
      label: String, type: String, threadId: String, fields: JSONObject.(String) -> Unit,
    ): ThreadAction {
      val id = UUID.randomUUID().toString()
      val payload = JSONObject().put("type", type).put("commandId", id).put("threadId", threadId)
      payload.fields(id)
      return ThreadAction(label, payload)
    }
  }
}
