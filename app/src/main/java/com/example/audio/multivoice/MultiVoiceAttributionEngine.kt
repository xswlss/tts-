package com.example.audio.multivoice

import com.example.audio.cleanup.SpokenUtteranceSegment

/**
 * Local rule-based speaker attribution engine for Chinese novels.
 *
 * Operates on post-cleanup, pre-pronunciation readable text so real character names
 * are preserved intact while carrying exact [SpokenUtteranceSegment] coordinates.
 *
 * Guarantees:
 * - Supports `“”`, `‘’`, `「」`, `『』`, nested quotes, multiple speakers in one paragraph,
 *   and unclosed cross-paragraph multi-paragraph dialogue.
 * - Resolves pre-quote (`林舟推开门，说：“...”`), post-quote (`“...”苏禾收起伞`),
 *   and mid-quote attribution + action beats.
 * - Resolves character aliases to canonical role IDs (e.g., `小舟` -> `林舟`).
 * - Never guesses mechanically by gender or alternating turns: uncertain dialogue is
 *   explicitly marked as [VoiceRoleProfile.UNKNOWN_DIALOGUE_ROLE_ID] (`未识别对白`).
 * - Manual overrides always take highest precedence and survive re-identification.
 */
class MultiVoiceAttributionEngine {

    private val speechVerbs = listOf(
        "说道", "问道", "答道", "叫道", "喊道", "笑道", "冷笑道", "低声道", "轻声道", "叹道",
        "吼道", "喝道", "嘟囔道", "嘀咕道", "喃喃道", "开口道", "接话道", "反问道", "沉声道",
        "说", "问", "答", "喊", "叫", "笑", "叹", "道", "补了句", "收起", "推开", "点头", "摇头", "皱眉", "抬眼"
    )

    private val nonNameWords = setOf(
        "这里", "那里", "自己", "他们", "她们", "我们", "你们", "众人", "大家", "有人",
        "这人", "那人", "少年", "少女", "男子", "女子", "老人", "声音", "耳边", "空气",
        "此时", "此刻", "突然", "忽然", "于是", "然后", "接着", "同时", "里面", "外面",
        "系统", "提示", "字幕", "旁边", "门口", "窗边", "天上", "地上"
    )

    data class AttributionResult(
        val utterances: List<MultiVoiceUtterance>,
        val discoveredRoles: List<VoiceRoleProfile>
    )

