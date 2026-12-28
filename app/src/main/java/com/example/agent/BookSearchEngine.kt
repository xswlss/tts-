package com.example.agent

import com.google.gson.Gson
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeout
import okhttp3.Call
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Callback
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import org.jsoup.Jsoup
import java.io.IOException
import java.net.URLEncoder
import java.nio.charset.Charset
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.resumeWithException

private const val DISCOVERED_BOOKS_KEY = "books"

/**
 * Exact offline decoder for Fanqie Novel web reader custom obfuscation font (`dc027189e0ba4cd.woff2`,
 * Private Use Area U+E3E8..U+E55B, 362 glyphs verified 1:1 against rendered CFF glyph outlines).
 */
object FanqieFontDecoder {
    private val DC02_MAP: Map<Int, Char> = mapOf(
        0xE3E8 to 'D', 0xE3E9 to '在', 0xE3EA to '主', 0xE3EB to '特', 0xE3EC to '家', 0xE3ED to '军', 0xE3EE to '然',
        0xE3EF to '表', 0xE3F0 to '场', 0xE3F1 to '4', 0xE3F2 to '要', 0xE3F3 to '只', 0xE3F4 to 'v', 0xE3F5 to '和',
        0xE3F7 to '6', 0xE3F8 to '别', 0xE3F9 to '还', 0xE3FA to 'g', 0xE3FB to '现', 0xE3FC to '儿', 0xE3FD to '岁',
        0xE400 to '此', 0xE401 to '象', 0xE402 to '月', 0xE403 to '3', 0xE404 to '出', 0xE405 to '战', 0xE406 to '工',
        0xE407 to '相', 0xE408 to 'o', 0xE409 to '男', 0xE40A to '直', 0xE40B to '失', 0xE40C to '世', 0xE40D to 'F',
        0xE40E to '都', 0xE40F to '平', 0xE410 to '文', 0xE411 to '什', 0xE412 to 'V', 0xE413 to 'O', 0xE414 to '将',
        0xE415 to '真', 0xE416 to 'T', 0xE417 to '那', 0xE418 to '当', 0xE41A to '会', 0xE41B to '立', 0xE41C to '些',
        0xE41D to 'u', 0xE41E to '是', 0xE41F to '十', 0xE420 to '张', 0xE421 to '学', 0xE422 to '气', 0xE423 to '大',
        0xE424 to '爱', 0xE425 to '两', 0xE426 to '命', 0xE427 to '全', 0xE428 to '后', 0xE429 to '东', 0xE42A to '性',
        0xE42B to '通', 0xE42C to '被', 0xE42D to '1', 0xE42E to '它', 0xE42F to '乐', 0xE430 to '接', 0xE431 to '而',
        0xE432 to '感', 0xE433 to '车', 0xE434 to '山', 0xE435 to '公', 0xE436 to '了', 0xE437 to '常', 0xE438 to '以',
        0xE439 to '何', 0xE43A to '可', 0xE43B to '话', 0xE43C to '先', 0xE43D to 'p', 0xE43E to 'i', 0xE43F to '叫',
        0xE440 to '轻', 0xE441 to 'M', 0xE442 to '士', 0xE443 to 'w', 0xE444 to '着', 0xE445 to '变', 0xE446 to '尔',
        0xE447 to '快', 0xE448 to 'l', 0xE449 to '个', 0xE44A to '说', 0xE44B to '少', 0xE44C to '色', 0xE44D to '里',
        0xE44E to '安', 0xE44F to '花', 0xE450 to '远', 0xE451 to '7', 0xE452 to '难', 0xE453 to '师', 0xE454 to '放',
        0xE455 to 't', 0xE456 to '报', 0xE457 to '认', 0xE458 to '面', 0xE459 to '道', 0xE45A to 'S', 0xE45C to '克',
        0xE45D to '地', 0xE45E to '度', 0xE45F to 'I', 0xE460 to '好', 0xE461 to '机', 0xE462 to 'U', 0xE463 to '民',
        0xE464 to '写', 0xE465 to '把', 0xE466 to '万', 0xE467 to '同', 0xE468 to '水', 0xE469 to '新', 0xE46A to '没',
        0xE46B to '书', 0xE46C to '电', 0xE46D to '吃', 0xE46E to '像', 0xE46F to '斯', 0xE470 to '5', 0xE471 to '为',
        0xE472 to 'y', 0xE473 to '白', 0xE474 to '几', 0xE475 to '日', 0xE476 to '教', 0xE477 to '看', 0xE478 to '但',
        0xE479 to '第', 0xE47A to '加', 0xE47B to '候', 0xE47C to '作', 0xE47D to '上', 0xE47E to '拉', 0xE47F to '住',
        0xE480 to '有', 0xE481 to '法', 0xE482 to 'r', 0xE483 to '事', 0xE484 to '应', 0xE485 to '位', 0xE486 to '利',
        0xE487 to '你', 0xE488 to '声', 0xE489 to '身', 0xE48A to '国', 0xE48B to '问', 0xE48C to '马', 0xE48D to '女',
        0xE48E to '他', 0xE48F to 'Y', 0xE490 to '比', 0xE491 to '父', 0xE492 to 'x', 0xE493 to 'A', 0xE494 to 'H',
        0xE495 to 'N', 0xE496 to 's', 0xE497 to 'X', 0xE498 to '边', 0xE499 to '美', 0xE49A to '对', 0xE49B to '所',
        0xE49C to '金', 0xE49D to '活', 0xE49E to '回', 0xE49F to '意', 0xE4A0 to '到', 0xE4A1 to 'z', 0xE4A2 to '从',
        0xE4A3 to 'j', 0xE4A4 to '知', 0xE4A5 to '又', 0xE4A6 to '内', 0xE4A7 to '因', 0xE4A8 to '点', 0xE4A9 to 'Q',
        0xE4AA to '三', 0xE4AB to '定', 0xE4AC to '8', 0xE4AD to 'R', 0xE4AE to 'b', 0xE4AF to '正', 0xE4B0 to '或',
        0xE4B1 to '夫', 0xE4B2 to '向', 0xE4B3 to '德', 0xE4B4 to '听', 0xE4B5 to '更', 0xE4B7 to '得', 0xE4B8 to '告',
        0xE4B9 to '并', 0xE4BA to '本', 0xE4BB to 'q', 0xE4BC to '过', 0xE4BD to '记', 0xE4BE to 'L', 0xE4BF to '让',
        0xE4C0 to '打', 0xE4C1 to 'f', 0xE4C2 to '人', 0xE4C3 to '就', 0xE4C4 to '者', 0xE4C5 to '去', 0xE4C6 to '原',
        0xE4C7 to '满', 0xE4C8 to '体', 0xE4C9 to '做', 0xE4CA to '经', 0xE4CB to 'K', 0xE4CC to '走', 0xE4CD to '如',
        0xE4CE to '孩', 0xE4CF to 'c', 0xE4D0 to 'G', 0xE4D1 to '给', 0xE4D2 to '使', 0xE4D3 to '物', 0xE4D5 to '最',
        0xE4D6 to '笑', 0xE4D7 to '部', 0xE4D9 to '员', 0xE4DA to '等', 0xE4DB to '受', 0xE4DC to 'k', 0xE4DD to '行',
        0xE4DE to '一', 0xE4DF to '条', 0xE4E0 to '果', 0xE4E1 to '动', 0xE4E2 to '光', 0xE4E3 to '门', 0xE4E4 to '头',
        0xE4E5 to '见', 0xE4E6 to '往', 0xE4E7 to '自', 0xE4E8 to '解', 0xE4E9 to '成', 0xE4EA to '处', 0xE4EB to '天',
        0xE4EC to '能', 0xE4ED to '于', 0xE4EE to '名', 0xE4EF to '其', 0xE4F0 to '发', 0xE4F1 to '总', 0xE4F2 to '母',
        0xE4F3 to '的', 0xE4F4 to '死', 0xE4F5 to '手', 0xE4F6 to '入', 0xE4F7 to '路', 0xE4F8 to '进', 0xE4F9 to '心',
        0xE4FA to '来', 0xE4FB to 'h', 0xE4FC to '时', 0xE4FD to '力', 0xE4FE to '多', 0xE4FF to '开', 0xE500 to '已',
        0xE501 to '许', 0xE502 to 'd', 0xE503 to '至', 0xE504 to '由', 0xE505 to '很', 0xE506 to '界', 0xE507 to 'n',
        0xE508 to '小', 0xE509 to '与', 0xE50A to 'Z', 0xE50B to '想', 0xE50C to '代', 0xE50D to '么', 0xE50E to '分',
        0xE50F to '生', 0xE510 to '口', 0xE511 to '再', 0xE512 to '妈', 0xE513 to '望', 0xE514 to '次', 0xE515 to '西',
        0xE516 to '风', 0xE517 to '种', 0xE518 to '带', 0xE519 to 'J', 0xE51B to '实', 0xE51C to '情', 0xE51D to '才',
        0xE51E to '这', 0xE520 to 'E', 0xE521 to '我', 0xE522 to '神', 0xE523 to '格', 0xE524 to '长', 0xE525 to '觉',
        0xE526 to '间', 0xE527 to '年', 0xE528 to '眼', 0xE529 to '无', 0xE52A to '不', 0xE52B to '亲', 0xE52C to '关',
        0xE52D to '结', 0xE52E to '0', 0xE52F to '友', 0xE530 to '信', 0xE531 to '下', 0xE532 to '却', 0xE533 to '重',
        0xE534 to '己', 0xE535 to '老', 0xE536 to '2', 0xE537 to '音', 0xE538 to '字', 0xE539 to 'm', 0xE53A to '呢',
        0xE53B to '明', 0xE53C to '之', 0xE53D to '前', 0xE53E to '高', 0xE53F to 'P', 0xE540 to 'B', 0xE541 to '目',
        0xE542 to '太', 0xE543 to 'e', 0xE544 to '9', 0xE545 to '起', 0xE546 to '棱', 0xE547 to '她', 0xE548 to '也',
        0xE549 to 'W', 0xE54A to '用', 0xE54B to '方', 0xE54C to '子', 0xE54D to '英', 0xE54E to '每', 0xE54F to '理',
        0xE550 to '便', 0xE551 to '四', 0xE552 to '数', 0xE553 to '期', 0xE554 to '中', 0xE555 to 'C', 0xE556 to '外',
        0xE557 to '样', 0xE558 to 'a', 0xE559 to '海', 0xE55A to '们', 0xE55B to '任'
    )

