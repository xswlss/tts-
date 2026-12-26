package com.example.audio

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.bluetooth.BluetoothA2dp
import android.bluetooth.BluetoothProfile
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.Uri
import android.os.Build
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import androidx.annotation.OptIn
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.SimpleBasePlayer
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import androidx.media3.session.MediaStyleNotificationHelper
import com.example.AiAudioBookApp
import com.example.MainActivity
import com.example.R
import com.example.data.local.UserPreferencesRepository
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.concurrent.TimeUnit
import kotlin.math.abs

private data class CoverArtwork(
    val cacheKey: String,
    val bitmap: Bitmap,
    val jpegBytes: ByteArray
)

@OptIn(UnstableApi::class)
class TtsPlaybackService : MediaSessionService() {

    companion object {
        const val CHANNEL_ID = "ai_audiobook_playback_channel"
        const val NOTIFICATION_ID = 4201
        const val ACTION_START_PLAYBACK = "com.example.action.START_PLAYBACK"
        const val ACTION_TOGGLE_PLAY = "com.example.action.TOGGLE_PLAY"
        const val ACTION_NEXT_CHAPTER = "com.example.action.NEXT_CHAPTER"
        const val ACTION_PREV_CHAPTER = "com.example.action.PREV_CHAPTER"
        const val ACTION_SEEK_BACK_15 = "com.example.action.SEEK_BACK_15"
        const val ACTION_SEEK_FWD_15 = "com.example.action.SEEK_FWD_15"
        const val ACTION_STOP = "com.example.action.STOP"

        private const val COVER_SIZE_PX = 512
        private const val MAX_COVER_CACHE = 8
    }

    private lateinit var controller: TtsPlaybackController
    private lateinit var preferences: UserPreferencesRepository
    private var mediaSession: MediaSession? = null
    private var bridgePlayer: TtsMediaBridgePlayer? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var audioManager: AudioManager? = null
    private var audioFocusRequest: AudioFocusRequest? = null
    private var connectivityManager: ConnectivityManager? = null
    private var wasPlayingBeforeFocusLoss = false
    internal var noisyReceiverRegistered = false
        private set
    internal var networkCallbackRegistered = false
        private set

