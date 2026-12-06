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

private val ACTIVE_RUN_STATUSES = setOf("preparing", "starting", "running", "waiting")
private val QUEUED_RUN_STATUSES = setOf("queued", "preparing", "starting", "running", "waiting")
private val APPROVAL_KINDS = setOf("command", "file-read", "file-change", "permission")

internal fun parseDetail(snapshot: JSONObject, threadId: String, canOperate: Boolean): ThreadDetail {
  val projection = snapshot.getJSONObject("projection")
  val thread = projection.getJSONObject("thread")
  check(thread.getString("id") == threadId)

  val visibleArray = projection.optJSONArray("visibleTurnItems")
  val localArray = projection.optJSONArray("turnItems")
  val visible = ArrayList<JSONObject>((visibleArray ?: localArray)?.length() ?: 0)
  if (visibleArray != null) {
    for (i in 0 until visibleArray.length()) {
      visibleArray.optJSONObject(i)?.optJSONObject("item")?.let(visible::add)
    }
  } else if (localArray != null) {
    for (i in 0 until localArray.length()) {
      localArray.optJSONObject(i)?.let(visible::add)
    }
  }

  val runsArray = projection.optJSONArray("runs")
  val runs = ArrayList<JSONObject>(runsArray?.length() ?: 0)
  if (runsArray != null) {
    for (i in 0 until runsArray.length()) {
      runsArray.optJSONObject(i)?.let(runs::add)
    }
    if (runs.size > 1) runs.sortBy { it.optLong("ordinal") }
  }

  val requestsArray = projection.optJSONArray("runtimeRequests")
  val pending = ArrayList<JSONObject>()
  if (requestsArray != null) {
    for (i in 0 until requestsArray.length()) {
      val req = requestsArray.optJSONObject(i) ?: continue
      if (req.optString("status") == "pending") pending.add(req)
    }
  }

  var activeRunId: String? = null
  for (i in runs.size - 1 downTo 0) {
    val run = runs[i]
    if (run.optString("status") in ACTIVE_RUN_STATUSES) {
      activeRunId = run.textOrNull("id")
      break
    }
  }

  var approval: Approval? = null
  if (pending.isNotEmpty()) {
    val requestItems = HashMap<String, JSONObject>(pending.size * 2)
    for (item in visible) {
      if (item.optString("type") == "approval_request" && item.optString("threadId") == threadId) {
        requestItems[item.optString("requestId")] = item
      }
    }
    if (localArray != null) {
      for (i in 0 until localArray.length()) {
        val item = localArray.optJSONObject(i) ?: continue
        if (item.optString("type") == "approval_request" && item.optString("threadId") == threadId) {
          requestItems[item.optString("requestId")] = item
        }
      }
    }
    for (i in pending.size - 1 downTo 0) {
      val req = pending[i]
      val id = req.optString("id")
      val item = requestItems[id] ?: continue
      val parsed = parseApproval(id, req, item)
      if (parsed != null) {
        approval = parsed
        break
      }
    }
  }

  val rows = ArrayList<ConversationRow>(visible.size + 2)
  val shownMessageIds = HashSet<String>(visible.size * 2)
  for (item in visible) {
    item.textOrNull("messageId")?.let(shownMessageIds::add)
    conversationRow(item)?.let(rows::add)
  }

  val messagesArray = projection.optJSONArray("messages")
  if (runs.isNotEmpty() && messagesArray != null && messagesArray.length() > 0) {
    var currentDrafts: HashMap<String, JSONObject>? = null
    for (run in runs) {
      val status = run.optString("status")
      val id = run.optString("userMessageId")
      if (status !in QUEUED_RUN_STATUSES || id.isBlank() || id in shownMessageIds) continue
      if (currentDrafts == null) {
        currentDrafts = HashMap(messagesArray.length() * 2)
        for (i in 0 until messagesArray.length()) {
          val msg = messagesArray.optJSONObject(i) ?: continue
          currentDrafts[msg.optString("id")] = msg
        }
      }
      val message = currentDrafts[id] ?: continue
      if (message.optString("role") != "user" || message.optBoolean("workflowScript")) continue
      val speaker: String
      val role: MessageRole
      when {
        message.optString("createdBy") == "agent" -> {
          speaker = "Agent message"
          role = MessageRole.Agent
        }
        status == "queued" -> {
          speaker = "You · Queued"
          role = MessageRole.QueuedUser
        }
        else -> {
          speaker = "You"
          role = MessageRole.User
        }
      }
      messageBody(message, speaker, message.optString("text"), role)?.let(rows::add)
    }
  }

  val cursor = if (snapshot.optBoolean("hasMoreHistory")) snapshot.textOrNull("historyCursor") else null
  return ThreadDetail(
    title = thread.getString("title"),
    page = ConversationPage(rows, cursor),
    activeRunId = activeRunId,
    latestRunId = if (runs.isNotEmpty()) runs[runs.size - 1].textOrNull("id") else null,
    settled = thread.optString("settledOverride") == "settled",
    archived = !thread.isNull("archivedAt") || !thread.isNull("deletedAt"),
    hasPendingRequests = pending.isNotEmpty(),
    approval = approval,
    canOperate = canOperate,
  )
}

