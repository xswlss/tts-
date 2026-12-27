package com.example.audio.cleanup

data class PronunciationPreviewResult(
    val rawText: String,
    val spokenText: String,
    val changed: Boolean,
    val hits: List<CleanupHit>
)

/**
 * Single-pass, longest-match-first novel pronunciation dictionary engine.
 *
 * Guarantees:
 * - Zero cascading/chained replacements (each original matched span is consumed once).
 * - At any starting position, longest `term` wins; equal terms honor book > global > built-in.
 * - Uses [TrackedText] so every shortening/lengthening alias replacement preserves exact
 *   character-level highlight mapping back onto the raw paragraph.
 */
class NovelPronunciationEngine {

    fun buildIndex(rules: List<PronunciationRule>): Map<Char, List<PronunciationRule>> {
        if (rules.isEmpty()) return emptyMap()
        val byFirst = LinkedHashMap<Char, MutableList<PronunciationRule>>()
        for (rule in rules) {
            if (rule.term.isEmpty() || rule.spokenAlias.isEmpty()) continue
            val first = rule.term[0]
            byFirst.getOrPut(first) { ArrayList() }.add(rule)
        }
        // Sort each bucket longest-term-first so greedy prefix check always picks longest match
        byFirst.values.forEach { list ->
            list.sortByDescending { it.term.length }
        }
        return byFirst
    }

    fun applyToTracked(
        input: TrackedText,
        indexByFirstChar: Map<Char, List<PronunciationRule>>,
        hitsOut: MutableList<CleanupHit>
    ): TrackedText {
        if (input.isEmpty() || indexByFirstChar.isEmpty()) return input
        val text = input.text
        val len = text.length
        var pos = 0
        var edits: ArrayList<TextRangeEdit>? = null

        while (pos < len) {
            val candidates = indexByFirstChar[text[pos]]
            if (candidates == null) {
                pos++
                continue
            }
            var matched: PronunciationRule? = null
            for (rule in candidates) {
                val term = rule.term
                if (pos + term.length <= len &&
                    text.regionMatches(pos, term, 0, term.length, ignoreCase = false) &&
                    isMatchAllowedInContext(text, pos, term, rule)
                ) {
                    matched = rule
                    break
                }
            }
            if (matched != null) {
                val term = matched.term
                val alias = matched.spokenAlias
                if (edits == null) edits = ArrayList()
                edits.add(TextRangeEdit(pos, pos + term.length, alias))
                hitsOut.add(
                    CleanupHit(
                        ruleCode = "pron_${matched.id}",
                        reasonLabel = "发音:${term}→${alias}",
                        removedChars = 0
                    )
                )
                // Consume the matched raw span once — prevents cascading/chained replacements!
                pos += term.length
            } else {
                pos++
            }
        }

        return if (edits.isNullOrEmpty()) input else input.applyEdits(edits)
    }

    /**
     * Conservative cross-word boundary guard for built-in presets ONLY.
     * User-explicit book/global rules always apply as configured (longest-match, single-pass).
     * Built-in presets with ambiguous boundary characters (e.g. "单于" in "订单于", "行长" in
     * "旅行长达", "乐正" in "快乐正在") are skipped whenever adjacent characters form a common
     * non-name compound word.
     */
    private fun isMatchAllowedInContext(
        text: String,
        pos: Int,
        term: String,
        rule: PronunciationRule
    ): Boolean {
        if (!rule.id.startsWith("builtin_")) return true
        val prevChar = if (pos > 0) text[pos - 1] else null
        val nextChar = if (pos + term.length < text.length) text[pos + term.length] else null
        return when (term) {
            "单于" -> {
                if (prevChar != null && prevChar in CHANYU_LEFT_BLOCK_CHARS) return false
                if (nextChar != null && nextChar in CHANYU_RIGHT_PREP_CHARS) {
                    val hasNomadicLead = prevChar != null && prevChar in CHANYU_NOMADIC_LEAD_CHARS
                    if (!hasNomadicLead) return false
                }
                true
            }
            "行长" -> {
                if (prevChar != null && prevChar in HANGZHANG_LEFT_BLOCK_CHARS) return false
                if (nextChar != null && nextChar in HANGZHANG_RIGHT_BLOCK_CHARS) return false
                true
            }
            "乐正" -> {
                if (prevChar != null && prevChar in YUEZHENG_LEFT_BLOCK_CHARS) return false
                if (nextChar != null && nextChar in YUEZHENG_RIGHT_BLOCK_CHARS) return false
                true
            }
            "长孙" -> {
                if (prevChar != null && prevChar in ZHANGSUN_LEFT_BLOCK_CHARS) return false
                true
            }
            "大宛" -> {
                if (nextChar != null && nextChar in DAWAN_RIGHT_BLOCK_CHARS) return false
                true
            }
            "可汗" -> {
                if (prevChar != null && prevChar in KEHAN_LEFT_BLOCK_CHARS) return false
                if (nextChar != null && nextChar in KEHAN_RIGHT_BLOCK_CHARS) return false
                true
            }
            else -> true
        }
    }

