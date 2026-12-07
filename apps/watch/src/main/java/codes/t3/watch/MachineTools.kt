package codes.t3.watch

import org.json.JSONArray
import org.json.JSONObject
import java.time.LocalDate
import java.time.ZoneId
import java.util.Locale
import java.util.UUID

internal data class ProviderChoice(val instanceId: String, val label: String, val models: List<String>)
internal data class UsageWindow(
  val provider: String,
  val driver: String,
  val label: String,
  val usedPercent: Double,
  val resetsAt: String?,
  val account: String? = null,
)

internal data class PeerLinkInfo(
  val environmentId: String,
  val label: String,
  val url: String?,
  val status: String,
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
  explicitTitle: String? = null,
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
  val title = explicitTitle?.trim()?.take(100)?.takeIf { it.isNotEmpty() } ?: run {
    val newline = draft.indexOf('\n')
    (if (newline == -1) draft else draft.substring(0, newline)).trim().take(100)
  }
  return JSONObject()
    .put("commandId", id)
    .put("threadId", id)
    .put("projectId", project.id)
    .put("title", title)
    .put("creationSource", "mobile")
    .put("modelSelection", selected)
    .put("runtimeMode", "approval-required")
    .put("interactionMode", "default")
    .put("workspaceStrategy", JSONObject().put("type", "root"))
    .put("initialMessage", JSONObject().put("messageId", id).put("text", draft).put("attachments", JSONArray()))
}

internal fun matchTransferProject(
  sourceProjectTitle: String?,
  targetProjects: List<ProjectChoice>,
): ProjectChoice? {
  if (targetProjects.isEmpty()) return null
  val needle = sourceProjectTitle?.trim()
  if (!needle.isNullOrEmpty()) {
    targetProjects.firstOrNull { it.title.equals(needle, ignoreCase = true) }?.let { return it }
  }
  return if (targetProjects.size == 1) targetProjects[0] else null
}

internal fun pickTransferModel(
  project: ProjectChoice,
  providers: List<ProviderChoice>,
): Pair<ProviderChoice, String>? {
  if (providers.isEmpty()) return null
  val preferred = project.defaultModel
  val configuredModel = preferred?.textOrNull("model")
  val configuredProvider = preferred?.textOrNull("instanceId") ?: preferred?.textOrNull("provider")
  if (configuredProvider != null && configuredModel != null) {
    val match = providers.firstOrNull { it.instanceId == configuredProvider && configuredModel in it.models }
    if (match != null) return match to configuredModel
  }
  val first = providers[0]
  return first.models.firstOrNull()?.let { first to it }
}

internal fun buildTransferPrompt(
  sourceMachineLabel: String,
  threadTitle: String,
  detail: ThreadDetail?,
): String {
  val header = "Continue this thread transferred from $sourceMachineLabel.\nOriginal title: $threadTitle"
  val rows = detail?.page?.rows.orEmpty()
  if (rows.isEmpty()) return header
  val selected = ArrayList<String>()
  var budget = 3600 - header.length - 32
  for (i in rows.size - 1 downTo 0) {
    val row = rows[i]
    val speaker = when (row.role) {
      MessageRole.User, MessageRole.QueuedUser -> "User"
      MessageRole.Assistant -> "Assistant"
      MessageRole.Plan -> "Proposed plan"
      MessageRole.Agent -> "Agent"
    }
    val body = row.text.trim().take(700)
    if (body.isEmpty()) continue
    val entry = "$speaker: $body"
    if (entry.length + 2 > budget) {
      if (selected.isEmpty() && budget > 80) {
        selected.add(entry.take(budget - 1) + "…")
      }
      break
    }
    selected.add(entry)
    budget -= entry.length + 2
    if (selected.size >= 8) break
  }
  if (selected.isEmpty()) return header
  selected.reverse()
  val sb = StringBuilder(header.length + 32 + selected.sumOf { it.length + 2 })
  sb.append(header).append("\n\nRecent context:\n")
  for (i in selected.indices) {
    if (i > 0) sb.append("\n\n")
    sb.append(selected[i])
  }
  return sb.toString().take(3950)
}

private class LimitAccountEntry(
  val key: String,
  val driver: String,
  var displayName: String?,
  var email: String?,
  var plan: String?,
  var sourceLabel: String?,
  var checkedAtMs: Long,
  var windows: List<RawUsageWindow>,
)

private class RawUsageWindow(
  val label: String,
  val usedPercent: Double,
  val resetsAt: String?,
)