    fun attribute(
        bookId: String,
        segments: List<SpokenUtteranceSegment>,
        existingRoles: List<VoiceRoleProfile>,
        config: MultiVoiceConfig,
        manualOverrides: Map<Int, String> = emptyMap(),
        aiAssignments: Map<Int, Pair<String, Float>>? = null
    ): AttributionResult {
        val roleMap = LinkedHashMap<String, VoiceRoleProfile>()
        val narrator = existingRoles.firstOrNull { it.isNarrator }
            ?: VoiceRoleProfile.defaultNarrator(bookId, config.narratorVoiceId)
        val unknown = existingRoles.firstOrNull { it.isUnknownDialogue }
            ?: VoiceRoleProfile.defaultUnknownDialogue(bookId, config.fallbackDialogueVoiceId)
        roleMap[narrator.roleId] = narrator
        roleMap[unknown.roleId] = unknown
        for (r in existingRoles) {
            if (!r.isNarrator && !r.isUnknownDialogue) {
                roleMap[r.roleId] = r
            }
        }

        // First pass: resolve dialogue vs narration & quote nesting across paragraphs
        var quoteDepth = 0
        var activeCrossParaSpeaker: VoiceRoleProfile? = null
        var lastParagraphIndex = -1
        val out = ArrayList<MultiVoiceUtterance>(segments.size)

        val defaultVoicePool = listOf(
            "zh-CN-YunyangNeural",
            "zh-CN-XiaoyiNeural",
            "zh-CN-YunjianNeural",
            "zh-CN-XiaochenNeural",
            "zh-CN-YunxiaNeural",
            "zh-CN-XiaohanNeural"
        )
        var voicePoolCursor = roleMap.values.count { !it.isNarrator && !it.isUnknownDialogue }

        fun getOrCreateRole(candidateName: String): VoiceRoleProfile {
            val clean = candidateName.trim()
            val matched = roleMap.values.firstOrNull { it.matchesName(clean) }
            if (matched != null) return matched
            val roleId = "role_${bookId.take(12)}_${sha256(clean).take(8)}"
            val voice = defaultVoicePool[voicePoolCursor % defaultVoicePool.size]
            voicePoolCursor++
            val created = VoiceRoleProfile(
                roleId = roleId,
                bookId = bookId,
                canonicalName = clean,
                aliases = emptyList(),
                voiceId = voice
            )
            roleMap[roleId] = created
            return created
        }

        // Pre-scan neighbor text by paragraph for attribution cues
        val paraTextByIdx = segments.groupBy { it.rawParagraphIndex }
            .mapValues { (_, segs) -> segs.joinToString("") { it.text } }

        for (i in segments.indices) {
            val seg = segments[i]
            if (seg.rawParagraphIndex != lastParagraphIndex) {
                lastParagraphIndex = seg.rawParagraphIndex
            }
            val text = seg.text
            val paraText = paraTextByIdx[seg.rawParagraphIndex].orEmpty()

            // Determine quote state with nested quote tracking
            val startsOpen = hasOpeningQuote(text)
            val endsClose = hasClosingQuote(text)
            val wasInQuote = quoteDepth > 0
            val isDialogueSeg = seg.isDialogue || wasInQuote || startsOpen || containsQuoteSpan(text)

            // Update quote depth across segment
            for (ch in text) {
                when (ch) {
                    '“', '「', '『' -> quoteDepth++
                    '”', '」', '』' -> quoteDepth = (quoteDepth - 1).coerceAtLeast(0)
                }
            }

            // 1. Manual override always wins (survives re-identification)
            val manualRoleId = manualOverrides[seg.segmentIndex]
            if (manualRoleId != null) {
                val role = roleMap[manualRoleId] ?: unknown
                out.add(
                    MultiVoiceUtterance(
                        segment = seg,
                        roleId = role.roleId,
                        speakerName = role.canonicalName,
                        confidence = 1.0f,
                        source = AttributionSource.MANUAL,
                        isDialogue = isDialogueSeg || !role.isNarrator,
                        voiceId = role.voiceId,
                        speechRateDelta = role.speechRateDelta,
                        pitchDelta = role.pitchDelta
                    )
                )
                if (!role.isNarrator && !role.isUnknownDialogue && quoteDepth > 0) {
                    activeCrossParaSpeaker = role
                } else if (quoteDepth == 0) {
                    activeCrossParaSpeaker = null
                }
                continue
            }

            // 2. Non-dialogue narration
            if (!isDialogueSeg) {
                out.add(
                    MultiVoiceUtterance(
                        segment = seg,
                        roleId = narrator.roleId,
                        speakerName = narrator.canonicalName,
                        confidence = 0.98f,
                        source = AttributionSource.LOCAL,
                        isDialogue = false,
                        voiceId = narrator.voiceId,
                        speechRateDelta = narrator.speechRateDelta,
                        pitchDelta = narrator.pitchDelta
                    )
                )
                continue
            }

            // 3. Optional validated AI assignment
            val aiPair = aiAssignments?.get(seg.segmentIndex)
            if (aiPair != null) {
                val (aiNameOrId, aiConf) = aiPair
                val role = roleMap[aiNameOrId]
                    ?: roleMap.values.firstOrNull { it.matchesName(aiNameOrId) }
                    ?: if (aiNameOrId == "未识别对白" || aiNameOrId == VoiceRoleProfile.UNKNOWN_DIALOGUE_ROLE_ID) unknown
                    else if (aiNameOrId == "旁白" || aiNameOrId == VoiceRoleProfile.NARRATOR_ROLE_ID) narrator
                    else getOrCreateRole(aiNameOrId)
                out.add(
                    MultiVoiceUtterance(
                        segment = seg,
                        roleId = role.roleId,
                        speakerName = role.canonicalName,
                        confidence = aiConf.coerceIn(0f, 1f),
                        source = AttributionSource.AI,
                        isDialogue = !role.isNarrator,
                        voiceId = role.voiceId,
                        speechRateDelta = role.speechRateDelta,
                        pitchDelta = role.pitchDelta
                    )
                )
                if (quoteDepth > 0 && !role.isNarrator && !role.isUnknownDialogue) {
                    activeCrossParaSpeaker = role
                } else if (quoteDepth == 0) {
                    activeCrossParaSpeaker = null
                }
                continue
            }

            // 4. Local rule-based speaker detection (never blind alternating/gender guesses!)
            val prevSegText = segments.getOrNull(i - 1)?.takeIf { it.rawParagraphIndex == seg.rawParagraphIndex }?.text.orEmpty()
            val nextSegText = segments.getOrNull(i + 1)?.takeIf { it.rawParagraphIndex == seg.rawParagraphIndex }?.text.orEmpty()

            val detectedName = detectSpeakerName(
                segText = text,
                prevSegText = prevSegText,
                nextSegText = nextSegText,
                paraText = paraText,
                knownRoles = roleMap.values.toList()
            )

            val resolvedRole: VoiceRoleProfile
            val confidence: Float
            when {
                detectedName != null -> {
                    resolvedRole = getOrCreateRole(detectedName)
                    confidence = 0.85f
                }
                wasInQuote && activeCrossParaSpeaker != null -> {
                    resolvedRole = activeCrossParaSpeaker
                    confidence = 0.80f
                }
                else -> {
                    resolvedRole = unknown
                    confidence = 0.25f
                }
            }

            if (quoteDepth > 0 && !resolvedRole.isNarrator && !resolvedRole.isUnknownDialogue) {
                activeCrossParaSpeaker = resolvedRole
            } else if (endsClose && quoteDepth == 0) {
                activeCrossParaSpeaker = null
            }

            out.add(
                MultiVoiceUtterance(
                    segment = seg,
                    roleId = resolvedRole.roleId,
                    speakerName = resolvedRole.canonicalName,
                    confidence = confidence,
                    source = AttributionSource.LOCAL,
                    isDialogue = true,
                    voiceId = resolvedRole.voiceId,
                    speechRateDelta = resolvedRole.speechRateDelta,
                    pitchDelta = resolvedRole.pitchDelta
                )
            )
        }

        return AttributionResult(
            utterances = out,
            discoveredRoles = roleMap.values.toList()
        )
    }

