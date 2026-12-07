package codes.t3.watch

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test

class ThreadSnapshotTest {
  @Test
  fun keepsPendingRequestsAheadOfNewerRunsAndBoundsTheList() {
    val threads = JSONArray()
    repeat(22) { index ->
      threads.put(thread("Finished $index", "completed", "2026-11-26T10:00:00Z"))
    }
    threads.put(thread("Running", "running", "2026-11-26T11:00:00Z"))
    threads.put(thread("Question", "waiting", "2026-11-26T09:00:00Z")
      .put("pendingRuntimeRequest", JSONObject().put("kind", "user_input")))
    threads.put(thread("Permission", "running", "2026-11-26T08:00:00Z")
      .put("pendingRuntimeRequest", JSONObject().put("kind", "command")))
    threads.put(thread("Archived", "waiting", "2026-11-26T12:00:00Z")
      .put("archivedAt", "2026-11-26T12:00:00Z"))
    val projects = JSONArray().put(JSONObject().put("id", "project").put("title", "Example"))
    val result = parseThreads(JSONObject().put("projects", projects).put("threads", threads))

    assertEquals(25, result.total)
    assertEquals(20, result.threads.size)
    assertEquals(2, result.attention)
    assertEquals(listOf("Question", "Permission", "Running"), result.threads.take(3).map { it.title })
    assertEquals(
      listOf(ThreadStatus.Input, ThreadStatus.Approval, ThreadStatus.Running),
      result.threads.take(3).map { it.status },
    )
    assertEquals("Example", result.threads.first().project)
  }

  @Test
  fun parsesIsoTimestampsIdenticallyToInstantParse() {
    val samples = listOf(
      "1970-01-01T00:00:00Z",
      "2000-02-29T23:59:59Z",
      "2026-12-06T11:55:52.123Z",
      "2026-12-06T11:55:52.4Z",
      "2026-12-06T11:55:52.987654Z",
      "2026-12-06T17:25:52+05:30",
    )
    for (sample in samples) {
      assertEquals(sample, java.time.Instant.parse(sample).toEpochMilli(), parseIsoTimestampMs(sample))
    }
    assertEquals(0L, parseIsoTimestampMs("invalid"))
  }

  @Test
  fun separatesSettledThreadsAndExcludesThemFromAttention() {
    val threads = JSONArray()
      .put(thread("Settled failed", "failed", "2026-12-07T12:00:00Z").put("settledOverride", "settled"))
      .put(thread("Active done", "completed", "2026-12-07T11:00:00Z"))
    val projects = JSONArray().put(JSONObject().put("id", "project").put("title", "Example"))
    val result = parseThreads(JSONObject().put("projects", projects).put("threads", threads))
    assertEquals(0, result.attention)
    assertEquals(1, result.settledCount)
    assertEquals(listOf("Active done", "Settled failed"), result.threads.map { it.title })
    assertEquals(listOf(false, true), result.threads.map { it.settled })
  }

  private fun thread(title: String, status: String, updatedAt: String) = JSONObject()
    .put("id", title).put("title", title).put("projectId", "project").put("status", status).put("updatedAt", updatedAt)
}