internal fun usageWindows(config: JSONObject): List<UsageWindow> {
  val accounts = LinkedHashMap<String, LimitAccountEntry>()

  fun accountIdentityKey(
    driver: String,
    email: String?,
    workspaceId: String?,
    fingerprint: String?,
    fallbackKey: String,
  ): String {
    val normEmail = email?.trim()?.lowercase(Locale.US)?.takeIf { it.isNotEmpty() }
    val base = when {
      normEmail != null -> "$driver:$normEmail"
      !fingerprint.isNullOrBlank() -> "$driver:cred:$fingerprint"
      else -> return fallbackKey
    }
    val ws = workspaceId?.trim()?.takeIf { it.isNotEmpty() }
    return if (ws != null) "$base:$ws" else base
  }

  fun extractRawWindows(usageLimits: JSONObject?): List<RawUsageWindow> {
    val windows = usageLimits?.optJSONArray("windows") ?: return emptyList()
    val list = ArrayList<RawUsageWindow>(windows.length())
    for (w in 0 until windows.length()) {
      val window = windows.optJSONObject(w) ?: continue
      val percent = window.optDouble("usedPercent")
      val name = window.textOrNull("label") ?: continue
      if (percent in 0.0..100.0) {
        list.add(RawUsageWindow(name, percent, window.textOrNull("resetsAt")))
      }
    }
    return list
  }

  fun mergeEntry(entry: LimitAccountEntry) {
    if (entry.windows.isEmpty()) return
    val existing = accounts[entry.key]
    if (existing == null) {
      accounts[entry.key] = entry
      return
    }
    if (entry.checkedAtMs > existing.checkedAtMs) {
      existing.windows = entry.windows
      existing.checkedAtMs = entry.checkedAtMs
    }
    if (existing.email.isNullOrBlank() && !entry.email.isNullOrBlank()) existing.email = entry.email
    if (existing.plan.isNullOrBlank() && !entry.plan.isNullOrBlank()) existing.plan = entry.plan
    if (existing.displayName.isNullOrBlank() && !entry.displayName.isNullOrBlank()) {
      existing.displayName = entry.displayName
    }
    if (existing.sourceLabel == null && entry.sourceLabel != null) {
      existing.sourceLabel = entry.sourceLabel
    }
  }

  // 1. Native provider logins (all enabled & available providers with limits)
  val providers = config.optJSONArray("providers")
  if (providers != null) {
    for (i in 0 until providers.length()) {
      val provider = providers.optJSONObject(i) ?: continue
      if (provider.has("enabled") && !provider.optBoolean("enabled", true)) continue
      if (provider.has("installed") && !provider.optBoolean("installed", true)) continue
      if (provider.optString("availability") == "unavailable") continue
      val usageLimits = provider.optJSONObject("usageLimits") ?: continue
      val raw = extractRawWindows(usageLimits)
      if (raw.isEmpty()) continue
      val driver = provider.optString("driver").ifBlank { "provider" }
      val instanceId = provider.textOrNull("instanceId") ?: "$driver#$i"
      val auth = provider.optJSONObject("auth")
      val email = auth?.textOrNull("email")
      val plan = auth?.textOrNull("label")
      val workspaceId = auth?.textOrNull("workspaceId")
      val fingerprint = usageLimits.textOrNull("credentialFingerprint")
      val key = accountIdentityKey(driver, email, workspaceId, fingerprint, "native:$instanceId")
      val displayName = provider.textOrNull("displayName") ?: driverDisplayName(driver)
      val checkedAtMs = parseIsoTimestampMs(usageLimits.optString("checkedAt"))
      mergeEntry(
        LimitAccountEntry(
          key = key,
          driver = driver,
          displayName = displayName,
          email = email,
          plan = plan,
          sourceLabel = null,
          checkedAtMs = checkedAtMs,
          windows = raw,
        ),
      )
    }
  }

  // 2. External / pooled subscription hubs (usageLimitSources, e.g. CLIProxy multi-account pools)
  val limitSources = config.optJSONArray("usageLimitSources")
  if (limitSources != null) {
    for (s in 0 until limitSources.length()) {
      val source = limitSources.optJSONObject(s) ?: continue
      val sourceId = source.textOrNull("id") ?: "source#$s"
      val sourceLabel = source.textOrNull("label")
      val sourceAccounts = source.optJSONArray("accounts") ?: continue
      for (a in 0 until sourceAccounts.length()) {
        val acc = sourceAccounts.optJSONObject(a) ?: continue
        val usageLimits = acc.optJSONObject("usageLimits") ?: continue
        val raw = extractRawWindows(usageLimits)
        if (raw.isEmpty()) continue
        val driver = acc.optString("driver").ifBlank { "provider" }
        val accId = acc.textOrNull("id") ?: "$a"
        val email = acc.textOrNull("email")
        val plan = acc.textOrNull("plan")
        val workspaceId = acc.textOrNull("workspaceId")
        val fingerprint = usageLimits.textOrNull("credentialFingerprint")
        val fallback = "hub:$sourceId:$accId${if (workspaceId != null) ":$workspaceId" else ""}"
        val key = accountIdentityKey(driver, email, workspaceId, fingerprint, fallback)
        val hubName = accId.removeSuffix(".json").removeSuffix(".JSON")
        val checkedAtMs = parseIsoTimestampMs(usageLimits.optString("checkedAt"))
        mergeEntry(
          LimitAccountEntry(
            key = key,
            driver = driver,
            displayName = driverDisplayName(driver),
            email = email ?: hubName,
            plan = plan,
            sourceLabel = sourceLabel,
            checkedAtMs = checkedAtMs,
            windows = raw,
          ),
        )
      }
    }
  }

  val driverCounts = HashMap<String, Int>()
  for (entry in accounts.values) {
    driverCounts[entry.driver] = (driverCounts[entry.driver] ?: 0) + 1
  }

  val result = ArrayList<UsageWindow>()
  for (entry in accounts.values) {
    val providerTitle = entry.displayName ?: driverDisplayName(entry.driver)
    val multipleOfDriver = (driverCounts[entry.driver] ?: 0) > 1
    val accountTag = buildAccountTag(
      email = entry.email,
      plan = entry.plan,
      sourceLabel = entry.sourceLabel,
      alwaysIdentify = multipleOfDriver || entry.sourceLabel != null,
    )
    for (w in entry.windows) {
      result.add(
        UsageWindow(
          provider = providerTitle,
          driver = entry.driver,
          label = w.label,
          usedPercent = w.usedPercent,
          resetsAt = w.resetsAt,
          account = accountTag,
        ),
      )
    }
  }
  return result
}

