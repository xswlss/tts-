package com.example.audio.cleanup

import com.example.data.local.TtsEngineType
import com.google.gson.Gson
import java.security.MessageDigest
import java.util.UUID

/**
 * Single multi-character pronunciation correction rule.
 *
 * Uses [spokenAlias] (plain-text phonetic substitute, e.g. "蝉于" for "单于") so every TTS engine
 * (Edge, System, Azure, Custom HTTP) reads it cleanly without ever speaking raw pinyin letters.
 * [pinyinNote] is stored purely as human-readable reference / optional Azure SSML metadata.
 */
data class PronunciationRule(
    val id: String = UUID.randomUUID().toString().take(12),
    val term: String = "",
    val spokenAlias: String = "",
    val pinyinNote: String = "",
    val enabled: Boolean = true,
    val bookId: String? = null,
    val note: String = ""
) {
    val isBookScoped: Boolean
        get() = !bookId.isNullOrBlank()
}

data class PronunciationConfig(
    /**
     * Independent from TextCleanupConfig.enabled: users may enable pronunciation correction
     * with cleanup OFF, or cleanup ON with pronunciation OFF.
     * Defaults to FALSE so upgrading users retain existing behavior until opting in.
     */
    val enabled: Boolean = false,
    /** Optional built-in novel surname/term presets (multi-character ONLY, never single chars). */
    val enableBuiltinNames: Boolean = false,
    val rules: List<PronunciationRule> = emptyList()
) {
    /**
     * Returns deduplicated active rules applicable to [bookId], honoring strict priority:
     * book-scoped user rule > global user rule > built-in preset.
     */
    fun effectiveRulesForBook(bookId: String?): List<PronunciationRule> {
        if (!enabled) return emptyList()
        val chosenByTerm = LinkedHashMap<String, PronunciationRule>()

        // 1. Lowest priority: built-in novel names/terms (optional)
        if (enableBuiltinNames) {
            for (preset in BuiltinPronunciationPresets.entries) {
                val term = preset.term.trim()
                val alias = preset.spokenAlias.trim()
                if (term.isNotEmpty() && alias.isNotEmpty()) {
                    chosenByTerm[term] = preset
                }
            }
        }

        // 2. Medium priority: global user rules
        for (rule in rules) {
            if (!rule.enabled || !rule.bookId.isNullOrBlank()) continue
            val term = rule.term.trim()
            val alias = rule.spokenAlias.trim()
            if (term.isNotEmpty() && alias.isNotEmpty()) {
                chosenByTerm[term] = rule.copy(term = term, spokenAlias = alias)
            }
        }

        // 3. Highest priority: book-scoped user rules matching bookId
        if (!bookId.isNullOrBlank()) {
            for (rule in rules) {
                if (!rule.enabled || rule.bookId != bookId) continue
                val term = rule.term.trim()
                val alias = rule.spokenAlias.trim()
                if (term.isNotEmpty() && alias.isNotEmpty()) {
                    chosenByTerm[term] = rule.copy(term = term, spokenAlias = alias)
                }
            }
        }

        return chosenByTerm.values.toList()
    }

    fun activeRuleSummary(): String {
        if (!enabled) return "已关闭"
        val userCount = rules.count { it.enabled && it.term.isNotBlank() && it.spokenAlias.isNotBlank() }
        val builtinCount = if (enableBuiltinNames) BuiltinPronunciationPresets.entries.size else 0
        val total = userCount + builtinCount
        return when {
            total == 0 -> "已启用 · 暂无词条"
            enableBuiltinNames && userCount > 0 -> "已启用 · ${userCount}自定义+${builtinCount}内置"
            enableBuiltinNames -> "已启用 · ${builtinCount}项内置"
            else -> "已启用 · ${userCount}条词条"
        }
    }

    /**
     * Deterministic cache signature for rules scoped to [bookId].
     * Returns empty string when disabled or when no rules apply to [bookId], preserving legacy caches.
     */
    fun configSignature(bookId: String?): String {
        val active = effectiveRulesForBook(bookId)
        if (active.isEmpty()) return ""
        val sb = StringBuilder(active.size * 24)
        sb.append("pron_v1")
        for (rule in active.sortedBy { it.term }) {
            sb.append('|')
                .append(rule.term.length).append(':').append(rule.term)
                .append("->")
                .append(rule.spokenAlias.length).append(':').append(rule.spokenAlias)
        }
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(sb.toString().toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) }.take(16)
    }

    fun toJson(): String = GSON.toJson(this)

    companion object {
        private val GSON = Gson()

        fun fromJson(json: String?): PronunciationConfig {
            if (json.isNullOrBlank()) return PronunciationConfig()
            return runCatching {
                val parsed = GSON.fromJson(json, PronunciationConfig::class.java) ?: return PronunciationConfig()
                val safeRules = runCatching {
                    parsed.rules.orEmpty().mapNotNull { r ->
                        if (r == null) null
                        else r.copy(
                            id = r.id.orEmpty().ifBlank { UUID.randomUUID().toString().take(12) },
                            term = r.term.orEmpty(),
                            spokenAlias = r.spokenAlias.orEmpty(),
                            pinyinNote = r.pinyinNote.orEmpty(),
                            bookId = r.bookId?.takeIf { it.isNotBlank() },
                            note = r.note.orEmpty()
                        )
                    }
                }.getOrDefault(emptyList())
                parsed.copy(rules = safeRules)
            }.getOrDefault(PronunciationConfig())
        }
    }
}

