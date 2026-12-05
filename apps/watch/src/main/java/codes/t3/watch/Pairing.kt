package codes.t3.watch

import java.net.URI
import java.net.URLDecoder
import java.util.Locale

private val hostedOrigins = setOf(
  "https://app.t3.codes", "https://latest.app.t3.codes", "https://nightly.app.t3.codes",
)

internal class Pairing(val origin: String, val code: String) {
  companion object {
    fun parse(address: String, pairingCode: String): Pairing {
      val value = address.trim()
      require(value.isNotEmpty()) { "Enter an HTTPS address or pairing link." }
      require(value.length <= 4096) { "The pairing link is too long." }

      val link = URI(if (value.contains("://")) value else "https://$value")
      val url = if (link.scheme?.matches(Regex("t3code(?:-[a-z]+)?")) == true && link.host == "pair") {
        require(link.rawUserInfo == null)
        URI(parameter(link.rawQuery, "pairingUrl") ?: "")
      } else {
        link
      }
      val linkOrigin = httpsOrigin(url)
      val host = if (linkOrigin in hostedOrigins && url.path == "/pair") {
        parameter(url.rawQuery, "host") ?: throw IllegalArgumentException("Missing pairing host.")
      } else {
        linkOrigin
      }
      val origin = httpsOrigin(URI(if (host.contains("://")) host else "https://$host"))
      require(origin !in hostedOrigins) { "Enter the machine’s HTTPS address." }

      val code = parameter(url.rawFragment, "token") ?: parameter(url.rawQuery, "token")
        ?: pairingCode
      val normalized = code.trim().uppercase(Locale.ROOT)
      require(normalized.matches(Regex("[23456789ABCDEFGHJKLMNPQRSTUVWXYZ]{12}"))) {
        "Enter the 12-character code from the machine."
      }
      return Pairing(origin, normalized)
    }
  }
}

internal fun httpsOrigin(uri: URI): String {
  val host = uri.host
  require(uri.scheme.equals("https", ignoreCase = true) && host != null &&
    uri.rawUserInfo == null && (uri.port == -1 || uri.port in 1..65535)) {
    "Use the machine’s HTTPS address."
  }
  return URI(
    "https", null, host.lowercase(Locale.ROOT).trimEnd('.'),
    if (uri.port == 443) -1 else uri.port, null, null, null,
  ).toString()
}

private fun parameter(query: String?, name: String): String? =
  query?.split('&')?.firstNotNullOfOrNull { entry ->
    val parts = entry.split('=', limit = 2)
    if (parts.size == 2 && URLDecoder.decode(parts[0], "UTF-8") == name) {
      URLDecoder.decode(parts[1], "UTF-8").trim().ifEmpty { null }
    } else {
      null
    }
  }
