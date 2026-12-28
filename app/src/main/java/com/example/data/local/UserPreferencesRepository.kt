package com.example.data.local

import android.annotation.SuppressLint
import android.content.Context
import android.media.MediaDrm
import android.os.Build
import android.provider.Settings
import com.example.audio.cleanup.PronunciationConfig
import com.example.audio.cleanup.SmartSegmentationConfig
import com.example.audio.multivoice.MultiVoiceConfig
import com.example.audio.cleanup.TextCleanupConfig
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.UUID

private val Context.appDataStore: DataStore<Preferences> by preferencesDataStore(
    name = "ai_free_audiobook_prefs"
)

data class AppPreferences(
    val darkMode: Boolean = false,
    val bookshelfGridMode: Boolean = true,
    // Reader settings
    val readerFontSizeSp: Float = 19f,
    val readerLineHeightMultiplier: Float = 1.65f,
    val readerFirstLineIndent: Boolean = true,
    val readerThemeMode: ReaderThemeMode = ReaderThemeMode.WARM_CREAM,
    val readerPageTurnMode: PageTurnMode = PageTurnMode.VERTICAL_SCROLL,
    val readerBrightness: Float = -1f,
    val readerEyeCareMode: Boolean = false,
    val readerFontStyle: ReaderFontStyle = ReaderFontStyle.SYSTEM,
    val readerBgTexture: ReaderBackgroundTexture = ReaderBackgroundTexture.NONE,
    val readerParagraphSpacingDp: Float = 12f,
    val readerHorizontalPaddingDp: Float = 20f,
    val txtChapterRegex: String = DEFAULT_TXT_CHAPTER_REGEX,
    val preCacheChapterCount: Int = 5,
    // TTS settings (Default: Built-in offline multi-speaker neural TTS powered by sherpa-onnx)
    val ttsEngineType: TtsEngineType = TtsEngineType.LOCAL_NEURAL_TTS,
    val localNeuralModelId: String = "vits-icefall-zh-aishell3",
    val localNeuralSpeakerId: Int = 10,
    val ttsSpeechRate: Float = 1.0f,
    val neuralVoiceId: String = "zh-CN-XiaoxiaoNeural",
    val edgeTtsStyle: String = EdgeTtsStylePreset.DEFAULT.name,
    val edgeTtsStyleIntensity: Float = 1.0f,
    val edgeTtsRatePercent: Int = 0,
    val edgeTtsPitchHz: Int = 0,
    val edgeTtsVolumePercent: Int = 0,
    val systemVoiceName: String = "",
    val azureApiKey: String = "",
    val azureRegion: String = "eastasia",
    val edgeProxyUrl: String = "",
    val edgeProxyApiKey: String = "",
    // Custom HTTP TTS & Cloud Audio Smart Scheduling
    val customTtsName: String = "自定义 HTTP TTS",
    val customTtsUrl: String = "",
    val customTtsMethod: String = "POST",
    val customTtsHeaders: String = "",
    val customTtsBodyTemplate: String = """{"text":"{{text}}","voice":"{{voice}}","speed":{{speed}}}""",
    val customTtsVoice: String = "default",
    val customTtsResponseFormat: String = "audio", // "audio" | "json_base64" | "json_hex" | "json_url"
    val customTtsJsonAudioField: String = "data.audio",
    val preferCloudChapterAudio: Boolean = true,
    val autoFallbackToSystemTts: Boolean = true,
    val audioPrefetchChapterCount: Int = 2,
    val cloudTtsModel: String = CloudTtsModels.QWEN3_TTS,
    val textCleanupConfig: TextCleanupConfig = TextCleanupConfig(),
    val pronunciationConfig: PronunciationConfig = PronunciationConfig(),
    val smartSegmentationConfig: SmartSegmentationConfig = SmartSegmentationConfig(),
    val multiVoiceConfig: MultiVoiceConfig = MultiVoiceConfig(),
    // Cloud server & per-device approval credentials
    val mcpServerUrl: String = "",
    val mcpAuthToken: String = "",
    val deviceId: String = "",
    val deviceName: String = "",
    val claimSecret: String = "",
    val deviceToken: String = "",
    val deviceApprovalStatus: String = "unregistered", // unregistered | pending | approved | rejected | revoked
    val pairingCode: String = "",
    val lastMcpSyncTime: Long = 0L,
    val hasSeededGuideBook: Boolean = false
) {
    /** Local speaker selection never overwrites the Edge/Azure voice name. */
    val speechVoiceId: String
        get() = if (ttsEngineType == TtsEngineType.LOCAL_NEURAL_TTS) {
            val count = com.example.audio.localneural.LocalNeuralModelCatalog.modelById(localNeuralModelId).numSpeakers
            "local_sid_${localNeuralSpeakerId.coerceIn(0, count - 1)}"
        } else neuralVoiceId

    val isCloudApproved: Boolean
        get() = mcpServerUrl.isNotBlank() &&
            deviceApprovalStatus == "approved" &&
            deviceId.isNotBlank() &&
            deviceToken.isNotBlank()

    companion object {
        const val DEFAULT_TXT_CHAPTER_REGEX =
            "^\\s*第[零一二三四五六七八九十百千万0-9]+[章回节卷集部篇].*$"
    }
}

