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

  private fun thread(title: String, status: String, updatedAt: String) = JSONObject()
    .put("id", title).put("title", title).put("projectId", "project").put("status", status).put("updatedAt", updatedAt)
}
