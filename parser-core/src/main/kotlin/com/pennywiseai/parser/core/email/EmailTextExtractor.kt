package com.pennywiseai.parser.core.email

import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toInstant

/**
 * KMP-safe (JVM + iOS) MIME, RFC 2047, quoted-printable, Base64, and HTML-to-text extractor.
 *
 * Handles:
 * - Full RFC 2822 / `.eml` payloads (headers + multipart MIME or single part)
 * - Standalone HTML snippets or quoted-printable HTML fragments (e.g. IMAP `BODY.PEEK[TEXT]`)
 * - RFC 2047 UTF-8/ISO-8859-1 Q and B encoded subjects (`=?UTF-8?q?...?=`)
 */
object EmailTextExtractor {

    private val HEADER_DETECTION_REGEX = Regex(
        """^(?:From|To|Subject|Date|Received|X-Received|ARC-Seal|MIME-Version|Content-Type|Content-Transfer-Encoding|Return-Path|Delivered-To)\s*:""",
        RegexOption.IGNORE_CASE
    )
    private val ENCODED_WORD_REGEX = Regex("""=\?([^?]+)\?([QBqb])\?([^?]*)\?=""")
    private val ENCODED_WORD_ADJACENT_SPACE = Regex("""\?=\s+=\?""")
    private val HTML_STYLE_OR_SCRIPT_REGEX = Regex(
        """<(?:style|script|head)\b[^>]*>[\s\S]*?</(?:style|script|head)>""",
        RegexOption.IGNORE_CASE
    )
    private val HTML_COMMENT_REGEX = Regex("""<!--[\s\S]*?-->""")
    private val HTML_BLOCK_BREAK_REGEX = Regex(
        """<\s*(?:br\s*/?|/\s*(?:p|div|tr|li|h[1-6]|table|blockquote))\b[^>]*>""",
        RegexOption.IGNORE_CASE
    )
    private val HTML_CELL_SEP_REGEX = Regex("""<\s*(?:t[dh]|/\s*t[dh])\b[^>]*>""", RegexOption.IGNORE_CASE)
    private val HTML_TAG_REGEX = Regex("""<[^>]+>""")
    private val NUMERIC_ENTITY_REGEX = Regex("""&#(\d+);""")
    private val HEX_ENTITY_REGEX = Regex("""&#[xX]([0-9a-fA-F]+);""")
    private val RFC2822_DATE_REGEX = Regex(
        """(?:[A-Za-z]{3},\s*)?(\d{1,2})\s+([A-Za-z]{3})\s+(\d{4})\s+(\d{2}):(\d{2})(?::(\d{2}))?\s*([+-]\d{4}|UTC|GMT|IST|PST|PDT)?"""
    )

    private val MONTH_MAP = mapOf(
        "jan" to 1, "feb" to 2, "mar" to 3, "apr" to 4,
        "may" to 5, "jun" to 6, "jul" to 7, "aug" to 8,
        "sep" to 9, "oct" to 10, "nov" to 11, "dec" to 12
    )

    private val BASE64_INV = IntArray(256) { -1 }.apply {
        val alphabet = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/"
        alphabet.forEachIndexed { idx, ch -> this[ch.code] = idx }
        // URL-safe base64 aliases
        this['-'.code] = 62
        this['_'.code] = 63
    }