    fun decode(raw: String): String {
        if (raw.isEmpty()) return raw
        val sb = StringBuilder(raw.length)
        for (ch in raw) {
            val mapped = DC02_MAP[ch.code]
            sb.append(mapped ?: ch)
        }
        return sb.toString()
    }

    fun countRemainingPua(text: String): Int =
        text.count { it.code in 0xE000..0xF8FF }
}

data class SourceSearchDiagnostic(
    val source: String,
    val status: String, // "ok" | "empty" | "timeout" | "error" | "unsupported" | "blocked" | "skipped"
    val count: Int,
    val elapsedMs: Long,
    val error: String = ""
) {
    fun toMap(): Map<String, Any> = linkedMapOf(
        "source" to source,
        "status" to status,
        "count" to count,
        "elapsedMs" to elapsedMs,
        "error" to error
    )
}

data class TagAlignmentResult(
    val matchedQueryTags: List<String>,
    val unverifiedQueryTags: List<String>,
    val matchScore: Int
)

data class DiscoveredBookItem(
    val title: String,
    val author: String,
    val platform: String,
    val mediaType: String, // "novel" | "comic" | "ebook"
    val tags: List<String>,
    val status: String = "",
    val wordCountText: String = "",
    val rating: String = "",
    val summary: String = "",
    val url: String = "",
    val fanqieBookId: String = "",
    val coverUrl: String = "",
    val crawlHint: String = "",
    val matchedQueryTags: List<String> = emptyList(),
    val unverifiedQueryTags: List<String> = emptyList(),
    val matchScore: Int = 0,
    val edition: String = "",
    val language: String = "",
    val translator: String = "",
    val volume: String = "",
    val lastChapter: String = "",
    val sourceUrl: String = "",
    val sourceReliability: Int = 0,
    val imported: Boolean = false,
    val alternateSources: List<BookSourceOption> = emptyList()
) {
    fun toSourceOption() = BookSourceOption(
        platform = platform,
        url = url,
        sourceUrl = sourceUrl,
        edition = edition,
        status = status,
        lastChapter = lastChapter,
        fanqieBookId = fanqieBookId,
        crawlHint = crawlHint,
        imported = imported
    )
}

data class BookUiSearchResponse(
    val query: String,
    val items: List<DiscoveredBookItem>,
    val diagnostics: List<SourceSearchDiagnostic>,
    val errorMessage: String? = null
)

data class FanqieChapterMeta(
    val index: Int,
    val itemId: String,
    val title: String,
    val url: String
)

data class FanqieBookDetail(
    val bookId: String,
    val title: String,
    val author: String,
    val status: String,
    val wordCountText: String,
    val tags: List<String>,
    val description: String,
    val pageUrl: String,
    val chapters: List<FanqieChapterMeta>
)

data class FanqieChapterText(
    val itemId: String,
    val title: String,
    val text: String,
    val wordCount: Int,
    val isTruncatedPreview: Boolean,
    val remainingPuaCount: Int
)

/**
 * Coordinates public book metadata lookup and separate structured tag discovery.
 * The Android screen and Agent share this engine and the same optional imported provider.
 */
