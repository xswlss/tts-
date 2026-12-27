package com.example.data.local

import java.security.MessageDigest

/**
 * Computes a deterministic SHA-256 fingerprint over the FULL normalized text of a chapter.
 *
 * Normalization matches [com.example.data.parser.TextSegmenter.splitParagraphs] so that
 * fingerprints computed from raw chapter text stored in SQLite and from segmented paragraph
 * lists in the TTS playback engine are 100% identical.
 */
object ChapterContentFingerprint {

    private const val HEX_DIGITS = "0123456789abcdef"
    private val SIG_PREFIX_BYTES = "sig:".toByteArray(Charsets.UTF_8)
    private val TITLE_PREFIX_BYTES = "title:".toByteArray(Charsets.UTF_8)

    private class DigestScratch {
        val md: MessageDigest = MessageDigest.getInstance("SHA-256")
        val buf = ByteArray(2048)
        var pos = 0

        fun reset() {
            md.reset()
            pos = 0
        }

        fun flush() {
            if (pos > 0) {
                md.update(buf, 0, pos)
                pos = 0
            }
        }

        fun writeByte(b: Byte) {
            if (pos >= buf.size) flush()
            buf[pos++] = b
        }

        fun writeBytes(bytes: ByteArray) {
            flush()
            md.update(bytes)
        }

        /**
         * Streams UTF-8 bytes of `text[start until end]` directly into SHA-256 while replacing
         * any `\u3000` full-width space with ASCII `' '` — zero intermediate String/ByteArray allocations.
         */
        fun writeNormalizedUtf8(text: String, start: Int, end: Int) {
            var i = start
            while (i < end) {
                val c = text[i]
                val code = if (c == '\u3000') 0x20 else c.code
                if (code < 0x80) {
                    if (pos >= buf.size) flush()
                    buf[pos++] = code.toByte()
                    i++
                } else if (code < 0x800) {
                    if (pos + 2 > buf.size) flush()
                    buf[pos++] = (0xC0 or (code ushr 6)).toByte()
                    buf[pos++] = (0x80 or (code and 0x3F)).toByte()
                    i++
                } else if (c.isHighSurrogate() && i + 1 < end && text[i + 1].isLowSurrogate()) {
                    val cp = Character.toCodePoint(c, text[i + 1])
                    if (pos + 4 > buf.size) flush()
                    buf[pos++] = (0xF0 or (cp ushr 18)).toByte()
                    buf[pos++] = (0x80 or ((cp ushr 12) and 0x3F)).toByte()
                    buf[pos++] = (0x80 or ((cp ushr 6) and 0x3F)).toByte()
                    buf[pos++] = (0x80 or (cp and 0x3F)).toByte()
                    i += 2
                } else if (c.isSurrogate()) {
                    // Match String.toByteArray(UTF_8) replacement character U+FFFD for unpaired surrogate
                    if (pos + 3 > buf.size) flush()
                    buf[pos++] = 0xEF.toByte()
                    buf[pos++] = 0xBF.toByte()
                    buf[pos++] = 0xBD.toByte()
                    i++
                } else {
                    if (pos + 3 > buf.size) flush()
                    buf[pos++] = (0xE0 or (code ushr 12)).toByte()
                    buf[pos++] = (0x80 or ((code ushr 6) and 0x3F)).toByte()
                    buf[pos++] = (0x80 or (code and 0x3F)).toByte()
                    i++
                }
            }
        }

        fun finishHex(): String {
            flush()
            val digest = md.digest()
            val hex = CharArray(digest.size * 2)
            for (i in digest.indices) {
                val v = digest[i].toInt() and 0xFF
                hex[i * 2] = HEX_DIGITS[v ushr 4]
                hex[i * 2 + 1] = HEX_DIGITS[v and 0x0F]
            }
            return String(hex)
        }
    }