data class DeviceIdentity(
    val deviceId: String,
    val claimSecret: String,
    val deviceName: String,
    val model: String,
    val hardwareFingerprint: String = ""
)

class UserPreferencesRepository(private val context: Context) {

    private object Keys {
        val DARK_MODE = booleanPreferencesKey("dark_mode")
        val BOOKSHELF_GRID = booleanPreferencesKey("bookshelf_grid")
        val FONT_SIZE = floatPreferencesKey("reader_font_size")
        val LINE_HEIGHT = floatPreferencesKey("reader_line_height")
        val FIRST_LINE_INDENT = booleanPreferencesKey("reader_first_line_indent")
        val READER_THEME = stringPreferencesKey("reader_theme")
        val PAGE_TURN_MODE = stringPreferencesKey("reader_page_turn_mode")
        val READER_BRIGHTNESS = floatPreferencesKey("reader_brightness")
        val READER_EYE_CARE = booleanPreferencesKey("reader_eye_care")
        val READER_FONT_STYLE = stringPreferencesKey("reader_font_style")
        val READER_BG_TEXTURE = stringPreferencesKey("reader_bg_texture")
        val READER_PARA_SPACING = floatPreferencesKey("reader_para_spacing_dp")
        val READER_H_PADDING = floatPreferencesKey("reader_h_padding_dp")
        val TXT_REGEX = stringPreferencesKey("txt_chapter_regex")
        val PRE_CACHE_COUNT = intPreferencesKey("pre_cache_chapter_count")

        val TTS_ENGINE = stringPreferencesKey("tts_engine")
        val LOCAL_NEURAL_MODEL_ID = stringPreferencesKey("local_neural_model_id")
        val LOCAL_NEURAL_SPEAKER_ID = intPreferencesKey("local_neural_speaker_id")
        val TTS_RATE = floatPreferencesKey("tts_rate")
        val NEURAL_VOICE_ID = stringPreferencesKey("neural_voice_id")
        val EDGE_TTS_STYLE = stringPreferencesKey("edge_tts_style")
        val EDGE_TTS_STYLE_INTENSITY = floatPreferencesKey("edge_tts_style_intensity")
        val EDGE_TTS_RATE_PERCENT = intPreferencesKey("edge_tts_rate_percent")
        val EDGE_TTS_PITCH_HZ = intPreferencesKey("edge_tts_pitch_hz")
        val EDGE_TTS_VOLUME_PERCENT = intPreferencesKey("edge_tts_volume_percent")
        val SYSTEM_VOICE_NAME = stringPreferencesKey("system_voice_name")
        val AZURE_KEY = stringPreferencesKey("azure_api_key")
        val AZURE_REGION = stringPreferencesKey("azure_region")
        val EDGE_PROXY_URL = stringPreferencesKey("edge_proxy_url")
        val EDGE_PROXY_KEY = stringPreferencesKey("edge_proxy_key")
        val CUSTOM_TTS_NAME = stringPreferencesKey("custom_tts_name")
        val CUSTOM_TTS_URL = stringPreferencesKey("custom_tts_url")
        val CUSTOM_TTS_METHOD = stringPreferencesKey("custom_tts_method")
        val CUSTOM_TTS_HEADERS = stringPreferencesKey("custom_tts_headers")
        val CUSTOM_TTS_BODY = stringPreferencesKey("custom_tts_body")
        val CUSTOM_TTS_VOICE = stringPreferencesKey("custom_tts_voice")
        val CUSTOM_TTS_FORMAT = stringPreferencesKey("custom_tts_format")
        val CUSTOM_TTS_JSON_FIELD = stringPreferencesKey("custom_tts_json_field")
        val PREFER_CLOUD_AUDIO = booleanPreferencesKey("prefer_cloud_chapter_audio")
        val AUTO_FALLBACK_SYSTEM = booleanPreferencesKey("auto_fallback_system_tts")
        val AUDIO_PREFETCH_COUNT = intPreferencesKey("audio_prefetch_chapter_count")
        val CLOUD_TTS_MODEL = stringPreferencesKey("cloud_tts_model")
        val TEXT_CLEANUP_CONFIG = stringPreferencesKey("text_cleanup_config_json")
        val PRONUNCIATION_CONFIG = stringPreferencesKey("pronunciation_config_json")
        val SMART_SEGMENTATION_CONFIG = stringPreferencesKey("smart_segmentation_config_json")
        val MULTI_VOICE_CONFIG = stringPreferencesKey("multi_voice_config_json")

