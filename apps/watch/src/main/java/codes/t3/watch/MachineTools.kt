package codes.t3.watch

import org.json.JSONArray
import org.json.JSONObject
import java.time.LocalDate
import java.time.ZoneId
import java.util.UUID

internal data class ProviderChoice(val instanceId: String, val label: String, val models: List<String>)
internal data class UsageWindow(
  val provider: String,
  val driver: String,
  val label: String,
  val usedPercent: Double,
  val resetsAt: String?,
)

internal fun remainingPercent(usedPercent: Double): Int =
  kotlin.math.round((100.0 - usedPercent).coerceIn(0.0, 100.0)).toInt()
internal data class UsageTotals(val tokens: Long, val estimatedUsd: Double, val partial: Boolean)

internal fun providerChoices(config: JSONObject): List<ProviderChoice> =
  config.optJSONArray("providers")?.objects().orEmpty().mapNotNull { provider ->
    val id = provider.textOrNull("instanceId") ?: return@mapNotNull null
    if (!provider.optBoolean("enabled") || !provider.optBoolean("installed") ||
      provider.optString("availability") == "unavailable") return@mapNotNull null
    val modes = provider.optJSONArray("supportedRuntimeModes")
    if (modes != null && (0 until modes.length()).none { modes.optString(it) == "approval-required" }) {
      return@mapNotNull null
    }
    val slugs = provider.optJSONArray("models")?.objects().orEmpty()
      .filter { !it.optBoolean("isLegacy") }.sortedByDescending { it.optBoolean("isDefault") }
      .mapNotNull { it.textOrNull("slug") }.distinct()
    if (slugs.isEmpty()) return@mapNotNull null
    ProviderChoice(id, provider.textOrNull("displayName") ?: provider.optString("driver", id), slugs)
  }

internal fun launchPayload(
  project: ProjectChoice, provider: ProviderChoice, model: String, draft: String,
): JSONObject {
  require(model in provider.models && draft.isNotBlank() && draft.length <= 4000)
  val id = UUID.randomUUID().toString()
  val projectDefault = project.defaultModel
  val selected = if (projectDefault?.optString("instanceId") == provider.instanceId &&
    projectDefault.optString("model") == model) projectDefault
    else JSONObject().put("instanceId", provider.instanceId).put("model", model)
  return JSONObject().put("commandId", id).put("threadId", id)
    .put("projectId", project.id).put("title", draft.lineSequence().first().trim().take(100))
    .put("creationSource", "mobile").put("modelSelection", selected)
    .put("runtimeMode", "approval-required").put("interactionMode", "default")
    .put("workspaceStrategy", JSONObject().put("type", "root"))
    .put("initialMessage", JSONObject().put("messageId", id).put("text", draft)
      .put("attachments", JSONArray()))
}

internal fun usageWindows(config: JSONObject): List<UsageWindow> =
  config.optJSONArray("providers")?.objects().orEmpty().flatMap { provider ->
    val driver = provider.optString("driver")
    val label = provider.textOrNull("displayName") ?: driver.ifBlank { "Provider" }
    provider.optJSONObject("usageLimits")?.optJSONArray("windows")?.objects().orEmpty()
      .mapNotNull { window ->
        val percent = window.optDouble("usedPercent")
        val name = window.textOrNull("label")
        if (percent !in 0.0..100.0 || name == null) null
        else UsageWindow(label, driver, name, percent, window.textOrNull("resetsAt"))
      }
  }

internal fun todayUsageRequest(zone: ZoneId = ZoneId.systemDefault(), day: LocalDate = LocalDate.now(zone)) =
  JSONObject().put("sinceDay", day.toString()).put("untilDay", day.toString())
    .put("timeZone", zone.id).put("provisional", true)

internal fun usageTotals(summary: JSONObject): UsageTotals {
  val buckets = summary.getJSONArray("buckets").objects()
  val total = buckets.sumOf { entry ->
    val totals = entry.getJSONObject("totals")
    totals.getLong("uncachedInputTokens") + totals.getLong("cachedInputTokens") +
      totals.getLong("cacheCreationTokens") + totals.getLong("outputTokens")
  }
  val cost = buckets.sumOf { it.getDouble("costUsd") }
  val partial = buckets.any { it.optLong("unpricedRecords") > 0 } ||
    (summary.optJSONArray("accessRequests")?.length() ?: 0) > 0 ||
    summary.optJSONArray("sources")?.objects().orEmpty().any {
      it.optBoolean("refreshing") || it.optString("status") != "ok"
    }
  return UsageTotals(total, cost, partial)
}

internal fun isProjectFolderName(value: String): Boolean =
  value.isNotBlank() && value.length <= 200 && value != "." && value != ".." &&
    value.none { it == '/' || it == '\\' || it.isISOControl() }
