package com.example.agent

import org.jsoup.Jsoup
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AgentUpgradeUnitTest {

    @Test
    fun sseAccumulator_mergesTextReasoningAndFragmentedToolCalls() {
        val acc = SseStreamAccumulator()

        assertTrue(
            acc.acceptDataPayload(
                """{"choices":[{"delta":{"reasoning_content":"先查番茄原站，"}}]}"""
            )
        )
        assertTrue(
            acc.acceptDataPayload(
                """{"choices":[{"delta":{"reasoning_content":"发现加密则换源。"}}]}"""
            )
        )
        assertTrue(
            acc.acceptDataPayload(
                """{"choices":[{"delta":{"content":"正在为你全网找书"}}]}"""
            )
        )
        assertTrue(
            acc.acceptDataPayload(
                """{"choices":[{"delta":{"content":"喵~"}}]}"""
            )
        )

        // Fragmented tool_calls across multiple SSE frames
        assertFalse(
            acc.acceptDataPayload(
                """{"choices":[{"delta":{"tool_calls":[{"index":0,"id":"call_abc","type":"function","function":{"name":"search_novel_sources","arguments":"{\"title\":\"十日"}}]}}]}"""
            )
        )
        assertFalse(
            acc.acceptDataPayload(
                """{"choices":[{"delta":{"tool_calls":[{"index":0,"function":{"arguments":"终焉\"}"}}]}}]}"""
            )
        )
        assertFalse(acc.acceptDataPayload("[DONE]"))

        assertTrue(acc.hasToolCalls())
        val result = acc.buildResult()
        assertEquals("先查番茄原站，发现加密则换源。", result.reasoning)
        assertEquals("正在为你全网找书喵~", result.content)
        assertEquals(1, result.toolCalls.size())
        val tc = result.toolCalls[0].asJsonObject
        assertEquals("call_abc", tc.get("id").asString)
        assertEquals("search_novel_sources", tc.getAsJsonObject("function").get("name").asString)
        assertEquals("""{"title":"十日终焉"}""", tc.getAsJsonObject("function").get("arguments").asString)
    }

    @Test
    fun providerRegistry_resolvesAllOpenAiCompatibleEndpoints() {
        assertEquals(
            "https://api.deepseek.com/v1/chat/completions",
            LlmProviderRegistry.resolveChatCompletionsUrl("https://api.deepseek.com", "deepseek")
        )
        assertEquals(
            "https://openrouter.ai/api/v1/chat/completions",
            LlmProviderRegistry.resolveChatCompletionsUrl("https://openrouter.ai/api/v1", "openrouter")
        )
        assertEquals(
            "https://open.bigmodel.cn/api/paas/v4/chat/completions",
            LlmProviderRegistry.resolveChatCompletionsUrl("https://open.bigmodel.cn/api/paas/v4", "zhipu")
        )
        assertEquals(
            "https://generativelanguage.googleapis.com/v1beta/openai/chat/completions",
            LlmProviderRegistry.resolveChatCompletionsUrl("https://generativelanguage.googleapis.com/v1beta/openai", "gemini_openai")
        )
        assertEquals(
            "https://dashscope.aliyuncs.com/compatible-mode/v1/chat/completions",
            LlmProviderRegistry.resolveChatCompletionsUrl("https://dashscope.aliyuncs.com/compatible-mode/v1", "qwen")
        )
        assertEquals(
            "https://my.relay.example/custom/chat/completions",
            LlmProviderRegistry.resolveChatCompletionsUrl("https://my.relay.example/custom/chat/completions", "custom")
        )
    }

    @Test
    fun novelSiteRules_biqugeSkipsLatestDtSectionAndExtractsSubPage() {
        val tocHtml = """
            <html><head><title>十日终焉最新章节_笔趣阁</title></head>
            <body>
              <div id="info"><h1>十日终焉</h1><p>作 者：杀虫队队员</p></div>
              <div id="list">
                <dl>
                  <dt>最新章节</dt>
                  <dd><a href="/book/1/999.html">第999章 大结局</a></dd>
                  <dd><a href="/book/1/998.html">第998章 尾声前夜</a></dd>
                  <dt>正文卷</dt>
                  <dd><a href="/book/1/1.html">第一章 终焉之地</a></dd>
                  <dd><a href="/book/1/2.html">第二章 面试房间</a></dd>
                  <dd><a href="/book/1/3.html">第三章 谎言游戏</a></dd>
                  <dd><a href="/book/1/4.html">第四章 逃脱</a></dd>
                  <dd><a href="/book/1/5.html">第五章 轮回</a></dd>
                </dl>
              </div>
            </body></html>
        """.trimIndent()

        val tocUrl = "https://www.biquge.example/book/1/"
        val rule = NovelSiteRules.matchRule(tocUrl)
        assertEquals("biquge_family", rule.id)

        val catalog = NovelSiteRules.extractCatalog(Jsoup.parse(tocHtml, tocUrl), tocUrl, rule)
        assertEquals("十日终焉", catalog.bookTitle)
        assertEquals("杀虫队队员", catalog.author)
        assertEquals(5, catalog.chapters.size)
        assertEquals("第一章 终焉之地", catalog.chapters.first()["text"])
        assertEquals("https://www.biquge.example/book/1/1.html", catalog.chapters.first()["url"])

        val chapterHtml = """
            <html><body>
              <div class="bookname"><h1>第一章 终焉之地</h1></div>
              <div id="content">
                天才一秒记住本站地址：www.biquge.example<br/>
                齐夏睁开眼睛，发现自己坐在一张长桌前。房间里还有另外九个陌生人，每个人脸上都写满了迷茫与警惕。<br/>
                桌子正中央摆着一只老旧的机械钟，指针发出沉闷的滴答声，仿佛在倒数着什么无法挽回的事情。<br/>
                本章未完，点击下一页继续阅读
              </div>
              <div class="bottem">
                <a href="/book/1/1_2.html">下一页</a>
                <a href="/book/1/2.html">下一章</a>
              </div>
            </body></html>
        """.trimIndent()
        val chUrl = "https://www.biquge.example/book/1/1.html"
        val ch = NovelSiteRules.extractChapter(Jsoup.parse(chapterHtml, chUrl), chUrl, rule)
        assertTrue(ch.text.contains("齐夏睁开眼睛"))
        assertFalse(ch.text.contains("天才一秒记住"))
        assertFalse(ch.text.contains("点击下一页继续阅读"))
        assertEquals("https://www.biquge.example/book/1/1_2.html", ch.nextSubPageUrl)
    }

    @Test
    fun fanqieFontDecoder_decodesDc02ObfuscatedTextToPlaintext() {
        val obfuscated = "蒋\uE53B燃浑\uE489\uE4F0抖，冷汗\uE4C0湿\uE436\uE48E\uE4F3\uE428背。"
        val decoded = FanqieFontDecoder.decode(obfuscated)
        assertEquals("蒋明燃浑身发抖，冷汗打湿了他的后背。", decoded)
        assertEquals(0, FanqieFontDecoder.countRemainingPua(decoded))

        val fanqieHtml = """
            <html><head><title>骇夜_番茄小说</title></head>
            <body><div class="muye-reader-box"><h1>第2章 游戏开始</h1></div>
            <div class="muye-reader-content"><p>$obfuscated</p></div></body></html>
        """.trimIndent()
        val url = "https://fanqienovel.com/reader/7617748150744269374"
        val doc = Jsoup.parse(fanqieHtml, url)
        val rule = NovelSiteRules.matchRule(url)
        val chapter = NovelSiteRules.extractChapter(doc, url, rule)
        assertEquals("fanqie", rule.id)
        assertTrue(chapter.text.contains("蒋明燃浑身发抖，冷汗打湿了他的后背。"))
    }

    @Test
    fun novelSiteRules_detectsFanqieFontObfuscationAndVipAndTriggersMirrorQueries() {
        val obfuscated = "齐夏\uE812\uE813\uE814\uE815\uE816\uE817\uE818\uE819\uE81A睁开眼睛，发现自己身处陌生房间。"
        val qidianHtml = """
            <html><head><title>十日终焉_起点中文网</title></head>
            <body><h1>十日终焉</h1><div class="writer">杀虫队队员</div>
            <div class="read-content">$obfuscated</div></body></html>
        """.trimIndent()
        val url = "https://www.qidian.com/chapter/123456"
        val doc = Jsoup.parse(qidianHtml, url)
        val analysis = NovelSiteRules.analyzeBlockOrProtection(url, doc, obfuscated, 200)

        assertTrue(analysis.blocked)
        assertEquals("switch_source_search_mirror", analysis.recommendedAction)
        assertEquals("十日终焉", analysis.detectedBookTitle)
        assertTrue(analysis.suggestedMirrorQueries.any { it.contains("十日终焉") && it.contains("笔趣阁") })

        // Direct TXT & matched free sites must rank strictly above protected official platforms
        val (_, qidianScore) = NovelSiteRules.classifySourceUrl("https://www.qidian.com/book/123", "十日终焉")
        val (_, biquScore) = NovelSiteRules.classifySourceUrl("https://www.xbiquge.example/123/", "十日终焉最新章节")
        val (_, txtScore) = NovelSiteRules.classifySourceUrl("https://dl.example.com/books/shiri.txt", "十日终焉全本")
        assertTrue(txtScore > biquScore)
        assertTrue(biquScore > qidianScore)
    }

    @Test
    fun novelSiteRules_fixesReverseOrderCatalog() {
        val html = """
            <html><body><ul id="chapterList">
              <li><a href="/c/100.html">第100章 终局</a></li>
              <li><a href="/c/99.html">第99章 决战</a></li>
              <li><a href="/c/98.html">第98章 黎明</a></li>
              <li><a href="/c/3.html">第3章 起程</a></li>
              <li><a href="/c/2.html">第2章 觉醒</a></li>
              <li><a href="/c/1.html">第1章 起点</a></li>
            </ul></body></html>
        """.trimIndent()
        val url = "https://www.uukanshu.example/b/42/"
        val rule = NovelSiteRules.matchRule(url)
        val catalog = NovelSiteRules.extractCatalog(Jsoup.parse(html, url), url, rule)
        assertTrue(catalog.reversedOrderFixed)
        assertEquals("第1章 起点", catalog.chapters.first()["text"])
        assertEquals("第100章 终局", catalog.chapters.last()["text"])
        assertNull(catalog.nextTocPageUrl)
    }

    @Test
    fun novelSiteRules_handlesShortConsecutiveCatalogsInBothDirections() {
        val url = "https://www.uukanshu.example/b/42/"
        val rule = NovelSiteRules.matchRule(url)
        val expected = (1..6).map { "第${it}章" }
        for (descending in listOf(false, true)) {
            val titles = if (descending) expected.reversed() else expected
            val links = titles.mapIndexed { index, title ->
                """<li><a href="/c/$index.html">$title</a></li>"""
            }.joinToString("")
            val doc = Jsoup.parse("""<ul id="chapterList">$links</ul>""", url)
            val catalog = NovelSiteRules.extractCatalog(doc, url, rule)
            assertEquals(descending, catalog.reversedOrderFixed)
            assertEquals(expected, catalog.chapters.map { it["text"] })
        }
    }

    @Test
    fun deepseekProvider_locksToLatestFlash1214AndMigratesLegacyConfigs() {
        val deepseek = LlmProviderRegistry.findById("deepseek")
        assertTrue(deepseek.lockToDefaultModel)
        assertTrue(deepseek.supportsThinkingToggle)
        assertEquals("deepseek-flash", deepseek.defaultModel)

        // Legacy V3/R1 or arbitrary models on DeepSeek official must always resolve to deepseek-flash
        assertEquals("deepseek-flash", LlmProviderRegistry.resolveEffectiveModel("deepseek", "deepseek-chat"))
        assertEquals("deepseek-flash", LlmProviderRegistry.resolveEffectiveModel("deepseek", "deepseek-reasoner"))
        assertEquals("deepseek-flash", LlmProviderRegistry.resolveEffectiveModel("deepseek", "deepseek-v3"))
        assertEquals("V4.1-Flash-1214", LlmProviderRegistry.formatModelBadge("deepseek", "deepseek-chat"))

        // Other providers remain customizable while having updated DeepSeek V4.1-Flash-1214 presets
        assertEquals("gpt-4.1", LlmProviderRegistry.resolveEffectiveModel("openai", "gpt-4.1"))
        assertEquals(
            "deepseek/deepseek-v4.1-flash-1214",
            LlmProviderRegistry.findById("openrouter").defaultModel
        )
        assertEquals(
            "deepseek-ai/DeepSeek-V4.1-Flash-1214",
            LlmProviderRegistry.findById("siliconflow").defaultModel
        )

        // Simulate loading a legacy v2 JSON config where thinkingEnabled/reasoningEffort didn't exist
        val legacyV2 = DeepSeekAgentConfig(
            configVersion = 2,
            providerId = "deepseek",
            apiKey = "sk-test-key",
            baseUrl = "https://api.deepseek.com",
            model = "deepseek-chat",
            streamEnabled = false,
            thinkingEnabled = false,
            reasoningEffort = "",
            providerProfiles = mapOf(
                "deepseek" to ProviderCredential("sk-test-key", "https://api.deepseek.com", "deepseek-reasoner"),
                "openrouter" to ProviderCredential("sk-or", "https://openrouter.ai/api/v1", "deepseek/deepseek-chat-v3-0324"),
                "siliconflow" to ProviderCredential("sk-sf", "https://api.siliconflow.cn/v1", "deepseek-ai/DeepSeek-V3"),
                "openai" to ProviderCredential("sk-oa", "https://api.openai.com/v1", "gpt-4o")
            )
        )
        val migrated = AgentConfigStore.normalizeAgentConfig(legacyV2)
        assertEquals(DeepSeekAgentConfig.CURRENT_CONFIG_VERSION, migrated.configVersion)
        assertEquals("deepseek-flash", migrated.model)
        assertFalse(migrated.streamEnabled) // preserved from v2
        assertTrue(migrated.thinkingEnabled) // defaulted to true on v2 -> v3 migration
        assertEquals("high", migrated.reasoningEffort)
        assertEquals("deepseek-flash", migrated.providerProfiles["deepseek"]?.model)
        assertEquals("deepseek/deepseek-v4.1-flash-1214", migrated.providerProfiles["openrouter"]?.model)
        assertEquals("deepseek-ai/DeepSeek-V4.1-Flash-1214", migrated.providerProfiles["siliconflow"]?.model)
        assertEquals("gpt-4o", migrated.providerProfiles["openai"]?.model)
    }

    @Test
    fun deepSeekHarness_buildsThinkingRequestAndPreservesReasoningContentOnHistory() {
        val history = listOf(
            AgentUiMessage(role = "user", content = "帮我找书"),
            AgentUiMessage(role = "assistant", content = "找到啦喵~", reasoning = "先检查本地书架"),
            AgentUiMessage(role = "user", content = "再来一本"),
            AgentUiMessage(role = "assistant", content = "好的喵~", reasoning = "")
        )

        val msgsWithReasoning = DeepSeekAgentHarness.buildInitialMessages(
            systemPrompt = "sys",
            historyMessages = history,
            userInput = "继续",
            includeReasoningContentOnHistory = true
        )
        assertEquals("先检查本地书架", msgsWithReasoning[2].asJsonObject.get("reasoning_content").asString)
        assertTrue(msgsWithReasoning[4].asJsonObject.has("reasoning_content"))
        assertEquals("", msgsWithReasoning[4].asJsonObject.get("reasoning_content").asString)

        val msgsWithoutReasoning = DeepSeekAgentHarness.buildInitialMessages(
            systemPrompt = "sys",
            historyMessages = history,
            userInput = "继续",
            includeReasoningContentOnHistory = false
        )
        assertFalse(msgsWithoutReasoning[2].asJsonObject.has("reasoning_content"))

        val tools = com.google.gson.JsonArray()

        // DeepSeek with thinking enabled: forces deepseek-flash, sends thinking=enabled + reasoning_effort, omits temperature
        val dsThinkingCfg = DeepSeekAgentConfig(
            providerId = "deepseek",
            model = "deepseek-chat", // even if tampered, must be forced to deepseek-flash
            thinkingEnabled = true,
            reasoningEffort = "max",
            temperature = 0.7f
        )
        val dsThinkingBody = DeepSeekAgentHarness.buildChatCompletionRequestBody(dsThinkingCfg, msgsWithReasoning, tools)
        assertEquals("deepseek-flash", dsThinkingBody.get("model").asString)
        assertEquals("enabled", dsThinkingBody.getAsJsonObject("thinking").get("type").asString)
        assertEquals("max", dsThinkingBody.get("reasoning_effort").asString)
        assertFalse(dsThinkingBody.has("temperature"))

        // DeepSeek with thinking disabled: forces deepseek-flash, sends thinking=disabled, omits reasoning_effort, includes temperature
        val dsFastCfg = dsThinkingCfg.copy(thinkingEnabled = false)
        val dsFastBody = DeepSeekAgentHarness.buildChatCompletionRequestBody(dsFastCfg, msgsWithoutReasoning, tools)
        assertEquals("deepseek-flash", dsFastBody.get("model").asString)
        assertEquals("disabled", dsFastBody.getAsJsonObject("thinking").get("type").asString)
        assertFalse(dsFastBody.has("reasoning_effort"))
        assertTrue(dsFastBody.has("temperature"))

        // Non-DeepSeek provider does not receive DeepSeek thinking fields
        val openAiCfg = DeepSeekAgentConfig(
            providerId = "openai",
            model = "gpt-4.1",
            thinkingEnabled = true,
            temperature = 0.5f
        )
        val openAiBody = DeepSeekAgentHarness.buildChatCompletionRequestBody(openAiCfg, msgsWithoutReasoning, tools)
        assertEquals("gpt-4.1", openAiBody.get("model").asString)
        assertFalse(openAiBody.has("thinking"))
        assertFalse(openAiBody.has("reasoning_effort"))
        assertTrue(openAiBody.has("temperature"))
    }
}