    private val becomingNoisyReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            handleNoisyAudioIntent(intent)
        }
    }

    private val networkCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            if (::controller.isInitialized) {
                controller.onNetworkRestored()
            }
        }
    }

    internal fun handleNoisyAudioIntent(intent: Intent?) {
        if (!::controller.isInitialized || !controller.state.value.isPlaying) return
        val action = intent?.action ?: return
        val shouldPause = when (action) {
            AudioManager.ACTION_AUDIO_BECOMING_NOISY -> true
            BluetoothA2dp.ACTION_CONNECTION_STATE_CHANGED ->
                intent.getIntExtra(BluetoothProfile.EXTRA_STATE, -1) == BluetoothProfile.STATE_DISCONNECTED
            else -> false
        }
        if (shouldPause) {
            controller.pause()
        }
    }

    internal fun setControllerForTest(testController: TtsPlaybackController) {
        controller = testController
    }

    internal fun registerNoisyReceiverIfNeeded() {
        if (noisyReceiverRegistered) return
        val filter = IntentFilter().apply {
            addAction(AudioManager.ACTION_AUDIO_BECOMING_NOISY)
            addAction(BluetoothA2dp.ACTION_CONNECTION_STATE_CHANGED)
        }
        ContextCompat.registerReceiver(
            this,
            becomingNoisyReceiver,
            filter,
            ContextCompat.RECEIVER_NOT_EXPORTED
        )
        noisyReceiverRegistered = true
    }

    internal fun unregisterNoisyReceiverSafely() {
        if (!noisyReceiverRegistered) return
        runCatching { unregisterReceiver(becomingNoisyReceiver) }
        noisyReceiverRegistered = false
    }

    internal fun registerNetworkCallbackIfNeeded() {
        if (networkCallbackRegistered) return
        val cm = connectivityManager ?: (getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager)
            ?.also { connectivityManager = it }
            ?: return
        val request = NetworkRequest.Builder()
            .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .build()
        runCatching {
            cm.registerNetworkCallback(request, networkCallback)
            networkCallbackRegistered = true
        }
    }

    internal fun unregisterNetworkCallbackSafely() {
        if (!networkCallbackRegistered) return
        runCatching { connectivityManager?.unregisterNetworkCallback(networkCallback) }
        networkCallbackRegistered = false
    }

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private val coverHttpClient = OkHttpClient.Builder()
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(10, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()

    private val coverCache = LinkedHashMap<String, CoverArtwork>(MAX_COVER_CACHE + 1, 0.75f, true)
    private var currentCoverArtwork: CoverArtwork? = null
    private var activeCoverKey: String = ""
    private var coverLoadJob: Job? = null
    private var lastNotificationSignature: String = ""

    private val audioFocusChangeListener = AudioManager.OnAudioFocusChangeListener { focusChange ->
        when (focusChange) {
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT,
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> {
                if (controller.state.value.isPlaying) {
                    wasPlayingBeforeFocusLoss = true
                    controller.pause()
                }
            }
            AudioManager.AUDIOFOCUS_LOSS -> {
                wasPlayingBeforeFocusLoss = false
                controller.pause()
            }
            AudioManager.AUDIOFOCUS_GAIN -> {
                if (wasPlayingBeforeFocusLoss) {
                    wasPlayingBeforeFocusLoss = false
                    controller.resume()
                }
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        val app = application as AiAudioBookApp
        controller = app.playbackController
        preferences = app.preferences
        audioManager = getSystemService(Context.AUDIO_SERVICE) as AudioManager
        registerNoisyReceiverIfNeeded()
        registerNetworkCallbackIfNeeded()
        createNotificationChannel()

        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "AIFreeAudioBook::TtsWakeLock").apply {
            setReferenceCounted(false)
        }

        val player = TtsMediaBridgePlayer(controller)
        bridgePlayer = player
        mediaSession = MediaSession.Builder(this, player)
            .setId("ai_free_audiobook_session")
            .setSessionActivity(createOpenPlayerPendingIntent())
            .build()

        serviceScope.launch {
            controller.state.collect { state ->
                ensureCoverArtwork(state)
                bridgePlayer?.notifyExternalStateChanged(state, currentCoverArtwork)
                if (state.isPlaying) {
                    requestAudioFocus()
                    acquireWakeLock()
                } else {
                    releaseWakeLock()
                }
                if (state.isActive) {
                    postForegroundNotificationIfNeeded(state)
                }
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        super.onStartCommand(intent, flags, startId)
        when (intent?.action) {
            ACTION_TOGGLE_PLAY -> controller.togglePlayPause()
            ACTION_NEXT_CHAPTER -> controller.nextChapter()
            ACTION_PREV_CHAPTER -> controller.previousChapter()
            ACTION_SEEK_BACK_15 -> controller.stepAudioSeconds(-15)
            ACTION_SEEK_FWD_15 -> controller.stepAudioSeconds(15)
            ACTION_STOP -> {
                controller.stopAndDismiss()
                stopSelf()
                return START_NOT_STICKY
            }
        }
        val state = controller.state.value
        ensureCoverArtwork(state)
        postForegroundNotificationIfNeeded(state, force = true)
        return START_STICKY
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? = mediaSession

    /**
     * Override MediaSessionService's default notification posting so only ONE unified MediaStyle
     * notification (NOTIFICATION_ID = 4201) with full artwork & seekable MediaSession is ever posted.
     * Prevents dual-notification conflict on Honor MagicOS / HarmonyOS / HyperOS control centers.
     */
    override fun onUpdateNotification(session: MediaSession, startInForegroundRequired: Boolean) {
        val state = controller.state.value
        if (state.isActive || startInForegroundRequired) {
            postForegroundNotificationIfNeeded(state, force = startInForegroundRequired)
        }
    }

    private fun createOpenPlayerPendingIntent(): PendingIntent =
        PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
                putExtra("open_player", true)
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

    private fun ensureCoverArtwork(state: AudioPlaybackState) {
        val title = state.bookTitle.ifBlank { getString(R.string.app_name) }
        val author = state.bookAuthor
        val coverUrl = state.coverUrl?.trim().orEmpty()
        val key = "${state.bookId}|$coverUrl|$title|${state.coverColorSeed}"
        if (key == activeCoverKey && currentCoverArtwork != null) return
        activeCoverKey = key

        coverCache[key]?.let { cached ->
            currentCoverArtwork = cached
            bridgePlayer?.notifyExternalStateChanged(state, cached)
            postForegroundNotificationIfNeeded(state, force = true)
            return
        }

        // Immediately render a high-res procedural book cover so Honor Control Center NEVER shows a blank box
        val fallback = generateProceduralBookCover(key, title, author, state.coverColorSeed)
        currentCoverArtwork = fallback
        bridgePlayer?.notifyExternalStateChanged(state, fallback)

        if (coverUrl.isBlank()) {
            putCoverCache(key, fallback)
            return
        }

        coverLoadJob?.cancel()
        coverLoadJob = serviceScope.launch {
            val loaded = withContext(Dispatchers.IO) {
                loadRemoteOrLocalCover(key, coverUrl)
            }
            if (loaded != null) {
                putCoverCache(key, loaded)
                if (activeCoverKey == key) {
                    currentCoverArtwork = loaded
                    val latest = controller.state.value
                    bridgePlayer?.notifyExternalStateChanged(latest, loaded)
                    if (latest.isActive) {
                        postForegroundNotificationIfNeeded(latest, force = true)
                    }
                }
            } else {
                putCoverCache(key, fallback)
            }
        }
    }

    private fun putCoverCache(key: String, artwork: CoverArtwork) {
        coverCache[key] = artwork
        while (coverCache.size > MAX_COVER_CACHE) {
            val eldest = coverCache.keys.firstOrNull() ?: break
            coverCache.remove(eldest)
        }
    }

    private suspend fun loadRemoteOrLocalCover(cacheKey: String, rawUrl: String): CoverArtwork? = runCatching {
        val decoded: Bitmap? = when {
            rawUrl.startsWith("http://", ignoreCase = true) || rawUrl.startsWith("https://", ignoreCase = true) -> {
                val prefs = preferences.preferencesFlow.first()
                val reqBuilder = Request.Builder()
                    .url(rawUrl)
                    .header("User-Agent", "MewCP-AudioBook/1.0")
                val serverBase = prefs.mcpServerUrl.trim().trimEnd('/')
                if (serverBase.isNotBlank() && rawUrl.startsWith(serverBase, ignoreCase = true)) {
                    if (prefs.deviceId.isNotBlank()) reqBuilder.header("X-Device-Id", prefs.deviceId)
                    if (prefs.deviceToken.isNotBlank()) reqBuilder.header("X-Device-Token", prefs.deviceToken)
                }
                coverHttpClient.newCall(reqBuilder.build()).execute().use { resp ->
                    if (!resp.isSuccessful) null
                    else resp.body?.bytes()?.let { bytes ->
                        BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                    }
                }
            }
            rawUrl.startsWith("content://", ignoreCase = true) -> {
                contentResolver.openInputStream(Uri.parse(rawUrl))?.use { stream ->
                    BitmapFactory.decodeStream(stream)
                }
            }
            rawUrl.startsWith("file://", ignoreCase = true) -> {
                val path = Uri.parse(rawUrl).path
                if (!path.isNullOrBlank() && File(path).exists()) BitmapFactory.decodeFile(path) else null
            }
            File(rawUrl).exists() -> BitmapFactory.decodeFile(rawUrl)
            else -> null
        }

        val src = decoded ?: return null
        val squared = centerCropScale(src, COVER_SIZE_PX)
        if (squared !== src) src.recycle()
        CoverArtwork(
            cacheKey = cacheKey,
            bitmap = squared,
            jpegBytes = compressToJpeg(squared)
        )
    }.getOrNull()

    private fun centerCropScale(src: Bitmap, targetSize: Int): Bitmap {
        val w = src.width.coerceAtLeast(1)
        val h = src.height.coerceAtLeast(1)
        val side = minOf(w, h)
        val left = (w - side) / 2
        val top = (h - side) / 2
        val out = Bitmap.createBitmap(targetSize, targetSize, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        canvas.drawBitmap(
            src,
            Rect(left, top, left + side, top + side),
            Rect(0, 0, targetSize, targetSize),
            paint
        )
        return out
    }

    private fun generateProceduralBookCover(
        cacheKey: String,
        title: String,
        author: String,
        colorSeed: Int
    ): CoverArtwork {
        val palettes = arrayOf(
            intArrayOf(0xFF1F3A52.toInt(), 0xFF335C7D.toInt(), 0xFFE8C67A.toInt()),
            intArrayOf(0xFF5A2A27.toInt(), 0xFF8C433B.toInt(), 0xFFF2D0A4.toInt()),
            intArrayOf(0xFF234A3C.toInt(), 0xFF3B735E.toInt(), 0xFFE6D5B8.toInt()),
            intArrayOf(0xFF3A2E54.toInt(), 0xFF604E85.toInt(), 0xFFF0D49B.toInt()),
            intArrayOf(0xFF4A3728.toInt(), 0xFF7A5B42.toInt(), 0xFFF3DEC0.toInt()),
            intArrayOf(0xFF1E4359.toInt(), 0xFF2E6B8A.toInt(), 0xFFBCE0F5.toInt())
        )
        val idx = ((colorSeed % palettes.size) + palettes.size) % palettes.size
        val (topColor, bottomColor, accentColor) = palettes[idx]

        val bmp = Bitmap.createBitmap(COVER_SIZE_PX, COVER_SIZE_PX, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)

        val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = LinearGradient(
                0f, 0f, COVER_SIZE_PX.toFloat(), COVER_SIZE_PX.toFloat(),
                topColor, bottomColor, Shader.TileMode.CLAMP
            )
        }
        canvas.drawRect(0f, 0f, COVER_SIZE_PX.toFloat(), COVER_SIZE_PX.toFloat(), bgPaint)

        // Subtle book spine strip on the left
        val spinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(56, 0, 0, 0)
        }
        canvas.drawRect(0f, 0f, 34f, COVER_SIZE_PX.toFloat(), spinePaint)
        val spineHighlight = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(40, 255, 255, 255)
        }
        canvas.drawRect(34f, 0f, 38f, COVER_SIZE_PX.toFloat(), spineHighlight)

        // Inner decorative gold frame
        val framePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 3f
            color = accentColor
            alpha = 170
        }
        canvas.drawRoundRect(RectF(56f, 44f, COVER_SIZE_PX - 38f, COVER_SIZE_PX - 44f), 18f, 18f, framePaint)

        // Book title (multi-line centered)
        val titlePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textSize = if (title.length > 10) 44f else 54f
            typeface = Typeface.create(Typeface.SERIF, Typeface.BOLD)
            setShadowLayer(6f, 0f, 2f, Color.argb(120, 0, 0, 0))
        }
        val textWidth = COVER_SIZE_PX - 140
        val layout = StaticLayout.Builder.obtain(title, 0, title.length, titlePaint, textWidth)
            .setAlignment(Layout.Alignment.ALIGN_CENTER)
            .setMaxLines(4)
            .setLineSpacing(8f, 1.0f)
            .build()
        canvas.save()
        val topOffset = ((COVER_SIZE_PX - layout.height) / 2f - 24f).coerceAtLeast(76f)
        canvas.translate(80f, topOffset)
        layout.draw(canvas)
        canvas.restore()

        // Author footer
        val footerText = author.ifBlank { "喵CP书阁" }
        val authorPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = accentColor
            textSize = 26f
            textAlign = Paint.Align.CENTER
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL)
        }
        canvas.drawText(footerText.take(18), (COVER_SIZE_PX + 24) / 2f, COVER_SIZE_PX - 82f, authorPaint)

        return CoverArtwork(
            cacheKey = cacheKey,
            bitmap = bmp,
            jpegBytes = compressToJpeg(bmp)
        )
    }

    private fun compressToJpeg(bitmap: Bitmap): ByteArray {
        val out = ByteArrayOutputStream()
        bitmap.compress(Bitmap.CompressFormat.JPEG, 85, out)
        return out.toByteArray()
    }

    private fun postForegroundNotificationIfNeeded(state: AudioPlaybackState, force: Boolean = false) {
        val coverKey = currentCoverArtwork?.cacheKey ?: ""
        val sig = buildString {
            append(state.bookId).append('|')
            append(state.bookTitle).append('|')
            append(state.chapterIndex).append('|')
            append(state.chapterTitle).append('|')
            append(state.isPlaying).append('|')
            append(state.isBuffering).append('|')
            append(state.voiceDisplayName).append('|')
            append(state.activeSourceBadge).append('|')
            append(coverKey)
        }
        if (!force && sig == lastNotificationSignature) return
        lastNotificationSignature = sig

        val notification = buildNotification(state)
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(
                    NOTIFICATION_ID,
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK
                )
            } else {
                startForeground(NOTIFICATION_ID, notification)
            }
        }.onFailure {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            runCatching { nm.notify(NOTIFICATION_ID, notification) }
        }
    }

    private fun buildNotification(state: AudioPlaybackState): Notification {
        val openAppIntent = createOpenPlayerPendingIntent()

        val prevIntent = servicePendingIntent(ACTION_PREV_CHAPTER, 1)
        val back15Intent = servicePendingIntent(ACTION_SEEK_BACK_15, 4)
        val toggleIntent = servicePendingIntent(ACTION_TOGGLE_PLAY, 2)
        val fwd15Intent = servicePendingIntent(ACTION_SEEK_FWD_15, 5)
        val nextIntent = servicePendingIntent(ACTION_NEXT_CHAPTER, 3)

        val title = state.bookTitle.ifBlank { getString(R.string.app_name) }
        val chapterText = state.chapterTitle.ifBlank { "准备听书中…" }
        val sourceText = state.activeSourceBadge.takeIf { it.isNotBlank() } ?: state.voiceDisplayName
        val subtitle = "$chapterText · $sourceText"

        val builder = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle(title)
            .setContentText(subtitle)
            .setSubText(state.bookAuthor.takeIf { it.isNotBlank() })
            .setContentIntent(openAppIntent)
            .setOngoing(state.isPlaying)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setShowWhen(false)
            .setCategory(NotificationCompat.CATEGORY_TRANSPORT)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .addAction(android.R.drawable.ic_media_previous, "上一章", prevIntent)
            .addAction(android.R.drawable.ic_media_rew, "快退15秒", back15Intent)
            .addAction(
                if (state.isPlaying) android.R.drawable.ic_media_pause else android.R.drawable.ic_media_play,
                if (state.isPlaying) "暂停" else "播放",
                toggleIntent
            )
            .addAction(android.R.drawable.ic_media_ff, "快进15秒", fwd15Intent)
            .addAction(android.R.drawable.ic_media_next, "下一章", nextIntent)

        currentCoverArtwork?.bitmap?.let { coverBmp ->
            builder.setLargeIcon(coverBmp)
        }

        mediaSession?.let { session ->
            builder.setStyle(
                MediaStyleNotificationHelper.MediaStyle(session)
                    .setShowActionsInCompactView(0, 2, 4)
            )
        }
        return builder.build()
    }

    private fun servicePendingIntent(action: String, reqCode: Int): PendingIntent {
        val intent = Intent(this, TtsPlaybackService::class.java).apply { this.action = action }
        return PendingIntent.getService(
            this,
            reqCode,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                getString(R.string.notification_channel_playback),
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = getString(R.string.notification_channel_playback_desc)
                setShowBadge(false)
                setSound(null, null)
                enableVibration(false)
            }
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            nm.createNotificationChannel(channel)
        }
    }

    private fun acquireWakeLock() {
        runCatching {
            if (wakeLock?.isHeld == false) {
                wakeLock?.acquire(4 * 60 * 60 * 1000L) // 4h max safety timeout
            }
        }
    }

    private fun releaseWakeLock() {
        runCatching {
            if (wakeLock?.isHeld == true) {
                wakeLock?.release()
            }
        }
    }

    private fun requestAudioFocus() {
        val am = audioManager ?: return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val req = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build()
                )
                .setOnAudioFocusChangeListener(audioFocusChangeListener)
                .build()
            audioFocusRequest = req
            am.requestAudioFocus(req)
        } else {
            @Suppress("DEPRECATION")
            am.requestAudioFocus(
                audioFocusChangeListener,
                AudioManager.STREAM_MUSIC,
                AudioManager.AUDIOFOCUS_GAIN
            )
        }
    }

    private fun abandonAudioFocus() {
        val am = audioManager ?: return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            audioFocusRequest?.let { am.abandonAudioFocusRequest(it) }
        } else {
            @Suppress("DEPRECATION")
            am.abandonAudioFocus(audioFocusChangeListener)
        }
    }

    override fun onDestroy() {
        coverLoadJob?.cancel()
        unregisterNoisyReceiverSafely()
        unregisterNetworkCallbackSafely()
        releaseWakeLock()
        abandonAudioFocus()
        serviceScope.cancel()
        mediaSession?.release()
        mediaSession = null
        bridgePlayer = null
        coverCache.clear()
        super.onDestroy()
    }
}

