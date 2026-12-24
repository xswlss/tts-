package com.example.audio

import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import java.io.ByteArrayOutputStream
import java.security.MessageDigest
import java.security.SecureRandom
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.floor

/**
 * Built-in direct Microsoft Edge Read Aloud WebSocket TTS client.
 * Connects directly to Microsoft's official Edge speech synthesis endpoint with
 * Sec-MS-GEC token generation and automatic HTTP 403 clock-skew recovery —
 * zero external proxy servers or user API keys required.
 */
class EdgeTtsClient(private val httpClient: OkHttpClient) {

    @Volatile
    private var clockSkewSeconds: Double = 0.0

    private val secureRandom = SecureRandom()

    fun synthesize(
        rawText: String,
        voiceId: String,
        outputFormat: String = DEFAULT_OUTPUT_FORMAT
    ): ByteArray {
        val cleaned = sanitizeText(rawText)
        if (cleaned.isEmpty()) return ByteArray(0)

        val chunks = splitIntoSafeChunks(cleaned, MAX_CHUNK_CHARS)
        if (chunks.size == 1) {
            return synthesizeChunkWithRetry(chunks[0], voiceId, outputFormat)
        }

        val combined = ByteArrayOutputStream()
        for (chunk in chunks) {
            val part = synthesizeChunkWithRetry(chunk, voiceId, outputFormat)
            if (part.isNotEmpty()) {
                combined.write(part)
            }
        }
        return combined.toByteArray()
    }

    private fun synthesizeChunkWithRetry(
        text: String,
        voiceId: String,
        outputFormat: String
    ): ByteArray {
        var lastError: Throwable? = null
        for (attempt in 0 until 2) {
            try {
                return synthesizeOnce(text, voiceId, outputFormat)
            } catch (skew: ClockSkewRetryException) {
                lastError = skew
            } catch (e: Throwable) {
                lastError = e
                if (attempt == 0) {
                    try {
                        Thread.sleep(250L)
                    } catch (_: InterruptedException) {
                        Thread.currentThread().interrupt()
                        throw e
                    }
                }
            }
        }
        throw IllegalStateException(
            lastError?.message ?: "微软 Edge 官方语音连接失败，请检查网络后重试",
            lastError
        )
    }