/**
 * Curated multi-character novel surnames & classic terms prone to TTS mispronunciation.
 * Strictly excludes single polyphonic characters to prevent false global replacements.
 */
object BuiltinPronunciationPresets {
    val entries: List<PronunciationRule> = listOf(
        PronunciationRule(id = "builtin_chanyu", term = "单于", spokenAlias = "蝉于", pinyinNote = "chán yú"),
        PronunciationRule(id = "builtin_yuchi", term = "尉迟", spokenAlias = "玉池", pinyinNote = "yù chí"),
        PronunciationRule(id = "builtin_zhangsun", term = "长孙", spokenAlias = "掌孙", pinyinNote = "zhǎng sūn"),
        PronunciationRule(id = "builtin_linghu", term = "令狐", spokenAlias = "零胡", pinyinNote = "líng hú"),
        PronunciationRule(id = "builtin_moqi", term = "万俟", spokenAlias = "墨奇", pinyinNote = "mò qí"),
        PronunciationRule(id = "builtin_tantai", term = "澹台", spokenAlias = "谈台", pinyinNote = "tán tái"),
        PronunciationRule(id = "builtin_yuezheng", term = "乐正", spokenAlias = "月正", pinyinNote = "yuè zhèng"),
        PronunciationRule(id = "builtin_huyan", term = "呼延", spokenAlias = "胡延", pinyinNote = "hú yán"),
        PronunciationRule(id = "builtin_huangfu", term = "皇甫", spokenAlias = "黄甫", pinyinNote = "huáng fǔ"),
        PronunciationRule(id = "builtin_tuoba", term = "拓跋", spokenAlias = "拓拔", pinyinNote = "tuò bá"),
        PronunciationRule(id = "builtin_chongtong", term = "重瞳", spokenAlias = "虫瞳", pinyinNote = "chóng tóng"),
        PronunciationRule(id = "builtin_tubo", term = "吐蕃", spokenAlias = "吐波", pinyinNote = "tǔ bō"),
        PronunciationRule(id = "builtin_qiuci", term = "龟兹", spokenAlias = "丘慈", pinyinNote = "qiū cí"),
        PronunciationRule(id = "builtin_dayuan", term = "大宛", spokenAlias = "大渊", pinyinNote = "dà yuān"),
        PronunciationRule(id = "builtin_kehan", term = "可汗", spokenAlias = "克寒", pinyinNote = "kè hán"),
        PronunciationRule(id = "builtin_epanggong", term = "阿房宫", spokenAlias = "阿旁宫", pinyinNote = "ē páng gōng"),
        PronunciationRule(id = "builtin_hangzhang", term = "行长", spokenAlias = "航掌", pinyinNote = "háng zhǎng"),
        PronunciationRule(id = "builtin_shanxian", term = "单县", spokenAlias = "善县", pinyinNote = "shàn xiàn")
    )
}

object PronunciationEngineCompatibility {
    fun formatBadge(engineType: TtsEngineType): String = when (engineType) {
        TtsEngineType.LOCAL_NEURAL_TTS -> "内置神经语音：通用替读文本（极速离线多角色）"
        TtsEngineType.EDGE_TTS_PROXY -> "微软 Edge：通用替读文本（不读拼音标记）"
        TtsEngineType.SYSTEM_TTS -> "系统 TTS：通用替读文本（兼容性最佳）"
        TtsEngineType.CUSTOM_HTTP -> "自定义 HTTP：通用替读文本（兼容各模型）"
        TtsEngineType.AZURE_SPEECH -> "Azure：通用替读文本（预留 SSML 拼音）"
    }
}
