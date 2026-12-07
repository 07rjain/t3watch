package codes.t3.watch

import org.json.JSONArray
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.net.URI
import java.security.MessageDigest
import java.util.Locale
import javax.net.ssl.HttpsURLConnection

internal data class ReleaseInfo(
  val tag: String,
  val version: String,
  val title: String,
  val notes: String,
  val publishedDate: String?,
  val apkUrl: String?,
  val apkName: String?,
  val apkSizeBytes: Long,
  val sha256: String?,
  val sha256AssetUrl: String?,
)

internal data class NoteEntry(val text: String, val isHeading: Boolean = false)

internal object AppUpdater {
  private const val RELEASES_URL = "https://api.github.com/repos/07rjain/t3watch/releases?per_page=5"
  private const val MAX_JSON_BYTES = 512 * 1024
  private const val MAX_APK_BYTES = 20L * 1024 * 1024
  private const val MAX_REDIRECTS = 5
  private val TRUSTED_DOWNLOAD_HOSTS = setOf(
    "github.com",
    "objects.githubusercontent.com",
    "release-assets.githubusercontent.com",
    "github-releases.githubusercontent.com",
  )

  fun fetchReleases(
    connect: (URI) -> HttpsURLConnection = { it.toURL().openConnection() as HttpsURLConnection },
  ): List<ReleaseInfo> {
    val raw = httpGetString(URI(RELEASES_URL), MAX_JSON_BYTES, connect, githubApi = true)
    return parseReleases(JSONArray(raw))
  }

  fun downloadVerifiedApk(
    release: ReleaseInfo,
    destination: File,
    onProgress: (Int) -> Unit = {},
    connect: (URI) -> HttpsURLConnection = { it.toURL().openConnection() as HttpsURLConnection },
  ): File {
    val apkUrl = release.apkUrl ?: throw WatchIssue("This release has no APK download.")
    val expectedHash = release.sha256 ?: release.sha256AssetUrl?.let { shaUrl ->
      val body = httpGetString(URI(shaUrl), 4 * 1024, connect, githubApi = false)
      parseSha256File(body)
    } ?: throw WatchIssue("Missing SHA-256 checksum for this release.")

    val connection = openTrustedHttps(URI(apkUrl), connect, githubApi = false)
    var ok = false
    try {
      val contentLength = connection.contentLengthLong.takeIf { it > 0L }
        ?: release.apkSizeBytes.takeIf { it > 0L }
      if (contentLength != null && contentLength > MAX_APK_BYTES) {
        throw WatchIssue("Update package is unexpectedly large.")
      }
      destination.parentFile?.mkdirs()
      val actualHash = connection.inputStream.use { input ->
        streamAndHash(input, destination, contentLength, onProgress)
      }
      if (!actualHash.equals(expectedHash, ignoreCase = true)) {
        destination.delete()
        throw WatchIssue("Update checksum verification failed.")
      }
      ok = true
      return destination
    } finally {
      if (!ok) {
        destination.delete()
        connection.disconnect()
      }
    }
  }

  internal fun streamAndHash(
    input: InputStream,
    destination: File,
    totalBytes: Long?,
    onProgress: (Int) -> Unit,
  ): String {
    val digest = MessageDigest.getInstance("SHA-256")
    val buffer = ByteArray(16_384)
    var downloaded = 0L
    var lastPercent = -1
    FileOutputStream(destination).use { out ->
      while (true) {
        val read = input.read(buffer)
        if (read == -1) break
        downloaded += read
        if (downloaded > MAX_APK_BYTES) {
          throw WatchIssue("Update package is unexpectedly large.")
        }
        digest.update(buffer, 0, read)
        out.write(buffer, 0, read)
        if (totalBytes != null && totalBytes > 0L) {
          val pct = ((downloaded * 100L) / totalBytes).toInt().coerceIn(0, 100)
          if (pct != lastPercent) {
            lastPercent = pct
            onProgress(pct)
          }
        }
      }
      out.flush()
    }
    if (downloaded == 0L) throw WatchIssue("Downloaded update package was empty.")
    return toHex(digest.digest())
  }

  private fun httpGetString(
    initialUri: URI,
    limit: Int,
    connect: (URI) -> HttpsURLConnection,
    githubApi: Boolean,
  ): String {
    val connection = openTrustedHttps(initialUri, connect, githubApi)
    var reusable = false
    try {
      val data = connection.inputStream.use { stream ->
        val out = java.io.ByteArrayOutputStream(4_096.coerceAtMost(limit))
        val buf = ByteArray(8_192)
        while (true) {
          val read = stream.read(buf)
          if (read == -1) break
          if (out.size() + read > limit) throw WatchIssue("Update response was too large.")
          out.write(buf, 0, read)
        }
        out.toString("UTF-8")
      }
      reusable = true
      return data
    } finally {
      if (!reusable) connection.disconnect()
    }
  }

