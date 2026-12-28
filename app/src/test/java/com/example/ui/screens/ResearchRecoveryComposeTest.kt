package com.example.ui.screens

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isEnabled
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import com.example.AiAudioBookApp
import com.example.MainActivity
import com.google.gson.Gson
import com.google.gson.JsonParser
import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.net.InetSocketAddress

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w400dp-h840dp")
class ResearchRecoveryComposeTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    @Test
    fun quickSearchCreatesControlsAndReopensTheSameResearchJob() {
        val prefs = (compose.activity.application as AiAudioBookApp).preferences
        val device = runBlocking { prefs.ensureDeviceIdentity().deviceId }
        val fixture = Fixture(device)
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/prefix", fixture::serve)
        server.start()
        try {
            runBlocking { prefs.saveDeviceApproved("http://127.0.0.1:${server.address.port}/prefix", "fixture-token") }
            compose.onNodeWithTag("tab_search").performClick()
            compose.onNodeWithTag("search_book_input").performTextInput("Emma")
            compose.onNodeWithTag("search_open_research").performClick()
            click("开始研究")
            waitVisible("暂停")
            fixture.changeRevision()
            click("暂停")
            waitVisible("已暂停")
            click("继续")
            waitVisible("暂停")
            val evidence = "https://openlibrary.org/works/OL1W"
            compose.onNodeWithTag("research_content").performScrollToNode(hasText(evidence))
            waitVisible(evidence)

            compose.activityRule.scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
            waitVisible("新建研究")
            compose.activityRule.scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
            waitVisible("快速找书")
            compose.onNodeWithTag("search_open_research").performClick()
            waitVisible("暂停")
            assertEquals(listOf("create:Emma", "pause", "resume"), fixture.commands())
            assertTrue(fixture.readCount() >= 4)

            click("取消任务")
            click("确认取消")
            waitVisible("正在取消")
            fixture.finishCancellation()
            click("刷新进度")
            waitVisible("已取消")
        } finally {
            runBlocking { prefs.updateMcpConfig("") }
            server.stop(0)
        }
    }

    private fun waitVisible(text: String) {
        compose.waitUntil(timeoutMillis = 10_000) {
            runCatching { compose.onNodeWithText(text).assertIsDisplayed() }.isSuccess
        }
    }

    private fun click(text: String) {
        val match = hasText(text) and isEnabled()
        compose.waitUntil(timeoutMillis = 10_000) {
            runCatching { compose.onNode(match).assertIsDisplayed() }.isSuccess
        }
        compose.onNode(match).performClick()
    }

    private class Fixture(private val device: String) {
        private val id = "a".repeat(64)
        private val changes = mutableListOf<String>()
        private var reads = 0
        private var revision = 1
        private var status = "RUNNING"

        @Synchronized fun commands() = changes.toList()
        @Synchronized fun readCount() = reads
        @Synchronized fun changeRevision() { revision++ }
        @Synchronized fun finishCancellation() { status = "CANCELLED"; revision++ }

        @Synchronized
        fun serve(exchange: HttpExchange) {
            try {
                val root = "/prefix/api/research/jobs"
                val path = exchange.requestURI.path
                if (!path.startsWith(root)) {
                    exchange.sendResponseHeaders(404, -1)
                    return
                }
                if (exchange.requestHeaders.getFirst("X-Device-Id") != device ||
                    exchange.requestHeaders.getFirst("Authorization") != "Bearer fixture-token") {
                    reply(exchange, 403, mapOf("ok" to false, "code" to "DEVICE_NOT_APPROVED"))
                    return
                }
                when (path) {
                    root -> {
                        val input = JsonParser.parseString(exchange.requestBody.reader().readText()).asJsonObject
                        changes.add("create:" + input.getAsJsonObject("intent")["title"].asString)
                        reply(exchange, 201, job())
                    }
                    "$root/$id" -> { reads++; reply(exchange, 200, job()) }
                    "$root/$id/actions" -> {
                        val input = JsonParser.parseString(exchange.requestBody.reader().readText()).asJsonObject
                        if (input["expectedRevision"].asInt != revision) {
                            reply(exchange, 409, mapOf("ok" to false, "code" to "REVISION_CONFLICT", "revision" to revision))
                        } else {
                            val action = input["action"].asString
                            changes.add(action)
                            status = when (action) { "pause" -> "PAUSED"; "resume" -> "RUNNING"; else -> "CANCELLING" }
                            revision++
                            reply(exchange, 200, job())
                        }
                    }
                    "$root/$id/results" -> {
                        val after = exchange.requestURI.query.substringAfter("afterSeq=").substringBefore('&').toInt()
                        val rows = if (after > 0) emptyList() else listOf(mapOf("seq" to 1, "workId" to "work-1",
                            "evidence" to mapOf("sourceId" to "open_library:OL1W", "level" to "TITLE_AND_AUTHOR",
                                "record" to mapOf("title" to "Emma", "provider" to "open_library",
                                    "authors" to listOf("Jane Austen"), "catalogueUrl" to "https://openlibrary.org/works/OL1W"))))
                        reply(exchange, 200, mapOf("ok" to true, "revision" to revision, "items" to rows,
                            "nextAfterSeq" to 1, "hasMore" to false))
                    }
                    "$root/$id/events" -> reply(exchange, 200, mapOf("ok" to true, "revision" to revision,
                        "items" to emptyList<Any>(), "nextAfterSeq" to 0, "hasMore" to false))
                    else -> reply(exchange, 404, mapOf("ok" to false, "code" to "JOB_NOT_FOUND"))
                }
            } finally {
                exchange.close()
            }
        }

        private fun job(): Map<String, Any> = mapOf("ok" to true,
            "job" to mapOf("id" to id, "status" to status, "revision" to revision, "steps" to emptyList<Any>(),
                "counts" to mapOf("requests" to 1, "plannedSteps" to 2, "completedSteps" to 1, "failedSteps" to 0,
                    "skippedSteps" to 0, "works" to 1, "sources" to 1, "resultSeq" to 1, "eventSeq" to 0)))

        private fun reply(exchange: HttpExchange, status: Int, value: Any) {
            val bytes = Gson().toJson(value).encodeToByteArray()
            exchange.responseHeaders.set("Content-Type", "application/json")
            exchange.sendResponseHeaders(status, bytes.size.toLong())
            exchange.responseBody.write(bytes)
        }
    }
}
