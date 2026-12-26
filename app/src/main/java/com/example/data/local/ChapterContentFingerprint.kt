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

    fun compute(content: String?): String? {
        if (content.isNullOrBlank()) return null
        val normalized = content
            .replace("\r\n", "\n")
            .replace('\r', '\n')
            .split('\n')
            .map { it.trim().replace("\u3000", " ").trim() }
            .filter { it.isNotEmpty() }
        return computeFromNormalizedParagraphs(normalized)
    }

    fun computeFromParagraphs(paragraphs: List<String>): String? {
        if (paragraphs.isEmpty()) return null
        val normalized = paragraphs
            .map { it.trim().replace("\u3000", " ").trim() }
            .filter { it.isNotEmpty() }
        return computeFromNormalizedParagraphs(normalized)
    }

    private fun computeFromNormalizedParagraphs(paragraphs: List<String>): String? {
        if (paragraphs.isEmpty()) return null
        val md = MessageDigest.getInstance("SHA-256")
        for (i in paragraphs.indices) {
            if (i > 0) md.update('\n'.code.toByte())
            md.update(paragraphs[i].toByteArray(Charsets.UTF_8))
        }
        val digest = md.digest()
        val hex = CharArray(digest.size * 2)
        val digits = "0123456789abcdef"
        for (i in digest.indices) {
            val v = digest[i].toInt() and 0xFF
            hex[i * 2] = digits[v ushr 4]
            hex[i * 2 + 1] = digits[v and 0x0F]
        }
        return String(hex)
    }
}
