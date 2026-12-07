package codes.t3.watch

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MarkdownTextTest {
  @Test
  fun formatsBoldItalicBoldItalicAndInlineCode() {
    val parsed = parseMarkdown("Use **bold**, *italic*, ***both***, and `code_here`.")
    assertEquals("Use bold, italic, both, and code_here.", parsed.text)
    assertTrue(MarkdownSpan(4, 8, MarkdownStyle.Bold) in parsed.spans)
    assertTrue(MarkdownSpan(10, 16, MarkdownStyle.Italic) in parsed.spans)
    assertTrue(MarkdownSpan(18, 22, MarkdownStyle.BoldItalic) in parsed.spans)
    assertTrue(MarkdownSpan(28, 37, MarkdownStyle.Code) in parsed.spans)
  }

  @Test
  fun preservesSnakeCaseAndMathAsterisks() {
    val parsed = parseMarkdown("Call foo_bar_baz with 2 * 3 * 4 and _real italic_.")
    assertEquals("Call foo_bar_baz with 2 * 3 * 4 and real italic.", parsed.text)
    assertEquals(listOf(MarkdownSpan(36, 47, MarkdownStyle.Italic)), parsed.spans)
  }

  @Test
  fun formatsHeadingsBulletsLinksAndFencedCode() {
    val input = """
      ## Summary
      - Check **DPoP** in [WatchApi](https://example.com)
      * Keep *italics* working
      ```kotlin
      val x = a * b
      ```
    """.trimIndent()
    val parsed = parseMarkdown(input)
    assertEquals(
      "Summary\n• Check DPoP in WatchApi\n• Keep italics working\nval x = a * b",
      parsed.text,
    )
    assertTrue(parsed.spans.any { it.style == MarkdownStyle.Heading && parsed.text.substring(it.start, it.end) == "Summary" })
    assertTrue(parsed.spans.any { it.style == MarkdownStyle.Bold && parsed.text.substring(it.start, it.end) == "DPoP" })
    assertTrue(parsed.spans.any { it.style == MarkdownStyle.Italic && parsed.text.substring(it.start, it.end) == "italics" })
    assertTrue(parsed.spans.any { it.style == MarkdownStyle.Code && parsed.text.substring(it.start, it.end) == "val x = a * b" })
  }

  @Test
  fun leavesUnclosedMarkersVerbatim() {
    val parsed = parseMarkdown("Unclosed **bold and *italic")
    assertEquals("Unclosed **bold and *italic", parsed.text)
    assertTrue(parsed.spans.isEmpty())
  }
}