    /**
     * Extracts normalized sender, subject, plain text, and timestamp from either a complete
     * `.eml` message or a standalone body/HTML snippet.
     */
    fun extract(
        rawInput: String,
        fallbackSender: String = "",
        fallbackSubject: String = "",
        fallbackTimestamp: Long = 0L
    ): ExtractedEmailContent {
        val trimmedStart = rawInput.trimStart('\r', '\n', ' ')
        val isRfc2822 = looksLikeRfc2822(trimmedStart)

        if (!isRfc2822) {
            return ExtractedEmailContent(
                sender = decodeRfc2047(fallbackSender).trim(),
                subject = decodeRfc2047(fallbackSubject).trim(),
                plainText = normalizeBody(rawInput),
                receivedAtMillis = fallbackTimestamp
            )
        }

        val (headers, rawBody) = splitHeadersAndBody(rawInput)
        val fromHeader = headers["from"]?.let(::decodeRfc2047)?.trim().orEmpty()
        val subjectHeader = headers["subject"]?.let(::decodeRfc2047)?.trim().orEmpty()
        val headerTimestamp = headers["date"]?.let(::parseRfc2822DateMillis) ?: 0L

        val contentType = headers["content-type"].orEmpty()
        val transferEncoding = headers["content-transfer-encoding"]?.trim()?.lowercase().orEmpty()

        val selectedBodyText = extractPartText(rawBody, contentType, transferEncoding)

        return ExtractedEmailContent(
            sender = if (fallbackSender.isNotBlank()) decodeRfc2047(fallbackSender).trim() else fromHeader,
            subject = if (fallbackSubject.isNotBlank()) decodeRfc2047(fallbackSubject).trim() else subjectHeader,
            plainText = selectedBodyText,
            receivedAtMillis = when {
                fallbackTimestamp > 0L -> fallbackTimestamp
                headerTimestamp > 0L -> headerTimestamp
                else -> 0L
            }
        )
    }

    /**
     * Strips MIME quoted-printable / HTML formatting from a message body into clean text.
     */
    fun normalizeBody(rawBody: String, transferEncoding: String = ""): String {
        val decodedTransfer = when {
            transferEncoding == "base64" -> decodeBase64ToUtf8(rawBody)
            transferEncoding == "quoted-printable" || looksLikeQuotedPrintable(rawBody) ->
                decodeQuotedPrintable(rawBody, underscoreAsSpace = false)
            else -> rawBody
        }
        return normalizeHtmlToText(decodedTransfer)
    }

    /**
     * Converts HTML content into readable plain text with collapsed whitespace.
     */
    fun normalizeHtmlToText(htmlOrText: String): String {
        if (htmlOrText.isBlank()) return ""
        val looksHtml = htmlOrText.contains('<') && htmlOrText.contains('>')
        var cleaned = htmlOrText
            .replace("\r\n", "\n")
            .replace('\r', '\n')

        if (looksHtml) {
            cleaned = cleaned
                .replace(HTML_COMMENT_REGEX, " ")
                .replace(HTML_STYLE_OR_SCRIPT_REGEX, " ")
                .replace(HTML_BLOCK_BREAK_REGEX, "\n")
                .replace(HTML_CELL_SEP_REGEX, " ")
                .replace(HTML_TAG_REGEX, "")
        }

        cleaned = decodeHtmlEntities(cleaned)

        val lines = cleaned.lines()
            .map { line -> line.replace('\u00A0', ' ').replace(Regex("""[ \t]+"""), " ").trim() }
            .filter { it.isNotEmpty() }

        return lines.joinToString("\n")
    }

    /**
     * Decodes RFC 2047 encoded-words inside headers such as `=?UTF-8?q?=E2=9D=97__Hi?=`.
     */
    fun decodeRfc2047(input: String): String {
        if (!input.contains("=?")) return input
        val unfolded = input.replace(ENCODED_WORD_ADJACENT_SPACE, "?==?")
        return ENCODED_WORD_REGEX.replace(unfolded) { match ->
            val encoding = match.groupValues[2].uppercase()
            val payload = match.groupValues[3]
            when (encoding) {
                "Q" -> decodeQuotedPrintable(payload, underscoreAsSpace = true)
                "B" -> decodeBase64ToUtf8(payload)
                else -> match.value
            }
        }
    }