@OptIn(UnstableApi::class)
private class TtsMediaBridgePlayer(
    private val controller: TtsPlaybackController
) : SimpleBasePlayer(Looper.getMainLooper()) {

    private var currentState: AudioPlaybackState = controller.state.value
    private var currentCover: CoverArtwork? = null

    // Extrapolation anchor so system Control Center advances smoothly at 60fps without spamming invalidateState()
    private var anchorPositionMs: Long = 0L
    private var anchorElapsedRealtimeMs: Long = SystemClock.elapsedRealtime()
    private var anchorSpeed: Float = 1.0f
    private var anchorPlaying: Boolean = false
    private var lastStructuralSig: String = ""

    private fun effectiveDurationMs(s: AudioPlaybackState): Long {
        if (s.playbackMode == AudioPlaybackMode.CHAPTER_AUDIO && s.audioDurationMs > 0L) {
            return s.audioDurationMs
        }
        if (s.paragraphs.isNotEmpty()) {
            return (s.paragraphs.size.toLong() * 10_000L).coerceAtLeast(10_000L)
        }
        return s.audioDurationMs.coerceAtLeast(0L)
    }

    private fun effectivePositionMs(s: AudioPlaybackState): Long {
        val dur = effectiveDurationMs(s)
        val raw = if (s.playbackMode == AudioPlaybackMode.CHAPTER_AUDIO && s.audioDurationMs > 0L) {
            s.audioPositionMs.coerceAtLeast(0L)
        } else {
            (s.currentParagraphIndex.coerceAtLeast(0).toLong() * 10_000L)
        }
        return if (dur > 0L) raw.coerceIn(0L, dur) else raw
    }

    private fun extrapolatedNowMs(): Long {
        if (!anchorPlaying) return anchorPositionMs
        val delta = (SystemClock.elapsedRealtime() - anchorElapsedRealtimeMs).coerceAtLeast(0L)
        return anchorPositionMs + (delta * anchorSpeed).toLong()
    }

    fun notifyExternalStateChanged(newState: AudioPlaybackState, cover: CoverArtwork?) {
        val dur = effectiveDurationMs(newState)
        val pos = effectivePositionMs(newState)
        val speed = newState.speechRate.coerceIn(0.5f, 3.0f)
        val playing = newState.isActive && newState.isPlaying && !newState.isBuffering

        val structuralSig = buildString {
            append(newState.isActive).append('|')
            append(newState.isPlaying).append('|')
            append(newState.isBuffering).append('|')
            append(newState.bookId).append('|')
            append(newState.bookTitle).append('|')
            append(newState.chapterIndex).append('|')
            append(newState.chapterTitle).append('|')
            append(newState.voiceDisplayName).append('|')
            append(newState.activeSourceBadge).append('|')
            append(dur).append('|')
            append(speed).append('|')
            append(cover?.cacheKey ?: "")
        }

        val posDriftMs = abs(pos - extrapolatedNowMs())
        val needsRefresh = structuralSig != lastStructuralSig || posDriftMs > 1_200L

        currentState = newState
        currentCover = cover

        if (needsRefresh) {
            lastStructuralSig = structuralSig
            anchorPositionMs = pos
            anchorElapsedRealtimeMs = SystemClock.elapsedRealtime()
            anchorSpeed = speed
            anchorPlaying = playing
            invalidateState()
        }
    }

    override fun getState(): State {
        val s = currentState
        val durMs = effectiveDurationMs(s)
        val isSeekable = durMs > 0L
        val speed = s.speechRate.coerceIn(0.5f, 3.0f)

        val commandsBuilder = Player.Commands.Builder()
            .addAll(
                Player.COMMAND_PLAY_PAUSE,
                Player.COMMAND_STOP,
                Player.COMMAND_SEEK_TO_NEXT,
                Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM,
                Player.COMMAND_SEEK_TO_PREVIOUS,
                Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM,
                Player.COMMAND_SEEK_BACK,
                Player.COMMAND_SEEK_FORWARD,
                Player.COMMAND_GET_CURRENT_MEDIA_ITEM,
                Player.COMMAND_GET_METADATA,
                Player.COMMAND_GET_TIMELINE,
                Player.COMMAND_SET_SPEED_AND_PITCH
            )
        if (isSeekable) {
            commandsBuilder.addAll(
                Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM,
                Player.COMMAND_SEEK_TO_DEFAULT_POSITION
            )
        }
        val commands = commandsBuilder.build()

        val titleText = s.bookTitle.ifBlank { "喵CP阅读" }
        val chapterText = s.chapterTitle.ifBlank { s.bookAuthor.ifBlank { "听书中" } }
        val voiceBadge = s.activeSourceBadge.takeIf { it.isNotBlank() } ?: s.voiceDisplayName
        val artistText = if (voiceBadge.isNotBlank()) "$chapterText · $voiceBadge" else chapterText

        val metaBuilder = MediaMetadata.Builder()
            .setTitle(titleText)
            .setDisplayTitle(titleText)
            .setSubtitle(chapterText)
            .setArtist(artistText)
            .setAlbumTitle(chapterText)
            .setMediaType(MediaMetadata.MEDIA_TYPE_AUDIO_BOOK_CHAPTER)
            .setIsBrowsable(false)
            .setIsPlayable(true)

        currentCover?.jpegBytes?.let { bytes ->
            metaBuilder.setArtworkData(bytes, MediaMetadata.PICTURE_TYPE_FRONT_COVER)
        }
        val metadata = metaBuilder.build()

        val itemBuilder = MediaItemData.Builder("book_${s.bookId}_${s.chapterIndex}")
            .setMediaItem(
                MediaItem.Builder()
                    .setMediaId("book_${s.bookId}_${s.chapterIndex}")
                    .setMediaMetadata(metadata)
                    .build()
            )
            .setMediaMetadata(metadata)
            .setIsSeekable(isSeekable)
            .setIsDynamic(false)

        if (durMs > 0L) {
            itemBuilder.setDurationUs(durMs * 1000L)
        } else {
            itemBuilder.setDurationUs(C.TIME_UNSET)
        }
        val item = itemBuilder.build()

        val playbackState = when {
            !s.isActive -> Player.STATE_IDLE
            s.isBuffering -> Player.STATE_BUFFERING
            else -> Player.STATE_READY
        }

        val clampedAnchor = if (durMs > 0L) anchorPositionMs.coerceIn(0L, durMs) else anchorPositionMs.coerceAtLeast(0L)
        val positionSupplier = if (anchorPlaying && playbackState == Player.STATE_READY) {
            PositionSupplier.getExtrapolating(clampedAnchor, speed)
        } else {
            PositionSupplier.getConstant(clampedAnchor)
        }

        return State.Builder()
            .setAvailableCommands(commands)
            .setPlayWhenReady(s.isPlaying, Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST)
            .setPlaybackState(playbackState)
            .setPlaybackParameters(PlaybackParameters(speed))
            .setSeekBackIncrementMs(15_000L)
            .setSeekForwardIncrementMs(15_000L)
            .setPlaylist(listOf(item))
            .setPlaylistMetadata(metadata)
            .setCurrentMediaItemIndex(0)
            .setContentPositionMs(positionSupplier)
            .build()
    }

    override fun handleSetPlayWhenReady(playWhenReady: Boolean): ListenableFuture<*> {
        if (playWhenReady) controller.resume() else controller.pause()
        return Futures.immediateVoidFuture()
    }

    override fun handleSetPlaybackParameters(playbackParameters: PlaybackParameters): ListenableFuture<*> {
        controller.setSpeechRateFromMediaSession(playbackParameters.speed)
        return Futures.immediateVoidFuture()
    }

    override fun handleStop(): ListenableFuture<*> {
        controller.pause()
        return Futures.immediateVoidFuture()
    }

    override fun handleSeek(
        mediaItemIndex: Int,
        positionMs: Long,
        seekCommand: Int
    ): ListenableFuture<*> {
        when (seekCommand) {
            Player.COMMAND_SEEK_TO_NEXT,
            Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM -> controller.nextChapter()
            Player.COMMAND_SEEK_TO_PREVIOUS,
            Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM -> controller.previousChapter()
            Player.COMMAND_SEEK_BACK -> controller.stepAudioSeconds(-15)
            Player.COMMAND_SEEK_FORWARD -> controller.stepAudioSeconds(15)
            Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM,
            Player.COMMAND_SEEK_TO_DEFAULT_POSITION -> {
                val target = if (positionMs == C.TIME_UNSET) 0L else positionMs.coerceAtLeast(0L)
                anchorPositionMs = target
                anchorElapsedRealtimeMs = SystemClock.elapsedRealtime()
                controller.seekFromMediaSession(target)
                invalidateState()
            }
        }
        return Futures.immediateVoidFuture()
    }
}
