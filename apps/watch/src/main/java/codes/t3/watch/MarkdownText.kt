package codes.t3.watch

import android.graphics.Typeface
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.BackgroundColorSpan
import android.text.style.StyleSpan
import android.text.style.TypefaceSpan

internal enum class MarkdownStyle { Bold, Italic, BoldItalic, Code, Heading }

internal data class MarkdownSpan(val start: Int, val end: Int, val style: MarkdownStyle)

internal data class ParsedMarkdown(val text: String, val spans: List<MarkdownSpan>)

internal fun formatMarkdown(input: String, codeBgColor: Int): CharSequence {
  val parsed = parseMarkdown(input)
  if (parsed.spans.isEmpty()) return parsed.text
  val builder = SpannableStringBuilder(parsed.text)
  for (span in parsed.spans) {
    val start = span.start.coerceIn(0, builder.length)
    val end = span.end.coerceIn(start, builder.length)
    if (start >= end) continue
    when (span.style) {
      MarkdownStyle.Bold, MarkdownStyle.Heading ->
        builder.setSpan(StyleSpan(Typeface.BOLD), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
      MarkdownStyle.Italic ->
        builder.setSpan(StyleSpan(Typeface.ITALIC), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
      MarkdownStyle.BoldItalic ->
        builder.setSpan(StyleSpan(Typeface.BOLD_ITALIC), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
      MarkdownStyle.Code -> {
        builder.setSpan(TypefaceSpan("monospace"), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        builder.setSpan(BackgroundColorSpan(codeBgColor), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
      }
    }
  }
  return builder
}

/** Lightweight inline & block Markdown parser for watch conversation text (no external deps). */
internal fun parseMarkdown(input: String): ParsedMarkdown {
  if (input.isEmpty()) return ParsedMarkdown("", emptyList())
  val normalized = input.replace("\r\n", "\n").replace('\r', '\n')
  val out = StringBuilder(normalized.length)
  val spans = ArrayList<MarkdownSpan>()
  val lines = normalized.split('\n')

  var inFence = false
  var fenceStart = -1

  for (lineIdx in lines.indices) {
    val rawLine = lines[lineIdx]
    val trimmed = rawLine.trimStart()
    if (trimmed.startsWith("```")) {
      if (!inFence) {
        inFence = true
        if (out.isNotEmpty() && out[out.length - 1] != '\n') out.append('\n')
        fenceStart = out.length
      } else {
        if (fenceStart >= 0 && out.length > fenceStart) {
          spans.add(MarkdownSpan(fenceStart, out.length, MarkdownStyle.Code))
        }
        inFence = false
        fenceStart = -1
      }
      continue
    }

    if (inFence) {
      if (out.length > fenceStart) out.append('\n')
      out.append(rawLine)
      continue
    }

    if (out.isNotEmpty()) out.append('\n')

    val headingPrefix = headingPrefixLength(trimmed)
    if (headingPrefix > 0) {
      val lineStart = out.length
      parseInline(trimmed.substring(headingPrefix), out, spans)
      if (out.length > lineStart) {
        spans.add(MarkdownSpan(lineStart, out.length, MarkdownStyle.Heading))
      }
      continue
    }

    val bulletBody = stripBulletPrefix(rawLine)
    if (bulletBody != null) {
      out.append("• ")
      parseInline(bulletBody, out, spans)
      continue
    }

    parseInline(rawLine, out, spans)
  }

  if (inFence && fenceStart >= 0 && out.length > fenceStart) {
    spans.add(MarkdownSpan(fenceStart, out.length, MarkdownStyle.Code))
  }

  return ParsedMarkdown(out.toString(), spans)
}

private fun headingPrefixLength(trimmed: String): Int {
  var hashes = 0
  while (hashes < trimmed.length && hashes < 6 && trimmed[hashes] == '#') hashes++
  return if (hashes in 1..6 && hashes < trimmed.length && trimmed[hashes] == ' ') hashes + 1 else 0
}

private fun stripBulletPrefix(line: String): String? {
  var i = 0
  while (i < line.length && line[i] == ' ') i++
  if (i + 1 < line.length && (line[i] == '-' || line[i] == '*' || line[i] == '+') && line[i + 1] == ' ') {
    return line.substring(i + 2)
  }
  return null
}

private fun parseInline(text: String, out: StringBuilder, spans: MutableList<MarkdownSpan>) {
  val n = text.length
  var i = 0
  while (i < n) {
    val c = text[i]

    // Backslash escape for Markdown punctuation
    if (c == '\\' && i + 1 < n && text[i + 1] in "\\*_`[]()") {
      out.append(text[i + 1])
      i += 2
      continue
    }

    // Inline code: `...`
    if (c == '`') {
      val close = text.indexOf('`', i + 1)
      if (close > i + 1) {
        val start = out.length
        out.append(text, i + 1, close)
        spans.add(MarkdownSpan(start, out.length, MarkdownStyle.Code))
        i = close + 1
        continue
      }
    }

    // Markdown link: [label](url)
    if (c == '[') {
      val closeBracket = text.indexOf(']', i + 1)
      if (closeBracket > i + 1 && closeBracket + 1 < n && text[closeBracket + 1] == '(') {
        val closeParen = text.indexOf(')', closeBracket + 2)
        if (closeParen > closeBracket + 2) {
          parseInline(text.substring(i + 1, closeBracket), out, spans)
          i = closeParen + 1
          continue
        }
      }
    }

    // Bold + italic: ***text*** or ___text___
    if ((c == '*' || c == '_') && i + 2 < n && text[i + 1] == c && text[i + 2] == c) {
      if (c == '_' && i > 0 && isWordChar(text[i - 1])) {
        out.append(c)
        i++
        continue
      }
      val marker = if (c == '*') "***" else "___"
      val close = findClosingDelimiter(text, i + 3, marker, requireWordBoundary = c == '_')
      if (close > i + 3) {
        val start = out.length
        parseInline(text.substring(i + 3, close), out, spans)
        if (out.length > start) {
          spans.add(MarkdownSpan(start, out.length, MarkdownStyle.BoldItalic))
        }
        i = close + 3
        continue
      }
    }

    // Bold: **text** or __text__
    if ((c == '*' || c == '_') && i + 1 < n && text[i + 1] == c) {
      if (c == '_' && i > 0 && isWordChar(text[i - 1])) {
        out.append(c)
        i++
        continue
      }
      val marker = if (c == '*') "**" else "__"
      val close = findClosingDelimiter(text, i + 2, marker, requireWordBoundary = c == '_')
      if (close > i + 2) {
        val start = out.length
        parseInline(text.substring(i + 2, close), out, spans)
        if (out.length > start) {
          spans.add(MarkdownSpan(start, out.length, MarkdownStyle.Bold))
        }
        i = close + 2
        continue
      }
    }

    // Italic: *text* or _text_
    if (c == '*' || c == '_') {
      if (c == '_' && i > 0 && isWordChar(text[i - 1])) {
        out.append(c)
        i++
        continue
      }
      val marker = if (c == '*') "*" else "_"
      val close = findClosingSingleDelimiter(text, i + 1, c, requireWordBoundary = c == '_')
      if (close > i + 1) {
        val start = out.length
        parseInline(text.substring(i + 1, close), out, spans)
        if (out.length > start) {
          spans.add(MarkdownSpan(start, out.length, MarkdownStyle.Italic))
        }
        i = close + 1
        continue
      }
    }

    out.append(c)
    i++
  }
}

private fun findClosingDelimiter(
  text: String,
  from: Int,
  marker: String,
  requireWordBoundary: Boolean,
): Int {
  if (from >= text.length || text[from].isWhitespace()) return -1
  var idx = text.indexOf(marker, from)
  while (idx != -1) {
    val before = text[idx - 1]
    val afterIdx = idx + marker.length
    val afterOk = !requireWordBoundary || afterIdx >= text.length || !isWordChar(text[afterIdx])
    if (!before.isWhitespace() && afterOk) return idx
    idx = text.indexOf(marker, idx + 1)
  }
  return -1
}

private fun findClosingSingleDelimiter(
  text: String,
  from: Int,
  delim: Char,
  requireWordBoundary: Boolean,
): Int {
  if (from >= text.length || text[from].isWhitespace() || text[from] == delim) return -1
  var i = from
  val n = text.length
  while (i < n) {
    if (text[i] == '`') {
      val endCode = text.indexOf('`', i + 1)
      if (endCode != -1) {
        i = endCode + 1
        continue
      }
    }
    if (text[i] == delim) {
      // Skip doubled delimiter (** or __) so inner bold stays intact
      if (i + 1 < n && text[i + 1] == delim) {
        i += 2
        continue
      }
      val before = text[i - 1]
      val afterOk = !requireWordBoundary || i + 1 >= n || !isWordChar(text[i + 1])
      if (!before.isWhitespace() && afterOk) return i
    }
    i++
  }
  return -1
}

private fun isWordChar(c: Char): Boolean = c.isLetterOrDigit()