  private fun openTrustedHttps(
    initialUri: URI,
    connect: (URI) -> HttpsURLConnection,
    githubApi: Boolean,
  ): HttpsURLConnection {
    var current = initialUri
    repeat(MAX_REDIRECTS + 1) {
      validateUpdateUri(current, allowApiHost = githubApi)
      val connection = connect(current)
      connection.instanceFollowRedirects = false
      connection.connectTimeout = 7_000
      connection.readTimeout = 15_000
      connection.useCaches = false
      connection.requestMethod = "GET"
      connection.setRequestProperty("User-Agent", "TickWatch")
      if (githubApi) {
        connection.setRequestProperty("Accept", "application/vnd.github+json")
      }
      val status = connection.responseCode
      if (status in 301..308 && status != 304) {
        val location = connection.getHeaderField("Location")
        connection.disconnect()
        if (location.isNullOrBlank()) throw WatchIssue("Update download redirect was invalid.")
        current = current.resolve(location)
        return@repeat
      }
      if (status !in 200..299) {
        connection.disconnect()
        throw WatchIssue("Couldn’t check GitHub releases (HTTP $status).")
      }
      return connection
    }
    throw WatchIssue("Too many redirects while downloading update.")
  }

  internal fun validateUpdateUri(uri: URI, allowApiHost: Boolean = false) {
    val host = uri.host?.lowercase(Locale.ROOT)?.trimEnd('.')
    val trusted = host != null && (
      host in TRUSTED_DOWNLOAD_HOSTS || (allowApiHost && host == "api.github.com")
    )
    if (!uri.scheme.equals("https", ignoreCase = true) || uri.rawUserInfo != null || !trusted) {
      throw WatchIssue("Refused untrusted update URL.")
    }
  }

  internal fun parseReleases(array: JSONArray): List<ReleaseInfo> {
    val out = ArrayList<ReleaseInfo>(array.length())
    for (i in 0 until array.length()) {
      val item = array.optJSONObject(i) ?: continue
      if (item.optBoolean("draft") || item.optBoolean("prerelease")) continue
      val tag = item.textOrNull("tag_name") ?: continue
      val version = normalizeVersion(tag)
      val title = item.textOrNull("name") ?: "Tick $version"
      val notes = item.optString("body").trim()
      val published = item.textOrNull("published_at")?.take(10)

      var apkUrl: String? = null
      var apkName: String? = null
      var apkSize = 0L
      var sha256: String? = null
      var sha256Url: String? = null

      val assets = item.optJSONArray("assets")
      if (assets != null) {
        for (a in 0 until assets.length()) {
          val asset = assets.optJSONObject(a) ?: continue
          val name = asset.textOrNull("name") ?: continue
          val url = asset.textOrNull("browser_download_url") ?: continue
          when {
            name.endsWith(".apk", ignoreCase = true) && apkUrl == null -> {
              apkUrl = url
              apkName = name
              apkSize = asset.optLong("size")
              sha256 = parseAssetDigest(asset.textOrNull("digest"))
            }
            name.endsWith(".SHA256", ignoreCase = true) && sha256Url == null -> {
              sha256Url = url
            }
          }
        }
      }

      out.add(
        ReleaseInfo(
          tag = tag,
          version = version,
          title = title,
          notes = notes,
          publishedDate = published,
          apkUrl = apkUrl,
          apkName = apkName,
          apkSizeBytes = apkSize,
          sha256 = sha256,
          sha256AssetUrl = sha256Url,
        ),
      )
    }
    return out
  }

  internal fun normalizeVersion(raw: String): String {
    val trimmed = raw.trim()
    return if (trimmed.startsWith('v') || trimmed.startsWith('V')) trimmed.substring(1) else trimmed
  }

  internal fun compareVersions(a: String, b: String): Int {
    val partsA = parseSemVer(a)
    val partsB = parseSemVer(b)
    if (partsA == null || partsB == null) return normalizeVersion(a).compareTo(normalizeVersion(b))
    for (i in 0 until 3) {
      val diff = partsA[i].compareTo(partsB[i])
      if (diff != 0) return diff
    }
    return 0
  }

  internal fun isUpdateAvailable(installedVersion: String, latestVersion: String): Boolean =
    compareVersions(latestVersion, installedVersion) > 0

  private fun parseSemVer(raw: String): IntArray? {
    val clean = normalizeVersion(raw)
    val end = clean.indexOfFirst { it == '-' || it == '+' }.let { if (it == -1) clean.length else it }
    val core = clean.substring(0, end)
    val out = IntArray(3)
    var part = 0
    var value = 0
    var hasDigit = false
    for (i in 0 until core.length) {
      val c = core[i]
      if (c == '.') {
        if (!hasDigit || part >= 2) return null
        out[part++] = value
        value = 0
        hasDigit = false
      } else if (c in '0'..'9') {
        value = value * 10 + (c - '0')
        if (value > 999_999) return null
        hasDigit = true
      } else {
        return null
      }
    }
    if (!hasDigit) return null
    out[part] = value
    return out
  }

