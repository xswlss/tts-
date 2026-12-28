package com.example.agent

import com.example.data.repository.BookRepository
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BookCoverAndAntiPollutionUnitTest {

    @Test
    fun antiPollution_rejectsSplitWordEncyclopediaAndGameResults() {
        val rawResults = listOf(
            mapOf(
                "title" to "我 - 百度百科",
                "url" to "https://baike.baidu.com/item/%E6%88%91",
                "snippet" to "我是汉语常用字，第一人称代词"
            ),
            mapOf(
                "title" to "Minecraft 官方网站 | 我的世界",
                "url" to "https://www.minecraft.net/zh-hans",
                "snippet" to "探索随机生成的世界，建造不可思议的事物"
            ),
            mapOf(
                "title" to "《我家女友没我可爱》最新章节免费阅读 - 笔趣阁",
                "url" to "https://www.example-novel.com/book/123/",
                "snippet" to "我家女友没我可爱是一部校园日常轻小说，无弹窗全文阅读"
            )
        )

        val outcome = BookAgentTools.filterPollutedSearchResults(
            results = rawResults,
            exactTitleHint = "我家女友没我可爱",
            filterBookPollution = true,
            rawQuery = "《我家女友没我可爱》 小说 封面"
        )

        assertEquals(2, outcome.droppedCount)
        assertEquals(1, outcome.kept.size)
        assertEquals("https://www.example-novel.com/book/123/", outcome.kept.first()["url"])
    }

    @Test
    fun antiPollution_rejectsPartialPrefixCollisionLikeJoanOfArc() {
        val target = "圣女怎么可能是男孩子"
        val joanScore = BookAgentTools.computeChineseTitleRelevance(
            targetTitle = target,
            candidateTitle = "圣女贞德 - 维基百科",
            candidateSnippet = "圣女贞德是法国军事家、民族英雄"
        )
        val realScore = BookAgentTools.computeChineseTitleRelevance(
            targetTitle = target,
            candidateTitle = "圣女怎么可能是男孩子（轻小说）",
            candidateSnippet = "第1卷封面与剧情简介"
        )

        assertTrue("Expected Joan of Arc collision to score < 0.35, got $joanScore", joanScore < 0.35)
        assertEquals(1.0, realScore, 0.001)
    }

    @Test
    fun antiPollution_buildsQuotedQueryWithSiteExclusions() {
        val extracted = BookAgentTools.extractQuotedOrCoreTitle("《我家女友没我可爱》 小说 封面")
        assertEquals("我家女友没我可爱", extracted)

        val built = BookAgentTools.buildAntiPollutionSearchQuery(
            rawQuery = "《我家女友没我可爱》 小说 封面",
            exactTitleHint = extracted,
            filterBookPollution = true
        )
        assertTrue(built.contains("\"我家女友没我可爱\""))
        assertTrue(built.contains("-site:baike.baidu.com"))
        assertTrue(built.contains("-site:minecraft.net"))
    }

    @Test
    fun coverParsers_parseBangumiAndFilterIrrelevantBooks() {
        val json = """
            {
              "results": 2,
              "list": [
                {
                  "id": 1001,
                  "url": "https://bgm.tv/subject/1001",
                  "name": "聖女が男の子なわけがない",
                  "name_cn": "圣女怎么可能是男孩子",
                  "images": {
                    "large": "http://lain.bgm.tv/pic/cover/l/aa/bb/1001.jpg",
                    "common": "http://lain.bgm.tv/pic/cover/c/aa/bb/1001.jpg"
                  }
                },
                {
                  "id": 1002,
                  "url": "https://bgm.tv/subject/1002",
                  "name": "ジャンヌ・ダルク",
                  "name_cn": "圣女贞德传",
                  "images": {
                    "large": "http://lain.bgm.tv/pic/cover/l/cc/dd/1002.jpg"
                  }
                }
              ]
            }
        """.trimIndent()

        val candidates = BookAgentTools.parseBangumiCoverCandidates(json, "圣女怎么可能是男孩子")
        assertEquals(1, candidates.size)
        assertEquals("https://lain.bgm.tv/pic/cover/l/aa/bb/1001.jpg", candidates.first().imageUrl)
        assertEquals("bangumi", candidates.first().source)
    }

    @Test
    fun coverParsers_parseBingImageAndRankPortraitCoverHigher() {
        val html = """
            <html><body>
              <a class="iusc" m='{"murl":"https://img.example.com/wide.jpg","purl":"https://example.com/1","t":"我家女友没我可爱 壁纸","w":1920,"h":1080}'></a>
              <a class="iusc" m='{"murl":"https://img.example.com/cover.jpg","purl":"https://example.com/2","t":"我家女友没我可爱 轻小说 封面","w":600,"h":860}'></a>
              <a class="iusc" m='{"murl":"https://img.example.com/minecraft.jpg","purl":"https://www.minecraft.net/zh","t":"我的世界","w":600,"h":860}'></a>
            </body></html>
        """.trimIndent()

        val candidates = BookAgentTools.parseBingImageCandidates(html, "我家女友没我可爱")
            .sortedByDescending { it.rankScore }

        assertEquals(2, candidates.size)
        assertEquals("https://img.example.com/cover.jpg", candidates.first().imageUrl)
        assertTrue(candidates.first().rankScore > candidates[1].rankScore)
    }

    @Test
    fun detectImageFormat_validatesMagicBytesAndRejectsHtml() {
        val jpeg = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte(), 0, 1, 2, 3, 4, 5, 6, 7)
        val png = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 0, 0, 0, 0)
        val webp = "RIFF1234WEBP".toByteArray()
        val html = "<html><body>403 Forbidden</body></html>".toByteArray()

        assertEquals("jpg", BookAgentTools.detectImageFormatFromBytes(jpeg)?.ext)
        assertEquals("png", BookAgentTools.detectImageFormatFromBytes(png)?.ext)
        assertEquals("webp", BookAgentTools.detectImageFormatFromBytes(webp)?.ext)
        assertNull(BookAgentTools.detectImageFormatFromBytes(html))
    }

    @Test
    fun bookRepository_resolvesRelativeServerCoverUrls() {
        assertEquals(
            "https://vps.example.com/api/books/book_1/cover?v=123",
            BookRepository.resolveRemoteCoverUrl("https://vps.example.com/", "/api/books/book_1/cover?v=123")
        )
        assertEquals(
            "https://cdn.example.com/c.jpg",
            BookRepository.resolveRemoteCoverUrl("https://vps.example.com", "https://cdn.example.com/c.jpg")
        )
        assertNull(BookRepository.resolveRemoteCoverUrl("https://vps.example.com", "   "))
    }

    @Test
    fun configMigration_replacesV4DefaultsWithCurrentPrompts() {
        val v4Config = DeepSeekAgentConfig(
            configVersion = 4,
            useDeepSeekSearchApi = false,
            prompts = AgentPromptConfig(
                bookSearchPrompt = "全网找书、多标签发现、自定义书源与快速止损策略：\n1. 旧版默认",
                toolRulesPrompt = "工具调用与服务器权限边界：\n1. 你拥有 15 项找书与书阁工具"
            )
        )
        val migrated = AgentConfigStore.normalizeAgentConfig(v4Config)
        assertEquals(DeepSeekAgentConfig.CURRENT_CONFIG_VERSION, migrated.configVersion)
        assertTrue("Pre-v6 config should enable DeepSeek Search API by default", migrated.useDeepSeekSearchApi)
        assertNotNull(migrated.prompts.bookSearchPrompt)
        assertTrue(migrated.prompts.bookSearchPrompt.contains("search_book_cover"))
        assertEquals(AgentPromptDefaults.TOOL_AND_SERVER_RULES, migrated.prompts.toolRulesPrompt)
    }

    @Test
    fun deepSeekToolsEndpoint_resolvesCleanlyFromAnyBaseUrl() {
        assertEquals(
            "https://api.deepseek.com/v1/tools/search",
            LlmProviderRegistry.resolveDeepSeekToolsEndpoint("https://api.deepseek.com", "search")
        )
        assertEquals(
            "https://api.deepseek.com/v1/tools/fetch",
            LlmProviderRegistry.resolveDeepSeekToolsEndpoint("https://api.deepseek.com/v1/", "fetch")
        )
        assertEquals(
            "https://api.deepseek.com/v1/tools/search",
            LlmProviderRegistry.resolveDeepSeekToolsEndpoint("https://api.deepseek.com/v1/chat/completions", "search")
        )
    }

    @Test
    fun deepSeekSearchAndFetchParsers_parseResultsAndFilterLowRerank() {
        val searchJson = """
            {
              "results": [
                {
                  "rerank_score": 2.45,
                  "title": "我家女友没我可爱 - 轻小说文库",
                  "url": "https://www.wenku.example/book/42",
                  "snippet": "短摘要",
                  "summary": "我家女友没我可爱是一部校园日常轻小说，全本在线阅读。",
                  "site_name": "轻小说文库",
                  "authority": 3
                },
                {
                  "rerank_score": 0.30,
                  "title": "低分广告页",
                  "url": "https://spam.example/ad",
                  "snippet": "无关广告",
                  "authority": 0
                }
              ]
            }
        """.trimIndent()

        val parsed = BookAgentTools.parseDeepSeekSearchResponse(searchJson)
        assertEquals(1, parsed.size)
        assertEquals("https://www.wenku.example/book/42", parsed.first()["url"])
        assertEquals("2.45", parsed.first()["rerankScore"])
        assertEquals("deepseek_search", parsed.first()["engine"])
        assertTrue(parsed.first()["snippet"].orEmpty().contains("校园日常轻小说"))

        val fetchJson = """
            {
              "title": "我家女友没我可爱 目录",
              "content": "# 目录\n- [第一章 奇怪的同桌](https://www.wenku.example/ch/1)\n- [第二章 放学后](https://www.wenku.example/ch/2)"
            }
        """.trimIndent()
        val fetched = BookAgentTools.parseDeepSeekFetchResponse(fetchJson)
        assertNotNull(fetched)
        assertEquals("我家女友没我可爱 目录", fetched!!.first)
        val links = BookAgentTools.extractMarkdownLinks(fetched.second, "https://www.wenku.example/book/42")
        assertEquals(2, links.size)
        assertEquals("第一章 奇怪的同桌", links.first()["text"])
    }
}
