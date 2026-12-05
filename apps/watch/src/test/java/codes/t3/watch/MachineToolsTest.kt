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
}