class BookSearchEngine(
    private val client: OkHttpClient,
    private val gson: Gson,
    private val importedProvider: BookSearchProvider? = null
) {
    private val desktopUa =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/132.0.0.0 Safari/537.36"
    private val jsonMediaType = "application/json; charset=utf-8".toMediaType()

    private data class CachedEntry<T>(
        val value: T,
        val expiresAtMs: Long
    )

    private val fanqieCategoryCache = ConcurrentHashMap<String, Int>()
    private val fanqieDetailCache = ConcurrentHashMap<String, CachedEntry<FanqieBookDetail>>()
    private val tagSearchCache = ConcurrentHashMap<String, CachedEntry<BookProviderResult>>()
    @Volatile
    private var fanqieCategoriesLoaded = false

    // High-frequency Chinese tag synonyms -> canonical tags used across Fanqie / JJWXC / Bangumi / MangaDex
    private val tagSynonyms: Map<String, List<String>> = mapOf(
        "纯爱" to listOf("纯爱", "双男主", "耽美", "BL"),
        "耽美" to listOf("纯爱", "双男主", "耽美", "BL"),
        "bl" to listOf("纯爱", "双男主", "耽美", "BL"),
        "双男主" to listOf("双男主", "纯爱", "耽美"),
        "百合" to listOf("双女主", "百合", "GL"),
        "gl" to listOf("双女主", "百合", "GL"),
        "双女主" to listOf("双女主", "百合", "GL"),
        "无cp" to listOf("无CP", "无女主"),
        "甜文" to listOf("甜宠", "青春甜宠", "互宠"),
        "甜宠" to listOf("甜宠", "青春甜宠", "互宠"),
        "悬疑" to listOf("悬疑", "悬疑脑洞", "悬疑灵异", "推理", "女频悬疑"),
        "无限流" to listOf("无限流", "惊悚游戏", "规则怪谈", "副本"),
        "克苏鲁" to listOf("克苏鲁", "悬疑灵异", "规则怪谈"),
        "赛博朋克" to listOf("赛博朋克", "科幻末世", "黑科技"),
        "快穿" to listOf("快穿", "穿书", "系统"),
        "穿书" to listOf("穿书", "快穿", "重生"),
        "古言" to listOf("古代言情", "古言脑洞", "古风世情", "宫斗宅斗"),
        "现言" to listOf("现代言情", "现言脑洞", "豪门总裁", "职场婚恋"),
        "玄幻" to listOf("东方玄幻", "传统玄幻", "玄幻脑洞", "东方仙侠"),
        "仙侠" to listOf("东方仙侠", "奇幻仙侠", "剑修"),
        "科幻" to listOf("科幻末世", "星际", "黑科技"),
        "末世" to listOf("科幻末世", "末世", "末日求生", "天灾"),
        "灵异" to listOf("悬疑灵异", "灵异", "捉鬼", "规则怪谈"),
        "同人" to listOf("同人", "动漫衍生", "男频衍生", "女频衍生", "综漫"),
        "轻小说" to listOf("轻小说", "二次元", "动漫衍生"),
        "种田" to listOf("种田", "都市种田", "年代", "发家致富"),
        "强强" to listOf("强强", "双洁", "1v1", "互宠"),
        "虐文" to listOf("虐文", "虐恋情深", "追妻火葬场", "破镜重圆")
    )

    // MangaDex official tag UUIDs (verified live against api.mangadex.org/manga/tag)
    private val mangaDexTagIds: Map<String, String> = mapOf(
        "纯爱" to "5920b825-4181-4a17-beeb-9918b0ff7a30", // Boys' Love
        "耽美" to "5920b825-4181-4a17-beeb-9918b0ff7a30",
        "双男主" to "5920b825-4181-4a17-beeb-9918b0ff7a30",
        "bl" to "5920b825-4181-4a17-beeb-9918b0ff7a30",
        "百合" to "a3c67850-4684-404e-9b7f-c69850ee5da6", // Girls' Love
        "双女主" to "a3c67850-4684-404e-9b7f-c69850ee5da6",
        "gl" to "a3c67850-4684-404e-9b7f-c69850ee5da6",
        "恋爱" to "423e2eae-a7a2-4a8b-ac03-a8351462d71d", // Romance
        "言情" to "423e2eae-a7a2-4a8b-ac03-a8351462d71d",
        "甜宠" to "423e2eae-a7a2-4a8b-ac03-a8351462d71d",
        "热血" to "391b0423-d847-456f-aff0-8b0cfc03066b", // Action
        "战斗" to "391b0423-d847-456f-aff0-8b0cfc03066b",
        "奇幻" to "cdc58593-87dd-415e-bbc0-2ec27bf404cc", // Fantasy
        "玄幻" to "cdc58593-87dd-415e-bbc0-2ec27bf404cc",
        "异世界" to "ace04997-f6bd-436e-b261-779182193d3d", // Isekai
        "穿越" to "ace04997-f6bd-436e-b261-779182193d3d",
        "悬疑" to "ee968100-4191-4968-93d3-f82d72be7e46", // Mystery
        "推理" to "ee968100-4191-4968-93d3-f82d72be7e46",
        "恐怖" to "cdad7e68-1419-41dd-bdce-27753074a640", // Horror
        "惊悚" to "cdad7e68-1419-41dd-bdce-27753074a640",
        "搞笑" to "4d32cc48-9f00-4cca-9b5a-a839f0764984", // Comedy
        "日常" to "e5301a23-ebd9-49dd-a0cb-2add944c7fe9", // Slice of Life
        "科幻" to "256c8bd9-4904-4360-bf4f-508a76d67183", // Sci-Fi
        "武侠" to "acc803a4-c95a-4c22-86fc-eb6b582d82a2", // Wuxia
        "剧情" to "b9af3a63-f058-46de-a9a0-e0c13906197a"  // Drama
    )

    // Fallback core Fanqie category IDs if live category_list API is transiently unreachable
    private val defaultFanqieCategories: Map<String, Int> = mapOf(
        "纯爱" to 1012, "双男主" to 275, "双女主" to 704, "无CP" to 392, "甜宠" to 96,
        "青春甜宠" to 749, "现代言情" to 3, "现言脑洞" to 267, "古代言情" to 5, "古言脑洞" to 253,
        "古风世情" to 1139, "宫斗宅斗" to 246, "豪门总裁" to 748, "快穿" to 24, "穿书" to 382,
        "重生" to 36, "穿越" to 37, "系统" to 19, "无限流" to 70, "规则怪谈" to 851,
        "惊悚游戏" to 537, "克苏鲁" to 705, "悬疑" to 10, "悬疑脑洞" to 539, "悬疑灵异" to 751,
        "女频悬疑" to 747, "科幻末世" to 8, "赛博朋克" to 873, "传统玄幻" to 258, "玄幻脑洞" to 257,
        "东方仙侠" to 1140, "西方奇幻" to 1141, "都市日常" to 261, "都市脑洞" to 262, "都市高武" to 1014,
        "历史古代" to 273, "历史脑洞" to 272, "种田" to 23, "年代" to 79, "动漫衍生" to 718,
        "男频衍生" to 1016, "女频衍生" to 1015, "同人" to 538, "强强" to 478, "HE" to 484,
        "1v1" to 834, "双洁" to 702, "虐文" to 95, "追妻火葬场" to 616, "破镜重圆" to 475,
        "病娇" to 380, "相互救赎" to 860, "搞笑轻松" to 778, "第四天灾" to 855, "剑修" to 868
    )

    // ==================== 1. Structured Tag Discovery Across Platforms ====================
    fun evaluateTagAlignment(
        queryTags: List<String>,
        rawTags: List<String>,
        summary: String = "",
        title: String = ""
    ): TagAlignmentResult {
        val cleanQuery = queryTags.map { it.trim() }.filter { it.isNotBlank() }.distinct()
        if (cleanQuery.isEmpty()) {
            return TagAlignmentResult(emptyList(), emptyList(), 0)
        }
        val normalizedRawTags = rawTags.map { it.trim().lowercase(Locale.US) }.filter { it.isNotBlank() }
        val contextText = "${title.lowercase(Locale.US)} ${summary.lowercase(Locale.US)}"

        val matched = mutableListOf<String>()
        val unverified = mutableListOf<String>()
        for (q in cleanQuery) {
            val qLower = q.lowercase(Locale.US)
            val candidates = buildList {
                add(qLower)
                tagSynonyms[qLower]?.forEach { add(it.lowercase(Locale.US)) }
            }.distinct()

            val hitRawTag = candidates.any { cand ->
                normalizedRawTags.any { rt -> rt == cand || rt.contains(cand) || (cand.length >= 2 && cand.contains(rt)) }
            }
            val hitContext = if (!hitRawTag && contextText.isNotBlank()) {
                candidates.any { cand -> cand.length >= 2 && contextText.contains(cand) }
            } else {
                false
            }
            if (hitRawTag || hitContext) {
                matched.add(q)
            } else {
                unverified.add(q)
            }
        }
        val score = ((matched.size * 100) / cleanQuery.size).coerceIn(0, 100)
        return TagAlignmentResult(
            matchedQueryTags = matched,
            unverifiedQueryTags = unverified,
            matchScore = score
        )
    }

    fun matchesExcludedTags(item: DiscoveredBookItem, excludeTags: List<String>): Boolean {
        if (excludeTags.isEmpty()) return false
        val combined = "${item.title} ${item.tags.joinToString(" ")} ${item.summary}".lowercase(Locale.US)
        return excludeTags.any { ex ->
            val clean = ex.trim().lowercase(Locale.US)
            clean.isNotEmpty() && combined.contains(clean)
        }
    }

    fun dedupeDiscoveredBooks(items: List<DiscoveredBookItem>, limit: Int): List<DiscoveredBookItem> =
        aggregateBookResults(items, BookSearchRequest("", BookSearchMode.TAGS, limit = limit))

    // Keep cancellation connected to the OkHttp call until the body has been consumed.
    private suspend fun <T> executeCancellable(req: Request, read: (Response) -> T): T =
        suspendCancellableCoroutine { cont ->
            val call = client.newCall(req)
            cont.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    if (!cont.isCancelled) {
                        cont.resumeWithException(e)
                    }
                }

                override fun onResponse(call: Call, response: Response) {
                    if (cont.isCancelled) {
                        response.close()
                    } else {
                        cont.resumeWith(runCatching { response.use(read) })
                    }
                }
            })
        }

    fun discoverByTags(
        tags: List<String>,
        mediaType: String = "all", // "all" | "novel" | "comic" | "ebook"
        status: String = "all",    // "all" | "finished" | "ongoing"
        sort: String = "hot",      // "hot" | "rating" | "new"
        page: Int = 1,
        limit: Int = 15,
        excludeTags: List<String> = emptyList(),
        sourceTimeoutMs: Long = 10_000L,
        maxFanqieDetailConcurrency: Int = 4,
        useCache: Boolean = true,
        onStatus: (String) -> Unit = {}
    ): Map<String, Any> = runBlocking(Dispatchers.IO) {
        discoverByTagsAsync(
            tags = tags,
            mediaType = mediaType,
            status = status,
            sort = sort,
            page = page,
            limit = limit,
            excludeTags = excludeTags,
            sourceTimeoutMs = sourceTimeoutMs,
            maxFanqieDetailConcurrency = maxFanqieDetailConcurrency,
            useCache = useCache,
            onStatus = onStatus
        )
    }

    // Preserve the old tag-first signature for callers not yet selecting a mode.
    suspend fun searchBooksForUi(
        query: String,
        limit: Int = 20,
        onStatus: (String) -> Unit = {}
    ): BookUiSearchResponse = searchBooksForUi(query, BookSearchMode.TAGS, limit = limit, onStatus = onStatus)

    suspend fun searchBooksForUi(
        query: String,
        mode: BookSearchMode,
        author: String = "",
        limit: Int = 20,
        onPartial: ((BookUiSearchResponse) -> Unit)? = null,
        onStatus: (String) -> Unit = {}
    ): BookUiSearchResponse {
        val request = BookSearchRequest(
            query = query.trim(), mode = mode, author = author.trim(),
            tags = if (mode == BookSearchMode.TAGS) splitBookSearchTags(query) else emptyList(),
            mediaType = if (mode == BookSearchMode.TAGS) "novel" else "all",
            limit = limit.coerceIn(1, 50)
        )
        if (request.query.isBlank() && request.author.isBlank() ||
            mode == BookSearchMode.TAGS && request.tags.isEmpty()) {
            return BookUiSearchResponse("", emptyList(), emptyList())
        }
        return try {
            val result = searchCatalog(
                request, onStatus,
                onPartial?.let { emit -> { partial ->
                    emit(BookUiSearchResponse(request.query, partial.items, partial.diagnostics))
                } }
            )
            BookUiSearchResponse(request.query, result.items, result.diagnostics, searchError(result))
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Exception) {
            BookUiSearchResponse(request.query, emptyList(), emptyList(), "搜索失败，请重试")
        }
    }

    suspend fun searchCatalog(
        request: BookSearchRequest,
        onStatus: (String) -> Unit = {},
        onPartial: ((BookProviderResult) -> Unit)? = null
    ): BookProviderResult {
        if (request.mode == BookSearchMode.TAGS) return discoverByTagsResult(request, onStatus = onStatus, onPartial = onPartial)
        if (request.query.isBlank() && request.author.isBlank()) return BookProviderResult()
        val tasks = mutableListOf(
            providerTask("Open Library 书目") { BookProviderResult(searchOpenLibrary(it)) },
            providerTask("Project Gutenberg 书目") {
                BookProviderResult(searchGutendex(it.keyword, it.limit.coerceIn(1, 20)))
            }
        )
        if (request.mode == BookSearchMode.TITLE && request.query.isNotBlank() && request.mediaType != "ebook") {
            tasks.add(providerTask("Bangumi 书名检索") {
                BookProviderResult(searchBangumiByTitle(it))
            })
        }
        importedProvider?.let { tasks.add(BookProviderTask("自定义书源", it)) }
        onStatus("正在按${if (request.mode == BookSearchMode.AUTHOR) "作者" else "书名"}检索书目与已导入书源...")
        fun group(result: BookProviderResult) = result.copy(items = aggregateBookResults(result.items, request))
        val result = collectBookProviders(
            request, tasks, timeoutMs = 13_000,
            onPartial = onPartial?.let { emit -> { emit(group(it)) } }
        )
        return group(result)
    }

    private fun providerTask(
        label: String,
        search: suspend (BookSearchRequest) -> BookProviderResult
    ) = BookProviderTask(label, BookSearchProvider { search(it) })

    internal fun searchError(result: BookProviderResult): String? =
        if (result.items.isEmpty() && result.diagnostics.isNotEmpty() &&
            result.diagnostics.none { it.status == "ok" || it.status == "empty" }) {
            "各书源暂不可用或请求超时，请重试"
        } else null

    suspend fun discoverByTagsAsync(
        tags: List<String>,
        mediaType: String = "all", // "all" | "novel" | "comic" | "ebook"
        status: String = "all",    // "all" | "finished" | "ongoing"
        sort: String = "hot",      // "hot" | "rating" | "new"
        page: Int = 1,
        limit: Int = 15,
        excludeTags: List<String> = emptyList(),
        sourceTimeoutMs: Long = 10_000L,
        maxFanqieDetailConcurrency: Int = 4,
        useCache: Boolean = true,
        onStatus: (String) -> Unit = {}
    ): Map<String, Any> {
        val request = BookSearchRequest(
            query = tags.joinToString(" "), mode = BookSearchMode.TAGS, tags = tags,
            mediaType = mediaType, status = status, sort = sort, page = page,
            limit = limit.coerceIn(1, 50), excludeTags = excludeTags
        )
        val result = discoverByTagsResult(request, sourceTimeoutMs, maxFanqieDetailConcurrency, useCache, onStatus)
        val error = searchError(result)
        return linkedMapOf<String, Any>(
            "ok" to (error == null),
            "queryTags" to tags.map(String::trim).filter(String::isNotEmpty),
            "excludeTags" to excludeTags.map(String::trim).filter(String::isNotEmpty),
            "mediaType" to mediaType,
            "statusFilter" to status,
            "matchedPlatformTags" to result.matchedPlatformTags,
            "sourceStats" to result.diagnostics.filter { it.count > 0 }.associate { it.source to it.count },
            "sourceDiagnostics" to result.diagnostics.map { it.toMap() },
            "count" to result.items.size,
            DISCOVERED_BOOKS_KEY to result.items.map { it.toMap() },
            "nextStepHint" to "rawTags/tags 仅包含书源原始标签；alternateSources 保留同一本书的不同来源。"
        ).apply {
            if (error != null) put("error", error)
        }
    }

    private suspend fun discoverByTagsResult(
        request: BookSearchRequest,
        sourceTimeoutMs: Long = 13_000L,
        maxFanqieDetailConcurrency: Int = 4,
        useCache: Boolean = true,
        onStatus: (String) -> Unit = {},
        onPartial: ((BookProviderResult) -> Unit)? = null
    ): BookProviderResult {
        val tags = request.tags.map(String::trim).filter(String::isNotEmpty).distinct()
        require(tags.isNotEmpty()) { "请至少提供一个标签，例如 ['纯爱']" }
        val mediaType = request.mediaType
        val cacheEnabled = useCache && importedProvider == null
        val key = request.toString()
        if (cacheEnabled) {
            tagSearchCache[key]?.let { entry ->
                if (entry.expiresAtMs > System.currentTimeMillis()) return entry.value
                tagSearchCache.remove(key)
            }
        }
        val wantNovel = mediaType == "all" || mediaType == "novel"
        val wantComic = mediaType == "all" || mediaType == "comic"
        val tasks = mutableListOf<BookProviderTask>()
        if (wantNovel) {
            tasks.add(providerTask("番茄官方标签库") {
                val (books, matched) = discoverFanqieByTags(
                    tags, request.status, request.sort, request.page,
                    (request.limit / 2).coerceIn(5, 10), maxFanqieDetailConcurrency
                )
                if (matched.isEmpty()) {
                    BookProviderResult(diagnostics = listOf(
                        SourceSearchDiagnostic("番茄官方标签库", "skipped", 0, 0, "当前标签没有对应分类")
                    ))
                } else BookProviderResult(items = books, matchedPlatformTags = matched)
            })
            tasks.add(providerTask("晋江官方书库") {
                val (books, matched) = discoverJjwxcByTags(
                    tags, request.status, request.page, (request.limit / 2).coerceIn(4, 10)
                )
                if (matched.isBlank()) {
                    BookProviderResult(diagnostics = listOf(
                        SourceSearchDiagnostic("晋江官方书库", "skipped", 0, 0, "当前标签没有对应分类")
                    ))
                } else BookProviderResult(items = books, matchedPlatformTags = listOf(matched))
            })
        }
        if (wantNovel || wantComic) {
            tasks.add(providerTask("Bangumi真实标签库") {
                BookProviderResult(discoverBangumiByTags(tags, mediaType, request.sort, request.page, 8))
            })
        }
        if (wantComic) {
            tasks.add(providerTask("MangaDex漫画库") {
                BookProviderResult(discoverMangaDexByTags(tags, request.page, minOf(request.limit, 20)))
            })
        }
        if (mediaType == "ebook" || tags.any { it.contains("经典") || it.contains("公版") || it.contains("名著") }) {
            tasks.add(providerTask("Gutendex电子书库") { BookProviderResult(searchGutendex(tags.first(), 6)) })
        }
        if (wantNovel) importedProvider?.let { tasks.add(BookProviderTask("自定义书源", it)) }
        onStatus("正在并发检索 ${tasks.size} 个书源（${tags.joinToString("+")}）...")
        fun group(result: BookProviderResult): BookProviderResult {
            val parsed = result.items.asSequence()
                .filterNot { matchesExcludedTags(it, request.excludeTags) }
                .map { item ->
                    val match = evaluateTagAlignment(tags, item.tags, item.summary, item.title)
                    item.copy(
                        matchedQueryTags = match.matchedQueryTags,
                        unverifiedQueryTags = match.unverifiedQueryTags,
                        matchScore = match.matchScore
                    )
                }.toList()
            return result.copy(items = aggregateBookResults(parsed, request))
        }
        val grouped = group(collectBookProviders(
            request.copy(tags = tags), tasks, sourceTimeoutMs,
            onPartial = onPartial?.let { emit -> { emit(group(it)) } }
        ))
        if (cacheEnabled && grouped.diagnostics.any { it.status == "ok" || it.status == "empty" } &&
            grouped.diagnostics.all { it.status == "ok" || it.status == "empty" || it.status == "skipped" }) {
            if (tagSearchCache.size > 100) tagSearchCache.clear()
            tagSearchCache[key] = CachedEntry(grouped, System.currentTimeMillis() + 5 * 60 * 1000L)
        }
        return grouped
    }

    private suspend fun searchOpenLibrary(request: BookSearchRequest): List<DiscoveredBookItem> {
        val url = "https://openlibrary.org/search.json".toHttpUrl().newBuilder()
            .addQueryParameter("limit", request.limit.coerceIn(1, 20).toString())
            .addQueryParameter("page", request.page.coerceIn(1, 100).toString())
            .addQueryParameter("fields", "key,title,author_name,cover_i")
            .apply {
                if (request.mode == BookSearchMode.TITLE && request.query.isNotBlank()) addQueryParameter("title", request.query)
                if (request.effectiveAuthor.isNotBlank()) addQueryParameter("author", request.effectiveAuthor)
            }.build()
        return executeCancellable(Request.Builder().url(url).header("User-Agent", "TTSBookSearch/1.0 (https://github.com/xswlss/tts-)").build()) { response ->
            if (!response.isSuccessful) error("Open Library HTTP ${response.code}")
            val root = JsonParser.parseString(response.body?.string().orEmpty()).asJsonObject
            (root.getAsJsonArray("docs") ?: error("Open Library response missing results")).mapNotNull { element ->
                val obj = element.takeIf { it.isJsonObject }?.asJsonObject ?: return@mapNotNull null
                val title = obj.get("title")?.takeIf { it.isJsonPrimitive }?.asString.orEmpty()
                val key = obj.get("key")?.takeIf { it.isJsonPrimitive }?.asString.orEmpty()
                if (title.isBlank() || !Regex("/works/OL[0-9]+W").matches(key)) return@mapNotNull null
                val authors = obj.getAsJsonArray("author_name")?.mapNotNull { it.takeIf { it.isJsonPrimitive }?.asString }.orEmpty()
                val coverId = obj.get("cover_i")?.takeIf { it.isJsonPrimitive }?.asString?.toLongOrNull()
                DiscoveredBookItem(
                    title = title, author = authors.joinToString("、"), platform = "Open Library",
                    mediaType = "ebook", tags = emptyList(), url = "https://openlibrary.org$key",
                    coverUrl = coverId?.let { "https://covers.openlibrary.org/b/id/$it-M.jpg" }.orEmpty(),
                    status = "公开书目", sourceReliability = 2
                )
            }
        }
    }

    private suspend fun searchBangumiByTitle(request: BookSearchRequest): List<DiscoveredBookItem> =
        discoverBangumiByTags(emptyList(), request.mediaType, request.sort, request.page, request.limit.coerceIn(1, 15), request.query)

    // ==================== 2. Fanqie Tag Library + Plaintext Detail + Direct Chapter Reader ====================
    private suspend fun ensureFanqieCategories() {
        if (fanqieCategoriesLoaded) return
        fanqieCategoryCache.putAll(defaultFanqieCategories)
        runCatching {
            val req = Request.Builder()
                .url("https://fanqienovel.com/api/author/book/category_list/v0/")
                .header("User-Agent", desktopUa)
                .get()
                .build()
            executeCancellable<Unit>(req) { resp ->
                if (resp.isSuccessful) {
                    val root = JsonParser.parseString(resp.body?.string().orEmpty()).asJsonObject
                    val arr = root.getAsJsonArray("data") ?: return@executeCancellable
                    for (el in arr) {
                        val o = el.asJsonObject
                        val id = o.get("category_id")?.asInt ?: continue
                        val name = o.get("name")?.asString?.trim().orEmpty()
                        if (name.isNotBlank()) {
                            fanqieCategoryCache[name] = id
                            fanqieCategoryCache[name.lowercase()] = id
                        }
                    }
                    fanqieCategoriesLoaded = true
                }
            }
        }.onFailure { if (it is CancellationException) throw it }
    }

    suspend fun resolveFanqieCategoryIds(tags: List<String>): List<Pair<String, Int>> {
        ensureFanqieCategories()
        val matched = mutableListOf<Pair<String, Int>>()
        val seenIds = mutableSetOf<Int>()

        for (rawTag in tags) {
            val lower = rawTag.trim().lowercase()
            val expanded = buildList {
                add(rawTag.trim())
                tagSynonyms[lower]?.let { addAll(it) }
            }
            // Exact match first
            for (cand in expanded) {
                val id = fanqieCategoryCache[cand] ?: fanqieCategoryCache[cand.lowercase()]
                if (id != null && seenIds.add(id)) {
                    matched.add(cand to id)
                }
            }
            // Substring fallback (e.g. "怪谈" -> "规则怪谈")
            if (matched.isEmpty()) {
                for ((name, id) in fanqieCategoryCache) {
                    if (name.contains(rawTag.trim(), ignoreCase = true) && seenIds.add(id)) {
                        matched.add(name to id)
                        if (matched.size >= 2) break
                    }
                }
            }
        }
        return matched.take(2)
    }

    private suspend fun discoverFanqieByTags(
        tags: List<String>,
        status: String,
        sort: String,
        page: Int,
        limit: Int,
        maxDetailConcurrency: Int = 4
    ): Pair<List<DiscoveredBookItem>, List<String>> {
        val catPairs = resolveFanqieCategoryIds(tags)
        if (catPairs.isEmpty()) return emptyList<DiscoveredBookItem>() to emptyList()

        val creationStatus = when (status.lowercase()) {
            "finished", "completed", "完结" -> 0
            "ongoing", "serial", "连载" -> 1
            else -> -1
        }
        val sortCode = when (sort.lowercase()) {
            "new", "latest" -> 1
            "words" -> 2
            else -> 0 // hottest
        }
        val pageIdx = (page - 1).coerceAtLeast(0)
        val bookIds = linkedSetOf<String>()
        val matchedNames = mutableListOf<String>()
        var listError: Throwable? = null

        for ((catName, catId) in catPairs) {
            matchedNames.add("番茄:$catName(#$catId)")
            val url = "https://fanqienovel.com/api/author/library/book_list/v0/" +
                "?page_count=${limit.coerceAtLeast(6)}&page_index=$pageIdx&gender=-1" +
                "&category_id=$catId&creation_status=$creationStatus&word_count=-1&book_type=-1&sort=$sortCode"
            val req = Request.Builder()
                .url(url)
                .header("User-Agent", desktopUa)
                .get()
                .build()
            try {
                executeCancellable<Unit>(req) { resp ->
                    if (!resp.isSuccessful) error("番茄书库请求失败 HTTP ${resp.code}")
                    val root = JsonParser.parseString(resp.body?.string().orEmpty()).asJsonObject
                    val arr = root.getAsJsonObject("data")?.getAsJsonArray("book_list") ?: error("Fanqie response missing results")
                    for (el in arr) {
                        val id = el.asJsonObject.get("book_id")?.asString?.trim().orEmpty()
                        if (id.isNotBlank()) bookIds.add(id)
                    }
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                listError = t
            }
            if (bookIds.size >= limit) break
        }

        if (bookIds.isEmpty() && listError != null) {
            throw listError!!
        }

        // Hydrate plaintext metadata concurrently with bounded concurrency
        val targets = bookIds.take(limit)
        if (targets.isEmpty()) return emptyList<DiscoveredBookItem>() to matchedNames

        var lastError: Throwable? = null
        val semaphore = Semaphore(maxDetailConcurrency.coerceAtLeast(1))
        val out = coroutineScope {
            targets.map { bid ->
                async(Dispatchers.IO) {
                    semaphore.withPermit {
                        try {
                            val detail = withTimeout(6_000L) { fetchFanqieBookDetail(bid) }
                            DiscoveredBookItem(
                                title = detail.title,
                                author = detail.author,
                                platform = "番茄小说",
                                mediaType = "novel",
                                tags = detail.tags.distinct().take(6),
                                status = detail.status,
                                wordCountText = detail.wordCountText.ifBlank { "${detail.chapters.size}章" },
                                summary = detail.description.take(160),
                                url = detail.pageUrl,
                                fanqieBookId = detail.bookId,
                                crawlHint = "支持直接调用 crawl_fanqie_novel(book_id='${detail.bookId}') 抓取明文正文（遇后段截断自动换源补全）"
                            )
                        } catch (ce: CancellationException) {
                            if (ce is TimeoutCancellationException) {
                                lastError = ce
                                null
                            } else {
                                throw ce
                            }
                        } catch (t: Throwable) {
                            lastError = t
                            null
                        }
                    }
                }
            }.awaitAll().filterNotNull()
        }
        if (out.isEmpty() && lastError != null) {
            throw lastError!!
        }
        return out to matchedNames
    }

    /**
     * Parses Fanqie `/page/<bookId>` for 100% plaintext title, author, tags, description & full chapter itemId catalog.
     */
    suspend fun fetchFanqieBookDetail(bookId: String): FanqieBookDetail {
        val cleanId = extractFanqieBookId(bookId)
        require(cleanId.isNotBlank()) { "无效的番茄 bookId：$bookId" }
        val now = System.currentTimeMillis()
        fanqieDetailCache[cleanId]?.let { cached ->
            if (cached.expiresAtMs > now) return cached.value
            fanqieDetailCache.remove(cleanId)
        }
        val pageUrl = "https://fanqienovel.com/page/$cleanId"
        val req = Request.Builder()
            .url(pageUrl)
            .header("User-Agent", desktopUa)
            .header("Accept-Language", "zh-CN,zh;q=0.9")
            .get()
            .build()

        val html = executeCancellable(req) { resp ->
            if (!resp.isSuccessful) error("番茄书籍页访问失败 HTTP ${resp.code}")
            resp.body?.string().orEmpty()
        }

        val doc = Jsoup.parse(html, pageUrl)
        val title = doc.selectFirst("h1, .info-name h1")?.text()?.trim()
            ?.takeIf { it.isNotBlank() }
            ?: NovelSiteRules.cleanBookTitle(doc.title())
        val author = doc.selectFirst(".author-name-text, .info-author .author-name")?.text()?.trim()
            ?.ifBlank { "佚名" } ?: "佚名"

        val labelEls = doc.select(".info-label span, .info-label-yellow, .info-label-grey")
            .map { it.text().trim() }
            .filter { it.length in 1..16 }
            .distinct()

        val status = labelEls.firstOrNull { it.contains("完结") || it.contains("连载") }.orEmpty()
        val tags = labelEls.filterNot { it == status }

        val wordNum = doc.selectFirst(".info-count-word .detail")?.text()?.trim().orEmpty()
        val wordUnit = doc.selectFirst(".info-count-word .text")?.text()?.trim().orEmpty()
        val wordCountText = if (wordNum.isNotBlank()) "$wordNum$wordUnit" else ""

        val desc = doc.selectFirst(".page-abstract-content p, .page-abstract-content")?.text()?.trim().orEmpty()

        val chapters = mutableListOf<FanqieChapterMeta>()
        val seenIds = mutableSetOf<String>()
        val chapterAnchors = doc.select(".chapter-item a[href*='/reader/'], .page-directory-content a[href*='/reader/']")
            .ifEmpty { doc.select("a[href*='/reader/']") }
        for (a in chapterAnchors) {
            val href = a.attr("href").trim()
            val itemId = Regex("/reader/(\\d{10,25})").find(href)?.groupValues?.getOrNull(1) ?: continue
            val chTitle = a.text().trim()
            if (chTitle.isBlank()) continue
            if (seenIds.add(itemId)) {
                chapters.add(
                    FanqieChapterMeta(
                        index = chapters.size,
                        itemId = itemId,
                        title = chTitle,
                        url = "https://fanqienovel.com/reader/$itemId"
                    )
                )
            }
        }

        val detail = FanqieBookDetail(
            bookId = cleanId,
            title = title,
            author = author,
            status = status,
            wordCountText = wordCountText,
            tags = tags,
            description = desc,
            pageUrl = pageUrl,
            chapters = chapters
        )
        fanqieDetailCache[cleanId] = CachedEntry(detail, System.currentTimeMillis() + 10 * 60 * 1000L)
        return detail
    }

    /**
     * Fetches a Fanqie chapter page (`/reader/<itemId>`) and decodes its `dc027189e0ba4cd` custom font
     * into 100% readable plaintext Chinese.
     */
    fun fetchFanqieChapterPlaintext(itemId: String, titleHint: String = ""): FanqieChapterText {
        val cleanItem = itemId.filter { it.isDigit() }
        require(cleanItem.isNotBlank()) { "无效番茄章节 itemId：$itemId" }
        val url = "https://fanqienovel.com/reader/$cleanItem"
        val req = Request.Builder()
            .url(url)
            .header("User-Agent", desktopUa)
            .header("Accept-Language", "zh-CN,zh;q=0.9")
            .header("Referer", "https://fanqienovel.com/")
            .get()
            .build()

        val html = client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) error("番茄章节抓取失败 HTTP ${resp.code}")
            resp.body?.string().orEmpty()
        }

        val doc = Jsoup.parse(html, url)
        val chapterTitle = doc.selectFirst(".muye-reader-box h1, h1.muye-reader-title, h1")?.text()?.trim()
            ?.let { FanqieFontDecoder.decode(it) }
            ?.takeIf { it.isNotBlank() }
            ?: titleHint.ifBlank { "章节 $cleanItem" }

        val contentRoot = doc.selectFirst(".muye-reader-content, .reader-content, article") ?: doc.body()
        val rawParagraphs = contentRoot?.select("p")
            ?.map { FanqieFontDecoder.decode(it.text().trim()) }
            ?.filter { it.isNotBlank() }
            .orEmpty()

        // Drop leading header boilerplate line if it embeds "本章字数：xxx"
        val cleanParagraphs = rawParagraphs.mapNotNull { line ->
            val stripped = if (line.contains("本章字数：") && line.contains("更新时间：")) {
                line.replace(Regex("^.*?更新时间：[0-9\\-:\\s]+"), "").trim()
            } else {
                line
            }
            if (stripped.isBlank() || stripped.contains("下载番茄小说APP") || stripped.contains("打开番茄小说APP")) {
                null
            } else {
                stripped
            }
        }

        val fullText = cleanParagraphs.joinToString("\n\n").trim()
        val wc = fullText.count { !it.isWhitespace() }
        val remainingPua = FanqieFontDecoder.countRemainingPua(fullText)

        // Fanqie web reader truncates later chapters to ~180-280 chars preview for non-app users
        val hasAppWall = html.contains("打开番茄小说") || html.contains("下载番茄小说") || html.contains("前往APP阅读")
        val isTruncated = wc < 380 && (hasAppWall || wc in 50..320)

        return FanqieChapterText(
            itemId = cleanItem,
            title = chapterTitle,
            text = fullText,
            wordCount = wc,
            isTruncatedPreview = isTruncated,
            remainingPuaCount = remainingPua
        )
    }

    fun extractFanqieBookId(input: String): String {
        val trimmed = input.trim()
        if (trimmed.all { it.isDigit() } && trimmed.length >= 10) return trimmed
        return Regex("/page/(\\d{10,25})").find(trimmed)?.groupValues?.getOrNull(1)
            ?: Regex("book_id=(\\d{10,25})").find(trimmed)?.groupValues?.getOrNull(1)
            ?: ""
    }

    // ==================== 3. JJWXC Structured Bookbase (Pure Love / GL / Romance / No-CP) ====================
    private suspend fun discoverJjwxcByTags(
        tags: List<String>,
        status: String,
        page: Int,
        limit: Int
    ): Pair<List<DiscoveredBookItem>, String> {
        val joined = tags.joinToString(" ").lowercase()
        val xxCode = when {
            joined.contains("纯爱") || joined.contains("耽美") || joined.contains("双男主") || joined.contains("bl") -> 2
            joined.contains("百合") || joined.contains("双女主") || joined.contains("gl") -> 3
            joined.contains("无cp") || joined.contains("无女主") -> 4
            joined.contains("言情") || joined.contains("古言") || joined.contains("现言") || joined.contains("甜宠") || joined.contains("豪门") -> 1
            else -> 0
        }
        val sdCode = when {
            joined.contains("古代") || joined.contains("古言") || joined.contains("古风") || joined.contains("宫斗") -> 2
            joined.contains("近代") || joined.contains("现代") || joined.contains("现言") || joined.contains("都市") || joined.contains("校园") -> 1
            joined.contains("架空") || joined.contains("玄幻") || joined.contains("仙侠") -> 3
            joined.contains("未来") || joined.contains("星际") || joined.contains("科幻") || joined.contains("末世") -> 4
            else -> 0
        }
        val lxCode = when {
            joined.contains("悬疑") || joined.contains("推理") || joined.contains("惊悚") || joined.contains("无限流") -> 14
            joined.contains("奇幻") || joined.contains("玄幻") -> 4
            joined.contains("仙侠") || joined.contains("修仙") -> 5
            joined.contains("科幻") || joined.contains("星际") || joined.contains("末世") -> 8
            joined.contains("游戏") || joined.contains("网游") || joined.contains("电竞") -> 6
            joined.contains("武侠") -> 3
            joined.contains("轻小说") || joined.contains("二次元") -> 16
            else -> 0
        }
        // Only query JJWXC if at least one JJWXC dimension matched strongly
        if (xxCode == 0 && sdCode == 0 && lxCode == 0) return emptyList<DiscoveredBookItem>() to ""

        val jdPart = when (status.lowercase()) {
            "finished", "completed", "完结" -> "&jd=2"
            "ongoing", "serial", "连载" -> "&jd=1"
            else -> ""
        }
        val url = "https://www.jjwxc.net/bookbase.php?fw=0&ycx=0&xx=$xxCode&mainview=0&sd=$sdCode&lx=$lxCode&fg=0&bq=-1$jdPart&page=${page.coerceAtLeast(1)}&submit=%E6%9F%A5%E8%AF%A2"
        val req = Request.Builder()
            .url(url)
            .header("User-Agent", desktopUa)
            .header("Accept-Language", "zh-CN,zh;q=0.9")
            .get()
            .build()

        val html = executeCancellable(req) { resp ->
            if (!resp.isSuccessful) error("晋江书库请求失败 HTTP ${resp.code}")
            val bytes = resp.body?.bytes() ?: return@executeCancellable ""
            runCatching { String(bytes, Charset.forName("GB18030")) }.getOrElse { String(bytes, Charsets.UTF_8) }
        }

        val doc = Jsoup.parse(html, url)
        val out = mutableListOf<DiscoveredBookItem>()
        for (tr in doc.select("table.cytable tr")) {
            if (out.size >= limit) break
            val bookLink = tr.selectFirst("a[href*='onebook.php?novelid=']") ?: continue
            val tds = tr.children().filter { it.tagName().equals("td", ignoreCase = true) }
            if (tds.size < 6) continue
            val author = tds[0].text().trim()
            val title = bookLink.text().trim()
            val bookUrl = bookLink.absUrl("href").trim()
            val typeStr = tds[2].text().trim() // e.g. 原创-纯爱-架空历史-爱情-主受
            val progress = tds[3].text().trim()
            val wordsRaw = tds[4].text().trim()
            val parsedTags = typeStr.split("-").map { it.trim() }.filter { it.isNotBlank() && it != "原创" }
            if (title.isBlank()) continue
            out.add(
                DiscoveredBookItem(
                    title = title,
                    author = author,
                    platform = "晋江文学城",
                    mediaType = "novel",
                    tags = parsedTags,
                    status = progress,
                    wordCountText = if (wordsRaw.all { it.isDigit() } && wordsRaw.isNotEmpty()) "${wordsRaw.toLong() / 10000}万字" else wordsRaw,
                    summary = "类型：$typeStr",
                    url = bookUrl,
                    crawlHint = "晋江官站有VIP保护，请直接用 search_novel_sources(title='$title', author='$author') 搜索免费镜像站或TXT直链抓取全文"
                )
            )
        }
        val xxLabel = when (xxCode) { 2 -> "纯爱"; 3 -> "百合"; 4 -> "无CP"; 1 -> "言情"; else -> "综合" }
        return out to "晋江:$xxLabel"
    }

    // ==================== 4. Bangumi Real-Tag Search (Novels / Light Novels / Comics) ====================
    private suspend fun discoverBangumiByTags(
        tags: List<String>,
        mediaType: String,
        sort: String,
        page: Int,
        limit: Int,
        keyword: String? = null
    ): List<DiscoveredBookItem> {
        val bgmTags = tags.toMutableList()
        if (keyword == null && mediaType == "comic" && bgmTags.none { it.contains("漫画") }) {
            bgmTags.add("漫画")
        }
        val sortField = when (sort.lowercase()) {
            "rating", "rank" -> "rank"
            "score" -> "score"
            else -> "heat"
        }
        val offset = ((page - 1).coerceAtLeast(0)) * limit
        val payload = JsonObject().apply {
            keyword?.let { addProperty("keyword", it) }
            add("filter", JsonObject().apply {
                add("type", JsonArray().apply { add(1) }) // 1 = Book (Novel / Manga / Light Novel)
                if (bgmTags.isNotEmpty()) add("tag", JsonArray().apply { bgmTags.take(3).forEach { add(it) } })
            })
            addProperty("sort", sortField)
        }

        val req = Request.Builder()
            .url("https://api.bgm.tv/v0/search/subjects?limit=$limit&offset=$offset")
            .header("User-Agent", "MewCPBookEngine/2.0 (https://github.com/xswlss/tts-)")
            .header("Content-Type", "application/json")
            .post(gson.toJson(payload).toRequestBody(jsonMediaType))
            .build()

        return executeCancellable(req) { resp ->
            if (!resp.isSuccessful) error("Bangumi 搜索失败 HTTP ${resp.code}")
            val root = JsonParser.parseString(resp.body?.string().orEmpty()).asJsonObject
            val arr = root.getAsJsonArray("data") ?: error("Bangumi response missing results")
            val out = mutableListOf<DiscoveredBookItem>()
            for (el in arr) {
                val o = el.asJsonObject
                val id = o.get("id")?.asInt ?: continue
                val nameCn = o.get("name_cn")?.takeIf { !it.isJsonNull }?.asString?.trim().orEmpty()
                val nameOrig = o.get("name")?.takeIf { !it.isJsonNull }?.asString?.trim().orEmpty()
                val title = nameCn.ifBlank { nameOrig }
                if (title.isBlank()) continue
                val platformLabel = o.get("platform")?.takeIf { !it.isJsonNull }?.asString?.trim().orEmpty()
                val isComic = platformLabel.contains("漫画")
                if (mediaType == "novel" && isComic) continue
                if (mediaType == "comic" && !isComic && platformLabel.contains("小说")) continue

                val score = o.getAsJsonObject("rating")?.get("score")?.takeIf { !it.isJsonNull }?.asDouble
                val itemTags = o.getAsJsonArray("tags")?.mapNotNull { t ->
                    t.asJsonObject.get("name")?.asString?.trim()
                }?.take(6).orEmpty()
                val summary = o.get("summary")?.takeIf { !it.isJsonNull }?.asString?.trim().orEmpty()
                val cover = o.getAsJsonObject("images")?.get("common")?.takeIf { !it.isJsonNull }?.asString.orEmpty()

                out.add(
                    DiscoveredBookItem(
                        title = title,
                        author = "",
                        platform = "Bangumi",
                        mediaType = if (isComic) "comic" else "novel",
                        tags = itemTags,
                        rating = score?.takeIf { it > 0 }?.let { String.format("%.1f分", it) }.orEmpty(),
                        summary = summary.take(160),
                        url = "https://bgm.tv/subject/$id",
                        coverUrl = cover,
                        crawlHint = if (isComic) {
                            "漫画条目，可用 search_comics_and_mirrors 查找中文在线漫画镜像"
                        } else {
                            "可用 search_novel_sources(title='$title') 找镜像阅读站或TXT/EPUB资源"
                        }
                    )
                )
            }
            out
        }
    }

    // ==================== 5. MangaDex Official 77-Tag & Title Comic Search ====================
    suspend fun discoverMangaDexByTags(tags: List<String>, page: Int = 1, limit: Int = 10): List<DiscoveredBookItem> {
        val matchedUuids = tags.mapNotNull { t ->
            mangaDexTagIds[t.trim().lowercase()] ?: mangaDexTagIds[t.trim()]
        }.distinct()

        val offset = ((page - 1).coerceAtLeast(0)) * limit
        val qs = buildString {
            append("limit=${limit.coerceIn(1, 20)}&offset=$offset")
            append("&availableTranslatedLanguage[]=zh&availableTranslatedLanguage[]=zh-hk")
            append("&order[followedCount]=desc")
            matchedUuids.forEach { append("&includedTags[]=$it") }
        }
        return queryMangaDex("https://api.mangadex.org/manga?$qs")
    }

    suspend fun searchMangaDexByTitle(query: String, limit: Int = 10): List<DiscoveredBookItem> {
        val enc = URLEncoder.encode(query.trim(), "UTF-8")
        val url = "https://api.mangadex.org/manga?title=$enc&limit=${limit.coerceIn(1, 20)}&order[relevance]=desc"
        return queryMangaDex(url)
    }

    private suspend fun queryMangaDex(url: String): List<DiscoveredBookItem> {
        val req = Request.Builder()
            .url(url)
            .header("User-Agent", "MewCPBookEngine/2.0")
            .get()
            .build()

        return executeCancellable(req) { resp ->
            if (!resp.isSuccessful) error("MangaDex 请求失败 HTTP ${resp.code}")
            val root = JsonParser.parseString(resp.body?.string().orEmpty()).asJsonObject
            val arr = root.getAsJsonArray("data") ?: error("MangaDex response missing results")
            val out = mutableListOf<DiscoveredBookItem>()
            for (el in arr) {
                val o = el.asJsonObject
                val id = o.get("id")?.asString ?: continue
                val attr = o.getAsJsonObject("attributes") ?: continue
                val titleObj = attr.getAsJsonObject("title")
                val altTitles = attr.getAsJsonArray("altTitles")
                val zhTitle = altTitles?.firstNotNullOfOrNull { alt ->
                    val ao = alt.asJsonObject
                    ao.get("zh")?.takeIf { !it.isJsonNull }?.asString
                        ?: ao.get("zh-hk")?.takeIf { !it.isJsonNull }?.asString
                }
                val fallbackTitle = titleObj?.entrySet()?.firstOrNull()?.value?.asString.orEmpty()
                val title = zhTitle?.ifBlank { fallbackTitle } ?: fallbackTitle
                if (title.isBlank()) continue

                val descObj = attr.getAsJsonObject("description")
                val summary = descObj?.get("zh")?.takeIf { !it.isJsonNull }?.asString
                    ?: descObj?.get("en")?.takeIf { !it.isJsonNull }?.asString
                    ?: ""
                val statusStr = when (attr.get("status")?.asString) {
                    "completed" -> "完结"
                    "ongoing" -> "连载"
                    else -> ""
                }
                val itemTags = attr.getAsJsonArray("tags")?.mapNotNull { t ->
                    t.asJsonObject.getAsJsonObject("attributes")?.getAsJsonObject("name")?.get("en")?.asString
                }?.take(6).orEmpty()

                out.add(
                    DiscoveredBookItem(
                        title = title,
                        author = "MangaDex",
                        platform = "MangaDex",
                        mediaType = "comic",
                        tags = itemTags,
                        status = statusStr,
                        summary = summary.take(160),
                        url = "https://mangadex.org/title/$id",
                        crawlHint = "支持中文汉化章节浏览"
                    )
                )
            }
            out
        }
    }

    // ==================== 6. Gutendex Public Domain Ebook Direct Download Search ====================
    suspend fun searchGutendex(query: String, limit: Int = 8): List<DiscoveredBookItem> {
        val enc = URLEncoder.encode(query.trim(), "UTF-8")
        val url = if (enc.isBlank()) "https://gutendex.com/books/?languages=zh" else "https://gutendex.com/books/?search=$enc"
        val req = Request.Builder().url(url).header("User-Agent", desktopUa).get().build()
        return executeCancellable(req) { resp ->
            if (!resp.isSuccessful) error("Gutendex 请求失败 HTTP ${resp.code}")
            val root = JsonParser.parseString(resp.body?.string().orEmpty()).asJsonObject
            val arr = root.getAsJsonArray("results") ?: error("Gutendex response missing results")
            val out = mutableListOf<DiscoveredBookItem>()
            for (el in arr.take(limit)) {
                val o = el.asJsonObject
                val title = o.get("title")?.asString?.trim().orEmpty()
                if (title.isBlank()) continue
                val author = o.getAsJsonArray("authors")?.firstOrNull()?.asJsonObject?.get("name")?.asString ?: "佚名"
                val formats = o.getAsJsonObject("formats")
                val epubUrl = formats?.get("application/epub+zip")?.asString
                val txtUrl = formats?.get("text/plain; charset=utf-8")?.asString
                    ?: formats?.get("text/plain; charset=us-ascii")?.asString
                val dlUrl = epubUrl ?: txtUrl ?: continue
                val subjects = o.getAsJsonArray("subjects")?.mapNotNull { it.asString }?.take(4).orEmpty()
                out.add(
                    DiscoveredBookItem(
                        title = title,
                        author = author,
                        platform = "Project Gutenberg",
                        mediaType = "ebook",
                        tags = subjects,
                        status = "全本直链",
                        url = dlUrl,
                        language = o.getAsJsonArray("languages")?.joinToString(",") { it.asString }.orEmpty(),
                        translator = o.getAsJsonArray("translators")?.joinToString("、") {
                            it.asJsonObject.get("name")?.asString.orEmpty()
                        }.orEmpty(),
                        crawlHint = "EPUB/TXT 直链，可直接调用 download_url_to_local 或 server_download_book 下载入库"
                    )
                )
            }
            out
        }
    }

    internal fun DiscoveredBookItem.toMap(): Map<String, Any> = linkedMapOf(
        "title" to title,
        "author" to author,
        "platform" to platform,
        "mediaType" to mediaType,
        "tags" to tags,
        "rawTags" to tags,
        "matchedQueryTags" to matchedQueryTags,
        "unverifiedQueryTags" to unverifiedQueryTags,
        "matchScore" to matchScore,
        "status" to status,
        "wordCount" to wordCountText,
        "rating" to rating,
        "summary" to summary,
        "url" to url,
        "fanqieBookId" to fanqieBookId,
        "coverUrl" to coverUrl,
        "crawlHint" to crawlHint,
        "edition" to edition,
        "language" to language,
        "translator" to translator,
        "volume" to volume,
        "sourceUrl" to sourceUrl,
        "lastChapter" to lastChapter,
        "imported" to imported,
        "alternateSources" to alternateSources.map { it.toMap() }
    )
}