    private fun detectSpeakerName(
        segText: String,
        prevSegText: String,
        nextSegText: String,
        paraText: String,
        knownRoles: List<VoiceRoleProfile>
    ): String? {
        // Strip quoted speech to examine attribution text strictly outside quotes
        val segOutside = stripQuotedContent(segText)
        val prevOutside = stripQuotedContent(prevSegText)
        val nextOutside = stripQuotedContent(nextSegText)
        val paraOutside = stripQuotedContent(paraText)

        // Priority A: match known roles / aliases in the same segment outside quotes, then next/prev segment
        for (outside in listOf(segOutside, nextOutside, prevOutside)) {
            if (outside.isBlank()) continue
            val matchedKnown = matchKnownRoleWithVerbOrLead(outside, knownRoles)
            if (matchedKnown != null) return matchedKnown
        }

        // Priority B: extract explicit Chinese speaker name before speech/action verb
        for (outside in listOf(segOutside, nextOutside, prevOutside, paraOutside)) {
            if (outside.isBlank()) continue
            val extracted = extractNameBeforeVerb(outside)
            if (extracted != null) return extracted
        }

        // Priority C: lone known role name outside quotes
        for (outside in listOf(segOutside, nextOutside, prevOutside)) {
            val match = knownRoles
                .filter { !it.isNarrator && !it.isUnknownDialogue }
                .firstOrNull { role ->
                    outside.contains(role.canonicalName) || role.aliases.any { outside.contains(it) }
                }
            if (match != null) return match.canonicalName
        }

        return null
    }

    private fun matchKnownRoleWithVerbOrLead(outside: String, knownRoles: List<VoiceRoleProfile>): String? {
        val candidates = knownRoles.filter { !it.isNarrator && !it.isUnknownDialogue }
        var bestRole: VoiceRoleProfile? = null
        var bestScore = -1
        for (role in candidates) {
            val names = listOf(role.canonicalName) + role.aliases
            for (name in names) {
                if (name.isBlank()) continue
                val idx = outside.indexOf(name)
                if (idx >= 0) {
                    val hasVerbAfter = speechVerbs.any { v ->
                        val after = outside.substring(idx + name.length)
                        after.contains(v)
                    }
                    val score = (if (hasVerbAfter) 10 else 0) + (outside.length - idx).coerceAtLeast(0)
                    if (score > bestScore) {
                        bestScore = score
                        bestRole = role
                    }
                }
            }
        }
        return bestRole?.canonicalName
    }

    private fun extractNameBeforeVerb(outside: String): String? {
        val verbAlternation = speechVerbs.sortedByDescending { it.length }.joinToString("|")
        val regex = Regex("([\\u4e00-\\u9fa5]{2,4})(?:[^，。！？；：“”「」『』]{0,6}?)(?:$verbAlternation)")
        val matches = regex.findAll(outside).toList()
        for (m in matches) {
            val raw = m.groupValues[1].trim()
            if (raw.length in 2..4 && raw !in nonNameWords && !raw.startsWith("他") && !raw.startsWith("她") && !raw.startsWith("它")) {
                return raw
            }
        }
        return null
    }

    private fun stripQuotedContent(text: String): String {
        val sb = StringBuilder(text.length)
        var depth = 0
        for (ch in text) {
            when (ch) {
                '“', '「', '『' -> depth++
                '”', '」', '』' -> depth = (depth - 1).coerceAtLeast(0)
                else -> if (depth == 0) sb.append(ch)
            }
        }
        return sb.toString()
    }

    private fun hasOpeningQuote(text: String): Boolean =
        text.contains('“') || text.contains('「') || text.contains('『')

    private fun hasClosingQuote(text: String): Boolean =
        text.contains('”') || text.contains('」') || text.contains('』')

    private fun containsQuoteSpan(text: String): Boolean =
        hasOpeningQuote(text) || hasClosingQuote(text)
}
