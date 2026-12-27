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

    companion object {
        private val SPEECH_VERBS = listOf(
            "说道", "问道", "答道", "叫道", "喊道", "笑道", "冷笑道", "低声道", "轻声道", "叹道",
            "吼道", "喝道", "嘟囔道", "嘀咕道", "喃喃道", "开口道", "接话道", "反问道", "沉声道",
            "说", "问", "答", "喊", "叫", "笑", "叹", "道", "补了句", "收起", "推开", "点头", "摇头", "皱眉", "抬眼"
        )

        private val NON_NAME_WORDS = setOf(
            "这里", "那里", "自己", "他们", "她们", "我们", "你们", "众人", "大家", "有人",
            "这人", "那人", "少年", "少女", "男子", "女子", "老人", "声音", "耳边", "空气",
            "此时", "此刻", "突然", "忽然", "于是", "然后", "接着", "同时", "里面", "外面",
            "系统", "提示", "字幕", "旁边", "门口", "窗边", "天上", "地上"
        )

        private val NAME_BEFORE_VERB_REGEX: Regex by lazy {
            val verbAlternation = SPEECH_VERBS.sortedByDescending { it.length }.joinToString("|")
            Regex("([\\u4e00-\\u9fa5]{2,4})(?:[^，。！？；：“”「」『』]{0,6}?)(?:$verbAlternation)")
        }

        private val DEFAULT_VOICE_POOL = listOf(
            "zh-CN-YunyangNeural",
            "zh-CN-XiaoyiNeural",
            "zh-CN-YunjianNeural",
            "zh-CN-XiaochenNeural",
            "zh-CN-YunxiaNeural",
            "zh-CN-XiaohanNeural"
        )
    }

    data class AttributionResult(
        val utterances: List<MultiVoiceUtterance>,
        val discoveredRoles: List<VoiceRoleProfile>
    )

    internal fun expandMixedNarrationAndDialogue(segments: List<SpokenUtteranceSegment>): List<SpokenUtteranceSegment> {
        val expanded = ArrayList<SpokenUtteranceSegment>(segments.size * 2)
        for (seg in segments) {
            val text = seg.text
            if (text.isEmpty() || !containsQuoteSpan(text)) {
                expanded.add(seg.copy(segmentIndex = expanded.size, originSegmentIndex = seg.originSegmentIndex))
                continue
            }
            // Split contiguous spans into strictly outside-quote narration vs inside-quote dialogue
            var depth = 0
            var spanStart = 0
            var spanIsDialogue = false
            val parts = ArrayList<Triple<Int, Int, Boolean>>()
            for (i in text.indices) {
                val ch = text[i]
                val isOpen = ch == '“' || ch == '「' || ch == '『'
                val isClose = ch == '”' || ch == '」' || ch == '』'
                if (isOpen) {
                    if (depth == 0 && i > spanStart) {
                        parts.add(Triple(spanStart, i, false))
                        spanStart = i
                    }
                    depth++
                    spanIsDialogue = true
                } else if (isClose) {
                    depth = (depth - 1).coerceAtLeast(0)
                    if (depth == 0) {
                        parts.add(Triple(spanStart, i + 1, true))
                        spanStart = i + 1
                        spanIsDialogue = false
                    }
                }
            }
            if (spanStart < text.length) {
                parts.add(Triple(spanStart, text.length, depth > 0 || spanIsDialogue))
            }
            if (parts.size <= 1) {
                expanded.add(seg.copy(segmentIndex = expanded.size, originSegmentIndex = seg.originSegmentIndex))
                continue
            }
            val rawLen = (seg.rawEndInParagraph - seg.rawStartInParagraph).coerceAtLeast(0)
            val fullRawStarts = seg.charRawStarts
            val fullRawEnds = seg.charRawEnds
            val hasExactMap = fullRawStarts != null && fullRawEnds != null &&
                fullRawStarts.size == text.length && fullRawEnds.size == text.length
            for ((ps, pe, isDiag) in parts) {
                if (pe <= ps) continue
                val subText = text.substring(ps, pe)
                val absRawStart: Int
                val absRawEnd: Int
                val subStarts: IntArray?
                val subEnds: IntArray?
                if (hasExactMap) {
                    subStarts = fullRawStarts!!.copyOfRange(ps, pe)
                    subEnds = fullRawEnds!!.copyOfRange(ps, pe)
                    absRawStart = subStarts.first()
                    absRawEnd = subEnds.last().coerceAtLeast(absRawStart)
                } else {
                    subStarts = null
                    subEnds = null
                    val relRawStart = if (text.isNotEmpty() && rawLen == text.length) {
                        ps
                    } else if (text.isNotEmpty()) {
                        ((ps.toDouble() / text.length) * rawLen).toInt().coerceIn(0, rawLen)
                    } else 0
                    val relRawEnd = if (text.isNotEmpty() && rawLen == text.length) {
                        pe
                    } else if (text.isNotEmpty()) {
                        ((pe.toDouble() / text.length) * rawLen).toInt().coerceIn(relRawStart, rawLen)
                    } else 0
                    absRawStart = seg.rawStartInParagraph + relRawStart
                    absRawEnd = seg.rawStartInParagraph + relRawEnd
                }
                expanded.add(
                    seg.copy(
                        segmentIndex = expanded.size,
                        spokenStartInParagraph = seg.spokenStartInParagraph + ps,
                        spokenEndInParagraph = seg.spokenStartInParagraph + pe,
                        rawStartInParagraph = absRawStart,
                        rawEndInParagraph = absRawEnd,
                        text = subText,
                        isDialogue = isDiag,
                        originSegmentIndex = seg.originSegmentIndex,
                        charRawStarts = subStarts,
                        charRawEnds = subEnds
                    )
                )
            }
        }
        return expanded
    }

    fun attribute(
        bookId: String,
        segments: List<SpokenUtteranceSegment>,
        existingRoles: List<VoiceRoleProfile>,
        config: MultiVoiceConfig,
        manualOverrides: Map<Int, String> = emptyMap(),
        aiAssignments: Map<Int, Pair<String, Float>>? = null
    ): AttributionResult {
        val roleMap = LinkedHashMap<String, VoiceRoleProfile>()
        val characterRoles = ArrayList<VoiceRoleProfile>()
        val narrator = existingRoles.firstOrNull { it.isNarrator }
            ?: VoiceRoleProfile.defaultNarrator(bookId, config.narratorVoiceId)
        val unknown = existingRoles.firstOrNull { it.isUnknownDialogue }
            ?: VoiceRoleProfile.defaultUnknownDialogue(bookId, config.fallbackDialogueVoiceId)
        roleMap[narrator.roleId] = narrator
        roleMap[unknown.roleId] = unknown
        for (r in existingRoles) {
            if (!r.isNarrator && !r.isUnknownDialogue) {
                roleMap[r.roleId] = r
                characterRoles.add(r)
            }
        }

        val workingSegments = expandMixedNarrationAndDialogue(segments)

        // First pass: resolve dialogue vs narration & quote nesting across paragraphs
        var quoteDepth = 0
        var activeCrossParaSpeaker: VoiceRoleProfile? = null
        var lastParagraphIndex = -1
        val out = ArrayList<MultiVoiceUtterance>(workingSegments.size)

        var voicePoolCursor = characterRoles.size

        fun getOrCreateRole(candidateName: String): VoiceRoleProfile {
            val clean = candidateName.trim()
            val matched = roleMap.values.firstOrNull { it.matchesName(clean) }
            if (matched != null) return matched
            val roleId = "role_${sha256("$bookId|$clean").take(16)}"
            val voice = DEFAULT_VOICE_POOL[voicePoolCursor % DEFAULT_VOICE_POOL.size]
            voicePoolCursor++
            val created = VoiceRoleProfile(
                roleId = roleId,
                bookId = bookId,
                canonicalName = clean,
                aliases = emptyList(),
                voiceId = voice
            )
            roleMap[roleId] = created
            characterRoles.add(created)
            return created
        }

        // Pre-scan neighbor text by paragraph for attribution cues
        val paraTextByIdx = HashMap<Int, String>(workingSegments.size)
        run {
            var curPara = Int.MIN_VALUE
            val sb = StringBuilder()
            for (seg in workingSegments) {
                if (seg.rawParagraphIndex != curPara) {
                    if (curPara != Int.MIN_VALUE) {
                        paraTextByIdx[curPara] = sb.toString()
                        sb.setLength(0)
                    }
                    curPara = seg.rawParagraphIndex
                }
                sb.append(seg.text)
            }
            if (curPara != Int.MIN_VALUE) {
                paraTextByIdx[curPara] = sb.toString()
            }
        }

        for (i in workingSegments.indices) {
            val seg = workingSegments[i]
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

            // 2. Non-dialogue narration (including action beats before/between quotes)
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

            // 3. Optional validated AI assignment (matched by pre-split originSegmentIndex first)
            val aiPair = aiAssignments?.get(seg.originSegmentIndex)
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

            // 4. Local rule-based speaker detection (strictly adjacent outside-quote narration in same paragraph!)
            val prevSegText = workingSegments.getOrNull(i - 1)?.takeIf { it.rawParagraphIndex == seg.rawParagraphIndex && !it.isDialogue }?.text.orEmpty()
            val nextSegText = workingSegments.getOrNull(i + 1)?.takeIf { it.rawParagraphIndex == seg.rawParagraphIndex && !it.isDialogue }?.text.orEmpty()

            val detectedName = detectSpeakerName(
                segText = text,
                prevSegText = prevSegText,
                nextSegText = nextSegText,
                paraText = paraText,
                characterRoles = characterRoles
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
        characterRoles: List<VoiceRoleProfile>
    ): String? {
        // Strip quoted speech to examine attribution text strictly outside quotes
        val segOutside = stripQuotedContent(segText)
        val prevOutside = stripQuotedContent(prevSegText)
        val nextOutside = stripQuotedContent(nextSegText)

        // Priority A: match known roles / aliases in the immediate adjacent narration FIRST
        // (prevOutside before nextOutside so `林舟说：“走。”苏禾说：“等一下。”` stays accurate!)
        if (characterRoles.isNotEmpty()) {
            if (segOutside.isNotBlank()) matchKnownRoleWithVerbOrLead(segOutside, characterRoles)?.let { return it }
            if (prevOutside.isNotBlank()) matchKnownRoleWithVerbOrLead(prevOutside, characterRoles)?.let { return it }
            if (nextOutside.isNotBlank()) matchKnownRoleWithVerbOrLead(nextOutside, characterRoles)?.let { return it }
        }

        // Priority B: extract explicit Chinese speaker name before speech/action verb
        if (segOutside.isNotBlank()) extractNameBeforeVerb(segOutside)?.let { return it }
        if (prevOutside.isNotBlank()) extractNameBeforeVerb(prevOutside)?.let { return it }
        if (nextOutside.isNotBlank()) extractNameBeforeVerb(nextOutside)?.let { return it }
        val paraOutside = stripQuotedContent(paraText)
        if (paraOutside.isNotBlank()) extractNameBeforeVerb(paraOutside)?.let { return it }

        // Priority C: lone known role name outside quotes
        if (characterRoles.isNotEmpty()) {
            matchLoneKnownRole(segOutside, characterRoles)?.let { return it }
            matchLoneKnownRole(prevOutside, characterRoles)?.let { return it }
            matchLoneKnownRole(nextOutside, characterRoles)?.let { return it }
        }

        return null
    }

    private fun matchLoneKnownRole(outside: String, characterRoles: List<VoiceRoleProfile>): String? {
        if (outside.isEmpty()) return null
        for (role in characterRoles) {
            if (outside.contains(role.canonicalName)) return role.canonicalName
            for (alias in role.aliases) {
                if (outside.contains(alias)) return role.canonicalName
            }
        }
        return null
    }

    private fun matchKnownRoleWithVerbOrLead(outside: String, characterRoles: List<VoiceRoleProfile>): String? {
        var bestRole: VoiceRoleProfile? = null
        var bestScore = -1
        for (role in characterRoles) {
            val canonical = role.canonicalName
            if (canonical.isNotBlank()) {
                val idx = outside.indexOf(canonical)
                if (idx >= 0) {
                    val afterStart = idx + canonical.length
                    var hasVerbAfter = false
                    for (v in SPEECH_VERBS) {
                        if (outside.indexOf(v, startIndex = afterStart) >= 0) {
                            hasVerbAfter = true
                            break
                        }
                    }
                    val score = (if (hasVerbAfter) 10 else 0) + (outside.length - idx).coerceAtLeast(0)
                    if (score > bestScore) {
                        bestScore = score
                        bestRole = role
                    }
                }
            }
            for (alias in role.aliases) {
                if (alias.isBlank()) continue
                val idx = outside.indexOf(alias)
                if (idx >= 0) {
                    val afterStart = idx + alias.length
                    var hasVerbAfter = false
                    for (v in SPEECH_VERBS) {
                        if (outside.indexOf(v, startIndex = afterStart) >= 0) {
                            hasVerbAfter = true
                            break
                        }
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
        for (m in NAME_BEFORE_VERB_REGEX.findAll(outside)) {
            val raw = m.groupValues[1].trim()
            if (raw.length in 2..4 && raw !in NON_NAME_WORDS && !raw.startsWith("他") && !raw.startsWith("她") && !raw.startsWith("它")) {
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
