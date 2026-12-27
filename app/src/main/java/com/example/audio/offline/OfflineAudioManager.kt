package com.example.audio.offline

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import com.example.audio.EdgeChapterChunkPlan
import com.example.audio.EdgeChapterPlanner
import com.example.audio.EdgeSentenceCue
import com.example.audio.cleanup.SpeechTextPipeline
import com.example.data.local.AppDatabase
import com.example.data.local.AppPreferences
import com.example.data.local.ChapterContentFingerprint
import com.example.data.local.OfflineAudioPackageEntity
import com.example.data.local.OfflineDownloadTaskEntity
import com.example.data.local.UserPreferencesRepository
import com.example.data.network.ChapterAudioCueDto
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

data class SynthesizedChunkResult(
    val audioBytes: ByteArray,
    val durationMs: Long,
    val cues: List<EdgeSentenceCue> = emptyList()
)

data class ResolvedOfflineChapter(
    val entity: OfflineAudioPackageEntity,
    val manifest: OfflineAudioManifest,
    val directory: File
) {
    fun chunkFile(chunkIndex: Int): File {
        val entry = manifest.chunks.first { it.chunkIndex == chunkIndex }
        return File(directory, entry.fileName)
    }

    fun allCues(): List<ChapterAudioCueDto> {
        val out = ArrayList<ChapterAudioCueDto>()
        for (c in manifest.chunks) {
            out.addAll(c.cues)
        }
        return out
    }
}

/**
 * Manages persistent offline audiobook pre-generation, integrity verification,
 * task queue persistence & crash recovery, and zero-network playback resolution.
 *
 * Guarantees:
 * - Zero side-effects on reading progress, current book, bookmarks, or listening stats.
 * - Never deletes user-saved offline packages during temporary cache cleanups.
 * - Atomic chunk writes with SHA-256 verification and single-chunk repair.
 * - Content-hash + spoken-hash + voice + engine + prosody matching (never chapter index alone).
 */
