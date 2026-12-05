package codes.t3.watch

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import java.net.URLEncoder

class PairingTest {
  @Test
  fun derivesTheMachineOriginFromT3Links() {
    val direct = "https://Example.org:443/pair#token=ABCDEFGH2345"
    val hosted = "https://nightly.app.t3.codes/pair?host=https%3A%2F%2Fexample.org#token=ABCDEFGH2345"
    val app = "t3code://pair?pairingUrl=" + URLEncoder.encode(hosted, "UTF-8")
    for (link in listOf(direct, hosted, app)) {
      val pairing = Pairing.parse(link, "")
      assertEquals("https://example.org", pairing.origin)
      assertEquals("ABCDEFGH2345", pairing.code)
    }
    val manual = Pairing.parse("example.org:8443", "abcdefgh2345")
    assertEquals("https://example.org:8443", manual.origin)
    assertEquals("ABCDEFGH2345", manual.code)
  }

  @Test
  fun refusesCleartextCredentialsAndMissingHosts() {
    val invalid = listOf(
      "http://example.org",
      "https://user@example.org",
      "https://app.t3.codes/pair",
      "https://app.t3.codes/pair?host=http%3A%2F%2Fexample.org",
    )
    invalid.forEach { address ->
      assertThrows(IllegalArgumentException::class.java) {
        Pairing.parse(address, "ABCDEFGH2345")
      }
    }
    assertThrows(IllegalArgumentException::class.java) {
      Pairing.parse("example.org", "invalid")
    }
  }
}