    companion object {
        private val CHANYU_LEFT_BLOCK_CHARS = setOf(
            '订', '账', '清', '名', '菜', '表', '榜', '简', '孤', '独', '床', '被', '传', '保', '罚',
            '买', '埋', '脱', '工', '货', '运', '提', '下', '接', '派', '抢', '拼', '晒', '退', '撤',
            '签', '填', '开', '打', '出', '入', '收', '发', '结', '对', '核', '审', '批', '报', '税',
            '药', '处', '黑', '白', '红', '灰', '影', '歌', '书', '片', '题', '词', '字', '句', '段',
            '章', '页', '号', '位', '纯', '薄', '调', '不', '仅', '非', '全', '半', '首', '次', '尾',
            '总', '分', '原', '新', '旧', '一', '二', '三', '四', '五', '六', '七', '八', '九', '十'
        )
        private val CHANYU_RIGHT_PREP_CHARS = setOf(
            '昨', '今', '明', '去', '此', '当', '是', '其', '这', '那', '本', '该', '某', '每', '各', '同'
        )
        private val CHANYU_NOMADIC_LEAD_CHARS = setOf(
            '奴', '大', '老', '小', '左', '右', '胡', '王', '拜', '见', '杀', '斩', '擒', '称', '立', '封', '派'
        )
        private val HANGZHANG_LEFT_BLOCK_CHARS = setOf(
            '旅', '出', '步', '骑', '飞', '航', '运', '通', '进', '执', '施', '推', '实', '履', '举',
            '前', '逆', '顺', '平', '并', '同', '随', '伴', '独', '潜', '夜', '急', '缓', '爬', '滑',
            '流', '盛', '风', '横', '肆', '暴', '恶', '善', '德', '品', '操', '言', '罪', '劣', '怪',
            '奇', '异', '转', '改', '跳', '跨', '入', '退', '停', '禁', '放', '开', '关', '满', '整',
            '全', '各', '百', '千', '万', '一', '二', '三', '四', '五', '六', '七', '八', '九', '十',
            '首', '末', '上', '下', '后', '左', '右', '内', '外', '单', '双', '多', '少', '长', '短',
            '远', '近', '直', '斜', '绕', '穿', '越', '游', '漫', '巡', '护', '送', '迎', '饯', '修',
            '道', '悟', '苦', '强', '硬', '自', '私', '另', '再', '先', '暂', '试', '例', '现', '可', '不', '未'
        )
        private val HANGZHANG_RIGHT_BLOCK_CHARS = setOf(
            '达', '期', '久', '远', '大', '高', '宽', '度', '短', '寿', '生', '存', '留', '眠', '叹',
            '啸', '吟', '歌', '剑', '枪', '刀', '袍', '衫', '裙', '袖', '发', '须', '眉', '腿', '臂',
            '街', '路', '廊', '桥', '河', '江', '城', '安', '沙', '春', '白', '空', '夜', '年', '月',
            '日', '时', '进', '增', '涨', '势', '足', '处', '项', '板', '驱', '途', '征', '跑', '泳',
            '跳', '拳', '弓', '箭', '矛', '戟', '鞭', '绳', '索', '链', '条', '篇', '文', '卷', '鸣', '出', '满'
        )
        private val YUEZHENG_LEFT_BLOCK_CHARS = setOf(
            '快', '欢', '喜', '娱', '音', '声', '奏', '配', '礼', '玩', '游', '享', '安', '极', '和',
            '同', '独', '自', '偷', '暗', '傻', '逗', '取', '寻', '作', '行', '为', '知', '助', '可',
            '好', '爱', '最', '太', '真', '很', '超', '大', '小', '长', '永', '常', '康', '平', '幸',
            '美', '甜', '笑', '闹', '不', '无', '非', '民', '军', '管', '弦', '交', '摇', '古', '雅',
            '俗', '仙', '天', '圣', '清', '哀', '悲', '苦', '痛', '忧', '愁'
        )
        private val YUEZHENG_RIGHT_BLOCK_CHARS = setOf(
            '在', '式', '常', '确', '义', '气', '直', '经', '规', '统', '宗', '派', '道', '路', '门',
            '面', '方', '中', '心', '午', '好', '巧', '值', '当', '要', '欲', '想', '准', '备', '向',
            '往', '朝', '对', '视', '看', '听', '说', '笑', '走', '跑', '飞', '来', '去', '坐', '站',
            '立', '躺', '睡', '醒', '吃', '喝', '读', '写', '打', '杀', '战', '开', '关', '升', '降',
            '起', '落', '涨', '跌', '增', '减', '变', '流', '吹', '下', '飘', '逼', '退', '攻', '守',
            '副', '负', '反', '邪', '歪', '斜', '偏', '错', '误', '假', '名', '色', '衣', '冠', '身',
            '文', '版', '品', '规', '律', '法', '理', '论', '题', '案', '果', '因', '事', '业', '职', '如'
        )
        private val ZHANGSUN_LEFT_BLOCK_CHARS = setOf(
            '队', '班', '校', '局', '部', '师', '团', '营', '连', '排', '村', '镇', '县', '市', '省',
            '院', '馆', '店', '厂', '站', '船', '机', '首', '学', '族', '道', '剑', '路', '很', '多',
            '成', '增', '拉', '延', '漫', '细', '修', '瘦', '高', '矮', '短', '不', '太', '更', '最', '越'
        )
        private val DAWAN_RIGHT_BLOCK_CHARS = setOf('如', '若', '似')
        private val KEHAN_LEFT_BLOCK_CHARS = setOf('不', '无', '宁', '岂', '何')
        private val KEHAN_RIGHT_BLOCK_CHARS = setOf(
            '颜', '流', '滴', '水', '珠', '毛', '衫', '血', '液', '渍', '味'
        )

        internal val BUILTIN_ONLY_INDEX: Map<Char, List<PronunciationRule>> by lazy {
            NovelPronunciationEngine().buildIndex(BuiltinPronunciationPresets.entries)
        }
    }

