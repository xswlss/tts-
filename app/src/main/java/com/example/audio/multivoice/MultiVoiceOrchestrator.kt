package com.example.audio.multivoice

import com.example.audio.cleanup.SmartSegmentationConfig
import com.example.audio.cleanup.SpeechTextPipeline
import com.example.audio.cleanup.TextCleanupConfig
import com.example.data.local.AppPreferences
import com.example.data.local.BookVoiceRoleEntity
import com.example.data.local.ChapterMultiVoiceCacheEntity
import com.example.data.local.MultiVoiceDao
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap

data class PreparedMultiVoiceChapter(
    val bookId: String,
    val chapterHash: String,
    val roles: List<VoiceRoleProfile>,
    val utterances: List<MultiVoiceUtterance>,
    val chunks: List<MultiVoiceChunkPlan>,
    val aiFallbackNotice: String? = null
)

/**
 * Coordinates per-book character registries, manual overrides, optional AI speaker attribution
 * with strict validation & caching, and granular per-chunk audio caching so changing one
 * character's voice ONLY re-synthesizes chunks spoken by that character.
 */
class MultiVoiceOrchestrator(
    private val multiVoiceDao: MultiVoiceDao,
    private val aiClient: AiSpeakerAttributionClient? = null,
    private val attributionEngine: MultiVoiceAttributionEngine = MultiVoiceAttributionEngine(),
    private val pipeline: SpeechTextPipeline = SpeechTextPipeline()
) {
    private val gson = Gson()
    private val stringListType = object : TypeToken<List<String>>() {}.type
    private val overrideMapType = object : TypeToken<Map<String, String>>() {}.type
    private val aiMapType = object : TypeToken<Map<String, List<Any>>>() {}.type

    // Granular per-chunk synthesized byte cache keyed by MultiVoiceChapterPlanner.chunkCacheKey(...)
    private val chunkAudioCache = ConcurrentHashMap<String, ByteArray>()

    suspend fun getRolesForBook(bookId: String, config: MultiVoiceConfig): List<VoiceRoleProfile> =
        withContext(Dispatchers.IO) {
            val existing = multiVoiceDao.getRolesForBookOnce(bookId).map { it.toProfile() }
            if (existing.isNotEmpty()) return@withContext existing
            val defaults = listOf(
                VoiceRoleProfile.defaultNarrator(bookId, config.narratorVoiceId),
                VoiceRoleProfile.defaultUnknownDialogue(bookId, config.fallbackDialogueVoiceId)
            )
            multiVoiceDao.upsertRoles(defaults.map { it.toEntity() })
            defaults
        }

    suspend fun prepareChapterPlan(
        bookId: String,
        rawTitle: String,
        rawParagraphs: List<String>,
        chapterHash: String,
        prefs: AppPreferences,
        maxChunkChars: Int = 360
    ): PreparedMultiVoiceChapter = withContext(Dispatchers.IO) {
        val mvConfig = prefs.multiVoiceConfig
        val segCfg = if (prefs.smartSegmentationConfig.enabled) {
            prefs.smartSegmentationConfig
        } else {
            SmartSegmentationConfig(enabled = true)
        }
        // Run cleanup + segmentation FIRST without pronunciation substitutions so real character names stay intact
        val readablePrepared = pipeline.prepareChapter(
            rawTitle = rawTitle,
            rawParagraphs = rawParagraphs,
            config = prefs.textCleanupConfig,
            bookId = bookId,
            pronunciationConfig = com.example.audio.cleanup.PronunciationConfig(enabled = false),
            segmentationConfig = segCfg
        )
        val segments = readablePrepared.utteranceSegments
        val existingRoles = getRolesForBook(bookId, mvConfig)

        // Manual overrides are keyed strictly by (bookId, chapterHash) independent of configSignature
        // so manual edits survive restarts, config changes, mode switches, and re-identification.
        val overrideKey = sha256("mv_overrides|$bookId|$chapterHash").take(24)
        val overrideEntry = multiVoiceDao.getChapterCache(bookId, overrideKey)
        val manualOverrides = parseOverrides(overrideEntry?.manualOverridesJson)

        val cacheKey = sha256("mv_cache|$bookId|$chapterHash|${mvConfig.configSignature(bookId)}").take(24)
        val cachedEntry = multiVoiceDao.getChapterCache(bookId, cacheKey)

        var aiAssignments: Map<Int, Pair<String, Float>>? = parseAiAssignments(cachedEntry?.assignmentsJson)
        var fallbackNotice: String? = null

        if (mvConfig.recognitionMode == MultiVoiceRecognitionMode.AI_ASSISTED && aiAssignments == null && aiClient != null) {
            val aiResp = aiClient.identifySpeakers(bookId, segments, existingRoles, mvConfig)
            if (aiResp.success) {
                aiAssignments = aiResp.assignments
                multiVoiceDao.upsertChapterCache(
                    ChapterMultiVoiceCacheEntity(
                        cacheKey = cacheKey,
                        bookId = bookId,
                        chapterHash = chapterHash,
                        configSignature = mvConfig.configSignature(bookId),
                        assignmentsJson = serializeAiAssignments(aiResp.assignments),
                        manualOverridesJson = "{}"
                    )
                )
            } else {
                fallbackNotice = aiResp.fallbackReason
            }
        }

        val attr = attributionEngine.attribute(
            bookId = bookId,
            segments = segments,
            existingRoles = existingRoles,
            config = mvConfig,
            manualOverrides = manualOverrides,
            aiAssignments = aiAssignments
        )

        // Project pronunciation rules onto attributed utterance spoken texts AFTER speaker names
        // were recognized, while strictly preserving original rawParagraphIndex & rawStart/rawEnd spans.
        val finalUtterances = if (prefs.pronunciationConfig.enabled) {
            val pronEngine = com.example.audio.cleanup.NovelPronunciationEngine()
            attr.utterances.map { utt ->
                val pronRes = pronEngine.previewSentence(utt.segment.text, prefs.pronunciationConfig, bookId)
                if (pronRes.spokenText == utt.segment.text) {
                    utt
                } else {
                    utt.copy(segment = utt.segment.copy(text = pronRes.spokenText))
                }
            }
        } else {
            attr.utterances
        }

        // Persist newly discovered roles strictly scoped to this bookId
        val roleEntities = attr.discoveredRoles.map { it.toEntity() }
        multiVoiceDao.upsertRoles(roleEntities)

        val chunks = MultiVoiceChapterPlanner.buildMultiVoicePlan(finalUtterances, maxChunkChars = maxChunkChars)
        PreparedMultiVoiceChapter(
            bookId = bookId,
            chapterHash = chapterHash,
            roles = attr.discoveredRoles,
            utterances = finalUtterances,
            chunks = chunks,
            aiFallbackNotice = fallbackNotice
        )
    }

    /**
     * Purely local, zero-AI multi-voice signature matching [OfflineAudioManager.multiVoicePlanHook]
     * byte-for-byte. Used at playback lookup time so role voice changes immediately invalidate
     * stale offline packages without triggering any AI or network call.
     */
    suspend fun computeEffectiveMultiVoiceSignature(
        bookId: String,
        rawTitle: String,
        rawParagraphs: List<String>,
        chapterHash: String,
        prefs: AppPreferences,
        maxChunkChars: Int = 360
    ): String = withContext(Dispatchers.IO) {
        val mvConfig = prefs.multiVoiceConfig
        val segCfg = if (prefs.smartSegmentationConfig.enabled) {
            prefs.smartSegmentationConfig
        } else {
            SmartSegmentationConfig(enabled = true)
        }
        val readablePrepared = pipeline.prepareChapter(
            rawTitle = rawTitle,
            rawParagraphs = rawParagraphs,
            config = prefs.textCleanupConfig,
            bookId = bookId,
            pronunciationConfig = com.example.audio.cleanup.PronunciationConfig(enabled = false),
            segmentationConfig = segCfg
        )
        val segments = readablePrepared.utteranceSegments
        val existingRoles = getRolesForBook(bookId, mvConfig)

        val overrideKey = sha256("mv_overrides|$bookId|$chapterHash").take(24)
        val overrideEntry = multiVoiceDao.getChapterCache(bookId, overrideKey)
        val manualOverrides = parseOverrides(overrideEntry?.manualOverridesJson)

        val cacheKey = sha256("mv_cache|$bookId|$chapterHash|${mvConfig.configSignature(bookId)}").take(24)
        val cachedEntry = multiVoiceDao.getChapterCache(bookId, cacheKey)
        val aiAssignments = parseAiAssignments(cachedEntry?.assignmentsJson)

        val attr = attributionEngine.attribute(
            bookId = bookId,
            segments = segments,
            existingRoles = existingRoles,
            config = mvConfig,
            manualOverrides = manualOverrides,
            aiAssignments = aiAssignments
        )
        val finalUtterances = if (prefs.pronunciationConfig.enabled) {
            val pronEngine = com.example.audio.cleanup.NovelPronunciationEngine()
            attr.utterances.map { utt ->
                val pronRes = pronEngine.previewSentence(utt.segment.text, prefs.pronunciationConfig, bookId)
                if (pronRes.spokenText == utt.segment.text) utt
                else utt.copy(segment = utt.segment.copy(text = pronRes.spokenText))
            }
        } else {
            attr.utterances
        }
        val chunks = MultiVoiceChapterPlanner.buildMultiVoicePlan(finalUtterances, maxChunkChars = maxChunkChars)
        if (chunks.isEmpty()) return@withContext ""
        val roleMapJson = MultiVoiceChapterPlanner.toOfflineHookPayload(chunks, prefs.edgeTtsRatePercent).third
        sha256(roleMapJson).take(16)
    }

    suspend fun synthesizeChunksWithGranularCache(
        chunks: List<MultiVoiceChunkPlan>,
        synthesizeFn: suspend (MultiVoiceChunkPlan) -> ByteArray
    ): List<Pair<MultiVoiceChunkPlan, ByteArray>> = withContext(Dispatchers.IO) {
        chunks.map { chunk ->
            val cached = chunkAudioCache[chunk.cacheKey]
            val bytes = if (cached != null) {
                cached
            } else {
                synthesizeFn(chunk).also { chunkAudioCache[chunk.cacheKey] = it }
            }
            chunk to bytes
        }
    }

    fun clearChunkCache() {
        chunkAudioCache.clear()
    }

    suspend fun updateRoleVoice(bookId: String, roleId: String, newVoiceId: String) = withContext(Dispatchers.IO) {
        val roles = multiVoiceDao.getRolesForBookOnce(bookId)
        val target = roles.firstOrNull { it.roleId == roleId } ?: return@withContext
        multiVoiceDao.upsertRole(target.copy(voiceId = newVoiceId, updatedAt = System.currentTimeMillis()))
    }

    suspend fun mergeRoleAlias(bookId: String, targetRoleId: String, aliasName: String) = withContext(Dispatchers.IO) {
        val clean = aliasName.trim()
        if (clean.isEmpty()) return@withContext
        val roles = multiVoiceDao.getRolesForBookOnce(bookId)
        val target = roles.firstOrNull { it.roleId == targetRoleId } ?: return@withContext
        val aliases = parseAliases(target.aliasesJson).toMutableList()
        if (clean !in aliases && clean != target.canonicalName) {
            aliases.add(clean)
        }
        multiVoiceDao.upsertRole(target.copy(aliasesJson = gson.toJson(aliases), updatedAt = System.currentTimeMillis()))
        // Remove duplicate separate role if alias had been auto-created under that name
        val dup = roles.firstOrNull { !it.isNarrator && !it.isUnknownDialogue && it.roleId != targetRoleId && it.canonicalName == clean }
        if (dup != null) {
            multiVoiceDao.deleteRole(bookId, dup.roleId)
        }
    }

    suspend fun addCustomRole(bookId: String, name: String, voiceId: String): VoiceRoleProfile = withContext(Dispatchers.IO) {
        val clean = name.trim()
        require(clean.isNotEmpty()) { "角色名称不能为空" }
        val roleId = "role_${sha256("$bookId|$clean").take(16)}"
        val profile = VoiceRoleProfile(
            roleId = roleId,
            bookId = bookId,
            canonicalName = clean,
            aliases = emptyList(),
            voiceId = voiceId
        )
        multiVoiceDao.upsertRole(profile.toEntity())
        profile
    }

    suspend fun renameRole(bookId: String, roleId: String, newName: String) = withContext(Dispatchers.IO) {
        val clean = newName.trim()
        if (clean.isEmpty()) return@withContext
        val target = multiVoiceDao.getRole(bookId, roleId) ?: return@withContext
        if (target.isNarrator || target.isUnknownDialogue) return@withContext
        multiVoiceDao.upsertRole(target.copy(canonicalName = clean, updatedAt = System.currentTimeMillis()))
    }

    suspend fun setManualOverride(
        bookId: String,
        chapterHash: String,
        config: MultiVoiceConfig,
        segmentId: Int,
        roleId: String
    ) = withContext(Dispatchers.IO) {
        val overrideKey = sha256("mv_overrides|$bookId|$chapterHash").take(24)
        val existing = multiVoiceDao.getChapterCache(bookId, overrideKey)
        val overrides = parseOverrides(existing?.manualOverridesJson).toMutableMap()
        overrides[segmentId] = roleId
        multiVoiceDao.upsertChapterCache(
            ChapterMultiVoiceCacheEntity(
                cacheKey = overrideKey,
                bookId = bookId,
                chapterHash = chapterHash,
                configSignature = "manual_overrides",
                assignmentsJson = "{}",
                manualOverridesJson = serializeOverrides(overrides),
                updatedAt = System.currentTimeMillis()
            )
        )
    }

    suspend fun resetBookRoles(bookId: String, config: MultiVoiceConfig) = withContext(Dispatchers.IO) {
        multiVoiceDao.deleteRolesForBook(bookId)
        multiVoiceDao.deleteCacheForBook(bookId)
        getRolesForBook(bookId, config)
    }

    private fun parseAliases(json: String?): List<String> =
        if (json.isNullOrBlank()) emptyList()
        else runCatching { gson.fromJson<List<String>>(json, stringListType) ?: emptyList() }.getOrDefault(emptyList())

    private fun parseOverrides(json: String?): Map<Int, String> {
        if (json.isNullOrBlank() || json == "{}") return emptyMap()
        return runCatching {
            val raw: Map<String, String> = gson.fromJson(json, overrideMapType) ?: emptyMap()
            raw.mapNotNull { (k, v) -> k.toIntOrNull()?.let { it to v } }.toMap()
        }.getOrDefault(emptyMap())
    }

    private fun serializeOverrides(map: Map<Int, String>): String =
        gson.toJson(map.mapKeys { it.key.toString() })

    private fun parseAiAssignments(json: String?): Map<Int, Pair<String, Float>>? {
        if (json.isNullOrBlank() || json == "{}") return null
        return runCatching {
            val raw: Map<String, List<Any>> = gson.fromJson(json, aiMapType) ?: return null
            val out = LinkedHashMap<Int, Pair<String, Float>>()
            for ((k, v) in raw) {
                val id = k.toIntOrNull() ?: continue
                val name = v.getOrNull(0)?.toString() ?: continue
                val conf = (v.getOrNull(1) as? Number)?.toFloat() ?: 0.8f
                out[id] = name to conf
            }
            if (out.isEmpty()) null else out
        }.getOrNull()
    }

    private fun serializeAiAssignments(map: Map<Int, Pair<String, Float>>): String =
        gson.toJson(map.entries.associate { it.key.toString() to listOf(it.value.first, it.value.second) })

    private fun BookVoiceRoleEntity.toProfile() = VoiceRoleProfile(
        roleId = roleId,
        bookId = bookId,
        canonicalName = canonicalName,
        aliases = parseAliases(aliasesJson),
        voiceId = voiceId,
        speechRateDelta = speechRateDelta,
        pitchDelta = pitchDelta,
        isNarrator = isNarrator,
        isUnknownDialogue = isUnknownDialogue
    )

    private fun VoiceRoleProfile.toEntity() = BookVoiceRoleEntity(
        roleId = roleId,
        bookId = bookId,
        canonicalName = canonicalName,
        aliasesJson = gson.toJson(aliases),
        voiceId = voiceId,
        speechRateDelta = speechRateDelta,
        pitchDelta = pitchDelta,
        isNarrator = isNarrator,
        isUnknownDialogue = isUnknownDialogue
    )
}
