package com.example.perf

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.hardware.display.DisplayManager
import android.os.Build
import android.os.Debug
import android.os.Handler
import android.os.HandlerThread
import android.os.Process
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import android.view.Display
import android.view.FrameMetrics
import android.view.Window
import androidx.annotation.Keep
import com.example.BuildConfig
import com.google.gson.GsonBuilder
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Local Android FrameMetrics + CPU + background-PSS cold-start animation collector.
 *
 * Security & overhead guarantees:
 * - Gated strictly on `BuildConfig.PERF_HARNESS_ENABLED` (false in production `release`,
 *   true in `debug` and non-debuggable R8 `benchmark`).
 * - Zero background telemetry, zero network calls, zero book titles/content or account data.
 * - Attaches `Window.OnFrameMetricsAvailableListener` immediately in `Activity.onCreate()`
 *   for external ADB cold-start trials and uses `Process.getStartElapsedRealtime()` as T0.
 * - Samples `Debug.getMemoryInfo()` ONLY on the dedicated background `HandlerThread` (never main thread).
 * - Strictly separates startup/pre-gesture setup frames from post-gesture animation frames via
 *   `FrameMetrics.INTENDED_VSYNC_TIMESTAMP` vs `gestureStartNs = System.nanoTime()`.
 * - Fails hard (`PERF_TRIAL_FAILED`) on missing fixtures, incomplete transitions, or insufficient frames;
 *   never fabricates synthetic frame durations.
 */
object ColdAnimPerfCollector {

    private const val TAG = "ColdAnimPerf"
    const val SCHEMA_VERSION = "1.1"
    const val DEFAULT_FIXTURE_ID = "v5-cold-anim-fixture-v1"
    const val MIN_POST_GESTURE_FRAMES = 5
    private const val PSS_SAMPLE_INTERVAL_MS = 75L

    const val EXTRA_SCENARIO = "perf_scenario"
    const val EXTRA_TRIAL_ID = "perf_trial_id"
    const val EXTRA_LAUNCH_MODE = "perf_launch_mode"
    const val EXTRA_AUTO_TRIGGER = "perf_auto_trigger"
    const val EXTRA_RUN_ID = "perf_run_id"
    const val EXTRA_ENV_TIER = "perf_environment_tier"
    const val EXTRA_EXTERNAL_ADB = "perf_external_adb"
    const val EXTRA_FIXTURE_ID = "perf_fixture_id"
    const val EXTRA_FIXTURE_BOOK_ID = "perf_fixture_book_id"

    val REQUIRED_SCENARIOS: List<String> = listOf(
        "book_detail",
        "read_3d",
        "listen_swipe",
        "search_back",
        "player_expand",
    )

    val EXPECTED_DURATION_MS: Map<String, Double> = mapOf(
        "book_detail" to 280.0,
        "read_3d" to 640.0,
        "listen_swipe" to 280.0,
        "search_back" to 180.0,
        "player_expand" to 280.0,
    )

    data class IntentLaunchConfig(
        val scenario: String,
        val trialId: String,
        val launchMode: String,
        val autoTrigger: Boolean,
        val runId: String,
        val environmentTier: String,
        val externalAdb: Boolean = false,
        val fixtureId: String = DEFAULT_FIXTURE_ID,
        val fixtureBookId: String? = null,
    )

    @Keep
    data class RecordedTrial(
        val trial_id: String,
        val force_stopped: Boolean,
        val measured_launch_through_gesture: Boolean,
        val frame_durations_ms: List<Double>,
        val total_frames_displayed: Int,
        val dropped_deadline_frames: Int,
        val first_presented_response_ms: Double,
        val launch_readiness_ms: Double,
        val process_cpu_ms: Double,
        val peak_pss_mb: Double,
        val transition_completed: Boolean = true,
        val actual_animation_duration_ms: Double = 0.0,
        val startup_frame_count: Int = 0,
        val setup_frame_count: Int = 0,
        val startup_cpu_ms: Double = 0.0,
        val gesture_cpu_ms: Double = 0.0,
        val gpu_durations_ms: List<Double> = emptyList(),
        val all_animation_scales_nominal: Boolean = true,
        val build_profile: String = "",
        val app_version_name: String = "",
        val app_version_code: Int = 0,
        val fixture_id: String = DEFAULT_FIXTURE_ID,
        val fixture_book_id: String? = null,
        val completion_verification: String = "observed_state",
    )

