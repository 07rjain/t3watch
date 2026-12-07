package codes.t3.watch

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId

class MachineToolsTest {
  @Test
  fun launchUsesTheSelectedProjectAndProviderWithoutEscalatingRuntime() {
    val selection = JSONObject("""{"instanceId":"p","model":"standard","options":{"effort":"low"}}""")
    val project = ProjectChoice("project-one", "Project", selection)
    val provider = ProviderChoice("p", "Provider", listOf("standard", "other"))
    val launch = launchPayload(project, provider, "standard", "First line\nSecond line")
    val message = launch.getJSONObject("initialMessage")
    assertEquals("project-one", launch.getString("projectId"))
    assertEquals("approval-required", launch.getString("runtimeMode"))
    assertEquals("root", launch.getJSONObject("workspaceStrategy").getString("type"))
    assertEquals("First line", launch.getString("title"))
    assertEquals("First line\nSecond line", message.getString("text"))
    assertEquals("low", launch.getJSONObject("modelSelection").getJSONObject("options").getString("effort"))
    assertEquals(launch.getString("commandId"), message.getString("messageId"))
    assertFalse(launchPayload(project, provider, "other", "Message").getJSONObject("modelSelection").has("options"))
  }

  @Test
  fun usageCountsCachedTokensAndDoesNotCountReasoningTwice() {
    val bucket = JSONObject("""{"costUsd":0.12,"unpricedRecords":1,"totals":{
      "uncachedInputTokens":30,"cachedInputTokens":10,"cacheCreationTokens":5,"outputTokens":15,"reasoningTokens":9}}""")
    val totals = usageTotals(JSONObject().put("buckets", JSONArray().put(bucket)))
    assertEquals(60L, totals.tokens)
    assertEquals(0.12, totals.estimatedUsd, 0.0001)
    assertTrue(totals.partial)
    val request = todayUsageRequest(ZoneId.of("Asia/Kolkata"), LocalDate.parse("2026-12-03"))
    assertEquals("Asia/Kolkata", request.getString("timeZone"))
    assertEquals(request.getString("sinceDay"), request.getString("untilDay"))
  }

  @Test
  fun filtersDisabledProvidersAndRejectsDirectoryPaths() {
    val ready = JSONObject("""{"enabled":true,"installed":true,"instanceId":"p","driver":"codex","models":[{"slug":"model"}]}""")
    val unavailable = JSONObject(ready.toString()).put("instanceId", "q").put("availability", "unavailable")
    val config = JSONObject().put("providers", JSONArray().put(unavailable).put(ready))
    assertEquals(listOf(ProviderChoice("p", "codex", listOf("model"))), providerChoices(config))
    assertTrue(isProjectFolderName("New project"))
    assertFalse(isProjectFolderName("../New project"))
    assertFalse(isProjectFolderName("a\\b"))
  }

  @Test
  fun parsesUsageWindowDriverAndRemainingPercent() {
    val provider = JSONObject("""{"driver":"claudeAgent","displayName":"Claude Code","usageLimits":{"windows":[{"label":"5h","usedPercent":26.4,"resetsAt":"2026-12-03T12:00:00Z"}]}}""")
    val window = usageWindows(JSONObject().put("providers", JSONArray().put(provider))).single()
    assertEquals("claudeAgent", window.driver)
    assertEquals("Claude Code", window.provider)
    assertEquals(74, remainingPercent(window.usedPercent))
    assertEquals(0, remainingPercent(120.0))
    assertEquals(100, remainingPercent(-5.0))
  }

  @Test
  fun collectsAllSubscriptionsFromProvidersAndUsageLimitSources() {
    val config = JSONObject(
      """
      {
        "providers": [
          {
            "instanceId": "claude-1",
            "driver": "claudeAgent",
            "displayName": "Claude",
            "enabled": true,
            "installed": true,
            "auth": { "email": "alice@example.com", "label": "Max" },
            "usageLimits": {
              "checkedAt": "2026-12-07T10:00:00Z",
              "windows": [{ "label": "5h", "usedPercent": 20.0 }]
            }
          },
          {
            "instanceId": "codex-1",
            "driver": "codex",
            "displayName": "Codex",
            "enabled": true,
            "installed": true,
            "auth": { "email": "alice@example.com", "label": "Pro" },
            "usageLimits": {
              "checkedAt": "2026-12-07T10:00:00Z",
              "windows": [{ "label": "5h", "usedPercent": 45.0 }]
            }
          }
        ],
        "usageLimitSources": [
          {
            "id": "cliproxy-1",
            "label": "CLIProxy",
            "accounts": [
              {
                "id": "alice-dup.json",
                "driver": "claudeAgent",
                "email": "alice@example.com",
                "plan": "Max",
                "usageLimits": {
                  "checkedAt": "2026-12-07T11:00:00Z",
                  "windows": [{ "label": "5h", "usedPercent": 35.0 }]
                }
              },
              {
                "id": "work-claude.json",
                "driver": "claudeAgent",
                "email": "work@company.com",
                "plan": "Team",
                "usageLimits": {
                  "checkedAt": "2026-12-07T11:00:00Z",
                  "windows": [{ "label": "5h", "usedPercent": 60.0 }]
                }
              }
            ]
          }
        ]
      }
      """.trimIndent(),
    )
    val windows = usageWindows(config)
    assertEquals(3, windows.size)
    // Deduplicated alice@example.com keeps fresher 35% from CLIProxy
    assertEquals(35.0, windows[0].usedPercent, 0.01)
    assertTrue(windows[0].account!!.contains("Max"))
    assertEquals("Codex", windows[1].provider)
    assertEquals("Claude", windows[2].provider)
    assertEquals(60.0, windows[2].usedPercent, 0.01)
    assertTrue(windows[2].account!!.contains("Team"))
    assertTrue(windows[2].account!!.contains("CLIProxy"))
  }

  @Test
  fun matchesTransferProjectAndBuildsBoundedTransferPrompt() {
    val projects = listOf(
      ProjectChoice("p1", "web-app", null),
      ProjectChoice("p2", "T3Watch", JSONObject("""{"instanceId":"c","model":"sonnet"}""")),
    )
    assertEquals("p2", matchTransferProject("t3watch", projects)?.id)
    assertNull(matchTransferProject("missing", projects))
    assertEquals("p1", matchTransferProject("missing", listOf(projects[0]))?.id)

    val providers = listOf(ProviderChoice("c", "Claude", listOf("opus", "sonnet")))
    assertEquals("sonnet", pickTransferModel(projects[1], providers)?.second)
    assertEquals("opus", pickTransferModel(projects[0], providers)?.second)

    val detail = ThreadDetail(
      title = "Fix layout",
      page = ConversationPage(
        listOf(
          ConversationRow("1", "You", "Fix the blank card", MessageRole.User),
          ConversationRow("2", "Assistant", "Found the root cause in DotView.", MessageRole.Assistant),
        ),
        olderCursor = null,
      ),
      activeRunId = null,
      latestRunId = "r1",
      settled = false,
      archived = false,
      hasPendingRequests = false,
      approval = null,
      canOperate = true,
    )
    val prompt = buildTransferPrompt("macbook", "Fix layout", detail)
    assertTrue(prompt.contains("transferred from macbook"))
    assertTrue(prompt.contains("Fix the blank card"))
    assertTrue(prompt.contains("DotView"))
    assertTrue(prompt.length <= 3950)

    val payload = launchPayload(projects[1], providers[0], "sonnet", prompt, explicitTitle = "Fix layout")
    assertEquals("Fix layout", payload.getString("title"))
  }
}