    /**
     * Decodes MIME quoted-printable content (removing `=\r?\n` soft line breaks and decoding `=XX`
     * UTF-8 byte runs cleanly).
     */
    fun decodeQuotedPrintable(input: String, underscoreAsSpace: Boolean): String {
        val withoutSoftBreaks = input
            .replace("=\r\n", "")
            .replace("=\n", "")
            .replace("=\r", "")

        val byteBuffer = mutableListOf<Byte>()
        val out = StringBuilder(withoutSoftBreaks.length)

        fun flushBytes() {
            if (byteBuffer.isNotEmpty()) {
                out.append(byteBuffer.toByteArray().decodeToString())
                byteBuffer.clear()
            }
        }

        var i = 0
        while (i < withoutSoftBreaks.length) {
            val ch = withoutSoftBreaks[i]
            if (ch == '=' && i + 2 < withoutSoftBreaks.length) {
                val hi = hexDigit(withoutSoftBreaks[i + 1])
                val lo = hexDigit(withoutSoftBreaks[i + 2])
                if (hi >= 0 && lo >= 0) {
                    byteBuffer.add(((hi shl 4) or lo).toByte())
                    i += 3
                    continue
                }
            }

            if (underscoreAsSpace && ch == '_') {
                flushBytes()
                out.append(' ')
            } else if (ch.code < 0x80) {
                byteBuffer.add(ch.code.toByte())
            } else {
                flushBytes()
                out.append(ch)
            }
            i++
        }
        flushBytes()
        return out.toString()
    }

    fun parseRfc2822DateMillis(dateHeader: String): Long? {
        val match = RFC2822_DATE_REGEX.find(dateHeader.trim()) ?: return null
        val day = match.groupValues[1].toIntOrNull() ?: return null
        val month = MONTH_MAP[match.groupValues[2].lowercase()] ?: return null
        val year = match.groupValues[3].toIntOrNull() ?: return null
        val hour = match.groupValues[4].toIntOrNull() ?: return null
        val minute = match.groupValues[5].toIntOrNull() ?: return null
        val second = match.groupValues[6].toIntOrNull() ?: 0
        val tzToken = match.groupValues[7].trim()

        val offsetMinutes = when {
            tzToken.isEmpty() || tzToken.equals("UTC", true) || tzToken.equals("GMT", true) -> 0
            tzToken.equals("IST", true) -> 330
            tzToken.equals("PST", true) -> -480
            tzToken.equals("PDT", true) -> -420
            (tzToken.startsWith("+") || tzToken.startsWith("-")) && tzToken.length == 5 -> {
                val sign = if (tzToken.startsWith("-")) -1 else 1
                val h = tzToken.substring(1, 3).toIntOrNull() ?: 0
                val m = tzToken.substring(3, 5).toIntOrNull() ?: 0
                sign * (h * 60 + m)
            }
            else -> 0
        }

        return runCatching {
            val utcMillis = LocalDateTime(year, month, day, hour, minute, second)
                .toInstant(TimeZone.UTC)
                .toEpochMilliseconds()
            utcMillis - offsetMinutes * 60_000L
        }.getOrNull()
    }

    private fun extractPartText(
        rawBody: String,
        contentType: String,
        transferEncoding: String
    ): String {
        val boundary = extractBoundary(contentType)
        if (boundary.isNullOrBlank()) {
            return normalizeBody(rawBody, transferEncoding)
        }

        val delimiter = "--$boundary"
        val rawParts = rawBody.split(delimiter)
            .drop(1)
            .map { it.trimStart('\r', '\n') }
            .filter { it.isNotBlank() && !it.startsWith("--") }

        var htmlCandidate: String? = null
        for (part in rawParts) {
            val (partHeaders, partBody) = splitHeadersAndBody(part)
            val partType = partHeaders["content-type"]?.lowercase().orEmpty()
            val partEncoding = partHeaders["content-transfer-encoding"]?.trim()?.lowercase().orEmpty()

            if (partType.contains("multipart/")) {
                val nested = extractPartText(partBody, partHeaders["content-type"].orEmpty(), partEncoding)
                if (nested.isNotBlank()) return nested
            } else if (partType.contains("text/plain") || (partType.isBlank() && !partBody.contains("<html", true))) {
                val text = normalizeBody(partBody, partEncoding)
                if (text.isNotBlank()) return text
            } else if (partType.contains("text/html") && htmlCandidate == null) {
                val text = normalizeBody(partBody, partEncoding)
                if (text.isNotBlank()) htmlCandidate = text
            }
        }
        return htmlCandidate ?: normalizeBody(rawBody, transferEncoding)
    }

