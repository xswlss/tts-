package com.example.audio

import com.google.gson.JsonParser
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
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

data class EdgeSentenceCue(
    val startMs: Long,
    val endMs: Long,
    val text: String
)

data class EdgeTimedSynthesisResult(
    val audioBytes: ByteArray,
    val durationMs: Long,
    val cues: List<EdgeSentenceCue>
)

/**
 * Built-in direct Microsoft Edge Read Aloud WebSocket TTS client using the
 * current Sec-MS-GEC v2 DRM token (`2-143.0.3650.75`, CS64 + keyed SHA-256)
 * with automatic HTTP 403 clock-skew recovery, native SentenceBoundary cues,
 * and fast-fail timeout.
 */
class EdgeTtsClient(private val httpClient: OkHttpClient) {

    @Volatile
    private var clockSkewSeconds: Double = 0.0

    private val secureRandom = SecureRandom()

    fun synthesize(
        rawText: String,
        voiceId: String,
        rate: String = "+0%",
        pitch: String = "+0Hz",
        volume: String = "+0%",
        outputFormat: String = DEFAULT_OUTPUT_FORMAT
    ): ByteArray = synthesizeTimed(rawText, voiceId, rate, pitch, volume, outputFormat).audioBytes

    fun synthesizeTimed(
        rawText: String,
        voiceId: String,
        rate: String = "+0%",
        pitch: String = "+0Hz",
        volume: String = "+0%",
        outputFormat: String = DEFAULT_OUTPUT_FORMAT
    ): EdgeTimedSynthesisResult {
        val cleaned = sanitizeText(rawText)
        if (cleaned.isEmpty()) return EdgeTimedSynthesisResult(ByteArray(0), 0L, emptyList())

        val chunks = splitIntoSafeChunks(cleaned, MAX_CHUNK_CHARS)
        if (chunks.size == 1) {
            return synthesizeChunkWithRetry(chunks[0], voiceId, rate, pitch, volume, outputFormat)
        }

        val combined = ByteArrayOutputStream()
        val mergedCues = ArrayList<EdgeSentenceCue>()
        var timeOffsetMs = 0L
        for (chunk in chunks) {
            val part = synthesizeChunkWithRetry(chunk, voiceId, rate, pitch, volume, outputFormat)
            if (part.audioBytes.isNotEmpty()) {
                combined.write(part.audioBytes)
                for (c in part.cues) {
                    mergedCues.add(
                        EdgeSentenceCue(
                            startMs = timeOffsetMs + c.startMs,
                            endMs = timeOffsetMs + c.endMs,
                            text = c.text
                        )
                    )
                }
                timeOffsetMs += part.durationMs
            }
        }
        val mergedBytes = combined.toByteArray()
        val totalDur = maxOf(timeOffsetMs, estimateCbr48kDurationMs(mergedBytes.size, mergedCues))
        return EdgeTimedSynthesisResult(mergedBytes, totalDur, mergedCues)
    }

    private fun synthesizeChunkWithRetry(
        text: String,
        voiceId: String,
        rate: String,
        pitch: String,
        volume: String,
        outputFormat: String
    ): EdgeTimedSynthesisResult {
        var lastError: Throwable? = null
        for (attempt in 0 until 2) {
            try {
                return synthesizeOnce(text, voiceId, rate, pitch, volume, outputFormat)
            } catch (skew: ClockSkewRetryException) {
                lastError = skew
            } catch (e: Throwable) {
                lastError = e
                // Do not waste time retrying twice on hard timeout/EOF so caller can fail over fast
                break
            }
        }
        throw IllegalStateException(
            lastError?.message ?: "微软 Edge 官方语音连接失败",
            lastError
        )
    }

