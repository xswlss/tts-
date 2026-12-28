package com.example.data.research

import android.util.AtomicFile
import com.google.gson.Gson
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.security.MessageDigest
import java.util.UUID

internal class ResearchStore(private val directory: File, private val gson: Gson) {
    private val lock = Mutex()

    suspend fun read(account: ResearchAccount): ResearchIndex = lock.withLock {
        withContext(Dispatchers.IO) {
            val file = file(account)
            try {
                val index = gson.fromJson(file.readFully().decodeToString(), ResearchIndex::class.java)
                require(index.tasks.all { it.id == null || jobIdPattern.matches(it.id) })
                index
            } catch (_: FileNotFoundException) {
                if (file.baseFile.exists() || directory.isFile) throw ResearchError("LOCAL")
                ResearchIndex()
            } catch (_: Exception) {
                throw ResearchError("LOCAL")
            }
        }
    }

    suspend fun save(account: ResearchAccount, index: ResearchIndex) = lock.withLock {
        withContext(Dispatchers.IO) {
            val file = file(account)
            val bytes = gson.toJson(index).encodeToByteArray()
            try {
                val out = file.startWrite()
                try {
                    out.write(bytes)
                    out.fd.sync()
                    file.finishWrite(out)
                } catch (error: IOException) {
                    file.failWrite(out)
                    throw error
                }
                if (!file.readFully().contentEquals(bytes)) throw IOException("Research journal write failed")
            } catch (_: IOException) {
                throw ResearchError("LOCAL")
            }
        }
    }

    private fun file(account: ResearchAccount): AtomicFile {
        val scope = "${account.url}\n${account.device}"
        val key = MessageDigest.getInstance("SHA-256").digest(scope.encodeToByteArray())
            .joinToString("") { "%02x".format(it.toInt() and 255) }
        return AtomicFile(File(directory, "$key.json"))
    }
}

internal data class ResearchDetail(
    val job: ResearchJob,
    val sources: List<ResultRow> = emptyList(),
    val events: List<EventRow> = emptyList(),
    val resultCursor: Long = 0,
    val eventCursor: Long = 0,
    val drainedRevision: Long = 0
) {
    val ready get() = drainedRevision >= job.revision && resultCursor >= job.counts.resultSeq &&
        eventCursor >= job.counts.eventSeq
}

internal data class ResearchState(
    val issue: String? = null,
    val notice: String? = null,
    val busy: Boolean = false,
    val index: ResearchIndex = ResearchIndex(),
    val detail: ResearchDetail? = null
)

