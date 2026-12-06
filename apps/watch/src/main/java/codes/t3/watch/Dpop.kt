package codes.t3.watch

import java.math.BigInteger
import java.net.URI
import java.security.KeyPair
import java.security.MessageDigest
import java.security.PublicKey
import java.security.Signature
import java.security.interfaces.ECPublicKey
import java.util.Base64
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

private val URL_ENCODER: Base64.Encoder = Base64.getUrlEncoder().withoutPadding()
private val CURVE_ORDER = BigInteger("ffffffff00000000ffffffffffffffffbce6faada7179e84f3b9cac2fc632551", 16)
private val SHA256_LOCAL = ThreadLocal.withInitial { MessageDigest.getInstance("SHA-256") }
private val HEADER_CACHE = ConcurrentHashMap<PublicKey, String>()

internal fun sha256(bytes: ByteArray): ByteArray = SHA256_LOCAL.get()!!.run {
  reset()
  digest(bytes)
}

internal fun dpopProof(
  key: KeyPair,
  method: String,
  url: URI,
  accessToken: String? = null,
  now: Long = System.currentTimeMillis() / 1000,
): String {
  val encodedHeader = encodedProtectedHeader(key.public as ECPublicKey)
  val htu = httpsOrigin(url) + url.rawPath.ifEmpty { "/" }
  val claimsJson = StringBuilder(224).apply {
    append("{\"jti\":\"").append(UUID.randomUUID().toString())
    append("\",\"iat\":").append(now)
    append(",\"htm\":\"")
    appendJsonEscaped(this, method)
    append("\",\"htu\":\"")
    appendJsonEscaped(this, htu)
    append('"')
    if (accessToken != null) {
      append(",\"ath\":\"").append(encodeBase64(sha256(accessToken.toByteArray(Charsets.UTF_8)))).append('"')
    }
    append('}')
  }.toString()

  val unsigned = "$encodedHeader.${encodeBase64(claimsJson.toByteArray(Charsets.UTF_8))}"
  val der = Signature.getInstance("SHA256withECDSA").run {
    initSign(key.private)
    update(unsigned.toByteArray(Charsets.US_ASCII))
    sign()
  }
  return "$unsigned.${encodeBase64(rawEs256Signature(der))}"
}

private fun encodedProtectedHeader(publicKey: ECPublicKey): String {
  HEADER_CACHE[publicKey]?.let { return it }
  val x = encodeBase64(unsignedCoordinate(publicKey.w.affineX.toByteArray()))
  val y = encodeBase64(unsignedCoordinate(publicKey.w.affineY.toByteArray()))
  val headerJson = "{\"typ\":\"dpop+jwt\",\"alg\":\"ES256\",\"jwk\":{\"kty\":\"EC\",\"crv\":\"P-256\",\"x\":\"$x\",\"y\":\"$y\"}}"
  val encoded = encodeBase64(headerJson.toByteArray(Charsets.UTF_8))
  if (HEADER_CACHE.size >= 16) HEADER_CACHE.clear()
  HEADER_CACHE[publicKey] = encoded
  return encoded
}

private fun appendJsonEscaped(out: StringBuilder, value: String) {
  for (i in 0 until value.length) {
    when (val c = value[i]) {
      '"' -> out.append("\\\"")
      '\\' -> out.append("\\\\")
      '\b' -> out.append("\\b")
      '\u000C' -> out.append("\\f")
      '\n' -> out.append("\\n")
      '\r' -> out.append("\\r")
      '\t' -> out.append("\\t")
      else -> if (c.code < 0x20) {
        out.append("\\u00")
        out.append(HEX[(c.code ushr 4) and 0xF])
        out.append(HEX[c.code and 0xF])
      } else {
        out.append(c)
      }
    }
  }
}

private const val HEX = "0123456789abcdef"

internal fun encodeBase64(bytes: ByteArray): String = URL_ENCODER.encodeToString(bytes)

private fun unsignedCoordinate(bytes: ByteArray): ByteArray {
  val start = if (bytes.size == 33 && bytes[0] == 0.toByte()) 1 else 0
  val length = bytes.size - start
  require(length in 1..32)
  return ByteArray(32).also { bytes.copyInto(it, 32 - length, start) }
}

private fun rawEs256Signature(der: ByteArray): ByteArray {
  // P-256 DER signatures are short enough for single-byte lengths.
  require(der.size in 8..72 && der[0] == 0x30.toByte() && der[1].toInt() == der.size - 2)
  require(der[2] == 0x02.toByte())
  val rEnd = 4 + der[3].toInt()
  require(rEnd in 5..37 && rEnd + 2 < der.size && der[rEnd] == 0x02.toByte())
  require(rEnd + 2 + der[rEnd + 1].toInt() == der.size)
  val r = unsignedCoordinate(der.copyOfRange(4, rEnd))
  val s = BigInteger(1, der.copyOfRange(rEnd + 2, der.size))
  val lowS = s.min(CURVE_ORDER.subtract(s))
  val sBytes = unsignedCoordinate(lowS.toByteArray())
  return ByteArray(64).also {
    r.copyInto(it, 0)
    sBytes.copyInto(it, 32)
  }
}
