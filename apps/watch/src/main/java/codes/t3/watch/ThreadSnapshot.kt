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

internal data class ThreadRow(
  val id: String,
  val title: String,
  val project: String?,
  val status: ThreadStatus,
  val settled: Boolean = false,
)

internal data class ProjectChoice(val id: String, val title: String, val defaultModel: JSONObject?)

internal data class ThreadSnapshot(
  val threads: List<ThreadRow>,
  val total: Int,
  val attention: Int,
  val projects: List<ProjectChoice>,
  val settledCount: Int = 0,
)

private class TimedThread(val row: ThreadRow, val updatedMs: Long)

internal fun parseThreads(snapshot: JSONObject): ThreadSnapshot {
  val projectsArray = snapshot.getJSONArray("projects")
  val projectCount = projectsArray.length()
  val choices = ArrayList<ProjectChoice>(projectCount)
  val projectTitles = HashMap<String, String>(projectCount * 2)
  for (i in 0 until projectCount) {
    val item = projectsArray.optJSONObject(i) ?: continue
    if (!item.isNull("archivedAt")) continue
    val id = item.getString("id")
    val title = item.getString("title").take(80)
    choices.add(ProjectChoice(id, title, item.optJSONObject("defaultModelSelection")))
    projectTitles[id] = title
  }
  choices.sortWith { a, b -> a.title.compareTo(b.title, ignoreCase = true) }

  val threadsArray = snapshot.getJSONArray("threads")
  val threadCount = threadsArray.length()
  val active = ArrayList<TimedThread>(threadCount)
  val settledList = ArrayList<TimedThread>()
  var attention = 0
  for (i in 0 until threadCount) {
    val thread = threadsArray.optJSONObject(i) ?: continue
    if (!thread.isNull("archivedAt") || !thread.isNull("deletedAt")) continue
    val id = thread.optString("id")
    if (id.isBlank()) continue
    val settled = thread.optString("settledOverride") == "settled"
    val status = threadStatus(thread)
    if (!settled && status.priority == 0) attention++
    val row = ThreadRow(
      id = id,
      title = thread.optString("title").take(160).ifBlank { "Untitled thread" },
      project = projectTitles[thread.optString("projectId")],
      status = status,
      settled = settled,
    )
    val updatedMs = parseIsoTimestampMs(thread.optString("updatedAt"))
    if (settled) settledList.add(TimedThread(row, updatedMs)) else active.add(TimedThread(row, updatedMs))
  }

  active.sortWith { a, b ->
    val p = a.row.status.priority.compareTo(b.row.status.priority)
    if (p != 0) p else b.updatedMs.compareTo(a.updatedMs)
  }
  settledList.sortWith { a, b -> b.updatedMs.compareTo(a.updatedMs) }

  val activeLimit = active.size.coerceAtMost(20)
  val settledLimit = settledList.size.coerceAtMost(15)
  val topRows = ArrayList<ThreadRow>(activeLimit + settledLimit)
  for (i in 0 until activeLimit) topRows.add(active[i].row)
  for (i in 0 until settledLimit) topRows.add(settledList[i].row)
  return ThreadSnapshot(
    threads = topRows,
    total = active.size + settledList.size,
    attention = attention,
    projects = choices,
    settledCount = settledList.size,
  )
}

internal fun parseIsoTimestampMs(value: String): Long {
  val len = value.length
  if (len >= 20 && value[len - 1] == 'Z' &&
    value[4] == '-' && value[7] == '-' && (value[10] == 'T' || value[10] == 't') &&
    value[13] == ':' && value[16] == ':'
  ) {
    val year = parseDigits(value, 0, 4)
    val month = parseDigits(value, 5, 2)
    val day = parseDigits(value, 8, 2)
    val hour = parseDigits(value, 11, 2)
    val minute = parseDigits(value, 14, 2)
    val second = parseDigits(value, 17, 2)
    if (year >= 0 && month in 1..12 && day in 1..31 && hour in 0..23 && minute in 0..59 && second in 0..59) {
      var millis = 0
      var validFraction = true
      if (len > 20) {
        if (value[19] != '.') {
          validFraction = false
        } else {
          var weight = 100
          for (i in 20 until len - 1) {
            val d = value[i] - '0'
            if (d !in 0..9) {
              validFraction = false
              break
            }
            if (weight > 0) {
              millis += d * weight
              weight /= 10
            }
          }
        }
      }
      if (validFraction) {
        val yAdj = if (month <= 2) year - 1 else year
        val era = (if (yAdj >= 0) yAdj else yAdj - 399) / 400
        val yoe = yAdj - era * 400
        val doy = (153 * (month + (if (month > 2) -3 else 9)) + 2) / 5 + day - 1
        val doe = yoe * 365 + yoe / 4 - yoe / 100 + doy
        val days = era * 146097L + doe - 719468L
        val seconds = days * 86_400L + hour * 3_600L + minute * 60L + second
        return seconds * 1_000L + millis
      }
    }
  }
  return runCatching { Instant.parse(value).toEpochMilli() }.getOrDefault(0L)
}

private fun parseDigits(s: String, start: Int, count: Int): Int {
  var result = 0
  for (i in start until start + count) {
    val d = s[i] - '0'
    if (d !in 0..9) return -1
    result = result * 10 + d
  }
  return result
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