    private val threadScratch = object : ThreadLocal<DigestScratch>() {
        override fun initialValue(): DigestScratch = DigestScratch()
    }

    private fun isTrimOrFullWidthSpace(ch: Char): Boolean =
        ch <= ' ' || ch == '\u3000' || (ch.code >= 0x80 && ch.isWhitespace())

    fun compute(content: String?): String? {
        if (content.isNullOrEmpty()) return null
        val scratch = threadScratch.get()!!
        scratch.reset()
        val len = content.length
        val hasCr = content.indexOf('\r') >= 0
        var lineStart = 0
        var emittedAny = false
        while (lineStart <= len) {
            val nl = content.indexOf('\n', lineStart)
            val lineEnd = if (!hasCr) {
                if (nl < 0) len else nl
            } else {
                val cr = content.indexOf('\r', lineStart)
                when {
                    nl < 0 && cr < 0 -> len
                    nl < 0 -> cr
                    cr < 0 -> nl
                    else -> if (cr < nl) cr else nl
                }
            }
            if (lineEnd > lineStart) {
                var s = lineStart
                var e = lineEnd
                while (s < e && isTrimOrFullWidthSpace(content[s])) s++
                while (e > s && isTrimOrFullWidthSpace(content[e - 1])) e--
                if (s < e) {
                    if (emittedAny) scratch.writeByte('\n'.code.toByte())
                    scratch.writeNormalizedUtf8(content, s, e)
                    emittedAny = true
                }
            }
            if (lineEnd >= len) break
            lineStart = if (hasCr && content[lineEnd] == '\r' && lineEnd + 1 < len && content[lineEnd + 1] == '\n') {
                lineEnd + 2
            } else {
                lineEnd + 1
            }
        }
        return if (!emittedAny) null else scratch.finishHex()
    }

    fun computeFromParagraphs(paragraphs: List<String>): String? {
        if (paragraphs.isEmpty()) return null
        val scratch = threadScratch.get()!!
        scratch.reset()
        var emittedAny = false
        for (p in paragraphs) {
            var s = 0
            var e = p.length
            while (s < e && isTrimOrFullWidthSpace(p[s])) s++
            while (e > s && isTrimOrFullWidthSpace(p[e - 1])) e--
            if (s < e) {
                if (emittedAny) scratch.writeByte('\n'.code.toByte())
                scratch.writeNormalizedUtf8(p, s, e)
                emittedAny = true
            }
        }
        return if (!emittedAny) null else scratch.finishHex()
    }

    /**
     * Computes a deterministic SHA-256 fingerprint over the SPOKEN (post-cleanup/pipeline)
     * chapter text and active cleanup signature, kept separate from the raw content fingerprint.
     */
    fun computeSpoken(
        spokenTitle: String,
        spokenParagraphs: List<String>,
        configSignature: String = ""
    ): String? {
        val trimmedTitle = spokenTitle.trim()
        val scratch = threadScratch.get()!!
        scratch.reset()
        if (configSignature.isNotBlank()) {
            scratch.writeBytes(SIG_PREFIX_BYTES)
            scratch.writeBytes(configSignature.toByteArray(Charsets.UTF_8))
            scratch.writeByte('\n'.code.toByte())
        }
        scratch.writeBytes(TITLE_PREFIX_BYTES)
        scratch.writeBytes(trimmedTitle.toByteArray(Charsets.UTF_8))

        var emittedPara = false
        for (p in spokenParagraphs) {
            var s = 0
            var e = p.length
            while (s < e && isTrimOrFullWidthSpace(p[s])) s++
            while (e > s && isTrimOrFullWidthSpace(p[e - 1])) e--
            if (s < e) {
                scratch.writeByte('\n'.code.toByte())
                scratch.writeNormalizedUtf8(p, s, e)
                emittedPara = true
            }
        }
        if (!emittedPara && trimmedTitle.isEmpty()) return null
        return scratch.finishHex()
    }
}
