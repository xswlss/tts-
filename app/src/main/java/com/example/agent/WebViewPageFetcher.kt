package com.example.agent

import android.annotation.SuppressLint
import android.content.Context
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import com.google.gson.JsonParser
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.atomic.AtomicBoolean

internal data class WebViewFetchResult(
    val html: String,
    val finalUrl: String,
    val isCaptchaOrBotGate: Boolean = false,
    val errorMessage: String = ""
)

/**
 * Lightweight headless Android WebView fetcher used ONLY as a fallback when static HTTP
 * returns an empty JS-rendered shell on public web-novel pages.
 *
 * Strictly skips pages gated by CAPTCHA / anti-bot verification / login walls without
 * attempting any bypass.
 */
internal class WebViewPageFetcher(private val context: Context) {

    @SuppressLint("SetJavaScriptEnabled")
    suspend fun fetchRenderedHtml(
        url: String,
        referer: String? = null,
        timeoutMs: Long = 14_000L,
        settleDelayMs: Long = 900L
    ): WebViewFetchResult {
        val deferred = CompletableDeferred<WebViewFetchResult>()
        var webView: WebView? = null
        val finished = AtomicBoolean(false)

        try {
            withContext(Dispatchers.Main.immediate) {
                val wv = WebView(context.applicationContext)
                webView = wv
                wv.settings.apply {
                    javaScriptEnabled = true
                    domStorageEnabled = true
                    loadsImagesAutomatically = false
                    blockNetworkImage = true
                    cacheMode = WebSettings.LOAD_NO_CACHE
                    mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
                    userAgentString =
                        "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/132.0.0.0 Mobile Safari/537.36"
                }

                wv.webViewClient = object : WebViewClient() {
                    override fun onPageFinished(view: WebView?, loadedUrl: String?) {
                        if (!finished.compareAndSet(false, true)) return
                        val targetView = view ?: return
                        kotlinx.coroutines.CoroutineScope(Dispatchers.Main.immediate).launch {
                            delay(settleDelayMs)
                            if (deferred.isCompleted) return@launch
                            runCatching {
                                targetView.evaluateJavascript(
                                    "(function(){return document.documentElement ? document.documentElement.outerHTML : '';})();"
                                ) { rawJsStr ->
                                    val html = decodeJsEvaluatedString(rawJsStr)
                                    val final = targetView.url ?: loadedUrl ?: url
                                    val gated = detectCaptchaOrBotGate(html)
                                    deferred.complete(
                                        WebViewFetchResult(
                                            html = if (gated) "" else html,
                                            finalUrl = final,
                                            isCaptchaOrBotGate = gated,
                                            errorMessage = if (gated) "目标站点存在验证码或人机校验，已自动跳过" else ""
                                        )
                                    )
                                }
                            }.onFailure { err ->
                                deferred.complete(
                                    WebViewFetchResult(
                                        html = "",
                                        finalUrl = loadedUrl ?: url,
                                        errorMessage = err.message ?: "WebView 提取 DOM 失败"
                                    )
                                )
                            }
                        }
                    }

                    override fun onReceivedError(
                        view: WebView?,
                        request: WebResourceRequest?,
                        error: WebResourceError?
                    ) {
                        if (request?.isForMainFrame == true && finished.compareAndSet(false, true)) {
                            deferred.complete(
                                WebViewFetchResult(
                                    html = "",
                                    finalUrl = url,
                                    errorMessage = "WebView 加载失败: ${error?.description ?: "网络错误"}"
                                )
                            )
                        }
                    }
                }

                val headers = buildMap {
                    if (!referer.isNullOrBlank()) put("Referer", referer)
                    put("Accept-Language", "zh-CN,zh;q=0.9,en;q=0.8")
                }
                wv.loadUrl(url, headers)
            }

            return withTimeoutOrNull(timeoutMs) { deferred.await() }
                ?: WebViewFetchResult(
                    html = "",
                    finalUrl = url,
                    errorMessage = "WebView 动态渲染超时 (${timeoutMs / 1000}s)"
                )
        } catch (t: Throwable) {
            return WebViewFetchResult(
                html = "",
                finalUrl = url,
                errorMessage = t.message ?: "WebView 渲染异常"
            )
        } finally {
            withContext(Dispatchers.Main.immediate) {
                runCatching {
                    webView?.stopLoading()
                    webView?.webViewClient = WebViewClient()
                    webView?.loadUrl("about:blank")
                    webView?.destroy()
                }
                webView = null
            }
        }
    }

    companion object {
        internal fun decodeJsEvaluatedString(raw: String?): String {
            if (raw.isNullOrBlank() || raw == "null") return ""
            return runCatching {
                val el = JsonParser.parseString(raw)
                if (el.isJsonPrimitive) el.asString else raw
            }.getOrDefault(raw.trim('"'))
        }

        internal fun detectCaptchaOrBotGate(html: String): Boolean {
            if (html.isBlank()) return false
            val head = html.take(12_000).lowercase()
            return head.contains("cf-turnstile") ||
                head.contains("challenge-platform") ||
                head.contains("just a moment...") ||
                head.contains("checking your browser") ||
                head.contains("attention required! | cloudflare") ||
                head.contains("g-recaptcha") ||
                head.contains("h-captcha") ||
                head.contains("请完成安全验证") ||
                head.contains("人机验证") ||
                head.contains("滑动验证") ||
                head.contains("拖动滑块")
        }

        /**
         * Heuristic to decide if a static HTTP 200 HTML response looks like an unrendered JS shell
         * that could benefit from WebView rendering (never triggered on CAPTCHA/bot gates).
         */
        internal fun shouldTryWebViewFallback(
            httpStatus: Int,
            html: String,
            extractedTextLen: Int,
            chaptersCount: Int,
            isBlocked: Boolean
        ): Boolean {
            if (isBlocked || httpStatus !in 200..299) return false
            if (detectCaptchaOrBotGate(html)) return false
            if (extractedTextLen >= 180 || chaptersCount >= 5) return false
            val lower = html.lowercase()
            val hasScript = lower.contains("<script")
            val hasJsIndicators = lower.contains("document.write") ||
                lower.contains("innerhtml") ||
                lower.contains("fetch(") ||
                lower.contains("xmlhttprequest") ||
                lower.contains("axios") ||
                lower.contains("window.__") ||
                lower.contains("id=\"app\"") ||
                lower.contains("id=\"root\"") ||
                lower.contains("loading") ||
                lower.contains("加载中")
            return hasScript && (hasJsIndicators || (extractedTextLen < 80 && chaptersCount == 0))
        }
    }
}