    private fun looksLikeRfc2822(trimmed: String): Boolean {
        val firstLine = trimmed.lineSequence().firstOrNull()?.trim().orEmpty()
        if (!HEADER_DETECTION_REGEX.containsMatchIn(firstLine)) return false
        return trimmed.contains("\r\n\r\n") || trimmed.contains("\n\n") ||
            trimmed.lineSequence().take(15).any { it.startsWith("Subject:", ignoreCase = true) || it.startsWith("From:", ignoreCase = true) }
    }

    private fun looksLikeQuotedPrintable(text: String): Boolean {
        return text.contains("=3D", ignoreCase = true) ||
            text.contains("=\r\n") ||
            text.contains("=\n")
    }

    private fun splitHeadersAndBody(raw: String): Pair<Map<String, String>, String> {
        val normalized = raw.replace("\r\n", "\n")
        val separatorIdx = normalized.indexOf("\n\n")
        if (separatorIdx < 0) {
            return emptyMap<String, String>() to raw
        }
        val headerBlock = normalized.substring(0, separatorIdx)
        val bodyBlock = normalized.substring(separatorIdx + 2)

        val headers = linkedMapOf<String, String>()
        var currentName: String? = null
        val currentValue = StringBuilder()

        fun flush() {
            val name = currentName ?: return
            headers[name.lowercase()] = currentValue.toString().trim()
        }

        for (line in headerBlock.lineSequence()) {
            if ((line.startsWith(" ") || line.startsWith("\t")) && currentName != null) {
                currentValue.append(' ').append(line.trim())
            } else {
                val colonIdx = line.indexOf(':')
                if (colonIdx > 0) {
                    flush()
                    currentName = line.substring(0, colonIdx).trim()
                    currentValue.clear()
                    currentValue.append(line.substring(colonIdx + 1).trim())
                }
            }
        }
        flush()
        return headers to bodyBlock
    }

    private fun extractBoundary(contentType: String): String? {
        val match = Regex("""boundary\s*=\s*"?([^";\s]+)"?""", RegexOption.IGNORE_CASE).find(contentType)
        return match?.groupValues?.getOrNull(1)?.trim()
    }

    private fun decodeBase64ToUtf8(input: String): String {
        val bytes = mutableListOf<Byte>()
        var buffer = 0
        var bitsCollected = 0
        for (ch in input) {
            if (ch == '=') break
            val code = ch.code
            if (code >= BASE64_INV.size) continue
            val value = BASE64_INV[code]
            if (value < 0) continue
            buffer = (buffer shl 6) or value
            bitsCollected += 6
            if (bitsCollected >= 8) {
                bitsCollected -= 8
                bytes.add(((buffer shr bitsCollected) and 0xFF).toByte())
            }
        }
        return bytes.toByteArray().decodeToString()
    }

    private fun decodeHtmlEntities(text: String): String {
        var result = text
            .replace("&nbsp;", " ")
            .replace("&amp;", "&")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace("&quot;", "\"")
            .replace("&apos;", "'")
            .replace("&#39;", "'")
            .replace("&rsquo;", "'")
            .replace("&lsquo;", "'")
            .replace("&ndash;", "-")
            .replace("&mdash;", "-")
            .replace("&rupee;", "Rs.")
        result = NUMERIC_ENTITY_REGEX.replace(result) { match ->
            val code = match.groupValues[1].toIntOrNull()
            if (code != null && code in 32..0x10FFFF) code.toChar().toString() else match.value
        }
        result = HEX_ENTITY_REGEX.replace(result) { match ->
            val code = match.groupValues[1].toIntOrNull(16)
            if (code != null && code in 32..0x10FFFF) code.toChar().toString() else match.value
        }
        return result
    }

    private fun hexDigit(ch: Char): Int = when (ch) {
        in '0'..'9' -> ch - '0'
        in 'a'..'f' -> ch - 'a' + 10
        in 'A'..'F' -> ch - 'A' + 10
        else -> -1
    }
}