internal fun parseHistory(snapshot: JSONObject): ConversationPage {
  val items = snapshot.getJSONArray("items")
  val rows = ArrayList<ConversationRow>(items.length())
  for (i in 0 until items.length()) {
    val item = items.optJSONObject(i)?.optJSONObject("item") ?: continue
    conversationRow(item)?.let(rows::add)
  }
  val cursor = if (snapshot.optBoolean("hasMoreHistory")) snapshot.textOrNull("nextCursor") else null
  return ConversationPage(rows, cursor)
}

private fun conversationRow(item: JSONObject): ConversationRow? {
  val speaker: String
  val role: MessageRole
  when (item.optString("type")) {
    "user_message" -> if (item.optString("createdBy") == "agent") {
      speaker = "Agent message"
      role = MessageRole.Agent
    } else {
      speaker = "You"
      role = MessageRole.User
    }
    "assistant_message" -> {
      speaker = "Assistant"
      role = MessageRole.Assistant
    }
    "proposed_plan" -> {
      speaker = "Proposed plan"
      role = MessageRole.Plan
    }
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
  val trimmed = body.trim()
  val attachments = item.optJSONArray("attachments")
  if (attachments == null || attachments.length() == 0) {
    return if (trimmed.isEmpty()) null else ConversationRow(id, speaker, trimmed, role)
  }
  val sb = StringBuilder(trimmed.length + attachments.length() * 24)
  if (trimmed.isNotEmpty()) sb.append(trimmed)
  for (i in 0 until attachments.length()) {
    val name = attachments.optJSONObject(i)?.textOrNull("name") ?: continue
    if (sb.isNotEmpty()) sb.append('\n')
    sb.append("Attachment: ").append(name)
  }
  return if (sb.isEmpty()) null else ConversationRow(id, speaker, sb.toString(), role)
}

private fun parseApproval(id: String, request: JSONObject, item: JSONObject): Approval? {
  val kind = item.optString("requestKind")
  val prompt = item.textOrNull("prompt") ?: return null
  if (id.isBlank() || request.optString("kind") != kind ||
    kind !in APPROVAL_KINDS ||
    request.optJSONObject("responseCapability")?.optString("type") != "live" ||
    !item.isNull("fullAccessOverride") || !item.isNull("pushHooks")
  ) {
    return null
  }
  val reason = item.textOrNull("reason")
  val description = if (reason != null && reason != prompt) "$prompt\n\n$reason" else prompt
  if (description.length > 1600) return null
  val options = item.optJSONArray("options")
  fun permits(decision: String): Boolean {
    if (options == null) return true
    for (i in 0 until options.length()) {
      val opt = options.optJSONObject(i) ?: continue
      if (opt.optString("decision") == decision && opt.isNull("warning")) return true
    }
    return false
  }
  return Approval(id, description, permits("accept"), permits("decline"))
}

internal fun JSONObject.textOrNull(key: String): String? {
  if (isNull(key)) return null
  val value = optString(key)
  return if (value.isBlank()) null else value
}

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
      label: String,
      type: String,
      threadId: String,
      fields: JSONObject.(String) -> Unit,
    ): ThreadAction {
      val id = UUID.randomUUID().toString()
      val payload = JSONObject().put("type", type).put("commandId", id).put("threadId", threadId)
      payload.fields(id)
      return ThreadAction(label, payload)
    }
  }
}