        val MCP_URL = stringPreferencesKey("mcp_server_url")
        val MCP_TOKEN = stringPreferencesKey("mcp_auth_token")
        val DEVICE_ID = stringPreferencesKey("cloud_device_id")
        val DEVICE_NAME = stringPreferencesKey("cloud_device_name")
        val CLAIM_SECRET = stringPreferencesKey("cloud_claim_secret")
        val DEVICE_TOKEN = stringPreferencesKey("cloud_device_token")
        val DEVICE_STATUS = stringPreferencesKey("cloud_device_status")
        val PAIRING_CODE = stringPreferencesKey("cloud_pairing_code")
        val LAST_MCP_SYNC = longPreferencesKey("last_mcp_sync")
        val HAS_SEEDED_GUIDE_BOOK = booleanPreferencesKey("has_seeded_guide_book")
    }

    val preferencesFlow: Flow<AppPreferences> = context.appDataStore.data.map { prefs ->
        val defaultModel = "${Build.MANUFACTURER} ${Build.MODEL}".trim().ifBlank { "Android 手机" }
        AppPreferences(
            darkMode = prefs[Keys.DARK_MODE] ?: false,
            bookshelfGridMode = prefs[Keys.BOOKSHELF_GRID] ?: true,
            readerFontSizeSp = prefs[Keys.FONT_SIZE] ?: 19f,
            readerLineHeightMultiplier = prefs[Keys.LINE_HEIGHT] ?: 1.65f,
            readerFirstLineIndent = prefs[Keys.FIRST_LINE_INDENT] ?: true,
            readerThemeMode = prefs[Keys.READER_THEME]?.let {
                runCatching { ReaderThemeMode.valueOf(it) }.getOrNull()
            } ?: ReaderThemeMode.WARM_CREAM,
            readerPageTurnMode = prefs[Keys.PAGE_TURN_MODE]?.let {
                runCatching { PageTurnMode.valueOf(it) }.getOrNull()
            } ?: PageTurnMode.VERTICAL_SCROLL,
            readerBrightness = prefs[Keys.READER_BRIGHTNESS] ?: -1f,
            readerEyeCareMode = prefs[Keys.READER_EYE_CARE] ?: false,
            readerFontStyle = prefs[Keys.READER_FONT_STYLE]?.let {
                runCatching { ReaderFontStyle.valueOf(it) }.getOrNull()
            } ?: ReaderFontStyle.SYSTEM,
            readerBgTexture = prefs[Keys.READER_BG_TEXTURE]?.let {
                runCatching { ReaderBackgroundTexture.valueOf(it) }.getOrNull()
            } ?: ReaderBackgroundTexture.NONE,
            readerParagraphSpacingDp = (prefs[Keys.READER_PARA_SPACING] ?: 12f).coerceIn(4f, 24f),
            readerHorizontalPaddingDp = (prefs[Keys.READER_H_PADDING] ?: 20f).coerceIn(12f, 32f),
            txtChapterRegex = prefs[Keys.TXT_REGEX] ?: AppPreferences.DEFAULT_TXT_CHAPTER_REGEX,
            preCacheChapterCount = (prefs[Keys.PRE_CACHE_COUNT] ?: 5).coerceIn(1, 20),
            ttsEngineType = prefs[Keys.TTS_ENGINE]?.let {
                runCatching { TtsEngineType.valueOf(it) }.getOrNull()
            } ?: TtsEngineType.LOCAL_NEURAL_TTS,
            localNeuralModelId = prefs[Keys.LOCAL_NEURAL_MODEL_ID]?.takeIf { it.isNotBlank() }
                ?: "vits-icefall-zh-aishell3",
            localNeuralSpeakerId = (prefs[Keys.LOCAL_NEURAL_SPEAKER_ID] ?: 10).coerceIn(0, 200),
            ttsSpeechRate = (prefs[Keys.TTS_RATE] ?: 1.0f).coerceIn(0.5f, 3.0f),
            neuralVoiceId = prefs[Keys.NEURAL_VOICE_ID]?.takeUnless { it.startsWith("local_") || it.isBlank() } ?: "zh-CN-XiaoxiaoNeural",
            edgeTtsStyle = prefs[Keys.EDGE_TTS_STYLE] ?: EdgeTtsStylePreset.DEFAULT.name,
            edgeTtsStyleIntensity = (prefs[Keys.EDGE_TTS_STYLE_INTENSITY] ?: 1.0f).coerceIn(0.5f, 2.0f),
            edgeTtsRatePercent = (prefs[Keys.EDGE_TTS_RATE_PERCENT] ?: 0).coerceIn(-50, 100),
            edgeTtsPitchHz = (prefs[Keys.EDGE_TTS_PITCH_HZ] ?: 0).coerceIn(-40, 40),
            edgeTtsVolumePercent = (prefs[Keys.EDGE_TTS_VOLUME_PERCENT] ?: 0).coerceIn(-50, 50),
            systemVoiceName = prefs[Keys.SYSTEM_VOICE_NAME] ?: "",
            azureApiKey = prefs[Keys.AZURE_KEY] ?: "",
            azureRegion = prefs[Keys.AZURE_REGION] ?: "eastasia",
            edgeProxyUrl = prefs[Keys.EDGE_PROXY_URL] ?: "",
            edgeProxyApiKey = prefs[Keys.EDGE_PROXY_KEY] ?: "",
            customTtsName = prefs[Keys.CUSTOM_TTS_NAME] ?: "自定义 HTTP TTS",
            customTtsUrl = prefs[Keys.CUSTOM_TTS_URL] ?: "",
            customTtsMethod = prefs[Keys.CUSTOM_TTS_METHOD] ?: "POST",
            customTtsHeaders = prefs[Keys.CUSTOM_TTS_HEADERS] ?: "",
            customTtsBodyTemplate = prefs[Keys.CUSTOM_TTS_BODY]
                ?: """{"text":"{{text}}","voice":"{{voice}}","speed":{{speed}}}""",
            customTtsVoice = prefs[Keys.CUSTOM_TTS_VOICE] ?: "default",
            customTtsResponseFormat = prefs[Keys.CUSTOM_TTS_FORMAT] ?: "audio",
            customTtsJsonAudioField = prefs[Keys.CUSTOM_TTS_JSON_FIELD] ?: "data.audio",
            preferCloudChapterAudio = prefs[Keys.PREFER_CLOUD_AUDIO] ?: true,
            autoFallbackToSystemTts = prefs[Keys.AUTO_FALLBACK_SYSTEM] ?: true,
            audioPrefetchChapterCount = (prefs[Keys.AUDIO_PREFETCH_COUNT] ?: 2).coerceIn(1, 5),
            cloudTtsModel = prefs[Keys.CLOUD_TTS_MODEL]?.takeIf { it.isNotBlank() } ?: CloudTtsModels.QWEN3_TTS,
            textCleanupConfig = TextCleanupConfig.fromJson(prefs[Keys.TEXT_CLEANUP_CONFIG]),
            pronunciationConfig = PronunciationConfig.fromJson(prefs[Keys.PRONUNCIATION_CONFIG]),
            smartSegmentationConfig = SmartSegmentationConfig.fromJson(prefs[Keys.SMART_SEGMENTATION_CONFIG]),
            multiVoiceConfig = MultiVoiceConfig.fromJson(prefs[Keys.MULTI_VOICE_CONFIG]),
            mcpServerUrl = prefs[Keys.MCP_URL] ?: "",
            mcpAuthToken = prefs[Keys.MCP_TOKEN] ?: "",
            deviceId = prefs[Keys.DEVICE_ID] ?: "",
            deviceName = prefs[Keys.DEVICE_NAME]?.takeIf { it.isNotBlank() } ?: defaultModel,
            claimSecret = prefs[Keys.CLAIM_SECRET] ?: "",
            deviceToken = prefs[Keys.DEVICE_TOKEN] ?: "",
            deviceApprovalStatus = prefs[Keys.DEVICE_STATUS] ?: "unregistered",
            pairingCode = prefs[Keys.PAIRING_CODE] ?: "",
            lastMcpSyncTime = prefs[Keys.LAST_MCP_SYNC] ?: 0L,
            hasSeededGuideBook = prefs[Keys.HAS_SEEDED_GUIDE_BOOK] ?: false
        )
    }

