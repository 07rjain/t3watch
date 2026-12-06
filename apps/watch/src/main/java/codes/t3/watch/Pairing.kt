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
      val url = if (isAppPairScheme(link.scheme) && link.host == "pair") {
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
      require(isValidPairingCode(normalized)) {
        "Enter the 12-character code from the machine."
      }
      return Pairing(origin, normalized)
    }
  }
}

private fun isAppPairScheme(scheme: String?): Boolean {
  if (scheme == null) return false
  if (scheme == "t3code") return true
  if (scheme.length <= 7 || !scheme.startsWith("t3code-")) return false
  for (i in 7 until scheme.length) {
    if (scheme[i] !in 'a'..'z') return false
  }
  return true
}

private fun isValidPairingCode(code: String): Boolean {
  if (code.length != 12) return false
  for (i in 0 until 12) {
    val c = code[i]
    val ok = (c in '2'..'9') || (c in 'A'..'H') || (c in 'J'..'N') || (c in 'P'..'Z')
    if (!ok) return false
  }
  return true
}

internal fun httpsOrigin(uri: URI): String {
  val host = uri.host
  require(
    uri.scheme.equals("https", ignoreCase = true) && host != null &&
      uri.rawUserInfo == null && (uri.port == -1 || uri.port in 1..65535),
  ) {
    "Use the machine’s HTTPS address."
  }
  return URI(
    "https", null, host.lowercase(Locale.ROOT).trimEnd('.'),
    if (uri.port == 443) -1 else uri.port, null, null, null,
  ).toString()
}

private fun parameter(query: String?, name: String): String? {
  if (query.isNullOrEmpty()) return null
  var start = 0
  val len = query.length
  while (start <= len) {
    val amp = query.indexOf('&', start).let { if (it == -1) len else it }
    val eq = query.indexOf('=', start)
    if (eq in (start + 1) until amp) {
      val key = URLDecoder.decode(query.substring(start, eq), "UTF-8")
      if (key == name) {
        val value = URLDecoder.decode(query.substring(eq + 1, amp), "UTF-8").trim()
        if (value.isNotEmpty()) return value
      }
    }
    start = amp + 1
  }
  return null
}
