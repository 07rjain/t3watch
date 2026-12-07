package codes.t3.watch

/** Offline local demo state so first-time users and Play Store reviewers can explore Tick without a server. */
internal class DemoEnvironment {
  val origin = DEMO_ORIGIN
  val machine = Machine(origin, "macbook-pro (Demo)", canRenew = true)

  private val projects = listOf(
    ProjectChoice("demo-tick", "tick", null),
    ProjectChoice("demo-t3", "t3code", null),
  )

  private var approvalResolved: String? = null
  private var runningStopped = false
  private val settledIds = mutableSetOf("demo-3")
  private val extraReplies = HashMap<String, MutableList<ConversationRow>>()

  val providers = listOf(
    ProviderChoice("demo-claude", "Claude Code", listOf("claude-sonnet-4-6", "claude-opus-4-6")),
    ProviderChoice("demo-codex", "Codex", listOf("gpt-5.4", "gpt-5.4-mini")),
  )

  val usageWindows = listOf(
    UsageWindow("Claude", "claudeAgent", "5h window", 28.0, "2026-12-07T14:30:00Z", account = "Max"),
    UsageWindow("Codex", "codex", "5h window", 12.0, "2026-12-07T15:00:00Z", account = "Pro"),
    UsageWindow("Claude", "claudeAgent", "7d window", 76.0, "2026-12-11T09:00:00Z", account = "Max"),
  )

  val usageTotals = UsageTotals(tokens = 1_428_900L, estimatedUsd = 14.82, partial = false)

  fun snapshot(includeSettled: Boolean = true): ThreadSnapshot {
    val t1Status = when (approvalResolved) {
      "accept" -> ThreadStatus.Running
      "decline" -> ThreadStatus.Waiting
      else -> ThreadStatus.Approval
    }
    val t2Status = if (runningStopped) ThreadStatus.Stopped else ThreadStatus.Running
    val t3Status = if ("demo-3" in settledIds) ThreadStatus.Done else ThreadStatus.Idle
    val allRows = listOf(
      ThreadRow("demo-1", "Fix DPoP retry race on reconnect", "tick", t1Status, settled = "demo-1" in settledIds),
      ThreadRow("demo-2", "Add rotary crown smooth scrolling", "t3code", t2Status, settled = "demo-2" in settledIds),
      ThreadRow("demo-3", "Add provider remaining-quota bars", "tick", t3Status, settled = "demo-3" in settledIds),
    ).sortedWith(compareBy<ThreadRow> { it.settled }.thenBy { it.status.priority })
    val rows = if (includeSettled) allRows else allRows.filter { !it.settled }
    return ThreadSnapshot(
      threads = rows,
      total = rows.size,
      attention = rows.count { !it.settled && it.status.priority == 0 },
      projects = projects,
      settledCount = rows.count { it.settled },
    )
  }

  fun detail(threadId: String): ThreadDetail {
    val baseRows = when (threadId) {
      "demo-1" -> mutableListOf(
        ConversationRow("m1", "You", "Reproduce the DPoP nonce mismatch on reconnect and verify unit tests pass.", MessageRole.User),
        ConversationRow("m2", "Proposed plan", "1. Cache fresh server nonce per origin.\n2. Retry `401` once with updated proof.\n3. Add unit test in `DpopTest.kt`.", MessageRole.Plan),
        ConversationRow(
          "m3",
          "Assistant",
          when (approvalResolved) {
            "accept" -> "**Approved once.** Running `testDirectDebugUnitTest` — *all tests passing*."
            "decline" -> "Command declined. Waiting for your next instruction."
            else -> "Updated `WatchApi.kt` to refresh the **DPoP proof** when nonces rotate. *Ready to run unit tests.*"
          },
          MessageRole.Assistant,
        ),
      )
      "demo-2" -> mutableListOf(
        ConversationRow("m4", "You", "Wire rotary encoder scroll events so the watch crown scrolls smoothly.", MessageRole.User),
        ConversationRow("m5", "Assistant", if (runningStopped) "Run interrupted on your watch." else "Wiring `SOURCE_ROTARY_ENCODER` into `ScrollView` with *smoothScrollBy*…", MessageRole.Assistant),
      )
      else -> mutableListOf(
        ConversationRow("m6", "You", "Color provider remaining-quota tracks by driver with low-quota alerts.", MessageRole.User),
        ConversationRow("m7", "Assistant", "Added **provider-colored quota bars** with *30% amber* and *10% red* alerts.", MessageRole.Assistant),
      )
    }
    extraReplies[threadId]?.let(baseRows::addAll)

    val approval = if (threadId == "demo-1" && approvalResolved == null) {
      Approval("demo-req-1", "Run gradle testDirectDebugUnitTest in apps/watch", canAccept = true, canDecline = true)
    } else {
      null
    }
    val activeRun = when {
      threadId == "demo-2" && !runningStopped -> "demo-run-2"
      threadId == "demo-1" && approvalResolved == "accept" -> "demo-run-1"
      else -> null
    }
    return ThreadDetail(
      title = snapshot(includeSettled = true).threads.firstOrNull { it.id == threadId }?.title ?: "Demo thread",
      page = ConversationPage(baseRows, olderCursor = null),
      activeRunId = activeRun,
      latestRunId = "demo-latest-$threadId",
      settled = threadId in settledIds,
      archived = false,
      hasPendingRequests = approval != null,
      approval = approval,
      canOperate = true,
    )
  }

  fun applyAction(threadId: String, action: ThreadAction) {
    val type = action.payload.optString("type")
    when (type) {
      "runtime-request.respond" -> approvalResolved = action.payload.optString("decision")
      "run.interrupt" -> if (threadId == "demo-2") runningStopped = true else approvalResolved = "decline"
      "thread.settle" -> settledIds.add(threadId)
      "thread.unsettle" -> settledIds.remove(threadId)
      "message.dispatch" -> {
        val text = action.payload.optString("text")
        val list = extraReplies.getOrPut(threadId) { ArrayList() }
        list.add(ConversationRow("demo-u-${list.size}", "You", text, MessageRole.User))
        list.add(ConversationRow("demo-a-${list.size}", "Assistant", "Got it *(demo mode)*. Pair a real T3 Code machine to run live agents.", MessageRole.Assistant))
      }
    }
  }

  companion object {
    const val DEMO_ORIGIN = "demo://macbook-pro"
  }
}