    private fun computeWidevineHash(): String? {
        val widevineUuid = UUID.fromString("edef8ba9-79d6-4ace-a3c8-27dcd51d21ed")
        var drm: MediaDrm? = null
        return try {
            drm = MediaDrm(widevineUuid)
            val rawBytes = drm.getPropertyByteArray(MediaDrm.PROPERTY_DEVICE_UNIQUE_ID)
            if (rawBytes.isEmpty()) null else sha256HexBytes(rawBytes)
        } catch (_: Throwable) {
            null
        } finally {
            runCatching {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                    drm?.close()
                } else {
                    @Suppress("DEPRECATION")
                    drm?.release()
                }
            }
        }
    }

    @SuppressLint("HardwareIds")
    private fun computeStableAndroidIdentity(): Pair<String, String>? {
        // 1. Prefer hardware-backed Widevine MediaDrm ID (persists across uninstall, MagicOS SSAID resets & signing key changes)
        val widevineHash = computeWidevineHash()
        if (!widevineHash.isNullOrBlank()) {
            val stableDeviceId = "and_wv_${sha256Hex("wv_id|$widevineHash").take(16)}"
            val hwFingerprint = sha256Hex(
                "wv_fp|$widevineHash|${Build.BRAND}|${Build.MODEL}|${Build.BOARD}|${Build.HARDWARE}"
            )
            return stableDeviceId to hwFingerprint
        }

        // 2. Fallback to Settings.Secure.ANDROID_ID on devices/emulators without Widevine DRM
        val raw = runCatching {
            Settings.Secure.getString(context.contentResolver, Settings.Secure.ANDROID_ID)
        }.getOrNull()?.trim().orEmpty()
        if (raw.length < 8 || raw.equals("9774d56d682e549c", ignoreCase = true)) {
            return null
        }
        val stableDeviceId = "and_${sha256Hex("id|$raw").take(16)}"
        val hwFingerprint = sha256Hex(
            "fp|$raw|${Build.BRAND}|${Build.MODEL}|${Build.BOARD}|${Build.HARDWARE}"
        )
        return stableDeviceId to hwFingerprint
    }

    private fun sha256Hex(input: String): String =
        sha256HexBytes(input.toByteArray(Charsets.UTF_8))

    private fun sha256HexBytes(raw: ByteArray): String {
        val bytes = MessageDigest.getInstance("SHA-256").digest(raw)
        return buildString(bytes.size * 2) {
            for (b in bytes) {
                val i = b.toInt() and 0xFF
                if (i < 16) append('0')
                append(i.toString(16))
            }
        }
    }

    suspend fun ensureDeviceIdentity(customName: String? = null): DeviceIdentity {
        val current = preferencesFlow.first()
        val model = "${Build.MANUFACTURER} ${Build.MODEL}".trim().ifBlank { "Android" }
        val stablePair = computeStableAndroidIdentity()
        val resolvedId = when {
            current.isCloudApproved && current.deviceId.isNotBlank() -> current.deviceId
            stablePair != null -> stablePair.first
            current.deviceId.isNotBlank() -> current.deviceId
            else -> "and_${UUID.randomUUID().toString().replace("-", "").take(16)}"
        }
        val hwFingerprint = stablePair?.second.orEmpty()
        val resolvedSecret = current.claimSecret.ifBlank { generateRandomSecret(32) }
        val resolvedName = customName?.trim()?.takeIf { it.isNotBlank() }
            ?: current.deviceName.takeIf { it.isNotBlank() }
            ?: model

        if (resolvedId != current.deviceId || resolvedSecret != current.claimSecret || resolvedName != current.deviceName) {
            context.appDataStore.edit { prefs ->
                prefs[Keys.DEVICE_ID] = resolvedId
                prefs[Keys.CLAIM_SECRET] = resolvedSecret
                prefs[Keys.DEVICE_NAME] = resolvedName
            }
        }
        return DeviceIdentity(resolvedId, resolvedSecret, resolvedName, model, hwFingerprint)
    }

    suspend fun saveDevicePending(serverUrl: String, deviceName: String, pairingCode: String) {
        context.appDataStore.edit { prefs ->
            prefs[Keys.MCP_URL] = serverUrl.trim().trimEnd('/')
            if (deviceName.isNotBlank()) prefs[Keys.DEVICE_NAME] = deviceName.trim()
            prefs[Keys.DEVICE_STATUS] = "pending"
            prefs[Keys.PAIRING_CODE] = pairingCode
            prefs[Keys.DEVICE_TOKEN] = ""
        }
    }

    suspend fun saveDeviceApproved(serverUrl: String? = null, deviceToken: String) {
        context.appDataStore.edit { prefs ->
            if (!serverUrl.isNullOrBlank()) prefs[Keys.MCP_URL] = serverUrl.trim().trimEnd('/')
            prefs[Keys.DEVICE_STATUS] = "approved"
            prefs[Keys.DEVICE_TOKEN] = deviceToken.trim()
        }
    }

    suspend fun saveDeviceRevoked(status: String = "revoked") {
        context.appDataStore.edit { prefs ->
            prefs[Keys.DEVICE_STATUS] = status
            prefs[Keys.DEVICE_TOKEN] = ""
        }
    }

    suspend fun disconnectCloud() {
        context.appDataStore.edit { prefs ->
            prefs[Keys.DEVICE_STATUS] = "unregistered"
            prefs[Keys.DEVICE_TOKEN] = ""
            prefs[Keys.PAIRING_CODE] = ""
        }
    }

    suspend fun setDarkMode(enabled: Boolean) {
        context.appDataStore.edit { it[Keys.DARK_MODE] = enabled }
    }

    suspend fun setBookshelfGridMode(isGrid: Boolean) {
        context.appDataStore.edit { it[Keys.BOOKSHELF_GRID] = isGrid }
    }

    suspend fun updateReaderSettings(
        fontSizeSp: Float? = null,
        lineHeightMultiplier: Float? = null,
        firstLineIndent: Boolean? = null,
        themeMode: ReaderThemeMode? = null,
        pageTurnMode: PageTurnMode? = null,
        brightness: Float? = null,
        eyeCareMode: Boolean? = null,
        fontStyle: ReaderFontStyle? = null,
        bgTexture: ReaderBackgroundTexture? = null,
        paragraphSpacingDp: Float? = null,
        horizontalPaddingDp: Float? = null
    ) {
        context.appDataStore.edit { prefs ->
            fontSizeSp?.let { prefs[Keys.FONT_SIZE] = it.coerceIn(14f, 30f) }
            lineHeightMultiplier?.let { prefs[Keys.LINE_HEIGHT] = it.coerceIn(1.2f, 2.4f) }
            firstLineIndent?.let { prefs[Keys.FIRST_LINE_INDENT] = it }
            themeMode?.let { prefs[Keys.READER_THEME] = it.name }
            pageTurnMode?.let { prefs[Keys.PAGE_TURN_MODE] = it.name }
            brightness?.let { prefs[Keys.READER_BRIGHTNESS] = if (it < 0f) -1f else it.coerceIn(0.05f, 1.0f) }
            eyeCareMode?.let { prefs[Keys.READER_EYE_CARE] = it }
            fontStyle?.let { prefs[Keys.READER_FONT_STYLE] = it.name }
            bgTexture?.let { prefs[Keys.READER_BG_TEXTURE] = it.name }
            paragraphSpacingDp?.let { prefs[Keys.READER_PARA_SPACING] = it.coerceIn(4f, 24f) }
            horizontalPaddingDp?.let { prefs[Keys.READER_H_PADDING] = it.coerceIn(12f, 32f) }
        }
    }

    suspend fun updateImportAndCacheSettings(regex: String, preCacheCount: Int) {
        context.appDataStore.edit { prefs ->
            prefs[Keys.TXT_REGEX] = regex.ifBlank { AppPreferences.DEFAULT_TXT_CHAPTER_REGEX }
            prefs[Keys.PRE_CACHE_COUNT] = preCacheCount.coerceIn(1, 20)
        }
    }

    suspend fun updateTtsSettings(
        engineType: TtsEngineType? = null,
        localNeuralModelId: String? = null,
        localNeuralSpeakerId: Int? = null,
        speechRate: Float? = null,
        neuralVoiceId: String? = null,
        edgeTtsStyle: String? = null,
        edgeTtsStyleIntensity: Float? = null,
        edgeTtsRatePercent: Int? = null,
        edgeTtsPitchHz: Int? = null,
        edgeTtsVolumePercent: Int? = null,
        systemVoiceName: String? = null,
        azureApiKey: String? = null,
        azureRegion: String? = null,
        edgeProxyUrl: String? = null,
        edgeProxyApiKey: String? = null,
        customTtsName: String? = null,
        customTtsUrl: String? = null,
        customTtsMethod: String? = null,
        customTtsHeaders: String? = null,
        customTtsBodyTemplate: String? = null,
        customTtsVoice: String? = null,
        customTtsResponseFormat: String? = null,
        customTtsJsonAudioField: String? = null,
        preferCloudChapterAudio: Boolean? = null,
        autoFallbackToSystemTts: Boolean? = null,
        audioPrefetchChapterCount: Int? = null
    ) {
        context.appDataStore.edit { prefs ->
            engineType?.let { prefs[Keys.TTS_ENGINE] = it.name }
            localNeuralModelId?.let { prefs[Keys.LOCAL_NEURAL_MODEL_ID] = it.trim().ifBlank { "vits-icefall-zh-aishell3" } }
            localNeuralSpeakerId?.let { prefs[Keys.LOCAL_NEURAL_SPEAKER_ID] = it.coerceIn(0, 200) }
            speechRate?.let { prefs[Keys.TTS_RATE] = it.coerceIn(0.5f, 3.0f) }
            neuralVoiceId?.let { voice ->
                if (voice.startsWith("local_")) {
                    val model = prefs[Keys.LOCAL_NEURAL_MODEL_ID].orEmpty()
                    prefs[Keys.LOCAL_NEURAL_SPEAKER_ID] =
                        com.example.audio.localneural.LocalNeuralModelCatalog.resolveSpeakerId(voice, model)
                } else if (voice.isNotBlank()) prefs[Keys.NEURAL_VOICE_ID] = voice
            }
            edgeTtsStyle?.let { prefs[Keys.EDGE_TTS_STYLE] = EdgeTtsStylePreset.fromName(it).name }
            edgeTtsStyleIntensity?.let { prefs[Keys.EDGE_TTS_STYLE_INTENSITY] = it.coerceIn(0.5f, 2.0f) }
            edgeTtsRatePercent?.let { prefs[Keys.EDGE_TTS_RATE_PERCENT] = it.coerceIn(-50, 100) }
            edgeTtsPitchHz?.let { prefs[Keys.EDGE_TTS_PITCH_HZ] = it.coerceIn(-40, 40) }
            edgeTtsVolumePercent?.let { prefs[Keys.EDGE_TTS_VOLUME_PERCENT] = it.coerceIn(-50, 50) }
            systemVoiceName?.let { prefs[Keys.SYSTEM_VOICE_NAME] = it }
            azureApiKey?.let { prefs[Keys.AZURE_KEY] = it.trim() }
            azureRegion?.let { prefs[Keys.AZURE_REGION] = it.trim().ifEmpty { "eastasia" } }
            edgeProxyUrl?.let { prefs[Keys.EDGE_PROXY_URL] = it.trim() }
            edgeProxyApiKey?.let { prefs[Keys.EDGE_PROXY_KEY] = it.trim() }
            customTtsName?.let { prefs[Keys.CUSTOM_TTS_NAME] = it.trim().ifEmpty { "自定义 HTTP TTS" } }
            customTtsUrl?.let { prefs[Keys.CUSTOM_TTS_URL] = it.trim() }
            customTtsMethod?.let { prefs[Keys.CUSTOM_TTS_METHOD] = if (it.equals("GET", true)) "GET" else "POST" }
            customTtsHeaders?.let { prefs[Keys.CUSTOM_TTS_HEADERS] = it.trim() }
            customTtsBodyTemplate?.let { prefs[Keys.CUSTOM_TTS_BODY] = it.trim() }
            customTtsVoice?.let { prefs[Keys.CUSTOM_TTS_VOICE] = it.trim().ifEmpty { "default" } }
            customTtsResponseFormat?.let { prefs[Keys.CUSTOM_TTS_FORMAT] = it.trim() }
            customTtsJsonAudioField?.let { prefs[Keys.CUSTOM_TTS_JSON_FIELD] = it.trim() }
            preferCloudChapterAudio?.let { prefs[Keys.PREFER_CLOUD_AUDIO] = it }
            autoFallbackToSystemTts?.let { prefs[Keys.AUTO_FALLBACK_SYSTEM] = it }
            audioPrefetchChapterCount?.let { prefs[Keys.AUDIO_PREFETCH_COUNT] = it.coerceIn(1, 5) }
        }
    }

    suspend fun updateCloudTtsModel(modelId: String) {
        val norm = CloudTtsModels.normalizeModelId(modelId)
        context.appDataStore.edit { prefs ->
            prefs[Keys.CLOUD_TTS_MODEL] = norm
        }
    }

    suspend fun updateTextCleanupConfig(config: TextCleanupConfig) {
        context.appDataStore.edit { prefs ->
            prefs[Keys.TEXT_CLEANUP_CONFIG] = config.toJson()
        }
    }

    suspend fun resetTextCleanupConfig() {
        context.appDataStore.edit { prefs ->
            prefs[Keys.TEXT_CLEANUP_CONFIG] = TextCleanupConfig().toJson()
        }
    }

    suspend fun updatePronunciationConfig(config: PronunciationConfig) {
        context.appDataStore.edit { prefs ->
            prefs[Keys.PRONUNCIATION_CONFIG] = config.toJson()
        }
    }

    suspend fun resetPronunciationConfig() {
        context.appDataStore.edit { prefs ->
            prefs[Keys.PRONUNCIATION_CONFIG] = PronunciationConfig().toJson()
        }
    }

    suspend fun updateSmartSegmentationConfig(config: SmartSegmentationConfig) {
        context.appDataStore.edit { prefs ->
            prefs[Keys.SMART_SEGMENTATION_CONFIG] = config.toJson()
        }
    }

    suspend fun resetSmartSegmentationConfig() {
        context.appDataStore.edit { prefs ->
            prefs[Keys.SMART_SEGMENTATION_CONFIG] = SmartSegmentationConfig().toJson()
        }
    }

    suspend fun updateMultiVoiceConfig(config: MultiVoiceConfig) {
        context.appDataStore.edit { prefs ->
            prefs[Keys.MULTI_VOICE_CONFIG] = config.toJson()
        }
    }

    suspend fun resetMultiVoiceConfig() {
        context.appDataStore.edit { prefs ->
            prefs[Keys.MULTI_VOICE_CONFIG] = MultiVoiceConfig().toJson()
        }
    }

    suspend fun updateMcpConfig(serverUrl: String, authToken: String = "") {
        context.appDataStore.edit { prefs ->
            val url = serverUrl.trim().trimEnd('/')
            if (url != prefs[Keys.MCP_URL].orEmpty()) {
                prefs[Keys.DEVICE_STATUS] = "unregistered"
                prefs[Keys.DEVICE_TOKEN] = ""
                prefs[Keys.PAIRING_CODE] = ""
            }
            prefs[Keys.MCP_URL] = url
            if (authToken.isNotBlank()) {
                prefs[Keys.MCP_TOKEN] = authToken.trim()
            }
        }
    }

    suspend fun updateLastMcpSyncTime(timestamp: Long) {
        context.appDataStore.edit { prefs ->
            prefs[Keys.LAST_MCP_SYNC] = timestamp
        }
    }

    suspend fun markGuideBookSeeded() {
        context.appDataStore.edit { prefs ->
            prefs[Keys.HAS_SEEDED_GUIDE_BOOK] = true
        }
    }

    private fun generateRandomSecret(len: Int): String {
        val chars = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789"
        val rnd = SecureRandom()
        return buildString(len) {
            repeat(len) { append(chars[rnd.nextInt(chars.length)]) }
        }
    }
}
