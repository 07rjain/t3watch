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
  Math.round((100.0 - usedPercent).coerceIn(0.0, 100.0)).toInt()

internal data class UsageTotals(val tokens: Long, val estimatedUsd: Double, val partial: Boolean)

internal fun providerChoices(config: JSONObject): List<ProviderChoice> {
  val providers = config.optJSONArray("providers") ?: return emptyList()
  val result = ArrayList<ProviderChoice>(providers.length())
  for (i in 0 until providers.length()) {
    val provider = providers.optJSONObject(i) ?: continue
    val id = provider.textOrNull("instanceId") ?: continue
    if (!provider.optBoolean("enabled") || !provider.optBoolean("installed") ||
      provider.optString("availability") == "unavailable"
    ) {
      continue
    }
    val modes = provider.optJSONArray("supportedRuntimeModes")
    if (modes != null) {
      var supportsApproval = false
      for (m in 0 until modes.length()) {
        if (modes.optString(m) == "approval-required") {
          supportsApproval = true
          break
        }
      }
      if (!supportsApproval) continue
    }
    val modelsArray = provider.optJSONArray("models") ?: continue
    val defaultSlugs = ArrayList<String>(2)
    val otherSlugs = ArrayList<String>(modelsArray.length())
    val seen = HashSet<String>(modelsArray.length() * 2)
    for (m in 0 until modelsArray.length()) {
      val model = modelsArray.optJSONObject(m) ?: continue
      if (model.optBoolean("isLegacy")) continue
      val slug = model.textOrNull("slug") ?: continue
      if (!seen.add(slug)) continue
      if (model.optBoolean("isDefault")) defaultSlugs.add(slug) else otherSlugs.add(slug)
    }
    defaultSlugs.addAll(otherSlugs)
    if (defaultSlugs.isEmpty()) continue
    result.add(ProviderChoice(id, provider.textOrNull("displayName") ?: provider.optString("driver", id), defaultSlugs))
  }
  return result
}

internal fun launchPayload(
  project: ProjectChoice,
  provider: ProviderChoice,
  model: String,
  draft: String,
): JSONObject {
  require(model in provider.models && draft.isNotBlank() && draft.length <= 4000)
  val id = UUID.randomUUID().toString()
  val projectDefault = project.defaultModel
  val selected = if (projectDefault?.optString("instanceId") == provider.instanceId &&
    projectDefault.optString("model") == model
  ) {
    projectDefault
  } else {
    JSONObject().put("instanceId", provider.instanceId).put("model", model)
  }
  val newline = draft.indexOf('\n')
  val firstLine = (if (newline == -1) draft else draft.substring(0, newline)).trim().take(100)
  return JSONObject()
    .put("commandId", id)
    .put("threadId", id)
    .put("projectId", project.id)
    .put("title", firstLine)
    .put("creationSource", "mobile")
    .put("modelSelection", selected)
    .put("runtimeMode", "approval-required")
    .put("interactionMode", "default")
    .put("workspaceStrategy", JSONObject().put("type", "root"))
    .put("initialMessage", JSONObject().put("messageId", id).put("text", draft).put("attachments", JSONArray()))
}

internal fun usageWindows(config: JSONObject): List<UsageWindow> {
  val providers = config.optJSONArray("providers") ?: return emptyList()
  val result = ArrayList<UsageWindow>()
  for (i in 0 until providers.length()) {
    val provider = providers.optJSONObject(i) ?: continue
    val windows = provider.optJSONObject("usageLimits")?.optJSONArray("windows") ?: continue
    val driver = provider.optString("driver")
    val label = provider.textOrNull("displayName") ?: driver.ifBlank { "Provider" }
    for (w in 0 until windows.length()) {
      val window = windows.optJSONObject(w) ?: continue
      val percent = window.optDouble("usedPercent")
      val name = window.textOrNull("label") ?: continue
      if (percent in 0.0..100.0) {
        result.add(UsageWindow(label, driver, name, percent, window.textOrNull("resetsAt")))
      }
    }
  }
  return result
}

internal fun todayUsageRequest(
  zone: ZoneId = ZoneId.systemDefault(),
  day: LocalDate = LocalDate.now(zone),
): JSONObject {
  val dayStr = day.toString()
  return JSONObject()
    .put("sinceDay", dayStr)
    .put("untilDay", dayStr)
    .put("timeZone", zone.id)
    .put("provisional", true)
}

internal fun usageTotals(summary: JSONObject): UsageTotals {
  val buckets = summary.getJSONArray("buckets")
  var total = 0L
  var cost = 0.0
  var partial = (summary.optJSONArray("accessRequests")?.length() ?: 0) > 0
  for (i in 0 until buckets.length()) {
    val entry = buckets.optJSONObject(i) ?: continue
    val totals = entry.getJSONObject("totals")
    total += totals.getLong("uncachedInputTokens") +
      totals.getLong("cachedInputTokens") +
      totals.getLong("cacheCreationTokens") +
      totals.getLong("outputTokens")
    cost += entry.getDouble("costUsd")
    if (!partial && entry.optLong("unpricedRecords") > 0) partial = true
  }
  if (!partial) {
    val sources = summary.optJSONArray("sources")
    if (sources != null) {
      for (i in 0 until sources.length()) {
        val src = sources.optJSONObject(i) ?: continue
        if (src.optBoolean("refreshing") || src.optString("status") != "ok") {
          partial = true
          break
        }
      }
    }
  }
  return UsageTotals(total, cost, partial)
}

internal fun isProjectFolderName(value: String): Boolean {
  if (value.isBlank() || value.length > 200 || value == "." || value == "..") return false
  for (i in 0 until value.length) {
    val c = value[i]
    if (c == '/' || c == '\\' || c.isISOControl()) return false
  }
  return true
}
