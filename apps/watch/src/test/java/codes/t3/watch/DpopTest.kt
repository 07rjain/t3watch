package codes.t3.watch

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.math.BigInteger
import java.net.URI
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.Signature
import java.security.interfaces.ECPublicKey
import java.security.spec.ECGenParameterSpec
import java.util.Base64

class DpopTest {
  @Test
  fun producesSignedLowSProofsBoundToTheHttpRequestAndToken() {
    val key = KeyPairGenerator.getInstance("EC").run {
      initialize(ECGenParameterSpec("secp256r1"))
      generateKeyPair()
    }
    val now = 1_791_234_567L
    val uri = URI("https://watch.example/api/orchestration/shell?omitIdleSubagents=1")
    val initial = dpopProof(key, "GET", uri, "sample", now)
    val parts = initial.split(".")
    val decoder = Base64.getUrlDecoder()
    val header = JSONObject(decoder.decode(parts[0]).toString(Charsets.UTF_8))
    val claims = JSONObject(decoder.decode(parts[1]).toString(Charsets.UTF_8))
    val jwk = header.getJSONObject("jwk")
    val publicKey = key.public as ECPublicKey
    assertEquals("dpop+jwt", header.getString("typ"))
    assertEquals("ES256", header.getString("alg"))
    assertEquals("EC", jwk.getString("kty"))
    assertEquals("P-256", jwk.getString("crv"))
    assertEquals(publicKey.w.affineX, BigInteger(1, decoder.decode(jwk.getString("x"))))
    assertEquals(publicKey.w.affineY, BigInteger(1, decoder.decode(jwk.getString("y"))))
    assertFalse(jwk.has("d"))
    assertEquals(now, claims.getLong("iat"))
    assertEquals("GET", claims.getString("htm"))
    assertEquals("https://watch.example/api/orchestration/shell", claims.getString("htu"))
    val hash = MessageDigest.getInstance("SHA-256").digest("sample".toByteArray())
    assertEquals(Base64.getUrlEncoder().withoutPadding().encodeToString(hash), claims.getString("ath"))
    val order = publicKey.params.order

    // Providers can return a high-S DER signature. Every compact proof must use low S.
    repeat(24) { index ->
      val proof = if (index == 0) initial else dpopProof(key, "GET", uri, "sample", now)
      val (protectedHeader, encodedClaims, encodedSignature) = proof.split(".")
      val raw = decoder.decode(encodedSignature)
      assertEquals(64, raw.size)
      assertTrue(BigInteger(1, raw.copyOfRange(32, 64)) <= order.shiftRight(1))
      val signature = Signature.getInstance("SHA256withECDSAinP1363Format")
      signature.initVerify(publicKey)
      signature.update("$protectedHeader.$encodedClaims".toByteArray(Charsets.US_ASCII))
      assertTrue(signature.verify(raw))
      if (index > 0) {
        val nextClaims = JSONObject(decoder.decode(encodedClaims).toString(Charsets.UTF_8))
        assertNotEquals(claims.getString("jti"), nextClaims.getString("jti"))
      }
    }
  }
}