private fun driverDisplayName(driver: String): String = when (driver) {
  "claudeAgent", "claude" -> "Claude"
  "codex" -> "Codex"
  "cursor" -> "Cursor"
  "opencode" -> "OpenCode"
  "antigravity" -> "Antigravity"
  "grok" -> "Grok"
  "kiro" -> "Kiro"
  "pi" -> "Pi"
  "muse" -> "Muse"
  else -> driver.replaceFirstChar { it.uppercaseChar() }.ifBlank { "Provider" }
}

private fun buildAccountTag(
  email: String?,
  plan: String?,
  sourceLabel: String?,
  alwaysIdentify: Boolean,
): String? {
  val parts = ArrayList<String>(3)
  val cleanPlan = plan?.trim()?.takeIf { it.isNotEmpty() }
  val cleanEmail = email?.trim()?.takeIf { it.isNotEmpty() }
  val cleanSource = sourceLabel?.trim()?.takeIf { it.isNotEmpty() }
  if (cleanPlan != null) parts.add(cleanPlan)
  if (cleanEmail != null && (alwaysIdentify || cleanPlan == null)) {
    val at = cleanEmail.indexOf('@')
    parts.add(if (at > 0 && cleanEmail.length > 22) cleanEmail.substring(0, at) else cleanEmail)
  }
  if (cleanSource != null && parts.none { it.equals(cleanSource, ignoreCase = true) }) {
    parts.add(cleanSource)
  }
  return if (parts.isEmpty()) null else parts.joinToString(" · ")
}

internal fun parsePeerLinks(response: JSONObject): List<PeerLinkInfo> {
  val links = response.optJSONArray("links") ?: return emptyList()
  val result = ArrayList<PeerLinkInfo>(links.length())
  for (i in 0 until links.length()) {
    val item = links.optJSONObject(i) ?: continue
    val id = item.textOrNull("environmentId") ?: continue
    val label = item.textOrNull("label") ?: id
    val urls = item.optJSONArray("urls")
    val url = if (urls != null && urls.length() > 0) urls.optString(0).takeIf { it.isNotBlank() } else null
    val status = item.optString("status", "reachable")
    result.add(PeerLinkInfo(id, label, url, status))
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
