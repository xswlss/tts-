package com.example.data.research

import com.example.data.network.McpApiClient
import com.google.gson.JsonObject
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Response
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

internal data class ResearchAccount(val url: HttpUrl, val device: String, val token: String) {
    companion object {
        fun url(value: String): HttpUrl? = value.trim().trimEnd('/').toHttpUrlOrNull()
            ?.takeIf { it.username.isEmpty() && it.password.isEmpty() && it.query == null && it.fragment == null }
    }
}

internal data class ResearchIntent(
    val title: String? = null,
    val author: String? = null,
    val isbn: String? = null,
    val mode: String = "lookup",
    val tags: List<String>? = null
) {
    val label get() = listOfNotNull(title, author, isbn, tags?.joinToString(" · ")).joinToString(" · ")
    val valid get() = tags.orEmpty().size <= 4 && label.isNotBlank() &&
        (listOfNotNull(title, author, isbn) + tags.orEmpty()).all {
            it.length <= 200 && it.contains(Regex("[\\p{L}\\p{N}]"))
        } && (isbn?.length ?: 0) <= 32
}

internal data class ResearchStart(val commandId: String, val intent: ResearchIntent)
internal data class ResearchAction(val commandId: String, val expectedRevision: Long, val action: String)
internal data class ResearchTask(val start: ResearchStart, val id: String? = null, val pending: ResearchAction? = null) {
    val key get() = start.commandId
}
internal data class ResearchIndex(val selected: String? = null, val tasks: List<ResearchTask> = emptyList()) {
    fun update(task: ResearchTask) = copy(tasks = tasks.map { if (it.key == task.key) task else it })
}

internal data class ResearchJob(val id: String, val status: String, val revision: Long, val counts: Counts,
    val steps: List<Step>, val stopReason: String?) {
    val polls get() = status in listOf("QUEUED", "RUNNING", "PAUSING")
    val cancelled get() = status == "CANCELLING" || status == "CANCELLED"
    fun allows(action: String) = when (action) {
        "pause" -> status == "QUEUED" || status == "RUNNING"
        "resume" -> status == "PAUSED"
        "cancel" -> polls || status == "PAUSED"
        else -> false
    }
}

internal data class Counts(val requests: Int, val plannedSteps: Int, val completedSteps: Int, val failedSteps: Int,
    val skippedSteps: Int, val works: Int, val sources: Int, val resultSeq: Long, val eventSeq: Long)
internal data class Step(val id: String, val provider: String, val round: Int, val outcome: String?)
internal data class Record(val title: String, val provider: String, val authors: List<String>?,
    val catalogueUrl: String?, val isbns: List<String>?, val firstPublishedYear: Int?)
internal data class Evidence(val sourceId: String, val level: String, val record: Record,
    val verifiedBy: Map<String, String>?)
internal data class ResultRow(val seq: Long, val workId: String, val evidence: Evidence)
internal data class EventRow(val seq: Long, val type: String, val status: String, val stepId: String?,
    val outcome: String?, val resultCount: Int?)
internal data class ResearchPage<T>(val rows: List<T>, val next: Long, val more: Boolean)

internal class ResearchError(val code: String, val transient: Boolean = false, val uncertain: Boolean = false) :
    Exception(code)

internal val jobIdPattern = Regex("[0-9a-f]{64}")

internal class ResearchApi(private val mcp: McpApiClient) {
    private val client = mcp.httpClient.newBuilder().followRedirects(false).followSslRedirects(false)
        .retryOnConnectionFailure(false).callTimeout(12, TimeUnit.SECONDS).build()

    suspend fun create(account: ResearchAccount, body: ResearchStart) = job(request(account, "/jobs", body))
    suspend fun get(account: ResearchAccount, id: String) = job(request(account, path(id)), id)
    suspend fun action(account: ResearchAccount, id: String, body: ResearchAction) =
        job(request(account, "${path(id)}/actions", body), id)
    suspend fun results(account: ResearchAccount, id: String, cursor: Long): ResearchPage<ResultRow> =
        page(account, id, "results", cursor, ResultRow::class.java) {
            require(it.workId.isNotBlank() && it.evidence.sourceId.isNotBlank())
            require(it.evidence.record.title.isNotBlank())
            it.seq
        }
    suspend fun events(account: ResearchAccount, id: String, cursor: Long): ResearchPage<EventRow> =
        page(account, id, "events", cursor, EventRow::class.java) { it.seq }

