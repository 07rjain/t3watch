package codes.t3.watch

import org.json.JSONObject
import java.math.BigInteger
import java.net.URI
import java.security.KeyPair
import java.security.MessageDigest
import java.security.Signature
import java.security.interfaces.ECPublicKey
import java.util.Base64
import java.util.UUID

internal fun dpopProof(
  key: KeyPair,
  method: String,
  url: URI,
  accessToken: String? = null,
  now: Long = System.currentTimeMillis() / 1000,
): String {
  val publicKey = key.public as ECPublicKey
  val jwk = JSONObject()
    .put("kty", "EC")
    .put("crv", "P-256")
    .put("x", encodeBase64(unsignedCoordinate(publicKey.w.affineX.toByteArray())))
    .put("y", encodeBase64(unsignedCoordinate(publicKey.w.affineY.toByteArray())))
  val header = JSONObject().put("typ", "dpop+jwt").put("alg", "ES256").put("jwk", jwk)
  val claims = JSONObject()
    .put("jti", UUID.randomUUID().toString())
    .put("iat", now)
    .put("htm", method)
    .put("htu", httpsOrigin(url) + url.rawPath.ifEmpty { "/" })
  if (accessToken != null) {
    val hash = MessageDigest.getInstance("SHA-256").digest(accessToken.toByteArray(Charsets.UTF_8))
    claims.put("ath", encodeBase64(hash))
  }

  val unsigned = encodeBase64(header.toString().toByteArray(Charsets.UTF_8)) + "." +
    encodeBase64(claims.toString().toByteArray(Charsets.UTF_8))
  val der = Signature.getInstance("SHA256withECDSA").run {
    initSign(key.private)
    update(unsigned.toByteArray(Charsets.US_ASCII))
    sign()
  }
  return unsigned + "." + encodeBase64(rawEs256Signature(der))
}

internal fun encodeBase64(bytes: ByteArray): String =
  Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)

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
  val curveOrder = BigInteger("ffffffff00000000ffffffffffffffffbce6faada7179e84f3b9cac2fc632551", 16)
  val lowS = s.min(curveOrder.subtract(s))
  return r + unsignedCoordinate(lowS.toByteArray())
}
