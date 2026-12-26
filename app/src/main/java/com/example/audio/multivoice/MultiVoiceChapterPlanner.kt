package com.example.audio.multivoice

import com.example.audio.EdgeChapterChunkPlan
import com.example.audio.EdgeChapterPlanner
import com.google.gson.Gson

/**
 * Packs [MultiVoiceUtterance] units into synthesis chunks with strict voice isolation:
 * - **NEVER merges segments with different voices/prosody into one single-voice TTS request.**
 * - Adjacent segments sharing the exact same `(voiceId, speechRateDelta, pitchDelta)` are merged
 *   up to `maxChunkChars` to reduce WebSocket round-trips while preserving exact highlight spans.
 * - Each chunk carries its own granular cache key keyed by `(voiceId, rateDelta, pitchDelta, sha256(text))`
 *   so changing ONE character's voice only invalidates chunks spoken by that character.
 */
object MultiVoiceChapterPlanner {
    private val gson = Gson()

    fun chunkCacheKey(voiceId: String, speechRateDelta: Int, pitchDelta: Int, text: String): String {
        val raw = "mv_chunk_v1|$voiceId|$speechRateDelta|$pitchDelta|${sha256(text)}"
        return sha256(raw).take(24)
    }

    fun buildMultiVoicePlan(
        utterances: List<MultiVoiceUtterance>,
        maxChunkChars: Int = 360
    ): List<MultiVoiceChunkPlan> {
        if (utterances.isEmpty()) return emptyList()
        val limit = maxChunkChars.coerceAtLeast(40)
        val out = ArrayList<MultiVoiceChunkPlan>()

        var curGroup = ArrayList<MultiVoiceUtterance>()
        var curText = StringBuilder()

        fun flush() {
            if (curGroup.isEmpty()) return
            val first = curGroup.first()
            val merged = curText.toString()
            val paraList = curGroup.map { it.segment.rawParagraphIndex }.distinct()
            val idx = out.size
            out.add(
                MultiVoiceChunkPlan(
                    chunkIndex = idx,
                    roleId = first.roleId,
                    speakerName = first.speakerName,
                    voiceId = first.voiceId,
                    speechRateDelta = first.speechRateDelta,
                    pitchDelta = first.pitchDelta,
                    text = merged,
                    paragraphIndices = paraList,
                    utterances = curGroup.toList(),
                    cacheKey = chunkCacheKey(first.voiceId, first.speechRateDelta, first.pitchDelta, merged)
                )
            )
            curGroup = ArrayList()
            curText = StringBuilder()
        }

        for (utt in utterances) {
            val segText = utt.segment.text
            if (segText.isEmpty()) continue
            val last = curGroup.lastOrNull()
            val sameVoice = last != null &&
                last.voiceId == utt.voiceId &&
                last.speechRateDelta == utt.speechRateDelta &&
                last.pitchDelta == utt.pitchDelta
            val needsNewline = last != null && last.segment.rawParagraphIndex != utt.segment.rawParagraphIndex
            val sepLen = if (needsNewline) 1 else 0
            if (last != null && (!sameVoice || curText.length + sepLen + segText.length > limit)) {
                flush()
            }
            if (curGroup.isNotEmpty() && curGroup.last().segment.rawParagraphIndex != utt.segment.rawParagraphIndex) {
                curText.append('\n')
            }
            curText.append(segText)
            curGroup.add(utt)
        }
        flush()
        return out
    }

    /**
     * Converts a [MultiVoiceChunkPlan] list into the `(chunks, voiceIdPerChunk, roleMapJson)`
     * triple consumed by [com.example.audio.offline.OfflineAudioManager.multiVoicePlanHook].
     */
    fun toOfflineHookPayload(
        plan: List<MultiVoiceChunkPlan>,
        baseRatePercent: Int = 0
    ): Triple<List<EdgeChapterChunkPlan>, Map<Int, String>, String> {
        val edgeChunks = plan.map { c ->
            EdgeChapterChunkPlan(
                chunkIndex = c.chunkIndex,
                paragraphIndices = c.paragraphIndices,
                text = c.text,
                charCount = c.text.count { !it.isWhitespace() }.coerceAtLeast(1),
                estimatedDurationMs = EdgeChapterPlanner.estimateDurationMs(c.text, baseRatePercent + c.speechRateDelta),
                segments = c.utterances.map { it.segment }
            )
        }
        val voiceMap = plan.associate { it.chunkIndex to it.voiceId }
        val roleSummary = plan.map {
            mapOf(
                "chunkIndex" to it.chunkIndex,
                "roleId" to it.roleId,
                "speakerName" to it.speakerName,
                "voiceId" to it.voiceId,
                "cacheKey" to it.cacheKey
            )
        }
        return Triple(edgeChunks, voiceMap, gson.toJson(roleSummary))
    }
}
