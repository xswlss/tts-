package com.example.ui.screens

import androidx.compose.ui.graphics.Color
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AgentChatUiUnitTest {

    @Test
    fun markdownParser_formatsBookListTableHeadingsDividersAndInlineStyles() {
        val raw = """
            ## 📖 候选书单（来源：biquge.com 笔趣阁）

            **🔥 周点击榜（最热门） **

            |#|书名|作者|分类|状态|小喵点评|
            |---|---|---|---|---|---|
            |1|**逆剑狂神**|一剑清新|玄幻|连载 · 8355章|经典废柴流，章数超大|
            |2|**夫人她马甲又轰动全城了**|灵小哥|言情|连载 · 1115万字|女频爆款|

            ---

            - 支持 `SSE` 流式输出
            - 支持 [笔趣阁直链](https://example.com)

            1. 先查书架
            2. 自动换源

            > 提示：点击下方按钮即可抓取

            ```json
            {"ok": true}
            ```
        """.trimIndent()

        val blocks = parseChatMarkdownBlocks(raw)
        assertTrue(blocks[0] is ChatMdBlock.Heading)
        assertEquals(2, (blocks[0] as ChatMdBlock.Heading).level)
        assertEquals("📖 候选书单（来源：biquge.com 笔趣阁）", (blocks[0] as ChatMdBlock.Heading).text)

        assertTrue(blocks[1] is ChatMdBlock.Paragraph)
        val inlineHeading = parseInlineChatMarkdown((blocks[1] as ChatMdBlock.Paragraph).text, Color.Gray, Color.Blue)
        assertEquals("🔥 周点击榜（最热门）", inlineHeading.text)
        assertFalse(inlineHeading.text.contains("**"))

        val table = blocks[2] as ChatMdBlock.Table
        assertEquals(listOf("#", "书名", "作者", "分类", "状态", "小喵点评"), table.headers)
        assertEquals(2, table.rows.size)
        assertEquals("**逆剑狂神**", table.rows[0][1])

        val titleSpan = parseInlineChatMarkdown(table.rows[0][1], Color.Gray, Color.Blue)
        assertEquals("逆剑狂神", titleSpan.text)

        assertTrue(blocks[3] is ChatMdBlock.Divider)
        assertEquals(2, (blocks[4] as ChatMdBlock.BulletList).items.size)
        assertEquals(2, (blocks[5] as ChatMdBlock.OrderedList).items.size)
        assertEquals("提示：点击下方按钮即可抓取", (blocks[6] as ChatMdBlock.Blockquote).lines.first())
        assertEquals("json", (blocks[7] as ChatMdBlock.CodeBlock).language)
    }

    @Test
    fun balanceHelpers_resolveEndpointsAndParseProviderPayloads() {
        assertEquals(
            "https://api.deepseek.com/user/balance" to "deepseek",
            resolveApiBalanceEndpoint("deepseek", "https://api.deepseek.com")
        )
        assertEquals(
            "https://api.deepseek.com/user/balance" to "deepseek",
            resolveApiBalanceEndpoint("deepseek", "https://api.deepseek.com/v1/chat/completions")
        )
        assertEquals(
            "https://openrouter.ai/api/v1/credits" to "openrouter",
            resolveApiBalanceEndpoint("openrouter", "https://openrouter.ai/api/v1")
        )
        assertEquals(
            "https://api.siliconflow.cn/v1/user/info" to "siliconflow",
            resolveApiBalanceEndpoint("siliconflow", "https://api.siliconflow.cn/v1")
        )
        assertNull(resolveApiBalanceEndpoint("openai", "https://api.openai.com/v1"))

        val dsJson = """
            {
              "is_available": true,
              "balance_infos": [
                {
                  "currency": "CNY",
                  "total_balance": "110.00",
                  "granted_balance": "10.00",
                  "topped_up_balance": "100.00"
                }
              ]
            }
        """.trimIndent()
        val dsParsed = parseApiBalanceResponse("deepseek", dsJson)
        assertTrue(dsParsed.isAvailable)
        assertEquals("¥110.00", dsParsed.compactSummary)
        assertEquals("100.00", dsParsed.items.first().toppedUpBalance)
        assertEquals("10.00", dsParsed.items.first().grantedBalance)

        val orJson = """{"data":{"total_credits":10.5,"total_usage":2.25}}"""
        val orParsed = parseApiBalanceResponse("openrouter", orJson)
        assertTrue(orParsed.isAvailable)
        assertEquals("$8.2500", orParsed.compactSummary)
        assertNotNull(orParsed.items.first().detailNote)

        val sfJson = """{"data":{"totalBalance":"42.80","chargeBalance":"30.00","balance":"12.80"}}"""
        val sfParsed = parseApiBalanceResponse("siliconflow", sfJson)
        assertTrue(sfParsed.isAvailable)
        assertEquals("¥42.80", sfParsed.compactSummary)
    }
}
