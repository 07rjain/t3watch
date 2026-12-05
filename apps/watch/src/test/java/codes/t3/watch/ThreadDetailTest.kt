package codes.t3.watch

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class ThreadDetailTest {
  @Test
  fun readsConversationAndUsesOpaqueEarlierHistoryCursor() {
    val items = JSONArray()
      .put(wrap(JSONObject().put("id", "tool").put("type", "command_execution")))
      .put(wrap(JSONObject().put("id", "reply").put("type", "assistant_message").put("text", "Ready")))
    val detail = parseDetail(snapshot().put("hasMoreHistory", true).put("historyCursor", "older"), "a", false)
    assertFalse(detail.canOperate)
    assertEquals("older", detail.page.olderCursor)
    assertThrows(IllegalStateException::class.java) { parseDetail(snapshot(), "b", true) }

    val older = parseHistory(JSONObject().put("items", items).put("hasMoreHistory", false))
    assertEquals(listOf(ConversationRow("reply", "Assistant", "Ready")), older.rows)
    assertNull(older.olderCursor)
  }

  @Test
  fun showsQueuedRepliesThatHaveNoTimelineItemYet() {
    val root = snapshot()
    val projection = root.getJSONObject("projection")
    val message = JSONObject("""{"id":"m","role":"user","createdBy":"user","text":"Follow up"}""")
    val run = JSONObject("""{"ordinal":2,"userMessageId":"m","status":"queued"}""")
    projection.put("messages", JSONArray().put(message)).put("runs", JSONArray().put(run))
    val queuedRow = parseDetail(root, "a", true).page.rows.single()
    assertEquals("You · Queued", queuedRow.speaker)
    assertEquals(MessageRole.QueuedUser, queuedRow.role)

    val visible = JSONObject("""{"id":"entry","type":"user_message","messageId":"m","text":"Follow up"}""")
    projection.put("visibleTurnItems", JSONArray().put(wrap(visible)))
    val visibleRow = parseDetail(root, "a", true).page.rows.single()
    assertEquals("You", visibleRow.speaker)
    assertEquals(MessageRole.User, visibleRow.role)
  }

  @Test
  fun onlyOffersAOnceDecisionForMatchingLiveRequestsWithVisibleDetails() {
    val approval = JSONObject().put("type", "approval_request").put("threadId", "a")
      .put("requestId", "approval").put("requestKind", "command").put("prompt", "Run tests?")
    val pending = JSONObject().put("id", "approval").put("status", "pending").put("kind", "command")
      .put("responseCapability", JSONObject().put("type", "live"))
    val snapshot = snapshot(approval, pending)
    val request = checkNotNull(parseDetail(snapshot, "a", true).approval)
    assertTrue(request.canAccept && request.canDecline)
    assertEquals("approval", ThreadAction.approve("a", request, true).payload.getString("requestId"))
    assertEquals("accept", ThreadAction.approve("a", request, true).payload.getString("decision"))

    approval.put("fullAccessOverride", JSONObject())
    assertNull(parseDetail(snapshot, "a", true).approval)
    approval.remove("fullAccessOverride")
    pending.put("status", "expired")
    assertNull(parseDetail(snapshot, "a", true).approval)
  }

  @Test
  fun repliesQueueAfterTheActiveRunAndRetainTheirIdempotencyKey() {
    val reply = ThreadAction.reply("thread:one", "Please continue.")
    assertEquals("thread:one", reply.payload.getString("threadId"))
    assertEquals("user", reply.payload.getString("createdBy"))
    assertEquals("queue_after_active", reply.payload.getJSONObject("dispatchMode").getString("type"))
    assertEquals(reply.payload.getString("commandId"), reply.payload.getString("messageId"))
    assertEquals("run", ThreadAction.stop("thread:one", "run").payload.getString("runId"))
    assertEquals("run", ThreadAction.settle("thread:one", "run").payload.getString("expectedLatestRunId"))
  }

  private fun wrap(item: JSONObject) = JSONObject().put("item", item)

  private fun snapshot(item: JSONObject? = null, pending: JSONObject? = null): JSONObject {
    val projection = JSONObject()
      .put("thread", JSONObject().put("id", "a").put("title", "Fixture"))
      .put("visibleTurnItems", JSONArray())
      .put("turnItems", JSONArray().apply { if (item != null) put(item) })
      .put("runtimeRequests", JSONArray().apply { if (pending != null) put(pending) })
    return JSONObject().put("projection", projection)
  }
}