    private fun synthesizeOnce(
        text: String,
        voiceId: String,
        outputFormat: String
    ): ByteArray {
        val connectionId = uuidHex()
        val requestId = uuidHex()
        val secMsGec = generateSecMsGec()
        val url = buildString {
            append(WSS_BASE_URL)
            append("?TrustedClientToken=").append(TRUSTED_CLIENT_TOKEN)
            append("&Sec-MS-GEC=").append(secMsGec)
            append("&Sec-MS-GEC-Version=").append(SEC_MS_GEC_VERSION)
            append("&ConnectionId=").append(connectionId)
        }

        val request = Request.Builder()
            .url(url)
            .header("Pragma", "no-cache")
            .header("Cache-Control", "no-cache")
            .header("Origin", EDGE_ORIGIN)
            .header("User-Agent", EDGE_USER_AGENT)
            .header("Accept-Encoding", "gzip, deflate, br")
            .header("Accept-Language", "zh-CN,zh;q=0.9,en;q=0.8")
            .header("Cookie", "muid=${generateMuid()};")
            .build()

        val audioStream = ByteArrayOutputStream(32 * 1024)
        val latch = CountDownLatch(1)
        val errorRef = AtomicReference<Throwable?>(null)
        val fullVoiceName = formatEdgeVoiceName(voiceId)
        val escapedText = escapeXml(text)

        val ws = httpClient.newWebSocket(request, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                val timestamp = formatEdgeTimestamp()
                val configMessage = buildString {
                    append("X-Timestamp:").append(timestamp).append("\r\n")
                    append("Content-Type:application/json; charset=utf-8\r\n")
                    append("Path:speech.config\r\n\r\n")
                    append(
                        """{"context":{"synthesis":{"audio":{"metadataoptions":{"sentenceBoundaryEnabled":"false","wordBoundaryEnabled":"false"},"outputFormat":"$outputFormat"}}}}"""
                    )
                    append("\r\n")
                }

                val ssmlBody = buildString {
                    append("<speak version='1.0' xmlns='http://www.w3.org/2001/10/synthesis' xml:lang='en-US'>")
                    append("<voice name='").append(fullVoiceName).append("'>")
                    append("<prosody pitch='+0Hz' rate='+0%' volume='+0%'>")
                    append(escapedText)
                    append("</prosody></voice></speak>")
                }
                val ssmlMessage = buildString {
                    append("X-RequestId:").append(requestId).append("\r\n")
                    append("Content-Type:application/ssml+xml\r\n")
                    append("X-Timestamp:").append(timestamp).append("Z\r\n")
                    append("Path:ssml\r\n\r\n")
                    append(ssmlBody)
                }

                webSocket.send(configMessage)
                webSocket.send(ssmlMessage)
            }

            override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
                val arr = bytes.toByteArray()
                if (arr.size < 2) return
                val headerLen = ((arr[0].toInt() and 0xFF) shl 8) or (arr[1].toInt() and 0xFF)
                val payloadStart = 2 + headerLen
                if (payloadStart > arr.size) return
                val header = String(arr, 2, headerLen, Charsets.UTF_8)
                if (header.contains("Path:audio", ignoreCase = true) && payloadStart < arr.size) {
                    synchronized(audioStream) {
                        audioStream.write(arr, payloadStart, arr.size - payloadStart)
                    }
                }
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                if (text.contains("Path:turn.end", ignoreCase = true)) {
                    latch.countDown()
                    webSocket.close(1000, "done")
                }
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                latch.countDown()
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                val httpCode = response?.code
                if (httpCode == 403) {
                    val dateHeader = response.header("Date")
                    if (adjustClockSkewFromServerDate(dateHeader)) {
                        errorRef.compareAndSet(null, ClockSkewRetryException("微软时钟校验偏差，已自动校准重试"))
                        latch.countDown()
                        return
                    }
                }
                val msg = when {
                    httpCode != null -> "微软 Edge 官方语音握手失败 (HTTP $httpCode)"
                    !t.message.isNullOrBlank() -> "微软 Edge 官方语音连接异常：${t.message}"
                    else -> "微软 Edge 官方语音连接失败"
                }
                errorRef.compareAndSet(null, IllegalStateException(msg, t))
                latch.countDown()
            }
        })

        val completed = try {
            latch.await(SYNTHESIS_TIMEOUT_SECONDS, TimeUnit.SECONDS)
        } catch (ie: InterruptedException) {
            ws.cancel()
            Thread.currentThread().interrupt()
            throw ie
        }

        if (!completed) {
            ws.cancel()
            throw IllegalStateException("微软 Edge 官方语音合成超时，请检查网络连接")
        }

        val err = errorRef.get()
        if (err != null) {
            ws.cancel()
            throw err
        }

        val result = synchronized(audioStream) { audioStream.toByteArray() }
        if (result.size <= 128) {
            throw IllegalStateException("微软 Edge 官方语音未返回有效音频，请稍后重试")
        }
        return result
    }

    private fun generateSecMsGec(): String {
        val currentUnixSec = (System.currentTimeMillis() / 1000.0) + clockSkewSeconds
        val winSec = currentUnixSec + WIN_EPOCH_SECONDS
        val roundedWinSec = floor(winSec / 300.0).toLong() * 300L
        val fileTimeTicks = roundedWinSec * SECONDS_TO_WIN_TICKS
        val payload = "${fileTimeTicks}${TRUSTED_CLIENT_TOKEN}"
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(payload.toByteArray(Charsets.US_ASCII))
        return digest.joinToString("") { "%02X".format(Locale.US, it) }
    }

    private fun adjustClockSkewFromServerDate(serverDateHeader: String?): Boolean {
        if (serverDateHeader.isNullOrBlank()) return false
        val parsedDate = runCatching {
            SimpleDateFormat("EEE, dd MMM yyyy HH:mm:ss zzz", Locale.US).apply {
                timeZone = TimeZone.getTimeZone("GMT")
            }.parse(serverDateHeader.trim())
        }.getOrNull() ?: return false

        val serverSec = parsedDate.time / 1000.0
        val localSec = System.currentTimeMillis() / 1000.0
        clockSkewSeconds = serverSec - localSec
        return true
    }

    private fun generateMuid(): String {
        val bytes = ByteArray(16)
        secureRandom.nextBytes(bytes)
        return bytes.joinToString("") { "%02X".format(Locale.US, it) }
    }

    private fun formatEdgeTimestamp(): String {
        val adjustedMs = System.currentTimeMillis() + (clockSkewSeconds * 1000.0).toLong()
        val sdf = SimpleDateFormat(
            "EEE MMM dd yyyy HH:mm:ss 'GMT+0000 (Coordinated Universal Time)'",
            Locale.US
        ).apply {
            timeZone = TimeZone.getTimeZone("UTC")
        }
        return sdf.format(Date(adjustedMs))
    }

    private fun formatEdgeVoiceName(rawVoiceId: String): String {
        val trimmed = rawVoiceId.trim().ifBlank { DEFAULT_VOICE_ID }
        if (trimmed.startsWith("Microsoft Server Speech Text to Speech Voice")) {
            return trimmed
        }
        val lastDash = trimmed.lastIndexOf('-')
        if (lastDash <= 0 || lastDash >= trimmed.length - 1) {
            return "Microsoft Server Speech Text to Speech Voice (zh-CN, XiaoxiaoNeural)"
        }
        val localePart = trimmed.substring(0, lastDash)
        val shortName = trimmed.substring(lastDash + 1)
        return "Microsoft Server Speech Text to Speech Voice ($localePart, $shortName)"
    }

    private fun sanitizeText(raw: String): String {
        val sb = StringBuilder(raw.length)
        for (ch in raw) {
            val code = ch.code
            if (code in 0x00..0x08 || code == 0x0B || code == 0x0C || code in 0x0E..0x1F) {
                sb.append(' ')
            } else {
                sb.append(ch)
            }
        }
        return sb.toString().trim()
    }

    private fun splitIntoSafeChunks(text: String, maxChars: Int): List<String> {
        if (text.length <= maxChars) return listOf(text)
        val chunks = mutableListOf<String>()
        var cursor = 0
        while (cursor < text.length) {
            val end = (cursor + maxChars).coerceAtMost(text.length)
            if (end == text.length) {
                val tail = text.substring(cursor).trim()
                if (tail.isNotEmpty()) chunks.add(tail)
                break
            }
            var splitAt = -1
            for (i in end downTo (cursor + maxChars / 2)) {
                val c = text[i - 1]
                if (c == '。' || c == '！' || c == '？' || c == '；' || c == '.' || c == '!' || c == '?' || c == '\n') {
                    splitAt = i
                    break
                }
            }
            if (splitAt <= cursor) splitAt = end
            val part = text.substring(cursor, splitAt).trim()
            if (part.isNotEmpty()) chunks.add(part)
            cursor = splitAt
        }
        return chunks
    }

    private fun escapeXml(input: String): String = input
        .replace("&", "&amp;")
        .replace("<", "&lt;")
        .replace(">", "&gt;")
        .replace("\"", "&quot;")
        .replace("'", "&apos;")

    private fun uuidHex(): String = UUID.randomUUID().toString().replace("-", "")

    private class ClockSkewRetryException(message: String) : RuntimeException(message)

    companion object {
        private const val TRUSTED_CLIENT_TOKEN = "6A5AA1D4EAFF4E9FB37E23D68491D6F4"
        private const val CHROMIUM_FULL_VERSION = "143.0.3650.75"
        private const val CHROMIUM_MAJOR_VERSION = "143"
        private const val SEC_MS_GEC_VERSION = "1-$CHROMIUM_FULL_VERSION"
        private const val WSS_BASE_URL =
            "wss://speech.platform.bing.com/consumer/speech/synthesize/readaloud/edge/v1"
        private const val EDGE_ORIGIN = "chrome-extension://jdiccldimpdaibmpdkjnbmckianbfold"
        private const val EDGE_USER_AGENT =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/$CHROMIUM_MAJOR_VERSION.0.0.0 Safari/537.36 Edg/$CHROMIUM_MAJOR_VERSION.0.0.0"
        private const val DEFAULT_OUTPUT_FORMAT = "audio-24khz-48kbitrate-mono-mp3"
        private const val DEFAULT_VOICE_ID = "zh-CN-XiaoxiaoNeural"
        private const val WIN_EPOCH_SECONDS = 11644473600L
        private const val SECONDS_TO_WIN_TICKS = 10_000_000L
        private const val MAX_CHUNK_CHARS = 800
        private const val SYNTHESIS_TIMEOUT_SECONDS = 22L
    }
}
