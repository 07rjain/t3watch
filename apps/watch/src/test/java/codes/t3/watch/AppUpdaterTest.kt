package codes.t3.watch

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.File
import java.net.URI
import java.security.MessageDigest

class AppUpdaterTest {
  @Test
  fun comparesSemanticVersionsCorrectly() {
    assertTrue(AppUpdater.isUpdateAvailable("0.5.0", "0.6.0"))
    assertTrue(AppUpdater.isUpdateAvailable("0.9.9", "0.10.0"))
    assertTrue(AppUpdater.isUpdateAvailable("0.5.0", "v1.0.0"))
    assertFalse(AppUpdater.isUpdateAvailable("0.6.0", "v0.6.0"))
    assertFalse(AppUpdater.isUpdateAvailable("0.6.0", "0.5.0"))
    assertEquals(0, AppUpdater.compareVersions("v0.6.0-rc1", "0.6.0"))
  }

  @Test
  fun parsesGitHubReleasesAndExtractsApkDigestAndNotes() {
    val digest = "02c6478e958063f2a169d75a84f265710074d7fcb174c0ea8614df4efc4efb8a"
    val releases = JSONArray()
      .put(JSONObject().put("tag_name", "v0.7.0-beta").put("prerelease", true))
      .put(JSONObject().put("tag_name", "v0.7.0-draft").put("draft", true))
      .put(
        JSONObject()
          .put("tag_name", "v0.6.0")
          .put("name", "T3 Watch 0.6.0")
          .put("published_at", "2026-12-06T12:00:00Z")
          .put("body", "## Highlights\n- **In-app updates** from GitHub\n## Verify & Install\n```sh\nadb install\n```")
          .put(
            "assets",
            JSONArray()
              .put(
                JSONObject()
                  .put("name", "T3-Watch-Standalone-0.6.0.apk")
                  .put("size", 150000L)
                  .put("digest", "sha256:$digest")
                  .put("browser_download_url", "https://github.com/07rjain/t3watch/releases/download/v0.6.0/T3-Watch-Standalone-0.6.0.apk"),
              )
              .put(
                JSONObject()
                  .put("name", "T3-Watch-Standalone-0.6.0.SHA256")
                  .put("browser_download_url", "https://github.com/07rjain/t3watch/releases/download/v0.6.0/T3-Watch-Standalone-0.6.0.SHA256"),
              ),
          ),
      )

    val parsed = AppUpdater.parseReleases(releases)
    assertEquals(1, parsed.size)
    val release = parsed[0]
    assertEquals("0.6.0", release.version)
    assertEquals("2026-12-06", release.publishedDate)
    assertEquals(150000L, release.apkSizeBytes)
    assertEquals(digest, release.sha256)
    assertTrue(release.apkUrl!!.endsWith(".apk"))
    assertTrue(release.sha256AssetUrl!!.endsWith(".SHA256"))
  }

  @Test
  fun validatesTrustedUpdateUrlsAndChecksums() {
    AppUpdater.validateUpdateUri(URI("https://api.github.com/repos/07rjain/t3watch/releases"), allowApiHost = true)
    AppUpdater.validateUpdateUri(URI("https://github.com/07rjain/t3watch/releases/download/v0.6.0/app.apk"))
    AppUpdater.validateUpdateUri(URI("https://objects.githubusercontent.com/github-production-release-asset/123"))

    assertThrows(WatchIssue::class.java) {
      AppUpdater.validateUpdateUri(URI("http://github.com/07rjain/t3watch/app.apk"))
    }
    assertThrows(WatchIssue::class.java) {
      AppUpdater.validateUpdateUri(URI("https://evil.example/app.apk"))
    }
    assertThrows(WatchIssue::class.java) {
      AppUpdater.validateUpdateUri(URI("https://user@github.com/07rjain/t3watch/app.apk"))
    }

    val validHex = "02c6478e958063f2a169d75a84f265710074d7fcb174c0ea8614df4efc4efb8a"
    assertEquals(validHex, AppUpdater.parseSha256File("$validHex  T3-Watch-Standalone-0.6.0.apk\n"))
    assertEquals(validHex, AppUpdater.parseSha256File(validHex.uppercase()))
    assertNull(AppUpdater.parseSha256File("not-a-hash"))
  }

  @Test
  fun formatsMarkdownReleaseNotesForSmallWatchScreen() {
    val md = """
      # T3 Watch 0.6.0

      ## Highlights
      - **In-app updates**: Check [GitHub Releases](https://github.com/07rjain/t3watch/releases) and install `v0.6.0`.
      - **Zero deps**: Fast & tiny.

      ## Verify & Install
      ```sh
      adb install -r T3-Watch.apk
      ```
    """.trimIndent()

    val entries = AppUpdater.formatReleaseNotes(md)
    assertEquals(
      listOf(
        NoteEntry("Highlights", isHeading = true),
        NoteEntry("• In-app updates: Check GitHub Releases and install v0.6.0."),
        NoteEntry("• Zero deps: Fast & tiny."),
      ),
      entries,
    )
  }

  @Test
  fun streamsAndHashesDownloadedApkWithProgress() {
    val bytes = "fake-apk-payload-bytes-for-sha256-verification".toByteArray(Charsets.UTF_8)
    val expected = MessageDigest.getInstance("SHA-256").digest(bytes)
      .joinToString("") { "%02x".format(it) }
    val temp = File.createTempFile("t3watch-test-", ".apk")
    val progress = ArrayList<Int>()
    try {
      val actual = AppUpdater.streamAndHash(
        ByteArrayInputStream(bytes),
        temp,
        bytes.size.toLong(),
      ) { progress.add(it) }
      assertEquals(expected, actual)
      assertEquals(bytes.size.toLong(), temp.length())
      assertEquals(listOf(100), progress)
    } finally {
      temp.delete()
    }
  }
}