internal class ResearchSession(private val scope: CoroutineScope, private val account: ResearchAccount,
    private val api: ResearchApi, private val store: ResearchStore) {
    private val mutable = MutableStateFlow(ResearchState(busy = true))
    val state = mutable.asStateFlow()
    private var index = ResearchIndex()
    private var loaded = false
    private var operation: Job? = null
    private var polling: Job? = null

    fun open() = operate { synchronize() }

    fun create(intent: ResearchIntent) {
        if (!loaded || !intent.valid || state.value.issue == "AUTH") return
        operate {
            val task = ResearchTask(ResearchStart(newId(), intent))
            save(index.copy(selected = task.key, tasks = listOf(task) + index.tasks))
            send(task)
            refresh()
        }
    }

    fun select(key: String) {
        if (index.tasks.none { it.key == key } || key == index.selected || state.value.issue == "AUTH") return
        operate {
            save(index.copy(selected = key))
            current()?.let { send(it) }
            refresh()
        }
    }

    fun control(action: String) {
        val task = current() ?: return
        val id = task.id ?: return
        if (task.pending != null || state.value.detail?.job?.allows(action) != true) return
        operate {
            // The worker may checkpoint between polls. Read a fresh revision before journaling the action.
            val latest = api.get(account, id)
            show(latest)
            if (latest.allows(action)) {
                val next = task.copy(pending = ResearchAction(newId(), latest.revision, action))
                save(index.update(next))
                send(next)
            } else {
                mutable.update { it.copy(notice = "INVALID_TRANSITION") }
            }
            refresh()
        }
    }

    private fun operate(block: suspend () -> Unit) {
        if (operation?.isActive == true) return
        mutable.update { it.copy(busy = true, issue = null, notice = null) }
        operation = scope.launch {
            polling?.cancelAndJoin()
            var reconnect = false
            try {
                block()
            } catch (error: ResearchError) {
                fail(error)
                reconnect = error.transient && state.value.detail?.job?.cancelled != true
            } finally {
                mutable.update { it.copy(busy = false) }
            }
            if (mutable.value.issue == null || reconnect) poll(reconnect)
        }
    }

    private suspend fun synchronize() {
        if (!loaded) {
            index = store.read(account)
            loaded = true
        }
        for (task in index.tasks) send(task)
        refresh()
        publish()
    }

    private suspend fun send(task: ResearchTask) {
        try {
            if (task.id == null) {
                val job = api.create(account, task.start)
                save(index.update(task.copy(id = job.id)))
                if (task.key == index.selected) show(job)
            } else if (task.pending != null) {
                val job = api.action(account, task.id, task.pending)
                save(index.update(task.copy(pending = null)))
                if (task.key == index.selected) show(job)
            }
        } catch (error: ResearchError) {
            if (error.uncertain || error.code in listOf("AUTH", "UNSUPPORTED", "LOCAL")) throw error
            if (task.id == null) {
                val rest = index.tasks.filterNot { it.key == task.key }
                save(index.copy(selected = if (index.selected == task.key) rest.firstOrNull()?.key else index.selected,
                    tasks = rest))
            } else {
                save(index.update(task.copy(pending = null)))
            }
            mutable.update { it.copy(notice = error.code) }
        }
    }

    private fun poll(reconnect: Boolean) {
        polling = scope.launch {
            var recovering = reconnect
            var failures = 0
            while (recovering || mutable.value.detail?.job?.polls == true) {
                delay((2_000L shl failures).coerceAtMost(30_000))
                try {
                    if (recovering) synchronize() else refresh()
                    mutable.update { it.copy(issue = null) }
                    failures = 0
                    recovering = false
                } catch (error: ResearchError) {
                    fail(error)
                    if (!error.transient || ++failures >= 5 || mutable.value.detail?.job?.cancelled == true) break
                    recovering = true
                }
            }
        }
    }

    private suspend fun refresh() {
        val id = current()?.id ?: return
        val job = api.get(account, id)
        show(job)
        val previous = checkNotNull(mutable.value.detail)
        if (previous.drainedRevision == 0L || !job.polls || job.counts.resultSeq > previous.resultCursor) {
            drain(previous.resultCursor, job.counts.resultSeq, { api.results(account, id, it) }) { page ->
                detail { it.copy(sources = (it.sources + page.rows).associateBy { row -> row.evidence.sourceId }.values.toList(),
                    resultCursor = page.next) }
            }
        }
        if (previous.drainedRevision == 0L || !job.polls || job.counts.eventSeq > previous.eventCursor) {
            drain(previous.eventCursor, job.counts.eventSeq, { api.events(account, id, it) }) { page ->
                detail { it.copy(events = it.events + page.rows, eventCursor = page.next) }
            }
        }
        detail { it.copy(drainedRevision = job.revision) }
    }

    private suspend fun <T> drain(initial: Long, target: Long, read: suspend (Long) -> ResearchPage<T>,
        publish: (ResearchPage<T>) -> Unit) {
        var cursor = initial
        repeat(32) {
            val page = read(cursor)
            publish(page)
            cursor = page.next
            if (!page.more) {
                if (cursor < target) throw ResearchError("PROTOCOL")
                return
            }
        }
        throw ResearchError("PROTOCOL")
    }

    private fun show(job: ResearchJob) = mutable.update { old ->
        val detail = old.detail
        old.copy(detail = if (detail?.job?.id == job.id) detail.copy(job = job) else ResearchDetail(job))
    }

    private inline fun detail(transform: (ResearchDetail) -> ResearchDetail) =
        mutable.update { old -> old.copy(detail = old.detail?.let(transform)) }

    private suspend fun save(value: ResearchIndex) {
        store.save(account, value)
        index = value
        publish()
    }

    private fun publish() = mutable.update {
        it.copy(index = index, detail = it.detail?.takeIf { detail -> detail.job.id == current()?.id })
    }

    private fun fail(error: ResearchError) {
        if (error.code == "AUTH") {
            mutable.value = ResearchState(issue = error.code, busy = mutable.value.busy)
        } else {
            mutable.update { it.copy(issue = error.code) }
            publish()
        }
    }

    private fun current() = index.tasks.firstOrNull { it.key == index.selected }
    private fun newId() = UUID.randomUUID().toString()
}
