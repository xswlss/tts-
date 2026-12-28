package com.example.data.research

import android.app.Application
import com.example.data.network.McpApiClient
import com.google.gson.Gson
import com.google.gson.JsonParser
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.IOException

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class ResearchRecoverySessionTest {
    @get:Rule val temporary = TemporaryFolder()

    @Test
    fun replaysTheExactCreateAfterRestartAndKeepsDeviceAndAddressScopesSeparate(): Unit = runBlocking {
        val startRequests = mutableListOf<String>()
        val remote = linkedMapOf<String, String>()
        var loseReply = true
        val account = ResearchAccount(checkNotNull(ResearchAccount.url("https://fixture.invalid")), "device", "token")
        val dir = temporary.newFolder()
        val api = ResearchApi(McpApiClient(OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            val path = request.url.encodedPath
            val id = path.substringAfter("/jobs/").substringBefore('/')
            val status: Int
            val payload: String
            when {
                request.header("Authorization") != "Bearer token" -> {
                    status = 403
                    payload = """{"ok":false,"code":"DEVICE_NOT_APPROVED"}"""
                }
                request.method == "POST" -> {
                    val buffer = Buffer()
                    request.body!!.writeTo(buffer)
                    val body = buffer.readUtf8()
                    startRequests.add(body)
                    val command = JsonParser.parseString(body).asJsonObject["commandId"].asString
                    val existing = remote[command]
                    val jobId = existing ?: (remote.size + 1).toString(16).padStart(64, '0')
                    remote[command] = jobId
                    if (loseReply) {
                        loseReply = false
                        throw IOException("Synthetic lost reply")
                    }
                    status = if (existing == null) 201 else 200
                    payload = job(jobId)
                }
                path.endsWith("/events") || path.endsWith("/results") -> {
                    status = 200
                    payload = """{"ok":true,"revision":1,"items":[],"nextAfterSeq":0,"hasMore":false}"""
                }
                else -> { status = 200; payload = job(id) }
            }
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(status).message("Fixture")
                .body(payload.toResponseBody()).build()
        }.build()))

        suspend fun withSession(identity: ResearchAccount, block: suspend (ResearchSession) -> Unit) {
            val lifetime = SupervisorJob(coroutineContext[kotlinx.coroutines.Job])
            val session = ResearchSession(CoroutineScope(coroutineContext + lifetime), identity, api,
                ResearchStore(dir, Gson()))
            try {
                session.open()
                session.await { !it.busy }
                block(session)
            } finally {
                lifetime.cancelAndJoin()
            }
        }

        withSession(account) {
            it.create(ResearchIntent(title = "Emma"))
            it.await { state -> !state.busy && state.issue == "OFFLINE" }
        }
        withSession(account) {
            assertEquals(startRequests[0], startRequests[1])
            assertEquals(1, remote.size)
            assertTrue(it.state.value.detail?.ready == true)
            val first = it.state.value.index.selected!!
            it.create(ResearchIntent(title = "Persuasion"))
            it.await { state -> !state.busy && state.index.tasks.size == 2 && state.detail?.ready == true }
            it.select(first)
            it.await { state -> !state.busy && state.index.selected == first && state.detail?.ready == true }
        }
        withSession(account) { assertEquals(2, it.state.value.index.tasks.size) }
        withSession(account.copy(device = "other")) { assertTrue(it.state.value.index.tasks.isEmpty()) }
        withSession(account.copy(url = checkNotNull(ResearchAccount.url("https://elsewhere.invalid")))) {
            assertTrue(it.state.value.index.tasks.isEmpty())
        }
        withSession(account.copy(token = "denied")) {
            assertEquals("AUTH", it.state.value.issue)
            assertTrue(it.state.value.index.tasks.isEmpty())
            assertNull(it.state.value.detail)
        }
    }

    private suspend fun ResearchSession.await(check: (ResearchState) -> Boolean) =
        withTimeout(7_000) { state.first(check) }

    private fun job(id: String) = """{"ok":true,"job":{"id":"$id","status":"PAUSED","revision":1,"steps":[],
        "counts":{"requests":0,"plannedSteps":0,"completedSteps":0,"failedSteps":0,"skippedSteps":0,
        "works":0,"sources":0,"resultSeq":0,"eventSeq":0}}}"""
}