    data class CollectorStatus(
        val isRecording: Boolean = false,
        val activeScenario: String? = null,
        val isFreshProcess: Boolean = true,
        val coldCounts: Map<String, Int> = REQUIRED_SCENARIOS.associateWith { 0 },
        val warmCounts: Map<String, Int> = REQUIRED_SCENARIOS.associateWith { 0 },
        val lastMessage: String = "",
    )

    private val gson = GsonBuilder().setPrettyPrinting().create()

    @Volatile
    var processStartElapsedMs: Long = Process.getStartElapsedRealtime()
        private set

    @Volatile
    var launchReadinessElapsedMs: Long = -1L
        private set

    @Volatile
    private var isFreshProcessFlag: Boolean = true

    @Volatile
    private var processCreatePid: Int = -1

    @Volatile
    private var trialsRecordedInProcess: Int = 0

    @Volatile
    private var activeSession: ActiveTrialSession? = null

    private val _status = MutableStateFlow(CollectorStatus())
    val status: StateFlow<CollectorStatus> = _status.asStateFlow()

    private class ActiveTrialSession(
        val appContext: Context,
        val window: Window,
        val scenario: String,
        val trialId: String,
        val launchMode: String,
        val environmentTier: String,
        val fixtureId: String,
        val forceStopped: Boolean,
        val externalAdb: Boolean,
        val attachedAtOnCreate: Boolean,
        val refreshRateHz: Double,
        val periodNs: Long,
        val handlerThread: HandlerThread,
        val handler: Handler,
        val listener: Window.OnFrameMetricsAvailableListener,
        val sessionStartCpuMs: Long,
        @Volatile var pssSamplingActive: Boolean = true,
        var pssRunnable: Runnable? = null,
        var gestureStartNs: Long = -1L,
        var gestureStartCpuMs: Long = -1L,
        var firstResponseMs: Double = -1.0,
        var peakPssMb: Double = 0.0,
        val frameDurationsMs: MutableList<Double> = mutableListOf(),
        val gpuDurationsMs: MutableList<Double> = mutableListOf(),
        var startupFrameCount: Int = 0,
        var setupFrameCount: Int = 0,
        var totalFramesDisplayed: Int = 0,
        var droppedDeadlineFrames: Int = 0,
    )

    fun onProcessCreate(context: Context) {
        if (!BuildConfig.PERF_HARNESS_ENABLED) return
        processStartElapsedMs = Process.getStartElapsedRealtime()
        launchReadinessElapsedMs = -1L
        trialsRecordedInProcess = 0
        val currentPid = Process.myPid()
        isFreshProcessFlag = processCreatePid != currentPid
        processCreatePid = currentPid
    }

    fun markLaunchReady(activity: Activity) {
        if (launchReadinessElapsedMs < 0L) {
            launchReadinessElapsedMs = max(1L, SystemClock.elapsedRealtime() - processStartElapsedMs)
            runCatching { activity.reportFullyDrawn() }
        }
    }

    fun parseLaunchIntent(intent: Intent?): IntentLaunchConfig? {
        if (!BuildConfig.PERF_HARNESS_ENABLED || intent == null) return null
        val scenario = intent.getStringExtra(EXTRA_SCENARIO)?.trim().orEmpty()
        if (scenario !in REQUIRED_SCENARIOS) return null
        val launchMode = intent.getStringExtra(EXTRA_LAUNCH_MODE)?.trim()?.lowercase()
            ?.takeIf { it == "cold" || it == "warm" } ?: "cold"
        val trialId = intent.getStringExtra(EXTRA_TRIAL_ID)?.trim()
            ?.takeIf { it.isNotEmpty() } ?: "${scenario}_t00"
        val autoTrigger = intent.getBooleanExtra(EXTRA_AUTO_TRIGGER, true)
        val runId = intent.getStringExtra(EXTRA_RUN_ID)?.trim()
            ?.takeIf { it.isNotEmpty() } ?: "local-run"
        val envTier = intent.getStringExtra(EXTRA_ENV_TIER)?.trim()?.lowercase()
            ?.takeIf { it == "production" || it == "proxy" } ?: "production"
        val externalAdb = intent.getBooleanExtra(EXTRA_EXTERNAL_ADB, false)
        val fixtureId = intent.getStringExtra(EXTRA_FIXTURE_ID)?.trim()
            ?.takeIf { it.isNotEmpty() } ?: DEFAULT_FIXTURE_ID
        val fixtureBookId = intent.getStringExtra(EXTRA_FIXTURE_BOOK_ID)?.trim()
            ?.takeIf { it.isNotEmpty() }
        return IntentLaunchConfig(
            scenario = scenario,
            trialId = trialId,
            launchMode = launchMode,
            autoTrigger = autoTrigger,
            runId = runId,
            environmentTier = envTier,
            externalAdb = externalAdb,
            fixtureId = fixtureId,
            fixtureBookId = fixtureBookId,
        )
    }