    private fun synthesizeOnce(
        text: String,
        voiceId: String,
        rate: String,
        pitch: String,
        volume: String,
        outputFormat: String
    ): EdgeTimedSynthesisResult {
        val connectionId = uuidHex()
        val requestId = uuidHex()
        val secMsGec = generateSecMsGecV2((System.currentTimeMillis() / 1000.0) + clockSkewSeconds)
        val url = buildString {
            append(WSS_BASE_URL)
            append("?TrustedClientToken=").append(TRUSTED_CLIENT_TOKEN)
            append("&Sec-MS-GEC=").append(secMsGec)
            append("&Sec-MS-GEC-Version=").append(SEC_MS_GEC_VERSION)
            append("&ConnectionId=").append(connectionId)
        }

        // Do NOT manually force Accept-Encoding on OkHttp WebSocket (OkHttp manages permessage-deflate)
        val request = Request.Builder()
            .url(url)
            .header("Pragma", "no-cache")
            .header("Cache-Control", "no-cache")
            .header("Origin", EDGE_ORIGIN)
            .header("User-Agent", EDGE_USER_AGENT)
            .header("Accept-Language", "en-US,en;q=0.9")
            .header("Cookie", "muid=${generateMuid()};")
            .build()

        val audioStream = ByteArrayOutputStream(32 * 1024)
        val cues = ArrayList<EdgeSentenceCue>()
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
                        """{"context":{"synthesis":{"audio":{"metadataoptions":{"sentenceBoundaryEnabled":"true","wordBoundaryEnabled":"false"},"outputFormat":"$outputFormat"}}}}"""
                    )
                    append("\r\n")
                }

                val ssmlBody = buildString {
                    append("<speak version='1.0' xmlns='http://www.w3.org/2001/10/synthesis' xml:lang='en-US'>")
                    append("<voice name='").append(fullVoiceName).append("'>")
                    append("<prosody pitch='").append(pitch).append("' rate='").append(rate).append("' volume='").append(volume).append("'>")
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
                if (text.contains("Path:audio.metadata", ignoreCase = true)) {
                    val bodyIdx = text.indexOf("\r\n\r\n")
                    if (bodyIdx > 0) {
                        runCatching {
                            val root = JsonParser.parseString(text.substring(bodyIdx + 4)).asJsonObject
                            val arr = root.getAsJsonArray("Metadata") ?: return@runCatching
                            synchronized(cues) {
                                for (el in arr) {
                                    val obj = el.asJsonObject
                                    if (!obj.get("Type")?.asString.equals("SentenceBoundary", ignoreCase = true)) continue
                                    val data = obj.getAsJsonObject("Data") ?: continue
                                    val offsetTicks = data.get("Offset")?.asLong ?: 0L
                                    val durTicks = data.get("Duration")?.asLong ?: 0L
                                    val cueText = data.getAsJsonObject("text")?.get("Text")?.asString?.trim().orEmpty()
                                    if (cueText.isNotEmpty()) {
                                        val startMs = (offsetTicks / 10_000L).coerceAtLeast(0L)
                                        val durMs = (durTicks / 10_000L).coerceAtLeast(40L)
                                        cues.add(EdgeSentenceCue(startMs, startMs + durMs, cueText))
                                    }
                                }
                            }
                        }
                    }
                } else if (text.contains("Path:turn.end", ignoreCase = true)) {
                    latch.countDown()
                    webSocket.close(1000, "done")
                }
            }

            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                webSocket.close(1000, null)
                latch.countDown()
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
                    !t.message.isNullOrBlank() -> "微软 Edge 官方语音连接中断：${t.message}"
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
            throw IllegalStateException("微软 Edge 语音直连超时（${SYNTHESIS_TIMEOUT_SECONDS}s）")
        }

        val err = errorRef.get()
        if (err != null) {
            ws.cancel()
            throw err
        }

        val result = synchronized(audioStream) { audioStream.toByteArray() }
        if (result.size <= 128) {
            throw IllegalStateException("微软 Edge 语音直连未返回音频流（可能被当前网络阻断）")
        }
        val finalCues = synchronized(cues) { cues.toList() }
        val durationMs = estimateCbr48kDurationMs(result.size, finalCues)
        return EdgeTimedSynthesisResult(result, durationMs, finalCues)
    }

    private fun estimateCbr48kDurationMs(byteLen: Int, cues: List<EdgeSentenceCue>): Long {
        val cbrMs = (byteLen.toLong() * 8L) / 48L
        val lastCueEnd = cues.lastOrNull()?.endMs ?: 0L
        return maxOf(cbrMs, lastCueEnd, 100L)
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
        val delta = serverSec - localSec
        if (kotlin.math.abs(delta - clockSkewSeconds) < 2.0) return false
        clockSkewSeconds = delta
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
        private const val SEC_MS_GEC_VERSION = "2-$CHROMIUM_FULL_VERSION"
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
        private const val SYNTHESIS_TIMEOUT_SECONDS = 9L

        // ==================== Sec-MS-GEC v2 DRM Implementation (CS64 + Keyed SHA-256) ====================
        private val SHA256_INITIAL = intArrayOf(
            0x6A09E667, 0xBB67AE85.toInt(), 0x3C6EF372, 0xA54FF53A.toInt(),
            0x510E527F, 0x9B05688C.toInt(), 0x1F83D9AB, 0x5BE0CD19
        )
        private val SHA256_STATE = intArrayOf(
            0xFD9FBEA2.toInt(), 0x91243CE7.toInt(), 0xBE499094.toInt(), 0xCD2E1E0A.toInt(),
            0x6C006F49, 0x04BD35AB, 0xFEB0A7E4.toInt(), 0x03EFFBD2
        )
        private val SHA256_SCHEDULE = intArrayOf(
            0xEB24BF9E.toInt(), 0x1558691F, 0xA0C09EE2.toInt(), 0x0CFA32BA,
            0xA622EE8C.toInt(), 0xD1DD9491.toInt(), 0xC0DD25A0.toInt(), 0xF9E70AB6.toInt(),
            0xF0C31573.toInt(), 0x7058CE4E, 0x7188E606, 0x00E5AB33,
            0xD258B060.toInt(), 0x72766564
        )
        private val SHA256_K = intArrayOf(
            0x428A2F98, 0x71374491, 0xB5C0FBCF.toInt(), 0xE9B5DBA5.toInt(),
            0x3956C25B, 0x59F111F1, 0x923F82A4.toInt(), 0xAB1C5ED5.toInt(),
            0xD807AA98.toInt(), 0x12835B01, 0x243185BE, 0x550C7DC3,
            0x72BE5D74, 0x80DEB1FE.toInt(), 0x9BDC06A7.toInt(), 0xC19BF174.toInt(),
            0xE49B69C1.toInt(), 0xEFBE4786.toInt(), 0x0FC19DC6, 0x240CA1CC,
            0x2DE92C6F, 0x4A7484AA, 0x5CB0A9DC, 0x76F988DA,
            0x983E5152.toInt(), 0xA831C66D.toInt(), 0xB00327C8.toInt(), 0xBF597FC7.toInt(),
            0xC6E00BF3.toInt(), 0xD5A79147.toInt(), 0x06CA6351, 0x14292967,
            0x27B70A85, 0x2E1B2138, 0x4D2C6DFC, 0x53380D13,
            0x650A7354, 0x766A0ABB, 0x81C2C92E.toInt(), 0x92722C85.toInt(),
            0xA2BFE8A1.toInt(), 0xA81A664B.toInt(), 0xC24B8B70.toInt(), 0xC76C51A3.toInt(),
            0xD192E819.toInt(), 0xD6990624.toInt(), 0xF40E3585.toInt(), 0x106AA070,
            0x19A4C116, 0x1E376C08, 0x2748774C, 0x34B0BCB5,
            0x391C0CB3, 0x4ED8AA4A, 0x5B9CCA4F, 0x682E6FF3,
            0x748F82EE, 0x78A5636F, 0x84C87814.toInt(), 0x8CC70208.toInt(),
            0x90BEFFFA.toInt(), 0xA4506CEB.toInt(), 0xBEF9A3F7.toInt(), 0xC67178F2.toInt()
        )
        private const val SHA256_ADJUSTMENT = 0xC9DC06A7.toInt()
        private val SHA256_K_BLOCK = SHA256_K.copyOf().apply { this[14] = SHA256_ADJUSTMENT }
        private const val SIGMA0_ADJUSTMENT = 0x059C0B80
        private const val SIGMA1_ADJUSTMENT = 0x000B92C0

        private val CS64_COEFFS = arrayOf(
            intArrayOf(0xE82E91B1.toInt(), 0xB32700D0.toInt()),
            intArrayOf(0x44DE24C6, 0x88DFF51D.toInt()),
            intArrayOf(0x3BEB65BC, 0x29514038),
            intArrayOf(0xC89C5933.toInt(), 0xB328CBDF.toInt()),
            intArrayOf(0x8D1EC211.toInt(), 0xD405B4D5.toInt()),
            intArrayOf(0x314EF5D5, 0x26E55F3C),
            intArrayOf(0xE92491B1.toInt(), 0x607801C6),
            intArrayOf(0xF0A5B9D5.toInt(), 0x82B2C1FB.toInt()),
            intArrayOf(0x06064CF3, 0xFA51A3DA.toInt()),
            intArrayOf(0xDA79FA60.toInt(), 0x207CC464),
            intArrayOf(0xBED20560.toInt(), 0x3C3C74F3),
            intArrayOf(0x89F9C9F8.toInt(), 0xD2D14B61.toInt()),
            intArrayOf(0x35FA38C6, 0xBB04A2C1.toInt()),
            intArrayOf(0xCB49E3C6.toInt(), 0xC5626167.toInt())
        )
        private const val CS64_FACTOR = 0x82893933.toInt()
        private const val CS64_ADJ0 = 0xF2F90B1A.toInt()
        private const val CS64_ADJ1 = 0x0B1A0000

        private fun rotr(x: Int, n: Int): Int = (x ushr n) or (x shl (32 - n))
        private fun rol16(x: Int): Int = (x shl 16) or (x ushr 16)
        private fun sigma0(x: Int): Int = rotr(x, 7) xor rotr(x, 18) xor (x ushr 3)
        private fun sigma1(x: Int): Int = rotr(x, 17) xor rotr(x, 19) xor (x ushr 10)

        private fun sha256Rounds(state: IntArray, words: IntArray, firstRound: Int): IntArray {
            var a = state[0]; var b = state[1]; var c = state[2]; var d = state[3]
            var e = state[4]; var f = state[5]; var g = state[6]; var h = state[7]
            val k = if (firstRound == 14) SHA256_K_BLOCK else SHA256_K
            for (i in firstRound until 64) {
                val s1 = rotr(e, 6) xor rotr(e, 11) xor rotr(e, 25)
                val ch = g xor (e and (f xor g))
                val t1 = h + s1 + ch + k[i] + words[i]
                val s0 = rotr(a, 2) xor rotr(a, 13) xor rotr(a, 22)
                val maj = (a and b) or (c and (a or b))
                val t2 = s0 + maj
                h = g; g = f; f = e; e = d + t1
                d = c; c = b; b = a; a = t1 + t2
            }
            return intArrayOf(a, b, c, d, e, f, g, h)
        }

        private fun expandSchedule(words: IntArray, firstWord: Int) {
            for (i in firstWord until 64) {
                words[i] = sigma1(words[i - 2]) + words[i - 7] + sigma0(words[i - 15]) + words[i - 16]
            }
        }

        private fun sha256Init(data: ByteArray): IntArray {
            val words = IntArray(64)
            words[14] = ((data[0].toInt() and 0xFF) shl 16) or
                ((data[1].toInt() and 0xFF) shl 8) or
                (data[2].toInt() and 0xFF)
            words[15] = ((data[3].toInt() and 0xFF) shl 24) or
                ((data[4].toInt() and 0xFF) shl 16) or
                ((data[5].toInt() and 0xFF) shl 8) or
                (data[6].toInt() and 0xFF)
            for (i in 16 until 30) {
                var value = SHA256_SCHEDULE[i - 16]
                if (i - 2 >= 14) {
                    val s1 = sigma1(words[i - 2])
                    value += if (i == 16) (s1 xor SIGMA1_ADJUSTMENT) else s1
                }
                if (i - 7 >= 14) value += words[i - 7]
                if (i - 15 >= 14) {
                    val s0 = sigma0(words[i - 15])
                    value += if (i == 29) (s0 xor SIGMA0_ADJUSTMENT) else s0
                }
                words[i] = value
            }
            words[30] = sigma1(words[28]) + words[23] + sigma0(words[15]) + words[14] +
                SHA256_ADJUSTMENT - SHA256_K[14]
            expandSchedule(words, 31)
            val working = sha256Rounds(SHA256_STATE, words, 14)
            return IntArray(8) { idx -> SHA256_INITIAL[idx] + working[idx] }
        }

        private fun sha256DigestV2(data: ByteArray): ByteArray {
            val totalLen = 57L + data.size
            val tailLen = data.size - 7
            val zeroPadLen = (((55L - totalLen) % 64L + 64L) % 64L).toInt()
            val padded = ByteArray(tailLen + 1 + zeroPadLen + 8)
            System.arraycopy(data, 7, padded, 0, tailLen)
            padded[tailLen] = 0x80.toByte()
            val bitLen = totalLen * 8L
            for (b in 0 until 8) {
                padded[padded.size - 1 - b] = ((bitLen ushr (b * 8)) and 0xFF).toByte()
            }

            var state = sha256Init(data)
            val bb = ByteBuffer.wrap(padded).order(ByteOrder.BIG_ENDIAN)
            val words = IntArray(64)
            var off = 0
            while (off < padded.size) {
                for (i in 0 until 16) words[i] = bb.getInt(off + i * 4)
                expandSchedule(words, 16)
                val working = sha256Rounds(state, words, 0)
                for (i in 0 until 8) state[i] += working[i]
                off += 64
            }
            val out = ByteBuffer.allocate(32).order(ByteOrder.BIG_ENDIAN)
            for (s in state) out.putInt(s)
            return out.array()
        }

        private fun cs64Digest(data: ByteArray, digest: ByteArray): ByteArray {
            val dgBuf = ByteBuffer.wrap(digest).order(ByteOrder.LITTLE_ENDIAN)
            val keyA = dgBuf.getInt(0) or 1
            val keyB = dgBuf.getInt(4) or 1
            val factorA = keyA * CS64_FACTOR
            val factorB = keyB * CS64_FACTOR

            val prefixed = ByteArray(1 + data.size)
            System.arraycopy(data, 0, prefixed, 1, data.size)
            val pad4 = (4 - (prefixed.size % 4)) % 4
            val padded = prefixed.copyOf(prefixed.size + pad4)
            val wordCountRaw = padded.size / 4
            val wordCount = if (wordCountRaw % 2 == 1) wordCountRaw + 1 else wordCountRaw
            val pBuf = ByteBuffer.wrap(padded).order(ByteOrder.LITTLE_ENDIAN)

            val totalPairs = CS64_COEFFS.size + wordCount
            val terms = IntArray(totalPairs)
            val offsets = IntArray(totalPairs)
            for (i in CS64_COEFFS.indices) {
                terms[i] = CS64_COEFFS[i][0] * (if (i % 2 == 0) factorA else factorB)
                offsets[i] = CS64_COEFFS[i][1]
            }
            for (i in 0 until wordCount) {
                val w = if (i < wordCountRaw) pBuf.getInt(i * 4) else 0
                var term = w * (if (i % 2 == 0) keyA else keyB)
                var off = rol16(w) * (if (i % 2 == 0) 0xEF0569FB.toInt() else 0xC31713DB.toInt())
                if (i == 0) {
                    term += CS64_ADJ0 * factorA
                    off += CS64_ADJ1
                }
                terms[CS64_COEFFS.size + i] = term
                offsets[CS64_COEFFS.size + i] = off
            }

            var swapAcc = 0
            var swapLast = 0
            var state = 0
            var acc = 0
            var i = 0
            while (i < totalPairs) {
                val x = terms[i]
                val y = terms[i + 1]
                var t = rol16(offsets[i] + x)
                var q = t * 0x76F50F34
                swapAcc += rol16(q) * 0xC3EFEA97.toInt() + q

                t = rol16(offsets[i + 1] + y)
                q = t * 0x1881CE3C
                swapLast = rol16(q) * 0x35BD1EC9 + q
                swapAcc += swapLast

                state = state * keyA + x
                state = rol16(state) * 0xCF98B111.toInt()
                state = rol16(state) * 0x87085B9F.toInt()
                state = rol16(state) * 0x12CEB96D
                state = rol16(state) * 0x257E1D83
                acc += state

                t = state * keyB + y
                t = rol16(t) * 0xA27416F5.toInt()
                t = rol16(t) * 0xD38396FF.toInt()
                state = rol16(rol16(t) * 0x7C932B89) * 0xBFA49F69.toInt()
                acc += state
                i += 2
            }

            val out = ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN)
            out.putInt(swapLast xor state)
            out.putInt(swapAcc xor acc)
            return out.array()
        }

        internal fun generateSecMsGecV2(unixSec: Double): String {
            val winSec = unixSec + WIN_EPOCH_SECONDS
            val roundedWinSec = floor(winSec / 300.0).toLong() * 300L
            val fileTimeTicks = roundedWinSec * SECONDS_TO_WIN_TICKS
            val data = "${fileTimeTicks}${TRUSTED_CLIENT_TOKEN}".toByteArray(Charsets.US_ASCII)
            val digest = sha256DigestV2(data)
            val cs64 = cs64Digest(data, digest)
            val csHex = cs64.joinToString("") { "%02X".format(Locale.US, it) }
            val dgHex = digest.joinToString("") { "%02X".format(Locale.US, it) }
            return "$csHex-$dgHex"
        }
    }
}