class OfflineAudioManager(
    private val context: Context,
    private val database: AppDatabase,
    private val preferences: UserPreferencesRepository,
    private val chunkSynthesizer: suspend (chunk: EdgeChapterChunkPlan, voiceId: String, prefs: AppPreferences) -> SynthesizedChunkResult,
    private val wifiAvailableProvider: () -> Boolean = { isWifiConnected(context) },
    private val availableBytesProvider: (File) -> Long = { it.usableSpace },
    private val maxConcurrency: Int = 2,
    private val customScope: CoroutineScope? = null,
    private val chapterContentLoader: (suspend (bookId: String, chapterIndex: Int) -> Result<com.example.data.local.ChapterEntity>)? = null
) {
    private val scope = customScope ?: CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val pipeline = SpeechTextPipeline()
    private val concurrencySemaphore = Semaphore(maxConcurrency.coerceAtLeast(1))
    private val queueMutex = Mutex()
    private val activeJobs = ConcurrentHashMap<String, Job>()
    private val activeProtectedDirs = ConcurrentHashMap.newKeySet<String>()
    private val queuePaused = AtomicBoolean(false)

    fun getActiveProtectedPaths(): Set<String> = activeProtectedDirs.toSet()

    private val _isPaused = MutableStateFlow(false)
    val isPaused: StateFlow<Boolean> = _isPaused.asStateFlow()

    private val _activePlaybackPriority = MutableStateFlow(false)
    val activePlaybackPriority: StateFlow<Boolean> = _activePlaybackPriority.asStateFlow()

    private val _lastNotice = MutableStateFlow<String?>(null)
    val lastNotice: StateFlow<String?> = _lastNotice.asStateFlow()

    val tasksFlow: Flow<List<OfflineDownloadTaskEntity>> = database.offlineAudioDao().observeAllTasks()
    val packagesFlow: Flow<List<OfflineAudioPackageEntity>> = database.offlineAudioDao().observeAllPackages()

    /**
     * Optional multi-voice plan hook populated by Phase C.
     * Returns custom (chunks, voiceIdPerChunk, roleMapJson) when multi-voice is active for the chapter.
     */
    @Volatile
    var multiVoicePlanHook: (suspend (bookId: String, chapterIndex: Int, rawTitle: String, rawParagraphs: List<String>, prefs: AppPreferences) -> Triple<List<EdgeChapterChunkPlan>, Map<Int, String>, String?>)? = null

    /**
     * Purely local, zero-AI signature provider used at playback lookup time so changing a
     * character's voice invalidates stale multi-voice offline packages immediately.
     */
    @Volatile
    var multiVoiceSignatureProvider: (suspend (bookId: String, chapterIndex: Int, rawTitle: String, rawParagraphs: List<String>, prefs: AppPreferences) -> String?)? = null

    private data class PooledChunkMeta(
        val sha256: String,
        val byteLength: Long,
        val durationMs: Long,
        val cues: List<ChapterAudioCueDto>
    )

    private val poolGson = com.google.gson.Gson()

    private fun chunkPoolDir(bookId: String): File =
        File(File(OfflineAudioStorage.rootDir(context), OfflineAudioStorage.sanitizeSegment(bookId)), "_chunk_pool")

    private fun chunkPoolKey(
        chunkVoice: String,
        engineType: String,
        speechPitch: Int,
        prosodySig: String,
        text: String
    ): String {
        val raw = "pool_v1|$chunkVoice|$engineType|$speechPitch|$prosodySig|$text"
        return OfflineAudioStorage.sha256Hex(raw.toByteArray(Charsets.UTF_8)).take(24)
    }

    private fun tryReuseFromPool(
        bookId: String,
        poolKey: String,
        pkgDir: File,
        fileName: String,
        globalOffsetMs: Long,
        chunk: EdgeChapterChunkPlan,
        chunkVoice: String
    ): OfflineChunkManifest? {
        return runCatching {
            val poolDir = chunkPoolDir(bookId)
            val audioFile = File(poolDir, "$poolKey.mp3")
            val metaFile = File(poolDir, "$poolKey.meta.json")
            if (!audioFile.exists() || !metaFile.exists() || audioFile.length() == 0L) return null
            val meta = poolGson.fromJson(metaFile.readText(Charsets.UTF_8), PooledChunkMeta::class.java)
                ?: return null
            if (audioFile.length() != meta.byteLength) return null
            val actualSha = OfflineAudioStorage.sha256Hex(audioFile)
            if (actualSha != meta.sha256) return null
            val bytes = audioFile.readBytes()
            val (writtenFile, sha) = OfflineAudioStorage.writeChunkAtomically(
                dir = pkgDir,
                fileName = fileName,
                bytes = bytes,
                availableBytesProvider = availableBytesProvider
            )
            val dur = meta.durationMs.coerceAtLeast(100L)
            val shiftedCues = if (meta.cues.isNotEmpty()) {
                meta.cues.map { c ->
                    val s = (globalOffsetMs + c.startMs.coerceIn(0L, dur))
                    val e = (globalOffsetMs + c.endMs.coerceIn(c.startMs + 20L, dur.coerceAtLeast(c.startMs + 20L)))
                    c.copy(startMs = s, endMs = e)
                }
            } else {
                val firstSeg = chunk.segments.firstOrNull()
                listOf(
                    ChapterAudioCueDto(
                        startMs = globalOffsetMs,
                        endMs = globalOffsetMs + dur,
                        text = chunk.text,
                        paragraphIndex = firstSeg?.rawParagraphIndex ?: chunk.paragraphIndices.firstOrNull(),
                        charStart = firstSeg?.spokenStartInParagraph,
                        charEnd = chunk.segments.lastOrNull()?.spokenEndInParagraph
                    )
                )
            }
            OfflineChunkManifest(
                chunkIndex = chunk.chunkIndex,
                fileName = writtenFile.name,
                byteLength = writtenFile.length(),
                sha256 = sha,
                text = chunk.text,
                voiceId = chunkVoice,
                paragraphIndices = chunk.paragraphIndices,
                spokenStartInParagraph = chunk.segments.firstOrNull()?.spokenStartInParagraph ?: 0,
                spokenEndInParagraph = chunk.segments.lastOrNull()?.spokenEndInParagraph ?: 0,
                rawStartInParagraph = chunk.segments.firstOrNull()?.rawStartInParagraph ?: 0,
                rawEndInParagraph = chunk.segments.lastOrNull()?.rawEndInParagraph ?: 0,
                estimatedDurationMs = dur,
                cues = shiftedCues
            )
        }.getOrNull()
    }

    private fun saveToPool(
        bookId: String,
        poolKey: String,
        bytes: ByteArray,
        sha: String,
        dur: Long,
        relativeCues: List<ChapterAudioCueDto>
    ) {
        runCatching {
            val poolDir = chunkPoolDir(bookId).apply { mkdirs() }
            val audioFile = File(poolDir, "$poolKey.mp3")
            val metaFile = File(poolDir, "$poolKey.meta.json")
            val tmpAudio = File(poolDir, "$poolKey.mp3.tmp")
            val tmpMeta = File(poolDir, "$poolKey.meta.json.tmp")
            tmpAudio.writeBytes(bytes)
            if (audioFile.exists()) audioFile.delete()
            if (!tmpAudio.renameTo(audioFile)) {
                tmpAudio.copyTo(audioFile, overwrite = true)
                tmpAudio.delete()
            }
            val meta = PooledChunkMeta(
                sha256 = sha,
                byteLength = bytes.size.toLong(),
                durationMs = dur,
                cues = relativeCues
            )
            tmpMeta.writeText(poolGson.toJson(meta), Charsets.UTF_8)
            if (metaFile.exists()) metaFile.delete()
            if (!tmpMeta.renameTo(metaFile)) {
                tmpMeta.copyTo(metaFile, overwrite = true)
                tmpMeta.delete()
            }
        }
    }

    fun setActivePlaybackPriority(active: Boolean) {
        _activePlaybackPriority.value = active
    }

    /**
     * Restores interrupted RUNNING tasks back to QUEUED after process restart.
     * When [autoResume] is true, automatically schedules the queue without requiring user re-click.
     */
    suspend fun recoverAfterRestart(autoResume: Boolean = true): Int = withContext(Dispatchers.IO) {
        val resetCount = database.offlineAudioDao().resetRunningTasksToQueued()
        val hasQueued = database.offlineAudioDao().getAllTasksOnce().any { it.status == OfflineTaskStatus.QUEUED.name }
        if (resetCount > 0) {
            _lastNotice.value = "已恢复 $resetCount 个中断的离线任务"
        }
        if (autoResume && hasQueued && !_isPaused.value) {
            processQueueAsync()
        }
        resetCount
    }

    fun prosodySignatureFor(prefs: AppPreferences): String {
        if (prefs.ttsEngineType == com.example.data.local.TtsEngineType.LOCAL_NEURAL_TTS) {
            return OfflineAudioStorage.sha256Hex("pcm1|${prefs.localNeuralModelId}|${prefs.speechVoiceId}".toByteArray()).take(16)
        }
        val raw = "${prefs.edgeTtsStyle}|${"%.2f".format(prefs.edgeTtsStyleIntensity)}|${prefs.edgeTtsRatePercent}|${prefs.edgeTtsPitchHz}|${prefs.edgeTtsVolumePercent}|${"%.2f".format(prefs.ttsSpeechRate)}"
        return OfflineAudioStorage.sha256Hex(raw.toByteArray(Charsets.UTF_8)).take(16)
    }

    fun plannerVersionFor(prefs: AppPreferences, bookId: String = ""): String {
        val segSig = prefs.smartSegmentationConfig.configSignature()
        val cleanSig = if (prefs.textCleanupConfig.enabled) prefs.textCleanupConfig.configSignature(bookId) else ""
        val pronSig = if (prefs.pronunciationConfig.enabled) prefs.pronunciationConfig.configSignature(bookId) else ""
        val localTag = if (prefs.ttsEngineType == com.example.data.local.TtsEngineType.LOCAL_NEURAL_TTS) {
            "|ln:${prefs.localNeuralModelId}|pcm1"
        } else {
            ""
        }
        return "off_v1|$cleanSig|$pronSig|$segSig$localTag"
    }

    suspend fun enqueueChapters(
        bookId: String,
        chapterIndices: List<Int>,
        scopeType: OfflineTaskScope,
        wifiOnly: Boolean = true,
        autoStart: Boolean = true
    ): List<OfflineDownloadTaskEntity> = withContext(Dispatchers.IO) {
        val prefs = preferences.preferencesFlow.first()
        val configSig = "${prefs.ttsEngineType.name}|${prefs.speechVoiceId}|${prosodySignatureFor(prefs)}|${plannerVersionFor(prefs, bookId)}"
        val created = ArrayList<OfflineDownloadTaskEntity>()
        queueMutex.withLock {
            for (chIdx in chapterIndices.distinct().sorted()) {
                val chapter = database.chapterDao().getChapter(bookId, chIdx) ?: continue
                // Deduplicate identical active/queued/paused task for the same book + chapter + config
                val existing = database.offlineAudioDao().findActiveTask(bookId, chIdx, configSig)
                if (existing != null) {
                    created.add(existing)
                    continue
                }
                val task = OfflineDownloadTaskEntity(
                    taskId = "off_${UUID.randomUUID().toString().take(12)}",
                    bookId = bookId,
                    chapterIndex = chIdx,
                    chapterId = chapter.id,
                    chapterTitle = chapter.title,
                    scopeType = scopeType.name,
                    status = OfflineTaskStatus.QUEUED.name,
                    wifiOnly = wifiOnly,
                    progressCurrent = 0,
                    progressTotal = 0,
                    configSignature = configSig
                )
                database.offlineAudioDao().upsertTask(task)
                created.add(task)
            }
        }
        if (autoStart && !_isPaused.value) {
            processQueueAsync()
        }
        created
    }

    suspend fun enqueueNextN(bookId: String, startChapterIndex: Int, count: Int, wifiOnly: Boolean = true, autoStart: Boolean = true): List<OfflineDownloadTaskEntity> {
        val all = database.chapterDao().getAllChaptersOnce(bookId)
        val targets = all.map { it.chapterIndex }.filter { it >= startChapterIndex }.take(count.coerceAtLeast(1))
        return enqueueChapters(bookId, targets, OfflineTaskScope.NEXT_N, wifiOnly, autoStart)
    }

    suspend fun enqueueRange(bookId: String, startInclusive: Int, endInclusive: Int, wifiOnly: Boolean = true, autoStart: Boolean = true): List<OfflineDownloadTaskEntity> {
        val targets = (startInclusive..endInclusive).toList()
        return enqueueChapters(bookId, targets, OfflineTaskScope.RANGE, wifiOnly, autoStart)
    }

    suspend fun enqueueFullBook(bookId: String, wifiOnly: Boolean = true, autoStart: Boolean = true): List<OfflineDownloadTaskEntity> {
        val all = database.chapterDao().getAllChaptersOnce(bookId)
        return enqueueChapters(bookId, all.map { it.chapterIndex }, OfflineTaskScope.FULL_BOOK, wifiOnly, autoStart)
    }

    suspend fun pauseAll() = withContext(Dispatchers.IO) {
        queuePaused.set(true)
        _isPaused.value = true
        activeJobs.values.forEach { it.cancel() }
        activeJobs.clear()
        val tasks = database.offlineAudioDao().getAllTasksOnce()
        for (t in tasks) {
            if (t.status == OfflineTaskStatus.QUEUED.name || t.status == OfflineTaskStatus.RUNNING.name) {
                database.offlineAudioDao().updateTaskStatus(t.taskId, OfflineTaskStatus.PAUSED.name)
            }
        }
    }

    suspend fun resumeAll(autoStart: Boolean = true) = withContext(Dispatchers.IO) {
        queuePaused.set(false)
        _isPaused.value = false
        val tasks = database.offlineAudioDao().getAllTasksOnce()
        for (t in tasks) {
            if (t.status == OfflineTaskStatus.PAUSED.name) {
                database.offlineAudioDao().updateTaskStatus(t.taskId, OfflineTaskStatus.QUEUED.name)
            }
        }
        if (autoStart) {
            processQueueAsync()
        }
    }

    suspend fun cancelTask(taskId: String) = withContext(Dispatchers.IO) {
        activeJobs.remove(taskId)?.cancel()
        database.offlineAudioDao().updateTaskStatus(taskId, OfflineTaskStatus.CANCELLED.name)
    }

    suspend fun retryFailedTasks(autoStart: Boolean = true): Int = withContext(Dispatchers.IO) {
        val tasks = database.offlineAudioDao().getAllTasksOnce()
        var retried = 0
        for (t in tasks) {
            if (t.status == OfflineTaskStatus.FAILED.name) {
                database.offlineAudioDao().upsertTask(
                    t.copy(
                        status = OfflineTaskStatus.QUEUED.name,
                        errorMessage = null,
                        retryCount = t.retryCount + 1,
                        updatedAt = System.currentTimeMillis()
                    )
                )
                retried++
            }
        }
        if (retried > 0 && autoStart && !_isPaused.value) {
            processQueueAsync()
        }
        retried
    }

    fun processQueueAsync(): Job = scope.launch {
        processQueueSuspending()
    }

    /**
     * Runs all currently queued tasks honoring wifiOnly, pause, cancel, and bounded concurrency.
     * Callable directly in tests for deterministic awaiting.
     */
    suspend fun processQueueSuspending() = withContext(Dispatchers.IO) {
        val tasks = database.offlineAudioDao().getAllTasksOnce()
            .filter { it.status == OfflineTaskStatus.QUEUED.name }
        for (task in tasks) {
            if (queuePaused.get()) break
            if (task.wifiOnly && !wifiAvailableProvider()) {
                database.offlineAudioDao().updateTaskStatus(
                    task.taskId,
                    OfflineTaskStatus.PAUSED.name,
                    error = "仅 Wi-Fi 下载：当前无 Wi-Fi 连接"
                )
                continue
            }
            val effectivePermits = if (_activePlaybackPriority.value) 1 else maxConcurrency
            val job = scope.launch {
                concurrencySemaphore.withPermit {
                    if (effectivePermits == 1 && _activePlaybackPriority.value) {
                        // Cooperative yield when live playback has priority
                        kotlinx.coroutines.yield()
                    }
                    executeTask(task)
                }
            }
            activeJobs[task.taskId] = job
            job.join()
            activeJobs.remove(task.taskId)
        }
    }

    private suspend fun executeTask(task: OfflineDownloadTaskEntity) {
        try {
            if (queuePaused.get()) return
            database.offlineAudioDao().updateTaskStatus(task.taskId, OfflineTaskStatus.RUNNING.name)

            var chapter = database.chapterDao().getChapter(task.bookId, task.chapterIndex)
                ?: error("章节不存在：${task.bookId}#${task.chapterIndex}")
            var body = chapter.content.orEmpty()
            if (body.isBlank() && chapterContentLoader != null) {
                val loaded = chapterContentLoader.invoke(task.bookId, task.chapterIndex)
                if (loaded.isSuccess) {
                    chapter = loaded.getOrThrow()
                    body = chapter.content.orEmpty()
                }
            }
            val rawParagraphs = body.split("\n").map { it.trim() }.filter { it.isNotEmpty() }
            if (rawParagraphs.isEmpty()) {
                error("章节正文为空，无法离线生成")
            }

            val prefs = preferences.preferencesFlow.first()
            val prepared = pipeline.prepareChapter(
                rawTitle = chapter.title,
                rawParagraphs = rawParagraphs,
                config = prefs.textCleanupConfig,
                bookId = task.bookId,
                pronunciationConfig = prefs.pronunciationConfig,
                segmentationConfig = prefs.smartSegmentationConfig
            )
            val rawHash = ChapterContentFingerprint.compute(body).orEmpty()
            val spokenHash = prepared.spokenContentFingerprint.orEmpty()
            val voiceId = prefs.speechVoiceId.ifBlank { "zh-CN-XiaoxiaoNeural" }
            val plannerVer = plannerVersionFor(prefs, task.bookId)
            val prosodySig = prosodySignatureFor(prefs)

            val mvHook = multiVoicePlanHook
            val customPlan = mvHook?.invoke(task.bookId, task.chapterIndex, chapter.title, rawParagraphs, prefs)
            val chunks: List<EdgeChapterChunkPlan>
            val chunkVoiceMap: Map<Int, String>
            val roleMapJson: String?

            if (customPlan != null && customPlan.first.isNotEmpty()) {
                chunks = customPlan.first
                chunkVoiceMap = customPlan.second
                roleMapJson = customPlan.third
            } else {
                chunks = if (prepared.utteranceSegments.isNotEmpty()) {
                    EdgeChapterPlanner.buildPlanFromSegments(
                        segments = prepared.utteranceSegments,
                        prosodyRatePercent = prefs.edgeTtsRatePercent,
                        firstMaxChars = prefs.smartSegmentationConfig.firstChunkMaxChars,
                        secondMaxChars = prefs.smartSegmentationConfig.secondChunkMaxChars,
                        steadyMaxChars = prefs.smartSegmentationConfig.steadyChunkMaxChars
                    )
                } else {
                    EdgeChapterPlanner.buildPlan(prepared.spokenParagraphsAligned, prefs.edgeTtsRatePercent)
                }
                chunkVoiceMap = chunks.associate { it.chunkIndex to voiceId }
                roleMapJson = null
            }

            val mvSig = if (roleMapJson != null) OfflineAudioStorage.sha256Hex(roleMapJson.toByteArray(Charsets.UTF_8)).take(16) else ""
            val pkgKey = OfflineAudioStorage.buildPackageKey(
                bookId = task.bookId,
                rawContentHash = rawHash,
                spokenContentHash = spokenHash,
                engineType = prefs.ttsEngineType.name,
                voiceId = voiceId + (if (roleMapJson != null) "|mv" else ""),
                speechRate = prefs.ttsSpeechRate,
                speechPitch = prefs.edgeTtsPitchHz,
                plannerVersion = "$plannerVer|$prosodySig|$mvSig"
            )
            val pkgDir = OfflineAudioStorage.packageDir(context, task.bookId, pkgKey)
            activeProtectedDirs.add(pkgDir.absolutePath)
            try {
            val existingVerification = OfflineAudioStorage.verifyPackage(pkgDir, expectedChunkCount = chunks.size)
            val existingManifestChunks = existingVerification.manifest?.chunks?.associateBy { it.chunkIndex }.orEmpty()
            val validIndices = existingVerification.validChunks.toSet()

            val manifestChunks = ArrayList<OfflineChunkManifest>(chunks.size)
            var totalBytes = 0L
            var globalOffsetMs = 0L

            database.offlineAudioDao().upsertTask(
                task.copy(
                    status = OfflineTaskStatus.RUNNING.name,
                    progressCurrent = validIndices.size,
                    progressTotal = chunks.size,
                    updatedAt = System.currentTimeMillis()
                )
            )

            for (chunk in chunks) {
                if (queuePaused.get()) {
                    database.offlineAudioDao().updateTaskStatus(task.taskId, OfflineTaskStatus.PAUSED.name)
                    return
                }
                // Enforce wifiOnly BEFORE EVERY chunk (handles mid-chapter Wi-Fi -> cellular switch)
                if (task.wifiOnly && !wifiAvailableProvider()) {
                    database.offlineAudioDao().updateTaskStatus(
                        task.taskId,
                        OfflineTaskStatus.PAUSED.name,
                        error = "已切换至非 Wi-Fi 网络，任务已自动暂停"
                    )
                    return
                }
                val latestTask = database.offlineAudioDao().getTask(task.taskId)
                if (latestTask?.status == OfflineTaskStatus.CANCELLED.name) return

                val chunkVoice = chunkVoiceMap[chunk.chunkIndex] ?: voiceId
                val existingEntry = existingManifestChunks[chunk.chunkIndex]
                val canReuse = chunk.chunkIndex in validIndices &&
                    existingEntry != null &&
                    existingEntry.text == chunk.text &&
                    existingEntry.voiceId == chunkVoice

                val entry = if (canReuse && existingEntry != null) {
                    // Recompute cumulative cues offset so subsequent chunks stay aligned across chapter
                    val oldBase = existingEntry.cues.firstOrNull()?.startMs ?: 0L
                    val shiftedCues = if (oldBase == globalOffsetMs) {
                        existingEntry.cues
                    } else {
                        existingEntry.cues.map { c ->
                            val relS = (c.startMs - oldBase).coerceAtLeast(0L)
                            val relE = (c.endMs - oldBase).coerceAtLeast(relS + 20L)
                            c.copy(startMs = globalOffsetMs + relS, endMs = globalOffsetMs + relE)
                        }
                    }
                    existingEntry.copy(cues = shiftedCues)
                } else {
                    val ext = if (prefs.ttsEngineType == com.example.data.local.TtsEngineType.LOCAL_NEURAL_TTS) "wav" else "mp3"
                    val fileName = "chunk_${chunk.chunkIndex}.$ext"
                    val isCorruptRepair = existingEntry != null && chunk.chunkIndex !in validIndices
                    val poolKey = chunkPoolKey(chunkVoice, prefs.ttsEngineType.name, prefs.edgeTtsPitchHz, prosodySig, chunk.text)
                    val pooled = if (isCorruptRepair) null else tryReuseFromPool(
                        bookId = task.bookId,
                        poolKey = poolKey,
                        pkgDir = pkgDir,
                        fileName = fileName,
                        globalOffsetMs = globalOffsetMs,
                        chunk = chunk,
                        chunkVoice = chunkVoice
                    )
                    if (pooled != null) {
                        pooled
                    } else {
                        val synth = chunkSynthesizer(chunk, chunkVoice, prefs)
                        val (writtenFile, sha) = OfflineAudioStorage.writeChunkAtomically(
                            dir = pkgDir,
                            fileName = fileName,
                            bytes = synth.audioBytes,
                            availableBytesProvider = availableBytesProvider
                        )
                        val dur = synth.durationMs.coerceAtLeast(100L)
                        val relCues = if (synth.cues.isNotEmpty()) {
                            synth.cues.map { c ->
                                ChapterAudioCueDto(
                                    startMs = c.startMs.coerceIn(0L, dur),
                                    endMs = c.endMs.coerceIn(c.startMs + 20L, dur.coerceAtLeast(c.startMs + 20L)),
                                    text = c.text
                                )
                            }
                        } else {
                            val firstSeg = chunk.segments.firstOrNull()
                            listOf(
                                ChapterAudioCueDto(
                                    startMs = 0L,
                                    endMs = dur,
                                    text = chunk.text,
                                    paragraphIndex = firstSeg?.rawParagraphIndex ?: chunk.paragraphIndices.firstOrNull(),
                                    charStart = firstSeg?.spokenStartInParagraph,
                                    charEnd = chunk.segments.lastOrNull()?.spokenEndInParagraph
                                )
                            )
                        }
                        saveToPool(task.bookId, poolKey, synth.audioBytes, sha, dur, relCues)
                        val chunkCues = relCues.map { c ->
                            c.copy(startMs = globalOffsetMs + c.startMs, endMs = globalOffsetMs + c.endMs)
                        }
                        OfflineChunkManifest(
                            chunkIndex = chunk.chunkIndex,
                            fileName = writtenFile.name,
                            byteLength = writtenFile.length(),
                            sha256 = sha,
                            text = chunk.text,
                            voiceId = chunkVoice,
                            paragraphIndices = chunk.paragraphIndices,
                            spokenStartInParagraph = chunk.segments.firstOrNull()?.spokenStartInParagraph ?: 0,
                            spokenEndInParagraph = chunk.segments.lastOrNull()?.spokenEndInParagraph ?: 0,
                            rawStartInParagraph = chunk.segments.firstOrNull()?.rawStartInParagraph ?: 0,
                            rawEndInParagraph = chunk.segments.lastOrNull()?.rawEndInParagraph ?: 0,
                            estimatedDurationMs = dur,
                            cues = chunkCues
                        )
                    }
                }
                globalOffsetMs += entry.estimatedDurationMs
                totalBytes += entry.byteLength
                manifestChunks.add(entry)

                // Persist verifiable per-chunk checkpoint manifest so process death resumes cleanly
                val checkpointManifest = OfflineAudioManifest(
                    packageKey = pkgKey,
                    bookId = task.bookId,
                    chapterIndex = task.chapterIndex,
                    chapterTitle = chapter.title,
                    rawContentHash = rawHash,
                    spokenContentHash = spokenHash,
                    engineType = prefs.ttsEngineType.name,
                    voiceId = voiceId + (if (roleMapJson != null) "|mv" else ""),
                    speechRate = prefs.ttsSpeechRate,
                    speechPitch = prefs.edgeTtsPitchHz,
                    plannerVersion = plannerVer,
                    chunks = manifestChunks.toList(),
                    rawParagraphs = rawParagraphs,
                    rawContentText = body,
                    multiVoiceRoleMapJson = roleMapJson
                )
                OfflineAudioStorage.writeManifestAtomically(pkgDir, checkpointManifest)

                database.offlineAudioDao().upsertTask(
                    task.copy(
                        status = OfflineTaskStatus.RUNNING.name,
                        progressCurrent = manifestChunks.size,
                        progressTotal = chunks.size,
                        updatedAt = System.currentTimeMillis()
                    )
                )
            }

            val manifest = OfflineAudioManifest(
                packageKey = pkgKey,
                bookId = task.bookId,
                chapterIndex = task.chapterIndex,
                chapterTitle = chapter.title,
                rawContentHash = rawHash,
                spokenContentHash = spokenHash,
                engineType = prefs.ttsEngineType.name,
                voiceId = voiceId + (if (roleMapJson != null) "|mv" else ""),
                speechRate = prefs.ttsSpeechRate,
                speechPitch = prefs.edgeTtsPitchHz,
                plannerVersion = plannerVer,
                chunks = manifestChunks,
                rawParagraphs = rawParagraphs,
                rawContentText = body,
                multiVoiceRoleMapJson = roleMapJson
            )
            val mFile = OfflineAudioStorage.writeManifestAtomically(pkgDir, manifest)

            // Mark older packages for the same chapter as STALE (never delete silently)
            val oldPkgs = database.offlineAudioDao().getPackagesForBook(task.bookId)
                .filter { it.chapterIndex == task.chapterIndex && it.packageKey != pkgKey &&
                    it.engineType != "CRAFT_AUDIO" && it.status == OfflinePackageStatus.READY.name }
            for (old in oldPkgs) {
                database.offlineAudioDao().updatePackageStatus(old.packageKey, OfflinePackageStatus.STALE.name)
            }

            database.offlineAudioDao().upsertPackage(
                OfflineAudioPackageEntity(
                    packageKey = pkgKey,
                    bookId = task.bookId,
                    chapterIndex = task.chapterIndex,
                    chapterId = chapter.id,
                    chapterTitle = chapter.title,
                    rawContentHash = rawHash,
                    spokenContentHash = spokenHash,
                    engineType = prefs.ttsEngineType.name,
                    voiceId = manifest.voiceId,
                    speechRate = prefs.ttsSpeechRate,
                    speechPitch = prefs.edgeTtsPitchHz,
                    prosodySignature = prosodySig,
                    multiVoiceSignature = mvSig,
                    plannerVersion = plannerVer,
                    manifestPath = mFile.absolutePath,
                    directoryPath = pkgDir.absolutePath,
                    totalBytes = totalBytes,
                    chunkCount = manifestChunks.size,
                    status = OfflinePackageStatus.READY.name
                )
            )
            database.offlineAudioDao().upsertTask(
                task.copy(
                    status = OfflineTaskStatus.COMPLETED.name,
                    progressCurrent = chunks.size,
                    progressTotal = chunks.size,
                    errorMessage = null,
                    updatedAt = System.currentTimeMillis()
                )
            )
            } finally {
                activeProtectedDirs.remove(pkgDir.absolutePath)
            }
        } catch (ce: CancellationException) {
            if (queuePaused.get()) {
                database.offlineAudioDao().updateTaskStatus(task.taskId, OfflineTaskStatus.PAUSED.name)
            }
            throw ce
        } catch (t: Throwable) {
            database.offlineAudioDao().updateTaskStatus(
                task.taskId,
                OfflineTaskStatus.FAILED.name,
                error = t.message ?: "离线生成失败"
            )
        }
    }

    /**
     * Resolves a verified READY offline package matching exact raw + spoken fingerprints,
     * engine, voice, prosody, multi-voice signature, and planner version (never chapter index alone).
     */
    private fun matches(entity: OfflineAudioPackageEntity, manifest: OfflineAudioManifest): Boolean =
        manifest.bookId == entity.bookId && manifest.packageKey == entity.packageKey &&
            manifest.rawContentHash == entity.rawContentHash &&
            manifest.spokenContentHash == entity.spokenContentHash &&
            manifest.engineType == entity.engineType && manifest.voiceId == entity.voiceId &&
            manifest.plannerVersion == entity.plannerVersion &&
            manifest.speechPitch == entity.speechPitch &&
            manifest.rawParagraphs.isNotEmpty() &&
            ChapterContentFingerprint.computeFromParagraphs(manifest.rawParagraphs) == entity.rawContentHash

    private suspend fun savedCraft(bookId: String, chapterIndex: Int, chapterId: Long,
                                   liveHash: String?): ResolvedOfflineChapter? {
        val candidates = database.offlineAudioDao().getPackagesForBook(bookId)
            .filter { it.engineType == "CRAFT_AUDIO" && it.chapterIndex == chapterIndex &&
                it.status == OfflinePackageStatus.READY.name }
            .sortedByDescending { it.updatedAt }
        for (entry in candidates) {
            if (liveHash != null && liveHash != entry.rawContentHash) continue
            if (liveHash == null && (entry.chapterId <= 0 || entry.chapterId != chapterId)) continue
            val dir = File(entry.directoryPath)
            val verification = OfflineAudioStorage.verifyPackage(dir, entry.chunkCount)
            val manifest = verification.manifest
            if (verification.isComplete && manifest != null && matches(entry, manifest)) {
                return ResolvedOfflineChapter(entry, manifest, dir)
            }
        }
        return null
    }

    suspend fun resolveReadyPackage(
        bookId: String,
        rawContent: String,
        spokenContentHash: String,
        prefs: AppPreferences,
        isMultiVoice: Boolean = false,
        multiVoiceSignature: String = "",
        chapterTitle: String = "",
        chapterIndex: Int = -1
    ): ResolvedOfflineChapter? = withContext(Dispatchers.IO) {
        val rawHash = ChapterContentFingerprint.compute(rawContent).orEmpty()
        val voiceId = prefs.speechVoiceId.ifBlank { "zh-CN-XiaoxiaoNeural" } + (if (isMultiVoice) "|mv" else "")
        val plannerVer = plannerVersionFor(prefs, bookId)
        val prosodySig = prosodySignatureFor(prefs)
        val effectiveMvSig = if (!isMultiVoice) {
            ""
        } else if (multiVoiceSignature.isNotBlank()) {
            multiVoiceSignature
        } else {
            val paras = rawContent.split("\n").map { it.trim() }.filter { it.isNotEmpty() }
            multiVoiceSignatureProvider?.invoke(bookId, chapterIndex, chapterTitle, paras, prefs).orEmpty()
        }
        val entity = database.offlineAudioDao().findReadyPackage(
            bookId = bookId,
            rawHash = rawHash,
            spokenHash = spokenContentHash,
            engineType = prefs.ttsEngineType.name,
            voiceId = voiceId,
            speechPitch = prefs.edgeTtsPitchHz,
            prosodySignature = prosodySig,
            multiVoiceSignature = effectiveMvSig,
            plannerVersion = plannerVer
        ) ?: return@withContext null

        val dir = File(entity.directoryPath)
        val verification = OfflineAudioStorage.verifyPackage(dir, entity.chunkCount)
        val manifest = verification.manifest
        if (!verification.isComplete || manifest == null || !matches(entity, manifest) || entity.rawContentHash != rawHash) {
            database.offlineAudioDao().updatePackageStatus(entity.packageKey, OfflinePackageStatus.PARTIAL.name)
            return@withContext null
        }
        ResolvedOfflineChapter(entity, manifest, dir)
    }

    /**
     * Resolves a verified READY offline package BEFORE loading remote chapter content or triggering
     * silent remote pre-caching, guaranteeing true zero-network cold-start playback while strictly
     * verifying local chapter hash and multi-voice signature.
     */
    suspend fun resolveReadyPackageByChapter(
        bookId: String,
        chapterIndex: Int,
        prefs: AppPreferences,
        isMultiVoice: Boolean = false,
        multiVoiceSignature: String = ""
    ): ResolvedOfflineChapter? = withContext(Dispatchers.IO) {
        val liveChapter = database.chapterDao().getChapter(bookId, chapterIndex) ?: return@withContext null
        val liveBody = liveChapter.content
        val liveRawHash = ChapterContentFingerprint.compute(liveBody)
        if (!isMultiVoice && prefs.preferCloudChapterAudio) {
            savedCraft(bookId, chapterIndex, liveChapter.id, liveRawHash)?.let { return@withContext it }
        }

        val voiceId = prefs.speechVoiceId.ifBlank { "zh-CN-XiaoxiaoNeural" } + (if (isMultiVoice) "|mv" else "")
        val plannerVer = plannerVersionFor(prefs, bookId)
        val prosodySig = prosodySignatureFor(prefs)
        val effectiveMvSig = if (!isMultiVoice) {
            ""
        } else if (multiVoiceSignature.isNotBlank()) {
            multiVoiceSignature
        } else if (!liveBody.isNullOrBlank()) {
            val paras = liveBody.split("\n").map { it.trim() }.filter { it.isNotEmpty() }
            multiVoiceSignatureProvider?.invoke(bookId, chapterIndex, liveChapter.title, paras, prefs).orEmpty()
        } else {
            ""
        }

        val entity = database.offlineAudioDao().findReadyPackageByChapter(
            bookId = bookId,
            chapterIndex = chapterIndex,
            engineType = prefs.ttsEngineType.name,
            voiceId = voiceId,
            speechPitch = prefs.edgeTtsPitchHz,
            prosodySignature = prosodySig,
            multiVoiceSignature = effectiveMvSig,
            plannerVersion = plannerVer
        ) ?: return@withContext null

        // Verify live local chapter content hash matches offline package (prevents playing stale audio after re-import/edit)
        if (liveRawHash == null && (entity.chapterId <= 0 || entity.chapterId != liveChapter.id ||
            entity.chapterTitle != liveChapter.title)) return@withContext null
        if (liveRawHash != null && entity.rawContentHash != liveRawHash) {
            database.offlineAudioDao().updatePackageStatus(entity.packageKey, OfflinePackageStatus.STALE.name)
            return@withContext null
        }

        val dir = File(entity.directoryPath)
        val verification = OfflineAudioStorage.verifyPackage(dir, entity.chunkCount)
        val manifest = verification.manifest
        if (!verification.isComplete || manifest == null) {
            database.offlineAudioDao().updatePackageStatus(entity.packageKey, OfflinePackageStatus.PARTIAL.name)
            return@withContext null
        }
        if (!matches(entity, manifest)) {
            database.offlineAudioDao().updatePackageStatus(entity.packageKey, OfflinePackageStatus.STALE.name)
            return@withContext null
        }
        ResolvedOfflineChapter(entity, manifest.copy(chapterTitle = liveChapter.title, chapterIndex = chapterIndex), dir)
    }

    private fun isPathProtected(path: String, extraProtected: Set<String>): Boolean {
        val candidate = runCatching { File(path).canonicalPath }.getOrElse { File(path).absolutePath }
        val allProtected = activeProtectedDirs + extraProtected
        return allProtected.any { p ->
            val prot = runCatching { File(p).canonicalPath }.getOrElse { File(p).absolutePath }
            candidate == prot || candidate.startsWith(prot + File.separator) || prot.startsWith(candidate + File.separator)
        }
    }

    suspend fun deleteOfflinePackage(packageKey: String, protectedPaths: Set<String> = emptySet()): Boolean = withContext(Dispatchers.IO) {
        val entity = database.offlineAudioDao().getPackage(packageKey) ?: return@withContext false
        if (isPathProtected(entity.directoryPath, protectedPaths)) {
            _lastNotice.value = "该离线章节正在播放或生成中，已跳过删除"
            return@withContext false
        }
        File(entity.directoryPath).deleteRecursively()
        database.offlineAudioDao().deletePackage(packageKey)
        true
    }

    suspend fun deleteOfflineAudioForBook(bookId: String, protectedPaths: Set<String> = emptySet()): Boolean = withContext(Dispatchers.IO) {
        val pkgs = database.offlineAudioDao().getPackagesForBook(bookId)
        var skipped = false
        for (p in pkgs) {
            if (isPathProtected(p.directoryPath, protectedPaths)) {
                skipped = true
            } else {
                File(p.directoryPath).deleteRecursively()
                database.offlineAudioDao().deletePackage(p.packageKey)
            }
        }
        val bookDir = File(OfflineAudioStorage.rootDir(context), OfflineAudioStorage.sanitizeSegment(bookId))
        if (!skipped && !isPathProtected(bookDir.absolutePath, protectedPaths)) {
            bookDir.deleteRecursively()
            database.offlineAudioDao().deleteTasksForBook(bookId)
        } else if (skipped) {
            _lastNotice.value = "存在正在播放或生成中的离线章节，已保护未删除"
        }
        !skipped
    }

    /**
     * Copies an existing authorized local craft/cloud chapter audio file into persistent offline
     * storage with SHA-256 manifest verification so it plays with zero network later.
     */
    suspend fun saveAuthorizedCraftAudioOffline(
        bookId: String,
        chapterIndex: Int,
        prefs: AppPreferences
    ): Result<OfflineAudioPackageEntity> = withContext(Dispatchers.IO) {
        runCatching {
            val chapter = database.chapterDao().getChapter(bookId, chapterIndex)
                ?: error("章节不存在")
            val localPath = chapter.audioLocalPath?.takeIf { it.isNotBlank() }
                ?: error("当前章节暂无已授权本地成品音频")
            val sourceFile = File(localPath)
            if (!sourceFile.exists() || sourceFile.length() == 0L) {
                error("本地成品音频文件不存在或为空")
            }
            val body = chapter.content.orEmpty()
            require(body.isNotBlank()) { "请先加载正文再保存精制音频" }
            val rawParagraphs = body.split("\n").map { it.trim() }.filter { it.isNotEmpty() }
            val rawHash = ChapterContentFingerprint.compute(body).orEmpty()
            val prepared = pipeline.prepareChapter(
                rawTitle = chapter.title,
                rawParagraphs = rawParagraphs,
                config = prefs.textCleanupConfig,
                bookId = bookId,
                pronunciationConfig = prefs.pronunciationConfig,
                segmentationConfig = prefs.smartSegmentationConfig
            )
            val spokenHash = prepared.spokenContentFingerprint.orEmpty()
            val voiceId = chapter.audioVoiceLabel?.ifBlank { null } ?: "craft_audio"
            val plannerVer = plannerVersionFor(prefs, bookId)
            val prosodySig = prosodySignatureFor(prefs)
            val pkgKey = OfflineAudioStorage.buildPackageKey(
                bookId = bookId,
                rawContentHash = rawHash,
                spokenContentHash = spokenHash,
                engineType = "CRAFT_AUDIO",
                voiceId = voiceId,
                speechRate = prefs.ttsSpeechRate,
                speechPitch = prefs.edgeTtsPitchHz,
                plannerVersion = "$plannerVer|$prosodySig|craft"
            )
            val pkgDir = OfflineAudioStorage.packageDir(context, bookId, pkgKey)
            val bytes = sourceFile.readBytes()
            val (writtenFile, sha) = OfflineAudioStorage.writeChunkAtomically(
                dir = pkgDir,
                fileName = "chunk_0.mp3",
                bytes = bytes,
                availableBytesProvider = availableBytesProvider
            )
            val dur = chapter.audioDurationMs.coerceAtLeast(1000L)
            val chunk = OfflineChunkManifest(
                chunkIndex = 0,
                fileName = writtenFile.name,
                byteLength = writtenFile.length(),
                sha256 = sha,
                text = body.ifBlank { chapter.title },
                voiceId = voiceId,
                paragraphIndices = rawParagraphs.indices.toList(),
                estimatedDurationMs = dur,
                cues = listOf(
                    ChapterAudioCueDto(
                        startMs = 0L,
                        endMs = dur,
                        text = chapter.title,
                        paragraphIndex = 0
                    )
                )
            )
            val manifest = OfflineAudioManifest(
                packageKey = pkgKey,
                bookId = bookId,
                chapterIndex = chapterIndex,
                chapterTitle = chapter.title,
                rawContentHash = rawHash,
                spokenContentHash = spokenHash,
                engineType = "CRAFT_AUDIO",
                voiceId = voiceId,
                speechRate = prefs.ttsSpeechRate,
                speechPitch = prefs.edgeTtsPitchHz,
                plannerVersion = plannerVer,
                chunks = listOf(chunk),
                rawParagraphs = rawParagraphs,
                rawContentText = body
            )
            val mFile = OfflineAudioStorage.writeManifestAtomically(pkgDir, manifest)
            val entity = OfflineAudioPackageEntity(
                packageKey = pkgKey,
                bookId = bookId,
                chapterIndex = chapterIndex,
                chapterId = chapter.id,
                chapterTitle = chapter.title,
                rawContentHash = rawHash,
                spokenContentHash = spokenHash,
                engineType = "CRAFT_AUDIO",
                voiceId = voiceId,
                speechRate = prefs.ttsSpeechRate,
                speechPitch = prefs.edgeTtsPitchHz,
                prosodySignature = prosodySig,
                multiVoiceSignature = "",
                plannerVersion = plannerVer,
                manifestPath = mFile.absolutePath,
                directoryPath = pkgDir.absolutePath,
                totalBytes = writtenFile.length(),
                chunkCount = 1,
                status = OfflinePackageStatus.READY.name
            )
            database.offlineAudioDao().upsertPackage(entity)
            entity
        }
    }

    suspend fun calculateOfflineBytes(): Long = withContext(Dispatchers.IO) {
        OfflineAudioStorage.dirSizeBytes(OfflineAudioStorage.rootDir(context))
    }

    companion object {
        fun isWifiConnected(context: Context): Boolean {
            return runCatching {
                val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return false
                val network = cm.activeNetwork ?: return false
                val caps = cm.getNetworkCapabilities(network) ?: return false
                caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
                    caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)
            }.getOrDefault(false)
        }
    }
}