    fun readRefreshRateHz(context: Context): Double {
        val dm = context.getSystemService(DisplayManager::class.java)
        val display = dm?.getDisplay(Display.DEFAULT_DISPLAY)
        val rate = display?.mode?.refreshRate?.toDouble()
            ?: display?.refreshRate?.toDouble()
            ?: 60.0
        return if (rate.isFinite() && rate in 30.0..240.0) rate else 60.0
    }

    fun readAnimationDurationScale(context: Context): Double {
        val raw = runCatching {
            Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f).toDouble()
        }.getOrDefault(1.0)
        return if (raw.isFinite()) raw else 1.0
    }

    fun readAllAnimationScalesNominal(context: Context): Boolean {
        val resolver = context.contentResolver
        val windowScale = runCatching {
            Settings.Global.getFloat(resolver, Settings.Global.WINDOW_ANIMATION_SCALE, 1f).toDouble()
        }.getOrDefault(1.0)
        val transitionScale = runCatching {
            Settings.Global.getFloat(resolver, Settings.Global.TRANSITION_ANIMATION_SCALE, 1f).toDouble()
        }.getOrDefault(1.0)
        val animatorScale = readAnimationDurationScale(context)
        return abs(windowScale - 1.0) <= 0.01 &&
            abs(transitionScale - 1.0) <= 0.01 &&
            abs(animatorScale - 1.0) <= 0.01
    }

    fun isColdEligibleNow(): Boolean = isFreshProcessFlag && trialsRecordedInProcess == 0

    fun currentBuildProfile(): String = when {
        BuildConfig.DEBUG -> "debug-preview-only"
        BuildConfig.PERF_HARNESS_ENABLED -> "benchmark-release"
        else -> "release"
    }

    fun hasActiveSessionFor(scenario: String, trialId: String): Boolean {
        val s = activeSession ?: return false
        return s.scenario == scenario && s.trialId == trialId
    }

    /**
     * Starts a measurement session.
     *
     * Cold classification (`force_stopped = true`, `launchMode = "cold"`) is granted ONLY when:
     * 1. Triggered by external ADB (`config.externalAdb == true`),
     * 2. Requested mode is `"cold"`,
     * 3. Attached immediately inside `Activity.onCreate()` (`fromActivityOnCreate == true`), AND
     * 4. Fresh OS process with zero prior trials recorded.
     *
     * Manual in-app triggers are ALWAYS forced to `warm` (`force_stopped = false`).
     */
    fun beginTrial(
        activity: Activity,
        config: IntentLaunchConfig,
        fromActivityOnCreate: Boolean,
    ): Boolean {
        if (!BuildConfig.PERF_HARNESS_ENABLED || config.scenario !in REQUIRED_SCENARIOS) return false
        if (activeSession != null) {
            failTrial("superseded_by_new_session")
        }

        val appCtx = activity.applicationContext
        val actualCold = config.externalAdb &&
            config.launchMode == "cold" &&
            fromActivityOnCreate &&
            isColdEligibleNow()
        val resolvedMode = if (actualCold) "cold" else "warm"
        val resolvedId = config.trialId.ifBlank { nextAutoTrialId(appCtx, resolvedMode, config.scenario) }
        val refreshRateHz = readRefreshRateHz(appCtx)
        val periodNs = (1_000_000_000.0 / refreshRateHz).toLong().coerceAtLeast(1L)

        val thread = HandlerThread("ColdAnimPerfMetrics").apply { start() }
        val handler = Handler(thread.looper)

        lateinit var session: ActiveTrialSession
        val listener = Window.OnFrameMetricsAvailableListener { _, frameMetrics, _ ->
            val totalNs = frameMetrics.getMetric(FrameMetrics.TOTAL_DURATION)
            if (totalNs <= 0L) return@OnFrameMetricsAvailableListener
            val intendedVsyncNs = extractIntendedVsyncNs(frameMetrics, totalNs)
            val deadlineNs = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val d = frameMetrics.getMetric(FrameMetrics.DEADLINE)
                if (d > 0L) d else periodNs
            } else {
                periodNs
            }
            val gpuNs = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                frameMetrics.getMetric(FrameMetrics.GPU_DURATION)
            } else {
                -1L
            }
            val totalMs = totalNs / 1_000_000.0

            synchronized(session) {
                val gStartNs = session.gestureStartNs
                if (gStartNs <= 0L || intendedVsyncNs < gStartNs) {
                    if (launchReadinessElapsedMs < 0L) {
                        session.startupFrameCount += 1
                    } else {
                        session.setupFrameCount += 1
                    }
                    return@synchronized
                }
                session.frameDurationsMs.add(round3(totalMs))
                if (gpuNs > 0L) {
                    session.gpuDurationsMs.add(round3(gpuNs / 1_000_000.0))
                }
                session.totalFramesDisplayed += 1
                if (totalNs > deadlineNs || (gpuNs > 0L && gpuNs > deadlineNs)) {
                    session.droppedDeadlineFrames += 1
                }
                if (session.firstResponseMs < 0.0) {
                    val presentEndNs = intendedVsyncNs + totalNs
                    val deltaMs = (presentEndNs - gStartNs) / 1_000_000.0
                    session.firstResponseMs = max(totalMs, deltaMs)
                }
            }
        }

        session = ActiveTrialSession(
            appContext = appCtx,
            window = activity.window,
            scenario = config.scenario,
            trialId = resolvedId,
            launchMode = resolvedMode,
            environmentTier = config.environmentTier,
            fixtureId = config.fixtureId,
            forceStopped = actualCold,
            externalAdb = config.externalAdb,
            attachedAtOnCreate = fromActivityOnCreate,
            refreshRateHz = refreshRateHz,
            periodNs = periodNs,
            handlerThread = thread,
            handler = handler,
            listener = listener,
            sessionStartCpuMs = Process.getElapsedCpuTime(),
        )

        val pssSampler = object : Runnable {
            override fun run() {
                if (!session.pssSamplingActive) return
                val pssMb = samplePssMb()
                synchronized(session) {
                    session.peakPssMb = max(session.peakPssMb, pssMb)
                }
                if (session.pssSamplingActive) {
                    handler.postDelayed(this, PSS_SAMPLE_INTERVAL_MS)
                }
            }
        }
        session.pssRunnable = pssSampler
        activeSession = session

        activity.window.addOnFrameMetricsAvailableListener(listener, handler)

        _status.value = _status.value.copy(
            isRecording = true,
            activeScenario = config.scenario,
            isFreshProcess = isColdEligibleNow(),
            lastMessage = "正在采集 ${config.scenario} ($resolvedMode / $resolvedId)",
        )
        return true
    }

    /**
     * Ultra-lightweight main-thread gesture boundary marker (zero Binder/PSS/I/O).
     * Starts background PSS polling here so pre-gesture startup CPU/readiness is not polluted.
     */
    fun markGestureTriggered() {
        val session = activeSession ?: return
        val nowNs = System.nanoTime()
        val nowCpuMs = Process.getElapsedCpuTime()
        var shouldStartPss = false
        synchronized(session) {
            if (session.gestureStartNs < 0L) {
                session.gestureStartNs = nowNs
                session.gestureStartCpuMs = nowCpuMs
                shouldStartPss = true
            }
        }
        if (shouldStartPss && session.pssSamplingActive) {
            session.pssRunnable?.let { session.handler.post(it) }
        }
    }

    fun failTrial(reason: String) {
        if (!BuildConfig.PERF_HARNESS_ENABLED) return
        val session = activeSession
        activeSession = null
        if (session != null) {
            stopSessionWorker(session)
            Log.e(
                TAG,
                "PERF_TRIAL_FAILED mode=${session.launchMode} scenario=${session.scenario} " +
                    "trial_id=${session.trialId} reason=$reason",
            )
            refreshCounts(
                session.appContext,
                message = "采集失败 ${session.scenario}: $reason",
            )
        } else {
            Log.e(TAG, "PERF_TRIAL_FAILED mode=unknown scenario=unknown trial_id=unknown reason=$reason")
        }
    }

    fun finishTrial(
        transitionCompleted: Boolean,
        actualAnimationDurationMs: Double,
        fixtureBookId: String? = null,
        completionVerification: String = "observed_state",
    ): File? {
        if (!BuildConfig.PERF_HARNESS_ENABLED) return null
        val session = activeSession ?: return null
        activeSession = null

        // Capture process CPU BEFORE stopping worker and taking teardown PSS sample
        val endCpuMs = Process.getElapsedCpuTime()
        stopSessionWorker(session)

        val failReason: String?
        val recorded: RecordedTrial? = synchronized(session) {
            val frames = session.frameDurationsMs.toList()
            when {
                !transitionCompleted -> {
                    failReason = "transition_incomplete"
                    null
                }
                session.environmentTier == "production" && completionVerification != "observed_state" -> {
                    failReason = "unverified_completion_in_production"
                    null
                }
                session.gestureStartNs <= 0L -> {
                    failReason = "gesture_not_triggered"
                    null
                }
                frames.size < MIN_POST_GESTURE_FRAMES -> {
                    failReason = "insufficient_frames_${frames.size}"
                    null
                }
                session.firstResponseMs <= 0.0 || !session.firstResponseMs.isFinite() -> {
                    failReason = "invalid_first_response"
                    null
                }
                !session.peakPssMb.isFinite() || session.peakPssMb <= 0.0 -> {
                    failReason = "missing_pss_sample"
                    null
                }
                else -> {
                    failReason = null
                    val launchMs = if (launchReadinessElapsedMs > 0L) {
                        launchReadinessElapsedMs.toDouble()
                    } else {
                        max(1.0, (SystemClock.elapsedRealtime() - processStartElapsedMs).toDouble())
                    }
                    val totalProcessCpuMs = if (session.forceStopped) {
                        max(1.0, endCpuMs.toDouble())
                    } else {
                        max(0.1, (endCpuMs - session.sessionStartCpuMs).toDouble())
                    }
                    val startupCpuMs = if (session.gestureStartCpuMs > 0L) {
                        if (session.forceStopped) {
                            max(0.0, session.gestureStartCpuMs.toDouble())
                        } else {
                            max(0.0, (session.gestureStartCpuMs - session.sessionStartCpuMs).toDouble())
                        }
                    } else {
                        0.0
                    }
                    val gestureCpuMs = if (session.gestureStartCpuMs > 0L) {
                        max(0.0, (endCpuMs - session.gestureStartCpuMs).toDouble())
                    } else {
                        0.0
                    }
                    val peakPss = session.peakPssMb
                    val measuredLaunchToGesture = if (session.forceStopped) {
                        session.attachedAtOnCreate && launchReadinessElapsedMs > 0L && session.gestureStartNs > 0L && transitionCompleted
                    } else {
                        session.gestureStartNs > 0L && transitionCompleted
                    }
                    val totalDisplayed = max(session.totalFramesDisplayed, frames.size)
                    RecordedTrial(
                        trial_id = session.trialId,
                        force_stopped = session.forceStopped,
                        measured_launch_through_gesture = measuredLaunchToGesture,
                        frame_durations_ms = frames,
                        total_frames_displayed = totalDisplayed,
                        dropped_deadline_frames = session.droppedDeadlineFrames.coerceIn(0, totalDisplayed),
                        first_presented_response_ms = round4(session.firstResponseMs),
                        launch_readiness_ms = round4(launchMs),
                        process_cpu_ms = round4(totalProcessCpuMs),
                        peak_pss_mb = round4(peakPss),
                        transition_completed = true,
                        actual_animation_duration_ms = round4(max(1.0, actualAnimationDurationMs)),
                        startup_frame_count = session.startupFrameCount,
                        setup_frame_count = session.setupFrameCount,
                        startup_cpu_ms = round4(startupCpuMs),
                        gesture_cpu_ms = round4(gestureCpuMs),
                        gpu_durations_ms = session.gpuDurationsMs.toList(),
                        all_animation_scales_nominal = readAllAnimationScalesNominal(session.appContext),
                        build_profile = currentBuildProfile(),
                        app_version_name = BuildConfig.VERSION_NAME,
                        app_version_code = BuildConfig.VERSION_CODE,
                        fixture_id = session.fixtureId,
                        fixture_book_id = fixtureBookId,
                        completion_verification = completionVerification,
                    )
                }
            }
        }

        if (recorded == null || failReason != null) {
            Log.e(
                TAG,
                "PERF_TRIAL_FAILED mode=${session.launchMode} scenario=${session.scenario} " +
                    "trial_id=${session.trialId} reason=${failReason ?: "unknown"}",
            )
            refreshCounts(
                session.appContext,
                message = "采集失败 ${session.scenario}: ${failReason ?: "unknown"}",
            )
            return null
        }

        val targetBaseDir = if (session.externalAdb) {
            session.appContext.getExternalFilesDir("perf_trials")
        } else {
            rootDir(session.appContext)
        }
        if (targetBaseDir == null) {
            Log.e(
                TAG,
                "PERF_TRIAL_FAILED mode=${session.launchMode} scenario=${session.scenario} " +
                    "trial_id=${session.trialId} reason=external_dir_unavailable",
            )
            refreshCounts(session.appContext, message = "外部存储不可用，无法写入 ADB 试验文件")
            return null
        }

        trialsRecordedInProcess += 1
        val outFile = File(File(File(targetBaseDir, session.launchMode), session.scenario), "${session.trialId}.json")
        outFile.parentFile?.mkdirs()
        outFile.writeText(gson.toJson(recorded), Charsets.UTF_8)
        Log.i(
            TAG,
            "PERF_TRIAL_DONE mode=${session.launchMode} scenario=${session.scenario} " +
                "trial_id=${session.trialId} frames=${recorded.frame_durations_ms.size} " +
                "dropped=${recorded.dropped_deadline_frames} duration_ms=${recorded.actual_animation_duration_ms} " +
                "fixture_book_id=${recorded.fixture_book_id ?: "none"} completion=${recorded.completion_verification} " +
                "file=${outFile.absolutePath}",
        )
        refreshCounts(
            session.appContext,
            message = "完成 ${session.scenario} (${session.launchMode}, ${recorded.frame_durations_ms.size} 帧)",
        )
        return outFile
    }

    fun exportRunJson(
        context: Context,
        launchMode: String,
        runId: String,
        environmentTier: String = "proxy",
        buildProfileOverride: String? = null,
        unitTestsPassed: Int = 0,
        unitTestsFailed: Int = 0,
        qualityGatesVerified: Boolean = false,
    ): String {
        val scenariosMap = linkedMapOf<String, Any>()
        val allRecordedTrials = mutableListOf<RecordedTrial>()
        for (sc in REQUIRED_SCENARIOS) {
            val dir = scenarioDir(context, launchMode, sc)
            val trials = dir.listFiles { f -> f.extension == "json" }
                ?.sortedBy { it.name }
                ?.mapNotNull { file ->
                    runCatching { gson.fromJson(file.readText(), RecordedTrial::class.java) }.getOrNull()
                }
                ?: emptyList()
            allRecordedTrials.addAll(trials)
            scenariosMap[sc] = mapOf(
                "expected_animation_duration_ms" to (EXPECTED_DURATION_MS[sc] ?: 300.0),
                "trials" to trials,
            )
        }

        val scale = readAnimationDurationScale(context)
        val allScalesNominal = readAllAnimationScalesNominal(context)
        val allCompletionsObserved = allRecordedTrials.isNotEmpty() && allRecordedTrials.all {
            it.completion_verification == "observed_state"
        }
        val transitionsIntact = allRecordedTrials.isNotEmpty() &&
            allRecordedTrials.all { it.transition_completed } &&
            allCompletionsObserved
        val uniqueFixtureBooks = allRecordedTrials.mapNotNull { it.fixture_book_id }.distinct()
        val payload = linkedMapOf<String, Any>(
            "schema_version" to SCHEMA_VERSION,
            "run_id" to runId,
            "build_profile" to (buildProfileOverride ?: currentBuildProfile()),
            "environment_tier" to environmentTier,
            "device_fingerprint" to Build.FINGERPRINT,
            "refresh_rate_hz" to round4(readRefreshRateHz(context)),
            "fixture_id" to DEFAULT_FIXTURE_ID,
            "launch_mode" to launchMode,
            "measurement_source" to if (environmentTier == "proxy") {
                "android_emulator_framemetrics"
            } else {
                "android_framemetrics"
            },
            "is_synthetic" to false,
            "app_version_name" to BuildConfig.VERSION_NAME,
            "app_version_code" to BuildConfig.VERSION_CODE,
            "quality_gates" to linkedMapOf<String, Any>(
                "animation_duration_scale" to round4(scale),
                "all_animation_scales_nominal" to allScalesNominal,
                "motion_enabled" to (scale > 0.0),
                "transitions_intact" to transitionsIntact,
                "unit_tests_passed" to unitTestsPassed,
                "unit_tests_failed" to unitTestsFailed,
                "visual_semantic_gates_passed" to (qualityGatesVerified && allCompletionsObserved),
                "quality_gates_verified" to (qualityGatesVerified && transitionsIntact),
            ),
            "scenarios" to scenariosMap,
        )
        if (uniqueFixtureBooks.size == 1) {
            payload["fixture_book_id"] = uniqueFixtureBooks.first()
        }
        return gson.toJson(payload)
    }

    fun clearAllRecordedTrials(context: Context) {
        if (!BuildConfig.PERF_HARNESS_ENABLED) return
        rootDir(context).deleteRecursively()
        refreshCounts(context, message = "已清空本地性能采样记录")
    }

    fun refreshCounts(context: Context, message: String? = null) {
        if (!BuildConfig.PERF_HARNESS_ENABLED) return
        val cold = REQUIRED_SCENARIOS.associateWith { sc ->
            scenarioDir(context, "cold", sc).listFiles { f -> f.extension == "json" }?.size ?: 0
        }
        val warm = REQUIRED_SCENARIOS.associateWith { sc ->
            scenarioDir(context, "warm", sc).listFiles { f -> f.extension == "json" }?.size ?: 0
        }
        _status.value = _status.value.copy(
            isRecording = activeSession != null,
            activeScenario = activeSession?.scenario,
            isFreshProcess = isColdEligibleNow(),
            coldCounts = cold,
            warmCounts = warm,
            lastMessage = message ?: _status.value.lastMessage,
        )
    }

    private fun stopSessionWorker(session: ActiveTrialSession) {
        session.pssSamplingActive = false
        session.pssRunnable?.let { session.handler.removeCallbacks(it) }
        runCatching { session.window.removeOnFrameMetricsAvailableListener(session.listener) }
        // Take one final PSS sample on the background worker before quitting it
        session.handler.post {
            val endPss = samplePssMb()
            synchronized(session) {
                session.peakPssMb = max(session.peakPssMb, endPss)
            }
        }
        session.handlerThread.quitSafely()
        runCatching { session.handlerThread.join(500L) }
    }

    private fun extractIntendedVsyncNs(frameMetrics: FrameMetrics, totalNs: Long): Long {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val intended = frameMetrics.getMetric(FrameMetrics.INTENDED_VSYNC_TIMESTAMP)
            if (intended > 0L) return intended
            val vsync = frameMetrics.getMetric(FrameMetrics.VSYNC_TIMESTAMP)
            if (vsync > 0L) return vsync
        }
        return (System.nanoTime() - totalNs).coerceAtLeast(0L)
    }

    private fun rootDir(context: Context): File {
        val base = context.getExternalFilesDir("perf_trials") ?: File(context.filesDir, "perf_trials")
        return base.apply { mkdirs() }
    }

    private fun scenarioDir(context: Context, launchMode: String, scenario: String): File =
        File(File(rootDir(context), launchMode), scenario)

    private fun nextAutoTrialId(context: Context, launchMode: String, scenario: String): String {
        val existing = scenarioDir(context, launchMode, scenario).listFiles { f -> f.extension == "json" }?.size ?: 0
        return "${scenario}_t${existing.toString().padStart(2, '0')}"
    }

    private fun samplePssMb(): Double {
        val info = Debug.MemoryInfo()
        Debug.getMemoryInfo(info)
        return info.totalPss / 1024.0
    }

    private fun round3(v: Double): Double = (v * 1000.0).roundToInt() / 1000.0
    private fun round4(v: Double): Double = (v * 10000.0).roundToInt() / 10000.0
}
