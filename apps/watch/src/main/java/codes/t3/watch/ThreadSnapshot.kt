package codes.t3.watch

import org.json.JSONObject
import java.time.Instant

internal enum class ThreadStatus(val label: String, val priority: Int) {
  Approval("Needs approval", 0),
  Input("Needs input", 0),
  Review("Needs review", 0),
  Failed("Failed", 0),
  Running("Running", 1),
  Waiting("Waiting", 1),
  Queued("Queued", 1),
  Done("Done", 2),
  Stopped("Stopped", 2),
  Idle("Idle", 2),
  Other("Updated", 2),
}

internal data class ThreadRow(val id: String, val title: String, val project: String?, val status: ThreadStatus)
internal data class ProjectChoice(val id: String, val title: String, val defaultModel: JSONObject?)

internal data class ThreadSnapshot(
  val threads: List<ThreadRow>,
  val total: Int,
  val attention: Int,
  val projects: List<ProjectChoice>,
)

internal fun parseThreads(snapshot: JSONObject): ThreadSnapshot {
  val projects = snapshot.getJSONArray("projects")
  val choices = projects.objects().filter { it.isNull("archivedAt") }.map {
    ProjectChoice(it.getString("id"), it.getString("title").take(80), it.optJSONObject("defaultModelSelection"))
  }
  val projectTitles = choices.associate { it.id to it.title }

  val threads = snapshot.getJSONArray("threads")
  val rows = (0 until threads.length()).mapNotNull { index ->
    val thread = threads.getJSONObject(index)
    if (!thread.isNull("archivedAt") || !thread.isNull("deletedAt")) return@mapNotNull null
    val id = thread.optString("id")
    if (id.isBlank()) return@mapNotNull null
    val row = ThreadRow(
      id,
      thread.optString("title").take(160).ifBlank { "Untitled thread" },
      projectTitles[thread.optString("projectId")],
      threadStatus(thread),
    )
    val updated = runCatching { Instant.parse(thread.getString("updatedAt")) }
      .getOrDefault(Instant.EPOCH)
    row to updated
  }
  val sorted = rows.sortedWith(compareBy<Pair<ThreadRow, Instant>> { it.first.status.priority }
    .thenByDescending { it.second })
  return ThreadSnapshot(
    sorted.take(20).map { it.first },
    rows.size,
    rows.count { it.first.status.priority == 0 },
    choices.sortedBy { it.title.lowercase() },
  )
}

private fun threadStatus(thread: JSONObject): ThreadStatus {
  val pending = thread.optJSONObject("pendingRuntimeRequest")
  return when {
    pending != null -> when (pending.optString("kind")) {
      "user_input", "mcp-elicitation" -> ThreadStatus.Input
      "command", "file-read", "file-change", "permission" -> ThreadStatus.Approval
      else -> ThreadStatus.Review
    }
    thread.optInt("pendingGuestMessageCount") > 0 ||
      thread.optBoolean("hasActionableProposedPlan") -> ThreadStatus.Review
    else -> when (thread.optString("status")) {
      "failed" -> ThreadStatus.Failed
      "preparing", "starting", "running" -> ThreadStatus.Running
      "waiting" -> ThreadStatus.Waiting
      "queued" -> ThreadStatus.Queued
      "completed" -> ThreadStatus.Done
      "interrupted", "cancelled", "rolled_back" -> ThreadStatus.Stopped
      "idle" -> ThreadStatus.Idle
      else -> ThreadStatus.Other
    }
  }
}