    private fun path(id: String): String {
        require(jobIdPattern.matches(id))
        return "/jobs/$id"
    }

    private fun job(payload: JsonObject, expected: String? = null): ResearchJob = decode {
        val raw = payload.getAsJsonObject("job")
        val counts = raw.getAsJsonObject("counts")
        require(listOf("requests", "plannedSteps", "completedSteps", "failedSteps", "skippedSteps",
            "works", "sources", "resultSeq", "eventSeq").all { counts[it].asLong >= 0 })
        val job = mcp.gson.fromJson(raw, ResearchJob::class.java)
        require(jobIdPattern.matches(job.id) && (expected == null || expected == job.id))
        require(job.revision > 0 && job.status in listOf("QUEUED", "RUNNING", "PAUSING", "PAUSED",
            "CANCELLING", "CANCELLED", "COMPLETED", "FAILED"))
        requireNotNull(job.steps)
        job
    }

    private suspend fun <T> page(account: ResearchAccount, id: String, name: String, cursor: Long,
        type: Class<T>, sequence: (T) -> Long): ResearchPage<T> {
        val payload = request(account, "${path(id)}/$name?afterSeq=$cursor&limit=50")
        return decode {
            require(payload["revision"].asLong > 0)
            val items = payload.getAsJsonArray("items")
            require(items.size() <= 50)
            var expected = cursor
            val rows = items.map {
                mcp.gson.fromJson(it, type).also { row -> require(sequence(row) == ++expected) }
            }
            val next = payload["nextAfterSeq"].asLong
            val hasMore = payload["hasMore"].asBoolean
            require(next == expected && (!hasMore || next > cursor))
            ResearchPage(rows, next, hasMore)
        }
    }

    private suspend fun request(account: ResearchAccount, path: String, body: Any? = null): JsonObject {
        val req = mcp.buildRequest(account.url.toString(), "/api/research$path", account.device, account.token,
            method = if (body == null) "GET" else "POST", jsonBody = body?.let(mcp.gson::toJson))
            .newBuilder().header("Cache-Control", "no-store").build()
        return suspendCancellableCoroutine { result ->
            val call = client.newCall(req)
            result.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) =
                    result.resumeWithException(ResearchError("OFFLINE", transient = true, uncertain = true))

                override fun onResponse(call: Call, response: Response) {
                    try {
                        result.resume(response.use {
                            val source = it.body?.source()
                            if (source?.request(2L * 1024 * 1024 + 1) == true) throw ResearchError("PROTOCOL", uncertain = true)
                            val raw = source?.readUtf8().orEmpty()
                            val obj = runCatching { mcp.gson.fromJson(raw, JsonObject::class.java) }.getOrNull()
                            if (!it.isSuccessful) throw failure(it.code, obj)
                            decode { require(obj?.get("ok")?.asBoolean == true); checkNotNull(obj) }
                        })
                    } catch (_: IOException) {
                        result.resumeWithException(ResearchError("OFFLINE", transient = true, uncertain = true))
                    } catch (error: ResearchError) {
                        result.resumeWithException(error)
                    }
                }
            })
        }
    }

    private fun failure(status: Int, payload: JsonObject?): ResearchError {
        val code = runCatching { payload?.get("code")?.asString }.getOrNull()
        return when {
            status == 401 || status == 403 -> ResearchError("AUTH")
            status == 404 && code == "JOB_NOT_FOUND" -> ResearchError(code)
            status in listOf(404, 405, 501) -> ResearchError("UNSUPPORTED")
            status >= 500 || status == 408 || status == 429 -> ResearchError("SERVER", true, true)
            status == 400 -> ResearchError("INVALID_INPUT")
            status == 409 && code != null -> ResearchError(code)
            else -> ResearchError("PROTOCOL", uncertain = true)
        }
    }

    private inline fun <T> decode(block: () -> T): T = try {
        block()
    } catch (_: RuntimeException) {
        throw ResearchError("PROTOCOL", uncertain = true)
    }
}