    fun previewSentence(
        sentence: String,
        config: PronunciationConfig,
        bookId: String? = null
    ): PronunciationPreviewResult {
        val activeRules = config.effectiveRulesForBook(bookId)
        if (sentence.isEmpty() || activeRules.isEmpty()) {
            return PronunciationPreviewResult(sentence, sentence, changed = false, hits = emptyList())
        }
        val index = buildIndex(activeRules)
        val hits = ArrayList<CleanupHit>()
        val result = applyToTracked(TrackedText.identity(sentence), index, hits)
        return PronunciationPreviewResult(
            rawText = sentence,
            spokenText = result.text,
            changed = result.text != sentence,
            hits = hits
        )
    }
}

class DictionaryPronunciationStage(
    private val engine: NovelPronunciationEngine = NovelPronunciationEngine()
) : PronunciationStage {
    override val stageId: String = "pronunciation_dictionary"

    override fun process(context: SpeechPipelineContext): SpeechPipelineContext {
        val cfg = context.pronunciationConfig
        if (!cfg.enabled) return context
        val index = if (cfg.rules.isEmpty() && cfg.enableBuiltinNames) {
            NovelPronunciationEngine.BUILTIN_ONLY_INDEX
        } else {
            val activeRules = cfg.effectiveRulesForBook(context.bookId)
            if (activeRules.isEmpty()) return context
            engine.buildIndex(activeRules)
        }
        if (index.isEmpty()) return context

        // Apply to chapter title
        val titleHits = ArrayList<CleanupHit>()
        val updatedTitleTracked = engine.applyToTracked(TrackedText.identity(context.spokenTitle), index, titleHits)
        val titleChanged = updatedTitleTracked.text != context.spokenTitle

        // Apply to every non-filtered paragraph while preserving exact origin arrays
        val updatedEntries = context.entries.map { entry ->
            if (entry.filteredOut || entry.spokenText.isBlank()) {
                entry
            } else {
                val pHits = ArrayList<CleanupHit>()
                val updated = engine.applyToTracked(entry.toTrackedText(), index, pHits)
                if (pHits.isEmpty()) {
                    entry
                } else {
                    entry.copy(
                        spokenText = updated.text,
                        modified = entry.modified || updated.text != entry.rawText,
                        hits = if (entry.hits.isEmpty()) pHits else entry.hits + pHits,
                        spokenCharRawStarts = updated.rawStarts,
                        spokenCharRawEnds = updated.rawEnds
                    )
                }
            }
        }

        return context.copy(
            spokenTitle = updatedTitleTracked.text,
            titleModified = context.titleModified || titleChanged,
            titleHits = if (titleHits.isEmpty()) context.titleHits else context.titleHits + titleHits,
            entries = updatedEntries
        )
    }
}