  internal fun parseAssetDigest(digest: String?): String? {
    if (digest == null) return null
    val trimmed = digest.trim()
    val hex = if (trimmed.startsWith("sha256:", ignoreCase = true)) trimmed.substring(7) else trimmed
    return hex.takeIf(::isHex64)?.lowercase(Locale.ROOT)
  }

  internal fun parseSha256File(content: String): String? {
    val trimmed = content.trim()
    if (trimmed.length < 64) return null
    val token = trimmed.substring(0, 64)
    if (trimmed.length > 64 && !trimmed[64].isWhitespace()) return null
    return token.takeIf(::isHex64)?.lowercase(Locale.ROOT)
  }

  private fun isHex64(s: String): Boolean {
    if (s.length != 64) return false
    for (i in 0 until 64) {
      val c = s[i]
      val ok = (c in '0'..'9') || (c in 'a'..'f') || (c in 'A'..'F')
      if (!ok) return false
    }
    return true
  }

  private fun toHex(bytes: ByteArray): String {
    val hex = CharArray(bytes.size * 2)
    val digits = "0123456789abcdef"
    for (i in bytes.indices) {
      val b = bytes[i].toInt() and 0xFF
      hex[i * 2] = digits[b ushr 4]
      hex[i * 2 + 1] = digits[b and 0x0F]
    }
    return String(hex)
  }

  internal fun formatReleaseNotes(markdown: String, maxEntries: Int = 18): List<NoteEntry> {
    if (markdown.isBlank()) return emptyList()
    val entries = ArrayList<NoteEntry>()
    var inCodeBlock = false
    val lines = markdown.split('\n')
    for (rawLine in lines) {
      if (entries.size >= maxEntries) break
      val line = rawLine.trim()
      if (line.startsWith("```")) {
        inCodeBlock = !inCodeBlock
        continue
      }
      if (inCodeBlock || line.isEmpty() || line.startsWith("---")) continue

      if (line.startsWith("#")) {
        val heading = stripInlineMarkdown(line.trimStart('#').trim())
        if (heading.isNotEmpty()) {
          // Skip repetitive top-level version title and manual ADB verification block on watch.
          if (line.startsWith("# ") && !line.startsWith("##")) continue
          if (heading.equals("Verify & Install", ignoreCase = true) ||
            heading.equals("Install", ignoreCase = true)
          ) {
            break
          }
          entries.add(NoteEntry(heading, isHeading = true))
        }
        continue
      }

      val cleaned = when {
        line.startsWith("- ") || line.startsWith("* ") -> "• ${stripInlineMarkdown(line.substring(2).trim())}"
        else -> stripInlineMarkdown(line)
      }
      if (cleaned.isNotEmpty()) entries.add(NoteEntry(cleaned))
    }
    return entries
  }

  private fun stripInlineMarkdown(text: String): String {
    val sb = StringBuilder(text.length)
    var i = 0
    val n = text.length
    while (i < n) {
      val c = text[i]
      if (c == '`') {
        i++
        continue
      }
      if (c == '*' && i + 1 < n && text[i + 1] == '*') {
        i += 2
        continue
      }
      if (c == '[') {
        val closeBracket = text.indexOf(']', i + 1)
        if (closeBracket > i + 1 && closeBracket + 1 < n && text[closeBracket + 1] == '(') {
          val closeParen = text.indexOf(')', closeBracket + 2)
          if (closeParen > closeBracket + 2) {
            sb.append(text, i + 1, closeBracket)
            i = closeParen + 1
            continue
          }
        }
      }
      sb.append(c)
      i++
    }
    return sb.toString().trim()
  }

  internal fun formatBytes(bytes: Long): String = when {
    bytes <= 0L -> ""
    bytes >= 1024L * 1024L -> String.format(Locale.US, "%.2f MB", bytes / (1024.0 * 1024.0))
    else -> "${(bytes + 512L) / 1024L} KB"
  }

  const val BUILT_IN_NOTES =
    "## Highlights\n" +
      "- **Fixed blank machine & update cards**: Fixed status dot measurement in grouped rows so Environments and the Updates card render cleanly on Wear OS.\n" +
      "- **Auto-remove Demo mode**: Demo machine and demo usage are automatically removed as soon as a real T3 Code machine is paired.\n" +
      "- **All subscriptions in Usage**: Now displays every provider subscription and external limit source (such as CLIProxy multi-account pools) with plan and account labels.\n" +
      "- **Settle & unsettle via Hamburger menu (☰)**: Open the new ☰ menu on Threads or conversations to settle/reopen threads and toggle settled thread visibility.\n" +
      "- **Markdown formatting**: Renders **bold**, *italic*, inline `code`, headings, and bullets cleanly in conversations.\n" +
      "- **Link machines & transfer threads**: Pair multiple T3 Code machines and transfer a thread to another machine via a confirmation popup."
}
